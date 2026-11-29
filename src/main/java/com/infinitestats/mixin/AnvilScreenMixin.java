package com.infinitestats.mixin;

import com.infinitestats.crafting.PortableAnvilMenu;
import net.minecraft.client.gui.screens.inventory.AnvilScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Abilities;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 随身铁砧界面：不再显示「过于昂贵」。
 * <p>
 * 原版 {@code AnvilScreen#renderLabels} 只看 {@code menu.getCost() >= 40} 就显示
 * {@code container.repair.expensive}。随身铁砧既然取消了门槛，界面也必须同步放开，
 * 否则会出现「界面写着过于昂贵、其实能点」的矛盾（消耗数字本身由服务端同步，已经是封顶后的值）。
 * <p>
 * <b>为什么不改那个常量 40</b>：{@code @ModifyConstant} 是这块最常见的撞车点。
 * 实测整合包里「不昂贵」（ante）的 {@code AnvilScreenMixin#mixinLimitInt} 也改同一处常量、
 * {@code require = 1}，同优先级下 mixin 会判冲突并跳过它的注入，它的 require 检查随即失败，
 * 抛 {@code InjectionError} 让游戏启动即崩（崩在 FancyMenu 加载 {@code AnvilScreen} 类的瞬间）。
 * <p>
 * 这里改为替换 {@code renderLabels} 里唯一一次 {@code LocalPlayer#getAbilities()}：
 * 随身铁砧的玩家若不是创造模式，就返回一个 {@code instabuild = true} 的共享能力表，
 * 于是 {@code !instabuild} 恒为 false，走「显示真实消耗数字」的分支 —— 与创造模式看到的一致。
 * 该注入点是「取能力表的调用」，与任何 {@code @ModifyConstant} 的锚点都不同，
 * 与 ante、Apotheosis 等改门槛的模组可以共存。
 */
@Mixin(AnvilScreen.class)
public abstract class AnvilScreenMixin {

    /**
     * 仅用于骗过 {@code renderLabels} 的创造模式判断；只读 {@code instabuild}，全屏共享一份即可。
     */
    private static final Abilities INFINITESTATS$CREATIVE_LIKE = new Abilities();

    static {
        INFINITESTATS$CREATIVE_LIKE.instabuild = true;
    }

    /**
     * {@code require = 0}：界面文案属于锦上添花，万一别处把这次调用整段换掉，
     * 宁可退化为原版「过于昂贵」，也不要让整个客户端起不来。
     */
    @Redirect(
            method = "renderLabels",
            require = 0,
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/player/LocalPlayer;getAbilities()Lnet/minecraft/world/entity/player/Abilities;"))
    private Abilities infinitestats$portableCostLabel(LocalPlayer player) {
        Abilities abilities = player.getAbilities();
        if (abilities.instabuild || !infinitestats$isPortable()) {
            return abilities;
        }
        return INFINITESTATS$CREATIVE_LIKE;
    }

    private boolean infinitestats$isPortable() {
        return ((AnvilScreen) (Object) this).getMenu() instanceof PortableAnvilMenu;
    }
}
