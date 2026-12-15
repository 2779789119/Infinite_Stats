package com.infinitestats.network.c2s;

import com.infinitestats.crafting.PortableCraftingMenu;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** 工作台：切换复制模式（网格里的任意物品原样复制，且不消耗材料）。 */
public final class CraftingCopyModePacket {

    public CraftingCopyModePacket() {
    }

    public static void encode(CraftingCopyModePacket msg, FriendlyByteBuf buf) {
    }

    public static CraftingCopyModePacket decode(FriendlyByteBuf buf) {
        return new CraftingCopyModePacket();
    }

    public static void handle(CraftingCopyModePacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            if (player.containerMenu instanceof PortableCraftingMenu m) m.toggleCopyMode();
        });
        ctx.get().setPacketHandled(true);
    }
}
