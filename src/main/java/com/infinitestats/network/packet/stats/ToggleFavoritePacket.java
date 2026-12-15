package com.infinitestats.network.packet.stats;

import com.infinitestats.stats.PlayerStatsProvider;
import com.infinitestats.stats.StatType;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.syncToClient;

// 熔炉「补矿 / 补燃料」两个包已拆成独立文件：network/c2s/FurnaceRSRefill*.java

/**
 * 收藏切换：切换属性的收藏状态（客户端 → 服务器）。
 */
public final class ToggleFavoritePacket {
    private final String statId;

    public ToggleFavoritePacket(String statId) { this.statId = statId; }

    public static void encode(ToggleFavoritePacket msg, FriendlyByteBuf buf) {
        buf.writeUtf(msg.statId);
    }

    public static ToggleFavoritePacket decode(FriendlyByteBuf buf) {
        return new ToggleFavoritePacket(buf.readUtf());
    }

    public static void handle(ToggleFavoritePacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(
                    stats -> {
                        if (StatType.fromId(msg.statId) == null) return;
                        stats.toggleFavorite(msg.statId);
                        syncToClient(player);
                    });
        });
        ctx.get().setPacketHandled(true);
    }
}
