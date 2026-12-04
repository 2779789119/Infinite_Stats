package com.infinitestats.network;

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
 * 同步数据包 - 使用基于ID的编码以支持动态属性
 * 使用紧凑的二进制格式减少网络流量
 */
public final class SyncStatsPacket {

    // 快照数据
    private long level;
    private long experience;
    private long availablePoints;
    private long lastReviveTime;
    private long reviveInvulnUntilTick;
    private Map<String, Long> allocatedPoints;
    private boolean buffUseBlacklist;
    private Set<String> buffBlacklist;
    private Set<String> buffWhitelist;
    private boolean protectAcrossDeath;
    private Map<String, Waypoint> waypoints;
    private Set<String> favorites;
    private Map<String, List<String>> networkPriorities;
    private boolean autoDepositUseWhitelist;
    private Set<String> autoDepositBlacklist;
    private Set<String> autoDepositWhitelist;
    private Set<String> disabledStats;
    private Set<String> attackEffects;
    private boolean attackEffectsSelf;
    private int attackEffectDuration;
    private int attackEffectAmplifier;

    /**
     * 从快照创建
     */
    public SyncStatsPacket(PlayerStats.StatsSnapshot snapshot) {
        this.level = snapshot.level;
        this.experience = snapshot.experience;
        this.availablePoints = snapshot.availablePoints;
        this.lastReviveTime = snapshot.lastReviveTime;
        this.reviveInvulnUntilTick = snapshot.reviveInvulnUntilTick;
        this.allocatedPoints = snapshot.allocatedPoints;
        this.buffUseBlacklist = snapshot.buffUseBlacklist;
        this.buffBlacklist = snapshot.buffBlacklist;
        this.buffWhitelist = snapshot.buffWhitelist;
        this.protectAcrossDeath = snapshot.protectAcrossDeath;
        this.waypoints = snapshot.waypoints;
        this.favorites = snapshot.favorites;
        this.networkPriorities = snapshot.networkPriorities;
        this.autoDepositUseWhitelist = snapshot.autoDepositUseWhitelist;
        this.autoDepositBlacklist = snapshot.autoDepositBlacklist;
        this.autoDepositWhitelist = snapshot.autoDepositWhitelist;
        this.disabledStats = snapshot.disabledStats;
        this.attackEffects = snapshot.attackEffects;
        this.attackEffectsSelf = snapshot.attackEffectsSelf;
        this.attackEffectDuration = snapshot.attackEffectDuration;
        this.attackEffectAmplifier = snapshot.attackEffectAmplifier;
    }

