package com.infinitestats.network.packet.bag;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;

/**
 * 客户端 → 服务器：滑动存入。
 * <p>
 * 在下方物品栏上按住左键滑过一批槽位，松手时把槽位下标一次发过来；
 * 服务端只认「容器 == 玩家背包」的槽位，逐格整组收进无尽背包。
 */
public final class SwipeDepositPacket {

    private static final int MAX = 64;

    private final int[] slots;

    public SwipeDepositPacket(int[] slots) {
        this.slots = slots;
    }

    public static void encode(SwipeDepositPacket msg, FriendlyByteBuf buf) {
        int n = Math.min(msg.slots.length, MAX);
        buf.writeVarInt(n);
        for (int i = 0; i < n; i++) {
            buf.writeVarInt(msg.slots[i]);
        }
    }

    public static SwipeDepositPacket decode(FriendlyByteBuf buf) {
        int n = Math.min(buf.readVarInt(), MAX);
        int[] slots = new int[n];
        for (int i = 0; i < n; i++) {
            slots[i] = buf.readVarInt();
        }
        return new SwipeDepositPacket(slots);
    }

    public static void handle(SwipeDepositPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            if (!com.infinitestats.bag.ItemBagActions.unlocked(player)) {
                player.displayClientMessage(
                        Component.translatable("message.infinitestats.bag.locked"), true);
                return;
            }
            com.infinitestats.bag.ItemBagActions.depositMenuSlots(player, msg.slots);
        });
        ctx.get().setPacketHandled(true);
    }
}
