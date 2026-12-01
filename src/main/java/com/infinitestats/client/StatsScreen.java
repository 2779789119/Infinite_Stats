package com.infinitestats.client;

import com.infinitestats.Config;
import com.infinitestats.compat.JechCompat;
import com.infinitestats.compat.ProjectEBridge;
import com.infinitestats.network.NetworkHandler;
import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.client.gui.components.EditBox;
import com.infinitestats.stats.StatCategory;
import com.infinitestats.stats.StatType;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

import java.util.*;

/**
 * 无限属性系统 GUI — v5.0 全面重构
 * <p>
 * 新增：属性图标系统、拨动开关（Toggle型）、增强提示框、类别点数统计、
 * 点击音效、自动保存设置、法力条优化。
 * 所有 GUI 元素统一跟随缩放，右键拖动，Ctrl+滚轮缩放，中键重置。
 */
public class StatsScreen extends PanelScreen {

    // ======================== 布局常量（面板坐标系，未缩放） ========================

    private static final int GUI_WIDTH = 440;
    private static final int GUI_HEIGHT = 376;
    private static final int HEADER_H = 76;
    private static final int TAB_H = 30;
    private static final int CARD_H = 30;
    private static final int CARD_GAP = 2;
    private static final int MAX_VISIBLE = 6;
    private static final int FOOTER_H = 58;
    private static final int SCROLLBAR_W = 6;
    private static final int BTN_W = 24;
    private static final int BTN_H = 18;
    private static final int ICON_SIZE = 16;
    private static final int TOGGLE_W = 28;
    private static final int TOGGLE_H = 14;

    // 缩放与拖动
    private static final float MIN_SCALE = 0.5f;
    private static final float MAX_SCALE = 3.0f;
    private static final float SCALE_STEP = 0.05f;

    // ======================== 颜色常量 ========================

    private static final int BG_PANEL = 0xE81A1A2E;
    private static final int BG_CARD = 0x50252535;
    private static final int BG_CARD_HOVER = 0x80353550;
    private static final int BG_BTN_PLUS = 0xFF1A5334;
    private static final int BG_BTN_PLUS_HOVER = 0xFF2D8A4E;
    private static final int BG_BTN_MINUS = 0xFF4A1A2E;
    private static final int BG_BTN_MINUS_HOVER = 0xFF8A2D4E;
    private static final int BG_TAB = 0x50252535;
    private static final int BG_TAB_SELECTED = 0x80252540;
    private static final int BG_XP_BAR = 0x50252535;
    private static final int BG_XP_FILL = 0xFF4ADE80;

    private static final int TEXT_PRIMARY = 0xFFE2E8F0;
    private static final int TEXT_SECONDARY = 0xFF94A3B8;
    private static final int TEXT_GOLD = 0xFFFFD166;
    private static final int TEXT_ACTIVE = 0xFF4ADE80;
    private static final int TEXT_NEGATIVE = 0xFFF87171; // 负属性值红色警示
    private static final int TEXT_LEVEL = 0xFF60A5FA;
    private static final int TEXT_POINTS = 0xFFFFD166;
    private static final int TEXT_POINTS_ZERO = 0xFF64748B;
    private static final int TEXT_POINTS_NEGATIVE = 0xFFF87171; // 可用点数为负也红色
    private static final int TEXT_BUTTON = 0xFFFFFFFF;
    private static final int TEXT_HINT = 0xFF64748B;
    private static final int TEXT_TOGGLE_ON = 0xFF4ADE80;
    private static final int TEXT_TOGGLE_OFF = 0xFF64748B;

    // ======================== 状态 ========================

    private int leftPos, topPos;
    private int contentTop, contentHeight;
    private StatCategory selectedCategory = StatCategory.ATTACK;
    private PlayerStats cachedStats;
    private int scrollOffset;
    private int maxScroll;
    private int addAmountIndex; // 0..4 → x1,x10,x100,x1000,x10000
    private boolean maxMode; // true=一次加满


    /** 上次播放 click 音效的 tick 数（避免重复） */
    private long lastSoundTick;
    /** 当前鼠标悬停的按钮索引（卡片内），用于 tooltip */
    private int hoveredCardIndex = -1;
    private int hoveredBtnType = 0; // 0=none, 1=minus, 2=plus, 3=toggle

    // 缩放与拖动
    private int dragOffsetX, dragOffsetY;
    private boolean isDragging;
    private int dragStartMouseX, dragStartMouseY;
    private int dragStartPanelX, dragStartPanelY;

    private final List<Button> dynamicButtons = new ArrayList<>();
    private final Map<StatCategory, List<StatType>> categoryStats = new EnumMap<>(StatCategory.class);

    // ═══════ 外部属性折叠分组 ═══════

    /** 显示列表条目 — 可能是分组头或属性卡片 */
    private static class DisplayEntry {
        final boolean isHeader;
        final String namespace;
        final int groupSize;
        final StatType stat;
        private DisplayEntry(boolean isHeader, String namespace, int groupSize, StatType stat) {
            this.isHeader = isHeader;
            this.namespace = namespace;
            this.groupSize = groupSize;
            this.stat = stat;
        }
        static DisplayEntry header(String ns, int size) { return new DisplayEntry(true, ns, size, null); }
        static DisplayEntry statCard(StatType s) { return new DisplayEntry(false, null, 0, s); }
    }

    private final Map<String, List<StatType>> externalGroups = new LinkedHashMap<>();
    private final List<DisplayEntry> externalDisplayList = new ArrayList<>();
    private final Set<String> collapsedExternalGroups = new HashSet<>();

    // ═══════ 搜索与收藏 ═══════
    private EditBox searchBox;
    private Button favoritesBtn;
    /** 自动入库：顶部「存储优先级」与「入库过滤」两个入口（与主线同一行、同一位置）。 */
    private Button depositBtn;
    private Button depositFilterBtn;
    private String depositLabelCache;
    private boolean favoritesOnly;

    private static final String[] ADD_LABELS = {"x1", "x10", "x100", "x1000", "x10000"};
    private static final long[] ADD_VALUES = {1, 10, 100, 1000, 10000};

    // ======================== 属性图标映射 ========================

    private static final Map<String, ItemStack> STAT_ICONS = new HashMap<>();

    static {
        // ═══════ 攻击 ═══════
        icon("attack_damage", Items.DIAMOND_SWORD);
        icon("attack_speed", Items.GOLDEN_SWORD);
        icon("crit_chance", Items.IRON_SWORD);
        icon("crit_damage", Items.NETHERITE_SWORD);
        icon("armor_penetration", Items.ARROW);
        icon("knockback_power", Items.PISTON);
        icon("projectile_damage", Items.BOW);
        icon("life_steal", Items.GOLDEN_APPLE);
        icon("life_steal_aoe", Items.ENCHANTED_GOLDEN_APPLE);
        icon("damage_reflection", Items.SHIELD);
        icon("execute", Items.WITHER_SKELETON_SKULL);
        icon("true_damage", Items.NETHERITE_AXE);
        icon("reduce_max_health", Items.WITHER_ROSE);
        icon("scope_attack", Items.TRIDENT);
        icon("repulsion", Items.SLIME_BALL);
        icon("infinite_arrows", Items.SPECTRAL_ARROW);

        // ═══════ 防御 ═══════
        icon("max_health", Items.RED_BED);
        icon("armor", Items.DIAMOND_CHESTPLATE);
        icon("armor_toughness", Items.NETHERITE_CHESTPLATE);
        icon("health_regen", Items.GLISTERING_MELON_SLICE);
        icon("damage_reduction", Items.IRON_CHESTPLATE);
        icon("knockback_resist", Items.ANVIL);
        icon("fall_resist", Items.FEATHER);
        icon("fire_immunity", Items.BLAZE_POWDER);
        icon("projectile_immunity", Items.SPECTRAL_ARROW);
        icon("explosion_immunity", Items.TNT);
        icon("suffocation_immunity", Items.SAND);
        icon("auto_revive", Items.TOTEM_OF_UNDYING);
        icon("block_chance", Items.SHIELD);
        icon("absorption_shield", Items.GOLDEN_APPLE);
        icon("dodge_chance", Items.RABBIT_FOOT);
        icon("debuff_immunity", Items.MILK_BUCKET);
        icon("invincibility", Items.END_CRYSTAL);

        // ═══════ 机动 ═══════
        icon("movement_speed", Items.LEATHER_BOOTS);
        icon("swim_speed", Items.WATER_BUCKET);
        icon("jump_height", Items.RABBIT_FOOT);
        icon("step_height", Items.LADDER);
        icon("fly_speed", Items.ELYTRA);
        icon("fly", Items.ELYTRA);
        icon("no_fall_damage", Items.FEATHER);
        icon("auto_step", Items.OAK_STAIRS);
        icon("dash_cooldown", Items.CLOCK);

        // ═══════ 功能 ═══════
        icon("luck", Items.RABBIT_FOOT);
        icon("mining_speed", Items.DIAMOND_PICKAXE);
        icon("reach", Items.STICK);
        icon("xp_gain", Items.EXPERIENCE_BOTTLE);
        icon("loot_luck", Items.CHEST);
        icon("night_vision", Items.GOLDEN_CARROT);
        icon("water_breathing", Items.PUFFERFISH);
        icon("no_hunger", Items.COOKED_BEEF);
        icon("item_magnet", Items.HOPPER);
        icon("invisibility", Items.GLASS_BOTTLE);
        icon("vein_miner", Items.IRON_PICKAXE);
        icon("auto_smelt", Items.FURNACE);
        icon("xp_magnet", Items.EXPERIENCE_BOTTLE);
        icon("projectile_tracking", Items.SPECTRAL_ARROW);
        icon("no_invincibility_frames", Items.BLAZE_ROD);
        icon("double_loot", Items.CHEST_MINECART);
        icon("extra_loot_slot", Items.BUNDLE);
        icon("mining_level", Items.NETHERITE_PICKAXE);
        icon("entity_reach", Items.LEAD);
        icon("crafting_bonus", Items.CRAFTING_TABLE);
        icon("bow_draw_speed", Items.CROSSBOW);
        icon("use_speed", Items.CLOCK);
        icon("auto_repair", Items.ANVIL);
        icon("time_accel", Items.CLOCK);
        icon("time_accel_radius", Items.COMPASS);
        icon("cooldown_reduction", Items.ENDER_EYE);
        icon("cross_dimension_teleport", Items.ENDER_PEARL);
        icon("fixed_point_teleport", Items.LODESTONE);
        icon("portable_crafting", Items.CRAFTING_TABLE);
        icon("portable_furnace", Items.FURNACE);
        icon("portable_anvil", Items.ANVIL);
        icon("pe_auto_learn", Items.BOOK);
        icon("auto_deposit", Items.ENDER_CHEST);
        icon("portable_ender_chest", Items.ENDER_CHEST);
        icon("portable_smithing", Items.SMITHING_TABLE);
        icon("portable_stonecutter", Items.STONECUTTER);
        icon("portable_loom", Items.LOOM);
        icon("portable_cartography", Items.CARTOGRAPHY_TABLE);
        icon("portable_grindstone", Items.GRINDSTONE);
        // 下面两条默认被 .hidden() 隐藏，只有把配置 GUI.showHiddenStats 打开时才会用到图标
        icon("portable_brewing", Items.BREWING_STAND);
        icon("portable_enchanting", Items.ENCHANTING_TABLE);
        icon("weather_control", Items.LIGHTNING_ROD);
        icon("chunk_loader", Items.BEACON);
        icon("multi_shot", Items.CROSSBOW);
        icon("extra_strike", Items.STONE_SWORD);
        icon("multi_jump", Items.RABBIT_FOOT);
        icon("climb_speed", Items.LADDER);
        icon("always_eat", Items.COOKED_BEEF);
        icon("keep_inventory", Items.SHULKER_BOX);
        icon("keep_xp", Items.EXPERIENCE_BOTTLE);
        icon("trade_discount", Items.EMERALD);
        icon("trade_restock", Items.EMERALD);
        icon("instant_grow", Items.WHEAT);
        icon("auto_fish", Items.FISHING_ROD);
        icon("instant_bite", Items.COD);
        icon("breed_no_cooldown", Items.WHEAT);
        icon("create_infinite_stress", Items.COPPER_INGOT);
        icon("goety_infinite_soul", Items.SOUL_LANTERN);
        icon("infinite_energy", Items.REDSTONE_BLOCK);
        icon("infinite_mana", Items.LAPIS_LAZULI);
        icon("no_thirst", Items.POTION);
        icon("no_temperature", Items.CAMPFIRE);
        icon("infinite_ammo", Items.ARROW);
        icon("no_heat", Items.SNOWBALL);
        icon("no_recoil", Items.IRON_INGOT);
        icon("sbw_infinite_health", Items.SHIELD);
        icon("enchant_limit", Items.ENCHANTED_BOOK);
        icon("anvil_cost", Items.ANVIL);
        icon("entity_panel", Items.SPYGLASS);
        icon("ore_vision", Items.DIAMOND_ORE);
    }

