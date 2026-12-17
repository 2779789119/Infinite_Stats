package com.infinitestats.mixin;

import com.infinitestats.handler.DefenseHandler;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 同步血量数据的写入侧防护（服务端 + 客户端都生效）。
 * <p>
 * 原先「无敌」只在 {@code getHealth} 读取侧返回满血、在 {@code tick} 末尾把同步数据校准回满值，
 * 「禁疗」只在 {@code tick} 头部做基线对账：外部直接 {@code entityData.set(DATA_HEALTH_ID, ...)}
 * 时，错误数值在被校准/对账之前（最多 1 tick）仍会被同步给客户端、或被同一 tick 内的其它逻辑读到。
 * <p>
 * 这里挂在 {@code SynchedEntityData#set(EntityDataAccessor, Object, boolean)} 这个写入总入口上，
 * 只针对血量键，且只拦「非法写入」：
 * <ul>
 *   <li>无敌开启的玩家：拒绝任何小于满值的写入（含 NaN / 负数），只允许写入满值；</li>
 *   <li>禁疗期间的目标：拒绝高于基线的血量上调写入；扣血照常放行。</li>
 * </ul>
 * 网络包到达客户端走的是 {@code assignValues}（不经过 {@code set}），但客户端读血量同样经过
 * {@link InvincibilityMixin} 的 {@code getHealth} 兜底，因此两端表现一致。
 */
@Mixin(SynchedEntityData.class)
public abstract class SynchedEntityDataMixin {

    @Shadow
    @Final
    private Entity entity;

    @Inject(
            method = "set(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;Z)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void infinitestats$guardHealthWrite(EntityDataAccessor<?> accessor, Object value, boolean force,
                                                CallbackInfo ci) {
        if (!(this.entity instanceof LivingEntity living)) return;
        if (living.level() == null) return;
        EntityDataAccessor<Float> healthKey = LivingEntityAccessor.infinitestats$healthAccessor();
        if ((Object) accessor != (Object) healthKey) return;
        if (!(value instanceof Float newHealth)) return;
        if (DefenseHandler.shouldBlockSyncedHealthWrite(living, newHealth)) {
            ci.cancel();
        }
    }
}
