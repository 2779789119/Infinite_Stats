package com.infinitestats.client;

import com.infinitestats.network.NetworkHandler;
import com.infinitestats.network.PortableStationOpenPacket;
import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.PlayerStatsProvider;
import com.infinitestats.stats.StatType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/**
 * 随身工具面板 —— 所有「随身站点」的统一入口。
 * <p>
 * 属性面板页脚只留这一个按钮，站点的开关也在这里：<b>左键 = 打开（未解锁则尝试花 1 点解锁）</b>，
 * <b>右键 = 开启 / 关闭</b>。这样属性面板不必为每个站点各摆一个按钮，也不会因为站点变多而挤爆页脚。
 * <p>
 * 打开 / 关闭都走服务端：打开前服务端会再校验一次属性是否激活，因此这里的状态只是展示，
 * 改不了真正能不能用。
 */
public class PortableToolsScreen extends PanelScreen {

    // ======================== 布局 ========================

    private static final int GUI_W = 380;
    private static final int GUI_H = 272;
    private static final int HINT_Y = EditorUi.HEADER_H + 4;    // 28
    private static final int LIST_Y = HINT_Y + 22;              // 50
    private static final int ROW_H = 20;
    /** 可见行数：站点再多也只在列表里滚动，不会顶出面板。 */
    private static final int VISIBLE_ROWS = 9;
    private static final int LIST_H = VISIBLE_ROWS * ROW_H;
    private static final int FOOTER_Y = LIST_Y + LIST_H + 8;
    private static final int FOOTER_H = 20;

    /** 一个随身站点：属性 id + 图标 + 打开方式。 */
    private record Station(String statId, ItemStack icon, OpenKind kind) {}

    /** 打开方式：原版菜单自建包（工作台 / 熔炉 / 铁砧）或统一随身站点包。 */
    private enum OpenKind { CRAFTING, FURNACE, ANVIL, STATION, BAG }

    private static final List<Station> STATIONS = List.of(
            new Station("item_bag", new ItemStack(Items.BUNDLE), OpenKind.BAG),
            new Station("portable_crafting", new ItemStack(Items.CRAFTING_TABLE), OpenKind.CRAFTING),
            new Station("portable_furnace", new ItemStack(Items.FURNACE), OpenKind.FURNACE),
            new Station("portable_anvil", new ItemStack(Items.ANVIL), OpenKind.ANVIL),
            new Station("portable_ender_chest", new ItemStack(Items.ENDER_CHEST), OpenKind.STATION),
            new Station("portable_smithing", new ItemStack(Items.SMITHING_TABLE), OpenKind.STATION),
            new Station("portable_stonecutter", new ItemStack(Items.STONECUTTER), OpenKind.STATION),
            new Station("portable_loom", new ItemStack(Items.LOOM), OpenKind.STATION),
            new Station("portable_cartography", new ItemStack(Items.CARTOGRAPHY_TABLE), OpenKind.STATION),
            new Station("portable_grindstone", new ItemStack(Items.GRINDSTONE), OpenKind.STATION),
            new Station("portable_brewing", new ItemStack(Items.BREWING_STAND), OpenKind.STATION),
            new Station("portable_enchanting", new ItemStack(Items.ENCHANTING_TABLE), OpenKind.STATION)
    );

    // ======================== 状态 ========================

    private int leftPos;
    private int topPos;
    private int hoveredRow = -1;
    private long lastSoundTick;
    private String statusMsg = "";
    private long statusUntil;

    /** 当前滚到第几行（站点多于可见行数时用）。 */
    private int scrollRow;
    private int maxScrollRow;

    public PortableToolsScreen() {
        super(Component.translatable("screen.infinitestats.portable_tools"));
    }

    @Override
    protected int panelW() {
        return GUI_W;
    }

    @Override
    protected int panelH() {
        return GUI_H;
    }

