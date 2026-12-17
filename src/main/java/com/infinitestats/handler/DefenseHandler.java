package com.infinitestats.handler;

import com.infinitestats.Config;
import com.infinitestats.event.StatEventHandler;
import com.infinitestats.network.NetworkHandler;
import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.PlayerStatsProvider;
import com.infinitestats.stats.StatCategory;
import com.infinitestats.stats.StatType;
import com.infinitestats.util.TeleportUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundRemoveMobEffectPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateMobEffectPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.registries.ForgeRegistries;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 防御类属性处理器
 * 处理：免疫、格挡、伤害减免、护盾、闪避、复活、反射、效果过滤（黑名单拦截 / 白名单保护）
 */
public class DefenseHandler implements StatEffectHandler {

    /** 虚空脱困防抖用的持久化 NBT 键（存在 player 实体上，随实体走）。 */
    private static final String VOID_ESCAPE_TICK = "infinitestats_void_escape_tick";

    /**
     * 受保护效果的「状态重发」间隔（tick）。
     * <p>
     * 用来治「服务端还在、客户端没了」的单边缺失：客户端那张效果表不在我们掌控内
     * （别的模组在本地删、remove / update 包丢失），只有周期性重发才能自愈。
     * 20 tick = 1 秒，每个受保护效果一条小包，开销可忽略。
     */
    private static final int PROTECTED_RESEND_INTERVAL = 20;

    @Override
    public String getId() {
        return "defense";
    }

    @Override
    public StatType[] getSupportedStats() {
        return StatType.getByCategory(StatCategory.DEFENSE);
    }

    @Override
    public void onTick(ServerPlayer player, PlayerStats stats, long tickCount) {
        // 血量快照：供「致死格挡」恢复用（伤害完全绕过 hurt() 时血量已经被写成 0，
        // 只能恢复到这一 tick 开始前的数值）。必须放在所有会改血量的逻辑之前。
        if (!player.isDeadOrDying() && player.getHealth() > 0) {
            stats.setLastKnownHealth(player.getHealth());
        }
        // 受击无敌帧延长：每 tick 校准一次，外部清零 / 改短时按自有到期时间补回
        maintainInvulnFrames(player);

        // 掉出世界兜底：放在最前。等人受伤时往往已经在虚空底部，甚至已被原版移除，
        // 所以这里按坐标提前拉回（早于原版 -128 的掉出世界伤害）。
        if (handleVoidEscape(player, stats)) {
            player.displayClientMessage(
                    net.minecraft.network.chat.Component.translatable("message.infinitestats.auto_revive_void"), true);
            NetworkHandler.syncToClient(player);
        }

        // 白名单（保护）模式：每 tick 采样受保护效果，并把被外力清除的补回。
        // 未处于保护模式时零开销，放在最前面是为了与外部的清除发生在同一 tick 内（不成帧闪烁）。
        applyProtectedEffects(player, stats);

        // 黑名单拦截：每 tick 清扫。
        // 原先挂在 tickCount % 40 上，而 forceAddEffect / 直写效果表等路径绕过了
        // MobEffectEvent.Applicable，只能等清扫时才被移除 —— 毒 / 凋零 / 燃烧会在
        // 这段最长 2 秒的空窗里白跳好几跳伤害。名单为空或开关未开时零开销。
        applyDebuffImmunity(player, stats);

        // 无敌：按配置间隔恢复满生命值（默认 20 tick = 每秒）
        if (tickCount % Config.INVINCIBILITY_HEAL_INTERVAL.get() == 0) {
            applyInvincibilityTick(player, stats);
        }

        // 按配置间隔处理生命恢复
        if (tickCount % Config.HEALTH_REGEN_INTERVAL.get() == 0) {
            applyHealthRegen(player, stats);
        }

        // 按配置间隔处理吸收护盾（setAbsorptionAmount 会同步实体数据，不宜每 tick 调用）
        if (tickCount % Config.ABSORPTION_REFRESH_INTERVAL.get() == 0) {
            applyAbsorptionShield(player, stats);
        }
    }

    @Override
    public void onLogin(ServerPlayer player, PlayerStats stats) {
        applyAbsorptionShield(player, stats);
    }

    @Override
    public void onRespawn(ServerPlayer player, PlayerStats stats) {
        applyAbsorptionShield(player, stats);
    }

    @Override
    public void onDimensionChange(ServerPlayer player, PlayerStats stats) {
        applyAbsorptionShield(player, stats);
    }

    @Override
    public boolean isEnabled() {
        return true;
    }

    /**
     * 应用生命恢复（正=直接写入生命值，负=扣血）。
     * <p>
     * 正向恢复不走 {@code heal()} / {@code LivingHealEvent}，而是像真伤一样直接写血量
     * （{@code setHealth} → 底层同步血量数据 → 反射字段兜底），避免被其它模组的治疗拦截 /
     * 限疗削减；仍受最大生命值上限约束，并通过 {@link BanHealingHandler#runBypassed} 放行本模组禁疗。
     */
    private void applyHealthRegen(ServerPlayer player, PlayerStats stats) {
        float regen = stats.getStatValue(StatType.fromId("health_regen"));
        if (regen != 0 && player.getHealth() > 0) {
            if (regen > 0) {
                healDirect(player, regen);
            } else {
                // 负回血 = 生命流失（不能通过回血类型伤害触发，直接扣血）
                float damage = Math.min(-regen, player.getHealth() - 0.5f);
                if (damage > 0) {
                    player.hurt(player.level().damageSources().magic(), damage);
                }
            }
        }
    }

    /**
     * 本模组通用直接回血入口：不走 {@code heal()} / 治疗事件，直接把血量往上写。
     * 生命恢复、生命偷取、范围吸血等回血效果统一走这里，避免被其它模组的治疗拦截 / 限疗削减；
     * 仍受最大生命值上限约束，并自动在 {@link BanHealingHandler#runBypassed} 上下文执行。
     */
    public static boolean healDirect(ServerPlayer player, float amount) {
        if (player == null || !(amount > 0.0f) || Float.isNaN(amount)) return false;
        if (player.getHealth() <= 0.0f) return false;
        float current = player.getHealth();
        float max = player.getMaxHealth();
        if (!(max > current)) return false;
        double sum = (double) current + (double) sanitizeHealAmount(amount);
        float target = (float) Math.min((double) max, sum >= Float.MAX_VALUE ? (double) Float.MAX_VALUE : sum);
        if (!(target > current)) return false;
        BanHealingHandler.runBypassed(() -> writeHealthDirect(player, target));
        return player.getHealth() > current;
    }

    private static float sanitizeHealAmount(float amount) {
        if (Float.isNaN(amount) || amount <= 0.0f) return 0.0f;
        return Float.isInfinite(amount) ? Float.MAX_VALUE : amount;
    }

    /**
     * 直接写血通道：{@code setHealth}（被单次限疗 / 减疗拦截时循环补写）→ 底层同步血量数据 →
     * 多层反射兜底（{@link com.infinitestats.util.HealthWriteBypass}）。
     * 只用于上调血量，写入目标由调用方负责。
     */
    private static void writeHealthDirect(LivingEntity target, float targetHealth) {
        float slack = targetHealth - 1.0E-4f;
        if (target.getHealth() >= slack) return;

        // 1) setHealth（正常情况下一次到位；被拦截时循环补写，直到到位或不再有进展）
        for (int i = 0; i < 32; i++) {
            float before = target.getHealth();
            try {
                target.setHealth(targetHealth);
            } catch (Throwable ignored) {
                break;
            }
            if (target.getHealth() >= slack) return;
            if (target.getHealth() <= before + 1.0E-4f) break;
        }

        // 2) 底层同步血量数据
        try {
            target.getEntityData().set(
                    com.infinitestats.mixin.LivingEntityAccessor.infinitestats$healthAccessor(), targetHealth);
        } catch (Throwable ignored) {
            // 同步数据写入失败继续走反射
        }
        if (target.getHealth() >= slack) return;

        // 3) 反射 / 同步项 / 血量接口 / 容器字段兜底
        try {
            com.infinitestats.util.HealthWriteBypass.tryWrite(target, targetHealth);
        } catch (Throwable ignored) {
            // 反射失败按未成功处理
        }
    }

