package com.infinitestats.util;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundChangeDifficultyPacket;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.resources.ResourceKey;
import net.minecraftforge.event.ForgeEventFactory;

import java.lang.reflect.Method;

/**
 * 强制跨维度传送工具。
 *
 * <p>原版 {@code ServerPlayer.teleportTo(ServerLevel, ...)} 在进入新维度前会经过
 * {@code ForgeHooks.onTravelToDimension}，该门控会抛出可被外部取消的
 * {@code EntityTravelToDimensionEvent}——整合包里的「维度进入权限」正是靠取消该事件来拦截进入。</p>
 *
 * <p>本工具复制 {@code teleportTo} 的跨维度分支逻辑，但<b>跳过该门控判断</b>，从而强制传送进去，
 * 无需任何外部维度权限。是否允许传送仍由调用方（本模组的 {@code cross_dimension_teleport} 开关属性）负责。</p>
 */
public final class TeleportUtil {

    private TeleportUtil() {}

    private static final Method TRIGGER_DIM_CHANGE_TRIGGERS;

    static {
        Method m = null;
        try {
            m = ServerPlayer.class.getDeclaredMethod("triggerDimensionChangeTriggers", ServerLevel.class);
            m.setAccessible(true);
        } catch (Exception ignored) {
            m = null;
        }
        TRIGGER_DIM_CHANGE_TRIGGERS = m;
    }

    public static void forceTeleportTo(ServerPlayer player, ServerLevel target,
                                       double x, double y, double z, float yRot, float xRot) {
        player.setCamera(player);
        player.stopRiding();

        if (target == player.level()) {
            player.connection.teleport(x, y, z, yRot, xRot);
            return;
        }

        // 复制 ServerPlayer.teleportTo 的跨维度分支，但跳过 ForgeHooks.onTravelToDimension 这道门控
        ServerLevel oldLevel = player.serverLevel();
        var leveldata = target.getLevelData();

        player.connection.send(new ClientboundRespawnPacket(
                target.dimensionTypeId(),
                target.dimension(),
                BiomeManager.obfuscateSeed(target.getSeed()),
                player.gameMode.getGameModeForPlayer(),
                player.gameMode.getPreviousGameModeForPlayer(),
                target.isDebug(),
                target.isFlat(),
                (byte) 3,
                player.getLastDeathLocation(),
                player.getPortalCooldown()));

        player.connection.send(new ClientboundChangeDifficultyPacket(leveldata.getDifficulty(), leveldata.isDifficultyLocked()));
        player.server.getPlayerList().sendPlayerPermissionLevel(player);
        oldLevel.removePlayerImmediately(player, Entity.RemovalReason.CHANGED_DIMENSION);
        player.revive();
        player.moveTo(x, y, z, yRot, xRot);
        player.setServerLevel(target);
        target.addDuringCommandTeleport(player);

        if (TRIGGER_DIM_CHANGE_TRIGGERS != null) {
            try {
                TRIGGER_DIM_CHANGE_TRIGGERS.invoke(player, oldLevel);
            } catch (Exception ignored) {
                // 触发进度类逻辑失败不影响传送本身
            }
        }

        player.connection.teleport(x, y, z, yRot, xRot);
        player.gameMode.setLevel(target);
        player.server.getPlayerList().sendLevelInfo(player, target);
        player.server.getPlayerList().sendAllPlayerInfo(player);
        ForgeEventFactory.firePlayerChangedDimensionEvent(player, oldLevel.dimension(), target.dimension());
    }

    // ======================== 安全落点 ========================

    /**
     * 跨维度传送的安全落点。
     *
     * <p>跨维度传送沿用原坐标：从主世界传到下界/末地常常直接出现在岩浆湖上空、末地虚空上方，
     * 反过来从低 Y 维度回主世界则可能埋进石头里。这里按「原地 → 原列地表 → 附近地表 →
     * 维度出生点」的顺序挑一个能站住、不泡在流体里、不踩岩浆的位置。</p>
     *
     * @return 落点方块坐标（脚部位置，调用方用 x+0.5 / z+0.5 居中）
     */
    public static BlockPos findSafeLanding(ServerLevel level, double x, double y, double z) {
        BlockPos origin = BlockPos.containing(x, y, z);
        if (isSafeStanding(level, origin)) return origin;

        // 原列地表（卡在石头 / 悬空时最常用）
        BlockPos surface = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, origin);
        if (isSafeStanding(level, surface)) return surface;

        // 附近地表：下界岩浆海上空、末地外岛虚空等原列站不住的情况。
        // 半径只给 2：heightmap 查询会强制生成区块，扫太宽会在传送瞬间卡住服务端。
        BlockPos nearby = findNearby(level, origin, 2);
        if (nearby != null) return nearby;

        // 兜底：维度出生点（原版出生点本身就是服务端挑过的安全位置）
        BlockPos spawn = level.getSharedSpawnPos();
        if (isSafeStanding(level, spawn)) return spawn;
        BlockPos spawnSurface = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, spawn);
        return isSafeStanding(level, spawnSurface) ? spawnSurface : spawn;
    }

    /** 该位置能否让玩家站住：脚下是可站方块，脚部与头部两格是空的且不是危险方块。 */
    public static boolean isSafeStanding(ServerLevel level, BlockPos pos) {
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight() - 2;
        if (pos.getY() <= minY || pos.getY() >= maxY) return false;

        if (!isPassable(level.getBlockState(pos)) || !isPassable(level.getBlockState(pos.above()))) {
            return false;
        }
        BlockState ground = level.getBlockState(pos.below());
        return ground.blocksMotion() && ground.getFluidState().isEmpty() && !isHazard(ground);
    }

    /** 脚部 / 头部方块：不能有碰撞、不能有流体（水与岩浆都会让人受伤或掉下去）。 */
    private static boolean isPassable(BlockState state) {
        return state.getFluidState().isEmpty() && !state.blocksMotion() && !isHazard(state);
    }

    /** 踩上去 / 碰到会受伤的方块。 */
    private static boolean isHazard(BlockState state) {
        return state.getBlock() instanceof BaseFireBlock
                || state.is(Blocks.MAGMA_BLOCK)
                || state.is(Blocks.CACTUS)
                || state.is(Blocks.SWEET_BERRY_BUSH)
                || state.is(Blocks.POWDER_SNOW)
                || state.is(Blocks.CAMPFIRE)
                || state.is(Blocks.SOUL_CAMPFIRE);
    }

    /** 以 origin 为中心按环向外找最近一列可站立的地表，找不到返回 null。 */
    private static BlockPos findNearby(ServerLevel level, BlockPos origin, int radius) {
        for (int r = 1; r <= radius; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) continue;
                    BlockPos surface = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                            origin.offset(dx, 0, dz));
                    if (isSafeStanding(level, surface)) return surface;
                }
            }
        }
        return null;
    }
}
