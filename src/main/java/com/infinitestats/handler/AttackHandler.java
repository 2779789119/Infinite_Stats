package com.infinitestats.handler;

import com.infinitestats.mixin.LivingEntityAccessor;
import com.infinitestats.util.HealthWriteBypass;
import com.infinitestats.util.diag.Diag;
import com.infinitestats.util.diag.Outcome;
import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.StatCategory;
import com.infinitestats.stats.StatType;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.CombatRules;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.living.LivingDeathEvent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * 攻击类属性处理器
 * 处理：暴击、护甲穿透、弹射物伤害、生命偷取、范围吸血、法力窃取
 */
public class AttackHandler implements StatEffectHandler {

    /**
     * 本模组"直接伤害"（历史通用类型）使用的自定义伤害类型。
     * bypasses_armor=true 保留"无视护甲"语义；以玩家为来源实体，
     * 使击杀经由 die(playerSource) 正确归属玩家（掉落物 + 成就/进度/FTB任务）。
     */
    public static final ResourceKey<DamageType> DIRECT_DAMAGE =
            ResourceKey.create(Registries.DAMAGE_TYPE, new ResourceLocation("infinitestats", "direct_damage"));

    /** 各类额外伤害的专属通道类型：效果/标签与 direct_damage 一致，仅用于区分来源与死亡消息。 */
    public static final ResourceKey<DamageType> TRUE_DAMAGE =
            ResourceKey.create(Registries.DAMAGE_TYPE, new ResourceLocation("infinitestats", "true_damage"));
    public static final ResourceKey<DamageType> DAMAGE_REFLECTION =
            ResourceKey.create(Registries.DAMAGE_TYPE, new ResourceLocation("infinitestats", "damage_reflection"));
    public static final ResourceKey<DamageType> EXECUTE =
            ResourceKey.create(Registries.DAMAGE_TYPE, new ResourceLocation("infinitestats", "execute"));
    public static final ResourceKey<DamageType> SCOPE_ATTACK =
            ResourceKey.create(Registries.DAMAGE_TYPE, new ResourceLocation("infinitestats", "scope_attack"));
    public static final ResourceKey<DamageType> LIFE_STEAL_AOE =
            ResourceKey.create(Registries.DAMAGE_TYPE, new ResourceLocation("infinitestats", "life_steal_aoe"));

    /** 本模组全部额外伤害通道类型（用于重入判定 / 统一构造 DamageSource）。 */
    private static final List<ResourceKey<DamageType>> INTERNAL_DAMAGE_TYPES = List.of(
            DIRECT_DAMAGE, TRUE_DAMAGE, DAMAGE_REFLECTION, EXECUTE, SCOPE_ATTACK, LIFE_STEAL_AOE);

    /** 与 StatEventHandler 共用同一个排查开关：-Dinfinitestats.debugTrueDamage=true */
    private static final boolean DEBUG_TRUE_DAMAGE =
            Boolean.getBoolean("infinitestats.debugTrueDamage");

    /**
     * 「重放死亡事件」的防重入标记。
     * <p>
     * 重放会再次触发所有监听器；如果某个监听器在事件里反过来调用 {@code hurt} / {@code die}，
     * 就会形成嵌套重放。用这个标记把重放限制在单层。
     */
    private static final ThreadLocal<Boolean> REPLAYING_DEATH =
            ThreadLocal.withInitial(() -> false);

    /**
     * 判断伤害来源是否为本模组的"直接伤害"通道（任一内部额外伤害类型），用于防止范围/真实伤害二次
     * 触发 StatEventHandler 的玩家攻击逻辑造成递归与无限循环。
     */
    public static boolean isDirectDamageSource(DamageSource src) {
        if (src == null) return false;
        for (ResourceKey<DamageType> type : INTERNAL_DAMAGE_TYPES) {
            if (src.is(type)) return true;
        }
        return false;
    }

    // 一次 hurt 的两个 Forge 阶段用目标与同一个 DamageSource 配对；次级攻击各自独立。
    private static final ThreadLocal<Map<LivingEntity, Map<DamageSource, Float>>> PENDING_TRUE_DAMAGE =
            ThreadLocal.withInitial(IdentityHashMap::new);

    /**
     * 一次 hurt 的「原始伤害」快照，由 {@code LivingHurtEvent} 的 HIGHEST 阶段写入。
     * <p>
     * 真伤基数必须取「攻击方本来该打出的伤害」：在 HIGHEST 这个时间点，{@code getAmount()}
     * 还没有被任何模组的限伤 / 减伤 / 易伤动过。若等到 LivingDamageEvent 再读，拿到的已经是
     * 受击方防御的结算结果，真伤就会跟着被削 —— 这正是要避免的。
     */
    private static final ThreadLocal<Map<LivingEntity, Map<DamageSource, Float>>> RAW_HURT =
            ThreadLocal.withInitial(IdentityHashMap::new);

    /**
     * 把伤害数值归一：NaN 视为「没有伤害」，无穷大夹到 float 上限。
     * <p>
     * 无限加点允许把攻击力推到 float 精度之外，这时属性读取会返回
     * {@link Float#POSITIVE_INFINITY}。直接丢弃的表现是「点得越高真伤反而消失」；
     * 夹到上限后，后续 {@code hp - dmg} 用 double 计算仍是有限负数，判死逻辑照常工作。
     */
    public static float sanitizeAmount(float amount) {
        if (Float.isNaN(amount) || amount <= 0) return 0;
        return Float.isInfinite(amount) ? Float.MAX_VALUE : amount;
    }

    public static float calculateTrueDamage(PlayerStats stats, float baseDamage) {
        float percent = stats.getStatValue("true_damage");
        // 只挡 NaN 与非正数：Infinity 是「伤害高到溢出」，必须继续算，不能当成无伤害
        if (!(baseDamage > 0) || !(percent > 0) || Float.isNaN(percent)) return 0;
        double dmg = (double) sanitizeAmount(baseDamage) * percent;
        if (Double.isNaN(dmg)) return 0;
        return (float) Math.min(Float.MAX_VALUE, dmg);
    }

    /** 记录本次 hurt 的原始伤害（HIGHEST 阶段）。 */
    public static void rememberRawHurt(LivingEntity target, DamageSource source, float amount) {
        float value = sanitizeAmount(amount);
        if (value <= 0) return;
        RAW_HURT.get().computeIfAbsent(target, ignored -> new IdentityHashMap<>()).put(source, value);
    }

    /** 取走本次 hurt 的原始伤害快照；没有快照时返回 0，调用方回退到事件里的数值。 */
    public static float takeRawHurt(LivingEntity target, DamageSource source) {
        Map<LivingEntity, Map<DamageSource, Float>> byTarget = RAW_HURT.get();
        Map<DamageSource, Float> hits = byTarget.get(target);
        if (hits == null) return 0;
        Float amount = hits.remove(source);
        if (hits.isEmpty()) byTarget.remove(target);
        return amount == null ? 0 : amount;
    }

    /**
     * 攻击者侧的近战面板伤害估算：面板攻击力 × 蓄力系数 + 附魔伤害加成。
     * <p>
     * 为什么需要它：有些模组（例如 LegendaryMonsters）的「单次伤害上限 / 减伤」是在实体自己的
     * {@code hurt()} 覆盖里改 amount 的，发生在 Forge 的 {@code LivingHurtEvent} <b>之前</b>，
     * 任何事件里读到的数值都已经被钳过。真伤要无视这类限伤，基数就只能自己按攻击者面板算。
     * <p>
     * 与 vanilla {@code Player#attack} 的口径保持一致，只是不含原版暴击（暴击由本模组的
     * 暴击倍率另行处理，且事件链上会用 {@code max(快照, 面板估算)} 兜住）。
     */
    public static float estimateMeleeDamage(ServerPlayer player, LivingEntity target) {
        float base = (float) player.getAttributeValue(Attributes.ATTACK_DAMAGE);
        base *= player.getAttackStrengthScale(0.5f);
        base += net.minecraft.world.item.enchantment.EnchantmentHelper
                .getDamageBonus(player.getMainHandItem(), target.getMobType());
        // 面板估算同样是「越高越可能溢出」，溢出按上限算，不要回落到 0
        return sanitizeAmount(base);
    }

    /**
     * 估算这次攻击「本来该打出的伤害」，供真伤取基数。
     * <p>
     * 取 HIGHEST 阶段的原始伤害快照（可能已被目标在 {@code hurt()} 里钳过）与攻击者面板估算的
     * <b>较大值</b>：面板估算不会被任何限伤影响，快照则能带上原版暴击 / 附魔之外的加成。
     * 两者取大，既不会被限伤压小，也不会因为面板估算偏低而缩水。
     */
    public static float calculateProjectedTrueDamage(ServerPlayer player, PlayerStats stats,
                                                     net.minecraftforge.event.entity.living.LivingHurtEvent event) {
        float raw = takeRawHurt(event.getEntity(), event.getSource());
        float base = resolveTrueDamageBase(player, event.getEntity(), event.getSource(), raw, event.getAmount());
        boolean isProjectile = event.getSource().getDirectEntity() instanceof Projectile;
        boolean isFullAttack = player.getAttackStrengthScale(0.5f)
                > com.infinitestats.Config.FULL_CHARGE_THRESHOLD.get().floatValue();
        float projected = base
                * calculateCritMultiplier(player, stats, isFullAttack)
                * calculateProjectileBonus(stats, isProjectile);
        return calculateTrueDamage(stats, projected);
    }