    /**
     * 应用吸收护盾
     * shield > 0 → 始终确保吸收生效；shield == 0 → 仅当由本模组提供时才移除
     */
    public static void applyAbsorptionShield(ServerPlayer player, PlayerStats stats) {
        float shield = Math.max(0, stats.getStatValue("absorption_shield"));
        float owned = stats.getShieldAbsorption();
        // 迁移旧版由本模组施加的短时吸收药水，避免其到期扣除新护盾。
        if (owned < 0) {
            var effect = player.getEffect(MobEffects.ABSORPTION);
            if (stats.isProviding("absorption_shield") && effect != null
                    && effect.getDuration() <= 100 && !effect.isVisible()
                    && !isProtected(stats, MobEffects.ABSORPTION)) {
                player.removeEffect(MobEffects.ABSORPTION);
            }
            owned = 0;
        }
        float remaining = Math.max(0, player.getAbsorptionAmount() - owned);
        player.setAbsorptionAmount(remaining + shield);
        stats.setShieldAbsorption(shield);
        stats.setProviding("absorption_shield", shield > 0);
    }

    public static void trackAbsorptionUse(ServerPlayer player, PlayerStats stats) {
        stats.setShieldAbsorption(Math.min(stats.getShieldAbsorption(), player.getAbsorptionAmount()));
    }

    /**
     * 驱散负面药水效果（debuff_immunity 开关 + 黑名单模式）。
     * <p>
     * 支持玩家自定义过滤列表（ID / {@code ns:*} 通配 / {@code #标签}），
     * 可选择过滤所有效果（包括正面buff和负面debuff）。
     * <p>
     * 每 tick 调用两次（玩家 tick 的 START 与 END 各一次，见
     * {@code StatEventHandler#onPlayerTick}）：别的模组常在自身 tick 里给玩家补效果，
     * 只在 END 扫的话客户端会先收到 add 包、闪一下「0 秒还在」的影子。
     * <p>
     * 移除走 {@link #hardRemoveEffect}：其它模组可以用可取消的
     * {@code MobEffectEvent.Remove} 驳回普通 {@code removeEffect}，那样每 tick 重试都会失败。
     */
    public static void applyDebuffImmunity(ServerPlayer player, PlayerStats stats) {
        boolean active = com.infinitestats.util.diag.Diag.toggle(
                player, stats, "debuff_immunity", "applyDebuffImmunity",
                stats.isToggleActive("debuff_immunity"));
        if (!active || !stats.hasBlockingEffects()) return;

        var effects = player.getActiveEffects();
        if (effects.isEmpty()) return;

        // 先收集要删的，再统一删：不复制整张效果表（这个方法每 tick 被调用两次，
        // 名单命中是少数情况，绝大多数 tick 下这里零分配）
        java.util.List<MobEffect> toRemove = null;
        for (MobEffectInstance inst : effects) {
            if (inst.getEffect() == null) continue;

            String effectId = effectId(inst.getEffect());
            if (effectId == null) continue;
            // 本模组自己施加的 Utility 效果（夜视 / 隐身 / 幸运）不受黑名单影响：
            // 否则名单里写 minecraft:* 或 * 会把自己刚加上的效果每 2 秒清一次（闪烁）
            if (StatEventHandler.isOwnUtilityEffect(stats, effectId)) continue;
            if (stats.shouldBlockEffect(effectId)) {
                if (toRemove == null) toRemove = new java.util.ArrayList<>(4);
                toRemove.add(inst.getEffect());
            }
        }
        if (toRemove == null) return;
        for (MobEffect effect : toRemove) {
            hardRemoveEffect(player, effect);
        }
    }

    /**
     * 强制移除一个效果，绕过 {@code MobEffectEvent.Remove}。
     * <p>
     * 为什么需要：黑名单的「清除」原先只走 {@code removeEffect}，而它第一步就发
     * {@code MobEffectEvent.Remove}（{@code @Cancelable}）。别的模组只要取消这个事件，
     * 我们每 tick 重试、每 tick 被驳回 —— 效果永远清不掉（辐射类效果尤其典型：
     * curative items 是空的，设计上就不允许外力解除）。
     * <p>
     * 做法：先走正常 API（完整触发 {@code onEffectRemoved}：属性修饰符、客户端 remove 包、
     * {@code effectsDirty} 标记都由原版处理）；只有被驳回时才直接改 {@code activeEffects} 表，
     * 并手工补上原版在 {@code onEffectRemoved} 里做的事 —— 尤其是**客户端 remove 包**，
     * 漏发的话服务端没了、客户端还挂着一个 0 秒的影子。
     */
    static void hardRemoveEffect(ServerPlayer player, MobEffect effect) {
        if (effect == null) return;
        MobEffectInstance current = player.getEffect(effect);
        if (current == null) return;

        if (player.removeEffect(effect)) return;

        // 被 MobEffectEvent.Remove 驳回（或别的模组在事件里做了什么）：直接删表
        if (player.removeEffectNoUpdate(effect) == null) return;
        try {
            effect.removeAttributeModifiers(player, player.getAttributes(), current.getAmplifier());
            // removeEffectNoUpdate 不经过 onEffectRemoved，客户端包必须自己补
            if (player.connection != null) {
                player.connection.send(new ClientboundRemoveMobEffectPacket(player.getId(), effect));
            }
            // 原版在 effectsDirty 之后重算这两个显示标志，硬删不经过它，这里手动对齐
            player.setInvisible(player.hasEffect(MobEffects.INVISIBILITY));
            player.setGlowingTag(player.hasEffect(MobEffects.GLOWING));
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }

    // ======================== 白名单「保护」 ========================

    /**
     * 白名单（保护）模式的每 tick 维护：
     * <ol>
     *   <li><b>采样</b>：名单里的效果还在身上 → 用当前实例刷新快照（等级 / 粒子 / 剩余时长）；</li>
     *   <li><b>补回</b>：快照里有、身上却没了 → 说明被外力清掉了，只要还没到自然结束时间，
     *       就按剩余时长重新施加（{@code forceAddEffect}，绕过其它模组在
     *       {@code MobEffectEvent.Applicable} 上的拦截 —— 保护就是拒绝外力干预）。</li>
     * </ol>
     * 快照里的剩余时长逐 tick 递减，耗尽即视为「自然结束」，撤销保护不再补回。
     * <p>
     * 另有一条<b>服务端权威兜底</b>：每 {@link #PROTECTED_RESEND_INTERVAL} tick 把受保护效果的当前
     * 状态重发一次（{@code ClientboundUpdateMobEffectPacket}）。补回只能修「服务端丢了」这一侧 ——
     * 服务端还在、客户端丢了（别的模组在客户端本地删表、丢包）时，{@code forceAddEffect} 不会发包，
     * 客户端那份就永远缺着；而这条重发包在客户端走的是 {@code forceAddEffect}，缺了会重建、多了会覆盖。
     */
    private void applyProtectedEffects(ServerPlayer player, PlayerStats stats) {
        if (!stats.hasProtectedEffects() || player.isDeadOrDying()) return;

        Map<String, PlayerStats.ProtectedEffect> snapshots = stats.getProtectedSnapshots();

        for (MobEffectInstance inst : player.getActiveEffects()) {
            if (inst.getEffect() == null) continue;
            String id = effectId(inst.getEffect());
            if (id == null || !stats.isProtectedEffect(id)) continue;
            snapshots.computeIfAbsent(id, k -> new PlayerStats.ProtectedEffect()).capture(inst);
        }

        // 周期性重发：一次只补一条小包 / 每个受保护效果，1 秒一次的开销可以忽略。
        // 权威始终在服务端（时长以服务端实例为准），客户端自行写回只负责「不让它消失」。
        if (player.tickCount % PROTECTED_RESEND_INTERVAL == 0 && player.connection != null) {
            for (MobEffectInstance inst : player.getActiveEffects()) {
                if (inst.getEffect() == null) continue;
                String id = effectId(inst.getEffect());
                if (id == null || !stats.isProtectedEffect(id)) continue;
                player.connection.send(new ClientboundUpdateMobEffectPacket(player.getId(), inst));
            }
        }

        if (snapshots.isEmpty()) return;

        Iterator<Map.Entry<String, PlayerStats.ProtectedEffect>> it = snapshots.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, PlayerStats.ProtectedEffect> entry = it.next();
            if (!stats.isProtectedEffect(entry.getKey())) {
                // 玩家已取消保护
                it.remove();
                continue;
            }
            MobEffect effect = effectById(entry.getKey());
            if (effect == null) {
                // 效果已随模组卸载而消失，补不回来
                it.remove();
                continue;
            }
            if (player.hasEffect(effect)) continue;
            if (!entry.getValue().tickDown()) {
                // 剩余时长耗尽 = 自然结束，放手
                it.remove();
                continue;
            }
            player.forceAddEffect(entry.getValue().toInstance(effect), player);
        }
    }

