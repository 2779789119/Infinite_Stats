package com.infinitestats.mixin;

import com.infinitestats.compat.GridRefill;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.inventory.ResultSlot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 原版合成台的「成品取出后从存储网络补料」。
 * <p>
 * 覆盖范围：工作台 3×3（{@code CraftingMenu}）与玩家背包 2×2（{@code InventoryMenu}），
 * 两者都用原版 {@link ResultSlot}。取走成品时先记下网格快照，原版逻辑消耗完材料后
 * 再按差额从存储网络补回 —— 于是<b>不用打开任何存储终端</b>就能连做。
 * <p>
 * 子类（随身工作台的 {@code AutoRefillResultSlot}）自己有更完整的补料逻辑，这里跳过，
 * 否则会补两遍。
 */
@Mixin(ResultSlot.class)
public abstract class ResultSlotMixin {

    @Shadow
    @Final
    private CraftingContainer craftSlots;

    /** 本次取出的网格快照；只在 HEAD 与 RETURN 之间有效。 */
    @Unique
    private ItemStack[] infinitestats$gridBefore;

    @Inject(method = "onTake", at = @At("HEAD"))
    private void infinitestats$snapshotGrid(Player player, ItemStack stack, CallbackInfo ci) {
        this.infinitestats$gridBefore = null;
        // 只处理原版结果槽本身；子类（随身工作台的 AutoRefillResultSlot）有自己的补料逻辑
        if (!this.getClass().getName().equals("net.minecraft.world.inventory.ResultSlot")) return;
        if (player.level().isClientSide()) return;
        int size = craftSlots.getContainerSize();
        ItemStack[] before = new ItemStack[size];
        for (int i = 0; i < size; i++) {
            before[i] = craftSlots.getItem(i).copy();
        }
        this.infinitestats$gridBefore = before;
    }

    @Inject(method = "onTake", at = @At("RETURN"))
    private void infinitestats$refillGrid(Player player, ItemStack stack, CallbackInfo ci) {
        ItemStack[] before = this.infinitestats$gridBefore;
        this.infinitestats$gridBefore = null;
        if (before == null) return;
        GridRefill.refill(player, craftSlots, before);
    }
}
