package com.infinitestats.mixin;

import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 免死拦截后的「强制重生」否决。
 * <p>
 * 部分处决类实现会在玩家被救活后，绕过 {@code die()} 直接下发死亡包并调用
 * {@code PlayerList#respawn} 把玩家强行换成一个新实体。角色明明还活着、死亡流程也没放行，
 * 这样换人只会让玩家白白吃一次死亡（掉物品、弹死亡界面、实体被移除重建）。
 * <p>
 * 判定口径：只要玩家<b>没有走过真实死亡流程</b>（{@code isDeathStarted()} 为 false），且处于
 * 免死保护（开启原地复活 / 无敌，或刚刚由本模组完成过免死拦截 / 零血恢复），就否决这次重生。
 * 不再要求血量必须大于 0 —— 对方先把血量直接写成 0 再调用重生同样会被挡下。
 * 正常死亡重生（死亡流程已放行）与其它场景（末地返回、普通传送）完全不受影响。
 */
@Mixin(PlayerList.class)
@SuppressWarnings("null")
public abstract class PlayerListRespawnMixin {

    private static final long GUARD_GRACE_TICKS = 40L;

    private static final boolean DEBUG_DEATH = Boolean.getBoolean("infinitestats.debugDeath");

    @Inject(
            method = "respawn(Lnet/minecraft/server/level/ServerPlayer;Z)Lnet/minecraft/server/level/ServerPlayer;",
            at = @At("HEAD"),
            cancellable = true
    )
    private void infinitestats$vetoForcedRespawn(ServerPlayer player, boolean keepEverything,
                                                 CallbackInfoReturnable<ServerPlayer> cir) {
        if (player == null || player.isRemoved()) return;
        if (player.level().isClientSide) return;
        if (player.hasDisconnected()) return;
        PlayerStats stats = player.getCapability(PlayerStatsProvider.PLAYER_STATS).resolve().orElse(null);
        if (stats == null) return;
        if (stats.isDeathStarted()) return;
        boolean guarded = stats.isToggleActive("auto_revive")
                || stats.isToggleActive("invincibility")
                || stats.isRecentDeathGuard(player.tickCount, GUARD_GRACE_TICKS);
        if (!guarded) return;

        if (DEBUG_DEATH) {
            System.out.println("[infinitestats] veto forced respawn for guarded player: "
                    + player.getName().getString() + " health=" + player.getHealth());
        }
        cir.setReturnValue(player);
    }
}
