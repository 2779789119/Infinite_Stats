package dev.ftb.mods.ftbquests.quest;

/**
 * FTB Quests 的编译期存根，<b>不进 jar</b>。
 * <p>
 * 只保留本模组联动代码用到的成员轮廓：Mixin 注解处理器要靠它在编译期解析目标类与方法描述符，
 * 运行时真正加载的是 FTB 自己的 class。
 */
public abstract class QuestObject {

    public long id;
}
