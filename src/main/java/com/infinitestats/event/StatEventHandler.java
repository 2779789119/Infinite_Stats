package com.infinitestats.event;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import com.infinitestats.Config;
import com.infinitestats.InfiniteStats;
import com.infinitestats.compat.CuriosBridge;
import com.infinitestats.compat.StorageRelay;
import com.infinitestats.handler.*;
import com.infinitestats.network.NetworkHandler;
import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.PlayerStatsProvider;
import com.infinitestats.stats.StatType;
import com.infinitestats.entitypanel.EntityPanelWand;
import com.infinitestats.util.diag.Diag;
import com.infinitestats.util.diag.Outcome;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.monster.ElderGuardian;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.item.ArrowItem;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.BrushItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.TieredItem;
import net.minecraft.world.item.TridentItem;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.TierSortingRegistry;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.ProjectileImpactEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingDropsEvent;
import net.minecraftforge.event.entity.living.LivingEntityUseItemEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingExperienceDropEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingHealEvent;
import net.minecraftforge.event.entity.player.ArrowLooseEvent;
import net.minecraftforge.event.entity.player.AttackEntityEvent;
import net.minecraftforge.event.entity.player.PlayerContainerEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.entity.player.PlayerXpEvent;
import net.minecraftforge.event.entity.living.MobEffectEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 主事件处理器 - 整合所有属性效果
 * 使用HandlerRegistry统一调度各个专用处理器
 */
