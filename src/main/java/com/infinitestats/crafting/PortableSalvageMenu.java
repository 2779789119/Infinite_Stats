package com.infinitestats.crafting;

import com.infinitestats.menu.ModMenuTypes;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/**
 * 随身「装备回收台」菜单：<b>一个物品槽 + 玩家背包</b>。
 * <p>
 * 与 {@link PortableInfuserMenu} 同一个套路：双端同一个类，没有世界侧依赖，
 * 客户端直接注册菜单类型即可；界面里的产出预览由客户端按 {@link PortableSalvage}
 * 从合成配方现算（与服务端同源），只有点「回收」才发包，服务端再校验一遍。
 */
public class PortableSalvageMenu extends AbstractContainerMenu {

    /** 回收台上的物品槽（唯一的功能槽）。 */
    public static final int SLOT_ITEM = 0;

    /** 玩家背包区间（含快捷栏）：[INV_START, INV_END)。 */
    private static final int INV_START = 1;
    private static final int INV_END = 37;

    // ===== 槽位坐标：与 PortableSalvageScreen 的布局共用（界面直接引用这些常量） =====

    /** 装备槽（16×16 物品区左上角）。 */
    public static final int ITEM_SLOT_X = 24;
    public static final int ITEM_SLOT_Y = 30;

    /** 玩家背包首行 / 快捷栏（9 列，列距 18，整体在面板里居中）。 */
    public static final int INV_X = 77;
    public static final int INV_Y = 186;
    public static final int HOTBAR_Y = 244;

    private final Container input = new SimpleContainer(1);

    /** 菜单持有者：{@code mayPlace} 要借它的世界查合成配方（双端都走同一条规则）。 */
    private final Player owner;

    public PortableSalvageMenu(int windowId, Inventory inventory) {
        super(ModMenuTypes.PORTABLE_SALVAGE_MENU.get(), windowId);
        this.owner = inventory.player;

        this.addSlot(new Slot(this.input, 0, ITEM_SLOT_X, ITEM_SLOT_Y) {
            /** 只收能查到合成配方的物品（与服务端同一套反推规则）。 */
            @Override
            public boolean mayPlace(ItemStack stack) {
                return PortableSalvage.isSupported(stack, owner.level());
            }
        });

        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                this.addSlot(new Slot(inventory, col + row * 9 + 9, INV_X + col * 18, INV_Y + row * 18));
            }
        }
        for (int col = 0; col < 9; col++) {
            this.addSlot(new Slot(inventory, col, INV_X + col * 18, HOTBAR_Y));
        }
    }

    /** 回收台上的物品（界面与服务端的操作对象）。 */
    public Container getInput() {
        return this.input;
    }

    @Override
    public boolean stillValid(Player player) {
        return true;
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        Slot slot = this.slots.get(index);
        if (slot == null || !slot.hasItem()) return ItemStack.EMPTY;

        ItemStack stack = slot.getItem();
        ItemStack copy = stack.copy();
        if (index == SLOT_ITEM) {
            if (!this.moveItemStackTo(stack, INV_START, INV_END, true)) return ItemStack.EMPTY;
        } else {
            if (!this.moveItemStackTo(stack, SLOT_ITEM, SLOT_ITEM + 1, false)) return ItemStack.EMPTY;
        }
        if (stack.isEmpty()) slot.setByPlayer(ItemStack.EMPTY);
        else slot.setChanged();
        return copy;
    }

    /** 关界面时把台上的装备还给玩家，避免东西随界面一起消失。 */
    @Override
    public void removed(Player player) {
        super.removed(player);
        this.clearContainer(player, this.input);
    }
}
