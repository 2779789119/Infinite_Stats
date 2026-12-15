package com.infinitestats.network.packet.bag;

import com.infinitestats.bag.BagCodec;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * 服务器 → 客户端：无尽背包里收容的液体账本（服务器 → 客户端，按批发送）。
 * <p>
 * 与 {@code SyncItemBagPacket} 同一套分批协议：{@code first}/{@code last} 标出一次全量同步的边界，
 * 客户端在 {@code first} 时清空待处理缓冲、在 {@code last} 时一次性替换视图，避免刷新时界面闪烁。
 * <p>
 * 流体数量是 mB（{@code long}），与物品数量分开传 —— {@link FluidStack#getAmount()} 是 int，
 * 账本里可能堆到超过 int 上限，展示要保留真实数值。
 */
public final class SyncBagFluidPacket {

    private final List<FluidStack> fluids;
    private final long[] amounts;
    private final long[] inserted;
    private final long[] modified;
    private final boolean first;
    private final boolean last;

    public SyncBagFluidPacket(List<FluidStack> fluids, long[] amounts,
                              long[] inserted, long[] modified,
                              boolean first, boolean last) {
        this.fluids = fluids == null ? List.of() : fluids;
        this.amounts = amounts;
        this.inserted = inserted;
        this.modified = modified;
        this.first = first;
        this.last = last;
    }

    private static long at(long[] arr, int index) {
        return arr != null && index < arr.length ? arr[index] : 0L;
    }

    public static void encode(SyncBagFluidPacket msg, FriendlyByteBuf buf) {
        buf.writeVarInt(msg.fluids.size());
        for (int i = 0; i < msg.fluids.size(); i++) {
            FluidStack stack = msg.fluids.get(i);
            if (stack == null || stack.isEmpty()) {
                BagCodec.writeFluid(buf, FluidStack.EMPTY);
                buf.writeLong(0L);
                buf.writeLong(0L);
                buf.writeLong(0L);
                continue;
            }
            BagCodec.writeFluid(buf, new FluidStack(stack, 1));
            buf.writeLong(Math.max(0L, at(msg.amounts, i)));
            buf.writeLong(at(msg.inserted, i));
            buf.writeLong(at(msg.modified, i));
        }
        buf.writeBoolean(msg.first);
        buf.writeBoolean(msg.last);
    }

    public static SyncBagFluidPacket decode(FriendlyByteBuf buf) {
        int count = buf.readVarInt();
        List<FluidStack> fluids = new ArrayList<>(count);
        long[] amounts = new long[count];
        long[] inserted = new long[count];
        long[] modified = new long[count];
        for (int i = 0; i < count; i++) {
            FluidStack stack = BagCodec.readFluid(buf);
            long amount = buf.readLong();
            long ins = buf.readLong();
            long mod = buf.readLong();
            if (stack.isEmpty() || amount <= 0L) {
                // 占位条目也要读掉字段（上面已读），但数量清零，客户端应用时跳过
                stack = FluidStack.EMPTY;
                amount = 0L;
            }
            fluids.add(stack);
            amounts[i] = amount;
            inserted[i] = ins;
            modified[i] = mod;
        }
        boolean first = buf.readBoolean();
        boolean last = buf.readBoolean();
        return new SyncBagFluidPacket(fluids, amounts, inserted, modified, first, last);
    }

    public static void handle(SyncBagFluidPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> com.infinitestats.client.ClientFluidBag.apply(
                msg.fluids, msg.amounts, msg.inserted, msg.modified, msg.first, msg.last));
        ctx.get().setPacketHandled(true);
    }
}