    /**
     * 从缓冲区解码
     */
    public SyncStatsPacket(FriendlyByteBuf buf) {
        this.level = buf.readVarLong();
        this.experience = buf.readVarLong();
        this.availablePoints = buf.readVarLong();
        this.lastReviveTime = buf.readVarLong();
        this.reviveInvulnUntilTick = buf.readVarLong();
        
        // 读取属性点数Map
        int count = buf.readVarInt();
        this.allocatedPoints = new HashMap<>();
        
        for (int i = 0; i < count; i++) {
            String statId = buf.readUtf();
            long points = buf.readVarLong();
            allocatedPoints.put(statId, points);
        }

        // 读取 buff 过滤名单（黑 / 白各自一份）
        this.buffUseBlacklist = buf.readBoolean();
        this.buffBlacklist = new HashSet<>();
        int buffBlackCount = buf.readVarInt();
        for (int i = 0; i < buffBlackCount; i++) buffBlacklist.add(buf.readUtf());
        this.buffWhitelist = new HashSet<>();
        int buffWhiteCount = buf.readVarInt();
        for (int i = 0; i < buffWhiteCount; i++) buffWhitelist.add(buf.readUtf());
        this.protectAcrossDeath = buf.readBoolean();

        // 读取传送点
        int wpCount = buf.readVarInt();
        this.waypoints = new HashMap<>();
        for (int i = 0; i < wpCount; i++) {
            String name = buf.readUtf();
            String dimension = buf.readUtf();
            double x = buf.readDouble();
            double y = buf.readDouble();
            double z = buf.readDouble();
            float yaw = buf.readFloat();
            float pitch = buf.readFloat();
            waypoints.put(name, new Waypoint(dimension, x, y, z, yaw, pitch));
        }
        favorites = new HashSet<>();
        int favoriteCount = buf.readVarInt();
        for (int i = 0; i < favoriteCount; i++) favorites.add(buf.readUtf());

        // 读取各功能的存储优先级（作用域 → 存储键列表）
        int scopeCount = buf.readVarInt();
        this.networkPriorities = new HashMap<>();
        for (int i = 0; i < scopeCount; i++) {
            String scope = buf.readUtf();
            int keyCount = buf.readVarInt();
            List<String> keys = new ArrayList<>();
            for (int k = 0; k < keyCount; k++) keys.add(buf.readUtf());
            networkPriorities.put(scope, keys);
        }

        // 读取自动入库过滤名单（黑 / 白各自一份）
        this.autoDepositUseWhitelist = buf.readBoolean();
        this.autoDepositBlacklist = new HashSet<>();
        int depositBlackCount = buf.readVarInt();
        for (int i = 0; i < depositBlackCount; i++) autoDepositBlacklist.add(buf.readUtf());
        this.autoDepositWhitelist = new HashSet<>();
        int depositWhiteCount = buf.readVarInt();
        for (int i = 0; i < depositWhiteCount; i++) autoDepositWhitelist.add(buf.readUtf());

        // 读取「功能开关」中已关闭的属性
        int disabledCount = buf.readVarInt();
        this.disabledStats = new HashSet<>();
        for (int i = 0; i < disabledCount; i++) disabledStats.add(buf.readUtf());

        // 读取攻击附带效果
        this.attackEffects = new HashSet<>();
        int attackEffectCount = buf.readVarInt();
        for (int i = 0; i < attackEffectCount; i++) attackEffects.add(buf.readUtf());
        this.attackEffectsSelf = buf.readBoolean();
        this.attackEffectDuration = buf.readVarInt();
        this.attackEffectAmplifier = buf.readVarInt();
    }

