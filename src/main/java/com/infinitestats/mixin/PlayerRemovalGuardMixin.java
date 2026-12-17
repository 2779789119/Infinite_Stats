package com.infinitestats.mixin;

import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 免死拦截后的「强制移除实体」否决。
 * <p>
 * 部分处决 / 强制击杀实现不走伤害与死亡流程，直接调用 {@code remove(KILLED)} /
 * {@code discard()}（或更底层的 {@code setRemoved}）把玩家实体从世界里抹掉。
 * 玩家处于免死保护（开启原地复活 / 无敌）且尚未真正进入死亡流程时，这些移除一律取消，
 * 避免角色被无声抹除、绕过复活与后续所有事件。
 * <p>
 * 只拦服务端、仍在线、未走过真实死亡流程的玩家；拒绝的原因也只限 KILLED / DISCARDED。
 * 正常死亡重生（已标记死亡流程）、登出（UNLOADED_WITH_PLAYER）、跨维度传送
 * （CHANGED_DIMENSION）等路径完全不受影响。
 */
@Mixin(Entity.class)
public abstract class PlayerRemovalGuardMixin {

    private static final boolean DEBUG_DEATH = Boolean.getBoolean("infinitestats.debugDeath");

    @Inject(method = "remove", at = @At("HEAD"), cancellable = true)
    private void infinitestats$vetoForcedRemove(Entity.RemovalReason reason, CallbackInfo ci) {
        if (shouldVeto(reason)) {
            ci.cancel();
        }
    }

    @Inject(method = "setRemoved", at = @At("HEAD"), cancellable = true, require = 0)
    private void infinitestats$vetoForcedSetRemoved(Entity.RemovalReason reason, CallbackInfo ci) {
        if (shouldVeto(reason)) {
            ci.cancel();
        }
    }

    private boolean shouldVeto(Entity.RemovalReason reason) {
        if (reason != Entity.RemovalReason.KILLED && reason != Entity.RemovalReason.DISCARDED) return false;
        Entity self = (Entity) (Object) this;
        if (!(self instanceof ServerPlayer player)) return false;
        if (player.level().isClientSide) return false;
        if (player.hasDisconnected()) return false;
        PlayerStats stats = player.getCapability(PlayerStatsProvider.PLAYER_STATS).resolve().orElse(null);
        if (stats == null) return false;
        if (stats.isDeathStarted()) return false;
        boolean guarded = stats.isToggleActive("auto_revive") || stats.isToggleActive("invincibility");
        if (!guarded) return false;
        if (DEBUG_DEATH) {
            System.out.println("[infinitestats] veto forced removal for guarded player: "
                    + player.getName().getString() + " reason=" + reason + " health=" + player.getHealth());
        }
        return true;
    }
}