    /**
     * 攻击者侧独立估算：不采信目标事件里的数值（模组常在自己的 {@code hurt()} 覆写里先做
     * 单次伤害上限 / 减伤再 {@code super.hurt}，事件里拿到的已经被压低），按攻击者自身属性算基数：
     * <ul>
     *   <li>近战直击：{@link #estimateMeleeDamage}（攻击力面板 × 蓄力 + 附魔伤害）；</li>
     *   <li>箭矢（{@link AbstractArrow}）：箭自身的 {@code getBaseDamage()}（已包含弓 / 力量附魔等），
     *       无效时回退攻击力面板；</li>
     *   <li>其它弹射物 / 玩家技能：攻击力面板（不乘蓄力）。</li>
     * </ul>
     */
    public static float estimateAttackerDamage(ServerPlayer player, LivingEntity target, DamageSource source) {
        if (player == null || source == null) return 0f;
        Entity direct = source.getDirectEntity();
        if (direct instanceof ServerPlayer) {
            return estimateMeleeDamage(player, target);
        }
        float panel = sanitizeAmount((float) player.getAttributeValue(Attributes.ATTACK_DAMAGE));
        if (direct instanceof AbstractArrow arrow) {
            float arrowBase = sanitizeAmount((float) arrow.getBaseDamage());
            return arrowBase > 0 ? arrowBase : panel;
        }
        // 其它弹射物（枪弹 / 投掷物 / 法术）与无直接来源的玩家技能：用攻击力面板兜底
        return panel;
    }

    /**
     * 真伤基数解析：取所有可用来源的最大值。
     * <p>
     * 可用来源：HIGHEST 阶段的原始伤害快照（可能已被目标 hurt() 钳过）、攻击者侧独立估算
     * （{@link #estimateAttackerDamage}，任何玩家来源都参与，保证限伤压不低真伤基数）、
     * 事件里的数值（{@code eventAmount}，作为下限参与取大）。配置
     * {@code Combat.trueDamageBaseTakeMax} 关闭时退回旧口径（只取快照与事件值）。
     *
     * @param rawBase     {@link #takeRawHurt} 取出的原始快照，可为 0（表示缺失）
     * @param eventAmount 事件里读到的数值，作为回退来源
     */
    public static float resolveTrueDamageBase(ServerPlayer player, LivingEntity target,
                                              DamageSource source, float rawBase, float eventAmount) {
        float base = sanitizeAmount(rawBase > 0 ? rawBase : eventAmount);
        float estimated = estimateAttackerDamage(player, target, source);
        if (estimated > 0) {
            base = Math.max(base, sanitizeAmount(estimated));
        }
        boolean takeMax;
        try {
            takeMax = com.infinitestats.Config.TRUE_DAMAGE_BASE_TAKE_MAX.get();
        } catch (Throwable ignored) {
            takeMax = true;
        }
        if (takeMax && eventAmount > 0) {
            base = Math.max(base, sanitizeAmount(eventAmount));
        }
        return sanitizeAmount(base);
    }

    public static void rememberTrueDamage(LivingEntity target, DamageSource source, float amount) {
        float value = sanitizeAmount(amount);
        if (value <= 0) return;
        PENDING_TRUE_DAMAGE.get().computeIfAbsent(target, ignored -> new IdentityHashMap<>()).put(source, value);
    }

    public static float takeTrueDamage(LivingEntity target, DamageSource source) {
        var byTarget = PENDING_TRUE_DAMAGE.get();
        var hits = byTarget.get(target);
        if (hits == null) return 0;
        Float amount = hits.remove(source);
        if (hits.isEmpty()) byTarget.remove(target);
        return amount == null ? 0 : amount;
    }

    public static void clearPendingTrueDamage() {
        PENDING_TRUE_DAMAGE.remove();
        RAW_HURT.remove();
        clearExtraStrikeBudget();
    }

    @Override
    public String getId() {
        return "attack";
    }

    @Override
    public StatType[] getSupportedStats() {
        return StatType.getByCategory(StatCategory.ATTACK);
    }

    @Override
    public void onTick(ServerPlayer player, PlayerStats stats, long tickCount) {
        // 排斥：持续推开周围的敌对生物与它们射出的弹射物
        applyRepulsion(player, stats, tickCount);
    }

    @Override
    public void onLogin(ServerPlayer player, PlayerStats stats) {
        // 无需初始化
    }

    @Override
    public void onRespawn(ServerPlayer player, PlayerStats stats) {
        // 无需处理
    }

    @Override
    public void onDimensionChange(ServerPlayer player, PlayerStats stats) {
        // 无需处理
    }

    @Override
    public boolean isEnabled() {
        return true;
    }

    /**
     * 计算暴击伤害倍率
     */
    public static float calculateCritMultiplier(ServerPlayer player, PlayerStats stats, boolean isFullAttack) {
        if (!isFullAttack) return 1.0f;

        float critChance = stats.getStatValue(StatType.fromId("crit_chance"));
        critChance = Math.min(critChance, com.infinitestats.Config.CRIT_CHANCE_CAP.get().floatValue());
        if (critChance > 0 && player.getRandom().nextFloat() < critChance) {
            float critDamage = stats.getStatValue(StatType.fromId("crit_damage"));
            return com.infinitestats.Config.CRIT_BASE_MULTIPLIER.get().floatValue() + critDamage;
        }
        return 1.0f;
    }

    /**
     * 计算护甲穿透增伤
     */
    public static float applyArmorPenetration(PlayerStats stats, LivingEntity target,
                                             DamageSource source, float amount) {
        float penCap = com.infinitestats.Config.ARMOR_PENETRATION_CAP.get().floatValue();
        float penetration = Math.min(penCap, Math.max(0, stats.getStatValue("armor_penetration")));
        if (penetration == 0 || amount <= 0 || source.is(DamageTypeTags.BYPASSES_ARMOR)) return amount;
        return compensateArmor(amount, target.getArmorValue(),
                (float) target.getAttributeValue(Attributes.ARMOR_TOUGHNESS), penetration);
    }

    public static float compensateArmor(float amount, float armor, float toughness, float penetration) {
        if (armor <= 0 || penetration <= 0 || !Float.isFinite(amount)) return amount;
        float desired = CombatRules.getDamageAfterAbsorb(amount,
                armor * (1 - Math.min(1, penetration)), toughness);
        // LivingHurt 在原版护甲结算之前发生，反求输入以得到穿透后的实际伤害。
        float low = amount;
        float high = Math.max(amount, desired * 5);
        for (int i = 0; i < 32; i++) {
            float mid = low + (high - low) * 0.5f;
            if (CombatRules.getDamageAfterAbsorb(mid, armor, toughness) < desired) low = mid;
            else high = mid;
        }
        return high;
    }

    /**
     * 计算弹射物伤害增伤
     */
    public static float calculateProjectileBonus(PlayerStats stats, boolean isProjectile) {
        if (!isProjectile) return 1.0f;
        return 1.0f + stats.getStatValue(StatType.fromId("projectile_damage"));
    }

    /**
     * 应用生命偷取效果
     *
     * @param damageAmount 结算后的实际伤害（护甲 / 减伤已扣除）。传入面板伤害会导致
     *                     打高护甲或带限伤的目标时严重虚高，调用点见
     *                     {@code StatEventHandler#onLivingDamage}。
     */
    public static void applyLifeSteal(ServerPlayer player, PlayerStats stats, float damageAmount) {
        float lifeSteal = Math.min(stats.getStatValue(StatType.fromId("life_steal")),
                com.infinitestats.Config.LIFE_STEAL_CAP.get().floatValue());
        if (lifeSteal > 0 && damageAmount > 0) {
            DefenseHandler.healDirect(player, damageAmount * lifeSteal);
        }
    }

    /**
     * 应用范围吸血效果
     */
    public static void applyAoeLifeSteal(ServerPlayer player, PlayerStats stats, float damageAmount, LivingEntity target) {
        float aoeSteal = stats.getStatValue(StatType.fromId("life_steal_aoe"));
        if (aoeSteal <= 0 || damageAmount <= 0) return;

        double range = com.infinitestats.Config.AOE_LIFE_STEAL_RANGE.get();
        AABB area = new AABB(
                target.getX() - range, target.getY() - range, target.getZ() - range,
                target.getX() + range, target.getY() + range, target.getZ() + range
        );

        List<LivingEntity> nearby = player.level().getEntitiesOfClass(LivingEntity.class, area,
                e -> e.isAlive() && e != player && e != target && !e.isAlliedTo(player));

        float totalAoeDamage = 0;
        for (LivingEntity nearbyMob : nearby) {
            float aoeDmg = (float) (damageAmount * aoeSteal
                    * com.infinitestats.Config.AOE_LIFE_STEAL_DAMAGE_RATIO.get());
            // 使用本模组"直接伤害"通道类型（范围吸血专属类型）：命中 isDirectDamageSource，
            // 受击实体再次进入 onLivingHurt 时会被拦截，避免对周围实体造成 playerAttack
            // 伤害后反复重入攻击分支形成同步无限递归（最终 StackOverflow 并崩溃）。
            float before = nearbyMob.getHealth() + nearbyMob.getAbsorptionAmount();
            applyDirectDamage(player, nearbyMob, aoeDmg, LIFE_STEAL_AOE);
            // 只按真正被承受的伤害回血：被护甲 / 抗性 / 无敌削减或完全免疫的部分不再计入，
            // 避免出现"打不动的敌人也照常吸血"。
            totalAoeDamage += Math.max(0f,
                    before - nearbyMob.getHealth() - nearbyMob.getAbsorptionAmount());
        }

        if (totalAoeDamage > 0) {
            DefenseHandler.healDirect(player,
                    (float) (totalAoeDamage * com.infinitestats.Config.AOE_LIFE_STEAL_HEAL_RATIO.get()));
        }
    }

    /**
     * 应用真实伤害：基于本次伤害的额外真实伤害，直接削减生命（无视护甲与一切减伤）
     *
     * 注意：这是「独立结算」入口，内部仍走正式 hurt() 流程（为了有原版结算收尾），
     * 因此在该流程之外触发的限伤仍可能削减它。事件链上的真伤不走这里，
     * 而是由 {@link #calculateProjectedTrueDamage} + {@link #applyUnavoidableTrueDamage} 直接扣血。
     */
    public static void applyTrueDamage(ServerPlayer player, PlayerStats stats, float baseDamage, LivingEntity target) {
        float trueDmg = calculateTrueDamage(stats, baseDamage);
        if (trueDmg <= 0) return;

        applyDirectDamage(player, target, trueDmg, TRUE_DAMAGE);
    }