    /**
     * 编码到缓冲区
     */
    public static void encode(SyncStatsPacket msg, FriendlyByteBuf buf) {
        buf.writeVarLong(msg.level);
        buf.writeVarLong(msg.experience);
        buf.writeVarLong(msg.availablePoints);
        buf.writeVarLong(msg.lastReviveTime);
        buf.writeVarLong(msg.reviveInvulnUntilTick);

        // 写入非零属性数量
        buf.writeVarInt(msg.allocatedPoints.size());

        // 写入每个属性ID和点数
        for (Map.Entry<String, Long> entry : msg.allocatedPoints.entrySet()) {
            buf.writeUtf(entry.getKey());
            buf.writeVarLong(entry.getValue());
        }

        // 写入 buff 过滤名单（黑 / 白各自一份）
        buf.writeBoolean(msg.buffUseBlacklist);
        Set<String> buffBlack = msg.buffBlacklist != null ? msg.buffBlacklist : Set.of();
        buf.writeVarInt(buffBlack.size());
        for (String effectId : buffBlack) buf.writeUtf(effectId);
        Set<String> buffWhite = msg.buffWhitelist != null ? msg.buffWhitelist : Set.of();
        buf.writeVarInt(buffWhite.size());
        for (String effectId : buffWhite) buf.writeUtf(effectId);
        buf.writeBoolean(msg.protectAcrossDeath);

        // 写入传送点
        buf.writeVarInt(msg.waypoints.size());
        for (Map.Entry<String, Waypoint> entry : msg.waypoints.entrySet()) {
            buf.writeUtf(entry.getKey());
            Waypoint wp = entry.getValue();
            buf.writeUtf(wp.dimension);
            buf.writeDouble(wp.x);
            buf.writeDouble(wp.y);
            buf.writeDouble(wp.z);
            buf.writeFloat(wp.yaw);
            buf.writeFloat(wp.pitch);
        }
        buf.writeVarInt(msg.favorites.size());
        for (String id : msg.favorites) buf.writeUtf(id);

        // 写入各功能的存储优先级（作用域 → 存储键列表）
        Map<String, List<String>> priorities =
                msg.networkPriorities != null ? msg.networkPriorities : Map.of();
        buf.writeVarInt(priorities.size());
        for (Map.Entry<String, List<String>> entry : priorities.entrySet()) {
            buf.writeUtf(entry.getKey());
            List<String> keys = entry.getValue() != null ? entry.getValue() : List.of();
            buf.writeVarInt(keys.size());
            for (String key : keys) buf.writeUtf(key);
        }

        // 写入自动入库过滤名单（黑 / 白各自一份）
        buf.writeBoolean(msg.autoDepositUseWhitelist);
        Set<String> depositBlack = msg.autoDepositBlacklist != null ? msg.autoDepositBlacklist : Set.of();
        buf.writeVarInt(depositBlack.size());
        for (String id : depositBlack) buf.writeUtf(id);
        Set<String> depositWhite = msg.autoDepositWhitelist != null ? msg.autoDepositWhitelist : Set.of();
        buf.writeVarInt(depositWhite.size());
        for (String id : depositWhite) buf.writeUtf(id);

        // 写入「功能开关」中已关闭的属性
        Set<String> disabled = msg.disabledStats != null ? msg.disabledStats : Set.of();
        buf.writeVarInt(disabled.size());
        for (String id : disabled) buf.writeUtf(id);

        // 写入攻击附带效果
        Set<String> attack = msg.attackEffects != null ? msg.attackEffects : Set.of();
        buf.writeVarInt(attack.size());
        for (String id : attack) buf.writeUtf(id);
        buf.writeBoolean(msg.attackEffectsSelf);
        buf.writeVarInt(msg.attackEffectDuration);
        buf.writeVarInt(msg.attackEffectAmplifier);
    }

    /**
     * 解码
     */
    public static SyncStatsPacket decode(FriendlyByteBuf buf) {
        return new SyncStatsPacket(buf);
    }

    /**
     * 处理（客户端）
     */
    public static void handle(SyncStatsPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            var player = Minecraft.getInstance().player;
            if (player == null) return;

            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                PlayerStats.StatsSnapshot snapshot = new PlayerStats.StatsSnapshot(
                        msg.level,
                        msg.experience,
                        msg.availablePoints,
                        msg.lastReviveTime,
                        -1,
                        msg.allocatedPoints,
                        msg.buffUseBlacklist,
                        msg.buffBlacklist,
                        msg.buffWhitelist,
                        msg.protectAcrossDeath,
                        msg.waypoints,
                        msg.reviveInvulnUntilTick,
                        msg.favorites,
                        msg.networkPriorities,
                        msg.autoDepositUseWhitelist,
                        msg.autoDepositBlacklist,
                        msg.autoDepositWhitelist,
                        msg.disabledStats,
                        msg.attackEffects,
                        msg.attackEffectsSelf,
                        msg.attackEffectDuration,
                        msg.attackEffectAmplifier
                );
                stats.restoreFromSnapshot(snapshot);
            });
        });
        ctx.get().setPacketHandled(true);
    }

    /**
     * 获取快照数据
     */
    public PlayerStats.StatsSnapshot getSnapshot() {
        return new PlayerStats.StatsSnapshot(
                level, experience, availablePoints,
                lastReviveTime,
                -1,
                allocatedPoints,
                buffUseBlacklist,
                buffBlacklist,
                buffWhitelist,
                protectAcrossDeath,
                waypoints,
                reviveInvulnUntilTick,
                favorites,
                networkPriorities,
                autoDepositUseWhitelist,
                autoDepositBlacklist,
                autoDepositWhitelist,
                disabledStats,
                attackEffects,
                attackEffectsSelf,
                attackEffectDuration,
                attackEffectAmplifier
        );
    }
}