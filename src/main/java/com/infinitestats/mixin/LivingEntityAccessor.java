package com.infinitestats.mixin;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import javax.annotation.Nullable;

/**
 * 暴露 {@link LivingEntity} 的 {@code dropAllDeathLoot}。
 * <p>
 * 用途：真伤击杀时如果 {@code LivingDeathEvent} 被第三方取消（复活词条 / 死亡拦截），
 * 原版 {@code die()} 会在事件之后立刻 {@code return}，战利品表、装备掉落、经验、
 * {@code LivingDropsEvent} 全部跳过；随后 {@code AttackHandler.forceKill} 会移除实体，
 * 结果就是「无掉落、无经验」。所以需要在移除前手动补一次掉落结算。
 * <p>
 * 这个方法在 1.20.1 里是 {@code protected}，没有公开入口，只能开访问器。
 * 它内部已经包含 {@code dropExperience()} 与 {@code ForgeHooks.onLivingDrops}，
 * 因此只需要调用这一个方法。
 */
@Mixin(LivingEntity.class)
public interface LivingEntityAccessor {

    /** 等价于原版 {@code die()} 里的 {@code this.dropAllDeathLoot(source)}。 */
    @Invoker("dropAllDeathLoot")
    void infinitestats$dropAllDeathLoot(DamageSource source);

    /**
     * 原版 {@code onEffectAdded}：把效果写进激活效果表之后，补上属性修饰符并标记同步。
     * <p>
     * 攻击附带效果需要绕过 {@code canBeAffected}（效果免疫 / {@code MobEffectEvent.Applicable}）
     * 与 {@code MobEffectEvent.Added}（其它模组在事件里移除效果），所以不能走 {@code addEffect}；
     * 但直接改 map 又不会应用属性修饰符，因此从这里补上原版结算。
     */
    @Invoker("onEffectAdded")
    void infinitestats$onEffectAdded(MobEffectInstance instance, @Nullable Entity source);

    /**
     * 血量同步项的键。1.20.1 的 {@code getHealth()} / {@code setHealth()} 实际读写的都是
     * {@code entityData} 里这一项，并不是实体上的独立字段。
     * <p>
     * 部分 Boss 会覆盖 {@code setHealth} / {@code hurt} 来锁血；用访问器拿到这个键后
     * 直接写 {@code entityData}，即可绕开被覆盖的方法（且客户端同步仍然正常）。
     */
    @Accessor("DATA_HEALTH_ID")
    static EntityDataAccessor<Float> infinitestats$healthAccessor() {
        throw new AssertionError("Mixin accessor not applied");
    }
}
