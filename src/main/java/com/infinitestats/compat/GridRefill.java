package com.infinitestats.compat;

import com.infinitestats.compat.NetworkHandle;
import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/**
 * 原版合成台的「从存储网络补料」。
 * <p>
 * 随身工作台有自己的 {@code AutoRefillResultSlot}；原版工作台与玩家背包 2×2 用的是原版
 * {@code ResultSlot}，本模组通过 {@code ResultSlotMixin} 在取走成品后回调到这里，
 * 把被消耗掉的材料从已连接的存储网络（RS / AE2 / BD / 汤姆 / 无比背包）补回网格，
 * 于是玩家<b>不用打开任何存储终端</b>也能连续制作。
 *
 * <h2>只在服务端补</h2>
 * 网络里的数量是服务端权威，客户端只负责显示。补完由 {@code slotsChanged} 触发一次刷新，
 * 结果格与网格一起同步给客户端。
 *
 * <h2>为什么不从玩家背包补</h2>
 * 原版工作台的材料本来就是玩家从背包里手动拖进去的；再从背包自动补会把玩家背包里的
 * 存货无声地吸进网格，容易让人以为东西丢了。只补存储网络这一路。
 */
public final class GridRefill {

    /**
     * 补料批处理深度。
     * <p>
     * 补 9 个槽位会连续触发 9 次 {@code slotsChanged}，每次都重算配方 + 给客户端发整包；
     * Shift 连做时这会被放大成几百上千次。批处理期间抑制容器变更回调，整批做完只重算一次。
     */
    private static int batchDepth;

    private GridRefill() {
    }

    public static void beginBatch() {
        batchDepth++;
    }

    public static void endBatch() {
        batchDepth = Math.max(0, batchDepth - 1);
    }

    public static boolean isBatching() {
        return batchDepth > 0;
    }

    /**
     * 按取出前的网格快照，把被消耗掉的槽位从存储网络补回差额。
     *
     * @param before 取出前每个网格槽的副本（空槽表示原本就没放东西，不补）
     * @return 是否真的补进了东西
     */
    public static boolean refill(Player player, CraftingContainer craftSlots, ItemStack[] before) {
        if (player == null || player.level().isClientSide()) return false;
        if (craftSlots == null || before == null || before.length == 0) return false;
        // 玩家在无尽背包界面关掉了「补料」：材料照常消耗，不再从存储网络补回
        boolean autoRefill = player.getCapability(PlayerStatsProvider.PLAYER_STATS)
                .map(PlayerStats::isGridAutoRefillEnabled)
                .orElse(true);
        if (!autoRefill) return false;

        List<NetworkHandle> nets = NetworkIO.getNetworks(player, PlayerStats.SCOPE_CRAFTING);
        if (nets.isEmpty()) return false;

        boolean changed = false;
        beginBatch();
        try {
            int size = Math.min(before.length, craftSlots.getContainerSize());
            for (int i = 0; i < size; i++) {
                ItemStack pre = before[i];
                if (pre.isEmpty()) continue;
                ItemStack now = craftSlots.getItem(i);
                // 取出后槽位变成了别的东西（余料替换 / 容器返还），别动它
                if (!now.isEmpty() && !ItemStack.isSameItemSameTags(pre, now)) continue;
                int deficit = pre.getCount() - now.getCount();
                if (deficit <= 0) continue;

                ItemStack got = NetworkIO.extract(nets, pre.copyWithCount(deficit), deficit);
                if (got.isEmpty()) continue;
                if (now.isEmpty()) {
                    craftSlots.setItem(i, got);
                } else {
                    now.grow(got.getCount());
                    craftSlots.setItem(i, now);
                }
                changed = true;
            }
        } finally {
            endBatch();
        }

        // 批处理期间没触发 slotsChanged，这里补一次：结果格重算 + 同步客户端
        if (changed && player.containerMenu != null) {
            player.containerMenu.slotsChanged(craftSlots);
        }
        return changed;
    }
}
