package com.infinitestats.compat;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.ModList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * ProjectE（等价交换）联动桥接（反射调用，运行时才需 ProjectE 加载，无需编译期依赖）。
 *
 * 提供「自动学习」能力：玩家获得物品（拾取 / 合成等）时，自动把物品加入 ProjectE 的
 * 转化知识库（等价于在转化桌 / 知识板中学习过），从而「不需要把物品卖入转化桌也会被学习」。
 *
 * 所有 ProjectE 调用均通过反射完成；ProjectE 未加载或反射失败时安全降级（什么都不做）。
 *
 * 依赖的 ProjectE API（按版本自动选择）：
 *   - 1.21.1：ITransmutationProxy.INSTANCE（ServiceLoader 注入）
 *   - 1.20.1：ProjectEAPI.getTransmutationProxy()
 *   - ITransmutationProxy.getKnowledgeProviderFor(UUID) -> IKnowledgeProvider
 *   - IKnowledgeProvider.addKnowledge(ItemStack) : boolean
 *   - IKnowledgeProvider.sync(ServerPlayer / Player) : void
 */
public final class ProjectEBridge {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectEBridge.class);
    private static final String PE_MODID = "projecte";

    private static Boolean peLoaded;
    private static boolean initialized = false;
    private static Object transProxyInstance;
    private static Method getKnowledgeProviderFor;
    private static Method addKnowledge;
    private static Method sync;

    private ProjectEBridge() {
    }

    /** 等价交换（ProjectE）是否已加载并成功初始化反射桥接。 */
    public static boolean isProjectELoaded() {
        return ensureInit();
    }

    private static boolean ensureInit() {
        if (initialized) return peLoaded != null && peLoaded;
        initialized = true;
        peLoaded = ModList.get().isLoaded(PE_MODID);
        if (!peLoaded) return false;
        try {
            Class<?> proxyInterface = resolveProxyInterface();
            if (proxyInterface == null) {
                peLoaded = false;
                return false;
            }
            getKnowledgeProviderFor = proxyInterface.getMethod("getKnowledgeProviderFor", UUID.class);
            Class<?> kpClz = getKnowledgeProviderFor.getReturnType();
            addKnowledge = kpClz.getMethod("addKnowledge", ItemStack.class);
            sync = findSync(kpClz);
            LOGGER.info("[ProjectEBridge] 检测到等价交换（ProjectE），自动学习功能已可用。");
            return true;
        } catch (Throwable t) {
            LOGGER.error("[ProjectEBridge] 初始化 ProjectE API 反射失败，自动学习功能不可用。", t);
            peLoaded = false;
            return false;
        }
    }

    /**
     * 取得转生代理接口类，并同时把代理实例缓存到 {@link #transProxyInstance}。
     * <p>
     * 1.21.1 的 ProjectE 删除了 {@code ProjectEAPI.getTransmutationProxy()}，
     * 改为由 ServiceLoader 注入的 {@code ITransmutationProxy.INSTANCE}；
     * 1.20.1 及更早版本仍走 {@code ProjectEAPI.getTransmutationProxy()}。
     */
    private static Class<?> resolveProxyInterface() throws Exception {
        try {
            Class<?> proxyApi = Class.forName("moze_intel.projecte.api.proxy.ITransmutationProxy");
            Object instance = proxyApi.getField("INSTANCE").get(null);
            if (instance != null) {
                transProxyInstance = instance;
                return proxyApi;
            }
        } catch (Throwable ignored) {
            // 旧版本没有该接口，继续尝试 ProjectEAPI
        }
        Class<?> apiClass = Class.forName("moze_intel.projecte.api.ProjectEAPI");
        Method getTransProxy = apiClass.getMethod("getTransmutationProxy");
        transProxyInstance = getTransProxy.invoke(null);
        return transProxyInstance == null ? null : getTransProxy.getReturnType();
    }

    private static Method findSync(Class<?> kpClz) {
        // 1.20.1：sync(Player)；1.21.1：sync(ServerPlayer)。按 Player 可赋值性兜底查找
        for (Method m : kpClz.getMethods()) {
            if (!"sync".equals(m.getName())) continue;
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 1 && Player.class.isAssignableFrom(params[0])) {
                return m;
            }
        }
        return null;
    }

    /**
     * 把单个物品加入玩家的 ProjectE 知识库（自动学习）。
     * 返回是否真正新增了知识（false 表示本来已学会、调用失败或未加载 ProjectE）。
     */
    public static boolean learn(Player player, ItemStack stack) {
        if (player == null || stack == null || stack.isEmpty()) return false;
        if (player.level().isClientSide) return false;
        if (!ensureInit()) return false;
        try {
            Object provider = getKnowledgeProviderFor.invoke(transProxyInstance, player.getUUID());
            if (provider == null) return false;
            boolean added = (Boolean) addKnowledge.invoke(provider, stack.copy());
            if (added) syncProvider(provider, player);
            return added;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 批量学习：整批只向该玩家同步一次知识包，避免一次扫描学到多件新物品时
     * 连续发送多个全量同步包。
     * <p>
     * 返回真正新增的物品（与入参相同的对象引用），调用方据此更新自己的已学缓存。
     */
    public static List<ItemStack> learnBatch(Player player, List<ItemStack> stacks) {
        if (player == null || stacks == null || stacks.isEmpty()) return Collections.emptyList();
        if (player.level().isClientSide || !ensureInit()) return Collections.emptyList();
        List<ItemStack> added = Collections.emptyList();
        try {
            Object provider = getKnowledgeProviderFor.invoke(transProxyInstance, player.getUUID());
            if (provider == null) return added;
            for (ItemStack stack : stacks) {
                if (stack == null || stack.isEmpty()) continue;
                if ((Boolean) addKnowledge.invoke(provider, stack.copy())) {
                    if (added.isEmpty()) added = new ArrayList<>(stacks.size());
                    added.add(stack);
                }
            }
            if (!added.isEmpty()) syncProvider(provider, player);
        } catch (Throwable ignored) {
            // 单件失败不影响同批其它物品；调用方会对未成功的物品下次重试
        }
        return added;
    }

    /** 同步一次知识库；1.21.1 为 sync(ServerPlayer)，旧版为 sync(Player)。 */
    private static void syncProvider(Object provider, Player player) {
        if (sync == null) return;
        Class<?>[] params = sync.getParameterTypes();
        if (params.length == 1 && !params[0].isInstance(player)) return;
        try {
            sync.invoke(provider, player);
        } catch (Throwable ignored) {
            // 同步失败不影响本地知识写入
        }
    }
}
