package com.infinitestats.network.packet.furnace;

import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.sendOrePrioritySync;

/** 客户端请求当前矿石优先顺序与可加入矿石列表（客户端 → 服务器）。 */
public final class FurnaceOrePriorityRequestPacket {
    public FurnaceOrePriorityRequestPacket() {}

    public static void encode(FurnaceOrePriorityRequestPacket msg, FriendlyByteBuf buf) {}

    public static FurnaceOrePriorityRequestPacket decode(FriendlyByteBuf buf) {
        return new FurnaceOrePriorityRequestPacket();
    }

    public static void handle(FurnaceOrePriorityRequestPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats ->
                    sendOrePrioritySync(player, stats.getFurnaceData()));
        });
        ctx.get().setPacketHandled(true);
    }
}
