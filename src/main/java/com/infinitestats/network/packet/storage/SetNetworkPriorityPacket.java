package com.infinitestats.network.packet.storage;

import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.normalizeNetworkOrder;
import static com.infinitestats.network.NetworkHandler.syncToClient;
import java.util.*;

/**
 * 客户端更新**某个功能**的存储优先级（作用域 + 存储键顺序，靠前者优先）。
 * 服务端会校验作用域与键名，并把缺失的键按配置顺序补齐，避免顺序残缺。
 * 自动入库作用域额外要求已解锁 {@code auto_deposit}；其余作用域由各自界面把关。
 */
public final class SetNetworkPriorityPacket {
    private final String scope;
    private final List<String> order;

    public SetNetworkPriorityPacket(String scope, List<String> order) {
        this.scope = scope == null ? "" : scope;
        this.order = order == null ? List.of() : new ArrayList<>(order);
    }

    public static void encode(SetNetworkPriorityPacket msg, FriendlyByteBuf buf) {
        buf.writeUtf(msg.scope);
        buf.writeVarInt(msg.order.size());
        for (String key : msg.order) buf.writeUtf(key);
    }

    public static SetNetworkPriorityPacket decode(FriendlyByteBuf buf) {
        String scope = buf.readUtf();
        int n = buf.readVarInt();
        List<String> list = new ArrayList<>(Math.max(0, Math.min(n, 32)));
        for (int i = 0; i < n; i++) list.add(buf.readUtf(16));
        return new SetNetworkPriorityPacket(scope, list);
    }

    public static void handle(SetNetworkPriorityPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            if (!PlayerStats.NETWORK_SCOPES.contains(msg.scope)) return;
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                // 只挡「被功能开关整条关掉」的情况：没加点的玩家也能先把优先级配好
                if (PlayerStats.SCOPE_AUTO_DEPOSIT.equals(msg.scope)
                        && stats.isStatInactive("auto_deposit")) {
                    return;
                }
                stats.setNetworkPriority(msg.scope, normalizeNetworkOrder(msg.order));
                syncToClient(player);
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
