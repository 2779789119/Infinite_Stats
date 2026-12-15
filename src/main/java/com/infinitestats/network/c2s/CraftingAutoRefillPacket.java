package com.infinitestats.network.c2s;

import com.infinitestats.crafting.PortableCraftingMenu;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** 工作台：切换「取出成品后自动补料」（随身工作台与原版工作台共用）。 */
public final class CraftingAutoRefillPacket {

    public CraftingAutoRefillPacket() {
    }

    public static void encode(CraftingAutoRefillPacket msg, FriendlyByteBuf buf) {
    }

    public static CraftingAutoRefillPacket decode(FriendlyByteBuf buf) {
        return new CraftingAutoRefillPacket();
    }

    public static void handle(CraftingAutoRefillPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            if (player.containerMenu instanceof PortableCraftingMenu m) m.toggleCraftingAutoRefill();
        });
        ctx.get().setPacketHandled(true);
    }
}
