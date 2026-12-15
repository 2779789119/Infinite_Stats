package com.infinitestats.network.c2s;

import com.infinitestats.crafting.PortableCraftingMenu;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** 随身工作台：切换「成品直接进背包」。 */
public final class CraftingOutputModePacket {

    public CraftingOutputModePacket() {
    }

    public static void encode(CraftingOutputModePacket msg, FriendlyByteBuf buf) {
    }

    public static CraftingOutputModePacket decode(FriendlyByteBuf buf) {
        return new CraftingOutputModePacket();
    }

    public static void handle(CraftingOutputModePacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            if (player.containerMenu instanceof PortableCraftingMenu m) m.toggleOutputToStorage();
        });
        ctx.get().setPacketHandled(true);
    }
}
