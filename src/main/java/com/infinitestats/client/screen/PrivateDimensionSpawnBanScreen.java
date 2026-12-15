package com.infinitestats.client.screen;

import com.infinitestats.compat.PinyinSearchBridge;
import com.infinitestats.world.PrivateDimensionState;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraftforge.registries.ForgeRegistries;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import com.infinitestats.client.ui.EditorUi;

/**
 * 私人维度的「禁止生成表」—— 勾选哪些生物不允许在这个维度里生成。
 *
 * <h2>为什么是一张表而不是一个开关</h2>
 * 设置页的「敌对生物生成 / 被动生物生成」是整类开关；这里补的是<b>点名</b>：
 * 只想禁掉苦力怕和幻翼、保留其它怪，或者反过来留着僵尸当刷怪塔原料，都靠这张表。
 *
 * <h2>数据流</h2>
 * 勾选只改本地这一份 {@link #selected}，然后调用
 * {@link PrivateDimensionSettingsScreen#pushAll(java.util.Collection)} 把整份设置发给服务端；
 * 服务端存盘后广播回来，tick 里再把 {@link PrivateDimensionState#bannedSpawns} 同步回界面。
 * 刚点完的 1.2 秒内不跟服务端对齐，避免多人网络延迟把刚勾上的格子闪回去。
 *
 * <h2>列表范围</h2>
 * 只列能自然生成的两类（敌对 / 被动），{@link MobCategory#MISC} 下的船、掉落物、玩家、
 * 投射物都不出现 —— 它们不受刷怪规则影响，列出来只会干扰搜索。
 */
public class PrivateDimensionSpawnBanScreen extends PanelScreen {

    private static final int GUI_W = 420;
    private static final int GUI_H = 290;

    private static final int SEARCH_Y = EditorUi.HEADER_H + 6;          // 30
    private static final int SEARCH_H = 18;
    private static final int LIST_Y = SEARCH_Y + SEARCH_H + 4;          // 52
    private static final int VISIBLE_ROWS = 9;
    private static final int LIST_H = VISIBLE_ROWS * EditorUi.ROW_H;    // 198
    private static final int FOOTER_Y = LIST_Y + LIST_H + 12;           // 260

    private static final int CAT_BTN_W = 40;
    private static final int CAT_BTN_H = 16;
    private static final int CAT_BTN_GAP = 3;
    private static final int CAT_TOTAL_W = CAT_BTN_W * 3 + CAT_BTN_GAP * 2;

    private static final int BG_PICKED = 0x504A2A1A;
    private static final int BG_PICKED_HOVER = 0x808A4A2E;
    private static final int COLOR_DIM = 0xFF64748B;

    /** 分类筛选：表里只出现敌对 / 被动两类，{@code ALL} 是「都显示」。 */
    private enum CatFilter {
        ALL("all"),
        MONSTER("monster"),
        CREATURE("creature");

        final String key;

        CatFilter(String key) {
            this.key = key;
        }

        String labelKey() {
            return "screen.infinitestats.pd_spawn_ban.cat_" + key;
        }
    }

    private record Entry(String id, String name, CatFilter cat) {}

    private final Screen parent;

    /** 界面本地勾选（发送失败 / 广播未到时也保持响应）。 */
    private final Set<String> selected = new HashSet<>();

    private final List<Entry> allEntries = new ArrayList<>();
    private final List<Entry> shownEntries = new ArrayList<>();
    private final List<int[]> catRects = new ArrayList<>();

    private EditBox searchBox;
    private String searchText = "";
    private CatFilter categoryFilter = CatFilter.ALL;

    private int scroll;
    private int maxScroll;
    private int hovered = -1;
    private boolean scrollbarDragging;

    /** 刚点完的这段时间内不让服务端广播改掉本地勾选，避免延迟导致的闪烁。 */
    private long suppressSyncUntil;

