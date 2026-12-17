package com.infinitestats.stats;

import net.minecraftforge.registries.ForgeRegistries;

import com.infinitestats.Config;
import com.infinitestats.crafting.PortableBrewingData;
import com.infinitestats.furnace.PlayerFurnaceData;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.ItemStack;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 玩家属性数据 - 使用 Map 存储以支持动态属性数量
 * 支持快速查找、批量操作和值缓存
 */
public class PlayerStats {

    // ========== 核心数据 ==========

    private long level = 1;
    private long experience = 0;
    private long availablePoints = 0;
    /**
     * 「额外授予」的点数（指令 / 任务奖励等）。
     * <p>
     * 可用点数 = 等级产出 + 额外授予 − 已分配 − 熔炉 / 工作台升级开销。
     * 必须单独记账：以前指令直接改 availablePoints，登录与升级时一旦重算就被等级公式覆盖，
     * 表现出来就是「加了点数，退出存档再进来又没了（甚至被已分配点数顶成负数）」。
     */
    private long grantedPoints = 0;
    private long lastReviveTime = 0;
    private long reviveInvulnUntilTick = 0;
    private float shieldAbsorption = 0;

    /**
     * 上一 tick 结束时的生命值快照。
     * <p>
     * 只在「致死格挡」里用到：伤害完全绕过 {@code hurt()} 管线（外部直接 {@code setHealth(0)} + {@code die()}）
     * 时，玩家的血量已经是 0，光取消死亡事件只能让他卡在 0 血，必须恢复到这一击落地前的数值。
     * 常规伤害走攻击 / 伤害事件就拦住了，用不到快照。
     */
    private float lastKnownHealth = -1;

    /**
     * 本玩家最近一次经过「标准伤害事件链」（LivingAttack / LivingHurt / LivingDamage）的 tick。
     * <p>
     * 供 {@code DefenseHandler.reconcileHealthBypass} 判断「这一 tick 的掉血是否走过事件链」：
     * 若本 tick 有标准伤害事件，掉血就由事件层负责，不做绕过补偿；否则视为第三方直接改血量。
     */
    private long lastDamageEventTick = Long.MIN_VALUE;

    /** 记录本玩家本 tick 走过标准伤害事件链。 */
    public void markDamageEventTick(long tick) {
        this.lastDamageEventTick = tick;
    }

    /** 本玩家最近一次走过标准伤害事件链的 tick（从未有过返回 Long.MIN_VALUE）。 */
    public long getLastDamageEventTick() {
        return lastDamageEventTick;
    }

    /**
     * 死亡流程是否已经被真正放行（{@code ServerPlayer.die} 走到了给客户端发死亡包那一步）。
     * <p>
     * 零血兜底必须靠它区分两种「血量为 0」：外部模组直接 {@code setHealth(0)}（人还没进死亡流程，
     * 可以拉回来），与原版死亡流程已经落地（客户端死亡界面已弹出，再拉回来就会变成
     * 「服务端角色活着、客户端已经死了」—— 怪物会继续攻击这具「尸体」）。
     * <p>
     * 不能只看 {@code Pose.DYING}：{@code ServerPlayer} 覆写了 {@code die} 且不调用 {@code super.die}，
     * 设置该姿态的代码对玩家永远不会执行。此标记不落盘，也不随之上的 {@code copyFrom} 过继。
     */
    private boolean deathStarted;

    /**
     * 闪避 / 格挡决策缓存：同一次伤害会依次经过 {@code LivingAttackEvent} / {@code LivingDamageEvent}
     * / {@code LivingDeathEvent} 多层，若每层都 roll 一次，实际触发率会变成 {@code 1-(1-p)^n}。
     * 这里按<b>攻击来源实例</b>缓存判定结果（伤害源本身，或弹射物实体 —— 两者在整条飞行 / 命中流程里
     * 是同一个对象），保证「一次攻击只判定一次」。
     * <p>
     * 取值：{@code 0} = 未闪避也未格挡，{@code 1} = 闪避，{@code 2} = 格挡。
     * <p>
     * 缓存按 tick 失效：{@code avoidDecisionTick} 变化时整表清空，避免长期持有引用。
     */
    private final Map<Object, Byte> avoidDecisions = new IdentityHashMap<>();
    private long avoidDecisionTick = Long.MIN_VALUE;
    /**
     * 本 tick 最近一次成功闪避 / 格挡（0 = 没有，1 = 闪避，2 = 格挡）。
     * <p>
     * 用于让「同 tick 已经闪避成功」的连带伤害 / 绕过事件链的直接扣血 / 致死结算也被闪避覆盖，
     * 不需要再 roll 一次。只做运行时缓存，不持久化也不同步。
     */
    private long avoidSuccessTick = Long.MIN_VALUE;
    private byte avoidSuccessResult = 0;

    /**
     * 最近一次「免死拦截 / 零血拉回」发生的 tick（玩家自身 tickCount）。
     * <p>
     * 用于识别「我方刚把角色从死亡边缘拉回来，紧接着就有人要强制重生」的场景：
     * 此时玩家还活着、死亡流程也没放行，强制重生只会制造一次假的死亡（掉物品 / 弹死亡界面）。
     * 只做运行时缓存，不持久化也不同步。
     */
    private long lastDeathGuardTick = Long.MIN_VALUE;

    /** 记录一次免死拦截 / 零血恢复。 */
    public void markDeathGuard(long tick) {
        this.lastDeathGuardTick = tick;
    }

    /** 是否刚刚（{@code maxAge} tick 内）由本模组完成过免死拦截 / 零血恢复。 */
    public boolean isRecentDeathGuard(long tick, long maxAge) {
        if (lastDeathGuardTick == Long.MIN_VALUE) return false;
        long age = tick - lastDeathGuardTick;
        return age >= 0 && age <= maxAge;
    }

    /**
     * 已经移除的属性 id。
     * 旧存档里投入这些属性的点数，在加载时全额退还到可用点数（见 {@link #deserializeNBT}），
     * 避免整合包升级后玩家凭空损失点数（属性定义删掉后 {@code StatType.fromId} 会返回 null，
     * 条目会被静默丢弃 —— 必须在这里显式退还）。
     */
    private static final Set<String> LEGACY_REMOVED_STATS = Set.of(
            // 「魔法」分类（1.9.x 移除）
            "max_mana", "mana_regen", "magic_damage", "mana_shield", "mana_steal", "mana_on_kill",
            // 弹射物暴击（1.21.0 移除：收益不明显，近战与弹射物回到同一条蓄力判定）
            "crit_projectile",
            // 修理量（1.95.0 移除：自动修理改名为「无限耐久」，纯开关，耐久恒满且不再消耗）
            "repair_amount");

    // 使用 Map 存储属性点数 - 支持动态属性发现
    // statId → points
    private final Map<String, Long> allocatedPoints = new HashMap<>();

    // 属性值缓存 - 避免重复计算
    private final Map<String, Float> valueCache = new HashMap<>();
    private boolean cacheValid = false;

    // 开关属性激活状态缓存
    private final Map<String, Boolean> toggleCache = new HashMap<>();
    private boolean toggleCacheValid = false;

    /**
     * 「功能开关」中被玩家关闭的属性 id（每个玩家独立，不是全局配置）。
     * 关闭后：属性面板不再显示该条目、无法继续加点，并且<b>整条失效</b> ——
     * 数值按 0 计（见 {@link #ensureCacheValid()}）、开关型功能的效果与指令一并停用；
     * 已投入的点数保留，重新开启即恢复。
     */
    private final Set<String> disabledStats = new HashSet<>();

    /**
     * 是否已把作者预设的「开局默认禁用」列表（{@code Config#DISABLED_STATS}）写入过本玩家。
     * 只在玩家数据首次加载时应用一次：之后作者改配置不影响已有玩家，任务奖励指令负责后续开放。
     */
    private boolean defaultDisabledApplied = false;

    // 每个玩家独立的被动经验tick计数器
    private int passiveTickCounter = 0;

    // 时间加速（加速属性）的小数累加器，避免点数较小时完全不生效
    private double timeAccelAccum = 0;

    // 冷却缩减的小数累加器：每 tick 累加缩减率，整数部分用于额外推进物品冷却计时器
    private double cooldownAccum = 0;

    // 记录本模组当前正在提供的能力（用于区分本模组 vs 其他模组给予的效果）
    private final Set<String> providedAbilities = new HashSet<>();

    // 效果过滤模式：true = 黑名单（列表中的拦截），false = 白名单（保护：列表中的效果在自然结束前不会被外力清除）
    private boolean buffUseBlacklist = true;
    // 效果 ID 黑名单（黑名单模式下拦截这些效果，如 "minecraft:poison"）
    private final Set<String> buffBlacklist = new HashSet<>();
    // 效果 ID 白名单（保护模式下的保护名单）。与黑名单各自独立，切换模式不会互相污染
    private final Set<String> buffWhitelist = new HashSet<>();

    /**
     * 保护快照：效果 ID → 最近一次观察到的实例状态与剩余时长（见 {@link ProtectedEffect}）。
     * <p>
     * 刻意<b>不参与存档</b>：效果的有效期以玩家身上那瓶药水本身为准，快照只用来区分
     * 「被外力清除」（补回）与「自然到期」（放手）。登录 / 换维度后下一 tick 会重新采样。
     */
    private final Map<String, ProtectedEffect> protectedSnapshots = new HashMap<>();

    /**
     * 保护模式的「死亡重生继承」开关（默认关）。
     * <p>
     * 开启后玩家死亡重生时保护快照一并带过去：原版死亡抹掉的效果会被按剩余时长补回，
     * 直到原本的自然结束时间；关闭时死亡即视为自然终止，重生后不再补回。
     * <p>
     * 换维度（非死亡克隆）无论开关如何都必须搬运快照，否则会白丢一次剩余时长记录。
     */
    private boolean protectAcrossDeath = false;

    // ========== 攻击附带效果（attack_effect 开关）==========

    /** 攻击命中时施加给自己的效果 ID。 */
    private final Set<String> attackEffectsSelf = new HashSet<>();
    /** 攻击命中时施加给被攻击目标的效果 ID。 */
    private final Set<String> attackEffectsTarget = new HashSet<>();
    /** 「作用于自身」表的持续时间（tick）；{@link MobEffectInstance#INFINITE_DURATION} 表示永久。 */
    private int attackEffectDurationSelf = DEFAULT_ATTACK_EFFECT_DURATION;
    /** 「作用于自身」表的等级（0 = I）。 */
    private int attackEffectAmplifierSelf = 0;
    /** 「作用于目标」表的持续时间（tick）。 */
    private int attackEffectDurationTarget = DEFAULT_ATTACK_EFFECT_DURATION;
    /** 「作用于目标」表的等级（0 = I）。 */
    private int attackEffectAmplifierTarget = 0;

    /** 攻击效果默认持续时间：10 秒。 */
    public static final int DEFAULT_ATTACK_EFFECT_DURATION = 200;
    /** 攻击效果等级上限（0 = I，9 = X）。 */
    public static final int MAX_ATTACK_EFFECT_AMPLIFIER = 9;
    /** 攻击效果持续时间上限（1 小时）；{@code -1}（无限）单独放行。 */
    public static final int MAX_ATTACK_EFFECT_DURATION = 72000;

    // 定点传送点集合：名称 → 传送点
    private final Map<String, Waypoint> waypoints = new HashMap<>();

    // 随身熔炉的持久化状态（物品 + 燃烧/冶炼进度）
    private final PlayerFurnaceData furnaceData = new PlayerFurnaceData();

    public PlayerFurnaceData getFurnaceData() {
        return furnaceData;
    }

    // 随身酿造台的持久化状态（5 格物品 + 酿造进度 + 燃料）—— 关掉界面也继续酿
    private final PortableBrewingData brewingData = new PortableBrewingData();

    public PortableBrewingData getBrewingData() {
        return brewingData;
    }

    // 随身工作台的物品倍率（基础为 1，可通过点数提升，影响每次合成的产出数量）
    private long craftingMultiplier = 1;

    /**
     * 随身工作台取出成品后是否自动补料（默认开）。
     * <p>
     * 只影响随身工作台自己；原版工作台 / 背包 2×2 的补料由 {@link #gridAutoRefill} 管。
     * 关闭后材料照常消耗，取完就空，玩家自己重新摆料。用于不想让存储网络 / 背包里的
     * 存货被自动吸进合成网格的场合。
     */
    private boolean craftingAutoRefill = true;

    /**
     * 原版工作台 3×3 与玩家背包 2×2 取出成品后是否从存储网络自动补料（默认开）。
     * <p>
     * 在无尽背包界面里切换；关掉后原版合成只消耗材料、不补，随身工作台不受影响。
     */
    private boolean gridAutoRefill = true;

    /**
     * 打开箱子这类纯存储容器时，是否自动把容器里的物品持续收进无尽背包（默认关）。
     * <p>
     * 在容器界面「存」按钮下方的开关里切换（见 {@code ClientEventHandler#onContainerScreenInit}）。
     * 只对箱子 / 木桶 / 潜影盒 / 漏斗 / 发射器生效 —— 工作台、熔炉这类带输入槽的容器
     * 自动清空会把还要用的材料一起收走，所以不参与。
     */
    private boolean containerAutoDeposit = false;

    /**
     * 是否自动吸取玩家周围的液体源方块（默认关）。
     * <p>
     * 在无尽背包界面的「液体」页切换；开启后由 {@code FluidAutoSuck} 定时扫描玩家周围，
     * 把液体源方块收进液体账本并移除方块。只吸源方块（不吸流动液体，避免凭空刷液），
     * 扫描半径由配置 {@code ItemBag.itemBagFluidAutoSuckRadius} 控制。
     */
    private boolean fluidAutoSuck = false;

