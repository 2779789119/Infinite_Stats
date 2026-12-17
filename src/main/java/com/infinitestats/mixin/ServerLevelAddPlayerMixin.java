package com.infinitestats.mixin;

import com.infinitestats.handler.DefenseHandler;
import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 同 UUID 玩家实体重复加入的保护。
 * <p>
 * 原版 {@code ServerLevel#addPlayer} 在发现同 UUID 的旧实体时，会先按 {@code DISCARDED}
 * 移除旧实体，再添加新实体。但本模组的「否决强制干预」可能在旧实体处于保护状态
 * （无敌 / 自动复活 / 复活无敌窗口 / 免死宽限）时取消那次移除，于是旧实体留在
 * {@code PersistentEntitySectionManager} 里，新实体因 UUID 重复被拒绝加入 ——
 * 结果同一 UUID 同时存在两份玩家实体：{@code DistanceManager} 的区块票据状态损坏，
 * 之后每条移动包都抛 NPE，客户端表现为模型异常、打不开背包。
 * <p>
 * 这里在 {@code addPlayer} 入口统一兜底：
 * <ul>
 *   <li>新实体就是已经在世界里的那个对象（同一对象被重复加入）：取消，避免原版先移除自己再重加；</li>
 *   <li>旧实体是受本模组保护的玩家（其移除会被否决）：取消本次添加，保留旧实体，不让双份实体出现；</li>
 *   <li>其余情况维持原版「移除旧实体 + 添加新实体」的行为。</li>
 * </ul>
 * 同时默认输出 {@code [InfiniteStats][DupPlayer]} 诊断日志（含调用栈与两者状态），便于定位
 * 是哪个模组在以这种方式替换玩家实体。
 */
@Mixin(ServerLevel.class)
@SuppressWarnings("null")
public abstract class ServerLevelAddPlayerMixin {

    private static final long LOG_INTERVAL_MS = 2000L;
    private static long lastLogAt = 0L;
    private static int suppressedLogs = 0;

    @Inject(
            method = "addPlayer(Lnet/minecraft/server/level/ServerPlayer;)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void infinitestats$guardDuplicatePlayerAdd(ServerPlayer incoming, CallbackInfo ci) {
        if (incoming == null) return;
        ServerLevel self = (ServerLevel) (Object) this;
        Entity existing = self.getEntities().get(incoming.getUUID());
        if (existing == null) return;

        boolean sameObject = existing == incoming;
        boolean guarded = !sameObject
                && existing instanceof ServerPlayer oldPlayer
                && DefenseHandler.shouldVetoForcedIntervention(oldPlayer);
        boolean cancel = sameObject || guarded;

        long now = System.currentTimeMillis();
        if (now - lastLogAt >= LOG_INTERVAL_MS) {
            lastLogAt = now;
            StringBuilder sb = new StringBuilder(1024);
            sb.append("[InfiniteStats][DupPlayer] addPlayer collision uuid=").append(incoming.getUUID())
                    .append(" level=").append(self.dimension().location())
                    .append(" sameObject=").append(sameObject)
                    .append(" guarded=").append(guarded)
                    .append(" action=").append(cancel ? "VETO" : "ALLOW_VANILLA_REPLACE")
                    .append(" suppressed=").append(suppressedLogs);
            suppressedLogs = 0;
            sb.append("\n  incoming: ").append(describe(incoming));
            sb.append("\n  existing: ").append(describe(existing));
            if (existing instanceof ServerPlayer oldPlayer) {
                sb.append("\n  existingProtection: shouldVeto=")
                        .append(DefenseHandler.shouldVetoForcedIntervention(oldPlayer));
                PlayerStats stats = oldPlayer.getCapability(PlayerStatsProvider.PLAYER_STATS).resolve().orElse(null);
                if (stats != null) {
                    sb.append(" invincibility=").append(stats.isToggleActive("invincibility"))
                            .append(" autoRevive=").append(stats.isToggleActive("auto_revive"))
                            .append(" reviveInvuln=").append(DefenseHandler.isReviveInvulnerable(oldPlayer, stats))
                            .append(" recentDeathGuard=")
                            .append(stats.isRecentDeathGuard(oldPlayer.tickCount,
                                    DefenseHandler.FORCED_VETO_GRACE_TICKS))
                            .append(" deathStarted=").append(stats.isDeathStarted());
                } else {
                    sb.append(" stats=null");
                }
            }
            sb.append("\n  caller stack:");
            StackTraceElement[] stack = new Throwable().getStackTrace();
            int printed = 0;
            for (StackTraceElement el : stack) {
                if (el.getClassName().startsWith("com.infinitestats.mixin.ServerLevelAddPlayerMixin")) continue;
                sb.append("\n    at ").append(el);
                if (++printed >= 15) break;
            }
            System.out.println(sb);
        } else {
            suppressedLogs++;
        }

        if (cancel) {
            ci.cancel();
        }
    }

    private static String describe(Entity entity) {
        StringBuilder sb = new StringBuilder(160);
        sb.append(entity.getClass().getName())
                .append(" hash=").append(Integer.toHexString(System.identityHashCode(entity)))
                .append(" id=").append(entity.getId())
                .append(" removed=").append(entity.isRemoved())
                .append(" removal=").append(entity.getRemovalReason())
                .append(" pos=").append(String.format("%.2f,%.2f,%.2f", entity.getX(), entity.getY(), entity.getZ()));
        if (entity instanceof ServerPlayer player) {
            sb.append(" health=").append(player.getHealth())
                    .append(" maxHealth=").append(player.getMaxHealth())
                    .append(" deadOrDying=").append(player.isDeadOrDying())
                    .append(" disconnected=").append(player.hasDisconnected())
                    .append(" tickCount=").append(player.tickCount);
        }
        return sb.toString();
    }
}