    public PrivateDimensionSpawnBanScreen(Screen parent) {
        super(Component.translatable("screen.infinitestats.pd_spawn_ban"));
        this.parent = parent;
        this.selected.addAll(PrivateDimensionState.bannedSpawns);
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

        // 注意：不要在 init 里重新读取 State。窗口缩放会再调一次 init，
        // 此时刚点下、还没收到服务端广播的勾选会被旧值覆盖。
        buildAllEntries();
        applyFilters();

        searchBox = new EditBox(font, leftPos + EditorUi.GAP, topPos + SEARCH_Y,
                searchWidth(), SEARCH_H, Component.empty());
        searchBox.setMaxLength(50);
        searchBox.setTextColor(EditorUi.PRIMARY);
        searchBox.setHint(Component.translatable("screen.infinitestats.pd_spawn_ban.search_hint"));
        searchBox.setValue(searchText);
        searchBox.setResponder(v -> {
            searchText = v;
            applyFilters();
        });
        searchBox.setFocused(true);
        addRenderableWidget(searchBox);
        // 同步 Screen 层面的焦点，打开界面就能直接打字（否则要先点一下输入框）
        setFocused(searchBox);

        addRenderableWidget(Button.builder(
                        Component.translatable("screen.infinitestats.pd_spawn_ban.clear"),
                        b -> clearAll())
                .bounds(leftPos + EditorUi.GAP, topPos + FOOTER_Y, 70, 20).build());
        addRenderableWidget(Button.builder(
                        Component.translatable("screen.infinitestats.pd_spawn_ban.select_shown"),
                        b -> selectShown())
                .bounds(leftPos + EditorUi.GAP + 74, topPos + FOOTER_Y, 70, 20).build());
        addRenderableWidget(Button.builder(
                        Component.translatable("button.infinitestats.pd_done"),
                        b -> onClose())
                .bounds(leftPos + GUI_W - EditorUi.GAP - 100, topPos + FOOTER_Y, 100, 20).build());
    }

    private int searchWidth() {
        return GUI_W - EditorUi.GAP * 2 - CAT_TOTAL_W - 4;
    }

    @Override
    public void tick() {
        super.tick();
        // 服务端权威值变了（别人改了设置 / 自己的包回来了）就对齐本地
        if (System.currentTimeMillis() > suppressSyncUntil) {
            Set<String> live = PrivateDimensionState.bannedSpawns;
            if (!selected.equals(live)) {
                selected.clear();
                selected.addAll(live);
            }
        }
    }

    // ======================== 数据 ========================

    /** 只收录会走刷怪规则的两类实体（敌对 / 被动），其余（船、物品、玩家、投射物）不列。 */
    private void buildAllEntries() {
        allEntries.clear();
        for (EntityType<?> type : ForgeRegistries.ENTITY_TYPES) {
            ResourceLocation id = ForgeRegistries.ENTITY_TYPES.getKey(type);
            if (id == null) continue;
            CatFilter cat = categoryOf(type.getCategory());
            if (cat == null) continue;
            allEntries.add(new Entry(id.toString(), type.getDescription().getString(), cat));
        }
        allEntries.sort(Comparator.comparing(e -> e.name().toLowerCase(Locale.ROOT)));
    }

    /** 与设置页「敌对生物生成 / 被动生物生成」的判定口径一致。 */
    private static CatFilter categoryOf(MobCategory category) {
        if (category == MobCategory.MONSTER) return CatFilter.MONSTER;
        return switch (category) {
            case CREATURE, AMBIENT, AXOLOTLS, UNDERGROUND_WATER_CREATURE, WATER_CREATURE, WATER_AMBIENT ->
                    CatFilter.CREATURE;
            default -> null;
        };
    }

    /** 按「分类筛选 + 搜索关键字」重建显示列表。 */
    private void applyFilters() {
        shownEntries.clear();
        String q = searchText.toLowerCase(Locale.ROOT).trim();
        for (Entry entry : allEntries) {
            if (categoryFilter != CatFilter.ALL && entry.cat() != categoryFilter) continue;
            if (!q.isEmpty()
                    && !PinyinSearchBridge.matches(entry.name().toLowerCase(Locale.ROOT), q)
                    && !PinyinSearchBridge.matches(entry.id().toLowerCase(Locale.ROOT), q)) {
                continue;
            }
            shownEntries.add(entry);
        }
        maxScroll = Math.max(0, shownEntries.size() - VISIBLE_ROWS);
        scroll = clamp(scroll, 0, maxScroll);
        hovered = -1;
    }

    private void toggle(String id) {
        if (!selected.remove(id)) {
            selected.add(id);
        }
        suppressSyncUntil = System.currentTimeMillis() + 1200;
        PrivateDimensionSettingsScreen.pushAll(selected);
        playClick();
    }

    private void clearAll() {
        if (selected.isEmpty()) return;
        selected.clear();
        suppressSyncUntil = System.currentTimeMillis() + 1200;
        PrivateDimensionSettingsScreen.pushAll(selected);
        playClick();
    }

