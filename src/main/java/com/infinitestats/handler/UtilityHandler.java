package com.infinitestats.handler;

import com.infinitestats.Config;
import com.infinitestats.compat.ColdSweatCompat;
import com.infinitestats.compat.CuriosBridge;
import com.infinitestats.compat.EnergyCompat;
import com.infinitestats.compat.GoetyCompat;
import com.infinitestats.compat.ManaCompat;
import com.infinitestats.compat.SuperbWarfareCompat;
import com.infinitestats.compat.TaczCompat;
import com.infinitestats.compat.ThirstCompat;
import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.StatCategory;
import com.infinitestats.stats.StatType;
import com.infinitestats.stats.VeinMinerConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.food.FoodData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.Level;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.*;

/**
 * 功能类属性处理器
 * 处理：夜视、水下呼吸、免饥饿、物品磁铁、隐身、连锁挖掘、自动冶炼、经验磁铁等
 */
public class UtilityHandler implements StatEffectHandler {

    @Override
    public String getId() {
        return "utility";
    }

    @Override
    public StatType[] getSupportedStats() {
        return StatType.getByCategory(StatCategory.UTILITY);
    }

    @Override
    public void onTick(ServerPlayer player, PlayerStats stats, long tickCount) {
        // 夜视：每 tick 强制维持（forceAddEffect 绕过其他模组对 Applicable 事件的拦截/清除）
        applyNightVision(player, stats);

        // 每5tick处理磁铁和效果
        if (tickCount % 5 == 0) {
            applyItemMagnet(player, stats);
            applyXpMagnet(player, stats);
            applyInvisibility(player, stats);
        }

        // 每 4 tick（约 5 次/秒）处理弹射物追踪：降低扫描频率即可大幅降低开销，
        // 对追踪平滑度影响极小
        if (tickCount % 4 == 0) {
            applyProjectileTracking(player, stats);
        }

        // 每2秒处理呼吸、饥饿和幸运
        if (tickCount % 40 == 0) {
            applyWaterBreathing(player, stats);
            applyLootLuck(player, stats);
        }

        // 每0.5秒处理饥饿
        if (tickCount % 10 == 0) {
            applyNoHunger(player, stats);
        }

        // 每1秒处理自动修理
        if (tickCount % 20 == 0) {
            applyAutoRepair(player, stats);
        }

        // 自动入库：变更驱动 —— 背包这一 tick 内变过（InventoryChangeMixin 打的标记）才查存储网络，
        // 内部再按配置的最短间隔节流。没变化时只有一次 Set 查询，不再每秒无条件扫背包。
        try {
            com.infinitestats.compat.AutoDeposit.tick(player, stats, tickCount);
        } catch (Throwable t) {
            t.printStackTrace();
        }

        // 交易即刻补货：正在与村民交易时把已消耗的条目立刻补满
        if (tickCount % 5 == 0 && stats.isToggleActive("trade_restock")) {
            try {
                restockTrade(player);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }

        // 钓鱼：自动钓鱼（主手持竿自动抛竿、咬钩即收杆）+ 立即咬钩（压缩咬钩前的两段等待）。
        // 每 tick 检查，因为咬钩窗口只有 20~40 tick
        if (stats.isToggleActive("auto_fish") || stats.isToggleActive("instant_bite")) {
            try {
                AutoFish.tick(player, stats);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }

        // 诡厄巫法（Goety）：灵魂能量恒满。没装该模组 / 没解锁时在第一句就短路，零开销
        if (stats.isToggleActive("goety_infinite_soul")) {
            try {
                GoetyCompat.onTick(player, stats);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }

        // 无限能源 / 无限魔力：每 tick 兜底补满背包 / 饰品 / 坐骑 / 自己放下的方块。
        // 两个联动内部各自懒解析反射、未装对应模组时永久短路，所以这里只做开关判断
        if (stats.isToggleActive("infinite_energy")) {
            try {
                EnergyCompat.onTick(player, stats, tickCount);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }
        if (stats.isToggleActive("infinite_mana")) {
            try {
                ManaCompat.onTick(player, tickCount);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }

        // 免口渴 / 免体温：同样每 tick 兜底补满（消耗散落在对方模组的多条分支里，补满只有一处）
        if (stats.isToggleActive("no_thirst")) {
            try {
                ThirstCompat.onTick(player);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }
        if (stats.isToggleActive("no_temperature")) {
            try {
                ColdSweatCompat.onTick(player);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }

        // 卓越前线：手持枪械补弹 / 清热量、载具武器补弹 / 清热量 / 干扰弹 / 载具血量。
        // 没装该模组时内部永久短路；这里按 5 tick 一次（弹匣掉空这点延迟无感，且省扫描）
        if (tickCount % 5 == 0) {
            try {
                SuperbWarfareCompat.onTick(player, stats);
            } catch (Throwable t) {
                t.printStackTrace();
            }
            // TACZ（永恒枪械工坊：零）：手持枪械补弹 / 清热量，同上 5 tick 一次、未装时永久短路
            try {
                TaczCompat.onTick(player, stats);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }

        // 火焰免疫时清除火焰
        if (stats.isToggleActive("fire_immunity")) {
            player.clearFire();
        }
    }

    /**
     * 交易即刻补货的兜底路径。
     * <p>
     * 主路径是 {@code StatEventHandler#onTradeWithVillager}（1.21.1 的 NeoForge 事件，只在成交那一次动手）；
     * 这里按「正在与村民交易」每 5 tick 补一次，覆盖事件没触发到的情况（例如其它模组改写了成交流程），
     * 两条路径都用 {@code resetUses}，因此重复执行也没有副作用。
     */
    private static void restockTrade(ServerPlayer player) {
        if (!(player.containerMenu instanceof net.minecraft.world.inventory.MerchantMenu menu)) return;
        net.minecraft.world.item.trading.MerchantOffers offers = menu.getOffers();
        if (offers == null || offers.isEmpty()) return;

        boolean changed = false;
        for (int i = 0; i < offers.size(); i++) {
            net.minecraft.world.item.trading.MerchantOffer offer = offers.get(i);
            if (offer.getUses() > 0) {
                offer.resetUses();
                changed = true;
            }
        }
        if (!changed) return;

        // 补货只改了服务端的 offers，客户端界面仍显示「已用完」，重发一次交易列表把权威状态推过去
        player.sendMerchantOffers(menu.containerId, offers, menu.getTraderLevel(), menu.getTraderXp(),
                true, true);
    }

    @Override
    public void onLogin(ServerPlayer player, PlayerStats stats) {
        applyNightVision(player, stats);
        applyInvisibility(player, stats);
    }

    @Override
    public void onRespawn(ServerPlayer player, PlayerStats stats) {
        applyNightVision(player, stats);
        applyInvisibility(player, stats);
    }

    @Override
    public void onDimensionChange(ServerPlayer player, PlayerStats stats) {
        applyNightVision(player, stats);
        applyInvisibility(player, stats);
    }

    @Override
    public boolean isEnabled() {
        return true;
    }

    /**
     * 应用夜视效果
     * toggle ON → 始终确保夜视生效；toggle OFF → 仅当由本模组提供时才移除
     * 优化：只在玩家没有夜视效果时才施加，避免反复刷新
     */
    private void applyNightVision(ServerPlayer player, PlayerStats stats) {
        boolean nightVision = stats.isToggleActive("night_vision");
        boolean weProvided = stats.isProviding("night_vision");

        if (nightVision) {
            // 使用 forceAddEffect 直接写入效果，不触发 MobEffectEvent.Applicable，
            // 从而绕过其他模组（如免疫类/夜视管理类）对该事件的 DENY 拦截。
            // 仍然每 tick 检查一次（保证被中途清除时立即补回、无闪烁），
            // 但只有「当前那条不是我们放的无限夜视」时才真正写入 ——
            // 稳态下每 tick 只多一次效果表查询，不再每次新建 MobEffectInstance。
            if (!isOurInfiniteEffect(player.getEffect(MobEffects.NIGHT_VISION))) {
                player.forceAddEffect(new MobEffectInstance(MobEffects.NIGHT_VISION,
                        MobEffectInstance.INFINITE_DURATION, 0, false, false, true), player);
            }
            stats.setProviding("night_vision", true);
        } else if (weProvided) {
            player.removeEffect(MobEffects.NIGHT_VISION);
            stats.setProviding("night_vision", false);
        }
    }

    /**
     * 判断这条效果是不是「本模组放的那一条无限、0 级、隐藏粒子」的效果。
     * <p>
     * 稳态下 {@code forceAddEffect} 本来就因为「数值没变」不会发同步包，
     * 但每 tick 新建一个 {@link MobEffectInstance} 依然是纯浪费 —— 这里先比对一次就跳过写入。
     */
    public static boolean isOurInfiniteEffect(MobEffectInstance effect) {
        return effect != null
                && effect.getDuration() == MobEffectInstance.INFINITE_DURATION
                && effect.getAmplifier() == 0
                && !effect.isAmbient()
                && !effect.isVisible()
                && effect.showIcon();
    }

    /**
     * 应用水下呼吸
     */
    private void applyWaterBreathing(ServerPlayer player, PlayerStats stats) {
        boolean waterBreathing = stats.isToggleActive("water_breathing");
        if (waterBreathing) {
            player.setAirSupply(player.getMaxAirSupply());
            player.removeEffect(MobEffects.WATER_BREATHING);
        }
    }

    /**
     * 应用免饥饿
     */
    private void applyNoHunger(ServerPlayer player, PlayerStats stats) {
        boolean noHunger = stats.isToggleActive("no_hunger");
        if (noHunger) {
            FoodData food = player.getFoodData();
            food.setFoodLevel(20);
            food.setSaturation(20.0f);
            food.setExhaustion(0.0f);
        }
    }

    /**
     * 应用隐身
     * 使用原版隐身药水效果，同时 setInvisible 作为备用视觉机制。
     * 原因：药水效果负责怪物 AI（降低检测范围）和渲染（含盔甲/手持物品），
     *       setInvisible 作为视觉备份，防止其他模组清除药水效果时导致模型闪现。
     * 优化：只在玩家没有隐身效果时才重新施加，避免每 5 tick 无意义刷新触发 mod 冲突。
     * 保护：关闭时只移除"自己的"隐身效果（特征：无限时长+等级0），避免误删其他模组的隐身。
     * toggle ON → 始终确保隐身生效；toggle OFF → 仅当效果属于本模组时才移除
     */
    private void applyInvisibility(ServerPlayer player, PlayerStats stats) {
        boolean invis = stats.isToggleActive("invisibility");
        boolean weProvided = stats.isProviding("invisibility");

        if (invis) {
            // 使用 forceAddEffect 直接写入效果，不触发 MobEffectEvent.Applicable，
            // 从而绕过其他模组对隐身效果的 DENY 拦截。
            // 仅在效果缺失时施加，避免每 5 tick 无意义刷新。
            if (!player.hasEffect(MobEffects.INVISIBILITY)) {
                player.forceAddEffect(new MobEffectInstance(MobEffects.INVISIBILITY,
                        MobEffectInstance.INFINITE_DURATION, 0, false, false, true), player);
            }
            // setInvisible 作为备用视觉机制：即使药水效果被其他模组清除，玩家模型仍不可见
            player.setInvisible(true);
            stats.setProviding("invisibility", true);
        } else if (weProvided) {
            // 关键：只移除"我们自己的"隐身效果
            // 通过检查当前效果的参数（无限时长、等级0）来判断是否由本模组施加
            // 如果参数不匹配，说明隐身已被其他模组重新施加，绝不应移除
            MobEffectInstance currentEffect = player.getEffect(MobEffects.INVISIBILITY);
            boolean isOurEffect = currentEffect != null
                    && currentEffect.isInfiniteDuration()
                    && currentEffect.getAmplifier() == 0;

            if (isOurEffect) {
                player.removeEffect(MobEffects.INVISIBILITY);
            }
            // 只有在确实没有隐身效果（来自任何模组）时才关闭 setInvisible 标志
            if (!player.hasEffect(MobEffects.INVISIBILITY)) {
                player.setInvisible(false);
            }
            stats.setProviding("invisibility", false);
        }
    }

    /**
     * 应用物品磁铁 — 立即收集范围内的掉落物
     * 范围由配置文件 magnetRange 决定（默认 10 格，3-50 可调）
     */
    private void applyItemMagnet(ServerPlayer player, PlayerStats stats) {
        if (!stats.isToggleActive("item_magnet")) return;

        double range = Config.MAGNET_RANGE.get();

        AABB area = new AABB(
                player.getX() - range, player.getY() - range, player.getZ() - range,
                player.getX() + range, player.getY() + range, player.getZ() + range
        );

        List<ItemEntity> items = player.level().getEntitiesOfClass(ItemEntity.class, area);

        for (ItemEntity item : items) {
            if (item.isRemoved() || item.hasPickUpDelay()) continue;
            item.playerTouch(player);
        }
    }

    /**
     * 应用经验磁铁 — 范围由配置文件 magnetRange 决定
     */
    private void applyXpMagnet(ServerPlayer player, PlayerStats stats) {
        if (!stats.isToggleActive("xp_magnet")) return;

        double range = Config.MAGNET_RANGE.get();
        AABB area = new AABB(
                player.getX() - range, player.getY() - range, player.getZ() - range,
                player.getX() + range, player.getY() + range, player.getZ() + range
        );

        List<ExperienceOrb> orbs = player.level().getEntitiesOfClass(ExperienceOrb.class, area);
        Vec3 playerPos = player.position();

        for (ExperienceOrb orb : orbs) {
            Vec3 diff = playerPos.subtract(orb.position());
            double dist = diff.length();
            if (dist > 1.0) {
                orb.setDeltaMovement(diff.normalize().scale(0.5));
            }
        }
    }

    /**
     * 弹射物追踪 — 让玩家发射的弹射物自动转向追踪敌人。
     * <p>
     * 目标筛选按两级进行：
     * <ol>
     *   <li><b>隔着方块的直接排除</b>：用 {@code player.hasLineOfSight} 判断玩家与目标之间
     *       是否被方块挡住，挡住的不追 —— 追过去也只会撞墙；</li>
     *   <li><b>视野锥内的优先</b>：同样看得见的目标里，落在玩家前方约 ±60° 视锥内的先选；
     *       视锥内一个都没有时才退回到视锥外但仍可见的目标。</li>
     * </ol>
     * 性能：仍在玩家周围「配置半径」内扫描（避免全维度实体遍历）。视线与视锥判定都放在
     * 弹射物循环<b>之外</b>、每个敌人只算一次，不随弹射物数量重复计算；
     * {@code hasLineOfSight} 内部自带 128 格上限与一次方块射线，开销可控。
     * 调用频率由 onTick 节流为每 4 tick 一次。
     */
    private void applyProjectileTracking(ServerPlayer player, PlayerStats stats) {
        if (!stats.isToggleActive("projectile_tracking")) return;

        Level level = player.level();
        double range = Config.PROJECTILE_TRACKING_RANGE.get();
        // 以玩家为中心的有限扫描范围，避免对全维度实体做 O(实体数) 遍历
        AABB area = new AABB(
                player.getX() - range, player.getY() - range, player.getZ() - range,
                player.getX() + range, player.getY() + range, player.getZ() + range);

        // 获取玩家发射的弹射物（限定在扫描范围内）
        List<Projectile> projectiles = level.getEntitiesOfClass(Projectile.class, area,
                p -> p.getOwner() == player && !p.isRemoved());
        if (projectiles.isEmpty()) return;

        // 获取扫描范围内的敌对生物
        List<Mob> enemies = level.getEntitiesOfClass(Mob.class, area,
                m -> m instanceof Enemy && m.isAlive() && !m.isRemoved());
        if (enemies.isEmpty()) return;

        // 先筛掉隔墙的，再分出视野锥内的两个候选池。二者都不依赖具体弹射物，
        // 提前算好供下面复用，避免每支弹射物把同一批敌人重算一遍。
        List<Mob> visible = new ArrayList<>();
        List<Mob> inView = new ArrayList<>();
        for (Mob enemy : enemies) {
            if (!player.hasLineOfSight(enemy)) continue;
            visible.add(enemy);
            if (isInPlayerViewCone(player, enemy)) inView.add(enemy);
        }
        if (visible.isEmpty()) return;

        for (Projectile proj : projectiles) {
            if (proj.isRemoved()) continue;

            // 视野内的优先；一个都没有时再退回到视野外但仍可见的目标
            LivingEntity target = closestTo(proj, inView);
            if (target == null) target = closestTo(proj, visible);
            if (target == null) continue;

            // 计算追踪方向，瞄准身体中部
            Vec3 projPos = proj.position();
            Vec3 targetPos = target.position().add(0, target.getBbHeight() * 0.6, 0);
            Vec3 direction = targetPos.subtract(projPos).normalize();

            // 直接重定向速度到目标方向，保持原速度
            double currentSpeed = proj.getDeltaMovement().length();
            proj.setDeltaMovement(direction.scale(currentSpeed));
        }
    }

    /** 视锥半角余弦，0.5 约等于玩家正前方 ±60°。 */
    private static final double VIEW_CONE_COS = 0.5;

    /** 目标是否落在玩家前方的视锥内。 */
    private static boolean isInPlayerViewCone(ServerPlayer player, LivingEntity target) {
        Vec3 look = player.getViewVector(1.0f).normalize();
        Vec3 toTarget = target.getEyePosition().subtract(player.getEyePosition());
        // 贴脸时方向向量退化，直接视作在视野内
        if (toTarget.lengthSqr() < 1.0E-4) return true;
        return look.dot(toTarget.normalize()) >= VIEW_CONE_COS;
    }

    /** 在候选集合里找离弹射物最近的一个；集合为空时返回 {@code null}。 */
    private static LivingEntity closestTo(Projectile proj, List<Mob> candidates) {
        LivingEntity best = null;
        double bestDist = Double.MAX_VALUE;
        for (Mob candidate : candidates) {
            double dist = proj.distanceToSqr(candidate);
            if (dist < bestDist) {
                bestDist = dist;
                best = candidate;
            }
        }
        return best;
    }

    /**
     * 自动修理（{@code auto_repair} 开关）—— 直接把耐久补满。
     * <p>
     * 「开启后不再消耗耐久」由 {@code AutoRepairDurabilityMixin} 在
     * {@link ItemStack#hurtAndBreak} 的入口拦下，这里只负责把已经磨损的物品一次性补满
     * （每秒扫一次，涵盖主物品栏 / 盔甲 / 副手 / Curios 饰品）。
     */
    private void applyAutoRepair(ServerPlayer player, PlayerStats stats) {
        if (!stats.isToggleActive("auto_repair")) return;

        boolean changed = false;
        List<ItemStack> allItems = new ArrayList<>();
        allItems.addAll(player.getInventory().items);
        allItems.addAll(player.getInventory().armor);
        allItems.addAll(player.getInventory().offhand);

        for (ItemStack stack : allItems) {
            if (!stack.isEmpty() && stack.isDamaged()) {
                stack.setDamageValue(0);
                changed = true;
            }
        }
        // 饰品栏是 Curios 自己挂的容器，不在原版 Inventory 里
        if (CuriosBridge.isLoaded()) {
            final boolean[] curioChanged = {false};
            CuriosBridge.forEachStack(player, stack -> {
                if (stack.isDamaged()) {
                    stack.setDamageValue(0);
                    curioChanged[0] = true;
                }
            });
            changed |= curioChanged[0];
        }
        // 改的是容器里的 ItemStack，必须主动同步，否则客户端耐久条停在旧值
        if (changed) {
            player.getInventory().setChanged();
            player.inventoryMenu.broadcastChanges();
            if (player.containerMenu != player.inventoryMenu) player.containerMenu.broadcastChanges();
        }
    }

    // ========== 连锁挖掘 & 自动冶炼 ==========

    /**
     * 查询某个掉落物的熔炼结果（数据驱动，兼容任意模组矿石）。
     * 优先匹配高炉（Blasting）配方，其次回退普通熔炉（Smelting）配方。
     * 所有注册了熔炼配方的矿物（包括模组矿、深层变体等）都会被正确冶炼。
     */
    private static ItemStack getSmeltResult(ItemStack stack, ServerLevel level) {
        if (stack.isEmpty()) return ItemStack.EMPTY;

        SingleRecipeInput input = new SingleRecipeInput(stack);

        RecipeManager rm = level.getRecipeManager();
        AbstractCookingRecipe recipe = rm.getRecipeFor(RecipeType.BLASTING, input, level)
                .map(RecipeHolder::value).orElse(null);
        if (recipe == null) {
            recipe = rm.getRecipeFor(RecipeType.SMELTING, input, level)
                    .map(RecipeHolder::value).orElse(null);
        }
        if (recipe == null) return ItemStack.EMPTY;

        ItemStack result = recipe.getResultItem(level.registryAccess());
        return result == null ? ItemStack.EMPTY : result;
    }

    /**
     * 连锁过程中触发的破坏事件：交给原版处理这一格即可，不再二次扩散。
     * <p>
     * 没有这道闸门就会「连锁里的连锁」层层扩散（每一层都重新 BFS 一遍）。
     */
    private static final ThreadLocal<Boolean> CHAINING = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /**
     * 处理连锁挖掘和自动冶炼（第五批重做版）。
     * <p>
     * 分工是这样定的（旧实现自己在事件里补主方块掉落，而原版的掉落发生得更晚，于是主方块掉两份）：
     * <ul>
     *   <li>{@code auto_smelt} 关闭、且没开「掉落直接进背包」→ 完全不碰掉落：主方块照旧由原版处理；
     *       连锁方块用 {@code player.gameMode.destroyBlock} 走完整原版流程，
     *       其他模组的保护事件、统计、耐久、经验一律正确。</li>
     *   <li>开了 {@code auto_smelt} 或「掉落直接进背包」→ 取消事件、由本模组接管这一批方块的破坏与掉落
     *       （不接管就没法往掉落里额外塞一份成品 / 直接塞进背包），接管时自行补发经验、统计与工具耐久。</li>
     * </ul>
     * 个人设置（{@link VeinMinerConfig}）在这里生效：需潜行、单次方块数、匹配模式、保护工具、代价。
     *
     * @param event 触发这次处理的事件；接管时会被取消
     */
    public static void handleVeinMinerAndAutoSmelt(ServerPlayer player, PlayerStats stats,
            BlockPos pos, BlockState state, ServerLevel level, BlockEvent.BreakEvent event) {
        // 连锁过程中触发的破坏事件：交给原版处理这一格即可，不再二次扩散
        if (CHAINING.get()) return;

        boolean autoSmelt = stats.isToggleActive("auto_smelt");
        boolean veinMiner = stats.isToggleActive("vein_miner");

        VeinMinerConfig cfg = stats.getVeinMinerConfig();
        if (veinMiner && cfg.isRequireSneak() && !player.isShiftKeyDown()) veinMiner = false;
        if (!veinMiner && !autoSmelt) return;

        ItemStack tool = player.getMainHandItem();
        // 「自动冶炼」与「掉落直接进背包」都需要自己掌管掉落，因此都会接管这一批方块
        boolean takeover = autoSmelt || cfg.isCollectDrops();

        CHAINING.set(Boolean.TRUE);
        try {
            // 主方块：接管时才由本模组破坏（并额外产出成品 / 直接进背包），否则原封不动交给原版
            if (takeover) {
                event.setCanceled(true);
                breakBlock(player, level, pos, state, tool, cfg, autoSmelt);
            }

            if (!veinMiner) return;

            List<BlockPos> targets = VeinMinerLogic.collectTargets(level, cfg, pos, state, tool);
            int limit = VeinMinerLogic.effectiveMaxBlocks(cfg);
            int mined = 0;
            double xpAccum = 0.0D;

            for (BlockPos target : targets) {
                if (mined >= limit) break;

                ItemStack current = player.getMainHandItem();
                if (current.isEmpty()) break;
                // 工具保护：耐久只剩最后 1 点时收手，避免连锁把工具挖爆
                if (cfg.isProtectTool() && current.isDamageableItem()
                        && current.getDamageValue() >= current.getMaxDamage() - 1) break;

                if (takeover) {
                    BlockState targetState = level.getBlockState(target);
                    if (targetState.isAir()) continue;
                    breakBlock(player, level, target, targetState, current, cfg, autoSmelt);
                } else {
                    // 走完整原版流程：其他模组的破坏事件与保护、统计、耐久、经验都由原版负责
                    if (!player.gameMode.destroyBlock(target)) continue;
                }
                mined++;

                // 代价：饥饿与经验按「实际破坏的方块数」结算
                if (cfg.getExhaustionPerBlock() > 0.0D) {
                    player.causeFoodExhaustion((float) cfg.getExhaustionPerBlock());
                }
                if (cfg.getXpPerBlock() > 0.0D) {
                    xpAccum += cfg.getXpPerBlock();
                    int whole = (int) xpAccum;
                    if (whole > 0) {
                        xpAccum -= whole;
                        player.giveExperiencePoints(-whole);
                    }
                }
            }
        } finally {
            CHAINING.set(Boolean.FALSE);
        }
    }

    /**
     * 接管模式下破坏一格方块（主方块与连锁方块共用）。
     * <p>
     * 掉落自己算、自己发，所以时运 / 精准采集依旧生效；精准采集时不冶炼 ——
     * 免得玩家专门附的精准采集白搭。开了「掉落直接进背包」时掉落直接塞进背包，
     * 塞不下（背包满 / 单格上限）的那部分才照常掉在地上。
     * <p>
     * 自动冶炼是<b>额外产出</b>：手挖的那一格与被连锁带走的方块一视同仁 —— 原矿照掉，
     * 另加一份（有熔炼配方的给成品，没有配方的原样再给一份原矿）。
     * <p>
     * <b>1.21.1 适配：</b>方块经验改由 {@code BlockState#spawnAfterBreak(...)} 发放
     * （原版已移除 {@code getExpDrop}，改用「破坏后效果」钩子，精准采集由第四个参数控制），
     * 因此这里不再像 1.20.1 那样自己算经验值。
     */
    private static void breakBlock(ServerPlayer player, ServerLevel level, BlockPos pos, BlockState state,
            ItemStack tool, VeinMinerConfig cfg, boolean autoSmelt) {
        boolean silkTouch = hasSilkTouch(player, tool);

        List<ItemStack> drops = Block.getDrops(state, level, pos,
                level.getBlockEntity(pos), player, tool);
        if (autoSmelt && !silkTouch) {
            addSmeltedDrops(drops, level);
        }

        // 破坏后效果（经验等）：精准采集不给经验，与原版一致
        state.spawnAfterBreak(level, pos, tool, !silkTouch);
        level.destroyBlock(pos, false, player);

        for (ItemStack drop : drops) {
            if (cfg.isCollectDrops() && player.getInventory().add(drop)) {
                continue;
            }
            Block.popResource(level, pos, drop);
        }

        // 原版这两项统计 / 耐久是在破坏流程里顺手做的，接管后由我们补上
        player.awardStat(Stats.BLOCK_MINED.get(state.getBlock()));
        if (!tool.isEmpty()) {
            player.awardStat(Stats.ITEM_USED.get(tool.getItem()));
        }
        if (tool.isDamageableItem()) {
            tool.hurtAndBreak(1, player, EquipmentSlot.MAINHAND);
        }
    }

    /** 手上工具是否带精准采集（按玩家所在注册表取附魔，1.21 的附魔是 Holder）。 */
    private static boolean hasSilkTouch(ServerPlayer player, ItemStack tool) {
        return EnchantmentHelper.getItemEnchantmentLevel(
                player.registryAccess().holderOrThrow(Enchantments.SILK_TOUCH), tool) > 0;
    }

    /**
     * 「额外产出」冶炼：为掉落里每一项<b>再补一份</b> ——
     * <ul>
     *   <li>有熔炼配方的：补成品（铁矿 → 粗铁 + 铁锭）；</li>
     *   <li>没有熔炼配方的：<b>原样再给一份</b>（钻石、泥土这类就是两份原矿）。</li>
     * </ul>
     * 后半条是特意保留的旧版行为（旧实现是「原版掉一份 + 本模组补一份」，所以没配方的方块自然也是两份）。
     * 有配方时数量按时运后的原掉落数量 × 配方产出倍数算（时运挖出 3 个粗铁 → 再给 3 个铁锭）。
     * 先收集再追加，避免边遍历边往同一个列表里塞。
     */
    private static void addSmeltedDrops(List<ItemStack> drops, ServerLevel level) {
        List<ItemStack> extra = new ArrayList<>();
        for (ItemStack stack : drops) {
            ItemStack result = getSmeltResult(stack, level);
            if (result.isEmpty()) {
                extra.add(stack.copy());
            } else {
                ItemStack out = result.copy();
                out.setCount(result.getCount() * stack.getCount());
                extra.add(out);
            }
        }
        drops.addAll(extra);
    }

    /**
     * 计算挖掘速度加成
     */
    public static float getMiningSpeedMultiplier(PlayerStats stats) {
        return 1.0f + stats.getStatValue(StatType.fromId("mining_speed"));
    }

    /**
     * 获取挖掘等级加成（每级 +1 挖掘等级）
     */
    public static int getMiningLevelBonus(PlayerStats stats) {
        return (int) stats.getStatValue(StatType.fromId("mining_level"));
    }

    /**
     * 计算经验获取加成
     */
    public static long applyXpGainBonus(PlayerStats stats, long baseXp) {
        return Math.round(baseXp * xpGainMultiplier(stats));
    }

    /**
     * 「经验加成」的实际倍率（含配置上限）。
     * <p>
     * 上限由 {@code Config.XP_GAIN_CAP} 控制：默认 0 = 不设上限，与原行为一致；
     * 整合包想压制经验流时把它设成 2.0 之类的值即可。模组经验与原版经验共用同一个上限。
     * <p>
     * 负向加点（倍率 &lt; 1）仍然保留 —— 那是玩家主动减少自身收益，不属于需要压制的溢出。
     */
    public static float xpGainMultiplier(PlayerStats stats) {
        float multiplier = 1.0f + stats.getStatValue(StatType.fromId("xp_gain"));
        if (!Float.isFinite(multiplier)) return 1.0f;
        float cap;
        try {
            cap = Config.XP_GAIN_CAP.get().floatValue();
        } catch (Throwable notLoaded) {
            cap = 0f;
        }
        if (cap > 0f) {
            multiplier = Math.min(multiplier, cap);
        }
        return multiplier;
    }

    /**
     * 应用掉落物幸运加成
     * 根据 loot_luck 属性值给予对应等级的幸运效果
     */
    private void applyLootLuck(ServerPlayer player, PlayerStats stats) {
        float luckValue = stats.getStatValue(StatType.fromId("loot_luck"));
        int luckLevel = (int) (luckValue * 100); // 转换为整数等级

        boolean weProvided = stats.isProviding("loot_luck");

        if (luckLevel > 0) {
            player.addEffect(new MobEffectInstance(MobEffects.LUCK,
                    MobEffectInstance.INFINITE_DURATION, luckLevel - 1, false, false, true));
            stats.setProviding("loot_luck", true);
        } else if (weProvided) {
            player.removeEffect(MobEffects.LUCK);
            stats.setProviding("loot_luck", false);
        }
    }

    /**
     * 获取掉落物幸运等级（供外部查询）
     */
    public static int getLootLuckLevel(PlayerStats stats) {
        float luckValue = stats.getStatValue(StatType.fromId("loot_luck"));
        return (int) (luckValue * 100);
    }
}