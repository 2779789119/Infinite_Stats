package com.infinitestats.network.packet.crafting;

import com.infinitestats.crafting.PortableGuis;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;

/** 客户端请求打开随身末影箱（需已开启 portable_ender_chest 开关）。 */
public final class EnderChestOpenPacket {
    public EnderChestOpenPacket() {}

    public static void encode(EnderChestOpenPacket msg, FriendlyByteBuf buf) {
        // 无数据
    }

    public static EnderChestOpenPacket decode(FriendlyByteBuf buf) {
        return new EnderChestOpenPacket();
    }

    public static void handle(EnderChestOpenPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                if (!stats.isToggleActive("portable_ender_chest")) {
                    player.sendSystemMessage(
                            Component.translatable("message.infinitestats.ender_chest_locked"));
                    return;
                }
                PortableGuis.openEnderChest(player);
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
