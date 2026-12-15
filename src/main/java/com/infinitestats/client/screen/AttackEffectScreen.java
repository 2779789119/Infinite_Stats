package com.infinitestats.client.screen;

import com.infinitestats.compat.PinyinSearchBridge;
import com.infinitestats.network.NetworkHandler;
import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraftforge.registries.ForgeRegistries;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import com.infinitestats.client.ui.EditorUi;
import com.infinitestats.network.packet.stats.UpdateAttackEffectsPacket;

/**
 * 「攻击附带效果」界面：勾选攻击命中时要施加的药水效果。
 * <p>
 * 名单分成<b>两张独立的表</b>：一张作用于自己，一张作用于被攻击的生物。
 * 界面上同一时刻只显示其中一张，点「对象」按钮在两张表之间切换；
 * 两侧各自勾选、互不覆盖，持续时长与等级也各自独立。
 * <p>
 * 与「效果过滤」界面同源（{@link EditorUi} 风格 + 自建虚拟列表），区别在于这里只认
 * <b>具体效果 ID</b>：一次命中就施加整模组的全部效果没有意义，所以不提供通配 / 标签写法。
 * <p>
 * 勾选结果即时提交服务端（{@link UpdateAttackEffectsPacket}），
 * 由服务端落在玩家数据里并回同步，客户端只做本地预览。
 */
public class AttackEffectScreen extends PanelScreen {

    // ======================== 布局常量 ========================

    private static final int GUI_W = 420;
    private static final int GUI_H = 312;

    private static final int SEARCH_Y = EditorUi.HEADER_H + 6;              // 30
    private static final int SEARCH_H = 18;
    private static final int LIST_Y = SEARCH_Y + SEARCH_H + 4;              // 52
    private static final int VISIBLE_ROWS = 9;
    private static final int LIST_H = VISIBLE_ROWS * EditorUi.ROW_H;        // 198

    private static final int OPTION_Y = LIST_Y + LIST_H + 6;                // 256
    private static final int OPTION_H = 20;
    private static final int FOOTER_Y = OPTION_Y + OPTION_H + 10;           // 286
    private static final int FOOTER_H = 20;

    private static final int CAT_BTN_W = 40;
    private static final int CAT_BTN_H = 16;
    private static final int CAT_BTN_GAP = 3;
    private static final int CAT_TOTAL_W =
            CAT_BTN_W * 4 + CAT_BTN_GAP * 3;                                // 169

    private static final int TARGET_BTN_W = 116;
    private static final int DURATION_BTN_W = 100;
    private static final int AMPLIFIER_BTN_W = 76;

    /** 可选的持续时间（tick）；-1 = 永久。 */
    private static final int[] DURATIONS = {60, 100, 200, 600, 1200, MobEffectInstance.INFINITE_DURATION};

    // ======================== 类别筛选 ========================

    private enum CatFilter {
        ALL("all", EditorUi.INFO),
        BENEFICIAL("beneficial", DebuffFilterScreen.COLOR_BENEFICIAL),
        NEUTRAL("neutral", DebuffFilterScreen.COLOR_NEUTRAL),
        HARMFUL("harmful", DebuffFilterScreen.COLOR_HARMFUL);

        final String key;
        final int color;

        CatFilter(String key, int color) {
            this.key = key;
            this.color = color;
        }

        String labelKey() {
            return "screen.infinitestats.debuff_filter.cat_" + key;
        }

        boolean accept(MobEffectCategory category) {
            if (this == ALL) return true;
            if (category == null) return false;
            return switch (this) {
                case BENEFICIAL -> category == MobEffectCategory.BENEFICIAL;
                case HARMFUL -> category == MobEffectCategory.HARMFUL;
                case NEUTRAL -> category == MobEffectCategory.NEUTRAL;
                case ALL -> true;
            };
        }
    }

    /** 「对象」按钮切换的两张表：作用自身 / 作用被攻击的目标。 */
    private enum Side {
        SELF("target_self", EditorUi.ACCENT),
        TARGET("target_target", EditorUi.DANGER);

