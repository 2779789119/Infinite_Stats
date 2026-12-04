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
 * 方法签名照抄 EMI 1.20 分支（泛型擦除后描述符相同）。本模组只覆写
 * {@code getInputSources} / {@code getCraftingSlots} / {@code supportsRecipe} /
 * {@code getInventory} / {@code craft}。
 */
public interface StandardRecipeHandler<T extends AbstractContainerMenu> extends EmiRecipeHandler<T> {

    @Override
    List<Slot> getInputSources(T handler);

    @Override
    List<Slot> getCraftingSlots(T handler);

    @Override
    boolean supportsRecipe(EmiRecipe recipe);

    @Override
    default EmiPlayerInventory getInventory(AbstractContainerScreen<T> screen) {
        return null;
    }
}
