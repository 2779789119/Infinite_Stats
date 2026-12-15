package com.infinitestats.network.packet.furnace;

import com.infinitestats.furnace.FurnaceProductBufferMenu;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkHooks;
import java.util.function.Supplier;

/** 客户端请求打开成品仓（需已开启 portable_furnace 开关）。 */
public final class FurnaceProductOpenPacket {
    public FurnaceProductOpenPacket() {}

    public static void encode(FurnaceProductOpenPacket msg, FriendlyByteBuf buf) {
        // 无数据
    }

    public static FurnaceProductOpenPacket decode(FriendlyByteBuf buf) {
        return new FurnaceProductOpenPacket();
    }

    public static void handle(FurnaceProductOpenPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                if (!stats.isToggleActive("portable_furnace")) return;
                NetworkHooks.openScreen(player,
                        new SimpleMenuProvider(
                                (id, inv, p) -> new FurnaceProductBufferMenu(id, inv),
                                Component.translatable("screen.infinitestats.furnace.product_buffer")));
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
