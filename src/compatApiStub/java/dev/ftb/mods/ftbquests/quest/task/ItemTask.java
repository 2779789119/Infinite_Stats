package dev.ftb.mods.ftbquests.quest.task;

import dev.ftb.mods.ftbquests.quest.TeamData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/**
 * FTB Quests 的编译期存根，<b>不进 jar</b>（理由见 {@code FTBQuestsInventoryListener}）。
 * <p>
 * 真实类里这几个方法都是 public，签名照抄；{@code submitTask} 的注入点就打在它身上。
 */
public class ItemTask extends Task {

    public boolean test(ItemStack stack) {
        return false;
    }

    @Override
    public boolean consumesResources() {
        return false;
    }

    public boolean isTaskScreenOnly() {
        return false;
    }

    public boolean isOnlyFromCrafting() {
        return false;
    }

    @Override
    public long getMaxProgress() {
        return 1L;
    }

    @Override
    public void submitTask(TeamData teamData, ServerPlayer player, ItemStack craftedItem) {
    }
}
