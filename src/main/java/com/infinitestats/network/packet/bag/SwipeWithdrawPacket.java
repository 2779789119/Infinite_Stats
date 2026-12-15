package com.infinitestats.network.packet.bag;

import com.infinitestats.bag.BagCodec;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import java.util.*;

/**
 * 客户端 → 服务器：滑动取出。
 * <p>
 * 在无尽背包网格上按住左键滑过一批物品，松手时一次性发过来；服务端每件取一组
 * （按物品自身的堆叠上限），最后只同步一次背包 —— 滑 20 格发 20 个包会把两端都拖死。
 * <p>
 * 数量单独用 {@code writeVarInt} 写：{@code FriendlyByteBuf#writeItem} 用 byte 存数量，
 * 堆叠到 128 以上会变成负数（这个坑之前踩过一次），所以原型只发 1 个。
 */
public final class SwipeWithdrawPacket {

    /** 一次最多带多少种物品：滑一整屏也就 70 格，再多就是异常数据了。 */
    private static final int MAX = 128;

    private final List<ItemStack> templates;
    private final boolean network;

    public SwipeWithdrawPacket(List<ItemStack> templates, boolean network) {
        this.templates = templates;
        this.network = network;
    }

    public static void encode(SwipeWithdrawPacket msg, FriendlyByteBuf buf) {
        buf.writeBoolean(msg.network);
        int n = Math.min(msg.templates.size(), MAX);
        buf.writeVarInt(n);
        for (int i = 0; i < n; i++) {
            ItemStack stack = msg.templates.get(i);
            BagCodec.writeStack(buf, stack.isEmpty() ? ItemStack.EMPTY : stack.copyWithCount(1));
            buf.writeVarInt(stack.getCount());
        }
    }

    public static SwipeWithdrawPacket decode(FriendlyByteBuf buf) {
        boolean network = buf.readBoolean();
        int n = Math.min(buf.readVarInt(), MAX);
        List<ItemStack> list = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            ItemStack stack = BagCodec.readStack(buf);
            int amount = buf.readVarInt();
            if (stack.isEmpty() || amount <= 0) {
                list.add(ItemStack.EMPTY);
                continue;
            }
            list.add(stack.copyWithCount(amount));
        }
        return new SwipeWithdrawPacket(list, network);
    }

    public static void handle(SwipeWithdrawPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            if (!com.infinitestats.bag.ItemBagActions.unlocked(player)) {
                player.displayClientMessage(
                        Component.translatable("message.infinitestats.bag.locked"), true);
                return;
            }
            com.infinitestats.bag.ItemBagActions.withdrawSwipe(player, msg.templates, msg.network);
        });
        ctx.get().setPacketHandled(true);
    }
}
