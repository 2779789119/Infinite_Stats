package com.infinitestats.handler;

import com.infinitestats.util.diag.Diag;
import com.infinitestats.util.diag.Outcome;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;

import java.util.function.Supplier;

/**
 * 禁疗（Heal Ban）—— 真实伤害的独立附带功能。
 * <p>
 * 被真实伤害命中的目标在持续时间内：
 * <ul>
 *   <li>治疗（{@code heal} / {@code LivingHealEvent}，含药水、自然回血、其它模组的治疗）被拦截；</li>
 *   <li>直接加血 / 增血（{@code setHealth} 把血量上调）被拦截，下调（扣血 / 死亡）照常放行。</li>
 * </ul>
 * 本模组自身的一切回血 / 吸血 / 复活 / 无敌回满 / 零血兜底通过 {@link #runBypassed} 放过。
 * <p>
 * 状态存放在目标实体的持久数据里（到期 tick = 服务端游戏时间），不依赖额外的药水效果注册。
 */
public final class BanHealingHandler {

    private static final String UNTIL_KEY = "infinitestats_ban_heal_until";
    private static final String LEVEL_KEY = "infinitestats_ban_heal_level";
    /** 禁疗期间的血量对账基线（上次确认过的血量），用于兜底绕过 setHealth 的加血。 */
    private static final String LAST_HEALTH_KEY = "infinitestats_ban_heal_last_hp";

    /** 本模组内部回血的放行深度标记（仅服务端线程使用）。 */
    private static final ThreadLocal<Integer> BYPASS_DEPTH = ThreadLocal.withInitial(() -> 0);

    private BanHealingHandler() {}

    /** 当前调用是否处于「本模组自我保护」上下文中。 */
    public static boolean bypassed() {
        return BYPASS_DEPTH.get() > 0;
    }

    /** 在放行上下文中执行本模组的回血 / 加血调用（禁疗不拦截）。 */
    public static void runBypassed(Runnable action) {
        int depth = BYPASS_DEPTH.get();
        BYPASS_DEPTH.set(depth + 1);
        try {
            action.run();
        } finally {
            if (depth == 0) BYPASS_DEPTH.remove();
            else BYPASS_DEPTH.set(depth);
        }
    }

    public static <T> T supplyBypassed(Supplier<T> action) {
        int depth = BYPASS_DEPTH.get();
        BYPASS_DEPTH.set(depth + 1);
        try {
            return action.get();
        } finally {
            if (depth == 0) BYPASS_DEPTH.remove();
            else BYPASS_DEPTH.set(depth);
        }
    }

    /** 本模组自身直接设置血量（不被禁疗拦截）。 */
    public static void setHealthBypassed(LivingEntity target, float health) {
        runBypassed(() -> target.setHealth(health));
    }

    /** 本模组自身治疗（不被禁疗拦截）。 */
    public static void healBypassed(LivingEntity target, float amount) {
        runBypassed(() -> target.heal(amount));
    }

    /**
     * 对目标施加禁疗。
     *
     * @param durationSeconds 持续时间（秒）
     * @param level           等级（记录用）
     */
    public static void applyBan(LivingEntity target, double durationSeconds, int level) {
        if (target == null || durationSeconds <= 0) return;
        if (!(target.level() instanceof ServerLevel levelRef)) return;
        try {
            long durationTicks = Math.max(1L, (long) Math.ceil(durationSeconds * 20.0));
            long until = levelRef.getGameTime() + durationTicks;
            CompoundTag tag = target.getPersistentData();
            tag.putLong(UNTIL_KEY, until);
            tag.putInt(LEVEL_KEY, Math.max(1, level));
            tag.putFloat(LAST_HEALTH_KEY, target.getHealth());

            Diag.Trace trace = Diag.trace("ban_healing", target.getName().getString(), "apply");
            if (!trace.isNoop()) {
                trace.step("duration", true, "seconds=" + durationSeconds + " ticks=" + durationTicks)
                        .step("level", true, "level=" + level)
                        .commit(Outcome.PASS);
            }
        } catch (Throwable ignored) {
            // 禁疗失败不能影响真伤结算
        }
    }

    /** 清除目标的禁疗状态（死亡 / 重生时调用）。 */
    public static void clearBan(LivingEntity target) {
        if (target == null) return;
        CompoundTag tag = target.getPersistentData();
        if (tag.contains(UNTIL_KEY)) {
            tag.remove(UNTIL_KEY);
            tag.remove(LEVEL_KEY);
            tag.remove(LAST_HEALTH_KEY);
        }
    }