    /**
     * 真伤落地：直接扣血，完全脱离伤害管线。
     * <p>
     * 为什么不能叠加进 LivingDamageEvent.getAmount()：那样真伤仍在管线内，会被后续环节
     * 连带削减——同优先级（LOWEST）注册顺序靠后的监听器、原版在 LivingDamageEvent 之后
     * 才执行的 getDamageAfterMagicAbsorb（抗性提升 / 保护附魔）与吸收（absorption）、
     * 以及任何 Mixin 到 actuallyHurt 的「单次伤害上限（限伤）」实现。
     * <p>
     * 死亡处理按目标类型分开：
     * <ul>
     *   <li><b>非玩家目标</b>：血量扣到 0 时由本模组强制收尾死亡（{@link #forceKill}）——
     *       掉落 / 经验 / 击杀归属走 {@code die} 的正常结算；若死亡被第三方复活类模组取消，
     *       直接移除实体，保证「真伤击杀不可被别家取消」。</li>
     *   <li><b>玩家目标</b>：先过本模组的致死预拦截（自动复活），没拦住才扣血；扣到 0 走原版
     *       {@code die}，玩家死亡与重生流程保持标准（玩家实体无法像生物那样强删）。</li>
     * </ul>
     *
     * @param attacker 伤害归属玩家，不可为 null（真伤只在玩家攻击分支里产生）
     */
    public static void applyUnavoidableTrueDamage(LivingEntity target, float amount, ServerPlayer attacker) {
        applyUnavoidableTrueDamage(target, amount, attacker, TRUE_DAMAGE);
    }

    /**
     * 真伤通道落地（指定伤害通道类型）。真伤 / 反伤 / 处决各自传入自己的专属 DamageType，
     * 效果与写血流程完全一致，仅死亡来源 / 死亡消息按属性区分。
     */
    public static void applyUnavoidableTrueDamage(LivingEntity target, float amount, ServerPlayer attacker,
                                                  ResourceKey<DamageType> channel) {
        // 只挡 NaN / <=0。无穷伤害（攻击力被点到 float 溢出）必须照常结算 —— 以前这里的
        // !Float.isFinite 把 Infinity 一起丢掉了，表现为「伤害越点越高，真伤反而消失」。
        if (attacker == null || target == null) return;
        final ResourceKey<DamageType> type = channel != null ? channel : TRUE_DAMAGE;
        // 夹成 final：下面的 lambda 要捕获这个值
        final float dmg = sanitizeAmount(amount);
        if (dmg <= 0) return;
        if (target.isRemoved()) return;
        // Boss 特判：凋灵出生后的无敌帧直接清零；末影龙只认头部承伤，转由龙自己的受击/死亡流程结算（不绕龙战、不强删）
        if (target instanceof EnderDragon dragon) {
            damageEnderDragon(dragon, dmg, attacker, type);
            return;
        }
        if (target instanceof WitherBoss wither && wither.getInvulnerableTicks() > 0) {
            wither.setInvulnerableTicks(0);
        }
        final boolean playerTarget = target instanceof ServerPlayer;
        if (playerTarget && target.isDeadOrDying()) return;

        double hp = target.getHealth();
        if (hp <= 0) {
            // 非玩家目标已进入濒死 / 血量被锁 0 但尚未移除（锁血、复活词条挂在死亡边界等）：
            // 跳过 isDeadOrDying 的提前 return，直接强制收尾（已处于正常死亡动画 DYING 姿态的除外）。
            if (!playerTarget && target.getPose() != Pose.DYING) {
                if (DEBUG_TRUE_DAMAGE) {
                    System.out.println("[InfiniteStats][TrueDamage] locked-dead target="
                            + target.getName().getString() + " hp=" + hp + " -> forceKill");
                }
                forceKill(target, attacker, type);
            }
            return;
        }

        // 独立伤害通道：按属性使用各自专属的 DamageType（均带 bypasses_* 标签），
        // 不再借用 playerAttack，死亡消息 / 击杀归属 / 模组判定统一走本模组通道。
        DamageSource source = damageSource(attacker, type);

        if (target instanceof ServerPlayer victim) {
            // 格挡：真伤是直接 setHealth 扣血、完全不走 hurt() 的实现，攻击层的格挡判定接不到，
            // 必须在这里补一次。挡住就直接返回 —— 血量一点不动，也不会调用 die。
            var statsOpt = victim.getCapability(com.infinitestats.stats.PlayerStatsProvider.PLAYER_STATS);
            PlayerStats victimStats = statsOpt.orElse(null);
            // 无敌 / 复活无敌窗口：本模组的无敌同样要挡下本模组的真伤（与事件层口径一致），
            // 否则真伤会绕过事件层的无敌判定直接扣血甚至打死。
            if (victimStats != null && DefenseHandler.isDeathProtected(victim, victimStats)) {
                recordPlayerTrueDamageDenied(attacker, victim, dmg, "invincible", "true_damage");
                if (DEBUG_TRUE_DAMAGE) {
                    System.out.println("[InfiniteStats][TrueDamage] player-target invincible target="
                            + victim.getName().getString() + " dmg=" + dmg);
                }
                return;
            }
            byte avoid = victimStats != null ? DefenseHandler.tryAvoidOrRecent(victim, victimStats, source)
                    : DefenseHandler.AVOID_NONE;
            if (avoid != DefenseHandler.AVOID_NONE) {
                recordPlayerTrueDamageDenied(attacker, victim, dmg,
                        avoid == DefenseHandler.AVOID_DODGE ? "dodge" : "block", "true_damage");
                if (victimStats != null && avoid != DefenseHandler.AVOID_NONE) {
                    // 闪避 / 格挡成功都触发反伤
                    DefenseHandler.applyAvoidReflection(victim, victimStats, dmg, source);
                }
                if (DEBUG_TRUE_DAMAGE) {
                    System.out.println("[InfiniteStats][TrueDamage] player-target blocked target="
                            + victim.getName().getString() + " by="
                            + (avoid == DefenseHandler.AVOID_DODGE ? "dodge" : "block"));
                }
                return;
            }

            // 真伤穿盾：按「不扣吸收护盾」的口径判致死，否则有盾挡着也会白耗一次复活冷却。
            boolean revived = victim.getCapability(com.infinitestats.stats.PlayerStatsProvider.PLAYER_STATS)
                    .map(stats -> DefenseHandler.handleLethalDamage(
                            victim, stats, (float) Math.min(hp, dmg), false))
                    .orElse(false);
            if (revived) {
                recordPlayerTrueDamageDenied(attacker, victim, dmg, "auto_revive", "true_damage");
                if (DEBUG_TRUE_DAMAGE) {
                    System.out.println("[InfiniteStats][TrueDamage] player-target lethal-prevented target="
                            + victim.getName().getString() + " dmg=" + dmg);
                }
                return;
            }

            // 玩家目标同样走三级写入兜底（setHealth → 底层同步数据 → 反射）：
            // 对方模组覆盖 setHealth / 锁血时，真伤仍然要扣得进去。
            float expectedHealth = (float) Math.max(0.0, hp - dmg);
            writePlayerTrueDamage(victim, expectedHealth);
            if (victimStats != null) {
                // 真伤命中后同样触发反伤（闪避/格挡已在上面拦截并返回，走到这里是真实受击）
                DefenseHandler.applyDamageReflection(victim, victimStats, dmg, attacker);
            }
            if (victim.getHealth() <= 0.0F) {
                victim.setLastHurtByPlayer(attacker);
                victim.die(source);
                // 免死 / 锁血收尾：die 被第三方取消（血量被回上来或仍卡在 0 血）时，
                // 再写回 0 并重试一次 die，打穿一次性免死；不无限重试，避免和无限免死互相卡死。
                if (!victim.isDeadOrDying() && !victim.isRemoved()) {
                    if (victim.getHealth() > 0.0F) {
                        writePlayerTrueDamage(victim, 0.0F);
                    }
                    victim.die(source);
                }
            }
            recordTrueDamageLanding(attacker, victim, dmg, hp, victim.getHealth(),
                    "player_target", "setHealth=direct");
            return;
        }

        // 期望血量：伤害高于当前血量时直接 clamp 到 0，下面的校验必须拿这个值来比。
        // 必须与 clamp 之后的 expected 比较：直接拿 hp - amount 比时，致死伤害的右边是负数，
        // 条件恒真 —— 每一次高伤秒杀都会多绕一遍，在已经 0 血的目标上触发第三方
        // 免死 / 复活 / 掉落保护逻辑，随后又被 forceKill 强杀移除。
        double expected = Math.max(0.0, hp - dmg);
        float expectedHealth = (float) expected;

        // 记录每条写血路径是否生效，方便诊断「扣血被拦在哪一步」。
        StringBuilder pathDetail = new StringBuilder();

        // 真伤专用写血通道：不经过目标的 hurt()（单次伤害上限 / 减伤常写在那里），
        // 直接 setHealth（被单次限伤时循环补扣）→ 底层同步数据 → 反射字段。
        writeTrueDamageHealth(target, expectedHealth, pathDetail);

        // 兜底兼容：部分模组会完全封锁外部直接写血（setHealth / 同步数据 / 反射字段全部无效），
        // 但目标的受击流程仍然可用。此时把剩余应扣血量转为本模组的 true_damage 伤害通道走一次 hurt，
        // 避免真伤在这些目标身上变成 0 伤害。只触发一次，不做连环扣血。
        if (target.getHealth() > expectedHealth + 1.0E-4f
                && !target.isRemoved() && !target.isDeadOrDying()) {
            float remaining = target.getHealth() - expectedHealth;
            if (remaining > 0.0f) {
                float hurtAmount = sanitizeAmount(remaining);
                pinTrueDamageHurt(target, hurtAmount);
                try {
                    target.invulnerableTime = 0;
                    target.hurt(source, hurtAmount);
                    pathDetail.append(" hurt=fallback");
                } catch (Throwable ignored) {
                    pathDetail.append(" hurt=blocked");
                } finally {
                    clearPinnedTrueDamageHurt(target);
                }
            }
        }

        // 诊断：记录真伤多层写血前后血量与实际生效路径（按目标限流），并登记下一 tick 的血量复查
        com.infinitestats.util.diag.HitDiag.onTrueDamageResult(
                target, dmg, (float) hp, target.getHealth(), expectedHealth, pathDetail.toString());
        com.infinitestats.util.diag.HitDiag.watchAfterWrite(target, target.getHealth());

        // 致死判定以「期望血量」为准：对方封锁写血时 getHealth() 可能还停在原值，
        // 但这一下按真伤数值已经致死，仍然要进入强制击杀结算（不接受锁血 / 免死拦截）。
        if (expected <= 0.0 || target.getHealth() <= 0.0F) {
            forceKill(target, attacker, type);
        }
        if (DEBUG_TRUE_DAMAGE) {
            System.out.println("[InfiniteStats][TrueDamage] landed target=" + target.getName().getString()
                    + " dmg=" + dmg + " hp=" + hp + "->" + target.getHealth()
                    + " removed=" + target.isRemoved() + " pose=" + target.getPose()
                    + " paths=" + pathDetail);
        }
        recordTrueDamageLanding(attacker, target, dmg, hp, target.getHealth(),
                "entity_target", pathDetail.toString());
    }