@Mod.EventBusSubscriber(modid = InfiniteStats.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class StatEventHandler {

    /**
     * 重入锁：攻击分支对次级受击（范围/真实/降上限直接伤害）会同步再次进入本方法，
     * 若此时再执行攻击逻辑则形成同步无限递归（StackOverflow → 被 log4j 类加载冲突放大为服务端崩溃）。
     * 用 ThreadLocal 锁保证"一次攻击链"中攻击分支只执行一次，与 direct_damage 伤害类型是否解析无关，
     * 即便 applyDirectDamage 回退为普通玩家攻击也能彻底杜绝递归。
     */
    private static final ThreadLocal<Boolean> ATTACK_BRANCH_ACTIVE = ThreadLocal.withInitial(() -> false);

    /**
     * 刚刚在 {@code AttackEntityEvent} 里用攻击者面板结算过真伤的目标 UUID。
     * <p>
     * 近战路径上真伤的「产生点」前移了，但主伤害仍会照常触发 {@code LivingHurtEvent}；
     * 用这个标记让事件链跳过同一个目标的第二次结算。只标记「目标」而不看来源，
     * 是为了不误伤其它模组直接调用 {@code hurt()} 的技能伤害（它们没走本事件，应该照常结算）。
     */
    private static final ThreadLocal<UUID> MELEE_TRUE_DAMAGE_DONE = new ThreadLocal<>();

    /**
     * 真伤排查开关：启动参数 {@code -Dinfinitestats.debugTrueDamage=true} 时，
     * 每次真伤结算 / 跳过都会往日志打一行 {@code [TrueDamage]}，用于对不上数时定位。
     */
    private static final boolean DEBUG_TRUE_DAMAGE =
            Boolean.getBoolean("infinitestats.debugTrueDamage");

    private static void debugTrueDamage(String message) {
        if (DEBUG_TRUE_DAMAGE) {
            System.out.println("[InfiniteStats][TrueDamage] " + message);
        }
    }

    /** 该目标是否刚在 AttackEntityEvent 里结算过真伤；命中即消费，避免残留。 */
    private static boolean consumeMeleeTrueDamageMark(LivingEntity target) {
        UUID done = MELEE_TRUE_DAMAGE_DONE.get();
        if (done == null || !done.equals(target.getUUID())) return false;
        MELEE_TRUE_DAMAGE_DONE.remove();
        return true;
    }

    /**
     * 「无箭装填」发射窗口：玩家 UUID → 发射当时的 gameTime。
     * <p>
     * 弩的弹丸存在 {@code ChargedProjectiles} 里，模组补进去的虚拟箭与玩家自己装的实弹
     * 在 NBT 上无法区分；但「发射那一刻背包里一支箭都没有」就足以说明这次射出的必然是虚拟箭
     * （有实弹时原版根本不需要模组插手）。{@link #onArrowLoose} 记下这一时刻，
     * {@link #onEntityJoinLevel} 在实体生成时据此收紧拾取权限，避免落地的箭被捡回形成刷箭。
     * 值带 gameTime，查询时比对当前时间，记录过期即自动失效。
     */
    private static final Map<UUID, Long> VIRTUAL_CROSSBOW_SHOTS = new ConcurrentHashMap<>();

    // ========== 死亡事件 ==========

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onLivingDeath(LivingDeathEvent event) {
        // 自动复活
        if (event.getEntity() instanceof ServerPlayer player) {
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                // 掉出世界优先走「脱困」而不是原地复活：原地复活后人还在虚空里，
                // 同一 tick 继续往下掉，冷却没走完就真的没救了。脱困不消耗冷却。
                if (DefenseHandler.handleVoidEscape(player, stats, true)) {
                    event.setCanceled(true);
                    player.displayClientMessage(
                            net.minecraft.network.chat.Component.translatable("message.infinitestats.auto_revive_void"),
                            true
                    );
                    HandlerRegistry.loginAll(player, stats);
                    NetworkHandler.syncToClient(player);
                    return;
                }
                // 致死格挡：伤害绕过 hurt() 管线直接落地（外部 setHealth(0) + die、本模组真伤对玩家）
                // 时，前面几层判定根本不会被调用，只能在这里补一次。成功后血量恢复到本 tick 开始前的快照，
                // 死亡事件取消，不消耗自动复活冷却。
                byte lethalAvoid = DefenseHandler.tryLethalAvoid(player, stats, event.getSource());
                if (lethalAvoid != DefenseHandler.AVOID_NONE) {
                    event.setCanceled(true);
                    player.displayClientMessage(
                            net.minecraft.network.chat.Component.translatable(lethalAvoid == DefenseHandler.AVOID_DODGE
                                    ? "message.infinitestats.dodged"
                                    : "message.infinitestats.blocked"),
                            true
                    );
                    NetworkHandler.syncToClient(player);
                    return;
                }
                if (DefenseHandler.handleAutoRevive(player, stats)) {
                    event.setCanceled(true);
                    player.displayClientMessage(
                            net.minecraft.network.chat.Component.translatable("message.infinitestats.auto_revive"),
                            true
                    );
                    // 自动复活的 removeAllEffects() 会清除所有效果（包括夜视/隐身等），
                    // 必须立即重新施加被清除的 Utility 效果，否则要等最多 2 秒才会在 tick 中恢复
                    HandlerRegistry.loginAll(player, stats);
                    NetworkHandler.syncToClient(player);
                    return;
                }
            });
            if (event.isCanceled()) return;
        }

        // 没有任何一层救下：这次死亡是真的。这里再补一次「死亡流程已放行」标记 ——
        // 不依赖服务端 Mixin 是否注入成功，保证零血兜底不会把这次死亡当成「被外部清零」拉回来
        // （拉回来会让服务端角色活着、客户端死亡界面挂着，点复活还会被原版以「血量 > 0」忽略）。
        if (!event.isCanceled() && event.getEntity() instanceof ServerPlayer dyingPlayer) {
            dyingPlayer.getCapability(PlayerStatsProvider.PLAYER_STATS)
                    .ifPresent(PlayerStats::markDeathStarted);
        }

        // 击杀获得经验 + 击杀回蓝
        // 默认只认玩家本人造成的击杀；配置打开后，召唤物 / 宠物造成的击杀也算在主人头上。
        ServerPlayer killer = Config.XP_PER_KILL_COUNT_SUMMONS.get()
                ? getPlayerDamageOwner(event.getSource())
                : (event.getSource().getEntity() instanceof ServerPlayer direct ? direct : null);
        if (killer != null) {
            var target = event.getEntity();
            long baseXp = (long) Config.XP_PER_KILL_BASE.get()
                    + (long) (target.getMaxHealth() * Config.XP_PER_KILL_HEALTH_FACTOR.get());

            killer.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                long xp = UtilityHandler.applyXpGainBonus(stats, baseXp);
                addXpAndSync(killer, stats, xp);
            });
        }
    }

    /**
     * 死亡事件的「反取消」兜底（LOWEST 阶段，且接收已被取消的事件）。
     * <p>
     * 为什么还需要这一层：{@link #onLivingDeath} 在 HIGHEST 把事件取消掉之后，它<b>不是终点</b> ——
     * 更低优先级的监听器（别的模组的「必死」「死亡惩罚」「强制处决」逻辑）仍然可以把事件重新放行，
     * 而本模组没有任何机会知道。以前只能等 tick 末的零血兜底把玩家拉回来，中间这一 tick 客户端
     * 的死亡界面可能已经弹出来，表现出来就是「开了无敌还是死了一次」。
     * <p>
     * 这里在事件链最末尾再检查一次：只要玩家处于「本来就不该死」的状态（无敌开关 / 复活无敌窗口），
     * 就强制保持取消并把血量补回死亡前快照。{@code receiveCanceled = true} 是必须的 ——
     * 否则事件被别人取消后这个监听器根本不会被调用。
     * <p>
     * 刻意只覆盖<b>无冷却、无消耗</b>的免死来源：自动复活有冷却，放进这里等于无限复活。
     */
    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onLivingDeathFinal(LivingDeathEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            // 除了无消耗的免死来源，还要覆盖「本 tick 刚触发过原地复活」的情况：
            // 低优先级监听器可能把死亡事件重新放行，这里必须再钉死取消（不重复消耗冷却）。
            if (!DefenseHandler.isDeathProtected(player, stats)
                    && !DefenseHandler.wasAutoRevivedThisTick(player, stats)) return;
            // 先把「不许放行」这个结论钉死：HIGHEST 可能已经取消过，也可能被别人放行了
            event.setCanceled(true);
            // 血量已经 > 0 说明上一层已经恢复了（自动复活 / 致死格挡），不要覆盖它的结果
            if (player.getHealth() > 0.0F) return;
            float restore = stats.getLastKnownHealth();
            if (!(restore > 0) || !Float.isFinite(restore)) restore = 1.0f;
            if (DefenseHandler.restoreHealth(player,
                    Math.min(player.getMaxHealth(), Math.max(1.0f, restore)))) {
                stats.markDeathGuard(player.tickCount);
            }
            player.deathTime = 0;
            player.fallDistance = 0;
            stats.clearDeathStarted();
        });
    }

    // ========== 原版经验加成 ==========

    /**
     * 「经验获取加成」同时放大原版经验。
     * <p>
     * 原版所有主动发经验的路径（经验球拾取、熔炉取出、村民交易、经验瓶……）最终都收敛到
     * {@code Player#giveExperiencePoints}，Forge 在该方法入口 post {@link PlayerXpEvent.XpChange}
     * 并允许改写 {@code amount}（{@code p_36291_ = event.getAmount()}），所以只在这一处拦一次就够，
     * 不必再单独处理 {@code ExperienceOrb} 或拾取事件。
     * <p>
     * 只增不减：属性允许负向加点（倍率 &lt; 1），但原版经验被本模组削掉没有玩法收益，
     * 负向时保持原值（击杀给的模组经验仍按原逻辑吃负向加成）。
     */
    @SubscribeEvent
    public static void onPlayerXpChange(PlayerXpEvent.XpChange event) {
        int amount = event.getAmount();
        if (amount <= 0) return;
        if (!Config.XP_GAIN_AFFECT_VANILLA.get()) return;
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            long boosted = UtilityHandler.applyXpGainBonus(stats, amount);
            if (boosted > amount) {
                event.setAmount((int) Math.min(boosted, Integer.MAX_VALUE));
            }
        });
    }

    // ========== 死亡不掉落 ==========

    /**
     * 死亡不掉落：原版只在游戏规则 {@code keepInventory} 开启时才保留背包，而「掉落」发生在
     * {@code Player.dropAllDeathLoot → Inventory.dropAll()} 里，全程没有可拦截的 Forge 事件。
     * 因此改为在死亡事件的最后一刻把主背包 / 盔甲 / 副手整体挪进 {@link PlayerStats} 暂存：
     * 原版随后执行的 {@code dropAll()} 面对空背包自然什么都不会掉；玩家重生时
     * （{@code PlayerEvent.Clone}）再把物品原样归还。Curios 饰品栏走同一套暂存，
     * 只是归还时机放在重生事件（见 {@link #onPlayerRespawn}）。
     * <p>
     * 必须挂在 LOWEST：自动复活（HIGHEST）会在自己那一轮取消死亡，取消后不应清空背包。
     * <p>
     * 注意：死亡事件对玩家会触发两次（{@code Player.die} 与 {@code super.die} 各一次），
     * 因此用 {@code hasPendingKeptInventory()} 做幂等保护，避免第二轮用空背包覆盖暂存。
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onLivingDeathKeepInventory(LivingDeathEvent event) {
        if (event.isCanceled()) return;
        if (!(event.getEntity() instanceof ServerPlayer player)) return;

        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            if (!stats.isToggleActive("keep_inventory")) return;
            if (stats.hasPendingKeptInventory()) return;

            Inventory inv = player.getInventory();
            List<ItemStack> saved = new ArrayList<>();
            for (ItemStack stack : inv.items) saved.add(stack.copy());
            for (ItemStack stack : inv.armor) saved.add(stack.copy());
            for (ItemStack stack : inv.offhand) saved.add(stack.copy());

            stats.setPendingKeptInventory(saved);
            inv.items.clear();
            inv.armor.clear();
            inv.offhand.clear();
            inv.setChanged();

            // Curios 饰品栏是挂在实体上的独立 capability，既不在原版 Inventory 里，也不受
            // keepInventory 游戏规则保护 —— 不一起抓走的话，重生时饰品已经按 Curios 自己的
            // 规则掉在地上了。抓取失败会返回 null，此时保持饰品栏原样（宁可掉落也不能凭空消失）。
            List<CompoundTag> curios = CuriosBridge.takeAll(player);
            if (curios != null) stats.setPendingKeptCurios(curios);
        });
    }

    /** 把暂存的 41 格（36 主背包 + 4 盔甲 + 1 副手）物品放回玩家背包，多出来的就地掉落。 */
    private static void restoreKeptInventory(Player player, List<ItemStack> saved) {
        if (saved == null || saved.isEmpty()) return;
        Inventory inv = player.getInventory();
        for (int i = 0; i < saved.size(); i++) {
            ItemStack stack = saved.get(i);
            if (stack == null || stack.isEmpty()) continue;
            if (i < inv.items.size()) {
                inv.items.set(i, stack);
            } else if (i < inv.items.size() + inv.armor.size()) {
                inv.armor.set(i - inv.items.size(), stack);
            } else {
                int k = i - inv.items.size() - inv.armor.size();
                if (k < inv.offhand.size()) inv.offhand.set(k, stack);
                else player.drop(stack, false);
            }
        }
        inv.setChanged();
    }

    // ========== 村民交易折扣 ==========

    /**
     * 每个报价的折扣记账：[0] = 本模组写进去的折扣（正数，0 表示没写），[1] = 写入后的 specialPriceDiff。
     * <p>
     * 键用 {@link MerchantOffer} 自身（它没有覆写 equals/hashCode，等价于按实例），WeakHashMap 保证
     * 商人被卸载后条目能自动回收。之所以要记账：{@code specialPriceDiff} **会随商人一起存档**，
     * 而只有村民会在 {@code stopTrading} 里清零、流浪商人不会 —— 若无脑叠加，反复开关界面
     * 会把价格一路刷到 1 并被永久保存。
     */
    private static final Map<MerchantOffer, int[]> TRADE_DISCOUNT_STATE = new WeakHashMap<>();

    /**
     * 村民交易折扣（与声望 / 英雄效果折扣**叠加**）。
     * <p>
     * 交易价格由 {@code MerchantOffer.getCostA()} 现算：{@code 基础数量 + 需求加价 + specialPriceDiff}。
     * 原版 {@code Villager#startTrading} 先按声望与英雄效果 {@code addToSpecialPriceDiff}，
     * 之后 {@code Merchant#openTradingScreen} 才 openMenu（本事件在此触发）并发送交易列表，
     * 所以在事件里改价，客户端收到的是折后价，服务端扣物品也走同一份 offers，价格不会分叉。
     * <p>
     * 叠加方式：把本模组的折扣**加在原版折扣之上**（而不是「取更优惠者」）。为了不累加，
     * 每次先按记账剥离出「本模组上一次写进去的折扣」，得到原版此刻的价值：
     * <ul>
     *   <li>值没变（流浪商人不会重置）或变得更便宜（原版又在我们的基础上加了折扣）→ 减掉我们的贡献；</li>
     *   <li>变贵了（村民关界面时 {@code resetSpecialPriceDiff} 清零并按声望重算）→ 当前值即原版值。</li>
     * </ul>
     */
    @SubscribeEvent
    public static void onContainerOpen(PlayerContainerEvent.Open event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        if (!(event.getContainer() instanceof MerchantMenu menu)) return;

        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            float rate = Math.min(Config.VILLAGER_DISCOUNT_CAP.get().floatValue(),
                    Math.max(0f, stats.getStatValue("trade_discount")));
            MerchantOffers offers = menu.getOffers();
            for (int i = 0; i < offers.size(); i++) {
                applyTradeDiscount(offers.get(i), rate);
            }
        });
    }

    /**
     * 把本模组的交易折扣叠加到单个报价上。
     * <p>
     * 即使 {@code rate} 为 0 也会走一遍：玩家把点数退掉之后，需要把之前写进流浪商人报价里的
     * 折扣收回来（村民自己会清零，流浪商人不会）。
     *
     * @param rate 每点折扣率（已夹在 [0, 0.9]）
     */
    private static void applyTradeDiscount(MerchantOffer offer, float rate) {
        ItemStack base = offer.getBaseCostA();
        if (base.isEmpty()) return;

        int[] state = TRADE_DISCOUNT_STATE.get(offer);
        if (state == null && rate <= 0f) return; // 没折扣也没历史，不动价格

        int current = offer.getSpecialPriceDiff();
        int vanilla = (state != null && current <= state[1]) ? current + state[0] : current;

        // 至少保留 1 个基础物品（getCostA 自身也会把结果夹在 [1, 堆叠上限]）
        int room = Math.max(0, base.getCount() - 1 + vanilla);
        int discount = Math.min(room, Mth.floor(base.getCount() * rate));
        int total = vanilla - discount;

        offer.setSpecialPriceDiff(total);
        TRADE_DISCOUNT_STATE.put(offer, new int[]{discount, total});
    }

    // ========== 死亡不掉经验 ==========

    /**
     * 死亡不掉经验：原版玩家死亡的掉落量由 {@code Player#getExperienceReward()} 决定
     * （未开 keepInventory 时为 等级×7，上限 100），最终走
     * {@code LivingEntity#dropExperience → ForgeEventFactory.getExperienceDrop}，也就是本事件。
     * 把掉落量改成 0 之后经验球就不会生成；等级/经验条留存在老实体上，由
     * {@link #onPlayerClone} 原样搬给重生后的新实体。
     */
    @SubscribeEvent
    public static void onLivingExperienceDrop(LivingExperienceDropEvent event) {
        if (event.getDroppedExperience() <= 0) return;
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            if (stats.isToggleActive("keep_xp")) event.setDroppedExperience(0);
        });
    }

    // ========== 铁砧经验减免 ==========
    //
    // 走的是 Mixin（com.infinitestats.mixin.AnvilMenuMixin），而不是 AnvilUpdateEvent：
    // Forge 的 AnvilUpdateEvent#setCost 只在同时设置了 output 时才会被采用
    // （ForgeHooks.onAnvilChange 内部才调 setMaximumCost），且事件在附魔消耗计算之前触发，
    // 拿不到最终值 —— 从这里改 cost 是彻底无效的。

    // ========== 畜牧：一键长大 ==========
    //
    // 「繁殖无冷却」在 AnimalMixin 里（要改的是 setAge(6000) 之后的最终年龄，事件拿不到时机），
    // 这里只处理右键喂食的一键长大。

    /**
     * 一键长大：手持该动物的饲料右键幼年动物时，一次喂食直接长到成年。
     * <p>
     * 用 {@link PlayerInteractEvent.EntityInteract}：它在 {@code Player#interactOn} 里、原版
     * {@code mobInteract} 之前触发，可以取消，所以不会出现「原版先长 10%、我们再补满」的双重结算。
     * 两端都会跑（与其它属性处理一致）：客户端做同样的本地预测，服务端权威。
     */
    @SubscribeEvent
    public static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        if (!(event.getTarget() instanceof Animal animal)) return;
        if (!animal.isBaby()) return;

        ItemStack stack = event.getItemStack();
        if (!animal.isFood(stack)) return;

        Player player = event.getEntity();
        boolean active = player.getCapability(PlayerStatsProvider.PLAYER_STATS)
                .map(stats -> stats.isToggleActive("instant_grow"))
                .orElse(false);
        if (!active) return;

        // 消耗一个（与原版 Animal#usePlayerItem 一致）
        if (!player.getAbilities().instabuild) {
            stack.shrink(1);
        }

        // 剩余年龄按「秒」换算后一次性补满：ageUp 会把结果钳到 0，并播放长大粒子
        int remaining = -animal.getAge();
        animal.ageUp(Math.max(1, remaining / 20 + 1), true);

        event.setCancellationResult(InteractionResult.sidedSuccess(animal.level().isClientSide));
        event.setCanceled(true);
    }

    // ========== 生物面板（entity_panel） ==========

    /**
     * 手持「生物观察杖」右键生物 → 请求服务端下发一次「打开这个生物的面板」。
     * <p>
     * 只在服务端处理：面板由服务端下发（客户端自己不做本地预测），
     * 这样「属性是否激活」「手里的是不是观察杖」都以服务端为准，改客户端也开不出来。
     * 木棍在原版对生物本来没有任何交互，所以这里直接吃掉这次右键；目标不是生物（方块挂饰之类）则不插手。
     */
    @SubscribeEvent
    public static void onEntityInteractWithWand(PlayerInteractEvent.EntityInteract event) {
        if (handleWandInteract(event.getEntity(), event.getTarget(), event.getItemStack())) {
            event.setCancellationResult(InteractionResult.SUCCESS);
            event.setCanceled(true);
        }
    }

    /**
     * 有的生物（盔甲架一类）右键走的是「带命中点」的 {@code interactAt}，
     * Forge 为它单独发 {@link PlayerInteractEvent.EntityInteractSpecific}，
     * 而且这条分支一旦返回「已处理」就不会再走上面那条 —— 所以两边都要接。
     * 两条事件不会同时命中同一个生物，不存在一次右键开出两次面板的问题。
     */
    @SubscribeEvent
    public static void onEntityInteractSpecificWithWand(PlayerInteractEvent.EntityInteractSpecific event) {
        if (handleWandInteract(event.getEntity(), event.getTarget(), event.getItemStack())) {
            event.setCancellationResult(InteractionResult.SUCCESS);
            event.setCanceled(true);
        }
    }

    /** 两条件用同一条判定，返回 true 表示这次右键已经被「生物面板」接管。 */
    private static boolean handleWandInteract(Player player, Entity target, ItemStack stack) {
        if (player == null || player.level().isClientSide) return false;
        if (!(player instanceof ServerPlayer serverPlayer)) return false;
        if (!(target instanceof LivingEntity living)) return false;
        if (!EntityPanelWand.isWand(stack)) return false;
        if (!serverPlayer.getCapability(PlayerStatsProvider.PLAYER_STATS)
                .map(stats -> stats.isToggleActive(EntityPanelWand.STAT_ID))
                .orElse(false)) {
            return false;
        }

        NetworkHandler.sendOpenEntityPanel(serverPlayer, living);
        return true;
    }

    // ========== 跳跃事件 ==========

    /**
     * 使用 LOWEST 优先级的 Tick 阶段检测起跳，比 LivingJumpEvent 更可靠。
     * LivingJumpEvent 虽然理论上有效，但在巨型整合包中容易被其他模组的事件处理器覆盖。
     * 这里改用 ServerPlayer tick 中检测地面→离地转换，在 Phase.START 修改速度，
     * 并通过 setPos 补偿第一个 tick 的运动偏差（因为 travel() 会在 aiStep 中跑完）。
     */
    private static void handleJumpBoost(ServerPlayer player, PlayerStats stats) {
        float multiplier = MobilityHandler.getJumpMultiplier(stats);
        if (multiplier <= 1.0f) return;

        boolean onGround = player.onGround();
        java.util.UUID uuid = player.getUUID();

        Boolean wasOnGround = playerGroundState.get(uuid);
        playerGroundState.put(uuid, onGround);

        // 检测：上一tick在地面、当前tick离地、Y速度为正 → 起跳瞬间
        if (wasOnGround != null && wasOnGround && !onGround && player.getDeltaMovement().y > 0) {
            Vec3 motion = player.getDeltaMovement();
            double boostedY = motion.y * multiplier;
            double extraY = boostedY - motion.y;

            // 补偿第一tick运动（travel()已用原始速度跑完，手动修正位置以匹配倍率）
            if (extraY > 0.001) {
                player.setPos(player.getX(), player.getY() + extraY, player.getZ());
            }

            // 修正速度（影响后续 tick 的运动）
            player.setDeltaMovement(motion.x, boostedY, motion.z);
            player.hasImpulse = true;
        }
    }

    /** 记录各玩家上一tick是否在地面（用于起跳检测） */
    private static final java.util.Map<java.util.UUID, Boolean> playerGroundState = new java.util.HashMap<>();

    /**
     * 保留 LivingJumpEvent 作为第一道防线（在 jumpFromGround 内、travel 前执行，最精确）。
     * 使用 LOWEST 优先级确保覆盖其他模组的修改。
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onLivingJump(LivingEvent.LivingJumpEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            float multiplier = MobilityHandler.getJumpMultiplier(stats);
            if (multiplier > 1.0f) {
                Vec3 motion = player.getDeltaMovement();
                player.setDeltaMovement(motion.x, motion.y * multiplier, motion.z);
            }
        });
    }

    // ========== 掉落物事件 ==========

    @SubscribeEvent
    public static void onLivingDrops(LivingDropsEvent event) {
        if (!(event.getSource().getEntity() instanceof ServerPlayer player)) return;

        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            // 双倍掉落
            float doubleLootChance = Math.min(stats.getStatValue(StatType.fromId("double_loot")),
                    Config.DOUBLE_LOOT_CAP.get().floatValue());
            if (doubleLootChance > 0 && player.getRandom().nextFloat() < doubleLootChance) {
                // 先复制一份再遍历，防止 ConcurrentModificationException
                java.util.List<ItemEntity> copies = new java.util.ArrayList<>();
                for (ItemEntity drop : event.getDrops()) {
                    ItemStack stack = drop.getItem().copy();
                    ItemEntity extraDrop = new ItemEntity(
                            drop.level(), drop.getX(), drop.getY(), drop.getZ(), stack
                    );
                    copies.add(extraDrop);
                }
                event.getDrops().addAll(copies);
            }
        });
    }

    // ========== 伤害事件 ==========

    /**
     * 取消无敌帧 —— 关键在于<b>时机</b>。
     * <p>
     * {@code LivingAttackEvent} 触发在 {@code LivingEntity.hurt()} 的
     * <b>无敌帧检查之前</b>：
     * <pre>
     * hurt()
     *   ├─ ForgeHooks.onLivingAttack(...)      ← 本事件在这里
     *   ├─ if (invulnerableTime &gt; 10) return false;   ← 被吞就再也收不到任何事件
     *   └─ else { invulnerableTime = 20; actuallyHurt() → LivingHurtEvent }
     * </pre>
     * （1.20.2+ 里这个事件被改名为 {@code LivingIncomingDamageEvent}，时机与语义不变；
     * 本项目基于 1.20.1，所以用 {@code LivingAttackEvent}。）
     * <p>
     * 所以只有在这里清零，才能保证「本次攻击」不被无敌帧吞掉。
     * 若像之前那样只在 {@code LivingHurtEvent} 里清零，那么当目标身上带着
     * <b>其他来源</b>设置的无敌帧（被别人打、被别的怪打、着火、中毒都会重设为 20）时，
     * 玩家这一击会被上面的 {@code return false} 直接丢弃，事件根本不触发，无从补救。
     * <p>
     * {@code onLivingHurt} 里保留了同样的清零作为兜底（覆盖下一次攻击），两处配合下
     * 玩家的每一击都能全额生效。
     */
    /**
     * 弹射物命中玩家：闪避成功时取消命中，让弹射物<b>继续飞</b>。
     * <p>
     * 这是「不要判定为击中」的关键一步：原版在 {@code hurt()} 返回 false 时仍然会让箭插在身上并消失
     * （{@code AbstractArrow.onHitEntity} 的收尾与 {@code hurt} 的返回值无关），画面上就是
     * 「明明闪避了却中了一箭」。取消 {@code ProjectileImpactEvent} 会让 {@code onHitEntity}
     * 完全不执行，箭原样穿过去。
     * <p>
     * 只拦 {@code AVOID_DODGE}：格挡的语义是「打中了但被挡下」，箭该消失；未触发任何判定的情况
     * 正常命中。判定结果与后续的 {@code LivingAttackEvent} 共用同一份缓存（键都是弹射物实体），
     * 所以一次命中只会 roll 一次。
     */
    @SubscribeEvent
    @SuppressWarnings("removal")
    public static void onProjectileImpact(ProjectileImpactEvent event) {
        if (!(event.getRayTraceResult() instanceof EntityHitResult hit)) return;
        if (!(hit.getEntity() instanceof ServerPlayer player)) return;
        Projectile projectile = event.getProjectile();
        if (projectile.level().isClientSide) return;
        if (projectile.getOwner() == player) return;

        boolean dodged = player.getCapability(PlayerStatsProvider.PLAYER_STATS)
                .map(stats -> DefenseHandler.tryAvoidProjectile(player, stats, projectile) == DefenseHandler.AVOID_DODGE)
                .orElse(false);
        if (!dodged) return;

        event.setCanceled(true);
        player.displayClientMessage(
                net.minecraft.network.chat.Component.translatable("message.infinitestats.dodged"), true);

        // 把弹射物推过玩家：否则它下一 tick 还卡在碰撞箱里，同一发箭会连续触发命中判定。
        Vec3 motion = projectile.getDeltaMovement();
        double length = motion.length();
        if (length > 1.0E-4) {
            projectile.setPos(
                    player.getX() + motion.x / length * 1.5,
                    player.getY() + player.getBbHeight() * 0.5,
                    player.getZ() + motion.z / length * 1.5);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onLivingAttack(LivingAttackEvent event) {
        LivingEntity target = event.getEntity();

        // 玩家目标：本模组的防御链在「命中」阶段判定。
        // LivingAttackEvent 在 hurt() 的无敌帧检查之前触发，cancel 它等于「这一击没打中」——
        // 后面的 LivingHurt / LivingDamage 根本不会发生。这样「我方拦截」与第三方在伤害事件上
        // 的取消就彻底分开了：伤害事件里的取消一定是别人干的（见 onLivingHurt）。
        if (target instanceof ServerPlayer victim) {
            // 受击无敌帧延长：被外部清零 / 改短的 invulnerableTime 在这里按自有到期时间补回
            DefenseHandler.maintainInvulnFrames(victim);
            // 标记本 tick 走过标准伤害事件链（供 DefenseHandler.reconcileHealthBypass 判断）
            victim.getCapability(PlayerStatsProvider.PLAYER_STATS)
                    .ifPresent(stats -> stats.markDamageEventTick(victim.tickCount));
            if (denyHitOnPlayer(victim, event.getSource(), event.getAmount())) {
                event.setCanceled(true);
            }
            return;
        }

        // 与攻击侧保持一致：PvP 时不破坏对方玩家的无敌帧
        ServerPlayer attacker = getPlayerAttacker(event.getSource());
        if (attacker == null) return;

        attacker.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            if (stats.isToggleActive("no_invincibility_frames")) {
                DefenseHandler.clearTargetInvulnerability(target);
            }
        });
    }

    /**
     * 本模组对玩家受击的命中判定：返回 true 表示这一击被本模组挡下（未命中）。
     * <p>
     * 这些判定从 {@code LivingHurtEvent} 上移到这里，顺序与原来一致：
     * 虚空脱困 → 复活无敌 → 无敌 → 免疫 → 闪避 → 格挡。
     * <p>
     * 免疫 / 闪避 / 格挡对<b>所有</b>伤害来源生效（包括带 {@code bypasses_effects} 的真伤）：
     * 「本模组的防御必须能挡住本模组的真伤」是明确口径，别家模组的防御则完全拦不到真伤
     * （真伤是直接扣血，根本不经过它们的结算）。
     */
    private static boolean denyHitOnPlayer(ServerPlayer player, DamageSource source, float incomingAmount) {
        PlayerStats stats = player.getCapability(PlayerStatsProvider.PLAYER_STATS).orElse(null);
        if (stats == null) return false;
        Diag.Trace trace = Diag.trace("defense.chain", player.getName().getString(),
                "LivingAttackEvent", player.tickCount);

        // 掉出世界：必须放在无敌判断之前。无敌只免伤，人不传送回来会一直在虚空里下坠，
        // 等无敌窗口结束就再也救不回来了。
        if (DefenseHandler.handleVoidEscape(player, stats)) {
            player.displayClientMessage(
                    net.minecraft.network.chat.Component.translatable("message.infinitestats.auto_revive_void"),
                    true
            );
            NetworkHandler.syncToClient(player);
            trace.step("void_escape", Outcome.DENY, "pulled_back").commit(Outcome.DENY, "void_escape");
            return true;
        }
        trace.step("void_escape", true, "");

        // 复活无敌窗口：免疫一切伤害（防止复活瞬间原地再死）
        if (DefenseHandler.isReviveInvulnerable(player, stats)) {
            trace.step("revive_invulnerable", Outcome.DENY, "window_active")
                    .commit(Outcome.DENY, "revive_invulnerable");
            return true;
        }
        trace.step("revive_invulnerable", true, "");

        // 无敌：取消所有伤害，并在受击瞬间把血量补满（不再等 tick 回血间隔）
        boolean invincible = DefenseHandler.isInvincible(stats);
        if (invincible) {
            DefenseHandler.applyInvincibilityTick(player, stats);
            trace.step("invincible", Outcome.DENY, "toggle_on").commit(Outcome.DENY, "invincible");
            return true;
        }
        trace.step("invincible", true, "");

        // 检查免疫
        if (DefenseHandler.isImmune(stats, source, player)) {
            trace.step("immune", Outcome.DENY, "source=" + source.getMsgId()).commit(Outcome.DENY, "immune");
            return true;
        }
        trace.step("immune", true, "");

        // 闪避 / 格挡：一次判定、结果缓存，后续的事件层与弹射物命中层复用同一个结果。
        // 顺序是「先闪避、后格挡」—— 闪避的语义是「攻击根本不存在」，所以优先。
        byte avoid = DefenseHandler.tryAvoid(player, stats, source);
        if (avoid == DefenseHandler.AVOID_DODGE) {
            player.displayClientMessage(
                    net.minecraft.network.chat.Component.translatable("message.infinitestats.dodged"),
                    true
            );
            // 闪避成功也反伤：被闪开 / 挡下的这一击按伤害反射比例反弹给攻击者
            boolean reflected = DefenseHandler.applyAvoidReflection(player, stats, incomingAmount, source);
            trace.step("avoid", Outcome.DENY, "dodged source=" + source.getMsgId())
                    .step("reflect", reflected, "base=" + incomingAmount)
                    .commit(Outcome.DENY, "dodged");
            return true;
        }
        if (avoid == DefenseHandler.AVOID_BLOCK) {
            player.displayClientMessage(
                    net.minecraft.network.chat.Component.translatable("message.infinitestats.blocked"),
                    true
            );
            // 格挡成功也反伤：被挡下的这一击按伤害反射比例反弹给攻击者
            boolean reflected = DefenseHandler.applyAvoidReflection(player, stats, incomingAmount, source);
            trace.step("avoid", Outcome.DENY, "blocked source=" + source.getMsgId())
                    .step("reflect", reflected, "base=" + incomingAmount)
                    .commit(Outcome.DENY, "blocked");
            return true;
        }
        trace.step("avoid", true, "no_avoid source=" + source.getMsgId())
                .commit(Outcome.PASS, "hit_allowed");
        return false;
    }

    /**
     * 再早一层的清零 —— 覆盖「在 {@code hurt()} 之前就自行比较无敌帧」的实现。
     * <p>
     * {@link #onLivingAttack} 已经能挡住绝大多数「重复添加无敌帧」的情况：
     * 它在每次攻击的最开头执行，所以无论对方在什么时候（受伤后、结算后、自己的 tick 里）
     * 又把 {@code invulnerableTime} 设回去，玩家这一击都不会被吞。
     * <p>
     * 但若某个模组在<b>调用 {@code hurt()} 之前</b>就先比较 {@code invulnerableTime}
     * 并直接跳过，{@code hurt()} 压根不会执行，上面那个事件也就不会触发。
     * {@code AttackEntityEvent} 在 {@code Player.attack()} 里、真正施伤之前触发，
     * 是近战路径上最早的可介入点，在这里清零可以连这类实现一并覆盖。
     * <p>
     * （投射物没有对应的「施伤前」事件，仍由 {@link #onLivingAttack} 兜住；
     * 两处合起来覆盖近战与远程的全部路径。）
     */
    @SubscribeEvent
    public static void onAttackEntity(AttackEntityEvent event) {
        if (!(event.getTarget() instanceof LivingEntity target)) return;
        // 与其余两处保持一致：PvP 时不破坏对方玩家的无敌帧
        if (target instanceof ServerPlayer) return;
        if (!(event.getEntity() instanceof ServerPlayer player)) return;

        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            if (stats.isToggleActive("no_invincibility_frames")) {
                DefenseHandler.clearTargetInvulnerability(target);
            }
        });
    }

    /**
     * 近战真伤的「产生点」：挂在 {@code AttackEntityEvent} 上，而不是 {@code LivingHurtEvent}。
     * <p>
     * 原因：部分模组（如 LegendaryMonsters）把「单次伤害上限 / 减伤」实现在实体自己的
     * {@code hurt()} 覆盖里，甚至直接 {@code return false}（卡位 / 睡眠阶段）——
     * 那种情况下 {@code LivingHurtEvent} 根本不会触发，挂在伤害事件上的真伤永远是 0。
     * {@code AttackEntityEvent} 在 {@code Player#attack} 里、{@code target.hurt(...)} 之前触发，
     * 是近战路径上唯一稳定拿得到「这一下打中了谁」的位置。
     * <p>
     * 基数用 {@link AttackHandler#estimateMeleeDamage} 的攻击者面板估算，因此目标在
     * {@code hurt()} 里怎么钳都没用。玩家目标不走这里（要让我方的闪避 / 格挡 / 免疫先生效，
     * 那些判定在 {@code LivingAttackEvent} 上，而它晚于本事件）。
     */
    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onMeleeTrueDamage(AttackEntityEvent event) {
        if (event.isCanceled()) return;
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        if (!(event.getTarget() instanceof LivingEntity target)) return;
        if (target == player || target instanceof Player) return;
        if (player.isSpectator() || target.isRemoved() || target.isDeadOrDying() || !target.isAttackable()) return;
        // 与 vanilla 的受击节奏对齐：这一击本来会被无敌帧吞掉时，真伤也不再追加，否则连点鼠标
        // 就等于无限真伤。（「取消无敌帧」开关在更早的 onAttackEntity 里已经把 invulnerableTime 清零，
        // 那种情况下这里放行，与主伤害的节奏一致。）
        if (target.invulnerableTime > 10) {
            debugTrueDamage("melee skip: target=" + target.getName().getString()
                    + " invulnerableTime=" + target.invulnerableTime);
            return;
        }

        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            float estimate = AttackHandler.estimateMeleeDamage(player, target);
            if (estimate <= 0) return;
            boolean isFullAttack = player.getAttackStrengthScale(0.5f) > 0.9f;
            float damage = AttackHandler.calculateTrueDamage(stats,
                    estimate * AttackHandler.calculateCritMultiplier(player, stats, isFullAttack));
            if (damage > 0) {
                double before = target.getHealth();
                boolean wasDead = target.isDeadOrDying();
                AttackHandler.applyUnavoidableTrueDamage(target, damage, player);
                boolean landed = target.getHealth() < before;
                String landReason = landed ? ("hp=" + before + "->" + target.getHealth())
                        : (!wasDead && target.isDeadOrDying() ? "target_was_lethal_or_removed"
                        : "no_health_change");
                if (!landed && target.isAlive() && before <= 0) landReason = "target_already_at_zero";
                debugTrueDamage("melee target=" + target.getName().getString()
                        + " estimate=" + estimate + " dmg=" + damage
                        + " hp=" + before + "->" + target.getHealth()
                        + " invulnerableTime=" + target.invulnerableTime);
                if (Diag.enabled()) {
                    Diag.Trace trace = Diag.trace("true_damage", target.getName().getString(),
                            "AttackEntityEvent", player.tickCount);
                    float statValue = stats.getStatValue("true_damage");
                    float critMult = AttackHandler.calculateCritMultiplier(player, stats, isFullAttack);
                    boolean targetValid = !wasDead && !target.isRemoved() && target.isAttackable();
                    trace.step("has_points", stats.getStatValue("true_damage") > 0,
                                    "true_damage=" + statValue)
                            .step("target_valid", targetValid,
                                    targetValid ? "" : "dead_or_removed")
                            .step("base_resolve", estimate > 0, "estimate=" + estimate)
                            .step("crit", critMult > 1.0f, "multiplier=" + critMult)
                            .step("land", landed,
                                    "dmg=" + damage + " hp=" + before + "->" + target.getHealth()
                                            + (landed ? "" : " reason=" + landReason));
                    if (landed) {
                        trace.commit(Outcome.PASS, "true_damage=" + damage);
                    } else {
                        trace.commit(Outcome.SKIP, landReason);
                    }
                }
                // 告诉随后那次 LivingHurtEvent：这个目标的真伤已经结算过了。
                MELEE_TRUE_DAMAGE_DONE.set(target.getUUID());
            } else {
                debugTrueDamage("melee skip: true_damage stat=" + stats.getStatValue("true_damage")
                        + " estimate=" + estimate);
                if (Diag.enabled()) {
                    Diag.trace("true_damage", target.getName().getString(),
                                    "AttackEntityEvent", player.tickCount)
                            .step("has_points", stats.getStatValue("true_damage") > 0,
                                    "true_damage=" + stats.getStatValue("true_damage"))
                            .step("base_resolve", estimate > 0, "estimate=" + estimate)
                            .commit(Outcome.SKIP, "true_damage=0");
                }
            }
            // 攻击削减生命上限：近战命中已由本方法处理，LivingHurtEvent 的攻击分支会因
            // meleeHandled 标记被跳过，必须在近战路径里补一次，否则该属性在近战下永不触发
            // （目标拦下 hurt() 时 LivingHurtEvent 更是根本不触发）。
            AttackHandler.applyReduceMaxHealth(player, stats, target);
        });
    }

    /**
     * 无限弓箭（第一步·开始蓄力）：背包里没有箭时也能把弓 / 弩架起来。
     * <p>
     * 原版 {@code BowItem.use} 先看 {@code player.getProjectile(bow)} 是否为空，为空直接
     * 返回 {@code fail} —— <b>玩家连拉弓动作都做不出来</b>，后面的射箭逻辑自然无从谈起：
     * <pre>
     * BowItem.use()
     *   ├─ flag = !player.getProjectile(bow).isEmpty()
     *   ├─ ArrowNockEvent（hasAmmo 是 final 改不了，事件本身也不是 @Cancelable）
     *   └─ if (!instabuild &amp;&amp; !flag) return fail;      ← 卡在这里
     * </pre>
     * 弩（{@code CrossbowItem.use}）同理，区别只是它把 {@code startUsingItem} 放在
     * {@code else if (!getProjectile(itemstack).isEmpty())} 分支里，空手时一样直接 {@code fail}。
     * <p>
     * {@code RightClickItem} 正好在 {@code Item#use} <b>之前</b>触发且可取消，所以这里直接
     * 接替原版：自己调 {@code startUsingItem} 启动蓄力，再把事件取消掉、返回
     * {@code CONSUME} 告诉两端「这次交互已处理」。
     * <p>
     * 判定条件必须与后续接管步骤 <b>完全一致</b>，否则会出现「拉得起来但射不出去」或
     * 「能射但拉不起来」这种半残状态：弓对应 {@link #onArrowLoose}，弩对应 {@link #onUseItemStop}。
     */
    @SubscribeEvent
    public static void onRightClickItem(PlayerInteractEvent.RightClickItem event) {
        ItemStack stack = event.getItemStack();
        boolean isBow = stack.getItem() instanceof BowItem;
        boolean isCrossbow = stack.getItem() instanceof CrossbowItem;
        if (!isBow && !isCrossbow) return;

        Player player = event.getEntity();
        if (player.isUsingItem()) return;
        // 弩已装填时右键是「发射」，必须交回原版 performShooting
        if (isCrossbow && CrossbowItem.isCharged(stack)) return;
        if (!player.getProjectile(stack).isEmpty()) return;               // 背包有箭，交回原版
        if (!hasInfiniteArrows(player)) return;

        player.startUsingItem(event.getHand());
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.CONSUME);
    }

    /**
     * 「满饱食度进食」（{@code always_eat}）：饱食度已经满了也能继续吃普通食物。
     * <p>
     * 原版进食其实是 {@code Item#use} 开头的一段固定分支，与无限弓箭卡住的是同一处：
     * <pre>
     * Item.use()
     *   ├─ food = itemstack.getFoodProperties(player)
     *   ├─ if (player.canEat(food.canAlwaysEat())) { player.startUsingItem(hand); return consume; }
     *   └─ return fail;                        ← 饱食度满 + 普通食物 卡在这里
     * </pre>
     * {@code RightClickItem} 正好在 {@code Item#use} <b>之前</b>触发且可取消，所以这里直接接替
     * 原版那两行（手法与上面的 {@link #onRightClickItem} 一致）：自己调 {@code startUsingItem}
     * 启动进食，再取消事件返回 {@code CONSUME}，告诉两端「这次交互已处理」。
     * <p>
     * <b>只在必须接管时才接管</b>，其余情况一律不取消事件、交回原版：
     * <ul>
     *   <li>玩家还饿着 —— 原版本来就允许进食，不需要我们插手；</li>
     *   <li>食物 {@code canAlwaysEat() == true}（金苹果、附魔金苹果等）—— 原版满饱食度也能吃，
     *       <b>本功能不改变它们任何行为</b>；</li>
     *   <li>未解锁该属性，或食物被配置的两份名单排除。</li>
     * </ul>
     * 因此不会出现「本来能吃、加了本模组反而吃不了」的状态。
     * <p>
     * 两端都会跑（客户端要给出进食动作 / 手感，服务端才是权威），判定条件两端完全一致：
     * 属性开关走同步过的能力，名单走两端都能读到的配置。
     */
    @SubscribeEvent
    public static void onRightClickItemAlwaysEat(PlayerInteractEvent.RightClickItem event) {
        Player player = event.getEntity();
        if (player.getFoodData().needsFood()) return;      // 不饿：原版本来就管，不插手
        if (player.isUsingItem()) return;                  // 正在吃 / 拉弓：让原版流程自己走完

        ItemStack stack = event.getItemStack();
        if (!stack.isEdible()) {
            // 原版不可食用，但可能是 ending_library 的组件食物（CONSUMABLE / FOOD 组件）
            tryAlwaysEatComponentFood(event, player, stack);
            return;
        }

        FoodProperties food = stack.getFoodProperties(player);
        if (food == null || food.canAlwaysEat()) return;   // 原版满饱食度也能吃，交回原版

        if (!player.getCapability(PlayerStatsProvider.PLAYER_STATS)
                .map(stats -> stats.isToggleActive("always_eat"))
                .orElse(false)) {
            return;
        }
        if (!isAlwaysEatAllowed(stack)) return;            // 配置名单限制
        if (!player.canEat(true)) return;                  // 创造 / 旁观等无敌状态，与原版口径一致

        player.startUsingItem(event.getHand());
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.CONSUME);
    }

    /**
     * 兼容 ending_library（终焉图书馆）的物品组件食物。
     * <p>
     * 这类物品没有原版 {@code FoodProperties}，{@code stack.isEdible()} 为 false；
     * 右键使用由组件自己的 {@code CONSUMABLE} 接管，满饱食度时其 {@code canConsume} 会按
     * {@code FOOD.can_always_eat} 拒绝。这里只在该场景下接管：直接开始使用，
     * 结束消耗仍走组件自己的 {@code finishUsingItem}（扣物品、回饥饿、执行效果）。
     * 不硬依赖该库：没有对应 NBT 组件时直接返回。
     */
    private static void tryAlwaysEatComponentFood(PlayerInteractEvent.RightClickItem event,
                                                  Player player, ItemStack stack) {
        CompoundTag components = getEndingLibraryComponents(stack);
        if (components == null) return;
        CompoundTag consumable = findEndingLibraryComponent(components, "consumable");
        if (consumable == null) return;
        float consumeSeconds = consumable.contains("consume_seconds")
                ? consumable.getFloat("consume_seconds") : 1.6f;
        // 0 秒消耗品（组件会立即完成）交回组件流程，避免这里直接开始使用却等不到结束
        if (!(consumeSeconds > 0f) || (int) (consumeSeconds * 20.0f) <= 0) return;

        // 组件自带的 can_always_eat=true 时满饱食度也能用，不需要插手
        CompoundTag food = findEndingLibraryComponent(components, "food");
        if (food != null && food.getBoolean("can_always_eat")) return;

        if (!player.getCapability(PlayerStatsProvider.PLAYER_STATS)
                .map(stats -> stats.isToggleActive("always_eat"))
                .orElse(false)) {
            return;
        }
        if (!isAlwaysEatAllowed(stack)) return;
        if (!player.canEat(true)) return;

        player.startUsingItem(event.getHand());
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.CONSUME);
    }

    /** ending_library 的组件数据存放在物品 NBT 的 {@code Component} 键下。 */
    private static CompoundTag getEndingLibraryComponents(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (tag == null) return null;
        CompoundTag components = tag.getCompound("Component");
        return components.isEmpty() ? null : components;
    }

    /** 按路径查找 ending_library 组件（键形如 {@code minecraft:consumable}，{@code !} 前缀是移除标记）。 */
    private static CompoundTag findEndingLibraryComponent(CompoundTag components, String path) {
        for (String key : components.getAllKeys()) {
            if (key.startsWith("!")) continue;
            if (key.equals(path) || key.endsWith(":" + path)) {
                if (components.get(key) instanceof CompoundTag value) return value;
            }
        }
        return null;
    }

    /** 「满饱食度进食」名单里的 {@code #标签} 解析结果缓存（标签不可变，可长期复用）。 */
    private static final Map<String, TagKey<Item>> ALWAYS_EAT_TAG_CACHE = new ConcurrentHashMap<>();

    /**
     * 该食物是否适用「满饱食度进食」。
     * <p>
     * 【例外名单】优先：命中就直接否掉，即使它也在【限制名单】里；
     * 【限制名单】非空时只有命中它的食物才算数，留空则视为「所有食物都适用」。
     * 名单条目既可以是物品 ID，也可以是 {@code #命名空间:标签}（与自动入库黑名单、连锁过滤名单同一套写法）。
     */
    private static boolean isAlwaysEatAllowed(ItemStack stack) {
        ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
        String idStr = id == null ? "" : id.toString();

        if (matchesItemList(stack, idStr, Config.ALWAYS_EAT_EXCLUDE_LIST.get())) return false;

        List<? extends String> only = Config.ALWAYS_EAT_ONLY_LIST.get();
        return only == null || only.isEmpty() || matchesItemList(stack, idStr, only);
    }

    /** 物品是否命中名单（物品 ID 精确匹配 / {@code #标签} 归属匹配）。 */
    private static boolean matchesItemList(ItemStack stack, String idStr, List<? extends String> list) {
        if (list == null || list.isEmpty()) return false;
        for (String entry : list) {
            if (entry == null) continue;
            String value = entry.trim();
            if (value.isEmpty()) continue;
            if (value.startsWith("#")) {
                TagKey<Item> tag = ALWAYS_EAT_TAG_CACHE.computeIfAbsent(value, key -> {
                    ResourceLocation tagId = ResourceLocation.tryParse(key.substring(1));
                    return tagId == null ? null : TagKey.create(Registries.ITEM, tagId);
                });
                if (tag != null && stack.is(tag)) return true;
            } else if (value.equals(idStr)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 无限弓箭（第二步·放箭）：没有实弹时自行发射一支箭。
     * <p>
     * 这里不能沿用原版流程，因为 {@code ArrowLooseEvent.hasAmmo} 是 {@code final} 且没有
     * setter，而 {@code BowItem.releaseUsing} 的判定用的是局部变量
     * {@code itemstack = player.getProjectile(bow)}，与事件参数无关：
     * <pre>
     * releaseUsing()
     *   ├─ itemstack = player.getProjectile(bow)         ← 空
     *   ├─ i = ForgeEventFactory.onArrowLoose(...)       ← 取消后返回 -1
     *   ├─ if (i &lt; 0) return;                            ← 拦在这里，原版不再继续
     *   └─ if (!itemstack.isEmpty() || flag) { ... }     ← 本来也进不去
     * </pre>
     * 所以「取消事件 + 本模组按原版规则补一支箭」是唯一可行的落点。
     * <p>
     * 补的箭是<b>独立新建的 ItemStack</b>，既不读也不改背包，因此不会扣掉玩家装的箭，
     * 也不会凭空塞进物品栏。拾取权限沿用原版「无限附魔」的做法设为 {@code CREATIVE_ONLY}，
     * 否则地上落箭被捡回等于无限刷箭。
     */
    @SubscribeEvent
    public static void onArrowLoose(ArrowLooseEvent event) {
        Player player = event.getEntity();
        ItemStack weapon = event.getBow();

        // 弩：原版 CrossbowItem.performShooting 的第一行也会走到这里（Forge 补丁固定以
        // charge=1 / hasAmmo=true 触发），此处只「记录 + 放行」，绝不能取消 —— 取消会让
        // 整发弩箭都射不出去（performShooting 直接 return）。
        // 此刻背包里一支箭都没有，说明这次射出的必然是「无箭装填」补进去的虚拟箭
        // （有实弹时压根轮不到模组插手），记下玩家与当前时刻，
        // 供 onEntityJoinLevel 收紧落箭的拾取权限。
        if (weapon.getItem() instanceof CrossbowItem) {
            // 1.20.1 的 Forge 补丁把这一行放在 isClientSide 判断之外，两端都会触发；
            // 而客户端的 shootProjectile 有 isClientSide 守卫、不会真的生成箭实体，
            // 所以标记只需要服务端那一份。
            if (!player.level().isClientSide()
                    && !player.isCreative()
                    && hasInfiniteArrows(player)
                    && !hasArrowInInventory(player)) {
                VIRTUAL_CROSSBOW_SHOTS.put(player.getUUID(), event.getLevel().getGameTime());
            }
            return;
        }

        if (player.isCreative()) return;                                    // 原版已支持
        if (!player.getProjectile(weapon).isEmpty()) return;                // 背包有箭，交回原版
        if (!hasInfiniteArrows(player)) return;

        event.setCanceled(true);
        shootAmmoLessArrow(player, weapon, event.getCharge(), event.getLevel());
    }

    /** 玩家是否解锁了「无限弓箭」。两处判定共用，避免条件写歪。 */
    private static boolean hasInfiniteArrows(Player player) {
        return player.getCapability(PlayerStatsProvider.PLAYER_STATS)
                .map(stats -> stats.isToggleActive("infinite_arrows"))
                .orElse(false);
    }

    /**
     * 按原版 {@code BowItem.releaseUsing} 的规则发射一支不来自背包的箭。
     * 蓄力曲线、暴击阈值、力量 / 冲击 / 火矢附魔加成与弓的耐久损耗均与原版一致，
     * 保证「有箭」和「没箭」两种情况下手感相同。
     */
    @SuppressWarnings("deprecation")
    private static void shootAmmoLessArrow(Player player, ItemStack bow, int charge, Level level) {
        // 实体只在服务端生成（客户端靠同步），否则一次射击会冒出两支箭
        if (level.isClientSide()) return;

        float power = BowItem.getPowerForTime(charge);
        if (power < 0.1f) return;                     // 与原版相同的「拉弓太短」阈值

        AbstractArrow arrow = ((ArrowItem) Items.ARROW)
                .createArrow(level, new ItemStack(Items.ARROW), player);
        arrow.shootFromRotation(player, player.getXRot(), player.getYRot(), 0.0F, power * 3.0F, 1.0F);
        if (power == 1.0F) arrow.setCritArrow(true);

        int powerLevel = EnchantmentHelper.getItemEnchantmentLevel(Enchantments.POWER_ARROWS, bow);
        if (powerLevel > 0) arrow.setBaseDamage(arrow.getBaseDamage() + powerLevel * 0.5 + 0.5);

        int punchLevel = EnchantmentHelper.getItemEnchantmentLevel(Enchantments.PUNCH_ARROWS, bow);
        if (punchLevel > 0) arrow.setKnockback(punchLevel);

        if (EnchantmentHelper.getItemEnchantmentLevel(Enchantments.FLAMING_ARROWS, bow) > 0) {
            arrow.setSecondsOnFire(100);
        }

        // 白得来的箭不该能被捡回，否则等于无限刷箭
        arrow.pickup = AbstractArrow.Pickup.CREATIVE_ONLY;

        bow.hurtAndBreak(1, player, p -> p.broadcastBreakEvent(player.getUsedItemHand()));
        level.addFreshEntity(arrow);
    }

    /**
     * 无限弓箭（弩·装填）：没有实弹时把一支虚拟箭装进弩里。
     * <p>
     * 弩的装填判定在 {@code CrossbowItem.releaseUsing} 里，而它要求
     * {@code player.getProjectile(crossbow)} 非空 —— 空手时 {@code tryLoadProjectiles}
     * 直接返回 {@code false}，弩永远装不上：
     * <pre>
     * releaseUsing()
     *   ├─ f = getPowerForTime(已蓄力 tick, crossbow)
     *   └─ if (f &gt;= 1.0F &amp;&amp; !isCharged(&amp;&amp; tryLoadProjectiles(...))   ← 空手时第三个条件挂掉
     * </pre>
     * Forge 把 {@code LivingEntityUseItemEvent.Stop} 挂在 {@code LivingEntity.releaseUsingItem()}
     * 里、正好在 {@code ItemStack.releaseUsing} <b>之前</b>（见 1.20.1 的 LivingEntity 补丁），
     * 所以这里先把 {@code ChargedProjectiles} 和 {@code Charged} 补好，
     * 原版那一步就会因 {@code !isCharged(stack)} 不成立而整体短路，状态原地保留。
     * <p>
     * 只做「补齐」，不取消事件：命中不足或已有实弹时一律放行给原版，判定与
     * {@link #onRightClickItem} 保持一致，避免出现半残状态。
     */
    @SubscribeEvent
    public static void onUseItemStop(LivingEntityUseItemEvent.Stop event) {
        ItemStack stack = event.getItem();
        if (!(stack.getItem() instanceof CrossbowItem)) return;
        if (!(event.getEntity() instanceof Player player)) return;
        if (player.level().isClientSide()) return;                          // NBT 以服务端为准
        if (CrossbowItem.isCharged(stack)) return;                          // 已装上实弹，交回原版
        if (!player.getProjectile(stack).isEmpty()) return;                 // 背包有箭，交回原版
        if (!hasInfiniteArrows(player)) return;

        // 装填是否已蓄满：原版判据 getPowerForTime(已用 tick) >= 1.0F，等价于已用 >= 装填时长
        int used = stack.getUseDuration() - event.getDuration();
        if (used < CrossbowItem.getChargeDuration(stack)) return;           // 提前松手，不装填

        loadVirtualArrows(stack);
        CrossbowItem.setCharged(stack, true);

        // 原版的装填完成音效挂在 releaseUsing 的成功分支里，会被上面的短路跳过，这里补上
        Level level = player.level();
        level.playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.CROSSBOW_LOADING_END, SoundSource.PLAYERS, 1.0F,
                1.0F / (level.getRandom().nextFloat() * 0.5F + 1.0F) + 0.2F);
    }

    /**
     * 把虚拟箭写进弩的 {@code ChargedProjectiles}，数量与原版 {@code tryLoadProjectiles} 一致
     * （多重射击 3 支、否则 1 支），否则玩家会感觉自己附的「多重射击」失效了。
     * <p>
     * NBT 格式直接沿用原版：{@code ChargedProjectiles} 是一个 ListTag，每项是一支箭的
     * {@code ItemStack.save()} 结果。整段不碰玩家背包，因此不会扣箭也不会凭空塞物品栏。
     */
    @SuppressWarnings("deprecation")
    private static void loadVirtualArrows(ItemStack crossbow) {
        int count = EnchantmentHelper.getItemEnchantmentLevel(Enchantments.MULTISHOT, crossbow) > 0 ? 3 : 1;

        CompoundTag tag = crossbow.getOrCreateTag();
        ListTag list = tag.contains("ChargedProjectiles", 9)
                ? tag.getList("ChargedProjectiles", 10)
                : new ListTag();
        for (int i = 0; i < count; i++) {
            list.add(new ItemStack(Items.ARROW).save(new CompoundTag()));
        }
        tag.put("ChargedProjectiles", list);
    }

    /**
     * 收紧「无箭装填」射出的弩箭的拾取权限。
     * <p>
     * 原版 {@code CrossbowItem.shootProjectile} 只对「创造模式」或「多重射击的第 2、3 支」
     * 设 {@code CREATIVE_ONLY}，生存玩家射出的第一支会保持可拾取；而虚拟箭没消耗任何背包资源，
     * 落回地面被捡回就等于<b>凭空刷箭</b>（弓那一路是无条件设死的，弩必须在这里补一刀）。
     * <p>
     * 借助 {@link #onArrowLoose} 留下的「发射时刻」标记：只有同一 tick、由同一位
     * 「当时背包无箭」的玩家生成的弩箭才被改写，因此玩家用真箭射出的弩箭不受影响。
     */
    @SubscribeEvent
    public static void onEntityJoinLevel(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide()) return;
        if (!(event.getEntity() instanceof AbstractArrow arrow)) return;
        if (!(arrow.getOwner() instanceof Player player)) return;

        // 多重射击：为同一次射击补出额外的箭矢（复制体带标记，不会二次触发）
        if (player instanceof ServerPlayer shooter
                && !arrow.getPersistentData().getBoolean(MULTI_SHOT_CLONE)) {
            handleMultiShot(shooter, arrow, event.getLevel());
        }

        if (!arrow.shotFromCrossbow()) return;

        Long shotTick = VIRTUAL_CROSSBOW_SHOTS.get(player.getUUID());
        if (shotTick == null || shotTick != event.getLevel().getGameTime()) return;

        arrow.pickup = AbstractArrow.Pickup.CREATIVE_ONLY;
    }

    // ========== 多重射击 ==========

    /** 多重射击复制体的标记（写进实体持久化 NBT），避免复制体再触发一次复制。 */
    private static final String MULTI_SHOT_CLONE = "infinitestats_multi_shot_clone";
    /** 玩家 UUID → 最近一次补箭的 gameTime：同一次射击（同 tick）只补一轮。 */
    private static final Map<UUID, Long> MULTI_SHOT_TICKS = new ConcurrentHashMap<>();

    /**
     * 多重射击：把首发箭矢复制成 N 支并按小角度散开。
     * <p>
     * 用 NBT 复制而不是自己 {@code new Arrow}，是为了让光谱箭、模组自定义箭矢也能被正确复制
     * （实体类型由 {@code id} 标签决定）；原版的箭矢 NBT 不保存发射者，所以复制后必须手动
     * {@link net.minecraft.world.entity.projectile.Projectile#setOwner}，否则伤害无法归因到玩家、
     * 一系列攻击加成都会失效。
     * <p>
     * 复制体一律设为 {@code CREATIVE_ONLY}：它们没消耗任何背包资源，落地被捡回就等于凭空刷箭。
     */
    private static void handleMultiShot(ServerPlayer shooter, AbstractArrow arrow, Level level) {
        shooter.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            int extra = (int) Math.round(stats.getStatValue("multi_shot"));
            if (extra <= 0) return;

            long now = level.getGameTime();
            Long last = MULTI_SHOT_TICKS.get(shooter.getUUID());
            if (last != null && last == now) return;
            MULTI_SHOT_TICKS.put(shooter.getUUID(), now);

            Vec3 velocity = arrow.getDeltaMovement();
            if (velocity.lengthSqr() < 1.0E-4) return;

            net.minecraft.resources.ResourceLocation typeId =
                    net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES.getKey(arrow.getType());
            if (typeId == null) return;

            CompoundTag tag = arrow.saveWithoutId(new CompoundTag());
            tag.putString("id", typeId.toString());
            // 必须去掉 UUID：否则 N 支复制箭会与首发箭共用同一个实体 UUID，
            // 实体索引（ServerLevel#getEntity(uuid) 等）会互相覆盖，删除/存档都会出问题。
            // 去掉后新实体沿用构造时生成的随机 UUID。
            tag.remove("UUID");

            for (int i = 0; i < extra; i++) {
                // 左右交替散开，越后面的箭偏得越多
                double angle = Math.toRadians((i % 2 == 0 ? 1.0 : -1.0) * (3.0 + i * 2.0));
                double cos = Math.cos(angle);
                double sin = Math.sin(angle);
                Vec3 dir = new Vec3(velocity.x * cos - velocity.z * sin,
                        velocity.y, velocity.x * sin + velocity.z * cos);

                EntityType.create(tag, level).ifPresent(created -> {
                    if (!(created instanceof AbstractArrow copy)) return;
                    copy.setOwner(arrow.getOwner());
                    copy.setPos(arrow.getX(), arrow.getY(), arrow.getZ());
                    copy.setDeltaMovement(dir);
                    copy.pickup = AbstractArrow.Pickup.CREATIVE_ONLY;
                    copy.getPersistentData().putBoolean(MULTI_SHOT_CLONE, true);
                    level.addFreshEntity(copy);
                });
            }
        });
    }

    /** 玩家背包（含副手）里是否还有弩能用的箭，判定口径与 {@code Player#getProjectile} 一致。 */
    private static boolean hasArrowInInventory(Player player) {
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            if (player.getInventory().getItem(i).is(ItemTags.ARROWS)) return true;
        }
        return false;
    }

    /**
     * 禁疗：治疗入口拦截（{@code LivingHealEvent}）。
     * <p>
     * 与 {@code LivingEntitySetHealthMixin} 双保险：这里拦的是走 {@code heal()} /
     * {@code LivingHealEvent} 的治疗（药水、自然回血、其它模组的治疗法术等），
     * Mixin 拦的是直接 {@code setHealth} 加血 / 增血。本模组自身的回血通过 bypass 放行。
     */
    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
    public static void onLivingHeal(LivingHealEvent event) {
        LivingEntity entity = event.getEntity();
        if (entity.level().isClientSide) return;
        if (BanHealingHandler.bypassed()) return;
        if (BanHealingHandler.shouldBlockHeal(entity, event.getAmount())) {
            event.setCanceled(true);
            event.setAmount(0);
        }
    }

    /**
     * 处于禁疗状态的目标真正死亡（死亡事件未被取消）时清除禁疗，避免复活 / 重生后残留。
     */
    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onLivingDeathClearBan(LivingDeathEvent event) {
        if (!event.isCanceled()) {
            BanHealingHandler.clearBan(event.getEntity());
        }
    }

    /**
     * 原始伤害快照（HIGHEST，先于所有 Forge 监听器执行）。
     * <p>
     * 这里拿到的只是「目标 {@code hurt()} 已经把 amount 交给 Forge 之后」的值，所以它<b>不能</b>
     * 当作攻击方原始伤害：不少模组（如 LegendaryMonsters）是在实体自己的 {@code hurt()} 覆盖里
     * 先钳上限 / 乘减伤再 super.hurt 的，快照里已经是钳过的数。因此真伤基数还要与
     * {@link AttackHandler#estimateMeleeDamage} 的面板估算取大值，见 {@code onLivingHurt}。
     */
    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
    public static void onLivingHurtSnapshot(LivingHurtEvent event) {
        AttackHandler.rememberRawHurt(event.getEntity(), event.getSource(), event.getAmount());
    }

    @SubscribeEvent(priority = EventPriority.LOW, receiveCanceled = true)
    public static void onLivingHurt(LivingHurtEvent event) {
        if (event.getEntity() instanceof ServerPlayer hurtTick) {
            hurtTick.getCapability(PlayerStatsProvider.PLAYER_STATS)
                    .ifPresent(stats -> stats.markDamageEventTick(hurtTick.tickCount));
        }
        AttackHandler.takeTrueDamage(event.getEntity(), event.getSource());
        final float[] trueDamage = {0};
        // 进入本方法时事件已取消：主伤害不再结算。本模组自己的格挡 / 闪避 / 免疫 / 无敌
        // 已在 onLivingAttack 拦掉（那种情况根本收不到本事件），所以这里的取消只可能来自
        // 第三方模组，或者本模组「减伤 ≥ 100%」这类纯数值减免 —— 两者都不该影响真伤。
        final boolean mainDamageDenied = event.isCanceled();
        try {
        // 玩家攻击（覆盖近战、弓箭/三叉戟等玩家拥有的抛射物，
        // 避免"伤害来源实体不是玩家"导致范围伤害等攻击效果时灵时不灵）
        ServerPlayer player = getPlayerAttacker(event);
        // 近战直击：真伤已经在 onMeleeTrueDamage 里按攻击者面板落地，这里不再重复结算。
        // 用「目标标记」而不是「来源是不是玩家」来判断 —— 后者会把其它模组直接调用 hurt()
        // 的技能伤害一并误判成已结算。
        final boolean meleeHandled = consumeMeleeTrueDamageMark(event.getEntity());
        if (meleeHandled) {
            // trueDamage 保持 0
        } else if (mainDamageDenied) {
            // 主伤害被第三方取消：范围攻击 / 削上限 / 吸血等攻击属性不再结算（尊重这次取消），
            // 但真伤是独立结算，基数照算 —— 别家的闪避 / 无敌不能吞掉真伤。
            if (player != null && !ATTACK_BRANCH_ACTIVE.get()
                    && !AttackHandler.isDirectDamageSource(event.getSource())) {
                player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                    float projected = AttackHandler.calculateProjectedTrueDamage(player, stats, event);
                    float execute = resolveExecuteDamage(stats, player, event.getEntity());
                    trueDamage[0] = AttackHandler.sanitizeAmount(projected + execute);
                });
            }
        }
        // 重入锁：次级受击（直接伤害）进入本方法时跳过攻击分支，彻底杜绝同步无限递归。
        else if (player != null && !ATTACK_BRANCH_ACTIVE.get()) {
            ATTACK_BRANCH_ACTIVE.set(true);
            try {
            if (!AttackHandler.isDirectDamageSource(event.getSource())) {
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                float amount = event.getAmount();
                // 事件进入本方法时的数值（可能已被第三方限伤钳过），仅作快照缺失时的回退
                float eventAmount = amount;

                // 弹射物标记（弓弩箭矢、投掷物等）
                boolean isProjectile = event.getSource().getDirectEntity()
                        instanceof net.minecraft.world.entity.projectile.Projectile;

                // 暴击：近战与弹射物共用同一条蓄力判定
                // （「弹射物暴击」属性已在 1.21.0 移除，这里回到原来的单一分支）
                boolean isFullAttack = player.getAttackStrengthScale(0.5f) > 0.9f;
                float critMultiplier = AttackHandler.calculateCritMultiplier(player, stats, isFullAttack);
                amount *= critMultiplier;

                // 弹射物伤害
                float projectileMultiplier = AttackHandler.calculateProjectileBonus(stats, isProjectile);
                amount *= projectileMultiplier;

                event.setAmount(amount);

                // 生命偷取不在此处结算：这里取到的仍是面板伤害（未经护甲 / 减伤 / 限伤），
                // 打高护甲或带限伤的目标会严重虚高。改到 LivingDamageEvent（LOWEST）
                // 按结算后的实际伤害计算，见 onLivingDamage。

                // 范围吸血（AOE 伤害部分）
                AttackHandler.applyAoeLifeSteal(player, stats, amount, event.getEntity());

                // 处决：对低血量目标额外伤害。独立走真伤通道，不叠加进主伤害 ——
                // 否则会被护甲 / 保护附魔 / 模组减伤 / 限伤削减，失去「处决」语义。
                float executeBonus = resolveExecuteDamage(stats, player, event.getEntity());

                // 真伤基数解析：按配置取所有可用来源的最大值，
                // 避免被第三方限伤 / 锁血压小的数值让真伤缩水。
                float rawBase = AttackHandler.takeRawHurt(event.getEntity(), event.getSource());
                float baseBefore = rawBase > 0 ? rawBase : eventAmount;
                float resolvedBase = AttackHandler.resolveTrueDamageBase(
                        player, event.getEntity(), event.getSource(), rawBase, eventAmount);
                trueDamage[0] = AttackHandler.sanitizeAmount(
                        AttackHandler.calculateTrueDamage(
                                stats, resolvedBase * critMultiplier * projectileMultiplier)
                                + executeBonus);
                debugTrueDamage("event target=" + event.getEntity().getName().getString()
                        + " rawSnapshot=" + rawBase + " eventAmount=" + eventAmount
                        + " base=" + baseBefore + "->" + resolvedBase
                        + " crit=" + critMultiplier
                        + " proj=" + projectileMultiplier + " execute=" + executeBonus
                        + " dmg=" + trueDamage[0]);
                if (Diag.enabled()) {
                    Diag.Trace trace = Diag.trace("true_damage", event.getEntity().getName().getString(),
                            "LivingHurtEvent", player.tickCount);
                    float statValue = stats.getStatValue("true_damage");
                    trace.step("has_points", statValue > 0, "true_damage=" + statValue)
                            .step("base_resolve", resolvedBase > 0,
                                    "snapshot=" + rawBase + " event=" + eventAmount
                                            + " base=" + resolvedBase
                                            + (rawBase > 0 ? " src=snapshot" : " src=event_or_panel"))
                            .step("crit", Outcome.PASS, "crit=" + critMultiplier
                                    + (critMultiplier > 1.0f ? "" : " (no_crit)"))
                            .step("projectile", Outcome.PASS, "proj=" + projectileMultiplier)
                            .step("execute", Outcome.PASS, "execute=" + executeBonus);
                    if (trueDamage[0] > 0) {
                        trace.commit(Outcome.PASS, "true_damage=" + trueDamage[0]);
                    } else {
                        trace.commit(Outcome.SKIP, "true_damage=0");
                    }
                }

                // 攻击降低目标最大生命值
                AttackHandler.applyReduceMaxHealth(player, stats, event.getEntity());

                // 范围攻击：波及周围敌人
                AttackHandler.applyScopeAttack(player, stats, event.getAmount(), event.getEntity());

                event.setAmount(AttackHandler.applyArmorPenetration(stats, event.getEntity(),
                        event.getSource(), event.getAmount()));

                // 取消无敌帧：攻击非玩家实体时取消目标的受伤无敌帧，提高攻击频率
                if (stats.isToggleActive("no_invincibility_frames")
                        && !(event.getEntity() instanceof ServerPlayer)) {
                    DefenseHandler.clearTargetInvulnerability(event.getEntity());
                }
            });
            }
            } finally {
                ATTACK_BRANCH_ACTIVE.set(false);
            }
        }

        // 攻击附带效果（目标 / 自己，名单见「攻击效果」界面）。
        // 刻意放在攻击分支之外：近战带「真实伤害」时真伤走 setHealth、主伤害会打上
        // MELEE_TRUE_DAMAGE_DONE 标记并跳过整个攻击分支 —— 效果若写在分支里，
        // 带真伤的近战就永远不会触发。这里只排除本模组的直接伤害（额外打击 / 范围攻击 /
        // 真伤兜底 hurt），保证每次真正命中的主伤害只施加一次。
        if (!mainDamageDenied && player != null
                && !AttackHandler.isDirectDamageSource(event.getSource())) {
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                AttackHandler.applyAttackEffects(player, stats, event.getEntity());
                AttackHandler.applyBanHealing(player, stats, event.getEntity());
            });
        }

        // 玩家受伤：这里只做数值减免。命中判定（虚空脱困 / 复活无敌 / 无敌 / 免疫 / 闪避 / 格挡）
        // 已上移到 onLivingAttack —— 在那里 cancel 等于「这一击没打中」，与第三方在伤害事件上的
        // 取消彻底分开，真伤才不会被别家的取消一并吞掉。
        if (!mainDamageDenied && event.getEntity() instanceof ServerPlayer hurtPlayer) {
            hurtPlayer.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                // 真实伤害遵循伤害类型的绕过效果标签：不吃本模组减伤 / 摔落减免（反弹同样不参与，
                // 与旧实现保持一致 —— 真伤是独立结算，不再从这条路径二次触发反伤）。
                if (event.getSource().is(net.minecraft.tags.DamageTypeTags.BYPASSES_EFFECTS)) return;

                float amount = event.getAmount();
                // 反伤基数取本次攻击的原始伤害（减伤前），避免高减伤流派反伤被自己的减伤削弱
                float rawIncoming = amount;

                // 伤害减免
                amount = DefenseHandler.applyDamageReduction(stats, amount);

                // 摔落伤害减免
                boolean isFall = event.getSource() == hurtPlayer.level().damageSources().fall();
                amount = DefenseHandler.applyFallDamageReduction(hurtPlayer, stats, amount, isFall);
                if (amount <= 0) {
                    // 数值减免到 0 仍算「被命中」：反伤照常触发
                    reflectIncomingDamage(hurtPlayer, stats, rawIncoming, event.getSource());
                    event.setCanceled(true);
                    return;
                }

                event.setAmount(amount);

                // 受击无敌帧延长：原版每次受击把 invulnerableTime 固定写成 20，这里按点数加长。
                // 属性本身不设上限，但无敌帧是「免伤窗口」，200 点就等于 10 秒 —— 再多也没有
                // 实际意义，超出部分在执行层丢弃（这是效率钳制，不是玩法门槛）。
                // 用 max 而不是直接赋值：别人设了更长的帧时不要把它改短。
                float invulnBonus = stats.getStatValue(StatType.fromId("invuln_duration"));
                if (invulnBonus > 0) {
                    int bonus = (int) Math.min(invulnBonus, 200);
                    int duration = 20 + bonus;
                    hurtPlayer.invulnerableTime = Math.max(hurtPlayer.invulnerableTime, duration);
                    // 自有到期时间：别的模组把 invulnerableTime 清零时，onLivingAttack 会按它补回
                    DefenseHandler.recordInvulnFrames(hurtPlayer, duration);
                }

                // 伤害反射（按原始伤害结算，与伤害减免无关）
                reflectIncomingDamage(hurtPlayer, stats, rawIncoming, event.getSource());
            });
        }
        // 真伤与「事件是否取消」无关：第三方取消只影响主伤害，真伤照常落地。
        if (trueDamage[0] > 0) {
            AttackHandler.rememberTrueDamage(event.getEntity(), event.getSource(), trueDamage[0]);
        }
        } catch (Throwable t) {
            // 任何异常都不应冒泡到 Forge 事件总线：EventBus.handleException 在记录日志时
            // 会撞上 log4j 类加载冲突（LinkageError），直接拖垮整个服务端。
            // 这里就地捕获并打印真实堆栈，既保住服务器，也把根因暴露到控制台/日志。
            System.err.println("[infinitestats] StatEventHandler.onLivingHurt 抛出异常（已抑制，避免服务端崩溃）：");
            t.printStackTrace();
        }
    }

    /**
     * 普通受击路径的伤害反射：按本次攻击的原始伤害（减伤前）反弹给攻击者。
     * 只处理有明确攻击者（{@code source.getEntity()} 为其它 LivingEntity）的情况；
     * 弹射物的 {@code getEntity()} 即射击者，因此弓箭 / 枪弹同样能反伤到射手。
     */
    private static void reflectIncomingDamage(ServerPlayer hurtPlayer, PlayerStats stats,
                                             float rawIncoming, DamageSource source) {
        if (source == null) return;
        if (source.getEntity() instanceof LivingEntity attacker && attacker != hurtPlayer) {
            DefenseHandler.applyDamageReflection(hurtPlayer, stats, rawIncoming, attacker);
        }
    }

    /**
     * 处决结算：目标血量低于阈值时优先按配置走「斩杀」，被门控拦下（关闭斩杀）时回退到
     * 旧版的「基于已损失生命的额外伤害」（并入真伤通道）。
     */
    private static float resolveExecuteDamage(PlayerStats stats, ServerPlayer attacker, LivingEntity target) {
        if (stats == null || attacker == null || target == null) return 0f;
        float executeDmg = stats.getStatValue(StatType.fromId("execute"));
        if (!(executeDmg > 0f) || Float.isNaN(executeDmg)) return 0f;
        float maxHp = target.getMaxHealth();
        if (!(maxHp > 0f)) return 0f;
        float hpPct = target.getHealth() / maxHp;
        if (Float.isNaN(hpPct) || !(hpPct < Config.EXECUTE_THRESHOLD.get().floatValue())) return 0f;
        if (canExecuteKill(target)) {
            AttackHandler.executeKill(attacker, target);
            return 0f;
        }
        return calculateExecuteBonus(stats, target);
    }

    /** 处决斩杀门控：普通怪 / Boss / 玩家分别由配置开关控制。 */
    private static boolean canExecuteKill(LivingEntity target) {
        if (target instanceof ServerPlayer) return Config.EXECUTE_KILL_PLAYERS.get();
        if (isBossEntity(target)) return Config.EXECUTE_KILL_BOSSES.get();
        return Config.EXECUTE_KILL_MOBS.get();
    }

    /** Boss 判定：原版四大 Boss（模组 Boss 没有统一接口，按普通生物处理）。 */
    private static boolean isBossEntity(LivingEntity target) {
        return target instanceof EnderDragon || target instanceof WitherBoss
                || target instanceof Warden || target instanceof ElderGuardian;
    }

    /**
     * 处决额外伤害：目标血量低于阈值时按「损失血量比例 × 处决点数 × 最大生命」计算。
     * <p>
     * 结果并入真实伤害通道，不叠加进主伤害：护甲、保护附魔、模组减伤和单次伤害上限
     * 都不再削减它。
     */
    private static float calculateExecuteBonus(PlayerStats stats, LivingEntity target) {
        if (stats == null || target == null) return 0f;
        float executeDmg = stats.getStatValue(StatType.fromId("execute"));
        if (!(executeDmg > 0f) || Float.isNaN(executeDmg)) return 0f;
        float maxHp = target.getMaxHealth();
        if (!(maxHp > 0f)) return 0f;
        float hpPct = target.getHealth() / maxHp;
        if (Float.isNaN(hpPct) || !(hpPct < Config.EXECUTE_THRESHOLD.get().floatValue())) return 0f;
        double raw = (double) (1.0f - hpPct) * executeDmg * maxHp;
        if (Double.isNaN(raw) || raw <= 0.0) return 0f;
        return (float) Math.min(Float.MAX_VALUE, raw);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onLivingDamage(LivingDamageEvent event) {
        if (event.getEntity() instanceof ServerPlayer hurtTick) {
            hurtTick.getCapability(PlayerStatsProvider.PLAYER_STATS)
                    .ifPresent(stats -> stats.markDamageEventTick(hurtTick.tickCount));
        }
        float bonus = AttackHandler.takeTrueDamage(event.getEntity(), event.getSource());
        // 事件被第三方取消：只跳过「主伤害相关」的结算（预拦截 / 吸血 / 额外打击 / 护盾追踪），
        // 真伤是独立扣血，照常落地 —— 别家的闪避 / 无敌 / 限伤不能吞掉它。
        final boolean mainDamageResolved = !event.isCanceled();

        // 格挡兜底：个别实现会绕过 LivingAttackEvent 直接进 actuallyHurt，走到这里才第一次有机会判定。
        // 正常路径下攻击层已经判定过，这里命中缓存直接复用结果，不会重复 roll（否则格挡率虚高）。
        if (mainDamageResolved && event.getAmount() > 0 && event.getEntity() instanceof ServerPlayer blockedPlayer) {
            PlayerStats blockedStats = blockedPlayer.getCapability(PlayerStatsProvider.PLAYER_STATS).orElse(null);
            byte avoid = blockedStats != null
                    ? DefenseHandler.tryAvoidOrRecent(blockedPlayer, blockedStats, event.getSource())
                    : DefenseHandler.AVOID_NONE;
            if (avoid != DefenseHandler.AVOID_NONE) {
                float blockedAmount = event.getAmount();
                event.setAmount(0);
                event.setCanceled(true);
                // 闪避 / 格挡成功都触发反伤
                if (blockedStats != null) {
                    DefenseHandler.applyAvoidReflection(blockedPlayer, blockedStats, blockedAmount, event.getSource());
                }
                blockedPlayer.displayClientMessage(
                        net.minecraft.network.chat.Component.translatable(avoid == DefenseHandler.AVOID_DODGE
                                ? "message.infinitestats.dodged"
                                : "message.infinitestats.blocked"), true);
                return;
            }
        }

        // 致死伤害预拦截：这一下会打死玩家时直接复活并把伤害清零，玩家不会进入死亡流程。
        // 必须放在真伤结算之前 —— 真伤是直接 setHealth 扣血，等落地后再拦就只剩一具 0 血尸体了。
        // 覆盖范围比死亡事件更广：/kill、绕过无敌的伤害、以及其它模组挂在 die 上的逻辑
        // 都不会再有执行机会（它们拿不到「玩家已死亡」这个前提）。
        if (mainDamageResolved && event.getAmount() > 0 && event.getEntity() instanceof ServerPlayer hurtPlayer) {
            boolean revived = hurtPlayer.getCapability(PlayerStatsProvider.PLAYER_STATS)
                    .map(stats -> DefenseHandler.handleLethalDamage(hurtPlayer, stats, event.getAmount()))
                    .orElse(false);
            if (revived) {
                event.setAmount(0);
                hurtPlayer.displayClientMessage(
                        net.minecraft.network.chat.Component.translatable("message.infinitestats.auto_revive"), true);
                // 复活时清掉的效果要立刻补回（理由同死亡事件里那段注释）
                hurtPlayer.getCapability(PlayerStatsProvider.PLAYER_STATS)
                        .ifPresent(stats -> HandlerRegistry.loginAll(hurtPlayer, stats));
                NetworkHandler.syncToClient(hurtPlayer);
                return;
            }
        }

        if (bonus > 0) {
            // 真伤直接扣血结算，不叠加进 event.getAmount()：叠加会与主伤害一起被后续的
            // 抗性提升 / 保护附魔 / 吸收护盾，以及其它模组的「单次伤害上限（限伤）」一并削减。
            // 死亡收尾按目标类型分开处理（怪物强制 / 玩家走原版 die），详见 AttackHandler。
            debugTrueDamage("damage-event target=" + event.getEntity().getName().getString()
                    + " bonus=" + bonus + " hp=" + event.getEntity().getHealth()
                    + " canceled=" + event.isCanceled());
            AttackHandler.applyUnavoidableTrueDamage(event.getEntity(), bonus, getPlayerAttacker(event.getSource()));
        }
        // 主伤害被取消时，下面这些「基于主伤害数值」的结算全部跳过。
        if (!mainDamageResolved) return;
        // 生命偷取：此时护甲与减伤已结算，用实际伤害作为基数（而非 LivingHurtEvent 的面板值）。
        // 次级直接伤害（范围攻击 / 真伤 / 降上限）不是玩家主动攻击，不计入吸血。
        if (event.getAmount() > 0 && !AttackHandler.isDirectDamageSource(event.getSource())) {
            ServerPlayer source = getPlayerAttacker(event.getSource());
            // 自伤不吸血（理由见 getPlayerAttacker(LivingHurtEvent)）：这里读的是 DamageSource，
            // 用不到带受害者的那个重载，所以单独判一次
            ServerPlayer attacker = source == event.getEntity() ? null : source;
            if (attacker != null) {
                attacker.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(
                        stats -> AttackHandler.applyLifeSteal(attacker, stats, event.getAmount()));
            }
        }
        // 额外打击：玩家造成的伤害额外追加几次独立结算的属性伤害。
        // 覆盖范围比上面的吸血更宽 —— 除玩家本体与玩家发射的弹射物外，还包括玩家的
        // 召唤物 / 宠物（见 getPlayerDamageOwner），因为这条属性的定义就是「玩家造成的所有伤害」。
        // 本模组自己的次级直接伤害（范围攻击 / 真实伤害 / 额外打击本身）不在此列，否则会层层叠加。
        if (event.getAmount() > 0 && !AttackHandler.isDirectDamageSource(event.getSource())) {
            ServerPlayer owner = getPlayerDamageOwner(event.getSource());
            // 自伤不触发（与攻击分支的口径一致：自己炸自己不该再吃一份额外打击）
            if (owner != null && owner != event.getEntity()) {
                owner.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(
                        stats -> AttackHandler.applyExtraStrikes(stats, event.getAmount(), event.getEntity()));
            }
        }
        if (event.getEntity() instanceof ServerPlayer player) {
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(
                    stats -> DefenseHandler.trackAbsorptionUse(player, stats));
        }
    }

    @SubscribeEvent
    public static void onServerTickEnd(TickEvent.ServerTickEvent event) {
        // 后续模组取消伤害或提前返回时可能没有 LivingDamage；不将残余记录带入下一 tick。
        if (event.phase == TickEvent.Phase.END) {
            AttackHandler.clearPendingTrueDamage();
            // 处决斩杀的延迟复查：上一 tick 被处决的目标若被复活类模组抓回，在这里补刀
            AttackHandler.processPendingExecutions();
            MELEE_TRUE_DAMAGE_DONE.remove();
            // 诊断：检查上一 tick 真伤写入的血量是否被目标拉回（被钉回时输出 setHealth 调用栈）
            com.infinitestats.util.diag.HitDiag.tick();
            // 中转站（RS ↔ BD）每秒刷新一次配对与两侧的物品视图
            StorageRelay.onServerTick();
        }
    }

    @SubscribeEvent
    public static void onServerStopped(net.minecraftforge.event.server.ServerStoppedEvent event) {
        StorageRelay.onServerStopped();
    }

    // ========== 负面效果拦截 ==========

    /** 效果拦截排查开关：{@code -Dinfinitestats.debugEffects=true} 时打印被拦 / 被绕过的效果。 */
    private static final boolean DEBUG_EFFECTS = Boolean.getBoolean("infinitestats.debugEffects");

    /**
     * 在药水效果施加前直接拦截（debuff_immunity 开关）
     * 支持玩家自定义过滤列表（黑名单/白名单模式），可选择过滤所有效果（包括正面buff和负面debuff）
     * <p>
     * 注意：绝不拦截本模组自己的 Utility 效果（夜视、隐身等），
     * 否则 UtilityHandler 施加的效果会被这里反向拦截，导致 toggle 功能失效。
     * <p>
     * <b>为什么挂两次（HIGHEST + LOWEST）：</b>{@code Event#setResult} 只是覆盖一个字段，
     * 谁最后写谁生效；而 eventbus 遇到 {@code ALLOW} 还可能停止后续投递。两头各挂一个，
     * 无论别的模组是在我们之前还是之后调 {@code setResult(ALLOW)}，都还有一次机会把 DENY 写回去。
     * 仍然拦不住的（直接改 {@code activeEffects} 表、或 ALLOW 把传播掐断）由每 tick 的硬清扫兜底。
     */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onMobEffectApplicableHigh(MobEffectEvent.Applicable event) {
        denyBlockedEffect(event);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onMobEffectApplicableLow(MobEffectEvent.Applicable event) {
        denyBlockedEffect(event);
    }

    private static void denyBlockedEffect(MobEffectEvent.Applicable event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;

        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            var instance = event.getEffectInstance();
            if (instance == null || instance.getEffect() == null) return;
            var effectKey = net.minecraftforge.registries.ForgeRegistries.MOB_EFFECTS
                    .getKey(instance.getEffect());
            String effectId = effectKey == null ? "" : effectKey.toString();

            // 绝不拦截本模组自己施加的效果（夜视/隐身/幸运等 Utility toggle）
            if (isOwnUtilityEffect(stats, effectId)) return;

            if (stats.isToggleActive("debuff_immunity") && stats.shouldBlockEffect(effectId)) {
                event.setResult(net.minecraftforge.eventbus.api.Event.Result.DENY);
                if (DEBUG_EFFECTS) {
                    System.out.println("[InfiniteStats][Effects] DENY " + effectId
                            + " (amplifier=" + instance.getAmplifier()
                            + ", duration=" + instance.getDuration() + ")");
                }
                return;
            }

            // 闪避 / 格挡概率抵抗负面效果：不只是攻击伤害，负面效果同样按闪避率被闪开 / 格挡。
            // 增益效果不拦；同 tick 已经成功闪避/格挡过时直接复用（连带效果一并挡掉）。
            if (instance.getEffect().isBeneficial()) return;
            byte avoid = DefenseHandler.tryAvoidOrRecent(player, stats, instance.getEffect());
            if (avoid == DefenseHandler.AVOID_NONE) return;
            event.setResult(net.minecraftforge.eventbus.api.Event.Result.DENY);
            Diag.Trace trace = Diag.trace("defense.chain", player.getName().getString(),
                    "MobEffectEvent", player.tickCount);
            if (!trace.isNoop()) {
                trace.step("avoid", Outcome.DENY, (avoid == DefenseHandler.AVOID_DODGE ? "dodged" : "blocked")
                                + " effect=" + effectId)
                        .commit(Outcome.DENY, avoid == DefenseHandler.AVOID_DODGE ? "dodged" : "blocked");
            }
        });
    }

    /**
     * 闪避 / 格挡也能抵抗击退：被击退时按同样的概率取消击退，不只是攻击伤害。
     * 同一 tick 已经闪避/格挡成功过（例如刚闪掉这次攻击）时直接复用结果，连击退一起免掉。
     */
    @SubscribeEvent
    public static void onLivingKnockBack(net.minecraftforge.event.entity.living.LivingKnockBackEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        if (player.level().isClientSide) return;
        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            byte avoid = DefenseHandler.tryAvoidOrRecent(player, stats, event);
            if (avoid != DefenseHandler.AVOID_NONE) {
                event.setCanceled(true);
            }
        });
    }

    /**
     * 效果写入后的诊断点（不做拦截）。
     * <p>
     * {@code MobEffectEvent.Added} 是在写进 {@code activeEffects} 表<b>之前</b>触发的，而且
     * {@code MobEffectInstance} 没有公开的时长 setter，所以这里既阻止不了也改写不了 ——
     * 真正的兜底是 {@link com.infinitestats.handler.DefenseHandler} 的每 tick 硬清扫。
     * 监听它只为了在打开 {@code -Dinfinitestats.debugEffects} 时把「绕过了 Applicable 仍被写进来」
     * 的效果打出来，方便定位是哪个模组干的。
     */
    @SubscribeEvent
    public static void onMobEffectAdded(MobEffectEvent.Added event) {
        if (!DEBUG_EFFECTS) return;
        if (!(event.getEntity() instanceof ServerPlayer player)) return;

        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            if (!stats.isToggleActive("debuff_immunity")) return;
            String effectId = net.minecraftforge.registries.ForgeRegistries.MOB_EFFECTS
                    .getKey(event.getEffectInstance().getEffect()).toString();
            if (isOwnUtilityEffect(stats, effectId)) return;
            if (stats.shouldBlockEffect(effectId)) {
                System.out.println("[InfiniteStats][Effects] ADDED-PAST-FILTER " + effectId
                        + "（Applicable 的 DENY 被绕过或顶掉，等待硬清扫）");
            }
        });
    }

    /**
     * 检查某个药水效果是否来自本模组的 Utility 系统
     * 如果对应的 toggle 已激活，说明该效果由我们自己施加，不应被 debuff_immunity 拦截
     */
    public static boolean isOwnUtilityEffect(PlayerStats stats, String effectId) {
        return switch (effectId) {
            case "minecraft:night_vision" -> stats.isToggleActive("night_vision");
            case "minecraft:invisibility" -> stats.isToggleActive("invisibility");
            case "minecraft:luck" -> stats.getStatValue("loot_luck") > 0;
            default -> false;
        };
    }

    // ========== 玩家Tick事件 ==========

    /**
     * 服务端 tick 末尾再兜一次零血。
     * <p>
     * 玩家 tick 结束后，仍可能有模组在 {@code ServerTickEvent.END} 里把血量清零（处决类模组的
     * 每 tick 强制执行就挂在这个阶段）。这里同样挂在 END 的最末优先级再拉一次，
     * 与玩家 tick 那处形成双保险 —— 两个时机总有一个能覆盖到。
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onServerTickZeroHealth(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        MinecraftServer server = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        if (server == null) return;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                if (DefenseHandler.preventZeroHealth(player, stats)) {
                    // 打标记而不是立刻发全量包：本 tick 里可能还有被动经验、属性改动等多次请求，
                    // 统一在下面 flush 一次（一个玩家最多一包）。
                    NetworkHandler.requestStatsSync(player);
                }
            });
            watchGhostPlayer(player);
        }
        NetworkHandler.flushStatsSync(server);
    }

    /**
     * 在线玩家实体完整性看门狗：检测服务端在线玩家的实体被第三方直接从世界/区块追踪里擦除。
     * <p>
     * 无限伤害后「没死就抹除存在」类攻击会绕过常规 remove 流程把玩家实体从实体管理器摘掉，
     * 玩家连接和客户端仍在，随后移动时区块登记缺失会抛 {@code DistanceManager} 空指针，
     * 表现成模型异常、打不开背包。这里每 tick 检查一次：实体不在世界的在线玩家，
     * 记录 {@code [InfiniteStats][GhostPlayer]} 诊断日志；还在世界但尚未被标记移除时，
     * 尝试把它重新加入世界（成功与否都会写进日志）。
     */
    private static final long GHOST_LOG_INTERVAL_MS = 2000L;
    private static long ghostLastLogAt = 0L;
    private static int ghostSuppressedLogs = 0;

    private static void watchGhostPlayer(ServerPlayer player) {
        if (player == null || player.hasDisconnected()) return;
        if (!(player.level() instanceof ServerLevel level)) return;
        try {
            Entity registered = level.getEntity(player.getId());
            boolean missing = registered != player;
            boolean removedWhileOnline = player.isRemoved();
            if (!missing && !removedWhileOnline) return;

            long now = System.currentTimeMillis();
            boolean shouldLog = now - ghostLastLogAt >= GHOST_LOG_INTERVAL_MS;
            if (shouldLog) ghostLastLogAt = now;
            String before = describeRegisteredEntity(registered);
            boolean repaired = false;
            String repairNote = "";
            if (missing && !removedWhileOnline && registered == null) {
                try {
                    level.addNewPlayer(player);
                    Entity after = level.getEntity(player.getId());
                    repaired = after == player;
                    repairNote = "addNewPlayer afterwards=" + describeRegisteredEntity(after);
                } catch (Throwable t) {
                    repairNote = "addNewPlayer threw " + t;
                }
            } else if (registered != null && registered != player) {
                repairNote = "uuid-occupied";
            } else if (removedWhileOnline) {
                repairNote = "player-marked-removed";
            }
            if (shouldLog) {
                StringBuilder sb = new StringBuilder(768);
                sb.append("[InfiniteStats][GhostPlayer] integrity anomaly player=")
                        .append(player.getName().getString())
                        .append(" hash=").append(Integer.toHexString(System.identityHashCode(player)))
                        .append(" id=").append(player.getId())
                        .append(" pos=").append(String.format("%.2f,%.2f,%.2f",
                                player.getX(), player.getY(), player.getZ()))
                        .append(" lastSection=").append(player.getLastSectionPos())
                        .append(" dimension=").append(level.dimension().location())
                        .append(" registered=").append(before)
                        .append(" isRemoved=").append(player.isRemoved())
                        .append(" removal=").append(player.getRemovalReason())
                        .append(" health=").append(player.getHealth())
                        .append(" deadOrDying=").append(player.isDeadOrDying())
                        .append(" inLevelPlayers=").append(level.players().contains(player))
                        .append(" repaired=").append(repaired)
                        .append(" repair=").append(repairNote)
                        .append(" suppressed=").append(ghostSuppressedLogs);
                ghostSuppressedLogs = 0;
                System.out.println(sb);
            } else {
                ghostSuppressedLogs++;
            }
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }

    private static String describeRegisteredEntity(Entity entity) {
        if (entity == null) return "null";
        return entity.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(entity))
                + "(id=" + entity.getId() + ",removed=" + entity.isRemoved()
                + ",reason=" + entity.getRemovalReason() + ")";
    }

    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.player.level().isClientSide) return;
        if (!(event.player instanceof ServerPlayer player)) return;

        // START 阶段只做一件事：黑名单硬清扫。
        // 别的模组常在自己的 tick 里给玩家补效果（辐射、诅咒、标记类），只靠 END 扫的话，
        // 客户端会先收到 add 包、看到一个「0 秒还在」的影子。两个阶段各扫一次把空窗压到半个 tick。
        // 开关没开 / 名单为空时在方法内第一行短路，开销可以忽略。
        if (event.phase == TickEvent.Phase.START) {
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                try {
                    DefenseHandler.applyDebuffImmunity(player, stats);
                } catch (Throwable t) {
                    t.printStackTrace();
                }
            });
            return;
        }
        if (event.phase != TickEvent.Phase.END) return;

        long tickCount = player.tickCount;

        // 使用HandlerRegistry处理所有效果（含跳跃检测、被动经验，每玩家独立计数）
        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            try {
                // 血量对账：捕获绕过标准伤害事件链的非致死掉血，按防御链补齐无敌 / 闪避 / 格挡 / 减伤。
                // 必须放在 HandlerRegistry.tickAll 之前 —— DefenseHandler.onTick 会在末尾把
                // lastKnownHealth 快照更新为当前血量，之后再对账就看不到「上一 tick → 本 tick」的变化了。
                if (DefenseHandler.reconcileHealthBypass(player, stats)) {
                    // 恢复了血量：立即同步客户端，避免客户端血条停在掉血后的数值
                    NetworkHandler.requestStatsSync(player);
                }
            } catch (Throwable t) {
                t.printStackTrace();
            }
            try {
                HandlerRegistry.tickAll(player, stats, tickCount);
            } catch (Throwable t) {
                t.printStackTrace();
            }
            try {
                // 零血兜底：处决类伤害直接 setHealth(0)，且会在死亡事件上以 LOWEST 优先级
                // setCanceled(false) 撤销我们的拦截 —— 事件层没有剩余手段，只能在每 tick 结束时
                // 用血量快照拉回来（详见 DefenseHandler#preventZeroHealth）。
                if (DefenseHandler.preventZeroHealth(player, stats)) {
                    NetworkHandler.requestStatsSync(player);
                }
            } catch (Throwable t) {
                t.printStackTrace();
            }
            try {
                // 跳跃加成检测（tick 级兜底，比 LivingJumpEvent 更可靠）
                handleJumpBoost(player, stats);
            } catch (Throwable t) {
                t.printStackTrace();
            }
            try {
                // 被动经验 - 每玩家独立计数器（总开关关闭时只重置计数，避免重新开启后立刻结算一次）
                if (Config.PASSIVE_XP_ENABLED.get()) {
                    stats.incrementPassiveTickCounter();
                    if (stats.getPassiveTickCounter() >= Config.PASSIVE_XP_INTERVAL.get()) {
                        stats.resetPassiveTickCounter();
                        addXpAndSync(player, stats, Config.PASSIVE_XP_AMOUNT.get());
                    }
                } else {
                    stats.resetPassiveTickCounter();
                }
            } catch (Throwable t) {
                t.printStackTrace();
            }
            // 随身熔炉：每个玩家 tick 都驱动冶炼进度（与界面是否打开无关）
            // 独立 try，确保即使上述逻辑异常也照常冶炼
            try {
                stats.getFurnaceData().tick(player.level());
            } catch (Throwable t) {
                t.printStackTrace();
            }
            // 随身酿造台：同理，关掉界面也继续酿（一轮 400 tick，进度存在玩家数据里）
            try {
                stats.getBrewingData().tick(player.level(), player);
            } catch (Throwable t) {
                t.printStackTrace();
            }
            // 生物面板：每秒对齐一次观察杖（缺则补发、属性关闭后收回），
            // 所以刚解锁 / 死亡掉落 / 木棍被烧掉都能在一秒内自愈
            try {
                if (tickCount % 20 == 0) EntityPanelWand.sync(player, stats);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        });
    }

    // ========== 挖掘速度 ==========

    /**
     * 诊断开关：启动参数 {@code -Dinfinitestats.debugBreakSpeed=true} 时，
     * 每 20 tick 打印一次 BreakSpeed 事件的数据（双端各打一份），
     * 用于排查「加了很多点却挖不快」到底是数值没吃到，还是被别的监听器覆盖。
     */
    private static final boolean DEBUG_BREAK_SPEED =
            Boolean.getBoolean("infinitestats.debugBreakSpeed");

    /**
     * 优先级用 LOWEST：保证在所有其它监听器（包括其它模组）改完速度之后再做最终覆盖，
     * 否则本模组的加成可能被别的模组在更靠后的优先级里按原始速度覆盖掉。
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    @SuppressWarnings("deprecation")
    public static void onBreakSpeed(PlayerEvent.BreakSpeed event) {
        Player player = event.getEntity();
        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            float bonus = UtilityHandler.getMiningSpeedMultiplier(stats);
            if (DEBUG_BREAK_SPEED && player.tickCount % 20 == 0) {
                BlockState debugState = event.getState();
                BlockPos debugPos = event.getPosition().orElse(player.blockPosition());
                System.out.println("[InfiniteStats][BreakSpeed] side="
                        + (player.level().isClientSide ? "CLIENT" : "SERVER")
                        + " value=" + stats.getStatValue(StatType.fromId("mining_speed"))
                        + " bonus=" + bonus
                        + " orig=" + event.getOriginalSpeed()
                        + " new=" + event.getNewSpeed()
                        + " block=" + debugState.getBlock().getDescriptionId()
                        + " hardness=" + debugState.getDestroySpeed(player.level(), debugPos)
                        + " correctTool=" + player.hasCorrectToolForDrops(debugState)
                        + " onGround=" + player.onGround());
            }
            if (bonus > 1) {
                float effectiveBonus = bonus;
                // 原版 getDigSpeed 在此事件后对「不在地面」执行 ÷5 惩罚。
                // 提前 ×5 补偿以消除飞行/跳跃对挖掘速度的严重影响。
                if (!event.getEntity().onGround()) {
                    effectiveBonus *= 5.0f;
                }
                // 水下无「水下速掘」附魔时同样有 ÷5 惩罚（水上附魔则 ÷25）。
                // 仅在玩家没有 Aqua Affinity 时补偿，避免与附魔叠加出 5 倍速。
                if (event.getEntity().isEyeInFluid(FluidTags.WATER)
                        && !EnchantmentHelper.hasAquaAffinity(event.getEntity())) {
                    effectiveBonus *= 5.0f;
                }
                event.setNewSpeed(event.getOriginalSpeed() * effectiveBonus);
            }
        });
    }

    // ========== 方块破坏事件 ==========

    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onBlockBreak(BlockEvent.BreakEvent event) {
        if (!(event.getPlayer() instanceof ServerPlayer player)) return;
        if (player.isCreative()) return;
        // 更早的监听器已经拦下这次破坏（领地保护 / 保护类模组）→ 连锁也必须跟着停
        if (event.isCanceled()) return;

        BlockPos pos = event.getPos();
        BlockState state = event.getState();
        ServerLevel level = (ServerLevel) event.getLevel();

        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            UtilityHandler.handleVeinMinerAndAutoSmelt(player, stats, pos, state, level, event);
        });
    }

    // ========== 挖掘等级加成 ==========

    @SubscribeEvent
    public static void onHarvestCheck(PlayerEvent.HarvestCheck event) {
        if (event.canHarvest()) return;

        event.getEntity().getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            // 万能采集（开关）：激活后无视工具类型与挖掘等级，任何工具 / 空手均可正确采集
            if (stats.isToggleActive("mining_level")) {
                event.setCanHarvest(true);
            }
        });
    }

    /**
     * 不可破坏方块（基岩 / 末地传送门框架 / 传送门 / 屏障 / 命令方块等，destroySpeed < 0）：
     * 开启 {@code unbreakable_mining} 后，左键点击直接破坏并掉出方块自身。
     * 客户端与服务端都会取消事件（客户端避免开始挖掘动画；服务端执行破坏与掉落）。
     * 保护类模组若已取消该事件则直接跳过，不越过保护。
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onLeftClickUnbreakable(PlayerInteractEvent.LeftClickBlock event) {
        if (event.isCanceled()) return;
        Player player = event.getEntity();
        if (player.isSpectator()) return;
        BlockState state = event.getLevel().getBlockState(event.getPos());
        if (state.isAir()) return;
        if (state.getDestroySpeed(event.getLevel(), event.getPos()) >= 0) return;
        PlayerStats stats = player.getCapability(PlayerStatsProvider.PLAYER_STATS).orElse(null);
        if (stats == null || !stats.isToggleActive("unbreakable_mining")) return;
        event.setCanceled(true);
        if (event.getLevel() instanceof ServerLevel level && player instanceof ServerPlayer serverPlayer) {
            ItemStack drop = new ItemStack(state.getBlock().asItem());
            level.destroyBlock(event.getPos(), false, serverPlayer);
            if (!drop.isEmpty()) {
                net.minecraft.world.level.block.Block.popResource(level, event.getPos(), drop);
            }
            serverPlayer.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
        }
    }

    /**
     * 获取手持工具在 TierSortingRegistry 排序列表中的索引
     * 空手/非工具 = -1
     */
    private static int getToolTierIndex(ItemStack tool) {
        if (!(tool.getItem() instanceof TieredItem ti)) return -1;
        java.util.List<net.minecraft.world.item.Tier> sorted =
                TierSortingRegistry.getSortedTiers();
        return sorted.indexOf(ti.getTier());
    }

    // ========== 玩家登录 ==========

    @SubscribeEvent
    public static void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;

        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            // 首次登录：把整合包作者预设的「开局默认禁用」属性写入本玩家（只执行一次）
            stats.applyDefaultDisabledStatsIfNeeded();
            // 按等级 / 已分配 / 额外授予重算可用点数（额外授予已持久化，指令加的点不会被抹掉），
            // 再用 sanitize 把旧存档里残留的负数夹回 0
            stats.recalculateAvailablePoints();
            stats.sanitizeAvailablePoints();
            NetworkHandler.syncToClient(player);
            // 外部属性列表以服务端为准（黑名单 / 数值覆盖都在服务端配置里），登录时下发一次
            NetworkHandler.syncExternalStats(player);
            HandlerRegistry.loginAll(player, stats);
        });
    }

    @SubscribeEvent
    public static void onPlayerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        // 虚拟弩箭的发射标记只在「当个 tick」有意义，玩家离开时顺手清掉，避免长期留存
        VIRTUAL_CROSSBOW_SHOTS.remove(event.getEntity().getUUID());
        // 多重射击的「本 tick 已补箭」记录同理
        MULTI_SHOT_TICKS.remove(event.getEntity().getUUID());
        // 自动钓鱼的重抛延迟记录
        AutoFish.forget(event.getEntity().getUUID());
        // 自动入库的「背包已变更」标记与节流时间戳
        com.infinitestats.compat.AutoDeposit.forget(event.getEntity());
        // 无尽背包的「外部存储全量列表」缓存
        com.infinitestats.bag.ItemBagActions.forget(event.getEntity());
    }

    // ========== 玩家重生 ==========

    @SubscribeEvent
    public static void onPlayerRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;

        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            // 死亡不掉落：把死亡时抓走的 Curios 饰品放回饰品栏。
            // 放在重生事件而不是 PlayerEvent.Clone：Curios 自己也监听 Clone 并把旧实体的饰品整份
            // 拷到新实体上，若我们在 Clone 里先放回，随后可能被那份「已被清空」的数据覆盖掉。
            if (stats.hasPendingKeptCurios()) {
                CuriosBridge.restore(player, stats.takePendingKeptCurios());
            }
            // 死亡重生后的短暂保护窗口：处决类效果会在多个 tick 里反复清零血量，没有窗口的话
            // 刚点完重生就会被立刻再次处决、又弹回死亡界面。末地返回（isEndConquered）不算死亡重生。
            if (!event.isEndConquered()) {
                int respawnInvulnSeconds = Config.RESPAWN_INVULN_SECONDS.get();
                long gameTick = player.level().getGameTime();
                stats.setReviveInvulnUntilTick(respawnInvulnSeconds > 0 ? gameTick + respawnInvulnSeconds * 20L : 0);
                stats.clearDeathStarted();
            }
            NetworkHandler.syncToClient(player);
            HandlerRegistry.respawnAll(player, stats);
        });
    }

    // ========== 玩家克隆 ==========

    /**
     * 玩家实体克隆时保留所有数据（死亡重生、末地传送门返回等场景均会触发 Clone 事件）
     * 不区分死亡/非死亡克隆，与 EMC 系统保持一致的处理方式
     */
    @SubscribeEvent
    public static void onPlayerClone(PlayerEvent.Clone event) {
        event.getOriginal().reviveCaps();
        // 「无尽背包」整份搬过去：死亡重生、末地返回、换维度都走 Clone，
        // 不放这里的话玩家一死背包就空了（数据仍在旧实体上，随旧实体一起被回收）。
        com.infinitestats.bag.ItemBagProvider.copy(event.getOriginal(), event.getEntity());
        event.getOriginal().getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(oldStats -> {
            // 死亡不掉经验：老实体上的经验条没有被清过（只有经验球被拦下了），这里整份搬过来
            if (event.isWasDeath() && oldStats.isToggleActive("keep_xp")) {
                Player origin = event.getOriginal();
                Player fresh = event.getEntity();
                fresh.experienceLevel = origin.experienceLevel;
                fresh.experienceProgress = origin.experienceProgress;
                fresh.totalExperience = origin.totalExperience;
            }
            event.getEntity().getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(newStats -> {
                newStats.copyFrom(oldStats);
                // 保护快照：换维度必搬；死亡重生看玩家的「重生继承保护」开关
                newStats.inheritProtection(oldStats, event.isWasDeath());
                // 死亡不掉落：把死亡时暂存的背包原样归还给重生后的玩家
                if (newStats.hasPendingKeptInventory()) {
                    restoreKeptInventory(event.getEntity(), newStats.takePendingKeptInventory());
                }
            });
        });
        event.getOriginal().invalidateCaps();
    }

    // ========== 维度切换 ==========

    @SubscribeEvent
    public static void onChangeDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;

        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            NetworkHandler.syncToClient(player);
            HandlerRegistry.dimensionChangeAll(player, stats);
        });
    }

    // ========== 使用速度加速 ==========

    @SubscribeEvent
    public static void onItemUseTick(LivingEntityUseItemEvent.Tick event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        if (event.getDuration() <= 0) return;

        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            // 通用使用速度（吃东西、喝药水、用盾牌等，不对弓/弩/三叉戟生效，那些由 bow_draw_speed 负责）
            boolean isBow = event.getItem().getItem() instanceof BowItem
                    || event.getItem().getItem() instanceof CrossbowItem
                    || event.getItem().getItem() instanceof TridentItem;

            // 刷子不参与加速：原版 BrushItem 的「刷一下」只发生在 onUseTick 的特定节拍上
            // （本次使用已过 tick 数 i 满足 i % 10 == 5 的那些 tick 才真正刷一次）。而加速是
            // 「每 tick 多扣若干 tick」，会让这些关键节拍被整段跳过；一旦剩余时长被压到 0，
            // 原版连 onUseTick 都不会调用（它只在剩余 > 0 时调用），于是拿着刷子右键毫无反应。
            if (event.getItem().getItem() instanceof BrushItem) return;

            float totalSpeed = 0;
            if (!isBow) {
                totalSpeed = stats.getStatValue(StatType.fromId("use_speed"));
            } else {
                totalSpeed = stats.getStatValue(StatType.fromId("bow_draw_speed"));
            }

            if (totalSpeed > 0) {
                int extraReduction = Math.max(1, (int) (totalSpeed * 100));
                // 至少留 1 tick：原版是靠「剩余 ≤ 0」才 completeUsingItem() 的，而 onUseTick 只在
                // 剩余 > 0 时调用 —— 压到 0 会让这次使用跳过自己的全部逐 tick 逻辑。
                event.setDuration(Math.max(1, event.getDuration() - extraReduction));
            }
        });
    }

    // ========== 合成奖励 ==========

    @SubscribeEvent
    public static void onItemCrafted(PlayerEvent.ItemCraftedEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        if (player.level().isClientSide) return;

        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            float chance = stats.getStatValue(StatType.fromId("crafting_bonus"));
            if (chance > 0 && player.getRandom().nextFloat() < chance) {
                ItemStack bonus = event.getCrafting().copy();
                if (!player.getInventory().add(bonus)) {
                    player.drop(bonus, false);
                }
            }
        });
    }

    // ========== 辅助方法 ==========

    /**
     * 判断本次伤害是否由玩家造成：
     * 1) 伤害来源实体直接就是玩家（近战挥砍、多数模组技能/召唤物以玩家为来源）
     * 2) 直接实体是玩家拥有的抛射物（弓箭、三叉戟等）
     * 用于让范围伤害、吸血等攻击附加效果在更多攻击方式下稳定触发
     * <p>
     * <b>自伤不算攻击</b>：玩家被「自己造成的伤害」命中时（自己引爆的 TNT / 爆炸箭贴脸炸、
     * 射上天又落回来的箭、自己的召唤物误伤等），伤害来源实体同样是玩家自己。若不排除，
     * 整套进攻属性都会作用到自己身上 —— 最直观的就是「攻击削减生命上限」把自己的血上限
     * 一路扣到 1 点，自伤还会反过来给自己吸血。
     */
    private static ServerPlayer getPlayerAttacker(LivingHurtEvent event) {
        ServerPlayer attacker = getPlayerAttacker(event.getSource());
        return attacker == event.getEntity() ? null : attacker;
    }

    private static ServerPlayer getPlayerAttacker(DamageSource source) {
        if (source.getEntity() instanceof ServerPlayer sp) return sp;
        var direct = source.getDirectEntity();
        if (direct instanceof net.minecraft.world.entity.projectile.Projectile p
                && p.getOwner() instanceof ServerPlayer sp) {
            return sp;
        }
        return null;
    }

    /**
     * 解析「这次伤害算谁的」—— 比 {@link #getPlayerAttacker(DamageSource)} 更宽一层：
     * 除玩家本人（近战 / 以玩家为来源的技能）与玩家发射的弹射物（箭、三叉戟、法术弹）之外，
     * 还接受玩家拥有的实体（{@link net.minecraft.world.entity.OwnableEntity} 且主人是玩家）——
     * 玩家的召唤物 / 宠物 / 坐骑攻击时，伤害来源实体是它自己，只有靠主人关系才能归到玩家头上。
     * <p>
     * 目前仅「额外打击」使用这个宽口径（它的定义是玩家造成的所有伤害）；
     * 暴击 / 吸血等属性仍走 {@code getPlayerAttacker}，以免改变既有平衡。
     */
    private static ServerPlayer getPlayerDamageOwner(DamageSource source) {
        ServerPlayer direct = getPlayerAttacker(source);
        if (direct != null) return direct;
        for (Entity candidate : new Entity[]{source.getEntity(), source.getDirectEntity()}) {
            if (candidate instanceof net.minecraft.world.entity.OwnableEntity ownable
                    && ownable.getOwner() instanceof ServerPlayer owner) {
                return owner;
            }
        }
        return null;
    }

    private static void addXpAndSync(ServerPlayer player, PlayerStats stats, long xp) {
        boolean leveledUp = stats.addExperience(xp);
        // 被动经验默认 20 tick 一次，原本每次都是「全量快照 + 两个配置包」；
        // 这里改成 tick 末合并，经验条最多晚一个 tick（50ms）刷新，肉眼无感。
        NetworkHandler.requestStatsSync(player);
        if (leveledUp) {
            player.displayClientMessage(
                    net.minecraft.network.chat.Component.translatable("message.infinitestats.level_up",
                            stats.getLevel(), stats.getAvailablePoints()),
                    true
            );
        }
    }
}
