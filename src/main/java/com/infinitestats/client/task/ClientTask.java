package com.infinitestats.client.task;

import net.minecraft.world.level.Level;

/**
 * 一个跑在客户端 tick 上的任务。
 * <p>
 * 存在的理由：界面与网络回调里到处是「等 N tick 再做某事」——手写一个
 * {@code int countdown} 字段，在 {@code containerTick} 里减一，减到 0 再执行。
 * 字段散落在各个 Screen 上，谁忘了减就一直挂着；Screen 关掉后字段还在。
 * 交给 {@link ClientTaskManager} 统一驱动之后，任务是一个对象，结束即回收。
 */
public interface ClientTask {

    /**
     * 每个客户端 tick 调用一次。
     *
     * @return {@code false} 表示任务结束，管理器会立刻把它移除
     */
    boolean tick(Level level);

    /** 任务结束时调用一次（可用于还原光标、清提示等）。 */
    default void onFinish() {
    }
}
