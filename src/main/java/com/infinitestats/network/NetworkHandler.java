package com.infinitestats.network;

import com.infinitestats.InfiniteStats;
import com.infinitestats.crafting.PortableAnvil;
import com.infinitestats.crafting.PortableCraftingMenu;
import com.infinitestats.crafting.PortableGuis;
import com.infinitestats.crafting.PortableInfuser;
import com.infinitestats.crafting.PortableInfuserMenu;
import com.infinitestats.crafting.PortableSalvage;
import com.infinitestats.crafting.PortableSalvageMenu;
import com.infinitestats.crafting.PortableStationMenus;
import com.infinitestats.furnace.FurnaceFuelBufferMenu;
import com.infinitestats.furnace.FurnaceOrePriorityMenu;
import com.infinitestats.furnace.FurnaceProductBufferMenu;
import com.infinitestats.furnace.PlayerFurnaceData;
import com.infinitestats.furnace.PortableFurnaceMenu;
import com.infinitestats.Config;
import com.infinitestats.stats.PlayerStats;
import com.infinitestats.network.s2c.StatsDeltaPacket;
import com.infinitestats.network.s2c.WaystoneListPacket;
import com.infinitestats.network.c2s.CraftingAutoRefillPacket;
import com.infinitestats.network.c2s.CraftingCopyModePacket;
import com.infinitestats.network.c2s.CraftingOutputModePacket;
import com.infinitestats.network.c2s.FurnaceRSDepositPacket;
import com.infinitestats.network.c2s.FurnaceRSRefillFuelPacket;
import com.infinitestats.network.c2s.FurnaceRSRefillOrePacket;
import com.infinitestats.network.c2s.WaystoneListRequestPacket;
import com.infinitestats.network.c2s.WaystoneTeleportPacket;
import com.infinitestats.stats.PlayerStatsProvider;
import com.infinitestats.stats.StatType;
import com.infinitestats.handler.AttributeHandler;
import com.infinitestats.handler.AttributeLockHandler;
import com.infinitestats.util.AttributeValueMath;
import com.infinitestats.entitypanel.EntityPanelActions;
import com.infinitestats.entitypanel.EntityPanelToggles;
import com.infinitestats.entitypanel.EntityPanelWand;
import com.infinitestats.util.TeleportUtil;
import com.infinitestats.world.PrivateDimensionSettings;
import com.infinitestats.handler.HandlerRegistry;
import com.infinitestats.client.screen.CrossDimScreen;
import com.infinitestats.client.screen.EntityPanelScreen;
import net.minecraft.advancements.Advancement;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkHooks;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.*;
import java.lang.reflect.Method;
import java.util.function.Supplier;
import com.infinitestats.network.packet.bag.DepositContainerPacket;
import com.infinitestats.network.packet.bag.FillRecipePacket;
import com.infinitestats.network.packet.bag.ItemBagActionPacket;
import com.infinitestats.network.packet.bag.OpenBagPacket;
import com.infinitestats.network.packet.bag.SwipeDepositPacket;
import com.infinitestats.network.packet.bag.SwipeWithdrawPacket;
import com.infinitestats.network.packet.bag.SyncBagFluidPacket;
import com.infinitestats.network.packet.bag.SyncItemBagPacket;
import com.infinitestats.network.packet.crafting.AnvilOpenPacket;
import com.infinitestats.network.packet.crafting.CraftingMultiplierPacket;
import com.infinitestats.network.packet.crafting.CraftingOpenPacket;
import com.infinitestats.network.packet.crafting.CraftingRecipeFillPacket;
import com.infinitestats.network.packet.crafting.EnderChestOpenPacket;
import com.infinitestats.network.packet.crafting.InfuserActionPacket;
import com.infinitestats.network.packet.crafting.PortableToolOpenPacket;
import com.infinitestats.network.packet.crafting.SalvageActionPacket;
import com.infinitestats.network.packet.crafting.SmithingOpenPacket;
import com.infinitestats.network.packet.entity.EntityPanelActionPacket;
import com.infinitestats.network.packet.entity.EntityPanelAttributePacket;
import com.infinitestats.network.packet.entity.EntityPanelCommandPacket;
import com.infinitestats.network.packet.entity.EntityPanelEffectPacket;
import com.infinitestats.network.packet.entity.EntityPanelLockPacket;
import com.infinitestats.network.packet.entity.EntityPanelLockSyncPacket;
import com.infinitestats.network.packet.entity.EntityPanelRequestPacket;
import com.infinitestats.network.packet.entity.OpenEntityPanelPacket;
import com.infinitestats.network.packet.furnace.FurnaceFuelOpenPacket;
import com.infinitestats.network.packet.furnace.FurnaceOpenPacket;
import com.infinitestats.network.packet.furnace.FurnaceOrePriorityOpenPacket;
import com.infinitestats.network.packet.furnace.FurnaceOrePriorityRequestPacket;
import com.infinitestats.network.packet.furnace.FurnaceOrePrioritySyncPacket;
import com.infinitestats.network.packet.furnace.FurnaceOrePriorityUpdatePacket;
import com.infinitestats.network.packet.furnace.FurnaceProductOpenPacket;
import com.infinitestats.network.packet.furnace.FurnaceProductRSDepositPacket;
import com.infinitestats.network.packet.furnace.FurnaceSpeedPacket;
import com.infinitestats.network.packet.stats.ModifyStatPacket;
import com.infinitestats.network.packet.stats.ResetAllPacket;
import com.infinitestats.network.packet.stats.ResetCategoryPacket;
import com.infinitestats.network.packet.stats.ToggleFavoritePacket;
import com.infinitestats.network.packet.stats.UpdateAttackEffectsPacket;
import com.infinitestats.network.packet.stats.UpdateBuffFilterPacket;
import com.infinitestats.network.packet.storage.RequestNetworkItemsPacket;
import com.infinitestats.network.packet.storage.SetNetworkPriorityPacket;
import com.infinitestats.network.packet.storage.SyncNetworkItemsPacket;
import com.infinitestats.network.packet.storage.UpdateDepositFilterPacket;
import com.infinitestats.network.packet.world.ChunkLoaderActionPacket;
import com.infinitestats.network.packet.world.ChunkLoaderSyncPacket;
import com.infinitestats.network.packet.world.CrossDimListPacket;
import com.infinitestats.network.packet.world.CrossDimListRequestPacket;
import com.infinitestats.network.packet.world.CrossDimRequestPacket;
import com.infinitestats.network.packet.world.WeatherControlPacket;