    // 收藏的属性 ID 集合
    private final Set<String> favorites = new HashSet<>();

    // ========== 存储优先级（按功能分作用域） ==========

    /** 作用域：自动入库 —— 背包物品写入存储网络时的顺序 */
    public static final String SCOPE_AUTO_DEPOSIT = "auto_deposit";
    /** 作用域：随身工作台 —— 取料 / 补料 / 退回材料 / 成品入库 */
    public static final String SCOPE_CRAFTING = "crafting";
    /** 作用域：随身熔炉 —— 抽矿物 / 抽燃料 / 成品入库 */
    public static final String SCOPE_FURNACE = "furnace";
    /** 作用域：成品仓 —— 出库到存储网络 */
    public static final String SCOPE_PRODUCT_BUFFER = "product_buffer";

    /** 全部作用域（用于校验与界面枚举） */
    public static final List<String> NETWORK_SCOPES =
            List.of(SCOPE_AUTO_DEPOSIT, SCOPE_CRAFTING, SCOPE_FURNACE, SCOPE_PRODUCT_BUFFER);

    /**
     * 各功能的存储优先级：作用域 → 存储键顺序（RS / AE2 / TOMS / BACKPACK / BD，靠前者优先）。
     * <p>
     * 某作用域不存在（或列表为空）表示**沿用配置** {@code NetworkPriority.networkPriority}
     * 的默认顺序 —— 所以各功能默认行为与旧版本完全一致，只有玩家主动调整过的那个功能才会不同。
     */
    private final Map<String, List<String>> networkPriorities = new HashMap<>();

    /**
     * 自动入库的过滤模式：true = 白名单（只入库列表中的物品），false = 黑名单（列表中的物品不入库）。
     */
    private boolean autoDepositUseWhitelist = false;

    /** 自动入库黑名单：物品 ID（如 {@code minecraft:diamond}）。 */
    private final Set<String> autoDepositBlacklist = new HashSet<>();

    /** 自动入库白名单。与黑名单各自独立，切换模式不会互相污染。 */
    private final Set<String> autoDepositWhitelist = new HashSet<>();

    /**
     * 连锁挖掘的个人设置（匹配方式、上限、代价、名单等）。
     * 随玩家数据存档并同步到客户端，游戏内通过「连锁设置」面板修改。
     */
    private VeinMinerConfig veinMinerConfig = new VeinMinerConfig();

    /**
     * 矿透的个人设置（扫描半径、上限、矿物种类筛选）。
     * 与连锁设置同路：随玩家数据存档并同步到客户端，游戏内通过「矿透设置」面板修改。
     */
    private OreVisionConfig oreVisionConfig = new OreVisionConfig();

    /**
     * 死亡不掉落（keep_inventory）的暂存物品。
     * <p>
     * 死亡瞬间把主背包 / 盔甲 / 副手清空并暂存在这里，重生时（{@code PlayerEvent.Clone}）
     * 原样归还，从而绕过原版「未开启 keepInventory 游戏规则就掉落全部物品」的行为。
     * 顺序固定为：36 格主背包 → 4 格盔甲 → 1 格副手。
     */
    private final List<ItemStack> pendingKeptInventory = new ArrayList<>();

    /**
     * 死亡不掉落（keep_inventory）暂存的 Curios 饰品。
     * <p>
     * 饰品栏不在原版 {@code Inventory} 里，也不受 keepInventory 游戏规则保护，所以和背包一样
     * 在死亡瞬间抓走清空（{@link com.infinitestats.compat.CuriosBridge#takeAll}），重生后放回
     * （{@link com.infinitestats.compat.CuriosBridge#restore}）。
     * 每条记录形如 {@code {slot: 槽位ID, index: 槽位下标, stack: 物品}}，可直接落盘。
     */
    private final List<CompoundTag> pendingKeptCurios = new ArrayList<>();

    /** 某作用域的原始优先级（空列表 = 未自定义，沿用配置）。 */
    public List<String> getNetworkPriority(String scope) {
        List<String> list = networkPriorities.get(scope);
        return list == null ? List.of() : Collections.unmodifiableList(list);
    }

    /** 某作用域生效的优先级：玩家自定义优先，未设置时回退到配置的默认顺序。 */
    public List<String> getEffectiveNetworkPriority(String scope) {
        List<String> list = networkPriorities.get(scope);
        if (list != null && !list.isEmpty()) return new ArrayList<>(list);
        List<? extends String> cfg = Config.NETWORK_PRIORITY.get();
        return cfg == null ? new ArrayList<>() : new ArrayList<>(cfg);
    }

    /** 设置某作用域的优先级；传空列表表示恢复成配置默认。 */
    public void setNetworkPriority(String scope, List<String> order) {
        if (scope == null || !NETWORK_SCOPES.contains(scope)) return;
        if (order == null || order.isEmpty()) {
            networkPriorities.remove(scope);
            return;
        }
        networkPriorities.put(scope, new ArrayList<>(order));
    }

    /** 便捷入口：自动入库生效的存储优先级。 */
    public List<String> getEffectiveAutoDepositPriority() {
        return getEffectiveNetworkPriority(SCOPE_AUTO_DEPOSIT);
    }

    // ========== 自动入库过滤（白 / 黑名单） ==========

    public boolean isAutoDepositUseWhitelist() {
        return autoDepositUseWhitelist;
    }

    /** 只切换模式，不动任何名单（界面切换模式时调用）。 */
    public void setAutoDepositUseWhitelist(boolean useWhitelist) {
        this.autoDepositUseWhitelist = useWhitelist;
    }

    /** 当前模式生效的名单。 */
    public Set<String> getAutoDepositFilterList() {
        return Collections.unmodifiableSet(autoDepositActiveList());
    }

    /** 是否设置了过滤条目（为空时无论白/黑名单都不做限制）。 */
    public boolean hasAutoDepositFilter() {
        return !autoDepositActiveList().isEmpty();
    }

    public void addAutoDepositFilter(String itemId) {
        if (itemId != null && !itemId.isEmpty()) autoDepositActiveList().add(itemId);
    }

    public void removeAutoDepositFilter(String itemId) {
        autoDepositActiveList().remove(itemId);
    }

    public void clearAutoDepositFilters() {
        autoDepositActiveList().clear();
    }

    /**
     * 设置当前模式的过滤列表（从网络同步 / 界面提交时调用）。
     * <p>
     * 只覆盖当前模式对应的那一份名单，另一份（黑或白）保持原样，
     * 所以「黑名单选完切到白名单」不会再看到黑名单的条目。
     */
    public void setAutoDepositFilterList(Set<String> list, boolean useWhitelist) {
        this.autoDepositUseWhitelist = useWhitelist;
        Set<String> target = autoDepositActiveList();
        target.clear();
        if (list != null) target.addAll(list);
    }

    /** 当前模式生效的名单（内部可变引用，仅本类使用）。 */
    private Set<String> autoDepositActiveList() {
        return autoDepositUseWhitelist ? autoDepositWhitelist : autoDepositBlacklist;
    }

    /**
     * 判断某个物品是否允许自动入库。
     * <p>
     * 列表为空时视为「不做限制」——白名单为空若理解为「什么都不入库」，
     * 玩家一旦清空列表就会完全失去自动入库能力，容易误操作；这里统一按放行处理。
     * 白名单：只允许列表内的物品；黑名单：不允许列表内的物品。
     */
    public boolean allowsAutoDeposit(String itemId) {
        if (itemId == null) return true;
        Set<String> list = autoDepositActiveList();
        if (list.isEmpty()) return true;
        return autoDepositUseWhitelist == list.contains(itemId);
    }

    // ========== 连锁挖掘设置 ==========

    /** 连锁挖掘的个人设置（永不为 null）。界面直接读写这个对象，提交时整份覆盖。 */
    public VeinMinerConfig getVeinMinerConfig() {
        return veinMinerConfig;
    }

    /** 整份替换连锁设置（网络同步 / 界面提交时调用）；传入 null 视为恢复默认。 */
    public void setVeinMinerConfig(VeinMinerConfig config) {
        if (config == null) {
            veinMinerConfig = new VeinMinerConfig();
        } else {
            config.sanitize();
            veinMinerConfig = config;
        }
    }

    // ========== 矿透设置 ==========

    /** 矿透的个人设置（永不为 null）。界面直接读写这个对象，提交时整份覆盖。 */
    public OreVisionConfig getOreVisionConfig() {
        return oreVisionConfig;
    }

    /** 整份替换矿透设置（网络同步 / 界面提交时调用）；传入 null 视为恢复默认。 */
    public void setOreVisionConfig(OreVisionConfig config) {
        if (config == null) {
            oreVisionConfig = new OreVisionConfig();
        } else {
            config.sanitize();
            oreVisionConfig = config;
        }
    }

    // ========== 死亡不掉落暂存 ==========

    public boolean hasPendingKeptInventory() {
        return !pendingKeptInventory.isEmpty();
    }

    public void setPendingKeptInventory(List<ItemStack> items) {
        pendingKeptInventory.clear();
        if (items == null) return;
        for (ItemStack stack : items) {
            pendingKeptInventory.add(stack == null ? ItemStack.EMPTY : stack.copy());
        }
    }

    /** 取出并清空暂存物品（重生归还时调用，避免重复归还）。 */
    public List<ItemStack> takePendingKeptInventory() {
        List<ItemStack> out = new ArrayList<>(pendingKeptInventory);
        pendingKeptInventory.clear();
        return out;
    }

    /** 暂存的 Curios 饰品是否为空。 */
    public boolean hasPendingKeptCurios() {
        return !pendingKeptCurios.isEmpty();
    }

    public void setPendingKeptCurios(List<CompoundTag> entries) {
        pendingKeptCurios.clear();
        if (entries == null) return;
        for (CompoundTag tag : entries) {
            if (tag != null) pendingKeptCurios.add(tag.copy());
        }
    }

    /** 取出并清空暂存的饰品（重生归还时调用，避免重复归还）。 */
    public List<CompoundTag> takePendingKeptCurios() {
        List<CompoundTag> out = new ArrayList<>(pendingKeptCurios);
        pendingKeptCurios.clear();
        return out;
    }

    public long getCraftingMultiplier() {
        return Math.max(1, craftingMultiplier);
    }

    public void setCraftingMultiplier(long value) {
        this.craftingMultiplier = Math.max(1, value);
    }

    /** 取出成品后是否自动补料（随身工作台自己的开关）。 */
    public boolean isCraftingAutoRefillEnabled() {
        return craftingAutoRefill;
    }

    public void setCraftingAutoRefillEnabled(boolean enabled) {
        this.craftingAutoRefill = enabled;
    }

    /** 原版工作台 / 背包 2×2 取出成品后是否从存储网络自动补料。 */
    public boolean isGridAutoRefillEnabled() {
        return gridAutoRefill;
    }

    public void setGridAutoRefillEnabled(boolean enabled) {
        this.gridAutoRefill = enabled;
    }

    /** 打开容器时是否自动把容器里的物品收进无尽背包。 */
    public boolean isContainerAutoDepositEnabled() {
        return containerAutoDeposit;
    }

    public void setContainerAutoDepositEnabled(boolean enabled) {
        this.containerAutoDeposit = enabled;
    }

    /** 是否自动吸取玩家周围的液体源方块。 */
    public boolean isFluidAutoSuckEnabled() {
        return fluidAutoSuck;
    }

    public void setFluidAutoSuckEnabled(boolean enabled) {
        this.fluidAutoSuck = enabled;
    }

    // ========== 收藏 ==========

    public boolean isFavorite(String statId) {
        return favorites.contains(statId);
    }

    public void toggleFavorite(String statId) {
        if (favorites.contains(statId)) favorites.remove(statId);
        else favorites.add(statId);
    }

    public Set<String> getFavorites() {
        return Collections.unmodifiableSet(favorites);
    }

    // ========== 构造器 ==========

    public PlayerStats() {
    }

    // ========== 等级与经验 ==========

    public long getLevel() {
        return level;
    }

    public long getExperience() {
        return experience;
    }

    public long getAvailablePoints() {
        return availablePoints;
    }

    /** 「额外授予」的点数（指令 / 任务奖励），升级与登录重算时会一并计入。 */
    public long getGrantedPoints() {
        return grantedPoints;
    }

    /**
     * 把可用点数设为指定值（负数按 0 处理）。
     * <p>
     * 差额会记进「额外授予」，因此不只在当前生效，之后升级 / 登录重算也不会被抹掉。
     */
    public void setAvailablePoints(long value) {
        this.availablePoints = Math.max(0L, value);
        syncGrantedToAvailable();
    }

    /** 在当前可用点数上增减（差记入「额外授予」，重算后依然有效）。 */
    public void addAvailablePoints(long delta) {
        if (delta == 0L) return;
        long target;
        try {
            target = Math.addExact(availablePoints, delta);
        } catch (ArithmeticException overflow) {
            target = delta > 0L ? Long.MAX_VALUE : 0L;
        }
        setAvailablePoints(target);
    }

    /** 旧存档里可能存着历史 bug 造成的负数点数，读档 / 登录时夹回 0。 */
    public void sanitizeAvailablePoints() {
        if (availablePoints < 0L) {
            setAvailablePoints(0L);
        }
    }

    public long getXpForNextLevel() {
        return (long) Config.BASE_XP_PER_LEVEL.get() + (level - 1) * (long) Config.XP_PER_LEVEL_INCREMENT.get();
    }

