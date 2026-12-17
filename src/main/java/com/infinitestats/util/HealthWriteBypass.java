package com.infinitestats.util;

import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.LivingEntity;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 写血兜底：部分 Boss 会同时覆盖 {@code setHealth} / {@code hurt} / {@code getHealth}，
 * 甚至每 tick 把血量锁回固定值，常规写血与写 {@code entityData} 都无效。
 * <p>
 * 这里做两层黑盒尝试：
 * <ol>
 *   <li>扫描 {@code SynchedEntityData} 里的同步数据项，找值等于当前血量的浮点项写入 ——
 *       覆盖「覆写 {@code getHealth()} 读取自己的 {@code EntityDataAccessor}、不读原版
 *       {@code DATA_HEALTH_ID}」的实体；</li>
 *   <li>直接反射实体的 {@code float} / {@code double} 字段，找出值等于当前血量的字段，
 *       逐个试写到目标值，写入后立刻用 {@code getHealth()} 校验是否生效；生效即返回，
 *       无效则把字段还原再试下一个。</li>
 * </ol>
 * 只在诊断/兜底路径调用，正常实体在第一条 setHealth 就成功了，不会走到这里。
 * <p>
 * 注意：这是黑盒兼容手段，不依赖任何第三方模组的具体类名/字段名，也不反编译它们。
 */
public final class HealthWriteBypass {

    private HealthWriteBypass() {}

    /** 尝试把实体血量写到 {@code target}；返回是否有字段/同步项写入且 getHealth() 跟随变化。 */
    public static boolean tryWrite(LivingEntity target, float targetHealth) {
        if (target == null || !Float.isFinite(targetHealth)) return false;
        double current = target.getHealth();
        // 已经到位：无需写。
        if (Math.abs(current - targetHealth) <= 1.0E-4) return true;
        // true = 往上回血，false = 往下扣血。两种方向的校验条件相反。
        boolean increase = targetHealth > current;

        // 1) 自定义同步血量项（很多 Boss 覆写 getHealth 读取自己的 EntityDataAccessor）。
        if (tryWriteSyncedHealth(target, targetHealth, current, increase)) return true;

        // 2) 自定义血量 getter / setter 对（覆写 getHealth / setHealth 并内部换算的实体）。
        if (tryWriteViaHealthAccessors(target, targetHealth, current, increase)) return true;

        // 3) 实体自身的 float/double 字段。
        List<Field> candidates = new ArrayList<>();
        for (Class<?> cls = target.getClass(); cls != null && cls != Object.class; cls = cls.getSuperclass()) {
            for (Field field : cls.getDeclaredFields()) {
                Class<?> type = field.getType();
                if (type != float.class && type != double.class) continue;
                if (Modifier.isStatic(field.getModifiers())) continue;
                candidates.add(field);
            }
        }

        for (Field field : candidates) {
            try {
                field.setAccessible(true);
                double original = read(field, target);
                // 只动值等于当前血量的字段，避免误改其它数值属性。
                if (Math.abs(original - current) > 1.0E-3) continue;
                write(field, target, targetHealth);
                if (reached(target, targetHealth, increase)) {
                    return true;
                }
                // 没生效就还原，继续试下一个候选字段。
                write(field, target, (float) original);
            } catch (Throwable ignored) {
                // 反射失败（模块限制 / 字段不可访问）就直接跳过该字段。
            }
        }

        // 4) 实体持有的一层对象里的血量字段（能力 / 容器 / 血量组件等）。
        if (tryWriteNestedFields(target, targetHealth, current, increase)) return true;

        return false;
    }

