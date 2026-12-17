package com.infinitestats.mixin;

import com.infinitestats.handler.BanHealingHandler;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 禁疗的「直接加血 / 增血」拦截点。
 * <p>
 * 只拦 {@code setHealth} 把血量<b>上调</b>（> 当前血量）：扣血、致死写 0、以及本模组自己的回血
 * （走 {@link BanHealingHandler#runBypassed}）一律放行。治疗（{@code heal}）内部也经由 setHealth
 * 落地，因此这里同时兜住了 heal / 药水 / 自然回血 / 其它模组直接改血量的路径。
 * <p>
 * 另在 {@code tick} 头部做一次血量对账：覆盖绕过 {@code setHealth}、直接写同步数据或反射写字段
 * 的加血实现。
 */
@Mixin(LivingEntity.class)
public abstract class LivingEntitySetHealthMixin {

    @Inject(method = "setHealth", at = @At("HEAD"), cancellable = true)
    private void infinitestats$blockBannedHeal(float health, CallbackInfo ci) {
        LivingEntity self = (LivingEntity) (Object) this;
        try {
            com.infinitestats.util.diag.HitDiag.recordSetHealth(self, health);
        } catch (Throwable ignored) {
            // 诊断失败不影响正常写血
        }
        if (BanHealingHandler.shouldBlockHealthGain(self, health)) {
            ci.cancel();
        }
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void infinitestats$guardBannedHeal(CallbackInfo ci) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (self.level() == null || self.level().isClientSide) return;
        BanHealingHandler.guardHealthGain(self);
    }
}
