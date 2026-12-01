package com.infinitestats.mixin;

import com.infinitestats.world.PrivateDimensionState;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 私人维度的「固定时间 / 固定天气」。
 *
 * <h2>为什么改这三个方法就够了</h2>
 * 1.20.1 里 {@code Level#isRaining()} / {@code isThundering()} / {@code getSkyDarken()} 全部
 * <b>基于</b> {@link Level#getRainLevel(float)} 与 {@link Level#getThunderLevel(float)} 的返回值，
 * 客户端渲染雨雪、天空变暗也读这两个方法 —— 所以只要在这里按设置返回，
 * 服务端逻辑（火焰熄灭、生物行为）和客户端画面会一起变，不用另外发天气包。
 * <p>
 * 时间同理：{@code getTimeOfDay}（决定天空颜色与刷怪光照）内部就是取 {@code getDayTime()}。
 * <p>
 * 三个注入点都在渲染 / tick 热路径上，所以第一行都是「设置没开就立刻返回」，
 * 只有真的开启时才会去做维度判定。
 */
@Mixin(Level.class)
public abstract class LevelMixin {

    @Inject(method = "getDayTime", at = @At("RETURN"), cancellable = true)
    private void infinitestats$fixedDayTime(CallbackInfoReturnable<Long> cir) {
        if (!PrivateDimensionState.fixedTime) return;
        if (!PrivateDimensionState.isPrivateLevel((Level) (Object) this)) return;
        cir.setReturnValue(PrivateDimensionState.fixedDayTime);
    }

    @Inject(method = "getRainLevel", at = @At("RETURN"), cancellable = true)
    private void infinitestats$fixedRainLevel(float partialTick, CallbackInfoReturnable<Float> cir) {
        int mode = PrivateDimensionState.weatherMode;
        if (mode == PrivateDimensionState.WEATHER_FOLLOW) return;
        if (!PrivateDimensionState.isPrivateLevel((Level) (Object) this)) return;
        cir.setReturnValue(mode == PrivateDimensionState.WEATHER_CLEAR ? 0.0F : 1.0F);
    }

    @Inject(method = "getThunderLevel", at = @At("RETURN"), cancellable = true)
    private void infinitestats$fixedThunderLevel(float partialTick, CallbackInfoReturnable<Float> cir) {
        int mode = PrivateDimensionState.weatherMode;
        if (mode == PrivateDimensionState.WEATHER_FOLLOW) return;
        if (!PrivateDimensionState.isPrivateLevel((Level) (Object) this)) return;
        cir.setReturnValue(mode == PrivateDimensionState.WEATHER_THUNDER ? 1.0F : 0.0F);
    }
}
