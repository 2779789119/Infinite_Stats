package com.infinitestats.compat.emi;

import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;

/**
 * EMI 运行期桥接：让「无尽背包」界面里按 R / U 用 EMI 查配方 / 用途。
 *
 * <p>与 {@link com.infinitestats.compat.jei.JeiBridge} 完全同一套规矩：EMI 的类型只出现在
 * {@link Impl} 里，那个类只有确认 EMI 装了才会被加载 —— JVM 在校验方法时会解析
 * {@code checkcast} 的目标类型，把 {@code dev.emi.emi.*} 写进本类的方法体，只装 JEI 的
 * 整合包一开背包就会 {@code NoClassDefFoundError}。
 *
 * <p>可用性判定走 {@link ModList}（EMI 的 mod id 是 {@code emi}），不需要碰它的类。
 * EMI 与 JEI 同时在场时由调用方优先选 JEI，两边都只负责"把这一下按键吃掉"。
 */
public final class EmiBridge {

    /** null = 还没判定过。 */
    private static Boolean loaded;

    private EmiBridge() {
    }

    /** EMI 是否在场（不触碰任何 EMI 类型）。 */
    public static boolean available() {
        Boolean cached = loaded;
        if (cached != null) return cached;
        boolean result;
        try {
            ModList list = ModList.get();
            result = list != null && list.isLoaded("emi");
        } catch (Throwable t) {
            // 判定不出来就当作没装：宁可少一个联动，也不能让开界面崩掉
            result = false;
        }
        loaded = result;
        return result;
    }

    /**
     * 用 EMI 打开某个物品的配方界面。
     *
     * @param uses true = 这个物品能做什么（作为材料）；false = 怎么做出这个物品（作为产物）
     */
    public static void show(ItemStack stack, boolean uses) {
        if (!available() || stack == null || stack.isEmpty()) return;
        Impl.show(stack, uses);
    }

    /**
     * 真正碰 EMI 类型的类。只有 {@link #available()} 为真时才会被加载。
     */
    private static final class Impl {

        private Impl() {
        }

        static void show(ItemStack stack, boolean uses) {
            try {
                // 只传一个：数量不参与匹配，带上一整摞反而会让人以为配方按数量算
                dev.emi.emi.api.stack.EmiStack key =
                        dev.emi.emi.api.stack.EmiStack.of(stack.copyWithCount(1));
                if (key.isEmpty()) return;
                if (uses) {
                    dev.emi.emi.api.EmiApi.displayUses(key);
                } else {
                    dev.emi.emi.api.EmiApi.displayRecipes(key);
                }
            } catch (Throwable ignored) {
                // EMI 版本差异 / 配方管理器还没初始化：静默降级，不影响背包本身
            }
        }
    }
}