    /** 真伤 fallback 经 hurt() 落地时的「钉住伤害量」：目标 → 本次应扣血量。 */
    private static final ThreadLocal<Map<LivingEntity, Float>> PINNED_TRUE_DAMAGE_HURT =
            ThreadLocal.withInitial(IdentityHashMap::new);

    /** 在 hurt() 兜底期间钉住真伤应扣量，供伤害事件后的 Mixin 还原被其它模组削减的数值。 */
    public static void pinTrueDamageHurt(LivingEntity target, float amount) {
        if (target == null) return;
        float value = sanitizeAmount(amount);
        if (value > 0.0f) {
            PINNED_TRUE_DAMAGE_HURT.get().put(target, value);
        }
    }

    /** 读取当前钉住的真伤应扣量；没有返回 0。 */
    public static float peekPinnedTrueDamageHurt(LivingEntity target) {
        if (target == null) return 0.0f;
        Float value = PINNED_TRUE_DAMAGE_HURT.get().get(target);
        return value == null ? 0.0f : value;
    }

    /** 清除钉住的真伤应扣量（无论 hurt() 是否正常返回都要调用）。 */
    public static void clearPinnedTrueDamageHurt(LivingEntity target) {
        if (target == null) return;
        PINNED_TRUE_DAMAGE_HURT.get().remove(target);
    }

    /** 末影龙真伤重入保护：龙受伤事件可能反向再次进入本模组的伤害逻辑。 */
    private static final ThreadLocal<Boolean> DRAGON_TRUE_DAMAGE = ThreadLocal.withInitial(() -> false);

    /**
     * 末影龙特判：原版只认头部（{@code dragon.head}）承伤，且死亡由龙战流程结算。
     * 把真伤 / 处决转成一次对头部的 {@code direct_damage} 受击（该伤害类型带 bypasses_* 标签），
     * 走龙自己的受击与死亡流程；<b>绝不 forceKill / remove 强删</b>。
     * 血量被清到 0 且尚未进入死亡时，只补设 {@code DYING} 阶段，交给原版龙战完成后续结算。
     */
    private static void damageEnderDragon(EnderDragon dragon, float dmg, ServerPlayer attacker,
                                          ResourceKey<DamageType> channel) {
        if (dragon == null || attacker == null || dragon.isRemoved() || dragon.isDeadOrDying()) return;
        if (DRAGON_TRUE_DAMAGE.get()) return;
        DRAGON_TRUE_DAMAGE.set(true);
        try {
            DamageSource source = damageSource(attacker, channel != null ? channel : TRUE_DAMAGE);
            dragon.setLastHurtByPlayer(attacker);
            dragon.hurt(dragon.head, source, sanitizeAmount(dmg));
            if (!dragon.isDeadOrDying() && !dragon.isRemoved() && dragon.getHealth() <= 0.0F) {
                dragon.setHealth(0.0F);
                dragon.getPhaseManager().setPhase(EnderDragonPhase.DYING);
            }
        } catch (Throwable ignored) {
            // 龙特判异常不能外溢到事件总线
        } finally {
            DRAGON_TRUE_DAMAGE.remove();
        }
    }

    /**
     * 对玩家目标写真实伤害血量：复用真伤专用写血通道（setHealth 循环补扣 → 底层同步数据 → 反射字段），
     * 确保限伤 / 锁血 / 覆盖 {@code setHealth} 的玩家目标也能被真伤扣血。
     */
    private static void writePlayerTrueDamage(ServerPlayer victim, float expected) {
        writeTrueDamageHealth(victim, expected, new StringBuilder());
    }

    /** 真伤在落地阶段被玩家目标的防御挡下：记录「攻击者视角的 true_damage」判定链。 */
    private static void recordPlayerTrueDamageDenied(ServerPlayer attacker, ServerPlayer victim,
                                                      float dmg, String why, String trigger) {
        if (!com.infinitestats.util.diag.Diag.enabled()) return;
        com.infinitestats.util.diag.Diag.Trace trace = com.infinitestats.util.diag.Diag.trace(
                "true_damage", attacker.getName().getString(), trigger, attacker.tickCount);
        if (trace.isNoop()) return;
        trace.step("target_is_player", true, "target=" + victim.getName().getString())
                .step("defense", com.infinitestats.util.diag.Outcome.DENY, why + " dmg=" + dmg)
                .commit(com.infinitestats.util.diag.Outcome.DENY, why);
    }

    /** 真伤实际落地（扣血成功或已调用死亡流程）：记录每条写血路径与最终结果。 */
    private static void recordTrueDamageLanding(ServerPlayer attacker, LivingEntity target,
                                                float dmg, double hpBefore, float hpAfter,
                                                String targetType, String pathDetail) {
        if (!Diag.enabled()) return;
        Diag.Trace trace = Diag.trace("true_damage", attacker.getName().getString(),
                "apply", attacker.tickCount);
        if (trace.isNoop()) return;
        boolean changed = hpAfter < hpBefore || target.isRemoved() || target.isDeadOrDying();
        trace.step("target_type", true, targetType + " target=" + target.getName().getString())
                .step("write_path", true, pathDetail)
                .step("land", changed, "dmg=" + dmg + " hp=" + hpBefore + "->" + hpAfter
                        + " max=" + target.getMaxHealth()
                        + " dead=" + target.isDeadOrDying() + " removed=" + target.isRemoved()
                        + " pose=" + target.getPose());
        trace.commit(changed ? Outcome.PASS : Outcome.SKIP, changed ? "" : "no_health_change");
    }

    /**
     * 禁疗属性：攻击命中时对目标施加禁疗（独立功能，不再依附真实伤害）。
     * <p>
     * 是否生效由属性 {@code ban_healing} 的点数决定（并受玩家「功能开关」控制）；
     * 持续时长来自配置 {@code Combat.banHealingDuration}。
     */
    public static void applyBanHealing(ServerPlayer player, PlayerStats stats, LivingEntity target) {
        if (stats == null || target == null || target == player) return;
        if (!com.infinitestats.util.diag.Diag.toggle(
                player, stats, "ban_healing", "applyBanHealing",
                stats.isToggleActive("ban_healing"))) return;
        if (!target.isAlive() || target.isRemoved()) return;
        double seconds = com.infinitestats.Config.BAN_HEALING_DURATION.get();
        BanHealingHandler.applyBan(target, seconds, 1);
        if (DEBUG_TRUE_DAMAGE) {
            System.out.println("[InfiniteStats][BanHealing] applied target="
                    + target.getName().getString() + " seconds=" + seconds);
        }
    }

    /**
     * 构造本模组独立伤害通道的 DamageSource（指定 DamageType，所有内部类型均带 bypasses_* 标签）。
     */
    public static DamageSource damageSource(ServerPlayer attacker, ResourceKey<DamageType> channel) {
        var holder = attacker.level().registryAccess().registryOrThrow(Registries.DAMAGE_TYPE)
                .getHolderOrThrow(channel);
        return new DamageSource(holder, attacker, attacker);
    }

    /** 通用的 direct_damage 来源（历史用法保留）。 */
    public static DamageSource directDamageSource(ServerPlayer attacker) {
        return damageSource(attacker, DIRECT_DAMAGE);
    }

    /**
     * 真伤专用写血通道（不经过目标的 {@code hurt()}，因此不会被目标的单次伤害上限 / 减伤削减）：
     * <ol>
     *   <li>{@code setHealth(expected)}：正常实体一次到位；被「单次最多扣 X」限伤的实体每次只扣一部分，
     *       循环补扣直到达到期望血量或某一轮不再有进展（最多 32 轮）；</li>
     *   <li>直接写底层同步血量数据（{@code DATA_HEALTH_ID}，绕开被覆盖的 {@code setHealth}）；</li>
     *   <li>{@link HealthWriteBypass}：扫描同步项 / 反射字段写血（覆写 {@code getHealth} 的实体）。</li>
     * </ol>
     * 仍写不进去时，由调用方把剩余血量差转为本通道的 {@code hurt()} 兜底（避免被封死写血的目标变成 0 伤害）。
     *
     * @return 最终 {@code getHealth()} 是否已到达期望值
     */
    private static boolean writeTrueDamageHealth(LivingEntity target, float expected, StringBuilder pathDetail) {
        float expectedSlack = expected + 1.0E-4f;

        // 1) setHealth（单次限伤时循环补扣）
        boolean setHealthOk = target.getHealth() <= expectedSlack;
        int tries = 0;
        if (!setHealthOk) {
            for (int i = 0; i < 32; i++) {
                float before = target.getHealth();
                tries++;
                try {
                    target.setHealth(expected);
                } catch (Throwable ignored) {
                    break;
                }
                if (target.getHealth() <= expectedSlack) {
                    setHealthOk = true;
                    break;
                }
                if (target.getHealth() >= before - 1.0E-4f) {
                    break; // 本轮没有任何进展（被锁血 / 拦截），换下一条路径
                }
            }
        }
        if (setHealthOk) {
            pathDetail.append("setHealth=ok");
            return true;
        }
        pathDetail.append("setHealth=blocked");
        if (tries > 1) {
            pathDetail.append("(tries=").append(tries).append(")");
        }

        // 2) 底层同步血量数据
        try {
            target.getEntityData().set(LivingEntityAccessor.infinitestats$healthAccessor(), expected);
        } catch (Throwable ignored) {
            // 同步数据写入失败继续走反射
        }
        if (target.getHealth() <= expectedSlack) {
            pathDetail.append(" entityData=ok");
            return true;
        }
        pathDetail.append(" entityData=blocked");

        // 3) 反射 / 同步项扫描兜底
        boolean reflectOk = false;
        try {
            reflectOk = HealthWriteBypass.tryWrite(target, expected);
        } catch (Throwable ignored) {
            // 反射失败按未成功处理
        }
        pathDetail.append(" reflect=").append(reflectOk ? "ok" : "blocked");
        return target.getHealth() <= expectedSlack;
    }

