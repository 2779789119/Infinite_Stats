package com.infinitestats.mixin;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/**
 * 暴露 {@code RecipeManager#byName}（全部配方 id → 配方 的表）。
 * <p>
 * 随身回收台要把「所有配方」扫一遍反推原料，而 {@code RecipeManager#getRecipes()} 每次调用
 * 都会把全表摊平成一个新的 Set（大整合包里几千上万条配方，代价不低）。
 * 这里直接拿 byName 这张表：既是一次遍历的入口，也是<b>配方表是否换了</b>的判定依据 ——
 * 数据包重载时这张表会被整体替换成新对象，引用比较 O(1) 就能发现，缓存随之失效。
 */
@Mixin(RecipeManager.class)
public interface RecipeManagerAccessor {

    @Accessor("byName")
    Map<ResourceLocation, Recipe<?>> infinitestats$byName();
}