    /**
     * 添加经验值，自动升级
     * <p>
     * <b>等级不设上限</b>（这是本模组的核心设定）：经验一直累积、等级一直上涨。
     * 每级所需经验 = {@code baseXpPerLevel + (等级-1) * xpPerLevelIncrement}，随等级线性增长，
     * 撑到 {@code long} 溢出所需的经验量远超可获得的量级，因此不需要额外封顶。
     *
     * @return 是否升级了
     */
    public boolean addExperience(long amount) {
        if (amount <= 0) return false;

        experience += amount;
        boolean leveledUp = false;

        while (experience >= getXpForNextLevel()) {
            experience -= getXpForNextLevel();
            level++;
            leveledUp = true;
        }

        // 升级后重新计算可用点数，避免与已分配点数产生漂移
        if (leveledUp) {
            recalculateAvailablePoints();
        }

        return leveledUp;
    }

    /**
     * 根据等级和已分配点数重新计算可用点数
     * 正常游戏过程中不会为负，因为 addPoints / removePoints 都已禁止透支
     */
    public void recalculateAvailablePoints() {
        this.availablePoints = getBaseEarnedPoints() + grantedPoints - getSpentPoints();
    }

    /** 等级带来的点数产出（不含「额外授予」）。 */
    private long getBaseEarnedPoints() {
        long gainedLevels = Math.max(0L, level - 1L);
        return gainedLevels * (long) Config.POINTS_PER_LEVEL.get();
    }

    /** 已消耗的点数：已分配属性 + 随身熔炉加速 / 随身工作台倍率的升级开销。 */
    private long getSpentPoints() {
        long upgrades = (long) furnaceData.getSpeedLevel() * Config.FURNACE_SPEED_COST.get()
                + (getCraftingMultiplier() - 1L) * Config.CRAFTING_MULTIPLIER_COST.get();
        return getTotalAllocatedPoints() + upgrades;
    }

    /**
     * 反推「额外授予」，使重算结果与当前可用点数一致。
     * 用于只有 availablePoints 的入口：旧存档读档、快照恢复、以及指令写入。
     */
    private void syncGrantedToAvailable() {
        grantedPoints = availablePoints + getSpentPoints() - getBaseEarnedPoints();
    }

    // ========== 复活 ==========

    public long getLastReviveTime() {
        return lastReviveTime;
    }

    public void setLastReviveTime(long time) {
        this.lastReviveTime = time;
    }

    /** 复活无敌窗口：当前游戏时间 < 该值时，玩家免疫一切伤害。 */
    public long getReviveInvulnUntilTick() {
        return reviveInvulnUntilTick;
    }

    public void setReviveInvulnUntilTick(long tick) {
        this.reviveInvulnUntilTick = tick;
    }

    public float getShieldAbsorption() {
        return shieldAbsorption;
    }

    public void setShieldAbsorption(float value) {
        shieldAbsorption = Math.max(0, value);
    }

    // ========== 格挡 ==========

    /** 最后一个 tick 结束时的血量；负值表示尚未采样。 */
    public float getLastKnownHealth() {
        return lastKnownHealth;
    }

    public void setLastKnownHealth(float value) {
        lastKnownHealth = value;
    }

    /** 原版死亡流程是否已经开始（{@code ServerPlayer.die} 已放行到发包阶段）。 */
    public boolean isDeathStarted() {
        return deathStarted;
    }

    /** 标记死亡流程已放行，零血兜底从此不再接管这个实体。 */
    public void markDeathStarted() {
        deathStarted = true;
    }

    /** 清除死亡标记（复活 / 重生 / 血量已恢复正数）。 */
    public void clearDeathStarted() {
        deathStarted = false;
    }

    /**
     * 查询某次攻击在本 tick 是否已经判定过闪避 / 格挡。
     *
     * @return {@code null} = 还没判过（需要 roll）；否则是上一次的判定结果
     */
    public Byte getAvoidDecision(Object source, long tick) {
        syncAvoidDecisionTick(tick);
        return avoidDecisions.get(source);
    }

    /** 记录某次攻击在本 tick 的判定结果（0 = 无，1 = 闪避，2 = 格挡）。 */
    public void putAvoidDecision(Object source, long tick, byte result) {
        syncAvoidDecisionTick(tick);
        avoidDecisions.put(source, result);
        if (result != 0) {
            avoidSuccessTick = tick;
            avoidSuccessResult = result;
        }
    }

    /** 本 tick 是否已经成功闪避 / 格挡过（0 = 没有，1 = 闪避，2 = 格挡）。 */
    public byte getAvoidSuccess(long tick) {
        return avoidSuccessTick == tick ? avoidSuccessResult : 0;
    }

    private void syncAvoidDecisionTick(long tick) {
        if (avoidDecisionTick != tick) {
            avoidDecisions.clear();
            avoidDecisionTick = tick;
        }
    }

    // ========== 被动经验计数器 ==========

    public int getPassiveTickCounter() {
        return passiveTickCounter;
    }

    public void setPassiveTickCounter(int count) {
        this.passiveTickCounter = count;
    }

    public void incrementPassiveTickCounter() {
        this.passiveTickCounter++;
    }

    public void resetPassiveTickCounter() {
        this.passiveTickCounter = 0;
    }

    // ========== 时间加速累加器 ==========

    public double getTimeAccelAccum() {
        return timeAccelAccum;
    }

    public void setTimeAccelAccum(double value) {
        this.timeAccelAccum = value;
    }

    // ========== 冷却缩减累加器 ==========

    public double getCooldownAccum() {
        return cooldownAccum;
    }

    public void setCooldownAccum(double value) {
        this.cooldownAccum = value;
    }

    // ========== 能力提供追踪 ==========

    /**
     * 检查本模组是否当前正在提供某个能力
     */
    public boolean isProviding(String abilityId) {
        return providedAbilities.contains(abilityId);
    }

    /**
     * 设置本模组是否正在提供某个能力
     */
    public void setProviding(String abilityId, boolean providing) {
        if (providing) {
            providedAbilities.add(abilityId);
        } else {
            providedAbilities.remove(abilityId);
        }
    }

    /**
     * 清除所有能力提供记录（重置属性点时调用）
     */
    public void clearAllProvided() {
        providedAbilities.clear();
    }

    // ========== Buff 过滤系统 ==========

    /**
     * 获取过滤模式：true=黑名单（列表中的拦截），false=白名单（保护名单）
     */
    public boolean isBuffUseBlacklist() {
        return buffUseBlacklist;
    }

    /**
     * 设置过滤模式。
     * <p>
     * 切到黑名单 = 退出保护模式，保护快照立即作废（否则切回来时会凭空补回早已消失的效果）。
     */
    public void setBuffUseBlacklist(boolean blacklist) {
        if (blacklist && !this.buffUseBlacklist) {
            protectedSnapshots.clear();
        }
        this.buffUseBlacklist = blacklist;
    }

    /**
     * 获取当前模式生效的过滤列表（不可变副本）：
     * 黑名单模式是「要拦截的效果」，白名单模式是「要保护的效果」。
     */
    public Set<String> getBuffFilterList() {
        return Collections.unmodifiableSet(buffActiveList());
    }

    /**
     * 添加效果到当前模式的过滤列表
     */
    public void addBuffFilter(String effectId) {
        buffActiveList().add(effectId);
    }

    /**
     * 从当前模式的过滤列表移除效果
     */
    public void removeBuffFilter(String effectId) {
        buffActiveList().remove(effectId);
    }

    /**
     * 清空当前模式的过滤列表
     */
    public void clearBuffFilters() {
        buffActiveList().clear();
        if (!buffUseBlacklist) protectedSnapshots.clear();
    }

    /**
     * 设置当前模式的过滤列表（从网络同步 / 界面提交时调用）。
     * <p>
     * 只覆盖当前模式对应的那一份名单，另一份保持原样 ——
     * 黑名单切到白名单后不会再把黑名单的条目当成白名单条目。
     */
    public void setBuffFilterList(Set<String> list, boolean useBlacklist) {
        this.buffUseBlacklist = useBlacklist;
        Set<String> target = buffActiveList();
        target.clear();
        if (list != null) target.addAll(list);
        if (!buffUseBlacklist) {
            // 被取消保护的条目立即停止保护（通配 / 标签同样按匹配结果判定），不必等 tick 逻辑回头清理
            protectedSnapshots.keySet().removeIf(id -> !isProtectedEffect(id));
        }
    }

    /** 当前模式生效的名单（内部可变引用，仅本类使用）。 */
    private Set<String> buffActiveList() {
        return buffUseBlacklist ? buffBlacklist : buffWhitelist;
    }

    /**
     * 检查某个效果是否应该被拦截。
     * <p>
     * 只有黑名单模式会拦截；白名单模式是「保护」语义，走 {@link #isProtectedEffect(String)}。
     *
     * @return true = 应该拦截
     */
    public boolean shouldBlockEffect(String effectId) {
        if (!buffUseBlacklist) {
            // 白名单（保护）模式：不拦截任何效果
            return false;
        }
        // 黑名单模式：名单中的就是要拦截的；空列表 = 没有要拦截的 = 全放行
        return matchesAnyEntry(buffBlacklist, effectId);
    }

    // ========== 名单条目匹配（ID / 通配 / 标签） ==========

    /** {@code #标签} 条目的 {@link TagKey} 解析缓存（标签在一次游戏运行内不会变）。 */
    private static final Map<String, TagKey<MobEffect>> EFFECT_TAG_CACHE = new ConcurrentHashMap<>();

    /**
     * 单个名单条目是否命中某个效果。
     * <p>
     * 条目写法（黑名单 / 白名单通用）：
     * <ul>
     *   <li>{@code minecraft:poison} —— 单个效果 ID，精确匹配；</li>
     *   <li>{@code somemod:*} —— 该命名空间（整个模组）的所有效果；</li>
     *   <li>{@code *} —— 所有效果（慎用：会连正面 Buff 一起处理）；</li>
     *   <li>{@code #forge:effect_tag} —— 效果标签归属，如 {@code #forge:boss_effects}。</li>
     * </ul>
     *
     * @param pattern  名单条目（调用方需已规范化：小写、带命名空间）
     * @param effectId 效果 ID（形如 {@code minecraft:poison}）
     */
    public static boolean matchesFilterEntry(String pattern, String effectId) {
        if (pattern == null || effectId == null || pattern.isEmpty()) return false;
        if (pattern.equals(effectId)) return true;

        if (pattern.startsWith("#")) {
            return matchesEffectTag(pattern, effectId);
        }
        if (pattern.equals("*")) {
            return true;
        }
        if (pattern.endsWith(":*")) {
            int colon = effectId.indexOf(':');
            return colon > 0 && effectId.regionMatches(0, pattern, 0, pattern.length() - 2)
                    && colon == pattern.length() - 2;
        }
        return false;
    }

    /** 名单里是否存在命中该效果的条目（先走精确匹配的快速路径）。 */
    private static boolean matchesAnyEntry(Set<String> patterns, String effectId) {
        if (patterns.isEmpty() || effectId == null) return false;
        if (patterns.contains(effectId)) return true;

        for (String pattern : patterns) {
            if (pattern == null || pattern.equals(effectId)) continue;
            // 只有通配 / 标签才需要慢路径
            if (pattern.equals("*") || pattern.startsWith("#") || pattern.endsWith(":*")) {
                if (matchesFilterEntry(pattern, effectId)) return true;
            }
        }
        return false;
    }

    /** {@code #标签} 归属判定（标签不存在时恒为 false）。 */
    private static boolean matchesEffectTag(String pattern, String effectId) {
        TagKey<MobEffect> tag = EFFECT_TAG_CACHE.computeIfAbsent(pattern, key -> {
            ResourceLocation tagId = ResourceLocation.tryParse(key.substring(1));
            return tagId == null ? null : TagKey.create(Registries.MOB_EFFECT, tagId);
        });
        if (tag == null) return false;

        ResourceLocation effectRl = ResourceLocation.tryParse(effectId);
        if (effectRl == null) return false;
        return ForgeRegistries.MOB_EFFECTS
                .getHolder(ResourceKey.create(Registries.MOB_EFFECT, effectRl))
                .map(holder -> holder.is(tag))
                .orElse(false);
    }

    // ========== 白名单「保护」模式 ==========

    /**
     * 白名单模式即「保护」模式：名单中的效果在<b>自然结束前不会被任何外力清除</b> ——
     * 本模组自己的清理（自动复活、夜视 / 隐身等 toggle 收尾）、其它模组、牛奶桶、
     * {@code /effect clear} 都算外力。
     * <p>
     * 与黑名单的「拦截」互斥：同一玩家同一时刻只会处于其中一种模式。
     */
    public boolean isProtectionMode() {
        return !buffUseBlacklist;
    }

    /** 该效果当前是否受保护（仅白名单 / 保护模式生效，条目同样支持通配与标签）。 */
    public boolean isProtectedEffect(String effectId) {
        return !buffUseBlacklist && matchesAnyEntry(buffWhitelist, effectId);
    }

    /** 保护名单是否非空（供每 tick 的维护逻辑做零开销短路）。 */
    public boolean hasProtectedEffects() {
        return !buffUseBlacklist && !buffWhitelist.isEmpty();
    }

    /** 黑名单模式且名单非空（同上，给每 tick 的拦截清扫做短路用）。 */
    public boolean hasBlockingEffects() {
        return buffUseBlacklist && !buffBlacklist.isEmpty();
    }

    /** 保护快照表：由保护逻辑每 tick 采样 / 补回，见 {@link ProtectedEffect}。 */
    public Map<String, ProtectedEffect> getProtectedSnapshots() {
        return protectedSnapshots;
    }

