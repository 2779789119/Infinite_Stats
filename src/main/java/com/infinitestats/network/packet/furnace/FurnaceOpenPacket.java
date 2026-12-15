package com.infinitestats.network.packet.furnace;

import com.infinitestats.furnace.PortableFurnaceMenu;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkHooks;
import java.util.function.Supplier;

/** 客户端请求打开便携式熔炉（需已开启 portable_furnace 开关）。 */
public final class FurnaceOpenPacket {
    public FurnaceOpenPacket() {}

    public static void encode(FurnaceOpenPacket msg, FriendlyByteBuf buf) {
        // 无数据
    }

    public static FurnaceOpenPacket decode(FriendlyByteBuf buf) {
        return new FurnaceOpenPacket();
    }

    public static void handle(FurnaceOpenPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                if (!stats.isToggleActive("portable_furnace")) return;
                NetworkHooks.openScreen(player,
                        new SimpleMenuProvider(
                                (id, inv, p) -> new PortableFurnaceMenu(id, inv),
                                Component.translatable("screen.infinitestats.furnace")));
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
