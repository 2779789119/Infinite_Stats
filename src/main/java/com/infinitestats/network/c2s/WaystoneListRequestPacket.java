package com.infinitestats.network.c2s;

import com.infinitestats.compat.WaystonesCompat;
import com.infinitestats.network.NetworkHandler;
import com.infinitestats.network.s2c.WaystoneListPacket;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;

import java.util.function.Supplier;

/** 传送石碑：请求已激活列表（客户端 → 服务端）。 */
public final class WaystoneListRequestPacket {

    public WaystoneListRequestPacket() {
    }

    public static void encode(WaystoneListRequestPacket msg, FriendlyByteBuf buf) {
        // 无字段
    }

    public static WaystoneListRequestPacket decode(FriendlyByteBuf buf) {
        return new WaystoneListRequestPacket();
    }

    public static void handle(WaystoneListRequestPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new WaystoneListPacket(WaystonesCompat.getActivated(player)));
        });
        ctx.get().setPacketHandled(true);
    }
}
