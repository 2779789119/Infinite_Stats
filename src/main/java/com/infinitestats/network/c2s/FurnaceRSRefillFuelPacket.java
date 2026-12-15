package com.infinitestats.network.c2s;

import com.infinitestats.furnace.PortableFurnaceMenu;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** 熔炉：从 RS 网络提取燃料补入燃料槽。 */
public final class FurnaceRSRefillFuelPacket {

    public FurnaceRSRefillFuelPacket() {
    }

    public static void encode(FurnaceRSRefillFuelPacket msg, FriendlyByteBuf buf) {
    }

    public static FurnaceRSRefillFuelPacket decode(FriendlyByteBuf buf) {
        return new FurnaceRSRefillFuelPacket();
    }

    public static void handle(FurnaceRSRefillFuelPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            if (player.containerMenu instanceof PortableFurnaceMenu m) m.refillFuelFromNetwork();
        });
        ctx.get().setPacketHandled(true);
    }
}
