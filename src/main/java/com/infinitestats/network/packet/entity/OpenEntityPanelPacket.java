package com.infinitestats.network.packet.entity;

import com.infinitestats.client.screen.EntityPanelScreen;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;

// ==================================================================
// 传送点面板 × 传送石碑（Waystones）联动
//   打开面板 → 请求列表 → 服务端读「已激活的石碑」下发 → 点传送回传 UUID。
//   全部走反射（见 WaystonesCompat），没装传送石碑时列表恒为空。
// ==================================================================

// 三个石碑包（请求列表 / 列表同步 / 传送）已拆成独立文件：
//   network/c2s/WaystoneListRequestPacket、network/s2c/WaystoneListPacket、
//   network/c2s/WaystoneTeleportPacket
// 列表结果仍写进本类的 pendingWaystones / waystoneListVersion 供面板读取。

/**
 * 生物面板：服务端 → 客户端，要求打开（或刷新）目标生物的面板。
 * <p>
 * 由服务端在「手持生物观察杖右键生物」时下发（见 {@code StatEventHandler#onEntityInteractWithWand}），
 * 也用于每次切换开关后把权威状态推回客户端。属性数值从客户端本地那份实体数据里读，
 * 开关状态则只能来自这里（那几个字段不在同步实体数据里）。
 */
public final class OpenEntityPanelPacket {
    private final int entityId;
    private final int applicableMask;
    private final int enabledMask;
    private final boolean editable;

    public OpenEntityPanelPacket(int entityId, int applicableMask, int enabledMask, boolean editable) {
        this.entityId = entityId;
        this.applicableMask = applicableMask;
        this.enabledMask = enabledMask;
        this.editable = editable;
    }

    public static void encode(OpenEntityPanelPacket msg, FriendlyByteBuf buf) {
        buf.writeVarInt(msg.entityId);
        buf.writeVarInt(msg.applicableMask);
        buf.writeVarInt(msg.enabledMask);
        buf.writeBoolean(msg.editable);
    }

    public static OpenEntityPanelPacket decode(FriendlyByteBuf buf) {
        return new OpenEntityPanelPacket(buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readBoolean());
    }

    public static void handle(OpenEntityPanelPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> EntityPanelScreen.openForEntity(
                msg.entityId, msg.applicableMask, msg.enabledMask, msg.editable));
        ctx.get().setPacketHandled(true);
    }
}
