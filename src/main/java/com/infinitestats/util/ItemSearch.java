package com.infinitestats.util;

import com.infinitestats.compat.PinyinSearchBridge;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.neoforged.fml.ModList;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Locale;

/**
 * 存储终端风格的物品搜索语法（参考精致存储的 GridFilterParser 与超越维度的
 * ClientNetStorageSearchHelper）：
 *
 * <ul>
 *   <li>空格分隔的多个项按 <b>与</b> 合并；项内用 {@code |} 分隔的部分按 <b>或</b> 合并；</li>
 *   <li>{@code -} 前缀取反，如 {@code -@create} 排除某模组；</li>
 *   <li>双引号包裹的短语不按空格切分，反斜杠转义下一个字符；</li>
 *   <li>普通词 → 物品显示名（支持拼音）或注册名包含；</li>
 *   <li>{@code @模组} → 命名空间或模组显示名包含；</li>
 *   <li>{@code #标签} → 先按完整标签 ID 精确匹配，再按标签路径包含（{@code #coals}）；</li>
 *   <li>{@code $提示} → 物品提示文字（tooltip）包含；</li>
 *   <li>{@code %} 耐久：单独使用表示「有耐久度」，也可写 {@code %<50}、{@code %>=90}；</li>
 *   <li>{@code &} 额外数据：单独使用表示「带 NBT」，也可按 NBT 键名包含匹配（{@code &enchant}）。</li>
 * </ul>
 *
 * <p>客户端与服务端共用同一套判定：网络标签页的过滤在服务端做（只回传匹配结果），
 * 如果两边规则不一致，就会出现「客户端筛掉了、服务端又发回来」的闪烁。
 * 其中 {@code $} 依赖物品提示文字，多人环境下服务端语言与客户端不同可能略有差异，
 * 但只会表现为「少显示」而不会来回闪。
 */
public final class ItemSearch {

    private ItemSearch() {
    }

    /** 最近一次解析结果（每帧要对几十上百个物品匹配，避免反复解析同一个搜索式）。 */
    private static final ThreadLocal<Parsed> LAST_PARSED = ThreadLocal.withInitial(() -> Parsed.EMPTY);

    public static boolean matches(ItemStack stack, String query) {
        if (stack == null || stack.isEmpty()) return false;
        if (query == null) return true;
        String trimmed = query.trim();
        if (trimmed.isEmpty()) return true;

        Parsed parsed = LAST_PARSED.get();
        if (!parsed.text.equals(trimmed)) {
            parsed = Parsed.parse(trimmed);
            LAST_PARSED.set(parsed);
        }
        return parsed.matches(stack);
    }

    /** 物品所属模组的命名空间（tooltip 里显示来源用）。 */
    public static String namespaceOf(ItemStack stack) {
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return id == null ? "" : id.getNamespace();
    }

    /** 模组显示名；查不到时退回命名空间。 */
    public static String modNameOf(ItemStack stack) {
        String namespace = namespaceOf(stack);
        return ModList.get().getModContainerById(namespace)
                .map(container -> container.getModInfo().getDisplayName())
                .orElse(namespace);
    }

    // ------------------------------------------------------------------
    // 解析结果
    // ------------------------------------------------------------------

    /** 解析好的搜索式：外层是「与」，内层是「或」。 */
    private static final class Parsed {
        static final Parsed EMPTY = new Parsed("", List.of());

        final String text;
        final List<List<Token>> terms;

        private Parsed(String text, List<List<Token>> terms) {
            this.text = text;
            this.terms = terms;
        }

        boolean isEmpty() {
            return terms.isEmpty();
        }

        boolean matches(ItemStack stack) {
            if (isEmpty()) return true;
            for (List<Token> term : terms) {
                boolean any = false;
                for (Token token : term) {
                    if (token.matches(stack)) {
                        any = true;
                        break;
                    }
                }
                if (!any) return false;
            }
            return true;
        }

        static Parsed parse(String text) {
            List<List<Token>> terms = new ArrayList<>();
            StringBuilder current = new StringBuilder();
            // current 中被反斜杠转义的位置：这些字符不再当作 |、- 或前缀
            BitSet escaped = new BitSet();
            boolean inQuotes = false;
            boolean escaping = false;

            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (escaping) {
                    escaped.set(current.length());
                    current.append(c);
                    escaping = false;
                    continue;
                }
                if (c == '\\') {
                    escaping = true;
                    continue;
                }
                // 引号本身不加入内容，只切换「空格是否算分隔符」
                if (c == '"') {
                    inQuotes = !inQuotes;
                    continue;
                }
                if (Character.isWhitespace(c) && !inQuotes) {
                    addTerm(terms, current, escaped);
                    continue;
                }
                current.append(c);
            }
            if (escaping) {
                escaped.set(current.length());
                current.append('\\');
            }
            addTerm(terms, current, escaped);
            return terms.isEmpty() ? EMPTY : new Parsed(text, List.copyOf(terms));
        }

