package com.infinitestats.network.packet.furnace;

import com.infinitestats.furnace.FurnaceOrePriorityMenu;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkHooks;
import java.util.function.Supplier;

/** 打开“矿石优先顺序”界面（客户端 → 服务器）。 */
public final class FurnaceOrePriorityOpenPacket {
    public FurnaceOrePriorityOpenPacket() {}

    public static void encode(FurnaceOrePriorityOpenPacket msg, FriendlyByteBuf buf) {}

    public static FurnaceOrePriorityOpenPacket decode(FriendlyByteBuf buf) {
        return new FurnaceOrePriorityOpenPacket();
    }

    public static void handle(FurnaceOrePriorityOpenPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                if (!stats.isToggleActive("portable_furnace")) return;
                NetworkHooks.openScreen(player,
                        new SimpleMenuProvider(
                                (windowId, inv, p) -> new FurnaceOrePriorityMenu(windowId, inv),
                                Component.translatable("gui.infinitestats.furnace.ore_priority.title")),
                        BlockPos.ZERO);
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
