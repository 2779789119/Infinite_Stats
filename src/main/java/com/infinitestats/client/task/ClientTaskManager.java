package com.infinitestats.client.task;

import com.infinitestats.InfiniteStats;
import com.google.common.collect.EvictingQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.Level;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Queue;

/**
 * 客户端延迟任务队列：替代散落在各个界面里的「倒计时字段 + 每 tick 减一」。
 * <p>
 * 三点约定：
 * <ul>
 *   <li>只在客户端 tick 且游戏未暂停时推进（按 Esc / 打开背包暂停时不走，符合直觉）；</li>
 *   <li>新任务先进入 {@link #PENDING}，在同一个 tick 的下一刻才并入主队列，
 *       避免「遍历中新增」导致的 {@link java.util.ConcurrentModificationException}；</li>
 *   <li>队列有上限（{@value #MAX_TASKS}），异常情况下无限投递只会被丢弃，不会拖垮客户端。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = InfiniteStats.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class ClientTaskManager {

    private static final int MAX_TASKS = 512;

    private static final Queue<ClientTask> PENDING = new ArrayDeque<>();
    private static final Queue<ClientTask> ACTIVE = EvictingQueue.create(MAX_TASKS);

    private ClientTaskManager() {}

    /** 投递一个任务。 */
    public static void add(ClientTask task) {
        if (task != null) PENDING.add(task);
    }

    /** 延迟 {@code ticks} 个客户端 tick 后执行一次。 */
    public static void delay(int ticks, Runnable action) {
        if (action == null) return;
        int total = Math.max(1, ticks);
        add(new ClientTask() {
            private int elapsed;

            @Override
            public boolean tick(Level level) {
                return ++elapsed < total;
            }

            @Override
            public void onFinish() {
                action.run();
            }
        });
    }

    /** 只在下个客户端 tick 执行一次。 */
    public static void nextTick(Runnable action) {
        delay(1, action);
    }

    public static int size() {
        return ACTIVE.size() + PENDING.size();
    }

    public static void clear() {
        PENDING.clear();
        ACTIVE.clear();
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.isPaused()) return;

        Level level = mc.level;
        if (!ACTIVE.isEmpty()) {
            Iterator<ClientTask> iterator = ACTIVE.iterator();
            while (iterator.hasNext()) {
                ClientTask task = iterator.next();
                boolean keep;
                try {
                    keep = task.tick(level);
                } catch (Throwable t) {
                    // 一个任务出错不能连累整队；出错即结束
                    keep = false;
                }
                if (!keep) {
                    iterator.remove();
                    try {
                        task.onFinish();
                    } catch (Throwable ignored) {
                        // onFinish 的异常同样隔离
                    }
                }
            }
        }

        ClientTask task;
        while ((task = PENDING.poll()) != null) {
            ACTIVE.add(task);
        }
    }
}
