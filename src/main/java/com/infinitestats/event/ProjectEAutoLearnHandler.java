package com.infinitestats.event;

import com.infinitestats.Config;
import com.infinitestats.InfiniteStats;
import com.infinitestats.compat.ProjectEBridge;
import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent;
import net.neoforged.neoforge.event.entity.player.PlayerContainerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 等价交换（ProjectE）「自动学习」事件处理器。
 *
 * 双重门控：
 *  1. 全局开关 Config.PE_AUTO_LEARN —— 主开关，关闭则所有人的自动学习都无效
 *  2. 玩家加点 pe_auto_learn —— 每个玩家需在属性面板投入 5 点解锁
 *
 * 仅在检测到 projecte 模组、主开关开启、且该玩家已解锁 pe_auto_learn 属性时生效。
 *
 * 机制：
 *  - 即时触发：拾取 / 合成 / 烧炼 / 关闭容器时立刻学习。关闭容器覆盖从箱子、潜影盒、
 *    漏斗、酿造台等界面里拿走物品的情况，不需要等定时扫描。
 *  - 轻量兜底：每 4 tick（0.2 秒）扫描一次「主背包 + 护甲 + 副手 + 末影箱」，
 *    覆盖村民交易 / 钓鱼 / 铁砧 / 直接放入等所有获取途径。
 *    单轮最多 68 次 isEmpty 判定，只有非空槽才查一次注册名，开销可忽略。
 *  - 批量同步：同一轮扫描学到的新物品只向客户端发送一个知识同步包。
 *  - 本地缓存：按物品注册名（ResourceLocation，无字符串分配）记录已学，避免重复调用 ProjectE API。
 */
@EventBusSubscriber(modid = InfiniteStats.MODID)
public final class ProjectEAutoLearnHandler {

    /** 玩家 UUID -> 已处理过的物品注册名集合（本地缓存，避免重复学习）。 */
    private static final Map<UUID, Set<ResourceLocation>> LEARNED = new ConcurrentHashMap<>();

    /** 兜底扫描间隔（tick）：4 tick = 0.2 秒。 */
    private static final int SCAN_INTERVAL = 4;

    private ProjectEAutoLearnHandler() {
    }

    /**
     * 检查自动学习是否对给定玩家生效。
     * 条件：ProjectE 已加载 + 全局主开关开启 + 该玩家已投入足够点数解锁 pe_auto_learn 属性。
     */
    private static boolean enabled(Player player) {
        if (!ProjectEBridge.isProjectELoaded() || !Config.PE_AUTO_LEARN.get()) return false;
        if (player == null) return false;
        PlayerStats stats = PlayerStatsProvider.of(player).orElse(null);
        return stats != null && stats.isToggleActive("pe_auto_learn");
    }

    private static Set<ResourceLocation> known(Player player) {
        return LEARNED.computeIfAbsent(player.getUUID(), k -> ConcurrentHashMap.newKeySet());
    }

    private static ResourceLocation keyOf(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem());
    }

    /**
     * 学习单个物品（事件即时路径）。每个玩家的同一物品只向 ProjectE 提交一次。
     * 只有 ProjectE 真正接收了该物品（返回值 true），才加入已处理集合。
     */
    private static void learn(Player player, ItemStack stack) {
        if (player == null || stack == null || stack.isEmpty()) return;
        Set<ResourceLocation> known = known(player);
        ResourceLocation key = keyOf(stack);
        if (!known.add(key)) return;
        if (!ProjectEBridge.learn(player, stack)) {
            // 没学成（例如 ProjectE 暂时拒绝）就剔除，下一轮扫描再试
            known.remove(key);
        }
    }

    // ============ 即时触发事件 ============

    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onPickup(ItemEntityPickupEvent.Pre event) {
        if (!enabled(event.getPlayer())) return;
        learn(event.getPlayer(), event.getItemEntity().getItem());
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onCrafted(PlayerEvent.ItemCraftedEvent event) {
        if (!enabled(event.getEntity())) return;
        learn(event.getEntity(), event.getCrafting());
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onSmelted(PlayerEvent.ItemSmeltedEvent event) {
        if (!enabled(event.getEntity())) return;
        learn(event.getEntity(), event.getSmelting());
    }

    /** 关闭任意容器界面（箱子 / 潜影盒 / 漏斗 / 酿造台…）时立即补一次扫描。 */
    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onContainerClosed(PlayerContainerEvent.Close event) {
        Player player = event.getEntity();
        if (player == null || player.level().isClientSide) return;
        if (!enabled(player)) return;
        scanInventory(player);
    }

    // ============ 轻量兜底扫描 ============

    @SubscribeEvent
    public static void onPlayerTick(PlayerTickEvent.Post event) {
        Player player = event.getEntity();
        if (player == null || player.level().isClientSide) return;
        if (!enabled(player)) return;
        // 每隔 SCAN_INTERVAL tick 扫描一次；叠加玩家 ID 错开相位，避免所有玩家同一 tick 集中扫描
        if (((player.tickCount + player.getId()) % SCAN_INTERVAL) != 0) return;
        scanInventory(player);
    }

    /** 扫描玩家主背包、护甲、副手、末影箱，批量学习其中所有未学过的物品。 */
    private static void scanInventory(Player player) {
        Set<ResourceLocation> known = known(player);
        var inv = player.getInventory();
        List<ItemStack> pending = collect(inv.items, known, null);
        pending = collect(inv.armor, known, pending);
        pending = collect(inv.offhand, known, pending);
        var ec = player.getEnderChestInventory();
        for (int i = 0, size = ec.getContainerSize(); i < size; i++) {
            pending = collect(ec.getItem(i), known, pending);
        }
        if (pending == null) return;

        List<ItemStack> added = ProjectEBridge.learnBatch(player, pending);
        if (added.size() != pending.size()) {
            // 未学成的物品从缓存剔除，下一轮继续尝试
            for (ItemStack stack : pending) known.remove(keyOf(stack));
            for (ItemStack stack : added) known.add(keyOf(stack));
        }
    }

    private static List<ItemStack> collect(Iterable<ItemStack> stacks, Set<ResourceLocation> known, List<ItemStack> pending) {
        for (ItemStack stack : stacks) {
            pending = collect(stack, known, pending);
        }
        return pending;
    }

    private static List<ItemStack> collect(ItemStack stack, Set<ResourceLocation> known, List<ItemStack> pending) {
        if (stack == null || stack.isEmpty()) return pending;
        if (!known.add(keyOf(stack))) return pending;
        if (pending == null) pending = new ArrayList<>(16);
        pending.add(stack);
        return pending;
    }

    // ============ 登录 / 登出 ============

    @SubscribeEvent
    public static void onLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (!enabled(event.getEntity())) return;
        scanInventory(event.getEntity());
    }

    @SubscribeEvent
    public static void onLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        // 无论自动学习是否激活，都释放缓存，避免内存泄漏
        LEARNED.remove(event.getEntity().getUUID());
    }
}
