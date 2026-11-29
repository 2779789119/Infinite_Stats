package com.infinitestats.mixin;

import com.infinitestats.compat.StorageRelay;
import com.wintercogs.beyonddimensions.api.dimensionnet.UnifiedStorage;
import com.wintercogs.beyonddimensions.api.storage.key.IStackKey;
import com.wintercogs.beyonddimensions.api.storage.key.KeyAmount;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Beyond Dimensions「中转站」注入点之二：BD 终端里点取「只存在于 RS」的物品时，
 * 原生存储扣不到，就从配对的 RS 网络扣。
 * <p>
 * 打在 {@code UnifiedStorage#extract(IStackKey, long, boolean, boolean)} 的 RETURN 上：
 * 先让 BD 自己按规则走完（删除类规则 / 模糊匹配都在这里），拿到 0 才轮到中转站，
 * 这样不会抢在 BD 规则前面改行为。
 * <p>
 * 递归保护在 {@link StorageRelay#bdExtractRelay} 里：RS 的代理存储本身又会调回 BD 的
 * {@code extract}，不加深度保护会 RS→BD→RS 无限套娃。
 */
@Mixin(value = UnifiedStorage.class, remap = false)
public abstract class BDUnifiedStorageMixin {

    @Inject(method = "extract(Lcom/wintercogs/beyonddimensions/api/storage/key/IStackKey;JZZ)Lcom/wintercogs/beyonddimensions/api/storage/key/KeyAmount;",
            at = @At("RETURN"), cancellable = true, remap = false)
    private void infinitestats$extractFromRelay(IStackKey<?> key, long amount, boolean simulate, boolean fuzzy,
                                                CallbackInfoReturnable<KeyAmount> cir) {
        KeyAmount nativeResult = cir.getReturnValue();
        if (nativeResult != null && StorageRelay.amountOfKeyAmount(nativeResult) > 0L) return;
        Object relayResult = StorageRelay.bdExtractRelay(this, key, amount, simulate);
        if (relayResult instanceof KeyAmount ka) cir.setReturnValue(ka);
    }
}
