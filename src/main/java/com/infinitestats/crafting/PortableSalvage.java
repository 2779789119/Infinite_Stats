package com.infinitestats.crafting;

import com.infinitestats.mixin.RecipeManagerAccessor;
import com.infinitestats.mixin.SmithingTransformRecipeAccessor;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.EnchantedBookItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.EnchantmentInstance;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 随身回收台的回收规则：<b>按配方反推</b>，一件成品 → 一堆原料 + 附魔书。
 * <p>
 * 不维护写死的表，也<b>不限定工作方块</b>：配方表里的每一条配方都会扫一遍，只要
 * 「产物是这件物品」且「能读出原料」，就自动成为一条回收方案。因此原版的工作台、锻造台、
 * 切石机、熔炉 / 高炉 / 烟熏炉 / 营火，以及模组工作方块（机械动力压机 / 搅拌机 / 粉碎机、
 * 热力、通用机械等 —— 只要配方走标准 {@link Recipe} 接口、产物能从
 * {@code getResultItem} 取到）都会被一起支持，不需要为某个模组单独适配。
 * <p>
 * <b>原版里拆不了的站点</b>：织布机（图案 + 染料）、制图台（地图复制 / 扩展 / 锁定）、
 * 磨石（两件装备修复）、铁砧（修复 / 命名）、酿造台（药水表写死在 {@code PotionBrewing}，
 * 不在配方表里）—— 它们的「配方」由菜单逻辑或内部表驱动，没有 {@link Recipe} 可用。
 * <p>
 * <b>产出数量怎么算：</b>
 * <ul>
 *   <li>配方用什么就给什么：钻石胸甲（8 钻石）拆回 <b>8 个钻石</b>，剪刀（2 铁）拆回 2 个铁，
 *       打火石（1 铁 + 1 燧石）拆回 1 铁 + 1 燧石，不做折半、不扣损耗。</li>
 *   <li>一次产多件的配方（木棍 4 根、门 3 扇、铁栏杆 16 根）按单件摊分：
 *       {@code 单件原料数 = 原料格数 / 产物件数}（向下取整）。摊不满 1 个的就不产出 ——
 *       否则「2 木板 → 4 木棍，拆 1 根木棍又得 2 木板」会变成无限刷材料。
 *       这条规则对模组配方同样成立，因此「拆 N 个产物」拿回的原料永远不会多于原配方。</li>
 *   <li>因此正常装备（一次产 1 件）永远是配方原料原样返还；多件产物的小件大多算不出东西，
 *       界面上会直接显示为无法回收。</li>
 * </ul>
 * <b>多条配方：</b>同一件物品可能有多种产出方式（不同木材、模组替代配方、熔炉与高炉各一条等）。
 * 它们会<b>全部列出来</b>（原料完全相同的重复配方合并成一条），按「给得最多」排序，
 * 界面可以逐条切换，拆哪条由玩家自己选。
 * <p>
 * <b>附魔：</b>{@link #enchantBooks} 把物品上的每条附魔单独做成一本附魔书（等级原样保留，
 * 本模组的附魔上限突破在这里同样有效），由服务端连同材料一起返还。
 * <p>
 * <b>本类必须双端可用</b>：界面要拿 {@link #options} 画预览与切换按钮，服务端要用同一份结果发奖。
 * 因此所有方法都只读配方表与物品注册表，不写任何状态；反推结果按配方表缓存
 * （见 {@link #mapping}），数据包重载后自动失效。客户端预览可能与服务端有极小差异
 * （服务器下发的配方集合不同），服务端会按客户端选中的配方 id 重新算一遍才真正发放。
 */
public final class PortableSalvage {

    private PortableSalvage() {}

    /**
     * 「全部配方 → 物品 → 可选回收方案」的索引缓存，按 {@link RecipeManager} 分。
     * <p>
     * 只在主线程读写（界面渲染 / 菜单校验 / 服务端包处理都在主线程），因此不加锁。
     * 失效判定见 {@link #mapping}：byName 表换对象就重建。
     */
    private static final Map<RecipeManager, Mapping> MAPPINGS = new WeakHashMap<>();

    /** 一次全表反推的结果；{@code source} 是当时的 byName 表，用来判断缓存是否还新鲜。 */
    private record Mapping(Map<ResourceLocation, Recipe<?>> source, Map<Item, List<Option>> byItem) {}

    /**
     * 一条可用的回收配方：配方 id + 按它反推出的材料（不含附魔书）+ 原料格数（排序用）。
     * 材料是新建的副本，调用方可以随便改。
     */
    public record Option(ResourceLocation id, List<ItemStack> materials, int slots) {

        /** 材料合计件数：界面默认把「给得最多」的一条排在前面。 */
        public int total() {
            int total = 0;
            for (ItemStack stack : this.materials) total += stack.getCount();
            return total;
        }
    }

    /** 这件物品能回收吗：至少有一条算得出材料的配方。 */
    public static boolean isSupported(@Nullable ItemStack stack, @Nullable Level level) {
        return !options(stack, level).isEmpty();
    }

    /**
     * 列出这件物品所有能反推的配方（工作台 / 锻造台 / 切石机 / 熔炉系 / 模组站点），
     * 按材料合计件数从多到少排序（并列时原料格数多的优先，再按配方 id 字典序，保证双端顺序一致）。
     * 算不出材料的多件产物配方、以及原料完全相同的重复配方不会出现在列表里。
     */
    public static List<Option> options(@Nullable ItemStack stack, @Nullable Level level) {
        if (stack == null || stack.isEmpty() || level == null) return List.of();
        return mapping(level).getOrDefault(stack.getItem(), List.of());
    }

    /**
     * 指定配方的产出 + 附魔书。{@code recipeId} 为空或已不存在（例如双端配方集合不同）时退回默认配方。
     * 不能回收时返回空表。
     */
    public static List<ItemStack> results(@Nullable ItemStack stack, @Nullable Level level,
                                          @Nullable ResourceLocation recipeId) {
        List<Option> options = options(stack, level);
        if (options.isEmpty()) return List.of();

        Option picked = options.get(0);
        if (recipeId != null) {
            for (Option option : options) {
                if (option.id().equals(recipeId)) {
                    picked = option;
                    break;
                }
            }
        }

        List<ItemStack> out = new ArrayList<>(picked.materials().size() + 4);
        for (ItemStack part : picked.materials()) out.add(part.copy());
        out.addAll(enchantBooks(stack));
        return out;
    }

    /**
     * 物品上的附魔 → 附魔书，一条附魔一本（等级不变）。
     * 没有附魔返回空表。这一份结果界面与服务端共用，保证预览与实际发放一致。
     */
    public static List<ItemStack> enchantBooks(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) return List.of();
        Map<Enchantment, Integer> enchantments = EnchantmentHelper.getEnchantments(stack);
        if (enchantments.isEmpty()) return List.of();
        List<ItemStack> books = new ArrayList<>(enchantments.size());
        for (Map.Entry<Enchantment, Integer> entry : enchantments.entrySet()) {
            if (entry.getKey() == null || entry.getValue() <= 0) continue;
            books.add(EnchantedBookItem.createForEnchantment(
                    new EnchantmentInstance(entry.getKey(), entry.getValue())));
        }
        return books;
    }

    // ======================== 按配方反推 ========================

    /**
     * 取（必要时重建）全表索引。
     * <p>
     * 用 {@code RecipeManager#byName} 的<b>引用</b>判断配方表是否换过：数据包重载时
     * 那张表会被整体替换，因此引用一变就重建，O(1) 且不会读到过期结果。
     * 万一 Mixin 没生效（理论上不会），退化成不缓存、每次重算，功能仍然可用。
     */
    private static Map<Item, List<Option>> mapping(Level level) {
        RecipeManager manager = level.getRecipeManager();
        if (manager instanceof RecipeManagerAccessor accessor) {
            Map<ResourceLocation, Recipe<?>> source = accessor.infinitestats$byName();
            Mapping cached = MAPPINGS.get(manager);
            if (cached != null && cached.source() == source) return cached.byItem();
            Map<Item, List<Option>> byItem = build(level, source.values());
            MAPPINGS.put(manager, new Mapping(source, byItem));
            return byItem;
        }
        return build(level, manager.getRecipes());
    }

    /** 扫一遍全部配方，按产物物品分组；单条配方读不出产物 / 原料时跳过。 */
    private static Map<Item, List<Option>> build(Level level, Collection<? extends Recipe<?>> recipes) {
        RegistryAccess registries = level.registryAccess();
        Map<Item, List<Option>> raw = new HashMap<>();
        for (Recipe<?> recipe : recipes) {
            try {
                index(recipe, registries, raw);
            } catch (RuntimeException ignored) {
                // 模组配方取产物 / 原料时可能依赖容器或世界数据，读不出来就当下这一条不存在
            }
        }

        Map<Item, List<Option>> byItem = new HashMap<>(raw.size());
        for (Map.Entry<Item, List<Option>> entry : raw.entrySet()) {
            byItem.put(entry.getKey(), ordered(entry.getValue()));
        }
        return Map.copyOf(byItem);
    }

    /** 单条配方：产物对得上、原料算得出来，就记到对应产物物品名下。 */
    private static void index(Recipe<?> recipe, RegistryAccess registries, Map<Item, List<Option>> into) {
        // 特殊配方（染色、烟花、地图复制、修复等）没有固定原料，跳过
        if (recipe.isSpecial() || recipe.isIncomplete()) return;
        ItemStack result = recipe.getResultItem(registries);
        if (result.isEmpty()) return;

        List<Ingredient> ingredients = ingredientsOf(recipe);
        if (ingredients.isEmpty()) return;
        List<ItemStack> materials = materials(ingredients, Math.max(1, result.getCount()), result.getItem());
        if (materials.isEmpty()) return;

        into.computeIfAbsent(result.getItem(), key -> new ArrayList<>())
                .add(new Option(recipe.getId(), List.copyOf(materials), slots(ingredients)));
    }

    /**
     * 同一件物品的候选方案：原料完全相同的重复配方只留一条，
     * 再按「材料合计件数从多到少 → 原料格数从多到少 → 配方 id 字典序」排序。
     */
    private static List<Option> ordered(List<Option> candidates) {
        Map<String, Option> unique = new LinkedHashMap<>();
        for (Option option : candidates) {
            unique.putIfAbsent(signature(option.materials()), option);
        }
        List<Option> options = new ArrayList<>(unique.values());
        options.sort((a, b) -> {
            if (a.total() != b.total()) return Integer.compare(b.total(), a.total());
            if (a.slots() != b.slots()) return Integer.compare(b.slots(), a.slots());
            return a.id().compareTo(b.id());
        });
        return List.copyOf(options);
    }

    /**
     * 取一条配方的原料格。锻造台配方在 1.20.1 里没有实现 {@code getIngredients()}（默认返回空），
     * 只能通过 {@link SmithingTransformRecipeAccessor} 读出模板 / 底座 / 添加物。
     */
    private static List<Ingredient> ingredientsOf(Recipe<?> recipe) {
        if (recipe instanceof SmithingTransformRecipeAccessor smithing) {
            return List.of(smithing.infinitestats$template(),
                    smithing.infinitestats$base(),
                    smithing.infinitestats$addition());
        }
        return recipe.getIngredients();
    }

    /** 原料签名（物品 + 件数，按 id 排序），用来去掉原料完全相同的重复配方。 */
    private static String signature(List<ItemStack> materials) {
        List<String> parts = new ArrayList<>(materials.size());
        for (ItemStack stack : materials) {
            parts.add(BuiltInRegistries.ITEM.getKey(stack.getItem()) + "=" + stack.getCount());
        }
        parts.sort(String::compareTo);
        return String.join(",", parts);
    }

    private static int slots(List<Ingredient> ingredients) {
        int slots = 0;
        for (Ingredient ingredient : ingredients) {
            if (ingredient.getItems().length > 0) slots++;
        }
        return slots;
    }

    /** 按某一条配方反推单件成品的材料，算不出东西时返回空表。 */
    private static List<ItemStack> materials(List<Ingredient> ingredients, int resultCount, Item target) {
        // 同一原料可能出现在多个格子里（例如 3 个铁锭分占三格），先按物品合并
        Map<Item, Integer> totals = new LinkedHashMap<>();
        for (Ingredient ingredient : ingredients) {
            ItemStack[] options = ingredient.getItems();
            if (options.length == 0) continue;
            Item material = options[0].getItem();
            if (material == target) continue; // 配方拿成品当原料时不返还自己，避免自循环
            totals.merge(material, 1, Integer::sum);
        }

        List<ItemStack> out = new ArrayList<>(totals.size());
        for (Map.Entry<Item, Integer> entry : totals.entrySet()) {
            // 配方一次产 resultCount 件，按单件摊分；产 1 件时就是配方原料原样返还
            int count = entry.getValue() / resultCount;
            if (count <= 0) continue;
            out.add(new ItemStack(entry.getKey(), count));
        }
        return out;
    }
}
