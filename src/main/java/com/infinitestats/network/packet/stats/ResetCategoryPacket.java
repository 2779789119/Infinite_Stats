package com.infinitestats.network.packet.stats;

import com.infinitestats.stats.PlayerStatsProvider;
import com.infinitestats.stats.StatType;
import com.infinitestats.handler.AttributeHandler;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.syncToClient;

/**
 * 分类重置数据包
 */
public final class ResetCategoryPacket {
    private final String categoryName;

    public ResetCategoryPacket(String categoryName) {
        this.categoryName = categoryName;
    }

    public static void encode(ResetCategoryPacket msg, FriendlyByteBuf buf) {
        buf.writeUtf(msg.categoryName);
    }

    public static ResetCategoryPacket decode(FriendlyByteBuf buf) {
        return new ResetCategoryPacket(buf.readUtf());
    }

    public static void handle(ResetCategoryPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;

            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                for (StatType stat : StatType.ALL_STATS) {
                    // 随身工具属性不在属性面板里列出，也就不能被「重置分类」连带清掉
                    // （要退某个工具的点数，用随身工具面板右键）
                    if (stat.getCategory().getName().equals(msg.categoryName) && !stat.isPortableTool()) {
                        stats.resetStat(stat);
                    }
                }
                syncToClient(player);
                AttributeHandler.applyAllAttributes(player, stats);
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
