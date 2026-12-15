package com.infinitestats.network.packet.entity;

import com.infinitestats.client.screen.EntityPanelScreen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;

/**
 * 生物面板：服务端 → 客户端，同步某个实体身上的属性锁。
 * <p>
 * 内容是 {@code 属性注册名 → {mode, value}} 的 NBT：锁的数量通常只有个位数，
 * 没必要为它设计一套紧凑的平行结构；界面只关心「这条锁没锁、锁的哪种」。
 */
public final class EntityPanelLockSyncPacket {
    private final int entityId;
    private final CompoundTag locks;

    public EntityPanelLockSyncPacket(int entityId, CompoundTag locks) {
        this.entityId = entityId;
        this.locks = locks == null ? new CompoundTag() : locks;
    }

    public static void encode(EntityPanelLockSyncPacket msg, FriendlyByteBuf buf) {
        buf.writeVarInt(msg.entityId);
        buf.writeNbt(msg.locks);
    }

    public static EntityPanelLockSyncPacket decode(FriendlyByteBuf buf) {
        int entityId = buf.readVarInt();
        CompoundTag tag = buf.readNbt();
        return new EntityPanelLockSyncPacket(entityId, tag);
    }

    public static void handle(EntityPanelLockSyncPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> EntityPanelScreen.applyLockSnapshot(msg.entityId, msg.locks));
        ctx.get().setPacketHandled(true);
    }
}
