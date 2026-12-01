package com.infinitestats.client;

import com.infinitestats.bag.ItemBagProvider;
import com.infinitestats.util.ItemSort;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 客户端侧的「无尽背包」内容缓存 —— 两个来源各存一份：
 * <ul>
 *   <li>{@link ItemBagProvider#SOURCE_BAG}：本模组背包里的物品；</li>
 *   <li>{@link ItemBagProvider#SOURCE_NETWORK}：已连接的其它存储（RS / AE2 / BD / 汤姆 / 背包模组）。</li>
 * </ul>
 * 内容由 {@code SyncItemBagPacket} 分批写入：{@code first} 的那批先清空再放，
 * 这样一次全量同步（多批）不会和上一份数据混在一起。
 * <p>
 * 玩家自己的物品栏不在这里 —— 那是客户端实时读 {@code LocalPlayer#getInventory()} 的，
 * 不需要服务端同步。
 */
public final class ClientItemBag {

    private static volatile List<ItemStack> bagItems = List.of();
    private static volatile List<ItemStack> networkItems = List.of();

    private static volatile long bagVersion;
    private static volatile long networkVersion;

    private static volatile boolean bagLoaded;
    private static volatile boolean networkLoaded;

    /** 网络真实种类数（可能大于实际收到的条数 —— 服务端会截断）。 */
    private static volatile int networkTotalKinds;

    /**
     * 正在接收的一批数据（学超越维度的「客户端稳定视图」）：
     * 服务端按 200 条分包推送，如果每收到一包就替换列表，界面会在几百毫秒内
     * 连续重建/重排好几次，滚动位置和悬停目标都会跳。这里先攒到 last 包再一次性替换。
     */
    private static final List<ItemStack> PENDING_BAG = new ArrayList<>();
    private static final List<ItemStack> PENDING_NETWORK = new ArrayList<>();

    /**
     * 客户端观察到的物品时间（BD 的 INSERTED_TIME / MODIFIED_TIME）：
     * 首次出现在同步列表里 = 存入时间，数量变化 = 修改时间。
     * 数组：[0] 首次看到，[1] 最后变化，[2] 上次数量。
     */
    private static final Map<String, long[]> BAG_TIME = new HashMap<>();
    private static final Map<String, long[]> NET_TIME = new HashMap<>();

    private ClientItemBag() {
    }

    public static List<ItemStack> items(byte source) {
        return source == ItemBagProvider.SOURCE_NETWORK ? networkItems : bagItems;
    }

    public static long version(byte source) {
        return source == ItemBagProvider.SOURCE_NETWORK ? networkVersion : bagVersion;
    }

    public static boolean loaded(byte source) {
        return source == ItemBagProvider.SOURCE_NETWORK ? networkLoaded : bagLoaded;
    }

    public static int networkTotalKinds() {
        return networkTotalKinds;
    }

    public static void apply(byte source, List<ItemStack> batch, boolean first, boolean last, int totalKinds) {
        boolean network = source == ItemBagProvider.SOURCE_NETWORK;
        List<ItemStack> pending = network ? PENDING_NETWORK : PENDING_BAG;
        if (first) pending.clear();
        if (batch != null) {
            for (ItemStack stack : batch) {
                if (stack != null && !stack.isEmpty()) pending.add(stack);
            }
        }
        // 中间批次只攒不替换：界面看到的始终是上一份完整数据，不会出现「空一下再满」
        if (!last) return;

        List<ItemStack> next = new ArrayList<>(pending);
        pending.clear();
        if (network) {
            networkItems = next;
            networkLoaded = true;
            networkVersion++;
            networkTotalKinds = Math.max(totalKinds, next.size());
        } else {
            bagItems = next;
            bagLoaded = true;
            bagVersion++;
        }
        updateTimes(network, next);
    }

    /** 按「首次出现 / 数量变化」维护时间戳，供存入时间、修改时间排序使用。 */
    private static void updateTimes(boolean network, List<ItemStack> items) {
        Map<String, long[]> times = network ? NET_TIME : BAG_TIME;
        long now = System.currentTimeMillis();
        Set<String> alive = new HashSet<>();
        for (ItemStack stack : items) {
            String key = timeKey(stack);
            alive.add(key);
            long[] t = times.get(key);
            if (t == null) {
                times.put(key, new long[]{now, now, stack.getCount()});
            } else if (t[2] != stack.getCount()) {
                t[1] = now;
                t[2] = stack.getCount();
            }
        }
        times.keySet().removeIf(key -> !alive.contains(key));
    }

    /** 给 ItemSort 用的时间来源；没有记录时返回 0（排序退化为名称兜底）。 */
    public static ItemSort.TimeSource timeSource(byte source) {
        Map<String, long[]> times = source == ItemBagProvider.SOURCE_NETWORK ? NET_TIME : BAG_TIME;
        return new ItemSort.TimeSource() {
            @Override
            public long inserted(ItemStack stack) {
                long[] t = times.get(timeKey(stack));
                return t == null ? 0 : t[0];
            }

            @Override
            public long modified(ItemStack stack) {
                long[] t = times.get(timeKey(stack));
                return t == null ? 0 : t[1];
            }
        };
    }

    /**
     * 时间记录用的键：物品 + <b>全部组件</b>。
     * <p>
     * 只用 {@code CUSTOM_DATA} 会让同 id 不同附魔的物品共用一个时间槽，
     * 「存入时间 / 修改时间」排序就会把它们当成同一条（顺序错乱）。
     */
    private static String timeKey(ItemStack stack) {
        return net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem())
                + "@" + ItemStack.hashItemAndComponents(stack);
    }

    public static void reset() {
        PENDING_BAG.clear();
        PENDING_NETWORK.clear();
        BAG_TIME.clear();
        NET_TIME.clear();
        bagItems = List.of();
        networkItems = List.of();
        bagLoaded = false;
        networkLoaded = false;
        networkTotalKinds = 0;
        bagVersion++;
        networkVersion++;
    }
}
