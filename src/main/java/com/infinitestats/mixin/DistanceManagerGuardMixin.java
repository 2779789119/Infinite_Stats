package com.infinitestats.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.objects.ObjectSet;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 区块追踪层对「玩家登记缺失」的兜底。
 * <p>
 * 原版 {@code DistanceManager#removePlayer(SectionPos, ServerPlayer)} 直接对
 * {@code playersPerChunk.get(chunkPos)} 的结果调用 {@code remove()}。当玩家实体被第三方
 * 模组从世界/区块追踪里直接擦除（绕过正常的 remove 流程，例如无限伤害后「抹除存在」
 * 类攻击），玩家连接还在、移动包照常进来，但该区段登记已经没了：
 * {@code ChunkMap.move} 再次调用这里时 {@code objectset} 为 {@code null}，整个位置包处理
 * 抛 NPE 并被吞掉 —— 客户端表现为模型异常、打不开背包。
 * <p>
 * 这里在入口检查条目是否存在：不存在时直接跳过并把玩家实体状态与调用栈写进
 * {@code [InfiniteStats][ChunkTrack]} 日志，避免 NPE 继续吞掉位置包。
 */
@Mixin(DistanceManager.class)
@SuppressWarnings("null")
public abstract class DistanceManagerGuardMixin {

    @Shadow
    Long2ObjectMap<ObjectSet<ServerPlayer>> playersPerChunk;

    private static final long LOG_INTERVAL_MS = 2000L;
    private static long lastLogAt = 0L;
    private static int suppressedLogs = 0;

    @Inject(
            method = "removePlayer(Lnet/minecraft/core/SectionPos;Lnet/minecraft/server/level/ServerPlayer;)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void infinitestats$guardMissingPlayerChunkEntry(SectionPos sectionPos, ServerPlayer player,
                                                            CallbackInfo ci) {
        if (sectionPos == null || player == null || this.playersPerChunk == null) return;
        long chunkKey = sectionPos.chunk().toLong();
        if (this.playersPerChunk.get(chunkKey) != null) return;

        long now = System.currentTimeMillis();
        if (now - lastLogAt >= LOG_INTERVAL_MS) {
            lastLogAt = now;
            StringBuilder sb = new StringBuilder(896);
            sb.append("[InfiniteStats][ChunkTrack] removePlayer skipped: no playersPerChunk entry section=")
                    .append(sectionPos)
                    .append(" chunkKey=").append(chunkKey)
                    .append(" player=").append(player.getName().getString())
                    .append(" hash=").append(Integer.toHexString(System.identityHashCode(player)))
                    .append(" id=").append(player.getId())
                    .append(" pos=").append(String.format("%.2f,%.2f,%.2f",
                            player.getX(), player.getY(), player.getZ()))
                    .append(" lastSection=").append(player.getLastSectionPos())
                    .append(" removed=").append(player.isRemoved())
                    .append(" removal=").append(player.getRemovalReason())
                    .append(" health=").append(player.getHealth())
                    .append(" disconnected=").append(player.hasDisconnected())
                    .append(" trackedChunks=").append(this.playersPerChunk.size())
                    .append(" suppressed=").append(suppressedLogs);
            suppressedLogs = 0;
            if (player.level() != null) {
                Entity inLevel = player.level().getEntity(player.getId());
                sb.append("\n  inEntityManager=").append(inLevel == player ? "self"
                        : (inLevel == null ? "null" : inLevel.getClass().getName()
                                + "@" + Integer.toHexString(System.identityHashCode(inLevel))));
                if (player.level() instanceof ServerLevel serverLevel) {
                    sb.append(" inLevelPlayersList=").append(serverLevel.players().contains(player))
                            .append(" dimension=").append(serverLevel.dimension().location());
                }
            }
            sb.append("\n  caller stack:");
            StackTraceElement[] stack = new Throwable().getStackTrace();
            int printed = 0;
            for (StackTraceElement el : stack) {
                if (el.getClassName().startsWith("com.infinitestats.mixin.DistanceManagerGuardMixin")) continue;
                sb.append("\n    at ").append(el);
                if (++printed >= 12) break;
            }
            System.out.println(sb);
        } else {
            suppressedLogs++;
        }
        ci.cancel();
    }
}
