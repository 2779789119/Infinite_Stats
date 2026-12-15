package com.infinitestats.network.packet.furnace;

import com.infinitestats.furnace.FurnaceFuelBufferMenu;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkHooks;
import java.util.function.Supplier;

/** 客户端请求打开燃料仓（需已开启 portable_furnace 开关）。 */
public final class FurnaceFuelOpenPacket {
    public FurnaceFuelOpenPacket() {}

    public static void encode(FurnaceFuelOpenPacket msg, FriendlyByteBuf buf) {
        // 无数据
    }

    public static FurnaceFuelOpenPacket decode(FriendlyByteBuf buf) {
        return new FurnaceFuelOpenPacket();
    }

    public static void handle(FurnaceFuelOpenPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                if (!stats.isToggleActive("portable_furnace")) return;
                NetworkHooks.openScreen(player,
                        new SimpleMenuProvider(
                                (id, inv, p) -> new FurnaceFuelBufferMenu(id, inv),
                                Component.translatable("screen.infinitestats.furnace.fuel_buffer")));
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
