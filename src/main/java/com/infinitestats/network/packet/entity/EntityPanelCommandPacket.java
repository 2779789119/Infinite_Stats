package com.infinitestats.network.packet.entity;

import com.infinitestats.Config;
import com.infinitestats.entitypanel.EntityPanelActions;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.canEditEntity;
import static com.infinitestats.network.NetworkHandler.sendEntityPanelState;

/**
 * 生物面板：客户端 → 服务器，执行「动作」页里的一个一次性操作。
 * <p>
 * 只传「实体 id + 动作下标」，能不能做由服务端说了算（与开关、属性编辑同一条
 * {@link #canEditEntity} 权限链）。执行后回一发 {@link OpenEntityPanelPacket}：
 * 动作会改血量 / 效果 / 状态，客户端据此刷新，且顺便把「可编辑」标志校正回权威值。
 */
public final class EntityPanelCommandPacket {
    private final int entityId;
    private final int actionIndex;

    public EntityPanelCommandPacket(int entityId, int actionIndex) {
        this.entityId = entityId;
        this.actionIndex = actionIndex;
    }

    public static void encode(EntityPanelCommandPacket msg, FriendlyByteBuf buf) {
        buf.writeVarInt(msg.entityId);
        buf.writeVarInt(msg.actionIndex);
    }

    public static EntityPanelCommandPacket decode(FriendlyByteBuf buf) {
        return new EntityPanelCommandPacket(buf.readVarInt(), buf.readVarInt());
    }

    public static void handle(EntityPanelCommandPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;

            Entity target = player.level().getEntity(msg.entityId);
            if (!(target instanceof LivingEntity living)) return;
            if (!canEditEntity(player, target)) {
                sendEntityPanelState(player, target, Config.ALLOW_ENTITY_EDITING.get());
                return;
            }

            EntityPanelActions.Action action = EntityPanelActions.byIndex(msg.actionIndex);
            if (action != null) EntityPanelActions.apply(player, living, action);
            // 杀死之后目标已经没了，客户端会自己检测到实体消失并关面板，这里不再回包
            if (target.isAlive()) {
                sendEntityPanelState(player, target, Config.ALLOW_ENTITY_EDITING.get());
            }
        });
        ctx.get().setPacketHandled(true);
    }
}
