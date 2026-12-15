package com.infinitestats.network.s2c;

import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.PlayerStatsProvider;
import com.infinitestats.stats.Waypoint;
import net.minecraft.client.Minecraft;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 属性数据的增量同步包（服务器 → 客户端）。
 * <p>
 * 与 {@link com.infinitestats.network.SyncStatsPacket} 的区别只在体积：那个包每次都要把
 * 114 项属性分配、全部传送点、三套黑白名单整份重发（约 3 KB），而玩家一次加点实际只动了
 * 一个 {@code statId → points} 条目。这里每个字段前面都有一个「本次是否存在」的布尔字节，
 * 没有变化的字段连一个字节都不占。
 * <p>
 * 全量只走一次：玩家还没被推送过全量时（登录 / 重生），{@link PlayerStats#createDelta()}
 * 会返回 {@code full = true} 的一份，走的是与 {@link com.infinitestats.network.SyncStatsPacket}
 * 相同的快照恢复路径，因此两端的最终状态一致，不会出现「增量先到、全量后到」的错位。
 * <p>
 * 字段说明见 {@link PlayerStats.StatsDelta}。
 */
public final class StatsDeltaPacket {

    private final PlayerStats.StatsDelta delta;

    public StatsDeltaPacket(PlayerStats.StatsDelta delta) {
        this.delta = delta;
    }

    // ======================== 编码 ========================

    public static void encode(StatsDeltaPacket msg, FriendlyByteBuf buf) {
        PlayerStats.StatsDelta d = msg.delta;
        buf.writeBoolean(d.full);

        writeLong(buf, d.level);
        writeLong(buf, d.experience);
        writeLong(buf, d.availablePoints);
        writeLong(buf, d.lastReviveTime);
        writeLong(buf, d.reviveInvulnUntilTick);

        if (d.allocatedChanged == null) {
            buf.writeBoolean(false);
        } else {
            buf.writeBoolean(true);
            buf.writeVarInt(d.allocatedChanged.size());
            for (Map.Entry<String, Long> entry : d.allocatedChanged.entrySet()) {
                buf.writeUtf(entry.getKey());
                buf.writeVarLong(entry.getValue());
            }
        }
        if (d.allocatedRemoved == null) {
            buf.writeBoolean(false);
        } else {
            buf.writeBoolean(true);
            buf.writeVarInt(d.allocatedRemoved.size());
            for (String id : d.allocatedRemoved) buf.writeUtf(id);
        }

        writeBoolean(buf, d.buffUseBlacklist);
        writeSetDelta(buf, d.buffBlack);
        writeSetDelta(buf, d.buffWhite);
        writeBoolean(buf, d.protectAcrossDeath);

        if (d.waypoints == null) {
            buf.writeBoolean(false);
        } else {
            buf.writeBoolean(true);
            buf.writeVarInt(d.waypoints.size());
            for (Map.Entry<String, Waypoint> entry : d.waypoints.entrySet()) {
                buf.writeUtf(entry.getKey());
                Waypoint wp = entry.getValue();
                buf.writeUtf(wp.dimension);
                buf.writeDouble(wp.x);
                buf.writeDouble(wp.y);
                buf.writeDouble(wp.z);
                buf.writeFloat(wp.yaw);
                buf.writeFloat(wp.pitch);
            }
        }

        writeSetDelta(buf, d.favorites);

        if (d.priorities == null) {
            buf.writeBoolean(false);
        } else {
            buf.writeBoolean(true);
            buf.writeVarInt(d.priorities.size());
            for (Map.Entry<String, List<String>> entry : d.priorities.entrySet()) {
                buf.writeUtf(entry.getKey());
                List<String> keys = entry.getValue() != null ? entry.getValue() : List.of();
                buf.writeVarInt(keys.size());
                for (String key : keys) buf.writeUtf(key);
            }
        }

        writeBoolean(buf, d.autoDepositUseWhitelist);
        writeSetDelta(buf, d.depositBlack);
        writeSetDelta(buf, d.depositWhite);
        writeSetDelta(buf, d.disabledStats);
        writeSetDelta(buf, d.attackSelf);
        writeSetDelta(buf, d.attackTarget);

        writeInt(buf, d.attackEffectDurationSelf);
        writeInt(buf, d.attackEffectAmplifierSelf);
        writeInt(buf, d.attackEffectDurationTarget);
        writeInt(buf, d.attackEffectAmplifierTarget);

        writeBoolean(buf, d.craftingAutoRefill);
        writeBoolean(buf, d.gridAutoRefill);
        writeBoolean(buf, d.containerAutoDeposit);
        writeBoolean(buf, d.fluidAutoSuck);
    }

    // ======================== 解码 ========================

    public static StatsDeltaPacket decode(FriendlyByteBuf buf) {
        PlayerStats.StatsDelta d = new PlayerStats.StatsDelta();
        d.full = buf.readBoolean();

        d.level = readLong(buf);
        d.experience = readLong(buf);
        d.availablePoints = readLong(buf);
        d.lastReviveTime = readLong(buf);
        d.reviveInvulnUntilTick = readLong(buf);

        if (buf.readBoolean()) {
            int count = buf.readVarInt();
            Map<String, Long> map = new HashMap<>();
            for (int i = 0; i < count; i++) map.put(buf.readUtf(), buf.readVarLong());
            d.allocatedChanged = map;
        }
        if (buf.readBoolean()) {
            int count = buf.readVarInt();
            Set<String> set = new HashSet<>();
            for (int i = 0; i < count; i++) set.add(buf.readUtf());
            d.allocatedRemoved = set;
        }

        d.buffUseBlacklist = readBoolean(buf);
        d.buffBlack = readSetDelta(buf);
        d.buffWhite = readSetDelta(buf);
        d.protectAcrossDeath = readBoolean(buf);

        if (buf.readBoolean()) {
            int count = buf.readVarInt();
            Map<String, Waypoint> map = new HashMap<>();
            for (int i = 0; i < count; i++) {
                String name = buf.readUtf();
                map.put(name, new Waypoint(buf.readUtf(), buf.readDouble(), buf.readDouble(),
                        buf.readDouble(), buf.readFloat(), buf.readFloat()));
            }
            d.waypoints = map;
        }

        d.favorites = readSetDelta(buf);

        if (buf.readBoolean()) {
            int count = buf.readVarInt();
            Map<String, List<String>> map = new HashMap<>();
            for (int i = 0; i < count; i++) {
                String scope = buf.readUtf();
                int keyCount = buf.readVarInt();
                List<String> keys = new ArrayList<>(keyCount);
                for (int k = 0; k < keyCount; k++) keys.add(buf.readUtf());
                map.put(scope, keys);
            }
            d.priorities = map;
        }

        d.autoDepositUseWhitelist = readBoolean(buf);
        d.depositBlack = readSetDelta(buf);
        d.depositWhite = readSetDelta(buf);
        d.disabledStats = readSetDelta(buf);
        d.attackSelf = readSetDelta(buf);
        d.attackTarget = readSetDelta(buf);

        d.attackEffectDurationSelf = readInt(buf);
        d.attackEffectAmplifierSelf = readInt(buf);
        d.attackEffectDurationTarget = readInt(buf);
        d.attackEffectAmplifierTarget = readInt(buf);

        d.craftingAutoRefill = readBoolean(buf);
        d.gridAutoRefill = readBoolean(buf);
        d.containerAutoDeposit = readBoolean(buf);
        d.fluidAutoSuck = readBoolean(buf);

        return new StatsDeltaPacket(d);
    }

    // ======================== 处理（客户端） ========================

    public static void handle(StatsDeltaPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            var player = Minecraft.getInstance().player;
            if (player == null) return;
            player.getCapability(PlayerStatsProvider.PLAYER_STATS)
                    .ifPresent(stats -> stats.applyDelta(msg.delta));
        });
        ctx.get().setPacketHandled(true);
    }

    // ======================== 编码辅助 ========================

    private static void writeLong(FriendlyByteBuf buf, Long value) {
        buf.writeBoolean(value != null);
        if (value != null) buf.writeVarLong(value);
    }

    private static Long readLong(FriendlyByteBuf buf) {
        return buf.readBoolean() ? buf.readVarLong() : null;
    }

    private static void writeInt(FriendlyByteBuf buf, Integer value) {
        buf.writeBoolean(value != null);
        if (value != null) buf.writeVarInt(value);
    }

    private static Integer readInt(FriendlyByteBuf buf) {
        return buf.readBoolean() ? buf.readVarInt() : null;
    }

    private static void writeBoolean(FriendlyByteBuf buf, Boolean value) {
        buf.writeBoolean(value != null);
        if (value != null) buf.writeBoolean(value);
    }

    private static Boolean readBoolean(FriendlyByteBuf buf) {
        return buf.readBoolean() ? buf.readBoolean() : null;
    }

    private static void writeSetDelta(FriendlyByteBuf buf, PlayerStats.SetDelta d) {
        buf.writeBoolean(d != null);
        if (d == null) return;
        buf.writeVarInt(d.added.size());
        for (String s : d.added) buf.writeUtf(s);
        buf.writeVarInt(d.removed.size());
        for (String s : d.removed) buf.writeUtf(s);
    }

    private static PlayerStats.SetDelta readSetDelta(FriendlyByteBuf buf) {
        if (!buf.readBoolean()) return null;
        PlayerStats.SetDelta d = new PlayerStats.SetDelta();
        int addedCount = buf.readVarInt();
        for (int i = 0; i < addedCount; i++) d.added.add(buf.readUtf());
        int removedCount = buf.readVarInt();
        for (int i = 0; i < removedCount; i++) d.removed.add(buf.readUtf());
        return d;
    }
}