    /** 把当前筛选结果全部加入禁止表（先搜「僵尸」再点，能一次清掉同族）。 */
    private void selectShown() {
        if (shownEntries.isEmpty()) return;
        boolean added = false;
        for (Entry entry : shownEntries) {
            added |= selected.add(entry.id());
        }
        if (!added) return;
        suppressSyncUntil = System.currentTimeMillis() + 1200;
        PrivateDimensionSettingsScreen.pushAll(selected);
        playClick();
    }

    private void playClick() {
        if (minecraft != null) {
            minecraft.getSoundManager().play(
                    net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(
                            net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK, 1.0F));
        }
    }

    // ======================== 绘制 ========================

    @Override
    protected void renderPanel(GuiGraphics g, int mx, int my, float pt) {
        EditorUi.panel(g, leftPos, topPos, GUI_W, GUI_H);
        EditorUi.title(g, font, leftPos, topPos, GUI_W, title.getString());

        drawCategoryButtons(g, mx, my);
        drawList(g, mx, my);

        EditorUi.dividerH(g, leftPos + 4, topPos + FOOTER_Y - 8, GUI_W - 8);
        String stat = Component.translatable("screen.infinitestats.pd_spawn_ban.stat", selected.size()).getString();
        g.drawString(font, stat, leftPos + 160, topPos + FOOTER_Y + 6,
                selected.isEmpty() ? EditorUi.SECONDARY : EditorUi.DANGER);
    }

    private void drawCategoryButtons(GuiGraphics g, int mx, int my) {
        catRects.clear();
        int by = topPos + SEARCH_Y + (SEARCH_H - CAT_BTN_H) / 2;
        int bx = leftPos + GUI_W - EditorUi.GAP - CAT_TOTAL_W;

        for (CatFilter f : CatFilter.values()) {
            boolean active = categoryFilter == f;
            boolean hover = mx >= bx && mx < bx + CAT_BTN_W && my >= by && my < by + CAT_BTN_H;
            int color = f == CatFilter.MONSTER ? EditorUi.DANGER
                    : f == CatFilter.CREATURE ? EditorUi.ACCENT : EditorUi.INFO;

            int bg = active ? ((color & 0x00FFFFFF) | 0x50000000)
                    : hover ? EditorUi.BG_ROW_HOVER : EditorUi.BG_ROW;
            g.fill(bx, by, bx + CAT_BTN_W, by + CAT_BTN_H, bg);
            g.fill(bx, by + CAT_BTN_H - 1, bx + CAT_BTN_W, by + CAT_BTN_H,
                    active ? color : EditorUi.BG_DIVIDER);
            g.drawCenteredString(font, Component.translatable(f.labelKey()).getString(),
                    bx + CAT_BTN_W / 2, by + (CAT_BTN_H - font.lineHeight) / 2 + 1,
                    active ? color : EditorUi.SECONDARY);

            catRects.add(new int[]{bx, by, CAT_BTN_W, CAT_BTN_H, f.ordinal()});
            bx += CAT_BTN_W + CAT_BTN_GAP;
        }
    }

    private void drawList(GuiGraphics g, int mx, int my) {
        int x = leftPos + EditorUi.GAP;
        int w = GUI_W - EditorUi.GAP * 2 - EditorUi.SCROLL_W - 2;
        int ly = topPos + LIST_Y;

        hovered = -1;
        for (int i = 0; i < VISIBLE_ROWS; i++) {
            int idx = i + scroll;
            if (idx >= shownEntries.size()) break;

            Entry entry = shownEntries.get(idx);
            boolean picked = selected.contains(entry.id());
            int y = ly + i * EditorUi.ROW_H;
            boolean hover = mx >= x && mx < x + w && my >= y && my < y + EditorUi.ROW_H - 2;
            if (hover) hovered = idx;

            int bg = picked ? (hover ? BG_PICKED_HOVER : BG_PICKED)
                    : (hover ? EditorUi.BG_ROW_HOVER : EditorUi.BG_ROW);
            g.fill(x, y, x + w, y + EditorUi.ROW_H - 2, bg);

            int color = entry.cat() == CatFilter.MONSTER ? EditorUi.DANGER : EditorUi.ACCENT;
            g.fill(x, y, x + 2, y + EditorUi.ROW_H - 2, color);

            int ty = y + (EditorUi.ROW_H - 2 - font.lineHeight) / 2 + 1;
            g.drawString(font, picked ? "◉" : "○", x + 6, ty, picked ? color : COLOR_DIM);

            String idText = EditorUi.ellipsize(font, entry.id(), 150);
            int idX = x + w - font.width(idText) - 6;
            int nameMax = Math.max(20, idX - (x + 18) - 6);
            g.drawString(font, EditorUi.ellipsize(font, entry.name(), nameMax), x + 18, ty,
                    picked ? color : EditorUi.PRIMARY);
            g.drawString(font, idText, idX, ty, EditorUi.SECONDARY);
        }

        if (shownEntries.isEmpty()) {
            g.drawString(font,
                    Component.translatable("screen.infinitestats.pd_spawn_ban.no_match").getString(),
                    x + 6, ly + 6, EditorUi.SECONDARY);
        }

        EditorUi.scrollbar(g, mx, my, leftPos + GUI_W - EditorUi.GAP - EditorUi.SCROLL_W,
                LIST_Y, LIST_H - 2, scroll, maxScroll, VISIBLE_ROWS);
    }

