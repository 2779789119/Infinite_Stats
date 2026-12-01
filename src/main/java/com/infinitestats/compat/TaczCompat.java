package com.infinitestats.compat;

import com.infinitestats.stats.PlayerStats;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * TACZ（永恒枪械工坊：零）联动 —— 无限子弹（弹匣永远是满的）+ 零热量 + 无后坐力。
 * <p>
 * 三条属性的分工：
 * <ol>
 *   <li><b>无限子弹（{@code infinite_ammo}）</b>：不扣弹由 {@code mixin/TaczGunScriptApiMixin}
 *       注入 TACZ 的 {@code ModernKineticGunScriptAPI#reduceAmmoOnce} /
 *       {@code #removeAmmoFromMagazine} —— 击发与拉栓都拿不到子弹、弹匣计数自始至终不变，
 *       因此也永远不需要换弹。本类负责两件补漏：
 *       <ul>
 *         <li>每 5 tick 把<b>手持</b>枪械的弹匣补到上限（捡到 / 换到半匣的枪才会用到）；
 *             「背包直读」的枪（{@code FeedType.INVENTORY}，如转管机枪）没有弹匣概念，
 *             走 TACZ 自己的虚拟备弹通道 {@code DummyAmmo} 喂满；</li>
 *         <li>配合 {@code mixin/TaczGunItemMixin} 堵住「卸弹拿实弹」的漏洞 —— 弹匣既然会一直
 *             被补满，换弹匣配件卸弹、玩家主动卸弹就都成了刷弹药。</li>
 *       </ul>
 *   </li>
 *   <li><b>零热量（{@code no_heat}）</b>：击发加热与脚本写热量都在注入点直接掐掉；
 *       本类每 5 tick 把「解锁之前就已经热了 / 已被过热锁死」的枪清零。</li>
 *   <li><b>无后坐力（{@code no_recoil}）</b>：客户端 {@code CameraSetupEvent} 的开火初始化与
 *       每帧施加两处注入（{@code mixin/TaczCameraRecoilMixin}），本类不参与。</li>
 * </ol>
 * 判定「玩家是否解锁」的入口 {@link #isInfiniteAmmoActive(LivingEntity)} 等给 Mixin 用；
 * 它们是纯 Capability 查询、不涉及反射，所以即使 TACZ 改类名导致反射链失效，
 * 「不扣弹 / 不加热 / 不抬枪」这几半依然照常工作。
 * <p>
 * 全程<b>反射</b>：TACZ 只是可选运行时联动，本模组不声明对它的编译期依赖
 * （编译期只借用 {@code src/compatApiStub} 里的空壳）。没装时 {@code Class.forName}
 * 直接失败并永久短路、零开销；装了但版本对不上时只关掉「补满 / 清零」这半边。
 * <p>
 * 反射到的成员（已对着 {@code MCModderAnchor/TACZ} 的 {@code 1.21.1} 分支源码
 * {@code mod_version=1.2.0-hotfix} 逐项核对）：{@code IGun#getCurrentAmmoCount(ItemStack)} /
 * {@code #setCurrentAmmoCount(ItemStack,int)} / {@code #useInventoryAmmo(ItemStack)} /
 * {@code #getDummyAmmoAmount(ItemStack)} / {@code #setDummyAmmoAmount(ItemStack,int)} /
 * {@code #hasHeatData(ItemStack)} / {@code #getHeatAmount(ItemStack)} /
 * {@code #setHeatAmount(ItemStack,float)} / {@code #isOverheatLocked(ItemStack)} /
 * {@code #setOverheatLocked(ItemStack,boolean)}，
 * {@code ModernKineticGunScriptAPI#<init>()} / {@code #setItemStack(ItemStack)} /
 * {@code #getMaxAmmoCount()}。
 * <p>
 * 注意 1.21.1 的枪械数据写在物品的 {@code DataComponents.CUSTOM_DATA} 上（1.20.1 是裸 NBT），
 * 这些 accessor 方法本身没变，所以本类不需要区分版本。
 */
public final class TaczCompat {

    /** TACZ 枪械物品接口（所有枪械物品都实现它）。 */
    private static final String GUN_CLASS = "com.tacz.guns.api.item.IGun";
    /** TACZ 的枪械脚本 API（服务端侧），用来读「弹匣上限」。 */
    private static final String SCRIPT_API_CLASS = "com.tacz.guns.item.ModernKineticGunScriptAPI";

    /**
     * 背包直读枪的「虚拟备弹」目标量。
     * <p>
     * 与 TACZ 自带的 {@code /tacz dummy <目标> <数量>} 用的是同一条通道
     * （{@code IGun#setDummyAmmoAmount}，官方命令也只调它、不碰 {@code MaxDummyAmmo}）。
     * 9999 足够任何射速打到下一次补齐。
     */
    private static final int DUMMY_AMMO = 9999;

    /** TACZ 是否已确认不可用（解析失败后不再重复尝试）。 */
    private static volatile boolean unavailable;

    // —— 反射句柄（解析成功后一直复用）——
    private static Class<?> gunClass;
    private static Constructor<?> scriptApiCtor;
    private static Method scriptApiSetItem;
    private static Method scriptApiGetMaxAmmo;
    private static Method getCurrentAmmo;
    private static Method setCurrentAmmo;
    private static Method useInventoryAmmo;
    private static Method getDummyAmmoAmount;
    private static Method setDummyAmmoAmount;
    private static Method hasHeatData;
    private static Method getHeatAmount;
    private static Method setHeatAmount;
    private static Method isOverheatLocked;
    private static Method setOverheatLocked;

    /** {@code ModernKineticGunScriptAPI#getShooter()}，给注入点用；解析失败后为 null 且不再重试。 */
    private static volatile Method scriptApiGetShooter;
    private static volatile boolean shooterUnavailable;

    private TaczCompat() {}

    // ========== 供 Mixin 调用 ==========

    /** 无限子弹是否对该射手生效（纯 Capability 查询，不反射、不分配对象）。 */
    public static boolean isInfiniteAmmoActive(LivingEntity shooter) {
        return CompatToggles.infiniteAmmo(shooter);
    }

    /** 零热量是否对该射手生效。 */
    public static boolean isNoHeatActive(LivingEntity shooter) {
        return CompatToggles.noHeat(shooter);
    }

    /** 无后坐力是否对该射手生效。 */
    public static boolean isNoRecoilActive(LivingEntity shooter) {
        return CompatToggles.noRecoil(shooter);
    }

    /**
     * 从 {@code ModernKineticGunScriptAPI} 实例上取「当前射手」。
     * <p>
     * 注入点用不了 Mixin 的 {@code @Shadow}（影子解析失败是应用期硬错误，{@code require = 0}
     * 兜不住，TACZ 一改名就变成启动崩溃），所以改成运行时反射：解析不到、或调用抛异常时
     * 统一返回 {@code null}（调用方据此当作「没解锁」），代价只是这条联动失效。
     *
     * @param scriptApi TACZ 的 {@code ModernKineticGunScriptAPI} 实例（注入点里的 {@code this}）
     * @return 射手；取不到时 {@code null}
     */
    public static LivingEntity shooterOf(Object scriptApi) {
        if (scriptApi == null || shooterUnavailable) return null;

        Method getter = scriptApiGetShooter;
        if (getter == null) {
            synchronized (TaczCompat.class) {
                if (shooterUnavailable) return null;
                getter = scriptApiGetShooter;
                if (getter == null) {
                    try {
                        getter = scriptApi.getClass().getMethod("getShooter");
                    } catch (Throwable t) {
                        shooterUnavailable = true;
                        return null;
                    }
                    scriptApiGetShooter = getter;
                }
            }
        }

        try {
            Object shooter = getter.invoke(scriptApi);
            return shooter instanceof LivingEntity living ? living : null;
        } catch (Throwable t) {
            return null;
        }
    }

    // ========== 每 tick 的「补满弹匣 / 清空热量」 ==========

    /**
     * 每个玩家 tick 调用一次（由 {@code UtilityHandler} 按固定间隔驱动）。
     * <p>
     * 两条 TACZ 联动都从这里驱动（各自独立判定）。两条都没解锁、或未安装 TACZ 时直接返回：
     * 不产生任何背包扫描开销，也不写任何数据组件。
     */
    public static void onTick(ServerPlayer player, PlayerStats stats) {
        boolean infiniteAmmo = stats.isToggleActive("infinite_ammo");
        boolean noHeat = stats.isToggleActive("no_heat");
        if (!infiniteAmmo && !noHeat) return;
        if (!resolve()) return;

        Inventory inventory = player.getInventory();
        handleHeld(inventory.getSelected(), infiniteAmmo, noHeat);
        for (ItemStack stack : inventory.offhand) {
            handleHeld(stack, infiniteAmmo, noHeat);
        }
    }

    private static void handleHeld(ItemStack stack, boolean infiniteAmmo, boolean noHeat) {
        if (infiniteAmmo) {
            fillMagazine(stack);
        }
        if (noHeat) {
            zeroHeat(stack);
        }
    }

    /** 把一把枪的弹匣补到上限；不是枪、已是满的、或数据读不出来时什么都不做。 */
    private static void fillMagazine(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !gunClass.isInstance(stack.getItem())) return;
        Object gun = stack.getItem();
        try {
            if ((Boolean) useInventoryAmmo.invoke(gun, stack)) {
                // 背包直读（FeedType.INVENTORY，如转管机枪）的枪没有弹匣概念，
                // 它问的是「背包里有没有对应弹药」—— 走模组自己的「虚拟备弹」通道喂它，见 fillDummyAmmo
                fillDummyAmmo(gun, stack);
                return;
            }

            // 弹匣上限要带上扩容弹匣等配件的影响，只能问 TACZ 自己
            Object scriptApi = scriptApiCtor.newInstance();
            scriptApiSetItem.invoke(scriptApi, stack);
            int max = (Integer) scriptApiGetMaxAmmo.invoke(scriptApi);
            if (max <= 0) return;

            int current = (Integer) getCurrentAmmo.invoke(gun, stack);
            if (current >= max) return;                    // 已经是满的：不重复写数据，避免每 tick 标脏同步

            setCurrentAmmo.invoke(gun, stack, max);
        } catch (Throwable ignored) {
            // 枪械数据缺失 / TACZ 版本 API 有出入：跳过这把枪，不影响其它功能
        }
    }

    /**
     * 给<b>背包直读</b>的枪塞「虚拟备弹」（TACZ 自己的机制，数据组件键 {@code DummyAmmo}）。
     * <p>
     * 不加这一步的话，这种枪在背包里没有对应弹药时客户端 HUD / 动画状态会当成空仓；
     * 而 TACZ 的几个判定点 —— {@code ModernKineticGunScriptAPI#hasAmmoToConsume}、
     * {@code #consumeAmmoFromPlayer}、{@code AbstractGunItem#hasInventoryAmmo} ——
     * 都会在枪上带着虚拟备弹时改走虚拟池，于是「一发实弹都没有」也能一直打，且不扣背包。
     * <p>
     * 值与用法对齐 TACZ 自带命令 {@code /tacz dummy <目标> <数量>}：只调 {@code setDummyAmmoAmount}，
     * 不碰 {@code MaxDummyAmmo}（官方命令也没碰）。
     */
    private static void fillDummyAmmo(Object gun, ItemStack stack) throws ReflectiveOperationException {
        if ((Integer) getDummyAmmoAmount.invoke(gun, stack) >= DUMMY_AMMO) return;   // 够了就不写
        setDummyAmmoAmount.invoke(gun, stack, DUMMY_AMMO);
    }

    /**
     * 把一把枪的热量清零、并解除「过热锁」。
     * <p>
     * 只有带热量数据的枪（机枪那类）才会写：没有热量数据的枪连组件都不碰。
     * 已经是 0 且未锁定时不重复写 —— 否则每 5 tick 都会把物品标脏、反复同步给客户端。
     * <p>
     * 这里负责的是「本来就热了 / 被锁了」的状态（装上属性、或枪是捡来的），
     * 击发时新产生的热量由注入点直接掐掉（见 {@code mixin/TaczGunScriptApiMixin}），
     * 所以 HUD 上的热量条不会有「先涨后掉」的闪动。
     */
    private static void zeroHeat(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !gunClass.isInstance(stack.getItem())) return;
        Object gun = stack.getItem();
        try {
            if (!(Boolean) hasHeatData.invoke(gun, stack)) return;

            if ((Float) getHeatAmount.invoke(gun, stack) > 0f) {
                setHeatAmount.invoke(gun, stack, 0f);
            }
            if ((Boolean) isOverheatLocked.invoke(gun, stack)) {
                setOverheatLocked.invoke(gun, stack, false);
            }
        } catch (Throwable ignored) {
            // 同上：读不出来就跳过这把枪
        }
    }

    // ========== 反射解析 ==========

    private static boolean resolve() {
        if (unavailable) return false;
        if (gunClass != null) return true;

        synchronized (TaczCompat.class) {
            if (unavailable) return false;
            if (gunClass != null) return true;
            try {
                Class<?> gun = Class.forName(GUN_CLASS);
                Class<?> scriptApi = Class.forName(SCRIPT_API_CLASS);

                getCurrentAmmo = gun.getMethod("getCurrentAmmoCount", ItemStack.class);
                setCurrentAmmo = gun.getMethod("setCurrentAmmoCount", ItemStack.class, int.class);
                useInventoryAmmo = gun.getMethod("useInventoryAmmo", ItemStack.class);
                getDummyAmmoAmount = gun.getMethod("getDummyAmmoAmount", ItemStack.class);
                setDummyAmmoAmount = gun.getMethod("setDummyAmmoAmount", ItemStack.class, int.class);
                hasHeatData = gun.getMethod("hasHeatData", ItemStack.class);
                getHeatAmount = gun.getMethod("getHeatAmount", ItemStack.class);
                setHeatAmount = gun.getMethod("setHeatAmount", ItemStack.class, float.class);
                isOverheatLocked = gun.getMethod("isOverheatLocked", ItemStack.class);
                setOverheatLocked = gun.getMethod("setOverheatLocked", ItemStack.class, boolean.class);
                scriptApiCtor = scriptApi.getDeclaredConstructor();
                scriptApiSetItem = scriptApi.getMethod("setItemStack", ItemStack.class);
                scriptApiGetMaxAmmo = scriptApi.getMethod("getMaxAmmoCount");

                gunClass = gun;
                return true;
            } catch (Throwable t) {
                unavailable = true;
                return false;
            }
        }
    }
}