        final String labelKey;
        final int color;

        Side(String labelKey, int color) {
            this.labelKey = labelKey;
            this.color = color;
        }

        String key() {
            return "screen.infinitestats.attack_effect." + labelKey;
        }

        Side next() {
            return this == SELF ? TARGET : SELF;
        }
    }

    // ======================== 状态 ========================

    private int scrollOffset, maxScroll;

    private EditBox searchBox;
    private Button targetButton;
    private Button durationButton;
    private Button amplifierButton;

    private String searchText = "";
    private CatFilter categoryFilter = CatFilter.ALL;

    /** 作用于自身的表。 */
    private final Set<String> selfSelected = new HashSet<>();
    /** 作用于被攻击目标的表。 */
    private final Set<String> targetSelected = new HashSet<>();
    /** 当前正在查看 / 编辑的那张表。 */
    private Side side = Side.TARGET;

    /** 两张表各自的持续时长（tick），下标 = {@link Side#ordinal()}。 */
    private final int[] durations = {
            PlayerStats.DEFAULT_ATTACK_EFFECT_DURATION,
            PlayerStats.DEFAULT_ATTACK_EFFECT_DURATION};
    /** 两张表各自的等级（0 = I）。 */
    private final int[] amplifiers = {0, 0};

    private final List<MobEffect> allEffects = new ArrayList<>();
    private final List<MobEffect> displayed = new ArrayList<>();

    private int hoveredIndex = -1;
    private long lastSoundTick;

    private final List<int[]> catBtnRects = new ArrayList<>();

    private boolean scrollbarDragging;

    public AttackEffectScreen() {
        super(Component.translatable("screen.infinitestats.attack_effect"));
    }

    // ======================== 初始化 ========================

    @Override
    protected void init() {
        super.init();

        loadFromPlayer();
        buildAllEffects();
        applyFilters();

        searchBox = new EditBox(font, leftPos + EditorUi.GAP, topPos + SEARCH_Y,
                searchWidth(), SEARCH_H, Component.empty());
        searchBox.setMaxLength(50);
        searchBox.setTextColor(EditorUi.PRIMARY);
        searchBox.setHint(Component.translatable("screen.infinitestats.attack_effect.search_hint"));
        searchBox.setValue(searchText);
        searchBox.setResponder(v -> { searchText = v; applyFilters(); });
        searchBox.setFocused(true);
        addRenderableWidget(searchBox);
        // 同步 Screen 层面的焦点，打开界面就能直接打字（否则要先点一下输入框）
        setFocused(searchBox);

        targetButton = Button.builder(targetLabel(), b -> {
                    side = side.next();
                    refreshOptionLabels();
                    playClick();
                })
                .bounds(leftPos + EditorUi.GAP, topPos + OPTION_Y, TARGET_BTN_W, OPTION_H)
                .build();
        addRenderableWidget(targetButton);

        durationButton = Button.builder(durationLabel(), b -> {
                    durations[side.ordinal()] = nextDuration(durations[side.ordinal()]);
                    durationButton.setMessage(durationLabel());
                    playClick();
                    pushUpdate();
                })
                .bounds(leftPos + EditorUi.GAP + TARGET_BTN_W + 6, topPos + OPTION_Y,
                        DURATION_BTN_W, OPTION_H)
                .build();
        addRenderableWidget(durationButton);

        amplifierButton = Button.builder(amplifierLabel(), b -> {
                    int i = side.ordinal();
                    amplifiers[i] = (amplifiers[i] + 1) % (PlayerStats.MAX_ATTACK_EFFECT_AMPLIFIER + 1);
                    amplifierButton.setMessage(amplifierLabel());
                    playClick();
                    pushUpdate();
                })
                .bounds(leftPos + EditorUi.GAP + TARGET_BTN_W + 6 + DURATION_BTN_W + 6,
                        topPos + OPTION_Y, AMPLIFIER_BTN_W, OPTION_H)
                .build();
        addRenderableWidget(amplifierButton);

        addRenderableWidget(Button.builder(
                        Component.translatable("screen.infinitestats.attack_effect.clear"),
                        b -> clearTable())
                .bounds(leftPos + EditorUi.GAP, topPos + FOOTER_Y, 70, FOOTER_H).build());
        addRenderableWidget(Button.builder(
                        Component.translatable("screen.infinitestats.attack_effect.select_all"),
                        b -> selectAllShown())
                .bounds(leftPos + EditorUi.GAP + 74, topPos + FOOTER_Y, 70, FOOTER_H).build());
        addRenderableWidget(Button.builder(
                        Component.translatable("screen.infinitestats.attack_effect.done"),
                        b -> onClose())
                .bounds(leftPos + GUI_W - EditorUi.GAP - 100, topPos + FOOTER_Y, 100, FOOTER_H).build());
    }

