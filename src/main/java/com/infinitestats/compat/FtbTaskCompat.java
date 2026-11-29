package com.infinitestats.compat;

import com.infinitestats.bag.ItemBag;
import com.infinitestats.bag.ItemBagProvider;
import com.infinitestats.mixin.FtbTaskSequenceAccessor;
import dev.ftb.mods.ftbquests.quest.TeamData;
import dev.ftb.mods.ftbquests.quest.task.ItemTask;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * 「提交即消耗」物品任务的无尽背包补料。
 * <p>
 * 只在 {@code ItemTask#submitTask} 末尾调用（由 {@code FtbQuestsItemTaskMixin} 触发），
 * 而此时 FTB 已经按自己的规则把玩家物品栏里能交的都交掉了，所以这里只处理**剩余缺口**：
 * <ol>
 *   <li>算还差多少（{@code 上限 - 当前进度}）；</li>
 *   <li>用 FTB 自己的 {@code test(ItemStack)} 从背包里挑匹配的条目（过滤器与 NBT 口径完全一致）；</li>
 *   <li>扣出来、用 FTB 自己的 {@code addProgress} 推进度；</li>
 *   <li>进度因为并发 / 上限变化没收下的部分，<b>按原样退回背包</b>，不让物品凭空消失。</li>
 * </ol>
 * <p>
 * 为什么不用「拦截提交包、自己算」那套（参考 rs_integration 的做法）：我们只差「背包兜底」这一块，
 * 原生逻辑已经处理了物品栏、进度上限、任务链顺序、提示与完成回调；在这里补一刀最少，
 * 也不会出现两套提交流程打架。
 * <p>
 * 这个类引用了 FTB 的类型，<b>只有实名装了 FTB Quests 时才会被加载</b>（调用方是它自己的类）。
 */
public final class FtbTaskCompat {

    private FtbTaskCompat() {
    }

    public static void topUpFromBag(ItemTask task, TeamData data, ServerPlayer player,
                                    ItemStack craftedItem) {
        if (task == null || data == null || player == null) return;
        // 合成产出走的是另一条分支（craftedItem 非空），材料来源不该是背包
        if (craftedItem == null || !craftedItem.isEmpty()) return;
        // 只有「提交即消耗」的任务、且不是任务屏幕专用 / 只能合成获得时，才允许用背包
        if (!task.consumesResources() || task.isTaskScreenOnly() || task.isOnlyFromCrafting()) return;
        if (data.isLocked() || data.isCompleted(task)) return;
        // 任务链要求按顺序完成时，前面没做完就不该扣材料（口径交给 FTB 自己判）
        if (!(task instanceof FtbTaskSequenceAccessor seq) || !seq.infinitestats$checkTaskSequence(data)) {
            return;
        }

        long need = task.getMaxProgress() - data.getProgress(task);
        if (need <= 0L || need > Integer.MAX_VALUE) return;

        ItemBag bag = player.getCapability(ItemBagProvider.ITEM_BAG).orElse(null);
        if (bag == null || bag.isEmpty()) return;

        long got = 0L;
        List<ItemStack> taken = new ArrayList<>(4);
        for (ItemStack proto : bag.snapshot()) {
            long left = need - got;
            if (left <= 0L) break;
            if (proto.isEmpty() || !task.test(proto)) continue;
            // 背包按「物品 + NBT」合并，取出模板就是刚刚匹配上的这一条，不会牵到别的变种
            ItemStack part = bag.extract(proto, left);
            if (part.isEmpty()) continue;
            got += part.getCount();
            taken.add(part);
        }
        if (got <= 0L) return;

        long before = data.getProgress(task);
        data.addProgress(task, got);
        long accepted = Math.max(0L, data.getProgress(task) - before);

        if (accepted < got) {
            // 进度被钳住（并发提交 / 上限被改 / 团队数据在途中被锁）：
            // 多扣的那部分原路退回，宁可少交也不能吞物品
            long back = got - accepted;
            for (ItemStack part : taken) {
                int give = (int) Math.min(back, part.getCount());
                if (give <= 0) break;
                bag.insert(part.copyWithCount(give));
                back -= give;
                if (back <= 0L) break;
            }
        }

        FtbQuestsCompat.afterBagConsumed(player);
    }
}
