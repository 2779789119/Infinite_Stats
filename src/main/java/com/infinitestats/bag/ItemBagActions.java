package com.infinitestats.bag;

import com.infinitestats.Config;
import com.infinitestats.compat.NetworkHandle;
import com.infinitestats.compat.NetworkIO;
import com.infinitestats.network.NetworkHandler;
import com.infinitestats.util.ItemCategory;
import com.infinitestats.util.ItemSearch;
import com.infinitestats.util.ItemSort;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 服务端侧的背包动作：取出、全部存入、把最新内容推回客户端。
 * <p>
 * 所有入口（界面点击、数据包处理）都必须先过 {@link #unlocked(ServerPlayer)}，
 * 属性没解锁时既不读也不写 —— 界面被改造过的客户端也无法凭空开箱。
 */
public final class ItemBagActions {

    /** 每次同步包携带的最大条目数：太多了会撞上 Forge 的包大小上限。 */
    private static final int SYNC_BATCH = 200;

    // ===== 排序模式（客户端与服务端共用编号，已由 ItemSort 打包多级排序 + 分类）=====
    /** 默认：名称升序 + 数量降序。 */
    public static final int SORT_NAME_ASC = ItemSort.DEFAULT;

    /**
     * 外部存储的全量列表缓存（按玩家，{@link #NET_CACHE_TTL_MS} 内复用）。
     * <p>
     * 学的是汤姆存储的做法：搜索框每敲一个字都要重算列表，而 {@code NetworkIO.listItems}
     * 要反射遍历 RS / AE2 / 汤姆存储的全部槽位 —— 不缓存的话打字会卡。取出 / 存入之后
     * 必须显式 {@link #invalidateNetworkCache}，否则界面上的数量会停在 1 秒前。
     */
    private static final Map<UUID, NetCache> NET_CACHE = new HashMap<>();
    /** 上次推给该玩家的背包内容签名（见 {@link #contentSignature}）。 */
    private static final Map<UUID, Long> LAST_SYNC_SIG = new HashMap<>();
    private static final long NET_CACHE_TTL_MS = 1000L;

    /**
     * 网络物品的观察时间（BD 的 INSERTED_TIME / MODIFIED_TIME）。
     * <p>
     * RS / AE2 等网络没有统一暴露「这个物品什么时候存进来的」，这里按本模组视角记录：
     * 第一次在网络里看到 = 存入时间，数量发生变化 = 修改时间。会话级数据，重启后重新计时。
     * 数组：[0] 首次看到，[1] 最后变化，[2] 上次数量。
     */
    private static final Map<UUID, Map<String, long[]>> NET_TIME = new HashMap<>();

    private static final class NetCache {
        List<ItemStack> items;
        long expiresAt;
    }

    /**
     * 「存储网络」标签页一次最多同步多少种物品。
     * <p>
     * RS / AE2 的大型网络动辄上千种，全量发过去既卡界面也卡网络；这里按数量从多到少截断，
     * 界面底部会写明「仅显示前 N 种」，玩家要找冷门物品仍然可以在各自的终端里搜。
     */
    private static final int NETWORK_KIND_LIMIT = 800;

    private ItemBagActions() {
    }

    /** 玩家是否已解锁「无尽背包」属性（受「功能开关」影响）。 */
    public static boolean unlocked(ServerPlayer player) {
        return player.getData(com.infinitestats.stats.PlayerStatsProvider.PLAYER_STATS)
                .isToggleActive("item_bag");
    }

    public static ItemBag bagOf(ServerPlayer player) {
        return player.getData(ItemBagProvider.ITEM_BAG);
    }

    /**
     * 取出指定物品。
     *
     * @param template 只要物品与 NBT 对得上即可，数量被忽略
     * @param amount   想取出的数量（≤0 按 1 处理）
     */
    public static void withdraw(ServerPlayer player, ItemStack template, int amount) {
        if (template == null || template.isEmpty()) return;
        ItemBag bag = bagOf(player);
        if (bag == null) return;

        int want = amount <= 0 ? 1 : amount;
        ItemStack got = bag.extract(template, want);
        if (got.isEmpty()) {
            player.displayClientMessage(
                    Component.translatable("message.infinitestats.bag.empty_entry"), true);
            sync(player);
            return;
        }

        // Inventory#add 会把传入的栈改写成「没放下」的剩余部分
        ItemStack left = got.copy();
        player.getInventory().add(left);
        if (!left.isEmpty()) {
            // 玩家身上放不下：原样退回背包，不丢在地上
            bag.insert(left);
            player.displayClientMessage(
                    Component.translatable("message.infinitestats.bag.inventory_full"), true);
        }
        player.getInventory().setChanged();
        player.containerMenu.broadcastChanges();
        sync(player);
    }

    /**
     * 把「当前打开的那个容器」里的东西收进无尽背包（箱子 / 熔炉 / 漏斗 / 工作台……）。
     * <p>
     * 只处理容器自己的槽位：玩家背包的 36 格用 {@link #depositAll}，这里跳过它们，
     * 否则玩家点一下「存容器」会连自己背包也一起清空。
     * <p>
     * 合成结果槽（{@code ResultSlot}）也跳过：直接 {@code slot.set(EMPTY)} 绕过了原版
     * {@code onTake} 的材料消耗与成就结算，收一次就能凭空刷出成品。
     *
     * @return 实际收进去的件数
     */
    public static int depositOpenContainer(ServerPlayer player) {
        ItemBag bag = bagOf(player);
        if (bag == null) return 0;
        net.minecraft.world.inventory.AbstractContainerMenu menu = player.containerMenu;
        if (menu == null) return 0;

        Inventory inv = player.getInventory();
        int moved = 0;
        for (net.minecraft.world.inventory.Slot slot : menu.slots) {
            if (slot == null || slot.container == inv) continue;
            if (isTakeOnlyResult(slot)) continue;
            if (!slot.mayPickup(player)) continue;
            ItemStack stack = slot.getItem();
            if (stack.isEmpty()) continue;
            ItemStack copy = stack.copy();
            slot.set(ItemStack.EMPTY);
            slot.setChanged();
            bag.insert(copy);
            moved += copy.getCount();
        }
        if (moved > 0) {
            menu.broadcastChanges();
            sync(player);
        }
        return moved;
    }

    /**
     * 是否是「只该被拿取」的结果槽。
     * <p>
     * 结果槽里的东西是材料变出来的，但材料要等 {@code onTake} 才扣：直接
     * {@code slot.set(EMPTY)} 再塞进背包，就等于白拿一份成品，还能把材料一起收走。
     * 所以合成 / 铁砧 / 磨石 / 切石机 / 锻造台 / 村民交易的结果槽一律跳过，
     * 玩家想拿成品就照常点它（那样才会走材料消耗与经验结算）。
     * <p>
     * 熔炉（含高炉、烟熏炉）的产物槽例外：它们的材料在开始烧的时候就已经扣掉了，
     * 产物与输入不是同一份材料，收走不算复制。
     */
    private static boolean isTakeOnlyResult(net.minecraft.world.inventory.Slot slot) {
        if (slot instanceof net.minecraft.world.inventory.ResultSlot) return true;
        if (slot.container instanceof net.minecraft.world.inventory.ResultContainer) return true;
        String name = slot.getClass().getSimpleName();
        return name.contains("Result") && !name.equals("FurnaceResultSlot");
    }

    /**
     * 滑动取出：一次处理一批物品，每个物品按<b>自身堆叠上限</b>取一组。
     * <p>
     * 与 {@link #withdraw} 的唯一区别是同步次数：滑过 20 格就是 20 次取出，
     * 每次都全量回推的话服务端和网络都会被打爆，这里攒到最后同步一次。
     *
     * @param network true = 从存储网络取，false = 从无尽背包取
     * @return 实际进包的件数
     */
    public static int withdrawSwipe(ServerPlayer player, List<ItemStack> templates, boolean network) {
        if (templates == null || templates.isEmpty()) return 0;
        ItemBag bag = network ? null : bagOf(player);
        List<NetworkHandle> nets = network ? networksWithoutBag(player) : List.of();
        if (!network && bag == null) return 0;
        if (network && nets.isEmpty()) {
            player.displayClientMessage(Component.literal(NetworkIO.noNetworkMessage()), true);
            return 0;
        }

        int moved = 0;
        for (ItemStack t : templates) {
            if (t == null || t.isEmpty()) continue;
            int want = Math.max(1, t.getMaxStackSize());
            ItemStack got = network
                    ? NetworkIO.extract(nets, t.copyWithCount(1), want)
                    : bag.extract(t, want);
            if (got.isEmpty()) continue;
            ItemStack left = got.copy();
            player.getInventory().add(left);
            if (!left.isEmpty()) {
                // 身上放不下：原路退回，不丢在地上
                if (network) NetworkIO.insert(nets, left);
                else bag.insert(left);
            }
            moved += got.getCount() - left.getCount();
        }
        if (moved > 0) {
            player.getInventory().setChanged();
            player.containerMenu.broadcastChanges();
        }
        if (network) invalidateNetworkCache(player);
        else sync(player);
        return moved;
    }

    /**
     * 滑动存入：把玩家<b>自己物品栏</b>里的一批槽位整组收进无尽背包。
     * <p>
     * 客户端发来的是槽位下标，必须校验 {@code slot.container == 玩家背包}：
     * 不校验的话，改造过的客户端可以把箱子里的、甚至别人的东西直接搬进自己背包。
     *
     * @return 收进去的件数
     */
    public static int depositMenuSlots(ServerPlayer player, int[] slotIds) {
        if (slotIds == null || slotIds.length == 0) return 0;
        ItemBag bag = bagOf(player);
        if (bag == null) return 0;
        net.minecraft.world.inventory.AbstractContainerMenu menu = player.containerMenu;
        if (menu == null) return 0;

        Inventory inv = player.getInventory();
        int moved = 0;
        for (int id : slotIds) {
            if (id < 0 || id >= menu.slots.size()) continue;
            net.minecraft.world.inventory.Slot slot = menu.slots.get(id);
            if (slot == null || slot.container != inv) continue;
            if (!slot.hasItem()) continue;
            ItemStack copy = slot.getItem().copy();
            slot.set(ItemStack.EMPTY);
            slot.setChanged();
            bag.insert(copy);
            moved += copy.getCount();
        }
        if (moved > 0) {
            inv.setChanged();
            menu.broadcastChanges();
            sync(player);
        }
        return moved;
    }

    /**
     * 把玩家 36 格里的东西整体收进背包。
     * <p>
     * 默认保留快捷栏（配置 {@code itemBagDepositKeepHotbar}），并且<b>永远保留当前手持那一格</b>
     * —— 把玩家正握着的工具/武器收走，体验上是「手里的东西凭空消失」。
     *
     * @return 收进去的条目数
     */
    public static int depositAll(ServerPlayer player) {
        ItemBag bag = bagOf(player);
        if (bag == null) return 0;

        Inventory inv = player.getInventory();
        boolean keepHotbar = Config.ITEM_BAG_DEPOSIT_KEEP_HOTBAR.get();
        int start = keepHotbar ? Inventory.getSelectionSize() : 0;

        int moved = 0;
        for (int i = start; i < inv.items.size(); i++) {
            if (i == inv.selected) continue;
            ItemStack stack = inv.items.get(i);
            if (stack.isEmpty()) continue;
            bag.insert(stack);
            inv.items.set(i, ItemStack.EMPTY);
            moved++;
        }
        if (moved > 0) {
            inv.setChanged();
            player.containerMenu.broadcastChanges();
            sync(player);
        }
        return moved;
    }

    /**
     * 把背包内容全量推给客户端（按 {@link #SYNC_BATCH} 条分包）。
     * <p>
     * 界面开着时客户端每 0.5 秒会问一次（拾取、自动入库、随身工具取料都不经过界面），
     * 这里先比对内容签名：没变化就直接返回，避免每秒把上千条物品重发一遍。
     */
    public static void sync(ServerPlayer player) {
        ItemBag bag = bagOf(player);
        long sig = contentSignature(bag);
        Long last = LAST_SYNC_SIG.get(player.getUUID());
        if (last != null && last == sig) return;
        LAST_SYNC_SIG.put(player.getUUID(), sig);
        sendBatches(player, ItemBagProvider.SOURCE_BAG,
                bag == null ? List.of() : bag.snapshot(), 0);
        // FTB Quests：物品检测任务只认原版物品栏，得主动让它重扫一次（内部有节流）
        com.infinitestats.compat.FtbQuestsCompat.notifyBagChanged(player);
    }

    /** 背包内容指纹：物品（含全部组件）+ 数量。用于跳过「内容没变」的全量推送。 */
    private static long contentSignature(ItemBag bag) {
        long h = 1469598103934665603L;
        if (bag == null) return h;
        for (ItemBag.Entry e : bag.entries()) {
            h = 31 * h + ItemStack.hashItemAndComponents(e.prototype());
            h = 31 * h + e.count();
        }
        return h;
    }

    /**
     * 把「已连接的其它存储」（RS / AE2 / BD / 汤姆存储 / Sophisticated Backpacks）的内容推给客户端。
     * <p>
     * 本模组自己的背包（kind 5）被排除 —— 它已经有独立的标签页，混进来会出现两份同样的物品。
     * <p>
     * <b>过滤与排序都在服务端做</b>（学精致存储的 GridView）：客户端的列表是截断过的，
     * 如果在客户端过滤，第 800 种之后的物品永远搜不到。这里对全量扫描结果先按搜索词过滤，
     * 再排序，最后才截断到 {@link #NETWORK_KIND_LIMIT} 种。
     *
     * @param query    搜索词，空串表示不过滤
     * @param sortMode {@link ItemSort} 打包的排序模式（主键 / 方向 / 次键 / 分类）
     */
    public static void syncNetwork(ServerPlayer player, String query, int sortMode) {
        List<NetworkHandle> nets = networksWithoutBag(player);
        if (nets.isEmpty()) {
            sendBatches(player, ItemBagProvider.SOURCE_NETWORK, List.of(), 0);
            return;
        }

        List<ItemStack> matched = new ArrayList<>();
        int category = ItemSort.category(sortMode);
        for (ItemStack stack : networkItems(player, nets)) {
            if (stack.isEmpty()) continue;
            // 分类与搜索都在服务端做，再截断到 800 种：否则「其它」分类可能把要看的物品挤出列表
            if (!ItemCategory.matches(stack, category)) continue;
            if (!query.isEmpty() && !ItemSearch.matches(stack, query)) continue;
            matched.add(stack);
        }
        sortStacks(matched, sortMode, netTimeSource(player.getUUID()));

        int total = matched.size();
        if (matched.size() > NETWORK_KIND_LIMIT) {
            matched = new ArrayList<>(matched.subList(0, NETWORK_KIND_LIMIT));
        }
        sendBatches(player, ItemBagProvider.SOURCE_NETWORK, matched, total);
    }

    /** 外部存储的全量物品（带 1 秒缓存）。 */
    private static List<ItemStack> networkItems(ServerPlayer player, List<NetworkHandle> nets) {
        UUID id = player.getUUID();
        long now = System.currentTimeMillis();
        NetCache cached = NET_CACHE.get(id);
        if (cached != null && cached.expiresAt > now) {
            return cached.items;
        }
        List<ItemStack> items = NetworkIO.listItems(nets);
        updateNetTimes(id, items);
        NetCache entry = new NetCache();
        entry.items = items;
        entry.expiresAt = now + NET_CACHE_TTL_MS;
        NET_CACHE.put(id, entry);
        return items;
    }

    /** 记录/刷新网络物品的观察时间，并清掉已经从网络里消失的条目。 */
    private static void updateNetTimes(UUID id, List<ItemStack> items) {
        Map<String, long[]> times = NET_TIME.computeIfAbsent(id, k -> new HashMap<>());
        long now = System.currentTimeMillis();
        java.util.Set<String> alive = new java.util.HashSet<>();
        for (ItemStack stack : items) {
            if (stack == null || stack.isEmpty()) continue;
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

    /** 给 ItemSort 用的时间来源（缺数据时返回 0，排序退化为名称兜底）。 */
    private static ItemSort.TimeSource netTimeSource(UUID id) {
        Map<String, long[]> times = NET_TIME.get(id);
        if (times == null) return ItemSort.NO_TIMES;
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

    /** 取出 / 存入之后必须让缓存失效，否则界面数量会停在 1 秒前。 */
    public static void invalidateNetworkCache(ServerPlayer player) {
        if (player != null) NET_CACHE.remove(player.getUUID());
    }

    /** 玩家退出时清掉缓存（与其它会话级记录一起）。 */
    public static void forget(net.minecraft.world.entity.player.Player player) {
        if (player != null) {
            NET_CACHE.remove(player.getUUID());
            NET_TIME.remove(player.getUUID());
            LAST_SYNC_SIG.remove(player.getUUID());
        }
    }

    private static void sortStacks(List<ItemStack> items, int sortMode, ItemSort.TimeSource times) {
        // 多级排序（主键 + 次键 + 方向）由 ItemSort 统一解释，客户端用同一个比较器，
        // 保证网络标签页与背包标签页的先后顺序完全一致。
        items.sort(ItemSort.comparator(sortMode, times));
    }

    private static void sendBatches(ServerPlayer player, byte source, List<ItemStack> items, int totalKinds) {
        if (items.isEmpty()) {
            NetworkHandler.CHANNEL.sendToPlayer(player,
                    new NetworkHandler.SyncItemBagPacket(source, List.of(), true, true, totalKinds));
            return;
        }
        for (int from = 0; from < items.size(); from += SYNC_BATCH) {
            int to = Math.min(from + SYNC_BATCH, items.size());
            NetworkHandler.CHANNEL.sendToPlayer(player,
                    new NetworkHandler.SyncItemBagPacket(
                            source, items.subList(from, to), from == 0, to >= items.size(), totalKinds));
        }
    }

    /** 取出「存储网络」里的物品：按玩家设定的存储优先级依次尝试，放不下的退回网络。 */
    public static void withdrawNetwork(ServerPlayer player, ItemStack template, int amount) {
        if (template == null || template.isEmpty()) return;
        List<NetworkHandle> nets = networksWithoutBag(player);
        if (nets.isEmpty()) {
            player.displayClientMessage(Component.literal(NetworkIO.noNetworkMessage()), true);
            invalidateNetworkCache(player);
            return;
        }

        int want = amount <= 0 ? 1 : amount;
        ItemStack got = NetworkIO.extract(nets, template.copyWithCount(1), want);
        if (got.isEmpty()) {
            player.displayClientMessage(
                    Component.translatable("message.infinitestats.bag.empty_entry"), true);
            invalidateNetworkCache(player);
            return;
        }

        ItemStack left = got.copy();
        player.getInventory().add(left);
        if (!left.isEmpty()) {
            NetworkIO.insert(nets, left);
            player.displayClientMessage(
                    Component.translatable("message.infinitestats.bag.inventory_full"), true);
        }
        player.getInventory().setChanged();
        player.containerMenu.broadcastChanges();
        // 缓存里的数量已经过时；刷新由客户端带上当前搜索词重新请求（这样不会把界面重置成全量）
        invalidateNetworkCache(player);
    }

    /** 当前可用的外部存储（排除本模组背包）。 */
    /** {@link #depositToNetwork} 的返回值：没有任何可写入的外部网络。 */
    public static final long NO_EXTERNAL_NETWORK = -1L;

    /**
     * 把无尽背包里的物品存进外部存储网络（RS / AE2 / BD / 汤姆 / 背包模组）。
     * <p>
     * 与「全部存入」方向相反：那个是把身上 36 格收进无尽背包，这个是把无尽背包导进
     * 已经连上的存储网络。排除本模组背包本身（kind 5），否则等于自己存自己。
     *
     * @return 成功转移的件数；{@link #NO_EXTERNAL_NETWORK} 表示没有任何可写入的网络
     */
    public static long depositToNetwork(ServerPlayer player) {
        ItemBag bag = bagOf(player);
        if (bag == null) return 0;
        List<NetworkHandle> nets = networksWithoutBag(player);
        if (nets.isEmpty()) return NO_EXTERNAL_NETWORK;

        long total = 0;
        for (ItemBag.Entry entry : new ArrayList<>(bag.entries())) {
            ItemStack proto = entry.prototype();
            long count = entry.count();
            if (count <= 0) continue;
            // 一次塞一个大数量：标准 IItemHandler 会按槽位上限自行拆分并返回剩余，
            // 比按 64 个循环快几个数量级（背包里动辄几十万件）。
            int batch = (int) Math.min(count, 1_000_000);
            ItemStack toInsert = proto.copy();
            toInsert.setCount(batch);
            ItemStack left = NetworkIO.insert(nets, toInsert);
            long moved = (long) batch - left.getCount();
            if (moved <= 0) continue;
            bag.extract(proto, moved);
            total += moved;
        }
        if (total > 0) {
            invalidateNetworkCache(player);
            sync(player);
        }
        return total;
    }

    private static List<NetworkHandle> networksWithoutBag(ServerPlayer player) {
        List<NetworkHandle> out = new ArrayList<>();
        for (NetworkHandle h : NetworkIO.getNetworks(player)) {
            if (h.kind != 5) out.add(h);
        }
        return out;
    }
}
