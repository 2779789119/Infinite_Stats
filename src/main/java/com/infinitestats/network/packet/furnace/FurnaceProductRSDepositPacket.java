package com.infinitestats.network.packet.furnace;

import com.infinitestats.furnace.FurnaceProductBufferMenu;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;

/** 成品仓：把成品储备箱中的成品存入 RS 网络。 */
public final class FurnaceProductRSDepositPacket {
    public FurnaceProductRSDepositPacket() {}

    public static void encode(FurnaceProductRSDepositPacket msg, FriendlyByteBuf buf) {
        // 无数据
    }

    public static FurnaceProductRSDepositPacket decode(FriendlyByteBuf buf) {
        return new FurnaceProductRSDepositPacket();
    }

    public static void handle(FurnaceProductRSDepositPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            if (player.containerMenu instanceof FurnaceProductBufferMenu m) m.depositToNetwork();
        });
        ctx.get().setPacketHandled(true);
    }
}
