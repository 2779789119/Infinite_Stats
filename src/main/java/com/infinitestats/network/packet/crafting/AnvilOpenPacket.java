package com.infinitestats.network.packet.crafting;

import com.infinitestats.crafting.PortableAnvil;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;

/** 客户端请求打开随身铁砧（需已开启 portable_anvil 开关）。 */
public final class AnvilOpenPacket {
    public AnvilOpenPacket() {}

    public static void encode(AnvilOpenPacket msg, FriendlyByteBuf buf) {
        // 无数据
    }

    public static AnvilOpenPacket decode(FriendlyByteBuf buf) {
        return new AnvilOpenPacket();
    }

    public static void handle(AnvilOpenPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                if (!stats.isToggleActive("portable_anvil")) {
                    player.sendSystemMessage(Component.literal("未激活『随身铁砧』属性，无法打开随身铁砧"));
                    return;
                }
                PortableAnvil.open(player);
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
