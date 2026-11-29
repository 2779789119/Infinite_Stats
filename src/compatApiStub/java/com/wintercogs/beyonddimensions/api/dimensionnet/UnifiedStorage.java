package com.wintercogs.beyonddimensions.api.dimensionnet;

import com.wintercogs.beyonddimensions.api.storage.handler.impl.AbstractUnorderedStackHandler;
import com.wintercogs.beyonddimensions.api.storage.key.IStackKey;
import com.wintercogs.beyonddimensions.api.storage.key.KeyAmount;

/**
 * 编译期存根，见 {@link com.wintercogs.beyonddimensions.api.storage.key.IStackKey}。
 * <p>
 * 中转站只在 {@code extract(IStackKey, long, boolean, boolean)} 的 RETURN 上注入
 * （这个重载由本类覆写，基类没有规则逻辑）。
 */
public class UnifiedStorage extends AbstractUnorderedStackHandler {

    @Override
    public KeyAmount extract(IStackKey<?> key, long amount, boolean simulate, boolean fuzzy) {
        return null;
    }

    @Override
    public KeyAmount insert(IStackKey<?> key, long amount, boolean simulate) {
        return null;
    }

    @Override
    public java.util.List<KeyAmount> getStorage() {
        return null;
    }

    @Override
    public boolean hasStack(IStackKey<?> key) {
        return false;
    }

    @Override
    public KeyAmount getStackByKey(IStackKey<?> key) {
        return null;
    }
}
