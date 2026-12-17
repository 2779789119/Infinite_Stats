package com.infinitestats.mixin;

import com.infinitestats.handler.DefenseHandler;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 「无敌」开关的生存状态硬锁（服务端 + 客户端都生效）。
 * <p>
 * 事件层（{@code LivingAttackEvent} / {@code LivingDeathEvent} / {@code ServerPlayer#die}）已经能挡下
 * 绝大多数伤害与死亡路径；这里补的是<b>绕过事件链</b>的兜底，把玩家的「活着」这件事本身钉死：
 * <ul>
 *   <li>{@code getHealth} 恒返回最大生命：即便第三方直接写同步血量数据 / 反射写字段，所有读血量的地方
 *       仍看到满血；</li>
 *   <li>{@code setHealth} 直接取消：不接收任何下调（外部把血量写成 0 也改不进去）；</li>
 *   <li>{@code tick} 服务端尾部把血量数据校准回满值、清掉死亡计时，保证同步到客户端的血量不会停在 0；</li>
 *   <li>{@code die} 取消、{@code isDeadOrDying} 恒为 false：不会进入死亡流程。</li>
 * </ul>
 * <b>刻意不做</b>：不在这里拦截 {@code hurt}。免伤仍由事件层的防御链处理，这样攻击者反伤、击杀归属、
 * 统计等逻辑照常走；本 Mixin 只负责「生存状态」这一层。
 * <p>
 * 关闭「无敌」开关后判定立刻失效，血量数据在开启期间一直保持满值，关闭后无需额外恢复。
 */
@Mixin(LivingEntity.class)
public abstract class InvincibilityMixin {

    @Inject(method = "getHealth", at = @At("HEAD"), cancellable = true)
    private void infinitestats$invincibleGetHealth(CallbackInfoReturnable<Float> cir) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (!(self instanceof Player player) || !DefenseHandler.isInvincibilityLocked(player)) return;
        float max = player.getMaxHealth();
        cir.setReturnValue(max > 0.0F && Float.isFinite(max) ? max : 20.0F);
    }

    @Inject(method = "setHealth", at = @At("HEAD"), cancellable = true)
    private void infinitestats$invincibleSetHealth(float health, CallbackInfo ci) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (!(self instanceof Player player) || !DefenseHandler.isInvincibilityLocked(player)) return;
        float max = player.getMaxHealth();
        if (!(max > 0.0F) || !Float.isFinite(max)) max = 20.0F;
        // 放行写入满值的路径（原版构造 / 重生 / 回血），下调与非满值一律取消
        if (health < max) {
            ci.cancel();
        }
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void infinitestats$invincibleTick(CallbackInfo ci) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (!(self instanceof Player player)) return;
        if (player.level() == null || player.level().isClientSide) return;
        if (!DefenseHandler.isInvincibilityLocked(player)) return;
        player.deathTime = 0;
        player.hurtTime = 0;
        player.fallDistance = 0;
        float max = player.getMaxHealth();
        if (!(max > 0.0F) || !Float.isFinite(max)) max = 20.0F;
        EntityDataAccessor<Float> key = LivingEntityAccessor.infinitestats$healthAccessor();
        try {
            float stored = player.getEntityData().get(key);
            if (!(stored >= max)) {
                // 直接写底层同步数据：setHealth 已被本 Mixin 拦下，这是唯一能把真实血量钉回满值的路径
                player.getEntityData().set(key, max);
            }
        } catch (Throwable ignored) {
            // 访问器异常不应影响玩家 tick
        }
    }

    @Inject(method = "die", at = @At("HEAD"), cancellable = true)
    private void infinitestats$invincibleDie(DamageSource source, CallbackInfo ci) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (self instanceof Player player && DefenseHandler.isInvincibilityLocked(player)) {
            ci.cancel();
        }
    }

    @Inject(method = "isDeadOrDying", at = @At("HEAD"), cancellable = true)
    private void infinitestats$invincibleIsDeadOrDying(CallbackInfoReturnable<Boolean> cir) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (self instanceof Player player && DefenseHandler.isInvincibilityLocked(player)) {
            cir.setReturnValue(false);
        }
    }
}