    /**
     * 通过「无参返回 float 的血量读取方法 + 对应 setter」尝试写血。
     * <p>
     * 覆盖把血量存在自定义结构里、对外仍提供 getXxx()/setXxx(float) 的实体：
     * 扫描类层级里所有无参 float getter，只挑返回值等于当前血量的；按 getXxx → setXxx
     * 找同名 setter 调用，写入后用 {@code getHealth()} 校验，无效则恢复原值。
     * 不依赖任何具体模组的类名或方法名。
     */
    private static boolean tryWriteViaHealthAccessors(LivingEntity target, float targetHealth,
                                                      double current, boolean increase) {
        double tol = Math.max(0.5, Math.abs(current) * 1.0E-3);
        List<Method> getters = new ArrayList<>();
        List<Method> setters = new ArrayList<>();
        for (Class<?> cls = target.getClass(); cls != null && cls != Object.class; cls = cls.getSuperclass()) {
            for (Method m : cls.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers())) continue;
                if (m.getParameterCount() == 0 && m.getReturnType() == float.class) {
                    getters.add(m);
                } else if (m.getParameterCount() == 1 && m.getParameterTypes()[0] == float.class) {
                    setters.add(m);
                }
            }
        }
        for (Method getter : getters) {
            String name = getter.getName();
            String suffix;
            if (name.startsWith("get") && name.length() > 3) {
                suffix = name.substring(3);
            } else if (name.startsWith("is") && name.length() > 2) {
                suffix = name.substring(2);
            } else {
                continue;
            }
            double value;
            try {
                getter.setAccessible(true);
                Object raw = getter.invoke(target);
                if (!(raw instanceof Number)) continue;
                value = ((Number) raw).doubleValue();
            } catch (Throwable ignored) {
                continue;
            }
            if (Math.abs(value - current) > tol) continue;
            String expectedSetter = "set" + suffix;
            for (Method setter : setters) {
                String setterName = setter.getName();
                if (!setterName.equals(expectedSetter) && !setterName.endsWith(expectedSetter)) continue;
                try {
                    setter.setAccessible(true);
                    setter.invoke(target, targetHealth);
                    if (reached(target, targetHealth, increase)) return true;
                    // 没生效就恢复原值，避免误改无关属性
                    setter.invoke(target, (float) value);
                } catch (Throwable ignored) {
                    // 换下一个候选
                }
            }
        }
        return false;
    }

    /**
     * 扫描实体直接持有的对象（一层，限制数量并跳过实体 / 世界 / 常见大对象）里的
     * float/double 血量字段，按「值等于当前血量」匹配后试写并校验，失败即还原。
     */
    private static boolean tryWriteNestedFields(LivingEntity target, float targetHealth,
                                                double current, boolean increase) {
        List<Object> holders = new ArrayList<>();
        for (Class<?> cls = target.getClass(); cls != null && cls != Object.class; cls = cls.getSuperclass()) {
            for (Field field : cls.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                Class<?> type = field.getType();
                if (type.isPrimitive() || type.isArray() || type.isEnum()) continue;
                if (type == String.class || type == Class.class || type == Thread.class) continue;
                if (net.minecraft.world.entity.Entity.class.isAssignableFrom(type)) continue;
                if (net.minecraft.world.level.Level.class.isAssignableFrom(type)) continue;
                if (net.minecraft.world.item.ItemStack.class.isAssignableFrom(type)) continue;
                if (net.minecraft.nbt.CompoundTag.class.isAssignableFrom(type)) continue;
                if (type.getName().startsWith("java.util.") || type.getName().startsWith("java.lang.")) continue;
                try {
                    field.setAccessible(true);
                    Object value = field.get(target);
                    if (value != null && holders.size() < 64) {
                        holders.add(value);
                    }
                } catch (Throwable ignored) {
                    // 跳过不可访问字段
                }
            }
        }
        java.util.IdentityHashMap<Object, Boolean> visited = new java.util.IdentityHashMap<>();
        for (Object holder : holders) {
            if (visited.put(holder, Boolean.TRUE) != null) continue;
            for (Class<?> cls = holder.getClass(); cls != null && cls != Object.class; cls = cls.getSuperclass()) {
                if (cls.getName().startsWith("java.") || cls.getName().startsWith("net.minecraft.")) break;
                for (Field field : cls.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers())) continue;
                    Class<?> type = field.getType();
                    if (type != float.class && type != double.class) continue;
                    try {
                        field.setAccessible(true);
                        double original = read(field, holder);
                        if (Math.abs(original - current) > 1.0E-3) continue;
                        write(field, holder, targetHealth);
                        if (reached(target, targetHealth, increase)) {
                            return true;
                        }
                        write(field, holder, (float) original);
                    } catch (Throwable ignored) {
                        // 跳过该字段
                    }
                }
            }
        }
        return false;
    }

    /**
     * 尝试写入实体同步数据里值等于当前血量的浮点项。
     * <p>
     * 不依赖混淆后的字段名：按类型找存放 {@code DataItem} 的 Map，再按值类型/数值匹配。
     */
    private static boolean tryWriteSyncedHealth(LivingEntity target, float targetHealth, double current,
                                                boolean increase) {
        try {
            SynchedEntityData data = target.getEntityData();
            Map<?, ?> items = findDataItems(data);
            if (items == null) return false;
            for (Object item : new ArrayList<>(items.values())) {
                if (item == null) continue;
                Field valueField = findNumberValueField(item);
                if (valueField == null) continue;
                Object value = valueField.get(item);
                // 只碰浮点数据项：血量同步项是 Float，Integer 等其它数值项可能只是恰好同值。
                if (!(value instanceof Float) && !(value instanceof Double)) continue;
                double v = ((Number) value).doubleValue();
                if (Math.abs(v - current) > 1.0E-3) continue;
                // 必须保持写入值的包装类型与原来一致：Float 项写 Float，Double 项写 Double。
                // 不能用三元表达式 Float/Double 混写，否则会触发数值提升、把 Float 项写成 Double。
                Object replacement;
                if (value instanceof Float) replacement = Float.valueOf(targetHealth);
                else replacement = Double.valueOf(targetHealth);
                boolean success = false;
                try {
                    valueField.set(item, replacement);
                    markDirty(item);
                    success = reached(target, targetHealth, increase);
                } catch (Throwable ignored) {
                    // 该项不可写 / 校验失败
                } finally {
                    if (!success) {
                        // 没生效就还原，避免留下类型错误的值。
                        try {
                            valueField.set(item, value);
                            markDirty(item);
                        } catch (Throwable ignored) {
                            // 还原失败也只能放弃
                        }
                    }
                }
                if (success) return true;
            }
        } catch (Throwable ignored) {
            // 同步数据结构异常：退回实例字段扫描
        }
        return false;
    }

    /** 找到 SynchedEntityData 里存放 DataItem 的 Map（按类型与元素类名匹配，不依赖字段名）。 */
    private static Map<?, ?> findDataItems(SynchedEntityData data) {
        for (Field field : SynchedEntityData.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) continue;
            if (!Map.class.isAssignableFrom(field.getType())) continue;
            try {
                field.setAccessible(true);
                Object value = field.get(data);
                if (value instanceof Map<?, ?> map && !map.isEmpty()) {
                    Object sample = map.values().iterator().next();
                    if (sample != null && sample.getClass().getSimpleName().equals("DataItem")) {
                        return map;
                    }
                }
            } catch (Throwable ignored) {
                // 跳过不可访问的字段
            }
        }
        return null;
    }

    /** 找到 DataItem 里存放浮点值的可变字段（跳过 final 的初始值字段，避免写错目标）。 */
    private static Field findNumberValueField(Object dataItem) {
        for (Field field : dataItem.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) continue;
            if (Modifier.isFinal(field.getModifiers())) continue;
            try {
                field.setAccessible(true);
                Object v = field.get(dataItem);
                if (v instanceof Float || v instanceof Double) return field;
            } catch (Throwable ignored) {
                // 跳过不可访问的字段
            }
        }
        return null;
    }

    /** 把 DataItem 标脏（按参数类型找 setDirty(boolean) 一类方法，不依赖方法名）。 */
    private static void markDirty(Object dataItem) {
        for (Method method : dataItem.getClass().getDeclaredMethods()) {
            if (Modifier.isStatic(method.getModifiers())) continue;
            Class<?>[] params = method.getParameterTypes();
            if (params.length == 1 && params[0] == boolean.class) {
                try {
                    method.setAccessible(true);
                    method.invoke(dataItem, true);
                    return;
                } catch (Throwable ignored) {
                    // 继续找 boolean 字段兜底
                }
            }
        }
        for (Field field : dataItem.getClass().getDeclaredFields()) {
            if (field.getType() != boolean.class || Modifier.isStatic(field.getModifiers())) continue;
            try {
                field.setAccessible(true);
                field.setBoolean(dataItem, true);
                return;
            } catch (Throwable ignored) {
                // 放弃标脏
            }
        }
    }

    /** 写入后校验血量是否已经到达目标（回血看是否达到下限，扣血看是否降到上限）。 */
    private static boolean reached(LivingEntity target, float targetHealth, boolean increase) {
        double now = target.getHealth();
        return increase ? now >= targetHealth - 1.0E-4 : now <= targetHealth + 1.0E-4;
    }

    private static double read(Field field, Object target) throws IllegalAccessException {
        return field.getType() == float.class ? field.getFloat(target) : field.getDouble(target);
    }

    private static void write(Field field, Object target, float value) throws IllegalAccessException {
        if (field.getType() == float.class) field.setFloat(target, value);
        else field.setDouble(target, value);
    }
}
