package com.infinitestats.network.packet.stats;

import com.infinitestats.stats.PlayerStatsProvider;
import com.infinitestats.handler.AttributeHandler;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.syncToClient;

/**
 * 全部重置数据包
 */
public final class ResetAllPacket {
    public ResetAllPacket() {}

    public static void encode(ResetAllPacket msg, FriendlyByteBuf buf) {
        // 无数据
    }

    public static ResetAllPacket decode(FriendlyByteBuf buf) {
        return new ResetAllPacket();
    }

    public static void handle(ResetAllPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;

            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                stats.resetAllPoints();
                syncToClient(player);
                AttributeHandler.applyAllAttributes(player, stats);
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
