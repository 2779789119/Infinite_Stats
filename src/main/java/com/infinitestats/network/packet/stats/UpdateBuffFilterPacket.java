package com.infinitestats.network.packet.stats;

import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.syncToClient;
import java.util.*;

/**
 * Buff 过滤列表更新数据包（名单 + 模式 + 保护模式的死亡重生继承开关一起提交）
 */
public final class UpdateBuffFilterPacket {
    private final boolean useBlacklist;
    private final Set<String> effectIds;
    private final boolean protectAcrossDeath;

    public UpdateBuffFilterPacket(boolean useBlacklist, Set<String> effectIds, boolean protectAcrossDeath) {
        this.useBlacklist = useBlacklist;
        this.effectIds = effectIds;
        this.protectAcrossDeath = protectAcrossDeath;
    }

    public static void encode(UpdateBuffFilterPacket msg, FriendlyByteBuf buf) {
        buf.writeBoolean(msg.useBlacklist);
        buf.writeVarInt(msg.effectIds.size());
        for (String id : msg.effectIds) {
            buf.writeUtf(id);
        }
        buf.writeBoolean(msg.protectAcrossDeath);
    }

    public static UpdateBuffFilterPacket decode(FriendlyByteBuf buf) {
        boolean useBlacklist = buf.readBoolean();
        int count = buf.readVarInt();
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < count; i++) {
            ids.add(buf.readUtf());
        }
        boolean protectAcrossDeath = buf.readBoolean();
        return new UpdateBuffFilterPacket(useBlacklist, ids, protectAcrossDeath);
    }

    public static void handle(UpdateBuffFilterPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;

            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                stats.setBuffFilterList(new HashSet<>(msg.effectIds), msg.useBlacklist);
                stats.setProtectAcrossDeath(msg.protectAcrossDeath);
                // 同步回客户端
                syncToClient(player);
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
