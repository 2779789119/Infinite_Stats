package com.wintercogs.beyonddimensions.api.dimensionnet;

/**
 * 编译期存根，见 {@link com.wintercogs.beyonddimensions.api.storage.key.IStackKey}。
 * <p>
 * 只声明合并网络这一个注入点：合并会把对方 {@code getStorage()} 里的每条都写进真实存储，
 * 中转条目必须先屏蔽，否则合并一次就复制一份物品。
 */
public class DimensionsNet {

    public void mergeOtherNet(DimensionsNet otherNet) {
    }
}
