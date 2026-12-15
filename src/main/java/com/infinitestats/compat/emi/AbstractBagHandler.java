package com.infinitestats.compat.emi;

import com.infinitestats.bag.ItemBagProvider;
import com.infinitestats.client.ClientItemBag;
import com.infinitestats.network.NetworkHandler;
import dev.emi.emi.api.recipe.EmiPlayerInventory;
import dev.emi.emi.api.recipe.EmiRecipe;
import dev.emi.emi.api.recipe.EmiRecipeCategory;
import dev.emi.emi.api.recipe.handler.EmiCraftContext;
import dev.emi.emi.api.recipe.handler.StandardRecipeHandler;
import dev.emi.emi.api.stack.EmiStack;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import com.infinitestats.network.packet.bag.FillRecipePacket;

/**
 * EMI 转移处理器的公共外壳：把无尽背包报给 EMI 的材料清单，并统一把「执行转移」转成
 * 一个 {@code FillRecipePacket} 发给服务端。
 *
 * <p>子类只需要回答「哪些槽位放材料」「哪些槽位是成品格」「支持哪类配方」。
 * 真正扣料 / 摆格由服务端 {@link com.infinitestats.crafting.BagRecipeFiller} 完成 ——
 * 无尽背包的数据只在服务端，客户端只能判断和发请求。
 */
public abstract class AbstractBagHandler<T extends AbstractContainerMenu>
        implements StandardRecipeHandler<T> {

    @Override
    public EmiPlayerInventory getInventory(AbstractContainerScreen<T> screen) {
        List<EmiStack> stacks = new ArrayList<>();
        if (screen != null && screen.getMenu() != null) {
            for (Slot slot : screen.getMenu().slots) {
                ItemStack stack = slot.getItem();
                if (!stack.isEmpty()) stacks.add(EmiStack.of(stack));
            }
        }
        // 无尽背包：客户端缓存里有完整数量，报给 EMI 之后材料判定才会把背包算进来
        for (ItemStack stack : ClientItemBag.items(ItemBagProvider.SOURCE_BAG)) {
            if (!stack.isEmpty()) stacks.add(EmiStack.of(stack));
        }
        return new EmiPlayerInventory(stacks);
    }

    @Override
    public boolean craft(EmiRecipe recipe, EmiCraftContext<T> context) {
        if (!supportsRecipe(recipe)) return false;
        ResourceLocation id = recipe.getId();
        if (id == null) return false;
        // 材料不够时返回 false：EMI 会提示缺料，而不是让服务端静默什么都不做
        if (context != null && context.getInventory() != null
                && !context.getInventory().canCraft(recipe)) {
            return false;
        }
        NetworkHandler.CHANNEL.sendToServer(new FillRecipePacket(id));
        return true;
    }

    /** 分类 id 的路径里是否包含某段（EMI 各版本拼法略有差异，按包含判断更稳）。 */
    protected static boolean categoryPathContains(EmiRecipe recipe, String... needles) {
        if (recipe == null) return false;
        EmiRecipeCategory category = recipe.getCategory();
        if (category == null || category.getId() == null) return false;
        String path = category.getId().getPath();
        for (String needle : needles) {
            if (path.contains(needle)) return true;
        }
        return false;
    }
}
