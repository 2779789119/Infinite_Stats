package com.infinitestats.client.ui;

import net.minecraft.util.Mth;

import java.util.function.Function;

/**
 * 常用缓动函数（输入、输出都在 0..1）。
 * <p>
 * 界面里所有「面板展开 / 数值滚动 / 开关位移」都需要一条 0→1 的曲线，
 * 各处手写 {@code 1 - (1-t)*(1-t)} 既容易写错也难统一手感。这里按
 * <a href="https://easings.net/">easings.net</a> 的标准公式集中一份。
 * <p>
 * 用法：进度 {@code t} 从 0 线性涨到 1，取 {@code easing.apply(t)} 作为插值权重。
 */
public enum Easing {
    LINEAR(x -> x),
    CONSTANT(x -> 0F),
    IN_SINE(x -> 1 - Mth.cos((float) (x * Math.PI / 2))),
    OUT_SINE(x -> Mth.sin((float) (x * Math.PI / 2))),
    IN_OUT_SINE(x -> -(Mth.cos((float) (Math.PI * x)) - 1) / 2),
    IN_QUAD(x -> x * x),
    OUT_QUAD(x -> 1 - (1 - x) * (1 - x)),
    IN_OUT_QUAD(x -> (float) (x < 0.5 ? 2 * x * x : 1 - Math.pow(-2 * x + 2, 2) / 2)),
    IN_CUBIC(x -> x * x * x),
    OUT_CUBIC(x -> (float) (1 - Math.pow(1 - x, 3))),
    IN_OUT_CUBIC(x -> (float) (x < 0.5 ? 4 * x * x * x : 1 - Math.pow(-2 * x + 2, 3) / 2)),
    IN_QUART(x -> x * x * x * x),
    OUT_QUART(x -> (float) (1 - Math.pow(1 - x, 4))),
    IN_OUT_QUART(x -> (float) (x < 0.5 ? 8 * x * x * x * x : 1 - Math.pow(-2 * x + 2, 4) / 2)),
    IN_QUINT(x -> x * x * x * x * x),
    OUT_QUINT(x -> (float) (1 - Math.pow(1 - x, 5))),
    IN_OUT_QUINT(x -> (float) (x < 0.5 ? 16 * x * x * x * x * x : 1 - Math.pow(-2 * x + 2, 5) / 2)),
    IN_EXPO(x -> (float) (x == 0 ? 0 : Math.pow(2, 10 * x - 10))),
    OUT_EXPO(x -> (float) (x == 1 ? 1 : 1 - Math.pow(2, -10 * x))),
    IN_OUT_EXPO(x -> (float) (x == 0 ? 0 : x == 1 ? 1
            : x < 0.5 ? Math.pow(2, 20 * x - 10) / 2
            : (2 - Math.pow(2, -20 * x + 10)) / 2)),
    IN_CIRC(x -> (float) (1 - Math.sqrt(1 - Math.pow(x, 2)))),
    OUT_CIRC(x -> (float) Math.sqrt(1 - Math.pow(x - 1, 2))),
    IN_OUT_CIRC(x -> (float) (x < 0.5
            ? (1 - Math.sqrt(1 - Math.pow(2 * x, 2))) / 2
            : (Math.sqrt(1 - Math.pow(-2 * x + 2, 2)) + 1) / 2)),
    IN_BACK(x -> {
        float c1 = 1.70158f;
        float c3 = c1 + 1;
        return c3 * x * x * x - c1 * x * x;
    }),
    OUT_BACK(x -> {
        float c1 = 1.70158f;
        float c3 = c1 + 1;
        return 1 + c3 * (float) Math.pow(x - 1, 3) + c1 * (float) Math.pow(x - 1, 2);
    }),
    IN_OUT_BACK(x -> {
        float c1 = 1.70158f;
        float c2 = c1 * 1.525f;
        return (float) (x < 0.5
                ? (Math.pow(2 * x, 2) * ((c2 + 1) * 2 * x - c2)) / 2
                : (Math.pow(2 * x - 2, 2) * ((c2 + 1) * (x * 2 - 2) + c2) + 2) / 2);
    });

    private final Function<Float, Float> function;

    Easing(Function<Float, Float> function) {
        this.function = function;
    }

    /** 取缓动后的权重；输入会被夹到 0..1，避免越界时出现弹跳或 NaN。 */
    public float apply(float t) {
        return function.apply(Mth.clamp(t, 0F, 1F));
    }

    /** 在两个值之间按缓动插值。 */
    public float lerp(float from, float to, float t) {
        return from + (to - from) * apply(t);
    }
}
