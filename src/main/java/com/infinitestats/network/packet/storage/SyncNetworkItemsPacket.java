package com.infinitestats.network.packet.storage;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import java.util.*;

/**
 * 服务端 → 客户端：同步当前存储网络的物品 ID 列表。
 */
public final class SyncNetworkItemsPacket {
    private final java.util.List<String> itemIds;

    public SyncNetworkItemsPacket(java.util.List<String> itemIds) { this.itemIds = itemIds; }

    public static void encode(SyncNetworkItemsPacket msg, FriendlyByteBuf buf) {
        buf.writeVarInt(msg.itemIds.size());
        for (String id : msg.itemIds) buf.writeUtf(id);
    }

    public static SyncNetworkItemsPacket decode(FriendlyByteBuf buf) {
        int count = buf.readVarInt();
        java.util.List<String> ids = new java.util.ArrayList<>(count);
        for (int i = 0; i < count; i++) ids.add(buf.readUtf());
        return new SyncNetworkItemsPacket(ids);
    }

    public static void handle(SyncNetworkItemsPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            com.infinitestats.compat.jei.PortableCraftingRecipeTransferHandler
                    .cacheNetworkItems(msg.itemIds);
        });
        ctx.get().setPacketHandled(true);
    }

    public java.util.List<String> getItemIds() { return itemIds; }
}
