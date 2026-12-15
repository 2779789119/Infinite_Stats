package com.infinitestats.network.packet.entity;

import com.infinitestats.entitypanel.EntityPanelActions;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.canEditEntity;

/**
 * 生物面板：客户端 → 服务器，移除生物身上的单个药水效果（效果页点某一行）。
 * <p>
 * 用注册名而不是下标：药水效果来自所有模组，客户端与服务端的注册表顺序虽然一致，
 * 但写注册名更抗「中途加删模组 / 数据包」这类情况，代价只是几十字节。
 */
public final class EntityPanelEffectPacket {
    private final int entityId;
    private final String effectId;

    public EntityPanelEffectPacket(int entityId, String effectId) {
        this.entityId = entityId;
        this.effectId = effectId == null ? "" : effectId;
    }

    public static void encode(EntityPanelEffectPacket msg, FriendlyByteBuf buf) {
        buf.writeVarInt(msg.entityId);
        buf.writeUtf(msg.effectId, 128);
    }

    public static EntityPanelEffectPacket decode(FriendlyByteBuf buf) {
        return new EntityPanelEffectPacket(buf.readVarInt(), buf.readUtf(128));
    }

    public static void handle(EntityPanelEffectPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;

            Entity target = player.level().getEntity(msg.entityId);
            if (!(target instanceof LivingEntity living)) return;
            if (!canEditEntity(player, target)) return;
            EntityPanelActions.removeEffect(living, msg.effectId);
        });
        ctx.get().setPacketHandled(true);
    }
}
