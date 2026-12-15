package com.infinitestats.bag;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

/**
 * 无尽背包网络同步用的完整数据编解码。
 * <p>
 * 不直接用 {@code FriendlyByteBuf#writeItem}：它走 Forge 的 {@code getShareTag()}，
 * 模组物品（拔刀剑 / 饰品 / 带 Capability 的容器等）的 share tag 可能只是给客户端的精简数据，
 * 甚至不包含 {@code ForgeCaps} —— 客户端拿到的模板回传后与服务端账本里的原型对不上，
 * 表现就是「点了取不出来」或提示框缺数据。这里统一用 {@link ItemStack#save(CompoundTag)}
 * 写完整 NBT + ForgeCaps，读回来用 {@link ItemStack#of(CompoundTag)} 还原。
 */
public final class BagCodec {

    private BagCodec() {
    }

    public static void writeStack(FriendlyByteBuf buf, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            buf.writeBoolean(false);
            return;
        }
        buf.writeBoolean(true);
        buf.writeNbt(stack.save(new CompoundTag()));
    }

    public static ItemStack readStack(FriendlyByteBuf buf) {
        if (!buf.readBoolean()) return ItemStack.EMPTY;
        CompoundTag tag = buf.readNbt();
        if (tag == null) return ItemStack.EMPTY;
        ItemStack stack = ItemStack.of(tag);
        return stack == null ? ItemStack.EMPTY : stack;
    }

    public static void writeFluid(FriendlyByteBuf buf, FluidStack stack) {
        if (stack == null || stack.isEmpty()) {
            buf.writeBoolean(false);
            return;
        }
        buf.writeBoolean(true);
        CompoundTag tag = new CompoundTag();
        stack.writeToNBT(tag);
        buf.writeNbt(tag);
    }

    public static FluidStack readFluid(FriendlyByteBuf buf) {
        if (!buf.readBoolean()) return FluidStack.EMPTY;
        CompoundTag tag = buf.readNbt();
        if (tag == null) return FluidStack.EMPTY;
        return FluidStack.loadFluidStackFromNBT(tag);
    }
}
