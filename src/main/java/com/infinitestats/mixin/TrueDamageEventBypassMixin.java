package com.infinitestats.mixin;

import com.infinitestats.handler.AttackHandler;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.common.ForgeHooks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * 真伤 {@code hurt()} 兜底的通用事件穿透。
 * <p>
 * 本模组真伤在直接写血被封锁时会通过 {@code true_damage} 伤害类型走一次 {@code hurt()}；
 * 但其它模组（无论哪一家）可能在 {@code LivingHurtEvent} / {@code LivingDamageEvent} 里
 * 压低单次伤害上限或取消事件，导致这次兜底被打折。
 * <p>
 * 这里只在「本模组正在执行真伤兜底且伤害源就是 {@code infinitestats:true_damage}」时，
 * 把 Forge 事件处理后的伤害量还原为本模组钉住的应扣量；普通攻击、其它伤害类型以及
 * 没有钉住值时的行为完全不变。不针对任何具体模组的类名或字段。
 * <p>
 * 用 MixinExtras 的 {@code @WrapOperation} 而不是 {@code @Redirect}：{@code @Redirect}
 * 对同一调用点只能有一个，别的模组（如 revelationfix）也重定向
 * {@code ForgeHooks.onLivingDamage} 时会被跳过并导致它 Critical injection failure 启动崩溃；
 * {@code @WrapOperation} 按后置顺序包在其外层，双方都能生效。
 */
@Mixin(LivingEntity.class)
public abstract class TrueDamageEventBypassMixin {

    @WrapOperation(
            method = "actuallyHurt(Lnet/minecraft/world/damagesource/DamageSource;F)V",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraftforge/common/ForgeHooks;onLivingHurt(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/damagesource/DamageSource;F)F",
                    remap = false)
    )
    private static float infinitestats$forceTrueDamageHurt(LivingEntity self, DamageSource source, float amount, Operation<Float> original) {
        float result = original.call(self, source, amount);
        return infinitestats$pinnedOr(source, self, result);
    }

    @WrapOperation(
            method = "actuallyHurt(Lnet/minecraft/world/damagesource/DamageSource;F)V",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraftforge/common/ForgeHooks;onLivingDamage(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/damagesource/DamageSource;F)F",
                    remap = false)
    )
    private static float infinitestats$forceTrueDamageDamage(LivingEntity self, DamageSource source, float amount, Operation<Float> original) {
        float result = original.call(self, source, amount);
        return infinitestats$pinnedOr(source, self, result);
    }

    private static float infinitestats$pinnedOr(DamageSource source, LivingEntity target, float fallback) {
        if (source != null && source.is(AttackHandler.TRUE_DAMAGE)) {
            float pinned = AttackHandler.peekPinnedTrueDamageHurt(target);
            if (pinned > 0.0f) {
                return pinned;
            }
        }
        return fallback;
    }
}
