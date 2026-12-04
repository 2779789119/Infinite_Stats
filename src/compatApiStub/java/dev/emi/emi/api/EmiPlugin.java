package dev.emi.emi.api;

/**
 * EMI 的编译期存根，<b>不进 jar、运行时也不会被加载</b>。
 * <p>
 * Forge 侧 EMI 通过 {@code @EmiEntrypoint} 注解扫描插件实现类，本模组的插件类必须真实实现
 * 这个接口；这里只是为了能编译。
 */
public interface EmiPlugin {

    default void register(EmiRegistry registry) {
    }
}
