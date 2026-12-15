package com.infinitestats.compat;

import com.infinitestats.bag.ItemBag;
import com.infinitestats.bag.ItemBagProvider;
import com.infinitestats.mixin.FtbTaskSequenceAccessor;
import dev.ftb.mods.ftbquests.quest.TeamData;
import dev.ftb.mods.ftbquests.quest.task.ItemTask;
import dev.ftb.mods.ftbquests.quest.task.Task;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * 无尽背包 → FTB Quests 物品任务的补料逻辑，统一在 {@code ItemTask#submitTask} 的末尾调用
 * （由 {@code FtbQuestsItemTaskMixin} 触发）。
 * <p>
 * 分两种任务：
 * <ul>
 *   <li><b>提交即消耗</b>：FTB 已经把玩家物品栏里能交的都交掉了，这里只补**剩余缺口** ——
 *       用 FTB 自己的 {@code test(ItemStack)} 从背包挑匹配条目，扣出来、推进度，
 *       进度没收下的部分原样退回。</li>
 *   <li><b>物品检测（不消耗）</b>：2001.4.14 起 FTB 会把物品清单收进两个静态方法，
 *       {@code FtbQuestsInventoryMixin} 在那里追加背包条目，进度已经算对，这里<b>不重复处理</b>；
 *       2001.4.13 及更早没有这两个出口（任务自己遍历物品栏），
 *       所以在这个注入点按「物品栏刚算出的进度 + 背包匹配数」补到 {@code setProgress}。</li>
 * </ul>
 * <p>
 * 兼容性：这条代码要能跑在 1.20.1 的整个 2001.x 上，所以
 * {@code isOnlyFromCrafting}（2001.3.1 起）、{@code checkTaskSequence}（2001.2.1 起）
 * 都用「先调方法、失败读字段 / 放行」的方式兼容，不能直接调用它们 ——
 * 老版本上是 {@link NoSuchMethodError}。
 * <p>
 * 这个类引用了 FTB 的类型，<b>只有真装了 FTB Quests 时才会被加载</b>（调用方是它自己的类）。
 */
public final class FtbTaskCompat {

    /** 两个「是否」标记的解析结果；只解析一次，之后每次提交直接复用。 */
    private static boolean flagsResolved;
    private static Method screenOnlyGetter;
    private static Method craftingOnlyGetter;
    private static Field screenOnlyField;
    private static Field craftingOnlyField;

    /** {@code Task#checkTaskSequence(TeamData)}；早期版本没有，找不到就当作放行。 */
    private static Method sequenceMethod;
    private static boolean sequenceResolved;

    private FtbTaskCompat() {
    }

    public static void topUpFromBag(ItemTask task, TeamData data, ServerPlayer player,
                                    ItemStack craftedItem) {
        if (task == null || data == null || player == null) return;
        // 合成产出走的是另一条分支（craftedItem 非空），材料来源不该是背包
        if (craftedItem == null || !craftedItem.isEmpty()) return;
        // 任务屏幕专用 / 只能合成获得：两种都不该拿背包里的东西
        if (isScreenOnly(task) || isCraftingOnly(task)) return;
        if (data.isLocked() || data.isCompleted(task)) return;
        // 任务链要求按顺序完成时，前面没做完就不该算背包（口径交给 FTB 自己判）
        if (!passesSequence(task, data)) return;

        if (consumesResources(task)) {
            topUpSubmit(task, data, player);
        } else if (!FtbQuestsCompat.hasInventorySummaryApi()) {
            topUpDetect(task, data, player);
        }
    }

    // ---------------------------------------------------------------- 提交即消耗

    private static void topUpSubmit(ItemTask task, TeamData data, ServerPlayer player) {
        long need = task.getMaxProgress() - data.getProgress(task);
        if (need <= 0L || need > Integer.MAX_VALUE) return;

        ItemBag bag = bagOf(player);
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

    // ---------------------------------------------------------------- 旧版物品检测

    /**
     * 2001.4.13 及更早：FTB 在 {@code submitTask} 里只统计物品栏，进度刚被设为「物品栏匹配数」。
     * 这里在它的结果上把背包条目并进去，取 {@code max} 而不是覆盖 —— 不能把原有进度改小。
     */
    private static void topUpDetect(ItemTask task, TeamData data, ServerPlayer player) {
        long max = task.getMaxProgress();
        if (max <= 0L) return;

        long current = data.getProgress(task);
        if (current >= max) return;

        ItemBag bag = bagOf(player);
        if (bag == null || bag.isEmpty()) return;

        long total = current;
        for (ItemBag.Entry entry : bag.entries()) {
            if (total >= max) break;
            ItemStack proto = entry.prototype();
            if (proto.isEmpty() || !task.test(proto)) continue;
            total += Math.min(entry.count(), max - total);
        }
        if (total > current) data.setProgress(task, total);
    }

    // ---------------------------------------------------------------- 兼容性读取

    private static boolean isScreenOnly(ItemTask task) {
        return readFlag(task, true);
    }

    private static boolean isCraftingOnly(ItemTask task) {
        return readFlag(task, false);
    }

    private static boolean readFlag(ItemTask task, boolean screenOnly) {
        resolveFlags();
        Method getter = screenOnly ? screenOnlyGetter : craftingOnlyGetter;
        if (getter != null) {
            try {
                return (Boolean) getter.invoke(task);
            } catch (Throwable ignored) {
                // 落到读字段
            }
        }
        Field field = screenOnly ? screenOnlyField : craftingOnlyField;
        if (field != null) {
            try {
                Object value = field.get(task);
                if (value instanceof Boolean b) return b;
                if (value != null) {
                    // onlyFromCrafting 是 Tristate：get(默认值)，FTB 原版传的就是 false
                    return (Boolean) value.getClass().getMethod("get", boolean.class).invoke(value, false);
                }
            } catch (Throwable ignored) {
                // 读不到就当作没开
            }
        }
        return false;
    }

    private static void resolveFlags() {
        if (flagsResolved) return;
        flagsResolved = true;
        screenOnlyGetter = findMethod("isTaskScreenOnly");
        craftingOnlyGetter = findMethod("isOnlyFromCrafting");
        if (screenOnlyGetter == null) screenOnlyField = findField("taskScreenOnly");
        if (craftingOnlyGetter == null) craftingOnlyField = findField("onlyFromCrafting");
    }

    private static Method findMethod(String name) {
        try {
            return ItemTask.class.getMethod(name);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Field findField(String name) {
        try {
            Field field = ItemTask.class.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 任务链顺序守卫。mixin 接口在 2001.1.x 会因目标方法不存在而不生效，
     * 那会儿本来也没有「必须按顺序完成」这个设定，所以找不到守卫就放行。
     */
    private static boolean passesSequence(ItemTask task, TeamData data) {
        if (task instanceof FtbTaskSequenceAccessor guard) {
            try {
                return guard.infinitestats$checkTaskSequence(data);
            } catch (Throwable ignored) {
                // 落到反射
            }
        }
        Method method = sequenceMethod();
        if (method == null) return true;
        try {
            return (Boolean) method.invoke(task, data);
        } catch (Throwable t) {
            return true;
        }
    }

    private static Method sequenceMethod() {
        if (!sequenceResolved) {
            sequenceResolved = true;
            try {
                Method method = Task.class.getDeclaredMethod("checkTaskSequence", TeamData.class);
                method.setAccessible(true);
                sequenceMethod = method;
            } catch (Throwable t) {
                sequenceMethod = null;
            }
        }
        return sequenceMethod;
    }

    /** 判定不出来就按「消耗型」处理：宁可不补料，也不能把不消耗的任务进度改掉。 */
    private static boolean consumesResources(ItemTask task) {
        try {
            return task.consumesResources();
        } catch (Throwable t) {
            return true;
        }
    }

    private static ItemBag bagOf(ServerPlayer player) {
        if (player == null) return null;
        return player.getCapability(ItemBagProvider.ITEM_BAG).orElse(null);
    }
}
