package dev.emi.emi.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * EMI 的编译期存根，<b>不进 jar</b>。
 * <p>
 * 真实注解在 EMI 里是 {@code @Retention(RUNTIME)}：Forge 端 EMI 扫描各模组 jar 里带这个注解的类，
 * 作为插件入口。注解本身必须保留到运行时，否则 EMI 找不到本模组的插件。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface EmiEntrypoint {
}
