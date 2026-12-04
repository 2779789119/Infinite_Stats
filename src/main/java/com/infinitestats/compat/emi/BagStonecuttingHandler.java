package com.infinitestats.compat.emi;

import dev.emi.emi.api.recipe.EmiRecipe;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.StonecutterMenu;

import java.util.ArrayList;
import java.util.List;

/**
 * 切石机的 EMI 转移处理器：材料不够时从无尽背包补。
 *
 * <p>槽位布局：0 = 输入，1 = 产出，2.. = 玩家背包。只碰输入槽，产出槽不动。
 */
public class BagStonecuttingHandler extends AbstractBagHandler<StonecutterMenu> {

    @Override
    public List<Slot> getInputSources(StonecutterMenu menu) {
        List<Slot> out = new ArrayList<>(menu.slots.size());
        for (Slot slot : menu.slots) {
            // 产出槽不是材料来源
            if (slot.index == 1) continue;
            out.add(slot);
        }
        return out;
    }

    @Override
    public List<Slot> getCraftingSlots(StonecutterMenu menu) {
        return List.of(menu.getSlot(0));
    }

    @Override
    public boolean supportsRecipe(EmiRecipe recipe) {
        return categoryPathContains(recipe, "stonecutting", "stonecutter");
    }
}
