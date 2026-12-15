package com.infinitestats.network.packet.stats;

import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.syncToClient;
import java.util.*;

/**
 * 攻击附带效果更新数据包（作用自身名单 / 作用目标名单，各自带持续时长与等级）。
 */
public final class UpdateAttackEffectsPacket {
    private final Set<String> selfIds;
    private final Set<String> targetIds;
    private final int selfDuration;
    private final int selfAmplifier;
    private final int targetDuration;
    private final int targetAmplifier;

    public UpdateAttackEffectsPacket(Set<String> selfIds, Set<String> targetIds,
                                     int selfDuration, int selfAmplifier,
                                     int targetDuration, int targetAmplifier) {
        this.selfIds = selfIds;
        this.targetIds = targetIds;
        this.selfDuration = selfDuration;
        this.selfAmplifier = selfAmplifier;
        this.targetDuration = targetDuration;
        this.targetAmplifier = targetAmplifier;
    }

    public static void encode(UpdateAttackEffectsPacket msg, FriendlyByteBuf buf) {
        Set<String> self = msg.selfIds != null ? msg.selfIds : Set.of();
        buf.writeVarInt(self.size());
        for (String id : self) {
            buf.writeUtf(id);
        }
        Set<String> target = msg.targetIds != null ? msg.targetIds : Set.of();
        buf.writeVarInt(target.size());
        for (String id : target) {
            buf.writeUtf(id);
        }
        buf.writeVarInt(msg.selfDuration);
        buf.writeVarInt(msg.selfAmplifier);
        buf.writeVarInt(msg.targetDuration);
        buf.writeVarInt(msg.targetAmplifier);
    }

    public static UpdateAttackEffectsPacket decode(FriendlyByteBuf buf) {
        int selfCount = buf.readVarInt();
        Set<String> selfIds = new HashSet<>();
        for (int i = 0; i < selfCount; i++) {
            selfIds.add(buf.readUtf());
        }
        int targetCount = buf.readVarInt();
        Set<String> targetIds = new HashSet<>();
        for (int i = 0; i < targetCount; i++) {
            targetIds.add(buf.readUtf());
        }
        int selfDuration = buf.readVarInt();
        int selfAmplifier = buf.readVarInt();
        int targetDuration = buf.readVarInt();
        int targetAmplifier = buf.readVarInt();
        return new UpdateAttackEffectsPacket(selfIds, targetIds,
                selfDuration, selfAmplifier, targetDuration, targetAmplifier);
    }

    public static void handle(UpdateAttackEffectsPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;

            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                // 服务端只认合法效果 ID（PlayerStats 内部会过滤通配 / 非法 ID），
                // 时长与等级也在 setter 里夹到合法区间，避免客户端塞进异常值。
                stats.setAttackEffectsSelf(new HashSet<>(msg.selfIds));
                stats.setAttackEffectsTarget(new HashSet<>(msg.targetIds));
                stats.setAttackEffectDuration(true, msg.selfDuration);
                stats.setAttackEffectAmplifier(true, msg.selfAmplifier);
                stats.setAttackEffectDuration(false, msg.targetDuration);
                stats.setAttackEffectAmplifier(false, msg.targetAmplifier);
                // 同步回客户端
                syncToClient(player);
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
