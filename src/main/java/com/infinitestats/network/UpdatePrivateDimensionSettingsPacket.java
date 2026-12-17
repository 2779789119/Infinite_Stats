package com.infinitestats.network;

import com.infinitestats.world.PrivateDimensionForcedChunks;
import com.infinitestats.world.PrivateDimensionSettings;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * 修改私人维度设置（客户端 → 服务器）。
 * <p>
 * 客户端每次点一下开关就把<b>整份</b>设置发过来，服务端校验 / 夹紧取值后存进世界存档，
 * 再原样广播一遍（包含发件人自己）—— 这样两边永远以服务端那份为准。
 */
@SuppressWarnings("null")
public final class UpdatePrivateDimensionSettingsPacket {

    private final boolean monsterSpawning;
    private final boolean creatureSpawning;
    private final boolean fixedTime;
    private final int fixedTimeValue;
    private final int weatherMode;
    private final boolean allowExplosion;
    private final boolean explosionBreaksBlocks;
    private final boolean fireSpread;
    private final boolean hunger;
    private final boolean allowFlight;
    private final boolean forceLoading;
    /** 禁止生成表的实体 ID。 */
    private final List<String> bannedSpawns;

    public UpdatePrivateDimensionSettingsPacket(boolean monsterSpawning, boolean creatureSpawning,
                                                boolean fixedTime, int fixedTimeValue, int weatherMode,
                                                boolean allowExplosion, boolean explosionBreaksBlocks,
                                                boolean fireSpread, boolean hunger,
                                                boolean allowFlight, boolean forceLoading,
                                                List<String> bannedSpawns) {
        this.monsterSpawning = monsterSpawning;
        this.creatureSpawning = creatureSpawning;
        this.fixedTime = fixedTime;
        this.fixedTimeValue = fixedTimeValue;
        this.weatherMode = weatherMode;
        this.allowExplosion = allowExplosion;
        this.explosionBreaksBlocks = explosionBreaksBlocks;
        this.fireSpread = fireSpread;
        this.hunger = hunger;
        this.allowFlight = allowFlight;
        this.forceLoading = forceLoading;
        this.bannedSpawns = bannedSpawns;
    }

    public static void encode(UpdatePrivateDimensionSettingsPacket msg, FriendlyByteBuf buf) {
        buf.writeBoolean(msg.monsterSpawning);
        buf.writeBoolean(msg.creatureSpawning);
        buf.writeBoolean(msg.fixedTime);
        buf.writeVarInt(msg.fixedTimeValue);
        buf.writeVarInt(msg.weatherMode);
        buf.writeBoolean(msg.allowExplosion);
        buf.writeBoolean(msg.explosionBreaksBlocks);
        buf.writeBoolean(msg.fireSpread);
        buf.writeBoolean(msg.hunger);
        buf.writeBoolean(msg.allowFlight);
        buf.writeBoolean(msg.forceLoading);
        buf.writeCollection(msg.bannedSpawns, (b, id) -> b.writeUtf(id));
    }

    public static UpdatePrivateDimensionSettingsPacket decode(FriendlyByteBuf buf) {
        return new UpdatePrivateDimensionSettingsPacket(
                buf.readBoolean(), buf.readBoolean(), buf.readBoolean(),
                buf.readVarInt(), buf.readVarInt(),
                buf.readBoolean(), buf.readBoolean(), buf.readBoolean(), buf.readBoolean(),
                buf.readBoolean(), buf.readBoolean(),
                buf.readCollection(ArrayList::new, FriendlyByteBuf::readUtf));
    }

    public static void handle(UpdatePrivateDimensionSettingsPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            MinecraftServer server = player.getServer();
            if (server == null) return;
            PrivateDimensionSettings settings = PrivateDimensionSettings.get(server);
            if (settings == null) return;

            boolean wasForceLoading = settings.forceLoading();
            settings.update(msg.monsterSpawning, msg.creatureSpawning,
                    msg.fixedTime, msg.fixedTimeValue, msg.weatherMode,
                    msg.allowExplosion, msg.explosionBreaksBlocks, msg.fireSpread, msg.hunger,
                    msg.allowFlight, msg.forceLoading, msg.bannedSpawns);

            // 强加载是「实打实去 setChunkForced」的，开关一变就得立刻补 / 撤
            if (wasForceLoading != settings.forceLoading()) {
                PrivateDimensionForcedChunks forced = PrivateDimensionForcedChunks.get(server);
                if (forced != null) {
                    if (settings.forceLoading()) {
                        forced.enable(server);
                    } else {
                        forced.disable(server);
                    }
                }
            }

            // 不管有没有变化都回推一遍：客户端是「先改本地再发」的乐观更新，
            // 服务端夹紧取值后可能与本地不同（例如时间越界），只靠「有变化才广播」会把差异留在客户端。
            NetworkHandler.broadcastPrivateSettings(server);
        });
        ctx.get().setPacketHandled(true);
    }
}
