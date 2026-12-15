package com.infinitestats.compat;

import com.infinitestats.bag.ItemBag;
import com.infinitestats.bag.ItemBagProvider;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * FTB Quests 联动：让「物品检测」类任务认<b>无尽背包</b>里的存货。
 * <p>
 * FTB Quests 的物品任务（不勾「消耗物品」的那种）在 {@code ItemTask#submitTask} 里
 * 只统计两处：玩家 36 格 + 副手，数据来自 {@code FTBQuestsInventoryListener} 的两个静态取值方法。
 * 无尽背包不占原版槽位，所以玩家把东西收进背包后，任务进度会停在 0 —— 这就是要补的洞。
 * <p>
 * 做法分两半：
 * <ul>
 *   <li>{@code FtbQuestsInventoryMixin} 在那两个取值方法返回时，把背包里同物品的条目追加进去
 *       （每个条目给一个「数量 = 实际存量」的栈，任务的累加逻辑本来就是按 {@code getCount()} 求和）；</li>
 *   <li>{@link #notifyBagChanged} 在背包变动时主动让 FTB 重扫一次 —— 自动拾取只改背包、
 *       不动物品栏，FTB 收不到容器变化，不主动戳一下任务进度就一直不刷新。</li>
 * </ul>
 * <p>
 * 全程反射 / Mixin 字符串目标，<b>没有编译期依赖</b>：FTB Quests 不在场时这段代码一次都不会执行，
 * Mixin 也被 {@code InfiniteStatsMixinPlugin} 按 mod id 挡掉。
 * <p>
 * 已知取舍：「消耗物品」类型的任务仍然只认玩家物品栏 —— 那种任务要在提交时从背包扣物品，
 * 属于另一条完全不同的路径，本次不做。
 */
public final class FtbQuestsCompat {

    /** FTB 收物品清单的入口类（服务器端共用的静态方法集合）。 */
    private static final String LISTENER_CLASS =
            "dev.ftb.mods.ftbquests.util.FTBQuestsInventoryListener";

    /**
     * 两次主动重扫的最小间隔。
     * <p>
     * 拾取是逐件触发的，不节流的话每捡一个东西就会把所有任务扫一遍；1 秒的延迟在任务面板上
     * 几乎看不出来，代价却小得多。
     */
    private static final long DETECT_COOLDOWN_MS = 1000L;

    /** 当前正在扫描哪个玩家（由 mixin 在 {@code detect} 入口写入）。用弱引用，别把退出的玩家钉住。 */
    private static final ThreadLocal<WeakReference<ServerPlayer>> SCAN_PLAYER = new ThreadLocal<>();

    private static final Map<UUID, Long> LAST_DETECT = new HashMap<>();

    private static Method detectMethod;
    private static boolean resolved;

    /**
     * FTB 是否有「物品清单出口」（{@code getStacksForPlayerOfType} / {@code getAllNonEmptyStacksForPlayer}）。
     * <p>
     * 这两个方法是 <b>2001.4.14</b> 才加的：早期版本的任务直接遍历 {@code player.getInventory().items}，
     * 没有可追加的返回值，{@code FtbQuestsInventoryMixin} 的注入会静默失效。
     * 探测结果给 {@link FtbTaskCompat} 用 —— 早期版本改走「提交结束后自己补算进度」那条路。
     */
    private static Boolean inventorySummaryApi;

    private FtbQuestsCompat() {
    }

    /** FTB 正在扫描这个玩家的物品：记下来，后面追加背包条目时要用。 */
    public static void beginScan(ServerPlayer player) {
        SCAN_PLAYER.set(player == null ? null : new WeakReference<>(player));
    }

    /** 按物品类型取数的那条路（任务指定了具体物品时走这里）。 */
    public static Collection<ItemStack> appendForItem(Collection<ItemStack> base, Item item) {
        ServerPlayer player = currentPlayer();
        ItemBag bag = bagOf(player);
        if (bag == null || bag.isEmpty()) return base;

        List<ItemStack> out = null;
        for (ItemBag.Entry entry : bag.entries()) {
            ItemStack proto = entry.prototype();
            if (proto.isEmpty() || proto.getItem() != item) continue;
            if (out == null) {
                out = new ArrayList<>(base.size() + 2);
                out.addAll(base);
            }
            out.add(asStack(entry));
        }
        return out == null ? base : out;
    }

    /** 任务用的是「物品过滤器」时走这里：要求全量清单，同样把背包条目并进去。 */
    public static Collection<ItemStack> appendAll(Collection<ItemStack> base) {
        ServerPlayer player = currentPlayer();
        ItemBag bag = bagOf(player);
        if (bag == null || bag.isEmpty()) return base;

        List<ItemStack> out = new ArrayList<>(base.size() + bag.kindCount());
        out.addAll(base);
        for (ItemBag.Entry entry : bag.entries()) {
            if (!entry.prototype().isEmpty()) out.add(asStack(entry));
        }
        return out;
    }

    /**
     * 背包内容变了：让 FTB 重扫一次（节流）。
     * <p>
     * 必须在服务端主线程调用 —— 数据包处理、拾取事件、菜单动作都已经满足这一点。
     */
    public static void notifyBagChanged(ServerPlayer player) {
        if (player == null) return;
        Method detect = detectMethod();
        if (detect == null) return;

        long now = System.currentTimeMillis();
        Long last = LAST_DETECT.get(player.getUUID());
        if (last != null && now - last < DETECT_COOLDOWN_MS) return;
        LAST_DETECT.put(player.getUUID(), now);

        try {
            detect.invoke(null, player, ItemStack.EMPTY, 0L);
        } catch (Throwable t) {
            // 版本对不上（方法被改名/挪走）就彻底停用，别每 tick 抛一次异常
            detectMethod = null;
            resolved = true;
        }
    }

    /**
     * 背包被任务扣过物品之后：推一次客户端，并让 RS / BD 那边看到新的数量。
     * <p>
     * 这里可以安全地直接 {@code sync}：扣物品发生在「点击提交」的服务器线程里，
     * 不在 FTB 的 {@code detect} 循环内，不会重入任务扫描。
     */
    public static void afterBagConsumed(ServerPlayer player) {
        if (player == null) return;
        com.infinitestats.bag.ItemBagActions.sync(player);
    }

    private static ItemStack asStack(ItemBag.Entry entry) {
        ItemStack stack = entry.prototype().copy();
        stack.setCount((int) Math.min(entry.count(), Integer.MAX_VALUE));
        return stack;
    }

    private static ItemBag bagOf(ServerPlayer player) {
        if (player == null) return null;
        return player.getCapability(ItemBagProvider.ITEM_BAG).orElse(null);
    }

    private static ServerPlayer currentPlayer() {
        WeakReference<ServerPlayer> ref = SCAN_PLAYER.get();
        return ref == null ? null : ref.get();
    }

    /** 反射拿 {@code detect(ServerPlayer, ItemStack, long)}，拿不到就当作没装 FTB。 */
    private static Method detectMethod() {
        if (resolved) return detectMethod;
        resolved = true;
        try {
            Class<?> cls = Class.forName(LISTENER_CLASS);
            detectMethod = cls.getMethod("detect", ServerPlayer.class, ItemStack.class, long.class);
        } catch (Throwable t) {
            detectMethod = null;
        }
        return detectMethod;
    }

    /**
     * FTB 是否有「物品清单出口」——即 {@code ItemTask} 能否通过监听器拿到玩家的物品清单。
     * <p>
     * 有（2001.4.14+）：检测类任务由 {@code FtbQuestsInventoryMixin} 追加背包条目；
     * 没有（2001.4.13-）：由 {@code FtbTaskCompat} 在提交结束后补算进度。
     * 判定只做一次，异常/类缺失一律按「没有」处理（后面的补算路径对两种版本都安全）。
     */
    public static boolean hasInventorySummaryApi() {
        Boolean cached = inventorySummaryApi;
        if (cached != null) return cached;

        boolean found;
        try {
            Class<?> cls = Class.forName(LISTENER_CLASS);
            cls.getMethod("getStacksForPlayerOfType", Item.class);
            cls.getMethod("getAllNonEmptyStacksForPlayer");
            found = true;
        } catch (Throwable t) {
            found = false;
        }
        inventorySummaryApi = found;
        return found;
    }
}
