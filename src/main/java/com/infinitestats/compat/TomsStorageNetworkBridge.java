package com.infinitestats.compat;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.registries.ForgeRegistries;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tom's Storage（tom5454/Toms-Storage，1.20.x 分支）联动桥接（反射调用，运行时才需 TS
 * 加载，无需编译期依赖）。以 TS 1.7.x 源码为准。
 *
 * 一、网络模型（容易搞错的地方）
 *   Tom's Storage 没有“玩家级全局网络”，真正的网络根是「库存连接器
 *   （Inventory Connector，InventoryConnectorBlockEntity）」：它每 20 tick 扫描周围
 *   （invRange）与其相连的线缆拦截到的容器，聚合成一个 MultiItemHandler。
 *   「存储终端 / 合成终端」本身不持有网络，只是读取它朝向前方那个方块的能力；
 *   其私有字段 itemHandler 只有在有人打开过终端（updateItems 被置位）后才会被填充，
 *   平时为 null 或过期，因此**不能**拿它当入口。
 *
 * 二、入口定位（按优先级）
 *   1. 背包 / 饰品栏里已绑定的无线终端（NBT：BindX/BindY/BindZ/BindDim），直接连到
 *      绑定坐标。高级无线终端可跨维度，这里通过 ServerLevel 解析绑定维度；
 *   2. 否则按手持终端的连接范围，在玩家所在维度扫描最近的网络方块：
 *      库存连接器 → 线缆连接器 → 存储终端/合成终端 → 其它 TS 存储方块。
 *      没有无线终端时按 TS 的交互范围（8 格）处理。
 *   入口若为终端，则解析它朝向前方的方块（即连接器 / 容器）作为 handler。
 *
 * 三、扫描方式
 *   TS 的范围上限可达 512（advWirelessRange），按方块逐个三重循环会直接卡死服务端。
 *   这里只遍历范围内的**已加载区块**，再从区块的方块实体表里找网络方块，结果是
 *   几十个 chunk、几百个方块实体的量级；结果按玩家位置缓存 1 秒，避免自动入库这类
 *   高频调用反复扫描。
 *
 * TS 未加载或反射失败时安全降级（返回空列表 / 空栈）。
 */
