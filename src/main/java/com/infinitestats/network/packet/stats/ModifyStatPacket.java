package com.infinitestats.network.packet.stats;

import com.infinitestats.stats.PlayerStatsProvider;
import com.infinitestats.stats.StatType;
import com.infinitestats.handler.AttributeHandler;
import com.infinitestats.entitypanel.EntityPanelWand;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.syncToClient;

// ========== 数据包类 ==========

/**
 * 属性修改数据包
 */
public final class ModifyStatPacket {
    private final String statId;
    private final long amount;

    public ModifyStatPacket(String statId, long amount) {
        this.statId = statId;
        this.amount = amount;
    }

    public static void encode(ModifyStatPacket msg, FriendlyByteBuf buf) {
        buf.writeUtf(msg.statId);
        buf.writeVarLong(msg.amount);
    }

    public static ModifyStatPacket decode(FriendlyByteBuf buf) {
        return new ModifyStatPacket(buf.readUtf(), buf.readVarLong());
    }

    public static void handle(ModifyStatPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;

            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                StatType stat = StatType.fromId(msg.statId);
                if (stat == null) return;

                boolean success;
                // 已被「功能开关」关闭的属性不允许再加点（仍允许返还，避免卡住已投入的点数）
                if (msg.amount > 0 && stats.isStatDisabled(stat.getId())) return;
                if (msg.amount > 0) {
                    success = stats.addPoints(stat, msg.amount);
                } else {
                    success = stats.removePoints(stat, -msg.amount);
                }

                if (success) {
                    // 同步到客户端
                    syncToClient(player);
                    // 更新属性
                    AttributeHandler.applyAllAttributes(player, stats);
                    // 生物面板：刚解锁 / 刚退款都要立刻见效，不等下一秒的定时对齐
                    EntityPanelWand.sync(player, stats);
                }
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
