package com.infinitestats.handler;

import com.infinitestats.Config;
import com.infinitestats.compat.CuriosBridge;
import com.infinitestats.mixin.MerchantMenuAccessor;
import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.StatCategory;
import com.infinitestats.stats.StatType;
import com.infinitestats.stats.VeinMinerConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.food.FoodData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.Level;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.trading.Merchant;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.level.BlockEvent;

import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 功能类属性处理器
 * 处理：夜视、水下呼吸、免饥饿、物品磁铁、隐身、连锁挖掘、自动冶炼、经验磁铁等
 */
@SuppressWarnings("null")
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

        // 磁铁与隐身：按配置间隔处理（默认 5 tick）
        if (tickCount % Math.max(1, Config.MAGNET_PICKUP_INTERVAL.get()) == 0) {
            applyItemMagnet(player, stats);
            applyXpMagnet(player, stats);
            applyInvisibility(player, stats);
        }

        // 弹射物追踪：按配置间隔扫描（默认 4 tick，约 5 次/秒）——
        // 降低扫描频率即可大幅降低开销，对追踪平滑度影响极小
        if (tickCount % Math.max(1, Config.PROJECTILE_TRACKING_INTERVAL.get()) == 0) {
            applyProjectileTracking(player, stats);
        }

        // 每2秒处理呼吸、饥饿和幸运
        if (tickCount % 40 == 0) {
            applyWaterBreathing(player, stats);
            applyLootLuck(player, stats);
        }

        // 免饥饿：按配置间隔刷新（默认 0.5 秒）
        if (tickCount % Math.max(1, Config.NO_HUNGER_REFRESH_INTERVAL.get()) == 0) {
            applyNoHunger(player, stats);
        }

        // 无限耐久：兜底补满按配置间隔执行（默认 1 秒）；「不消耗」由 ItemStackMixin 实时拦下
        if (tickCount % Math.max(1, Config.AUTO_REPAIR_INTERVAL.get()) == 0) {
            applyAutoRepair(player, stats);
        }

        // 自动入库：变更驱动 —— 背包这一 tick 内变过（InventoryChangeMixin 打的标记）才查存储网络，
        // 内部再按配置的最短间隔节流。没变化时只有一次 Set 查询，不再每秒无条件扫背包。
        try {
            com.infinitestats.compat.AutoDeposit.tick(player, stats, tickCount);
        } catch (Throwable t) {
            t.printStackTrace();
        }

        // 容器自动存入：打开箱子这类纯存储容器时，把里面的物品持续收进无尽背包
        // （容器界面「存」按钮下方的开关，内部 0.5 秒节流）
        try {
            com.infinitestats.bag.ContainerAutoDeposit.tick(player, stats, tickCount);
        } catch (Throwable t) {
            t.printStackTrace();
        }

        // 自动吸液：无尽背包液体页的开关打开时，定时把玩家周围的液体源方块收进液体账本
        // （内部 0.5 秒扫描一次，半径见配置 ItemBag.itemBagFluidAutoSuckRadius）
        try {
            com.infinitestats.bag.FluidAutoSuck.tick(player, stats, tickCount);
        } catch (Throwable t) {
            t.printStackTrace();
        }

        // 交易即刻补货：正在与村民交易时把已消耗的条目立刻补满
        if (tickCount % 5 == 0 && com.infinitestats.util.diag.Diag.toggle(
                player, stats, "trade_restock", "tick", stats.isToggleActive("trade_restock"))) {
            try {
                restockTrade(player);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }

        // 钓鱼：自动钓鱼（主手持竿自动抛竿、咬钩即收杆）+ 立即咬钩（压缩咬钩前的两段等待）。
        // 每 tick 检查，因为咬钩窗口只有 20~40 tick
        boolean autoFish = com.infinitestats.util.diag.Diag.toggle(
                player, stats, "auto_fish", "tick", stats.isToggleActive("auto_fish"));
        boolean instantBite = com.infinitestats.util.diag.Diag.toggle(
                player, stats, "instant_bite", "tick", stats.isToggleActive("instant_bite"));
        if (autoFish || instantBite) {
            try {
                AutoFish.tick(player, stats);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }

        // 火焰免疫时清除火焰
        if (com.infinitestats.util.diag.Diag.toggle(
                player, stats, "fire_immunity", "tick", stats.isToggleActive("fire_immunity"))) {
            player.clearFire();
        }

        // Goety 联动（无限灵魂能量）：每 tick 兜底 —— 灵魂能量被消耗后立刻补满。
        // 没解锁 / 没装诡厄巫法时在 GoetyCompat 内短路，零开销。
        if (com.infinitestats.util.diag.Diag.toggle(
                player, stats, "goety_infinite_soul", "tick", stats.isToggleActive("goety_infinite_soul"))) {
            try {
                com.infinitestats.compat.GoetyCompat.onTick(player, stats);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }

        // 生存需求联动：口渴（Thirst Was Taken）与体温（Cold Sweat）。
        // 都是「每 tick 兜底补回」——消耗散落在对方模组的各处分支里，逐个拦截既脆又容易漏。
        // 没解锁 / 没装对应模组时在 compat 内第一步短路，零开销。
        if (com.infinitestats.util.diag.Diag.toggle(
                player, stats, "no_thirst", "tick", stats.isToggleActive("no_thirst"))) {
            try {
                com.infinitestats.compat.ThirstCompat.onTick(player);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }
        if (com.infinitestats.util.diag.Diag.toggle(
                player, stats, "no_temperature", "tick", stats.isToggleActive("no_temperature"))) {
            try {
                com.infinitestats.compat.ColdSweatCompat.onTick(player);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }

        // 无限魔力：Iron's 法术书（玩家法力）/ Ars Nouveau（魔源）/ Botania（携带魔力 + 附近魔力池）。
        // 三条各自懒解析、装哪个补哪个；没解锁时这一步直接跳过。
        if (com.infinitestats.util.diag.Diag.toggle(
                player, stats, "infinite_mana", "tick", stats.isToggleActive("infinite_mana"))) {
            try {
                com.infinitestats.compat.ManaCompat.onTick(player, tickCount);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }

        // 无限能源（通用 FE）：每 tick 兜底 —— 背包 / 饰品 / 骑乘实体的 FE 能量源
        // （RF / Mekanism / 热力 / EIO / 沉浸工程等最终都走 Forge Energy）保持满电；
        // 玩家自己放置的能量方块按配置间隔扫描补满（见 EnergyCompat）。
        // 没解锁时在 EnergyCompat 内第一步短路，零开销。
        if (com.infinitestats.util.diag.Diag.toggle(
                player, stats, "infinite_energy", "tick", stats.isToggleActive("infinite_energy"))) {
            try {
                com.infinitestats.compat.EnergyCompat.onTick(player, stats, tickCount);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }

        // 枪械 / 载具模组联动（需要安装对应模组，未安装时在第一步短路、零开销）：
        //   TACZ          —— 补满弹匣 / 清空热量
        //   SuperbWarfare —— 枪械：补满弹匣 / 清空热量；载具：补满血量
        //                    （「不再变少」那一半在注入点里完成，这里只兜「解锁前就已经掉了」的）
        if (tickCount % 5 == 0) {
            try {
                com.infinitestats.compat.TaczCompat.onTick(player, stats);
            } catch (Throwable t) {
                t.printStackTrace();
            }
            try {
                com.infinitestats.compat.SuperbWarfareCompat.onTick(player, stats);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }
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
     * 交易即刻补货：玩家正在与村民 / 流浪商人交易时，把已消耗过的报价条目立刻重置为可交易，
     * 并把新的报价列表重新推给客户端（否则界面仍显示成"已售罄"）。
     * <p>
     * 刻意不走 {@code Villager#restock()}：那条路会顺手 {@code updateDemand()}，
     * 反复调用会把需求加价一路顶上去、越补越贵；这里只重置 {@code uses}，价格保持不变。
     * <p>
     * <b>重推报价必须带商人实体侧的等级 / 经验</b>：{@code MerchantMenu#getTraderLevel()}、
     * {@code showProgressBar()}、{@code canRestock()} 这三个都是**客户端**由
     * {@code ClientPacketListener#handleMerchantOffers} 写入的字段，服务端恒为 0 / false。
     * 早先照抄菜单 getter，等于把客户端的「等级 N」标题与经验进度条一起抹掉（"村民经验等级消失"的成因）。
     * 原版 {@code Merchant#openTradingScreen} 用的也正是实体侧的值，这里与之对齐。
     */
    private static void restockTrade(ServerPlayer player) {
        if (!(player.containerMenu instanceof MerchantMenu menu)) return;

        MerchantOffers offers = menu.getOffers();
        if (offers == null || offers.isEmpty()) return;

        boolean changed = false;
        for (int i = 0; i < offers.size(); i++) {
            MerchantOffer offer = offers.get(i);
            if (offer.getUses() > 0) {
                offer.resetUses();
                changed = true;
            }
        }
        if (!changed) return;

        Merchant trader = ((MerchantMenuAccessor) menu).infinitestats$getTrader();
        player.sendMerchantOffers(menu.containerId, offers, traderLevel(trader), trader.getVillagerXp(),
                trader.showProgressBar(), trader.canRestock());
    }

    /**
     * 原版 {@code Merchant#openTradingScreen} 下发的等级：村民取职业等级，流浪商人固定为 1
     * （{@code WanderingTrader} 的 {@code showProgressBar()} 为 false，等级本身不显示）。
     */
    private static int traderLevel(Merchant trader) {
        return trader instanceof Villager villager ? villager.getVillagerData().getLevel() : 1;
    }

    /**
     * 应用夜视效果
     * toggle ON → 始终确保夜视生效；toggle OFF → 仅当由本模组提供时才移除
     * 优化：只在玩家没有夜视效果时才施加，避免反复刷新
     */
    private void applyNightVision(ServerPlayer player, PlayerStats stats) {
        boolean nightVision = com.infinitestats.util.diag.Diag.toggle(
                player, stats, "night_vision", "tick", stats.isToggleActive("night_vision"));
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
            // 白名单保护中：连本模组自己的收尾清理也要让位（保护项只能由玩家取消保护或自然结束）
            if (!DefenseHandler.isProtected(stats, MobEffects.NIGHT_VISION)) {
                player.removeEffect(MobEffects.NIGHT_VISION);
            }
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
        boolean waterBreathing = com.infinitestats.util.diag.Diag.toggle(
                player, stats, "water_breathing", "tick", stats.isToggleActive("water_breathing"));
        if (waterBreathing) {
            player.setAirSupply(player.getMaxAirSupply());
            if (!DefenseHandler.isProtected(stats, MobEffects.WATER_BREATHING)) {
                player.removeEffect(MobEffects.WATER_BREATHING);
            }
        }
    }

    /**
     * 应用免饥饿
     */
    private void applyNoHunger(ServerPlayer player, PlayerStats stats) {
        boolean noHunger = com.infinitestats.util.diag.Diag.toggle(
                player, stats, "no_hunger", "tick", stats.isToggleActive("no_hunger"));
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
        boolean invis = com.infinitestats.util.diag.Diag.toggle(
                player, stats, "invisibility", "tick", stats.isToggleActive("invisibility"));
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

            if (isOurEffect && !DefenseHandler.isProtected(stats, MobEffects.INVISIBILITY)) {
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
        if (!com.infinitestats.util.diag.Diag.toggle(
                player, stats, "item_magnet", "tick", stats.isToggleActive("item_magnet"))) return;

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
     * 应用经验磁铁 — 范围由配置文件 magnetRange 决定。
     * 直接到账：范围内经验球在服务端结算为经验值直接给玩家（走 {@code giveExperiencePoints}，
     * 因此 {@code xp_gain} 与原版经验加成都照常生效），随后移除经验球，不再靠飞行吸附。
     */
    private void applyXpMagnet(ServerPlayer player, PlayerStats stats) {
        if (!com.infinitestats.util.diag.Diag.toggle(
                player, stats, "xp_magnet", "tick", stats.isToggleActive("xp_magnet"))) return;

        double range = Config.MAGNET_RANGE.get();
        AABB area = new AABB(
                player.getX() - range, player.getY() - range, player.getZ() - range,
                player.getX() + range, player.getY() + range, player.getZ() + range
        );

        List<ExperienceOrb> orbs = player.level().getEntitiesOfClass(ExperienceOrb.class, area);
        for (ExperienceOrb orb : orbs) {
            if (orb.isRemoved()) continue;
            int value = orb.getValue();
            if (value > 0) {
                player.giveExperiencePoints(value);
            }
            orb.discard();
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
        if (!com.infinitestats.util.diag.Diag.toggle(
                player, stats, "projectile_tracking", "tick", stats.isToggleActive("projectile_tracking"))) return;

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

    /** 视锥半角余弦的兜底值（配置未加载时使用），0.5 约等于玩家正前方 ±60°。 */
    private static final double VIEW_CONE_COS = 0.5;

    /** 当前生效的视锥阈值：配置项 Combat.projectileTrackingConeCos。 */
    private static double viewConeCos() {
        try {
            double value = Config.PROJECTILE_TRACKING_CONE_COS.get();
            return Double.isFinite(value) ? value : VIEW_CONE_COS;
        } catch (Throwable ignored) {
            return VIEW_CONE_COS;
        }
    }

    /** 目标是否落在玩家前方的视锥内。 */
    private static boolean isInPlayerViewCone(ServerPlayer player, LivingEntity target) {
        Vec3 look = player.getViewVector(1.0f).normalize();
        Vec3 toTarget = target.getEyePosition().subtract(player.getEyePosition());
        // 贴脸时方向向量退化，直接视作在视野内
        if (toTarget.lengthSqr() < 1.0E-4) return true;
        return look.dot(toTarget.normalize()) >= viewConeCos();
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
     * 无限耐久（auto_repair 开关）：开启后所有携带物品耐久恒满、且不再消耗。
     * <p>
     * 「不再消耗」由 {@code ItemStackMixin} 在 {@code hurtAndBreak} 的 HEAD 取消，这里只做兜底：
     * 把开启前就已经存在的损伤、以及绕过 {@code hurtAndBreak} 直接写 damage 的损耗补回满耐久。
     * 覆盖主物品栏 + 盔甲 + 副手 + Curios 饰品栏。
     */
    private void applyAutoRepair(ServerPlayer player, PlayerStats stats) {
        if (!com.infinitestats.util.diag.Diag.toggle(
                player, stats, "auto_repair", "tick", stats.isToggleActive("auto_repair"))) return;

        boolean changed = repairToFull(player.getInventory().items)
                | repairToFull(player.getInventory().armor)
                | repairToFull(player.getInventory().offhand);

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

    /** 把一组槽位里的可损坏物品全部修满，返回是否真的改动过。 */
    private static boolean repairToFull(List<ItemStack> items) {
        boolean changed = false;
        for (ItemStack stack : items) {
            if (!stack.isEmpty() && stack.isDamaged()) {
                stack.setDamageValue(0);
                changed = true;
            }
        }
        return changed;
    }

    // ========== 连锁挖掘 & 自动冶炼 ==========

    /**
     * 查询某个掉落物的熔炼结果（数据驱动，兼容任意模组矿石）。
     * 优先匹配高炉（Blasting）配方，其次回退普通熔炉（Smelting）配方。
     * 所有注册了熔炼配方的矿物（包括模组矿、深层变体等）都会被正确冶炼。
     */
    private static ItemStack getSmeltResult(ItemStack stack, ServerLevel level) {
        if (stack.isEmpty()) return ItemStack.EMPTY;

        SimpleContainer inv = new SimpleContainer(1);
        inv.setItem(0, stack);

        RecipeManager rm = level.getRecipeManager();
        AbstractCookingRecipe recipe = rm.getRecipeFor(RecipeType.BLASTING, inv, level).orElse(null);
        if (recipe == null) {
            recipe = rm.getRecipeFor(RecipeType.SMELTING, inv, level).orElse(null);
        }
        if (recipe == null) return ItemStack.EMPTY;

        ItemStack result = recipe.getResultItem(level.registryAccess());
        return result == null ? ItemStack.EMPTY : result;
    }

    /**
     * 连锁流程的递归闸门。
     * <p>
     * 非接管模式下，连锁方块走 {@code player.gameMode.destroyBlock}，它会再触发一次方块破坏事件；
     * 没有这道闸门就会「连锁里的连锁」层层扩散（每一层都重新 BFS 一遍）。
     */
    private static final ThreadLocal<Boolean> CHAINING = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /**
     * 处理连锁挖掘和自动冶炼。
     * <p>
     * 分工是这样定的（旧实现自己在事件里补主方块掉落，而原版的掉落发生得更晚，于是主方块掉两份）：
     * <ul>
     *   <li>{@code auto_smelt} 关闭 → 完全不碰掉落。主方块照旧由原版处理；连锁方块用
     *       {@code player.gameMode.destroyBlock} 走完整原版流程，保护类模组的事件、统计、
     *       耐久、经验一律正确。</li>
     *   <li>{@code auto_smelt} 开启 → 取消事件、由本模组接管这一批方块的破坏与掉落
     *       （不接管就没法往掉落里额外塞一份成品），接管时自行补发经验、统计与工具耐久。</li>
     * </ul>
     *
     * @param event        触发这次处理的事件；接管时会被取消
     * @param expFromEvent 原版为这次破坏算好的经验，接管时用它补发
     */
    public static void handleVeinMinerAndAutoSmelt(ServerPlayer player, PlayerStats stats,
            BlockPos pos, BlockState state, ServerLevel level, BlockEvent.BreakEvent event) {
        // 连锁过程中触发的破坏事件：交给原版处理这一格即可，不再二次扩散
        if (CHAINING.get()) return;

        boolean autoSmelt = com.infinitestats.util.diag.Diag.toggle(
                player, stats, "auto_smelt", "BreakEvent", stats.isToggleActive("auto_smelt"));
        boolean veinMiner = com.infinitestats.util.diag.Diag.toggle(
                player, stats, "vein_miner", "BreakEvent", stats.isToggleActive("vein_miner"));

        VeinMinerConfig cfg = stats.getVeinMinerConfig();
        if (veinMiner && cfg.isRequireSneak() && !player.isShiftKeyDown()) veinMiner = false;
        if (!veinMiner && !autoSmelt) return;

        ItemStack tool = player.getMainHandItem();
        // 「自动冶炼」与「掉落直接进背包」都需要自己掌管掉落，因此都会接管这一批方块。
        // 例外是自带破坏逻辑的方块（幸运方块 / 随机矿石）：接管会跳过它们的随机奖励，见 hasCustomBreakBehavior。
        boolean wantsTakeover = autoSmelt || cfg.isCollectDrops();
        boolean takeover = wantsTakeover && !hasCustomBreakBehavior(state);

        CHAINING.set(Boolean.TRUE);
        try {
            // 主方块：接管时才由本模组破坏（并额外产出成品 / 直接进背包），否则原封不动交给原版
            if (takeover) {
                event.setCanceled(true);
                // 接管失败（掉落取不出来）就把事件恢复，交回原版破坏，避免这一格变成「挖了不掉」
                if (!breakBlock(player, level, pos, state, tool, true, event.getExpToDrop(), cfg, autoSmelt)) {
                    event.setCanceled(false);
                }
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

                if (wantsTakeover) {
                    BlockState targetState = level.getBlockState(target);
                    if (targetState.isAir()) continue;
                    if (hasCustomBreakBehavior(targetState)) {
                        // 幸运方块 / 随机矿石：交回原版，随机奖励才会触发
                        if (!player.gameMode.destroyBlock(target)) continue;
                    } else {
                        if (!breakBlock(player, level, target, targetState, current, false, 0, cfg, autoSmelt)) {
                            continue;
                        }
                    }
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
     * 掉落自己算、自己发，所以处理器（时运 / 精准采集）依旧生效；精准采集时不冶炼 ——
     * 免得玩家专门附的精准采集白搭。
     * 开了「掉落直接进背包」时掉落直接塞进背包，塞不下（背包满 / 单格上限）的那部分才照常掉在地上。
     * <p>
     * 自动冶炼是**额外产出**：手挖的那一格与被连锁带走的方块一视同仁 —— 原矿照掉，
     * 另加一份（有熔炼配方的给成品，没有配方的原样再给一份原矿）。
     */
    private static boolean breakBlock(ServerPlayer player, ServerLevel level, BlockPos pos, BlockState state,
            ItemStack tool, boolean primary, int expFromEvent, VeinMinerConfig cfg, boolean autoSmelt) {
        // 没有掉落表的方块（不少模组方块就是这样）会拿到 Collections.emptyList() 这类不可变列表，
        // 后面追加冶炼产出时 addAll 会抛 UnsupportedOperationException。异常从 BreakEvent 里冒出去
        // 会中断整次方块破坏 —— 表现就是「方块挖了不掉东西」。所以先复制成可写列表。
        List<ItemStack> drops;
        try {
            drops = new ArrayList<>(Block.getDrops(state, level, pos,
                    level.getBlockEntity(pos), player, tool));
        } catch (RuntimeException e) {
            // 掉落都算不出来：返回 false，由调用方交回原版流程处理这一格
            return false;
        }
        if (autoSmelt && !hasSilkTouch(tool)) {
            try {
                addSmeltedDrops(drops, level);
            } catch (RuntimeException e) {
                // 冶炼计算失败就只发原始掉落，不能因此让方块挖不掉
            }
        }

        level.destroyBlock(pos, false, player);
        for (ItemStack drop : drops) {
            if (cfg.isCollectDrops() && player.getInventory().add(drop)) {
                continue;
            }
            Block.popResource(level, pos, drop);
        }

        int exp = primary ? expFromEvent
                : state.getBlock().getExpDrop(state, level, level.random, pos, 0, 0);
        if (exp > 0) player.giveExperiencePoints(exp);

        // 原版这两项统计/耐久是在破坏流程里顺手做的，接管后由我们补上
        player.awardStat(Stats.BLOCK_MINED.get(state.getBlock()));
        if (!tool.isEmpty()) {
            player.awardStat(Stats.ITEM_USED.get(tool.getItem()));
        }

        if (tool.isDamageableItem()) {
            tool.hurtAndBreak(1, player, p -> p.broadcastBreakEvent(EquipmentSlot.MAINHAND));
        }
        return true;
    }

    @SuppressWarnings("deprecation")
    private static boolean hasSilkTouch(ItemStack tool) {
        return EnchantmentHelper.getItemEnchantmentLevel(Enchantments.SILK_TOUCH, tool) > 0;
    }

    /** 「方块是否自带破坏逻辑」的检测结果缓存：方块类 → 是否必须交回原版流程。 */
    private static final Map<Class<?>, Boolean> CUSTOM_BREAK_CACHE = new ConcurrentHashMap<>();

    /**
     * 方块是否自带「破坏时才触发」的逻辑（幸运方块 / Integrated Lucky Blocks / 随机矿石一类）。
     * <p>
     * 这类方块的效果写在 {@code onDestroyedByPlayer} / {@code playerWillDestroy} / {@code playerDestroy} 里
     * （少数走实例 {@code getDrops}），而接管模式是先用 {@code Block.getDrops} 取掉落、
     * 再 {@code level.destroyBlock} 移除方块，这几步都不会走到它们 ——
     * 表现就是「开了自动冶炼，幸运方块挖掉却什么都不会发生，只掉方块本身」。
     * 所以这类方块一律交回 {@code player.gameMode.destroyBlock} 的原版流程
     * （代价是这一格不吃自动冶炼 / 掉落入包，换取方块自己的随机奖励正常触发）。
     * <p>
     * 只对模组方块做反射：原版与本模组方块直接返回 {@code false}；普通模组矿石（只靠 loot table 出货）
     * 依旧会被接管，自动冶炼对它们仍然生效。
     */
    private static boolean hasCustomBreakBehavior(BlockState state) {
        return CUSTOM_BREAK_CACHE.computeIfAbsent(state.getBlock().getClass(), UtilityHandler::detectCustomBreakBehavior);
    }

    /** 1.20.1 中「破坏方块时由方块自己执行」的钩子（任一被模组重写即视为必须交回原版）。 */
    private static final List<String> CUSTOM_BREAK_HOOKS =
            List.of("onDestroyedByPlayer", "playerWillDestroy", "playerDestroy", "getDrops");

    private static boolean detectCustomBreakBehavior(Class<?> type) {
        String pkg = type.getPackageName();
        if (pkg.startsWith("net.minecraft.") || pkg.startsWith("com.infinitestats")) return false;

        // 按方法名匹配而不是按精确签名：不同版本这些钩子的参数表略有出入（例如 onDestroyedByPlayer 的 FluidState），
        // 名字在 1.20.1 里是唯一的，按名字找不会漏检，也不会因签名对不上而静默失效。
        for (Method method : type.getMethods()) {
            if (CUSTOM_BREAK_HOOKS.contains(method.getName()) && isOverriddenByMod(method)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 方法是否被模组自己重写（而不是原版 {@code Block} 的实现或 Forge 在 {@code IForgeBlock} 接口上给的默认实现）。
     * <p>
     * {@code onDestroyedByPlayer} 在 Forge 里是接口 default 方法，未重写时 {@code getDeclaringClass()}
     * 拿到的是接口而不是 {@code Block} —— 直接比较 {@code Block.class} 会把所有模组方块都误判成「有自定义逻辑」，
     * 自动冶炼对模组矿石就整个失效了。
     */
    private static boolean isOverriddenByMod(Method method) {
        Class<?> declaring = method.getDeclaringClass();
        if (declaring == Block.class || declaring.isInterface()) return false;
        return !declaring.getName().startsWith("net.minecraftforge.");
    }

    /**
     * 「额外产出」冶炼：为掉落里每一项**再补一份** ——
     * <ul>
     *   <li>有熔炼配方的：补成品（铁矿 → 原矿 + 铁锭）；</li>
     *   <li>没有熔炼配方的：**原样再给一份**（钻石、泥土这类就是两份原矿）。</li>
     * </ul>
     * 后半条是**特意保留**的旧版行为：旧实现是「原版掉一份原始掉落 + 本模组补一份」，
     * 所以没配方的方块自然也是两份 —— 于是「自动冶炼」实际上让每一格都是双份产出。
     * <p>
     * 有配方时数量按时运后的原掉落数量 × 配方产出倍数算（时运挖出 3 个粗铁矿 → 再给 3 个铁锭）。
     * 先收集再追加，避免边遍历边往同一个列表里塞。
     */
    private static void addSmeltedDrops(List<ItemStack> drops, ServerLevel level) {
        List<ItemStack> extra = new ArrayList<>();
        for (ItemStack stack : drops) {
            ItemStack result = getSmeltResult(stack, level);
            if (result.isEmpty()) {
                extra.add(stack.copy());
                continue;
            }
            ItemStack out = result.copy();
            out.setCount(result.getCount() * stack.getCount());
            extra.add(out);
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
        float multiplier = 1.0f + stats.getStatValue(StatType.fromId("xp_gain"));
        // 总倍率上限：配置 0 表示不设上限
        float cap = Config.XP_GAIN_CAP.get().floatValue();
        if (cap > 0f) {
            multiplier = Math.min(multiplier, cap);
        }
        return (long) (baseXp * multiplier);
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
            if (!DefenseHandler.isProtected(stats, MobEffects.LUCK)) {
                player.removeEffect(MobEffects.LUCK);
            }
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
