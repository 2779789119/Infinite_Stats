package com.infinitestats.world;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * 私人维度的设置项，保存在主世界的 {@code data/infinitestats_private_settings.dat} 里，跟着存档走。
 *
 * <p>私人维度本身是「一个维度、每人一块区域」，所以这些规则天生是<b>维度级</b>的：
 * 谁改都对整个私人维度生效（单人存档里就等于「只影响自己」）。
 * 界面上的说明文字也这么写，避免多人服误解。</p>
 *
 * <p>读取走 {@link #get(MinecraftServer)}：静态缓存一份，避免每个 tick 都去翻 DataStorage；
 * 服务器停止时由事件层调 {@link #clear()} 清掉。</p>
 */
public final class PrivateDimensionSettings extends SavedData {

    private static final String DATA_NAME = "infinitestats_private_settings";

    /** 当前服务器用的那一份（换存档 / 重启时重新取）。 */
    private static PrivateDimensionSettings instance;

    /** 这份数据属于哪个服务器实例 —— 只用于判断缓存是否还有效，不参与序列化。 */
    private MinecraftServer owner;

    private boolean monsterSpawning = true;
    private boolean creatureSpawning = true;
    private boolean fixedTime = false;
    private int fixedTimeValue = 6000;
    private int weatherMode = PrivateDimensionState.WEATHER_FOLLOW;
    private boolean allowExplosion = true;
    private boolean explosionBreaksBlocks = true;
    private boolean fireSpread = true;
    private boolean hunger = true;
    private boolean allowFlight = true;
    private boolean forceLoading = true;

    public PrivateDimensionSettings() {
    }

    public PrivateDimensionSettings(CompoundTag tag) {
        this.monsterSpawning = readBool(tag, "monsterSpawning", true);
        this.creatureSpawning = readBool(tag, "creatureSpawning", true);
        this.fixedTime = readBool(tag, "fixedTime", false);
        this.fixedTimeValue = PrivateDimensionState.clampTime(tag.getInt("fixedTimeValue"));
        this.weatherMode = PrivateDimensionState.clampWeather(tag.getInt("weatherMode"));
        this.allowExplosion = readBool(tag, "allowExplosion", true);
        this.explosionBreaksBlocks = readBool(tag, "explosionBreaksBlocks", true);
        this.fireSpread = readBool(tag, "fireSpread", true);
        this.hunger = readBool(tag, "hunger", true);
        this.allowFlight = readBool(tag, "allowFlight", true);
        this.forceLoading = readBool(tag, "forceLoading", true);
    }

    /** 取得当前服务器的那一份（第一次访问时从存档读并同步到 {@link PrivateDimensionState}）。 */
    public static PrivateDimensionSettings get(MinecraftServer server) {
        if (server == null) return null;
        if (instance == null || instance.owner != server) {
            instance = server.overworld().getDataStorage().computeIfAbsent(
                    new SavedData.Factory<>(PrivateDimensionSettings::new,
                            (tag, provider) -> new PrivateDimensionSettings(tag)),
                    DATA_NAME);
            instance.owner = server;
            instance.applyToState();
        }
        return instance;
    }

    /** 服务器停止 / 换存档：丢掉缓存并把生效值恢复默认。 */
    public static void clear() {
        instance = null;
        PrivateDimensionState.reset();
    }

    private static boolean readBool(CompoundTag tag, String key, boolean fallback) {
        return tag.contains(key) ? tag.getBoolean(key) : fallback;
    }

    /** 把这份设置写进全局生效状态。 */
    public void applyToState() {
        PrivateDimensionState.apply(monsterSpawning, creatureSpawning,
                fixedTime, fixedTimeValue, weatherMode,
                allowExplosion, explosionBreaksBlocks, fireSpread, hunger,
                allowFlight, forceLoading);
    }

    /**
     * 用客户端提交的一整份设置覆盖（服务端校验并夹紧取值后保存）。
     * 返回 true 表示确实有变化（需要广播）。
     */
    public boolean update(boolean monster, boolean creature,
                          boolean fixedTimeOn, int fixedTimeValue, int weather,
                          boolean explosion, boolean breaksBlocks,
                          boolean fire, boolean hungerOn,
                          boolean flight, boolean forceLoad) {
        int time = PrivateDimensionState.clampTime(fixedTimeValue);
        int weatherModeValue = PrivateDimensionState.clampWeather(weather);
        boolean changed = monster != monsterSpawning
                || creature != creatureSpawning
                || fixedTimeOn != fixedTime
                || time != this.fixedTimeValue
                || weatherModeValue != weatherMode
                || explosion != allowExplosion
                || breaksBlocks != explosionBreaksBlocks
                || fire != fireSpread
                || hungerOn != hunger
                || flight != allowFlight
                || forceLoad != forceLoading;
        if (!changed) return false;

        this.monsterSpawning = monster;
        this.creatureSpawning = creature;
        this.fixedTime = fixedTimeOn;
        this.fixedTimeValue = time;
        this.weatherMode = weatherModeValue;
        this.allowExplosion = explosion;
        this.explosionBreaksBlocks = breaksBlocks;
        this.fireSpread = fire;
        this.hunger = hungerOn;
        this.allowFlight = flight;
        this.forceLoading = forceLoad;
        setDirty();
        applyToState();
        return true;
    }

    // ======================== getter（界面 / 包回读用） ========================

    public boolean monsterSpawning() {
        return monsterSpawning;
    }

    public boolean creatureSpawning() {
        return creatureSpawning;
    }

    public boolean fixedTime() {
        return fixedTime;
    }

    public int fixedTimeValue() {
        return fixedTimeValue;
    }

    public int weatherMode() {
        return weatherMode;
    }

    public boolean allowExplosion() {
        return allowExplosion;
    }

    public boolean explosionBreaksBlocks() {
        return explosionBreaksBlocks;
    }

    public boolean fireSpread() {
        return fireSpread;
    }

    public boolean hunger() {
        return hunger;
    }

    public boolean allowFlight() {
        return allowFlight;
    }

    public boolean forceLoading() {
        return forceLoading;
    }

    @Override
    public CompoundTag save(CompoundTag tag, net.minecraft.core.HolderLookup.Provider provider) {
        tag.putBoolean("monsterSpawning", monsterSpawning);
        tag.putBoolean("creatureSpawning", creatureSpawning);
        tag.putBoolean("fixedTime", fixedTime);
        tag.putInt("fixedTimeValue", fixedTimeValue);
        tag.putInt("weatherMode", weatherMode);
        tag.putBoolean("allowExplosion", allowExplosion);
        tag.putBoolean("explosionBreaksBlocks", explosionBreaksBlocks);
        tag.putBoolean("fireSpread", fireSpread);
        tag.putBoolean("hunger", hunger);
        tag.putBoolean("allowFlight", allowFlight);
        tag.putBoolean("forceLoading", forceLoading);
        return tag;
    }
}
