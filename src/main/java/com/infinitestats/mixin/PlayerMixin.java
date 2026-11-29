package com.infinitestats.mixin;

import com.infinitestats.world.PrivateDimensionState;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 私人维度的「不消耗饥饿」。
 *
 * <p>只在 {@code Player#causeFoodExhaustion} 这一处拦：所有让饥饿值上涨的途径
 * （移动、挖掘、攻击、跳跃……）最终都会走它，而自然回血走的是 {@code FoodData.tick}，
 * 不受影响 —— 比直接取消 {@code FoodData#tick} 温和得多。</p>
 */
@Mixin(Player.class)
public abstract class PlayerMixin {

    @Inject(method = "causeFoodExhaustion", at = @At("HEAD"), cancellable = true)
    private void infinitestats$noHunger(float exhaustion, CallbackInfo ci) {
        if (PrivateDimensionState.hunger) return;
        Player self = (Player) (Object) this;
        if (PrivateDimensionState.isPrivateLevel(self.level())) {
            ci.cancel();
        }
    }
}
