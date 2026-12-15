package com.infinitestats.bag;

import com.infinitestats.stats.PlayerStats;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.DispenserMenu;
import net.minecraft.world.inventory.HopperMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.ShulkerBoxMenu;

/**
 * 「自动存入」：开着箱子这类纯存储容器时，把容器里的物品持续收进无尽背包。
 * <p>
 * 与容器界面「存」按钮是同一件事，只是不用反复点：按钮在客户端一按一次
 * （{@code DepositContainerPacket}），这里由服务端每 0.5 秒跑一遍
 * {@link ItemBagActions#depositOpenContainer(ServerPlayer, boolean)}。
 * <p>
 * <b>只认纯存储容器</b>（箱子 / 木桶 / 大箱子 / 潜影盒 / 漏斗 / 发射器 / 投掷器）：
 * 工作台、熔炉、铁砧这些容器的槽位里放的是「还要用的材料 / 燃料」，自动清空会把玩家
 * 正在摆的配方一起收走，所以不参与自动存入 —— 想收就手动点一次「存」。
 * <p>
 * 自动存入不负责刷新界面：玩家此时看的是容器，不是背包；背包内容在下次打开背包
 * 界面时由 {@code ItemBagActionPacket.request()} 全量拉取。为了不让 RS / BD 的中转
 * 与 FTB 任务长时间拿旧数据，这里每秒（每两次扫描）同步一次客户端。
 */
public final class ContainerAutoDeposit {

    /** 扫描间隔（tick）：0.5 秒。容器里新放进来的东西最多等半秒被收走。 */
    private static final int INTERVAL = 10;
    /** 背包全量同步间隔（tick）：1 秒。漏斗持续供料时不至于每 0.5 秒推一次背包。 */
    private static final int SYNC_INTERVAL = 20;

    private ContainerAutoDeposit() {
    }

    /** 每 tick 调用一次（{@code UtilityHandler#onTick}）。 */
    public static void tick(ServerPlayer player, PlayerStats stats, long tickCount) {
        // 开关没开 / 无尽背包没解锁：什么都不做
        if (!stats.isContainerAutoDepositEnabled()) return;
        if (!stats.isToggleActive("item_bag")) return;
        if (tickCount % INTERVAL != 0) return;
        if (player.isDeadOrDying() || player.isSpectator()) return;

        AbstractContainerMenu menu = player.containerMenu;
        if (menu == null || menu == player.inventoryMenu) return;
        if (!isStorageContainer(menu)) return;

        ItemBagActions.depositOpenContainer(player, tickCount % SYNC_INTERVAL == 0);
    }

    /**
     * 是否是「自动存入」该管的纯存储容器。
     * <p>
     * 同时按类与菜单类型判断：原版箱子 / 木桶走 {@link ChestMenu}，潜影盒 / 漏斗 / 发射器
     * 各有自己的菜单类；部分模组箱子沿用原版菜单类型注册，所以再看一遍 {@link MenuType}。
     */
    public static boolean isStorageContainer(AbstractContainerMenu menu) {
        if (menu == null) return false;
        if (menu instanceof ChestMenu || menu instanceof ShulkerBoxMenu
                || menu instanceof HopperMenu || menu instanceof DispenserMenu) {
            return true;
        }
        MenuType<?> type = menu.getType();
        return type == MenuType.GENERIC_9x1 || type == MenuType.GENERIC_9x2
                || type == MenuType.GENERIC_9x3 || type == MenuType.GENERIC_9x4
                || type == MenuType.GENERIC_9x5 || type == MenuType.GENERIC_9x6
                || type == MenuType.GENERIC_3x3
                || type == MenuType.SHULKER_BOX
                || type == MenuType.HOPPER;
    }
}
