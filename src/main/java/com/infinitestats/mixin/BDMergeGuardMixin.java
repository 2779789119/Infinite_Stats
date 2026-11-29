package com.infinitestats.mixin;

import com.infinitestats.compat.StorageRelay;
import com.wintercogs.beyonddimensions.api.dimensionnet.DimensionsNet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Beyond Dimensions「中转站」注入点之三：<b>合并两个维度网络时的防复制护栏</b>。
 * <p>
 * {@code DimensionsNet#mergeOtherNet} 会把对方 {@code getStorage()} 里的每一条都
 * {@code restore} 进自己的真实存储。正常情况下没问题，但中转站让 {@code getStorage()}
 * 多出了「RS 那边的物品」——如果不管，合并一次就会把 RS 网络里的东西复制一份进 BD，
 * 变成凭空刷物品。
 * <p>
 * 所以合并期间打开「只看原生」模式，{@link BDStackHandlerMixin} 的合并分支会直接跳过，
 * 只搬两边真正存在的内容。
 */
@Mixin(value = DimensionsNet.class, remap = false)
public abstract class BDMergeGuardMixin {

    @Inject(method = "mergeOtherNet(Lcom/wintercogs/beyonddimensions/api/dimensionnet/DimensionsNet;)V",
            at = @At("HEAD"), remap = false)
    private void infinitestats$beginMerge(DimensionsNet otherNet, CallbackInfo ci) {
        StorageRelay.enterNativeView();
    }

    @Inject(method = "mergeOtherNet(Lcom/wintercogs/beyonddimensions/api/dimensionnet/DimensionsNet;)V",
            at = @At("RETURN"), remap = false)
    private void infinitestats$endMerge(DimensionsNet otherNet, CallbackInfo ci) {
        StorageRelay.exitNativeView();
    }
}
