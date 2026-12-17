package com.infinitestats.util.diag;

import com.infinitestats.InfiniteStats;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 受击链路黑盒诊断：只记录、不干预。
 * <p>
 * 用来回答「目标为什么没有正常掉血」：
 * <ul>
 *   <li>{@code [InfiniteStats][HitDiag] event=...}：三类伤害事件进入/离开时的伤害值与被取消状态，
 *       用于发现「某个模组在事件链中间把伤害改小/取消」；</li>
 *   <li>{@code [InfiniteStats][HitDiag] hurt ...}：进入目标 {@code LivingEntity#hurt} 时的请求量
 *       与返回后的实际血量变化；目标类自己重写了 {@code hurt} 时会额外带调用栈，便于判断限伤是否
 *       写在目标自己的受击入口里；</li>
 *   <li>{@code [InfiniteStats][HitDiag] trueDamage ...}：本模组真伤多层写血（setHealth / 同步数据 /
 *       反射）的每一步结果与写入前后血量；</li>
 *   <li>{@code [InfiniteStats][HitDiag] healthRepinned ...}：写入后的下一 tick 血量又被拉高时记录，
 *       并附带这段时间内对目标调用 {@code setHealth} 的调用栈，用于定位「把血钉回去」的代码。</li>
 * </ul>
 * 默认关闭，只输出「有异常」的样本并按目标限流；{@code -Dinfinitestats.hitDiag=true}
 * 开启异常样本，{@code -Dinfinitestats.debugHit=true} 会把每次伤害都打印出来。
 */
@Mod.EventBusSubscriber(modid = InfiniteStats.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class HitDiag {

    private static final boolean VERBOSE = Boolean.getBoolean("infinitestats.debugHit");
    private static final boolean ENABLED = VERBOSE || Boolean.getBoolean("infinitestats.hitDiag");

    private static final long EVENT_INTERVAL_MS = 500L;
    private static final long HURT_INTERVAL_MS = 1000L;
    private static final long TRUE_DAMAGE_INTERVAL_MS = 400L;
    private static final long WATCH_MS = 1500L;

    private static final Map<String, Long> LAST_LOG = new ConcurrentHashMap<>();

    private HitDiag() {}

    private static boolean shouldLog(String key, long intervalMs) {
        if (!ENABLED && !VERBOSE) return false;
        if (VERBOSE) return true;
        long now = System.currentTimeMillis();
        Long prev = LAST_LOG.get(key);
        if (prev != null && now - prev < intervalMs) return false;
        LAST_LOG.put(key, now);
        if (LAST_LOG.size() > 2048) LAST_LOG.clear();
        return true;
    }

    private static String targetInfo(LivingEntity target) {
        if (target == null) return "null";
        String name;
        try {
            name = target.getName().getString();
        } catch (Throwable ignored) {
            name = "?";
        }
        return target.getClass().getName() + "(" + name + ")#" + target.getId()
                + " hp=" + trim(target.getHealth()) + "/" + trim(target.getMaxHealth());
    }

    private static String trim(float value) {
        if (Float.isNaN(value) || Float.isInfinite(value)) return String.valueOf(value);
        return String.format("%.3f", value);
    }

    private static String sourceInfo(DamageSource source) {
        if (source == null) return "null";
        String msg;
        try {
            msg = source.getMsgId();
        } catch (Throwable ignored) {
            msg = "?";
        }
        return msg + "(" + source.getClass().getSimpleName() + ")";
    }

    // =====================================================================
    // 1. 三类伤害事件：进入(HIGHEST) vs 离开(LOWEST) 对比
    // =====================================================================

    private static final class EventEntry {
        final float amount;
        final boolean canceled;

        EventEntry(float amount, boolean canceled) {
            this.amount = amount;
            this.canceled = canceled;
        }
    }

    private static final ThreadLocal<IdentityHashMap<Object, EventEntry>> EVENT_ENTRIES =
            ThreadLocal.withInitial(IdentityHashMap::new);

    private static void eventEnter(Object event, LivingEntity target, DamageSource source,
                                   float amount, boolean canceled) {
        if (!ENABLED && !VERBOSE) return;
        EVENT_ENTRIES.get().put(event, new EventEntry(amount, canceled));
    }

    private static void eventExit(Object event, String tag, LivingEntity target, DamageSource source,
                                  float amount, boolean canceled) {
        if (!ENABLED && !VERBOSE) return;
        EventEntry entry = EVENT_ENTRIES.get().remove(event);
        if (entry == null) return;
        boolean amountChanged = Math.abs(amount - entry.amount) > 1.0E-4f;
        boolean cancelChanged = canceled != entry.canceled;
        if (!VERBOSE && !amountChanged && !cancelChanged) return;
        if (target == null) return;
        if (target.level() != null && target.level().isClientSide) return;
        String key = "ev:" + tag + ":" + target.getId();
        if (!shouldLog(key, EVENT_INTERVAL_MS)) return;
        StringBuilder sb = new StringBuilder(320);
        sb.append("[InfiniteStats][HitDiag] event=").append(tag)
                .append(" target=").append(targetInfo(target))
                .append(" source=").append(sourceInfo(source))
                .append(" inAmount=").append(trim(entry.amount))
                .append(" outAmount=").append(trim(amount))
                .append(" amountChanged=").append(amountChanged)
                .append(" canceled=").append(entry.canceled).append("->").append(canceled);
        System.out.println(sb);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
    public static void onAttackEnter(LivingAttackEvent event) {
        eventEnter(event, event.getEntity(), event.getSource(), event.getAmount(), event.isCanceled());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onAttackExit(LivingAttackEvent event) {
        eventExit(event, "Attack", event.getEntity(), event.getSource(), event.getAmount(), event.isCanceled());
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
    public static void onHurtEnter(LivingHurtEvent event) {
        eventEnter(event, event.getEntity(), event.getSource(), event.getAmount(), event.isCanceled());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onHurtExit(LivingHurtEvent event) {
        eventExit(event, "Hurt", event.getEntity(), event.getSource(), event.getAmount(), event.isCanceled());
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
    public static void onDamageEnter(LivingDamageEvent event) {
        eventEnter(event, event.getEntity(), event.getSource(), event.getAmount(), event.isCanceled());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onDamageExit(LivingDamageEvent event) {
        eventExit(event, "Damage", event.getEntity(), event.getSource(), event.getAmount(), event.isCanceled());
    }

    // =====================================================================
    // 2. LivingEntity#hurt 入口/返回（由 LivingEntityHurtDiagMixin 调用）
    // =====================================================================

    private static final class HurtEntry {
        final LivingEntity target;
        final DamageSource source;
        final float amount;
        final float healthBefore;
        final float absorptionBefore;
        final int invulnBefore;

        HurtEntry(LivingEntity target, DamageSource source, float amount) {
            this.target = target;
            this.source = source;
            this.amount = amount;
            this.healthBefore = target.getHealth();
            this.absorptionBefore = target.getAbsorptionAmount();
            this.invulnBefore = target.invulnerableTime;
        }
    }

    private static final ThreadLocal<Deque<HurtEntry>> HURT_STACK = ThreadLocal.withInitial(ArrayDeque::new);
    private static final Map<Class<?>, Boolean> CUSTOM_HURT_OVERRIDE = new ConcurrentHashMap<>();

    private static boolean hasCustomHurtOverride(Class<?> cls) {
        return CUSTOM_HURT_OVERRIDE.computeIfAbsent(cls, c -> {
            try {
                for (Class<?> cur = c; cur != null && cur != LivingEntity.class
                        && cur != Object.class; cur = cur.getSuperclass()) {
                    String n = cur.getName();
                    if (n.startsWith("net.minecraft.") || n.startsWith("com.infinitestats.")) continue;
                    for (Method m : cur.getDeclaredMethods()) {
                        if (m.getName().equals("hurt") && m.getParameterCount() == 2
                                && m.getParameterTypes()[0] == DamageSource.class
                                && m.getParameterTypes()[1] == float.class) {
                            return true;
                        }
                    }
                }
            } catch (Throwable ignored) {
                // 反射失败时按无自定义实现处理
            }
            return false;
        });
    }

    public static void onHurtEnter(LivingEntity target, DamageSource source, float amount) {
        if (!ENABLED && !VERBOSE) return;
        if (target == null) return;
        HURT_STACK.get().push(new HurtEntry(target, source, amount));
    }

    public static void onHurtExit(LivingEntity target, DamageSource source, float amount, boolean result) {
        if (!ENABLED && !VERBOSE) return;
        Deque<HurtEntry> stack = HURT_STACK.get();
        if (stack.isEmpty()) return;
        HurtEntry entry = stack.pop();
        if (entry.target != target) return;
        if (target == null) return;
        float healthAfter = target.getHealth();
        float absorptionAfter = target.getAbsorptionAmount();
        float healthDelta = entry.healthBefore - healthAfter;
        float absorbDelta = entry.absorptionBefore - absorptionAfter;
        float effective = healthDelta + absorbDelta;
        boolean customOverride = hasCustomHurtOverride(target.getClass());
        boolean noProgress = effective <= 1.0E-4f && entry.amount > 0.0f;
        boolean heavyReduction = effective >= 0.0f && effective < entry.amount * 0.5f;
        boolean blockedNonVanilla = !result && entry.invulnBefore <= 10;
        if (!VERBOSE && !customOverride && !noProgress && !heavyReduction && !blockedNonVanilla) return;
        String key = "hurt:" + target.getId();
        if (!shouldLog(key, HURT_INTERVAL_MS)) return;
        StringBuilder sb = new StringBuilder(768);
        sb.append("[InfiniteStats][HitDiag] hurt target=").append(targetInfo(target))
                .append(" source=").append(sourceInfo(source))
                .append(" amount=").append(trim(entry.amount))
                .append(" result=").append(result)
                .append(" hp=").append(trim(entry.healthBefore)).append("->").append(trim(healthAfter))
                .append(" absorb=").append(trim(entry.absorptionBefore)).append("->").append(trim(absorptionAfter))
                .append(" invulnBefore=").append(entry.invulnBefore)
                .append(" customHurtOverride=").append(customOverride)
                .append(" noProgress=").append(noProgress)
                .append(" heavyReduction=").append(heavyReduction);
        sb.append("\n  caller stack:");
        StackTraceElement[] frames = new Throwable().getStackTrace();
        int printed = 0;
        for (StackTraceElement el : frames) {
            if (el.getClassName().startsWith("com.infinitestats.util.diag.HitDiag")) continue;
            if (el.getClassName().startsWith("com.infinitestats.mixin.LivingEntityHurtDiagMixin")) continue;
            sb.append("\n    at ").append(el);
            if (++printed >= 12) break;
        }
        System.out.println(sb);
    }

    // =====================================================================
    // 3. 真伤多层写血结果 + 写入后是否被钉回
    // =====================================================================

    private static final class PendingWrite {
        final LivingEntity target;
        final float writtenHealth;

        PendingWrite(LivingEntity target, float writtenHealth) {
            this.target = target;
            this.writtenHealth = writtenHealth;
        }
    }

    private static final List<PendingWrite> PENDING_WRITES =
            Collections.synchronizedList(new ArrayList<>());

    private static final class SetHealthCall {
        final float newHealth;
        final String stack;

        SetHealthCall(float newHealth, String stack) {
            this.newHealth = newHealth;
            this.stack = stack;
        }
    }

    private static final Map<LivingEntity, Long> WATCHED = Collections.synchronizedMap(new IdentityHashMap<>());
    private static final Map<LivingEntity, Deque<SetHealthCall>> SET_HEALTH_CALLS =
            Collections.synchronizedMap(new IdentityHashMap<>());

    public static void onTrueDamageResult(LivingEntity target, float requested, float hpBefore,
                                          float hpAfter, float expected, String paths) {
        if (!ENABLED && !VERBOSE) return;
        if (target == null) return;
        boolean reached = hpAfter <= expected + 1.0E-4f;
        String key = "td:" + target.getId();
        if (!shouldLog(key, TRUE_DAMAGE_INTERVAL_MS)) return;
        System.out.println("[InfiniteStats][HitDiag] trueDamage target=" + targetInfo(target)
                + " requested=" + trim(requested)
                + " hp=" + trim(hpBefore) + "->" + trim(hpAfter)
                + " expected=" + trim(expected)
                + " reached=" + reached
                + " paths=" + paths);
    }

    public static void watchAfterWrite(LivingEntity target, float writtenHealth) {
        if (!ENABLED && !VERBOSE) return;
        if (target == null) return;
        synchronized (PENDING_WRITES) {
            PENDING_WRITES.add(new PendingWrite(target, writtenHealth));
            if (PENDING_WRITES.size() > 64) PENDING_WRITES.remove(0);
        }
        WATCHED.put(target, System.currentTimeMillis() + WATCH_MS);
    }

    /** 由 LivingEntitySetHealthMixin 在 setHealth 入口调用：只对刚被写血的目标记录调用栈。 */
    public static void recordSetHealth(LivingEntity target, float newHealth) {
        if (!ENABLED && !VERBOSE) return;
        if (target == null || WATCHED.isEmpty()) return;
        synchronized (WATCHED) {
            if (!WATCHED.containsKey(target)) return;
        }
        StringBuilder sb = new StringBuilder(256);
        StackTraceElement[] frames = new Throwable().getStackTrace();
        int printed = 0;
        for (StackTraceElement el : frames) {
            if (el.getClassName().startsWith("com.infinitestats.util.diag.HitDiag")) continue;
            if (el.getClassName().startsWith("com.infinitestats.mixin.LivingEntitySetHealthMixin")) continue;
            if (printed > 0) sb.append(" <- ");
            sb.append(el.getClassName()).append('.').append(el.getMethodName()).append(':')
                    .append(el.getLineNumber());
            if (++printed >= 7) break;
        }
        synchronized (SET_HEALTH_CALLS) {
            Deque<SetHealthCall> calls = SET_HEALTH_CALLS.computeIfAbsent(target, k -> new ArrayDeque<>());
            calls.addLast(new SetHealthCall(newHealth, sb.toString()));
            while (calls.size() > 16) calls.removeFirst();
        }
    }

    /** 每服务端 tick 末尾调用：检查上一 tick 写入的血量是否被拉回去，并清理观察名单。 */
    public static void tick() {
        if (!ENABLED && !VERBOSE) return;
        List<PendingWrite> snapshot;
        synchronized (PENDING_WRITES) {
            if (PENDING_WRITES.isEmpty()) {
                snapshot = Collections.emptyList();
            } else {
                snapshot = new ArrayList<>(PENDING_WRITES);
                PENDING_WRITES.clear();
            }
        }
        if (!snapshot.isEmpty()) {
            for (PendingWrite pending : snapshot) {
                LivingEntity target = pending.target;
                if (target == null || target.isRemoved()) continue;
                if (target.level() == null || target.level().isClientSide) continue;
                float now = target.getHealth();
                if (now > pending.writtenHealth + 0.5f) {
                    if (!shouldLog("repin:" + target.getId(), 400L)) continue;
                    StringBuilder sb = new StringBuilder(512);
                    sb.append("[InfiniteStats][HitDiag] healthRepinned target=").append(targetInfo(target))
                            .append(" written=").append(trim(pending.writtenHealth))
                            .append(" now=").append(trim(now))
                            .append(" delta=+").append(trim(now - pending.writtenHealth));
                    Deque<SetHealthCall> calls;
                    synchronized (SET_HEALTH_CALLS) {
                        calls = SET_HEALTH_CALLS.get(target);
                    }
                    if (calls != null) {
                        synchronized (calls) {
                            int i = 0;
                            for (SetHealthCall call : calls) {
                                if (i++ >= 4) break;
                                sb.append("\n  setHealth(").append(trim(call.newHealth)).append(") <- ")
                                        .append(call.stack);
                            }
                        }
                    }
                    System.out.println(sb);
                }
            }
        }
        long nowMs = System.currentTimeMillis();
        List<LivingEntity> expired = new ArrayList<>();
        synchronized (WATCHED) {
            Iterator<Map.Entry<LivingEntity, Long>> it = WATCHED.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<LivingEntity, Long> e = it.next();
                if (e.getValue() < nowMs || e.getKey() == null) {
                    expired.add(e.getKey());
                    it.remove();
                }
            }
        }
        if (!expired.isEmpty()) {
            synchronized (SET_HEALTH_CALLS) {
                for (LivingEntity e : expired) SET_HEALTH_CALLS.remove(e);
            }
        }
        synchronized (SET_HEALTH_CALLS) {
            SET_HEALTH_CALLS.keySet().removeIf(k -> k == null || !WATCHED.containsKey(k));
        }
    }
}
