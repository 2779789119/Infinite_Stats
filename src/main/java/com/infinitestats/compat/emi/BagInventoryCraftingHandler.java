package com.infinitestats.compat.emi;

import dev.emi.emi.api.recipe.EmiRecipe;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;

import java.util.ArrayList;
import java.util.List;

/**
 * 玩家物品栏里的 2×2 合成：材料不够时从无尽背包补。
 *
 * <p>EMI 把「玩家物品栏」注册在 {@code null} 菜单类型下（这个菜单本身没有 MenuType），
 * 所以插件里要按 null 键注册本处理器。
 * <p>槽位布局：0 = 成品，1..4 = 2×2 网格，5..8 = 盔甲，9..35 = 主背包，36..44 = 快捷栏，45 = 副手。
 */
public class BagInventoryCraftingHandler extends AbstractBagHandler<InventoryMenu> {

    @Override
    public List<Slot> getInputSources(InventoryMenu menu) {
        List<Slot> out = new ArrayList<>(menu.slots.size());
        for (Slot slot : menu.slots) {
            // 成品槽不是材料来源；盔甲槽里的东西不该被当成合成材料
            if (slot.index == 0 || (slot.index >= 5 && slot.index <= 8)) continue;
            out.add(slot);
        }
        return out;
    }

    @Override
    public List<Slot> getCraftingSlots(InventoryMenu menu) {
        List<Slot> out = new ArrayList<>(4);
        for (int i = 1; i <= 4; i++) out.add(menu.getSlot(i));
        return out;
    }

    @Override
    public boolean supportsRecipe(EmiRecipe recipe) {
        return categoryPathContains(recipe, "crafting");
    }
}
