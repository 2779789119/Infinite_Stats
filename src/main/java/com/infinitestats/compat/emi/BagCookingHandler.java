package com.infinitestats.compat.emi;

import dev.emi.emi.api.recipe.EmiRecipe;
import net.minecraft.world.inventory.AbstractFurnaceMenu;
import net.minecraft.world.inventory.Slot;

import java.util.ArrayList;
import java.util.List;

/**
 * 熔炉 / 高炉 / 烟熏炉的 EMI 转移处理器：材料不够时从无尽背包补。
 *
 * <p>三个面板共用这一个类（都继承 {@link AbstractFurnaceMenu}），插件里分别挂到
 * {@code MenuType.FURNACE} / {@code BLAST_FURNACE} / {@code SMOKER} 上。
 * <p>槽位布局：0 = 输入，1 = 燃料，2 = 产出，3.. = 玩家背包。只碰输入槽：
 * 燃料不是配方材料，产出槽更不能动。
 */
public class BagCookingHandler extends AbstractBagHandler<AbstractFurnaceMenu> {

    @Override
    public List<Slot> getInputSources(AbstractFurnaceMenu menu) {
        List<Slot> out = new ArrayList<>(menu.slots.size());
        for (Slot slot : menu.slots) {
            // 燃料与产出都不是「能拿来当材料」的来源
            if (slot.index == 1 || slot.index == 2) continue;
            out.add(slot);
        }
        return out;
    }

    @Override
    public List<Slot> getCraftingSlots(AbstractFurnaceMenu menu) {
        return List.of(menu.getSlot(0));
    }

    @Override
    public boolean supportsRecipe(EmiRecipe recipe) {
        // 熔炼 / 高炉 / 烟熏 三个分类（各版本拼法略有差异，按包含判断）
        return categoryPathContains(recipe, "smelting", "blasting", "smoking", "cooking");
    }
}
