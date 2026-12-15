package com.infinitestats.network.packet.entity;

import com.infinitestats.Config;
import com.infinitestats.handler.AttributeLockHandler;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.canEditEntity;
import static com.infinitestats.network.NetworkHandler.sendEntityPanelLocks;
import static com.infinitestats.network.NetworkHandler.sendEntityPanelState;

/**
 * 生物面板：客户端 → 服务器，锁定 / 解锁某条属性。
 * <p>
 * {@code mode} 为 {@code 0} 表示解锁；{@code 1} 锁基础值；{@code 2} 锁最终值。
 * 目标值由客户端带上（锁基础值时给基础值，锁最终值时给最终值），
 * 服务端只做校验与落地，真正的「每 tick 压回去」在 {@link AttributeLockHandler} 里。
 */
public final class EntityPanelLockPacket {
    private final int entityId;
    private final String attributeId;
    private final int mode;
    private final double value;

    public EntityPanelLockPacket(int entityId, String attributeId, int mode, double value) {
        this.entityId = entityId;
        this.attributeId = attributeId == null ? "" : attributeId;
        this.mode = mode;
        this.value = value;
    }

    public static void encode(EntityPanelLockPacket msg, FriendlyByteBuf buf) {
        buf.writeVarInt(msg.entityId);
        buf.writeUtf(msg.attributeId, 128);
        buf.writeVarInt(msg.mode);
        buf.writeDouble(msg.value);
    }

    public static EntityPanelLockPacket decode(FriendlyByteBuf buf) {
        return new EntityPanelLockPacket(buf.readVarInt(), buf.readUtf(128),
                buf.readVarInt(), buf.readDouble());
    }

    public static void handle(EntityPanelLockPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;

            Entity target = player.level().getEntity(msg.entityId);
            if (!(target instanceof LivingEntity living)) return;
            if (!canEditEntity(player, target)) {
                sendEntityPanelState(player, target, Config.ALLOW_ENTITY_EDITING.get());
                return;
            }

            ResourceLocation id = ResourceLocation.tryParse(msg.attributeId);
            if (id == null || ForgeRegistries.ATTRIBUTES.getValue(id) == null) return;
            if (msg.mode != AttributeLockHandler.MODE_NONE
                    && msg.mode != AttributeLockHandler.MODE_BASE
                    && msg.mode != AttributeLockHandler.MODE_FINAL) return;
            if (msg.mode != AttributeLockHandler.MODE_NONE && !Double.isFinite(msg.value)) return;

            AttributeLockHandler.set(living, msg.attributeId, msg.mode, msg.value);
            sendEntityPanelLocks(player, target);
        });
        ctx.get().setPacketHandled(true);
    }
}
