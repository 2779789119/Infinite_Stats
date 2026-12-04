package com.infinitestats.compat.emi;

import dev.emi.emi.api.EmiEntrypoint;
import dev.emi.emi.api.EmiPlugin;
import dev.emi.emi.api.EmiRegistry;
import dev.emi.emi.api.recipe.handler.EmiRecipeHandler;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AbstractFurnaceMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraftforge.fml.loading.FMLEnvironment;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

/**
 * EMI 插件入口（Forge 侧靠 {@code @EmiEntrypoint} 注解被发现）。
 * <p>
 * 把原版几个「能摆材料」的面板换成会认<b>无尽背包</b>的处理器：
 * 工作台 3×3、玩家物品栏 2×2、熔炉 / 高炉 / 烟熏炉、切石机。
 * 酿造台、铁砧、锻造台没有「按配方摆材料」这回事，不接管。
 *
 * <h2>为什么要把自己挪到列表最前面</h2>
 * EMI 的 {@code EmiRecipeFiller.handlers} 是「菜单类型 → 处理器列表」，注册是<b>追加</b>；
 * 而 {@code getFirstValidHandler} 取列表里<b>第一个支持该配方</b>的处理器。EMI 自带的
 * 工作台 / 熔炉 / 切石机处理器先注册、也支持这些配方，所以我们追加进去的永远轮不到 ——
 * 注册完必须把自己的挪到 index 0。挪不动（EMI 内部改名）就只注册不移位，
 * 表现为「+ 按钮照旧只认物品栏」，不会崩。
 * <p>
 * 注册逻辑压在内嵌类里并用 {@link FMLEnvironment#dist} 挡住专用服务器：EMI 的插件在服务端也会被
 * 加载，而处理器引用客户端类，专用服务器上没有那些类。
 */
@EmiEntrypoint
public class InfiniteStatsEmiPlugin implements EmiPlugin {

    @Override
    public void register(EmiRegistry registry) {
        if (!FMLEnvironment.dist.isClient()) return;
        ClientImpl.register(registry);
    }

    private static final class ClientImpl {

        private static final String FILLER = "dev.emi.emi.registry.EmiRecipeFiller";

        private ClientImpl() {
        }

        static void register(EmiRegistry registry) {
            install(registry, MenuType.CRAFTING, new BagCraftingHandler());
            // 玩家物品栏没有 MenuType，EMI 把它挂在 null 键上
            install(registry, null, new BagInventoryCraftingHandler());
            // 三个炉子都继承 AbstractFurnaceMenu，共用同一个处理器；键仍然是各自的 MenuType
            install(registry, cookingType(MenuType.FURNACE), new BagCookingHandler());
            install(registry, cookingType(MenuType.BLAST_FURNACE), new BagCookingHandler());
            install(registry, cookingType(MenuType.SMOKER), new BagCookingHandler());
            install(registry, MenuType.STONECUTTER, new BagStonecuttingHandler());
        }

        /** 泛型只是编译期的事：处理器按 AbstractFurnaceMenu 写，键仍是具体炉子的 MenuType。 */
        @SuppressWarnings("unchecked")
        private static MenuType<AbstractFurnaceMenu> cookingType(MenuType<?> type) {
            return (MenuType<AbstractFurnaceMenu>) type;
        }

        private static <T extends AbstractContainerMenu> void install(EmiRegistry registry,
                                                                     MenuType<T> type,
                                                                     EmiRecipeHandler<T> handler) {
            try {
                registry.addRecipeHandler(type, handler);
                promote(handler, type);
            } catch (Throwable ignored) {
                // EMI 版本差异 / 注册表已冻结：退回 EMI 自带处理器，不影响游戏
            }
        }

        /**
         * 把自己的处理器挪到该菜单类型的列表最前面。
         * <p>
         * 走反射而不是编译期引用：这是 EMI 的内部注册表，写进签名就等于把模组绑死在某个版本上；
         * 找不到 / 结构变了就安静放弃。
         */
        private static void promote(Object handler, MenuType<?> type) {
            try {
                Class<?> filler = Class.forName(FILLER);
                Field field = filler.getField("handlers");
                Object raw = field.get(null);
                if (!(raw instanceof Map<?, ?> map)) return;
                Object listObj = map.get(type);
                if (!(listObj instanceof List<?>)) return;
                @SuppressWarnings("unchecked")
                List<Object> list = (List<Object>) listObj;
                if (list.remove(handler)) list.add(0, handler);
            } catch (Throwable ignored) {
                // 内部结构变了：保持原样即可
            }
        }
    }
}
