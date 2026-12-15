package com.infinitestats.network.packet.world;

import com.infinitestats.Config;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.syncForcedChunks;

/**
 * 区块强加载动作（客户端 → 服务器）：加载 / 卸载 / 请求列表。
 * <p>
 * 坐标一律以**区块坐标**（chunkX / chunkZ）传递，客户端界面负责把方块坐标换算过来。
 * 每次处理完都会把该维度的最新列表回推给玩家，因此界面无需自己猜测结果。
 */
public final class ChunkLoaderActionPacket {
    public static final int ACTION_ADD = 0;
    public static final int ACTION_REMOVE = 1;
    public static final int ACTION_REQUEST = 2;

    private final int action;
    private final int chunkX;
    private final int chunkZ;

    public ChunkLoaderActionPacket(int action, int chunkX, int chunkZ) {
        this.action = action;
        this.chunkX = chunkX;
        this.chunkZ = chunkZ;
    }

    public static void encode(ChunkLoaderActionPacket msg, FriendlyByteBuf buf) {
        buf.writeVarInt(msg.action);
        buf.writeVarInt(msg.chunkX);
        buf.writeVarInt(msg.chunkZ);
    }

    public static ChunkLoaderActionPacket decode(FriendlyByteBuf buf) {
        return new ChunkLoaderActionPacket(buf.readVarInt(), buf.readVarInt(), buf.readVarInt());
    }

    public static void handle(ChunkLoaderActionPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                if (!stats.isToggleActive("chunk_loader")) {
                    player.sendSystemMessage(
                            Component.translatable("message.infinitestats.chunk_loader_locked"));
                    return;
                }
                ServerLevel level = player.serverLevel();
                int cx = msg.chunkX;
                int cz = msg.chunkZ;

                if (msg.action == ChunkLoaderActionPacket.ACTION_ADD
                        || msg.action == ChunkLoaderActionPacket.ACTION_REMOVE) {
                    ChunkPos pos = new ChunkPos(cx, cz);
                    if (!level.getWorldBorder().isWithinBounds(pos)) {
                        player.sendSystemMessage(
                                Component.translatable("message.infinitestats.chunk_loader.out_of_bounds"));
                    } else if (msg.action == ChunkLoaderActionPacket.ACTION_ADD) {
                        int max = Config.CHUNK_LOADER_MAX_FORCED_CHUNKS.get();
                        var forced = level.getForcedChunks();
                        if (!forced.contains(pos.toLong()) && forced.size() >= max) {
                            player.sendSystemMessage(Component.translatable(
                                    "message.infinitestats.chunk_loader.limit", max));
                        } else {
                            level.setChunkForced(cx, cz, true);
                            player.sendSystemMessage(Component.translatable(
                                    "message.infinitestats.chunk_loader.loaded", cx, cz));
                        }
                    } else {
                        level.setChunkForced(cx, cz, false);
                        player.sendSystemMessage(Component.translatable(
                                "message.infinitestats.chunk_loader.unloaded", cx, cz));
                    }
                }

                syncForcedChunks(player, level);
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