    @Override
    protected void init() {
        super.init();
        // 面板坐标从 (0,0) 起：居中、缩放与拖动都由 PanelScreen 负责
        leftPos = 0;
        topPos = 0;

        // 底栏：全部解锁 / 全部关闭 / 完成
        addRenderableWidget(Button.builder(
                        Component.translatable("gui.infinitestats.tools.unlock_all"),
                        b -> unlockAll())
                .bounds(leftPos + EditorUi.GAP, topPos + FOOTER_Y, 100, FOOTER_H).build());
        addRenderableWidget(Button.builder(
                        Component.translatable("gui.infinitestats.tools.lock_all"),
                        b -> lockAll())
                .bounds(leftPos + EditorUi.GAP + 104, topPos + FOOTER_Y, 100, FOOTER_H).build());
        addRenderableWidget(Button.builder(
                        Component.translatable("screen.infinitestats.portable_tools.done"),
                        b -> onClose())
                .bounds(leftPos + GUI_W - EditorUi.GAP - 80, topPos + FOOTER_Y, 80, FOOTER_H).build());

        maxScrollRow = Math.max(0, STATIONS.size() - VISIBLE_ROWS);
        scrollRow = net.minecraft.util.Mth.clamp(scrollRow, 0, maxScrollRow);
    }

    /**
     * 一键解锁全部随身工具：点数够就一直开到底，不够就停在买不起的那一个，
     * 已经解锁的跳过（不重复扣点）。
     */
    private void unlockAll() {
        PlayerStats stats = statsOrNull();
        if (stats == null) return;
        playClick();
        int unlocked = 0;
        for (Station station : STATIONS) {
            if (isActive(stats, station.statId())) continue;
            StatType stat = StatType.fromId(station.statId());
            if (stat == null) continue;
            // 点数投满了却仍不可用 → 是「功能开关」把整条关掉了，跳过
            if (stats.getStatLevel(stat) >= stat.getMaxLevel()) continue;

            long needed = Math.max(1, stat.getMaxLevel() - stats.getStatLevel(stat));
            if (stats.getAvailablePoints() < needed) continue;
            if (!stats.addPoints(stat, needed)) continue;

            NetworkHandler.CHANNEL.sendToServer(new NetworkHandler.ModifyStatPacket(station.statId(), needed));
            unlocked++;
        }
        setStatus(unlocked > 0
                ? Component.translatable("gui.infinitestats.tools.unlocked_n", unlocked).getString()
                : Component.translatable("message.infinitestats.not_enough_points").getString());
        rebuildWidgets();
    }

    /** 一键关闭全部随身工具：把每条已经投进去的点数原样退回来。 */
    private void lockAll() {
        PlayerStats stats = statsOrNull();
        if (stats == null) return;
        playClick();
        int locked = 0;
        for (Station station : STATIONS) {
            StatType stat = StatType.fromId(station.statId());
            if (stat == null) continue;
            long level = stats.getStatLevel(stat);
            if (level <= 0) continue;
            if (!stats.removePoints(stat, level)) continue;

            NetworkHandler.CHANNEL.sendToServer(new NetworkHandler.ModifyStatPacket(station.statId(), -level));
            locked++;
        }
        if (locked > 0) {
            setStatus(Component.translatable("gui.infinitestats.tools.locked_n", locked).getString());
        }
        rebuildWidgets();
    }

    @Override
    public void onClose() {
        if (minecraft != null) minecraft.setScreen(new StatsScreen());
    }

    // ======================== 数据 ========================

    private static PlayerStats statsOrNull() {
        var player = Minecraft.getInstance().player;
        if (player == null) return null;
        return PlayerStatsProvider.of(player).orElse(null);
    }

    private static boolean isActive(PlayerStats stats, String statId) {
        return stats != null && stats.isToggleActive(statId);
    }

    /** 是否已投点（开关型：>= 1 点即激活）。 */
    private static long pointsOf(PlayerStats stats, String statId) {
        if (stats == null) return 0;
        StatType stat = StatType.fromId(statId);
        return stat == null ? 0 : stats.getStatLevel(stat);
    }

    // ======================== 交互 ========================

