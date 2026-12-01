package com.infinitestats.menu;

import com.infinitestats.InfiniteStats;
import com.infinitestats.crafting.PortableCraftingMenu;
import com.infinitestats.crafting.PortableInfuserMenu;
import com.infinitestats.furnace.FurnaceFuelBufferMenu;
import com.infinitestats.furnace.FurnaceOrePriorityMenu;
import com.infinitestats.furnace.FurnaceProductBufferMenu;
import com.infinitestats.furnace.PortableFurnaceMenu;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.inventory.MenuType;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * 本模组自建菜单（{@code MenuType}）的注册表。
 * <p>
 * 原本挂在 {@code com.infinitestats.emc} 包里，EMC 系统移除后独立出来 ——
 * 随身工作台 / 熔炉 / 附魔台这几个界面与 EMC 无关，不该跟着一起消失。
 */
public final class ModMenuTypes {

    public static final DeferredRegister<MenuType<?>> MENU_TYPES =
            DeferredRegister.create(BuiltInRegistries.MENU, InfiniteStats.MODID);

    public static final DeferredHolder<MenuType<?>, MenuType<PortableFurnaceMenu>> PORTABLE_FURNACE_MENU =
            MENU_TYPES.register("portable_furnace_menu", () -> IMenuTypeExtension.create(
                    (windowId, inv, data) -> new PortableFurnaceMenu(windowId, inv)));

    public static final DeferredHolder<MenuType<?>, MenuType<FurnaceFuelBufferMenu>> FURNACE_FUEL_BUFFER_MENU =
            MENU_TYPES.register("furnace_fuel_buffer_menu", () -> IMenuTypeExtension.create(
                    (windowId, inv, data) -> new FurnaceFuelBufferMenu(windowId, inv)));

    public static final DeferredHolder<MenuType<?>, MenuType<FurnaceProductBufferMenu>> FURNACE_PRODUCT_BUFFER_MENU =
            MENU_TYPES.register("furnace_product_buffer_menu", () -> IMenuTypeExtension.create(
                    (windowId, inv, data) -> new FurnaceProductBufferMenu(windowId, inv)));

    public static final DeferredHolder<MenuType<?>, MenuType<FurnaceOrePriorityMenu>> FURNACE_ORE_PRIORITY_MENU =
            MENU_TYPES.register("furnace_ore_priority_menu", () -> IMenuTypeExtension.create(
                    (windowId, inv, data) -> new FurnaceOrePriorityMenu(windowId, inv)));

    public static final DeferredHolder<MenuType<?>, MenuType<PortableCraftingMenu>> PORTABLE_CRAFTING_MENU =
            MENU_TYPES.register("portable_crafting_menu", () -> IMenuTypeExtension.create(
                    (windowId, inv, data) -> new PortableCraftingMenu(windowId, inv)));

    /** 随身「进阶高级附魔台」：自建菜单（自选附魔，不复用原版附魔台模型）。 */
    public static final DeferredHolder<MenuType<?>, MenuType<PortableInfuserMenu>> PORTABLE_ENCHANTING_MENU =
            MENU_TYPES.register("portable_enchanting_menu", () -> IMenuTypeExtension.create(
                    (windowId, inv, data) -> new PortableInfuserMenu(windowId, inv)));

    /**
     * 「无尽背包」界面下方 36 格物品栏的容器菜单（{@link ItemBagMenu}）。
     * <p>
     * 界面是自绘的，这个菜单只负责槽位同步与原版点击；打开数据是一个字节的「关闭后回哪」。
     */
    public static final DeferredHolder<MenuType<?>, MenuType<ItemBagMenu>> ITEM_BAG_MENU =
            MENU_TYPES.register("item_bag_menu", () -> IMenuTypeExtension.create(
                    (windowId, inv, data) -> new ItemBagMenu(windowId, inv, data.readByte())));
}
