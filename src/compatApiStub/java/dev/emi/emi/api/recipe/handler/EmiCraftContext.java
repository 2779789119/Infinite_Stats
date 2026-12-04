package dev.emi.emi.api.recipe.handler;

import dev.emi.emi.api.recipe.EmiPlayerInventory;
import net.minecraft.world.inventory.AbstractContainerMenu;

/**
 * EMI 的编译期存根，<b>不进 jar</b>。
 * <p>
 * 填充上下文：本模组只用到 {@code getInventory()}（判断材料够不够）。
 */
public class EmiCraftContext<T extends AbstractContainerMenu> {

    public T getScreenHandler() {
        return null;
    }

    public EmiPlayerInventory getInventory() {
        return null;
    }

    public int getAmount() {
        return 1;
    }
}
