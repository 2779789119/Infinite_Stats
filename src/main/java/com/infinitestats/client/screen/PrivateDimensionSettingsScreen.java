package com.infinitestats.client.screen;

import com.infinitestats.network.NetworkHandler;
import com.infinitestats.network.UpdatePrivateDimensionSettingsPacket;
import com.infinitestats.world.PrivateDimensionState;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import com.infinitestats.client.ui.EditorUi;

/**
 * 私人维度设置面板（从传送点面板右上角的「设置」进入）。
 *
 * <h2>数据从哪来</h2>
 * 全部读 {@link PrivateDimensionState}（登录时由服务端同步过来，单人游戏里两端同一份）。
 * 点一下开关先改本地值让界面立刻响应，再把整份设置发给服务端；
 * 服务端存盘后广播回来，以服务端那份为准。
 *
 * <h2>为什么说明里要写「对整个私人维度生效」</h2>
 * 私人维度是「一个维度、每人一块区域」，这些规则天生是维度级的 ——
 * 多人服里一个人关掉刷怪，其他人也一起没怪。写清楚避免误解。
 */
public class PrivateDimensionSettingsScreen extends PanelScreen {

    private static final int W = 420;
    private static final int H = 430;

    private static final int ROW_Y0 = 38;
    private static final int ROW_H = 26;
    /** 控件右边界（面板坐标）。 */
    private static final int RIGHT = W - 16;
    /** 开关按钮宽。 */
    private static final int TOGGLE_W = 64;
    private static final int CTRL_H = 20;

    /** 左列：行标签。 */
    private static final String[] ROW_KEYS = {
            "gui.infinitestats.pd_monster",
            "gui.infinitestats.pd_creature",
            "gui.infinitestats.pd_fixed_time",
            "gui.infinitestats.pd_time",
            "gui.infinitestats.pd_weather",
            "gui.infinitestats.pd_explosion",
            "gui.infinitestats.pd_explosion_blocks",
            "gui.infinitestats.pd_fire",
            "gui.infinitestats.pd_hunger",
            "gui.infinitestats.pd_flight",
            "gui.infinitestats.pd_force_load",
            "gui.infinitestats.pd_spawn_ban"
    };

    private static final int BG_PANEL = 0xE81A1A2E;
    private static final int TEXT_PRIMARY = 0xFFE2E8F0;
    private static final int TEXT_SECONDARY = 0xFF94A3B8;
    private static final int TEXT_GOLD = 0xFFFFD166;
    private static final int DIVIDER = 0x30252535;

    private final Screen parent;

    private Button monsterBtn;
    private Button creatureBtn;
    private Button fixedTimeBtn;
    private Button timeMinusBtn;
    private Button timePlusBtn;
    private Button weatherBtn;
    private Button explosionBtn;
    private Button breaksBlocksBtn;
    private Button fireBtn;
    private Button hungerBtn;
    private Button flightBtn;
    private Button forceLoadBtn;
    private Button spawnBanBtn;

    /** 上次刷新时的状态签名，见 {@link #signature()}。 */
    private int lastSignature = -1;

    public PrivateDimensionSettingsScreen(Screen parent) {
        super(Component.translatable("screen.infinitestats.pd_settings"));
        this.parent = parent;
    }

    @Override
    protected int panelW() {
        return W;
    }

    @Override
    protected int panelH() {
        return H;
    }

