package com.infinitestats.compat.emi;

import dev.emi.emi.api.recipe.EmiRecipe;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.Slot;

import java.util.ArrayList;
import java.util.List;

/**
 * 原版工作台（3×3）的 EMI 转移处理器：材料不够时从无尽背包补。
 *
 * <p>这个 handler 只在装了 EMI 的客户端被加载（由 {@code InfiniteStatsEmiPlugin} 注册）。
 */
public class BagCraftingHandler extends AbstractBagHandler<CraftingMenu> {

    @Override
    public List<Slot> getInputSources(CraftingMenu menu) {
        List<Slot> out = new ArrayList<>(menu.slots.size());
        for (Slot slot : menu.slots) {
            // 0 是成品槽：它不是材料来源，摆料时也不该被清掉
            if (slot.index != 0) out.add(slot);
        }
        return out;
    }

    @Override
    public List<Slot> getCraftingSlots(CraftingMenu menu) {
        List<Slot> out = new ArrayList<>(9);
        for (int i = 1; i <= 9; i++) out.add(menu.getSlot(i));
        return out;
    }

    @Override
    public boolean supportsRecipe(EmiRecipe recipe) {
        return categoryPathContains(recipe, "crafting");
    }
}
