package com.infinitestats.network.packet.storage;

import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.normalizeFilterIds;
import static com.infinitestats.network.NetworkHandler.syncToClient;
import java.util.*;

/**
 * 客户端更新「自动入库」的白 / 黑名单过滤（物品 ID 集合 + 模式）。
 * 服务端会剔除非法 ID 并限制条目数，避免客户端塞入垃圾数据。
 */
public final class UpdateDepositFilterPacket {
    private final boolean useWhitelist;
    private final Set<String> itemIds;

    public UpdateDepositFilterPacket(boolean useWhitelist, Set<String> itemIds) {
        this.useWhitelist = useWhitelist;
        this.itemIds = itemIds == null ? Set.of() : new HashSet<>(itemIds);
    }

    public static void encode(UpdateDepositFilterPacket msg, FriendlyByteBuf buf) {
        buf.writeBoolean(msg.useWhitelist);
        buf.writeVarInt(msg.itemIds.size());
        for (String id : msg.itemIds) buf.writeUtf(id);
    }

    public static UpdateDepositFilterPacket decode(FriendlyByteBuf buf) {
        boolean useWhitelist = buf.readBoolean();
        int count = buf.readVarInt();
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < count; i++) ids.add(buf.readUtf());
        return new UpdateDepositFilterPacket(useWhitelist, ids);
    }

    public static void handle(UpdateDepositFilterPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                // 只挡「被功能开关整条关掉」的情况：没加点也能先维护白 / 黑名单
                if (stats.isStatInactive("auto_deposit")) return;
                stats.setAutoDepositFilterList(normalizeFilterIds(msg.itemIds), msg.useWhitelist);
                syncToClient(player);
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
