package com.infinitestats.mixin;

import com.infinitestats.compat.StorageRelay;
import com.wintercogs.beyonddimensions.api.storage.handler.impl.AbstractUnorderedStackHandler;
import com.wintercogs.beyonddimensions.api.storage.key.IStackKey;
import com.wintercogs.beyonddimensions.api.storage.key.KeyAmount;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * Beyond Dimensions「中转站」注入点之一：让 BD 的存储对外<b>多出一批只读条目</b>。
 * <p>
 * 为什么打在抽象基类上而不是 {@code UnifiedStorage}：{@code getStorage} / {@code hasStack} /
 * {@code getStackByKey} 三个方法的实现都在 {@code AbstractUnorderedStackHandler} 里，
 * {@code UnifiedStorage} 只是继承，Mixin 不能注入到「目标类没声明」的方法。
 * <p>
 * 因此这里对<b>所有</b> BD 存储生效，但 {@link StorageRelay} 只在对象里真的挂着
 * {@code DimensionsNet}（即 {@code UnifiedStorage} 实例）且该网络参与了配对时才返回东西，
 * 客户端镜像、机器缓存这些一律原样返回。
 * <p>
 * 合并的只是视图：BD 的存档、容量、类型上限完全不受影响。
 * <p>
 * 目标类来自本仓库的编译期存根（{@code src/compatApiStub/java}），运行时才由 BD 提供。
 */
@Mixin(value = AbstractUnorderedStackHandler.class, remap = false)
public abstract class BDStackHandlerMixin {

    /** 基类的变更广播；中转站的物品变了要借它通知已打开的终端。 */
    @Shadow
    protected abstract void fireChange();

    @Inject(method = "getStorage()Ljava/util/List;", at = @At("RETURN"), cancellable = true, remap = false)
    private void infinitestats$mergeRelayEntries(CallbackInfoReturnable<List<KeyAmount>> cir) {
        List<KeyAmount> nativeEntries = cir.getReturnValue();
        if (nativeEntries == null) return;
        List<Object> merged = StorageRelay.mergeBdEntries(this, nativeEntries);
        if (merged == null) return;
        @SuppressWarnings("unchecked")
        List<KeyAmount> cast = (List<KeyAmount>) (List<?>) merged;
        cir.setReturnValue(cast);
    }

    @Inject(method = "hasStack(Lcom/wintercogs/beyonddimensions/api/storage/key/IStackKey;)Z",
            at = @At("RETURN"), cancellable = true, remap = false)
    private void infinitestats$hasRelayEntry(IStackKey<?> key, CallbackInfoReturnable<Boolean> cir) {
        if (Boolean.TRUE.equals(cir.getReturnValue())) return;
        if (StorageRelay.bdHasRelay(this, key)) cir.setReturnValue(true);
    }

    @Inject(method = "getStackByKey(Lcom/wintercogs/beyonddimensions/api/storage/key/IStackKey;)Lcom/wintercogs/beyonddimensions/api/storage/key/KeyAmount;",
            at = @At("RETURN"), cancellable = true, remap = false)
    private void infinitestats$getRelayAmount(IStackKey<?> key, CallbackInfoReturnable<KeyAmount> cir) {
        KeyAmount nativeAmount = cir.getReturnValue();
        if (nativeAmount != null && StorageRelay.amountOfKeyAmount(nativeAmount) > 0L) return;
        Object relayAmount = StorageRelay.bdRelayAmount(this, key);
        if (relayAmount instanceof KeyAmount ka) cir.setReturnValue(ka);
    }

    /** 给 {@link StorageRelay} 用：中转站内容变了就广播一次，让终端重新采一遍列表。 */
    @Unique
    public void infinitestats$notifyRelayChange() {
        this.fireChange();
    }
}
