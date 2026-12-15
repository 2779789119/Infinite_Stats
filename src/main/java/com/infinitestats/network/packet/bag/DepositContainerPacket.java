package com.infinitestats.network.packet.bag;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;

/**
 * 客户端 → 服务器：把<b>当前打开的那个容器</b>里的东西一键收进无尽背包。
 * <p>
 * 只搬容器自己的槽位，玩家背包不动；合成结果槽也跳过（直接拿会绕过材料消耗）。
 */
public final class DepositContainerPacket {

    public DepositContainerPacket() {
    }

    public static void encode(DepositContainerPacket msg, FriendlyByteBuf buf) {
    }

    public static DepositContainerPacket decode(FriendlyByteBuf buf) {
        return new DepositContainerPacket();
    }

    public static void handle(DepositContainerPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            if (!com.infinitestats.bag.ItemBagActions.unlocked(player)) {
                player.displayClientMessage(
                        Component.translatable("message.infinitestats.bag.locked"), true);
                return;
            }
            int moved = com.infinitestats.bag.ItemBagActions.depositOpenContainer(player);
            player.displayClientMessage(moved > 0
                    ? Component.translatable("message.infinitestats.bag.stored_container", moved)
                    : Component.translatable("message.infinitestats.bag.nothing_to_deposit"), true);
        });
        ctx.get().setPacketHandled(true);
    }
}