    /** 左键：已开启就打开，未开启则尝试花 1 点解锁。 */
    private void openOrUnlock(Station station) {
        PlayerStats stats = statsOrNull();
        if (stats == null) return;

        if (!isActive(stats, station.statId())) {
            StatType stat = StatType.fromId(station.statId());
            if (stat == null) return;
            long current = pointsOf(stats, station.statId());
            long needed = stat.getMaxLevel() - current;
            if (needed <= 0) needed = 1;
            if (stats.getAvailablePoints() < needed) {
                setStatus(Component.translatable(
                        "screen.infinitestats.portable_tools.no_points").getString());
                return;
            }
            playClick();
            NetworkHandler.CHANNEL.sendToServer(new NetworkHandler.ModifyStatPacket(station.statId(), needed));
            setStatus(Component.translatable(
                    "screen.infinitestats.portable_tools.unlocked").getString());
            return;
        }

        playClick();
        switch (station.kind()) {
            case CRAFTING -> NetworkHandler.CHANNEL.sendToServer(new NetworkHandler.CraftingOpenPacket());
            case FURNACE -> NetworkHandler.CHANNEL.sendToServer(new NetworkHandler.FurnaceOpenPacket());
            case ANVIL -> NetworkHandler.CHANNEL.sendToServer(new NetworkHandler.AnvilOpenPacket());
            case STATION -> NetworkHandler.CHANNEL.sendToServer(
                    new PortableStationOpenPacket(station.statId()));
            case BAG -> ItemBagScreen.requestOpen(com.infinitestats.menu.ItemBagMenu.PARENT_TOOLS);
        }
    }

    /** 右键：开启 / 关闭（开关型，1 点）。 */
    private void toggle(Station station) {
        PlayerStats stats = statsOrNull();
        if (stats == null) return;
        boolean active = isActive(stats, station.statId());
        if (!active) {
            openOrUnlock(station);
            return;
        }
        playClick();
        NetworkHandler.CHANNEL.sendToServer(new NetworkHandler.ModifyStatPacket(station.statId(), -1));
        setStatus(Component.translatable(
                "screen.infinitestats.portable_tools.disabled").getString());
    }

    private void setStatus(String msg) {
        statusMsg = msg;
        statusUntil = System.currentTimeMillis() + 2000;
    }

    // ======================== 绘制 ========================

    @Override
    protected void renderPanel(GuiGraphics g, int mx, int my, float pt) {

        EditorUi.panel(g, leftPos, topPos, GUI_W, GUI_H);
        EditorUi.title(g, font, leftPos, topPos, GUI_W, title.getString());

        PlayerStats stats = statsOrNull();
        g.drawString(font,
                Component.translatable("screen.infinitestats.portable_tools.hint").getString(),
                leftPos + EditorUi.GAP, topPos + HINT_Y, EditorUi.SECONDARY);
        String pts = Component.translatable("screen.infinitestats.portable_tools.points",
                stats == null ? 0 : stats.getAvailablePoints()).getString();
        g.drawString(font, pts, leftPos + GUI_W - EditorUi.GAP - font.width(pts),
                topPos + HINT_Y, EditorUi.GOLD);

        int listX = leftPos + EditorUi.GAP;
        // 右侧让出滚动条那一列：否则「点行」的命中区会把滚动条一起吃掉
        int listW = GUI_W - EditorUi.GAP * 2 - EditorUi.SCROLL_W;
        int ly = topPos + LIST_Y;
        EditorUi.dividerH(g, leftPos + 4, ly - 3, GUI_W - 8);

        hoveredRow = -1;
        for (int i = scrollRow; i < Math.min(STATIONS.size(), scrollRow + VISIBLE_ROWS); i++) {
            Station station = STATIONS.get(i);
            int y = ly + (i - scrollRow) * ROW_H;
            boolean hover = mx >= listX && mx < listX + listW && my >= y && my < y + ROW_H - 2;
            if (hover) hoveredRow = i;

            boolean active = isActive(stats, station.statId());
            g.fill(listX, y, listX + listW, y + ROW_H - 2,
                    hover ? EditorUi.BG_ROW_HOVER : EditorUi.BG_ROW);
            if (active) g.fill(listX, y, listX + 2, y + ROW_H - 2, EditorUi.ACCENT);

            g.renderItem(station.icon(), listX + 3, y + 1);

            g.drawString(font, Component.translatable("stat.infinitestats." + station.statId()).getString(),
                    listX + 24, y + 5, active ? EditorUi.ACCENT : EditorUi.PRIMARY);

            String state = Component.translatable(active
                    ? "screen.infinitestats.portable_tools.on"
                    : "screen.infinitestats.portable_tools.off").getString();
            g.drawString(font, state, listX + listW - font.width(state) - 6, y + 5,
                    active ? EditorUi.ACCENT : EditorUi.DANGER);
        }

        if (maxScrollRow > 0) {
            EditorUi.scrollbar(g, mx, my, leftPos + GUI_W - EditorUi.GAP - EditorUi.SCROLL_W,
                    ly, LIST_H - 2, scrollRow, maxScrollRow, VISIBLE_ROWS);
        }

        EditorUi.dividerH(g, leftPos + 4, ly + LIST_H - 2, GUI_W - 8);

        if (hoveredRow >= 0) {
            List<String> lines = new ArrayList<>();
            lines.add(Component.translatable(
                    "screen.infinitestats.portable_tools.row_tip").getString());
            queueTooltip(g, mx, my, lines, EditorUi.INFO);
        }

        if (System.currentTimeMillis() < statusUntil) {
            g.drawCenteredString(font, statusMsg, leftPos + GUI_W / 2,
                    topPos + GUI_H - 10, EditorUi.GOLD);
        }

    }

