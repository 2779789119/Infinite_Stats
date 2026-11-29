package com.wintercogs.beyonddimensions.api.storage.key;

/** 编译期存根，见 {@link IStackKey}。 */
public class KeyAmount {

    private final IStackKey<?> key;
    private final long amount;

    public KeyAmount(IStackKey<?> key, long amount) {
        this.key = key;
        this.amount = amount;
    }

    public IStackKey<?> key() {
        return key;
    }

    public long amount() {
        return amount;
    }

    public boolean isEmpty() {
        return amount <= 0L || key.isEmpty();
    }
}
