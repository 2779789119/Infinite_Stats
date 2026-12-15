package com.infinitestats.network.packet.world;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.forcedChunksVersion;
import static com.infinitestats.network.NetworkHandler.pendingForcedChunkDimension;
import static com.infinitestats.network.NetworkHandler.pendingForcedChunks;
import java.util.*;

/** 区块强加载列表同步（服务器 → 客户端）。 */
public final class ChunkLoaderSyncPacket {
    private final List<Long> chunks;
    private final String dimension;

    public ChunkLoaderSyncPacket(List<Long> chunks, String dimension) {
        this.chunks = chunks == null ? List.of() : chunks;
        this.dimension = dimension == null ? "" : dimension;
    }

    public static void encode(ChunkLoaderSyncPacket msg, FriendlyByteBuf buf) {
        buf.writeUtf(msg.dimension);
        buf.writeVarInt(msg.chunks.size());
        for (long packed : msg.chunks) {
            buf.writeLong(packed);
        }
    }

    public static ChunkLoaderSyncPacket decode(FriendlyByteBuf buf) {
        String dimension = buf.readUtf();
        int size = buf.readVarInt();
        List<Long> chunks = new ArrayList<>(Math.max(0, size));
        for (int i = 0; i < size; i++) {
            chunks.add(buf.readLong());
        }
        return new ChunkLoaderSyncPacket(chunks, dimension);
    }

    public static void handle(ChunkLoaderSyncPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            pendingForcedChunks = new ArrayList<>(msg.chunks);
            pendingForcedChunkDimension = msg.dimension;
            forcedChunksVersion++;
        });
        ctx.get().setPacketHandled(true);
    }
}
