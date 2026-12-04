package dev.emi.emi.api.recipe;

import net.minecraft.resources.ResourceLocation;

/**
 * EMI 的编译期存根，<b>不进 jar</b>。
 * <p>
 * 只抄了本模组用到的：配方 id 与分类（用来判断是不是原版合成配方）。
 */
public interface EmiRecipe {

    ResourceLocation getId();

    EmiRecipeCategory getCategory();
}
