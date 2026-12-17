package com.infinitestats.util.diag;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 功能自诊断的「功能注册表」：给每个可诊断的功能一条人读名称与分类。
 */
public final class FeatureRegistry {

    public record Feature(String id, String name, String category) {}

    private static final Map<String, Feature> FEATURES = new LinkedHashMap<>();

    static {
        register("true_damage", "真实伤害", "攻击");
        register("reduce_max_health", "攻击削减生命上限", "攻击");
        register("ban_healing", "禁疗", "攻击");
        register("defense.chain", "受击防御链", "防御");
        register("defense.health_reconcile", "绕过事件链掉血拦截", "防御");
        register("attribute.apply", "属性写入", "属性");
        register("tick.feature", "开关型功能", "功能");
        register("compat.bridge", "兼容桥接", "兼容");
    }

    private FeatureRegistry() {}

    public static void register(String id, String name, String category) {
        FEATURES.putIfAbsent(id, new Feature(id, name, category));
    }

    public static Feature get(String id) {
        return FEATURES.get(id);
    }

    public static Collection<Feature> all() {
        return FEATURES.values();
    }
}