    @Override
    protected void init() {
        super.init();

        // 第 1 行：敌对生物
        monsterBtn = addRenderableWidget(Button.builder(Component.empty(), b -> {
            PrivateDimensionState.monsterSpawning = !PrivateDimensionState.monsterSpawning;
            pushAll();
            refresh();
        }).bounds(leftPos + RIGHT - TOGGLE_W, rowY(0), TOGGLE_W, CTRL_H).build());

        // 第 2 行：被动生物
        creatureBtn = addRenderableWidget(Button.builder(Component.empty(), b -> {
            PrivateDimensionState.creatureSpawning = !PrivateDimensionState.creatureSpawning;
            pushAll();
            refresh();
        }).bounds(leftPos + RIGHT - TOGGLE_W, rowY(1), TOGGLE_W, CTRL_H).build());

        // 第 3 行：固定时间开关
        fixedTimeBtn = addRenderableWidget(Button.builder(Component.empty(), b -> {
            PrivateDimensionState.fixedTime = !PrivateDimensionState.fixedTime;
            pushAll();
            refresh();
        }).bounds(leftPos + RIGHT - TOGGLE_W, rowY(2), TOGGLE_W, CTRL_H).build());

        // 第 4 行：时间 - / +（每小时一格）
        timeMinusBtn = addRenderableWidget(Button.builder(Component.literal("-"), b -> {
            PrivateDimensionState.fixedDayTime = (PrivateDimensionState.fixedDayTime + 23000L) % 24000L;
            pushAll();
            refresh();
        }).bounds(leftPos + RIGHT - 160, rowY(3), 24, CTRL_H).build());
        timePlusBtn = addRenderableWidget(Button.builder(Component.literal("+"), b -> {
            PrivateDimensionState.fixedDayTime = (PrivateDimensionState.fixedDayTime + 1000L) % 24000L;
            pushAll();
            refresh();
        }).bounds(leftPos + RIGHT - 24, rowY(3), 24, CTRL_H).build());

        // 第 5 行：天气（跟随主世界 → 晴 → 雨 → 雷暴 循环）
        weatherBtn = addRenderableWidget(Button.builder(Component.empty(), b -> {
            PrivateDimensionState.weatherMode = (PrivateDimensionState.weatherMode + 1) % 4;
            pushAll();
            refresh();
        }).bounds(leftPos + RIGHT - 160, rowY(4), 160, CTRL_H).build());

        // 第 6 行：允许爆炸
        explosionBtn = addRenderableWidget(Button.builder(Component.empty(), b -> {
            PrivateDimensionState.allowExplosion = !PrivateDimensionState.allowExplosion;
            pushAll();
            refresh();
        }).bounds(leftPos + RIGHT - TOGGLE_W, rowY(5), TOGGLE_W, CTRL_H).build());

        // 第 7 行：爆炸破坏地形
        breaksBlocksBtn = addRenderableWidget(Button.builder(Component.empty(), b -> {
            PrivateDimensionState.explosionBreaksBlocks = !PrivateDimensionState.explosionBreaksBlocks;
            pushAll();
            refresh();
        }).bounds(leftPos + RIGHT - TOGGLE_W, rowY(6), TOGGLE_W, CTRL_H).build());

        // 第 8 行：火焰蔓延
        fireBtn = addRenderableWidget(Button.builder(Component.empty(), b -> {
            PrivateDimensionState.fireSpread = !PrivateDimensionState.fireSpread;
            pushAll();
            refresh();
        }).bounds(leftPos + RIGHT - TOGGLE_W, rowY(7), TOGGLE_W, CTRL_H).build());

        // 第 9 行：饥饿消耗
        hungerBtn = addRenderableWidget(Button.builder(Component.empty(), b -> {
            PrivateDimensionState.hunger = !PrivateDimensionState.hunger;
            pushAll();
            refresh();
        }).bounds(leftPos + RIGHT - TOGGLE_W, rowY(8), TOGGLE_W, CTRL_H).build());

        // 第 10 行：允许飞行
        flightBtn = addRenderableWidget(Button.builder(Component.empty(), b -> {
            PrivateDimensionState.allowFlight = !PrivateDimensionState.allowFlight;
            // 关掉飞行时如果正在飞，服务端会在下一 tick 把人放下来
            pushAll();
            refresh();
        }).bounds(leftPos + RIGHT - TOGGLE_W, rowY(9), TOGGLE_W, CTRL_H).build());

        // 第 11 行：强加载
        forceLoadBtn = addRenderableWidget(Button.builder(Component.empty(), b -> {
            PrivateDimensionState.forceLoading = !PrivateDimensionState.forceLoading;
            pushAll();
            refresh();
        }).bounds(leftPos + RIGHT - TOGGLE_W, rowY(10), TOGGLE_W, CTRL_H).build());

        // 第 12 行：禁止生成表（点开逐项勾选）
        spawnBanBtn = addRenderableWidget(Button.builder(Component.empty(), b -> {
            if (minecraft != null) {
                minecraft.setScreen(new PrivateDimensionSpawnBanScreen(this));
            }
        }).bounds(leftPos + RIGHT - 160, rowY(11), 160, CTRL_H).build());

        addRenderableWidget(Button.builder(Component.translatable("button.infinitestats.pd_done"),
                b -> onClose()).bounds(leftPos + W / 2 - 60, topPos + H - 60, 120, CTRL_H).build());

        refresh();
    }