    private static void icon(String statId, net.minecraft.world.item.Item item) {
        STAT_ICONS.put(statId, new ItemStack(item));
    }

    private static ItemStack getIcon(StatType stat) {
        ItemStack icon = STAT_ICONS.getOrDefault(stat.getId(), ItemStack.EMPTY);
        if (icon.isEmpty() && stat.getCategory() == StatCategory.EXTERNAL) {
            return DEFAULT_EXTERNAL_ICON;
        }
        return icon;
    }

    /** 外部属性的默认图标 */
    private static final ItemStack DEFAULT_EXTERNAL_ICON = new ItemStack(Items.KNOWLEDGE_BOOK);

    // ======================== 构造与初始化 ========================

    public StatsScreen() {
        super(Component.translatable("screen.infinitestats.title"));
    }

    @Override
    protected int panelW() {
        return GUI_WIDTH;
    }

    @Override
    protected int panelH() {
        return GUI_HEIGHT;
    }

    @Override
    protected void init() {
        super.init();
        dragOffsetX = ClientSettings.guiOffsetX;
        dragOffsetY = ClientSettings.guiOffsetY;
        recalcPanelPosition();
        cachedStats = getPlayerStats();
        buildCategoryMap();
        updateMaxScroll();
        rebuildAllWidgets();

        // 搜索框
        searchBox = new EditBox(font, 0, 0, 0, 0,
                Component.translatable("screen.infinitestats.search"));
        searchBox.setMaxLength(30);
        searchBox.setResponder(s -> {
            scrollOffset = 0;
            buildCategoryMap();
            updateMaxScroll();
            rebuildAllWidgets();
        });
        addRenderableWidget(searchBox);

        // 收藏过滤按钮
        favoritesBtn = addRenderableWidget(Button.builder(
                Component.literal("\u2606"), b -> {
                    favoritesOnly = !favoritesOnly;
                    b.setMessage(Component.literal(favoritesOnly ? "\u2605" : "\u2606"));
                    scrollOffset = 0;
                    buildCategoryMap();
                    updateMaxScroll();
                    rebuildAllWidgets();
                })
                .pos(0, 0).size(14, 14).build());

        // 自动入库：存储优先级 + 白 / 黑名单过滤（与搜索框同一行，右侧那一段）
        depositBtn = addRenderableWidget(new PixelButton(0, 0, 10, 14,
                Component.empty(), 0x503B5E8A, 0x805080B0, 0xFF94A3B8,
                b -> openDepositPriority()));
        depositFilterBtn = addRenderableWidget(new PixelButton(0, 0, 10, 14,
                Component.translatable("gui.infinitestats.deposit.filter"),
                0x503B5E8A, 0x805080B0, 0xFF94A3B8,
                b -> openDepositFilter()));
        updateDepositLabel();

        // 把搜索框和按钮放到正确位置（必须在 addRenderableWidget 之后）
        repositionSearch();
    }

    private static final int SEARCH_BAR_H = 16;
    private static final int STAR_BTN_SIZE = 12;

    private void recalcPanelPosition() {
        // 面板原点恒为 (0,0)：居中、缩放与拖动都由 PanelScreen 负责
        leftPos = 0;
        topPos = 0;
        contentTop = HEADER_H + TAB_H + SEARCH_BAR_H + 4;
        contentHeight = MAX_VISIBLE * (CARD_H + CARD_GAP) - CARD_GAP;
        repositionSearch();
    }

    private void repositionSearch() {
        if (searchBox != null) {
            // widgets 在 pose.transform 内渲染，坐标须为面板内坐标
            searchBox.setX(8);
            searchBox.setY(HEADER_H + TAB_H + 1);
            searchBox.setWidth(120);
            searchBox.setHeight(14);
        }
        if (favoritesBtn != null) {
            favoritesBtn.setX(132);
            favoritesBtn.setY(HEADER_H + TAB_H + 1);
        }
        if (depositBtn != null) {
            depositBtn.setX(150);
            depositBtn.setY(HEADER_H + TAB_H + 1);
            depositBtn.setWidth(176);
        }
        if (depositFilterBtn != null) {
            depositFilterBtn.setX(330);
            depositFilterBtn.setY(HEADER_H + TAB_H + 1);
            depositFilterBtn.setWidth(GUI_WIDTH - SCROLLBAR_W - 8 - 330);
        }
    }

    @Override
    public void tick() {
        super.tick();
        cachedStats = getPlayerStats();
        updateDepositLabel();
    }

    /** 刷新顶部两个入库入口的文案与提示（数据没同步时显示占位）。 */
    private void updateDepositLabel() {
        if (depositBtn == null) return;
        boolean available = cachedStats != null;
        java.util.List<String> order = available
                ? cachedStats.getEffectiveAutoDepositPriority() : java.util.List.of();
        int filterSize = available ? cachedStats.getAutoDepositFilterList().size() : 0;
        boolean whitelist = available && cachedStats.isAutoDepositUseWhitelist();

        String signature = available + "|" + String.join(",", order) + "|" + filterSize + "|" + whitelist;
        if (signature.equals(depositLabelCache)) return;
        depositLabelCache = signature;

        if (depositFilterBtn != null) {
            depositFilterBtn.setTooltip(net.minecraft.client.gui.components.Tooltip.create(
                    Component.translatable(available
                            ? "gui.infinitestats.deposit.filter_tooltip"
                            : "gui.infinitestats.deposit.locked_tip",
                            Component.translatable(whitelist
                                    ? "gui.infinitestats.deposit.mode_whitelist"
                                    : "gui.infinitestats.deposit.mode_blacklist").getString(),
                            String.valueOf(filterSize))));
        }
        if (!available) {
            depositBtn.setMessage(Component.translatable("gui.infinitestats.deposit.locked"));
            depositBtn.setTooltip(net.minecraft.client.gui.components.Tooltip.create(
                    Component.translatable("gui.infinitestats.deposit.locked_tip")));
            return;
        }

        StringBuilder orderText = new StringBuilder();
        StringBuilder orderTip = new StringBuilder();
        for (int i = 0; i < order.size(); i++) {
            String name = storageShortName(order.get(i));
            if (i > 0) {
                orderText.append(" › ");
                orderTip.append(" → ");
            }
            orderText.append(name);
            orderTip.append(name);
        }
        depositBtn.setMessage(Component.translatable("gui.infinitestats.deposit.priority", orderText.toString()));
        depositBtn.setTooltip(net.minecraft.client.gui.components.Tooltip.create(
                Component.translatable("gui.infinitestats.deposit.tooltip", orderTip.toString())));
    }

    private static String storageShortName(String key) {
        return Component.translatable("gui.infinitestats.storage." + key).getString();
    }

    /** 打开存储优先级（自动入库作用域）。没加点也能先把顺序配好。 */
    private void openDepositPriority() {
        if (minecraft != null) {
            minecraft.setScreen(new NetworkPriorityScreen(
                    this, com.infinitestats.stats.PlayerStats.SCOPE_AUTO_DEPOSIT));
        }
    }

    /** 打开自动入库白 / 黑名单。 */
    private void openDepositFilter() {
        if (minecraft != null) minecraft.setScreen(new AutoDepositFilterScreen());
    }

    private PlayerStats getPlayerStats() {
        var player = Minecraft.getInstance().player;
        if (player != null) {
            var cap = PlayerStatsProvider.of(player);
            if (cap.isPresent()) return cap.orElse(null);
        }
        return null;
    }

    /**
     * 服务端下发新的外部属性清单后重建面板（管理员热重扫时面板可能正开着）。
     * <p>
     * 本地 {@code StatType} 已经被 {@code applyExternalSnapshot} 覆盖成服务端那份，
     * 这里只需要把界面缓存（分类列表 / 分组 / 控件）重算一遍。
     */
    public void reloadExternalStats() {
        buildCategoryMap();
        rebuildAllWidgets();
    }

