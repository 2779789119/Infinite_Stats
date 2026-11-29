package com.infinitestats.compat;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Beyond Dimensions 联动桥接（反射调用，运行时才需 BD 加载，无需编译期依赖）。
 *
 * 维度网络（Dimensional Network）是绑定到玩家的跨维度存储系统：
 * - 通过 DimensionsNet.getNetFromPlayer / getPrimaryNetFromPlayer(Player) 取得玩家网络
 * - 通过 DimensionsNet.getUnifiedStorage() 取得统一存储（实现 IStackHandler）
 * - 物品以 ItemStackKey 包装，存取经由 IStackHandler.insert/extract，返回 KeyAmount
 *
 * 所有 BD 调用均通过反射完成，BD 未加载或反射失败时会安全降级（返回 null / 空）。
 */
public final class BDNetworkBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger(BDNetworkBridge.class);

    private static final String BD_MODID = "beyonddimensions";
    private static final String DN_CLASS = "com.wintercogs.beyonddimensions.api.dimensionnet.DimensionsNet";
    private static final String IKEY_CLASS = "com.wintercogs.beyonddimensions.api.storage.key.IStackKey";
    private static final String ISH_CLASS = "com.wintercogs.beyonddimensions.api.storage.handler.IStackHandler";
    private static final String ISK_CLASS = "com.wintercogs.beyonddimensions.api.storage.key.impl.ItemStackKey";
    private static final String KA_CLASS = "com.wintercogs.beyonddimensions.api.storage.key.KeyAmount";

    private static Boolean bdLoaded;
    private static Class<?> dnClass;
    private static Class<?> iKeyClass;
    private static Class<?> iStackHandlerClass;
    private static Class<?> itemStackKeyClass;
    private static Class<?> keyAmountClass;
    private static Method getPrimaryNet;
    private static Method getNetFromPlayer;
    private static Method getUnifiedStorage;
    private static Method insert;
    private static Method extract;
    private static Method getStorage;
    private static Method toStack;
    private static Method isEmpty;
    private static Method getKey;
    private static Method getNetId;
    private static Method keyReadOnlyStack;
    private static java.lang.reflect.Constructor<?> keyAmountCtor;
    private static boolean initialized = false;

    private BDNetworkBridge() {
    }

    private static boolean ensureInit() {
        if (initialized) return bdLoaded != null && bdLoaded;
        initialized = true;
        bdLoaded = ModList.get().isLoaded(BD_MODID);
        if (!bdLoaded) return false;
        try {
            dnClass = Class.forName(DN_CLASS);
            iKeyClass = Class.forName(IKEY_CLASS);
            iStackHandlerClass = Class.forName(ISH_CLASS);
            itemStackKeyClass = Class.forName(ISK_CLASS);
            keyAmountClass = Class.forName(KA_CLASS);

            getPrimaryNet = findMethod(dnClass, "getPrimaryNetFromPlayer");
            getNetFromPlayer = findMethod(dnClass, "getNetFromPlayer");
            getUnifiedStorage = dnClass.getMethod("getUnifiedStorage");
            insert = iStackHandlerClass.getMethod("insert", iKeyClass, long.class, boolean.class);
            extract = iStackHandlerClass.getMethod("extract", iKeyClass, long.class, boolean.class);
            getStorage = iStackHandlerClass.getMethod("getStorage");
            toStack = keyAmountClass.getMethod("toStack");
            isEmpty = keyAmountClass.getMethod("isEmpty");
            getKey = keyAmountClass.getMethod("key");
            getNetId = dnClass.getMethod("getId");
            keyReadOnlyStack = iKeyClass.getMethod("getReadOnlyStack");
            keyAmountCtor = keyAmountClass.getConstructor(iKeyClass, long.class);
            return true;
        } catch (Throwable t) {
            LOGGER.error("[BDNetworkBridge] 初始化 Beyond Dimensions API 反射失败", t);
            bdLoaded = false;
            return false;
        }
    }

    private static Method findMethod(Class<?> clazz, String name) {
        if (clazz == null) return null;
        for (Method m : clazz.getMethods()) {
            if (m.getName().equals(name)) return m;
        }
        return null;
    }

    public static boolean isBDLoaded() {
        return ensureInit();
    }

    /**
     * 取得玩家当前绑定的维度网络句柄（Object，运行时为 DimensionsNet 实例）。
     * 玩家尚未创建任何维度网络时返回 null。
     */
    public static Object getNetwork(Player player) {
        if (!ensureInit()) return null;
        try {
            Object net = null;
            if (getPrimaryNet != null) net = getPrimaryNet.invoke(null, player);
            if (net == null && getNetFromPlayer != null) net = getNetFromPlayer.invoke(null, player);
            return net;
        } catch (Throwable t) {
            LOGGER.error("[BDNetworkBridge] 获取维度网络失败", t);
            return null;
        }
    }

    /** 从网络提取最多 count 个 template 同类物品，返回实际提取到的（可能为空）。 */
    public static ItemStack extract(Object network, ItemStack template, int count) {
        if (network == null || template.isEmpty()) return ItemStack.EMPTY;
        try {
            Object storage = getUnifiedStorage.invoke(network);
            if (storage == null) return ItemStack.EMPTY;
            Object key = itemStackKeyClass.getConstructor(ItemStack.class).newInstance(template);
            Object ka = extract.invoke(storage, key, (long) count, false);
            if (ka == null || (boolean) isEmpty.invoke(ka)) return ItemStack.EMPTY;
            Object stack = toStack.invoke(ka);
            return stack instanceof ItemStack s ? s : ItemStack.EMPTY;
        } catch (Throwable t) {
            return ItemStack.EMPTY;
        }
    }

    /** 将物品存入网络。返回未能存入的剩余（null / 空表示全部存入）。 */
    public static ItemStack insert(Object network, ItemStack stack) {
        return insert(network, stack, false);
    }

    /** 将物品存入网络；{@code simulate=true} 时只问能不能收、不动网络。 */
    public static ItemStack insert(Object network, ItemStack stack, boolean simulate) {
        if (network == null || stack.isEmpty()) return stack;
        try {
            Object storage = getUnifiedStorage.invoke(network);
            if (storage == null) return stack;
            Object key = itemStackKeyClass.getConstructor(ItemStack.class).newInstance(stack);
            // insert 返回“剩余（未被接受）”的 KeyAmount
            Object ka = insert.invoke(storage, key, (long) stack.getCount(), simulate);
            if (ka == null || (boolean) isEmpty.invoke(ka)) return ItemStack.EMPTY;
            Object remaining = toStack.invoke(ka);
            return remaining instanceof ItemStack s ? s : ItemStack.EMPTY;
        } catch (Throwable t) {
            return stack;
        }
    }

    /**
     * 列出网络中<b>原生</b>的物品（每种一份，count 为网络内总数，仅物品类）。
     * <p>
     * 刻意屏蔽中转站合并进来的 RS 条目：这个方法被「背包的网络页」「随身工作台」等
     * 通用取物路径使用，若把中转条目也列出来，同一物品会被两边的网络各列一次，
     * 数量还会翻倍。要看带中转的完整视图，请走 BD 终端本身（由 Mixin 合并）。
     */
    public static List<ItemStack> listItems(Object network) {
        StorageRelay.enterNativeView();
        try {
            return listItemsRaw(network);
        } finally {
            StorageRelay.exitNativeView();
        }
    }

    private static List<ItemStack> listItemsRaw(Object network) {
        List<ItemStack> result = new ArrayList<>();
        if (network == null) return result;
        try {
            Object storage = getUnifiedStorage.invoke(network);
            if (storage == null) return result;
            Object list = getStorage.invoke(storage);
            if (list instanceof Iterable) {
                for (Object o : (Iterable<?>) list) {
                    if (!keyAmountClass.isInstance(o)) continue;
                    Object key = getKey.invoke(o);
                    // 仅处理物品类键（跳过能量 / 流体等其它资源类型）
                    if (!itemStackKeyClass.isInstance(key)) continue;
                    Object stack = toStack.invoke(o);
                    if (stack instanceof ItemStack s && !s.isEmpty()) result.add(s);
                }
            }
        } catch (Throwable t) {
            // 忽略
        }
        return result;
    }

    // ================== 中转站（RS ↔ BD）用的底层原语 ==================

    /** 网络 id（存档名 {@code BDNet_<id>} 里的那个数字）；取不到返回 -1。 */
    public static int netIdOf(Object network) {
        if (!ensureInit() || network == null) return -1;
        try {
            Object id = getNetId.invoke(network);
            return id instanceof Integer i ? i : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 取网络背后的统一存储对象（运行时为 UnifiedStorage）。 */
    public static Object unifiedStorageOf(Object network) {
        if (!ensureInit() || network == null) return null;
        try {
            return getUnifiedStorage.invoke(network);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 把物品包成 BD 的物品键（ItemStackKey）。 */
    public static Object itemStackKey(ItemStack stack) {
        if (!ensureInit() || stack.isEmpty()) return null;
        try {
            return itemStackKeyClass.getConstructor(ItemStack.class).newInstance(stack);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 构造 KeyAmount（键 + 数量）。 */
    public static Object keyAmount(Object key, long amount) {
        if (!ensureInit() || key == null || amount <= 0L) return null;
        try {
            return keyAmountCtor.newInstance(key, amount);
        } catch (Throwable t) {
            return null;
        }
    }

    /** KeyAmount 里的键。 */
    public static Object keyOf(Object keyAmount) {
        if (!ensureInit() || keyAmount == null) return null;
        try {
            return getKey.invoke(keyAmount);
        } catch (Throwable t) {
            return null;
        }
    }

    /** KeyAmount 里的数量。 */
    public static long amountOf(Object keyAmount) {
        if (!ensureInit() || keyAmount == null) return 0L;
        try {
            Object v = keyAmountClass.getMethod("amount").invoke(keyAmount);
            return v instanceof Long l ? l : 0L;
        } catch (Throwable t) {
            return 0L;
        }
    }

    /** 该键是否是物品键（流体 / 能量等其它资源一律跳过）。 */
    public static boolean isItemKey(Object key) {
        return ensureInit() && key != null && itemStackKeyClass.isInstance(key);
    }

    /** 键对应的物品原型（数量为 1）；不是物品键时返回空。 */
    public static ItemStack stackOfKey(Object key) {
        if (!isItemKey(key)) return ItemStack.EMPTY;
        try {
            Object stack = keyReadOnlyStack.invoke(key);
            if (stack instanceof ItemStack s && !s.isEmpty()) {
                ItemStack copy = s.copy();
                copy.setCount(1);
                return copy;
            }
            return ItemStack.EMPTY;
        } catch (Throwable t) {
            return ItemStack.EMPTY;
        }
    }

    /** 从网络提取，{@code simulate=true} 时只问能给多少、不动网络。 */
    public static ItemStack extract(Object network, ItemStack template, int count, boolean simulate) {
        if (network == null || template.isEmpty() || count <= 0) return ItemStack.EMPTY;
        try {
            Object storage = getUnifiedStorage.invoke(network);
            if (storage == null) return ItemStack.EMPTY;
            Object key = itemStackKeyClass.getConstructor(ItemStack.class).newInstance(template);
            Object ka = extract.invoke(storage, key, (long) count, simulate);
            if (ka == null || (boolean) isEmpty.invoke(ka)) return ItemStack.EMPTY;
            Object stack = toStack.invoke(ka);
            return stack instanceof ItemStack s ? s : ItemStack.EMPTY;
        } catch (Throwable t) {
            return ItemStack.EMPTY;
        }
    }
}
