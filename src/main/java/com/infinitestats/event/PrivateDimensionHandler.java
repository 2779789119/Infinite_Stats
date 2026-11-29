package com.infinitestats.event;

import com.infinitestats.InfiniteStats;
import com.infinitestats.world.PrivateDimensionManager;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 私人维度的 tick 兜底。
 * <p>
 * 两件事：一是「允许飞行」的实时维护（进 / 出维度、设置开关都要立刻反映到 abilities），
 * 二是掉进虚空时送回锚点。平坦大陆也有虚空（超平坦只有 -64~-57 那 8 层），所以两种地形都要管。
 */
@Mod.EventBusSubscriber(modid = InfiniteStats.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class PrivateDimensionHandler {

    private PrivateDimensionHandler() {}

    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (event.player.level().isClientSide) return;
        if (!(event.player instanceof ServerPlayer player)) return;
        try {
            PrivateDimensionManager.applyFlight(player);
            PrivateDimensionManager.onPlayerTick(player);
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }
}