    private void buildCategoryMap() {
        categoryStats.clear();
        // 当前选中的分类被配置隐藏时回退到第一个可见分类，否则列表会整页空白
        if (Config.isCategoryHidden(selectedCategory.name())) {
            StatCategory[] visible = visibleCategories();
            if (visible.length > 0) selectedCategory = visible[0];
        }
        String search = searchBox != null ? searchBox.getValue().toLowerCase().trim() : "";

        for (StatCategory cat : StatCategory.values()) {
            if (Config.isCategoryHidden(cat.name())) continue;
            List<StatType> list = new ArrayList<>();
            for (StatType stat : StatType.ALL_STATS) {
                if (stat.getCategory() == cat) {
                    if (!stat.isHidden() || Config.SHOW_HIDDEN_STATS.get()) {
                        // 「功能开关」关闭的条目：面板一律不显示（三种模式都一样）
                        if (cachedStats != null && cachedStats.isStatDisabled(stat.getId())) {
                            continue;
                        }
                        if (stat.getId().equals("pe_auto_learn") && !ProjectEBridge.isProjectELoaded()) {
                            continue;
                        }
                        if (matchesSearch(stat, search)) {
                            list.add(stat);
                        }
                    }
                }
            }
            // 仅收藏模式：当前分类只保留已收藏的属性
            if (favoritesOnly && cachedStats != null) {
                list.removeIf(s -> !cachedStats.isFavorite(s.getId()));
            }
            categoryStats.put(cat, list);
        }
        // 为 EXTERNAL 分类构建命名空间分组
        List<StatType> externalStats = categoryStats.get(StatCategory.EXTERNAL);
        if (externalStats != null && !externalStats.isEmpty()) {
            externalGroups.clear();
            for (StatType stat : externalStats) {
                String ns = extractModNamespace(stat);
                externalGroups.computeIfAbsent(ns, k -> new ArrayList<>()).add(stat);
            }
            buildExternalDisplayList();
        }
    }

    private boolean matchesSearch(StatType stat, String search) {
        if (search.isEmpty()) return true;
        String name = getStatDisplayName(stat).toLowerCase();
        String desc = stat.getDescription() != null ? stat.getDescription().toLowerCase() : "";
        String attr = stat.getAttributeName() != null ? stat.getAttributeName().toLowerCase() : "";
        return JechCompat.matches(name, search) || JechCompat.matches(desc, search)
                || JechCompat.matches(stat.getId().toLowerCase(), search)
                || (!attr.isEmpty() && JechCompat.matches(attr, search));
    }

    /**
     * 从外部属性 ID（attr.modid.path）提取模组命名空间
     */
    private static String extractModNamespace(StatType stat) {
        String id = stat.getId();
        if (id.startsWith("attr.")) {
            int secondDot = id.indexOf('.', 5);
            if (secondDot > 0) {
                return id.substring(5, secondDot);
            }
        }
        return "other";
    }

    /**
     * 根据折叠状态重建外部属性显示列表（分组头 + 展开的属性卡片）
     */
    private void buildExternalDisplayList() {
        externalDisplayList.clear();
        for (Map.Entry<String, List<StatType>> group : externalGroups.entrySet()) {
            String ns = group.getKey();
            List<StatType> stats = group.getValue();
            externalDisplayList.add(DisplayEntry.header(ns, stats.size()));
            if (!collapsedExternalGroups.contains(ns)) {
                for (StatType stat : stats) {
                    externalDisplayList.add(DisplayEntry.statCard(stat));
                }
            }
        }
    }

    /**
     * 切换外部属性组的折叠/展开状态
     */
    private void toggleExternalGroup(String namespace) {
        if (collapsedExternalGroups.contains(namespace)) {
            collapsedExternalGroups.remove(namespace);
        } else {
            collapsedExternalGroups.add(namespace);
        }
        buildExternalDisplayList();
        // 保持当前滚动位置，不重置到顶部
        updateMaxScroll();
        if (scrollOffset > maxScroll) {
            scrollOffset = maxScroll;
        }
        rebuildAllWidgets();
    }

    @Override
    public void onClose() {
        // 自动保存客户端设置
        ClientSettings.save();
        super.onClose();
    }

    // ======================== 音效 ========================