    /**
     * 一次性把保护中的效果补回。
     * <p>
     * 给 {@code player.removeAllEffects()} 这类「一把全清」的路径用：本模组自己清的时候
     * 直接跳过保护项即可，但像自动复活的「全部清除」是原版 API，只能清完立刻补回来。
     */
    public static void restoreProtectedEffects(ServerPlayer player, PlayerStats stats) {
        if (!stats.hasProtectedEffects() || player.isDeadOrDying()) return;

        for (Map.Entry<String, PlayerStats.ProtectedEffect> entry
                : stats.getProtectedSnapshots().entrySet()) {
            if (!stats.isProtectedEffect(entry.getKey())) continue;
            MobEffect effect = effectById(entry.getKey());
            if (effect == null || player.hasEffect(effect)) continue;
            player.forceAddEffect(entry.getValue().toInstance(effect), player);
        }
    }

    /** 该效果是否受白名单保护（保护模式未开启时恒为 false）。 */
    public static boolean isProtected(PlayerStats stats, MobEffect effect) {
        if (stats == null || effect == null || !stats.isProtectionMode()) return false;
        String id = effectId(effect);
        return id != null && stats.isProtectedEffect(id);
    }

    /** 效果 ID；未注册的效果返回 {@code null}（避免 {@code getKey} 返回 null 时 NPE）。 */
    private static String effectId(MobEffect effect) {
        ResourceLocation key = ForgeRegistries.MOB_EFFECTS.getKey(effect);
        return key == null ? null : key.toString();
    }

    /** 由 ID 反查效果；ID 非法或未注册时返回 {@code null}。 */
    private static MobEffect effectById(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        return rl == null ? null : ForgeRegistries.MOB_EFFECTS.getValue(rl);
    }

    /**
     * 处理复活逻辑
     * @return true表示复活成功，取消死亡
     */
    public static boolean handleAutoRevive(ServerPlayer player, PlayerStats stats) {
        if (!com.infinitestats.util.diag.Diag.toggle(
                player, stats, "auto_revive", "handleAutoRevive",
                stats.isToggleActive("auto_revive"))) return false;

        long gameTick = player.level().getGameTime();
        long cooldownTicks = Config.AUTO_REVIVE_COOLDOWN.get() * 20L;

        if (gameTick - stats.getLastReviveTime() >= cooldownTicks) {
            // 取 1 点保底：最大生命被其它模组压到 1~3 点时，按百分比算出来可能是 0 血、
            // 复活后立刻再死（还会白白吃掉冷却）。
            float reviveHealth = Math.min(player.getMaxHealth(),
                    Math.max(1.0f, player.getMaxHealth() * Config.AUTO_REVIVE_HEALTH_PERCENT.get().floatValue()));
            restoreHealth(player, reviveHealth);
            stats.markDeathGuard(player.tickCount);
            player.setAirSupply(player.getMaxAirSupply());
            // 复活成功 = 死亡流程被拦下，零血兜底继续对这个实体生效
            stats.clearDeathStarted();

            // 清除效果：默认只清负面效果以保留其他模组的增益Buff；关闭则该回全部清除（旧行为）
            // 白名单保护中的效果两者都跳过（保护语义：自然结束前不接受外力清除，复活清效果也算外力）
            if (Config.AUTO_REVIVE_CLEAR_DEBUFFS_ONLY.get()) {
                for (MobEffectInstance inst : new java.util.ArrayList<>(player.getActiveEffects())) {
                    if (inst.getEffect() == null || inst.getEffect().isBeneficial()) continue;
                    if (isProtected(stats, inst.getEffect())) continue;
                    player.removeEffect(inst.getEffect());
                }
            } else {
                player.removeAllEffects();
                // 原版 API 没法「选择性清除」，清完立刻把保护项补回来
                restoreProtectedEffects(player, stats);
            }

            // 补满饥饿与饱食度（默认开启），避免复活后立刻饿死
            if (Config.AUTO_REVIVE_REFILL_FOOD.get()) {
                player.getFoodData().setFoodLevel(20);
                player.getFoodData().setSaturation(20.0f);
            }

            // 复活后短暂伤害免疫，防止在危险地点（岩浆/敌群）立刻再次死亡
            int invulnSeconds = Config.AUTO_REVIVE_INVULN_SECONDS.get();
            stats.setReviveInvulnUntilTick(invulnSeconds > 0 ? gameTick + invulnSeconds * 20L : 0);

            stats.setLastReviveTime(gameTick);
            return true;
        }
        return false;
    }

    /**
     * 致死伤害预拦截：在 {@code LivingDamageEvent} 里判断「这一下会打死玩家」，
     * 命中就复活并把伤害清零 —— 玩家完全不会进入死亡流程。
     * <p>
     * 为什么还要这一层：死亡事件虽然能拦住 {@code /kill}（它也走 {@code hurt}），但那时原版已经
     * 走完扣血、图腾判定、死亡掉落与统计，任何挂在 {@code die} 上的模组逻辑都插过队了；
     * 而且冷却期内挨一下 {@code Float.MAX_VALUE} 的伤害，人就没了。在伤害结算阶段就截断，
     * 可以保证「没有任何一次致死扣血真正落地」。
     * <p>
     * {@code incoming} 是护甲 / 减伤 / 其它模组限伤结算后的最终扣血量。
     */
    public static boolean handleLethalDamage(ServerPlayer player, PlayerStats stats, float incoming) {
        return handleLethalDamage(player, stats, incoming, true);
    }

    /**
     * 致死伤害预拦截（可选是否考虑吸收护盾）。
     *
     * @param respectAbsorption {@code true} = 按原版口径先扣掉吸收护盾再判致死（普通伤害）；
     *                          {@code false} = 真伤穿盾，直接按当前血量判定，避免「有盾就少判一次」。
     */
    public static boolean handleLethalDamage(ServerPlayer player, PlayerStats stats, float incoming,
                                             boolean respectAbsorption) {
        if (!Config.AUTO_REVIVE_PREVENT_LETHAL.get()) return false;
        if (incoming <= 0 || !Float.isFinite(incoming)) return false;
        // LivingDamageEvent 拿到的是吸收护盾之前的值：先扣掉护盾再判致死，
        // 否则「有盾挡得住」的伤害也会被当成致死伤害，白白消耗一次复活冷却。
        float afterAbsorption = respectAbsorption
                ? Math.max(0f, incoming - player.getAbsorptionAmount())
                : incoming;
        // 只有「这一下确实会致死」才接管，普通受伤仍走原版结算（吸血 / 反弹等逻辑不受影响）
        if (player.getHealth() - afterAbsorption > 0) return false;
        return handleAutoRevive(player, stats);
    }

