package dev.ftb.mods.ftbquests.quest;

import dev.ftb.mods.ftbquests.quest.task.Task;

/**
 * FTB Quests 的编译期存根，<b>不进 jar</b>（理由见 {@code FTBQuestsInventoryListener}）。
 * <p>
 * 只抄了「提交任务」这条路径要用的方法：
 * 读进度、加进度、<b>设置进度</b>（旧版物品检测补算用）、是否已完成、团队数据是否被锁。
 */
public abstract class TeamData {

    public long getProgress(Task task) {
        return 0L;
    }

    public void addProgress(Task task, long progress) {
    }

    public void setProgress(Task task, long progress) {
    }

    public boolean isCompleted(QuestObject object) {
        return false;
    }

    public boolean isLocked() {
        return false;
    }
}
