package com.infinitestats.menu;

import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/**
 * 「无尽背包」界面的容器菜单 —— 只为了让下方那 36 格物品栏变成<b>真正的槽位</b>。
 * <p>
 * 界面本身仍然是自绘的（{@code ItemBagScreen}），这里不参与渲染，作用只有两个：
 * <ul>
 *   <li>让玩家背包的 36 格进入容器同步：客户端拿到权威副本，手持物品、拖拽中的临时状态
 *       都由原版 {@link AbstractContainerMenu} 维护；</li>
 *   <li>把点击交给原版 {@code AbstractContainerMenu#clicked}：拾取、放下、分堆、Shift 整组、
 *       数字键交换、Q 丢弃、双击收集、按住拖动分配，全部是原版行为，不用自己实现。</li>
 * </ul>
 * 主网格（背包 / 网络两页的虚拟图标）不是槽位，仍然走本模组自己的数据包。
 * <p>
 * 槽位顺序刻意排成「主背包 27 格 → 快捷栏 9 格」，和界面上 3×9 + 独立一行的排布一致；
 * 每格对应的 {@code Inventory} 下标由 {@link #inventoryIndexOf(int)} 换算。
 */
@SuppressWarnings("null")
public class ItemBagMenu extends AbstractContainerMenu {

    /** 界面下方物品栏一共 36 格。 */
    public static final int SLOT_COUNT = 36;

    /** 关闭后要回到哪个界面：0 = 不回（直接回游戏），1 = 背包界面，2 = 属性面板，3 = 随身工具面板。 */
    public static final byte PARENT_NONE = 0;
    public static final byte PARENT_INVENTORY = 1;
    public static final byte PARENT_STATS = 2;
    public static final byte PARENT_TOOLS = 3;

    private final byte parentKind;

    public ItemBagMenu(int windowId, Inventory inventory, byte parentKind) {
        super(ModMenuTypes.ITEM_BAG_MENU.get(), windowId);
        this.parentKind = parentKind;

        // 前三行：主背包（Inventory 9..35）
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                addSlot(new Slot(inventory, 9 + row * 9 + col, 0, 0));
            }
        }
        // 最后一行：快捷栏（Inventory 0..8）
        for (int col = 0; col < 9; col++) {
            addSlot(new Slot(inventory, col, 0, 0));
        }
    }

    /** 显示槽位（0..35）→ {@code Inventory} 下标。 */
    public static int inventoryIndexOf(int displaySlot) {
        return displaySlot < 27 ? displaySlot + 9 : displaySlot - 27;
    }

    public byte parentKind() {
        return parentKind;
    }

    @Override
    public boolean stillValid(Player player) {
        return true;
    }

    /**
     * Shift 点击的「快速移动」目标：把<b>这一格</b>整体搬进无尽背包（原版手势，方向相反）。
     * <p>
     * 界面里物品栏的普通点击是原版拾取/分堆；Shift+点击顺理成章就是「收进无尽背包」，
     * 不用再给一个专门的按钮。
     * <p>
     * 返回值必须是空的：原版 {@code AbstractContainerMenu#clicked} 拿到非空返回值后会用
     * {@code slot.setByPlayer(...)} 把它写回槽位 —— 而我们上面已经把物品清空并塞进背包了，
     * 返回非空就会变成凭空复制一份。
     */
    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        if (!(player instanceof net.minecraft.server.level.ServerPlayer server)) return ItemStack.EMPTY;
        if (index < 0 || index >= slots.size()) return ItemStack.EMPTY;
        Slot slot = slots.get(index);
        if (slot == null || !slot.hasItem()) return ItemStack.EMPTY;

        com.infinitestats.bag.ItemBag bag =
                com.infinitestats.bag.ItemBagActions.bagOf(server);
        if (bag == null) return ItemStack.EMPTY;

        ItemStack moved = slot.getItem().copy();
        slot.set(ItemStack.EMPTY);
        slot.setChanged();
        bag.insert(moved);
        com.infinitestats.bag.ItemBagActions.sync(server);
        return ItemStack.EMPTY;
    }
}