    @Override
    protected void renderPanelOverlay(GuiGraphics g, int mx, int my, float pt) {
        if (hovered < 0 || hovered >= shownEntries.size()) return;
        Entry entry = shownEntries.get(hovered);

        List<String> lines = new ArrayList<>();
        lines.add("§f§l" + entry.name());
        lines.add("§8" + entry.id());
        lines.add(Component.translatable("screen.infinitestats.pd_spawn_ban.type",
                Component.translatable(entry.cat() == CatFilter.MONSTER
                        ? "screen.infinitestats.pd_spawn_ban.cat_monster"
                        : "screen.infinitestats.pd_spawn_ban.cat_creature").getString()).getString());
        lines.add(selected.contains(entry.id())
                ? Component.translatable("screen.infinitestats.pd_spawn_ban.tooltip_banned").getString()
                : Component.translatable("screen.infinitestats.pd_spawn_ban.tooltip_normal").getString());
        lines.add("§8" + Component.translatable("screen.infinitestats.pd_spawn_ban.tooltip_click").getString());
        queueTooltip(g, mx, my, lines,
                entry.cat() == CatFilter.MONSTER ? EditorUi.DANGER : EditorUi.ACCENT);
    }

    // ======================== 输入 ========================

    @Override
    protected boolean onPanelClick(int mx, int my, int button) {
        if (button != 0) return false;

        for (int[] r : catRects) {
            if (mx >= r[0] && mx < r[0] + r[2] && my >= r[1] && my < r[1] + r[3]) {
                categoryFilter = CatFilter.values()[r[4]];
                scroll = 0;
                applyFilters();
                playClick();
                return true;
            }
        }

        if (hovered >= 0 && hovered < shownEntries.size()) {
            toggle(shownEntries.get(hovered).id());
            return true;
        }

        if (maxScroll > 0 && EditorUi.onScrollbar(mx, my, scrollbarX(), LIST_Y, LIST_H - 2)) {
            scrollbarDragging = true;
            scroll = EditorUi.scrollFromMouseY(my, LIST_Y, LIST_H - 2, maxScroll, VISIBLE_ROWS);
            return true;
        }
        return false;
    }

    @Override
    protected boolean onPanelDrag(int mx, int my, int button, int dx, int dy) {
        if (scrollbarDragging && maxScroll > 0) {
            scroll = EditorUi.scrollFromMouseY(my, LIST_Y, LIST_H - 2, maxScroll, VISIBLE_ROWS);
            return true;
        }
        return false;
    }

    @Override
    protected boolean onPanelRelease(int mx, int my, int button) {
        if (scrollbarDragging) {
            scrollbarDragging = false;
            return true;
        }
        return false;
    }

    @Override
    protected boolean onPanelScroll(int mx, int my, double delta) {
        if (maxScroll <= 0) return false;
        scroll = clamp(scroll + (delta > 0 ? -1 : 1), 0, maxScroll);
        return true;
    }

    /** 滚动条轨道的 x（与 {@link EditorUi#scrollbar} 的绘制位置一致）。 */
    private int scrollbarX() {
        return GUI_W - EditorUi.GAP - EditorUi.SCROLL_W;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_UP || keyCode == GLFW.GLFW_KEY_DOWN) {
            if (maxScroll > 0) {
                scroll = clamp(scroll + (keyCode == GLFW.GLFW_KEY_UP ? -1 : 1), 0, maxScroll);
            }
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

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
