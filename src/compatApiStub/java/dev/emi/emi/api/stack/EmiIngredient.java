package dev.emi.emi.api.stack;

/**
 * EMI 的编译期存根，<b>不进 jar、运行时也不会被加载</b>。
 * <p>
 * 本模组对 EMI 的调用全部下沉在 {@code EmiBridge.Impl} 里，只有确认 EMI 装了才会加载 ——
 * 这里只是为了让它能编译。真实接口见 EMI 的 {@code EmiIngredient}。
 */
public interface EmiIngredient {
}
