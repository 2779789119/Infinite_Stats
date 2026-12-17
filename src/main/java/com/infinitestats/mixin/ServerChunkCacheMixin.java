package com.infinitestats.mixin;

import com.infinitestats.handler.DefenseHandler;
import net.minecraft.world.entity.Entity;
import net.minecraft.server.level.ServerChunkCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 网络追踪层的否决（直接移除入口）：受保护的存活玩家被 {@code ServerChunkCache#removeEntity}
 * 直接摘除追踪时取消，避免对方绕过 {@code Entity#remove} 让玩家对整个服务器「隐身」。
 * <p>
 * 正常流程里本方法由 {@code ServerLevel.EntityCallbacks#onTrackingEnd} 调用，此时实体已被标记
 * {@code isRemoved()}；直接在存活玩家身上调用才会命中这里。
 */
@Mixin(ServerChunkCache.class)
public abstract class ServerChunkCacheMixin {

    private static final boolean DEBUG_DEATH = Boolean.getBoolean("infinitestats.debugDeath");

    @Inject(
            method = "removeEntity(Lnet/minecraft/world/entity/Entity;)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void infinitestats$vetoTrackingRemoval(Entity entity, CallbackInfo ci) {
        if (!DefenseHandler.shouldVetoForcedIntervention(entity)) return;
        if (DEBUG_DEATH) {
            System.out.println("[infinitestats] veto chunk-tracking removal for guarded player: "
                    + entity.getName().getString());
        }
        ci.cancel();
    }
}