    private int rowY(int row) {
        return topPos + ROW_Y0 + row * ROW_H;
    }

    /** 每 tick 比对一次状态：多人时别人改了设置、服务端广播回来后才需要重建按钮文字。 */
    @Override
    public void tick() {
        super.tick();
        if (signature() != lastSignature) {
            refresh();
        }
    }

    /** 把全部设置（含禁止生成表的条目数）压进一个 int，用来判断「有没有必要刷新界面」。 */
    private static int signature() {
        return (PrivateDimensionState.monsterSpawning ? 1 : 0)
                | (PrivateDimensionState.creatureSpawning ? 2 : 0)
                | (PrivateDimensionState.fixedTime ? 4 : 0)
                | (PrivateDimensionState.allowExplosion ? 8 : 0)
                | (PrivateDimensionState.explosionBreaksBlocks ? 16 : 0)
                | (PrivateDimensionState.fireSpread ? 32 : 0)
                | (PrivateDimensionState.hunger ? 64 : 0)
                | (PrivateDimensionState.weatherMode << 7)
                | ((int) (PrivateDimensionState.fixedDayTime / 1000L) << 10)
                | (PrivateDimensionState.allowFlight ? 1 << 15 : 0)
                | (PrivateDimensionState.forceLoading ? 1 << 16 : 0)
                | (PrivateDimensionState.bannedSpawns.size() << 17);
    }

    /** 把本地这份设置发给服务端（服务端保存后会把权威值广播回来）。 */
    static void pushAll() {
        pushAll(PrivateDimensionState.bannedSpawns);
    }

    /**
     * 整份设置发包，附上指定的禁止生成表。
     * <p>
     * 「禁止生成表」界面改的是它自己那份勾选（还没写进 {@link PrivateDimensionState}），
     * 所以必须把新集合一起传进来，而不是读全局状态。
     */
    static void pushAll(java.util.Collection<String> bannedSpawns) {
        NetworkHandler.CHANNEL.sendToServer(new UpdatePrivateDimensionSettingsPacket(
                PrivateDimensionState.monsterSpawning,
                PrivateDimensionState.creatureSpawning,
                PrivateDimensionState.fixedTime,
                (int) PrivateDimensionState.fixedDayTime,
                PrivateDimensionState.weatherMode,
                PrivateDimensionState.allowExplosion,
                PrivateDimensionState.explosionBreaksBlocks,
                PrivateDimensionState.fireSpread,
                PrivateDimensionState.hunger,
                PrivateDimensionState.allowFlight,
                PrivateDimensionState.forceLoading,
                new java.util.ArrayList<>(bannedSpawns)));
    }

