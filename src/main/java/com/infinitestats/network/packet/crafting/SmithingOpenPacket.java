package com.infinitestats.network.packet.crafting;

import com.infinitestats.crafting.PortableGuis;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;

/** 客户端请求打开随身锻造台（需已开启 portable_smithing 开关）。 */
public final class SmithingOpenPacket {
    public SmithingOpenPacket() {}

    public static void encode(SmithingOpenPacket msg, FriendlyByteBuf buf) {
        // 无数据
    }

    public static SmithingOpenPacket decode(FriendlyByteBuf buf) {
        return new SmithingOpenPacket();
    }

    public static void handle(SmithingOpenPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                if (!stats.isToggleActive("portable_smithing")) {
                    player.sendSystemMessage(
                            Component.translatable("message.infinitestats.smithing_locked"));
                    return;
                }
                PortableGuis.openSmithing(player);
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
