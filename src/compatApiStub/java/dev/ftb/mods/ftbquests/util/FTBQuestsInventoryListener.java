package dev.ftb.mods.ftbquests.util;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.Collection;

/**
 * FTB Quests 的编译期存根，<b>不进 jar、运行时也不会被加载</b>。
 * <p>
 * 只为了两件事：让 Mixin 注解处理器在编译期找得到 {@code @Mixin} 的目标类
 * （否则直接报 "Mixin target ... could not be found"），以及让
 * {@code FtbQuestsInventoryMixin} 的注入方法签名能对上。
 * <p>
 * 成员只抄了本模组用到的三个，方法体一律空实现 —— 运行时真正执行的是 FTB 自己的 class，
 * 这里写成什么样都不影响游戏。真实签名见 FTB Quests 1.20.1 的
 * {@code common/src/main/java/dev/ftb/mods/ftbquests/util/FTBQuestsInventoryListener.java}。
 */
public class FTBQuestsInventoryListener {

    public static void detect(ServerPlayer player, ItemStack craftedItem, long sourceTask) {
    }

    public static Collection<ItemStack> getStacksForPlayerOfType(Item item) {
        return null;
    }

    public static Collection<ItemStack> getAllNonEmptyStacksForPlayer() {
        return null;
    }
}