    /**
     * 强制收尾真伤击杀：走 {@code die} 的正常结算（掉落 / 经验 / 击杀归属 / 成就）。
     * <p>
     * {@code die} 在 1.20.1 里自带 {@code !isRemoved() && !dead} 幂等守卫，外层原版收尾再调一次安全。
     * 正常走完会把姿态置为 {@code DYING}；若被第三方复活类模组取消（事件在 {@code die} 开头就被
     * 拦下），则停在原姿态 —— 真伤击杀不接受别家拦截，仍然移除实体，但移除前必须手动补一次
     * 死亡结算（见 {@link #settleDeathRewardsManually}），否则玩家拿不到掉落与经验。
     */
    private static void forceKill(LivingEntity target, ServerPlayer attacker, ResourceKey<DamageType> channel) {
        final ResourceKey<DamageType> type = channel != null ? channel : TRUE_DAMAGE;
        // 末影龙：不走强删 —— 转头部真伤 + DYING 阶段，让原版龙战流程完成结算（龙蛋 / 经验 / 成就）
        if (target instanceof EnderDragon dragon) {
            if (dragon.isRemoved() || dragon.isDeadOrDying()) return;
            if (attacker != null) {
                damageEnderDragon(dragon, Float.POSITIVE_INFINITY, attacker, type);
            }
            if (!dragon.isRemoved() && !dragon.isDeadOrDying()) {
                dragon.setHealth(0.0F);
                dragon.getPhaseManager().setPhase(EnderDragonPhase.DYING);
            }
            return;
        }
        if (target instanceof WitherBoss wither && wither.getInvulnerableTicks() > 0) {
            wither.setInvulnerableTicks(0);
        }
        if (target.isRemoved() || target.getPose() == Pose.DYING) return;
        // 死亡来源走调用方指定的本模组通道（真伤 / 反伤 / 处决各自类型），击杀归属仍记在攻击者名下
        DamageSource source = damageSource(attacker, type);
        target.setLastHurtByPlayer(attacker);
        try {
            target.setHealth(0.0F);
        } catch (Throwable ignored) {
            // 继续走下面的直接写血兜底
        }
        if (target.getHealth() > 0.0F) {
            // 目标封锁 setHealth 时用多层直接写血把血量压到 0（不依赖目标自身的受击结算）
            writeTrueDamageHealth(target, 0.0F, new StringBuilder());
        }
        target.die(source);
        // 正常死亡收尾：die 已经把掉落 / 经验 / 击杀归属都结算完，姿态也会被置为 DYING。
        if (target.isRemoved() || target.getPose() == Pose.DYING) return;
        // die 被第三方取消（给生物挂「复活」词条的模组、死亡拦截插件等）：原版在
        // LivingDeathEvent 之后立刻 return，掉落 / 经验 / 击杀统计全都没结算。真伤击杀
        // 仍然不接受别家拦截（继续移除实体），但必须先手动补一次死亡结算 ——
        // 否则这里 remove(KILLED) 抹掉实体后，玩家什么都拿不到。
        settleDeathRewardsManually(target, attacker, source);
        target.remove(Entity.RemovalReason.KILLED);
        // 移除被第三方拦截时补一层底层 setRemoved，保证击杀收尾不会卡在「已结算但没消失」
        if (!target.isRemoved()) {
            try {
                target.setRemoved(Entity.RemovalReason.KILLED);
            } catch (Throwable ignored) {
                // 已尽力收尾
            }
        }
    }

    /** 处决斩杀后的延迟复查记录：目标若被第三方救活 / 复活，下一 tick 再补一刀。 */
    private record PendingExecution(LivingEntity target, ServerPlayer attacker, int remainingChecks) {}

    private static final List<PendingExecution> PENDING_EXECUTIONS =
            Collections.synchronizedList(new ArrayList<>());

    /**
     * 处决斩杀：目标血量低于处决阈值且配置允许对这类目标斩杀时由 {@code StatEventHandler} 调用。
     * <p>
     * 与「处决额外伤害」不同，这里直接终结目标：
     * <ul>
     *   <li><b>非玩家目标</b>：先用 {@link HealthWriteBypass} 尝试把血量绕过 setHealth 锁直接写到 0
     *       （锁血 Boss 也吃这一下），再走 {@link #forceKill} 的正常结算（掉落 / 经验 / 击杀归属，
     *       第三方取消死亡时手动补结算并强移）；最后登记延迟复查，下一 tick 若目标被抓回 / 复活再补一刀；</li>
     *   <li><b>玩家目标</b>：走真伤通道 {@link #applyUnavoidableTrueDamage}，目标自身的无敌 / 闪避 /
     *       格挡 / 自动复活等防御链仍然生效（不做无差别强杀）。</li>
     * </ul>
     */
    public static void executeKill(ServerPlayer attacker, LivingEntity target) {
        if (attacker == null || target == null || target.isRemoved()) return;
        if (target instanceof ServerPlayer victim) {
            applyUnavoidableTrueDamage(victim, victim.getMaxHealth() + 1000.0F, attacker, EXECUTE);
            return;
        }
        if (target instanceof EnderDragon dragon) {
            // 末影龙：同样不走强删 —— 头部受击 + DYING 阶段交给原版龙战结算；延迟复查只防被救活
            damageEnderDragon(dragon, Float.POSITIVE_INFINITY, attacker, EXECUTE);
            if (!dragon.isRemoved() && !dragon.isDeadOrDying()) {
                dragon.setHealth(0.0F);
                dragon.getPhaseManager().setPhase(EnderDragonPhase.DYING);
            }
            queuePendingExecution(dragon, attacker, 3);
            return;
        }
        if (target instanceof WitherBoss wither && wither.getInvulnerableTicks() > 0) {
            wither.setInvulnerableTicks(0);
        }
        try {
            HealthWriteBypass.tryWrite(target, 0.0F);
        } catch (Throwable ignored) {
            // 写血兜底失败不影响后续 die / 强移
        }
        forceKill(target, attacker, EXECUTE);
        queuePendingExecution(target, attacker, 3);
    }

    private static void queuePendingExecution(LivingEntity target, ServerPlayer attacker, int remainingChecks) {
        synchronized (PENDING_EXECUTIONS) {
            PENDING_EXECUTIONS.removeIf(p -> p.target() == target);
            PENDING_EXECUTIONS.add(new PendingExecution(target, attacker, remainingChecks));
        }
    }

    /**
     * 服务端每 tick 末尾调用：复查处决目标。
     * <p>
     * 目标已被移除或处于正常死亡动画（{@code isDeadOrDying()} 且未血满）时不打断原版收尾；
     * 若被复活类模组抓回、血量重新大于 0 或回到非 DYING 姿态，则再补一次 {@link #forceKill}。
     * 最多复查 3 tick，避免列表无限保留目标强引用。
     */
    public static void processPendingExecutions() {
        if (PENDING_EXECUTIONS.isEmpty()) return;
        List<PendingExecution> snapshot;
        synchronized (PENDING_EXECUTIONS) {
            if (PENDING_EXECUTIONS.isEmpty()) return;
            snapshot = new ArrayList<>(PENDING_EXECUTIONS);
            PENDING_EXECUTIONS.clear();
        }
        for (PendingExecution pending : snapshot) {
            LivingEntity target = pending.target();
            if (target == null || target.isRemoved()) continue;
            boolean aliveAgain = !target.isDeadOrDying()
                    && (target.getHealth() > 0.0F || target.getPose() != Pose.DYING);
            if (aliveAgain) {
                ServerPlayer attacker = pending.attacker();
                if (target instanceof EnderDragon dragon) {
                    // 龙不走强删：被救活就再砍一次头并交回 DYING 阶段
                    if (attacker != null) {
                        damageEnderDragon(dragon, Float.POSITIVE_INFINITY, attacker, EXECUTE);
                    }
                    if (!dragon.isRemoved() && !dragon.isDeadOrDying()) {
                        dragon.setHealth(0.0F);
                        dragon.getPhaseManager().setPhase(EnderDragonPhase.DYING);
                    }
                } else if (attacker != null) {
                    try {
                        HealthWriteBypass.tryWrite(target, 0.0F);
                    } catch (Throwable ignored) {
                        // 写血兜底失败不影响后续强杀
                    }
                    forceKill(target, attacker, EXECUTE);
                } else {
                    target.remove(Entity.RemovalReason.KILLED);
                }
            }
            if (!target.isRemoved() && pending.remainingChecks() > 1) {
                queuePendingExecution(target, pending.attacker(), pending.remainingChecks() - 1);
            }
        }
    }

