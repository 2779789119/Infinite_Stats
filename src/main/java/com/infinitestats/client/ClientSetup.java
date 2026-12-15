package com.infinitestats.client;

import com.infinitestats.InfiniteStats;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;
import com.infinitestats.client.screen.ClothConfigScreen;

/**
 * 客户端初始化 - 注册按键映射
 */
@Mod.EventBusSubscriber(modid = InfiniteStats.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class ClientSetup {

    /**
     * 打开属性面板按键（默认P）
     */
    public static final KeyMapping OPEN_STATS_KEY = new KeyMapping(
            "key.infinitestats.open",
            GLFW.GLFW_KEY_P,
            "key.categories.infinitestats"
    );

    /**
     * 快速加点按键（默认+）
     */
    public static final KeyMapping QUICK_ADD_KEY = new KeyMapping(
            "key.infinitestats.quick_add",
            GLFW.GLFW_KEY_EQUAL,
            "key.categories.infinitestats"
    );

    /**
     * 开关 HUD 显示按键（默认 H）
     */
    public static final KeyMapping HUD_TOGGLE_KEY = new KeyMapping(
            "key.infinitestats.hud_toggle",
            GLFW.GLFW_KEY_H,
            "key.categories.infinitestats"
    );

    /**
     * 打开物品编辑器按键（默认 O）
     */
    public static final KeyMapping OPEN_ITEM_EDITOR_KEY = new KeyMapping(
            "key.infinitestats.item_editor",
            GLFW.GLFW_KEY_O,
            "key.categories.infinitestats"
    );

    /**
     * 打开成就管理器按键（默认 U）
     */
    public static final KeyMapping OPEN_ACHIEVEMENTS_KEY = new KeyMapping(
            "key.infinitestats.achievements",
            GLFW.GLFW_KEY_U,
            "key.categories.infinitestats"
    );

    /**
     * 打开传送点面板按键（默认 Y）
     */
    public static final KeyMapping OPEN_WAYPOINT_KEY = new KeyMapping(
            "key.infinitestats.waypoint",
            GLFW.GLFW_KEY_Y,
            "key.categories.infinitestats"
    );

    /**
     * 打开随身工具面板按键（默认 G）
     */
    public static final KeyMapping OPEN_TOOLS_KEY = new KeyMapping(
            "key.infinitestats.tools",
            GLFW.GLFW_KEY_G,
            "key.categories.infinitestats"
    );

    /**
     * 打开「无尽背包」按键（默认 B）
     */
    public static final KeyMapping OPEN_BAG_KEY = new KeyMapping(
            "key.infinitestats.bag",
            GLFW.GLFW_KEY_B,
            "key.categories.infinitestats"
    );

    /**
     * 鞘翅加速按键（默认空格）：滑翔时按住，沿视线方向持续加速。
     */
    public static final KeyMapping ELYTRA_BOOST_KEY = new KeyMapping(
            "key.infinitestats.elytra_boost",
            GLFW.GLFW_KEY_SPACE,
            "key.categories.infinitestats"
    );

    @SubscribeEvent
    public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        event.register(OPEN_STATS_KEY);
        event.register(QUICK_ADD_KEY);
        event.register(HUD_TOGGLE_KEY);
        event.register(OPEN_ITEM_EDITOR_KEY);
        event.register(OPEN_ACHIEVEMENTS_KEY);
        event.register(OPEN_WAYPOINT_KEY);
        event.register(OPEN_TOOLS_KEY);
        event.register(OPEN_BAG_KEY);
        event.register(ELYTRA_BOOST_KEY);
    }

    /**
     * 注册「模组列表 → 本模组 → Config」按钮的配置界面工厂。
     * Forge 只有在模组自己注册了这个工厂时，Config 按钮才会亮起。
     */
    public static void registerConfigScreen() {
        net.minecraftforge.fml.ModLoadingContext.get().registerExtensionPoint(
                net.minecraftforge.client.ConfigScreenHandler.ConfigScreenFactory.class,
                () -> new net.minecraftforge.client.ConfigScreenHandler.ConfigScreenFactory(
                        (net.minecraft.client.gui.screens.Screen parent) -> {
                            try {
                                return ClothConfigScreen.create(parent);
                            } catch (Throwable t) {
                                return null; // Cloth Config 未安装等异常情况
                            }
                        }));
    }
}