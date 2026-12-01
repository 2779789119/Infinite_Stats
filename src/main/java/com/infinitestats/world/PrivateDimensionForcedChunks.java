package com.infinitestats.world;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 私人维度「强加载」的区块登记表。
 *
 * <h2>强加载哪些区块</h2>
 * 每位玩家在自己锚点周围固定 3×3 区块（48×48 格）。这样做的好处是<b>可预期</b>：
 * 区块集合不随玩家走动膨胀，关掉开关时能精确地把「我们加的那些」全部取消，
 * 不会误伤玩家在区块强加载界面里手动加的那些（那些区块不在这份登记表里）。
 *
 * <h2>为什么离线玩家也要管</h2>
 * 强加载的意义就是「人不在机器也跑」，所以这里记录的是<b>进过私人维度的玩家</b>
 * （{@code known}，带 flat / island 两个维度的标记），而不是「当前在线的玩家」。
 * 开关重新打开时，会把所有登记过的玩家在各自去过的维度上重新加强加载。
 */
public final class PrivateDimensionForcedChunks extends SavedData {

    private static final String DATA_NAME = "infinitestats_private_forced_chunks";

    private static PrivateDimensionForcedChunks instance;

    private MinecraftServer owner;

    /** 已加强加载的区块（ChunkPos.asLong）。flat / island 分开记，避免两个维度撞坐标。 */
    private final Set<Long> flat = new HashSet<>();
    private final Set<Long> island = new HashSet<>();

    /** 进过私人维度的玩家 → 去过的维度位掩码（1 = private_flat，2 = private_island）。 */
    private final Map<UUID, Integer> known = new HashMap<>();

    public PrivateDimensionForcedChunks() {
    }

    public PrivateDimensionForcedChunks(CompoundTag tag) {
        for (long v : tag.getLongArray("flat")) {
            flat.add(v);
        }
        for (long v : tag.getLongArray("island")) {
            island.add(v);
        }
        long[] arr = tag.getLongArray("known");
        for (int i = 0; i + 2 < arr.length; i += 3) {
            known.put(new UUID(arr[i], arr[i + 1]), (int) arr[i + 2]);
        }
    }

    public static PrivateDimensionForcedChunks get(MinecraftServer server) {
        if (server == null) return null;
        if (instance == null || instance.owner != server) {
            instance = server.overworld().getDataStorage().computeIfAbsent(
                    new SavedData.Factory<>(PrivateDimensionForcedChunks::new,
                            (tag, provider) -> new PrivateDimensionForcedChunks(tag)),
                    DATA_NAME);
            instance.owner = server;
        }
        return instance;
    }

    public static void clear() {
        instance = null;
    }

    /**
     * 只登记「这个玩家进过这个私人维度」，不加强加载。
     * <p>
     * 开关关着的时候进过维度的人也要记下来 —— 之后把开关打开时，{@link #enable}
     * 才能把这些人（哪怕已经下线）的锚点区块补上。
     */
    public void markVisited(UUID uuid, boolean island) {
        if (uuid == null) return;
        int flag = island ? 2 : 1;
        Integer old = known.get(uuid);
        if (old == null || (old & flag) == 0) {
            known.put(uuid, (old == null ? 0 : old) | flag);
            setDirty();
        }
    }

    /**
     * 登记某位玩家进过哪个私人维度，并把他的锚点周围 3×3 区块加强加载（幂等）。
     */
    public void ensure(MinecraftServer server, UUID uuid, boolean island) {
        if (server == null || uuid == null) return;
        markVisited(uuid, island);
        applyAnchor(server, uuid, island);
    }

    /** 开关重新打开：把所有登记过的玩家在他去过的每个维度上都补一遍。 */
    public void enable(MinecraftServer server) {
        if (server == null) return;
        for (Map.Entry<UUID, Integer> entry : known.entrySet()) {
            if ((entry.getValue() & 1) != 0) {
                applyAnchor(server, entry.getKey(), false);
            }
            if ((entry.getValue() & 2) != 0) {
                applyAnchor(server, entry.getKey(), true);
            }
        }
    }

    /** 开关关掉：把我们登记过的区块全部取消。 */
    public void disable(MinecraftServer server) {
        if (server == null) return;
        ServerLevel flatLevel = server.getLevel(PrivateDimensionManager.FLAT);
        ServerLevel islandLevel = server.getLevel(PrivateDimensionManager.ISLAND);
        for (long key : flat) {
            if (flatLevel != null) {
                flatLevel.setChunkForced(ChunkPos.getX(key), ChunkPos.getZ(key), false);
            }
        }
        for (long key : island) {
            if (islandLevel != null) {
                islandLevel.setChunkForced(ChunkPos.getX(key), ChunkPos.getZ(key), false);
            }
        }
        if (!flat.isEmpty() || !island.isEmpty()) {
            flat.clear();
            island.clear();
            setDirty();
        }
    }

    /** 服务器启动后按登记表重新压实一遍（原版 chunks.dat 正常时等于空操作）。 */
    public void restore(MinecraftServer server) {
        if (server == null) return;
        ServerLevel flatLevel = server.getLevel(PrivateDimensionManager.FLAT);
        ServerLevel islandLevel = server.getLevel(PrivateDimensionManager.ISLAND);
        for (long key : flat) {
            if (flatLevel != null) {
                flatLevel.setChunkForced(ChunkPos.getX(key), ChunkPos.getZ(key), true);
            }
        }
        for (long key : island) {
            if (islandLevel != null) {
                islandLevel.setChunkForced(ChunkPos.getX(key), ChunkPos.getZ(key), true);
            }
        }
    }

    /** 把某个玩家在指定私人维度的锚点 3×3 区块设为强加载。 */
    private void applyAnchor(MinecraftServer server, UUID uuid, boolean island) {
        ServerLevel level = server.getLevel(island ? PrivateDimensionManager.ISLAND : PrivateDimensionManager.FLAT);
        if (level == null) return;
        BlockPos anchor = PrivateDimensionManager.anchor(uuid, island);
        int centerX = anchor.getX() >> 4;
        int centerZ = anchor.getZ() >> 4;
        Set<Long> set = island ? this.island : this.flat;
        boolean dirty = false;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                int x = centerX + dx;
                int z = centerZ + dz;
                long key = ChunkPos.asLong(x, z);
                if (set.add(key)) {
                    level.setChunkForced(x, z, true);
                    dirty = true;
                }
            }
        }
        if (dirty) setDirty();
    }

    @Override
    public CompoundTag save(CompoundTag tag, net.minecraft.core.HolderLookup.Provider provider) {
        tag.putLongArray("flat", flat.stream().mapToLong(Long::longValue).toArray());
        tag.putLongArray("island", island.stream().mapToLong(Long::longValue).toArray());
        long[] arr = new long[known.size() * 3];
        int i = 0;
        for (Map.Entry<UUID, Integer> entry : known.entrySet()) {
            arr[i++] = entry.getKey().getMostSignificantBits();
            arr[i++] = entry.getKey().getLeastSignificantBits();
            arr[i++] = entry.getValue();
        }
        tag.putLongArray("known", arr);
        return tag;
    }
}
