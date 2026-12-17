package com.infinitestats.mixin;

import com.infinitestats.handler.DefenseHandler;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 网络追踪层的否决（实体回调入口）：受保护的存活玩家被直接触发
 * {@code ServerLevel.EntityCallbacks#onTrackingEnd} 时取消。
 * <p>
 * 这一步正常会做两件事：停止区块网络追踪、把玩家从服务端玩家列表摘掉。正常移除流程在进入
 * 本方法前实体已被标记 {@code isRemoved()}，由统一判定放行；只拦「玩家还活着、也没走移除流程」
 * 却被直接摘追踪的情况。
 */
@Mixin(targets = "net.minecraft.server.level.ServerLevel$EntityCallbacks")
public abstract class ServerLevelEntityCallbacksMixin {

    private static final boolean DEBUG_DEATH = Boolean.getBoolean("infinitestats.debugDeath");

    @Inject(
            method = "onTrackingEnd(Lnet/minecraft/world/entity/Entity;)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void infinitestats$vetoTrackingEnd(Entity entity, CallbackInfo ci) {
        if (!DefenseHandler.shouldVetoForcedIntervention(entity)) return;
        if (DEBUG_DEATH) {
            System.out.println("[infinitestats] veto tracking-end for guarded player: "
                    + entity.getName().getString());
        }
        ci.cancel();
    }
}
