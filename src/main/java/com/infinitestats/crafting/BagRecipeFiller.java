package com.infinitestats.crafting;

import com.infinitestats.bag.ItemBag;
import com.infinitestats.bag.ItemBagActions;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AbstractFurnaceMenu;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.StonecutterMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.ShapedRecipe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 「一键转移配方」的公共实现：把配方还原成「哪一格放什么」，再从物品栏 + 无尽背包取料。
 *
 * <h2>支持的面板</h2>
 * <ul>
 *   <li><b>网格</b>：原版工作台 3×3、玩家物品栏 2×2 —— 按配方图案逐格摆；</li>
 *   <li><b>单格输入</b>：熔炉 / 高炉 / 烟熏炉、切石机 —— 只往输入槽放 1 个材料，
 *       燃料与产出槽不碰。</li>
 * </ul>
 * 铁砧 / 锻造台 / 酿造台没有「按配方摆材料」这回事（提交流程完全不同），不在范围内。
 *
 * <h2>为什么清单在服务端算</h2>
 * 客户端只有无尽背包的<b>副本</b>，扣不了料。所以客户端只把<b>配方 id</b> 发过来，
 * 服务端用原版配方表还原位置，再统一扣料、摆放 —— 每个材料放哪一格由原版
 * {@link ShapedRecipe#getWidth()}/{@code getHeight()} 决定，不受任何查看器版本影响。
 *
 * <p>材料不够时一律不动，保证「按钮亮着就一定摆得出来，摆不出来就一点都没扣」。
 */
public final class BagRecipeFiller {

    /** 工作台网格：3×3，菜单槽位 1..9（0 是成品槽）。 */
    public static final int GRID = 3;
    public static final int GRID_SLOTS = GRID * GRID;

    private BagRecipeFiller() {
    }

    // ======================== 面板形态 ========================

    /** 网格菜单的 [宽, 高, 首个格子槽位]，不是网格菜单返回 null。 */
    private static int[] gridSpec(AbstractContainerMenu menu) {
        if (menu instanceof CraftingMenu) return new int[]{3, 3, 1};
        if (menu instanceof InventoryMenu) return new int[]{2, 2, 1};
        return null;
    }

    /** 单格输入菜单（熔炉类 / 切石机）的输入槽下标；不是这类菜单返回 -1。 */
    private static int singleInputSlot(AbstractContainerMenu menu) {
        if (menu instanceof AbstractFurnaceMenu || menu instanceof StonecutterMenu) return 0;
        return -1;
    }

    /**
     * 是不是「单材料」配方（熔炉类 / 切石机）。
     * <p>
     * 不按具体的 {@code SmeltingRecipe} / {@code StonecutterRecipe} 类判断：那两个类在不同
     * 版本 / 映射下名字会变（JEI 的配方类型就写成了 {@code StonecutterRecipe}），
     * 而「不是合成配方、材料恰好一个」这个口径是稳定的。
     */
    private static boolean isSingleInputRecipe(Recipe<?> recipe) {
        if (recipe == null || recipe instanceof CraftingRecipe) return false;
        return recipe.getIngredients().size() == 1;
    }

    /** 这个面板能不能接这类配方（客户端选按钮、服务端执行都用同一套判断）。 */
    public static boolean accepts(AbstractContainerMenu menu, Recipe<?> recipe) {
        if (menu == null || recipe == null) return false;
        if (recipe instanceof CraftingRecipe) return gridSpec(menu) != null;
        return isSingleInputRecipe(recipe) && singleInputSlot(menu) >= 0;
    }

    // ======================== 配方 → 每格放什么 ========================

    /**
     * 「每格放什么」：索引 = 网格位置（行优先），空槽是 {@link ItemStack#EMPTY}。
     *
     * @return 无法处理（不是合成配方 / 尺寸放不下 / 没有材料）时返回 null
     */
    public static List<ItemStack> plan(RecipeManager manager, ResourceLocation recipeId,
                                       int gridW, int gridH) {
        if (manager == null || recipeId == null) return null;
        return planOf(manager.byKey(recipeId).orElse(null), gridW, gridH);
    }

    private static List<ItemStack> planOf(Recipe<?> recipe, int gridW, int gridH) {
        if (!(recipe instanceof CraftingRecipe crafting)) return null;

        int cells = gridW * gridH;
        if (crafting instanceof ShapedRecipe shaped) {
            int w = shaped.getWidth();
            int h = shaped.getHeight();
            if (w <= 0 || h <= 0 || w > gridW || h > gridH) return null;
            List<Ingredient> ingredients = shaped.getIngredients();
            List<ItemStack> out = blank(cells);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int index = y * w + x;
                    if (index >= ingredients.size()) continue;
                    ItemStack stack = firstOf(ingredients.get(index));
                    if (stack.isEmpty()) continue;
                    // 原版匹配允许图案贴左上角摆放，所以按行优先铺到 0,0 起
                    out.set(y * gridW + x, stack);
                }
            }
            return out;
        }

        List<Ingredient> ingredients = crafting.getIngredients();
        if (ingredients.isEmpty() || ingredients.size() > cells) return null;
        List<ItemStack> out = blank(cells);
        for (int i = 0; i < ingredients.size(); i++) {
            ItemStack stack = firstOf(ingredients.get(i));
            if (!stack.isEmpty()) out.set(i, stack);
        }
        return out;
    }

    // ======================== 可用材料池 ========================

    /**
     * 收集一份「可用材料池」：物品栏 + 副手 + 指定菜单槽位里的现有物品 + {@code extra}。
     * <p>
     * 客户端传无尽背包的本地缓存，服务端传背包快照；网格里的也算上，因为真正摆料前
     * 会先把网格清空还回身上 —— 这两个动作合起来是守恒的。
     */
    public static List<ItemStack> collectPool(Player player, AbstractContainerMenu menu,
                                              int firstMenuSlot, int cells,
                                              List<ItemStack> extra) {
        List<ItemStack> pool = new ArrayList<>();
        if (player != null) {
            Inventory inv = player.getInventory();
            for (ItemStack stack : inv.items) {
                if (!stack.isEmpty()) pool.add(stack.copy());
            }
            for (ItemStack stack : inv.offhand) {
                if (!stack.isEmpty()) pool.add(stack.copy());
            }
        }
        if (menu != null && firstMenuSlot >= 0) {
            int end = Math.min(menu.slots.size(), firstMenuSlot + cells);
            for (int i = firstMenuSlot; i < end; i++) {
                ItemStack stack = menu.getSlot(i).getItem();
                if (!stack.isEmpty()) pool.add(stack.copy());
            }
        }
        if (extra != null) {
            for (ItemStack stack : extra) {
                if (stack != null && !stack.isEmpty()) pool.add(stack.copy());
            }
        }
        return pool;
    }

    /** 池子够不够覆盖整个 plan（会就地扣减池子里每份副本的数量）。 */
    public static boolean available(List<ItemStack> pool, List<ItemStack> plan) {
        if (pool == null || plan == null) return false;
        for (ItemStack need : plan) {
            if (need.isEmpty()) continue;
            int want = need.getCount();
            for (ItemStack poolStack : pool) {
                if (want <= 0) break;
                if (!ItemStack.isSameItemSameTags(poolStack, need)) continue;
                int take = Math.min(want, poolStack.getCount());
                poolStack.shrink(take);
                want -= take;
            }
            if (want > 0) return false;
        }
        return true;
    }

    /**
     * 客户端预判「这个配方用现有材料能不能转移」——与服务端口径一致。
     *
     * @param extra 无尽背包的本地缓存（物品栏之外的额外来源）
     */
    public static boolean canFill(Player player, AbstractContainerMenu menu, Recipe<?> recipe,
                                  List<ItemStack> extra) {
        if (player == null || menu == null || recipe == null) return false;

        if (recipe instanceof CraftingRecipe) {
            int[] spec = gridSpec(menu);
            if (spec == null) return false;
            List<ItemStack> plan = planOf(recipe, spec[0], spec[1]);
            if (plan == null) return false;
            List<ItemStack> pool = collectPool(player, menu, spec[2], spec[0] * spec[1], extra);
            return available(pool, plan);
        }

        if (isSingleInputRecipe(recipe)) {
            if (singleInputSlot(menu) < 0) return false;
            Ingredient input = firstIngredient(recipe);
            if (input.isEmpty()) return false;
            return hasIngredient(player, menu, input, extra);
        }
        return false;
    }

    // ======================== 服务端执行 ========================

    /**
     * 服务端执行一次转移。
     *
     * @return 实际放入的格数；0 表示没做任何改动
     */
    public static int fill(ServerPlayer player, ResourceLocation recipeId) {
        if (player == null || recipeId == null || player.server == null) return 0;
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == null) return 0;
        Recipe<?> recipe = player.server.getRecipeManager().byKey(recipeId).orElse(null);
        if (recipe == null) return 0;

        if (recipe instanceof CraftingRecipe) return fillGrid(player, menu, recipe);
        if (isSingleInputRecipe(recipe)) return fillSingle(player, menu, recipe);
        return 0;
    }

    private static int fillGrid(ServerPlayer player, AbstractContainerMenu menu, Recipe<?> recipe) {
        int[] spec = gridSpec(menu);
        if (spec == null) return 0;
        int w = spec[0], h = spec[1], first = spec[2];
        int cells = w * h;

        List<ItemStack> plan = planOf(recipe, w, h);
        if (plan == null) return 0;

        Inventory inv = player.getInventory();
        ItemBag bag = ItemBagActions.bagOf(player);

        // 先算够不够：不够就一点都别动，避免「扣了一半卡住」
        List<ItemStack> pool = collectPool(player, menu, first, cells,
                bag == null ? List.of() : bag.snapshot());
        if (!available(pool, plan)) return 0;

        // 网格里已有的东西先还回身上（放不下再进背包），否则材料会叠在格子里丢掉
        for (int i = 0; i < cells; i++) {
            Slot slot = menu.getSlot(first + i);
            ItemStack current = slot.getItem();
            if (current.isEmpty()) continue;
            ItemStack rest = current.copy();
            inv.add(rest);
            if (!rest.isEmpty() && bag != null) bag.insert(rest);
            slot.set(ItemStack.EMPTY);
            slot.setChanged();
        }

        boolean[] fromBag = new boolean[1];
        int placed = 0;
        for (int i = 0; i < plan.size(); i++) {
            ItemStack need = plan.get(i);
            if (need.isEmpty()) continue;
            ItemStack got = takeOneStack(player, need, fromBag);
            if (got.isEmpty()) continue;
            Slot slot = menu.getSlot(first + i);
            slot.set(got);
            slot.setChanged();
            placed++;
        }

        if (placed > 0) {
            inv.setChanged();
            menu.broadcastChanges();
            // 只有真的动过背包才回推，避免每次摆料都白发一整包
            if (fromBag[0]) ItemBagActions.sync(player);
        }
        return placed;
    }

    /** 熔炉类 / 切石机：只往输入槽放 1 个材料。 */
    private static int fillSingle(ServerPlayer player, AbstractContainerMenu menu, Recipe<?> recipe) {
        int inputSlot = singleInputSlot(menu);
        if (inputSlot < 0) return 0;
        Ingredient ingredient = firstIngredient(recipe);
        if (ingredient.isEmpty()) return 0;

        Slot input = menu.getSlot(inputSlot);
        ItemStack current = input.getItem();
        // 输入槽已经是这个材料：当作已完成，不重复扣
        if (!current.isEmpty() && ingredient.test(current)) return 1;
        // 输入槽被别的物品占着：不覆盖，避免吞东西
        if (!current.isEmpty()) return 0;

        Inventory inv = player.getInventory();
        ItemBag bag = ItemBagActions.bagOf(player);
        boolean[] fromBag = new boolean[1];
        ItemStack got = takeOneIngredient(player, ingredient, bag, fromBag);
        if (got.isEmpty()) return 0;

        input.set(got);
        input.setChanged();
        inv.setChanged();
        menu.broadcastChanges();
        if (fromBag[0]) ItemBagActions.sync(player);
        return 1;
    }

    // ======================== 内部 ========================

    private static List<ItemStack> blank(int cells) {
        return new ArrayList<>(Collections.nCopies(cells, ItemStack.EMPTY));
    }

    private static ItemStack firstOf(Ingredient ingredient) {
        if (ingredient == null || ingredient.isEmpty()) return ItemStack.EMPTY;
        ItemStack[] items = ingredient.getItems();
        if (items.length == 0) return ItemStack.EMPTY;
        return items[0].copyWithCount(1);
    }

    private static Ingredient firstIngredient(Recipe<?> recipe) {
        List<Ingredient> ingredients = recipe.getIngredients();
        if (ingredients.isEmpty()) return Ingredient.EMPTY;
        Ingredient first = ingredients.get(0);
        return first == null ? Ingredient.EMPTY : first;
    }

    /** 输入槽或身上（含背包缓存）有没有这个材料。 */
    private static boolean hasIngredient(Player player, AbstractContainerMenu menu,
                                         Ingredient ingredient, List<ItemStack> extra) {
        int inputSlot = singleInputSlot(menu);
        if (inputSlot >= 0) {
            ItemStack current = menu.getSlot(inputSlot).getItem();
            if (!current.isEmpty() && ingredient.test(current)) return true;
        }
        Inventory inv = player.getInventory();
        for (ItemStack stack : inv.items) {
            if (!stack.isEmpty() && ingredient.test(stack)) return true;
        }
        for (ItemStack stack : inv.offhand) {
            if (!stack.isEmpty() && ingredient.test(stack)) return true;
        }
        if (extra != null) {
            for (ItemStack stack : extra) {
                if (stack != null && !stack.isEmpty() && ingredient.test(stack)) return true;
            }
        }
        return false;
    }

    /** 按「物品栏 → 副手 → 无尽背包」的顺序取 1 个（同物品同 NBT）。 */
    private static ItemStack takeOneStack(ServerPlayer player, ItemStack template, boolean[] fromBag) {
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack stack = inv.items.get(i);
            if (stack.isEmpty() || !ItemStack.isSameItemSameTags(stack, template)) continue;
            return shrinkOne(inv, i);
        }
        for (int i = 0; i < inv.offhand.size(); i++) {
            ItemStack stack = inv.offhand.get(i);
            if (stack.isEmpty() || !ItemStack.isSameItemSameTags(stack, template)) continue;
            ItemStack one = stack.copyWithCount(1);
            stack.shrink(1);
            return one;
        }
        ItemBag bag = ItemBagActions.bagOf(player);
        if (bag != null) {
            ItemStack got = bag.extract(template, 1);
            if (!got.isEmpty()) fromBag[0] = true;
            return got;
        }
        return ItemStack.EMPTY;
    }

    /** 按配方材料（可能是标签 / 多个候选）取 1 个。 */
    private static ItemStack takeOneIngredient(ServerPlayer player, Ingredient ingredient,
                                               ItemBag bag, boolean[] fromBag) {
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack stack = inv.items.get(i);
            if (stack.isEmpty() || !ingredient.test(stack)) continue;
            return shrinkOne(inv, i);
        }
        for (int i = 0; i < inv.offhand.size(); i++) {
            ItemStack stack = inv.offhand.get(i);
            if (stack.isEmpty() || !ingredient.test(stack)) continue;
            ItemStack one = stack.copyWithCount(1);
            stack.shrink(1);
            return one;
        }
        if (bag != null) {
            for (ItemStack proto : bag.snapshot()) {
                if (proto.isEmpty() || !ingredient.test(proto)) continue;
                ItemStack got = bag.extract(proto, 1);
                if (!got.isEmpty()) {
                    fromBag[0] = true;
                    return got;
                }
            }
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack shrinkOne(Inventory inv, int index) {
        ItemStack stack = inv.items.get(index);
        ItemStack one = stack.copyWithCount(1);
        stack.shrink(1);
        if (stack.isEmpty()) inv.items.set(index, ItemStack.EMPTY);
        return one;
    }
}