public final class TomsStorageNetworkBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger(TomsStorageNetworkBridge.class);

    /** TS 1.20.1 的 modid 是 toms_storage；旧构建曾用过 tomsstorage，两者都认。 */
    private static final String[] TS_MODIDS = {"toms_storage", "tomsstorage"};

    /** 终端 / 连接器 / 代理的方块实体类名特征。 */
    private static final String[] TERMINAL_CLASSES = {"StorageTerminal", "CraftingTerminal"};
    private static final String[] CONNECTOR_CLASSES = {"InventoryConnector"};
    private static final String[] CABLE_CLASSES = {"InventoryCableConnector"};
    private static final String[] STORAGE_CLASSES = {
            "InventoryProxy", "InventoryHopper", "OpenCrate", "LevelEmitter"
    };

    /** 玩家 UUID → 上一次范围扫描结果（只缓存位置，handler 每次实时解析）。 */
    private static final Map<UUID, ScanCache> SCAN_CACHE = new ConcurrentHashMap<>();

    private static Boolean tsLoaded;

    private TomsStorageNetworkBridge() {
    }

    private static boolean ensureInit() {
        if (tsLoaded != null) return tsLoaded;
        try {
            for (String modid : TS_MODIDS) {
                if (ModList.get().isLoaded(modid)) {
                    tsLoaded = true;
                    return true;
                }
            }
            tsLoaded = false;
        } catch (Throwable t) {
            tsLoaded = false;
        }
        return tsLoaded;
    }

    public static boolean isTSLoaded() {
        return ensureInit();
    }

    /** 该物品栈是否为 Tom's Storage 的无线终端（普通 / 高级）。 */
    public static boolean isWirelessTerminal(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        try {
            ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
            if (id == null || !isTSNamespace(id.getNamespace())) return false;
            return id.getPath().endsWith("wireless_terminal");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 高级无线终端（可绑定坐标、可跨维度）。 */
    public static boolean isAdvancedWirelessTerminal(ItemStack stack) {
        if (!isWirelessTerminal(stack)) return false;
        ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
        return id != null && id.getPath().contains("adv");
    }

    /** 收集玩家身上（含背包与饰品栏）的无线终端，高级终端优先。 */
    public static List<ItemStack> findWirelessTerminals(Player player) {
        List<ItemStack> out = new ArrayList<>();
        if (player == null) return out;
        ItemStack best = ItemStack.EMPTY;
        for (ItemStack s : collectStacks(player)) {
            if (!isWirelessTerminal(s)) continue;
            if (isAdvancedWirelessTerminal(s)) {
                out.add(s);
                return out;
            }
            if (best.isEmpty()) best = s;
        }
        if (!best.isEmpty()) out.add(best);
        return out;
    }

    /** 取得玩家当前可用的 Tom's Storage 网络 handler（0 或 1 个元素）。 */
    public static List<IItemHandler> getHandlers(Player player) {
        List<IItemHandler> handlers = new ArrayList<>();
        if (!ensureInit() || player == null || player.level() == null) return handlers;
        try {
            List<ItemStack> terminals = findWirelessTerminals(player);
            ItemStack wireless = terminals.isEmpty() ? ItemStack.EMPTY : terminals.get(0);

            // 1) 已绑定的无线终端：真正的远距离 / 跨维度访问
            IItemHandler bound = resolveBound(player, wireless);
            if (bound != null) {
                handlers.add(bound);
                return handlers;
            }

            // 2) 范围内最近的网络方块（可能有多个，逐个解析直到拿到可用网络）
            int range = rangeFor(wireless);
            for (BlockPos entry : scanCached(player, range)) {
                IItemHandler h = resolveEntry(player.level(), entry);
                if (h != null) {
                    handlers.add(h);
                    break;
                }
            }
            if (handlers.isEmpty()) {
                LOGGER.debug("[TomsStorageNetworkBridge] 未找到可用的 Tom's Storage 网络："
                        + "请携带已绑定的高级无线终端，或站在库存连接器 / 存储终端 {} 格内", range);
            }
        } catch (Throwable t) {
            LOGGER.error("[TomsStorageNetworkBridge] 定位 Tom's Storage 网络失败", t);
        }
        return handlers;
    }

    /** 玩家退出时清理扫描缓存。 */
    public static void forget(Player player) {
        if (player != null) SCAN_CACHE.remove(player.getUUID());
    }

    // ------------------------------------------------------------------
    // 绑定坐标
    // ------------------------------------------------------------------

    private static IItemHandler resolveBound(Player player, ItemStack wireless) {
        CompoundTag tag = bindTag(wireless);
        if (tag == null) return null;
        Level level = levelFor(player, tag.getString("BindDim"));
        if (level == null) return null;
        BlockPos pos = new BlockPos(tag.getInt("BindX"), tag.getInt("BindY"), tag.getInt("BindZ"));
        return resolveEntry(level, pos);
    }

    private static CompoundTag bindTag(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !stack.hasTag()) return null;
        CompoundTag tag = stack.getTag();
        if (tag == null) return null;
        if (!tag.contains("BindX", CompoundTag.TAG_INT)
                || !tag.contains("BindY", CompoundTag.TAG_INT)
                || !tag.contains("BindZ", CompoundTag.TAG_INT)) {
            return null;
        }
        return tag;
    }

    /** 绑定维度：与玩家同维度直接用当前 Level，否则在服务端取对应 ServerLevel。 */
    private static Level levelFor(Player player, String dimStr) {
        ResourceLocation dim = ResourceLocation.tryParse(dimStr == null ? "" : dimStr);
        if (dim == null) return null;
        if (player.level().dimension().location().equals(dim)) return player.level();
        if (player instanceof ServerPlayer sp && sp.getServer() != null) {
            try {
                return sp.getServer().getLevel(ResourceKey.create(Registries.DIMENSION, dim));
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 范围扫描
    // ------------------------------------------------------------------

    private static int rangeFor(ItemStack wireless) {
        if (wireless.isEmpty()) return 8; // 无终端时按 TS 的交互范围
        int range = isAdvancedWirelessTerminal(wireless)
                ? getConfigInt("advWirelessRange", 64)
                : getConfigInt("wirelessRange", 16);
        return Math.max(8, range);
    }

    private static List<BlockPos> scanCached(Player player, int range) {
        UUID id = player.getUUID();
        Level level = player.level();
        long now = level.getGameTime();
        BlockPos origin = player.blockPosition();
        ScanCache c = SCAN_CACHE.get(id);
        if (c != null && c.expire >= now && c.range == range
                && c.dim.equals(level.dimension()) && c.origin.distSqr(origin) <= 16) {
            return c.entries;
        }
        List<BlockPos> entries = scanEntries(player, range);
        SCAN_CACHE.put(id, new ScanCache(level.dimension(), origin, entries, range, now + 20));
        return entries;
    }

    /**
     * 只遍历范围内已加载的区块，在区块的方块实体表里收集网络方块，按
     * （入口优先级，距离）排序后取前几个，交给调用方逐个解析。
     * 不逐方块三重循环：高级终端的 64 格范围下，后者是 200 万次方块查询。
     */
    private static List<BlockPos> scanEntries(Player player, int range) {
        Level level = player.level();
        BlockPos center = player.blockPosition();
        long r2 = (long) range * range;
        int minCx = (center.getX() - range) >> 4;
        int maxCx = (center.getX() + range) >> 4;
        int minCz = (center.getZ() - range) >> 4;
        int maxCz = (center.getZ() + range) >> 4;

        List<Candidate> found = new ArrayList<>();
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;
                for (BlockEntity be : new ArrayList<>(chunk.getBlockEntities().values())) {
                    if (be == null || be.isRemoved()) continue;
                    int rank = networkRank(be);
                    if (rank < 0) continue;
                    BlockPos p = be.getBlockPos();
                    double d = p.distSqr(center);
                    if (d > r2) continue;
                    found.add(new Candidate(p, rank, d));
                }
            }
        }
        found.sort((a, b) -> a.rank != b.rank
                ? Integer.compare(a.rank, b.rank)
                : Double.compare(a.dist, b.dist));
        List<BlockPos> out = new ArrayList<>(Math.min(found.size(), 8));
        for (int i = 0; i < found.size() && i < 8; i++) {
            out.add(found.get(i).pos);
        }
        return out;
    }

    /** 网络入口优先级：库存连接器 0 → 线缆连接器 1 → 终端 2 → 其它 TS 存储方块 3。 */
    private static int networkRank(BlockEntity be) {
        String name = be.getClass().getSimpleName();
        for (String k : CONNECTOR_CLASSES) if (name.contains(k)) return 0;
        for (String k : CABLE_CLASSES) if (name.contains(k)) return 1;
        for (String k : TERMINAL_CLASSES) if (name.contains(k)) return 2;
        for (String k : STORAGE_CLASSES) if (name.contains(k)) return 3;
        // 类名兜底：注册名属于 TS 且本身有物品能力（兼容改名构建）
        return isTSBlock(be) && be.getCapability(ForgeCapabilities.ITEM_HANDLER, null).isPresent() ? 4 : -1;
    }

    // ------------------------------------------------------------------
    // 入口 → IItemHandler
    // ------------------------------------------------------------------

    /** 把网络方块解析成 IItemHandler：终端解析其背后的容器/连接器，其它方块直接取能力。 */
    private static IItemHandler resolveEntry(Level level, BlockPos pos) {
        if (level == null || pos == null || !level.isLoaded(pos)) return null;
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || be.isRemoved()) return null;
        if (isTerminal(be)) {
            // 终端自身不存网络：只读它朝向前方的方块。私有 itemHandler 字段只在有人打开过
            // 终端后才填充，可能是过期缓存，因此这里不拿它兜底。
            return backingHandler(level, pos);
        }
        return handlerOf(be, null);
    }

    /**
     * 终端朝向前方的方块。TS 的终端只读取 FACING 面（贴墙时用 terminal_pos 覆盖为上下）的能力，
     * 这里先试该方向，再按六面兜底（避免自定义构建属性名不同）。
     */
    private static IItemHandler backingHandler(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        Direction facing = facingOf(state);
        Direction vertical = terminalPosOf(state);
        List<Direction> order = new ArrayList<>(6);
        if (vertical != null) order.add(vertical);
        if (facing != null && !order.contains(facing)) order.add(facing);
        for (Direction d : Direction.values()) {
            if (!order.contains(d)) order.add(d);
        }
        for (Direction d : order) {
            BlockPos np = pos.relative(d);
            if (!level.isLoaded(np)) continue;
            BlockEntity be = level.getBlockEntity(np);
            if (be == null || be.isRemoved() || isTerminal(be)) continue;
            IItemHandler h = handlerOf(be, d.getOpposite());
            if (h != null) return h;
        }
        return null;
    }

    private static IItemHandler handlerOf(BlockEntity be, Direction side) {
        // 1) 标准 ITEM_HANDLER 能力（库存连接器的 MultiItemHandler / 线缆连接器 / 代理都走这里）
        try {
            var cap = be.getCapability(ForgeCapabilities.ITEM_HANDLER, side);
            if (cap.isPresent()) {
                IItemHandler h = cap.orElse(null);
                if (h != null && h.getSlots() > 0) return h;
            }
        } catch (Throwable ignored) {
        }
        // 2) 私有字段兜底（兼容旧构建：少数版本把聚合 handler 放在字段里）
        for (String fn : new String[]{"itemHandler", "mergedHandler", "handler"}) {
            try {
                Field f = be.getClass().getDeclaredField(fn);
                f.setAccessible(true);
                Object v = f.get(be);
                if (v instanceof IItemHandler h && h.getSlots() > 0) return h;
            } catch (Throwable ignored) {
            }
        }
        // 3) 公开方法兜底
        for (String name : new String[]{"getMergedHandler", "getContainer", "getItemHandler", "getInventoryHandler"}) {
            try {
                Method m = be.getClass().getMethod(name);
                Object r = m.invoke(be);
                if (r instanceof IItemHandler h && h.getSlots() > 0) return h;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 类型 / 属性识别
    // ------------------------------------------------------------------

    private static boolean isTerminal(BlockEntity be) {
        String name = be.getClass().getSimpleName();
        for (String k : TERMINAL_CLASSES) if (name.contains(k)) return true;
        return false;
    }

    private static boolean isTSBlock(BlockEntity be) {
        try {
            ResourceLocation id = ForgeRegistries.BLOCKS.getKey(be.getBlockState().getBlock());
            return id != null && isTSNamespace(id.getNamespace());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isTSNamespace(String namespace) {
        for (String modid : TS_MODIDS) if (modid.equals(namespace)) return true;
        return false;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Direction facingOf(BlockState state) {
        try {
            for (Property<?> p : state.getProperties()) {
                if ("facing".equals(p.getName())) {
                    Comparable v = state.getValue((Property) p);
                    if (v instanceof Direction d) return d;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Direction terminalPosOf(BlockState state) {
        try {
            for (Property<?> p : state.getProperties()) {
                if (!p.getName().contains("terminal_pos")) continue;
                Comparable v = state.getValue((Property) p);
                String s = v == null ? "" : v.toString();
                if (s.equalsIgnoreCase("up")) return Direction.UP;
                if (s.equalsIgnoreCase("down")) return Direction.DOWN;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 物品栏 / 配置
    // ------------------------------------------------------------------

    private static List<ItemStack> collectStacks(Player player) {
        List<ItemStack> stacks = new ArrayList<>();
        stacks.add(player.getMainHandItem());
        stacks.add(player.getOffhandItem());
        stacks.addAll(player.getInventory().items);
        stacks.addAll(player.getInventory().armor);
        stacks.addAll(player.getInventory().offhand);
        collectCurios(player, stacks);
        return stacks;
    }

    /** 饰品栏（Curios）里的终端同样可用；未安装 / 反射失败时静默跳过。 */
    private static void collectCurios(Player player, List<ItemStack> stacks) {
        try {
            Class<?> api = Class.forName("top.theillusivec4.curios.api.CuriosApi");
            Method getInv;
            try {
                getInv = api.getMethod("getCuriosInventory", Player.class);
            } catch (NoSuchMethodException e) {
                getInv = api.getMethod("getCuriosInventory",
                        Class.forName("net.minecraft.world.entity.LivingEntity"));
            }
            Object raw = getInv.invoke(null, player);
            if (raw == null) return;
            Object opt = raw.getClass().getName().contains("LazyOptional")
                    ? raw.getClass().getMethod("resolve").invoke(raw)
                    : raw;
            if (opt == null) return;
            if (!(Boolean) opt.getClass().getMethod("isPresent").invoke(opt)) return;
            Object ih = opt.getClass().getMethod("get").invoke(opt);
            if (ih == null) return;
            Object map = ih.getClass().getMethod("getCurios").invoke(ih);
            if (!(map instanceof Map)) return;
            for (Object sh : ((Map<?, ?>) map).values()) {
                Object curioStacks = sh.getClass().getMethod("getStacks").invoke(sh);
                if (!(curioStacks instanceof IItemHandler itemHandler)) continue;
                for (int i = 0; i < itemHandler.getSlots(); i++) {
                    stacks.add(itemHandler.getStackInSlot(i));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 读取 Tom's Storage 配置的整数字段（默认无线范围 16 / 高级无线范围 64，与 1.20.x 源码一致）。 */
    private static int getConfigInt(String field, int def) {
        try {
            Class<?> cfg = Class.forName("com.tom.storagemod.Config");
            Object inst = cfg.getMethod("get").invoke(null);
            int v = inst.getClass().getField(field).getInt(inst);
            return v > 0 ? v : def;
        } catch (Throwable t) {
            return def;
        }
    }

    /** 范围扫描缓存（只存候选位置，1 秒有效；玩家移动超过 4 格即失效）。 */
    private static final class ScanCache {
        final ResourceKey<Level> dim;
        final BlockPos origin;
        final List<BlockPos> entries;
        final int range;
        final long expire;

        ScanCache(ResourceKey<Level> dim, BlockPos origin, List<BlockPos> entries, int range, long expire) {
            this.dim = dim;
            this.origin = origin;
            this.entries = entries;
            this.range = range;
            this.expire = expire;
        }
    }

    private static final class Candidate {
        final BlockPos pos;
        final int rank;
        final double dist;

        Candidate(BlockPos pos, int rank, double dist) {
            this.pos = pos;
            this.rank = rank;
            this.dist = dist;
        }
    }
}
