package com.infinitestats.network;

import com.infinitestats.world.PrivateDimensionManager;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * 私人维度传送请求（客户端 → 服务器）。
 * <p>
 * 传送点面板右上角那个按钮发出来：在私人维度外面就是「进去」，已经在里面就是「回主世界」。
 * 判定放在服务端做 —— 客户端只负责画按钮，避免两边状态不一致。
 */
public final class PrivateDimensionPacket {

    public PrivateDimensionPacket() {
    }

    public static void encode(PrivateDimensionPacket msg, FriendlyByteBuf buf) {
        // 无字段
    }

    public static PrivateDimensionPacket decode(FriendlyByteBuf buf) {
        return new PrivateDimensionPacket();
    }

    public static void handle(PrivateDimensionPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            if (PrivateDimensionManager.isPrivate(player.level())) {
                PrivateDimensionManager.leave(player);
            } else {
                PrivateDimensionManager.enter(player);
            }
        });
        ctx.get().setPacketHandled(true);
    }
}
