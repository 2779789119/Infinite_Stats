package com.infinitestats.util.diag;

import com.infinitestats.compat.*;

/**
 * 兼容桥接自诊断：记录每个桥接的「模组是否加载 / API 是否解析成功」。
 * <p>由兼容桥自己的 {@code isXxxLoaded()} 触发，一次性记录结论，不改变任何加载逻辑。
 */
public final class CompatDiag {

    private CompatDiag() {}

    /** 记录一个兼容桥的状态；modLoaded / apiResolved 必须由调用方先算好。 */
    public static void report(String bridgeId, boolean modLoaded, boolean apiResolved, Throwable error) {
        if (!Diag.enabled()) return;
        Diag.Trace trace = Diag.trace("compat.bridge", bridgeId, "ensureInit");
        if (trace.isNoop()) return;
        trace.step("mod_loaded", modLoaded, "bridge=" + bridgeId);
        trace.step("api_resolved", apiResolved, error == null ? "" : summarize(error));
        if (!modLoaded) {
            trace.commit(Outcome.SKIP, "mod_not_loaded");
        } else if (!apiResolved) {
            trace.commit(Outcome.ERROR, error == null ? "api_unresolved" : summarize(error));
        } else {
            trace.commit(Outcome.PASS);
        }
    }

    private static String summarize(Throwable t) {
        return t.getClass().getSimpleName() + ": " + t.getMessage();
    }

    /** 启动时为所有主要桥接跑一遍，把「装没装 / 能不能用」先写进诊断缓冲。 */
    public static void reportAllOnStartup() {
        if (!Diag.enabled()) return;
        reportFromBool("ae2", "ae2", AE2NetworkBridge.isAE2Loaded());
        reportFromBool("refinedstorage", "refinedstorage", RSNetworkBridge.isRSLoaded());
        reportFromBool("beyonddimensions", "beyonddimensions", BDNetworkBridge.isBDLoaded());
        reportFromBool("sophisticatedbackpacks", "sophisticatedbackpacks", BackpackNetworkBridge.isSBLoaded());
        reportFromBool("tomsstorage", "toms_storage", TomsStorageNetworkBridge.isTSLoaded());
        reportFromBool("projecte", "projecte", ProjectEBridge.isProjectELoaded());
    }

    /** 这些 isLoaded() 同时代表「模组在且 API 反射成功」，失败时无法区分两者，统一记录。 */
    private static void reportFromBool(String bridgeId, String modId, boolean usable) {
        if (usable) {
            report(bridgeId, true, true, null);
            return;
        }
        boolean modPresent = net.minecraftforge.fml.ModList.get().isLoaded(modId);
        if (modPresent) {
            report(bridgeId, true, false, new IllegalStateException("api_unresolved"));
        } else {
            report(bridgeId, false, false, null);
        }
    }
}
