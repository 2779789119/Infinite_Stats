package com.infinitestats.mixin;

import com.infinitestats.compat.FtbTaskCompat;
import dev.ftb.mods.ftbquests.quest.TeamData;
import dev.ftb.mods.ftbquests.quest.task.ItemTask;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 让 FTB Quests 的「提交即消耗」物品任务能把<b>无尽背包</b>里的存货当作提交材料。
 * <p>
 * 注入点在 {@code ItemTask#submitTask} 的<b>所有 return 之后</b>（{@code @At("RETURN")}）：
 * 原版逻辑已经先把玩家物品栏里能交的都交掉了，这里只负责把还差的那部分从背包补上，
 * 因此「物品栏优先、背包兜底」的顺序和玩家预期一致。
 * <p>
 * 只在<b>点击提交</b>时才真的会扣东西：FTB 的自动检测（{@code detect}）只遍历
 * {@code getSubmitTasks()}，也就是不消耗资源的那批任务；消耗型任务不在其中，
 * 所以不会出现「捡个东西背包里的材料被悄悄收走」。
 * <p>
 * 目标类在 FTB Quests 里，模组没装时由 {@code InfiniteStatsMixinPlugin} 直接跳过；
 * 方法名对不上时注入失败也不会崩（{@code defaultRequire: 0}）。
 * <p>
 * 这里同时兜住<b>旧版本</b>的物品检测任务：2001.4.13 及更早没有「物品清单出口」，
 * {@code FtbQuestsInventoryMixin} 注入不进去，改由 {@code FtbTaskCompat} 在本注入点补算进度。
 */
@Mixin(value = ItemTask.class, remap = false)
public class FtbQuestsItemTaskMixin {

    @Inject(method = "submitTask", at = @At("RETURN"))
    private void infinitestats$topUpFromBag(TeamData teamData, ServerPlayer player,
                                            ItemStack craftedItem, CallbackInfo ci) {
        FtbTaskCompat.topUpFromBag((ItemTask) (Object) this, teamData, player, craftedItem);
    }
}
