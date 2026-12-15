package com.infinitestats.compat.jei;

import com.infinitestats.InfiniteStats;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.registration.IGuiHandlerRegistration;
import mezz.jei.api.registration.IRecipeTransferRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.ResourceLocation;
import com.infinitestats.client.screen.ItemBagScreen;

/**
 * JEI 集成：为随身工作台注册合成配方的一键转移（"+"按钮）。
 * 槽位布局：0=结果槽，1..9=3x3 合成网格，10..45=玩家背包+快捷栏。
 */
@JeiPlugin
public class InfiniteStatsJeiPlugin implements IModPlugin {

    @Override
    public ResourceLocation getPluginUid() {
        return new ResourceLocation(InfiniteStats.MODID, "jei_plugin");
    }

    @Override
    public void registerRecipeTransferHandlers(IRecipeTransferRegistration registration) {
        registration.addRecipeTransferHandler(
                new PortableCraftingRecipeTransferHandler(
                        registration.getTransferHelper()),
                RecipeTypes.CRAFTING);

        // 原版各面板：JEI 按「具体菜单类 + 配方类型」精确查表，同键注册即替换自带的处理器，
        // 之后「+」就会走我们的「物品栏 → 无尽背包」扣料逻辑。
        mezz.jei.api.recipe.transfer.IRecipeTransferHandlerHelper helper =
                registration.getTransferHelper();

        registration.addRecipeTransferHandler(new BagTransferHandler<>(
                        net.minecraft.world.inventory.CraftingMenu.class,
                        net.minecraft.world.inventory.MenuType.CRAFTING,
                        RecipeTypes.CRAFTING, helper),
                RecipeTypes.CRAFTING);

        // 玩家物品栏的 2×2：这个菜单没有 MenuType，处理器必须回报空 Optional 才会被 JEI 选中
        registration.addRecipeTransferHandler(new BagTransferHandler<>(
                        net.minecraft.world.inventory.InventoryMenu.class,
                        null,
                        RecipeTypes.CRAFTING, helper),
                RecipeTypes.CRAFTING);

        registration.addRecipeTransferHandler(new BagTransferHandler<>(
                        net.minecraft.world.inventory.FurnaceMenu.class,
                        net.minecraft.world.inventory.MenuType.FURNACE,
                        RecipeTypes.SMELTING, helper),
                RecipeTypes.SMELTING);

        registration.addRecipeTransferHandler(new BagTransferHandler<>(
                        net.minecraft.world.inventory.BlastFurnaceMenu.class,
                        net.minecraft.world.inventory.MenuType.BLAST_FURNACE,
                        RecipeTypes.BLASTING, helper),
                RecipeTypes.BLASTING);

        registration.addRecipeTransferHandler(new BagTransferHandler<>(
                        net.minecraft.world.inventory.SmokerMenu.class,
                        net.minecraft.world.inventory.MenuType.SMOKER,
                        RecipeTypes.SMOKING, helper),
                RecipeTypes.SMOKING);

        registration.addRecipeTransferHandler(new BagTransferHandler<>(
                        net.minecraft.world.inventory.StonecutterMenu.class,
                        net.minecraft.world.inventory.MenuType.STONECUTTER,
                        RecipeTypes.STONECUTTING, helper),
                RecipeTypes.STONECUTTING);
    }

    /**
     * 让 JEI 在「无尽背包」界面右侧显示物品列表。
     * <p>
     * JEI 默认只对 {@code AbstractContainerScreen} 这么做；背包是自绘 Screen，
     * 必须通过 {@code addGuiScreenHandler} 告诉它面板的位置与尺寸。
     */
    @Override
    public void registerGuiHandlers(IGuiHandlerRegistration registration) {
        registration.addGuiScreenHandler(
                com.infinitestats.client.screen.ItemBagScreen.class, new BagJeiGuiHandler());
    }

    /**
     * JEI 就绪后记住运行期句柄：背包界面里对物品按 R / U 直接用 JEI 查配方。
     * <p>
     * 传 {@code Object} 而不是 {@code IJeiRuntime}：{@link JeiBridge} 的约定是
     * 任何 JEI 类型都不出现在它的方法签名里，没装 JEI 也能安全加载。
     */
    @Override
    public void onRuntimeAvailable(IJeiRuntime jeiRuntime) {
        JeiBridge.setRuntime(jeiRuntime);
    }

    @Override
    public void onRuntimeUnavailable() {
        JeiBridge.clearRuntime();
    }
}
