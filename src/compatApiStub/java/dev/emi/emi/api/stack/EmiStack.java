package dev.emi.emi.api.stack;

import net.minecraft.world.item.ItemStack;

/**
 * EMI 的编译期存根，<b>不进 jar</b>（理由见 {@code EmiIngredient}）。
 * <p>
 * 只抄了本模组用到的两个成员：物品栈工厂与空判定。
 */
public abstract class EmiStack implements EmiIngredient {

    public static EmiStack of(ItemStack stack) {
        return null;
    }

    public abstract boolean isEmpty();
}
