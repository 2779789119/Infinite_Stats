package com.infinitestats.world;

import com.infinitestats.Config;
import com.infinitestats.InfiniteStats;
import com.infinitestats.util.TeleportUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * 私人维度 —— 传送点面板右上角「传送到私人维度」按钮背后的一整套逻辑。
 *
 * <h2>两种地形</h2>
 * 由 {@code Config.PRIVATE_DIMENSION_MODE} 决定，两个维度都写死在数据包里
 * （{@code data/infinitestats/dimension/private_flat.json} / {@code private_island.json}）：
 * <ul>
 *   <li>{@code mainland}（默认）：{@code infinitestats:private_flat}，超平坦的无限草地；</li>
 *   <li>{@code island}：{@code infinitestats:private_island}，纯虚空，玩家第一次传送过去时
 *       在锚点手工堆一座小浮岛（{@link SavedData} 记录哪些岛已经建过，玩家拆了不会重刷）。</li>
 * </ul>
 *
 * <h2>「私人」怎么实现</h2>
 * 所有玩家共用<b>一个</b>维度实例（每人一个 ServerLevel 太吃内存），
 * 但 {@link #anchor(UUID, boolean)} 按 UUID 把每个人分配到相隔 {@value #CELL} 格的独立格子中央 ——
 * 视距与步行距离都够不到别人，实际体验就是一个人的世界。
 *
 * <h2>进出</h2>
 * {@link #enter} 进入前把当前位置写进玩家的 ForgeData，{@link #leave} 时原路送回去；
 * 掉进虚空由 {@link #onPlayerTick} 兜底送回锚点。
 */
public final class PrivateDimensionManager {

    private static final String FLAT_PATH = "private_flat";
    private static final String ISLAND_PATH = "private_island";

    /** 平坦大陆维度。 */
    public static final ResourceKey<Level> FLAT = key(FLAT_PATH);
    /** 小空岛维度。 */
    public static final ResourceKey<Level> ISLAND = key(ISLAND_PATH);

    /** 每位玩家独占一格，格与格中心相距这么多格（远超视距，碰不到面）。 */
    private static final int CELL = 1024;

    /** 平坦大陆草方块顶层的 Y：层从 -64 起 —— 基岩 1 + 石头 3 + 泥土 3 + 草方块 1 = 8。 */
    private static final int FLAT_SURFACE_Y = -57;
    /** 小空岛表层草方块的 Y（悬在虚空上方，与主世界海平面同高）。 */
    private static final int ISLAND_SURFACE_Y = 64;
    /** 小空岛半径（格）。 */
    private static final int ISLAND_RADIUS = 14;
    /** 掉到「世界最低点 - 这个距离」以下就把玩家捞回来。 */
    private static final int VOID_MARGIN = 16;

    /** 返回点：进入私人维度前的位置，存在玩家 ForgeData 里，重登不丢。 */
    private static final String BACK_DIM = "infinitestats_private_back_dim";
    private static final String BACK_X = "infinitestats_private_back_x";
    private static final String BACK_Y = "infinitestats_private_back_y";
    private static final String BACK_Z = "infinitestats_private_back_z";
    private static final String BACK_YAW = "infinitestats_private_back_yaw";
    private static final String BACK_PITCH = "infinitestats_private_back_pitch";

    private static final String ISLAND_DATA_NAME = "infinitestats_private_islands";

    /** 进入私人维度时记下的「原本能不能飞」，离开时原样还原。 */
    private static final String SAVED_MAYFLY = "infinitestats_pd_mayfly";

    private PrivateDimensionManager() {}

    private static ResourceKey<Level> key(String path) {
        return ResourceKey.create(Registries.DIMENSION, new ResourceLocation(InfiniteStats.MODID, path));
    }

    // ======================== 维度判定 ========================

    /** 配置里选的地形是不是小空岛（默认 false = 平坦大陆）。 */
    public static boolean isIslandMode() {
        try {
            return "island".equalsIgnoreCase(Config.PRIVATE_DIMENSION_MODE.get());
        } catch (Throwable t) {
            // 配置还没加载（极早期调用）时按默认值处理
            return false;
        }
    }

    /** 当前配置对应的维度。 */
    public static ResourceKey<Level> activeKey() {
        return isIslandMode() ? ISLAND : FLAT;
    }

    /** 玩家所在维度是不是本模组的私人维度（两种地形都算）。 */
    public static boolean isPrivate(Level level) {
        return level != null && isPrivateKey(level.dimension());
    }

    /** 客户端也能用的判断：维度 id 是不是本模组的 {@code private_*}。 */
    public static boolean isPrivateKey(ResourceKey<Level> key) {
        if (key == null) return false;
        ResourceLocation loc = key.location();
        return InfiniteStats.MODID.equals(loc.getNamespace()) && loc.getPath().startsWith("private_");
    }

    // ======================== 锚点 ========================

    /**
     * 该玩家的出生点 / 落点。用 UUID 的高低 64 位异或后取两段 12 bit，
     * 得到 [-2048, 2047] 的格子坐标，乘上 {@link #CELL} 就是实际坐标。
     * 同一个 UUID 永远得到同一个点（所以玩家建的东西一直在原地）。
     */
    public static BlockPos anchor(UUID uuid, boolean island) {
        long h = uuid.getMostSignificantBits() ^ uuid.getLeastSignificantBits();
        int cellX = (int) (h & 0xFFFL) - 2048;
        int cellZ = (int) ((h >>> 12) & 0xFFFL) - 2048;
        int x = cellX * CELL + 8;
        int z = cellZ * CELL + 8;
        int y = island ? ISLAND_SURFACE_Y + 1 : FLAT_SURFACE_Y + 1;
        return new BlockPos(x, y, z);
    }

    // ======================== 进出 ========================

    /** 进入私人维度（已经是私人维度时只把玩家送回自己的锚点）。 */
    public static void enter(ServerPlayer player) {
        MinecraftServer server = player.getServer();
        if (server == null) return;

        ResourceKey<Level> key = activeKey();
        ServerLevel target = server.getLevel(key);
        if (target == null) {
            // 数据包缺失 / 维度没被创建：宁可什么都不做也不要卡死玩家
            player.displayClientMessage(
                    Component.translatable("message.infinitestats.private_dim_missing", key.location().toString()), true);
            return;
        }

        boolean island = key.equals(ISLAND);
        BlockPos spot = anchor(player.getUUID(), island);

        // 已经是私人维度：只挪回锚点，不动返回点
        if (player.level() != target) {
            rememberReturn(player);
        }
        if (island) {
            ensureIsland(target, spot);
        }
        // 强加载：进过一次就登记下来，之后即使人不在维度里，锚点周围那 3×3 区块也保持加载。
        // 开关关着时也要登记「来过」，否则之后打开开关没法给这些玩家补上。
        PrivateDimensionForcedChunks forced = PrivateDimensionForcedChunks.get(server);
        if (forced != null) {
            if (PrivateDimensionState.forceLoading) {
                forced.ensure(server, player.getUUID(), island);
            } else {
                forced.markVisited(player.getUUID(), island);
            }
        }

        TeleportUtil.forceTeleportTo(player, target,
                spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5,
                player.getYRot(), 0.0F);
        player.displayClientMessage(Component.translatable("message.infinitestats.private_dim_teleported"), true);
    }

    /** 从私人维度回到进入前的位置；没记录过（或目标维度没了）就回主世界出生点。 */
    public static void leave(ServerPlayer player) {
        MinecraftServer server = player.getServer();
        if (server == null) return;

        CompoundTag data = player.getPersistentData();
        ServerLevel target = null;
        double x = 0, y = 0, z = 0;
        float yaw = player.getYRot(), pitch = player.getXRot();

        String dim = data.getString(BACK_DIM);
        if (!dim.isEmpty() && data.contains(BACK_X)) {
            try {
                ResourceKey<Level> backKey = ResourceKey.create(Registries.DIMENSION, new ResourceLocation(dim));
                ServerLevel back = server.getLevel(backKey);
                if (back != null && !isPrivate(back)) {
                    target = back;
                    x = data.getDouble(BACK_X);
                    y = data.getDouble(BACK_Y);
                    z = data.getDouble(BACK_Z);
                    if (data.contains(BACK_YAW)) yaw = data.getFloat(BACK_YAW);
                    if (data.contains(BACK_PITCH)) pitch = data.getFloat(BACK_PITCH);
                }
            } catch (Throwable ignored) {
                // 维度 id 损坏：走下面的主世界兜底
            }
        }
        if (target == null) {
            target = server.overworld();
            BlockPos spawn = target.getSharedSpawnPos();
            x = spawn.getX() + 0.5;
            y = spawn.getY() + 0.5;
            z = spawn.getZ() + 0.5;
        }

        // 记录的位置可能已经被方块堵住（同服多人、环境改动），站不住就换到安全落点
        if (!TeleportUtil.isSafeStanding(target, BlockPos.containing(x, y, z))) {
            BlockPos landing = TeleportUtil.findSafeLanding(target, x, y, z);
            x = landing.getX() + 0.5;
            y = landing.getY();
            z = landing.getZ() + 0.5;
        }
        TeleportUtil.forceTeleportTo(player, target, x, y, z, yaw, pitch);
        player.displayClientMessage(Component.translatable("message.infinitestats.private_dim_returned"), true);
    }

    private static void rememberReturn(ServerPlayer player) {
        CompoundTag data = player.getPersistentData();
        data.putString(BACK_DIM, player.level().dimension().location().toString());
        data.putDouble(BACK_X, player.getX());
        data.putDouble(BACK_Y, player.getY());
        data.putDouble(BACK_Z, player.getZ());
        data.putFloat(BACK_YAW, player.getYRot());
        data.putFloat(BACK_PITCH, player.getXRot());
    }

    // ======================== 飞行 ========================

    /**
     * 维护私人维度里的「允许飞行」。
     * <p>
     * 进维度时把原本的 {@code mayfly} / {@code flying} 记进玩家 ForgeData，再按设置放开；
     * 离开维度时还原成进来前的值（创造模式原本就能飞，还原后照旧能飞）。
     * 每 tick 调一次，只有值真的变了才发 {@code ClientboundPlayerAbilitiesPacket}。
     */
    public static void applyFlight(ServerPlayer player) {
        CompoundTag data = player.getPersistentData();
        Abilities abilities = player.getAbilities();
        boolean inside = isPrivate(player.level());

        if (inside) {
            if (!data.contains(SAVED_MAYFLY)) {
                data.putBoolean(SAVED_MAYFLY, abilities.mayfly);
            }
            boolean original = data.getBoolean(SAVED_MAYFLY);
            boolean target = PrivateDimensionState.allowFlight || original;
            if (abilities.mayfly != target) {
                abilities.mayfly = target;
                if (!target) {
                    abilities.flying = false;
                }
                player.onUpdateAbilities();
            }
        } else if (data.contains(SAVED_MAYFLY)) {
            boolean original = data.getBoolean(SAVED_MAYFLY);
            data.remove(SAVED_MAYFLY);
            boolean changed = false;
            if (abilities.mayfly != original) {
                abilities.mayfly = original;
                changed = true;
            }
            if (!original && abilities.flying) {
                abilities.flying = false;
                changed = true;
            }
            if (changed) {
                player.onUpdateAbilities();
            }
        }
    }

    // ======================== 虚空兜底 ========================

    /**
     * 私人维度没有基岩兜底，掉下去就会一直落。每 tick 由事件层调用（内部自己节流）：
     * 低于世界最低点一定距离就送回锚点。
     */
    public static void onPlayerTick(ServerPlayer player) {
        Level level = player.level();
        if (!isPrivate(level)) return;
        // 每 10 tick 检查一次就够（自由落体 10 tick 约 8 格，还在世界之外很远）
        if (player.tickCount % 10 != 0) return;
        if (player.getY() >= level.getMinBuildHeight() - VOID_MARGIN) return;
        if (!(level instanceof ServerLevel serverLevel)) return;

        boolean island = level.dimension().equals(ISLAND);
        BlockPos spot = anchor(player.getUUID(), island);
        if (island) {
            ensureIsland(serverLevel, spot);
        }
        player.teleportTo(serverLevel, spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5,
                player.getYRot(), 0.0F);
    }

    // ======================== 小空岛生成 ========================

    /** 锚点处还没建过岛就在那里堆一座（已建过的只读标记，不会覆盖玩家的改动）。 */
    public static void ensureIsland(ServerLevel level, BlockPos center) {
        GeneratedIslands data = islandData(level);
        int x = center.getX();
        int z = center.getZ();
        if (data.isGenerated(x, z)) return;
        buildIsland(level, x, z);
        data.mark(x, z);
    }

    /**
     * 手工堆一座圆盘小岛：中心厚、边缘薄，表面草方块、往下泥土再到石头。
     * 只在本维度的「首次进入」执行一次，方块总数约 4k，放在一次 tick 里可以接受。
     */
    private static void buildIsland(ServerLevel level, int cx, int cz) {
        int r = ISLAND_RADIUS;
        // 先把要覆盖的区块同步生成出来，避免逐方块 setBlock 时反复触发区块加载
        for (int chunkX = (cx - r) >> 4; chunkX <= (cx + r) >> 4; chunkX++) {
            for (int chunkZ = (cz - r) >> 4; chunkZ <= (cz + r) >> 4; chunkZ++) {
                level.getChunk(chunkX, chunkZ);
            }
        }

        BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState();
        BlockState dirt = Blocks.DIRT.defaultBlockState();
        BlockState stone = Blocks.STONE.defaultBlockState();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                double dist = Math.sqrt((double) dx * dx + (double) dz * dz);
                if (dist > r) continue;
                // 越靠近中心越厚：4~9 层
                int depth = 4 + (int) Math.round((1.0 - dist / r) * 5.0);
                for (int k = 0; k < depth; k++) {
                    BlockState state = k == 0 ? grass : (k <= 2 ? dirt : stone);
                    // flag = UPDATE_CLIENTS(2)：不动邻居、只把变化同步给客户端并刷新光照
                    level.setBlock(pos.set(cx + dx, ISLAND_SURFACE_Y - k, cz + dz), state, Block.UPDATE_CLIENTS);
                }
            }
        }
    }

    private static GeneratedIslands islandData(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(
                GeneratedIslands::new, GeneratedIslands::new, ISLAND_DATA_NAME);
    }

    /**
     * 已经建过岛的锚点（按 x/z 记，不看 y）。
     * 存在维度自己的 {@code data/infinitestats_private_islands.dat} 里，跟着存档走。
     */
    public static final class GeneratedIslands extends SavedData {

        private final Set<Long> built = new HashSet<>();

        public GeneratedIslands() {
        }

        public GeneratedIslands(CompoundTag tag) {
            for (long packed : tag.getLongArray("islands")) {
                built.add(packed);
            }
        }

        private static long pack(int x, int z) {
            return ((long) x << 32) | (z & 0xFFFFFFFFL);
        }

        boolean isGenerated(int x, int z) {
            return built.contains(pack(x, z));
        }

        void mark(int x, int z) {
            if (built.add(pack(x, z))) {
                setDirty();
            }
        }

        @Override
        public CompoundTag save(CompoundTag tag) {
            long[] arr = new long[built.size()];
            int i = 0;
            for (long v : built) {
                arr[i++] = v;
            }
            tag.putLongArray("islands", arr);
            return tag;
        }
    }
}