    /**
     * 死亡被第三方取消时，手动补一次「原版 {@code die()} 里被跳过的那部分结算」。
     * <p>
     * 触发场景：带复活词条 / 死亡拦截的模组在 {@code LivingDeathEvent} 里
     * {@code setCanceled(true)}，原版 {@code LivingEntity#die} 的第一行判断失败后直接
     * {@code return}，于是 {@code killedEntity}（击杀统计 / 成就 / 进度）与
     * {@code dropAllDeathLoot}（战利品表 / 装备 / 经验 / {@code LivingDropsEvent}）都没执行。
     * <p>
     * {@code dropAllDeathLoot} 在 1.20.1 里是 {@code protected}，通过
     * {@link LivingEntityAccessor} 暴露；它内部已经包含 {@code dropExperience()} 与
     * {@code ForgeHooks.onLivingDrops}，所以只调这一个就够。掉落是否按玩家击杀 roll
     * 取决于 {@code lastHurtByPlayerTime}，调用前已由 {@link #forceKill} 设好。
     * <p>
     * 但 {@code LivingDropsEvent} 覆盖不到「在 {@code LivingDeathEvent} 里直接发物品」的模组，
     * 所以掉落之前还要补发一次死亡事件，见 {@link #replayLivingDeath}。
     */
    private static void settleDeathRewardsManually(LivingEntity target, ServerPlayer attacker,
                                                   DamageSource source) {
        // 与 die() 的顺序保持一致：先记击杀统计 / 成就，再结算掉落。
        // 每一步单独兜异常 —— killedEntity 会触发成就 / 统计 / 第三方钩子，那里抛异常
        // 不能把后面的掉落一起吃掉（否则又是一条「实体被移除但没掉落」的路）。
        try {
            if (target.level() instanceof ServerLevel serverLevel) {
                attacker.killedEntity(serverLevel, target);
            }
        } catch (Throwable t) {
            reportManualDropFailure(target, t);
        }
        // 第一次 die() 里的事件被取消后，排在取消者之后的监听器没收到过死亡通知；
        // 补发一次，让「在 LivingDeathEvent 里发特殊掉落」的模组也有机会执行。
        replayLivingDeath(target, source);
        try {
            ((LivingEntityAccessor) target).infinitestats$dropAllDeathLoot(source);
        } catch (Throwable t) {
            reportManualDropFailure(target, t);
        }
        if (DEBUG_TRUE_DAMAGE) {
            System.out.println("[InfiniteStats][TrueDamage] manual-drops target="
                    + target.getName().getString()
                    + " class=" + target.getClass().getSimpleName()
                    + " hp=" + target.getHealth());
        }
    }

    /** 补结算某一步失败时的统一上报：只打日志，绝不冒泡到 Forge 事件总线。 */
    private static void reportManualDropFailure(LivingEntity target, Throwable t) {
        System.err.println("[infinitestats] 真伤击杀补结算失败（已抑制）：target="
                + target.getName().getString() + " class=" + target.getClass().getName());
        t.printStackTrace();
    }

    /**
     * 死亡已被第三方取消时，补发一次 {@code LivingDeathEvent}。
     * <p>
     * 为什么必须补：Forge 的事件总线在事件被取消后，不再分发给
     * {@code receiveCanceled = false} 的监听器。第一次 {@code die()} 里的死亡事件被复活类模组
     * 取消后，排在它后面的监听器全部被跳过 —— 手动补 {@code dropAllDeathLoot} 只能覆盖
     * 战利品表 / 装备 / 经验 / {@code LivingDropsEvent}，覆盖不到「在死亡事件里直接发物品」的模组
     * （典型：某些遗物模组在 {@code LivingDeathEvent} 里给击杀者塞特殊掉落）。
     * <p>
     * <b>局限</b>：如果取消者在补发时依然取消（无冷却、无限次复活），排在它后面的监听器仍然
     * 收不到 —— 补发只能覆盖「一次性 / 有冷却」的复活实现。<b>副作用</b>：优先级高于取消者的
     * 监听器会执行两次，复活类模组会被二次触发（可能再扣一次复活次数、再播一次死亡播报）。
     * 这是「真伤击杀不接受别家拦截」明确选择的代价。
     * <p>
     * 用 {@link #REPLAYING_DEATH} 限制单层，避免监听器里反过来 {@code hurt} / {@code die}
     * 造成的嵌套重放。
     */
    private static void replayLivingDeath(LivingEntity target, DamageSource source) {
        if (REPLAYING_DEATH.get()) return;
        REPLAYING_DEATH.set(true);
        try {
            MinecraftForge.EVENT_BUS.post(new LivingDeathEvent(target, source));
        } catch (Throwable t) {
            // 同上：异常不能冒泡到 Forge 事件总线，更不能因此吃掉后面的掉落结算
            System.err.println("[infinitestats] 真伤击杀补发 LivingDeathEvent 失败（已抑制）：target="
                    + target.getName().getString() + " class=" + target.getClass().getName());
            t.printStackTrace();
        } finally {
            REPLAYING_DEATH.set(false);
        }
        if (DEBUG_TRUE_DAMAGE) {
            System.out.println("[InfiniteStats][TrueDamage] replay-death target="
                    + target.getName().getString()
                    + " class=" + target.getClass().getSimpleName()
                    + " hp=" + target.getHealth()
                    + " pose=" + target.getPose());
        }
    }

    /**
     * 直接削减生命值（无视护甲/减伤），并让击杀正确归属玩家。
     *
     * 注意：必须走正式的 hurt() 流程，而不是直接 setHealth()。
     * 原因：
     *  - setHealth 不会触发 die(玩家伤害来源)，导致死亡来源不是玩家，
     *    成就/进度（FTB kill 任务、L2Hostility 难度判定）不触发；
     *  - setHealth 不会设置 lastHurtByPlayerTime，而掉落物靠该字段判断是否
     *    归玩家所有，所以直接扣血杀死的怪不会掉落物品（表现为"有时不掉"）。
     * 这里使用 bypasses_armor 的自定义伤害类型，既保留"无视护甲"语义，
     * 又让死亡经由 die(playerSource) 正确归属玩家（掉落 + 成就都正常）。
     */
    private static void applyDirectDamage(ServerPlayer player, LivingEntity target, float amount,
                                           ResourceKey<DamageType> channel) {
        // NaN 与 <=0 一起挡；溢出夹到 float 上限再走 —— 不夹的话任何「先减后比」的中间环节
        // 都会拿到 -Inf 甚至 NaN，结果不可预期。
        amount = sanitizeAmount(amount);
        if (amount <= 0) return;
        DamageSource src = damageSource(player, channel != null ? channel : DIRECT_DAMAGE);
        target.hurt(src, amount);
    }

    /** 本模组"攻击减血上限"使用的累计负修饰符 UUID，直接削减 MAX_HEALTH 总值（含其他模组加成） */
    private static final UUID REDUCE_MAX_HEALTH_UUID =
            UUID.fromString("a1b2c3d4-0000-4e5f-8a9b-0c1d2e3f4a5b");

    /**
     * 应用攻击减血量上限：每次攻击降低目标最大生命"总值"（每点 -1 点，最低保留 1 点）
     * 通过本模组的负 ADDITION 修饰符累计削减，会把其他模组（Apotheosis 词缀/宝石/盔甲/饰品等）
     * 的加成也一同削掉——即真正削减"总值"，而非只削基础值。触底（总值=1）后停止，不再造成额外伤害。
     */
    public static void applyReduceMaxHealth(ServerPlayer player, PlayerStats stats, LivingEntity target) {
        float reduce = stats.getStatValue(StatType.fromId("reduce_max_health"));

        Diag.Trace trace = Diag.trace("reduce_max_health", target == null ? "" : target.getName().getString(),
                "applyReduceMaxHealth", player.tickCount);
        boolean diag = !trace.isNoop();
        if (diag) {
            trace.step("has_points", reduce > 0, "reduce=" + reduce);
        }
        if (reduce <= 0) {
            if (diag) trace.commit(Outcome.SKIP, "no_points");
            return;
        }

        // 兜底：绝不给攻击者自己扣上限。自伤已在 getPlayerAttacker 里被排除，
        // 这里再挡一层，确保无论如何都不会让玩家把自己永久削成 1 点血。
        if (target == player) {
            if (diag) trace.commit(Outcome.DENY, "self_target");
            return;
        }

        var maxHp = target.getAttribute(Attributes.MAX_HEALTH);
        if (maxHp == null) {
            if (diag) trace.commit(Outcome.SKIP, "attribute_missing");
            return;
        }

        // 乘算倍率折算：Minecraft 属性公式中 ADDITION 修饰符先加进基数、再被
        // MULTIPLY_BASE / MULTIPLY_TOTAL 乘算放大。L2Hostility（莱特兰）给高等级怪
        // 提血量用的正是乘算修饰符——若不折算，本模组 -1 的 ADDITION 会被放大为
        // -1 × 倍率，表现为"莱特兰等级越高、削减越多，无等级时削减正常"。
        double multBase = 1.0, multTotal = 1.0;
        for (AttributeModifier m : maxHp.getModifiers()) {
            AttributeModifier.Operation op = m.getOperation();
            if (op == AttributeModifier.Operation.MULTIPLY_BASE) multBase += m.getAmount();
            else if (op == AttributeModifier.Operation.MULTIPLY_TOTAL) multTotal *= 1.0 + m.getAmount();
        }
        double scale = Math.max(multBase * multTotal, 1e-6);     // 防御非法倍率（0/负值）

        double curTotal = maxHp.getValue();                       // 当前总值（含所有加成）
        double targetTotal = Math.max(1.0, curTotal - reduce);   // 目标总值
        double actualReduce = curTotal - targetTotal;            // 本次实际削减量，触底时为 0
        if (diag) {
            trace.step("target_valid", true, "target=" + target.getName().getString()
                            + " class=" + target.getClass().getSimpleName())
                    .step("attribute", true, "MAX_HEALTH cur=" + curTotal
                            + " scale=" + scale + " multBase=" + multBase + " multTotal=" + multTotal);
        }
        if (actualReduce <= 0.001) {
            if (diag) trace.commit(Outcome.SKIP, "at_floor max=" + curTotal);
            return;
        }

        double oldHealth = target.getHealth();                   // 削减上限前的当前血量

        // 累计本模组已削减量，用单个负修饰符体现，避免每次攻击新增一个 modifier
        // 注意：修饰符量按"未放大"的 ADDITION 值累计，实际削减 = 量 × 倍率，
        // 因此每刀把 actualReduce 除以倍率折算，保证任何等级下每刀恰好减 reduce 点。
        double alreadyReduced = 0.0;
        AttributeModifier existing = maxHp.getModifier(REDUCE_MAX_HEALTH_UUID);
        if (existing != null) alreadyReduced = -existing.getAmount();
        double newReduced = alreadyReduced + actualReduce / scale;

        maxHp.removeModifier(REDUCE_MAX_HEALTH_UUID);
        maxHp.addTransientModifier(new AttributeModifier(
                REDUCE_MAX_HEALTH_UUID,
                "infinitestats.reduce_max_health",
                -newReduced,
                AttributeModifier.Operation.ADDITION
        ));

        // 仅下调生命上限：把当前血量夹取到新上限之下。
        // 若原血量高于新上限，则自然跟随下降（不高于新上限）；
        // 若原血量已低于新上限，则保持不变——本属性只负责"降低上限"，不额外造成一次伤害。
        // 不再调用 applyDirectDamage：否则一次攻击会同时出现"主伤害 + 降上限伤害"两个伤害实例，
        // 玩家观感为"多重伤害"（1.9.10 仅修了满血目标的双倍，未满血目标仍会多挨一次）。
        float newHealth = (float) Math.min(oldHealth, maxHp.getValue());
        target.setHealth(newHealth);
        boolean setHealthOk = target.getHealth() <= newHealth + 1.0E-4;
        // 与真伤同理：目标拦下 setHealth 时直接写底层同步数据，避免上限降了血却没跟着降。
        boolean entityDataOk = false;
        if (!setHealthOk) {
            target.getEntityData().set(LivingEntityAccessor.infinitestats$healthAccessor(), newHealth);
            entityDataOk = target.getHealth() <= newHealth + 1.0E-4;
        }
        boolean reflectOk = false;
        if (!setHealthOk && !entityDataOk) {
            reflectOk = com.infinitestats.util.HealthWriteBypass.tryWrite(target, newHealth);
        }
        if (diag) {
            double afterMax = maxHp.getValue();
            boolean capDropped = afterMax <= targetTotal + 1.0E-4;
            String pathDetail = "setHealth=" + (setHealthOk ? "ok" : "blocked")
                    + " entityData=" + (setHealthOk ? "skip" : (entityDataOk ? "ok" : "blocked"))
                    + " reflect=" + ((setHealthOk || entityDataOk) ? "skip" : (reflectOk ? "ok" : "blocked"));
            trace.step("cap", capDropped, "max=" + curTotal + "->" + afterMax
                            + " expected=" + targetTotal + " reduced=" + actualReduce)
                    .step("write_path", true, pathDetail)
                    .step("clamp", true, "hp=" + oldHealth + "->" + target.getHealth()
                            + " targetHp=" + newHealth);
            trace.commit(capDropped ? Outcome.PASS : Outcome.SKIP,
                    capDropped ? "reduced=" + actualReduce : "cap_not_applied");
        }
    }

