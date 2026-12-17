package com.infinitestats.compat;

import com.infinitestats.Config;
import com.infinitestats.bag.ItemBag;
import com.infinitestats.bag.ItemBagActions;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 「中转站」：把 Refined Storage 网络与 Beyond Dimensions 维度网络按玩家配对，互相看见对方的物品。
 *
 * <h2>为什么是「按玩家配对」</h2>
 * 两边都没有「网络属于谁」的公开字段，但有共同的作者 —— 在线玩家：
 * RS 侧靠玩家身上<b>已绑定</b>的无线终端反查出网络；BD 侧靠玩家的主维度网络。
 * 于是「你的 BD 主网络 ↔ 你绑定的那个 RS 网络」天然成立，多人服里不会串到别人的池子。
 * 玩家下线或终端解绑，下一次刷新就会把这对链接拆掉。
 *
 * <h2>RS 侧：喂一个虚拟存储（零 Mixin）</h2>
 * {@code IStorageCache.getStorages()} 返回的是内部活表，{@code Network.insertItem/extractItem}
 * 就遍历它。所以只要往里塞一个自己实现的 {@code IStorage}（这里用 {@link Proxy} 运行时实现，
 * 不需要编译期依赖 RS），RS 的终端立刻能列出 BD 的物品，取物也会真的从 BD 网络扣。
 * 坑在于任何网络变动都会 {@code invalidate()} → 清空后按节点重建，代理会被丢掉，
 * 因此每轮刷新都要检查「还在不在」，不在就补注入并整表重发一次。
 *
 * <h2>BD 侧：Mixin 合并只读视图</h2>
 * BD 没有对外注册存储的 API，终端列表直接来自 {@code AbstractUnorderedStackHandler.getStorage()}，
 * 取物走 {@code extract(IStackKey, long, boolean, boolean)}。这两处由
 * {@link com.infinitestats.mixin.BDStackHandlerMixin} / {@link com.infinitestats.mixin.BDUnifiedStorageMixin}
 * 调回本类来合并 RS 的物品。合并的永远是<b>只读视图</b>：BD 的存档、容量、类型上限都不受影响。
 *
 * <h2>两个必须的护栏</h2>
 * <ul>
 *   <li>{@link #NATIVE_VIEW}：枚举 BD 存储时置位，让 BD 那侧别再把关联合并进来，
 *       否则 RS 会把「BD 里显示着的 RS 物品」再列一遍，数量直接翻倍。</li>
 *   <li>{@link #MOVE_DEPTH}：提取是 RS→BD→RS 双向可达的，不加深度保护会无限递归。</li>
 * </ul>
 */
public final class StorageRelay {

    private static final Logger LOGGER = LoggerFactory.getLogger("infinitestats/relay");

    /** 刷新间隔（tick）。1 秒一次：够「实时」，又不至于每秒把上千个物品比一遍。 */
    private static final int INTERVAL_TICKS = 20;

    /** 代理存储的优先级：压到最低，让 RS 优先消耗自己的硬盘，取不到才轮到中转。 */
    private static final int RELAY_PRIORITY = -1000;

    private static int tickCounter;
    /** 出过一次错就整个会话关掉，避免每 20 tick 刷一次堆栈。 */
    private static boolean disabled;
    /** 背包刚变过：下一 tick 立刻刷新，不用等满 1 秒。 */
    private static boolean refreshNow;

    private static final Map<Integer, BdLink> BY_BD = new HashMap<>();
    private static final Map<String, RsLink> BY_RS = new HashMap<>();

    private static final ThreadLocal<Integer> NATIVE_VIEW = ThreadLocal.withInitial(() -> 0);
    private static final ThreadLocal<Integer> MOVE_DEPTH = ThreadLocal.withInitial(() -> 0);
    /** 合并两个 BD 网络期间强制「只看原生」，防止把中转过来的 RS 物品复制进 BD。 */
    private static final ThreadLocal<Integer> MERGE_VIEW = ThreadLocal.withInitial(() -> 0);

    private static final Map<Class<?>, Field> NET_FIELDS = new HashMap<>();
    private static final Map<Class<?>, Method> NOTIFY_METHODS = new HashMap<>();
    private static Object accessTypeBoth;

    private StorageRelay() {
    }

    // ======================= 对外：Mixin 的入口 =======================

    /** 是否正在「只看 BD 原生内容」地枚举（此时 BD 侧不许再合并 RS 物品）。 */
    public static boolean isNativeView() {
        return NATIVE_VIEW.get() > 0 || MERGE_VIEW.get() > 0;
    }

    /** 合并维度网络前调用：合并期间不把中转条目算进去。 */
    public static void enterNativeView() {
        MERGE_VIEW.set(MERGE_VIEW.get() + 1);
    }

    /** 合并结束（与 {@link #enterNativeView()} 配对）。 */
    public static void exitNativeView() {
        MERGE_VIEW.set(Math.max(0, MERGE_VIEW.get() - 1));
    }

    /**
     * 供 {@code AbstractUnorderedStackHandler#getStorage()} 使用：
     * 返回「原生条目 + 该 BD 网络配对的 RS 物品」，没有可合并的就返回 {@code null}（调用方保持原样）。
     */
    public static List<Object> mergeBdEntries(Object handler, List<?> nativeEntries) {
        if (isNativeView()) return null;
        BdLink link = linkOf(handler);
        if (link == null || link.amounts.isEmpty()) return null;
        List<Object> merged = new ArrayList<>(nativeEntries.size() + link.amounts.size());
        merged.addAll(nativeEntries);
        merged.addAll(link.amounts);
        return merged;
    }

    /** 供 {@code hasStack} 使用：BD 原生没有、但配对的 RS 网络里有。 */
    public static boolean bdHasRelay(Object handler, Object key) {
        BdLink link = linkOf(handler);
        if (link == null || link.counts.isEmpty() || key == null) return false;
        ItemStack proto = BDNetworkBridge.stackOfKey(key);
        if (proto.isEmpty()) return false;
        Long count = link.counts.get(new ItemKey(proto));
        return count != null && count > 0L;
    }

    /** 供 {@code getStackByKey} 使用：返回 KeyAmount（RS 里的数量）；没有则 {@code null}。 */
    public static Object bdRelayAmount(Object handler, Object key) {
        BdLink link = linkOf(handler);
        if (link == null || link.counts.isEmpty() || key == null) return null;
        ItemStack proto = BDNetworkBridge.stackOfKey(key);
        if (proto.isEmpty()) return null;
        Long count = link.counts.get(new ItemKey(proto));
        if (count == null || count <= 0L) return null;
        return BDNetworkBridge.keyAmount(key, count);
    }

    /**
     * 供 {@code UnifiedStorage#extract(...)} 使用：BD 原生扣不到时，从配对的 RS 网络里扣。
     * 返回 KeyAmount；扣不到返回 {@code null}。
     */
    public static Object bdExtractRelay(Object handler, Object key, long amount, boolean simulate) {
        if (amount <= 0L || MOVE_DEPTH.get() > 0) return null;
        BdLink link = linkOf(handler);
        if (link == null || key == null) return null;
        ItemStack proto = BDNetworkBridge.stackOfKey(key);
        if (proto.isEmpty()) return null;

        int want = (int) Math.min(amount, Integer.MAX_VALUE);

        // 1) 先试这个玩家自己的无尽背包
        ItemBag bag = bagOf(link.bagOwner);
        if (bag != null) {
            if (simulate) {
                long have = bag.count(proto);
                if (have > 0L) {
                    int take = (int) Math.min(have, want);
                    return BDNetworkBridge.keyAmount(key, take);
                }
            } else {
                ItemStack got = bag.extract(proto, want);
                if (!got.isEmpty()) return BDNetworkBridge.keyAmount(key, got.getCount());
            }
        }

        // 2) 再试配对的 RS 网络
        if (link.rsNets.isEmpty()) return null;
        int got = 0;
        for (Object rsNet : link.rsNets) {
            if (want <= 0) break;
            ItemStack part = rsExtract(rsNet, proto, want, simulate);
            if (part.isEmpty()) continue;
            got += part.getCount();
            want -= part.getCount();
        }
        return got <= 0 ? null : BDNetworkBridge.keyAmount(key, got);
    }

    /** KeyAmount 的数量（Mixin 里判断「原生扣到没有」用）。 */
    public static long amountOfKeyAmount(Object keyAmount) {
        return BDNetworkBridge.amountOf(keyAmount);
    }

    // ======================= 服务端 tick =======================

    public static void onServerTick() {
        if (disabled) return;
        // 合并网络的注入是 HEAD/RETURN 配对，异常路径可能没走回 RETURN，每 tick 抹平一次
        MERGE_VIEW.set(0);
        if (!Config.STORAGE_RELAY_ENABLED.get()) {
            if (!BY_BD.isEmpty() || !BY_RS.isEmpty()) clearAll();
            return;
        }
        if (++tickCounter < INTERVAL_TICKS && !refreshNow) return;
        refreshNow = false;
        tickCounter = 0;

        if (!RSNetworkBridge.isRSLoaded() || !BDNetworkBridge.isBDLoaded()) {
            if (!BY_BD.isEmpty() || !BY_RS.isEmpty()) clearAll();
            return;
        }
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) {
            clearAll();
            return;
        }

        try {
            Map<Integer, Object> bdNets = new LinkedHashMap<>();
            Map<String, Object> rsNets = new LinkedHashMap<>();
            Map<Integer, List<String>> bdToRs = new LinkedHashMap<>();
            Map<String, List<Integer>> rsToBd = new LinkedHashMap<>();
            Map<Integer, UUID> bdBagOwner = new LinkedHashMap<>();
            Map<String, UUID> rsBagOwner = new LinkedHashMap<>();

            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (!hasBag(player)) continue;
                Object bdNet = BDNetworkBridge.getNetwork(player);
                Object rsNet = RSNetworkBridge.getNetwork(player);
                UUID owner = player.getUUID();

                // 只有一边也要接：无尽背包的内容要能被这边的终端看见
                int bdId = bdNet == null ? -1 : BDNetworkBridge.netIdOf(bdNet);
                String rsKey = rsNet == null ? null : RSNetworkBridge.networkKey(rsNet);

                if (bdId >= 0) {
                    bdNets.putIfAbsent(bdId, bdNet);
                    bdBagOwner.putIfAbsent(bdId, owner);
                }
                if (rsKey != null) {
                    rsNets.putIfAbsent(rsKey, rsNet);
                    rsBagOwner.putIfAbsent(rsKey, owner);
                }
                // 同一个玩家两边都有时，顺带保留原来的「RS ↔ BD」互通
                if (bdId >= 0 && rsKey != null) {
                    put(bdToRs, bdId, rsKey);
                    put(rsToBd, rsKey, bdId);
                }
            }

            syncLinks(bdNets, rsNets, bdToRs, rsToBd, bdBagOwner, rsBagOwner);
            refreshBdSide();
            refreshRsSide();
        } catch (Throwable t) {
            disabled = true;
            LOGGER.error("[StorageRelay] 中转站同步失败，本次会话已关闭该功能", t);
            clearAll();
        }
    }

    public static void onServerStopped() {
        clearAll();
        disabled = false;
        refreshNow = false;
        tickCounter = 0;
    }

    /** 无尽背包刚变过：让中转站在下一 tick 立刻重算，别让 RS / BD 终端最多等满 1 秒。 */
    public static void requestRefresh() {
        refreshNow = true;
    }

    // ======================= 配对维护 =======================

    private static void syncLinks(Map<Integer, Object> bdNets, Map<String, Object> rsNets,
                                  Map<Integer, List<String>> bdToRs, Map<String, List<Integer>> rsToBd,
                                  Map<Integer, UUID> bdBagOwner, Map<String, UUID> rsBagOwner) {
        // 1) 拆掉这轮不再出现的配对
        for (var it = BY_BD.entrySet().iterator(); it.hasNext(); ) {
            Integer id = it.next().getKey();
            if (!bdNets.containsKey(id)) it.remove();
        }
        for (var it = BY_RS.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            if (rsNets.containsKey(entry.getKey())) continue;
            it.remove();
            detach(entry.getValue());
        }

        // 2) 建立 / 更新
        for (var e : bdNets.entrySet()) {
            Object net = e.getValue();
            Object storage = BDNetworkBridge.unifiedStorageOf(net);
            if (storage == null) continue;
            BdLink link = BY_BD.get(e.getKey());
            if (link == null) {
                link = new BdLink(e.getKey(), net, storage);
                BY_BD.put(e.getKey(), link);
            }
            List<String> rsKeys = bdToRs.getOrDefault(e.getKey(), List.of());
            link.rsKeys.clear();
            link.rsKeys.addAll(rsKeys);
            link.rsNets.clear();
            for (String rsKey : rsKeys) {
                Object rsNet = rsNets.get(rsKey);
                if (rsNet != null) link.rsNets.add(rsNet);
            }
            link.bagOwner = bdBagOwner.get(e.getKey());
        }
        for (var e : rsNets.entrySet()) {
            Object net = e.getValue();
            RsLink link = BY_RS.get(e.getKey());
            if (link == null) {
                link = new RsLink(e.getKey(), net);
                BY_RS.put(e.getKey(), link);
            }
            link.bdIds.clear();
            link.bdIds.addAll(rsToBd.getOrDefault(e.getKey(), List.of()));
            link.bagOwner = rsBagOwner.get(e.getKey());
        }
    }

    /** 把一个 RS 网络上的代理存储摘掉（连带把它的条目从缓存里减掉）。 */
    private static void detach(RsLink link) {
        if (link == null) return;
        detachProxy(link, link.bdStorage);
        detachProxy(link, link.bagStorage);
    }

    /** 摘掉单个代理（该来源已经不可用时调用，避免 RS 里残留旧内容）。 */
    private static void detachProxy(RsLink link, RelayStorage handler) {
        if (link == null || handler == null || handler.proxy == null) return;
        List<Object> storages = RSNetworkBridge.storageList(link.net);
        if (storages == null) return;
        if (!storages.removeIf(s -> s == handler.proxy)) return;
        for (ItemStack stack : handler.snapshot) {
            RSNetworkBridge.cacheRemove(link.net, stack, stack.getCount());
        }
        handler.pushed = Map.of();
        RSNetworkBridge.cacheFlush(link.net);
        RSNetworkBridge.cacheReAttach(link.net);
    }

    // ======================= RS 侧 =======================

    private static void refreshRsSide() {
        for (RsLink link : BY_RS.values()) {
            // 没有配对的 BD 网络 / 没有背包时，别在 RS 里留一个永远空着（或残留旧内容）的存储
            if (link.bdIds.isEmpty()) detachProxy(link, link.bdStorage);
            else syncProxy(link, link.bdStorage);

            if (link.bagOwner == null) detachProxy(link, link.bagStorage);
            else syncProxy(link, link.bagStorage);
        }
    }

    /** 把一个代理的内容同步进 RS 缓存：没注入就整表重发，已注入就只推增量。 */
    private static void syncProxy(RsLink link, RelayStorage handler) {
        if (handler == null || handler.proxy == null) return;
        List<ItemStack> items = handler.source.snapshot();
        handler.setSnapshot(items);

        List<Object> storages = RSNetworkBridge.storageList(link.net);
        if (storages == null) return;

        if (!containsIdentity(storages, handler.proxy)) {
            // 缓存刚被 invalidate 过（网络变动 / 磁盘增删），重新塞进去并整表重发
            storages.add(handler.proxy);
            RSNetworkBridge.sortStorages(link.net);
            for (ItemStack stack : items) {
                RSNetworkBridge.cacheAdd(link.net, stack, stack.getCount(), true);
            }
            RSNetworkBridge.cacheReAttach(link.net);
            handler.pushed = indexOf(items);
            return;
        }

        Map<ItemKey, Integer> next = indexOf(items);
        boolean changed = false;
        for (var e : next.entrySet()) {
            int old = handler.pushed.getOrDefault(e.getKey(), 0);
            if (e.getValue() > old) {
                RSNetworkBridge.cacheAdd(link.net,
                        e.getKey().prototype(Math.min(e.getValue(), Integer.MAX_VALUE)),
                        e.getValue() - old, false);
                changed = true;
            }
        }
        for (var e : handler.pushed.entrySet()) {
            int now = next.getOrDefault(e.getKey(), 0);
            if (now < e.getValue()) {
                RSNetworkBridge.cacheRemove(link.net, e.getKey().prototype(e.getValue() - now),
                        e.getValue() - now);
                changed = true;
            }
        }
        if (changed) RSNetworkBridge.cacheFlush(link.net);
        handler.pushed = next;
    }

    /** 把配对的一批 BD 网络的<b>原生</b>物品合并成一份列表（同名同 NBT 的数量相加）。 */
    private static List<ItemStack> unionOfBd(List<Integer> bdIds) {
        Map<ItemKey, ItemStack> merged = new LinkedHashMap<>();
        for (int bdId : bdIds) {
            BdLink link = BY_BD.get(bdId);
            if (link == null) continue;
            NATIVE_VIEW.set(NATIVE_VIEW.get() + 1);
            List<ItemStack> raw;
            try {
                raw = BDNetworkBridge.listItems(link.net);
            } finally {
                NATIVE_VIEW.set(NATIVE_VIEW.get() - 1);
            }
            for (ItemStack stack : raw) {
                if (stack.isEmpty()) continue;
                ItemKey key = new ItemKey(stack);
                ItemStack exist = merged.get(key);
                if (exist == null) {
                    merged.put(key, stack.copy());
                } else {
                    long sum = (long) exist.getCount() + stack.getCount();
                    exist.setCount((int) Math.min(sum, Integer.MAX_VALUE));
                }
            }
        }
        return new ArrayList<>(merged.values());
    }

    // ======================= BD 侧 =======================

    private static void refreshBdSide() {
        for (BdLink link : BY_BD.values()) {
            Map<ItemKey, Long> next = new LinkedHashMap<>();
            // RS 网络的原生内容
            for (Object rsNet : link.rsNets) {
                for (ItemStack stack : RSNetworkBridge.nativeItems(rsNet)) {
                    if (stack.isEmpty()) continue;
                    ItemKey key = new ItemKey(stack);
                    next.merge(key, (long) stack.getCount(), Long::sum);
                }
            }
            // 该玩家自己的无尽背包
            ItemBag bag = bagOf(link.bagOwner);
            if (bag != null) {
                for (ItemStack stack : bag.snapshot()) {
                    if (stack.isEmpty()) continue;
                    next.merge(new ItemKey(stack), (long) stack.getCount(), Long::sum);
                }
            }
            // BD 自己已经有的物品不再挂中转条目：否则终端里同一物品两行，
            // 而且数量还得二选一，看着就像坏了。BD 原生那份优先。
            Set<ItemKey> nativeKeys = bdNativeKeys(link);
            Map<ItemKey, Long> exposed = new LinkedHashMap<>(next);
            exposed.keySet().removeAll(nativeKeys);

            boolean countsChanged = !next.equals(link.counts);
            boolean exposedChanged = !exposed.equals(link.exposed);
            link.counts = next;
            link.exposed = exposed;
            if (!countsChanged && !exposedChanged) continue;

            Map<ItemKey, Object> keys = new HashMap<>();
            List<Object> amounts = new ArrayList<>(exposed.size());
            for (var e : exposed.entrySet()) {
                Object key = BDNetworkBridge.itemStackKey(e.getKey().prototype(1));
                if (key == null) continue;
                keys.put(e.getKey(), key);
                Object ka = BDNetworkBridge.keyAmount(key, e.getValue());
                if (ka != null) amounts.add(ka);
            }
            link.keys = keys;
            link.amounts = amounts;
            notifyBd(link);
        }
    }

    /** 该 BD 网络自己真实持有的物品集合（用「只看原生」模式枚举，避免把中转条目算进来）。 */
    private static Set<ItemKey> bdNativeKeys(BdLink link) {
        Set<ItemKey> keys = new HashSet<>();
        NATIVE_VIEW.set(NATIVE_VIEW.get() + 1);
        List<ItemStack> raw;
        try {
            raw = BDNetworkBridge.listItems(link.net);
        } finally {
            NATIVE_VIEW.set(NATIVE_VIEW.get() - 1);
        }
        for (ItemStack stack : raw) {
            if (!stack.isEmpty()) keys.add(new ItemKey(stack));
        }
        return keys;
    }

    /** 告诉 BD「这份存储对外的物品变了」，让它已打开的终端重新拉一遍列表。 */
    private static void notifyBd(BdLink link) {
        try {
            Method m = NOTIFY_METHODS.get(link.storage.getClass());
            if (m == null) {
                m = link.storage.getClass().getMethod("infinitestats$notifyRelayChange");
                m.setAccessible(true);
                NOTIFY_METHODS.put(link.storage.getClass(), m);
            }
            m.invoke(link.storage);
        } catch (Throwable ignored) {
            // Mixin 没生效（BD 版本不匹配）时只是界面不自动刷新，不影响取物
        }
    }

    // ======================= 两侧之间搬东西 =======================

    private static ItemStack rsExtract(Object rsNet, ItemStack proto, int amount, boolean simulate) {
        if (rsNet == null || proto.isEmpty() || amount <= 0) return ItemStack.EMPTY;
        MOVE_DEPTH.set(MOVE_DEPTH.get() + 1);
        try {
            Object action = simulate ? RSNetworkBridge.simulateAction() : RSNetworkBridge.performAction();
            return RSNetworkBridge.extractWithAction(rsNet, proto, amount, action);
        } finally {
            MOVE_DEPTH.set(MOVE_DEPTH.get() - 1);
        }
    }

    private static ItemStack bdExtract(BdLink link, ItemStack proto, int amount, boolean simulate) {
        if (link == null || proto.isEmpty() || amount <= 0) return ItemStack.EMPTY;
        MOVE_DEPTH.set(MOVE_DEPTH.get() + 1);
        try {
            return BDNetworkBridge.extract(link.net, proto, Math.min(amount, Integer.MAX_VALUE), simulate);
        } finally {
            MOVE_DEPTH.set(MOVE_DEPTH.get() - 1);
        }
    }

    private static ItemStack bdInsert(BdLink link, ItemStack stack, boolean simulate) {
        if (link == null || stack.isEmpty()) return stack;
        MOVE_DEPTH.set(MOVE_DEPTH.get() + 1);
        try {
            return BDNetworkBridge.insert(link.net, stack, simulate);
        } finally {
            MOVE_DEPTH.set(MOVE_DEPTH.get() - 1);
        }
    }

    // ======================= 工具 =======================

    private static boolean hasBag(Player player) {
        return player.getCapability(PlayerStatsProvider.PLAYER_STATS)
                .map(stats -> stats.isToggleActive("item_bag"))
                .orElse(false);
    }

    private static <K, V> void put(Map<K, List<V>> map, K key, V value) {
        List<V> list = map.computeIfAbsent(key, k -> new ArrayList<>());
        if (!list.contains(value)) list.add(value);
    }

    private static boolean containsIdentity(List<Object> list, Object target) {
        for (Object o : list) {
            if (o == target) return true;
        }
        return false;
    }

    private static Map<ItemKey, Integer> indexOf(List<ItemStack> items) {
        Map<ItemKey, Integer> map = new LinkedHashMap<>();
        for (ItemStack stack : items) {
            if (stack.isEmpty()) continue;
            map.merge(new ItemKey(stack), stack.getCount(), (a, b) -> Math.min(a + b, Integer.MAX_VALUE));
        }
        return map;
    }

    private static void clearAll() {
        for (RsLink link : BY_RS.values()) detach(link);
        BY_RS.clear();
        BY_BD.clear();
    }

    private static BdLink linkOf(Object handler) {
        if (handler == null || BY_BD.isEmpty()) return null;
        Field field = netField(handler.getClass());
        if (field == null) return null;
        try {
            Object net = field.get(handler);
            int id = BDNetworkBridge.netIdOf(net);
            return id < 0 ? null : BY_BD.get(id);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Field netField(Class<?> clazz) {
        if (NET_FIELDS.containsKey(clazz)) return NET_FIELDS.get(clazz);
        Field found = null;
        for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField("net");
                f.setAccessible(true);
                found = f;
                break;
            } catch (NoSuchFieldException ignored) {
                // 继续往上找
            } catch (Throwable ignored) {
                break;
            }
        }
        NET_FIELDS.put(clazz, found);
        return found;
    }

    private static Object relayAccessType() {
        if (accessTypeBoth == null) {
            try {
                accessTypeBoth = Class.forName("com.refinedmods.refinedstorage.api.storage.AccessType")
                        .getField("INSERT_EXTRACT").get(null);
            } catch (Throwable ignored) {
                // RS 不在或枚举名变了：返回 null，RS 只会把它当作「未知访问类型」
            }
        }
        return accessTypeBoth;
    }

    // ======================= 数据结构 =======================

    /** 一条 BD 侧的配对：BD 网络 ↔ 若干 RS 网络 + 玩家自己的无尽背包。 */
    private static final class BdLink {
        @SuppressWarnings("unused")
        final int id;
        final Object net;
        final Object storage;
        final List<String> rsKeys = new ArrayList<>();
        final List<Object> rsNets = new ArrayList<>();
        /** 与该网络配对的玩家背包（没有则 null）。 */
        UUID bagOwner;
        Map<ItemKey, Long> counts = Map.of();
        Map<ItemKey, Long> exposed = Map.of();
        @SuppressWarnings("unused")
        Map<ItemKey, Object> keys = Map.of();
        List<Object> amounts = List.of();

        BdLink(int id, Object net, Object storage) {
            this.id = id;
            this.net = net;
            this.storage = storage;
        }
    }

    /**
     * 一条 RS 侧的配对：RS 网络上插两个代理 —— 一个喂 BS 网络内容，一个喂无尽背包内容。
     * <p>
     * 分成两个而不是合并成一个，是因为它们的「写回」目标不同：往 BD 代理里塞要存进 BD 网络，
     * 往背包代理里塞要存进无尽背包。合并会让 RS 的插入无法判断该落到哪边。
     */
    private static final class RsLink {
        @SuppressWarnings("unused")
        final String key;
        final Object net;
        final List<Integer> bdIds = new ArrayList<>();
        UUID bagOwner;
        final RelayStorage bdStorage;
        final RelayStorage bagStorage;

        RsLink(String key, Object net) {
            this.key = key;
            this.net = net;
            this.bdStorage = new RelayStorage(new BdSource(this));
            this.bagStorage = new RelayStorage(new BagSource(this));
        }
    }

    /** 代理存储的内容来源：往 RS 里喂什么、从哪拿、塞回去放哪。 */
    private interface RelaySource {
        List<ItemStack> snapshot();

        ItemStack insert(ItemStack stack, int size, boolean simulate);

        ItemStack extract(ItemStack proto, int size, boolean simulate);
    }

    /** 来源：配对的那几个 BD 网络的<b>原生</b>内容。 */
    private static final class BdSource implements RelaySource {
        private final RsLink link;

        BdSource(RsLink link) {
            this.link = link;
        }

        @Override
        public List<ItemStack> snapshot() {
            return unionOfBd(link.bdIds);
        }

        @Override
        public ItemStack insert(ItemStack stack, int size, boolean simulate) {
            if (stack.isEmpty() || size <= 0) return ItemStack.EMPTY;
            ItemStack remaining = stack.copyWithCount(size);
            for (int bdId : link.bdIds) {
                if (remaining.isEmpty()) break;
                remaining = bdInsert(BY_BD.get(bdId), remaining, simulate);
            }
            return remaining;
        }

        @Override
        public ItemStack extract(ItemStack proto, int size, boolean simulate) {
            if (proto.isEmpty() || size <= 0) return ItemStack.EMPTY;
            int want = size;
            int total = 0;
            for (int bdId : link.bdIds) {
                if (want <= 0) break;
                ItemStack got = bdExtract(BY_BD.get(bdId), proto, want, simulate);
                if (got.isEmpty()) continue;
                total += got.getCount();
                want -= got.getCount();
            }
            if (total <= 0) return ItemStack.EMPTY;
            ItemStack out = proto.copy();
            out.setCount(total);
            return out;
        }
    }

    /** 来源：该玩家自己的<b>无尽背包</b>。 */
    private static final class BagSource implements RelaySource {
        private final RsLink link;

        BagSource(RsLink link) {
            this.link = link;
        }

        @Override
        public List<ItemStack> snapshot() {
            ItemBag bag = bagOf(link.bagOwner);
            return bag == null ? List.of() : bag.snapshot();
        }

        @Override
        public ItemStack insert(ItemStack stack, int size, boolean simulate) {
            if (stack.isEmpty() || size <= 0) return ItemStack.EMPTY;
            ItemStack proto = stack.copyWithCount(size);
            ItemBag bag = bagOf(link.bagOwner);
            if (bag == null) return proto;
            // 无尽背包不限容量：模拟永远当作「全部能收下」
            if (simulate) return ItemStack.EMPTY;
            long remaining = bag.insert(proto);
            if (remaining <= 0) return ItemStack.EMPTY;
            return stack.copyWithCount((int) Math.min(remaining, Integer.MAX_VALUE));
        }

        @Override
        public ItemStack extract(ItemStack proto, int size, boolean simulate) {
            if (proto.isEmpty() || size <= 0) return ItemStack.EMPTY;
            ItemBag bag = bagOf(link.bagOwner);
            if (bag == null) return ItemStack.EMPTY;
            if (simulate) {
                long have = bag.count(proto);
                int take = (int) Math.min(have, size);
                return take <= 0 ? ItemStack.EMPTY : proto.copyWithCount(take);
            }
            return bag.extract(proto, size);
        }
    }

    /** 该 UUID 玩家的无尽背包；不在线或没解锁时为 null。 */
    private static ItemBag bagOf(UUID owner) {
        if (owner == null) return null;
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) return null;
        ServerPlayer player = server.getPlayerList().getPlayer(owner);
        return player == null ? null : ItemBagActions.bagOf(player);
    }

    /**
     * 插进 RS 存储列表的虚拟存储。用 {@link Proxy} 在运行时实现 {@code IStorage}，
     * 因此不需要 RS 的编译期依赖；RS 只会调到下面这 7 个方法。
     */
    private static final class RelayStorage implements InvocationHandler {
        private final RelaySource source;
        private Object proxy;
        private List<ItemStack> snapshot = List.of();
        private int stored;
        /** 上一次推给 RS 缓存的数量表，用于算增量。 */
        Map<ItemKey, Integer> pushed = Map.of();

        RelayStorage(RelaySource source) {
            this.source = source;
            try {
                Class<?> storage = Class.forName("com.refinedmods.refinedstorage.api.storage.IStorage");
                this.proxy = Proxy.newProxyInstance(storage.getClassLoader(), new Class<?>[]{storage}, this);
            } catch (Throwable t) {
                this.proxy = null;
            }
        }

        void setSnapshot(List<ItemStack> items) {
            snapshot = items;
            long sum = 0L;
            for (ItemStack stack : items) sum += stack.getCount();
            stored = (int) Math.min(sum, Integer.MAX_VALUE);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            switch (name) {
                case "getStacks":
                    return snapshot;
                case "insert":
                    return source.insert((ItemStack) args[0], (Integer) args[1], isSimulate(args[2]));
                case "extract":
                    return source.extract((ItemStack) args[0], (Integer) args[1], isSimulate(args[3]));
                case "getStored":
                    return stored;
                case "getPriority":
                    return RELAY_PRIORITY;
                case "getAccessType":
                    return relayAccessType();
                case "getCacheDelta": {
                    int size = args != null && args.length > 1 && args[1] instanceof Integer i ? i : 0;
                    int remain = args != null && args.length > 2 && args[2] instanceof ItemStack s ? s.getCount() : 0;
                    return Math.max(0, size - remain);
                }
                case "equals":
                    return proxy == (args == null ? null : args[0]);
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "toString":
                    return "infinitestats:storage_relay";
                default:
                    return defaultValue(method.getReturnType());
            }
        }

        private static boolean isSimulate(Object action) {
            return action instanceof Enum<?> e && "SIMULATE".equals(e.name());
        }

        private static Object defaultValue(Class<?> type) {
            if (!type.isPrimitive()) return null;
            if (type == boolean.class) return Boolean.FALSE;
            if (type == long.class) return 0L;
            if (type == float.class) return 0F;
            if (type == double.class) return 0D;
            if (type == void.class) return null;
            return 0;
        }
    }

    /**
     * 物品身份：物品 + 完整 NBT（同原版 {@code isSameItemSameTags}）。
     * 只用于两份快照的差异比较，数量在值里。
     */
    private static final class ItemKey {
        final ItemStack proto;
        private final int hash;

        ItemKey(ItemStack stack) {
            this.proto = stack.copy();
            this.proto.setCount(1);
            this.hash = 31 * net.minecraft.world.item.Item.getId(stack.getItem()) + Objects.hashCode(stack.getTag());
        }

        ItemStack prototype(int count) {
            ItemStack copy = proto.copy();
            copy.setCount(Math.max(1, Math.min(count, Integer.MAX_VALUE)));
            return copy;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof ItemKey other)) return false;
            return ItemStack.isSameItemSameTags(proto, other.proto);
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }
}
