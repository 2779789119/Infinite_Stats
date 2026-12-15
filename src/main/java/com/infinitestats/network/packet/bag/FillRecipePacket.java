package com.infinitestats.network.packet.bag;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;

/**
 * 客户端 → 服务器：EMI「+ 一键摆料」。
 * <p>
 * 只发<b>配方 id</b>：材料清单由服务端用原版配方表还原，客户端伪造不了「要扣什么」——
 * 顶多是让服务端去摆一个自己本来就有的配方。工作台没开、材料不够时服务端会直接不动。
 */
public final class FillRecipePacket {

    private final ResourceLocation recipeId;

    public FillRecipePacket(ResourceLocation recipeId) {
        this.recipeId = recipeId;
    }

    public static void encode(FillRecipePacket msg, FriendlyByteBuf buf) {
        buf.writeResourceLocation(msg.recipeId == null ? new ResourceLocation("", "") : msg.recipeId);
    }

    public static FillRecipePacket decode(FriendlyByteBuf buf) {
        return new FillRecipePacket(buf.readResourceLocation());
    }

    public static void handle(FillRecipePacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            com.infinitestats.crafting.BagRecipeFiller.fill(player, msg.recipeId);
        });
        ctx.get().setPacketHandled(true);
    }
}
