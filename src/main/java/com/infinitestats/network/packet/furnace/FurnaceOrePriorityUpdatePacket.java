package com.infinitestats.network.packet.furnace;

import com.infinitestats.furnace.PlayerFurnaceData;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.sendOrePrioritySync;
import java.util.*;

/** 客户端提交新的矿石优先顺序列表（客户端 → 服务器）。 */
public final class FurnaceOrePriorityUpdatePacket {
    public final List<String> priority;

    public FurnaceOrePriorityUpdatePacket(List<String> priority) {
        this.priority = priority;
    }

    public static void encode(FurnaceOrePriorityUpdatePacket msg, FriendlyByteBuf buf) {
        buf.writeVarInt(msg.priority.size());
        for (String id : msg.priority) buf.writeUtf(id);
    }

    public static FurnaceOrePriorityUpdatePacket decode(FriendlyByteBuf buf) {
        int n = buf.readVarInt();
        List<String> priority = new ArrayList<>();
        for (int i = 0; i < n; i++) priority.add(buf.readUtf());
        return new FurnaceOrePriorityUpdatePacket(priority);
    }

    public static void handle(FurnaceOrePriorityUpdatePacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                PlayerFurnaceData furnace = stats.getFurnaceData();
                furnace.setOrePriorityIds(msg.priority);
                sendOrePrioritySync(player, furnace);
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
