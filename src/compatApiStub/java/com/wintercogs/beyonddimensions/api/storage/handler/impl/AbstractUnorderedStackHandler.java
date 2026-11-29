package com.wintercogs.beyonddimensions.api.storage.handler.impl;

import com.wintercogs.beyonddimensions.api.storage.key.IStackKey;
import com.wintercogs.beyonddimensions.api.storage.key.KeyAmount;

import java.util.List;

/**
 * 编译期存根，见 {@link com.wintercogs.beyonddimensions.api.storage.key.IStackKey}。
 * <p>
 * 只声明中转站注入点用到的成员：{@code getStorage} / {@code hasStack} / {@code getStackByKey}
 * （实现都在这个抽象基类里，所以 Mixin 只能打在这里）、基类的变更广播 {@code fireChange}，
 * 以及取物入口 {@code extract}。
 */
public abstract class AbstractUnorderedStackHandler {

    public abstract List<KeyAmount> getStorage();

    public abstract boolean hasStack(IStackKey<?> key);

    public abstract KeyAmount getStackByKey(IStackKey<?> key);

    public abstract KeyAmount insert(IStackKey<?> key, long amount, boolean simulate);

    public abstract KeyAmount extract(IStackKey<?> key, long amount, boolean simulate, boolean fuzzy);

    protected void fireChange() {
    }
}
