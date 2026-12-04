package dev.emi.emi.api.recipe.handler;

import dev.emi.emi.api.recipe.EmiPlayerInventory;
import dev.emi.emi.api.recipe.EmiRecipe;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;

import java.util.List;

/**
 * EMI 的编译期存根，<b>不进 jar</b>。
 * <p>
 * ⚠ 这里的形参类型必须与真实接口一致：{@code EmiRegistry#addRecipeHandler} 的第二个参数
 * 在真实接口里是 <b>EmiRecipeHandler</b>（不是 StandardRecipeHandler）。写成子接口的话
 * 字节码描述符就变了，运行时会 {@code NoSuchMethodError}。
 */
public interface EmiRecipeHandler<T extends AbstractContainerMenu> {

    List<Slot> getInputSources(T handler);

    List<Slot> getCraftingSlots(T handler);

    boolean supportsRecipe(EmiRecipe recipe);

    default boolean alwaysDisplaySupport(EmiRecipe recipe) {
        return true;
    }

    default EmiPlayerInventory getInventory(AbstractContainerScreen<T> screen) {
        return null;
    }

    default boolean canCraft(EmiRecipe recipe, EmiCraftContext<T> context) {
        return false;
    }

    default boolean craft(EmiRecipe recipe, EmiCraftContext<T> context) {
        return false;
    }
}