    /**
     * 掉出世界（虚空 / 世界底部）脱困。
     * <p>
     * <b>不检查、不消耗复活冷却</b>：虚空伤害是每 tick 的持续伤害，靠死亡事件复活一次后
     * 人还在虚空里，下一 tick 继续掉 —— 冷却没走完就彻底没救。所以这条路径只负责「把人拉回来」。
     * <p>
     * 触发点比原版早：主世界默认 y &lt; -72 就拉回，而原版要到 -128 才开始扣掉出世界伤害，
     * 因此多数情况下玩家连伤害都吃不到；下界 / 末地的世界底部是 0，默认 y &lt; -8 触发。
     */
    public static boolean handleVoidEscape(ServerPlayer player, PlayerStats stats) {
        return handleVoidEscape(player, stats, false);
    }

    /**
     * @param allowDying 死亡事件里调用时传 {@code true}：此时血量已经归零，但死亡还没真正落地
     *                   （事件被取消即可），可以放心拉回来。tick / 受伤路径必须传 {@code false}，
     *                   否则会把已经进入死亡界面的玩家强行救活，客户端状态对不上。
     */
    public static boolean handleVoidEscape(ServerPlayer player, PlayerStats stats, boolean allowDying) {
        if (!Config.AUTO_REVIVE_VOID_ESCAPE.get()) return false;
        if (!com.infinitestats.util.diag.Diag.toggle(
                player, stats, "auto_revive", "handleVoidEscape",
                stats.isToggleActive("auto_revive"))) return false;
        if (player.isRemoved()) return false;
        if (!allowDying && player.isDeadOrDying()) return false;
        if (!isOutOfWorld(player)) return false;

        // 防抖：传送包要等客户端确认后服务端位置才稳定，这期间坐标还在世界底部，
        // 不设闸门就会每 tick 传一次（跨维度分支尤其重）。
        long now = player.level().getGameTime();
        if (now - player.getPersistentData().getLong(VOID_ESCAPE_TICK) < 20L) return false;
        player.getPersistentData().putLong(VOID_ESCAPE_TICK, now);

        // 在虚空里往往已经掉到个位数血，拉回后不回血的话落地很容易被怪补刀
        float target = player.getMaxHealth() * Config.AUTO_REVIVE_HEALTH_PERCENT.get().floatValue();
        restoreHealth(player, Math.min(player.getMaxHealth(),
                Math.max(player.getHealth(), Math.max(1.0f, target))));
        player.setAirSupply(player.getMaxAirSupply());

        int invulnSeconds = Config.AUTO_REVIVE_INVULN_SECONDS.get();
        if (invulnSeconds > 0) {
            stats.setReviveInvulnUntilTick(player.level().getGameTime() + invulnSeconds * 20L);
        }

        teleportToSafety(player);
        return true;
    }

    /** 玩家是否已掉到世界底部之外（比原版掉出世界的伤害判定更早，留出救援余量）。 */
    public static boolean isOutOfWorld(ServerPlayer player) {
        return player.getY() < player.level().getMinBuildHeight() - Config.AUTO_REVIVE_VOID_ESCAPE_DEPTH.get();
    }

    /**
     * 送回重生点（没有重生点则回当前维度的世界出生点），并挑一个不会卡在方块里的落点。
     * <p>
     * 跨维度走 {@link TeleportUtil#forceTeleportTo}，它复制了原版传送流程但跳过
     * {@code onTravelToDimension} 门控，避免被其它模组的维度黑名单拦下、人卡在虚空里。
     */
    private static void teleportToSafety(ServerPlayer player) {
        MinecraftServer server = player.server;
        ServerLevel target = player.serverLevel();
        BlockPos origin = null;

        BlockPos respawn = player.getRespawnPosition();
        if (respawn != null) {
            ServerLevel respawnLevel = server.getLevel(player.getRespawnDimension());
            if (respawnLevel != null) {
                target = respawnLevel;
                origin = respawn;
            }
        }
        if (origin == null) origin = target.getSharedSpawnPos();

        BlockPos safe = findSafeSpot(target, origin);
        TeleportUtil.forceTeleportTo(player, target, safe.getX() + 0.5, safe.getY(), safe.getZ() + 0.5,
                player.getYRot(), player.getXRot());
        player.setDeltaMovement(0, 0, 0);
        player.fallDistance = 0;
    }

    /** 以 origin 所在列为准，从地表往上找一处「脚下不是岩浆、头顶两格空」的落脚点。 */
    private static BlockPos findSafeSpot(ServerLevel level, BlockPos origin) {
        BlockPos surface = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, origin);
        BlockPos.MutableBlockPos pos = surface.mutable();
        int maxY = level.getMaxBuildHeight() - 3;
        if (pos.getY() > maxY) pos.setY(maxY);

