package dev.emi.emi.api;

import dev.emi.emi.api.stack.EmiIngredient;

/**
 * EMI 的编译期存根，<b>不进 jar</b>（理由见 {@code EmiIngredient}）。
 * <p>
 * 只抄了 R / U 两个入口，签名与 EMI 1.20 分支的 {@code EmiApi} 一致。
 */
public final class EmiApi {

    private EmiApi() {
    }

    public static void displayRecipes(EmiIngredient stack) {
    }

    public static void displayUses(EmiIngredient stack) {
    }
}
