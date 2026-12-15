package com.infinitestats.menu;

import com.infinitestats.InfiniteStats;
import com.infinitestats.crafting.PortableAnvilMenu;
import com.infinitestats.crafting.PortableCraftingMenu;
import com.infinitestats.crafting.PortableInfuserMenu;
import com.infinitestats.crafting.PortableSalvageMenu;
import com.infinitestats.furnace.FurnaceFuelBufferMenu;
import com.infinitestats.furnace.FurnaceOrePriorityMenu;
import com.infinitestats.furnace.FurnaceProductBufferMenu;
import com.infinitestats.furnace.PortableFurnaceMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraftforge.common.extensions.IForgeMenuType;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/**
 * 本模组所有随身容器菜单的类型注册。
 * <p>
 * 原先放在 {@code emc} 包里（与 EMC 转化桌共处），EMC 移除后独立成 {@code menu} 包。
 */
public final class ModMenuTypes {

    public static final DeferredRegister<MenuType<?>> MENU_TYPES =
            DeferredRegister.create(ForgeRegistries.MENU_TYPES, InfiniteStats.MODID);

    public static final RegistryObject<MenuType<PortableFurnaceMenu>> PORTABLE_FURNACE_MENU =
            MENU_TYPES.register("portable_furnace_menu", () -> IForgeMenuType.create(
                    (windowId, inv, data) -> new PortableFurnaceMenu(windowId, inv)));

    public static final RegistryObject<MenuType<FurnaceFuelBufferMenu>> FURNACE_FUEL_BUFFER_MENU =
            MENU_TYPES.register("furnace_fuel_buffer_menu", () -> IForgeMenuType.create(
                    (windowId, inv, data) -> new FurnaceFuelBufferMenu(windowId, inv)));

    public static final RegistryObject<MenuType<FurnaceProductBufferMenu>> FURNACE_PRODUCT_BUFFER_MENU =
            MENU_TYPES.register("furnace_product_buffer_menu", () -> IForgeMenuType.create(
                    (windowId, inv, data) -> new FurnaceProductBufferMenu(windowId, inv)));

    public static final RegistryObject<MenuType<FurnaceOrePriorityMenu>> FURNACE_ORE_PRIORITY_MENU =
            MENU_TYPES.register("furnace_ore_priority_menu", () -> IForgeMenuType.create(
                    (windowId, inv, data) -> new FurnaceOrePriorityMenu(windowId, inv)));

    public static final RegistryObject<MenuType<PortableCraftingMenu>> PORTABLE_CRAFTING_MENU =
            MENU_TYPES.register("portable_crafting_menu", () -> IForgeMenuType.create(
                    (windowId, inv, data) -> new PortableCraftingMenu(windowId, inv)));

    public static final RegistryObject<MenuType<PortableAnvilMenu>> PORTABLE_ANVIL_MENU =
            MENU_TYPES.register("portable_anvil_menu", () -> IForgeMenuType.create(
                    (windowId, inv, data) -> new PortableAnvilMenu(windowId, inv)));

    /**
     * 随身「进阶高级附魔台」菜单（{@link PortableInfuserMenu}）：双端同一个类，
     * 客户端界面 {@code PortableInfuserScreen} 与该泛型一致。
     */
    public static final RegistryObject<MenuType<PortableInfuserMenu>> PORTABLE_ENCHANTING_MENU =
            MENU_TYPES.register("portable_enchanting_menu", () -> IForgeMenuType.create(
                    (windowId, inv, data) -> new PortableInfuserMenu(windowId, inv)));

    /**
     * 随身「装备回收台」菜单（{@link PortableSalvageMenu}）：双端同一个类，
     * 客户端界面 {@code PortableSalvageScreen} 与该泛型一致。
     */
    public static final RegistryObject<MenuType<PortableSalvageMenu>> PORTABLE_SALVAGE_MENU =
            MENU_TYPES.register("portable_salvage_menu", () -> IForgeMenuType.create(
                    (windowId, inv, data) -> new PortableSalvageMenu(windowId, inv)));

    /**
     * 「无尽背包」界面下方 36 格物品栏的容器菜单（{@link ItemBagMenu}）。
     * <p>
     * 界面是自绘的，这个菜单只负责槽位同步与原版点击；打开数据是一个字节的「关闭后回哪」。
     */
    public static final RegistryObject<MenuType<ItemBagMenu>> ITEM_BAG_MENU =
            MENU_TYPES.register("item_bag_menu", () -> IForgeMenuType.create(
                    (windowId, inv, data) -> new ItemBagMenu(windowId, inv, data.readByte())));
}
