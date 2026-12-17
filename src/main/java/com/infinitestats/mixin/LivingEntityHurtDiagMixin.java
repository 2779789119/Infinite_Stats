package com.infinitestats.mixin;

import com.infinitestats.util.diag.HitDiag;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 受击链路诊断：在基础 {@code LivingEntity#hurt(DamageSource, float)} 的入口与返回处记录
 * 请求伤害量与实际血量变化，供 {@link HitDiag} 判断目标是否在受击阶段被限伤 / 无进度。
 * <p>
 * 只记录「有异常」的样本并按目标限流，默认开启，{@code -Dinfinitestats.hitDiag=false} 可关闭。
 */
@Mixin(LivingEntity.class)
public abstract class LivingEntityHurtDiagMixin {

    @Inject(method = "hurt", at = @At("HEAD"))
    private void infinitestats$diagHurtEnter(DamageSource source, float amount,
                                             CallbackInfoReturnable<Boolean> cir) {
        LivingEntity self = (LivingEntity) (Object) this;
        try {
            HitDiag.onHurtEnter(self, source, amount);
        } catch (Throwable ignored) {
            // 诊断失败不影响正常受击
        }
    }

    @Inject(method = "hurt", at = @At("RETURN"))
    private void infinitestats$diagHurtExit(DamageSource source, float amount,
                                            CallbackInfoReturnable<Boolean> cir) {
        LivingEntity self = (LivingEntity) (Object) this;
        try {
            HitDiag.onHurtExit(self, source, amount, cir.getReturnValue());
        } catch (Throwable ignored) {
            // 诊断失败不影响正常受击
        }
    }
}