    /** 死亡重生是否继承保护（仅白名单 / 保护模式有意义）。 */
    public boolean isProtectAcrossDeath() {
        return protectAcrossDeath;
    }

    /** 设置死亡重生是否继承保护。 */
    public void setProtectAcrossDeath(boolean inherit) {
        this.protectAcrossDeath = inherit;
    }

    // ========== 攻击附带效果 ==========

    /** 命中时施加给自己的效果 ID（只读）。 */
    public Set<String> getAttackEffectsSelf() {
        return Collections.unmodifiableSet(attackEffectsSelf);
    }

    /** 命中时施加给被攻击目标的效果 ID（只读）。 */
    public Set<String> getAttackEffectsTarget() {
        return Collections.unmodifiableSet(attackEffectsTarget);
    }

    /** 两张表是否有任意一项（供每次命中做零开销短路）。 */
    public boolean hasAttackEffects() {
        return !attackEffectsSelf.isEmpty() || !attackEffectsTarget.isEmpty();
    }

    public void addAttackEffect(String effectId, boolean toSelf) {
        String id = normalizeAttackEffectId(effectId);
        if (id == null) return;
        Set<String> table = toSelf ? attackEffectsSelf : attackEffectsTarget;
        if (table.size() < 256) table.add(id);
    }

    public void removeAttackEffect(String effectId, boolean toSelf) {
        String id = normalizeAttackEffectId(effectId);
        if (id == null) return;
        (toSelf ? attackEffectsSelf : attackEffectsTarget).remove(id);
    }

    /** 清空两张表。 */
    public void clearAttackEffects() {
        attackEffectsSelf.clear();
        attackEffectsTarget.clear();
    }

    /** 覆盖「作用于自身」整份列表（网络同步 / 界面提交时调用）。 */
    public void setAttackEffectsSelf(Set<String> ids) {
        replaceAttackEffects(attackEffectsSelf, ids);
    }

    /** 覆盖「作用于目标」整份列表（网络同步 / 界面提交时调用）。 */
    public void setAttackEffectsTarget(Set<String> ids) {
        replaceAttackEffects(attackEffectsTarget, ids);
    }

    private static void replaceAttackEffects(Set<String> table, Set<String> ids) {
        Set<String> input = ids == null ? Collections.emptySet() : new HashSet<>(ids);
        table.clear();
        for (String raw : input) {
            String id = normalizeAttackEffectId(raw);
            if (id != null) table.add(id);
            if (table.size() >= 256) break;
        }
    }

