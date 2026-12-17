package com.infinitestats.bag;


import com.infinitestats.Config;
import com.infinitestats.compat.NetworkHandle;
import com.infinitestats.compat.NetworkIO;
import com.infinitestats.network.NetworkHandler;
import com.infinitestats.itemedit.ItemCategory;
import com.infinitestats.itemedit.ItemSearch;
import com.infinitestats.itemedit.ItemSort;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.fluids.FluidActionResult;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidType;
import net.minecraftforge.fluids.FluidUtil;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.infinitestats.network.packet.bag.SyncBagFluidPacket;
import com.infinitestats.network.packet.bag.SyncItemBagPacket;

/**
 * 服务端侧的背包动作：取出、全部存入、把最新内容推回客户端。
 * <p>
 * 所有入口（界面点击、数据包处理）都必须先过 {@link #unlocked(ServerPlayer)}，
 * 属性没解锁时既不读也不写 —— 界面被改造过的客户端也无法凭空开箱。
 */
public final class ItemBagActions {

    /** 每次同步包携带的最大条目数：太多了会撞上 Forge 的包大小上限。 */
    private static final int SYNC_BATCH = 100;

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
        return player.getCapability(com.infinitestats.stats.PlayerStatsProvider.PLAYER_STATS)
                .map(stats -> stats.isToggleActive("item_bag"))
                .orElse(false);
    }

    public static ItemBag bagOf(ServerPlayer player) {
        return player.getCapability(ItemBagProvider.ITEM_BAG).orElse(null);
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
        if (got.isEmpty()) got = bag.extractOnly(template, want);
        if (got.isEmpty()) {
            player.displayClientMessage(
                    Component.translatable("message.infinitestats.bag.empty_entry"), true);
            sync(player);
            return;
        }

        // 单击（一次一件）跟着鼠标走；Shift 取 64 / Ctrl 取全部这种「快捷键取出」直接进物品栏，
        // 和原版容器的 Shift 快速移动一个语义 —— 整批的东西挂在鼠标上反而没法放
        ItemStack left = giveToPlayer(player, got, want <= 1);
        if (!left.isEmpty()) {
            // 光标和物品栏都放不下：只退没放下的那部分，不丢在地上
            got.setCount(left.getCount());
            bag.insert(got);
            player.displayClientMessage(
                    Component.translatable("message.infinitestats.bag.inventory_full"), true);
        }
        player.getInventory().setChanged();
        player.containerMenu.broadcastChanges();
        sync(player);
    }

    /**
     * 光标上正拿着<b>同一种</b>物品时，对着网格再点一下 —— 和原版容器一样「继续拿」，把光标这摞补满。
     * <p>
     * 原版里拿着东西点同种物品的槽位，取的是「槽里有多少」与「光标还差多少」里小的那个；
     * 这里没有真实槽位，就按光标还能装多少（{@link ItemStack#getMaxStackSize()} - 当前数量）
     * 从背包里取同样多 —— 一件不多、一件不少。光标已经满了、或者拿的是别的东西就什么都不做。
     */
    public static void withdrawToCursor(ServerPlayer player, ItemStack template) {
        if (template == null || template.isEmpty()) return;
        ItemBag bag = bagOf(player);
        if (bag == null) return;

        int room = cursorRoom(player, template);
        if (room <= 0) return;

        ItemStack got = bag.extract(template, room);
        if (got.isEmpty()) got = bag.extractOnly(template, room);
        if (got.isEmpty()) {
            player.displayClientMessage(
                    Component.translatable("message.infinitestats.bag.empty_entry"), true);
            sync(player);
            return;
        }
        ItemStack left = putOnCursor(player, got);
        if (!left.isEmpty()) bag.insert(left);
        player.getInventory().setChanged();
        player.containerMenu.broadcastChanges();
        sync(player);
    }

    /** 光标上同种物品还能再装多少件（光标空着、或拿的是别的东西 → 0）。 */
    private static int cursorRoom(ServerPlayer player, ItemStack template) {
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == null) return 0;
        ItemStack carried = menu.getCarried();
        if (carried.isEmpty() || !ItemStack.isSameItemSameTags(carried, template)) return 0;
        return Math.max(0, carried.getMaxStackSize() - carried.getCount());
    }

    /**
     * 把取出的物品交给玩家 —— <b>优先挂到鼠标光标上</b>，和原版从容器里拿东西一样。
     * <p>
     * 以前是先塞 36 格、塞不下才挂光标：无尽背包会把地上的掉落自动收走，玩家的物品栏
     * 经常长期是满的，于是点一下取物先被塞进某一格、鼠标上反而空着，和原版手感完全不同；
     * 鼠标上已经有东西时更别扭 —— 取出的物品绕过光标直接进包，看起来像「点了没反应」。
     * <p>
     * 现在的顺序：光标（空 → 放上去；同类未满 → 合并）→ 物品栏 → 都放不下才退回背包。
     * 光标一次最多挂一摞（{@link ItemStack#getMaxStackSize()}）。批量取出（Shift 64 /
     * Ctrl 全部）由调用方传 {@code cursorFirst = false} 直接进物品栏，不走光标。
     *
     * @param cursorFirst 是否优先挂光标（单击取物 true；Shift / Ctrl 批量取出、滑动取出 false）
     * @return 没放下的部分（空 = 全部到手）
     */
    private static ItemStack giveToPlayer(ServerPlayer player, ItemStack stack, boolean cursorFirst) {
        ItemStack left = stack.copy();
        if (cursorFirst) left = putOnCursor(player, left);
        if (!left.isEmpty()) player.getInventory().add(left);
        if (!left.isEmpty() && !cursorFirst) left = putOnCursor(player, left);
        return left;
    }

    /** 把一摞物品挂到光标上（能挂多少挂多少），返回没挂上的部分。 */
    private static ItemStack putOnCursor(ServerPlayer player, ItemStack stack) {
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == null || stack.isEmpty()) return stack;

        ItemStack carried = menu.getCarried();
        int cap = Math.max(1, stack.getMaxStackSize());
        int take;
        if (carried.isEmpty()) {
            take = Math.min(stack.getCount(), cap);
            menu.setCarried(stack.copyWithCount(take));
        } else if (ItemStack.isSameItemSameTags(carried, stack)) {
            take = Math.min(stack.getCount(), cap - carried.getCount());
            if (take <= 0) return stack;
            carried.grow(take);
            menu.setCarried(carried);
        } else {
            // 光标上挂着别的东西：这一摞放不上去，交给物品栏
            return stack;
        }
        syncCarried(player, menu);
        return take >= stack.getCount()
                ? ItemStack.EMPTY
                : stack.copyWithCount(stack.getCount() - take);
    }

    /** 光标物品不在 {@code broadcastChanges} 的同步范围内，必须单独发一次 -1 号槽位。 */
    private static void syncCarried(ServerPlayer player, AbstractContainerMenu menu) {
        if (player.connection == null) return;
        player.connection.send(new net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket(
                menu.containerId, menu.getStateId(), -1, menu.getCarried()));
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
        return depositOpenContainer(player, true);
    }

    /**
     * {@link #depositOpenContainer(ServerPlayer)} 的可控版本。
     *
     * @param syncClient 是否立刻把背包内容全量推给客户端。自动存入每 0.5 秒跑一次，
     *                   那时候玩家看的是容器界面、不是背包，没必要每次都推一份全量背包。
     */
    public static int depositOpenContainer(ServerPlayer player, boolean syncClient) {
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
            if (syncClient) sync(player);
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
            if (got.isEmpty() && !network) got = bag.extractOnly(t, want);
            if (got.isEmpty()) continue;
            // 滑动是批量操作：先进物品栏，剩余才挂光标；都放不下就原路退回
            ItemStack left = giveToPlayer(player, got, false);
            moved += Math.max(0, got.getCount() - left.getCount());
            if (!left.isEmpty()) {
                got.setCount(left.getCount());
                if (network) NetworkIO.insert(nets, got);
                else bag.insert(got);
            }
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
     * 把鼠标光标上拿着的那一摞收进无尽背包。
     * <p>
     * 无尽背包界面的网格不是真实槽位，鼠标上的物品点不到可放置的位置；
     * 对着网格点击时就用这个动作把手里这摞存进去 —— 语义是「放下」，<b>不会</b>
     * 再顺手取出点中的那件（那是原版槽位的「对调」，这里不做）。
     * <b>只认当前打开容器的光标物品</b>，物品本来就属于玩家，任何菜单下调用都安全。
     *
     * @return 收进背包的数量（0 = 光标上没有东西）
     */
    public static int depositCarried(ServerPlayer player) {
        ItemBag bag = bagOf(player);
        AbstractContainerMenu menu = player.containerMenu;
        if (bag == null || menu == null) return 0;

        ItemStack carried = menu.getCarried();
        if (carried.isEmpty()) return 0;

        int before = carried.getCount();
        long rest = bag.insert(carried);
        int left = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, rest));
        menu.setCarried(left > 0 ? carried.copyWithCount(left) : ItemStack.EMPTY);

        player.getInventory().setChanged();
        // 光标物品不走 broadcastChanges，必须单独发一次，否则客户端还挂着已经存进去的那摞
        syncCarried(player, menu);
        menu.broadcastChanges();
        sync(player);
        return before - left;
    }

    /** 把背包内容全量推给客户端（按 {@link #SYNC_BATCH} 条分包）。 */
    public static void sync(ServerPlayer player) {
        ItemBag bag = bagOf(player);
        sendBatches(player, ItemBagProvider.SOURCE_BAG,
                bag == null ? List.of() : bag.snapshot(),
                bag == null ? ItemSort.NO_TIMES : bag.timeSource(), 0);
        syncFluids(player);
        // 背包变了：让 RS / BD 那边的「背包存储」立刻重算，不用等下一次定时刷新
        com.infinitestats.compat.StorageRelay.requestRefresh();
        // FTB Quests：物品检测任务只认原版物品栏，得主动让它重扫一次（内部有节流）
        com.infinitestats.compat.FtbQuestsCompat.notifyBagChanged(player);
    }

    /**
     * 把背包里收容的液体账本全量推给客户端（按 {@link #SYNC_BATCH} 条分包）。
     * <p>
     * 液体种类通常远少于物品种类，但数量是 mB 的 {@code long}，与物品数量分开传。
     */
    public static void syncFluids(ServerPlayer player) {
        ItemBag bag = bagOf(player);
        List<ItemBag.FluidEntry> entries = bag == null ? List.of() : bag.fluidEntries();
        if (entries.isEmpty()) {
            NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new SyncBagFluidPacket(List.of(), new long[0], new long[0], new long[0], true, true));
            return;
        }
        for (int from = 0; from < entries.size(); from += SYNC_BATCH) {
            int to = Math.min(from + SYNC_BATCH, entries.size());
            int size = to - from;
            List<FluidStack> fluids = new ArrayList<>(size);
            long[] amounts = new long[size];
            long[] inserted = new long[size];
            long[] modified = new long[size];
            for (int i = 0; i < size; i++) {
                ItemBag.FluidEntry e = entries.get(from + i);
                fluids.add(new FluidStack(e.prototype(), 1));
                amounts[i] = e.amount();
                inserted[i] = e.insertedAt();
                modified[i] = e.modifiedAt();
            }
            NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new SyncBagFluidPacket(fluids, amounts, inserted, modified,
                            from == 0, to >= entries.size()));
        }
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
            sendBatches(player, ItemBagProvider.SOURCE_NETWORK, List.of(), ItemSort.NO_TIMES, 0);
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
        ItemSort.TimeSource times = netTimeSource(player.getUUID());
        sortStacks(matched, sortMode, times);

        int total = matched.size();
        if (matched.size() > NETWORK_KIND_LIMIT) {
            matched = new ArrayList<>(matched.subList(0, NETWORK_KIND_LIMIT));
        }
        sendBatches(player, ItemBagProvider.SOURCE_NETWORK, matched, times, total);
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

    private static String timeKey(ItemStack stack) {
        return net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(stack.getItem())
                + ":" + (stack.getTag() == null ? "" : stack.getTag().toString());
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
        }
    }

    private static void sortStacks(List<ItemStack> items, int sortMode, ItemSort.TimeSource times) {
        // 多级排序（主键 + 次键 + 方向）由 ItemSort 统一解释，客户端用同一个比较器，
        // 保证网络标签页与背包标签页的先后顺序完全一致。
        items.sort(ItemSort.comparator(sortMode, times));
    }

    private static void sendBatches(ServerPlayer player, byte source, List<ItemStack> items,
                                    ItemSort.TimeSource times, int totalKinds) {
        if (items.isEmpty()) {
            NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new SyncItemBagPacket(source, List.of(),
                            new long[0], new long[0], true, true, totalKinds));
            return;
        }
        for (int from = 0; from < items.size(); from += SYNC_BATCH) {
            int to = Math.min(from + SYNC_BATCH, items.size());
            List<ItemStack> batch = items.subList(from, to);
            int size = batch.size();
            long[] inserted = new long[size];
            long[] modified = new long[size];
            for (int i = 0; i < size; i++) {
                inserted[i] = times.inserted(batch.get(i));
                modified[i] = times.modified(batch.get(i));
            }
            NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new SyncItemBagPacket(
                            source, batch, inserted, modified,
                            from == 0, to >= items.size(), totalKinds));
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

        // 单击（一次一件）跟着鼠标走；Shift 取 64 / Ctrl 取全部这种「快捷键取出」直接进物品栏，
        // 和原版容器的 Shift 快速移动一个语义 —— 整批的东西挂在鼠标上反而没法放
        ItemStack left = giveToPlayer(player, got, want <= 1);
        if (!left.isEmpty()) {
            got.setCount(left.getCount());
            NetworkIO.insert(nets, got);
            player.displayClientMessage(
                    Component.translatable("message.infinitestats.bag.inventory_full"), true);
        }
        player.getInventory().setChanged();
        player.containerMenu.broadcastChanges();
        // 缓存里的数量已经过时；刷新由客户端带上当前搜索词重新请求（这样不会把界面重置成全量）
        invalidateNetworkCache(player);
    }

    /**
     * 「存储网络」版的 {@link #withdrawToCursor}：光标上已经拿着同种物品，
     * 点一下网络里的那件就把光标这一摞补满，和原版容器继续拿一致。
     */
    public static void withdrawNetworkToCursor(ServerPlayer player, ItemStack template) {
        if (template == null || template.isEmpty()) return;
        List<NetworkHandle> nets = networksWithoutBag(player);
        if (nets.isEmpty()) {
            player.displayClientMessage(Component.literal(NetworkIO.noNetworkMessage()), true);
            invalidateNetworkCache(player);
            return;
        }

        int room = cursorRoom(player, template);
        if (room <= 0) return;

        ItemStack got = NetworkIO.extract(nets, template.copyWithCount(1), room);
        if (got.isEmpty()) {
            player.displayClientMessage(
                    Component.translatable("message.infinitestats.bag.empty_entry"), true);
            invalidateNetworkCache(player);
            return;
        }
        ItemStack left = putOnCursor(player, got);
        if (!left.isEmpty()) NetworkIO.insert(nets, left);
        player.getInventory().setChanged();
        player.containerMenu.broadcastChanges();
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

    // ======================== 液体收容与取出 ========================

    /**
     * 无尽背包的流体账本适配器：让 Forge 的 {@link IFluidHandler} 通用工具
     * （{@link FluidUtil#tryEmptyContainer} / {@link FluidUtil#tryFillContainer}）直接对接本模组的液体账本，
     * 自动兼容原版桶、模组储罐 / 流体单元等所有实现 {@code FLUID_HANDLER_ITEM} 的容器。
     */
    private static final class BagFluidHandler implements IFluidHandler {
        private final ItemBag bag;
        /** 限定只能取这一种流体；{@code null} 表示作为接收方时接受任意流体。 */
        private final FluidStack target;

        BagFluidHandler(ItemBag bag, FluidStack target) {
            this.bag = bag;
            this.target = target;
        }

        @Override
        public int getTanks() {
            return 1;
        }

        @Override
        public FluidStack getFluidInTank(int tank) {
            if (target == null || target.isEmpty()) return FluidStack.EMPTY;
            long have = bag.fluidCount(target);
            if (have <= 0) return FluidStack.EMPTY;
            return new FluidStack(target, (int) Math.min(have, Integer.MAX_VALUE));
        }

        @Override
        public int getTankCapacity(int tank) {
            return Integer.MAX_VALUE;
        }

        @Override
        public boolean isFluidValid(int tank, FluidStack stack) {
            return target == null || (stack != null && target.isFluidEqual(stack));
        }

        @Override
        public int fill(FluidStack resource, FluidAction action) {
            if (resource == null || resource.isEmpty()) return 0;
            if (target != null && !target.isFluidEqual(resource)) return 0;
            int amount = resource.getAmount();
            if (amount <= 0) return 0;
            if (action.simulate()) return amount;
            long remaining = bag.insertFluid(resource);
            return (int) Math.max(0L, amount - remaining);
        }

        @Override
        public FluidStack drain(FluidStack resource, FluidAction action) {
            if (resource == null || resource.isEmpty()) return FluidStack.EMPTY;
            if (target != null && !target.isFluidEqual(resource)) return FluidStack.EMPTY;
            return drainFromBag(resource, Math.min(resource.getAmount(), Integer.MAX_VALUE), action);
        }

        @Override
        public FluidStack drain(int maxDrain, FluidAction action) {
            if (target == null || target.isEmpty() || maxDrain <= 0) return FluidStack.EMPTY;
            return drainFromBag(target, maxDrain, action);
        }

        private FluidStack drainFromBag(FluidStack proto, int maxDrain, FluidAction action) {
            if (maxDrain <= 0) return FluidStack.EMPTY;
            long have = bag.fluidCount(proto);
            int amount = (int) Math.min(have, maxDrain);
            if (amount <= 0) return FluidStack.EMPTY;
            if (action.execute()) bag.extractFluid(proto, amount);
            return new FluidStack(proto, amount);
        }
    }

    /**
     * 把光标上流体容器里的液体吸进背包，容器变成空容器（留在光标 / 背包）。
     * <p>
     * 通用走 {@link FluidUtil#tryEmptyContainer}：原版桶（水 / 岩浆 / 牛奶 / 细雪与模组桶）、
     * 模组储罐 / 流体单元等凡是有 {@code FLUID_HANDLER_ITEM} 能力的都能被吸干；
     * 多槽容器会循环吸空，直到没有可吸的液体或结果为空容器。
     */
    public static void drainCarriedFluid(ServerPlayer player) {
        ItemBag bag = bagOf(player);
        AbstractContainerMenu menu = player.containerMenu;
        if (bag == null || menu == null) return;
        ItemStack carried = menu.getCarried();
        if (carried.isEmpty()) {
            player.displayClientMessage(
                    Component.translatable("message.infinitestats.bag.fluid.nothing"), true);
            return;
        }

        ItemStack working = carried.copyWithCount(1);
        long moved = 0L;
        // 多槽容器（如部分模组的储罐/电池式容器）一次只能倒出第一槽，循环到吸不动为止
        for (int pass = 0; pass < 8; pass++) {
            long before = bag.totalFluidAmount();
            FluidActionResult result = FluidUtil.tryEmptyContainer(
                    working, new BagFluidHandler(bag, null), Integer.MAX_VALUE, player, true);
            long delta = bag.totalFluidAmount() - before;
            if (!result.isSuccess() || delta <= 0L) break;
            moved += delta;
            working = result.getResult();
            if (working.isEmpty()) break;
        }
        if (moved <= 0L) {
            player.displayClientMessage(
                    Component.translatable("message.infinitestats.bag.fluid.nothing"), true);
            return;
        }

        if (carried.getCount() <= 1) {
            menu.setCarried(working.isEmpty() ? ItemStack.EMPTY : working);
        } else {
            carried.shrink(1);
            menu.setCarried(carried.isEmpty() ? ItemStack.EMPTY : carried);
            if (!working.isEmpty()) {
                player.getInventory().placeItemBackInInventory(working);
            }
        }
        syncCarried(player, menu);
        player.getInventory().setChanged();
        menu.broadcastChanges();
        player.displayClientMessage(
                Component.translatable("message.infinitestats.bag.fluid.drained", moved), true);
        sync(player);
    }

    /**
     * 从液体账本取出液体，灌进光标上的容器 / 变成对应流体桶。
     * <p>
     * <ul>
     *   <li>光标拿着流体容器（模组储罐 / 空桶 / 已装同种流体的容器）→ 往里灌；</li>
     *   <li>光标空着 → 借一个空桶接成对应流体桶（该流体有桶才能这样做）；</li>
     *   <li>光标是别的东西 → 灌不进去，提示需要手持容器。</li>
     * </ul>
     *
     * @param want 最多取多少 mB（≤0 按一桶 1000 mB；{@link Integer#MAX_VALUE} 表示灌满容器）
     */
    public static void withdrawFluid(ServerPlayer player, FluidStack template, int want) {
        if (template == null || template.isEmpty()) return;
        ItemBag bag = bagOf(player);
        AbstractContainerMenu menu = player.containerMenu;
        if (bag == null || menu == null) return;

        long have = bag.fluidCount(template);
        if (have <= 0L) {
            player.displayClientMessage(
                    Component.translatable("message.infinitestats.bag.fluid.empty_entry"), true);
            sync(player);
            return;
        }

        int max = want <= 0 ? FluidType.BUCKET_VOLUME : want;
        BagFluidHandler source = new BagFluidHandler(bag, template);
        ItemStack carried = menu.getCarried();
        long before = bag.totalFluidAmount();

        if (carried.isEmpty()) {
            // 空手：试着用空桶接成流体桶（一次最多一桶）
            int bucketWant = Math.min(max, FluidType.BUCKET_VOLUME);
            FluidActionResult result = FluidUtil.tryFillContainer(
                    new ItemStack(Items.BUCKET), source, bucketWant, player, true);
            if (!result.isSuccess() || result.getResult().isEmpty()) {
                player.displayClientMessage(Component.translatable(
                        "message.infinitestats.bag.fluid.need_container",
                        template.getDisplayName()), true);
                return;
            }
            menu.setCarried(result.getResult());
        } else {
            FluidActionResult result = FluidUtil.tryFillContainer(
                    carried.copyWithCount(1), source, max, player, true);
            if (!result.isSuccess()) {
                player.displayClientMessage(Component.translatable(
                        "message.infinitestats.bag.fluid.fill_failed",
                        template.getDisplayName()), true);
                return;
            }
            ItemStack filled = result.getResult();
            if (carried.getCount() <= 1) {
                menu.setCarried(filled);
            } else {
                carried.shrink(1);
                menu.setCarried(carried.isEmpty() ? ItemStack.EMPTY : carried);
                if (!filled.isEmpty()) {
                    if (!player.getInventory().add(filled)) {
                        player.getInventory().placeItemBackInInventory(filled);
                    }
                }
            }
        }

        if (before - bag.totalFluidAmount() <= 0L) {
            player.displayClientMessage(Component.translatable(
                    "message.infinitestats.bag.fluid.fill_failed",
                    template.getDisplayName()), true);
            return;
        }
        syncCarried(player, menu);
        player.getInventory().setChanged();
        menu.broadcastChanges();
        sync(player);
    }

    private static List<NetworkHandle> networksWithoutBag(ServerPlayer player) {
        List<NetworkHandle> out = new ArrayList<>();
        for (NetworkHandle h : NetworkIO.getNetworks(player)) {
            if (h.kind != 5) out.add(h);
        }
        return out;
    }
}