/**
 * 网络处理系统 - 高效的数据包设计
 * 使用简洁的协议减少带宽占用
 */
public final class NetworkHandler {

    // 22：SyncStatsPacket / UpdateBuffFilterPacket 增加「死亡重生继承保护」开关
    // 23：新增 OpenEntityPanelPacket（服务端下发「打开某个生物的面板」）
    // 24：OpenEntityPanelPacket 增加开关掩码与可编辑标志，并新增 EntityPanelActionPacket（切换生物开关）
    // 25：新增 EntityPanelAttributePacket（改生物某条属性的基础值）
    // 26：新增传送石碑三个包（列表请求 / 列表同步 / 传送）
    // 27：EntityPanelAttributePacket 的语义改成「目标最终值」（旧客户端拿来当基础值写会算错，故升版本）
    // 28：新增 ExternalStatsSyncPacket（服务端下发权威的外部属性列表，旧客户端收不到会少一批卡片）
    // 29：新增 EmcForgetPacket（客户端请求遗忘某个已学物品）
    // 30：成就管理器改版：AchievementInfo 增加进度 / 框架 / 模组 / 父成就 / 隐藏标记，
    //     SyncAdvancementsPacket 带「可编辑」标志与跳过计数，新增 BatchAdvancementPacket
    // 31：生物面板加强：新增 EntityPanelCommandPacket（动作）/ EntityPanelEffectPacket（移除单个效果）
    //     / EntityPanelRequestPacket（附近生物列表点选后请求开面板）
    // 32：生物面板属性锁定：新增 EntityPanelLockPacket / EntityPanelLockSyncPacket
    // 33：物品编辑器新增特殊标签界面：新增 EditItemTagsPacket
    // 34：移除内置 EMC 系统：删除 Emc* 全部数据包（旧客户端连不上，双端需一起更新）
    // 35：新增「无尽背包」两个包（ItemBagActionPacket / SyncItemBagPacket）
    // 36：背包界面加「存储网络」标签页：SyncItemBagPacket 增加来源与总数，动作包增加两个 action
    // 37：网络标签页的搜索 / 排序改由服务端做（动作包增加 query / sortMode）
    // 38：传送点面板新增「传送到私人维度」按钮：新增 PrivateDimensionPacket
    // 39：私人维度设置界面：新增 SyncPrivateDimensionSettingsPacket / UpdatePrivateDimensionSettingsPacket
    // 40：私人维度设置新增「飞行 / 强加载」两项，上面两个设置包各加两个字段
    // 41：新增 UpdateAttackEffectsPacket（攻击附带效果名单 / 对象 / 时长 / 等级），
    //     SyncStatsPacket 同步这四项
    // 42：随身工作台新增复制模式：新增 CraftingCopyModePacket
    // 43：随身工作台新增自动补料开关：新增 CraftingAutoRefillPacket
    // 44：无尽背包新增原版工作台补料开关：ItemBagActionPacket 新增 TOGGLE_GRID_REFILL，
    //     SyncStatsPacket 增加两个补料开关
    // 45：容器界面新增「自动存入」开关：ItemBagActionPacket 新增 TOGGLE_CONTAINER_AUTO_DEPOSIT，
    //     SyncStatsPacket 增加容器自动存入开关
    // 46：攻击附带效果拆成「作用自身 / 作用目标」两张独立名单：
    //     UpdateAttackEffectsPacket 与 SyncStatsPacket 的名单字段改为一式两份
    // 47：两张表的持续时长 / 等级也各自独立，上面两个包各加两个字段
    // 48：属性数据改成字段级增量包（StatsDeltaPacket），全量只在登录 / 重生时发一次
    // 49：新增随身装备回收台：SalvageActionPacket
    // 50：回收台支持切换合成配方：SalvageActionPacket 增加所选配方 id
    // 51：无尽背包支持收容液体 + 模组特殊物品完整 NBT 同步：新增 SyncBagFluidPacket，
    //     ItemBagActionPacket 增加流体模板字段与 3 个流体动作，物品同步改走完整 NBT
    // 52：新增「自动吸液」开关：SyncStatsPacket / StatsDeltaPacket 增加 fluidAutoSuck 字段，
    //     ItemBagActionPacket 新增 TOGGLE_FLUID_AUTO_SUCK
    private static final String PROTOCOL_VERSION = "52";
    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(InfiniteStats.MODID, "main"),
            () -> PROTOCOL_VERSION,
            PROTOCOL_VERSION::equals,
            PROTOCOL_VERSION::equals
    );

    private static int packetId = 0;

    /** 支持的存储键（与 NetworkIO 的桥接名一致；BAG = 本模组自带的无尽背包）。 */
    private static final List<String> STORAGE_KEYS = List.of("BAG", "RS", "AE2", "TOMS", "BACKPACK", "BD");

    /** 待处理的成就同步数据（由 SyncAdvancementsPacket 写入，AchievementManagerScreen 读取） */
    public static volatile List<AchievementInfo> pendingAdvancements = null;
    /** 上面那份列表对应的「当前玩家是否有权修改成就」（由 SyncAdvancementsPacket 写入）。 */
    public static volatile boolean pendingAdvancementsCanEdit = true;
    /** 同步时被跳过的「无 display 技术成就」数量（如原版 recipes/*），仅用于界面说明。 */
    public static volatile int pendingAdvancementsSkipped = 0;
    /** 成就列表版本号：每次同步自增，界面据此判断是否需要重建列表。 */
    public static volatile long advancementsVersion = 0;

    /**
     * 待处理的「区块强加载」列表（由 {@link ChunkLoaderSyncPacket} 写入，ChunkLoaderScreen 读取）。
     * 元素是 {@link ChunkPos#toLong()} 打包后的区块坐标。
     */
    public static volatile List<Long> pendingForcedChunks = null;
    /** 上面那份列表所属的维度 id（仅用于界面显示）。 */
    public static volatile String pendingForcedChunkDimension = null;
    /** 列表版本号：每次同步自增，界面据此判断是否需要重建列表。 */
    public static volatile long forcedChunksVersion = 0;

    /**
     * 待处理的「已激活传送石碑」列表（由 {@link WaystoneListPacket} 写入，{@code WaypointScreen} 读取）。
     * 没装传送石碑时一直是空表。
     */
    public static volatile List<WaystoneEntry> pendingWaystones = List.of();
    /** 上面那份列表的版本号：每次同步自增，界面据此重建列表。 */
    public static volatile long waystoneListVersion = 0;

    /**
     * 待读取的「生物属性锁」：{@code 实体 id → snapshot}。
     * <p>
     * 服务端在打开面板时就会把锁表发过来，但客户端可能还没建好界面（比如从附近生物列表点进来），
     * 所以先按实体 id 暂存一份，面板初始化时取走。
     */
    public static final Map<Integer, CompoundTag> pendingEntityLocks = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 注册所有数据包
     */
    public static void register() {
        // 同步数据包（服务器 → 客户端）
        CHANNEL.registerMessage(packetId++, SyncStatsPacket.class,
                SyncStatsPacket::encode,
                SyncStatsPacket::decode,
                SyncStatsPacket::handle);

        // 属性增量（服务器 → 客户端）：只带变化的字段，全量由上面的包在登录 / 重生时下发一次
        CHANNEL.registerMessage(packetId++, StatsDeltaPacket.class,
                StatsDeltaPacket::encode,
                StatsDeltaPacket::decode,
                StatsDeltaPacket::handle);

        // 外部属性列表（服务器 → 客户端）：登录 / 热重扫后下发一次
        CHANNEL.registerMessage(packetId++, ExternalStatsSyncPacket.class,
                ExternalStatsSyncPacket::encode,
                ExternalStatsSyncPacket::decode,
                ExternalStatsSyncPacket::handle);

        // ========== 传送点面板 × 传送石碑（Waystones）联动 ==========
        // 列表请求（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, WaystoneListRequestPacket.class,
                WaystoneListRequestPacket::encode,
                WaystoneListRequestPacket::decode,
                WaystoneListRequestPacket::handle);
        // 列表同步（服务器 → 客户端）
        CHANNEL.registerMessage(packetId++, WaystoneListPacket.class,
                WaystoneListPacket::encode,
                WaystoneListPacket::decode,
                WaystoneListPacket::handle);
        // 传送请求（客户端 → 服务器，免费无冷却）
        CHANNEL.registerMessage(packetId++, WaystoneTeleportPacket.class,
                WaystoneTeleportPacket::encode,
                WaystoneTeleportPacket::decode,
                WaystoneTeleportPacket::handle);

        // ========== 随身工作台 / 熔炉 联动 Refined Storage ==========
        CHANNEL.registerMessage(packetId++, CraftingRecipeFillPacket.class,
                CraftingRecipeFillPacket::encode,
                CraftingRecipeFillPacket::decode,
                CraftingRecipeFillPacket::handle);

        // 网络库存查询（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, RequestNetworkItemsPacket.class,
                RequestNetworkItemsPacket::encode,
                RequestNetworkItemsPacket::decode,
                RequestNetworkItemsPacket::handle);
        // 网络库存同步（服务器 → 客户端）
        CHANNEL.registerMessage(packetId++, SyncNetworkItemsPacket.class,
                SyncNetworkItemsPacket::encode,
                SyncNetworkItemsPacket::decode,
                SyncNetworkItemsPacket::handle);

        CHANNEL.registerMessage(packetId++, CraftingOutputModePacket.class,
                CraftingOutputModePacket::encode,
                CraftingOutputModePacket::decode,
                CraftingOutputModePacket::handle);
        CHANNEL.registerMessage(packetId++, CraftingCopyModePacket.class,
                CraftingCopyModePacket::encode,
                CraftingCopyModePacket::decode,
                CraftingCopyModePacket::handle);
        CHANNEL.registerMessage(packetId++, CraftingAutoRefillPacket.class,
                CraftingAutoRefillPacket::encode,
                CraftingAutoRefillPacket::decode,
                CraftingAutoRefillPacket::handle);
        CHANNEL.registerMessage(packetId++, FurnaceRSRefillOrePacket.class,
                FurnaceRSRefillOrePacket::encode,
                FurnaceRSRefillOrePacket::decode,
                FurnaceRSRefillOrePacket::handle);
        CHANNEL.registerMessage(packetId++, FurnaceRSRefillFuelPacket.class,
                FurnaceRSRefillFuelPacket::encode,
                FurnaceRSRefillFuelPacket::decode,
                FurnaceRSRefillFuelPacket::handle);
        CHANNEL.registerMessage(packetId++, FurnaceRSDepositPacket.class,
                FurnaceRSDepositPacket::encode,
                FurnaceRSDepositPacket::decode,
                FurnaceRSDepositPacket::handle);

        // 属性修改数据包（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, ModifyStatPacket.class,
                ModifyStatPacket::encode,
                ModifyStatPacket::decode,
                ModifyStatPacket::handle);

        // 分类重置数据包（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, ResetCategoryPacket.class,
                ResetCategoryPacket::encode,
                ResetCategoryPacket::decode,
                ResetCategoryPacket::handle);

        // 全部重置数据包（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, ResetAllPacket.class,
                ResetAllPacket::encode,
                ResetAllPacket::decode,
                ResetAllPacket::handle);

        // Buff 过滤列表更新数据包（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, UpdateBuffFilterPacket.class,
                UpdateBuffFilterPacket::encode,
                UpdateBuffFilterPacket::decode,
                UpdateBuffFilterPacket::handle);

        // 攻击附带效果更新数据包（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, UpdateAttackEffectsPacket.class,
                UpdateAttackEffectsPacket::encode,
                UpdateAttackEffectsPacket::decode,
                UpdateAttackEffectsPacket::handle);

        // 连锁挖掘设置：客户端提交（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, UpdateVeinMinerConfigPacket.class,
                UpdateVeinMinerConfigPacket::encode,
                UpdateVeinMinerConfigPacket::decode,
                UpdateVeinMinerConfigPacket::handle);
        // 连锁挖掘设置：服务端下发（服务器 → 客户端）
        CHANNEL.registerMessage(packetId++, VeinMinerConfigPacket.class,
                VeinMinerConfigPacket::encode,
                VeinMinerConfigPacket::decode,
                VeinMinerConfigPacket::handle);

        // 矿透设置：客户端提交（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, UpdateOreVisionConfigPacket.class,
                UpdateOreVisionConfigPacket::encode,
                UpdateOreVisionConfigPacket::decode,
                UpdateOreVisionConfigPacket::handle);
        // 矿透设置：服务端下发（服务器 → 客户端）
        CHANNEL.registerMessage(packetId++, OreVisionConfigPacket.class,
                OreVisionConfigPacket::encode,
                OreVisionConfigPacket::decode,
                OreVisionConfigPacket::handle);

        // 物品编辑器数据包（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, EditItemPacket.class,
                EditItemPacket::encode,
                EditItemPacket::decode,
                EditItemPacket::handle);

        // 物品元数据编辑数据包（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, EditItemMetaPacket.class,
                EditItemMetaPacket::encode,
                EditItemMetaPacket::decode,
                EditItemMetaPacket::handle);

        // 物品特殊标签编辑数据包（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, EditItemTagsPacket.class,
                EditItemTagsPacket::encode,
                EditItemTagsPacket::decode,
                EditItemTagsPacket::handle);

        // 收藏切换数据包（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, ToggleFavoritePacket.class,
                ToggleFavoritePacket::encode,
                ToggleFavoritePacket::decode,
                ToggleFavoritePacket::handle);

        // 便携式熔炉菜单打开数据包（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, FurnaceOpenPacket.class,
                FurnaceOpenPacket::encode,
                FurnaceOpenPacket::decode,
                FurnaceOpenPacket::handle);

        // 燃料仓菜单打开数据包（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, FurnaceFuelOpenPacket.class,
                FurnaceFuelOpenPacket::encode,
                FurnaceFuelOpenPacket::decode,
                FurnaceFuelOpenPacket::handle);

        // 成品仓菜单打开数据包（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, FurnaceProductOpenPacket.class,
                FurnaceProductOpenPacket::encode,
                FurnaceProductOpenPacket::decode,
                FurnaceProductOpenPacket::handle);

        // 成品仓：将成品存入 RS 网络（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, FurnaceProductRSDepositPacket.class,
                FurnaceProductRSDepositPacket::encode,
                FurnaceProductRSDepositPacket::decode,
                FurnaceProductRSDepositPacket::handle);

        // 随身熔炉速度调节数据包（客户端 → 服务器，消耗/返还可分配点数）
        CHANNEL.registerMessage(packetId++, FurnaceSpeedPacket.class,
                FurnaceSpeedPacket::encode,
                FurnaceSpeedPacket::decode,
                FurnaceSpeedPacket::handle);

        // 矿石优先顺序界面打开数据包（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, FurnaceOrePriorityOpenPacket.class,
                FurnaceOrePriorityOpenPacket::encode,
                FurnaceOrePriorityOpenPacket::decode,
                FurnaceOrePriorityOpenPacket::handle);

        // 矿石优先顺序请求数据包（客户端 → 服务器）：拉取当前优先顺序与可加入矿石
        CHANNEL.registerMessage(packetId++, FurnaceOrePriorityRequestPacket.class,
                FurnaceOrePriorityRequestPacket::encode,
                FurnaceOrePriorityRequestPacket::decode,
                FurnaceOrePriorityRequestPacket::handle);

        // 矿石优先顺序同步数据包（服务器 → 客户端）
        CHANNEL.registerMessage(packetId++, FurnaceOrePrioritySyncPacket.class,
                FurnaceOrePrioritySyncPacket::encode,
                FurnaceOrePrioritySyncPacket::decode,
                FurnaceOrePrioritySyncPacket::handle);

        // 矿石优先顺序更新数据包（客户端 → 服务器）：提交新的优先顺序列表
        CHANNEL.registerMessage(packetId++, FurnaceOrePriorityUpdatePacket.class,
                FurnaceOrePriorityUpdatePacket::encode,
                FurnaceOrePriorityUpdatePacket::decode,
                FurnaceOrePriorityUpdatePacket::handle);

        // 随身工作台倍率调节数据包（客户端 → 服务器，消耗/返还可分配点数）
        CHANNEL.registerMessage(packetId++, CraftingMultiplierPacket.class,
                CraftingMultiplierPacket::encode,
                CraftingMultiplierPacket::decode,
                CraftingMultiplierPacket::handle);

        // 随身工作台菜单打开数据包（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, CraftingOpenPacket.class,
                CraftingOpenPacket::encode,
                CraftingOpenPacket::decode,
                CraftingOpenPacket::handle);

        // 随身铁砧菜单打开数据包（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, AnvilOpenPacket.class,
                AnvilOpenPacket::encode,
                AnvilOpenPacket::decode,
                AnvilOpenPacket::handle);

        // 跨维度传送请求数据包（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, CrossDimRequestPacket.class,
                CrossDimRequestPacket::encode,
                CrossDimRequestPacket::decode,
                CrossDimRequestPacket::handle);

        // 跨维度维度列表请求 / 响应（客户端 ↔ 服务器）
        CHANNEL.registerMessage(packetId++, CrossDimListRequestPacket.class,
                CrossDimListRequestPacket::encode,
                CrossDimListRequestPacket::decode,
                CrossDimListRequestPacket::handle);
        CHANNEL.registerMessage(packetId++, CrossDimListPacket.class,
                CrossDimListPacket::encode,
                CrossDimListPacket::decode,
                CrossDimListPacket::handle);

        // ========== 成就管理数据包 ==========

        // 请求成就列表（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, AchievementPackets.RequestAdvancementsPacket.class,
                AchievementPackets.RequestAdvancementsPacket::encode,
                AchievementPackets.RequestAdvancementsPacket::decode,
                AchievementPackets.RequestAdvancementsPacket::handle);

        // 同步成就列表（服务器 → 客户端）
        CHANNEL.registerMessage(packetId++, AchievementPackets.SyncAdvancementsPacket.class,
                AchievementPackets.SyncAdvancementsPacket::encode,
                AchievementPackets.SyncAdvancementsPacket::decode,
                AchievementPackets.SyncAdvancementsPacket::handle);

        // 切换成就状态（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, AchievementPackets.ToggleAdvancementPacket.class,
                AchievementPackets.ToggleAdvancementPacket::encode,
                AchievementPackets.ToggleAdvancementPacket::decode,
                AchievementPackets.ToggleAdvancementPacket::handle);

        // 批量授予 / 撤销（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, AchievementPackets.BatchAdvancementPacket.class,
                AchievementPackets.BatchAdvancementPacket::encode,
                AchievementPackets.BatchAdvancementPacket::decode,
                AchievementPackets.BatchAdvancementPacket::handle);

        // ========== 传送点管理数据包 ==========

        // 传送点操作（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, WaypointActionPacket.class,
                WaypointActionPacket::encode,
                WaypointActionPacket::decode,
                WaypointActionPacket::handle);

        // 存储优先级更新（客户端 → 服务器，带作用域）
        CHANNEL.registerMessage(packetId++, SetNetworkPriorityPacket.class,
                SetNetworkPriorityPacket::encode,
                SetNetworkPriorityPacket::decode,
                SetNetworkPriorityPacket::handle);

        // 自动入库过滤（白 / 黑名单）更新（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, UpdateDepositFilterPacket.class,
                UpdateDepositFilterPacket::encode,
                UpdateDepositFilterPacket::decode,
                UpdateDepositFilterPacket::handle);

        // 随身末影箱 / 随身锻造台打开（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, EnderChestOpenPacket.class,
                EnderChestOpenPacket::encode,
                EnderChestOpenPacket::decode,
                EnderChestOpenPacket::handle);
        CHANNEL.registerMessage(packetId++, SmithingOpenPacket.class,
                SmithingOpenPacket::encode,
                SmithingOpenPacket::decode,
                SmithingOpenPacket::handle);

        // 随身工具枢纽：按属性 id 打开附魔台 / 切石机 / 织布机 / 制图台 / 磨石 / 锻造台（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, PortableToolOpenPacket.class,
                PortableToolOpenPacket::encode,
                PortableToolOpenPacket::decode,
                PortableToolOpenPacket::handle);

        // 随身进阶高级附魔台：附魔 / 修复 / 回收（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, InfuserActionPacket.class,
                InfuserActionPacket::encode,
                InfuserActionPacket::decode,
                InfuserActionPacket::handle);

        // 随身装备回收台：分解槽里的装备，材料直接进背包（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, SalvageActionPacket.class,
                SalvageActionPacket::encode,
                SalvageActionPacket::decode,
                SalvageActionPacket::handle);

        // 天气切换：晴 → 雨 → 雷 → 晴（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, WeatherControlPacket.class,
                WeatherControlPacket::encode,
                WeatherControlPacket::decode,
                WeatherControlPacket::handle);

        // 区块强加载：加载 / 卸载 / 请求列表（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, ChunkLoaderActionPacket.class,
                ChunkLoaderActionPacket::encode,
                ChunkLoaderActionPacket::decode,
                ChunkLoaderActionPacket::handle);
        // 区块强加载列表同步（服务器 → 客户端）
        CHANNEL.registerMessage(packetId++, ChunkLoaderSyncPacket.class,
                ChunkLoaderSyncPacket::encode,
                ChunkLoaderSyncPacket::decode,
                ChunkLoaderSyncPacket::handle);

        // 拔刀剑编辑：杀敌数 / 耀魂数 / 锻造数 / SA / SE（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, EditItemBladePacket.class,
                EditItemBladePacket::encode,
                EditItemBladePacket::decode,
                EditItemBladePacket::handle);

        // 生物面板：通知客户端打开某个生物的面板（服务器 → 客户端）
        CHANNEL.registerMessage(packetId++, OpenEntityPanelPacket.class,
                OpenEntityPanelPacket::encode,
                OpenEntityPanelPacket::decode,
                OpenEntityPanelPacket::handle);

        // 生物面板：面板里切换生物的开关（客户端 → 服务器，服务端执行后回上面的包刷新状态）
        CHANNEL.registerMessage(packetId++, EntityPanelActionPacket.class,
                EntityPanelActionPacket::encode,
                EntityPanelActionPacket::decode,
                EntityPanelActionPacket::handle);

        // 生物面板：改某条属性的基础值（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, EntityPanelAttributePacket.class,
                EntityPanelAttributePacket::encode,
                EntityPanelAttributePacket::decode,
                EntityPanelAttributePacket::handle);

        // 生物面板：执行一个一次性动作（回血 / 清效果 / 传送 / 复制 / 杀死……，客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, EntityPanelCommandPacket.class,
                EntityPanelCommandPacket::encode,
                EntityPanelCommandPacket::decode,
                EntityPanelCommandPacket::handle);

        // 生物面板：移除生物身上的单个药水效果（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, EntityPanelEffectPacket.class,
                EntityPanelEffectPacket::encode,
                EntityPanelEffectPacket::decode,
                EntityPanelEffectPacket::handle);

        // 生物面板：附近生物列表里点中某只后，请求打开它的面板（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, EntityPanelRequestPacket.class,
                EntityPanelRequestPacket::encode,
                EntityPanelRequestPacket::decode,
                EntityPanelRequestPacket::handle);

        // 生物面板：锁定 / 解锁某条属性（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, EntityPanelLockPacket.class,
                EntityPanelLockPacket::encode,
                EntityPanelLockPacket::decode,
                EntityPanelLockPacket::handle);

        // 生物面板：把实体的锁定表同步给客户端（服务器 → 客户端）
        CHANNEL.registerMessage(packetId++, EntityPanelLockSyncPacket.class,
                EntityPanelLockSyncPacket::encode,
                EntityPanelLockSyncPacket::decode,
                EntityPanelLockSyncPacket::handle);

        // 无尽背包：请求内容 / 取出 / 全部存入（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, ItemBagActionPacket.class,
                ItemBagActionPacket::encode,
                ItemBagActionPacket::decode,
                ItemBagActionPacket::handle);

        // 无尽背包：内容同步（服务器 → 客户端，按批发送）
        CHANNEL.registerMessage(packetId++, SyncItemBagPacket.class,
                SyncItemBagPacket::encode,
                SyncItemBagPacket::decode,
                SyncItemBagPacket::handle);

        // 无尽背包：收容的液体同步（服务器 → 客户端，按批发送）
        CHANNEL.registerMessage(packetId++, SyncBagFluidPacket.class,
                SyncBagFluidPacket::encode,
                SyncBagFluidPacket::decode,
                SyncBagFluidPacket::handle);

        // 无尽背包：请求服务端打开容器菜单（下方 36 格物品栏要用真正的槽位）
        CHANNEL.registerMessage(packetId++, OpenBagPacket.class,
                OpenBagPacket::encode,
                OpenBagPacket::decode,
                OpenBagPacket::handle);

        // 无尽背包：把当前打开容器里的东西一键收进背包
        CHANNEL.registerMessage(packetId++, DepositContainerPacket.class,
                DepositContainerPacket::encode,
                DepositContainerPacket::decode,
                DepositContainerPacket::handle);

        // 无尽背包：滑动取出（网格上滑过的一批物品，一次包办）
        CHANNEL.registerMessage(packetId++, SwipeWithdrawPacket.class,
                SwipeWithdrawPacket::encode,
                SwipeWithdrawPacket::decode,
                SwipeWithdrawPacket::handle);

        // 无尽背包：滑动存入（物品栏上滑过的一批槽位，一次包办）
        CHANNEL.registerMessage(packetId++, SwipeDepositPacket.class,
                SwipeDepositPacket::encode,
                SwipeDepositPacket::decode,
                SwipeDepositPacket::handle);

        // EMI「+ 一键摆料」：客户端只发配方 id，服务端从物品栏 + 无尽背包扣料并填进工作台
        CHANNEL.registerMessage(packetId++, FillRecipePacket.class,
                FillRecipePacket::encode,
                FillRecipePacket::decode,
                FillRecipePacket::handle);

        // 私人维度：进去 / 回主世界（客户端 → 服务器）
        CHANNEL.registerMessage(packetId++, PrivateDimensionPacket.class,
                PrivateDimensionPacket::encode,
                PrivateDimensionPacket::decode,
                PrivateDimensionPacket::handle);

        // 私人维度设置：服务端 → 客户端（登录 / 修改后同步）
        CHANNEL.registerMessage(packetId++, SyncPrivateDimensionSettingsPacket.class,
                SyncPrivateDimensionSettingsPacket::encode,
                SyncPrivateDimensionSettingsPacket::decode,
                SyncPrivateDimensionSettingsPacket::handle);

        // 私人维度设置：客户端 → 服务器（界面里点一下改一项）
        CHANNEL.registerMessage(packetId++, UpdatePrivateDimensionSettingsPacket.class,
                UpdatePrivateDimensionSettingsPacket::encode,
                UpdatePrivateDimensionSettingsPacket::decode,
                UpdatePrivateDimensionSettingsPacket::handle);

    }

    /** 把私人维度设置推给某个玩家（登录时用）。 */
    public static void sendPrivateSettings(ServerPlayer player) {
        if (player == null) return;
        MinecraftServer server = player.getServer();
        if (server == null) return;
        PrivateDimensionSettings settings = PrivateDimensionSettings.get(server);
        if (settings == null) return;
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                SyncPrivateDimensionSettingsPacket.from(settings));
    }

    /** 把私人维度设置广播给所有玩家（有人改了设置之后）。 */
    public static void broadcastPrivateSettings(MinecraftServer server) {
        if (server == null) return;
        PrivateDimensionSettings settings = PrivateDimensionSettings.get(server);
        if (settings == null) return;
        CHANNEL.send(PacketDistributor.ALL.noArg(), SyncPrivateDimensionSettingsPacket.from(settings));
    }

    /**
     * 通知玩家打开某个生物的面板（也用于切换开关后刷新状态）。
     * <p>
     * 属性数值不用发：生物的属性（含各条修饰符）本来就随实体追踪同步到客户端，
     * 客户端直接读本地那份即可，没必要把属性表再抄一遍发过去 —— 也就不会出现
     * 「面板里的数值和世界里看到的不一致」。
     * <p>
     * 但面板里的「开关」状态必须发：{@code NoAI} / {@code Silent} 这些字段大多<b>不在</b>
     * 同步实体数据里，客户端本地读不到权威值 —— 所以这里带上「哪些开关可用」与「当前开着哪些」两个掩码，
     * 以及「这个玩家能不能改」（配置 + 服务端校验的结果）。
     */
    public static void sendOpenEntityPanel(ServerPlayer player, Entity target) {
        if (player == null || target == null) return;
        sendEntityPanelState(player, target, Config.ALLOW_ENTITY_EDITING.get());
    }

    /** 按当前真实状态回包（切换开关后、或校验失败后都用它把客户端拉回权威状态）。 */
    public static void sendEntityPanelState(ServerPlayer player, Entity target, boolean editable) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new OpenEntityPanelPacket(target.getId(),
                        EntityPanelToggles.applicableMask(target),
                        EntityPanelToggles.enabledMask(target),
                        editable));
        // 锁定状态跟着一起来：面板要据此在行尾画「基 / 终」标记
        sendEntityPanelLocks(player, target);
    }

    /** 把某个实体身上的属性锁同步给指定玩家。 */
    public static void sendEntityPanelLocks(ServerPlayer player, Entity target) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new EntityPanelLockSyncPacket(target.getId(), AttributeLockHandler.snapshot(target)));
    }

    /**
     * 把某个维度的「已强加载区块」列表同步给玩家。
     */
    public static void syncForcedChunks(ServerPlayer player, ServerLevel level) {
        List<Long> list = new ArrayList<>();
        for (long packed : level.getForcedChunks()) {
            list.add(packed);
        }
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new ChunkLoaderSyncPacket(list, level.dimension().location().toString()));
    }

    /** 归一化自动入库过滤列表：只保留合法的物品 ID，并限制条目数上限。 */
    public static Set<String> normalizeFilterIds(Set<String> ids) {
        Set<String> out = new HashSet<>();
        if (ids == null) return out;
        for (String raw : ids) {
            if (raw == null) continue;
            String value = raw.trim();
            if (value.isEmpty()) continue;
            if (ResourceLocation.tryParse(value) == null) continue;
            out.add(value);
            if (out.size() >= 512) break;
        }
        return out;
    }

    /**
     * 归一化存储优先级（任意作用域通用）：只保留已知存储键、按出现顺序去重，再把缺失的按配置默认顺序
     * 补到末尾，最后兜底补全。保证结果始终是完整排列，客户端与服务端对顺序的理解不会分叉。
     */
    public static List<String> normalizeNetworkOrder(List<String> input) {
        List<String> out = new ArrayList<>();
        if (input != null) {
            for (String raw : input) {
                if (raw == null) continue;
                String key = raw.trim().toUpperCase(Locale.ROOT);
                if (STORAGE_KEYS.contains(key) && !out.contains(key)) out.add(key);
            }
        }
        List<? extends String> cfg = Config.NETWORK_PRIORITY.get();
        List<String> fallback = cfg != null ? new ArrayList<>(cfg) : new ArrayList<>(STORAGE_KEYS);
        for (String raw : fallback) {
            if (raw == null) continue;
            String key = raw.trim().toUpperCase(Locale.ROOT);
            if (STORAGE_KEYS.contains(key) && !out.contains(key)) out.add(key);
        }
        for (String key : STORAGE_KEYS) {
            if (!out.contains(key)) out.add(key);
        }
        return out;
    }

    // ========== 同步方法 ==========

    /**
     * 待同步属性数据的玩家。同一个玩家在一个 tick 内被请求多少次，都只发一包。
     * <p>
     * 加经验（被动经验每秒一次）、零血兜底这类路径原本每次都 {@link #syncToClient}，
     * 而它是「全量快照 + 连锁配置 + 矿透配置」三个包 —— 一个人每秒 3 包、
     * 10 人在线就是每秒 30 个含传送点 / 白黑名单的全量包。改成打标记、tick 末合并。
     */
    private static final Set<UUID> PENDING_STATS_SYNC = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 请求在本次服务端 tick 结束时同步属性数据（合并发送）。 */
    public static void requestStatsSync(ServerPlayer player) {
        if (player != null) PENDING_STATS_SYNC.add(player.getUUID());
    }

    /** 服务端 tick 结束时统一发出合并后的同步包。 */
    public static void flushStatsSync(MinecraftServer server) {
        if (server == null || PENDING_STATS_SYNC.isEmpty()) return;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (PENDING_STATS_SYNC.remove(player.getUUID())) {
                sendStatsDelta(player);
            }
        }
        if (!PENDING_STATS_SYNC.isEmpty()) {
            // 断线 / 换维度时没能发出去的标记直接丢掉，避免集合长期堆积
            PENDING_STATS_SYNC.removeIf(id -> server.getPlayerList().getPlayer(id) == null);
        }
    }

    /**
     * 只发「相对上次已同步内容」的变化字段；一个字段都没变就整包不发。
     * <p>
     * 这是高频路径的唯一出口：一次加点、一次开关切换只让一个条目变脏，
     * 包体从原来的整份快照（114 项分配 + 传送点 + 三套名单）降到几十字节。
     */
    public static void sendStatsDelta(ServerPlayer player) {
        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            PlayerStats.StatsDelta delta = stats.createDelta();
            if (delta.isEmpty()) return;
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new StatsDeltaPacket(delta));
            stats.markSynced();
        });
    }

    /** 只发属性快照（不含连锁 / 矿透两个配置包）。 */
    public static void sendStatsSnapshot(ServerPlayer player) {
        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new SyncStatsPacket(stats.createSnapshot()));
            // 全量发完就把基线重置，之后的增量都以这一份为参照
            stats.markSynced();
        });
    }

    /**
     * 同步玩家数据到客户端（全量：属性快照 + 连锁配置 + 矿透配置）。
     * <p>
     * 只用在登录 / 重生 / 改设置这类低频时机；高频路径请用 {@link #requestStatsSync}。
     */
    public static void syncToClient(ServerPlayer player) {
        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), 
                    new SyncStatsPacket(stats.createSnapshot()));
            // 全量下发后重置增量基线
            stats.markSynced();
            // 连锁设置跟着属性数据一起下发，登录 / 重生 / 改设置后客户端手上都是新的
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new VeinMinerConfigPacket(stats.getVeinMinerConfig()));
            // 矿透设置同路下发
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new OreVisionConfigPacket(stats.getOreVisionConfig()));
        });
    }

    /**
     * 单独下发「外部属性列表」（登录 / 热重扫后）。
     * <p>
     * 这份列表不随 {@link #syncToClient} 走：它是按属性注册表算出来的静态数据，
     * 只有登录和 {@code /infstats reload external} 两种情况会变。
     */
    public static void syncExternalStats(ServerPlayer player) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new ExternalStatsSyncPacket(StatType.externalSnapshot()));
    }

    /** 把外部属性列表广播给所有在线玩家（热重扫后调用）。 */
    public static void broadcastExternalStats(MinecraftServer server) {
        if (server == null) return;
        ExternalStatsSyncPacket packet = new ExternalStatsSyncPacket(StatType.externalSnapshot());
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
        }
    }

    /** 单独下发连锁挖掘设置（设置提交后的回同步）。 */
    public static void syncVeinMinerConfig(ServerPlayer player) {
        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats ->
                CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                        new VeinMinerConfigPacket(stats.getVeinMinerConfig())));
    }

    /** 单独下发矿透设置（设置提交后的回同步）。 */
    public static void syncOreVisionConfig(ServerPlayer player) {
        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats ->
                CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                        new OreVisionConfigPacket(stats.getOreVisionConfig())));
    }

    /**
     * 同步所有数据到指定客户端
     */
    public static void syncToTracking(ServerPlayer player) {
        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            CHANNEL.send(PacketDistributor.TRACKING_ENTITY_AND_SELF.with(() -> player),
                    new SyncStatsPacket(stats.createSnapshot()));
        });
    }

    /**
     * 向所有玩家广播数据
     */
    public static void broadcastToAll(PlayerStats stats) {
        // 通常只在调试时使用
        // CHANNEL.send(PacketDistributor.ALL.noArg(), new SyncStatsPacket(stats.createSnapshot()));
    }

    /**
     * 收集待炼仓（矿石储备箱）当前有货的矿石，并把「优先顺序 + 可加入列表 + 仓内矿石」一并同步给客户端。
     */
    public static void sendOrePrioritySync(ServerPlayer player, PlayerFurnaceData furnace) {
        List<String> priority = furnace.getOrePriorityIds();
        List<String> reserveIds = new ArrayList<>();
        List<Long> reserveAmounts = new ArrayList<>();
        for (int i = 0; i < furnace.getInputBuffer().size(); i++) {
            ItemStack s = furnace.getInputBuffer().get(i);
            if (s.isEmpty() || furnace.getInputAmounts()[i] <= 0) continue;
            reserveIds.add(ForgeRegistries.ITEMS.getKey(s.getItem()).toString());
            reserveAmounts.add(furnace.getInputAmounts()[i]);
        }
        List<String> available = computeAvailable(player, priority, reserveIds);
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new FurnaceOrePrioritySyncPacket(available, priority, reserveIds, reserveAmounts));
    }

    /**
     * 计算“可加入的矿石”列表：游戏内所有拥有熔炼/高炉配方的物品（排除已在优先列表中的）。
     * 待炼仓里已有存货的矿石排在最前面，其余按注册名字典序排列，方便玩家一眼找到仓内矿石。
     */
    private static List<String> computeAvailable(ServerPlayer player, List<String> priority, List<String> reserveIds) {
        Set<String> inPrio = new HashSet<>(priority);
        Set<String> ids = new LinkedHashSet<>();
        RecipeManager rm = player.level().getRecipeManager();
        collect(rm, RecipeType.SMELTING, ids);
        collect(rm, RecipeType.BLASTING, ids);
        List<String> available = new ArrayList<>();
        for (String id : reserveIds) {
            if (!inPrio.contains(id) && ids.contains(id) && !available.contains(id)) {
                available.add(id);
            }
        }
        List<String> rest = new ArrayList<>();
        for (String id : ids) {
            if (!inPrio.contains(id) && !available.contains(id)) rest.add(id);
        }
        rest.sort(String::compareTo);
        available.addAll(rest);
        return available;
    }

    private static void collect(RecipeManager rm, RecipeType<?> type, Set<String> ids) {
        for (Recipe<?> recipe : rm.getRecipes()) {
            if (recipe.getType() == type) {
                for (Ingredient ing : recipe.getIngredients()) {
                    for (ItemStack s : ing.getItems()) {
                        if (!s.isEmpty()) ids.add(ForgeRegistries.ITEMS.getKey(s.getItem()).toString());
                    }
                }
            }
        }
    }

    /** 保留原有同步入口，实际成就列表构建与发送由 AchievementPackets 处理。 */
    public static void syncAdvancementsToClient(ServerPlayer player) {
        AchievementPackets.syncAdvancementsToClient(player);
    }

    /** 生物面板「改生物」的距离基数兜底值（格）。 */
    private static final double EDIT_RANGE_BASE = 16.0D;
    /** 当前生效的距离基数（配置项 Modules.entityPanelEditRange）。 */
    private static double editRangeBase() {
        try {
            return Config.ENTITY_PANEL_EDIT_RANGE.get();
        } catch (Throwable ignored) {
            return EDIT_RANGE_BASE;
        }
    }

    /** 诊断开关：{@code -Dinfinitestats.debugEntityPanel=true} 时，每次「改不动」都往日志打一行原因。 */
    private static final boolean DEBUG_ENTITY_PANEL =
            Boolean.getBoolean("infinitestats.debugEntityPanel");

    /**
     * 「生物面板」能不能改这个生物 —— 开关切换与属性编辑共用这一条链：
     * 手里拿着观察杖 + 配置允许 + 目标在可达范围内 + 属性已激活。
     *
     * <h2>距离为什么按碰撞箱算、还要跟着 entity_reach 走</h2>
     * 早先直接拿「生物原点（脚底）到玩家的距离 ≤ 8 格」当闸门，结果两类正常情况被误判成「改不了」：
     * <ul>
     *   <li><b>巨型 / 飞行生物</b>：玩家明明贴着碰撞箱右键，但本体原点可能在十几格外；</li>
     *   <li><b>加了「实体交互距离」属性</b>：本模组自己就能把交互距离拉到 8 格以上，
     *       能右键开出面板，却因为这个 8 格限制一次都改不动。</li>
     * </ul>
     * 现在按「碰撞箱 → 玩家眼睛」的距离算，上限取 {@link #EDIT_RANGE_BASE} 与
     * 「玩家实体交互距离 + 4 格」的较大者 —— 仍然拦得住远程改别人基地里的生物，
     * 但不会再拦掉手边这只。真正的闸门还是配置 {@code EntityPanel.allowEntityEditing}。
     */
    public static boolean canEditEntity(ServerPlayer player, Entity target) {
        // 这里只要求「身上有观察杖」，不要求「此刻正拿在手上」：
        // 面板本来就是手持它右键打开的，而界面打开期间玩家根本换不了手 ——
        // 早期版本卡「必须还拿在手里」，一旦手持物品被别的模组改 NBT / 同步抖动，
        // 就会出现「面板开着但一次都改不动」这种说不通的失败，没必要。
        boolean held = EntityPanelWand.hasWand(player);
        boolean config = Config.ALLOW_ENTITY_EDITING.get();
        boolean active = player.getCapability(PlayerStatsProvider.PLAYER_STATS)
                .map(stats -> stats.isToggleActive(EntityPanelWand.STAT_ID))
                .orElse(false);

        double reach = editRangeBase();
        AttributeInstance reachAttribute = player.getAttribute(
                net.minecraftforge.common.ForgeMod.ENTITY_REACH.get());
        if (reachAttribute != null) reach = Math.max(reach, reachAttribute.getValue() + 4.0D);

        double distanceSqr = target.getBoundingBox().distanceToSqr(player.getEyePosition());
        boolean near = distanceSqr <= reach * reach;

        boolean allowed = held && config && active && near;
        if (!allowed && DEBUG_ENTITY_PANEL) {
            System.out.println("[InfiniteStats][EntityPanel] 拒绝编辑 " + target.getType()
                    + " —— held=" + held + " config=" + config + " active=" + active
                    + " 距离=" + String.format(java.util.Locale.ROOT, "%.2f", Math.sqrt(distanceSqr))
                    + " 上限=" + reach);
        }
        return allowed;
    }
}