    /** 只接受具体效果 ID（不接受 {@code *} / {@code ns:*} / {@code #tag}：一次命中施加整模组效果没有意义）。 */
    private static String normalizeAttackEffectId(String raw) {
        if (raw == null) return null;
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty() || value.equals("*") || value.startsWith("#") || value.endsWith(":*")) return null;
        return ResourceLocation.tryParse(value) == null ? null : value;
    }

    /** 某张表的持续时间（tick）；{@link MobEffectInstance#INFINITE_DURATION} = 永久。 */
    public int getAttackEffectDuration(boolean toSelf) {
        return toSelf ? attackEffectDurationSelf : attackEffectDurationTarget;
    }

    /** 设置某张表的持续时间：负值一律视为永久（{@code -1}），其余夹在 1 tick ~ 1 小时之间。 */
    public void setAttackEffectDuration(boolean toSelf, int ticks) {
        int value = ticks < 0
                ? net.minecraft.world.effect.MobEffectInstance.INFINITE_DURATION
                : Math.max(1, Math.min(MAX_ATTACK_EFFECT_DURATION, ticks));
        if (toSelf) {
            attackEffectDurationSelf = value;
        } else {
            attackEffectDurationTarget = value;
        }
    }

    /** 某张表的效果等级（0 = I）。 */
    public int getAttackEffectAmplifier(boolean toSelf) {
        return toSelf ? attackEffectAmplifierSelf : attackEffectAmplifierTarget;
    }

    public void setAttackEffectAmplifier(boolean toSelf, int amplifier) {
        int value = Math.max(0, Math.min(MAX_ATTACK_EFFECT_AMPLIFIER, amplifier));
        if (toSelf) {
            attackEffectAmplifierSelf = value;
        } else {
            attackEffectAmplifierTarget = value;
        }
    }

    /**
     * 玩家实体克隆时搬运保护快照。
     * <p>
     * 换维度（{@code wasDeath == false}）必须搬：效果本身跟着玩家走，不搬等于白丢一次剩余时长记录。
     * 死亡重生则看 {@link #isProtectAcrossDeath()}：关闭时死亡就是自然终止，重生后不再补回。
     *
     * @param other   克隆前的老数据（需已 {@code copyFrom}，开关与名单以本对象为准）
     * @param wasDeath 是否死亡克隆
     */
    public void inheritProtection(PlayerStats other, boolean wasDeath) {
        protectedSnapshots.clear();
        if (other == null || (wasDeath && !protectAcrossDeath)) return;
        for (Map.Entry<String, ProtectedEffect> entry : other.protectedSnapshots.entrySet()) {
            protectedSnapshots.put(entry.getKey(), entry.getValue().copy());
        }
    }

    /**
     * 保护中的效果快照。
     * <p>
     * 每 tick 只要该效果还在身上就刷新一次（记录等级 / 粒子 / 剩余时长）；
     * 一旦消失，按剩余时长逐 tick 递减并补回 —— 递减到 0 说明是<b>自然结束</b>，
     * 撤销保护、不再补回。无限时长（{@code -1}）视为永不自然结束。
     */
    public static final class ProtectedEffect {

        private int amplifier;
        private boolean ambient;
        private boolean visible;
        private boolean showIcon;
        private boolean infinite;
        private int remaining;

        /** 用玩家身上当前的实例刷新快照。 */
        public void capture(MobEffectInstance instance) {
            this.amplifier = instance.getAmplifier();
            this.ambient = instance.isAmbient();
            this.visible = instance.isVisible();
            this.showIcon = instance.showIcon();
            int duration = instance.getDuration();
            this.infinite = duration == MobEffectInstance.INFINITE_DURATION;
            this.remaining = duration;
        }

        /**
         * 效果已从玩家身上消失时调用：按 tick 递减剩余时长。
         *
         * @return {@code true} = 还没到自然结束时间（应当补回）；{@code false} = 已自然结束
         */
        public boolean tickDown() {
            if (infinite) return true;
            remaining--;
            return remaining > 0;
        }

        /** 补回时使用的剩余时长（无限时长原样返回 {@code -1}）。 */
        public int reapplyDuration() {
            return infinite ? MobEffectInstance.INFINITE_DURATION : Math.max(1, remaining);
        }

        /** 按快照重建一个效果实例。 */
        public MobEffectInstance toInstance(MobEffect effect) {
            return new MobEffectInstance(effect, reapplyDuration(), amplifier, ambient, visible, showIcon);
        }

        /** 复制一份（跨实体搬运 / 死亡重生继承用）。 */
        public ProtectedEffect copy() {
            ProtectedEffect copy = new ProtectedEffect();
            copy.amplifier = amplifier;
            copy.ambient = ambient;
            copy.visible = visible;
            copy.showIcon = showIcon;
            copy.infinite = infinite;
            copy.remaining = remaining;
            return copy;
        }
    }

    /** 把 ID 集合写成 NBT 列表（元素形如 {@code { id: "..." }}）。 */
    private static ListTag toIdList(Set<String> ids) {
        ListTag list = new ListTag();
        for (String id : ids) {
            CompoundTag tag = new CompoundTag();
            tag.putString("id", id);
            list.add(tag);
        }
        return list;
    }

    /** 从 NBT 列表读取 ID 集合（自动跳过空 id）。 */
    private static void readIds(CompoundTag parent, String key, Set<String> target) {
        if (!parent.contains(key)) return;
        ListTag list = parent.getList(key, Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            String id = list.getCompound(i).getString("id");
            if (!id.isEmpty()) target.add(id);
        }
    }

    // ========== 属性点数 ==========

    /**
     * 获取属性点数
     */
    public long getStatLevel(StatType stat) {
        if (stat == null) return 0L;
        return allocatedPoints.getOrDefault(stat.getId(), 0L);
    }

    /**
     * 通过ID获取属性点数
     */
    public long getStatLevel(String statId) {
        return allocatedPoints.getOrDefault(statId, 0L);
    }

    /**
     * 有效属性点数：被「功能开关」关闭时按 0 计（投入的点数仍然保留，重新开启即恢复）。
     * 效果类代码若需要按「等级」而非「数值」计算，请用这个而不是 {@link #getStatLevel(String)}。
     */
    public long getEffectiveStatLevel(String statId) {
        return isStatInactive(statId) ? 0L : getStatLevel(statId);
    }

    /**
     * 获取属性值 - 使用缓存
     */
    public float getStatValue(StatType stat) {
        if (stat == null) return 0f;
        ensureCacheValid();
        return valueCache.getOrDefault(stat.getId(), 0f);
    }

    /**
     * 通过ID获取属性值
     */
    public float getStatValue(String statId) {
        ensureCacheValid();
        return valueCache.getOrDefault(statId, 0f);
    }

    /**
     * 检查开关属性是否激活。
     * <p>
     * 被「功能开关」关闭的属性一律视为未激活：这样效果、指令、GUI 入口都会自动停用，
     * 无需在每个使用点重复判断。
     */
    public boolean isToggleActive(String statId) {
        if (isStatInactive(statId)) return false;
        ensureToggleCacheValid();
        return toggleCache.getOrDefault(statId, false);
    }

    // ========== 功能开关（每个玩家独立） ==========

    /**
     * 该属性是否已被玩家在「功能开关」中关闭（<b>面板层面</b>：不显示、不能加点）。
     * 与执行模式无关 —— 三种模式下面板都不显示它。
     */
    public boolean isStatDisabled(String statId) {
        return statId != null && disabledStats.contains(statId);
    }

    /**
     * 该属性是否**整条失效**（数值按 0 计、开关型功能的效果与指令停用）。
     * 「只隐藏」（{@link FeatureDisableMode#HIDDEN_ONLY}）模式下恒为 {@code false}。
     * <p>
     * 模式来自整合包配置（{@code GUI.featureDisableMode}），不是玩家个人设置。
     */
    public boolean isStatInactive(String statId) {
        return statId != null && FeatureDisableMode.current().isInactive()
                && disabledStats.contains(statId);
    }

    /**
     * 设置某个属性的开关状态（true = 关闭）。
     * 在 {@link FeatureDisableMode#INACTIVE_REFUND_POINTS} 模式下，关闭会同时返还该属性已投入的点数。
     */
    public void setStatDisabled(String statId, boolean disabled) {
        if (statId == null) return;
        if (disabled) {
            if (!disabledStats.add(statId)) return;
        } else if (!disabledStats.remove(statId)) {
            return;
        }
        if (disabled && FeatureDisableMode.current().isRefund()) refundAllocatedPoints(statId);
        invalidateCache();
    }

    /** 批量设置（用于「全部关闭 / 全部开启」）。 */
    public void setStatsDisabled(Collection<String> statIds, boolean disabled) {
        if (statIds == null) return;
        boolean changed = false;
        for (String id : statIds) {
            if (id == null) continue;
            if (disabled) {
                if (!disabledStats.add(id)) continue;
                if (FeatureDisableMode.current().isRefund()) refundAllocatedPoints(id);
                changed = true;
            } else {
                changed |= disabledStats.remove(id);
            }
        }
        if (changed) invalidateCache();
    }

    /** 返还某个属性已投入的点数（整条失效 + 返还模式使用）。 */
    private void refundAllocatedPoints(String statId) {
        StatType stat = StatType.fromId(statId);
        if (stat != null) resetStat(stat);
    }

    /** 已关闭的属性 id（只读视图，供界面显示）。 */
    public Set<String> getDisabledStats() {
        return Collections.unmodifiableSet(disabledStats);
    }

    /**
     * 首次加载玩家数据时，把整合包作者预设的「开局默认禁用」列表写入本玩家。
     * 只执行一次（用 NBT 标志 {@code defaultDisabledApplied} 保证幂等）；
     * 之后作者改配置不会影响已有玩家，功能开放由任务奖励指令 {@code /infstats feature <id> on} 负责。
     */
    public void applyDefaultDisabledStatsIfNeeded() {
        if (defaultDisabledApplied) return;
        defaultDisabledApplied = true;
        List<String> defaults = Config.defaultDisabledStats();
        if (defaults.isEmpty()) return;
        boolean changed = false;
        for (String id : defaults) {
            if (StatType.fromId(id) != null && disabledStats.add(id)) {
                changed = true;
            }
        }
        if (changed) invalidateCache();
    }

    // ========== 属性分配 ==========

    /**
     * 添加属性点
     */
    public boolean addPoint(StatType stat) {
        return addPoints(stat, 1L);
    }

    /**
     * 批量添加属性点（禁止透支可用点数）
     * "+" 统一语义：值往正向走（current += count）
     *   current >= 0 → 远离零点，消耗可用点数
     *   current < 0 → 往 0 靠近，返还可用点数
     */
    public boolean addPoints(StatType stat, long count) {
        if (count <= 0) return false;

        long current = allocatedPoints.getOrDefault(stat.getId(), 0L);

        // 开关型属性：一次性加到激活阈值（不允许透支点数）
        if (stat.isToggle()) {
            if (current >= stat.getMaxLevel()) return false;
            long toAdd = stat.getMaxLevel() - current;
            if (toAdd <= 0 || availablePoints < toAdd) return false;
            allocatedPoints.put(stat.getId(), current + toAdd);
            availablePoints -= toAdd;
            invalidateCache();
            return true;
        }

        if (current >= 0) {
            // 正值方向：往上加（最多到 maxLevel），消耗可用点数
            long max = stat.getMaxLevel();
            long space = max - current;
            long toAdd = Math.min(count, space);
            if (toAdd <= 0) return false;
            if (availablePoints < toAdd) return false;
            allocatedPoints.put(stat.getId(), current + toAdd);
            availablePoints -= toAdd;
        } else {
            // 属性已为负：往 0 靠近，返还可用点数
            long newVal = Math.min(0, current + count);
            long moved = newVal - current; // 正值，如 -10→-3 则 moved=7
            if (moved <= 0) return false;
            if (newVal == 0) {
                allocatedPoints.remove(stat.getId());
            } else {
                allocatedPoints.put(stat.getId(), newVal);
            }
            availablePoints += moved; // 返还点数
        }

        invalidateCache();
        return true;
    }

    /**
     * 移除属性点
     * "-" 统一语义：值往负向走
     *   current > 0 → 往 0 靠近，返还可用点数
     *   current <= 0 → 远离零点（继续往负），消耗可用点数，下限 = -maxLevel
     */
    public boolean removePoints(StatType stat, long count) {
        if (count <= 0) return false;

        long current = allocatedPoints.getOrDefault(stat.getId(), 0L);

        // 开关型属性：一次性全部移除
        if (stat.isToggle()) {
            if (current <= 0) return false;
            allocatedPoints.remove(stat.getId());
            availablePoints += current;
            invalidateCache();
            return true;
        }

        if (current > 0) {
            // 正值方向：往 0 靠近，返还点数
            long toRemove = Math.min(count, current);
            long newVal = current - toRemove;
            if (newVal == 0) {
                allocatedPoints.remove(stat.getId());
            } else {
                allocatedPoints.put(stat.getId(), newVal);
            }
            availablePoints += toRemove;
        } else {
            // 已为 0 或负数：继续往负方向（远离零点），消耗可用点数
            long minLevel = -(long) stat.getMaxLevel();
            long newVal = Math.max(minLevel, current - count);
            long moved = current - newVal; // 正值，如 0→-3 则 moved=3
            if (moved <= 0) return false;
            if (availablePoints < moved) return false; // 点数不足
            if (newVal == 0) {
                allocatedPoints.remove(stat.getId());
            } else {
                allocatedPoints.put(stat.getId(), newVal);
            }
            availablePoints -= moved; // 消耗点数
        }

        invalidateCache();
        return true;
    }

    /**
     * 重置所有属性点
     */
    public void resetAllPoints() {
        long totalAllocated = getTotalAllocatedPoints();
        allocatedPoints.clear();
        availablePoints += totalAllocated;
        // 保留提供记录，供各处理器在下一 tick 撤销旧能力。
        invalidateCache();
    }

    /**
     * 重置单个属性（清零，返还所有已分配点数，含负数）
     */
    public void resetStat(StatType stat) {
        long points = allocatedPoints.getOrDefault(stat.getId(), 0L);
        if (points != 0) {
            availablePoints += Math.abs(points);
            allocatedPoints.remove(stat.getId());
            invalidateCache();
        }
    }

    // ========== 缓存管理 ==========

    private void invalidateCache() {
        cacheValid = false;
        toggleCacheValid = false;
    }

    /**
     * 重新读取「功能开关」的执行模式（全局配置）并让缓存失效。
     * <p>
     * 模式本身不按玩家存，读取时直接查配置；所以运行时改了 {@code GUI.featureDisableMode}
     * （例如 OP 用 {@code /infstats feature mode} 切换）后，调一次这个方法即可让
     * {@link #isStatInactive(String)} 与数值缓存按新模式重算。
     */
    public void refreshFeatureMode() {
        invalidateCache();
    }

    private void ensureCacheValid() {
        if (cacheValid) return;

        valueCache.clear();
        for (Map.Entry<String, Long> entry : allocatedPoints.entrySet()) {
            // 「功能开关」里整条失效的属性：数值按 0 计（点数是否保留取决于模式）。
            // 放在缓存层统一处理，所有读取 getStatValue 的效果、属性加成都自动跟随。
            if (isStatInactive(entry.getKey())) continue;
            StatType stat = StatType.fromId(entry.getKey());
            if (stat != null) {
                valueCache.put(entry.getKey(), stat.calculateValue(entry.getValue()));
            }
        }
        cacheValid = true;
    }

    private void ensureToggleCacheValid() {
        if (toggleCacheValid) return;

        toggleCache.clear();
        for (Map.Entry<String, Long> entry : allocatedPoints.entrySet()) {
            StatType stat = StatType.fromId(entry.getKey());
            if (stat != null && stat.isToggle()) {
                toggleCache.put(entry.getKey(), entry.getValue() >= stat.getMaxLevel());
            }
        }
        toggleCacheValid = true;
    }

    // ========== 工具方法 ==========

    /**
     * 获取所有已分配属性的总点数
     */
    public long getTotalAllocatedPoints() {
        return allocatedPoints.values().stream().mapToLong(points -> Math.abs(points)).sum();
    }

    /**
     * 获取某类别下的总点数
     */
    public long getCategoryPoints(StatCategory category) {
        long total = 0;
        for (Map.Entry<String, Long> entry : allocatedPoints.entrySet()) {
            StatType stat = StatType.fromId(entry.getKey());
            if (stat != null && stat.getCategory() == category) {
                total += Math.abs(entry.getValue());
            }
        }
        return total;
    }

    // ========== 定点传送点管理 ==========

    public void setWaypoint(String name, Waypoint wp) {
        waypoints.put(name, wp);
    }

    public Waypoint getWaypoint(String name) {
        return waypoints.get(name);
    }

    public boolean hasWaypoint(String name) {
        return waypoints.containsKey(name);
    }

    public void removeWaypoint(String name) {
        waypoints.remove(name);
    }

    public Map<String, Waypoint> getWaypoints() {
        return Collections.unmodifiableMap(waypoints);
    }

    // ========== NBT序列化 ==========

    public CompoundTag serializeNBT() {
        CompoundTag tag = new CompoundTag();
        tag.putLong("level", level);
        tag.putLong("experience", experience);
        tag.putLong("availablePoints", availablePoints);
        tag.putLong("grantedPoints", grantedPoints);
        tag.putLong("lastReviveTime", lastReviveTime);
        tag.putLong("reviveInvulnUntilTick", reviveInvulnUntilTick);
        tag.putFloat("shieldAbsorption", shieldAbsorption);

        // 使用 ID 格式存储属性点数（支持负值）
        ListTag pointsList = new ListTag();
        for (Map.Entry<String, Long> entry : allocatedPoints.entrySet()) {
            if (entry.getValue() != 0) {
                CompoundTag entryTag = new CompoundTag();
                entryTag.putString("id", entry.getKey());
                entryTag.putLong("points", entry.getValue());
                pointsList.add(entryTag);
            }
        }
        tag.put("allocatedPoints", pointsList);

        // 序列化能力提供记录
        ListTag abilitiesList = new ListTag();
        for (String ability : providedAbilities) {
            CompoundTag aTag = new CompoundTag();
            aTag.putString("id", ability);
            abilitiesList.add(aTag);
        }
        tag.put("providedAbilities", abilitiesList);

        // 序列化 buff 过滤名单（黑 / 白各自一份）+ 保护模式的死亡重生继承开关
        tag.putBoolean("debuffUseBlacklist", buffUseBlacklist);
        tag.put("debuffBlacklist", toIdList(buffBlacklist));
        tag.put("debuffWhitelist", toIdList(buffWhitelist));
        tag.putBoolean("protectAcrossDeath", protectAcrossDeath);

        // 攻击附带效果：作用于自身 / 作用于目标两份名单，各自带持续时长与等级
        tag.put("attackEffectsSelf", toIdList(attackEffectsSelf));
        tag.put("attackEffectsTarget", toIdList(attackEffectsTarget));
        tag.putInt("attackEffectDurationSelf", attackEffectDurationSelf);
        tag.putInt("attackEffectAmplifierSelf", attackEffectAmplifierSelf);
        tag.putInt("attackEffectDurationTarget", attackEffectDurationTarget);
        tag.putInt("attackEffectAmplifierTarget", attackEffectAmplifierTarget);

        // 序列化定点传送点
        ListTag wpList = new ListTag();
        for (Map.Entry<String, Waypoint> entry : waypoints.entrySet()) {
            CompoundTag wpTag = new CompoundTag();
            wpTag.putString("name", entry.getKey());
            wpTag.put("pos", entry.getValue().toTag());
            wpList.add(wpTag);
        }
        tag.put("waypoints", wpList);

        // 序列化随身熔炉状态
        tag.put("furnace", furnaceData.serializeNBT());

        // 序列化随身酿造台状态（关掉界面也继续酿，所以必须落盘）
        tag.put("brewing", brewingData.serializeNBT());

        // 序列化收藏列表
        ListTag favList = new ListTag();
        for (String id : favorites) {
            CompoundTag f = new CompoundTag();
            f.putString("id", id);
            favList.add(f);
        }
        tag.put("favorites", favList);

        // 序列化随身工作台倍率
        tag.putLong("craftingMultiplier", craftingMultiplier);
        // 自动补料开关（老存档缺这个键时按默认开启处理）
        tag.putBoolean("craftingAutoRefill", craftingAutoRefill);
        tag.putBoolean("gridAutoRefill", gridAutoRefill);
        // 容器自动存入开关（默认关，老存档读不到键时保持关闭）
        tag.putBoolean("containerAutoDeposit", containerAutoDeposit);
        // 自动吸取周围液体开关（默认关，老存档读不到键时保持关闭）
        tag.putBoolean("fluidAutoSuck", fluidAutoSuck);

        // 序列化各功能的存储优先级（作用域 → 存储键列表）
        CompoundTag priorityTag = new CompoundTag();
        for (Map.Entry<String, List<String>> entry : networkPriorities.entrySet()) {
            ListTag orderList = new ListTag();
            for (String key : entry.getValue()) {
                CompoundTag keyTag = new CompoundTag();
                keyTag.putString("id", key);
                orderList.add(keyTag);
            }
            priorityTag.put(entry.getKey(), orderList);
        }
        tag.put("networkPriorities", priorityTag);

        // 序列化自动入库过滤名单（黑 / 白各自一份）
        tag.putBoolean("depositUseWhitelist", autoDepositUseWhitelist);
        tag.put("depositBlacklist", toIdList(autoDepositBlacklist));
        tag.put("depositWhitelist", toIdList(autoDepositWhitelist));

        // 序列化连锁挖掘设置
        tag.put("veinMinerConfig", veinMinerConfig.serialize());

        // 序列化矿透设置
        tag.put("oreVisionConfig", oreVisionConfig.serialize());

        // 序列化死亡不掉落暂存物品（必须落盘：玩家在死亡界面断线 / 服务器重启也不能丢）
        ListTag keptList = new ListTag();
        for (ItemStack stack : pendingKeptInventory) {
            keptList.add(stack.save(new CompoundTag()));
        }
        tag.put("pendingKeptInventory", keptList);

        // 序列化死亡不掉落暂存的 Curios 饰品（同样必须落盘，理由同上）
        ListTag keptCurios = new ListTag();
        for (CompoundTag entry : pendingKeptCurios) {
            keptCurios.add(entry.copy());
        }
        tag.put("pendingKeptCurios", keptCurios);

        // 序列化「功能开关」中已关闭的属性与执行模式
        ListTag disabledList = new ListTag();
        for (String id : disabledStats) {
            CompoundTag d = new CompoundTag();
            d.putString("id", id);
            disabledList.add(d);
        }
        tag.put("disabledStats", disabledList);
        tag.putBoolean("defaultDisabledApplied", defaultDisabledApplied);

        return tag;
    }

    /**
     * 旧存档迁移：「随身附魔台」由点数型（等级＝附魔强度，1~15）改为 1 点解锁的开关。
     * <p>
     * 附魔强度本身已经取消（进阶高级附魔台不再限制附魔等级），因此旧存档里超过 1 点的部分
     * <b>全部退回可用点数</b>：只留 1 点在开关上，多投的 N-1 点原样返还，玩家不亏。
     * 曾经被搬到隐藏属性 {@code enchant_power} 上的点数同样退回并清掉该键（幂等，重复加载不会重复退）。
     */
    private void migratePortableEnchanting() {
        Long legacy = allocatedPoints.get("portable_enchanting");
        if (legacy != null && legacy > 1L) {
            allocatedPoints.put("portable_enchanting", 1L);
            availablePoints += legacy - 1L;
        }
        Long power = allocatedPoints.remove("enchant_power");
        if (power != null && power > 0L) {
            availablePoints += power;
        }
    }

    public void deserializeNBT(CompoundTag tag) {
        level = tag.getLong("level");
        experience = tag.getLong("experience");
        availablePoints = tag.getLong("availablePoints");
        lastReviveTime = tag.getLong("lastReviveTime");
        reviveInvulnUntilTick = tag.getLong("reviveInvulnUntilTick");
        shieldAbsorption = tag.contains("shieldAbsorption") ? tag.getFloat("shieldAbsorption") : -1;

        // 重置所有属性点
        allocatedPoints.clear();

        ListTag pointsList = tag.getList("allocatedPoints", Tag.TAG_COMPOUND);
        for (int i = 0; i < pointsList.size(); i++) {
            CompoundTag entryTag = pointsList.getCompound(i);
            String statId = entryTag.getString("id");
            long points = entryTag.getLong("points");
            if (LEGACY_REMOVED_STATS.contains(statId)) {
                // 该属性定义已移除。必须放在 StatType.fromId 判断之前：
                // 属性定义删掉后 fromId 会返回 null，条目会被直接丢弃，点数就白丢了。
                // 按绝对值退还，负值（透支方向）同样返还。
                availablePoints += Math.abs(points);
                continue;
            }
            if (StatType.fromId(statId) != null) {
                allocatedPoints.put(statId, points);
            }
        }

        // 旧存档迁移：「随身附魔台」由点数型改为 1 点解锁的开关，多投的点数与旧附魔强度一并退回
        migratePortableEnchanting();

        // 反序列化能力提供记录
        providedAbilities.clear();
        if (tag.contains("providedAbilities")) {
            ListTag abilitiesList = tag.getList("providedAbilities", Tag.TAG_COMPOUND);
            for (int i = 0; i < abilitiesList.size(); i++) {
                CompoundTag aTag = abilitiesList.getCompound(i);
                providedAbilities.add(aTag.getString("id"));
            }
        }
        buffUseBlacklist = tag.contains("debuffUseBlacklist") ? tag.getBoolean("debuffUseBlacklist") : true;
        buffBlacklist.clear();
        buffWhitelist.clear();
        if (tag.contains("debuffBlacklist") || tag.contains("debuffWhitelist")) {
            readIds(tag, "debuffBlacklist", buffBlacklist);
            readIds(tag, "debuffWhitelist", buffWhitelist);
        } else {
            // 旧存档只有单份 debuffFilterList：按当前模式归入对应名单
            readIds(tag, "debuffFilterList", buffUseBlacklist ? buffBlacklist : buffWhitelist);
        }
        // 旧存档没有这个键 → 默认关闭（保持原本「死亡即终止保护」的行为）
        protectAcrossDeath = tag.contains("protectAcrossDeath") && tag.getBoolean("protectAcrossDeath");

        // 攻击附带效果（两份独立名单）。旧存档只有单份 attackEffects + 布尔 attackEffectsSelf：
        // 布尔为 true 时归入「作用于自身」，否则归入「作用于目标」，避免升级后配置凭空消失。
        attackEffectsSelf.clear();
        attackEffectsTarget.clear();
        if (tag.contains("attackEffectsSelf", Tag.TAG_LIST)) {
            readIds(tag, "attackEffectsSelf", attackEffectsSelf);
            readIds(tag, "attackEffectsTarget", attackEffectsTarget);
            // readIds 可能读进通配 / 标签等旧格式，统一过一遍合法性校验
            setAttackEffectsSelf(new HashSet<>(attackEffectsSelf));
            setAttackEffectsTarget(new HashSet<>(attackEffectsTarget));
        } else {
            Set<String> legacy = new HashSet<>();
            readIds(tag, "attackEffects", legacy);
            boolean legacySelf = tag.contains("attackEffectsSelf") && tag.getBoolean("attackEffectsSelf");
            if (legacySelf) {
                setAttackEffectsSelf(legacy);
            } else {
                setAttackEffectsTarget(legacy);
            }
        }
        // 持续时长 / 等级：老存档只有一份共用值，读出来作为两张表的初始值；新存档各存各的。
        int legacyDuration = tag.contains("attackEffectDuration")
                ? tag.getInt("attackEffectDuration") : DEFAULT_ATTACK_EFFECT_DURATION;
        int legacyAmplifier = tag.contains("attackEffectAmplifier")
                ? tag.getInt("attackEffectAmplifier") : 0;
        setAttackEffectDuration(true, tag.contains("attackEffectDurationSelf")
                ? tag.getInt("attackEffectDurationSelf") : legacyDuration);
        setAttackEffectAmplifier(true, tag.contains("attackEffectAmplifierSelf")
                ? tag.getInt("attackEffectAmplifierSelf") : legacyAmplifier);
        setAttackEffectDuration(false, tag.contains("attackEffectDurationTarget")
                ? tag.getInt("attackEffectDurationTarget") : legacyDuration);
        setAttackEffectAmplifier(false, tag.contains("attackEffectAmplifierTarget")
                ? tag.getInt("attackEffectAmplifierTarget") : legacyAmplifier);

        // 反序列化定点传送点
        waypoints.clear();
        if (tag.contains("waypoints")) {
            ListTag wpList = tag.getList("waypoints", Tag.TAG_COMPOUND);
            for (int i = 0; i < wpList.size(); i++) {
                CompoundTag wpTag = wpList.getCompound(i);
                String name = wpTag.getString("name");
                if (wpTag.contains("pos")) {
                    waypoints.put(name, Waypoint.fromTag(wpTag.getCompound("pos")));
                }
            }
        }

        // 反序列化随身熔炉状态
        if (tag.contains("furnace")) {
            furnaceData.deserializeNBT(tag.getCompound("furnace"));
        }

        // 反序列化随身酿造台状态
        if (tag.contains("brewing")) {
            brewingData.deserializeNBT(tag.getCompound("brewing"));
        }

        // 反序列化收藏列表
        favorites.clear();
        if (tag.contains("favorites")) {
            ListTag favList = tag.getList("favorites", Tag.TAG_COMPOUND);
            for (int i = 0; i < favList.size(); i++) {
                String id = favList.getCompound(i).getString("id");
                if (StatType.fromId(id) != null) favorites.add(id);
            }
        }

        // 反序列化随身工作台倍率
        if (tag.contains("craftingMultiplier")) {
            craftingMultiplier = tag.getLong("craftingMultiplier");
        }
        // 反序列化自动补料开关：老存档没有这个键，保持默认开启
        craftingAutoRefill = !tag.contains("craftingAutoRefill") || tag.getBoolean("craftingAutoRefill");
        gridAutoRefill = !tag.contains("gridAutoRefill") || tag.getBoolean("gridAutoRefill");
        // 容器自动存入默认关：老存档没有这个键时不能替玩家打开
        containerAutoDeposit = tag.contains("containerAutoDeposit") && tag.getBoolean("containerAutoDeposit");
        // 自动吸液默认关：老存档没有这个键时不能替玩家打开
        fluidAutoSuck = tag.contains("fluidAutoSuck") && tag.getBoolean("fluidAutoSuck");

        // 反序列化各功能的存储优先级；老存档只有 autoDepositPriority，迁移成自动入库作用域
        networkPriorities.clear();
        if (tag.contains("networkPriorities")) {
            CompoundTag priorityTag = tag.getCompound("networkPriorities");
            for (String scope : priorityTag.getAllKeys()) {
                if (!NETWORK_SCOPES.contains(scope)) continue;
                ListTag orderList = priorityTag.getList(scope, Tag.TAG_COMPOUND);
                List<String> order = new ArrayList<>();
                for (int i = 0; i < orderList.size(); i++) {
                    String key = orderList.getCompound(i).getString("id");
                    if (!key.isEmpty()) order.add(key);
                }
                if (!order.isEmpty()) networkPriorities.put(scope, order);
            }
        } else if (tag.contains("autoDepositPriority")) {
            ListTag depositList = tag.getList("autoDepositPriority", Tag.TAG_COMPOUND);
            List<String> order = new ArrayList<>();
            for (int i = 0; i < depositList.size(); i++) {
                String key = depositList.getCompound(i).getString("id");
                if (!key.isEmpty()) order.add(key);
            }
            if (!order.isEmpty()) networkPriorities.put(SCOPE_AUTO_DEPOSIT, order);
        }

        // 反序列化自动入库过滤名单（黑 / 白各自一份）
        autoDepositUseWhitelist = tag.contains("depositUseWhitelist") && tag.getBoolean("depositUseWhitelist");
        autoDepositBlacklist.clear();
        autoDepositWhitelist.clear();
        if (tag.contains("depositBlacklist") || tag.contains("depositWhitelist")) {
            readIds(tag, "depositBlacklist", autoDepositBlacklist);
            readIds(tag, "depositWhitelist", autoDepositWhitelist);
        } else {
            // 旧存档只有单份 depositFilterList：按当前模式归入对应名单
            readIds(tag, "depositFilterList",
                    autoDepositUseWhitelist ? autoDepositWhitelist : autoDepositBlacklist);
        }

        // 反序列化连锁挖掘设置（老存档没有这一段 → 用默认值）
        veinMinerConfig = VeinMinerConfig.deserialize(
                tag.contains("veinMinerConfig") ? tag.getCompound("veinMinerConfig") : null);

        // 反序列化矿透设置（老存档没有这一段 → 用默认值）
        oreVisionConfig = OreVisionConfig.deserialize(
                tag.contains("oreVisionConfig") ? tag.getCompound("oreVisionConfig") : null);

        // 反序列化死亡不掉落暂存物品
        pendingKeptInventory.clear();
        if (tag.contains("pendingKeptInventory")) {
            ListTag keptList = tag.getList("pendingKeptInventory", Tag.TAG_COMPOUND);
            for (int i = 0; i < keptList.size(); i++) {
                pendingKeptInventory.add(ItemStack.of(keptList.getCompound(i)));
            }
        }

        // 反序列化死亡不掉落暂存的 Curios 饰品
        pendingKeptCurios.clear();
        if (tag.contains("pendingKeptCurios")) {
            ListTag keptCurios = tag.getList("pendingKeptCurios", Tag.TAG_COMPOUND);
            for (int i = 0; i < keptCurios.size(); i++) {
                pendingKeptCurios.add(keptCurios.getCompound(i).copy());
            }
        }

        // 反序列化「功能开关」中已关闭的属性与执行模式
        disabledStats.clear();
        if (tag.contains("disabledStats")) {
            ListTag disabledList = tag.getList("disabledStats", Tag.TAG_COMPOUND);
            for (int i = 0; i < disabledList.size(); i++) {
                String id = disabledList.getCompound(i).getString("id");
                if (!id.isEmpty()) disabledStats.add(id);
            }
        }
        defaultDisabledApplied = tag.contains("defaultDisabledApplied") && tag.getBoolean("defaultDisabledApplied");

        // 「额外授予」点数：必须放在所有字段（已分配点数 / 熔炉等级 / 工作台倍率）读完之后。
        // 旧存档没有这个键 → 按存下来的可用点数反推，保证读档后数值不变，
        // 也不至于在登录 / 升级重算时被等级公式抹掉。
        if (tag.contains("grantedPoints")) {
            grantedPoints = tag.getLong("grantedPoints");
        } else {
            syncGrantedToAvailable();
        }

        invalidateCache();
    }

    /**
     * 从另一个PlayerStats复制数据
     */
    public void copyFrom(PlayerStats other) {
        this.level = other.level;
        this.experience = other.experience;
        this.availablePoints = other.availablePoints;
        this.grantedPoints = other.grantedPoints;
        this.lastReviveTime = other.lastReviveTime;
        this.reviveInvulnUntilTick = other.reviveInvulnUntilTick;
        this.passiveTickCounter = other.passiveTickCounter;
        this.providedAbilities.clear();
        this.providedAbilities.addAll(other.providedAbilities);
        this.buffUseBlacklist = other.buffUseBlacklist;
        this.buffBlacklist.clear();
        this.buffBlacklist.addAll(other.buffBlacklist);
        this.buffWhitelist.clear();
        this.buffWhitelist.addAll(other.buffWhitelist);
        this.protectAcrossDeath = other.protectAcrossDeath;
        this.attackEffectsSelf.clear();
        this.attackEffectsSelf.addAll(other.attackEffectsSelf);
        this.attackEffectsTarget.clear();
        this.attackEffectsTarget.addAll(other.attackEffectsTarget);
        this.attackEffectDurationSelf = other.attackEffectDurationSelf;
        this.attackEffectAmplifierSelf = other.attackEffectAmplifierSelf;
        this.attackEffectDurationTarget = other.attackEffectDurationTarget;
        this.attackEffectAmplifierTarget = other.attackEffectAmplifierTarget;
        // 保护快照不在这里搬：由 PlayerEvent.Clone 显式调用 inheritProtection(其他, 是否死亡)，
        // 因为「死亡重生是否继承」取决于本开关，只有克隆入口知道是不是死亡。
        this.allocatedPoints.clear();
        this.allocatedPoints.putAll(other.allocatedPoints);
        this.waypoints.clear();
        this.waypoints.putAll(other.waypoints);
        this.furnaceData.copyFrom(other.furnaceData);
        this.brewingData.copyFrom(other.brewingData);
        this.craftingMultiplier = other.craftingMultiplier;
        this.craftingAutoRefill = other.craftingAutoRefill;
        this.gridAutoRefill = other.gridAutoRefill;
        this.containerAutoDeposit = other.containerAutoDeposit;
        this.fluidAutoSuck = other.fluidAutoSuck;
        this.favorites.clear();
        this.favorites.addAll(other.favorites);
        // 死亡不掉落暂存的物品必须随玩家实体克隆一起带走，否则重生后就找不回来了
        this.pendingKeptInventory.clear();
        for (ItemStack stack : other.pendingKeptInventory) {
            this.pendingKeptInventory.add(stack.copy());
        }
        // 饰品暂存同理
        this.pendingKeptCurios.clear();
        for (CompoundTag entry : other.pendingKeptCurios) {
            this.pendingKeptCurios.add(entry.copy());
        }
        this.networkPriorities.clear();
        for (Map.Entry<String, List<String>> entry : other.networkPriorities.entrySet()) {
            this.networkPriorities.put(entry.getKey(), new ArrayList<>(entry.getValue()));
        }
        this.autoDepositUseWhitelist = other.autoDepositUseWhitelist;
        this.autoDepositBlacklist.clear();
        this.autoDepositBlacklist.addAll(other.autoDepositBlacklist);
        this.autoDepositWhitelist.clear();
        this.autoDepositWhitelist.addAll(other.autoDepositWhitelist);
        this.veinMinerConfig = other.veinMinerConfig.copy();
        this.oreVisionConfig = other.oreVisionConfig.copy();
        this.disabledStats.clear();
        this.disabledStats.addAll(other.disabledStats);
        this.defaultDisabledApplied = other.defaultDisabledApplied;
        invalidateCache();
    }

    /**
     * 创建快照用于同步
     */
    public StatsSnapshot createSnapshot() {
        return new StatsSnapshot(
                level, experience, availablePoints,
                lastReviveTime, passiveTickCounter,
                new HashMap<>(allocatedPoints),
                buffUseBlacklist,
                new HashSet<>(buffBlacklist),
                new HashSet<>(buffWhitelist),
                protectAcrossDeath,
                new HashMap<>(waypoints),
                reviveInvulnUntilTick,
                new HashSet<>(favorites),
                copyNetworkPriorities(),
                autoDepositUseWhitelist,
                new HashSet<>(autoDepositBlacklist),
                new HashSet<>(autoDepositWhitelist),
                new HashSet<>(disabledStats),
                new HashSet<>(attackEffectsSelf),
                new HashSet<>(attackEffectsTarget),
                attackEffectDurationSelf,
                attackEffectAmplifierSelf,
                attackEffectDurationTarget,
                attackEffectAmplifierTarget,
                craftingAutoRefill,
                gridAutoRefill,
                containerAutoDeposit,
                fluidAutoSuck
        );
    }

    // ========== 增量同步 ==========

    /**
     * 上一次已经同步给客户端的快照（仅服务端维护，不落盘、不随玩家克隆）。
     * <p>
     * 增量同步不靠 setter 打脏标记 —— 写入属性数据的入口有几十个，逐个补标记必然会漏；
     * 这里改成「与上次发送的快照逐字段比对」，漏一个字段的后果只是多发一次包，而不是不发。
     * 只有确实检测到变化时才重建快照，没人加点的 tick 不产生额外分配。
     */
    private transient StatsSnapshot lastSyncedSnapshot;

    /**
     * 生成一份「相对上次已同步内容」的增量，服务端调用。
     * <p>
     * 只有一种情况会返回全量（{@link StatsDelta#full}）：这个玩家还没推送过任何全量包
     * （登录 / 重生后的首次同步）。之后每个 tick 都只带真正变了的字段。
     */
    public StatsDelta createDelta() {
        StatsSnapshot prev = this.lastSyncedSnapshot;
        if (prev == null) return StatsDelta.full(this);

        StatsDelta d = new StatsDelta();

        if (level != prev.level) d.level = level;
        if (experience != prev.experience) d.experience = experience;
        if (availablePoints != prev.availablePoints) d.availablePoints = availablePoints;
        if (lastReviveTime != prev.lastReviveTime) d.lastReviveTime = lastReviveTime;
        if (reviveInvulnUntilTick != prev.reviveInvulnUntilTick) d.reviveInvulnUntilTick = reviveInvulnUntilTick;

        Map<String, Long> changed = null;
        for (Map.Entry<String, Long> entry : allocatedPoints.entrySet()) {
            Long old = prev.allocatedPoints.get(entry.getKey());
            if (!entry.getValue().equals(old)) {
                if (changed == null) changed = new HashMap<>();
                changed.put(entry.getKey(), entry.getValue());
            }
        }
        Set<String> removed = null;
        for (String key : prev.allocatedPoints.keySet()) {
            if (!allocatedPoints.containsKey(key)) {
                if (removed == null) removed = new HashSet<>();
                removed.add(key);
            }
        }
        d.allocatedChanged = changed;
        d.allocatedRemoved = removed;

        if (buffUseBlacklist != prev.buffUseBlacklist) d.buffUseBlacklist = buffUseBlacklist;
        d.buffBlack = diffSet(buffBlacklist, prev.buffBlacklist);
        d.buffWhite = diffSet(buffWhitelist, prev.buffWhitelist);
        if (protectAcrossDeath != prev.protectAcrossDeath) d.protectAcrossDeath = protectAcrossDeath;
        if (!sameWaypoints(waypoints, prev.waypoints)) d.waypoints = new HashMap<>(waypoints);
        d.favorites = diffSet(favorites, prev.favorites);
        if (!samePriorities(networkPriorities, prev.networkPriorities)) d.priorities = copyNetworkPriorities();
        if (autoDepositUseWhitelist != prev.autoDepositUseWhitelist) d.autoDepositUseWhitelist = autoDepositUseWhitelist;
        d.depositBlack = diffSet(autoDepositBlacklist, prev.autoDepositBlacklist);
        d.depositWhite = diffSet(autoDepositWhitelist, prev.autoDepositWhitelist);
        d.disabledStats = diffSet(disabledStats, prev.disabledStats);
        d.attackSelf = diffSet(attackEffectsSelf, prev.attackEffectsSelf);
        d.attackTarget = diffSet(attackEffectsTarget, prev.attackEffectsTarget);
        if (attackEffectDurationSelf != prev.attackEffectDurationSelf) d.attackEffectDurationSelf = attackEffectDurationSelf;
        if (attackEffectAmplifierSelf != prev.attackEffectAmplifierSelf) d.attackEffectAmplifierSelf = attackEffectAmplifierSelf;
        if (attackEffectDurationTarget != prev.attackEffectDurationTarget) d.attackEffectDurationTarget = attackEffectDurationTarget;
        if (attackEffectAmplifierTarget != prev.attackEffectAmplifierTarget) d.attackEffectAmplifierTarget = attackEffectAmplifierTarget;
        if (craftingAutoRefill != prev.craftingAutoRefill) d.craftingAutoRefill = craftingAutoRefill;
        if (gridAutoRefill != prev.gridAutoRefill) d.gridAutoRefill = gridAutoRefill;
        if (containerAutoDeposit != prev.containerAutoDeposit) d.containerAutoDeposit = containerAutoDeposit;
        if (fluidAutoSuck != prev.fluidAutoSuck) d.fluidAutoSuck = fluidAutoSuck;

        return d;
    }

    /** 记下「已经发给客户端的内容」。服务端在真正发包之后调用。 */
    public void markSynced() {
        this.lastSyncedSnapshot = createSnapshot();
    }

    /** 清掉同步基准：换存档 / 重生克隆后必须重新走一次全量。 */
    public void clearSyncBaseline() {
        this.lastSyncedSnapshot = null;
    }

    /** 应用服务端下发的增量，客户端调用。 */
    public void applyDelta(StatsDelta d) {
        if (d == null) return;

        if (d.full) {
            restoreFromSnapshot(new StatsSnapshot(
                    d.level != null ? d.level : level,
                    d.experience != null ? d.experience : experience,
                    d.availablePoints != null ? d.availablePoints : availablePoints,
                    d.lastReviveTime != null ? d.lastReviveTime : lastReviveTime,
                    -1,
                    d.allocatedChanged != null ? new HashMap<>(d.allocatedChanged) : new HashMap<>(allocatedPoints),
                    d.buffUseBlacklist != null ? d.buffUseBlacklist : buffUseBlacklist,
                    completeSet(d.buffBlack, buffBlacklist),
                    completeSet(d.buffWhite, buffWhitelist),
                    d.protectAcrossDeath != null ? d.protectAcrossDeath : protectAcrossDeath,
                    d.waypoints != null ? new HashMap<>(d.waypoints) : new HashMap<>(waypoints),
                    d.reviveInvulnUntilTick != null ? d.reviveInvulnUntilTick : reviveInvulnUntilTick,
                    completeSet(d.favorites, favorites),
                    d.priorities != null ? d.priorities : copyNetworkPriorities(),
                    d.autoDepositUseWhitelist != null ? d.autoDepositUseWhitelist : autoDepositUseWhitelist,
                    completeSet(d.depositBlack, autoDepositBlacklist),
                    completeSet(d.depositWhite, autoDepositWhitelist),
                    completeSet(d.disabledStats, disabledStats),
                    completeSet(d.attackSelf, attackEffectsSelf),
                    completeSet(d.attackTarget, attackEffectsTarget),
                    d.attackEffectDurationSelf != null ? d.attackEffectDurationSelf : attackEffectDurationSelf,
                    d.attackEffectAmplifierSelf != null ? d.attackEffectAmplifierSelf : attackEffectAmplifierSelf,
                    d.attackEffectDurationTarget != null ? d.attackEffectDurationTarget : attackEffectDurationTarget,
                    d.attackEffectAmplifierTarget != null ? d.attackEffectAmplifierTarget : attackEffectAmplifierTarget,
                    d.craftingAutoRefill != null ? d.craftingAutoRefill : craftingAutoRefill,
                    d.gridAutoRefill != null ? d.gridAutoRefill : gridAutoRefill,
                    d.containerAutoDeposit != null ? d.containerAutoDeposit : containerAutoDeposit,
                    d.fluidAutoSuck != null ? d.fluidAutoSuck : fluidAutoSuck
            ));
            return;
        }

        if (d.level != null) level = d.level;
        if (d.experience != null) experience = d.experience;
        if (d.availablePoints != null) {
            availablePoints = d.availablePoints;
            // 与全量路径保持一致：只有可用点数时反推「额外授予」，免得下一次重算把它抹掉
            syncGrantedToAvailable();
        }
        if (d.lastReviveTime != null) lastReviveTime = d.lastReviveTime;
        if (d.reviveInvulnUntilTick != null) reviveInvulnUntilTick = d.reviveInvulnUntilTick;

        if (d.allocatedRemoved != null) allocatedPoints.keySet().removeAll(d.allocatedRemoved);
        if (d.allocatedChanged != null) allocatedPoints.putAll(d.allocatedChanged);

        if (d.buffUseBlacklist != null) buffUseBlacklist = d.buffUseBlacklist;
        applySetDelta(buffBlacklist, d.buffBlack);
        applySetDelta(buffWhitelist, d.buffWhite);
        if (d.protectAcrossDeath != null) protectAcrossDeath = d.protectAcrossDeath;
        if (d.waypoints != null) {
            waypoints.clear();
            waypoints.putAll(d.waypoints);
        }
        applySetDelta(favorites, d.favorites);
        if (d.priorities != null) {
            networkPriorities.clear();
            for (Map.Entry<String, List<String>> entry : d.priorities.entrySet()) {
                networkPriorities.put(entry.getKey(), new ArrayList<>(entry.getValue()));
            }
        }
        if (d.autoDepositUseWhitelist != null) autoDepositUseWhitelist = d.autoDepositUseWhitelist;
        applySetDelta(autoDepositBlacklist, d.depositBlack);
        applySetDelta(autoDepositWhitelist, d.depositWhite);
        applySetDelta(disabledStats, d.disabledStats);
        applySetDelta(attackEffectsSelf, d.attackSelf);
        applySetDelta(attackEffectsTarget, d.attackTarget);
        if (d.attackEffectDurationSelf != null) attackEffectDurationSelf = d.attackEffectDurationSelf;
        if (d.attackEffectAmplifierSelf != null) attackEffectAmplifierSelf = d.attackEffectAmplifierSelf;
        if (d.attackEffectDurationTarget != null) attackEffectDurationTarget = d.attackEffectDurationTarget;
        if (d.attackEffectAmplifierTarget != null) attackEffectAmplifierTarget = d.attackEffectAmplifierTarget;
        if (d.craftingAutoRefill != null) craftingAutoRefill = d.craftingAutoRefill;
        if (d.gridAutoRefill != null) gridAutoRefill = d.gridAutoRefill;
        if (d.containerAutoDeposit != null) containerAutoDeposit = d.containerAutoDeposit;
        if (d.fluidAutoSuck != null) fluidAutoSuck = d.fluidAutoSuck;

        invalidateCache();
    }

    /** 计算两个字符串集合的差异；内容相等时返回 null（包体里连这个字段都不出现）。 */
    private static SetDelta diffSet(Set<String> now, Set<String> prev) {
        if (now == null) now = Set.of();
        if (prev == null) prev = Set.of();
        if (now.equals(prev)) return null;
        SetDelta d = new SetDelta();
        for (String s : now) if (!prev.contains(s)) d.added.add(s);
        for (String s : prev) if (!now.contains(s)) d.removed.add(s);
        return d.isEmpty() ? null : d;
    }

    private static void applySetDelta(Set<String> target, SetDelta d) {
        if (d == null) return;
        if (!d.removed.isEmpty()) target.removeAll(d.removed);
        if (!d.added.isEmpty()) target.addAll(d.added);
    }

    /** 全量包里每个集合都按「完整内容」传，取 added 当全集；缺失时退回本地值。 */
    private static Set<String> completeSet(SetDelta d, Set<String> fallback) {
        return d != null ? new HashSet<>(d.added) : new HashSet<>(fallback);
    }

    private static boolean sameWaypoints(Map<String, Waypoint> a, Map<String, Waypoint> b) {
        if (a.size() != b.size()) return false;
        for (Map.Entry<String, Waypoint> entry : a.entrySet()) {
            Waypoint o = b.get(entry.getKey());
            if (o == null) return false;
            Waypoint w = entry.getValue();
            if (!w.dimension.equals(o.dimension) || w.x != o.x || w.y != o.y || w.z != o.z
                    || w.yaw != o.yaw || w.pitch != o.pitch) {
                return false;
            }
        }
        return true;
    }

    private static boolean samePriorities(Map<String, List<String>> a, Map<String, List<String>> b) {
        if (a.size() != b.size()) return false;
        for (Map.Entry<String, List<String>> entry : a.entrySet()) {
            if (!entry.getValue().equals(b.get(entry.getKey()))) return false;
        }
        return true;
    }

    /** 深拷贝各功能的存储优先级（快照/同步用）。 */
    private Map<String, List<String>> copyNetworkPriorities() {
        Map<String, List<String>> copy = new HashMap<>();
        for (Map.Entry<String, List<String>> entry : networkPriorities.entrySet()) {
            copy.put(entry.getKey(), new ArrayList<>(entry.getValue()));
        }
        return copy;
    }

    /**
     * 从快照恢复
     */
    public void restoreFromSnapshot(StatsSnapshot snapshot) {
        this.level = snapshot.level;
        this.experience = snapshot.experience;
        this.availablePoints = snapshot.availablePoints;
        // 快照只带可用点数，恢复后反推「额外授予」，避免下一次重算把它抹掉
        syncGrantedToAvailable();
        this.lastReviveTime = snapshot.lastReviveTime;
        this.reviveInvulnUntilTick = snapshot.reviveInvulnUntilTick;
        this.passiveTickCounter = snapshot.passiveTickCounter;
        this.allocatedPoints.clear();
        this.allocatedPoints.putAll(snapshot.allocatedPoints);
        this.buffUseBlacklist = snapshot.buffUseBlacklist;
        this.buffBlacklist.clear();
        if (snapshot.buffBlacklist != null) this.buffBlacklist.addAll(snapshot.buffBlacklist);
        this.buffWhitelist.clear();
        if (snapshot.buffWhitelist != null) this.buffWhitelist.addAll(snapshot.buffWhitelist);
        this.protectAcrossDeath = snapshot.protectAcrossDeath;
        this.attackEffectsSelf.clear();
        if (snapshot.attackEffectsSelf != null) setAttackEffectsSelf(snapshot.attackEffectsSelf);
        this.attackEffectsTarget.clear();
        if (snapshot.attackEffectsTarget != null) setAttackEffectsTarget(snapshot.attackEffectsTarget);
        this.attackEffectDurationSelf = snapshot.attackEffectDurationSelf;
        this.attackEffectAmplifierSelf = snapshot.attackEffectAmplifierSelf;
        this.attackEffectDurationTarget = snapshot.attackEffectDurationTarget;
        this.attackEffectAmplifierTarget = snapshot.attackEffectAmplifierTarget;
        this.waypoints.clear();
        this.waypoints.putAll(snapshot.waypoints);
        this.favorites.clear();
        this.favorites.addAll(snapshot.favorites);
        this.networkPriorities.clear();
        if (snapshot.networkPriorities != null) {
            for (Map.Entry<String, List<String>> entry : snapshot.networkPriorities.entrySet()) {
                this.networkPriorities.put(entry.getKey(), new ArrayList<>(entry.getValue()));
            }
        }
        this.autoDepositUseWhitelist = snapshot.autoDepositUseWhitelist;
        this.autoDepositBlacklist.clear();
        if (snapshot.autoDepositBlacklist != null) this.autoDepositBlacklist.addAll(snapshot.autoDepositBlacklist);
        this.autoDepositWhitelist.clear();
        if (snapshot.autoDepositWhitelist != null) this.autoDepositWhitelist.addAll(snapshot.autoDepositWhitelist);
        this.disabledStats.clear();
        if (snapshot.disabledStats != null) this.disabledStats.addAll(snapshot.disabledStats);
        this.craftingAutoRefill = snapshot.craftingAutoRefill;
        this.gridAutoRefill = snapshot.gridAutoRefill;
        this.containerAutoDeposit = snapshot.containerAutoDeposit;
        this.fluidAutoSuck = snapshot.fluidAutoSuck;
        invalidateCache();
    }

    // ========== 快照类（用于网络同步） ==========

    public static class StatsSnapshot {
        public final long level;
        public final long experience;
        public final long availablePoints;
        public final long lastReviveTime;
        public final int passiveTickCounter;
        public final Map<String, Long> allocatedPoints;
        public final boolean buffUseBlacklist;
        /** buff 黑名单（黑名单模式生效） */
        public final Set<String> buffBlacklist;
        /** buff 白名单（白名单模式生效） */
        public final Set<String> buffWhitelist;
        /** 保护模式：死亡重生是否继承保护 */
        public final boolean protectAcrossDeath;
        public final Map<String, Waypoint> waypoints;
        public final long reviveInvulnUntilTick;
        public final Set<String> favorites;
        /** 各功能的存储优先级（作用域 → 存储键顺序；缺失的作用域 = 使用配置默认顺序） */
        public final Map<String, List<String>> networkPriorities;
        /** 自动入库过滤模式：true = 白名单 */
        public final boolean autoDepositUseWhitelist;
        /** 自动入库黑名单（物品 ID） */
        public final Set<String> autoDepositBlacklist;
        /** 自动入库白名单（物品 ID） */
        public final Set<String> autoDepositWhitelist;
        /** 「功能开关」中已关闭的属性 id */
        public final Set<String> disabledStats;
        /** 攻击命中时施加给自己的效果 ID */
        public final Set<String> attackEffectsSelf;
        /** 攻击命中时施加给被攻击目标的效果 ID */
        public final Set<String> attackEffectsTarget;
        /** 「作用于自身」表的持续时间（tick） */
        public final int attackEffectDurationSelf;
        /** 「作用于自身」表的等级（0 = I） */
        public final int attackEffectAmplifierSelf;
        /** 「作用于目标」表的持续时间（tick） */
        public final int attackEffectDurationTarget;
        /** 「作用于目标」表的等级（0 = I） */
        public final int attackEffectAmplifierTarget;
        /** 随身工作台取出成品后是否自动补料 */
        public final boolean craftingAutoRefill;
        /** 原版工作台 / 背包 2×2 取出成品后是否自动补料 */
        public final boolean gridAutoRefill;
        /** 打开箱子这类容器时是否自动把容器物品收进无尽背包 */
        public final boolean containerAutoDeposit;
        /** 是否自动吸取玩家周围的液体源方块 */
        public final boolean fluidAutoSuck;

        public StatsSnapshot(long level, long experience, long availablePoints,
                long lastReviveTime, int passiveTickCounter,
                Map<String, Long> allocatedPoints,
                boolean buffUseBlacklist, Set<String> buffBlacklist, Set<String> buffWhitelist,
                boolean protectAcrossDeath,
                Map<String, Waypoint> waypoints, long reviveInvulnUntilTick, Set<String> favorites,
                Map<String, List<String>> networkPriorities,
                boolean autoDepositUseWhitelist, Set<String> autoDepositBlacklist, Set<String> autoDepositWhitelist,
                Set<String> disabledStats,
                Set<String> attackEffectsSelf, Set<String> attackEffectsTarget,
                int attackEffectDurationSelf, int attackEffectAmplifierSelf,
                int attackEffectDurationTarget, int attackEffectAmplifierTarget,
                boolean craftingAutoRefill, boolean gridAutoRefill,
                boolean containerAutoDeposit, boolean fluidAutoSuck) {
            this.level = level;
            this.experience = experience;
            this.availablePoints = availablePoints;
            this.lastReviveTime = lastReviveTime;
            this.passiveTickCounter = passiveTickCounter;
            this.allocatedPoints = allocatedPoints;
            this.buffUseBlacklist = buffUseBlacklist;
            this.buffBlacklist = buffBlacklist;
            this.buffWhitelist = buffWhitelist;
            this.protectAcrossDeath = protectAcrossDeath;
            this.waypoints = waypoints;
            this.reviveInvulnUntilTick = reviveInvulnUntilTick;
            this.favorites = favorites;
            this.networkPriorities = networkPriorities;
            this.autoDepositUseWhitelist = autoDepositUseWhitelist;
            this.autoDepositBlacklist = autoDepositBlacklist;
            this.autoDepositWhitelist = autoDepositWhitelist;
            this.disabledStats = disabledStats;
            this.attackEffectsSelf = attackEffectsSelf;
            this.attackEffectsTarget = attackEffectsTarget;
            this.attackEffectDurationSelf = attackEffectDurationSelf;
            this.attackEffectAmplifierSelf = attackEffectAmplifierSelf;
            this.attackEffectDurationTarget = attackEffectDurationTarget;
            this.attackEffectAmplifierTarget = attackEffectAmplifierTarget;
            this.craftingAutoRefill = craftingAutoRefill;
            this.gridAutoRefill = gridAutoRefill;
            this.containerAutoDeposit = containerAutoDeposit;
            this.fluidAutoSuck = fluidAutoSuck;
        }
    }

    // ========== 增量包（同步用） ==========

    /**
     * 一份字段级增量：字段为 {@code null} 表示「本次没有变化」，编码时连存在标志都不占。
     * <p>
     * {@link #full} 为真的那一份是登录 / 重生的首次推送：所有字段都填满，
     * 集合按「完整内容」放在 {@link SetDelta#added} 里，客户端走快照恢复。
     */
    public static class StatsDelta {
        public boolean full;
        public Long level;
        public Long experience;
        public Long availablePoints;
        public Long lastReviveTime;
        public Long reviveInvulnUntilTick;
        /** 新增或改值的属性点数（只含变化的条目） */
        public Map<String, Long> allocatedChanged;
        /** 被删除的属性点数（外部属性列表重扫后可能整条消失） */
        public Set<String> allocatedRemoved;
        public Boolean buffUseBlacklist;
        public SetDelta buffBlack;
        public SetDelta buffWhite;
        public Boolean protectAcrossDeath;
        /** 传送点整表（条目少、结构复杂，不做逐项差异） */
        public Map<String, Waypoint> waypoints;
        public SetDelta favorites;
        /** 各功能存储优先级整表 */
        public Map<String, List<String>> priorities;
        public Boolean autoDepositUseWhitelist;
        public SetDelta depositBlack;
        public SetDelta depositWhite;
        public SetDelta disabledStats;
        public SetDelta attackSelf;
        public SetDelta attackTarget;
        public Integer attackEffectDurationSelf;
        public Integer attackEffectAmplifierSelf;
        public Integer attackEffectDurationTarget;
        public Integer attackEffectAmplifierTarget;
        public Boolean craftingAutoRefill;
        public Boolean gridAutoRefill;
        public Boolean containerAutoDeposit;
        public Boolean fluidAutoSuck;

        /** 是否没有任何变化（全量包恒为 false）。 */
        public boolean isEmpty() {
            return !full
                    && level == null && experience == null && availablePoints == null
                    && lastReviveTime == null && reviveInvulnUntilTick == null
                    && allocatedChanged == null && allocatedRemoved == null
                    && buffUseBlacklist == null && buffBlack == null && buffWhite == null
                    && protectAcrossDeath == null && waypoints == null && favorites == null
                    && priorities == null && autoDepositUseWhitelist == null
                    && depositBlack == null && depositWhite == null && disabledStats == null
                    && attackSelf == null && attackTarget == null
                    && attackEffectDurationSelf == null && attackEffectAmplifierSelf == null
                    && attackEffectDurationTarget == null && attackEffectAmplifierTarget == null
                    && craftingAutoRefill == null && gridAutoRefill == null && containerAutoDeposit == null
                    && fluidAutoSuck == null;
        }

        /** 打包全部字段（登录 / 重生首次推送）。 */
        static StatsDelta full(PlayerStats s) {
            StatsDelta d = new StatsDelta();
            d.full = true;
            d.level = s.level;
            d.experience = s.experience;
            d.availablePoints = s.availablePoints;
            d.lastReviveTime = s.lastReviveTime;
            d.reviveInvulnUntilTick = s.reviveInvulnUntilTick;
            d.allocatedChanged = new HashMap<>(s.allocatedPoints);
            d.buffUseBlacklist = s.buffUseBlacklist;
            d.buffBlack = SetDelta.complete(s.buffBlacklist);
            d.buffWhite = SetDelta.complete(s.buffWhitelist);
            d.protectAcrossDeath = s.protectAcrossDeath;
            d.waypoints = new HashMap<>(s.waypoints);
            d.favorites = SetDelta.complete(s.favorites);
            d.priorities = s.copyNetworkPriorities();
            d.autoDepositUseWhitelist = s.autoDepositUseWhitelist;
            d.depositBlack = SetDelta.complete(s.autoDepositBlacklist);
            d.depositWhite = SetDelta.complete(s.autoDepositWhitelist);
            d.disabledStats = SetDelta.complete(s.disabledStats);
            d.attackSelf = SetDelta.complete(s.attackEffectsSelf);
            d.attackTarget = SetDelta.complete(s.attackEffectsTarget);
            d.attackEffectDurationSelf = s.attackEffectDurationSelf;
            d.attackEffectAmplifierSelf = s.attackEffectAmplifierSelf;
            d.attackEffectDurationTarget = s.attackEffectDurationTarget;
            d.attackEffectAmplifierTarget = s.attackEffectAmplifierTarget;
            d.craftingAutoRefill = s.craftingAutoRefill;
            d.gridAutoRefill = s.gridAutoRefill;
            d.containerAutoDeposit = s.containerAutoDeposit;
            d.fluidAutoSuck = s.fluidAutoSuck;
            return d;
        }
    }

    /** 集合差异：要加的项与要删的项。 */
    public static class SetDelta {
        public final Set<String> added = new HashSet<>();
        public final Set<String> removed = new HashSet<>();

        static SetDelta complete(Set<String> all) {
            SetDelta d = new SetDelta();
            if (all != null) d.added.addAll(all);
            return d;
        }

        public boolean isEmpty() {
            return added.isEmpty() && removed.isEmpty();
        }
    }
}