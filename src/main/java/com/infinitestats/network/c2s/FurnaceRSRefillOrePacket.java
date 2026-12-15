package com.infinitestats.network.c2s;

import com.infinitestats.furnace.PortableFurnaceMenu;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** 熔炉：从 RS 网络提取可熔炼矿物补入输入槽。 */
public final class FurnaceRSRefillOrePacket {

    public FurnaceRSRefillOrePacket() {
    }

    public static void encode(FurnaceRSRefillOrePacket msg, FriendlyByteBuf buf) {
    }

    public static FurnaceRSRefillOrePacket decode(FriendlyByteBuf buf) {
        return new FurnaceRSRefillOrePacket();
    }

    public static void handle(FurnaceRSRefillOrePacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            if (player.containerMenu instanceof PortableFurnaceMenu m) m.refillOreFromNetwork();
        });
        ctx.get().setPacketHandled(true);
    }
}
