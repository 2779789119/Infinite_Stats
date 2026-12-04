package com.infinitestats.network;

import com.infinitestats.world.PrivateDimensionSettings;
import com.infinitestats.world.PrivateDimensionState;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * 私人维度设置同步（服务器 → 客户端）。
 * <p>
 * 时间 / 天气这类设置要在客户端也生效（天空颜色、雨雪渲染都读 {@code Level#getDayTime / getRainLevel}），
 * 所以登录时和每次修改后都把整份设置推给客户端，写进 {@link PrivateDimensionState}。
 */
public final class SyncPrivateDimensionSettingsPacket {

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

    public SyncPrivateDimensionSettingsPacket(boolean monsterSpawning, boolean creatureSpawning,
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

    /** 从服务端那份设置打包。 */
    public static SyncPrivateDimensionSettingsPacket from(PrivateDimensionSettings settings) {
        return new SyncPrivateDimensionSettingsPacket(
                settings.monsterSpawning(), settings.creatureSpawning(),
                settings.fixedTime(), settings.fixedTimeValue(), settings.weatherMode(),
                settings.allowExplosion(), settings.explosionBreaksBlocks(),
                settings.fireSpread(), settings.hunger(),
                settings.allowFlight(), settings.forceLoading(),
                new ArrayList<>(settings.bannedSpawns()));
    }

    public static void encode(SyncPrivateDimensionSettingsPacket msg, FriendlyByteBuf buf) {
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

    public static SyncPrivateDimensionSettingsPacket decode(FriendlyByteBuf buf) {
        return new SyncPrivateDimensionSettingsPacket(
                buf.readBoolean(), buf.readBoolean(), buf.readBoolean(),
                buf.readVarInt(), buf.readVarInt(),
                buf.readBoolean(), buf.readBoolean(), buf.readBoolean(), buf.readBoolean(),
                buf.readBoolean(), buf.readBoolean(),
                buf.readCollection(ArrayList::new, FriendlyByteBuf::readUtf));
    }

    public static void handle(SyncPrivateDimensionSettingsPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> PrivateDimensionState.apply(
                msg.monsterSpawning, msg.creatureSpawning,
                msg.fixedTime, msg.fixedTimeValue, msg.weatherMode,
                msg.allowExplosion, msg.explosionBreaksBlocks, msg.fireSpread, msg.hunger,
                msg.allowFlight, msg.forceLoading, msg.bannedSpawns));
        ctx.get().setPacketHandled(true);
    }
}