        /** 把 current 按未转义的 | 拆成或分支，然后清空。 */
        private static void addTerm(List<List<Token>> terms, StringBuilder current, BitSet escaped) {
            if (current.isEmpty()) return;
            List<Token> parts = new ArrayList<>();
            int start = 0;
            for (int i = 0; i <= current.length(); i++) {
                if (i < current.length() && (current.charAt(i) != '|' || escaped.get(i))) continue;
                if (i > start) parts.add(Token.of(current, escaped, start, i));
                start = i + 1;
            }
            if (!parts.isEmpty()) terms.add(List.copyOf(parts));
            current.setLength(0);
            escaped.clear();
        }
    }

    /** 一个或分支：可带 - 取反，再由 @ # $ % & 选择匹配范围，没有前缀时匹配名称。 */
    private record Token(boolean negated, char prefix, String needle) {

        private static final char NAME = 0;
        private static final String PREFIXES = "@#$%&";

        static Token of(CharSequence text, BitSet escaped, int start, int end) {
            boolean negated = text.charAt(start) == '-' && !escaped.get(start);
            if (negated) start++;
            // 只有一个 "-"：按空条件处理，不产生实际过滤
            if (start >= end) return new Token(false, NAME, "");
            char prefix = NAME;
            if (PREFIXES.indexOf(text.charAt(start)) >= 0 && !escaped.get(start)) {
                prefix = text.charAt(start++);
            }
            return new Token(negated, prefix, text.subSequence(start, end).toString().toLowerCase(Locale.ROOT));
        }

        boolean matches(ItemStack stack) {
            boolean matched = switch (prefix) {
                case '@' -> needle.isEmpty() || matchesMod(stack, needle);
                case '#' -> needle.isEmpty() || matchesTag(stack, needle);
                case '$' -> needle.isEmpty() || matchesTooltip(stack, needle);
                case '%' -> matchesDurability(stack, needle);
                case '&' -> matchesNbt(stack, needle);
                default -> needle.isEmpty() || matchesText(stack, needle);
            };
            return negated != matched;
        }
    }

    // ------------------------------------------------------------------
    // 各前缀的匹配
    // ------------------------------------------------------------------

    private static boolean matchesMod(ItemStack stack, String needle) {
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (id == null) return false;
        if (id.getNamespace().toLowerCase(Locale.ROOT).contains(needle)) return true;
        // 模组显示名（中文名也能搜）
        return ModList.get().getModContainerById(id.getNamespace())
                .map(container -> container.getModInfo().getDisplayName().toLowerCase(Locale.ROOT))
                .map(name -> name.contains(needle))
                .orElse(false);
    }

    private static boolean matchesTag(ItemStack stack, String needle) {
        // 完整标签 ID 精确匹配优先（#minecraft:coals）
        if (needle.indexOf(':') > 0) {
            ResourceLocation tagId = ResourceLocation.tryParse(needle);
            if (tagId != null && stack.is(TagKey.create(Registries.ITEM, tagId))) return true;
        }
        // 再按标签路径包含（#coals）
        boolean[] found = {false};
        stack.getTags().forEach(tag -> {
            if (tag.location().toString().toLowerCase(Locale.ROOT).contains(needle)) found[0] = true;
        });
        return found[0];
    }

    private static boolean matchesTooltip(ItemStack stack, String needle) {
        for (Component line : stack.getTooltipLines(
                net.minecraft.world.item.Item.TooltipContext.EMPTY, null, TooltipFlag.Default.NORMAL)) {
            if (line.getString().toLowerCase(Locale.ROOT).contains(needle)) return true;
        }
        return false;
    }

    /** 耐久：单独 % 表示有耐久度，%<50 / %>=90 / %100 按剩余百分比比较。 */
    private static boolean matchesDurability(ItemStack stack, String spec) {
        if (!stack.isDamageableItem()) return false;
        int max = stack.getMaxDamage();
        if (max <= 0) return false;
        if (spec.isEmpty()) return true;

        int percent = (max - stack.getDamageValue()) * 100 / max;
        int digits = 0;
        while (digits < spec.length() && "<>=".indexOf(spec.charAt(digits)) >= 0) digits++;
        int value;
        try {
            value = Integer.parseInt(spec.substring(digits));
        } catch (NumberFormatException e) {
            return false;
        }
        return switch (spec.substring(0, digits)) {
            case "<" -> percent < value;
            case "<=" -> percent <= value;
            case ">" -> percent > value;
            case ">=" -> percent >= value;
            case "", "=" -> percent == value;
            default -> false;
        };
    }

    /** 额外数据：单独 & 表示带自定义组件，&enchant 按组件 id 包含（1.21 起 NBT 已并入组件）。 */
    private static boolean matchesNbt(ItemStack stack, String needle) {
        var patch = stack.getComponentsPatch();
        if (patch.isEmpty()) return false;
        if (needle.isEmpty()) return true;
        for (var entry : patch.entrySet()) {
            if (entry.getKey().toString().toLowerCase(Locale.ROOT).contains(needle)) return true;
        }
        return false;
    }

    private static boolean matchesText(ItemStack stack, String needle) {
        String name = stack.getHoverName().getString();
        if (PinyinSearchBridge.matches(name, needle)) return true;
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return id != null && id.toString().toLowerCase(Locale.ROOT).contains(needle);
    }
}
