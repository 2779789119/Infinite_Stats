package com.infinitestats.util;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.common.CreativeModeTabRegistry;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

/**
 * 多级排序，排序键对齐精致存储与超越维度的完整集合：
 *
 * <ul>
 *   <li><b>名称</b>（RS NameGridSorter / BD NAME）</li>
 *   <li><b>数量</b>（RS QuantityGridSorter / BD QUANTITY）</li>
 *   <li><b>模组</b>（BD MODID）</li>
 *   <li><b>物品 ID</b>（RS IdGridSorter，注册表数字序号）</li>
 *   <li><b>创造模式标签页顺序</b>（BD CREATIVE_TAB：先按标签页、再按页内顺序）</li>
 *   <li><b>最大堆叠数</b>（BD MAX_STACK）</li>
 *   <li><b>存入时间</b>（BD INSERTED_TIME）</li>
 *   <li><b>修改时间</b>（BD MODIFIED_TIME / RS LastModifiedGridSorter）</li>
 * </ul>
 *
 * <p>排序模式打包成一个 int，方便直接塞进现有的 {@code ItemBagActionPacket}
 * （服务端的过滤与排序都靠它，不需要新增网络字段）：
 *
 * <pre>
 *   bits 0-3   主排序键：0 名称 / 1 数量 / 2 模组 / 3 ID / 4 创造栏 / 5 堆叠上限 / 6 存入 / 7 修改
 *   bit  4     主排序方向：1 = 降序
 *   bits 5-8   次排序键：含义同上
 *   bit  9     次排序方向
 *   bits 10-13 分类：{@link ItemCategory}
 * </pre>
 *
 * <p>方向只作用于对应那一级；次排序始终按「主键相同再比」的顺序追加。
 * 名称/ID 排序在完全相同时也用名称兜底，保证顺序稳定。
 */
public final class ItemSort {

    public static final int KEY_NAME = 0;
    public static final int KEY_COUNT = 1;
    public static final int KEY_MOD = 2;
    public static final int KEY_ID = 3;
    public static final int KEY_CREATIVE = 4;
    public static final int KEY_MAX_STACK = 5;
    public static final int KEY_INSERTED = 6;
    public static final int KEY_MODIFIED = 7;
    /** 排序键总数（不含「无」）。 */
    public static final int KEY_TOTAL = 8;
    /** 次排序可以为空（只有主排序）。 */
    public static final int KEY_NONE = 15;

    private static final int PRIMARY_MASK = 0xF;
    private static final int PRIMARY_DESC = 1 << 4;
    private static final int SECONDARY_SHIFT = 5;
    private static final int SECONDARY_MASK = 0xF;
    private static final int SECONDARY_DESC = 1 << 9;
    private static final int CATEGORY_SHIFT = 10;
    private static final int CATEGORY_MASK = 0xF;

    /** 默认：名称升序，同名的按数量降序（即「先按名字，再按堆叠数」）。 */
    public static final int DEFAULT = encode(KEY_NAME, false, KEY_COUNT, true, ItemCategory.ALL);

    private static final Comparator<ItemStack> BY_NAME = Comparator.comparing(
            (ItemStack s) -> s.getHoverName().getString(), String.CASE_INSENSITIVE_ORDER);

    /** 没有时间数据时全部按 0 处理（排序退化为名称兜底）。 */
    public static final TimeSource NO_TIMES = new TimeSource() {
        @Override
        public long inserted(ItemStack stack) {
            return 0;
        }

        @Override
        public long modified(ItemStack stack) {
            return 0;
        }
    };

    /** 创造模式标签页顺序缓存：物品 → tab * 100000 + 页内序号。 */
    private static Map<Item, Integer> creativeRank;

    private ItemSort() {
    }

    /** 时间来源：背包/网络各自维护，服务端与客户端分别提供。 */
    public interface TimeSource {
        long inserted(ItemStack stack);

        long modified(ItemStack stack);
    }

    public static int encode(int primary, boolean desc, int secondary, boolean secDesc, int category) {
        return (primary & PRIMARY_MASK)
                | (desc ? PRIMARY_DESC : 0)
                | ((secondary & SECONDARY_MASK) << SECONDARY_SHIFT)
                | (secDesc ? SECONDARY_DESC : 0)
                | ((category & CATEGORY_MASK) << CATEGORY_SHIFT);
    }

    public static int primary(int mode) {
        return mode & PRIMARY_MASK;
    }

    public static boolean primaryDesc(int mode) {
        return (mode & PRIMARY_DESC) != 0;
    }

    public static int secondary(int mode) {
        return (mode >> SECONDARY_SHIFT) & SECONDARY_MASK;
    }

    public static boolean secondaryDesc(int mode) {
        return (mode & SECONDARY_DESC) != 0;
    }

    public static int category(int mode) {
        return (mode >> CATEGORY_SHIFT) & CATEGORY_MASK;
    }

    public static int withCategory(int mode, int category) {
        return (mode & ~(CATEGORY_MASK << CATEGORY_SHIFT))
                | ((category & CATEGORY_MASK) << CATEGORY_SHIFT);
    }

    /** 主排序键循环到下一个；<b>次排序保持不变</b>（用户调过一次就不用再调）。 */
    public static int nextPrimary(int mode) {
        int next = (primary(mode) + 1) % KEY_TOTAL;
        return encode(next, false, secondary(mode), secondaryDesc(mode), category(mode));
    }

