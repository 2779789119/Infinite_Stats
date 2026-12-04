package dev.emi.emi.api.recipe;

import dev.emi.emi.api.stack.EmiStack;

import java.util.List;

/**
 * EMI 的编译期存根，<b>不进 jar</b>。
 * <p>
 * 真实类由 {@code StandardRecipeHandler#getInventory} 用「物品槽位清单」构造，
 * 本模组用它把无尽背包里的存货也一起报给 EMI（这样 + 按钮才认为材料齐全）。
 */
public class EmiPlayerInventory {

    public EmiPlayerInventory(List<EmiStack> stacks) {
    }

    public boolean canCraft(EmiRecipe recipe) {
        return false;
    }
}
