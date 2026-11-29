package dev.ftb.mods.ftbquests.quest.task;

import dev.ftb.mods.ftbquests.quest.QuestObject;
import dev.ftb.mods.ftbquests.quest.TeamData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/**
 * FTB Quests 的编译期存根，<b>不进 jar</b>（理由见 {@code FTBQuestsInventoryListener}）。
 * <p>
 * 真实实现里 {@code checkTaskSequence} 是 {@code protected final}，
 * 所以那边用 {@code FtbTaskSequenceAccessor} 走 {@code @Invoker} 调用。
 */
public abstract class Task extends QuestObject {

    public long getMaxProgress() {
        return 1L;
    }

    public boolean consumesResources() {
        return false;
    }

    public void submitTask(TeamData teamData, ServerPlayer player, ItemStack craftedItem) {
    }

    /** 真实实现是 {@code protected final}：任务链「必须按顺序完成」时挡掉乱序提交。 */
    protected final boolean checkTaskSequence(TeamData teamData) {
        return true;
    }
}