    /**
     * 攻击附带效果：命中时把「攻击效果」界面里两张表勾选的效果分别施加出去 ——
     * 「作用于自身」的给自己，「作用于目标」的给被打中的生物，两边同时结算。
     * <p>
     * <b>刻意不走 {@link LivingEntity#addEffect}</b>：那条路径会先过 {@code canBeAffected}
     * （其它模组的免疫 / 效果过滤在 {@code MobEffectEvent.Applicable} 里直接拒绝），
     * 再触发 {@code MobEffectEvent.Added}（其它模组可以在事件里把效果移除 / 改掉）。
     * 这里直接把实例写进已激活效果表，再调用原版的 {@code onEffectAdded} 补上属性修饰符与同步标记 ——
     * 等效于「强制施加」，只保留原版自己的属性结算，不接受外部拦截。
     * <p>
     * 瞬时效果（治疗 / 伤害）仍走 {@code applyInstantenousEffect}，不受持续时间影响。
     * 主伤害被第三方取消时不会调用（见 {@code StatEventHandler#onLivingHurt}）。
     */
    /** 攻击附带效果的施加重入锁：瞬时伤害等效果可能触发新的 hurt，避免递归施加。 */
    private static final ThreadLocal<Boolean> APPLYING_ATTACK_EFFECTS = ThreadLocal.withInitial(() -> false);

    public static void applyAttackEffects(ServerPlayer player, PlayerStats stats, LivingEntity target) {
        if (stats == null || target == null) return;
        if (APPLYING_ATTACK_EFFECTS.get()) return;
        if (!com.infinitestats.util.diag.Diag.toggle(
                player, stats, "attack_effect", "applyAttackEffects",
                stats.isToggleActive("attack_effect")) || !stats.hasAttackEffects()) return;

        APPLYING_ATTACK_EFFECTS.set(true);
        try {
            // 两张表独立结算，各用自己的持续时长与等级：一张给玩家本人，一张给被打中的生物。
            applyEffectTable(player, stats.getAttackEffectsSelf(), player,
                    stats.getAttackEffectDuration(true), stats.getAttackEffectAmplifier(true));
            applyEffectTable(player, stats.getAttackEffectsTarget(), target,
                    stats.getAttackEffectDuration(false), stats.getAttackEffectAmplifier(false));
        } finally {
            APPLYING_ATTACK_EFFECTS.set(false);
        }
    }

    /** 把一张效果表施加到指定接收者身上（空表 / 已死亡直接跳过）。 */
    private static void applyEffectTable(ServerPlayer applier, Set<String> effectIds,
                                         LivingEntity receiver, int duration, int amplifier) {
        if (effectIds.isEmpty() || receiver == null || !receiver.isAlive()) return;

        for (String id : effectIds) {
            ResourceLocation rl = ResourceLocation.tryParse(id);
            if (rl == null) continue;
            net.minecraft.world.effect.MobEffect effect =
                    net.minecraftforge.registries.ForgeRegistries.MOB_EFFECTS.getValue(rl);
            if (effect == null) continue;

            if (effect.isInstantenous()) {
                effect.applyInstantenousEffect(applier, applier, receiver, amplifier, 1.0);
            } else {
                forceApplyEffect(receiver, applier, effect, duration, amplifier);
            }
        }
    }

    /**
     * 绕过一切外部拦截，把效果直接写进实体的激活效果表。
     * <p>
     * 同等级 / 更高级且时长不短于目标值的效果直接跳过 —— 勾了几百个效果时，
     * 每次命中都重新触发一遍属性修饰符会非常重，而且没有意义。
     */
    private static void forceApplyEffect(LivingEntity receiver, ServerPlayer applier,
                                         net.minecraft.world.effect.MobEffect effect,
                                         int duration, int amplifier) {
        Map<net.minecraft.world.effect.MobEffect, net.minecraft.world.effect.MobEffectInstance> active =
                receiver.getActiveEffectsMap();
        net.minecraft.world.effect.MobEffectInstance existing = active.get(effect);

        int finalAmplifier = amplifier;
        int finalDuration = duration;
        if (existing != null) {
            finalAmplifier = Math.max(finalAmplifier, existing.getAmplifier());
            boolean infinite = duration == net.minecraft.world.effect.MobEffectInstance.INFINITE_DURATION
                    || existing.getDuration() == net.minecraft.world.effect.MobEffectInstance.INFINITE_DURATION;
            finalDuration = infinite
                    ? net.minecraft.world.effect.MobEffectInstance.INFINITE_DURATION
                    : Math.max(finalDuration, existing.getDuration());

            boolean strongEnough = existing.getAmplifier() == finalAmplifier
                    && (infinite ? existing.getDuration()
                            == net.minecraft.world.effect.MobEffectInstance.INFINITE_DURATION
                            : existing.getDuration() >= finalDuration);
            if (strongEnough) return;

            // 先摘掉旧等级的属性修饰符，再按新实例重新添加：原版 onEffectAdded 只负责「加」，
            // 不先移除会在修改等级时触发 AttributeInstance 的「Modifier is already applied」。
            effect.removeAttributeModifiers(receiver, receiver.getAttributes(), existing.getAmplifier());
        }

        net.minecraft.world.effect.MobEffectInstance instance =
                new net.minecraft.world.effect.MobEffectInstance(effect, finalDuration, finalAmplifier);
        active.put(effect, instance);
        // 直接调用 protected 的原版结算入口：应用属性修饰符 + 标记 effectsDirty，
        // 不经过 canBeAffected / MobEffectEvent.Added。
        ((LivingEntityAccessor) receiver).infinitestats$onEffectAdded(instance, applier);
    }

    /**
     * 「额外打击」的重入标记。
     * <p>
     * 额外打击是从 {@code LivingDamageEvent} 里直接 {@code setHealth} 扣血的。部分模组的实体
     * 在血量变化时会走自定义结算并再次触发伤害事件，若不加锁，一次额外打击会嵌套出下一次，
     * 形成同步无限递归（服务端主线程直接卡死）。
     */
    private static final ThreadLocal<Boolean> EXTRA_STRIKE_ACTIVE =
            ThreadLocal.withInitial(() -> false);

    /**
     * 单 tick 内「额外打击」最多结算的次数。
     * <p>
     * 诡厄巫法这类 AOE / 持续法术会在同一 tick 对大量目标反复触发 {@code LivingDamageEvent}，
     * 每次都跑一遍额外打击循环。正常战斗一 tick 也就几次伤害，256 的上限完全够用；
     * 只有异常爆发时才会被限流，避免主线程被拖到几百 tick 落后。
     */
    private static final int MAX_EXTRA_STRIKES_PER_TICK = 256;

    /** 本 tick 已结算的额外打击次数（server tick 末清零）。 */
    private static final ThreadLocal<Integer> EXTRA_STRIKES_THIS_TICK =
            ThreadLocal.withInitial(() -> 0);

    /** 「额外打击」的次数兜底上限（配置缺失时使用）。 */
    public static final int MAX_EXTRA_STRIKES = 8;

    /** 实际生效的额外打击次数上限：优先读配置，配置尚未加载时用常量兜底。 */
    public static int maxExtraStrikes() {
        try {
            int value = com.infinitestats.Config.MAX_EXTRA_STRIKES.get();
            return value >= 1 ? value : MAX_EXTRA_STRIKES;
        } catch (Throwable ignored) {
            return MAX_EXTRA_STRIKES;
        }
    }