    private void playClickSound() {
        if (minecraft == null) return;
        long now = System.currentTimeMillis();
        if (now - lastSoundTick < 50) return; // 防抖
        lastSoundTick = now;
        minecraft.getSoundManager().play(
                SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
    }

    // ======================== Widget 管理（面板坐标系） ========================

    private void rebuildAllWidgets() {
        clearWidgets();
        dynamicButtons.clear();

        addCategoryTabs();
        addStatCardButtons();
        addBatchModeButtons();
        addResetButtons();
        addPanelNavButtons();

        // 恢复常驻组件（clearWidgets 会清掉）
        if (searchBox != null) addRenderableWidget(searchBox);
        if (favoritesBtn != null) addRenderableWidget(favoritesBtn);
        if (depositBtn != null) addRenderableWidget(depositBtn);
        if (depositFilterBtn != null) addRenderableWidget(depositFilterBtn);
        repositionSearch();
    }

    /**
     * 当前可见的分类页签：配置 {@code GUI.hiddenCategories} 里列出的整组不显示。
     * <p>
     * 页签宽度、位置与数字键 1..9 的映射都必须用同一份数组，否则隐藏一个分类后
     * 后面的页签会错位、快捷键也会切到被隐藏的那一页。
     */
    private static StatCategory[] visibleCategories() {
        java.util.List<StatCategory> list = new ArrayList<>();
        for (StatCategory cat : StatCategory.values()) {
            if (!Config.isCategoryHidden(cat.name())) list.add(cat);
        }
        return list.toArray(new StatCategory[0]);
    }

    private void addCategoryTabs() {
        StatCategory[] cats = visibleCategories();
        if (cats.length == 0) return;
        int tabWidth = GUI_WIDTH / cats.length;
        for (int i = 0; i < cats.length; i++) {
            final StatCategory cat = cats[i];
            int tx = i * tabWidth;
            long pts = getCategoryAllocatedPoints(cat);
            boolean selected = cat == selectedCategory;
            Button btn = new TabButton(tx + 3, HEADER_H + 2, tabWidth - 6, TAB_H - 4,
                    Component.translatable(cat.getTranslationKey()),
                    pts, cat.getColor(), selected, b -> selectCategory(cat));
            addRenderableWidget(btn);
        }
    }

    private long getCategoryAllocatedPoints(StatCategory cat) {
        return cachedStats != null ? cachedStats.getCategoryPoints(cat) : 0L;
    }

    private void addStatCardButtons() {
        if (selectedCategory == StatCategory.EXTERNAL) {
            addExternalStatCardButtons();
            return;
        }

        List<StatType> stats = categoryStats.get(selectedCategory);
        if (stats == null || stats.isEmpty()) return;

        for (int i = 0; i < MAX_VISIBLE; i++) {
            int cardIndex = i + scrollOffset;
            if (cardIndex >= stats.size()) break;

            StatType stat = stats.get(cardIndex);
            int cardY = contentTop + i * (CARD_H + CARD_GAP);
            int btnY = cardY + (CARD_H - BTN_H) / 2;
            int rightEdge = GUI_WIDTH - SCROLLBAR_W - 8;

            if (stat.isToggle()) {
                // 拨动开关区域（在右侧）
                int toggleX = rightEdge - TOGGLE_W - 2;
                int toggleY = cardY + (CARD_H - TOGGLE_H) / 2;
                Button toggleBtn = new ToggleSwitchButton(toggleX, toggleY, TOGGLE_W, TOGGLE_H, stat,
                        b -> toggleStat(stat));
                addRenderableWidget(toggleBtn);
                dynamicButtons.add(toggleBtn);
            } else {
                int minusX = rightEdge - BTN_W * 2 - 4;
                int plusX = minusX + BTN_W + 4;

                Button plusBtn = new PixelButton(plusX, btnY, BTN_W, BTN_H,
                        Component.literal("+"),
                        BG_BTN_PLUS, BG_BTN_PLUS_HOVER, TEXT_BUTTON,
                        b -> { playClickSound(); modifyPoints(stat, getBatchAmount(stat, true)); });
                addRenderableWidget(plusBtn);
                dynamicButtons.add(plusBtn);

                Button minusBtn = new PixelButton(minusX, btnY, BTN_W, BTN_H,
                        Component.literal("−"),
                        BG_BTN_MINUS, BG_BTN_MINUS_HOVER, TEXT_BUTTON,
                        b -> { playClickSound(); modifyPoints(stat, -getBatchAmount(stat, false)); });
                addRenderableWidget(minusBtn);
                dynamicButtons.add(minusBtn);
            }
        }
    }

    private void addExternalStatCardButtons() {
        if (externalDisplayList.isEmpty()) return;

        for (int i = 0; i < MAX_VISIBLE; i++) {
            int displayIndex = i + scrollOffset;
            if (displayIndex >= externalDisplayList.size()) break;

            DisplayEntry entry = externalDisplayList.get(displayIndex);
            if (entry.isHeader) continue; // 分组头不添加按钮

            StatType stat = entry.stat;
            int cardY = contentTop + i * (CARD_H + CARD_GAP);
            int btnY = cardY + (CARD_H - BTN_H) / 2;
            int rightEdge = GUI_WIDTH - SCROLLBAR_W - 8;

            if (stat.isToggle()) {
                int toggleX = rightEdge - TOGGLE_W - 2;
                int toggleY = cardY + (CARD_H - TOGGLE_H) / 2;
                Button toggleBtn = new ToggleSwitchButton(toggleX, toggleY, TOGGLE_W, TOGGLE_H, stat,
                        b -> toggleStat(stat));
                addRenderableWidget(toggleBtn);
                dynamicButtons.add(toggleBtn);
            } else {
                int minusX = rightEdge - BTN_W * 2 - 4;
                int plusX = minusX + BTN_W + 4;

                Button plusBtn = new PixelButton(plusX, btnY, BTN_W, BTN_H,
                        Component.literal("+"),
                        BG_BTN_PLUS, BG_BTN_PLUS_HOVER, TEXT_BUTTON,
                        b -> { playClickSound(); modifyPoints(stat, getBatchAmount(stat, true)); });
                addRenderableWidget(plusBtn);
                dynamicButtons.add(plusBtn);

                Button minusBtn = new PixelButton(minusX, btnY, BTN_W, BTN_H,
                        Component.literal("−"),
                        BG_BTN_MINUS, BG_BTN_MINUS_HOVER, TEXT_BUTTON,
                        b -> { playClickSound(); modifyPoints(stat, -getBatchAmount(stat, false)); });
                addRenderableWidget(minusBtn);
                dynamicButtons.add(minusBtn);
            }
        }
    }

    private void addBatchModeButtons() {
        int footerY = GUI_HEIGHT - FOOTER_H + 26;
        int btnW = 64, gap = 4;

        // 倍率切换按钮：点击循环 x1 → x10 → x100 → x1000 → x10000（同时关闭 MAX）
        Button multBtn = new PixelButton(8, footerY, btnW, 14,
                Component.literal(ADD_LABELS[addAmountIndex]),
                0x50252535, 0x80353550, TEXT_SECONDARY,
                b -> {
                    playClickSound();
                    addAmountIndex = (addAmountIndex + 1) % ADD_LABELS.length;
                    maxMode = false;
                    rebuildAllWidgets();
                });
        addRenderableWidget(multBtn);

        // MAX 按钮：与倍率互斥，开启后一次加满
        Button maxBtn = new PixelButton(8 + btnW + gap, footerY, 48, 14,
                Component.literal("MAX"),
                maxMode ? 0xFFB45309 : 0x50252535,
                maxMode ? 0xFFD97706 : 0x80353550,
                maxMode ? TEXT_PRIMARY : TEXT_SECONDARY,
                b -> {
                    playClickSound();
                    maxMode = !maxMode;
                    rebuildAllWidgets();
                });
        addRenderableWidget(maxBtn);
    }

    private void addResetButtons() {
        int footerY = GUI_HEIGHT - FOOTER_H + 26;
        int btnWidth = 48;

        Button resetCatBtn = new PixelButton(
                GUI_WIDTH - SCROLLBAR_W - btnWidth * 2 - 24, footerY,
                btnWidth, 14,
                Component.translatable("screen.infinitestats.reset_category"),
                0x504A2A1A, 0x808A4A2E, TEXT_SECONDARY,
                b -> { playClickSound(); resetCategory(); });
        addRenderableWidget(resetCatBtn);

        Button resetAllBtn = new PixelButton(
                GUI_WIDTH - SCROLLBAR_W - btnWidth - 12, footerY,
                btnWidth, 14,
                Component.translatable("screen.infinitestats.reset_all"),
                0x504A1A1A, 0x808A2E2E, TEXT_SECONDARY,
                b -> { playClickSound(); resetAll(); });
        addRenderableWidget(resetAllBtn);
        // 传送点入口只在页脚导航栏保留一个（此处原先还有一个「传送点管理」，重复且挤压重置按钮）
    }

    /**
     * 页脚导航行：从主面板一键打开其它独立面板。
     * <p>
     * 每个入口带一个面板 id，命中配置 {@code GUI.hiddenPanels} 的直接不画 —— 这是「面板入口隐藏」
     * 在按钮层的落地（快捷键层见 {@code ClientEventHandler}）。入口数量会变，宽度按可用空间均分。
     */
    private void addPanelNavButtons() {
        int navY = GUI_HEIGHT - FOOTER_H + 4;
        int gap = 2;

        /**
         * 页脚入口。{@code requiresStat} 非空时，该开关属性没解锁就不显示这个入口
         * （例如「无尽背包」未解锁时不该出现在导航里）。
         */
        record Nav(String id, Component label, Runnable action, String requiresStat) {
            Nav(String id, Component label, Runnable action) {
                this(id, label, action, null);
            }
        }

        java.util.List<Nav> all = java.util.List.of(
                new Nav("waypoint", Component.translatable("gui.infinitestats.nav.waypoint"),
                        () -> { if (minecraft != null) minecraft.setScreen(new WaypointScreen()); }),
                new Nav("crossdim", Component.translatable("gui.infinitestats.nav.crossdim"),
                        () -> { if (minecraft != null) minecraft.setScreen(new CrossDimScreen()); }),
                new Nav("debuff_filter", Component.translatable("gui.infinitestats.nav.filter"),
                        this::openDebuffFilter),
                new Nav("achievements", Component.translatable("gui.infinitestats.nav.achievement"),
                        () -> { if (minecraft != null) minecraft.setScreen(new AchievementManagerScreen()); }),
                new Nav("item_editor", Component.translatable("gui.infinitestats.nav.item_editor"),
                        () -> { if (minecraft != null) minecraft.setScreen(new ItemEditorScreen()); }),
                new Nav("hud", Component.translatable("gui.infinitestats.nav.hud"),
                        () -> { if (minecraft != null) minecraft.setScreen(new HudEditScreen()); }),
                new Nav("portable_tools", Component.translatable("gui.infinitestats.nav.portable"),
                        () -> { if (minecraft != null) minecraft.setScreen(new PortableToolsScreen()); }),
                new Nav("bag", Component.translatable("gui.infinitestats.nav.bag"),
                        () -> { if (minecraft != null) ItemBagScreen.requestOpen(
                                com.infinitestats.menu.ItemBagMenu.PARENT_STATS); },
                        "item_bag"),
                new Nav("weather", Component.translatable("gui.infinitestats.nav.weather"),
                        () -> { if (minecraft != null) minecraft.setScreen(new WeatherScreen()); }),
                new Nav("chunk_loader", Component.translatable("gui.infinitestats.nav.chunk_loader"),
                        () -> { if (minecraft != null) minecraft.setScreen(new ChunkLoaderScreen()); }),
                new Nav("vein_miner", Component.translatable("gui.infinitestats.nav.vein"),
                        () -> { if (minecraft != null) minecraft.setScreen(new VeinMinerSettingsScreen()); }),
                new Nav("ore_vision", Component.translatable("gui.infinitestats.nav.ore_vision"),
                        this::openOreVision)
        );

        java.util.List<Nav> navs = new java.util.ArrayList<>();
        for (Nav nav : all) {
            if (com.infinitestats.Config.isPanelHidden(nav.id())) continue;
            if (nav.requiresStat() != null && !isStatActive(nav.requiresStat())) continue;
            navs.add(nav);
        }
        if (navs.isEmpty()) return;

        int btnW = Math.max(24, (GUI_WIDTH - 8 - (navs.size() - 1) * gap) / navs.size());
        int totalW = navs.size() * btnW + (navs.size() - 1) * gap;
        int startX = (GUI_WIDTH - totalW) / 2;
        for (int i = 0; i < navs.size(); i++) {
            Nav nav = navs.get(i);
            Button btn = new PixelButton(startX + i * (btnW + gap), navY, btnW, 16,
                    nav.label(), 0x503B5E8A, 0x805080B0, TEXT_SECONDARY,
                    b -> { playClickSound(); nav.action().run(); });
            addRenderableWidget(btn);
        }
    }

    /** 该开关属性当前是否已解锁（客户端只看本地同步过来的属性数据）。 */
    private boolean isStatActive(String statId) {
        if (minecraft == null || minecraft.player == null) return false;
        var stats = com.infinitestats.stats.PlayerStatsProvider.of(minecraft.player).orElse(null);
        return stats != null && stats.isToggleActive(statId);
    }

    /** 打开矿透设置：未解锁时给一条提示，避免玩家以为按钮坏了。 */
    private void openOreVision() {
        if (minecraft == null || minecraft.player == null) return;
        var stats = com.infinitestats.stats.PlayerStatsProvider.of(minecraft.player).orElse(null);
        if (stats == null || !stats.isToggleActive("ore_vision")) {
            minecraft.player.displayClientMessage(
                    Component.translatable("message.infinitestats.ore_vision_locked"), true);
            return;
        }
        minecraft.setScreen(new OreVisionSettingsScreen(this));
    }

    private void openDebuffFilter() {
        if (minecraft != null) {
            minecraft.setScreen(new DebuffFilterScreen());
        }
    }

    // ======================== 交互逻辑 ========================

    private void selectCategory(StatCategory cat) {
        if (cat == selectedCategory) return;
        playClickSound();
        selectedCategory = cat;
        scrollOffset = 0;
        updateMaxScroll();
        rebuildAllWidgets();
    }

    private void toggleStat(StatType stat) {
        if (cachedStats == null) return;
        long current = cachedStats.getStatLevel(stat);
        if (current >= stat.getMaxLevel()) {
            // 已激活 → 移除
            playClickSound();
            modifyPoints(stat, -stat.getMaxLevel());
        } else {
            // 未激活 → 激活：开关型不允许透支点数
            long needed = stat.getMaxLevel() - current;
            if (cachedStats.getAvailablePoints() < needed) {
                if (minecraft.player != null) {
                    minecraft.player.displayClientMessage(
                            net.minecraft.network.chat.Component.translatable("message.infinitestats.not_enough_points"),
                            true);
                }
                return;
            }
            playClickSound();
            modifyPoints(stat, needed);
        }
    }

    private void resetCategory() {
        NetworkHandler.CHANNEL.sendToServer(
                new NetworkHandler.ResetCategoryPacket(selectedCategory.getName()));
        if (cachedStats != null) {
            for (StatType stat : StatType.ALL_STATS) {
                if (stat.getCategory() == selectedCategory) {
                    cachedStats.resetStat(stat);
                }
            }
        }
    }

    private void resetAll() {
        NetworkHandler.CHANNEL.sendToServer(new NetworkHandler.ResetAllPacket());
        if (cachedStats != null) {
            cachedStats.resetAllPoints();
        }
    }

    private void modifyPoints(StatType stat, long amount) {
        if (cachedStats == null || amount == 0) return;

        // 先用本地副本校验：成功才发送网络包，避免服务器收到无效请求
        boolean success = amount > 0
                ? cachedStats.addPoints(stat, amount)
                : cachedStats.removePoints(stat, -amount);

        if (success) {
            NetworkHandler.CHANNEL.sendToServer(new NetworkHandler.ModifyStatPacket(stat.getId(), amount));
        } else {
            showNotEnoughPoints();
        }
    }

    private long getBatchAmount(StatType stat, boolean isAdd) {
        if (maxMode) { // MAX
            if (cachedStats == null) return 0L;
            long level = cachedStats.getStatLevel(stat);
            long available = cachedStats.getAvailablePoints();
            if (isAdd) {
                if (level >= 0) {
                    // 正值加正：消耗点数，受可用点数和上限约束
                    long space = (long) stat.getMaxLevel() - level;
                    return Math.max(0, Math.min(available, space));
                } else {
                    // 负值加正：往 0 靠近，返还点数，只需 -level 即可归零
                    return -level;
                }
            } else {
                if (level > 0) {
                    // 正值减：往 0 靠近，返还点数，最多减到 0
                    return level;
                } else {
                    // 负值减：远离零点，消耗点数，受可用点数和下限约束
                    long minLevel = -(long) stat.getMaxLevel();
                    long space = level - minLevel; // 还能降多少
                    return Math.max(0, Math.min(available, space));
                }
            }
        }
        // 非 MAX 模式：如果是消耗操作，受可用点数限制
        long base = ADD_VALUES[addAmountIndex];
        if (cachedStats != null) {
            long level = cachedStats.getStatLevel(stat);
            long available = cachedStats.getAvailablePoints();
            if (isAdd && level >= 0) {
                // 正值加正：消耗点数，不得超过可用点数和上限
                long space = (long) stat.getMaxLevel() - level;
                return Math.min(base, Math.min(available, space));
            } else if (!isAdd && level <= 0) {
                // 负值减：消耗点数，不得超过可用点数和下限
                long minLevel = -(long) stat.getMaxLevel();
                long space = level - minLevel;
                return Math.min(base, Math.min(available, space));
            }
        }
        return base;
    }

    private void showNotEnoughPoints() {
        if (minecraft != null && minecraft.player != null) {
            minecraft.player.displayClientMessage(
                    Component.translatable("message.infinitestats.not_enough_points"), true);
        }
    }

    /**
     * 快捷加点逻辑（= 键调用，共用）
     * current >= 0 时消耗点数，current < 0 时返还点数
     */
    private void handleQuickAdd(StatType stat) {
        if (cachedStats == null) return;
        long current = cachedStats.getStatLevel(stat);
        long available = cachedStats.getAvailablePoints();
        if (current >= 0 && available <= 0) {
            showNotEnoughPoints();
            return;
        }
        long count;
        if (maxMode) {
            if (current < 0) {
                // 负值加正：往 0 靠近，返还点数，最多加 -current
                count = -current;
            } else {
                // 正值加正：消耗点数，受可用点数和上限约束
                long space = (long) stat.getMaxLevel() - current;
                count = Math.min(available, space);
            }
        } else {
            count = ADD_VALUES[addAmountIndex];
            if (current >= 0) {
                // 消耗操作：不得超过可用点数和上限
                long space = (long) stat.getMaxLevel() - current;
                count = Math.min(count, Math.min(available, space));
            }
        }
        count = Math.max(count, 0L);
        if (count > 0) {
            modifyPoints(stat, count);
            playClickSound();
        }
    }

    private void updateMaxScroll() {
        int size;
        if (selectedCategory == StatCategory.EXTERNAL) {
            size = externalDisplayList.size();
        } else {
            List<StatType> stats = categoryStats.get(selectedCategory);
            size = stats != null ? stats.size() : 0;
        }
        maxScroll = Math.max(0, size - MAX_VISIBLE);
        scrollOffset = Mth.clamp(scrollOffset, 0, maxScroll);
    }

    private void doScroll(int delta) {
        if (maxScroll <= 0) return;
        scrollOffset = Mth.clamp(scrollOffset + delta, 0, maxScroll);
        rebuildAllWidgets();
    }

    // ======================== 渲染主循环 ========================

    @Override
    protected void renderPanel(GuiGraphics graphics, int panelMouseX, int panelMouseY, float partialTick) {
        // 更新悬停状态（基类传入的鼠标坐标已经是面板坐标）
        updateHoverState(panelMouseX, panelMouseY);

        renderPanel(graphics, 0, 0);
        renderHeader(graphics, 0, 0);
        renderStatCards(graphics, 0, 0, panelMouseX, panelMouseY);
        renderScrollbar(graphics, 0, 0, panelMouseX, panelMouseY);
        renderFooter(graphics, 0, 0);
        renderDividers(graphics, 0, 0);
    }

    /** 浮窗画在控件之上；缩放角标由 PanelScreen 统一提供。 */
    @Override
    protected void renderPanelOverlay(GuiGraphics graphics, int panelMouseX, int panelMouseY, float partialTick) {
        renderTooltipOverlay(graphics, panelMouseX, panelMouseY);
    }

    /**
     * 更新鼠标悬停在哪个卡片/按钮上
     */
    private void updateHoverState(int mouseX, int mouseY) {
        hoveredCardIndex = -1;
        hoveredBtnType = 0;

        if (selectedCategory == StatCategory.EXTERNAL) {
            updateExternalHoverState(mouseX, mouseY);
            return;
        }

        List<StatType> stats = categoryStats.get(selectedCategory);
        if (stats == null) return;

        int cardWidth = GUI_WIDTH - SCROLLBAR_W - 16;

        for (int i = 0; i < MAX_VISIBLE; i++) {
            int cardIndex = i + scrollOffset;
            if (cardIndex >= stats.size()) break;
            int cardY = contentTop + i * (CARD_H + CARD_GAP);
            int cardX = 4;

            if (!isMouseInCard(mouseX, mouseY, cardX, cardY, cardWidth)) continue;

            hoveredCardIndex = i;
            StatType stat = stats.get(cardIndex);
            int rightEdge = GUI_WIDTH - SCROLLBAR_W - 8;

            if (stat.isToggle()) {
                int toggleX = rightEdge - TOGGLE_W - 2;
                int toggleY = cardY + (CARD_H - TOGGLE_H) / 2;
                if (mouseX >= toggleX && mouseX < toggleX + TOGGLE_W &&
                        mouseY >= toggleY && mouseY < toggleY + TOGGLE_H) {
                    hoveredBtnType = 3;
                }
            } else {
                int btnY = cardY + (CARD_H - BTN_H) / 2;
                int minusX = rightEdge - BTN_W * 2 - 4;
                int plusX = minusX + BTN_W + 4;
                if (mouseX >= plusX && mouseX < plusX + BTN_W &&
                        mouseY >= btnY && mouseY < btnY + BTN_H) {
                    hoveredBtnType = 2; // plus
                } else if (mouseX >= minusX && mouseX < minusX + BTN_W &&
                        mouseY >= btnY && mouseY < btnY + BTN_H) {
                    hoveredBtnType = 1; // minus
                }
            }
            return;
        }
    }

    private void updateExternalHoverState(int mouseX, int mouseY) {
        int cardWidth = GUI_WIDTH - SCROLLBAR_W - 16;

        for (int i = 0; i < MAX_VISIBLE; i++) {
            int displayIndex = i + scrollOffset;
            if (displayIndex >= externalDisplayList.size()) break;
            int cardY = contentTop + i * (CARD_H + CARD_GAP);
            int cardX = 4;

            if (!isMouseInCard(mouseX, mouseY, cardX, cardY, cardWidth)) continue;

            DisplayEntry entry = externalDisplayList.get(displayIndex);
            hoveredCardIndex = i;

            if (entry.isHeader) {
                hoveredBtnType = 0; // 分组头无按钮
                return;
            }

            // 属性卡片 — 检测按钮区域
            StatType stat = entry.stat;
            int rightEdge = GUI_WIDTH - SCROLLBAR_W - 8;

            if (stat.isToggle()) {
                int toggleX = rightEdge - TOGGLE_W - 2;
                int toggleY = cardY + (CARD_H - TOGGLE_H) / 2;
                if (mouseX >= toggleX && mouseX < toggleX + TOGGLE_W &&
                        mouseY >= toggleY && mouseY < toggleY + TOGGLE_H) {
                    hoveredBtnType = 3;
                }
            } else {
                int btnY = cardY + (CARD_H - BTN_H) / 2;
                int minusX = rightEdge - BTN_W * 2 - 4;
                int plusX = minusX + BTN_W + 4;
                if (mouseX >= plusX && mouseX < plusX + BTN_W &&
                        mouseY >= btnY && mouseY < btnY + BTN_H) {
                    hoveredBtnType = 2;
                } else if (mouseX >= minusX && mouseX < minusX + BTN_W &&
                        mouseY >= btnY && mouseY < btnY + BTN_H) {
                    hoveredBtnType = 1;
                }
            }
            return;
        }
    }

    private int screenToPanelX(int screenX) {
        return (int) ((screenX - leftPos) / ClientSettings.guiScale);
    }

    private int screenToPanelY(int screenY) {
        return (int) ((screenY - topPos) / ClientSettings.guiScale);
    }

    private void renderScaleIndicator(GuiGraphics g, int mouseX, int mouseY) {
        String text = String.format("%.0f%%", ClientSettings.guiScale * 100);
        int tx = leftPos + (int) (GUI_WIDTH * ClientSettings.guiScale) - font.width(text) - 6;
        int ty = topPos + (int) (GUI_HEIGHT * ClientSettings.guiScale) + 4;
        boolean hover = mouseX >= tx - 2 && mouseX <= tx + font.width(text) + 2
                && mouseY >= ty - 2 && mouseY <= ty + font.lineHeight + 2;

        g.fill(tx - 2, ty - 2, tx + font.width(text) + 2, ty + font.lineHeight + 2,
                hover ? 0x80353550 : 0x40151525);
        g.drawString(font, text, tx, ty, hover ? TEXT_PRIMARY : TEXT_HINT);
    }

    // ======================== 面板绘制（面板坐标系） ========================

    private void renderPanel(GuiGraphics g, int l, int t) {
        // 外发光边框
        g.fill(l - 2, t - 2, l + GUI_WIDTH + 2, t + GUI_HEIGHT + 2, 0x403B82F6);
        // 深色边框
        g.fill(l - 1, t - 1, l + GUI_WIDTH + 1, t + GUI_HEIGHT + 1, 0xFF1E293B);
        // 主体面板
        g.fill(l, t, l + GUI_WIDTH, t + GUI_HEIGHT, BG_PANEL);
    }

    private void renderDividers(GuiGraphics g, int l, int t) {
        int y1 = t + HEADER_H;
        g.fill(l + 8, y1, l + GUI_WIDTH - 8, y1 + 1, 0x30334860);
        int y2 = t + HEADER_H + TAB_H;
        g.fill(l + 8, y2, l + GUI_WIDTH - 8, y2 + 1, 0x40334860);
        int y3 = contentTop + contentHeight + 4;
        g.fill(l + 8, y3, l + GUI_WIDTH - 8, y3 + 1, 0x30334860);
    }

    // ======================== 头部绘制 ========================

    private void renderHeader(GuiGraphics g, int l, int t) {
        if (cachedStats == null) {
            String title = Component.translatable("screen.infinitestats.title").getString();
            g.drawCenteredString(font, title, l + GUI_WIDTH / 2, t + 30, TEXT_GOLD);
            return;
        }

        long level = cachedStats.getLevel();
        long xp = cachedStats.getExperience();
        long xpNeeded = cachedStats.getXpForNextLevel();
        long points = cachedStats.getAvailablePoints();

        // 标题
        String title = Component.translatable("screen.infinitestats.title").getString();
        g.drawCenteredString(font, title, l + GUI_WIDTH / 2, t + 8, TEXT_GOLD);

        // 等级
        String levelStr = "Lv." + level;
        g.drawString(font, levelStr, l + 14, t + 28, TEXT_LEVEL);

        // XP 进度条
        int barX = l + 60;
        int barY = t + 26;
        int barW = 200;
        int barH = 12;

        g.fill(barX, barY, barX + barW, barY + barH, BG_XP_BAR);
        if (xpNeeded > 0) {
            float progress = (float) xp / xpNeeded;
            int filled = Math.max(1, (int) (progress * barW));
            g.fill(barX, barY, barX + filled, barY + barH, BG_XP_FILL);
        }
        String xpText = xp + " / " + xpNeeded + " XP";
        g.drawCenteredString(font, xpText, barX + barW / 2, barY + 2, TEXT_PRIMARY);

        // 可用点数（右对齐，正=金色，零=灰色，负=红色）
        String pointsStr = Component.translatable("screen.infinitestats.points_available", points).getString();
        int pointsColor = points > 0 ? TEXT_POINTS : points < 0 ? TEXT_POINTS_NEGATIVE : TEXT_POINTS_ZERO;
        g.drawString(font, pointsStr, l + GUI_WIDTH - 14 - font.width(pointsStr), t + 28, pointsColor);

        String hint = Component.translatable("screen.infinitestats.hint_controls").getString();
        g.drawString(font, hint, l + 60, t + 44, TEXT_HINT);
    }

    // ======================== 属性卡片绘制 ========================

    private void renderStatCards(GuiGraphics g, int l, int t, int mouseX, int mouseY) {
        if (selectedCategory == StatCategory.EXTERNAL) {
            renderExternalStatCards(g, l, t, mouseX, mouseY);
            return;
        }

        List<StatType> stats = categoryStats.get(selectedCategory);
        if (stats == null || stats.isEmpty()) return;

        int cardWidth = GUI_WIDTH - SCROLLBAR_W - 16;

        for (int i = 0; i < MAX_VISIBLE; i++) {
            int cardIndex = i + scrollOffset;
            if (cardIndex >= stats.size()) break;

            StatType stat = stats.get(cardIndex);
            int cardY = contentTop + i * (CARD_H + CARD_GAP);
            int cardX = l + 4;

            boolean hovered = isMouseInCard(mouseX, mouseY, cardX, cardY, cardWidth);
            renderOneCard(g, cardX, cardY, cardWidth, stat, hovered);
        }
    }

    private void renderExternalStatCards(GuiGraphics g, int l, int t, int mouseX, int mouseY) {
        if (externalDisplayList.isEmpty()) return;

        int cardWidth = GUI_WIDTH - SCROLLBAR_W - 16;

        for (int i = 0; i < MAX_VISIBLE; i++) {
            int displayIndex = i + scrollOffset;
            if (displayIndex >= externalDisplayList.size()) break;

            DisplayEntry entry = externalDisplayList.get(displayIndex);
            int cardY = contentTop + i * (CARD_H + CARD_GAP);
            int cardX = l + 4;
            boolean hovered = isMouseInCard(mouseX, mouseY, cardX, cardY, cardWidth);

            if (entry.isHeader) {
                renderGroupHeaderCard(g, cardX, cardY, cardWidth, entry, hovered);
            } else {
                renderOneCard(g, cardX, cardY, cardWidth, entry.stat, hovered);
            }
        }
    }

    private void renderGroupHeaderCard(GuiGraphics g, int x, int y, int width,
                                        DisplayEntry header, boolean hovered) {
        int bgColor = hovered ? 0x80404060 : 0x40383850;
        g.fill(x, y, x + width, y + CARD_H, bgColor);

        // 左侧灰条
        g.fill(x, y, x + 3, y + CARD_H, 0xFF7777AA);

        // 折叠指示符 + 命名空间 + 数量
        boolean collapsed = collapsedExternalGroups.contains(header.namespace);
        String arrow = collapsed ? "▶" : "▼";
        int iconSize = 12;
        int iconX = x + 18;
        int iconY = y + (CARD_H - iconSize) / 2;
        g.renderItem(GROUP_HEADER_ICON, iconX, iconY);
        String label = arrow + " " + header.namespace + "  §7(" + header.groupSize + ")";
        g.drawString(font, label, x + 34, y + (CARD_H - font.lineHeight) / 2 + 1,
                hovered ? TEXT_PRIMARY : TEXT_SECONDARY);
    }

    /** 分组头默认图标 */
    private static final ItemStack GROUP_HEADER_ICON = new ItemStack(Items.BOOKSHELF);

    private void renderOneCard(GuiGraphics g, int x, int y, int width, StatType stat, boolean hovered) {
        int bgColor = hovered ? BG_CARD_HOVER : BG_CARD;
        g.fill(x, y, x + width, y + CARD_H, bgColor);

        // 左侧类别色条
        int catColor = stat.getCategory().getColor();
        g.fill(x, y, x + 3, y + CARD_H, catColor | 0xFF000000);

        // 收藏星标
        boolean isFav = cachedStats != null && cachedStats.isFavorite(stat.getId());
        int starX = x + 5;
        int starY = y + (CARD_H - font.lineHeight) / 2 + 1;
        int starColor = isFav ? 0xFFFFD700 : 0xFF555555;
        g.drawString(font, isFav ? "\u2605" : "\u2606", starX, starY, starColor);

        // 图标（向右移 10px 给星标留空间）
        ItemStack icon = getIcon(stat);
        if (!icon.isEmpty()) {
            int iconX = x + 18;
            int iconY = y + (CARD_H - ICON_SIZE) / 2;
            g.renderItem(icon, iconX, iconY);
            if (stat.isToggle()) {
                long lvl = cachedStats != null ? cachedStats.getStatLevel(stat) : 0L;
                boolean activeIcon = lvl >= stat.getMaxLevel();
                if (!activeIcon) {
                    g.fill(iconX, iconY, iconX + ICON_SIZE, iconY + ICON_SIZE, 0x60000000);
                }
            }
        }

        int nameX = x + 36;
        int rightEdge = x + width - 8;
        long level = cachedStats != null ? cachedStats.getStatLevel(stat) : 0L;
        float value = cachedStats != null ? cachedStats.getStatValue(stat) : 0;
        int nameColor = hovered ? TEXT_PRIMARY : (stat.getCategory().getColor() | 0xFF000000);

        if (stat.isToggle()) {
            // 拨动开关在按钮区域（由 ToggleSwitchButton 渲染）
            boolean active = level >= stat.getMaxLevel();
            int toggleX = rightEdge - TOGGLE_W - 2;

            // 开关状态文字
            String toggleText = active
                    ? Component.translatable("screen.infinitestats.toggle_on").getString()
                    : Component.translatable("screen.infinitestats.toggle_off").getString();
            int toggleColor = active ? TEXT_TOGGLE_ON : TEXT_TOGGLE_OFF;
            int toggleW = font.width(toggleText);

            // 所需点数标签
            long needed = stat.getMaxLevel();
            String costText = Component.translatable("screen.infinitestats.toggle_cost", needed).getString();
            int costW = font.width(costText);

            // 名称截断，避免与右侧内容重叠
            int maxNameRight = toggleX - toggleW - 6 - costW - 6 - 4;
            int maxNameWidth = Math.max(20, maxNameRight - nameX);
            String name = truncate(getStatDisplayName(stat), maxNameWidth);
            g.drawString(font, name, nameX, y + (CARD_H - font.lineHeight) / 2 + 1, nameColor);

            g.drawString(font, toggleText, toggleX - toggleW - 6,
                    y + (CARD_H - font.lineHeight) / 2 + 1, toggleColor);
            g.drawString(font, costText, toggleX - toggleW - 6 - costW - 6,
                    y + (CARD_H - font.lineHeight) / 2 + 1, TEXT_HINT);
        } else {
            // 等级和数值
            String valueStr = stat.formatValue(value);
            int valueW = font.width(valueStr);
            String levelTag = "Lv." + level;
            int levelW = font.width(levelTag);

            // 名称截断，避免与右侧内容重叠
            int maxNameRight = rightEdge - BTN_W * 2 - 8 - valueW - levelW - 8 - 4;
            int maxNameWidth = Math.max(20, maxNameRight - nameX);
            String name = truncate(getStatDisplayName(stat), maxNameWidth);
            g.drawString(font, name, nameX, y + (CARD_H - font.lineHeight) / 2 + 1, nameColor);

            g.drawString(font, levelTag, rightEdge - BTN_W * 2 - 8 - valueW - levelW - 8,
                    y + (CARD_H - font.lineHeight) / 2 + 1, TEXT_SECONDARY);
            int valColor = value > 0 ? TEXT_ACTIVE : value < 0 ? TEXT_NEGATIVE : TEXT_SECONDARY;
            g.drawString(font, valueStr, rightEdge - BTN_W * 2 - 8 - valueW,
                    y + (CARD_H - font.lineHeight) / 2 + 1, valColor);
        }
    }

    /** 按最大像素宽度截断文本并追加省略号，避免名称过长与右侧元素重叠 */
    private String truncate(String text, int maxWidth) {
        if (text == null || maxWidth <= 0) return "";
        if (font.width(text) <= maxWidth) return text;
        int ellipsisW = font.width("…");
        int limit = maxWidth - ellipsisW;
        if (limit <= 0) return "…";
        StringBuilder sb = new StringBuilder();
        int w = 0;
        for (int i = 0; i < text.length(); i++) {
            int cw = font.width(text.substring(i, i + 1));
            if (w + cw > limit) break;
            w += cw;
            sb.append(text.charAt(i));
        }
        return sb.toString() + "…";
    }

    // ======================== 滚动条绘制 ========================

    private void renderScrollbar(GuiGraphics g, int l, int t, int mouseX, int mouseY) {
        if (maxScroll <= 0) return;
        // 交给 EditorUi：滑块几何与拖动命中用同一套算法（SCROLLBAR_W 与 SCROLL_W 都是 6/5，
        // 这里统一按 EditorUi 的宽度画，免得「看着有、拖不到」）
        EditorUi.scrollbar(g, mouseX, mouseY, scrollbarTrackX(), contentTop, contentHeight,
                scrollOffset, maxScroll, MAX_VISIBLE);
    }

    // ======================== 底栏绘制 ========================

    private void renderFooter(GuiGraphics g, int l, int t) {
        int footerY = t + GUI_HEIGHT - FOOTER_H + 4;
        // 绘制实心底栏背景，避免与卡片重叠
        g.fill(l, footerY, l + GUI_WIDTH, footerY + FOOTER_H - 4, BG_PANEL);
        g.fill(l + 1, footerY, l + GUI_WIDTH - 1, footerY + 1, 0x30334860);

        int hintY = footerY + 38;
        String hint = "P " + Component.translatable("screen.infinitestats.hint_close").getString()
                + "  1-6 " + Component.translatable("screen.infinitestats.hint_switch").getString()
                + "  B " + Component.translatable("screen.infinitestats.hint_batch").getString()
                + "  = " + Component.translatable("screen.infinitestats.hint_quick_add").getString()
                + "  Ctrl+滚轮 " + Component.translatable("screen.infinitestats.hint_zoom").getString()
                + "  右键 " + Component.translatable("screen.infinitestats.hint_drag").getString()
                + "  中键 " + Component.translatable("screen.infinitestats.hint_reset_view").getString();
        g.drawCenteredString(font, hint, l + GUI_WIDTH / 2, hintY, TEXT_HINT);
    }

    // ======================== 悬停提示 ========================

    /**
     * 画悬停提示。
     * <p>
     * 坐标一律用<b>面板坐标</b>：本方法由 {@code PanelScreen#drawPanel} 在
     * {@code translate(origin) + scale(uiScale)} <b>之内</b>调用，而原版
     * {@code GuiGraphics#renderTooltip} 收的就是「当前姿态下」的坐标 ——
     * 早先这里传的是预先换算好的屏幕坐标，于是被再变换一次，
     * 表现为「鼠标在列表中部、提示框却跑到面板右下角」。
     */
    private void renderTooltipOverlay(GuiGraphics g, int panelMouseX, int panelMouseY) {
        if (hoveredCardIndex < 0) return;

        StatType stat;
        long level;
        float value;
        String groupNamespace = null;
        int groupSize = 0;

        if (selectedCategory == StatCategory.EXTERNAL) {
            int displayIndex = hoveredCardIndex + scrollOffset;
            if (displayIndex >= externalDisplayList.size()) return;

            DisplayEntry entry = externalDisplayList.get(displayIndex);
            if (entry.isHeader) {
                // 分组头提示
                groupNamespace = entry.namespace;
                groupSize = entry.groupSize;
                List<String> lines = new ArrayList<>();
                boolean collapsed = collapsedExternalGroups.contains(groupNamespace);
                lines.add("§e" + groupNamespace);
                lines.add("§7" + groupSize + " 个属性 · " + (collapsed ? "点击展开" : "点击折叠"));
                List<net.minecraft.util.FormattedCharSequence> visualLines = new ArrayList<>();
                for (String line : lines) {
                    visualLines.add(Component.literal(line).getVisualOrderText());
                }
                g.renderTooltip(font, visualLines, panelMouseX, panelMouseY);
                return;
            }
            stat = entry.stat;
            level = cachedStats != null ? cachedStats.getStatLevel(stat) : 0L;
            value = cachedStats != null ? cachedStats.getStatValue(stat) : 0;
        } else {
            List<StatType> stats = categoryStats.get(selectedCategory);
            if (stats == null) return;

            int cardIndex = hoveredCardIndex + scrollOffset;
            if (cardIndex >= stats.size()) return;

            stat = stats.get(cardIndex);
            level = cachedStats != null ? cachedStats.getStatLevel(stat) : 0L;
            value = cachedStats != null ? cachedStats.getStatValue(stat) : 0;
        }

        List<String> tooltipLines = new ArrayList<>();

        // 悬停在 +/- 按钮上
        if (!stat.isToggle() && (hoveredBtnType == 1 || hoveredBtnType == 2)) {
            long amount = hoveredBtnType == 2
                    ? getBatchAmount(stat, true)
                    : getBatchAmount(stat, false);
            String label = maxMode ? "MAX" : String.valueOf(amount);
            if (hoveredBtnType == 2) {
                tooltipLines.add(Component.translatable("screen.infinitestats.tooltip_add", label).getString());
                // "+" 统一语义：值往正向走，负值区返还点数
                if (cachedStats != null && !stat.isToggle()) {
                    long nextLevel = level + amount;
                    float nextValue = stat.calculateValue(nextLevel);
                    String preview = Component.translatable("screen.infinitestats.tooltip_preview",
                            stat.formatValue(value), stat.formatValue(nextValue)).getString();
                    tooltipLines.add(preview);
                }
            } else {
                tooltipLines.add(Component.translatable("screen.infinitestats.tooltip_remove", label).getString());
                // "-" 统一语义：值往负向走，负值区消耗点数
                if (!stat.isToggle()) {
                    long prevLevel = level - amount;
                    float prevValue = stat.calculateValue(prevLevel);
                    String preview = Component.translatable("screen.infinitestats.tooltip_preview",
                            stat.formatValue(value), stat.formatValue(prevValue)).getString();
                    tooltipLines.add(preview);
                }
            }
        } else if (stat.isToggle() && hoveredBtnType == 3) {
            // 悬停在拨动开关上
            tooltipLines.add(Component.translatable("screen.infinitestats.tooltip_toggle").getString());
        } else {
            // 悬停在卡片本体上 — 显示详细描述
            // 描述可能是一整句（「无后坐力」这类），必须自己折行：
            // 原版浮窗不折行，只会被屏幕边缘裁掉，玩家看到的就是「后面几个字没了」。
            // 颜色统一提到白色：浮窗默认色偏灰，长句压在暗底上很难读。
            for (String line : EditorUi.wrap(font, brightenDescription(getStatDescription(stat)), 230)) {
                tooltipLines.add(line);
            }
            if (!stat.isToggle()) {
                tooltipLines.add(Component.translatable("screen.infinitestats.tooltip_current",
                        level, stat.formatValue(value)).getString());
                tooltipLines.add(Component.translatable("screen.infinitestats.per_point",
                        stat.formatValue(stat.getPerPointValue())).getString());
            }
        }

        if (!tooltipLines.isEmpty()) {
            List<net.minecraft.util.FormattedCharSequence> visualLines = new ArrayList<>();
            for (String line : tooltipLines) {
                // 原版浮窗默认色偏灰（0xAAAAAA 一档），整块提亮成白色更好读
                visualLines.add(Component.literal(brightenDescription(line)).getVisualOrderText());
            }
            g.renderTooltip(font, visualLines, panelMouseX, panelMouseY);
        }
    }

    // ======================== 鼠标输入 ========================

    @Override
    protected boolean onPanelClick(int mouseX, int mouseY, int button) {
        // 中键 — 重置缩放和位置
        if (button == 2) {
            ClientSettings.guiScale = 0.5f;
            dragOffsetX = 0;
            dragOffsetY = 0;
            ClientSettings.guiOffsetX = 0;
            ClientSettings.guiOffsetY = 0;
            recalcPanelPosition();
            rebuildAllWidgets();
            return true;
        }

        // 面板坐标：原点恒为 (0,0)，与缩放无关。
        // 这里曾经拿 GUI_WIDTH * guiScale 当右边界，缩放小于 1 时面板右半被判定成「面板外」，
        // 而滚动条正好在右缘 —— 结果就是整条滚动条既拖不动也点不中。
        boolean onPanel = mouseX >= 0 && mouseX < GUI_WIDTH && mouseY >= 0 && mouseY < GUI_HEIGHT;
        if (!onPanel) return false;

        // 滚动条拖拽（几何与绘制同源，见 EditorUi#scrollbar）
        if (button == 0 && beginScrollbarDrag(mouseX, mouseY, scrollbarTrackX(), contentTop,
                contentHeight, scrollOffset, maxScroll, MAX_VISIBLE, this::setScrollOffset)) {
            return true;
        }

        // 检测外部属性分组头点击（在 Widget 按钮之前拦截）
        if (button == 0 && selectedCategory == StatCategory.EXTERNAL) {
            if (handleExternalHeaderClick(mouseX, mouseY)) return true;
        }

        // 检测收藏星标点击
        if (button == 0 && handleStarClick(mouseX, mouseY)) return true;

        return false;   // 未命中时交回基类，继续派发给控件
    }

    @Override
    protected boolean onPanelDrag(int mouseX, int mouseY, int button, int dragX, int dragY) {
        // 右键拖动面板由 PanelScreen 统一处理；左键只拖滚动条
        return button == 0 && updateScrollbarDrag(mouseY);
    }

    @Override
    protected boolean onPanelRelease(int mouseX, int mouseY, int button) {
        return button == 0 && endScrollbarDrag();
    }

    /** 滚动条轨道左缘（面板坐标）：绘制与命中判定共用一个来源。 */
    private int scrollbarTrackX() {
        return GUI_WIDTH - SCROLLBAR_W - 4;
    }

    /** 滚动位置真的变了才重建控件，避免拖动时每移动一像素重建一次。 */
    private void setScrollOffset(int value) {
        int next = Mth.clamp(value, 0, maxScroll);
        if (next == scrollOffset) return;
        scrollOffset = next;
        rebuildAllWidgets();
    }

    @Override
    protected boolean onPanelScroll(int mouseX, int mouseY, double delta) {
        // Ctrl+滚轮 的界面缩放由 PanelScreen 统一处理，这里只滚动属性列表
        if (maxScroll > 0) {
            doScroll(delta > 0 ? -1 : 1);
            return true;
        }
        return false;
    }

    // ======================== 键盘输入 ========================

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE ||
                ClientSetup.OPEN_STATS_KEY.matches(keyCode, scanCode)) {
            onClose();
            return true;
        }

