package com.infinitestats.mixin;

import dev.ftb.mods.ftbquests.quest.TeamData;
import dev.ftb.mods.ftbquests.quest.task.Task;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * 暴露 FTB Quests 的「顺序任务」守卫。
 * <p>
 * {@code Task#checkTaskSequence(TeamData)} 是 {@code protected final}，同包的注入类调不到；
 * 用 {@code @Invoker} 起一个同名转发，判定口径仍然完全由 FTB 自己决定。
 * <p>
 * 为什么必须查：任务链开了「必须按顺序完成」时，FTB 原生的提交分支会先被这个守卫挡掉，
 * 我们如果绕过它去扣无尽背包，就会出现「前面的任务没做，后面的却已经收走材料」。
 */
@Mixin(value = Task.class, remap = false)
public interface FtbTaskSequenceAccessor {

    @Invoker("checkTaskSequence")
    boolean infinitestats$checkTaskSequence(TeamData teamData);
}
