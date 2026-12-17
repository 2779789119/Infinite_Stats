package com.infinitestats.mixin;

import com.infinitestats.handler.DefenseHandler;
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
 * 复用 {@link DefenseHandler#shouldVetoForcedIntervention(net.minecraft.world.entity.Entity)}：
 * 只要玩家仍在线、未走正常移除流程、<b>没有走过真实死亡流程</b>，且处于受保护状态
 * （无敌 / 自动复活 / 复活无敌窗口 / 免死拦截后的宽限窗口），就否决这次重生。
 * 不再要求血量必须大于 0 —— 对方先把血量直接写成 0 再调用重生同样会被挡下。
 * 正常死亡重生（死亡流程已放行）与其它场景（末地返回、普通传送）完全不受影响。
 */
@Mixin(PlayerList.class)
@SuppressWarnings("null")
public abstract class PlayerListRespawnMixin {

    private static final boolean DEBUG_DEATH = Boolean.getBoolean("infinitestats.debugDeath");
    private static final long LOG_INTERVAL_MS = 2000L;
    private static long lastLogAt = 0L;
    private static int suppressedLogs = 0;

    @Inject(
            method = "respawn(Lnet/minecraft/server/level/ServerPlayer;Z)Lnet/minecraft/server/level/ServerPlayer;",
            at = @At("HEAD"),
            cancellable = true
    )
    private void infinitestats$vetoForcedRespawn(ServerPlayer player, boolean keepEverything,
                                                 CallbackInfoReturnable<ServerPlayer> cir) {
        if (player == null) return;
        // 玩家自己从死亡界面点的重生（由 RespawnGuardMixin 打上标记）：放行，
        // 不再按「外部强制换实体」否决，否则死亡界面关不掉。
        if (DefenseHandler.isClientRespawnRequest(player)) {
            if (DEBUG_DEATH) {
                System.out.println("[infinitestats] pass client-requested respawn for player: "
                        + player.getName().getString() + " health=" + player.getHealth());
            }
            return;
        }
        if (!DefenseHandler.shouldVetoForcedIntervention(player)) return;

        long now = System.currentTimeMillis();
        if (DEBUG_DEATH || now - lastLogAt >= LOG_INTERVAL_MS) {
            lastLogAt = now;
            StringBuilder sb = new StringBuilder(512);
            sb.append("[InfiniteStats][RespawnVeto] forced respawn cancelled player=")
                    .append(player.getName().getString())
                    .append(" health=").append(player.getHealth())
                    .append(" keepEverything=").append(keepEverything)
                    .append(" tick=").append(player.tickCount)
                    .append(" suppressed=").append(suppressedLogs);
            suppressedLogs = 0;
            sb.append("\n  caller stack:");
            StackTraceElement[] stack = new Throwable().getStackTrace();
            int printed = 0;
            for (StackTraceElement el : stack) {
                if (el.getClassName().startsWith("com.infinitestats.mixin.PlayerListRespawnMixin")) continue;
                sb.append("\n    at ").append(el);
                if (++printed >= 12) break;
            }
            System.out.println(sb);
        } else {
            suppressedLogs++;
        }
        cir.setReturnValue(player);
    }
}
