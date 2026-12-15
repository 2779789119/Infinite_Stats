package com.infinitestats.network.packet.world;

import com.infinitestats.client.screen.CrossDimScreen;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import java.util.*;

/** 服务器将维度列表回传给客户端用于构建 UI。 */
public final class CrossDimListPacket {
    private final List<String> dimensions;

    public CrossDimListPacket(List<String> dimensions) {
        this.dimensions = dimensions;
    }

    public static void encode(CrossDimListPacket msg, FriendlyByteBuf buf) {
        buf.writeCollection(msg.dimensions, FriendlyByteBuf::writeUtf);
    }

    public static CrossDimListPacket decode(FriendlyByteBuf buf) {
        return new CrossDimListPacket(buf.readList(FriendlyByteBuf::readUtf));
    }

    public static void handle(CrossDimListPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> CrossDimScreen.setServerDimensions(msg.dimensions));
        ctx.get().setPacketHandled(true);
    }
}
