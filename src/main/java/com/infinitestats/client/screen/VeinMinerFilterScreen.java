package com.infinitestats.client.screen;

import com.infinitestats.compat.PinyinSearchBridge;
import com.infinitestats.network.NetworkHandler;
import com.infinitestats.network.UpdateVeinMinerConfigPacket;
import com.infinitestats.stats.PlayerStatsProvider;
import com.infinitestats.stats.VeinMinerConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraftforge.registries.ForgeRegistries;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import com.infinitestats.client.ui.EditorUi;
import com.infinitestats.client.ui.ConfirmAction;

/**
 * 「连锁挖掘 · 自定义名单」界面 —— 用白名单 / 黑名单限定哪些方块能互相连锁。
 * <p>
 * 交互与 {@link AutoDepositFilterScreen} 保持一致（同一个 {@link EditorUi} 规范）：
 * 搜索框支持方块名 / 方块 ID（装了 pinyin_search 时按拼音匹配）、点击行即切换在不在名单里、
 * 底栏可一键「手持加入」与「只看已选」。
 * <p>
 * 只列出「有对应物品形态」的方块：图标与译名都靠物品，纯技术方块（没有 BlockItem）列出来也没法辨认。
 * 语义与自动入库一致：名单为空时不做限制（避免清空后连锁整体失效）。
 */
public class VeinMinerFilterScreen extends PanelScreen {

    // ======================== 布局常量 ========================

    private static final int GUI_W = 420;
    private static final int GUI_H = 272;

    private static final int SEARCH_Y = EditorUi.HEADER_H + 4;
    private static final int SEARCH_H = 18;
    private static final int HINT_Y = SEARCH_Y + SEARCH_H + 2;
    private static final int LIST_Y = HINT_Y + EditorUi.ROW_H - 8;
    private static final int VISIBLE_ROWS = 8;
    private static final int LIST_H = VISIBLE_ROWS * EditorUi.ROW_H;

    private static final int FOOTER_Y = LIST_Y + LIST_H + 8;
    private static final int FOOTER_H = 20;

    private static final int MODE_W = 118;

    // ======================== 状态 ========================

    /** 候选方块（有物品形态的方块，按名称排序） */
    private record Candidate(ResourceLocation id, String display, Item item) {}

    private final List<Candidate> all = new ArrayList<>();
    private List<Candidate> filtered = new ArrayList<>();

    /** 当前名单（方块 ID 或 #标签），本地立即生效，同时提交给服务端 */
    private final Set<String> selectedIds = new HashSet<>();
    private boolean useWhitelist;
    private boolean onlySelected;

    /** 「清空」需要二次点击确认。 */
    private final ConfirmAction confirm = new ConfirmAction();

    private String searchText = "";
    private int scroll, maxScroll;
    private boolean scrollbarDragging;
    private Candidate hovered;
    private final List<int[]> rowRects = new ArrayList<>();

    private EditBox searchBox;
    private Button modeButton;

    private long lastSoundTick;
    private String statusMsg = "";
    private long statusUntil;

    @Override
    protected int panelW() {
        return GUI_W;
    }

    @Override
    protected int panelH() {
        return GUI_H;
    }

    private final Screen parent;

    public VeinMinerFilterScreen(Screen parent) {
        super(Component.translatable("screen.infinitestats.vein_filter"));
        this.parent = parent;
        buildCandidates();
    }

    @Override
    public void onClose() {
        if (minecraft != null) minecraft.setScreen(parent);
    }

    /** 构建候选方块：只收「有 BlockItem」的方块，名称翻译优先、缺失时回退到可读 ID。 */
    private void buildCandidates() {
        for (Block block : ForgeRegistries.BLOCKS) {
            Item item = block.asItem();
            if (item == Items.AIR) continue;
            ResourceLocation id = ForgeRegistries.BLOCKS.getKey(block);
            if (id == null) continue;
            all.add(new Candidate(id, displayName(block, item, id), item));
        }
        all.sort(Comparator.comparing(Candidate::display, String.CASE_INSENSITIVE_ORDER));
    }

    private static String displayName(Block block, Item item, ResourceLocation id) {
        String translated = block.getName().getString();
        if (!translated.isEmpty() && !translated.startsWith("block.")) return translated;
        String key = item.getDescriptionId();
        String itemName = Component.translatable(key).getString();
        if (!itemName.equals(key)) return itemName;
        return id.getNamespace() + ": " + id.getPath().replace('_', ' ');
    }

    // ======================== 初始化 ========================