        for (int i = 0; i < 16 && pos.getY() <= maxY; i++, pos.move(0, 1, 0)) {
            if (level.getBlockState(pos).isAir() && level.getBlockState(pos.above()).isAir()
                    && !level.getFluidState(pos.below()).is(FluidTags.LAVA)) {
                return pos.immutable();
            }
        }
        return pos.immutable();
    }

    /**
     * 复活无敌窗口内：玩家免疫一切伤害，避免复活瞬间在原地再次致死却因冷却无法再复活。
     */
    public static boolean isReviveInvulnerable(ServerPlayer player, PlayerStats stats) {
        return player.level().getGameTime() < stats.getReviveInvulnUntilTick();
    }

    /**
     * 判定是否免疫伤害（invincibility 开关开启时取消所有伤害）
     */
    public static boolean isInvincible(PlayerStats stats) {
        if (!stats.isToggleActive("invincibility")) return false;

        // 恢复满生命值
        return true;
    }

    /**
     * 无敌硬锁判定：供 Mixin 的生存状态兜底使用，要求<b>服务端与客户端都能调用</b>
     * （客户端属性快照会同步开关状态，见 {@code SyncStatsPacket}），因此这里不依赖 ServerPlayer。
     * <p>
     * 与 {@link #isInvincible(PlayerStats)} 的区别：这里不负责取消伤害（仍由事件层的防御链处理，
     * 保证反伤 / 统计等照常走），只表示「这个玩家此刻的生存状态被锁定为始终满血、不可死亡」。
     */
    public static boolean isInvincibilityLocked(Player player) {
        if (player == null) return false;
        PlayerStats stats = player.getCapability(PlayerStatsProvider.PLAYER_STATS).orElse(null);
        return stats != null && stats.isToggleActive("invincibility");
    }

    /**
     * 玩家此刻是否「本来就不该死」：无敌开关开启，或还在复活无敌窗口内。
     * <p>
     * 只收<b>没有冷却、没有消耗</b>的免死来源。自动复活挂在冷却上，塞进来会让死亡事件的
     * LOWEST 反取消变成无限复活 —— 那一层必须继续走 {@link #handleAutoRevive}。
     * <p>
     * 服务端与客户端都能调用（只读 stats 与游戏时间），HUD 想显示「无敌中」时不必自己推一遍。
     */
    public static boolean isDeathProtected(ServerPlayer player, PlayerStats stats) {
        return stats.isToggleActive("invincibility") || isReviveInvulnerable(player, stats);
    }

    /**
     * 强制干预（移除 / 重生 / 摘出 tick 与追踪）否决的宽限窗口（tick）。
     * <p>
     * 免死拦截（闪避 / 格挡 / 零血拉回）发生后的一小段时间里玩家仍视为受保护，
     * 避免「刚把角色救回来，紧接着就被强制移除或强制重生」。
     */
    public static final long FORCED_VETO_GRACE_TICKS = 40L;

    /**
     * 统一的「生存受保护」判定：受保护期间，本模组不接受把玩家强行移除、强行重生，
     * 也不接受把玩家从服务端 tick 集合或网络追踪里摘出去。
     * <p>
     * 覆盖：无敌开关、自动复活开关、复活无敌窗口、免死拦截后的宽限窗口。
     * 以后新增免死来源只需要改这里一处，所有否决点自动生效。
     */
    public static boolean isSurvivalGuarded(ServerPlayer player, PlayerStats stats) {
        if (player == null || stats == null) return false;
        return stats.isToggleActive("invincibility")
                || stats.isToggleActive("auto_revive")
                || isReviveInvulnerable(player, stats)
                || stats.isRecentDeathGuard(player.tickCount, FORCED_VETO_GRACE_TICKS);
    }

    /**
     * 当前线程是否正在处理玩家从死亡界面主动发来的重生请求（{@code PERFORM_RESPAWN}）。
     * <p>
     * {@code handleClientCommand} 里玩家点重生按钮与第三方模组直接调用 {@code PlayerList#respawn}
     * 走的是同一个方法，{@code PlayerListRespawnMixin} 无法自己分辨调用者。这里由
     * {@code RespawnGuardMixin} 在处理客户端重生包时打上服务端线程标记，让「玩家主动点重生」
     * 这条路径免受强制干预否决 —— 否则客户端卡在死亡界面时，即便请求被放行到 {@code respawn}，
     * 也会被当成外部强制重生而否决，界面依旧关不掉。
     */
    private static final ThreadLocal<ServerPlayer> CLIENT_RESPAWN_REQUEST = new ThreadLocal<>();

    public static void markClientRespawnRequest(ServerPlayer player) {
        if (player != null) CLIENT_RESPAWN_REQUEST.set(player);
    }

    public static void clearClientRespawnRequest() {
        CLIENT_RESPAWN_REQUEST.remove();
    }

    public static boolean isClientRespawnRequest(ServerPlayer player) {
        return player != null && CLIENT_RESPAWN_REQUEST.get() == player;
    }

    /**
     * 是否应否决对 {@code entity} 的强制干预（强制移除 / 强制重生 / tick·追踪摘除 / 强制移除流程）。
     * <p>
     * 只拦仍在线、尚未进入正常移除流程、未走过真实死亡流程的受保护服务端玩家。
     * 正常死亡重生、登出、切维度、区块卸载等路径在回调发生前实体已被标记 {@code isRemoved()}，
     * 真实死亡流程则已标记 {@code isDeathStarted()}，都会在这里放行。
     */
    public static boolean shouldVetoForcedIntervention(Entity entity) {
        if (!(entity instanceof ServerPlayer player)) return false;
        if (player.level() == null || player.level().isClientSide) return false;
        if (player.hasDisconnected() || player.isRemoved()) return false;
        PlayerStats stats = player.getCapability(PlayerStatsProvider.PLAYER_STATS).resolve().orElse(null);
        if (stats == null || stats.isDeathStarted()) return false;
        return isSurvivalGuarded(player, stats);
    }

    /**
     * 同步血量数据的写入侧防护（{@code SynchedEntityData#set} 调用）：
     * <ul>
     *   <li>无敌开启的玩家：拒绝把血量写成非满值（含 NaN / 负数），不再只靠 tick 末尾校准；</li>
     *   <li>禁疗期间的目标：拒绝绕过 {@code setHealth} 的血量上调同步写入。</li>
     * </ul>
     * 扣血 / 致死写 0 一律放行。
     */
    public static boolean shouldBlockSyncedHealthWrite(LivingEntity target, float newHealth) {
        if (target == null) return false;
        try {
            if (target instanceof Player player && isInvincibilityLocked(player)) {
                float max = player.getMaxHealth();
                if (!(max > 0.0F) || !Float.isFinite(max)) max = 20.0F;
                // 含 NaN：!(newHealth >= max) 对 NaN 同样为 true
                if (!(newHealth >= max)) return true;
            }
            return BanHealingHandler.shouldBlockSyncedHealthGain(target, newHealth);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 本 tick 是否刚由「原地复活」救回。
     * <p>
     * 供死亡事件最末层的复检使用：更晚执行的模组可能把 {@code LivingDeathEvent} 重新放行，
     * 只要这一 tick 已经触发过原地复活，就必须再次钉死取消，且不重复消耗冷却。
     */
    public static boolean wasAutoRevivedThisTick(ServerPlayer player, PlayerStats stats) {
        if (!stats.isToggleActive("auto_revive")) return false;
        long now = player.level().getGameTime();
        return now > 0L && stats.getLastReviveTime() == now;
    }

    /**
     * 为无敌玩家补满生命值
     */
    public static void applyInvincibilityTick(ServerPlayer player, PlayerStats stats) {
        // 死亡流程已经放行（死亡包已发）的玩家不再补血：把人拉活只会让客户端卡在死亡界面，
        // 而原版 handleClientCommand 看到服务端血量 > 0 会直接忽略「复活」请求。
        if (player.isDeadOrDying() || stats.isDeathStarted()) return;
        if (stats.isToggleActive("invincibility")) {
            if (player.getHealth() < player.getMaxHealth()) {
                BanHealingHandler.setHealthBypassed(player, player.getMaxHealth());
            }
        }
    }

    // ======================== 闪避 / 格挡 ========================

    /** 既没闪避也没格挡。 */
    public static final byte AVOID_NONE = 0;
    /** 闪避成功：这次攻击视为<b>未命中</b>。 */
    public static final byte AVOID_DODGE = 1;
    /** 格挡成功：这次攻击命中了，但被完全挡下。 */
    public static final byte AVOID_BLOCK = 2;

    /**
     * 一次攻击的去重键。
     * <p>
     * 取「直接来源实体」而不是 {@code DamageSource} 本身：弹射物的命中会先经过
     * {@code ProjectileImpactEvent}（那里只有弹射物实体，伤害源还没创建），
     * 再到 {@code LivingAttackEvent}（那里能拿到同一个弹射物）。用实体做键才能让这两层共用一次判定，
     * 否则闪避会被判定两次、实际概率翻倍。
     * <p>
     * 近战时「直接来源」是攻击者本人：同一 tick 内同一攻击者的多段伤害（主伤害 + 范围波及）
     * 共用一次判定，一次闪避全部落空。
     */
    private static Object avoidKey(net.minecraft.world.damagesource.DamageSource source) {
        net.minecraft.world.entity.Entity direct = source.getDirectEntity();
        return direct != null ? direct : source;
    }

    /**
     * 统一闪避 / 格挡判定入口。
     * <p>
     * 顺序：<b>先闪避，后格挡</b>。闪避的语义更强（攻击根本不存在），所以先判；
     * 闪避没触发才轮到格挡。同一次攻击在本 tick 内只判定一次，多层事件（攻击 / 伤害 / 死亡 /
     * 弹射物命中）复用同一个结果。
     *
     * @return {@link #AVOID_NONE} / {@link #AVOID_DODGE} / {@link #AVOID_BLOCK}
     */
    public static byte tryAvoid(ServerPlayer player, PlayerStats stats,
                                net.minecraft.world.damagesource.DamageSource source) {
        return tryAvoid(player, stats, avoidKey(source));
    }

    /** 弹射物命中阶段用：此时还没有伤害源，直接以弹射物实体作为去重键。 */
    public static byte tryAvoidProjectile(ServerPlayer player, PlayerStats stats,
                                          net.minecraft.world.entity.Entity projectile) {
        return tryAvoid(player, stats, projectile);
    }

    /**
     * 绕过伤害事件链的掉血补偿用：没有真实 {@code DamageSource} 时用一个独立的键，
     * 不与本 tick 真实事件的来源共用缓存（每 tick 一次调用，每次新建键即可）。
     */
    public static byte tryAvoidSynthetic(ServerPlayer player, PlayerStats stats) {
        return tryAvoid(player, stats, new Object());
    }

    /**
     * 血量对账：捕获「绕过标准伤害事件链」的非致死掉血，并按防御链补齐应生效的部分：
     * <ol>
     *   <li>无敌 / 复活无敌窗口：整段回滚（与事件层口径一致）；</li>
     *   <li>闪避 / 格挡：整段回滚（原有行为）；</li>
     *   <li>伤害减免：按比例回补被减伤的部分。</li>
     * </ol>
     * 免疫类需要 DamageSource 才能判断，绕过事件链时拿不到来源，这里不做猜测。
     * <p>
     * 判定条件（缺一不可）：
     * <ul>
     *   <li>上一 tick 结束时的血量快照有效（{@code > 0}），当前血量 {@code > 0} 且确实下降超过阈值；</li>
     *   <li>本 tick 没有走过任何标准伤害事件（{@link PlayerStats#getLastDamageEventTick()}）；
     *       有事件时说明掉血由事件层处理，跳过（宁可漏，不误伤）；</li>
     *   <li>玩家未被移除、死亡流程未放行（{@link PlayerStats#isDeathStarted()}）—— 真死放行。</li>
     * </ul>
     * 命中任一条时把血量恢复并返回 true；调用方负责同步客户端。
     */
    public static boolean reconcileHealthBypass(ServerPlayer player, PlayerStats stats) {
        if (player.isRemoved() || stats.isDeathStarted()) return false;
        float prevHp = stats.getLastKnownHealth();
        if (!(prevHp > 0) || !Float.isFinite(prevHp)) return false;
        float nowHp = player.getHealth();
        if (!(nowHp > 0)) return false; // 归零交给 preventZeroHealth / 死亡流程
        if (nowHp >= prevHp - 0.01f) return false;
        if (stats.getLastDamageEventTick() == player.tickCount) return false;

        float drop = prevHp - nowHp;
        com.infinitestats.util.diag.Diag.Trace trace = com.infinitestats.util.diag.Diag.trace(
                "defense.health_reconcile", player.getName().getString(), "onPlayerTick", player.tickCount);
        trace.step("health_drop", true, "hp=" + prevHp + "->" + nowHp);

        // 1) 无敌 / 复活无敌窗口：绕过事件链的掉血同样要回滚
        if (isDeathProtected(player, stats)) {
            restoreHealth(player, Math.min(player.getMaxHealth(), prevHp));
            player.deathTime = 0;
            trace.step("invincible", true, "restored=" + prevHp)
                    .commit(com.infinitestats.util.diag.Outcome.PASS, "invincible_restored");
            return true;
        }

        // 2) 闪避 / 格挡：整段回滚。本 tick 已经闪避/格挡成功过则直接复用（连带伤害同样生效）
        byte avoid = avoidFromTickSuccess(player, stats);
        if (avoid == AVOID_NONE) avoid = tryAvoidSynthetic(player, stats);
        if (avoid != AVOID_NONE) {
            restoreHealth(player, Math.min(player.getMaxHealth(), prevHp));
            player.deathTime = 0;
            player.displayClientMessage(
                    net.minecraft.network.chat.Component.translatable(avoid == AVOID_DODGE
                            ? "message.infinitestats.dodged"
                            : "message.infinitestats.blocked"), true);
            trace.step("avoid", true, avoid == AVOID_DODGE ? "dodged" : "blocked")
                    .commit(com.infinitestats.util.diag.Outcome.PASS);
            return true;
        }

        // 3) 伤害减免：按比例回补被减伤的部分（向上取整到可存活血量，不超过最大生命）
        float reducedDrop = applyDamageReduction(stats, drop);
        if (Float.isFinite(reducedDrop) && reducedDrop < drop - 0.01f) {
            float restore = Math.min(Math.max(0f, drop - reducedDrop), player.getMaxHealth() - nowHp);
            if (restore > 0.01f) {
                restoreHealth(player, nowHp + restore);
                trace.step("damage_reduction", true, "drop=" + drop + "->" + reducedDrop)
                        .commit(com.infinitestats.util.diag.Outcome.PASS, "reduction_restored");
                return true;
            }
        }

        trace.step("avoid", false, "roll_not_triggered")
                .commit(com.infinitestats.util.diag.Outcome.SKIP, "bypass_damage_applied");
        return false;
    }

    /**
     * 恢复玩家血量（防御对账用）：走禁疗放行上下文，避免「无敌 / 闪避恢复」被自身禁疗拦掉；
     * {@code setHealth} 被目标模组拦截时直接写底层同步数据，再不行走反射兜底。
     *
     * @return true = 恢复后血量确实大于 0
     */
    public static boolean restoreHealth(ServerPlayer player, float health) {
        if (player == null || !Float.isFinite(health)) return false;
        float current = player.getHealth();
        float desired = Math.min(player.getMaxHealth(), Math.max(1.0f, health));
        if (current > desired) desired = current;
        if (desired > current + 1.0E-4f) {
            final float targetHealth = desired;
            BanHealingHandler.runBypassed(() -> writeHealthDirect(player, targetHealth));
        }
        boolean restored = player.getHealth() > 0.0f;
        if (restored) {
            player.deathTime = 0;
            player.setAirSupply(player.getMaxAirSupply());
        }
        return restored;
    }

    /** 受击无敌帧延长的自有计时（世界游戏时间），存在玩家持久数据里。 */
    private static final String INVULN_UNTIL_TAG = "infinitestats_invuln_until";

    /** 受击后记录延长后的无敌帧到期时间（与 invulnerableTime 同步，但不受外部清零影响）。 */
    public static void recordInvulnFrames(ServerPlayer player, int durationTicks) {
        player.getPersistentData().putLong(INVULN_UNTIL_TAG,
                player.level().getGameTime() + Math.max(0, durationTicks));
    }

    /**
     * 恢复被外部清零 / 改短的受击无敌帧。
     * <p>
     * 部分模组会直接清 {@code invulnerableTime}（自己施法、强制连击等），
     * 只依赖原版字段的「受击无敌帧延长」会被悄悄破坏。这里按自有到期时间把剩余帧补回，
     * 让延长机制不依赖原版字段；剩余 ≤ 10 tick 时不补，保持原版「无敌帧结束」语义。
     */
    public static void maintainInvulnFrames(ServerPlayer player) {
        long until = player.getPersistentData().getLong(INVULN_UNTIL_TAG);
        if (until <= 0L) return;
        long remaining = until - player.level().getGameTime();
        if (remaining <= 0L) {
            player.getPersistentData().remove(INVULN_UNTIL_TAG);
            return;
        }
        if (remaining > 10L && player.invulnerableTime <= 10) {
            player.invulnerableTime = (int) Math.min(Integer.MAX_VALUE, remaining);
        }
    }

    private static final Map<Class<?>, List<Field>> INVULN_FIELD_CACHE = new ConcurrentHashMap<>();
    private static final Map<Class<?>, List<Method[]>> INVULN_SETTER_CACHE = new ConcurrentHashMap<>();

    /**
     * 「取消无敌帧」开关的通用清理：除原版 {@code invulnerableTime} 外，把目标身上按命名可识别的
     * 自定义无敌 / 命中冷却整数字段与 get/set 接口一并清零。纯通用反射，不针对任何具体模组。
     */
    public static void clearTargetInvulnerability(LivingEntity target) {
        if (target == null) return;
        target.invulnerableTime = 0;
        try {
            List<Field> fields = INVULN_FIELD_CACHE.computeIfAbsent(
                    target.getClass(), DefenseHandler::findInvulnIntFields);
            for (Field field : fields) {
                try {
                    if (field.getInt(target) != 0) field.setInt(target, 0);
                } catch (Throwable ignored) {
                    // 跳过不可写字段
                }
            }
        } catch (Throwable ignored) {
            // 反射异常不影响主流程
        }
        try {
            List<Method[]> pairs = INVULN_SETTER_CACHE.computeIfAbsent(
                    target.getClass(), DefenseHandler::findInvulnAccessorPairs);
            for (Method[] pair : pairs) {
                try {
                    Object current = pair[0].invoke(target);
                    if (current instanceof Integer value && value > 0) {
                        pair[1].invoke(target, 0);
                    }
                } catch (Throwable ignored) {
                    // 跳过调用失败的接口
                }
            }
        } catch (Throwable ignored) {
            // 反射异常不影响主流程
        }
    }

    private static List<Field> findInvulnIntFields(Class<?> clazz) {
        List<Field> out = new ArrayList<>();
        for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType() != int.class) continue;
                String name = field.getName().replace("_", "").replace("$", "").toLowerCase();
                if (!(name.contains("invul") || name.contains("hitcooldown"))) continue;
                try {
                    field.setAccessible(true);
                    out.add(field);
                } catch (Throwable ignored) {
                    // 跳过不可访问字段
                }
            }
        }
        return out;
    }

    private static List<Method[]> findInvulnAccessorPairs(Class<?> clazz) {
        List<Method> getters = new ArrayList<>();
        List<Method> setters = new ArrayList<>();
        for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method method : c.getDeclaredMethods()) {
                if (Modifier.isStatic(method.getModifiers())) continue;
                if (method.getParameterCount() == 0 && method.getReturnType() == int.class) {
                    getters.add(method);
                } else if (method.getParameterCount() == 1 && method.getParameterTypes()[0] == int.class) {
                    setters.add(method);
                }
            }
        }
        List<Method[]> out = new ArrayList<>();
        for (Method getter : getters) {
            String name = getter.getName();
            if (!name.startsWith("get") || name.length() <= 3) continue;
            String lower = name.toLowerCase();
            if (!(lower.contains("invul") || lower.contains("invulner") || lower.contains("hitcooldown"))) continue;
            String wanted = "set" + name.substring(3);
            for (Method setter : setters) {
                if (!setter.getName().equals(wanted) && !setter.getName().endsWith(wanted)) continue;
                try {
                    getter.setAccessible(true);
                    setter.setAccessible(true);
                    out.add(new Method[]{getter, setter});
                } catch (Throwable ignored) {
                    // 跳过不可访问方法
                }
                break;
            }
        }
        return out;
    }

    private static byte tryAvoid(ServerPlayer player, PlayerStats stats, Object key) {
        long tick = player.tickCount;
        Byte decided = stats.getAvoidDecision(key, tick);
        if (decided != null) return decided;

        byte result = AVOID_NONE;
        float dodgeChance = Math.min(stats.getStatValue(StatType.fromId("dodge_chance")),
                Config.DODGE_CHANCE_CAP.get().floatValue());
        if (dodgeChance > 0 && player.getRandom().nextFloat() < dodgeChance) {
            result = AVOID_DODGE;
        } else {
            float blockChance = Math.min(stats.getStatValue(StatType.fromId("block_chance")),
                    Config.BLOCK_CHANCE_CAP.get().floatValue());
            if (blockChance > 0 && player.getRandom().nextFloat() < blockChance) {
                result = AVOID_BLOCK;
            }
        }
        stats.putAvoidDecision(key, tick, result);
        return result;
    }

    /**
     * 零血兜底：血量被外部直接清零（没有走原版死亡流程）时，用上一 tick 的血量快照拉回来。
     * <p>
     * 为什么需要绕开事件：有些处决实现直接 {@code setHealth(0)} 并反复清零，而它们在
     * {@code LivingDeathEvent} 上以 LOWEST 优先级 {@code setCanceled(false)}，
     * 会把任何模组的「取消死亡」撤销掉 —— 事件层没有剩余手段。
     * <p>
     * 必须区分「被清零」与「真的死了」：后者的死亡包已经发给客户端，客户端的死亡界面已经弹出来，
     * 这时再把服务端血量拉回来，就会出现「客户端已死、服务端角色还活着被怪围殴」。
     * 判断依据是 {@link PlayerStats#isDeathStarted()}（由 {@code ServerPlayer#die} 的注入打标记）；
     * 不能只看 {@code Pose.DYING} —— {@code ServerPlayer.die} 不调用 {@code super.die}，
     * 该姿态对玩家永远不会出现。
     *
     * @return true = 做过恢复，调用方负责同步给客户端
     */
    public static boolean preventZeroHealth(ServerPlayer player, PlayerStats stats) {
        if (player.isRemoved()) return false;
        if (player.getHealth() > 0) {
            // 血量已恢复，不需要兜底。这里**不能**顺手 clearDeathStarted：
            // 死亡包可能已经发给客户端（死亡界面已弹出），之后血量被外部回血/原地复活拉回正数时，
            // 若把标记清掉，RespawnGuardMixin 就识别不出「这个玩家死过、客户端还在死亡界面」，
            // 原版又会因血量 > 0 直接忽略重生请求 —— 表现就是点重生按钮毫无反应。
            // 标记只在「真正取消了死亡流程」的路径（tryLethalAvoid / handleAutoRevive / 死亡事件反取消）
            // 以及重生到新实体（copyFrom 不复制该标记）时清除。
            return false;
        }
        // 原版死亡流程已经放行（ServerPlayer.die 已经给客户端发过死亡包）：这时再拉回来，
        // 服务端角色会变成「活着但客户端死亡界面还挂着」，怪物照常继续攻击这具尸体。
        if (stats.isDeathStarted()) return false;
        // Pose.DYING 兜底：ServerPlayer.die 不调用 super.die，这个姿态对玩家永远不成立，
        // 但保留判断以免将来实现变化 / 其它实体路径漏标。
        if (player.getPose() == net.minecraft.world.entity.Pose.DYING) return false;

        // 闪避 / 格挡兜底：绕过事件链直接把血量清零（没走 die）时也补一次判定；
        // 本 tick 已经闪避/格挡成功过则直接复用。
        byte avoid = avoidFromTickSuccess(player, stats);
        if (avoid == AVOID_NONE) avoid = tryAvoidSynthetic(player, stats);

        float restore = stats.getLastKnownHealth();
        if (!(restore > 0) || !Float.isFinite(restore)) {
            restore = Math.max(1.0f, player.getMaxHealth() * 0.5f);
        }
        boolean restored = restoreHealth(player, Math.min(player.getMaxHealth(), Math.max(1.0f, restore)));
        player.deathTime = 0;
        player.setAirSupply(player.getMaxAirSupply());
        if (restored) stats.markDeathGuard(player.tickCount);
        if (avoid != AVOID_NONE) {
            player.displayClientMessage(
                    net.minecraft.network.chat.Component.translatable(avoid == AVOID_DODGE
                            ? "message.infinitestats.dodged"
                            : "message.infinitestats.blocked"), true);
        }
        return restored;
    }

    /**
     * 致死闪避 / 格挡：死亡事件里的最后一道判定。
     * <p>
     * 走到这里说明这次伤害完全绕过了 {@code hurt()} 管线（外部直接 {@code setHealth(0)} + {@code die()}，
     * 或本模组真伤对玩家的直接扣血），前面几层都接不住。成功后把血量恢复到本 tick 开始前的快照，
     * 并取消死亡事件。
     * <p>
     * 与「自动复活」的区别：这一层不消耗复活冷却 —— 它挡的是「伤害」，不是「死亡」。
     * 若本 tick 已经成功闪避 / 格挡过（同一次攻击引发的连带致死、直接扣血），直接复用该结果。
     *
     * @return {@link #AVOID_NONE} = 没拦住；否则已经恢复血量，调用方必须取消死亡事件
     */
    public static byte tryLethalAvoid(ServerPlayer player, PlayerStats stats,
                                      net.minecraft.world.damagesource.DamageSource source) {
        byte result = tryAvoidOrRecent(player, stats, source);
        if (result == AVOID_NONE) return AVOID_NONE;

        float restore = stats.getLastKnownHealth();
        if (!(restore > 0) || !Float.isFinite(restore)) restore = 1.0f;
        restoreHealth(player, Math.min(player.getMaxHealth(), Math.max(1.0f, restore)));
        stats.markDeathGuard(player.tickCount);
        player.deathTime = 0;
        player.setAirSupply(player.getMaxAirSupply());
        player.fallDistance = 0;
        // 这一击被拦下了，死亡流程没有放行 —— 零血兜底仍然可以接管
        stats.clearDeathStarted();
        return result;
    }

    /**
     * 闪避 / 格挡判定（覆盖更广）：先复用本 tick 已经成功的闪避 / 格挡结果，
     * 没有才按本次来源去重判定。{@code key} 可以是 {@code DamageSource}（按直接来源去重）、
     * 效果 / 事件对象等，为 {@code null} 时用独立键。
     */
    public static byte tryAvoidOrRecent(ServerPlayer player, PlayerStats stats, Object key) {
        byte recent = avoidFromTickSuccess(player, stats);
        if (recent != AVOID_NONE) return recent;
        if (key instanceof net.minecraft.world.damagesource.DamageSource source) {
            return tryAvoid(player, stats, source);
        }
        return tryAvoid(player, stats, key != null ? key : new Object());
    }

    /** 本 tick 是否已经成功闪避 / 格挡过（0 = 没有，1 = 闪避，2 = 格挡）。 */
    public static byte avoidFromTickSuccess(ServerPlayer player, PlayerStats stats) {
        byte result = stats.getAvoidSuccess(player.tickCount);
        return (result == AVOID_DODGE || result == AVOID_BLOCK) ? result : AVOID_NONE;
    }

    /**
     * 计算伤害减免后的伤害值（正=减伤，负=增伤）
     */
    public static float applyDamageReduction(PlayerStats stats, float amount) {
        float reduction = stats.getStatValue(StatType.fromId("damage_reduction"));
        if (reduction != 0) {
            // 减免上限由配置决定：默认 1.0 允许减到 100%（免疫），设成 0.9 则最多减 90%
            float cap = Config.DAMAGE_REDUCTION_CAP.get().floatValue();
            reduction = Math.min(reduction, cap);
            float factor = 1.0f - reduction;
            if (factor <= 0) return 0; // 减免≥100% → 免疫
            return amount * factor;
        }
        return amount;
    }

    /**
     * 处理摔落伤害减免（正=减免，负=增伤）
     */
    public static float applyFallDamageReduction(PlayerStats stats, float amount, boolean isFall) {
        return applyFallDamageReduction(null, stats, amount, isFall);
    }

    /** 带诊断的重载：有玩家上下文时记录免摔落开关的判定链。 */
    public static float applyFallDamageReduction(ServerPlayer player, PlayerStats stats, float amount, boolean isFall) {
        if (!isFall) return amount;

        float fallResist = stats.getStatValue(StatType.fromId("fall_resist"));
        if (fallResist != 0) {
            float factor = 1.0f - fallResist;
            // 减免≥100% → 仍有至少10%伤害残留，避免完全免疫（no_fall_damage开关才是完全免疫）
            amount *= Math.max(0.1f, factor);
        }

        // 免疫摔落开关（优先于任何计算）
        boolean noFall = player != null
                ? com.infinitestats.util.diag.Diag.toggle(
                        player, stats, "no_fall_damage", "applyFallDamageReduction",
                        stats.isToggleActive("no_fall_damage"))
                : stats.isToggleActive("no_fall_damage");
        if (noFall) {
            return 0;
        }
        return amount;
    }

    /**
     * 检查免疫类型
     */
    public static boolean isImmune(PlayerStats stats, net.minecraft.world.damagesource.DamageSource source, ServerPlayer player) {
        // 火焰免疫
        if (com.infinitestats.util.diag.Diag.toggle(
                player, stats, "fire_immunity", "isImmune",
                stats.isToggleActive("fire_immunity")) && source.is(DamageTypeTags.IS_FIRE)) {
            return true;
        }
        // 弹射物免疫
        if (com.infinitestats.util.diag.Diag.toggle(
                player, stats, "projectile_immunity", "isImmune",
                stats.isToggleActive("projectile_immunity")) && source.is(DamageTypeTags.IS_PROJECTILE)) {
            return true;
        }
        // 爆炸免疫
        if (com.infinitestats.util.diag.Diag.toggle(
                player, stats, "explosion_immunity", "isImmune",
                stats.isToggleActive("explosion_immunity")) && source.is(DamageTypeTags.IS_EXPLOSION)) {
            return true;
        }
        // 窒息免疫 - inWall伤害没有实体来源，需通过player获取damageSources
        if (com.infinitestats.util.diag.Diag.toggle(
                player, stats, "suffocation_immunity", "isImmune",
                stats.isToggleActive("suffocation_immunity")) &&
                source == player.level().damageSources().inWall()) {
            return true;
        }
        return false;
    }

    /**
     * 反伤重入保护：反伤造成的伤害本身不再触发新的反伤，
     * 避免 PvP 中双方都带反伤 / 闪避时互相反射形成无限递归。
     */
    private static final ThreadLocal<Boolean> REFLECTING = ThreadLocal.withInitial(() -> false);

    /**
     * 处理伤害反射
     */
    public static void applyDamageReflection(ServerPlayer player, PlayerStats stats,
            float amount, LivingEntity attacker) {
        reflectToAttacker(player, stats, amount, attacker);
    }

    /**
     * 闪避 / 格挡成功时的反伤：按 {@code damage_reflection} 比例把被挡下的这一击反弹给攻击者。
     * <p>
     * 闪避与格挡都会触发反伤。闪避 / 格挡会取消 {@code LivingAttackEvent}，后续
     * {@code LivingHurtEvent} 不会触发，原反伤入口收不到这次攻击，所以在闪避 / 格挡判定成功处
     * 单独补一次。基数取本次攻击的原始伤害（{@code LivingAttackEvent#getAmount()}），
     * 受 {@code Combat.damageReflectionCap} 上限钳制。
     *
     * @return true = 已对攻击者施加反伤
     */
    public static boolean applyAvoidReflection(ServerPlayer player, PlayerStats stats,
                                               float blockedAmount, net.minecraft.world.damagesource.DamageSource source) {
        if (source == null || !(blockedAmount > 0) || Float.isNaN(blockedAmount)) return false;
        LivingEntity attacker = null;
        if (source.getEntity() instanceof LivingEntity byOwner && byOwner != player) {
            attacker = byOwner;
        } else if (source.getDirectEntity() instanceof LivingEntity byDirect && byDirect != player) {
            attacker = byDirect;
        }
        if (attacker == null) return false;
        return reflectToAttacker(player, stats, blockedAmount, attacker);
    }

    private static boolean reflectToAttacker(ServerPlayer player, PlayerStats stats,
                                             float amount, LivingEntity attacker) {
        if (attacker == null || attacker == player || !(amount > 0)) return false;
        if (REFLECTING.get()) return false;
        float reflection = Math.min(stats.getStatValue(StatType.fromId("damage_reflection")),
                Config.DAMAGE_REFLECTION_CAP.get().floatValue());
        if (!(reflection > 0)) return false;
        double raw = (double) AttackHandler.sanitizeAmount(amount) * reflection;
        if (!(raw > 0) || Double.isNaN(raw)) return false;
        float reflectDmg = (float) Math.min(Float.MAX_VALUE, raw);
        if (!(reflectDmg > 0)) return false;
        REFLECTING.set(true);
        try {
            // 反伤走不可削减的直接结算：不再经过 hurt()，因此不会被对方的无敌帧、
            // 护甲/减伤回调、保护附魔、模组护盾或单次伤害上限吞掉/削减；
            // 击杀归属仍是反伤的玩家，非玩家目标照常走掉落/经验与强制收尾。
            AttackHandler.applyUnavoidableTrueDamage(attacker, reflectDmg, player, AttackHandler.DAMAGE_REFLECTION);
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            REFLECTING.remove();
        }
    }
}
