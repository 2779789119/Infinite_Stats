package com.infinitestats.mixin;

import com.infinitestats.compat.CompatToggles;
import com.tacz.guns.api.item.gun.AbstractGunItem;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * TACZ 联动「无限子弹」—— 堵住「卸弹换成一堆真子弹」的两条口子。
 * <p>
 * 装了「无限子弹」之后弹匣会被本模组补满，于是任何「把弹匣里的子弹变成真的弹药物品」的路径
 * 都成了刷弹药机。TACZ 1.2.0（1.21.1）有<b>两条</b>这样的路径，各拦一个注入点：
 * <ol>
 *   <li>{@code dropAllAmmo(Player, ItemStack)}：<b>更换弹匣类配件</b>时被调用
 *       （{@code ClientMessageRefitGun} / {@code ClientMessageUnloadAttachment} 一路下来），
 *       把弹匣里的子弹卸成弹药物品塞进背包再清零；</li>
 *   <li>{@code unloadAmmo(ItemStack, LivingEntity, boolean, int)}：1.21.1 新增的<b>主动卸弹</b>
 *       （默认 {@code U} 键）与枪械脚本卸弹的结算入口，同样会把卸出的子弹返还成弹药物品。
 *       拦这个四参数重载就够了 —— 三参数版本与脚本 API 都委托给它（{@code return unloadAmmo(gunItem, shooter, true, -1);}），
 *       一处取消即全覆盖。</li>
 * </ol>
 * 取消后弹匣保持原样、也不产出任何弹药物品；玩家本来就不需要卸弹（弹匣恒满）。
 * <p>
 * 这里 import 的 {@code AbstractGunItem} 来自本仓库的编译期存根（{@code src/compatApiStub/java}，
 * 运行时永远不存在）：注解处理器要求目标类在编译期可见，而 TACZ 只是可选联动。
 * mixin JSON 里配了 {@code InfiniteStatsMixinPlugin}，没装 TACZ 时这个 Mixin 不会被应用；
 * 注入点本身可选（{@code require = 0}），用的是 TACZ 自己的成员名，因此 {@code remap = false}。
 */
@Mixin(value = AbstractGunItem.class, remap = false)
public abstract class TaczGunItemMixin {

    /** 卸弹（弹匣 → 背包，换配件时触发）；无限子弹时不让它执行。 */
    @Inject(method = "dropAllAmmo", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void infinitestats$blockUnloadWithInfiniteAmmo(Player player, ItemStack gunItem, CallbackInfo ci) {
        if (CompatToggles.infiniteAmmo(player)) {
            ci.cancel();
        }
    }

    /**
     * 主动卸弹 / 脚本卸弹：无限子弹时报告「一发都没卸出」。
     * <p>
     * 用空返回值取消而不是直接 {@code ci.cancel()}：方法有返回值，返回值取不到会让 Mixin
     * 在部分版本上直接报错；返回 0 与原实现「没卸出任何子弹」的语义完全一致。
     */
    @Inject(
            method = "unloadAmmo(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/LivingEntity;ZI)I",
            at = @At("HEAD"),
            cancellable = true,
            require = 0,
            remap = false
    )
    private void infinitestats$blockActiveUnload(ItemStack gunItem, LivingEntity shooter, boolean unloadBarrel,
                                                 int amount, CallbackInfoReturnable<Integer> cir) {
        if (CompatToggles.infiniteAmmo(shooter)) {
            cir.setReturnValue(0);
        }
    }
}
