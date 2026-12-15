package com.infinitestats.network.packet.entity;

import com.infinitestats.Config;
import com.infinitestats.stats.PlayerStatsProvider;
import com.infinitestats.entitypanel.EntityPanelWand;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.sendEntityPanelState;

/**
 * 生物面板：客户端 → 服务器，请求打开「附近生物列表」里点中的那只生物的面板。
 * <p>
 * 客户端能自己列出附近的实体（实体追踪数据本来就在本地），但开关状态（NoAI / 静音……）
 * 只有服务端知道，所以点选之后仍然要由服务端下发一次 {@link OpenEntityPanelPacket}。
 * 校验比「改生物」宽松：只要求身上有观察杖 + 属性激活 + 距离在 64 格内，不要求可编辑 ——
 * 只读服也该能翻看生物。
 */
public final class EntityPanelRequestPacket {
    private final int entityId;

    public EntityPanelRequestPacket(int entityId) {
        this.entityId = entityId;
    }

    public static void encode(EntityPanelRequestPacket msg, FriendlyByteBuf buf) {
        buf.writeVarInt(msg.entityId);
    }

    public static EntityPanelRequestPacket decode(FriendlyByteBuf buf) {
        return new EntityPanelRequestPacket(buf.readVarInt());
    }

    public static void handle(EntityPanelRequestPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;

            Entity target = player.level().getEntity(msg.entityId);
            if (!(target instanceof LivingEntity)) return;
            if (!EntityPanelWand.hasWand(player)) return;

            boolean active = player.getCapability(PlayerStatsProvider.PLAYER_STATS)
                    .map(stats -> stats.isToggleActive(EntityPanelWand.STAT_ID))
                    .orElse(false);
            if (!active) return;
            if (target.distanceToSqr(player) > 64.0D * 64.0D) return;

            sendEntityPanelState(player, target, Config.ALLOW_ENTITY_EDITING.get());
        });
        ctx.get().setPacketHandled(true);
    }
}
