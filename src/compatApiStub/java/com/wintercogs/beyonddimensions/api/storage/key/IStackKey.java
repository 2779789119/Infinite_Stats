package com.wintercogs.beyonddimensions.api.storage.key;

/**
 * 编译期存根（永不进 jar、运行时也永不加载）。
 * <p>
 * Beyond Dimensions 对本模组只是「装了才生效」的可选联动，但 Mixin 注解处理器要求
 * {@code @Mixin} 的目标类在<b>编译期</b>类路径上。这里只保留注入点用得到的类型，
 * 让构建能通过；真实实现由玩家装的 BD 提供。
 */
public interface IStackKey<T> {

    boolean isEmpty();
}