        if (keyCode >= GLFW.GLFW_KEY_1 && keyCode <= GLFW.GLFW_KEY_9) {
            StatCategory[] cats = visibleCategories();
            int index = keyCode - GLFW.GLFW_KEY_1;
            if (index < cats.length) {
                selectCategory(cats[index]);
                return true;
            }
        }

        if (keyCode == GLFW.GLFW_KEY_EQUAL) {
            // 快速加点：对当前悬停的卡片添加一批点数
            if (selectedCategory == StatCategory.EXTERNAL) {
                if (hoveredCardIndex >= 0) {
                    int displayIndex = hoveredCardIndex + scrollOffset;
                    if (displayIndex >= 0 && displayIndex < externalDisplayList.size()) {
                        DisplayEntry entry = externalDisplayList.get(displayIndex);
                        if (!entry.isHeader) {
                            StatType stat = entry.stat;
                            if (!stat.isToggle()) {
                                handleQuickAdd(stat);
                            }
                        }
                    }
                }
                return true;
            }
            List<StatType> stats = categoryStats.get(selectedCategory);
            if (stats != null && hoveredCardIndex >= 0 && cachedStats != null) {
                int cardIndex = hoveredCardIndex + scrollOffset;
                if (cardIndex >= 0 && cardIndex < stats.size()) {
                    StatType stat = stats.get(cardIndex);
                    if (!stat.isToggle()) {
                        handleQuickAdd(stat);
                    }
                }
            }
            return true;
        }

