package com.infinitestats.mixin;

import com.infinitestats.handler.DefenseHandler;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 免死拦截后的「强制移除实体」否决。
 * <p>
 * 部分处决 / 强制击杀实现不走伤害与死亡流程，直接调用 {@code remove(KILLED)} /
 * {@code discard()}（或更底层的 {@code setRemoved}）把玩家实体从世界里抹掉。
 * 玩家处于免死保护（无敌、自动复活、复活无敌窗口，或刚刚由本模组完成过免死拦截）且尚未真正
 * 进入死亡流程时，这些移除一律取消，避免角色被无声抹除、绕过复活与后续所有事件。
 * <p>
 * 保护判定统一收敛到 {@link DefenseHandler#shouldVetoForcedIntervention(Entity)}：
 * 只拦服务端、仍在线、未走过真实死亡流程、且尚未被标记移除的玩家；拒绝的原因也只限
 * KILLED / DISCARDED。正常死亡重生（已标记死亡流程）、登出、跨维度传送、区块卸载等
 * 路径完全不受影响。
 */
@Mixin(Entity.class)
public abstract class PlayerRemovalGuardMixin {

    private static final boolean DEBUG_DEATH = Boolean.getBoolean("infinitestats.debugDeath");
    private static final long LOG_INTERVAL_MS = 2000L;
    private static long lastLogAt = 0L;
    private static int suppressedLogs = 0;

    @Inject(method = "remove", at = @At("HEAD"), cancellable = true)
    private void infinitestats$vetoForcedRemove(Entity.RemovalReason reason, CallbackInfo ci) {
        if (shouldVeto(reason, "remove")) {
            ci.cancel();
        }
    }

    @Inject(method = "setRemoved", at = @At("HEAD"), cancellable = true, require = 0)
    private void infinitestats$vetoForcedSetRemoved(Entity.RemovalReason reason, CallbackInfo ci) {
        if (shouldVeto(reason, "setRemoved")) {
            ci.cancel();
        }
    }

    private boolean shouldVeto(Entity.RemovalReason reason, String via) {
        if (reason != Entity.RemovalReason.KILLED && reason != Entity.RemovalReason.DISCARDED) return false;
        Entity self = (Entity) (Object) this;
        if (!DefenseHandler.shouldVetoForcedIntervention(self)) return false;
        long now = System.currentTimeMillis();
        if (DEBUG_DEATH || now - lastLogAt >= LOG_INTERVAL_MS) {
            lastLogAt = now;
            StringBuilder sb = new StringBuilder(512);
            float health = self instanceof LivingEntity living ? living.getHealth() : 0.0f;
            sb.append("[InfiniteStats][RemovalVeto] forced removal cancelled via=").append(via)
                    .append(" entity=").append(self.getName().getString())
                    .append(" reason=").append(reason)
                    .append(" health=").append(health)
                    .append(" tick=").append(self.tickCount)
                    .append(" suppressed=").append(suppressedLogs);
            suppressedLogs = 0;
            sb.append("\n  caller stack:");
            StackTraceElement[] stack = new Throwable().getStackTrace();
            int printed = 0;
            for (StackTraceElement el : stack) {
                if (el.getClassName().startsWith("com.infinitestats.mixin.PlayerRemovalGuardMixin")) continue;
                sb.append("\n    at ").append(el);
                if (++printed >= 12) break;
            }
            System.out.println(sb);
        } else {
            suppressedLogs++;
        }
        return true;
    }
}