    /** 「额外打击」每次打击的伤害比例（默认 0.2 = 20%），配置尚未加载时回退到默认值。 */
    public static double extraStrikeDamageRatio() {
        try {
            double ratio = com.infinitestats.Config.EXTRA_STRIKE_DAMAGE_RATIO.get();
            return Double.isFinite(ratio) && ratio > 0 ? ratio : 0.0;
        } catch (Throwable ignored) {
            return 0.0; // 配置尚未加载
        }
    }

    /**
     * 「额外打击」的次数：等级即次数（被「功能开关」关闭时 getStatValue 返回 0，自动失效）。
     * 属性点可以为负（界面允许），因此这里把负数一律按 0 处理。
     */
    public static int extraStrikeCount(PlayerStats stats) {
        float value = stats.getStatValue("extra_strike");
        if (!(value > 0) || !Float.isFinite(value)) return 0;
        return Math.min(maxExtraStrikes(), (int) value);
    }

    /**
     * 额外打击：在本次伤害之外，对同一目标追加 N 次独立结算的额外属性伤害。
     * <p>
     * 为什么用 {@code setHealth} 直接扣血，而不是循环调用 {@code target.hurt(...)}：
     * 本方法是从 {@code LivingDamageEvent} 里调用的（此刻正处在目标本次受伤的
     * {@code actuallyHurt} 内部），嵌套一次 {@code hurt()} 会让「同一次受击」走两遍死亡收尾
     * —— 掉落物、成就、击杀进度都会重复触发。直接扣血后，死亡依旧由外层本次受伤的
     * 原版收尾负责（{@code setHealth(getHealth() - f)} → {@code getHealth() <= 0} → {@code die(玩家伤害来源)}），
     * 击杀归属与掉落保持正常，这与本模组「真实伤害」的做法一致。
     * <p>
     * 伤害按「次」结算，但总量固定 = 本次伤害 × 比例 × 次数，目标倒下即停止，不会因为循环而漂移。
     *
     * @param baseDamage 本次实际造成的伤害（已扣除护甲与减伤，取 {@code LivingDamageEvent#getAmount()}）
     */
    public static void applyExtraStrikes(PlayerStats stats, float baseDamage, LivingEntity target) {
        // 重入保护：setHealth 扣血在部分模组上会间接触发新的伤害事件，
        // 不加锁就会把一次额外打击嵌套成无限递归，直接卡死服务端主线程。
        if (EXTRA_STRIKE_ACTIVE.get()) return;
        EXTRA_STRIKE_ACTIVE.set(true);
        try {
            // 单 tick 预算：AOE / 持续法术会在同一 tick 命中大量目标，
            // 逐个跑额外打击循环会把主线程拖垮。超出预算时本次不结算，
            // 主伤害与真伤不受影响，下一 tick 自动恢复。
            int used = EXTRA_STRIKES_THIS_TICK.get();
            if (used >= MAX_EXTRA_STRIKES_PER_TICK) return;
            EXTRA_STRIKES_THIS_TICK.set(used + 1);

            int strikes = extraStrikeCount(stats);
            if (strikes <= 0 || !(baseDamage > 0)) return;

            double ratio = extraStrikeDamageRatio();
            if (!(ratio > 0)) return;

            // 溢出按上限算：额外打击是「按次扣血」，把 Infinity 丢掉等于高伤时整段消失
            double perStrike = (double) sanitizeAmount(baseDamage) * ratio;
            if (!(perStrike > 0) || !Double.isFinite(perStrike)) return;

            for (int i = 0; i < strikes; i++) {
                if (target.isRemoved() || target.isDeadOrDying()) return;
                double hp = target.getHealth();
                if (hp <= 0) return;
                target.setHealth((float) Math.max(0.0, hp - perStrike));
            }
        } finally {
            EXTRA_STRIKE_ACTIVE.set(false);
        }
    }

    /** 每 tick 末重置额外打击预算（由 {@code StatEventHandler#onServerTickEnd} 调用）。 */
    public static void clearExtraStrikeBudget() {
        EXTRA_STRIKES_THIS_TICK.set(0);
    }

    /**
     * 应用范围攻击：对目标周围敌人造成 50% 伤害（直接削减，无递归重入）
     */
    public static void applyScopeAttack(ServerPlayer player, PlayerStats stats, float baseDamage, LivingEntity origin) {
        float radius = stats.getStatValue(StatType.fromId("scope_attack"));
        if (radius <= 0 || baseDamage <= 0) return;

        // 以被攻击生物为中心做范围判定
        AABB area = origin.getBoundingBox().inflate(radius, radius, radius);
        List<LivingEntity> nearby = player.level().getEntitiesOfClass(LivingEntity.class, area,
                e -> e.isAlive() && e != origin && e != player && !e.isAlliedTo(player));

        float dmg = (float) (baseDamage * com.infinitestats.Config.SCOPE_ATTACK_DAMAGE_RATIO.get());
        // 范围波及同样归「取消无敌帧」管：不清的话，周围刚被别的东西打过的目标会被无敌帧吞掉，
        // 表现成「范围攻击只有主目标掉血」。
        boolean ignoreIFrames = com.infinitestats.util.diag.Diag.toggle(
                player, stats, "no_invincibility_frames", "applyScopeAttack",
                stats.isToggleActive("no_invincibility_frames"));
        for (LivingEntity e : nearby) {
            if (ignoreIFrames) DefenseHandler.clearTargetInvulnerability(e);
            applyDirectDamage(player, e, dmg, SCOPE_ATTACK);
        }
    }

    /**
     * 应用排斥：每 tick 把周围的敌对生物（及其射出的弹射物）推开。
     * <p>
     * 行为对齐 ProjectE 的 SWRG 护盾（{@code WorldHelper#repelEntitiesSWRG}）：
     * 作用范围是以玩家为中心的立方体，推力沿"玩家 → 目标"方向，大小为
     * {@code 距离 / (1.5 * (距离 + 0.1))} —— 距离越近推得越"实"，但整体近似一个
     * 与距离无关的恒定推力（约 0.65 单位/tick），所以生物一进入范围就会被弹飞出去，
     * 而不是被稳稳地挡在边缘。
     * <p>
     * 三处与 ProjectE 的差异：
     * 1. 半径由属性点数缩放（每点 +0.5 格），ProjectE 是固定 5 格；
     * 2. 额外乘以目标的击退抗性系数（与 {@code Entity#push(Entity)} 一致），
     *    否则百抗生物（铁傀儡等）也会被推飞；
     * 3. 只推<b>敌对生物</b>（{@link Enemy} 或注册为 {@link MobCategory#MONSTER} 的生物），
     *    动物 / 村民 / NPC / 其他玩家不再被弹开；飞行中的弹射物只处理敌对生物射出的
     *    （含无主的发射器陷阱弹射物），玩家自己的弹射物不受影响。
     */
    public static void applyRepulsion(ServerPlayer player, PlayerStats stats, long tickCount) {
        float radius = stats.getStatValue(StatType.fromId("repulsion"));
        if (radius <= 0) return;

        AABB area = player.getBoundingBox().inflate(radius);
        List<Entity> nearby = player.level().getEntitiesOfClass(Entity.class, area,
                e -> isRepellable(e, player));

        Vec3 center = player.position();
        for (Entity e : nearby) {
            repelEntity(center, e);
        }
    }

    /**
     * 排斥的目标筛选：只推敌对生物与敌对生物射出的、尚未落地的弹射物；
     * 旁观者、玩家自己、自己扔出去的弹射物一律不推。
     */
    private static boolean isRepellable(Entity entity, ServerPlayer player) {
        if (entity.isSpectator() || entity == player) return false;
        if (entity instanceof Projectile projectile) {
            // 已落地的弹射物（插在地上的箭等）不动
            if (projectile.onGround()) return false;
            Entity owner = projectile.getOwner();
            // 无主弹射物（发射器 / 陷阱箭等）视为敌对；玩家自己射出的不推
            if (owner == null) return true;
            if (player.getUUID().equals(owner.getUUID())) return false;
            return isHostile(owner);
        }
        return isHostile(entity);
    }

    /**
     * 是否为敌对生物：原版 {@link Enemy}（怪物 / 史莱姆 / 恶魂 / 幻翼等）
     * 或注册在 {@link MobCategory#MONSTER} 分类下的模组生物。
     * 中立生物（末影人、僵尸猪灵等）原版即实现 {@link Enemy}，因此同样会被推开。
     */
    private static boolean isHostile(Entity entity) {
        if (!(entity instanceof Mob mob)) return false;
        if (mob instanceof Enemy) return true;
        return mob.getType().getCategory() == MobCategory.MONSTER;
    }

    /**
     * 沿"中心 → 实体"方向施加一次推力，并保留实体原有的速度分量。
     */
    private static void repelEntity(Vec3 center, Entity entity) {
        Vec3 offset = entity.position().subtract(center);
        double distance = offset.length() + 0.1;
        Vec3 direction;
        if (offset.lengthSqr() < 1.0E-10) {
            // 与玩家几乎重合时给一个随机水平方向，避免推力为零、卡在玩家身上
            double angle = entity.level().getRandom().nextDouble() * Math.PI * 2.0;
            direction = new Vec3(Math.cos(angle), 0.0, Math.sin(angle))
                    .scale(1.0 / (1.5 * distance));
        } else {
            direction = offset.scale(1.0 / (1.5 * distance));
        }

        // 击退抗性越高被推得越少（100% 抗性 → 完全推不动）
        double susceptibility = entity instanceof LivingEntity living
                ? 1.0 - living.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE)
                : 1.0;
        if (susceptibility <= 0.0) return;

        Vec3 delta = entity.getDeltaMovement();
        entity.setDeltaMovement(
                delta.x + direction.x * susceptibility,
                delta.y + direction.y * susceptibility,
                delta.z + direction.z * susceptibility);
        entity.hasImpulse = true;
    }
}