    private int searchWidth() {
        return GUI_W - EditorUi.GAP * 2 - CAT_TOTAL_W - 4;
    }

    @Override
    protected int panelW() {
        return GUI_W;
    }

    @Override
    protected int panelH() {
        return GUI_H;
    }

    private void loadFromPlayer() {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            selfSelected.clear();
            selfSelected.addAll(stats.getAttackEffectsSelf());
            targetSelected.clear();
            targetSelected.addAll(stats.getAttackEffectsTarget());
            durations[Side.SELF.ordinal()] = stats.getAttackEffectDuration(true);
            durations[Side.TARGET.ordinal()] = stats.getAttackEffectDuration(false);
            amplifiers[Side.SELF.ordinal()] = stats.getAttackEffectAmplifier(true);
            amplifiers[Side.TARGET.ordinal()] = stats.getAttackEffectAmplifier(false);
        });
    }

    /** 「攻击附带效果」总开关是否已激活。 */
    private boolean masterSwitchOn() {
        var player = Minecraft.getInstance().player;
        if (player == null) return false;
        return player.getCapability(PlayerStatsProvider.PLAYER_STATS)
                .map(s -> s.isToggleActive("attack_effect"))
                .orElse(false);
    }

    private void buildAllEffects() {
        allEffects.clear();
        for (MobEffect effect : ForgeRegistries.MOB_EFFECTS) allEffects.add(effect);
        allEffects.sort(Comparator.comparing(e ->
                e.getDisplayName().getString().toLowerCase(Locale.ROOT)));
    }

    /** 依据「类别筛选 + 搜索关键字」重建显示列表（搜索同时匹配效果说明）。 */
    private void applyFilters() {
        displayed.clear();
        String q = searchText.toLowerCase(Locale.ROOT).trim();

        for (MobEffect effect : allEffects) {
            ResourceLocation rl = ForgeRegistries.MOB_EFFECTS.getKey(effect);
            if (rl == null) continue;
            if (!categoryFilter.accept(effect.getCategory())) continue;

            String name = effect.getDisplayName().getString();
            if (!q.isEmpty()) {
                String id = rl.toString();
                String desc = DebuffFilterScreen.effectDescription(rl);
                if (!PinyinSearchBridge.matches(name.toLowerCase(Locale.ROOT), q)
                        && !PinyinSearchBridge.matches(id.toLowerCase(Locale.ROOT), q)
                        && (desc == null || !PinyinSearchBridge.matches(desc.toLowerCase(Locale.ROOT), q))) {
                    continue;
                }
            }
            displayed.add(effect);
        }

        maxScroll = Math.max(0, displayed.size() - VISIBLE_ROWS);
        scrollOffset = clamp(scrollOffset, 0, maxScroll);
    }

    // ======================== 当前表 ========================

    private Set<String> selectedSet() {
        return side == Side.SELF ? selfSelected : targetSelected;
    }

    private int selectedCount(Side which) {
        return (which == Side.SELF ? selfSelected : targetSelected).size();
    }

    // ======================== 选项换算 ========================

    private static int nextDuration(int current) {
        for (int i = 0; i < DURATIONS.length; i++) {
            if (DURATIONS[i] == current) return DURATIONS[(i + 1) % DURATIONS.length];
        }
        return DURATIONS[0];
    }

    private Component targetLabel() {
        return Component.translatable("screen.infinitestats.attack_effect.target_label",
                Component.translatable(side.key()).append(" (" + selectedCount(side) + ")"));
    }

    private Component durationLabel() {
        int value = durations[side.ordinal()];
        return Component.translatable("screen.infinitestats.attack_effect.duration_label",
                value == MobEffectInstance.INFINITE_DURATION
                        ? Component.translatable("screen.infinitestats.attack_effect.duration_infinite")
                        : Component.translatable("screen.infinitestats.attack_effect.duration_seconds",
                                Math.max(1, value / 20)));
    }

    private Component amplifierLabel() {
        return Component.translatable("screen.infinitestats.attack_effect.amplifier_label",
                amplifierRoman(amplifiers[side.ordinal()]));
    }

    /** 切换表 / 勾选数量变化后，三个按钮的文案一起刷新。 */
    private void refreshOptionLabels() {
        targetButton.setMessage(targetLabel());
        durationButton.setMessage(durationLabel());
        amplifierButton.setMessage(amplifierLabel());
    }

    private static String amplifierRoman(int amplifier) {
        String key = "potion.potency." + amplifier;
        String roman = Language.getInstance().getOrDefault(key, "");
        return roman == null || roman.isEmpty() ? String.valueOf(amplifier + 1) : roman;
    }

    // ======================== 数据操作 ========================

    private void toggleEffect(MobEffect effect) {
        ResourceLocation rl = ForgeRegistries.MOB_EFFECTS.getKey(effect);
        if (rl == null) return;
        String id = rl.toString();
        Set<String> selected = selectedSet();
        if (!selected.remove(id)) selected.add(id);
        playClick();
        pushUpdate();
        refreshOptionLabels();
    }

    /** 只清空当前这张表，另一张不受影响。 */
    private void clearTable() {
        selectedSet().clear();
        playClick();
        pushUpdate();
        refreshOptionLabels();
    }

    /** 把当前筛选结果全部加入当前这张表（另一张不动）。 */
    private void selectAllShown() {
        Set<String> selected = selectedSet();
        for (MobEffect effect : displayed) {
            ResourceLocation rl = ForgeRegistries.MOB_EFFECTS.getKey(effect);
            if (rl != null) selected.add(rl.toString());
        }
        playClick();
        pushUpdate();
        refreshOptionLabels();
    }

    private void pushUpdate() {
        NetworkHandler.CHANNEL.sendToServer(new UpdateAttackEffectsPacket(
                new HashSet<>(selfSelected), new HashSet<>(targetSelected),
                durations[Side.SELF.ordinal()], amplifiers[Side.SELF.ordinal()],
                durations[Side.TARGET.ordinal()], amplifiers[Side.TARGET.ordinal()]));

        var player = Minecraft.getInstance().player;
        if (player != null) {
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                stats.setAttackEffectsSelf(new HashSet<>(selfSelected));
                stats.setAttackEffectsTarget(new HashSet<>(targetSelected));
                stats.setAttackEffectDuration(true, durations[Side.SELF.ordinal()]);
                stats.setAttackEffectAmplifier(true, amplifiers[Side.SELF.ordinal()]);
                stats.setAttackEffectDuration(false, durations[Side.TARGET.ordinal()]);
                stats.setAttackEffectAmplifier(false, amplifiers[Side.TARGET.ordinal()]);
            });
        }
    }

    private void playClick() {
        if (minecraft == null) return;
        long now = System.currentTimeMillis();
        if (now - lastSoundTick < 50) return;
        lastSoundTick = now;
        minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
    }

    // ======================== 绘制 ========================

    @Override
    protected void renderPanel(GuiGraphics g, int mx, int my, float pt) {
        EditorUi.panel(g, leftPos, topPos, GUI_W, GUI_H);
        EditorUi.title(g, font, leftPos, topPos, GUI_W, title.getString());

        drawCategoryButtons(g, mx, my);
        drawList(g, mx, my);

        EditorUi.dividerH(g, leftPos + 4, topPos + LIST_Y + LIST_H - 2, GUI_W - 8);
        EditorUi.dividerH(g, leftPos + 4, topPos + FOOTER_Y - 6, GUI_W - 8);

        String stat = Component.translatable("screen.infinitestats.attack_effect.stat",
                selectedCount(Side.SELF), selectedCount(Side.TARGET)).getString();
        g.drawString(font, stat, leftPos + 156, topPos + FOOTER_Y + 6, EditorUi.SECONDARY);
    }

    @Override
    protected void renderPanelOverlay(GuiGraphics g, int mx, int my, float pt) {
        drawTooltip(g, mx, my);
        drawOptionHints(g, mx, my);

        if (!masterSwitchOn()) {
            // 勾了一堆但总开关没开时给个明确提示，避免「怎么没生效」
            g.drawCenteredString(font,
                    Component.translatable("screen.infinitestats.attack_effect.warn_toggle_off").getString(),
                    leftPos + GUI_W / 2, topPos + GUI_H - 8, EditorUi.DANGER);
        }
    }

    private void drawCategoryButtons(GuiGraphics g, int mx, int my) {
        catBtnRects.clear();
        int by = topPos + SEARCH_Y + (SEARCH_H - CAT_BTN_H) / 2;
        int bx = leftPos + GUI_W - EditorUi.GAP - CAT_TOTAL_W;

        for (CatFilter f : CatFilter.values()) {
            boolean active = categoryFilter == f;
            boolean hover = mx >= bx && mx < bx + CAT_BTN_W && my >= by && my < by + CAT_BTN_H;

            int bg = active ? ((f.color & 0x00FFFFFF) | 0x50000000)
                    : hover ? EditorUi.BG_ROW_HOVER : EditorUi.BG_ROW;
            g.fill(bx, by, bx + CAT_BTN_W, by + CAT_BTN_H, bg);
            g.fill(bx, by + CAT_BTN_H - 1, bx + CAT_BTN_W, by + CAT_BTN_H,
                    active ? f.color : EditorUi.BG_DIVIDER);

            g.drawCenteredString(font, Component.translatable(f.labelKey()).getString(),
                    bx + CAT_BTN_W / 2, by + (CAT_BTN_H - font.lineHeight) / 2 + 1,
                    active ? f.color : EditorUi.SECONDARY);

            catBtnRects.add(new int[]{bx, by, CAT_BTN_W, CAT_BTN_H, f.ordinal()});
            bx += CAT_BTN_W + CAT_BTN_GAP;
        }
    }

    private void drawList(GuiGraphics g, int mx, int my) {
        int x = leftPos + EditorUi.GAP;
        int w = GUI_W - EditorUi.GAP * 2 - EditorUi.SCROLL_W - 2;
        int ly = topPos + LIST_Y;
        Set<String> selected = selectedSet();

        hoveredIndex = -1;

        for (int i = 0; i < VISIBLE_ROWS; i++) {
            int idx = i + scrollOffset;
            if (idx >= displayed.size()) break;

            MobEffect effect = displayed.get(idx);
            ResourceLocation rl = ForgeRegistries.MOB_EFFECTS.getKey(effect);
            if (rl == null) continue;

            boolean picked = selected.contains(rl.toString());
            int color = colorOf(effect);
            int y = ly + i * EditorUi.ROW_H;
            boolean hover = mx >= x && mx < x + w && my >= y && my < y + EditorUi.ROW_H - 2;
            if (hover) hoveredIndex = idx;

            int bg = picked ? (hover ? 0x80506A50 : 0x50506A50)
                    : (hover ? EditorUi.BG_ROW_HOVER : EditorUi.BG_ROW);
            g.fill(x, y, x + w, y + EditorUi.ROW_H - 2, bg);

            // 类别色条
            g.fill(x, y, x + 2, y + EditorUi.ROW_H - 2, color);

            int ty = y + (EditorUi.ROW_H - 2 - font.lineHeight) / 2 + 1;
            g.drawString(font, picked ? "◉" : "○", x + 6, ty, picked ? color : EditorUi.SECONDARY);

            String idText = EditorUi.ellipsize(font, rl.toString(), 140);
            int idX = x + w - font.width(idText) - 6;

            String name = effect.getDisplayName().getString();
            int nameMax = Math.max(20, idX - 8 - (x + 18));
            g.drawString(font, EditorUi.ellipsize(font, name, nameMax), x + 18, ty, color);
            g.drawString(font, idText, idX, ty, EditorUi.SECONDARY);
        }

        if (displayed.isEmpty()) {
            g.drawString(font,
                    Component.translatable("screen.infinitestats.attack_effect.no_match").getString(),
                    x + 6, ly + 6, EditorUi.SECONDARY);
        }

        EditorUi.scrollbar(g, mx, my, leftPos + GUI_W - EditorUi.GAP - EditorUi.SCROLL_W,
                ly, LIST_H - 2, scrollOffset, maxScroll, VISIBLE_ROWS);
    }

    /** 效果类别配色；未分类的按中性色画。 */
    private static int colorOf(MobEffect effect) {
        MobEffectCategory category = effect.getCategory();
        if (category == null) return DebuffFilterScreen.COLOR_UNKNOWN;
        return switch (category) {
            case BENEFICIAL -> DebuffFilterScreen.COLOR_BENEFICIAL;
            case HARMFUL -> DebuffFilterScreen.COLOR_HARMFUL;
            case NEUTRAL -> DebuffFilterScreen.COLOR_NEUTRAL;
        };
    }

    private void drawTooltip(GuiGraphics g, int mx, int my) {
        if (hoveredIndex < 0 || hoveredIndex >= displayed.size()) return;
        MobEffect effect = displayed.get(hoveredIndex);
        ResourceLocation rl = ForgeRegistries.MOB_EFFECTS.getKey(effect);
        if (rl == null) return;

        String id = rl.toString();
        boolean toSelf = selfSelected.contains(id);
        boolean toTarget = targetSelected.contains(id);

        List<String> lines = new ArrayList<>();
        lines.add("§f§l" + effect.getDisplayName().getString());

        MobEffectCategory category = effect.getCategory();
        String categoryText = category == null ? "?" : switch (category) {
            case BENEFICIAL -> Component.translatable("screen.infinitestats.debuff_filter.cat_beneficial").getString();
            case HARMFUL -> Component.translatable("screen.infinitestats.debuff_filter.cat_harmful").getString();
            case NEUTRAL -> Component.translatable("screen.infinitestats.debuff_filter.cat_neutral").getString();
        };
        lines.add("§7" + Component.translatable("screen.infinitestats.attack_effect.tooltip_category",
                categoryText).getString());

        if (effect.isInstantenous()) {
            lines.add(Component.translatable("screen.infinitestats.attack_effect.tooltip_instant").getString());
        }

        String desc = DebuffFilterScreen.effectDescription(rl);
        if (desc != null) {
            lines.add("");
            for (String line : EditorUi.wrap(font, desc, 190)) {
                lines.add(line.isEmpty() ? "§8§m        " : "§7" + line);
            }
        }

        lines.add("");
        lines.add((toTarget ? "§a✔ " : "§7✘ ") + Component.translatable(
                "screen.infinitestats.attack_effect.target_target").getString());
        lines.add((toSelf ? "§a✔ " : "§7✘ ") + Component.translatable(
                "screen.infinitestats.attack_effect.target_self").getString());
        lines.add("§8" + id);
        lines.add("§8" + Component.translatable("screen.infinitestats.debuff_filter.tooltip_click").getString());
        queueTooltip(g, mx, my, lines, colorOf(effect));
    }

    /** 悬停三个选项按钮时说明各自含义。 */
    private void drawOptionHints(GuiGraphics g, int mx, int my) {
        if (hover(targetButton, mx, my)) {
            queueTooltip(g, mx, my, List.of(
                    "§f§l" + targetLabel().getString(),
                    "§7" + Component.translatable("screen.infinitestats.attack_effect.hint_target").getString(),
                    "§8" + Component.translatable("screen.infinitestats.attack_effect.hint_cycle").getString()),
                    side.color);
        } else if (hover(durationButton, mx, my)) {
            queueTooltip(g, mx, my, List.of(
                    "§f§l" + durationLabel().getString(),
                    "§7" + Component.translatable("screen.infinitestats.attack_effect.target_label",
                            Component.translatable(side.key())).getString(),
                    "§7" + Component.translatable("screen.infinitestats.attack_effect.hint_duration").getString(),
                    "§8" + Component.translatable("screen.infinitestats.attack_effect.hint_cycle").getString()),
                    EditorUi.GOLD);
        } else if (hover(amplifierButton, mx, my)) {
            queueTooltip(g, mx, my, List.of(
                    "§f§l" + amplifierLabel().getString(),
                    "§7" + Component.translatable("screen.infinitestats.attack_effect.target_label",
                            Component.translatable(side.key())).getString(),
                    "§7" + Component.translatable("screen.infinitestats.attack_effect.hint_amplifier").getString(),
                    "§8" + Component.translatable("screen.infinitestats.attack_effect.hint_cycle").getString()),
                    DebuffFilterScreen.COLOR_BENEFICIAL);
        }
    }

    private static boolean hover(Button button, int mx, int my) {
        return button != null && button.visible && button.isMouseOver(mx, my);
    }

    // ======================== 鼠标输入 ========================

    @Override
    protected boolean onPanelClick(int mx, int my, int button) {
        if (button != 0) return false;

        // 类别筛选
        for (int[] r : catBtnRects) {
            if (mx >= r[0] && mx < r[0] + r[2] && my >= r[1] && my < r[1] + r[3]) {
                categoryFilter = CatFilter.values()[r[4]];
                scrollOffset = 0;
                applyFilters();
                playClick();
                return true;
            }
        }

        // 列表条目
        if (hoveredIndex >= 0 && hoveredIndex < displayed.size()) {
            toggleEffect(displayed.get(hoveredIndex));
            return true;
        }

        // 滚动条
        if (maxScroll > 0 && EditorUi.onScrollbar(mx, my, scrollbarX(), LIST_Y, LIST_H - 2)) {
            scrollbarDragging = true;
            scrollOffset = EditorUi.scrollFromMouseY(my, LIST_Y, LIST_H - 2, maxScroll, VISIBLE_ROWS);
            return true;
        }
        return false;
    }

    @Override
    protected boolean onPanelDrag(int mx, int my, int button, int dx, int dy) {
        if (scrollbarDragging && maxScroll > 0) {
            scrollOffset = EditorUi.scrollFromMouseY(my, LIST_Y, LIST_H - 2, maxScroll, VISIBLE_ROWS);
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
            scrollOffset = clamp(scrollOffset + (delta > 0 ? -1 : 1), 0, maxScroll);
            return true;
        }
        return false;
    }

    private int scrollbarX() {
        return GUI_W - EditorUi.GAP - EditorUi.SCROLL_W;
    }

    // ======================== 键盘输入 ========================

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_UP || keyCode == GLFW.GLFW_KEY_DOWN) {
            if (maxScroll > 0) {
                scrollOffset = clamp(scrollOffset + (keyCode == GLFW.GLFW_KEY_UP ? -1 : 1), 0, maxScroll);
            }
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean isPauseScreen() {
        return true;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
