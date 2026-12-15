package com.infinitestats.network.packet.storage;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.CHANNEL;
import java.util.*;

// 熔炉「存入产物」包已拆成独立文件：network/c2s/FurnaceRSDepositPacket.java

// ══════════ 网络库存查询 / 同步 ══════════

/**
 * 客户端 → 服务端：请求当前可用的存储网络物品列表。
 */
public final class RequestNetworkItemsPacket {
    public RequestNetworkItemsPacket() {}

    public static void encode(RequestNetworkItemsPacket msg, FriendlyByteBuf buf) {}
    public static RequestNetworkItemsPacket decode(FriendlyByteBuf buf) {
        return new RequestNetworkItemsPacket();
    }

    public static void handle(RequestNetworkItemsPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            java.util.List<com.infinitestats.compat.NetworkHandle> nets =
                    com.infinitestats.compat.NetworkIO.getNetworks(player);
            java.util.List<ItemStack> items = com.infinitestats.compat.NetworkIO.listItems(nets);
            java.util.List<String> ids = new java.util.ArrayList<>();
            for (ItemStack s : items) {
                if (!s.isEmpty()) ids.add(
                        net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(
                                s.getItem()).toString());
            }
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new SyncNetworkItemsPacket(ids));
        });
        ctx.get().setPacketHandled(true);
    }
}