    // ======================== 输入 ========================

    @Override
    protected boolean onPanelClick(int mouseX, int mouseY, int button) {
        if (button != 0) return false;
        if (beginScrollbarDrag(mouseX, mouseY,
                leftPos + GUI_W - EditorUi.GAP - EditorUi.SCROLL_W, topPos + LIST_Y, LIST_H - 2,
                scrollRow, maxScrollRow, VISIBLE_ROWS,
                v -> scrollRow = net.minecraft.util.Mth.clamp(v, 0, maxScrollRow))) {
            return true;
        }
        int index = rowAt(mouseX, mouseY);
        if (index < 0) return false;
        openOrUnlock(STATIONS.get(index));
        return true;
    }

    @Override
    protected boolean onPanelDrag(int mouseX, int mouseY, int button, int dragX, int dragY) {
        return button == 0 && updateScrollbarDrag(mouseY);
    }

    @Override
    protected boolean onPanelRelease(int mouseX, int mouseY, int button) {
        return button == 0 && endScrollbarDrag();
    }

    /**
     * 右键：开启 / 关闭站点。
     * <p>
     * 必须走 {@link PanelScreen#onPanelRightClick} 而不是 {@code onPanelClick} ——
     * 右键在基类里默认是「拖动面板」，那条分支会在分发到子类之前就 return。
     */
    @Override
    protected boolean onPanelRightClick(int mouseX, int mouseY) {
        int index = rowAt(mouseX, mouseY);
        if (index < 0) return false;
        toggle(STATIONS.get(index));
        return true;
    }

    /**
     * 鼠标所在的行号（-1 = 不在列表里）。
     * <p>
     * 按坐标现算而不是复用渲染时的 {@code hoveredRow}：后者是「上一帧」的快照，
     * 鼠标刚移进某一行就点会点到上一行。
     */
    private int rowAt(int mouseX, int mouseY) {
        int listX = leftPos + EditorUi.GAP;
        // 与绘制同一口径：右侧让出滚动条那一列
        int listW = GUI_W - EditorUi.GAP * 2 - EditorUi.SCROLL_W;
        int ly = topPos + LIST_Y;
        if (mouseX < listX || mouseX >= listX + listW) return -1;
        if (mouseY < ly || mouseY >= ly + LIST_H) return -1;
        int index = scrollRow + (mouseY - ly) / ROW_H;
        return index >= 0 && index < STATIONS.size() ? index : -1;
    }

    @Override
    protected boolean onPanelScroll(int mouseX, int mouseY, double delta) {
        if (maxScrollRow <= 0 || delta == 0) return false;
        scrollRow = net.minecraft.util.Mth.clamp(scrollRow - (int) Math.signum(delta),
                0, maxScrollRow);
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private void playClick() {
        long now = System.currentTimeMillis();
        if (now - lastSoundTick < 50) return;
        lastSoundTick = now;
        if (minecraft != null) {
            minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
        }
    }

    @Override
    public boolean isPauseScreen() {
        return true;
    }
}