        if (keyCode == GLFW.GLFW_KEY_B) {
            addAmountIndex = (addAmountIndex + 1) % ADD_LABELS.length;
            maxMode = false;
            playClickSound();
            rebuildAllWidgets();
            return true;
        }

        if (keyCode == GLFW.GLFW_KEY_R && hasShiftDown()) {
            resetCategory();
            return true;
        }

        if (keyCode == GLFW.GLFW_KEY_R && hasControlDown()) {
            resetAll();
            return true;
        }

        if (keyCode == GLFW.GLFW_KEY_0 && hasControlDown()) {
            ClientSettings.guiScale = 0.5f;
            dragOffsetX = 0;
            dragOffsetY = 0;
            ClientSettings.guiOffsetX = 0;
            ClientSettings.guiOffsetY = 0;
            recalcPanelPosition();
            rebuildAllWidgets();
            return true;
        }

        if (keyCode == GLFW.GLFW_KEY_UP || keyCode == GLFW.GLFW_KEY_W) {
            doScroll(-1);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_DOWN || keyCode == GLFW.GLFW_KEY_S) {
            doScroll(1);
            return true;
        }

        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    // ======================== 辅助方法 ========================

    /**
     * 获取属性的显示名称。
     * <p>
     * 外部属性的翻译键就是属性自身的 {@code getDescriptionId()}，因此模组自带的中文
     * 会被直接复用，不需要再手工补翻译；万一某个属性连它自己所属的模组都没给译文，
     * 才回退成「命名空间: 可读路径」，避免把 {@code attribute.name.xxx} 这种原始键名
     * 直接摆到玩家面前。
     */
    private String getStatDisplayName(StatType stat) {
        // 覆盖配置里手写的显示名优先（外部属性专用）
        String custom = stat.getCustomDisplayName();
        if (custom != null && !custom.isBlank()) return custom;
        String key = stat.getTranslationKey();
        String translated = Component.translatable(key).getString();
        if (!translated.equals(key)) return translated;

        String attrName = stat.getAttributeName();
        if (attrName != null) {
            ResourceLocation rl = ResourceLocation.tryParse(attrName);
            if (rl != null) {
                return rl.getNamespace() + ": " + rl.getPath().replace('_', ' ').trim();
            }
            return attrName;
        }
        return key;
    }

