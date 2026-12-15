package com.infinitestats.compat.jei;

import com.infinitestats.bag.ItemBagProvider;
import com.infinitestats.client.ClientItemBag;
import com.infinitestats.crafting.BagRecipeFiller;
import com.infinitestats.network.NetworkHandler;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.transfer.IRecipeTransferError;
import mezz.jei.api.recipe.transfer.IRecipeTransferHandler;
import mezz.jei.api.recipe.transfer.IRecipeTransferHandlerHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.crafting.Recipe;

import java.util.Optional;
import com.infinitestats.network.packet.bag.FillRecipePacket;

/**
 * JEI 一键转移的通用实现：材料不够时从<b>无尽背包</b>补。
 *
 * <h2>为什么要按菜单类逐个注册</h2>
 * JEI 的转移处理器存在 {@code Table<菜单类, 配方类型, 处理器>} 里，查找时用的是
 * {@code 容器.getClass()} 的<b>精确匹配</b>；同键注册是替换。JEI 自带的工作台 / 熔炉 / 高炉 /
 * 烟熏炉 / 切石机处理器正是各自挂在具体菜单类上，所以我们逐个注册同键即可接管，
 * 不用 Mixin，也不会影响酿造台、铁砧这些没做的面板。
 *
 * <p>客户端只负责判断与发包：真正扣料、摆格由服务端 {@link BagRecipeFiller#fill} 做，
 * 因为无尽背包的数据只在服务端。
 */
public class BagTransferHandler<C extends AbstractContainerMenu, R> implements IRecipeTransferHandler<C, R> {

    private final Class<? extends C> containerClass;
    /** null = 不校验菜单类型（玩家物品栏的菜单类型本身就是 null）。 */
    private final MenuType<C> menuType;
    private final RecipeType<R> recipeType;
    private final IRecipeTransferHandlerHelper helper;

    public BagTransferHandler(Class<? extends C> containerClass, MenuType<C> menuType,
                              RecipeType<R> recipeType, IRecipeTransferHandlerHelper helper) {
        this.containerClass = containerClass;
        this.menuType = menuType;
        this.recipeType = recipeType;
        this.helper = helper;
    }

    @Override
    public Class<? extends C> getContainerClass() {
        return containerClass;
    }

    @Override
    public Optional<MenuType<C>> getMenuType() {
        return Optional.ofNullable(menuType);
    }

    @Override
    public RecipeType<R> getRecipeType() {
        return recipeType;
    }

    @Override
    public IRecipeTransferError transferRecipe(C menu, R recipe, IRecipeSlotsView recipeSlots,
                                               Player player, boolean maxTransfer, boolean doTransfer) {
        if (!(recipe instanceof Recipe<?> mcRecipe)) return helper.createInternalError();
        ResourceLocation id = mcRecipe.getId();
        if (id == null) return helper.createInternalError();

        if (!doTransfer) {
            // JEI 先问一次「能不能转」，这里要如实判断，否则按钮亮着点下去却没反应
            if (!BagRecipeFiller.accepts(menu, mcRecipe)) return helper.createInternalError();
            if (!BagRecipeFiller.canFill(player, menu, mcRecipe,
                    ClientItemBag.items(ItemBagProvider.SOURCE_BAG))) {
                return helper.createUserErrorWithTooltip(
                        Component.translatable("screen.infinitestats.jei.missing_materials"));
            }
            return null;
        }

        NetworkHandler.CHANNEL.sendToServer(new FillRecipePacket(id));
        return null;
    }
}