    /** 次排序键循环：名称 → 数量 → 模组 → ID → 创造栏 → 堆叠上限 → 存入 → 修改 → 无。 */
    public static int nextSecondary(int mode) {
        int current = secondary(mode);
        int next;
        if (current >= KEY_NONE || current < 0) {
            next = KEY_NAME;
        } else {
            next = current + 1;
            if (next >= KEY_TOTAL) next = KEY_NONE;
        }
        return encode(primary(mode), primaryDesc(mode), next, secondaryDesc(mode), category(mode));
    }

    /** 只翻转主排序方向，次排序保持不变。 */
    public static int togglePrimaryDirection(int mode) {
        return encode(primary(mode), !primaryDesc(mode),
                secondary(mode), secondaryDesc(mode), category(mode));
    }

    /** 只翻转次排序方向。 */
    public static int toggleSecondaryDirection(int mode) {
        return encode(primary(mode), primaryDesc(mode),
                secondary(mode), !secondaryDesc(mode), category(mode));
    }

    public static Comparator<ItemStack> comparator(int mode) {
        return comparator(mode, NO_TIMES);
    }

    public static Comparator<ItemStack> comparator(int mode, TimeSource times) {
        Comparator<ItemStack> primary = keyComparator(primary(mode), times);
        if (primaryDesc(mode)) primary = primary.reversed();
        Comparator<ItemStack> result = primary;
        int secondary = secondary(mode);
        if (secondary != KEY_NONE) {
            Comparator<ItemStack> secondaryCmp = keyComparator(secondary, times);
            if (secondaryDesc(mode)) secondaryCmp = secondaryCmp.reversed();
            result = result.thenComparing(secondaryCmp);
        }
        // 最后再用名称兜底，保证完全相同的排序键也有稳定顺序
        return result.thenComparing(BY_NAME);
    }

    public static String labelKey(int key) {
        return switch (key) {
            case KEY_COUNT -> "screen.infinitestats.bag.sort_key.count";
            case KEY_MOD -> "screen.infinitestats.bag.sort_key.mod";
            case KEY_ID -> "screen.infinitestats.bag.sort_key.id";
            case KEY_CREATIVE -> "screen.infinitestats.bag.sort_key.creative";
            case KEY_MAX_STACK -> "screen.infinitestats.bag.sort_key.max_stack";
            case KEY_INSERTED -> "screen.infinitestats.bag.sort_key.inserted";
            case KEY_MODIFIED -> "screen.infinitestats.bag.sort_key.modified";
            case KEY_NONE -> "screen.infinitestats.bag.sort_key.none";
            default -> "screen.infinitestats.bag.sort_key.name";
        };
    }

    public static String arrowKey(boolean desc) {
        return desc
                ? "screen.infinitestats.bag.sort_arrow.desc"
                : "screen.infinitestats.bag.sort_arrow.asc";
    }

    private static Comparator<ItemStack> keyComparator(int key, TimeSource times) {
        return switch (key) {
            case KEY_COUNT -> Comparator.comparingInt(ItemStack::getCount);
            case KEY_MOD -> Comparator.comparing(ItemSearch::namespaceOf, String.CASE_INSENSITIVE_ORDER);
            // RS 的 IdGridSorter 用的是注册表数字序号，这里保持一致
            case KEY_ID -> Comparator.comparingInt(s -> Item.getId(s.getItem()));
            case KEY_CREATIVE -> Comparator.comparingInt(s -> creativeRank(s.getItem()));
            case KEY_MAX_STACK -> Comparator.comparingInt(ItemStack::getMaxStackSize);
            case KEY_INSERTED -> Comparator.comparingLong(times::inserted);
            case KEY_MODIFIED -> Comparator.comparingLong(times::modified);
            default -> BY_NAME;
        };
    }

    /**
     * 创造模式标签页顺序（BD 的 CREATIVE_TAB）：先按标签页注册/排序顺序，再按页内物品顺序。
     * 服务端构建不出标签页内容时返回 {@link Integer#MAX_VALUE}，排序会自然退化为名称兜底。
     */
    private static int creativeRank(Item item) {
        Map<Item, Integer> rank = creativeRank();
        return rank.getOrDefault(item, Integer.MAX_VALUE);
    }

    private static synchronized Map<Item, Integer> creativeRank() {
        if (creativeRank != null) return creativeRank;
        Map<Item, Integer> map = new HashMap<>();
        try {
            int tabOrder = 0;
            for (CreativeModeTab tab : CreativeModeTabRegistry.getSortedCreativeModeTabs()) {
                if (tab.getType() != CreativeModeTab.Type.CATEGORY) continue;
                int itemOrder = 0;
                for (ItemStack stack : tab.getDisplayItems()) {
                    if (stack == null || stack.isEmpty()) continue;
                    map.putIfAbsent(stack.getItem(), tabOrder * 100_000 + itemOrder);
                    itemOrder++;
                }
                tabOrder++;
            }
        } catch (Throwable ignored) {
            // 服务端没有构建标签页内容 / 极端构建下 API 缺失：退化为无顺序
        }
        creativeRank = map;
        return map;
    }
}
