package com.infinitestats.mixin;

import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 暴露 {@code SmithingTransformRecipe} 的三个原料字段（模板 / 底座 / 添加物）。
 * <p>
 * 1.20.1 的锻造台配方没有实现 {@code Recipe#getIngredients()}（默认返回空表），
 * 公开接口里也只有 {@code isTemplateIngredient} 这类判断方法，拿不到 Ingredient 本身。
 * 随身回收台要按「配方用什么就返还什么」反推，就必须读到这三个字段 ——
 * 否则下界合金装备这类锻造升级品永远查不到任何原料。
 */
@Mixin(SmithingTransformRecipe.class)
public interface SmithingTransformRecipeAccessor {

    /** 锻造模板（1.20 起才有，下界合金升级模板等）。 */
    @Accessor("template")
    Ingredient infinitestats$template();

    /** 底座：被升级的那件成品，例如钻石胸甲。 */
    @Accessor("base")
    Ingredient infinitestats$base();

    /** 添加物：升级用的材料，例如下界合金锭。 */
    @Accessor("addition")
    Ingredient infinitestats$addition();
}
