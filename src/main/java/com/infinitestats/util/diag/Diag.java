package com.infinitestats.util.diag;

import com.infinitestats.Config;
import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.StatType;

import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 功能自诊断门面。
 * <p>
 * 性能约定：默认关闭（配置 {@code Diagnostics.diagEnabled} 或 {@code -Dinfinitestats.diag=true}），
 * 关闭时 {@link #trace} 直接返回共享的 NOOP 实例，不创建任何对象。
 * <p>
 * 判定链按顺序记录，第一条非 {@code PASS} 的步骤就是「卡在哪一步」。
 * 同一功能 + 同一对象 + 同一结论只输出一次（重复聚合，每 {@link #REPEAT_SUMMARY_EVERY} 次补一条汇总），
 * 最近 {@link #MAX_RECORDS} 条判定保存在环形缓冲里供 {@code /infstats diag} 查询。
 */
public final class Diag {

    private static final boolean SYSTEM_PROP = Boolean.getBoolean("infinitestats.diag");
    private static final int MAX_RECORDS = 512;
    private static final int MAX_STEPS = 32;
    private static final int REPEAT_SUMMARY_EVERY = 200;

    private static final Deque<TraceRecord> RECORDS = new ArrayDeque<>();
    private static final Map<String, String> LAST_SIGNATURE = new ConcurrentHashMap<>();
    private static final Map<String, Integer> REPEAT_COUNT = new ConcurrentHashMap<>();

    private Diag() {}

    /** 诊断是否开启（启动参数优先，其次配置项）。 */
    public static boolean enabled() {
        if (SYSTEM_PROP) return true;
        try {
            return Config.DIAG_ENABLED.get();
        } catch (Throwable ignored) {
            return false; // 配置尚未加载
        }
    }

    /** 开始一条判定链；未开启诊断时返回零分配的空实现。 */
    public static Trace trace(String featureId, String subject, String trigger) {
        return trace(featureId, subject, trigger, -1L);
    }

    public static Trace trace(String featureId, String subject, String trigger, long tick) {
        if (!enabled()) return Trace.NOOP;
        return new Trace(featureId, subject, trigger, tick);
    }

    /**
     * 通用的开关型功能判定链：先判断有没有加点、是否被玩家关闭、是否被配置禁用，
     * 最后记录实际是否生效。任何 on/off 型属性都可以用这一个入口，避免每个功能各写一套。
     *
     * @param statId 属性 ID（如 night_vision / fly）
     * @param active 功能代码实际是否处于激活状态（true = 生效）
     * @return 是否生效（与传入的 active 一致）
     */
    public static boolean toggle(ServerPlayer player, PlayerStats stats, String statId,
                                 String trigger, boolean active) {
        if (!enabled() || player == null || stats == null || statId == null) return active;
        StatType stat = StatType.fromId(statId);
        Trace trace = trace("tick.feature", player.getName().getString(), trigger, player.tickCount);
        if (trace.isNoop()) return active;
        long level = stats.getStatLevel(statId);
        boolean hasPoints = level > 0;
        boolean disabled = stats.isStatDisabled(statId);
        boolean inactive = stats.isStatInactive(statId);
        trace.step("has_points", hasPoints, "stat=" + statId + " level=" + level + " max="
                + (stat == null ? "?" : stat.getMaxLevel()));
        trace.step("not_disabled", !inactive, "disabled=" + disabled + " inactive=" + inactive);
        if (!hasPoints || inactive) {
            trace.commit(Outcome.SKIP, !hasPoints ? "no_points" : "disabled_by_feature_toggle");
            return false;
        }
        trace.step("active", active, active ? "" : "condition_not_met")
                .commit(active ? Outcome.PASS : Outcome.SKIP, active ? "" : "condition_not_met");
        return active;
    }

    /** 查询最近的判定记录（按时间倒序）；featureId / subject 为 null 表示不过滤。 */
    public static List<TraceRecord> recent(String featureId, String subject, int limit) {
        List<TraceRecord> out = new ArrayList<>();
        synchronized (RECORDS) {
            Iterator<TraceRecord> it = RECORDS.descendingIterator();
            while (it.hasNext() && out.size() < limit) {
                TraceRecord record = it.next();
                if (featureId != null && !featureId.equals(record.featureId)) continue;
                if (subject != null && !subject.equals(record.subject)) continue;
                out.add(record);
            }
        }
        return out;
    }

    private static void record(TraceRecord record) {
        synchronized (RECORDS) {
            RECORDS.addLast(record);
            while (RECORDS.size() > MAX_RECORDS) {
                RECORDS.removeFirst();
            }
        }

        // 未加点属预期状态：保留在环形缓冲供查询，但不写日志，也不参与重复汇总
        if (record.result == Outcome.SKIP && "no_points".equals(record.reason)) return;
        Step fail = record.firstFail();
        String signature = record.result + "|" + record.reason + "|"
                + (fail == null ? "" : fail.name + "|" + fail.reason);
        String key = record.featureId + "|" + record.subject;

        if (record.result != Outcome.ERROR) {
            String prev = LAST_SIGNATURE.get(key);
            if (signature.equals(prev)) {
                int count = REPEAT_COUNT.merge(key, 1, Integer::sum);
                if (count % REPEAT_SUMMARY_EVERY == 0) {
                    System.out.println("[InfiniteStats][DIAG][" + record.featureId + "] "
                            + record.result + " subject=" + record.subject
                            + " 同类结论已重复 " + count + " 次（仅汇总）");
                }
                return;
            }
            LAST_SIGNATURE.put(key, signature);
            REPEAT_COUNT.remove(key);
            // 默认只输出「未生效」（SKIP / DENY）与异常；生效（PASS）只进环形缓冲供命令查询
            if (record.result == Outcome.PASS) return;
        }
        System.out.println(record.format());
    }

    /** 单步记录。 */
    public static final class Step {
        public final String name;
        public final Outcome outcome;
        public final String reason;

        Step(String name, Outcome outcome, String reason) {
            this.name = name;
            this.outcome = outcome;
            this.reason = reason == null ? "" : reason;
        }

        public String format() {
            return outcome + (reason.isEmpty() ? "" : "  " + reason);
        }
    }

    /** 一次判定的最终记录。 */
    public static final class TraceRecord {
        public final String featureId;
        public final String subject;
        public final String trigger;
        public final long tick;
        public final List<Step> steps;
        public final Outcome result;
        public final String reason;

        TraceRecord(String featureId, String subject, String trigger, long tick,
                    List<Step> steps, Outcome result, String reason) {
            this.featureId = featureId;
            this.subject = subject == null ? "" : subject;
            this.trigger = trigger == null ? "" : trigger;
            this.tick = tick;
            this.steps = steps;
            this.result = result;
            this.reason = reason == null ? "" : reason;
        }

        /** 第一条非 PASS 的步骤；全通过返回 null。 */
        public Step firstFail() {
            for (Step step : steps) {
                if (step.outcome != Outcome.PASS) return step;
            }
            return null;
        }

        public String format() {
            StringBuilder sb = new StringBuilder(160);
            sb.append("[InfiniteStats][DIAG][").append(featureId).append("] ")
              .append(result).append(" subject=").append(subject)
              .append(" trigger=").append(trigger);
            if (tick >= 0) sb.append(" tick=").append(tick);
            int index = 1;
            for (Step step : steps) {
                sb.append("\n  ").append(index++).append(". ").append(step.name)
                  .append(' ').append(step.format());
            }
            sb.append("\n  => result=").append(result);
            Step fail = firstFail();
            String effectiveReason = !reason.isEmpty() ? reason : (fail != null ? fail.name + ": " + fail.reason : "");
            if (!effectiveReason.isEmpty()) {
                sb.append(" reason=").append(effectiveReason);
            }
            return sb.toString();
        }
    }

    /** 判定链构建器：只记录，不改变业务控制流。 */
    public static final class Trace {
        static final Trace NOOP = new Trace();

        private final boolean noop;
        private final String featureId;
        private final String subject;
        private final String trigger;
        private final long tick;
        private final List<Step> steps;

        private Trace() {
            this.noop = true;
            this.featureId = "";
            this.subject = "";
            this.trigger = "";
            this.tick = -1L;
            this.steps = List.of();
        }

        private Trace(String featureId, String subject, String trigger, long tick) {
            this.noop = false;
            this.featureId = featureId;
            this.subject = subject;
            this.trigger = trigger;
            this.tick = tick;
            this.steps = new ArrayList<>(4);
        }

        public boolean isNoop() {
            return noop;
        }

        /** 布尔版步骤：true = PASS，false = SKIP（前置条件不满足）。 */
        public Trace step(String name, boolean pass, String reason) {
            return step(name, pass ? Outcome.PASS : Outcome.SKIP, reason);
        }

        public Trace step(String name, Outcome outcome, String reason) {
            if (!noop && steps.size() < MAX_STEPS) {
                steps.add(new Step(name, outcome, reason));
            }
            return this;
        }

        public void commit(boolean effective) {
            commit(effective ? Outcome.PASS : Outcome.DENY, null);
        }

        public void commit(Outcome result) {
            commit(result, null);
        }

        public void commit(Outcome result, String reason) {
            if (noop) return;
            record(new TraceRecord(featureId, subject, trigger, tick,
                    new ArrayList<>(steps), result, reason));
        }

        /** 异常兜底：记录堆栈摘要并以 ERROR 提交（始终输出）。 */
        public void commitError(Throwable error) {
            if (noop) return;
            String message = error == null ? "unknown" : error.getClass().getSimpleName()
                    + ": " + error.getMessage();
            step("exception", Outcome.ERROR, message);
            commit(Outcome.ERROR, message);
        }
    }
}
