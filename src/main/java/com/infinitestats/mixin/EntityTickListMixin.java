package com.infinitestats.mixin;

import com.infinitestats.handler.DefenseHandler;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTickList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 服务端 tick 集合层的否决：受保护玩家被直接摘出 {@link EntityTickList} 时取消。
 * <p>
 * {@code Entity#remove} / {@code setRemoved} 已经被 {@link PlayerRemovalGuardMixin} 否决，
 * 但对方可以绕过移除流程，直接调 {@code EntityTickList#remove(player)}（或经由实体回调的
 * {@code onTickingEnd}）让玩家不再被服务端 tick，表现成「角色还在列表里却像植物人」。
 * 这里补上这一层的否决。
 * <p>
 * 正常死亡重生、登出、切维度、区块卸载在进入本方法前实体已被标记 {@code isRemoved()}，
 * 由 {@link DefenseHandler#shouldVetoForcedIntervention} 统一放行。
 */
@Mixin(EntityTickList.class)
public abstract class EntityTickListMixin {

    private static final boolean DEBUG_DEATH = Boolean.getBoolean("infinitestats.debugDeath");

    @Inject(
            method = "remove(Lnet/minecraft/world/entity/Entity;)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void infinitestats$vetoTickListRemoval(Entity entity, CallbackInfo ci) {
        if (!DefenseHandler.shouldVetoForcedIntervention(entity)) return;
        if (DEBUG_DEATH) {
            System.out.println("[infinitestats] veto tick-list removal for guarded player: "
                    + entity.getName().getString());
        }
        ci.cancel();
    }
}
