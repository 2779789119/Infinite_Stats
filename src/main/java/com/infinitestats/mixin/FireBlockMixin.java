package com.infinitestats.mixin;

import com.infinitestats.world.PrivateDimensionState;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.FireBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 私人维度的「关闭火焰蔓延」。
 *
 * <p>{@code FireBlock#tick} 同时负责蔓延与自灭：整个取消就没有传播，
 * 火会一直烧着（不会自己烧完），需要玩家手动扑灭 —— 这正是「不要蔓延」想要的效果，
 * 也避免了超平坦草地上一次雷击烧掉半个世界。</p>
 */
@Mixin(FireBlock.class)
public abstract class FireBlockMixin {

    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void infinitestats$noFireSpread(BlockState state, ServerLevel level, BlockPos pos,
                                            RandomSource random, CallbackInfo ci) {
        if (PrivateDimensionState.fireSpread) return;
        if (PrivateDimensionState.isPrivateLevel(level)) {
            ci.cancel();
        }
    }
}