    /**
     * 获取属性的描述文本（优先翻译键，回退到属性注册名）
     */
    private String getStatDescription(StatType stat) {
        // 覆盖配置里手写的说明优先（外部属性专用）
        String custom = stat.getDescription();
        if (custom != null && !custom.isBlank()) return "§7" + custom;
        String descKey = stat.getTranslationKey() + ".desc";
        String translated = Component.translatable(descKey).getString();
        // 如果翻译就是键本身（没找到翻译），回退到注册名
        if (translated.equals(descKey)) {
            if (stat.getAttributeName() != null) {
                return "[" + stat.getAttributeName() + "]";
            }
            return "";
        }
        return translated;
    }

    /** 描述统一用白色（把前缀的 {@code §7} 提亮），缺失时不显示空行。 */
    private static String brightenDescription(String text) {
        if (text == null || text.isBlank()) return "";
        if (text.startsWith("§7")) return "§f" + text.substring(2);
        if (text.startsWith("§")) return text;
        return "§f" + text;
    }

    private boolean isMouseInCard(int mouseX, int mouseY, int cardX, int cardY, int cardWidth) {
        return mouseX >= cardX && mouseX < cardX + cardWidth &&
                mouseY >= cardY && mouseY < cardY + CARD_H;
    }

    /**
     * 检测是否点击了属性卡片的收藏星标
     */
    private boolean handleStarClick(int px, int py) {
        int cardWidth = GUI_WIDTH - SCROLLBAR_W - 16;
        int starRight = 4 + font.width("\u2605");

        for (int i = 0; i < MAX_VISIBLE; i++) {
            int cardY = contentTop + i * (CARD_H + CARD_GAP);
            if (py >= cardY && py < cardY + CARD_H && px >= 4 && px <= 4 + starRight + 4) {
                // 获取当前卡片对应的 StatType
                StatType stat = null;
                if (selectedCategory == StatCategory.EXTERNAL) {
                    int di = i + scrollOffset;
                    if (di < externalDisplayList.size() && !externalDisplayList.get(di).isHeader) {
                        stat = externalDisplayList.get(di).stat;
                    }
                } else {
                    List<StatType> list = categoryStats.get(selectedCategory);
                    int idx = i + scrollOffset;
                    if (list != null && idx < list.size()) stat = list.get(idx);
                }
                if (stat != null) {
                    playClickSound();
                    NetworkHandler.CHANNEL.sendToServer(
                            new NetworkHandler.ToggleFavoritePacket(stat.getId()));
                    // 立即更新客户端缓存
                    if (cachedStats != null) cachedStats.toggleFavorite(stat.getId());
                    // 如果开启了仅收藏模式，刷新列表
                    if (favoritesOnly) {
                        buildCategoryMap();
                        updateMaxScroll();
                        rebuildAllWidgets();
                    }
                    return true;
                }
                break;
            }
        }
        return false;
    }

