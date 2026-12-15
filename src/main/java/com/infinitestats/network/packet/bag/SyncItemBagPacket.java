package com.infinitestats.network.packet.bag;

import com.infinitestats.bag.BagCodec;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import java.util.*;

/**
 * 服务器 → 客户端：背包内容，按批发送。
 * <p>
 * 条目可能上千，单包会撞上 Forge 的包大小上限，因此 {@code first}/{@code last}
 * 标出一次全量同步的边界，客户端在 {@code first} 时先清空。
 */
public final class SyncItemBagPacket {
    private final byte source;
    private final List<ItemStack> items;
    /** 与 {@link #items} 一一对应的存入时间（毫秒），0 = 没有记录。 */
    private final long[] inserted;
    /** 与 {@link #items} 一一对应的修改时间（毫秒），0 = 没有记录。 */
    private final long[] modified;
    private final boolean first;
    private final boolean last;
    /** 该类数据的真实种类数（网络标签页可能只发了前 N 种，界面据此提示「仅显示前 N 种」）。 */
    private final int totalKinds;

    public SyncItemBagPacket(byte source, List<ItemStack> items,
                             boolean first, boolean last, int totalKinds) {
        this(source, items, null, null, first, last, totalKinds);
    }

    public SyncItemBagPacket(byte source, List<ItemStack> items,
                             long[] inserted, long[] modified,
                             boolean first, boolean last, int totalKinds) {
        this.source = source;
        this.items = items == null ? List.of() : items;
        this.inserted = inserted;
        this.modified = modified;
        this.first = first;
        this.last = last;
        this.totalKinds = totalKinds;
    }

    private static long timeAt(long[] times, int index) {
        return times != null && index < times.length ? times[index] : 0L;
    }

    public static void encode(SyncItemBagPacket msg, FriendlyByteBuf buf) {
        buf.writeByte(msg.source);
        buf.writeVarInt(msg.items.size());
        for (int i = 0; i < msg.items.size(); i++) {
            ItemStack stack = msg.items.get(i);
            if (stack == null || stack.isEmpty()) {
                // 占位，保证每个条目都有「原型 + 数量 + 两个时间」四段，解码时不会错位
                BagCodec.writeStack(buf, ItemStack.EMPTY);
                buf.writeVarInt(0);
                buf.writeLong(0L);
                buf.writeLong(0L);
                continue;
            }
            // 数量用 varint 单独发（Forge 的 writeItem 用 byte 写数量，超过 127 会变负）；
            // 原型改走 BagCodec 的完整 NBT（含 ForgeCaps），模组特殊物品不会丢数据 / 取不出来。
            ItemStack proto = stack.copy();
            int count = proto.getCount();
            proto.setCount(1);
            BagCodec.writeStack(buf, proto);
            buf.writeVarInt(Math.max(1, count));
            buf.writeLong(timeAt(msg.inserted, i));
            buf.writeLong(timeAt(msg.modified, i));
        }
        buf.writeBoolean(msg.first);
        buf.writeBoolean(msg.last);
        buf.writeVarInt(msg.totalKinds);
    }

    public static SyncItemBagPacket decode(FriendlyByteBuf buf) {
        byte source = buf.readByte();
        int count = buf.readVarInt();
        List<ItemStack> items = new java.util.ArrayList<>(count);
        long[] inserted = new long[count];
        long[] modified = new long[count];
        int kept = 0;
        for (int i = 0; i < count; i++) {
            ItemStack stack = BagCodec.readStack(buf);
            int amount = buf.readVarInt();
            long insertedAt = buf.readLong();
            long modifiedAt = buf.readLong();
            if (stack.isEmpty() || amount <= 0) continue;
            stack.setCount(amount);
            items.add(stack);
            inserted[kept] = insertedAt;
            modified[kept] = modifiedAt;
            kept++;
        }
        if (kept != count) {
            inserted = java.util.Arrays.copyOf(inserted, kept);
            modified = java.util.Arrays.copyOf(modified, kept);
        }
        return new SyncItemBagPacket(source, items, inserted, modified,
                buf.readBoolean(), buf.readBoolean(), buf.readVarInt());
    }

    public static void handle(SyncItemBagPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> com.infinitestats.client.ClientItemBag.apply(
                msg.source, msg.items, msg.inserted, msg.modified,
                msg.first, msg.last, msg.totalKinds));
        ctx.get().setPacketHandled(true);
    }
}
