package com.infinitestats.network.packet.world;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.resources.ResourceKey;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.CHANNEL;
import java.util.*;

/** 客户端向服务器请求当前世界已加载的维度列表。 */
public final class CrossDimListRequestPacket {
    public CrossDimListRequestPacket() {}

    public static void encode(CrossDimListRequestPacket msg, FriendlyByteBuf buf) {}

    public static CrossDimListRequestPacket decode(FriendlyByteBuf buf) {
        return new CrossDimListRequestPacket();
    }

    public static void handle(CrossDimListRequestPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            MinecraftServer server = player.getServer();
            if (server == null) return;
            List<String> dims = new ArrayList<>();
            // 枚举所有已知维度（levelKeys 包含已注册但当前未加载的维度，比 getAllLevels 更全）
            for (ResourceKey<Level> key : server.levelKeys()) {
                dims.add(key.location().toString());
            }
            // 主世界/下界/末地排前面，其余按字典序，方便查找
            dims.sort((a, b) -> {
                boolean am = a.startsWith("minecraft:");
                boolean bm = b.startsWith("minecraft:");
                if (am != bm) return am ? -1 : 1;
                return a.compareTo(b);
            });
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new CrossDimListPacket(dims));
        });
        ctx.get().setPacketHandled(true);
    }
}
