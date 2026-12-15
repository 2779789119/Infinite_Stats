package com.infinitestats.client;

import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.List;

/**
 * 客户端侧的「无尽背包液体账本」缓存。
 * <p>
 * 结构对齐 {@link ClientItemBag}：内容由 {@code SyncBagFluidPacket} 分批写入，
 * {@code first} 的批先清空待处理缓冲、{@code last} 的批一次性替换视图 —— 多批同步时
 * 界面不会出现「空一下再满」的闪动，滚动位置与悬停目标也不会跳。
 * <p>
 * 与物品分开保存：液体数量是 mB 的 {@code long}，并且没有物品那套排序 / 网络来源。
 */
public final class ClientFluidBag {

    /** 一条液体账本视图：{@code proto} 只含种类 + NBT（数量恒为 1），真实数量在 {@link #amount}。 */
    public static final class FluidView {
        private final FluidStack proto;
        private final long amount;

        FluidView(FluidStack proto, long amount) {
            this.proto = proto;
            this.amount = amount;
        }

        public FluidStack proto() {
            return proto;
        }

        public long amount() {
            return amount;
        }
    }

    private static volatile List<FluidView> fluids = List.of();
    private static volatile long version;
    private static volatile boolean loaded;
    private static volatile long totalAmount;

    private static final List<FluidStack> PENDING_FLUIDS = new ArrayList<>();
    private static final List<Long> PENDING_AMOUNTS = new ArrayList<>();

    private ClientFluidBag() {
    }

    public static List<FluidView> fluids() {
        return fluids;
    }

    public static long version() {
        return version;
    }

    public static boolean loaded() {
        return loaded;
    }

    public static long totalAmount() {
        return totalAmount;
    }

    public static void apply(List<FluidStack> batch, long[] amounts,
                             long[] inserted, long[] modified,
                             boolean first, boolean last) {
        if (first) {
            PENDING_FLUIDS.clear();
            PENDING_AMOUNTS.clear();
        }
        if (batch != null) {
            for (int i = 0; i < batch.size(); i++) {
                FluidStack stack = batch.get(i);
                long amount = amounts != null && i < amounts.length ? amounts[i] : 0L;
                if (stack == null || stack.isEmpty() || amount <= 0L) continue;
                PENDING_FLUIDS.add(new FluidStack(stack, 1));
                PENDING_AMOUNTS.add(amount);
            }
        }
        if (!last) return;

        List<FluidView> next = new ArrayList<>(PENDING_FLUIDS.size());
        long total = 0L;
        for (int i = 0; i < PENDING_FLUIDS.size(); i++) {
            long amount = PENDING_AMOUNTS.get(i);
            next.add(new FluidView(PENDING_FLUIDS.get(i), amount));
            total += amount;
        }
        PENDING_FLUIDS.clear();
        PENDING_AMOUNTS.clear();
        fluids = next;
        loaded = true;
        totalAmount = total;
        version++;
    }

    public static void reset() {
        PENDING_FLUIDS.clear();
        PENDING_AMOUNTS.clear();
        fluids = List.of();
        loaded = false;
        totalAmount = 0L;
        version++;
    }
}
