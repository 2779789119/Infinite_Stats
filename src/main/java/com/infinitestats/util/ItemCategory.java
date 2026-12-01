package com.infinitestats.util;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ArrowItem;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.DiggerItem;
import net.minecraft.world.item.FishingRodItem;
import net.minecraft.world.item.FlintAndSteelItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ShearsItem;
import net.minecraft.world.item.ShieldItem;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.TridentItem;

import java.util.List;

/**
 * 物品分类（参考超越维度存储界面的分类标签）。
 *
 * <p>分类是<b>互斥</b>的：每个物品只归入一个类，判定顺序为
 * 战斗 → 工具 → 食物 → 方块 → 材料 → 其它。这样「按分类过滤」不会出现
 * 一把斧头同时出现在「工具」和「战斗」里，分类计数也能直接相加。
 *
 * <p>只在客户端做展示用，但服务端也会用同一套判定预过滤（网络标签页只回传
 * 匹配结果），所以两端必须完全一致。
 */
public final class ItemCategory {

    public static final int ALL = 0;
    public static final int BLOCK = 1;
    public static final int TOOL = 2;
    public static final int COMBAT = 3;
    public static final int FOOD = 4;
    public static final int MATERIAL = 5;
    public static final int MISC = 6;

    /** 分类标签数量（含「全部」）。 */
    public static final int COUNT = 7;

    private static final List<TagKey<Item>> MATERIAL_TAGS = List.of(
            tag("c", "ingots"),
            tag("c", "nuggets"),
            tag("c", "ores"),
            tag("c", "dusts"),
            tag("c", "gems"),
            tag("c", "raw_materials"),
            tag("c", "rods"),
            tag("c", "plates")
    );

    private ItemCategory() {
    }

    private static TagKey<Item> tag(String namespace, String path) {
        return TagKey.create(Registries.ITEM, ResourceLocation.fromNamespaceAndPath(namespace, path));
    }

    /** 物品所属分类（互斥）。 */
    public static int categoryOf(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return MISC;
        Item item = stack.getItem();
        if (isCombat(item)) return COMBAT;
        if (isTool(item)) return TOOL;
        if (stack.has(DataComponents.FOOD)) return FOOD;
        if (item instanceof BlockItem) return BLOCK;
        if (isMaterial(stack)) return MATERIAL;
        return MISC;
    }

    public static boolean matches(ItemStack stack, int category) {
        return category == ALL || categoryOf(stack) == category;
    }

    /** 分类标签的翻译键。 */
    public static String labelKey(int category) {
        return switch (category) {
            case BLOCK -> "screen.infinitestats.bag.category.block";
            case TOOL -> "screen.infinitestats.bag.category.tool";
            case COMBAT -> "screen.infinitestats.bag.category.combat";
            case FOOD -> "screen.infinitestats.bag.category.food";
            case MATERIAL -> "screen.infinitestats.bag.category.material";
            case MISC -> "screen.infinitestats.bag.category.misc";
            default -> "screen.infinitestats.bag.category.all";
        };
    }

    private static boolean isCombat(Item item) {
        return item instanceof SwordItem
                || item instanceof AxeItem
                || item instanceof BowItem
                || item instanceof CrossbowItem
                || item instanceof TridentItem
                || item instanceof ShieldItem
                || item instanceof ArmorItem
                || item instanceof ArrowItem;
    }

    private static boolean isTool(Item item) {
        return item instanceof DiggerItem
                || item instanceof ShearsItem
                || item instanceof FishingRodItem
                || item instanceof FlintAndSteelItem;
    }

    private static boolean isMaterial(ItemStack stack) {
        for (TagKey<Item> tag : MATERIAL_TAGS) {
            if (stack.is(tag)) return true;
        }
        return false;
    }
}
