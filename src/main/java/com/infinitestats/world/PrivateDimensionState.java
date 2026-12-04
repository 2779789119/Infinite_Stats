package com.infinitestats.world;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

/**
 * 私人维度「当前生效」的规则开关 —— 服务端与客户端共用同一份静态值。
 *
 * <p>服务端由 {@link PrivateDimensionSettings}（世界存档里的 SavedData）在加载 / 修改时写入；
 * 客户端由 {@code SyncPrivateDimensionSettingsPacket} 写入。单人游戏里两端是同一个 JVM，
 * 共用这些静态值天然同步，多人时靠那个包对齐。</p>
 *
 * <p>所有字段都是 {@code volatile}：服务端主线程写、客户端渲染线程读，
 * 而 Mixin 的注入点（{@link Level#getDayTime()} 之类）是在渲染 / tick 热路径里被高频调用的，
 * 所以这里刻意只放基本类型 + 一个「是否私人维度」的快速判定，不做任何分配。</p>
 */
public final class PrivateDimensionState {

    /** 天气：跟随主世界。 */
    public static final int WEATHER_FOLLOW = 0;
    /** 天气：永远晴天。 */
    public static final int WEATHER_CLEAR = 1;
    /** 天气：永远下雨。 */
    public static final int WEATHER_RAIN = 2;
    /** 天气：永远雷暴（下雨 + 闪电）。 */
    public static final int WEATHER_THUNDER = 3;

    /** 是否允许敌对生物生成。 */
    public static volatile boolean monsterSpawning = true;
    /** 是否允许被动生物（动物 / 水生生物等）生成。 */
    public static volatile boolean creatureSpawning = true;
    /** 是否固定时间。 */
    public static volatile boolean fixedTime = false;
    /** 固定时间用的时间值（0~23999 tick，0 = 游戏内 06:00）。 */
    public static volatile long fixedDayTime = 6000L;
    /** 天气模式，见上面的常量。 */
    public static volatile int weatherMode = WEATHER_FOLLOW;
    /** 是否允许爆炸。 */
    public static volatile boolean allowExplosion = true;
    /** 爆炸是否破坏方块。 */
    public static volatile boolean explosionBreaksBlocks = true;
    /** 是否允许火焰蔓延。 */
    public static volatile boolean fireSpread = true;
    /** 是否正常消耗饥饿。 */
    public static volatile boolean hunger = true;
    /** 是否允许在私人维度里飞行。 */
    public static volatile boolean allowFlight = true;
    /** 是否把私人维度里玩家锚点周围的区块强加载。 */
    public static volatile boolean forceLoading = true;
    /**
     * 禁止生成表：这些实体 ID 不会在私人维度里生成。
     * <p>
     * 空集合时生成检查完全不做字符串拼接，等于零开销；界面与存档都按 ID 字符串保存，
     * 解析 / 校验只发生在写入时，热路径只做一次 {@code contains}。
     */
    public static volatile Set<String> bannedSpawns = Set.of();

    /** 黑名单条目上限：足够列出整个整合包的生物，又不至于让同步包无限大。 */
    public static final int MAX_BANNED_SPAWNS = 1024;

    private PrivateDimensionState() {}

    /** 一次性写入全部规则（服务端 SavedData 与客户端同步包共用）。 */
    public static void apply(boolean monster, boolean creature,
                             boolean fixedTimeOn, int fixedTimeValue, int weather,
                             boolean explosion, boolean breaksBlocks,
                             boolean fire, boolean hungerOn,
                             boolean flight, boolean forceLoad,
                             Collection<String> bannedSpawnsIn) {
        monsterSpawning = monster;
        creatureSpawning = creature;
        fixedTime = fixedTimeOn;
        fixedDayTime = clampTime(fixedTimeValue);
        weatherMode = clampWeather(weather);
        allowExplosion = explosion;
        explosionBreaksBlocks = breaksBlocks;
        fireSpread = fire;
        hunger = hungerOn;
        allowFlight = flight;
        forceLoading = forceLoad;
        bannedSpawns = sanitizeBanned(bannedSpawnsIn);
    }

    /** 断开世界 / 换存档时恢复默认，避免把上一个存档的规则带到下一个。 */
    public static void reset() {
        apply(true, true, false, 6000, WEATHER_FOLLOW, true, true, true, true, true, true, Set.of());
    }

    /**
     * 清理客户端 / 存档送来的黑名单：丢掉无法解析的 ID、超长 ID，并限制总条数。
     * 只保留合法 {@link ResourceLocation}，避免服务端拿脏数据反复比字符串。
     */
    public static Set<String> sanitizeBanned(Collection<String> raw) {
        if (raw == null || raw.isEmpty()) return Set.of();
        Set<String> out = new HashSet<>(Math.min(raw.size(), MAX_BANNED_SPAWNS));
        for (String id : raw) {
            if (out.size() >= MAX_BANNED_SPAWNS) break;
            if (id == null) continue;
            String trimmed = id.trim();
            if (trimmed.isEmpty() || trimmed.length() > 128) continue;
            if (ResourceLocation.tryParse(trimmed) == null) continue;
            out.add(trimmed);
        }
        return out.isEmpty() ? Set.of() : Set.copyOf(out);
    }

    /** 这个实体是否被禁止在私人维度生成（热路径：空表时只判断一次集合是否为空）。 */
    public static boolean isSpawnBanned(ResourceLocation id) {
        return id != null && !bannedSpawns.isEmpty() && bannedSpawns.contains(id.toString());
    }

    public static int clampTime(int value) {
        return Math.max(0, Math.min(23999, value));
    }

    public static int clampWeather(int value) {
        return Math.max(0, Math.min(3, value));
    }

    /** 这个 Level 是不是本模组的私人维度（两种地形都算）。 */
    public static boolean isPrivateLevel(Level level) {
        return level != null && PrivateDimensionManager.isPrivateKey(level.dimension());
    }

    /**
     * 服务端逻辑是否需要「因为设置被改过而额外判断」。
     * 全部保持默认时，事件 / Mixin 可以直接跳过，避免给主世界平白加开销。
     */
    public static boolean rulesChanged() {
        return !monsterSpawning || !creatureSpawning || !allowExplosion
                || !explosionBreaksBlocks || !fireSpread || !hunger
                || !bannedSpawns.isEmpty();
    }
}
