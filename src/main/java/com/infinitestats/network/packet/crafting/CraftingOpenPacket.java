package com.infinitestats.network.packet.crafting;

import com.infinitestats.crafting.PortableCraftingMenu;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkHooks;
import java.util.function.Supplier;

/** 客户端请求打开随身工作台（需已开启 portable_crafting 开关）。 */
public final class CraftingOpenPacket {
    public CraftingOpenPacket() {}

    public static void encode(CraftingOpenPacket msg, FriendlyByteBuf buf) {
        // 无数据
    }

    public static CraftingOpenPacket decode(FriendlyByteBuf buf) {
        return new CraftingOpenPacket();
    }

    public static void handle(CraftingOpenPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                if (!stats.isToggleActive("portable_crafting")) {
                    player.sendSystemMessage(Component.literal("未激活『内置工作台』属性，无法打开随身工作台"));
                    return;
                }
                NetworkHooks.openScreen(player,
                        new SimpleMenuProvider(
                                (id, inv, p) -> new PortableCraftingMenu(id, inv),
                                Component.translatable("container.crafting")));
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
