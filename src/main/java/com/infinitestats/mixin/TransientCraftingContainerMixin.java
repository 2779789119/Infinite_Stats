package com.infinitestats.mixin;

import com.infinitestats.compat.GridRefill;
import net.minecraft.core.NonNullList;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 补料批处理期间跳过「网格变了 → 重算配方 + 同步客户端」。
 * <p>
 * 原版 {@code TransientCraftingContainer#setItem} 每改一格就回调一次
 * {@code AbstractContainerMenu#slotsChanged}。补 9 格就是 9 次重算 + 9 个整包，
 * Shift 连做几十次时非常卡。批处理期间直接写底层列表、跳过一次回调，
 * 整批结束后由 {@link com.infinitestats.compat.GridRefill} 统一触发一次。
 */
@Mixin(TransientCraftingContainer.class)
public abstract class TransientCraftingContainerMixin {

    @Shadow
    @Final
    private NonNullList<ItemStack> items;

    @Inject(method = "setItem", at = @At("HEAD"), cancellable = true)
    private void infinitestats$batchSet(int index, ItemStack stack, CallbackInfo ci) {
        if (!GridRefill.isBatching()) return;
        this.items.set(index, stack);
        ci.cancel();
    }
}