    /**
     * 每 tick 血量对账：兜底「绕过 setHealth 的加血」（直接写同步数据 / 反射写字段）。
     * <p>
     * 正常治疗走 {@code heal} → {@code LivingHealEvent} 与 {@code setHealth} 已被拦截，
     * 这里只处理剩下的实现：禁疗期间血量比上次基线高，就写回基线。
     * 非禁疗目标在第一行快速返回，不产生额外分配。
     */
    public static void guardHealthGain(LivingEntity target) {
        if (target == null || bypassed()) return;
        if (!(target.level() instanceof ServerLevel levelRef)) return;
        CompoundTag tag = target.getPersistentData();
        long until = tag.getLong(UNTIL_KEY);
        if (until <= 0L) return;
        if (levelRef.getGameTime() >= until) {
            tag.remove(UNTIL_KEY);
            tag.remove(LEVEL_KEY);
            tag.remove(LAST_HEALTH_KEY);
            return;
        }
        if (target.isRemoved() || target.isDeadOrDying()) return;
        float now = target.getHealth();
        if (!Float.isFinite(now)) return;
        if (!tag.contains(LAST_HEALTH_KEY)) {
            tag.putFloat(LAST_HEALTH_KEY, now);
            return;
        }
        float last = tag.getFloat(LAST_HEALTH_KEY);
        if (now > last + 1.0E-4f) {
            // 直接写同步数据 / 反射加血：setHealth 下调放行，被覆盖时再走底层写入兜底
            target.setHealth(last);
            if (target.getHealth() > last + 1.0E-4f) {
                target.getEntityData().set(
                        com.infinitestats.mixin.LivingEntityAccessor.infinitestats$healthAccessor(), last);
                if (target.getHealth() > last + 1.0E-4f) {
                    com.infinitestats.util.HealthWriteBypass.tryWrite(target, last);
                }
            }
            now = target.getHealth();
            Diag.Trace trace = Diag.trace("ban_healing", target.getName().getString(), "tick_guard");
            if (!trace.isNoop()) {
                trace.step("banned", true, "level=" + getBanLevel(target))
                        .step("health_gain", Outcome.DENY, "hp=" + last + "->" + now)
                        .commit(Outcome.DENY, "heal_blocked");
            }
        }
        tag.putFloat(LAST_HEALTH_KEY, now);
    }

    /** 目标当前是否处于禁疗状态（仅服务端判定；客户端不拦截）。 */
    public static boolean isBanned(LivingEntity target) {
        if (target == null) return false;
        if (!(target.level() instanceof ServerLevel levelRef)) return false;
        CompoundTag tag = target.getPersistentData();
        long until = tag.getLong(UNTIL_KEY);
        if (until <= 0L) return false;
        if (levelRef.getGameTime() >= until) {
            tag.remove(UNTIL_KEY);
            tag.remove(LEVEL_KEY);
            return false;
        }
        return true;
    }

    public static int getBanLevel(LivingEntity target) {
        if (target == null) return 0;
        return target.getPersistentData().getInt(LEVEL_KEY);
    }

    /**
     * 拦截判定：把血量上调到 {@code newHealth} 是否应被禁疗挡下。
     * <p>
     * 只拦「上调」：扣血、致死写 0 一律放行。
     */
    public static boolean shouldBlockHealthGain(LivingEntity target, float newHealth) {
        if (bypassed()) return false;
        try {
            if (newHealth <= target.getHealth() + 1.0E-4f) return false;
            if (!isBanned(target)) return false;
            Diag.Trace trace = Diag.trace("ban_healing", target.getName().getString(), "setHealth");
            if (!trace.isNoop()) {
                trace.step("banned", true, "level=" + getBanLevel(target))
                        .step("health_gain", Outcome.DENY,
                                "hp=" + target.getHealth() + "->" + newHealth)
                        .commit(Outcome.DENY, "heal_blocked");
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 同步血量写入侧拦截：禁疗期间直接拒绝绕过 {@code setHealth} 的「血量上调同步写入」
     * （直接写同步数据 / 反射写字段等），不再只靠 tick 对账。
     * <p>
     * 以 {@link #LAST_HEALTH_KEY} 基线为准：高于基线才算加血；扣血、以及本模组
     * 「写回基线」的修复写入都不会被挡。
     */
    public static boolean shouldBlockSyncedHealthGain(LivingEntity target, float newHealth) {
        if (target == null || bypassed()) return false;
        try {
            if (!Float.isFinite(newHealth)) return false;
            if (!isBanned(target)) return false;
            CompoundTag tag = target.getPersistentData();
            float baseline = tag.contains(LAST_HEALTH_KEY) ? tag.getFloat(LAST_HEALTH_KEY) : target.getHealth();
            if (newHealth <= baseline + 1.0E-4f) return false;
            Diag.Trace trace = Diag.trace("ban_healing", target.getName().getString(), "synced_write");
            if (!trace.isNoop()) {
                trace.step("banned", true, "level=" + getBanLevel(target))
                        .step("health_gain", Outcome.DENY,
                                "hp=" + baseline + "->" + newHealth)
                        .commit(Outcome.DENY, "heal_blocked");
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 治疗入口（LivingHealEvent）拦截判定：返回 true 表示这次治疗应被清零。 */
    public static boolean shouldBlockHeal(LivingEntity target, float amount) {
        if (bypassed()) return false;
        try {
            if (!isBanned(target)) return false;
            if (amount <= 0 || target.getHealth() >= target.getMaxHealth()) return false;
            Diag.Trace trace = Diag.trace("ban_healing", target.getName().getString(), "heal");
            if (!trace.isNoop()) {
                trace.step("banned", true, "level=" + getBanLevel(target))
                        .step("heal", Outcome.DENY, "amount=" + amount + " hp=" + target.getHealth())
                        .commit(Outcome.DENY, "heal_blocked");
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
