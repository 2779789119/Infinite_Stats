package com.infinitestats.network.packet.crafting;

import com.infinitestats.crafting.PortableGuis;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;

// ========== 随身工具枢纽 / 天气控制 / 区块强加载 ==========

/**
 * 随身工具枢纽（客户端 → 服务器）：按属性 id 打开对应随身站点。
 * <p>
 * 只接受 {@link PortableGuis#openStation} 认得的白名单 id，并且必须先激活对应开关属性，
 * 因此被改造的客户端无法借此打开任意菜单。
 */
public final class PortableToolOpenPacket {
    private final String toolId;

    public PortableToolOpenPacket(String toolId) {
        this.toolId = toolId == null ? "" : toolId;
    }

    public static void encode(PortableToolOpenPacket msg, FriendlyByteBuf buf) {
        buf.writeUtf(msg.toolId);
    }

    public static PortableToolOpenPacket decode(FriendlyByteBuf buf) {
        return new PortableToolOpenPacket(buf.readUtf());
    }

    public static void handle(PortableToolOpenPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                // 随身站点统一是 1 点解锁的开关：用「有效等级 > 0」判断是否激活，
                // 并同样尊重「功能开关」把整条关掉的情况。
                if (stats.getEffectiveStatLevel(msg.toolId) <= 0) {
                    player.sendSystemMessage(Component.translatable(
                            "message.infinitestats.tool_locked",
                            Component.translatable("stat.infinitestats." + msg.toolId)));
                    return;
                }
                // 未知 id 静默忽略：白名单在 PortableGuis 里，外部无法借此打开任意菜单
                PortableGuis.openStation(player, stats, msg.toolId);
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
