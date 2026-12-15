package com.infinitestats.bag;

import com.infinitestats.Config;
import com.infinitestats.stats.PlayerStats;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 「自动吸液」：开启开关后，定时把玩家周围的液体源方块吸进无尽背包的液体账本。
 * <p>
 * 开关本身存放在 {@link PlayerStats#isFluidAutoSuckEnabled()}（在无尽背包的液体页切换），
 * 每 0.5 秒扫描一次以玩家为中心、半径取自配置 {@code ItemBag.itemBagFluidAutoSuckRadius}
 * 的立方体区域；只处理<b>液体源方块</b>：
 * <ul>
 *   <li>只吸源方块，不吸流动液体 —— 否则流动水会不停从源头补上，等于凭空无限刷液；</li>
 *   <li>只吸纯液体方块（{@link LiquidBlock} 或流体自己的默认液体方块），含水方块 / 海带等跳过；</li>
 *   <li>每个源方块按一桶（{@link FluidType#BUCKET_VOLUME} mB）收进液体账本，然后移除该方块；</li>
 *   <li>每次最多吸 {@link #MAX_PER_SCAN} 个（优先离玩家最近的），避免一帧把大片地形一起挖空。</li>
 * </ul>
 * 与容器自动存入一样，背包未解锁（{@code item_bag} 被功能开关关掉）时不生效。
 */
public final class FluidAutoSuck {

    /** 扫描间隔（tick）：0.5 秒。 */
    private static final int INTERVAL = 10;
    /** 背包内容全量同步间隔（tick）：1 秒。没必要每 0.5 秒推一次。 */
    private static final int SYNC_INTERVAL = 20;
    /** 单次扫描最多吸走的源方块数量：优先最近的，防止瞬间把整片湖抽干。 */
    private static final int MAX_PER_SCAN = 16;

    private FluidAutoSuck() {
    }

    /** 每 tick 调用一次（{@code UtilityHandler#onTick}）。 */
    public static void tick(ServerPlayer player, PlayerStats stats, long tickCount) {
        if (!stats.isFluidAutoSuckEnabled()) return;
        if (!stats.isToggleActive("item_bag")) return;
        if (tickCount % INTERVAL != 0) return;
        if (player.isDeadOrDying() || player.isSpectator()) return;

        ItemBag bag = ItemBagActions.bagOf(player);
        if (bag == null) return;

        ServerLevel level = player.serverLevel();
        int radius = Math.max(1, Math.min(16, Config.ITEM_BAG_FLUID_AUTO_SUCK_RADIUS.get()));
        BlockPos center = player.blockPosition();

        List<BlockPos> candidates = new ArrayList<>();
        for (int dy = -radius; dy <= radius; dy++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    BlockPos pos = center.offset(dx, dy, dz);
                    if (!level.isLoaded(pos)) continue;
                    if (!isSuckable(level.getBlockState(pos))) continue;
                    candidates.add(pos);
                }
            }
        }
        if (candidates.isEmpty()) return;

        if (candidates.size() > MAX_PER_SCAN) {
            candidates.sort(Comparator.comparingDouble((BlockPos p) -> p.distSqr(center)));
            candidates = new ArrayList<>(candidates.subList(0, MAX_PER_SCAN));
        }

        long moved = 0L;
        for (BlockPos pos : candidates) {
            BlockState state = level.getBlockState(pos);
            if (!isSuckable(state)) continue;
            FluidState fluid = state.getFluidState();
            // 先移除方块（UPDATE_ALL 通知周围重新计算流体），确认移除成功再入账，绝不凭空刷液
            if (!level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL)) continue;
            bag.insertFluid(new FluidStack(fluid.getType(), FluidType.BUCKET_VOLUME));
            moved += FluidType.BUCKET_VOLUME;
        }
        if (moved > 0L && tickCount % SYNC_INTERVAL == 0) {
            // 只推液体账本：自动吸液不动物品，不必每秒重推整份物品列表
            ItemBagActions.syncFluids(player);
        }
    }

    /** 是否是「自动吸液」该吸走的源液体方块。 */
    private static boolean isSuckable(BlockState state) {
        FluidState fluid = state.getFluidState();
        if (fluid.isEmpty() || !fluid.isSource()) return false;
        Block block = state.getBlock();
        // 纯液体方块：原版与绝大多数模组液体都是 LiquidBlock（水流/岩浆、模组流体方块）；
        // 自定义液体方块只要就是该流体的默认方块也认；含水方块、海带等一律跳过。
        return block instanceof LiquidBlock || block == fluid.createLegacyBlock().getBlock();
    }
}