    @Override
    protected void init() {
        super.init();

        loadFromPlayer();
        applyFilter();
        rebuild();
    }

    private void loadFromPlayer() {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            selectedIds.clear();
            selectedIds.addAll(stats.getVeinMinerConfig().getFilterList());
            useWhitelist = stats.getVeinMinerConfig().isUseWhitelist();
        });
    }

    private void rebuild() {
        clearWidgets();
        // 切换筛选 / 模式后旧的那次「确认清空」不再适用
        confirm.reset();

        searchBox = new EditBox(font, leftPos + EditorUi.GAP, topPos + SEARCH_Y,
                GUI_W - EditorUi.GAP * 2 - MODE_W - 4, SEARCH_H, Component.empty());
        searchBox.setMaxLength(60);
        searchBox.setTextColor(EditorUi.PRIMARY);
        searchBox.setHint(Component.translatable("screen.infinitestats.vein_filter.search_hint"));
        searchBox.setValue(searchText);
        searchBox.setResponder(v -> {
            searchText = v;
            scroll = 0;
            applyFilter();
        });
        addRenderableWidget(searchBox);

        modeButton = addRenderableWidget(Button.builder(modeLabel(), b -> toggleMode())
                .bounds(leftPos + GUI_W - EditorUi.GAP - MODE_W, topPos + SEARCH_Y, MODE_W, SEARCH_H)
                .build());

        addRenderableWidget(Button.builder(onlySelectedLabel(), b -> {
            onlySelected = !onlySelected;
            playClick();
            scroll = 0;
            applyFilter();
            b.setMessage(onlySelectedLabel());
        }).bounds(leftPos + EditorUi.GAP + 64, topPos + FOOTER_Y, 76, FOOTER_H).build());

        addRenderableWidget(Button.builder(
                        Component.translatable("screen.infinitestats.deposit_filter.clear"),
                        b -> clearAll())
                .bounds(leftPos + EditorUi.GAP, topPos + FOOTER_Y, 60, FOOTER_H).build());

        // 批量：把当前筛选结果整批加入 / 移出（配合搜索框的 @模组 就是「按模组一次加入」）
        addRenderableWidget(Button.builder(
                        Component.translatable("screen.infinitestats.deposit_filter.add_all"),
                        b -> massToggle(true))
                .bounds(leftPos + EditorUi.GAP + 140, topPos + FOOTER_Y, 44, FOOTER_H).build());
        addRenderableWidget(Button.builder(
                        Component.translatable("screen.infinitestats.deposit_filter.remove_all"),
                        b -> massToggle(false))
                .bounds(leftPos + EditorUi.GAP + 188, topPos + FOOTER_Y, 44, FOOTER_H).build());

        addRenderableWidget(Button.builder(
                        Component.translatable("screen.infinitestats.deposit_filter.add_held"),
                        b -> toggleHeldBlock())
                .bounds(leftPos + GUI_W - EditorUi.GAP - 80 - 4 - 84, topPos + FOOTER_Y, 84, FOOTER_H).build());

        addRenderableWidget(Button.builder(
                        Component.translatable("screen.infinitestats.deposit_filter.done"),
                        b -> onClose())
                .bounds(leftPos + GUI_W - EditorUi.GAP - 80, topPos + FOOTER_Y, 80, FOOTER_H).build());
    }

    private Component modeLabel() {
        return Component.translatable(useWhitelist
                ? "screen.infinitestats.deposit_filter.mode_whitelist"
                : "screen.infinitestats.deposit_filter.mode_blacklist");
    }

    private Component onlySelectedLabel() {
        return Component.translatable(onlySelected
                ? "screen.infinitestats.deposit_filter.only_selected_on"
                : "screen.infinitestats.deposit_filter.only_selected");
    }

    // ======================== 过滤与列表 ========================

    private void applyFilter() {
        String q = searchText.toLowerCase(Locale.ROOT).trim();
        // @modid：只看某个模组的方块（配合「全加」就是按模组一次性加入白/黑名单）
        String namespaceFilter = null;
        if (q.startsWith("@")) {
            namespaceFilter = q.substring(1).trim();
            q = "";
        }

        filtered = new ArrayList<>();
        for (Candidate c : all) {
            if (onlySelected && !selectedIds.contains(c.id().toString())) continue;
            if (namespaceFilter != null && !namespaceFilter.isEmpty()
                    && !c.id().getNamespace().toLowerCase(Locale.ROOT).startsWith(namespaceFilter)) {
                continue;
            }
            if (q.isEmpty()
                    || PinyinSearchBridge.matches(c.display().toLowerCase(Locale.ROOT), q)
                    || c.id().toString().toLowerCase(Locale.ROOT).contains(q)) {
                filtered.add(c);
            }
        }
        maxScroll = Math.max(0, filtered.size() - VISIBLE_ROWS);
        scroll = clamp(scroll, 0, maxScroll);
    }

    private void toggleMode() {
        useWhitelist = !useWhitelist;
        // 黑白名单各自独立：切到新模式后显示该模式自己的名单
        reloadSelection();
        playClick();
        if (modeButton != null) modeButton.setMessage(modeLabel());
        sendUpdate();
    }

    /** 按当前模式重新读取名单（切换模式后调用）。 */
    private void reloadSelection() {
        var player = Minecraft.getInstance().player;
        if (player != null) {
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                VeinMinerConfig cfg = stats.getVeinMinerConfig();
                cfg.setUseWhitelist(useWhitelist);
                selectedIds.clear();
                selectedIds.addAll(cfg.getFilterList());
            });
        }
        applyFilter();
    }

    private void toggle(Candidate c) {
        String id = c.id().toString();
        if (selectedIds.contains(id)) selectedIds.remove(id);
        else selectedIds.add(id);
        playClick();
        if (onlySelected) applyFilter();
        sendUpdate();
    }

    /** 一键把手持方块加入 / 移出名单。 */
    private void toggleHeldBlock() {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        ItemStack held = player.getMainHandItem();
        if (held.isEmpty() || !(held.getItem() instanceof BlockItem blockItem)) {
            setStatus(Component.translatable("screen.infinitestats.vein_filter.held_empty").getString());
            return;
        }
        ResourceLocation id = BuiltInRegistries.BLOCK.getKey(blockItem.getBlock());
        if (id == null) return;
        String idStr = id.toString();
        Candidate target = null;
        for (Candidate c : all) {
            if (c.id().toString().equals(idStr)) {
                target = c;
                break;
            }
        }
        if (target == null) {
            setStatus(Component.translatable("screen.infinitestats.vein_filter.held_empty").getString());
            return;
        }
        toggle(target);
        setStatus(Component.translatable(
                selectedIds.contains(idStr)
                        ? "screen.infinitestats.deposit_filter.held_added"
                        : "screen.infinitestats.deposit_filter.held_removed").getString());
    }

    /**
     * 批量加入 / 移出当前筛选结果。
     * <p>
     * 配上搜索框的 {@code @模组名} 就是「把这个模组的方块一次性全部加进名单」。
     */
    private void massToggle(boolean add) {
        if (filtered.isEmpty()) return;

        int changed = 0;
        for (Candidate c : filtered) {
            String id = c.id().toString();
            boolean ok = add ? selectedIds.add(id) : selectedIds.remove(id);
            if (ok) changed++;
        }
        if (changed == 0) {
            setStatus(Component.translatable("screen.infinitestats.deposit_filter.mass_no_change").getString());
            return;
        }

        playClick();
        setStatus(Component.translatable(add
                ? "screen.infinitestats.deposit_filter.mass_added"
                : "screen.infinitestats.deposit_filter.mass_removed", changed).getString());
        if (onlySelected) applyFilter();
        sendUpdate();
    }

    private void clearAll() {
        if (selectedIds.isEmpty()) return;
        // 清空名单是一次性抹掉整份配置，第一次点只提示，2.5 秒内再点才执行
        if (!confirm.confirm("clear")) {
            playClick();
            setStatus(Component.translatable("screen.infinitestats.deposit_filter.clear_confirm").getString());
            return;
        }
        selectedIds.clear();
        playClick();
        applyFilter();
        sendUpdate();
    }

    /** 提交整份配置（名单只是其中两项），并同步本地数据让界面立即反映结果。 */
    private void sendUpdate() {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            VeinMinerConfig cfg = stats.getVeinMinerConfig().copy();
            cfg.setFilterList(new HashSet<>(selectedIds));
            cfg.setUseWhitelist(useWhitelist);
            NetworkHandler.CHANNEL.sendToServer(new UpdateVeinMinerConfigPacket(cfg));
            stats.setVeinMinerConfig(cfg.copy());
        });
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

        String hint = Component.translatable(useWhitelist
                ? "screen.infinitestats.deposit_filter.hint_whitelist"
                : "screen.infinitestats.deposit_filter.hint_blacklist").getString();
        g.drawString(font, hint, leftPos + EditorUi.GAP, topPos + HINT_Y, EditorUi.SECONDARY);
        String count = Component.translatable("screen.infinitestats.deposit_filter.selected_count",
                selectedIds.size()).getString();
        g.drawString(font, count, leftPos + GUI_W - EditorUi.GAP - font.width(count),
                topPos + HINT_Y, selectedIds.isEmpty() ? EditorUi.SECONDARY : EditorUi.GOLD);

        int listX = leftPos + EditorUi.GAP;
        int listW = GUI_W - EditorUi.GAP * 2 - EditorUi.SCROLL_W - 2;
        int ly = topPos + LIST_Y;
        EditorUi.dividerH(g, leftPos + 4, ly - 3, GUI_W - 8);

        rowRects.clear();
        hovered = null;
        for (int i = 0; i < VISIBLE_ROWS; i++) {
            int idx = i + scroll;
            if (idx >= filtered.size()) break;
            Candidate c = filtered.get(idx);
            int y = ly + i * EditorUi.ROW_H;
            int rowH = EditorUi.ROW_H - 2;
            boolean hover = mx >= listX && mx < listX + listW && my >= y && my < y + rowH;
            if (hover) hovered = c;

            boolean selected = selectedIds.contains(c.id().toString());
            int bg = selected ? EditorUi.BG_ROW_DRAG : hover ? EditorUi.BG_ROW_HOVER : EditorUi.BG_ROW;
            g.fill(listX, y, listX + listW, y + rowH, bg);
            if (selected) g.fill(listX, y, listX + 2, y + rowH, EditorUi.ACCENT);

            g.renderItem(new ItemStack(c.item()), listX + 4, y + 2);

            String idStr = c.id().toString();
            int idW = font.width(idStr);
            int nameMax = Math.max(40, listW - 26 - idW - 8);
            g.drawString(font, EditorUi.ellipsize(font, c.display(), nameMax),
                    listX + 24, y + 6, selected ? EditorUi.ACCENT : EditorUi.PRIMARY);
            g.drawString(font, idStr, listX + listW - idW - 6, y + 6, EditorUi.SECONDARY);

            rowRects.add(new int[]{listX, y, idx});
        }

        if (filtered.isEmpty()) {
            g.drawString(font,
                    Component.translatable("screen.infinitestats.deposit_filter.no_match").getString(),
                    listX + 6, ly + 6, EditorUi.SECONDARY);
        }

        EditorUi.scrollbar(g, mx, my, leftPos + GUI_W - EditorUi.GAP - EditorUi.SCROLL_W,
                ly, LIST_H - 2, scroll, maxScroll, VISIBLE_ROWS);

        EditorUi.dividerH(g, leftPos + 4, ly + LIST_H - 2, GUI_W - 8);
    }

    @Override
    protected void renderPanelOverlay(GuiGraphics g, int mx, int my, float pt) {
        // 行内名称是截断显示的，悬停给完整名称 + 注册名
        if (hovered != null) {
            queueTooltip(g, mx, my, List.of(
                    "§f" + hovered.display(),
                    "§7" + hovered.id()), EditorUi.INFO);
        }
        if (System.currentTimeMillis() < statusUntil) {
            g.drawCenteredString(font, statusMsg, leftPos + GUI_W / 2, topPos + GUI_H - 10, EditorUi.GOLD);
        }
    }

    // ======================== 输入 ========================

    @Override
    protected boolean onPanelClick(int mx, int my, int button) {
        if (button == 0) {
            // 滚动条：按下即定位 + 开始拖拽
            if (maxScroll > 0 && EditorUi.onScrollbar(mx, my, scrollbarX(), LIST_Y, LIST_H - 2)) {
                scrollbarDragging = true;
                scroll = EditorUi.scrollFromMouseY(my, LIST_Y, LIST_H - 2, maxScroll, VISIBLE_ROWS);
                return true;
            }
            for (int[] r : rowRects) {
                int listX = leftPos + EditorUi.GAP;
                int listW = GUI_W - EditorUi.GAP * 2 - EditorUi.SCROLL_W - 2;
                if (mx >= listX && mx < listX + listW
                        && my >= r[1] && my < r[1] + EditorUi.ROW_H - 2) {
                    toggle(filtered.get(r[2]));
                    return true;
                }
            }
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
        if (maxScroll > 0) {
            scroll = clamp(scroll + (delta > 0 ? -1 : 1), 0, maxScroll);
            return true;
        }
        return false;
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

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    @Override
    public boolean isPauseScreen() {
        return true;
    }
}