    /**
     * 检测是否点击了 EXTERNAL 标签下的分组头
     */
    private boolean handleExternalHeaderClick(int px, int py) {
        int cardWidth = GUI_WIDTH - SCROLLBAR_W - 16;
        for (int i = 0; i < MAX_VISIBLE; i++) {
            int displayIndex = i + scrollOffset;
            if (displayIndex >= externalDisplayList.size()) break;
            int cardY = contentTop + i * (CARD_H + CARD_GAP);
            if (isMouseInCard(px, py, 4, cardY, cardWidth)) {
                DisplayEntry entry = externalDisplayList.get(displayIndex);
                if (entry.isHeader) {
                    playClickSound();
                    toggleExternalGroup(entry.namespace);
                    return true;
                }
                break; // 点到了属性卡片，让 Widget 按钮处理
            }
        }
        return false;
    }

    @Override
    public boolean isPauseScreen() {
        return true;
    }

    // ======================== 自定义按钮控件 ========================

    /** 像素风格按钮 — 纯色背景 + 居中文字 */
    private static class PixelButton extends Button {
        private final int bgColor, hoverColor, textColor;

        PixelButton(int x, int y, int w, int h, Component message,
                    int bg, int hover, int text, OnPress onPress) {
            super(x, y, w, h, message, onPress, DEFAULT_NARRATION);
            this.bgColor = bg;
            this.hoverColor = hover;
            this.textColor = text;
        }

        @Override
        public void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            Minecraft mc = Minecraft.getInstance();
            int color = isHoveredOrFocused() ? hoverColor : bgColor;
            g.fill(getX(), getY(), getX() + width, getY() + height, color);
            g.drawCenteredString(mc.font, getMessage(), getX() + width / 2,
                    getY() + (height - mc.font.lineHeight) / 2 + 1, textColor);
        }

        @Override
        public void playDownSound(net.minecraft.client.sounds.SoundManager handler) {
            // 音效已在外层 onPress 中处理，这里静默
        }
    }

    /** 分类标签按钮 — 带颜色指示条 + 点数统计 */
    private static class TabButton extends Button {
        private final int accentColor;
        private final long allocatedPoints;
        private boolean selected;

        TabButton(int x, int y, int w, int h, Component message,
                  long allocatedPoints, int accent, boolean selected, OnPress onPress) {
            super(x, y, w, h, message, onPress, DEFAULT_NARRATION);
            this.allocatedPoints = allocatedPoints;
            this.accentColor = accent;
            this.selected = selected;
        }

        @Override
        public void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            Minecraft mc = Minecraft.getInstance();
            int bg = selected ? BG_TAB_SELECTED :
                    (isHoveredOrFocused() ? 0x60353550 : BG_TAB);
            g.fill(getX(), getY(), getX() + width, getY() + height, bg);

            // 选中指示条
            if (selected) {
                g.fill(getX() + 4, getY() + height - 3, getX() + width - 4, getY() + height - 1,
                        accentColor | 0xFF000000);
            }

            // 类别名称
            int textColor = selected ? (accentColor | 0xFF000000) :
                    (isHoveredOrFocused() ? TEXT_PRIMARY : TEXT_SECONDARY);
            String label = getMessage().getString();
            int labelW = mc.font.width(label);

            // 如果有点数统计（含负数），紧凑排布
            if (allocatedPoints != 0) {
                String ptsStr = "(" + allocatedPoints + ")";
                int ptsW = mc.font.width(ptsStr);
                int totalW = labelW + ptsW + 4;
                int startX = getX() + (width - totalW) / 2;
                int textY = getY() + (height - mc.font.lineHeight) / 2 + 1;
                int ptsColor = allocatedPoints > 0 ? TEXT_POINTS : TEXT_POINTS_NEGATIVE;

                g.drawString(mc.font, label, startX, textY, textColor);
                g.drawString(mc.font, ptsStr, startX + labelW + 4, textY, ptsColor);
            } else {
                g.drawCenteredString(mc.font, label, getX() + width / 2,
                        getY() + (height - mc.font.lineHeight) / 2 + 1, textColor);
            }
        }

        @Override
        public void playDownSound(net.minecraft.client.sounds.SoundManager handler) {
            // 静默 — 由父级处理
        }
    }

    /** 拨动开关按钮 — 用于 Toggle 型属性 */
    private class ToggleSwitchButton extends Button {
        private final StatType stat;

        ToggleSwitchButton(int x, int y, int w, int h, StatType stat, OnPress onPress) {
            super(x, y, w, h, Component.empty(), onPress, DEFAULT_NARRATION);
            this.stat = stat;
        }

        @Override
        public void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            long level = cachedStats != null ? cachedStats.getStatLevel(stat) : 0L;
            boolean active = level >= stat.getMaxLevel();
            int tx = getX();
            int ty = getY();

            // 轨道背景
            int trackColor = active ? 0xFF22C55E : 0xFF374151;
            g.fill(tx, ty + 2, tx + TOGGLE_W, ty + TOGGLE_H - 2, trackColor);

            // 阴影
            int knobOffset = active ? TOGGLE_W - 12 : 0;
            g.fill(tx + knobOffset, ty, tx + knobOffset + 12, ty + TOGGLE_H, 0x40000000);

            // 滑块
            int knobColor = isHoveredOrFocused() ? 0xFFFFFFFF : 0xFFDDDDDD;
            g.fill(tx + knobOffset + 1, ty + 1, tx + knobOffset + 11, ty + TOGGLE_H - 1, knobColor);
        }

        @Override
        public void playDownSound(net.minecraft.client.sounds.SoundManager handler) {
            // 静默 — 由 toggleStat 处理
        }
    }
}
