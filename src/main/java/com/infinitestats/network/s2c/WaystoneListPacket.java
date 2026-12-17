package com.infinitestats.network.s2c;

import com.infinitestats.network.NetworkHandler;
import com.infinitestats.network.WaystoneEntry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** 传送石碑列表同步（服务端 → 客户端）：写进静态字段供面板读取。 */
@SuppressWarnings("null")
public final class WaystoneListPacket {

    private final List<WaystoneEntry> waystones;

    public WaystoneListPacket(List<WaystoneEntry> waystones) {
        this.waystones = waystones == null ? List.of() : waystones;
    }

    public static void encode(WaystoneListPacket msg, FriendlyByteBuf buf) {
        buf.writeVarInt(msg.waystones.size());
        for (WaystoneEntry entry : msg.waystones) {
            buf.writeUUID(entry.uid);
            buf.writeUtf(entry.name, 64);
            buf.writeUtf(entry.dimension, 128);
            buf.writeDouble(entry.x);
            buf.writeDouble(entry.y);
            buf.writeDouble(entry.z);
        }
    }

    public static WaystoneListPacket decode(FriendlyByteBuf buf) {
        int size = buf.readVarInt();
        List<WaystoneEntry> list = new ArrayList<>(Math.max(0, size));
        for (int i = 0; i < size; i++) {
            UUID uid = buf.readUUID();
            String name = buf.readUtf(64);
            String dimension = buf.readUtf(128);
            list.add(new WaystoneEntry(uid, name, dimension,
                    buf.readDouble(), buf.readDouble(), buf.readDouble()));
        }
        return new WaystoneListPacket(list);
    }

    public static void handle(WaystoneListPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            NetworkHandler.pendingWaystones = new ArrayList<>(msg.waystones);
            NetworkHandler.waystoneListVersion++;
        });
        ctx.get().setPacketHandled(true);
    }
}