    /** 按当前状态刷新所有按钮的文字与可用性（本地改完立即调一次）。 */
    private void refresh() {
        if (monsterBtn == null) return;
        monsterBtn.setMessage(onOff(PrivateDimensionState.monsterSpawning));
        creatureBtn.setMessage(onOff(PrivateDimensionState.creatureSpawning));
        fixedTimeBtn.setMessage(onOff(PrivateDimensionState.fixedTime));

        boolean timeEnabled = PrivateDimensionState.fixedTime;
        timeMinusBtn.active = timeEnabled;
        timePlusBtn.active = timeEnabled;

        weatherBtn.setMessage(weatherLabel());

        explosionBtn.setMessage(onOff(PrivateDimensionState.allowExplosion));
        breaksBlocksBtn.setMessage(onOff(PrivateDimensionState.explosionBreaksBlocks));
        // 连爆炸都不允许时，「破坏地形」没有意义
        breaksBlocksBtn.active = PrivateDimensionState.allowExplosion;

        fireBtn.setMessage(onOff(PrivateDimensionState.fireSpread));
        hungerBtn.setMessage(onOff(PrivateDimensionState.hunger));
        flightBtn.setMessage(onOff(PrivateDimensionState.allowFlight));
        forceLoadBtn.setMessage(onOff(PrivateDimensionState.forceLoading));
        if (spawnBanBtn != null) {
            spawnBanBtn.setMessage(Component.translatable("gui.infinitestats.pd_spawn_ban.count",
                    PrivateDimensionState.bannedSpawns.size()));
        }
        lastSignature = signature();
    }

    private static Component onOff(boolean value) {
        return Component.translatable(value ? "gui.infinitestats.pd_on" : "gui.infinitestats.pd_off");
    }

    private static Component weatherLabel() {
        return Component.translatable("gui.infinitestats.pd_weather." + switch (PrivateDimensionState.weatherMode) {
            case PrivateDimensionState.WEATHER_CLEAR -> "clear";
            case PrivateDimensionState.WEATHER_RAIN -> "rain";
            case PrivateDimensionState.WEATHER_THUNDER -> "thunder";
            default -> "follow";
        });
    }

    /** tick 0 = 游戏内 06:00，1000 tick = 1 小时。 */
    private static String formatTime(long ticks) {
        int hours = (int) (((ticks / 1000L) + 6L) % 24L);
        int minutes = (int) ((ticks % 1000L) * 60L / 1000L);
        return String.format("%02d:%02d", hours, minutes);
    }

    @Override
    protected void renderPanel(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(leftPos - 2, topPos - 2, leftPos + W + 2, topPos + H + 2, 0x403B82F6);
        graphics.fill(leftPos - 1, topPos - 1, leftPos + W + 1, topPos + H + 1, 0xFF1E293B);
        graphics.fill(leftPos, topPos, leftPos + W, topPos + H, BG_PANEL);

        graphics.drawCenteredString(font, Component.translatable("screen.infinitestats.pd_settings").getString(),
                leftPos + W / 2, topPos + 8, TEXT_GOLD);
        graphics.drawCenteredString(font,
                EditorUi.ellipsize(font, Component.translatable("gui.infinitestats.pd_scope").getString(), W - 24),
                leftPos + W / 2, topPos + 22, TEXT_SECONDARY);

        for (int i = 0; i < ROW_KEYS.length; i++) {
            int y = rowY(i);
            if (i > 0) {
                graphics.fill(leftPos + 14, y - 4, leftPos + W - 14, y - 3, DIVIDER);
            }
            graphics.drawString(font, Component.translatable(ROW_KEYS[i]).getString(),
                    leftPos + 16, y + 6, TEXT_PRIMARY);
        }

        // 时间值画在两个 - / + 按钮中间
        int timeRowY = rowY(3);
        int centerX = leftPos + RIGHT - 80;
        graphics.drawCenteredString(font, formatTime(PrivateDimensionState.fixedDayTime),
                centerX, timeRowY + 6,
                PrivateDimensionState.fixedTime ? TEXT_PRIMARY : TEXT_SECONDARY);

        graphics.drawCenteredString(font,
                EditorUi.ellipsize(font, Component.translatable("gui.infinitestats.pd_scope_hint").getString(), W - 24),
                leftPos + W / 2, topPos + H - 34, TEXT_SECONDARY);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void onClose() {
        super.onClose();
        if (minecraft != null) {
            minecraft.setScreen(parent);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return true;
    }
}
