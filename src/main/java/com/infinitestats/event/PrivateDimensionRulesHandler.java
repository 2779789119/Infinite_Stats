package com.infinitestats.event;

import com.infinitestats.InfiniteStats;
import com.infinitestats.network.NetworkHandler;
import com.infinitestats.world.PrivateDimensionForcedChunks;
import com.infinitestats.world.PrivateDimensionSettings;
import com.infinitestats.world.PrivateDimensionState;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.entity.living.MobSpawnEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.ExplosionEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 私人维度设置里「靠事件就能管住」的几项：刷怪、爆炸、设置同步。
 *
 * <p>时间 / 天气 / 火焰 / 饥饿没法在既有事件里干净地拦，放在 Mixin 里做。</p>
 */
@Mod.EventBusSubscriber(modid = InfiniteStats.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class PrivateDimensionRulesHandler {

    private PrivateDimensionRulesHandler() {}

    // ======================== 爆炸 ========================

    /** 关掉「允许爆炸」：整次爆炸直接取消（TNT 不会爆、无伤害、不破坏）。 */
    @SubscribeEvent
    public static void onExplosionStart(ExplosionEvent.Start event) {
        if (PrivateDimensionState.allowExplosion) return;
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        if (PrivateDimensionState.isPrivateLevel(level)) {
            event.setCanceled(true);
        }
    }

    /** 关掉「爆炸破坏地形」：保留爆炸的伤害与击退，只把要破坏的方块列表清空。 */
    @SubscribeEvent
    public static void onExplosionDetonate(ExplosionEvent.Detonate event) {
        if (PrivateDimensionState.explosionBreaksBlocks) return;
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        if (!PrivateDimensionState.isPrivateLevel(level)) return;
        event.getAffectedBlocks().clear();
    }

    // ======================== 刷怪 ========================

    @SubscribeEvent
    public static void onPositionCheck(MobSpawnEvent.PositionCheck event) {
        // 默认设置下直接短路：不给主世界和别的维度加任何开销
        if (!PrivateDimensionState.rulesChanged()) return;
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        if (!PrivateDimensionState.isPrivateLevel(level)) return;

        MobCategory category = event.getEntity().getType().getCategory();
        // 禁止生成表优先：不管生物属于哪个类别，命中表就拦
        if (PrivateDimensionState.isSpawnBanned(
                net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES.getKey(event.getEntity().getType()))) {
            event.setResult(Event.Result.DENY);
            return;
        }
        if (category == MobCategory.MONSTER) {
            if (!PrivateDimensionState.monsterSpawning) {
                event.setResult(Event.Result.DENY);
            }
        } else if (isCreature(category)) {
            if (!PrivateDimensionState.creatureSpawning) {
                event.setResult(Event.Result.DENY);
            }
        }
    }

    /** 动物 / 水生 / 蝙蝠 / 美西螈 都算「被动生物」，与刷怪笼、结构生成无关的杂项（铁傀儡等）不拦。 */
    private static boolean isCreature(MobCategory category) {
        return switch (category) {
            case CREATURE, AMBIENT, AXOLOTLS, UNDERGROUND_WATER_CREATURE, WATER_CREATURE, WATER_AMBIENT -> true;
            default -> false;
        };
    }

    // ======================== 存档 / 同步 ========================

    /** 服务器起来就把设置读进内存（顺便把生效值刷新一遍），并恢复强加载登记表。 */
    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        MinecraftServer server = event.getServer();
        PrivateDimensionSettings settings = PrivateDimensionSettings.get(server);
        if (settings == null || !settings.forceLoading()) return;
        PrivateDimensionForcedChunks forced = PrivateDimensionForcedChunks.get(server);
        if (forced != null) {
            // 原版 chunks.dat 正常时这一步等于空操作；异常丢档时靠它把强加载补回来
            forced.restore(server);
        }
    }

    /** 玩家进来先对齐一次设置：客户端要靠它画天空 / 雨雪。 */
    @SubscribeEvent
    public static void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        Player player = event.getEntity();
        if (player instanceof net.minecraft.server.level.ServerPlayer serverPlayer) {
            NetworkHandler.sendPrivateSettings(serverPlayer);
        }
    }

    /** 服务器停止：丢掉缓存并把生效值恢复默认。 */
    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        MinecraftServer server = event.getServer();
        if (server != null) {
            PrivateDimensionSettings.clear();
            PrivateDimensionForcedChunks.clear();
        }
    }
}
