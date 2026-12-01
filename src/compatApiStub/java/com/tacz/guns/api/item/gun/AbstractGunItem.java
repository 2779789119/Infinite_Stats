package com.tacz.guns.api.item.gun;

/**
 * <b>TACZ（永恒枪械工坊：零）的编译期存根 —— 运行时永远不会用到这个类。</b>
 * <p>
 * 与 {@code com.tacz.guns.item.ModernKineticGunScriptAPI} 那份存根同一用途（见那里的说明）：
 * 只为让 Mixin 注解处理器在<b>编译期</b>能找到目标类。这里只需要列出被注入的方法。
 * <p>
 * 维护约定：签名必须与 TACZ 1.2.0（NeoForge 1.21.1）的实际实现一致
 * （已对着 {@code MCModderAnchor/TACZ} 的 {@code 1.21.1} 分支源码核对）。
 */
public abstract class AbstractGunItem {

    /**
     * 把弹匣里的子弹卸成真的弹药物品塞进玩家背包（更换弹匣类配件时被调用）。
     * <p>
     * 无限子弹生效时本模组会取消它 —— 否则「换配件卸一匣 → 弹匣又被补满」就是刷弹药。
     */
    public void dropAllAmmo(net.minecraft.world.entity.player.Player player,
                            net.minecraft.world.item.ItemStack gunItem) {
        throw new UnsupportedOperationException("compile-time stub");
    }

    /**
     * 主动卸弹 / 脚本卸弹的结算入口（卸出弹匣与膛内那一发，按需返还成弹药物品）。
     * <p>
     * 无限子弹生效时本模组会把它变成「一发都没卸出」—— 否则「卸弹 → 拿一堆实弹 → 弹匣又被补满」
     * 同样能刷弹药。
     */
    public int unloadAmmo(net.minecraft.world.item.ItemStack gunItem,
                          net.minecraft.world.entity.LivingEntity shooter,
                          boolean unloadBarrel, int amount) {
        throw new UnsupportedOperationException("compile-time stub");
    }
}
