package com.infinitestats.network.c2s;

import com.infinitestats.furnace.PortableFurnaceMenu;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** 熔炉：把产物槽的成品存进 RS 网络。 */
public final class FurnaceRSDepositPacket {

    public FurnaceRSDepositPacket() {
    }

    public static void encode(FurnaceRSDepositPacket msg, FriendlyByteBuf buf) {
    }

    public static FurnaceRSDepositPacket decode(FriendlyByteBuf buf) {
        return new FurnaceRSDepositPacket();
    }

    public static void handle(FurnaceRSDepositPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            if (player.containerMenu instanceof PortableFurnaceMenu m) m.depositProductsToNetwork();
        });
        ctx.get().setPacketHandled(true);
    }
}
