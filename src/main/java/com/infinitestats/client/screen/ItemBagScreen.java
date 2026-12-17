package com.infinitestats.client.screen;

import com.infinitestats.Config;
import com.infinitestats.bag.ItemBagProvider;
import com.infinitestats.compat.emi.EmiBridge;
import com.infinitestats.compat.jei.JeiBridge;
import com.infinitestats.network.NetworkHandler;
import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.PlayerStatsProvider;
import com.infinitestats.itemedit.ItemCategory;
import com.infinitestats.itemedit.ItemSearch;
import com.infinitestats.itemedit.ItemSort;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.client.extensions.common.IClientFluidTypeExtensions;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidType;
import net.minecraftforge.registries.ForgeRegistries;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import com.infinitestats.client.ui.BagTools;
import com.infinitestats.client.ClientSettings;
import com.infinitestats.client.ClientFluidBag;
import com.infinitestats.client.ClientItemBag;
import com.infinitestats.client.ui.EditorUi;
import com.infinitestats.network.packet.bag.ItemBagActionPacket;
import com.infinitestats.network.packet.bag.OpenBagPacket;
import com.infinitestats.network.packet.bag.SwipeDepositPacket;
import com.infinitestats.network.packet.bag.SwipeWithdrawPacket;

/**
 * 「无尽背包」界面。
 *
 * <h2>两个来源</h2>
 * <ul>
 *   <li><b>背包</b>：本模组自己的无尽背包（拾取自动收进来的东西）；</li>
 *   <li><b>存储网络</b>：已连接的 RS / AE2 / BD / 汤姆存储 / 背包模组，按玩家设定的优先级读取，
 *       取出时也从对应网络扣 —— 不用另开终端。</li>
 * </ul>
 *
 * <h2>操作</h2>
 * 左键取 1 到鼠标上（和原版从容器里拿东西一样）、Shift+左键取 64、Ctrl+左键取该种全部；
 * 鼠标上拿着东西时对着网格点击 = 把这摞存进背包（只放下，不交换）。右侧详情卡上也有三个按钮，
 * 并支持 R / U 直接调 JEI 查配方。
 *
 * <h2>为什么主网格不是 ContainerScreen</h2>
 * 背包没有槽位容量概念（同一种物品只有一条记录、数量是 long），用原版
 * {@code AbstractContainerMenu} 那套「槽位 + 同步」既装不下也不划算。这里走
 * 「请求 → 全量同步 → 本地渲染」，点击时把想取的物品（模板）发给服务端。
 *
 * <h2>下方物品栏为什么又用菜单</h2>
 * 那 36 格就是玩家真实物品栏，要「原版手感」—— 拾取、分堆、Shift 整组、数字键交换、
 * Q 丢弃、双击收集、按住拖动分配，这些逻辑只有 {@code AbstractContainerMenu} 有。
 * 所以界面本身仍是自绘 {@code Screen}，只是实现 {@link MenuAccess} 挂一个
 * {@link com.infinitestats.menu.ItemBagMenu}：渲染照旧自己画，点击则转发给原版菜单。
 */
public final class ItemBagScreen extends PanelScreen
        implements net.minecraft.client.gui.screens.inventory.MenuAccess<com.infinitestats.menu.ItemBagMenu> {

    // ===== 布局（面板局部坐标，AE2 / 精致存储式的存储终端） =====
    //   标题栏（标题 + 属性 + 来源标签）→ 搜索行 → 分类行 → 10×7 槽位 + 右侧随身工具条
    //   → 常驻物品栏（原版式 3×9 + 快捷栏一行）→ 底栏
    private static final int W = 272;
    private static final int H = 320;

    private static final int HEADER_H = 24;

    // 标题栏右侧的三个来源标签：背包 / 存储网络 / 液体
    private static final int TAB_W = 34;
    private static final int TAB_H = 16;
    private static final int TAB_GAP = 2;
    private static final int TAB_Y = 4;
    private static final int TAB_X = W - 8 - TAB_W * 3 - TAB_GAP * 2;

    // 搜索行：搜索框 + 主排序 / 次排序 / 全部存入
    private static final int SEARCH_X = 8;
    private static final int SEARCH_Y = 27;
    private static final int SEARCH_W = 136;
    private static final int SEARCH_H = 17;
    private static final int TOOL_Y = 27;
    private static final int TOOL_H = 17;
    private static final int TOOL_W = 36;
    private static final int SORT_X = SEARCH_X + SEARCH_W + 4;
    private static final int SUBSORT_X = SORT_X + TOOL_W + 4;
    private static final int DEPOSIT_X = SUBSORT_X + TOOL_W + 4;

    // 分类标签行（全部 / 方块 / 工具 / 战斗 / 食物 / 材料 / 其它）
    private static final int CATEGORY_X = 8;
    private static final int CATEGORY_Y = 48;
    private static final int CATEGORY_W = 30;
    private static final int CATEGORY_H = 14;
    private static final int CATEGORY_GAP = 2;

    private static final int COLS = 10;
    private static final int ROWS = 7;
    private static final int CELL = 18;
    private static final int GRID_X = 8;
    private static final int GRID_Y = 67;
    private static final int GRID_W = COLS * CELL;
    private static final int GRID_H = ROWS * CELL;
    private static final int SCROLL_X = 192;
    private static final int SCROLL_W = 12;

    // ===== 常驻物品栏（原版容器那样摆在下方：3×9 主背包 + 单独一行快捷栏） =====
    private static final int INV_COLS = 9;
    private static final int INV_ROWS = 4;
    private static final int INV_LEFT = (W - INV_COLS * CELL) / 2;
    private static final int INV_TITLE_Y = 198;
    private static final int INV_TOP = 211;
    /** 主背包三行与快捷栏之间留一道缝，和原版容器一致。 */
    private static final int INV_GAP = 4;
    private static final int INV_H = INV_ROWS * CELL + INV_GAP;

    // 底栏：统计 + 完成
    private static final int FOOTER_Y = 292;
    private static final int BTN_H = 20;
    private static final int DONE_W = 44;
    private static final int DONE_X = W - 8 - DONE_W;
    private static final int DONE_Y = FOOTER_Y + 4;

    /** 底栏「存入网络」按钮：把无尽背包导进已连接的存储网络（完成按钮左侧）。 */
    private static final int NET_W = 56;
    private static final int NET_X = DONE_X - 4 - NET_W;

    /** 标题栏「属性」按钮：标题和来源标签之间，打开属性面板。 */
    private static final int STATS_BTN_X = 52;
    private static final int STATS_BTN_Y = 4;
    private static final int STATS_BTN_W = 42;
    private static final int STATS_BTN_H = 16;

    /**
     * 标题栏「补料」开关：原版工作台 3×3 / 背包 2×2 取出成品后是否从存储网络自动补料。
     * 放在属性按钮与来源标签之间，随身工作台自己的补料开关在它自己的界面里。
     */
    private static final int REFILL_W = 58;
    private static final int REFILL_H = 16;
    private static final int REFILL_X = TAB_X - 4 - REFILL_W;
    private static final int REFILL_Y = 4;

    // 网格右侧的随身工具条：两列图标，已解锁 / 未解锁都显示
    private static final int RAIL_X = 208;
    private static final int RAIL_Y = 67;
    private static final int RAIL_W = 44;
    private static final int RAIL_COLS = 2;
    private static final int RAIL_GAP = 1;
    private static final int RAIL_CELL_W = (RAIL_W - RAIL_GAP) / RAIL_COLS;
    private static final int RAIL_CELL_H = 20;
    @SuppressWarnings("unused")
    private static final int RAIL_ROWS = 6;

    private static final int TOOL_DEPOSIT = 1;

    // ===== 配色（与 EditorUi 的深色面板同源） =====
    private static final int BG = 0xF01A1A2E;
    private static final int BG_HEADER = 0xFF1E293B;
    private static final int BG_FOOTER = 0xFF16162A;
    private static final int LINE = 0xFF2E3A52;
    private static final int ACCENT = 0xFF4ADE80;
    private static final int TEXT = 0xFFE2E8F0;
    private static final int MUTED = 0xFF94A3B8;
    private static final int SLOT_BG = 0xFF232338;
    private static final int SLOT_EDGE = 0xFF14141F;
    private static final int SLOT_HOVER = 0xFF30304C;
    private static final int FIELD_BG = 0xFF101018;
    private static final int FIELD_BORDER = 0xFF2E2E48;
    private static final int BORDER_DARK = 0x80000000;
    private static final int BORDER_LIGHT = 0x30FFFFFF;
    private static final int BTN_BG = 0xFF2A2A40;
    private static final int BTN_BG_HOVER = 0xFF3A3A58;
    private static final int BTN_BG_PRIMARY = 0xFF2E7D5B;

    /** 搜索词跨界面保留（精致存储的做法：关掉再开还在，不用重打一遍）。 */
    private static String savedQuery = "";

    /** 数量文本缓存：同一数字反复格式化太浪费（每帧要画 63 个格子）。 */
    private static final Map<Long, String> COUNT_TEXT = new HashMap<>();

    /** 搜索历史（精致存储的做法：Enter 记一条，上下键翻）。 */
    private static final List<String> QUERY_HISTORY = new ArrayList<>();
    private static final int QUERY_HISTORY_MAX = 32;
    private static int queryHistoryIndex = -1;

    private final Screen parent;

    private EditBox search;
    private byte source = ItemBagProvider.SOURCE_BAG;

    private int scrollRow;
    private int sortMode = ClientSettings.bagSortMode;
    private boolean bagRequested;
    /** 上一次已经发给服务端的网络查询（搜索词 / 排序），用于去重与 debounce。 */
    private String lastRequestedQuery = null;
    private int lastRequestedSort = -1;
    /** 上一次已经同步给 JEI 物品列表的搜索词。 */
    private String lastJeiQuery = null;
    private long lastQueryEditAt;
    /** 上一次发出「取出」请求的时间（连点节流）。 */
    private long lastWithdrawAt;
    private boolean draggingScroll;

    private int lastMouseX;
    private int lastMouseY;

    private List<ItemStack> filtered = List.of();
    private List<ClientFluidBag.FluidView> filteredFluids = List.of();
    private long builtVersion = -1;
    private String builtQuery = "";
    private int builtSort = -1;
    private byte builtSource = -1;

    /** 液体列表按显示名排序（液体没有物品那套可切换的排序键）。 */
    private static final Comparator<ClientFluidBag.FluidView> FLUID_NAME_ORDER = (a, b) -> {
        String an = a.proto().getDisplayName().getString();
        String bn = b.proto().getDisplayName().getString();
        int c = String.CASE_INSENSITIVE_ORDER.compare(an, bn);
        if (c != 0) return c;
        ResourceLocation ai = ForgeRegistries.FLUIDS.getKey(a.proto().getFluid());
        ResourceLocation bi = ForgeRegistries.FLUIDS.getKey(b.proto().getFluid());
        return String.valueOf(ai).compareTo(String.valueOf(bi));
    };

    /** 合计件数缓存（按来源版本号失效）。 */
    private long cachedCount;
    private long cachedCountVersion = -1;
    private byte cachedCountSource = -1;

    /** 下方物品栏的容器菜单（原版点击/拖拽都由它执行）。 */
    private final com.infinitestats.menu.ItemBagMenu menu;
    /** 拖动分配状态：手上有东西时按住拖过多个槽位。 */
    private boolean draggingSlots;
    private int dragType;
    private final java.util.Set<Integer> dragSlots = new java.util.HashSet<>();
    /** 双击收集（同一槽位连续点两次）。 */
    private long lastSlotClickAt;
    private int lastSlotClicked = -1;

    /** 按下后移动超过这么多像素才算滑动，否则仍按单击处理（防手抖）。 */
    private static final int SWIPE_SLOP = 4;
    /** 网格按下但还没决定是点击还是滑动。 */
    private boolean pendingGridPress;
    /** 物品栏按下但还没决定是点击还是滑动。 */
    private boolean pendingSlotPress;
    private int pendingSlotIndex = -1;
    /** 按下那一刻是否按着 Shift：判定放在按下时，松手前放开 Shift 不该变成普通拾取。 */
    private boolean pendingSlotShift;
    /**
     * 物品栏按下时鼠标是否已经拿着东西。
     * <p>
     * 拿着东西时「单击」应该整组放下（原版 PICKUP），只有按住拖过其它格子才是均分（QUICK_CRAFT）。
     * 以前按下就直接进 QUICK_CRAFT，单击一格只会分进去 1 个，看起来像「点了没反应」。
     */
    private boolean pendingSlotCarried;
    /** 网格按下时鼠标是否已经拿着东西：这次点击是「把手上的存进背包」，不是取出。 */
    private boolean pendingGridCarried;
    /**
     * 拿着东西按下的那一格，正好和光标上的是同一种物品。
     * <p>
     * 原版容器里拿着东西点同种物品的槽位是「继续拿」，把这摞补满；这里保留那个手感，
     * 只有拿的是<b>别的东西</b>时才是「放下」（存进背包）。
     */
    private boolean pendingGridSameItem;
    /** 液体标签页的待定点击：这次按下命中了一个液体格子。 */
    private boolean pendingFluidPress;
    private FluidStack pendingFluidProto = FluidStack.EMPTY;
    private ItemStack pendingStack = ItemStack.EMPTY;
    private int pendingAmount = 1;
    private int pressX;
    private int pressY;
    /** 网格滑动取出中：划过的物品（去重后的原型，数量另算）。 */
    private boolean swipeWithdraw;
    private final java.util.List<ItemStack> swipeStacks = new java.util.ArrayList<>();
    /** 物品栏滑动存入中：划过的槽位（去重）。 */
    private boolean swipeDeposit;
    private final java.util.List<Integer> swipeSlotIds = new java.util.ArrayList<>();

    public ItemBagScreen(com.infinitestats.menu.ItemBagMenu menu, Inventory inventory, Component title) {
        super(title);
        this.menu = menu;
        this.parent = restoreParent(menu == null ? 0 : menu.parentKind());
    }

    @Override
    public com.infinitestats.menu.ItemBagMenu getMenu() {
        return menu;
    }

    /**
     * 请求打开无尽背包。界面必须由服务端开菜单才有下方那 36 个原版槽位，
     * 所以所有入口都走这个包，而不是直接 {@code setScreen}。
     *
     * @param parentKind 关闭后回到哪：见 {@code ItemBagMenu.PARENT_*}
     */
    public static void requestOpen(byte parentKind) {
        NetworkHandler.CHANNEL.sendToServer(new OpenBagPacket(parentKind));
    }

    /** 关闭后回到打开前的界面（服务端在打开数据里带了这个字节）。 */
    private static Screen restoreParent(byte kind) {
        Minecraft mc = Minecraft.getInstance();
        return switch (kind) {
            case com.infinitestats.menu.ItemBagMenu.PARENT_INVENTORY ->
                    mc.player == null ? null : new net.minecraft.client.gui.screens.inventory.InventoryScreen(mc.player);
            case com.infinitestats.menu.ItemBagMenu.PARENT_STATS -> new StatsScreen();
            case com.infinitestats.menu.ItemBagMenu.PARENT_TOOLS -> new PortableToolsScreen();
            default -> null;
        };
    }

    @Override
    protected int panelW() {
        return W;
    }

    @Override
    protected int panelH() {
        return H;
    }

    // ===== 给 JEI 报位置用（见 compat/jei/BagJeiGuiHandler）=====

    /** 面板在屏幕上的实际左边界（已含缩放 / 拖动）。 */
    public int bagGuiLeft() {
        layout();
        return panelOriginX();
    }

    public int bagGuiTop() {
        layout();
        return panelOriginY();
    }

    public int bagGuiWidth() {
        layout();
        return Math.round(panelW() * panelScale());
    }

    public int bagGuiHeight() {
        layout();
        return Math.round(panelH() * panelScale());
    }

    @Override
    protected void init() {
        super.init();
        scrollRow = 0;

        search = new EditBox(font, SEARCH_X + 10, SEARCH_Y + 2, SEARCH_W - 24, 12,
                Component.translatable("screen.infinitestats.bag.search"));
        search.setBordered(false);
        search.setMaxLength(64);
        // 自绘提示文字（EditBox 自带的 hint 在深色底上几乎看不见，而且只在未聚焦时画）
        search.setHint(Component.empty());
        search.setTextColor(0xFFE2E8F0);
        search.setTextColorUneditable(0xFF7A8699);
        search.setValue(savedQuery);
        search.setResponder(value -> {
            savedQuery = value;
            builtVersion = -1;
            lastQueryEditAt = System.currentTimeMillis();
        });
        addRenderableWidget(search);

        if (!bagRequested) {
            bagRequested = true;
            NetworkHandler.CHANNEL.sendToServer(ItemBagActionPacket.request());
        }
        // 网络标签的列表是「服务端按搜索词过滤 + 排序」后发来的，重开界面 / 切换回去都要重新问一次
        if (source == ItemBagProvider.SOURCE_NETWORK) {
            requestNetworkNow();
        } else if (source == ItemBagProvider.SOURCE_FLUID) {
            requestFluidNow();
        }
    }

    // ======================== 过滤 / 排序 ========================

    private void rebuildIfNeeded() {
        String query = search == null ? "" : search.getValue().trim();
        long version = source == ItemBagProvider.SOURCE_FLUID
                ? ClientFluidBag.version() : ClientItemBag.version(source);
        boolean queryChanged = !builtQuery.equals(query) || builtSort != sortMode;
        boolean sourceChanged = builtSource != source;
        if (builtVersion == version && !sourceChanged && !queryChanged) {
            return;
        }

        if (source == ItemBagProvider.SOURCE_FLUID) {
            builtVersion = version;
            builtSource = source;
            builtSort = sortMode;
            builtQuery = query;
            List<ClientFluidBag.FluidView> next = new ArrayList<>();
            for (ClientFluidBag.FluidView view : ClientFluidBag.fluids()) {
                if (view.proto().isEmpty() || view.amount() <= 0L) continue;
                if (!query.isEmpty() && !fluidMatches(view.proto(), query)) continue;
                next.add(view);
            }
            next.sort(FLUID_NAME_ORDER);
            filteredFluids = next;
            if (queryChanged) scrollRow = 0;
            scrollRow = Mth.clamp(scrollRow, 0, maxScrollRow());
            return;
        }

        // 精致存储的做法：Shift / Ctrl 按住时取物不重排，否则一次 Shift+点击取 64 个之后
        // 列表顺序立刻变化，鼠标还停在原地就会点到别的物品。
        boolean keepOrder = !queryChanged && !sourceChanged
                && (Screen.hasShiftDown() || Screen.hasControlDown());

        builtVersion = version;
        builtSource = source;
        builtSort = sortMode;
        builtQuery = query;

        List<ItemStack> next = new ArrayList<>();
        boolean network = source == ItemBagProvider.SOURCE_NETWORK;
        int category = ItemSort.category(sortMode);
        for (ItemStack stack : ClientItemBag.items(source)) {
            if (stack.isEmpty()) continue;
            if (!ItemCategory.matches(stack, category)) continue;
            // 网络来源的列表已经是服务端按同一套规则过滤好的；这里再筛一次只是为了
            // 「刚敲下搜索词、服务端还没回包」这一小段时间里也有即时反馈。
            if (!query.isEmpty() && !ItemSearch.matches(stack, query)) continue;
            next.add(stack);
        }
        // 服务端已经按当前 sortMode 排好序，客户端不再重排（避免两边顺序不一致）
        if (!network) {
            if (keepOrder) next = keepOrder(filtered, next);
            else next.sort(ItemSort.comparator(sortMode, ClientItemBag.timeSource(source)));
        }
        filtered = next;
        // 换搜索词 / 换排序 = 换了一张表：回到顶部，否则会停在上一次的滚动位置
        if (queryChanged) scrollRow = 0;
        scrollRow = Mth.clamp(scrollRow, 0, maxScrollRow());
    }

    /** 保持旧列表顺序（旧条目按原序、新条目按名称追加），Shift 操作期间用。 */
    private static List<ItemStack> keepOrder(List<ItemStack> old, List<ItemStack> next) {
        Map<String, ItemStack> byKey = new HashMap<>();
        for (ItemStack stack : next) byKey.put(stackKey(stack), stack);
        List<ItemStack> ordered = new ArrayList<>(next.size());
        for (ItemStack stack : old) {
            ItemStack current = byKey.remove(stackKey(stack));
            if (current != null) ordered.add(current);
        }
        List<ItemStack> added = new ArrayList<>(byKey.values());
        added.sort(Comparator.comparing(s -> s.getHoverName().getString(), String.CASE_INSENSITIVE_ORDER));
        ordered.addAll(added);
        return ordered;
    }

    private static String stackKey(ItemStack stack) {
        return net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(stack.getItem())
                + ":" + (stack.getTag() == null ? "" : stack.getTag().toString());
    }

    private int maxScrollRow() {
        int kinds = source == ItemBagProvider.SOURCE_FLUID
                ? filteredFluids.size() : filtered.size();
        return Math.max(0, (kinds + COLS - 1) / COLS - ROWS);
    }

    /** 液体搜索：支持空格分隔的多词（与）和 {@code @模组} 前缀，匹配显示名 / 注册名 / 命名空间。 */
    private static boolean fluidMatches(FluidStack proto, String query) {
        String lower = query.toLowerCase(Locale.ROOT);
        ResourceLocation id = ForgeRegistries.FLUIDS.getKey(proto.getFluid());
        String idStr = id == null ? "" : id.toString();
        String name = proto.getDisplayName().getString().toLowerCase(Locale.ROOT);
        for (String token : lower.split("\\s+")) {
            if (token.isEmpty()) continue;
            if (token.startsWith("@")) {
                if (!idStr.contains(token.substring(1))) return false;
            } else if (!name.contains(token) && !idStr.contains(token)) {
                return false;
            }
        }
        return true;
    }

    // ======================== 命中 ========================

    private static boolean inside(int x, int y, int w, int h, int mx, int my) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    private ItemStack stackAt(int mx, int my) {
        if (source == ItemBagProvider.SOURCE_FLUID) return ItemStack.EMPTY;
        if (!inside(GRID_X, GRID_Y, GRID_W, GRID_H, mx, my)) return ItemStack.EMPTY;
        int col = (mx - GRID_X) / CELL;
        int row = (my - GRID_Y) / CELL;
        int index = (scrollRow + row) * COLS + col;
        return index >= 0 && index < filtered.size() ? filtered.get(index) : ItemStack.EMPTY;
    }

    /** 液体标签页里悬停到的液体条目；不在液体页 / 空格子返回 {@code null}。 */
    private ClientFluidBag.FluidView fluidAt(int mx, int my) {
        if (source != ItemBagProvider.SOURCE_FLUID) return null;
        if (!inside(GRID_X, GRID_Y, GRID_W, GRID_H, mx, my)) return null;
        int col = (mx - GRID_X) / CELL;
        int row = (my - GRID_Y) / CELL;
        int index = (scrollRow + row) * COLS + col;
        return index >= 0 && index < filteredFluids.size() ? filteredFluids.get(index) : null;
    }

    /** 标题栏右侧的来源标签：0 = 无尽背包，1 = 存储网络。 */
    private int[] sourceTab(int index) {
        return new int[]{TAB_X + index * (TAB_W + TAB_GAP), TAB_Y, TAB_W, TAB_H};
    }

    /** 搜索行右侧的主排序按钮。 */
    private int[] sortButton() {
        return new int[]{SORT_X, TOOL_Y, TOOL_W, TOOL_H};
    }

    /** 搜索行右侧的次排序按钮。 */
    private int[] subSortButton() {
        return new int[]{SUBSORT_X, TOOL_Y, TOOL_W, TOOL_H};
    }

    /** 搜索行右侧的全部存入按钮。 */
    private int[] depositButton() {
        return new int[]{DEPOSIT_X, TOOL_Y, TOOL_W, TOOL_H};
    }

    /** 液体页的「自吸」开关按钮：占次排序 + 全部存入两个位置，宽 76px 放得下「自吸：开/关」。 */
    private int[] fluidSuckButton() {
        return new int[]{SUBSORT_X, TOOL_Y, DEPOSIT_X + TOOL_W - SUBSORT_X, TOOL_H};
    }

    private int[] doneButton() {
        return new int[]{DONE_X, DONE_Y, DONE_W, BTN_H};
    }

    /** 底栏「存入网络」按钮。 */
    private int[] networkStoreButton() {
        return new int[]{NET_X, DONE_Y, NET_W, BTN_H};
    }

    /** 标题栏「属性」按钮。 */
    private int[] statsButton() {
        return new int[]{STATS_BTN_X, STATS_BTN_Y, STATS_BTN_W, STATS_BTN_H};
    }

    /** 标题栏「补料」开关（原版工作台 / 背包 2×2）。 */
    private int[] refillButton() {
        return new int[]{REFILL_X, REFILL_Y, REFILL_W, REFILL_H};
    }

    /** 原版合成界面的自动补料是否开启（客户端属性数据未到时按默认开启显示）。 */
    private boolean gridRefillEnabled() {
        PlayerStats stats = clientStats();
        return stats == null || stats.isGridAutoRefillEnabled();
    }

    /** 液体页「自吸」开关是否开启（客户端属性数据未到时按关闭显示）。 */
    private boolean fluidAutoSuckEnabled() {
        PlayerStats stats = clientStats();
        return stats != null && stats.isFluidAutoSuckEnabled();
    }

    /** 搜索框右侧的清空按钮（精致存储用右键清空，这里右键被面板拖动占用，改成显式 ×）。 */
    private int[] clearButton() {
        return new int[]{SEARCH_X + SEARCH_W - 13, SEARCH_Y + 4, 9, 9};
    }

    private static void playClick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getSoundManager() != null) {
            mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
        }
    }

    /** 主排序按钮的提示。 */
    private Component mainSortTip() {
        return Component.translatable("screen.infinitestats.bag.sort_tip_main",
                Component.translatable(ItemSort.labelKey(ItemSort.primary(sortMode))).getString(),
                Component.translatable(ItemSort.arrowKey(ItemSort.primaryDesc(sortMode))).getString());
    }

    /** 次排序按钮的提示（次排序可以是「无」）。 */
    private Component subSortTip() {
        int key = ItemSort.secondary(sortMode);
        String name = Component.translatable(ItemSort.labelKey(key)).getString();
        String arrow = key == ItemSort.KEY_NONE
                ? ""
                : Component.translatable(ItemSort.arrowKey(ItemSort.secondaryDesc(sortMode))).getString();
        return Component.translatable("screen.infinitestats.bag.sort_tip_sub", name, arrow);
    }

    /** 直接切到某个来源（顶部标签点击用）；重复点击同一个标签不做事。 */
    private void setSource(byte next) {
        if (source == next) return;
        source = next;
        scrollRow = 0;
        builtVersion = -1;
        if (source == ItemBagProvider.SOURCE_NETWORK) requestNetworkNow();
        else if (source == ItemBagProvider.SOURCE_FLUID) requestFluidNow();
    }

    /** 主排序按钮：点击循环主排序键，Shift+点击翻转主排序方向。 */
    private void cyclePrimarySort(boolean reverse) {
        sortMode = reverse
                ? ItemSort.togglePrimaryDirection(sortMode)
                : ItemSort.nextPrimary(sortMode);
        afterSortChange();
    }

    /** 次排序按钮：点击循环次排序键，Shift+点击翻转次排序方向。 */
    private void cycleSecondarySort(boolean reverse) {
        sortMode = reverse
                ? ItemSort.toggleSecondaryDirection(sortMode)
                : ItemSort.nextSecondary(sortMode);
        afterSortChange();
    }

    /** 排序 / 分类改动后的统一处理：回顶、刷新、网络来源重新取数、写入设置文件。 */
    private void afterSortChange() {
        scrollRow = 0;
        builtVersion = -1;
        if (source == ItemBagProvider.SOURCE_NETWORK) requestNetworkNow();
        saveSort();
    }

    /** 持久化排序与分类：下次打开界面不用重新调。 */
    private void saveSort() {
        if (ClientSettings.bagSortMode == sortMode) return;
        ClientSettings.bagSortMode = sortMode;
        ClientSettings.save();
    }

    /** 分类标签的矩形（0..6，含「全部」）。 */
    private int[] categoryChip(int index) {
        return new int[]{CATEGORY_X + index * (CATEGORY_W + CATEGORY_GAP),
                CATEGORY_Y, CATEGORY_W, CATEGORY_H};
    }

    /** 切换分类：分类也打包在 sortMode 里，网络来源会带着它重新向服务端要数据。 */
    private void setCategory(int category) {
        int next = ItemSort.withCategory(sortMode, category);
        if (next == sortMode) return;
        sortMode = next;
        afterSortChange();
    }

    /** 网络标签的查询：搜索词 / 排序变化后 200ms 才发（打字期间不刷服务端）。 */
    private void requestNetworkNow() {
        String query = search == null ? "" : search.getValue().trim();
        lastRequestedQuery = query;
        lastRequestedSort = sortMode;
        NetworkHandler.CHANNEL.sendToServer(
                ItemBagActionPacket.requestNetwork(query, sortMode));
    }

    /** 切到液体标签页时向服务端要一次最新的液体账本。 */
    private void requestFluidNow() {
        NetworkHandler.CHANNEL.sendToServer(
                new ItemBagActionPacket(ItemBagActionPacket.REQUEST_FLUID, FluidStack.EMPTY, 0));
    }

    @Override
    public void tick() {
        super.tick();
        if (search == null) return;
        String query = search.getValue().trim();
        long now = System.currentTimeMillis();

        // 搜索词顺带过滤 JEI 的物品列表（精致存储 / 超越维度都这么做）。
        // 防抖 200ms：否则每敲一个字母 JEI 都要重算整张物品表。
        // 没装 JEI（例如只装了 EMI）时连转发方法都不进。
        if (JeiBridge.available() && !query.equals(lastJeiQuery) && now - lastQueryEditAt >= 200) {
            lastJeiQuery = query;
            JeiBridge.syncFilter(query);
        }

        if (source != ItemBagProvider.SOURCE_NETWORK) return;
        boolean changed = !query.equals(lastRequestedQuery) || sortMode != lastRequestedSort;
        if (!changed) return;
        if (now - lastQueryEditAt < 200) return;
        requestNetworkNow();
    }

    // ======================== 输入 ========================

    @Override
    protected boolean onPanelClick(int mouseX, int mouseY, int button) {
        // 原版手感：拿着东西点面板外的空白 = 把手里这摞丢出去
        if (!inside(0, 0, W, H, mouseX, mouseY)) {
            if (menu != null && !menu.getCarried().isEmpty()) {
                sendSlotClick(-999, 0,
                        net.minecraft.world.inventory.ClickType.PICKUP);
                return true;
            }
            return false;
        }
        // 新的一次按下：上一次手势的残留一律清掉（松手可能丢在界面外）
        resetSwipe();
        // 右侧随身工具条：未解锁的也显示，左键解锁 / 打开，右键关闭并退还点数
        for (int i = 0; i < BagTools.IDS.size(); i++) {
            int[] r = toolCellRect(i);
            if (!inside(r[0], r[1], r[2], r[3], mouseX, mouseY)) continue;
            String id = BagTools.IDS.get(i);
            PlayerStats stats = clientStats();
            if (button == 1) {
                BagTools.refund(stats, id);
            } else if (button == 0) {
                if (BagTools.unlocked(stats, id)) {
                    // 不再离开背包：由服务端开菜单，客户端换成「背包 + 工具」的合并界面
                    BagTools.open(id);
                } else {
                    BagTools.requestUnlock(stats, id);
                }
            }
            playClick();
            return true;
        }
        // 右键只用于物品栏分堆 / 放下一个，其它控件仍然只认左键
        if (button == 1) {
            // 液体标签页：右键网格 = 吸液（把光标上容器里的液体吸进背包）
            if (source == ItemBagProvider.SOURCE_FLUID
                    && inside(GRID_X, GRID_Y, GRID_W, GRID_H, mouseX, mouseY)) {
                sendDrainCarriedFluid();
                return true;
            }
            int invSlot = invSlotAt(mouseX, mouseY);
            if (invSlot >= 0) {
                clickInventorySlot(invSlot, 1);
                return true;
            }
            return false;
        }
        if (button != 0) return false;

        // 搜索框右侧清空按钮：清空后保持焦点，方便继续输入
        if (search != null && !search.getValue().isEmpty()) {
            int[] clear = clearButton();
            if (inside(clear[0], clear[1], clear[2], clear[3], mouseX, mouseY)) {
                search.setValue("");
                search.setFocused(true);
                playClick();
                return true;
            }
        }

        // 搜索框：交给 EditBox 自己处理焦点
        if (inside(SEARCH_X, SEARCH_Y, SEARCH_W, SEARCH_H, mouseX, mouseY)) return false;
        if (search != null) {
            search.setFocused(false);
            // Screen 层面的焦点也要清掉，否则键盘事件还会继续往搜索框里送
            setFocused(null);
        }

        // 标题栏来源标签（背包 / 网络 / 液体）
        for (int i = 0; i < 3; i++) {
            int[] t = sourceTab(i);
            if (!inside(t[0], t[1], t[2], t[3], mouseX, mouseY)) continue;
            setSource(i == 0 ? ItemBagProvider.SOURCE_BAG
                    : (i == 1 ? ItemBagProvider.SOURCE_NETWORK : ItemBagProvider.SOURCE_FLUID));
            playClick();
            return true;
        }

        // 标题栏「属性」按钮：联动属性面板
        int[] stats = statsButton();
        if (inside(stats[0], stats[1], stats[2], stats[3], mouseX, mouseY)) {
            playClick();
            if (minecraft != null) minecraft.setScreen(new StatsScreen());
            return true;
        }

        // 标题栏「补料」开关：管原版工作台 / 背包 2×2，不影响随身工作台
        int[] refill = refillButton();
        if (inside(refill[0], refill[1], refill[2], refill[3], mouseX, mouseY)) {
            NetworkHandler.CHANNEL.sendToServer(new ItemBagActionPacket(
                    ItemBagActionPacket.TOGGLE_GRID_REFILL, ItemStack.EMPTY, 0));
            playClick();
            return true;
        }

        // 分类标签（液体页没有分类）
        if (source != ItemBagProvider.SOURCE_FLUID) {
            for (int i = 0; i < ItemCategory.COUNT; i++) {
                int[] c = categoryChip(i);
                if (!inside(c[0], c[1], c[2], c[3], mouseX, mouseY)) continue;
                setCategory(i);
                playClick();
                return true;
            }
        }

        // 液体页：主按钮位是「吸液」，右侧按钮是「自吸：开/关」，不显示排序 / 全部存入
        if (source == ItemBagProvider.SOURCE_FLUID) {
            int[] drain = sortButton();
            if (inside(drain[0], drain[1], drain[2], drain[3], mouseX, mouseY)) {
                sendDrainCarriedFluid();
                return true;
            }
            int[] suck = fluidSuckButton();
            if (inside(suck[0], suck[1], suck[2], suck[3], mouseX, mouseY)) {
                NetworkHandler.CHANNEL.sendToServer(new ItemBagActionPacket(
                        ItemBagActionPacket.TOGGLE_FLUID_AUTO_SUCK, ItemStack.EMPTY, 0));
                playClick();
                return true;
            }
        } else {
            // 主排序 / 次排序（Shift+点击翻转方向） / 全部存入
            int[] sort = sortButton();
            if (inside(sort[0], sort[1], sort[2], sort[3], mouseX, mouseY)) {
                cyclePrimarySort(Screen.hasShiftDown());
                playClick();
                return true;
            }
            int[] subSort = subSortButton();
            if (inside(subSort[0], subSort[1], subSort[2], subSort[3], mouseX, mouseY)) {
                cycleSecondarySort(Screen.hasShiftDown());
                playClick();
                return true;
            }
            int[] deposit = depositButton();
            if (inside(deposit[0], deposit[1], deposit[2], deposit[3], mouseX, mouseY)) {
                NetworkHandler.CHANNEL.sendToServer(new ItemBagActionPacket(
                        ItemBagActionPacket.DEPOSIT_ALL, ItemStack.EMPTY, 0));
                playClick();
                return true;
            }
        }

        // 底栏：存入网络
        int[] net = networkStoreButton();
        if (inside(net[0], net[1], net[2], net[3], mouseX, mouseY)) {
            NetworkHandler.CHANNEL.sendToServer(new ItemBagActionPacket(
                    ItemBagActionPacket.DEPOSIT_NETWORK, ItemStack.EMPTY, 0));
            playClick();
            return true;
        }

        int[] done = doneButton();
        if (inside(done[0], done[1], done[2], done[3], mouseX, mouseY)) {
            playClick();
            onClose();
            return true;
        }

        // 滚动条
        if (inside(SCROLL_X, GRID_Y, SCROLL_W, GRID_H, mouseX, mouseY) && maxScrollRow() > 0) {
            draggingScroll = true;
            scrollRow = EditorUi.scrollFromMouseY(mouseY, GRID_Y, GRID_H, maxScrollRow(), ROWS);
            return true;
        }

        // 右侧随身工具条
        // 网格格子：左键 1 / Shift 64 / Ctrl 全部。按下先挂起 —— 也可能是在滑动
        if (inside(GRID_X, GRID_Y, GRID_W, GRID_H, mouseX, mouseY)) {
            if (source == ItemBagProvider.SOURCE_FLUID) {
                ClientFluidBag.FluidView view = fluidAt(mouseX, mouseY);
                if (view == null) return true;
                pendingGridPress = true;
                pendingFluidPress = true;
                pendingFluidProto = new FluidStack(view.proto(), 1);
                pendingGridCarried = false;
                pendingGridSameItem = false;
                pendingStack = ItemStack.EMPTY;
                // 左键 = 一桶（1000 mB）；Shift / Ctrl = 尽量灌满光标容器
                pendingAmount = Screen.hasControlDown() || Screen.hasShiftDown()
                        ? Integer.MAX_VALUE : FluidType.BUCKET_VOLUME;
                pressX = mouseX;
                pressY = mouseY;
                return true;
            }
            ItemStack hovered = stackAt(mouseX, mouseY);
            ItemStack carried = menu == null ? ItemStack.EMPTY : menu.getCarried();
            // 空格子 + 空手：没东西可取，直接吃掉这一下
            if (hovered.isEmpty() && carried.isEmpty()) return true;
            pendingGridPress = true;
            // 手上拿着东西时，这一下是「处理鼠标上的那一摞」：同种物品就继续拿（原版补满），
            // 别的物品或空格子就整摞存进无尽背包 —— 都不再像以前那样「存进去再取一件」变成对调
            pendingGridCarried = !carried.isEmpty();
            pendingGridSameItem = pendingGridCarried && !hovered.isEmpty()
                    && ItemStack.isSameItemSameTags(carried, hovered);
            pendingStack = hovered.isEmpty() ? ItemStack.EMPTY : hovered.copyWithCount(1);
            pendingAmount = Screen.hasControlDown() ? Integer.MAX_VALUE
                    : (Screen.hasShiftDown() ? 64 : 1);
            pressX = mouseX;
            pressY = mouseY;
            return true;
        }

        // 下方常驻物品栏：一律先挂起，松手时再判断是「单击」还是「拖动分配」
        int invSlot = invSlotAt(mouseX, mouseY);
        if (invSlot >= 0) {
            pendingSlotPress = true;
            pendingSlotIndex = invSlot;
            pendingSlotShift = Screen.hasShiftDown();
            pendingSlotCarried = menu != null && !menu.getCarried().isEmpty();
            pressX = mouseX;
            pressY = mouseY;
            return true;
        }
        return false;
    }

    @Override
    protected boolean allowPanelDrag() {
        // 右键要留给物品栏分堆，不能再拿去拖面板
        return false;
    }

    /**
     * 把鼠标上拿着的那一摞存进无尽背包（对着背包网格点击时用）。
     * <p>
     * 原版容器里拿着东西点格子是「放下 / 对调」；这里没有能被放置的真实槽位，
     * 所以语义就是「放下」—— 存进背包，不交换、也不会顺手再取一件。
     */
    private void sendDepositCarried() {
        NetworkHandler.CHANNEL.sendToServer(new ItemBagActionPacket(
                ItemBagActionPacket.DEPOSIT_CARRIED, ItemStack.EMPTY, 0));
    }

    /**
     * 下方物品栏：点一下把这一格的物品收进无尽背包。
     * <p>
     * 方向与取物相反 —— 物品已经在身上了，「取出」没有意义，这里做成「存入」。
     */
    private void sendWithdraw(ItemStack stack, int amount) {
        // 连点节流：一次点击就是一个包 + 一次全量回推，手抖连点会把服务端刷爆
        long now = System.currentTimeMillis();
        if (now - lastWithdrawAt < 60) return;
        lastWithdrawAt = now;
        playClick();

        boolean network = source == ItemBagProvider.SOURCE_NETWORK;
        int action = network
                ? ItemBagActionPacket.WITHDRAW_NETWORK
                : ItemBagActionPacket.WITHDRAW;
        NetworkHandler.CHANNEL.sendToServer(
                new ItemBagActionPacket(action, stack, amount));
        // 取出后服务端那边缓存已失效，带上当前搜索词重新要一次，界面数量才会更新
        if (network) requestNetworkNow();
    }

    /**
     * 光标上已经拿着同种物品，对着网格再点一下：像原版容器那样继续拿 ——
     * 只取「光标还装得下」的数量并挂在光标上，不往物品栏里塞。
     */
    private void sendWithdrawToCursor(ItemStack stack) {
        long now = System.currentTimeMillis();
        if (now - lastWithdrawAt < 60) return;
        lastWithdrawAt = now;
        playClick();

        boolean network = source == ItemBagProvider.SOURCE_NETWORK;
        int action = network
                ? ItemBagActionPacket.WITHDRAW_CURSOR_NETWORK
                : ItemBagActionPacket.WITHDRAW_CURSOR;
        NetworkHandler.CHANNEL.sendToServer(
                new ItemBagActionPacket(action, stack, 1));
        if (network) requestNetworkNow();
    }

    /** 取出液体：灌进光标上的容器；空手时变成对应流体桶（至少 1000 mB）。 */
    private void sendFluidWithdraw(FluidStack proto, int amount) {
        long now = System.currentTimeMillis();
        if (now - lastWithdrawAt < 60) return;
        lastWithdrawAt = now;
        playClick();
        NetworkHandler.CHANNEL.sendToServer(new ItemBagActionPacket(
                ItemBagActionPacket.WITHDRAW_FLUID, new FluidStack(proto, 1), amount));
    }

    /** 把光标上流体容器里的液体吸进背包（容器变成空容器）。 */
    private void sendDrainCarriedFluid() {
        long now = System.currentTimeMillis();
        if (now - lastWithdrawAt < 60) return;
        lastWithdrawAt = now;
        playClick();
        NetworkHandler.CHANNEL.sendToServer(new ItemBagActionPacket(
                ItemBagActionPacket.DRAIN_CARRIED_FLUID, FluidStack.EMPTY, 0));
    }

    @Override
    protected boolean onPanelDrag(int mouseX, int mouseY, int button, int dragX, int dragY) {
        // 手上有东西时按住拖过物品栏：原版的「拖动分配」，经过一格发一次 QUICK_CRAFT
        if (draggingSlots) {
            int slot = invSlotAt(mouseX, mouseY);
            if (slot >= 0) addDragSlot(slot);
            return true;
        }
        if (draggingScroll) {
            scrollRow = EditorUi.scrollFromMouseY(mouseY, GRID_Y, GRID_H, maxScrollRow(), ROWS);
            return true;
        }

        // 网格：越过阈值就从「待定点击」转成滑动取出
        if (pendingGridPress) {
            if (!movedEnough(mouseX, mouseY)) return true;
            pendingGridPress = false;
            if (pendingFluidPress) {
                // 液体格子不做滑动连取：拖出去只取消这次点击
                pendingFluidPress = false;
                pendingFluidProto = FluidStack.EMPTY;
                pendingAmount = 1;
                return true;
            }
            if (pendingGridCarried) {
                // 手上拿着东西：一次存整摞，没有「滑过多少存多少」这种说法，拖动不处理
                pendingGridCarried = false;
                pendingGridSameItem = false;
                return true;
            }
            swipeWithdraw = true;
        }
        if (swipeWithdraw) {
            // 每次都从按下的点重新取样整条路径：快速划动时的中间格也不会漏
            sweepGrid(pressX, pressY, mouseX, mouseY);
            return true;
        }

        // 物品栏：拿着东西按住拖动 = 原版的拖动分配；空手拖动 = 滑动存入
        if (pendingSlotPress) {
            if (!movedEnough(mouseX, mouseY)) return true;
            pendingSlotPress = false;
            if (pendingSlotCarried) {
                draggingSlots = true;
                dragType = 0;
                dragSlots.clear();
                sendSlotClick(-999, quickMask(0, dragType),
                        net.minecraft.world.inventory.ClickType.QUICK_CRAFT);
                addDragSlot(pendingSlotIndex);
                return true;
            }
            swipeDeposit = true;
        }
        if (swipeDeposit) {
            sweepSlots(pressX, pressY, mouseX, mouseY);
            return true;
        }
        return false;
    }

    @Override
    protected boolean onPanelRelease(int mouseX, int mouseY, int button) {
        if (draggingSlots) {
            endDrag();
            return true;
        }
        if (draggingScroll) {
            draggingScroll = false;
            return true;
        }
        if (swipeWithdraw) {
            sendSwipeWithdraw();
            resetSwipe();
            return true;
        }
        if (swipeDeposit) {
            sendSwipeDeposit();
            resetSwipe();
            return true;
        }
        // 没越过阈值：当成普通单击，补发按下的那一下
        if (pendingGridPress) {
            pendingGridPress = false;
            if (pendingFluidPress) {
                FluidStack proto = pendingFluidProto;
                int amount = pendingAmount;
                pendingFluidPress = false;
                pendingFluidProto = FluidStack.EMPTY;
                pendingAmount = 1;
                if (!proto.isEmpty()) sendFluidWithdraw(proto, amount);
                return true;
            }
            ItemStack clicked = pendingStack;
            int amount = pendingAmount;
            pendingStack = ItemStack.EMPTY;
            if (pendingGridCarried) {
                // 手上拿着东西：同种物品 → 继续拿（补满光标）；别的物品 → 只存进背包，不交换
                boolean same = pendingGridSameItem;
                pendingGridCarried = false;
                pendingGridSameItem = false;
                if (same) {
                    if (Screen.hasShiftDown() || Screen.hasControlDown()) {
                        sendWithdraw(clicked, amount);
                    } else {
                        sendWithdrawToCursor(clicked);
                    }
                } else {
                    sendDepositCarried();
                }
                return true;
            }
            sendWithdraw(clicked, amount);
            return true;
        }
        if (pendingSlotPress) {
            pendingSlotPress = false;
            if (pendingSlotShift) {
                // 按下时按着 Shift：整组收进无尽背包（沿用原版快速移动）
                sendSlotClick(pendingSlotIndex, 0,
                        net.minecraft.world.inventory.ClickType.QUICK_MOVE);
            } else if (pendingSlotCarried) {
                // 拿着东西单击：整组放下 / 与格子里的物品对调（原版 PICKUP）
                sendSlotClick(pendingSlotIndex, 0,
                        net.minecraft.world.inventory.ClickType.PICKUP);
            } else {
                clickInventorySlot(pendingSlotIndex, 0);
            }
            pendingSlotCarried = false;
            pendingSlotIndex = -1;
            pendingSlotShift = false;
            return true;
        }
        return false;
    }

    /** 按下后是否已经移动够远（够远就说明是在滑，而不是点）。 */
    private boolean movedEnough(int mouseX, int mouseY) {
        int dx = mouseX - pressX;
        int dy = mouseY - pressY;
        return dx * dx + dy * dy >= SWIPE_SLOP * SWIPE_SLOP;
    }

    /**
     * 沿「按下点 → 当前点」的线段取样，把经过的网格物品都收进本次滑动。
     * <p>
     * 鼠标事件是离散的：快速划动一次可能跳过好几格，只取当前格会漏掉中间那些。
     * 取样步长取半格，保证 18px 的格子必然被覆盖到。
     */
    private void sweepGrid(int x0, int y0, int x1, int y1) {
        for (int[] p : samplePath(x0, y0, x1, y1)) {
            ItemStack stack = stackAt(p[0], p[1]);
            if (stack.isEmpty() || containsSame(swipeStacks, stack)) continue;
            if (swipeStacks.size() >= 128) return;
            swipeStacks.add(stack.copyWithCount(1));
        }
    }

    /** 同上，取的是下方物品栏的槽位下标。 */
    private void sweepSlots(int x0, int y0, int x1, int y1) {
        for (int[] p : samplePath(x0, y0, x1, y1)) {
            int slot = invSlotAt(p[0], p[1]);
            if (slot < 0 || swipeSlotIds.contains(slot)) continue;
            if (swipeSlotIds.size() >= 64) return;
            swipeSlotIds.add(slot);
        }
    }

    /** 线段采样：返回路径上的整数点，步长半格。 */
    private static java.util.List<int[]> samplePath(int x0, int y0, int x1, int y1) {
        double dist = Math.hypot(x1 - x0, y1 - y0);
        int steps = Math.max(1, (int) Math.ceil(dist / (CELL / 2.0)));
        java.util.List<int[]> points = new java.util.ArrayList<>(steps + 1);
        for (int i = 0; i <= steps; i++) {
            double t = i / (double) steps;
            points.add(new int[]{(int) Math.round(x0 + (x1 - x0) * t),
                    (int) Math.round(y0 + (y1 - y0) * t)});
        }
        return points;
    }

    private static boolean containsSame(java.util.List<ItemStack> list, ItemStack stack) {
        for (ItemStack s : list) {
            if (ItemStack.isSameItemSameTags(s, stack)) return true;
        }
        return false;
    }

    /** 滑动取出时，划过的物品套一圈高亮（复用悬停那套描边，颜色一致）。 */
    private boolean isSwipeMarked(ItemStack stack) {
        return swipeWithdraw && !stack.isEmpty() && containsSame(swipeStacks, stack);
    }

    /** 滑动取出结束：整批合成一个包，服务端每件取一组（按物品自身堆叠上限）。 */
    private void sendSwipeWithdraw() {
        if (swipeStacks.isEmpty()) return;
        playClick();
        boolean network = source == ItemBagProvider.SOURCE_NETWORK;
        NetworkHandler.CHANNEL.sendToServer(new SwipeWithdrawPacket(
                new java.util.ArrayList<>(swipeStacks), network));
        if (network) requestNetworkNow();
    }

    /** 滑动存入结束：整批槽位合成一个包，服务端逐格整组收进无尽背包。 */
    private void sendSwipeDeposit() {
        if (swipeSlotIds.isEmpty()) return;
        playClick();
        int[] ids = new int[swipeSlotIds.size()];
        for (int i = 0; i < ids.length; i++) ids[i] = swipeSlotIds.get(i);
        NetworkHandler.CHANNEL.sendToServer(new SwipeDepositPacket(ids));
    }

    /** 滑动 / 待定点击状态归零。 */
    private void resetSwipe() {
        pendingGridPress = false;
        pendingSlotPress = false;
        pendingSlotIndex = -1;
        pendingSlotShift = false;
        pendingSlotCarried = false;
        pendingGridCarried = false;
        pendingGridSameItem = false;
        pendingFluidPress = false;
        pendingFluidProto = FluidStack.EMPTY;
        pendingStack = ItemStack.EMPTY;
        pendingAmount = 1;
        swipeWithdraw = false;
        swipeDeposit = false;
        swipeStacks.clear();
        swipeSlotIds.clear();
    }

    @Override
    protected boolean onPanelScroll(int mouseX, int mouseY, double delta) {
        if (delta == 0) return false;
        int maxScroll = maxScrollRow();
        if (maxScroll <= 0) return false;
        if (!inside(GRID_X, GRID_Y, GRID_W, GRID_H, mouseX, mouseY)
                && !inside(SCROLL_X, GRID_Y, SCROLL_W, GRID_H, mouseX, mouseY)) {
            return false;
        }
        scrollRow = Mth.clamp(scrollRow - (int) Math.signum(delta), 0, maxScroll);
        return true;
    }

    /**
     * 键盘：
     * <ul>
     *   <li>搜索框聚焦时：Enter 收焦点并存历史、Esc 先收焦点、上下键翻历史（精致存储的做法）；</li>
     *   <li>未聚焦时：悬停物品 R = 看怎么做出它，U = 看它能做什么（JEI）。</li>
     * </ul>
     */
    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        // 悬停物品栏槽位时：数字键 1-9 交换、Q 丢弃（原版手势）
        if (menu != null && search != null && !search.isFocused()) {
            int slot = invSlotAt(lastMouseX, lastMouseY);
            if (slot >= 0) {
                int hotbar = keyCode - GLFW.GLFW_KEY_1;
                if (hotbar >= 0 && hotbar <= 8) {
                    sendSlotClick(slot, hotbar, net.minecraft.world.inventory.ClickType.SWAP);
                    return true;
                }
                if (keyCode == GLFW.GLFW_KEY_Q) {
                    sendSlotClick(slot, Screen.hasControlDown() ? 1 : 0,
                            net.minecraft.world.inventory.ClickType.THROW);
                    return true;
                }
            }
        }
        if (search != null && search.isFocused()) {
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                rememberQuery();
                search.setFocused(false);
                setFocused(null);
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                // 第一次 Esc 只是退出搜索，再按一次才关界面
                search.setFocused(false);
                setFocused(null);
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_UP) {
                recallQuery(-1);
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_DOWN) {
                recallQuery(1);
                return true;
            }
        } else if (keyCode == GLFW.GLFW_KEY_R || keyCode == GLFW.GLFW_KEY_U) {
            rebuildIfNeeded();
            ItemStack hovered = stackAt(lastMouseX, lastMouseY);
            if (hovered.isEmpty()) {
                // 下方常驻物品栏里的物品也能直接查配方
                int invSlot = invSlotAt(lastMouseX, lastMouseY);
                if (invSlot >= 0) hovered = invStack(invSlot);
            }
            // JEI 优先，没装 JEI 就交给 EMI —— 两边都是「R 配方 / U 用途」
            if (!hovered.isEmpty()) {
                boolean uses = keyCode == GLFW.GLFW_KEY_U;
                if (JeiBridge.available()) {
                    JeiBridge.show(hovered, uses);
                    return true;
                }
                if (EmiBridge.available()) {
                    EmiBridge.show(hovered, uses);
                    return true;
                }
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    /**
     * 松开 Shift / Ctrl 后恢复排序：按住期间列表保持顺序（防止取物后误点），
     * 松开时把 builtVersion 置为失效，下一帧按正常规则重排一次。
     */
    @Override
    public boolean keyReleased(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_LEFT_SHIFT || keyCode == GLFW.GLFW_KEY_RIGHT_SHIFT
                || keyCode == GLFW.GLFW_KEY_LEFT_CONTROL || keyCode == GLFW.GLFW_KEY_RIGHT_CONTROL) {
            builtVersion = -1;
        }
        return super.keyReleased(keyCode, scanCode, modifiers);
    }

    // ======================== 搜索历史 ========================

    private void rememberQuery() {
        String query = search == null ? "" : search.getValue().trim();
        if (query.isEmpty()) return;
        QUERY_HISTORY.remove(query);
        QUERY_HISTORY.add(0, query);
        while (QUERY_HISTORY.size() > QUERY_HISTORY_MAX) {
            QUERY_HISTORY.remove(QUERY_HISTORY.size() - 1);
        }
        queryHistoryIndex = -1;
    }

    private void recallQuery(int delta) {
        if (QUERY_HISTORY.isEmpty() || search == null) return;
        if (queryHistoryIndex < 0) {
            queryHistoryIndex = delta < 0 ? 0 : -1;
        } else {
            queryHistoryIndex = Mth.clamp(queryHistoryIndex + delta, 0, QUERY_HISTORY.size() - 1);
        }
        String value = queryHistoryIndex < 0 ? "" : QUERY_HISTORY.get(queryHistoryIndex);
        search.setValue(value);
        search.setCursorPosition(value.length());
    }

    // ======================== 渲染 ========================

    @Override
    protected void renderPanel(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        lastMouseX = mouseX;
        lastMouseY = mouseY;
        rebuildIfNeeded();
        boolean network = source == ItemBagProvider.SOURCE_NETWORK;

        // ===== 面板框架 =====
        drawChrome(g);

        // ===== 物品槽位（16×16 内嵌在 18px 格子里） / 液体槽位 =====
        for (int row = 0; row < ROWS; row++) {
            for (int col = 0; col < COLS; col++) {
                int x = GRID_X + col * CELL;
                int y = GRID_Y + row * CELL;
                int index = (scrollRow + row) * COLS + col;
                if (source == ItemBagProvider.SOURCE_FLUID) {
                    ClientFluidBag.FluidView view =
                            index < filteredFluids.size() ? filteredFluids.get(index) : null;
                    boolean hover = view != null && inside(x, y, CELL, CELL, mouseX, mouseY);
                    drawSlot(g, x, y, hover);
                    if (view == null) continue;
                    drawFluidIcon(g, view.proto(), x + 1, y + 1);
                    drawFluidAmount(g, view.amount(), x, y);
                    if (hover) drawSlotHighlight(g, x, y);
                    continue;
                }
                ItemStack stack = index < filtered.size() ? filtered.get(index) : ItemStack.EMPTY;
                boolean hover = !stack.isEmpty()
                        && inside(x, y, CELL, CELL, mouseX, mouseY);
                drawSlot(g, x, y, hover);
                if (stack.isEmpty()) continue;
                g.renderItem(stack, x + 1, y + 1);
                drawStackCount(g, stack, x, y);
                if (hover || isSwipeMarked(stack)) drawSlotHighlight(g, x, y);
            }
        }

        // ===== 下方常驻物品栏（原版容器式 3×9 + 快捷栏一行） =====
        drawInventorySection(g, mouseX, mouseY);

        if (source == ItemBagProvider.SOURCE_FLUID) {
            if (filteredFluids.isEmpty()) {
                Component empty = !ClientFluidBag.loaded()
                        ? Component.translatable("screen.infinitestats.bag.loading")
                        : (ClientFluidBag.fluids().isEmpty()
                                ? Component.translatable("screen.infinitestats.bag.fluid_empty")
                                : Component.translatable("screen.infinitestats.bag.fluid_no_match"));
                g.drawCenteredString(font, empty, GRID_X + GRID_W / 2, GRID_Y + GRID_H / 2 - 4, MUTED);
            }
        } else if (filtered.isEmpty()) {
            Component empty = !ClientItemBag.loaded(source)
                    ? Component.translatable("screen.infinitestats.bag.loading")
                    : (ClientItemBag.items(source).isEmpty()
                            ? Component.translatable(network
                                    ? "screen.infinitestats.bag.network_empty"
                                    : "screen.infinitestats.bag.empty")
                            : Component.translatable("screen.infinitestats.bag.no_match"));
            g.drawCenteredString(font, empty, GRID_X + GRID_W / 2, GRID_Y + GRID_H / 2 - 4, MUTED);
        }

        if (maxScrollRow() > 0) {
            drawScrollbar(g, mouseX, mouseY);
        }

        // 标题栏来源标签 + 分类标签 + 搜索行工具按钮
        boolean fluid = source == ItemBagProvider.SOURCE_FLUID;
        drawSourceTabs(g, mouseX, mouseY);
        if (!fluid) drawCategoryChips(g, mouseX, mouseY);
        drawSortButtons(g, mouseX, mouseY);
        drawToolRail(g, mouseX, mouseY);
        boolean statsHover = inside(statsButton(), mouseX, mouseY);
        drawPill(g, statsButton(), Component.translatable("screen.infinitestats.bag.button.stats"),
                false, statsHover);
        boolean refillHover = inside(refillButton(), mouseX, mouseY);
        drawPill(g, refillButton(), Component.translatable(gridRefillEnabled()
                ? "screen.infinitestats.bag.refill_on"
                : "screen.infinitestats.bag.refill_off"), false, refillHover);
        boolean depositHover = !fluid && inside(depositButton(), mouseX, mouseY);
        if (!fluid) drawToolButton(g, depositButton(), TOOL_DEPOSIT, depositHover);
        boolean mainSortHover = inside(sortButton(), mouseX, mouseY);
        boolean suckHover = fluid && inside(fluidSuckButton(), mouseX, mouseY);
        boolean subSortHover = !fluid && inside(subSortButton(), mouseX, mouseY);
        if (mainSortHover) {
            if (fluid) {
                queueTooltip(g, mouseX, mouseY,
                        List.of(Component.translatable("screen.infinitestats.bag.tip.drain").getString()),
                        EditorUi.INFO);
            } else {
                queueTooltip(g, mouseX, mouseY, List.of(mainSortTip().getString()), EditorUi.INFO);
            }
        } else if (suckHover) {
            queueTooltip(g, mouseX, mouseY,
                    List.of(Component.translatable("screen.infinitestats.bag.tip.fluid_auto_suck",
                            Config.ITEM_BAG_FLUID_AUTO_SUCK_RADIUS.get()).getString()),
                    EditorUi.INFO);
        } else if (subSortHover) {
            queueTooltip(g, mouseX, mouseY, List.of(subSortTip().getString()), EditorUi.INFO);
        } else if (statsHover) {
            queueTooltip(g, mouseX, mouseY,
                    List.of(Component.translatable("screen.infinitestats.bag.tip.stats").getString()),
                    EditorUi.INFO);
        } else if (refillHover) {
            queueTooltip(g, mouseX, mouseY,
                    List.of(Component.translatable(gridRefillEnabled()
                            ? "screen.infinitestats.bag.tip.refill_on"
                            : "screen.infinitestats.bag.tip.refill_off").getString()),
                    EditorUi.INFO);
        } else if (depositHover) {
            queueTooltip(g, mouseX, mouseY,
                    List.of(Component.translatable("screen.infinitestats.bag.side_tip_deposit").getString()),
                    EditorUi.INFO);
        }

        // 底部：统计 + 完成
        drawFooter(g, network, mouseX, mouseY);

        // 手上拿着的那一摞：和原版容器一样跟着鼠标，在最上层
        if (menu != null) {
            ItemStack carried = menu.getCarried();
            if (!carried.isEmpty()) {
                int cx = mouseX - 8;
                int cy = mouseY - 8;
                g.renderItem(carried, cx, cy);
                drawStackCount(g, carried, cx, cy);
            }
        }

        // 悬停提示：内容交给原版收集（名称 / 模组 / 附魔 / 词条 / 说明），
        // 末尾追加数量与操作提示；底框也用原版的灰底，不再自绘。
        if (source == ItemBagProvider.SOURCE_FLUID) {
            ClientFluidBag.FluidView view = fluidAt(mouseX, mouseY);
            if (view != null) queueFluidTooltip(g, mouseX, mouseY, view);
        }
        ItemStack hover = stackAt(mouseX, mouseY);
        boolean fromInventory = false;
        if (hover.isEmpty()) {
            int invSlot = invSlotAt(mouseX, mouseY);
            if (invSlot >= 0) {
                hover = invStack(invSlot);
                fromInventory = !hover.isEmpty();
            }
        }
        if (!hover.isEmpty()) {
            queueItemInfoTooltip(g, mouseX, mouseY, hover, fromInventory);
        }
    }

    /** 液体提示：名称 / 来源模组 / 总量（mB 与桶数）/ 操作方式。 */
    private void queueFluidTooltip(GuiGraphics g, int mouseX, int mouseY,
                                   ClientFluidBag.FluidView view) {
        List<String> lines = new ArrayList<>();
        lines.add(view.proto().getDisplayName().getString());
        ResourceLocation id = ForgeRegistries.FLUIDS.getKey(view.proto().getFluid());
        if (id != null) lines.add("§8" + id.getNamespace());
        long amount = view.amount();
        lines.add(Component.translatable("screen.infinitestats.bag.fluid_amount",
                formatCount(amount),
                String.format(Locale.ROOT, "%.2f", amount / (double) FluidType.BUCKET_VOLUME)).getString());
        lines.add("§7" + Component.translatable("screen.infinitestats.bag.fluid_tip_click").getString());
        lines.add("§7" + Component.translatable("screen.infinitestats.bag.fluid_tip_shift").getString());
        lines.add("§7" + Component.translatable("screen.infinitestats.bag.fluid_tip_drain").getString());
        queueTooltip(g, mouseX, mouseY, lines, EditorUi.INFO);
    }

    /**
     * 液体图标：取流体自带的静止贴图并按流体色染色；没有贴图（少见的程序化流体）时退回纯色方块。
     */
    private void drawFluidIcon(GuiGraphics g, FluidStack proto, int x, int y) {
        try {
            Fluid fluid = proto.getFluid();
            if (fluid == Fluids.EMPTY) return;
            IClientFluidTypeExtensions ext = IClientFluidTypeExtensions.of(fluid);
            int tint = ext.getTintColor(proto);
            int r = (tint >> 16) & 0xFF;
            int gg = (tint >> 8) & 0xFF;
            int b = tint & 0xFF;
            int a = (tint >>> 24) & 0xFF;
            if (a == 0) a = 255;
            ResourceLocation still = ext.getStillTexture(proto);
            if (still != null) {
                g.setColor(r / 255f, gg / 255f, b / 255f, a / 255f);
                g.blit(still, x, y, 0f, 0f, 16, 16, 16, 16);
                g.setColor(1f, 1f, 1f, 1f);
            } else {
                g.fill(x, y, x + 16, y + 16, (a << 24) | (r << 16) | (gg << 8) | b);
            }
        } catch (Throwable t) {
            g.setColor(1f, 1f, 1f, 1f);
            g.fill(x, y, x + 16, y + 16, 0xFF3B82F6);
        }
    }

    /** 液体数量角标（mB），和物品数量角标同一套缩放与对齐。 */
    private void drawFluidAmount(GuiGraphics g, long amount, int x, int y) {
        if (amount <= 0L) return;
        String text = formatCount(amount);
        g.pose().pushPose();
        g.pose().translate(x + 16, y + 10, 200);
        g.pose().scale(0.78f, 0.78f, 1f);
        g.drawString(font, text, -font.width(text), 0, 0xFFFFFFFF, true);
        g.pose().popPose();
    }

    /** 物品提示：原版行 + 数量 + 操作提示，统一用原版浮窗绘制。 */
    private void queueItemInfoTooltip(GuiGraphics g, int mouseX, int mouseY,
                                      ItemStack stack, boolean fromInventory) {
        Minecraft mc = Minecraft.getInstance();
        net.minecraft.world.item.TooltipFlag flag = Screen.hasShiftDown()
                ? net.minecraft.world.item.TooltipFlag.Default.ADVANCED
                : net.minecraft.world.item.TooltipFlag.Default.NORMAL;
        List<Component> lines = new ArrayList<>(stack.getTooltipLines(mc.player, flag));

        lines.add(Component.translatable("screen.infinitestats.bag.entry_count",
                formatCount(stack.getCount())).withStyle(net.minecraft.ChatFormatting.GRAY));
        // 悬停提示：手上空着 = 取；拿着同种物品 = 继续拿（补满这一摞）；拿着别的东西 = 放下
        ItemStack carried = menu == null ? ItemStack.EMPTY : menu.getCarried();
        boolean holding = !carried.isEmpty();
        boolean sameOnCursor = holding && ItemStack.isSameItemSameTags(carried, stack);
        lines.add(Component.translatable(fromInventory
                ? "screen.infinitestats.bag.tip_store"
                : (sameOnCursor
                        ? "screen.infinitestats.bag.tip_click_continue"
                        : (holding
                                ? "screen.infinitestats.bag.tip_click_holding"
                                : "screen.infinitestats.bag.tip_click")))
                .withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
        if (JeiBridge.available() || EmiBridge.available()) {
            lines.add(Component.translatable("screen.infinitestats.bag.jei_hint")
                    .withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
        }

        // 原版浮窗不会自己折行：按屏幕宽度先折好，模组的长说明才不会跑出屏幕
        int maxWidth = mc.getWindow().getGuiScaledWidth() - 24;
        List<net.minecraft.util.FormattedCharSequence> wrapped = new ArrayList<>();
        for (Component line : lines) {
            wrapped.addAll(font.split(line, maxWidth));
        }
        queueRawTooltip(g, mouseX, mouseY, wrapped);
    }

    /** 合计件数：按来源版本号缓存（否则每帧都要遍历整张表）。 */
    private long countItems() {
        long version = ClientItemBag.version(source);
        if (cachedCountVersion == version && cachedCountSource == source) return cachedCount;
        long total = 0;
        for (ItemStack stack : ClientItemBag.items(source)) {
            total += stack.getCount();
        }
        cachedCount = total;
        cachedCountVersion = version;
        cachedCountSource = source;
        return total;
    }

    /** 面板框架：底板 / 标题栏 / 搜索框 / 右侧功能列 / 网格底 / 底栏。 */
    private void drawChrome(GuiGraphics g) {
        g.fill(0, 0, W, H, BG);
        g.fill(0, 0, W, 1, BORDER_LIGHT);
        g.fill(0, 0, 1, H, BORDER_LIGHT);
        g.fill(0, H - 1, W, H, BORDER_DARK);
        g.fill(W - 1, 0, W, H, BORDER_DARK);

        // 标题栏
        g.fill(1, 1, W - 1, HEADER_H, BG_HEADER);
        g.fill(1, HEADER_H, W - 1, HEADER_H + 1, LINE);
        g.fill(7, 6, 9, 18, ACCENT);
        g.drawString(font, title, 13, 7, TEXT, false);

        drawSearchField(g);

        // 网格底（内凹一层，让槽位有层次）
        g.fill(GRID_X - 2, GRID_Y - 1, GRID_X + GRID_W + 2, GRID_Y + GRID_H + 2, 0xFF101018);

        // 底栏
        g.fill(1, FOOTER_Y - 1, W - 1, H - 1, BG_FOOTER);
        g.fill(1, FOOTER_Y - 1, W - 1, FOOTER_Y, LINE);
    }

    /** 搜索框：深色凹槽 + 放大镜 + 聚焦时绿色描边。EditBox 本身无边框，文字画在凹槽上。 */
    private void drawSearchField(GuiGraphics g) {
        int x = SEARCH_X, y = SEARCH_Y;
        g.fill(x, y, x + SEARCH_W, y + SEARCH_H, FIELD_BG);
        int border = search != null && search.isFocused() ? ACCENT : FIELD_BORDER;
        g.fill(x, y, x + SEARCH_W, y + 1, border);
        g.fill(x, y + SEARCH_H - 1, x + SEARCH_W, y + SEARCH_H, border);
        g.fill(x, y, x + 1, y + SEARCH_H, border);
        g.fill(x + SEARCH_W - 1, y, x + SEARCH_W, y + SEARCH_H, border);

        // 放大镜（4×4 空心方 + 斜柄）
        int ix = x + 4, iy = y + 5;
        g.fill(ix + 1, iy, ix + 4, iy + 1, MUTED);
        g.fill(ix + 1, iy + 3, ix + 4, iy + 4, MUTED);
        g.fill(ix, iy + 1, ix + 1, iy + 3, MUTED);
        g.fill(ix + 3, iy + 1, ix + 4, iy + 3, MUTED);
        g.fill(ix + 4, iy + 4, ix + 5, iy + 5, MUTED);

        if (search != null && search.getValue().isEmpty() && !search.isFocused()) {
            String hint = font.plainSubstrByWidth(
                    Component.translatable("screen.infinitestats.bag.search_hint").getString(),
                    SEARCH_W - 20);
            g.drawString(font, hint, SEARCH_X + 11, SEARCH_Y + 4, 0xFF6B7A90, false);
        }

        // 有内容时右侧显示 ×：点击清空并保持焦点
        if (search != null && !search.getValue().isEmpty()) {
            int[] b = clearButton();
            int color = inside(b, lastMouseX, lastMouseY) ? TEXT : MUTED;
            int cx = b[0] + 4, cy = b[1] + 4;
            for (int i = -3; i <= 3; i++) {
                g.fill(cx + i, cy + i, cx + i + 1, cy + i + 1, color);
                g.fill(cx + i, cy - i, cx + i + 1, cy - i + 1, color);
            }
        }
    }

    /** 单个槽位：16×16 深色凹槽，左上 1px 暗边，悬停时变亮。 */
    private static void drawSlot(GuiGraphics g, int x, int y, boolean hover) {
        int sx = x + 1, sy = y + 1;
        g.fill(sx, sy, sx + 16, sy + 16, hover ? SLOT_HOVER : SLOT_BG);
        g.fill(sx, sy, sx + 16, sy + 1, SLOT_EDGE);
        g.fill(sx, sy, sx + 1, sy + 16, SLOT_EDGE);
    }

    /** 悬停高亮铺在物品图标之上（抬高 z，避免被物品渲染批次盖住）。 */
    private static void drawSlotHighlight(GuiGraphics g, int x, int y) {
        int sx = x + 1, sy = y + 1;
        g.pose().pushPose();
        g.pose().translate(0, 0, 300);
        g.fill(sx, sy, sx + 16, sy + 16, 0x304ADE80);
        g.fill(sx, sy, sx + 16, sy + 1, ACCENT);
        g.fill(sx, sy + 15, sx + 16, sy + 16, ACCENT);
        g.fill(sx, sy, sx + 1, sy + 16, ACCENT);
        g.fill(sx + 15, sy, sx + 16, sy + 16, ACCENT);
        g.pose().popPose();
    }

    /** 滚动条：轨道铺满网格高度，6px 圆角滑块居中，拖拽时变绿。 */
    private void drawScrollbar(GuiGraphics g, int mouseX, int mouseY) {
        int maxScroll = maxScrollRow();
        int trackX = SCROLL_X + 3;
        int trackW = 6;
        g.fill(trackX, GRID_Y, trackX + trackW, GRID_Y + GRID_H, 0x40151520);

        int thumbH = Math.min(GRID_H, Math.max(18,
                (int) ((float) ROWS / (maxScroll + ROWS) * GRID_H)));
        int thumbY = GRID_Y + (GRID_H - thumbH) * scrollRow / Math.max(1, maxScroll);
        boolean hover = mouseX >= SCROLL_X - 2 && mouseX < SCROLL_X + SCROLL_W + 2
                && mouseY >= GRID_Y && mouseY < GRID_Y + GRID_H;
        int color = draggingScroll ? 0xB04ADE80 : (hover ? 0xB094A3B8 : 0x80555570);
        g.fill(trackX, thumbY, trackX + trackW, thumbY + thumbH, color);
    }

    /** 标题栏右侧的三个来源标签：选中态绿底深字，未选中深底灰字。 */
    private void drawSourceTabs(GuiGraphics g, int mouseX, int mouseY) {
        for (int i = 0; i < 3; i++) {
            int[] t = sourceTab(i);
            boolean active = i == 0
                    ? source == ItemBagProvider.SOURCE_BAG
                    : (i == 1 ? source == ItemBagProvider.SOURCE_NETWORK
                            : source == ItemBagProvider.SOURCE_FLUID);
            boolean hover = inside(t, mouseX, mouseY);
            roundedRect(g, t[0], t[1], t[2], t[3], 3,
                    active ? ACCENT : (hover ? BTN_BG_HOVER : BTN_BG));
            roundedBorder(g, t[0], t[1], t[2], t[3], 3,
                    active ? 0x40FFFFFF : BORDER_LIGHT);
            g.drawCenteredString(font,
                    Component.translatable(i == 0
                            ? "screen.infinitestats.bag.side_bag"
                            : (i == 1 ? "screen.infinitestats.bag.side_network"
                                    : "screen.infinitestats.bag.side_fluid")),
                    t[0] + t[2] / 2, t[1] + (t[3] - font.lineHeight) / 2 + 1,
                    active ? 0xFF122018 : MUTED);
        }
    }

    /** 分类标签行：横向 chips，选中绿底深字，未选中深底灰字。 */
    private void drawCategoryChips(GuiGraphics g, int mouseX, int mouseY) {
        int active = ItemSort.category(sortMode);
        for (int i = 0; i < ItemCategory.COUNT; i++) {
            int[] r = categoryChip(i);
            boolean selected = i == active;
            boolean hover = inside(r, mouseX, mouseY);
            roundedRect(g, r[0], r[1], r[2], r[3], 3,
                    selected ? ACCENT : (hover ? BTN_BG_HOVER : BTN_BG));
            roundedBorder(g, r[0], r[1], r[2], r[3], 3,
                    selected ? 0x40FFFFFF : BORDER_LIGHT);
            String label = font.plainSubstrByWidth(
                    Component.translatable(ItemCategory.labelKey(i)).getString(), CATEGORY_W - 2);
            g.drawCenteredString(font, label, r[0] + CATEGORY_W / 2,
                    r[1] + (CATEGORY_H - font.lineHeight) / 2 + 1,
                    selected ? 0xFF122018 : MUTED);
        }
    }

    /** 主排序 / 次排序两个按钮：按钮上直接写当前排序键与方向，不用点开才知道是啥。 */
    private void drawSortButtons(GuiGraphics g, int mouseX, int mouseY) {
        if (source == ItemBagProvider.SOURCE_FLUID) {
            // 液体页没有排序键：这两个位置改成「吸液」与「自吸：开/关」
            int[] r = sortButton();
            drawPill(g, r, Component.translatable("screen.infinitestats.bag.button.drain"),
                    false, inside(r, mouseX, mouseY));
            int[] suck = fluidSuckButton();
            boolean on = fluidAutoSuckEnabled();
            drawPill(g, suck, Component.translatable(on
                    ? "screen.infinitestats.bag.fluid_suck_on"
                    : "screen.infinitestats.bag.fluid_suck_off"), on, inside(suck, mouseX, mouseY));
            return;
        }
        drawSortButton(g, sortButton(), ItemSort.primary(sortMode), ItemSort.primaryDesc(sortMode),
                mouseX, mouseY, true);
        drawSortButton(g, subSortButton(), ItemSort.secondary(sortMode), ItemSort.secondaryDesc(sortMode),
                mouseX, mouseY, false);
    }

    private void drawSortButton(GuiGraphics g, int[] rect, int key, boolean desc,
                                int mouseX, int mouseY, boolean primary) {
        boolean hover = inside(rect, mouseX, mouseY);
        roundedRect(g, rect[0], rect[1], rect[2], rect[3], 3, hover ? BTN_BG_HOVER : BTN_BG);
        roundedBorder(g, rect[0], rect[1], rect[2], rect[3], 3, hover ? 0x60FFFFFF : BORDER_LIGHT);
        // 主排序按钮顶部加一条绿色标记，和次排序区分开
        if (primary) g.fill(rect[0] + 2, rect[1], rect[2] - 2, rect[1] + 2, ACCENT);

        String name = Component.translatable(ItemSort.labelKey(key)).getString();
        String arrow = key == ItemSort.KEY_NONE
                ? ""
                : Component.translatable(ItemSort.arrowKey(desc)).getString();
        String label = font.plainSubstrByWidth(name + arrow, rect[2] - 4);
        g.drawCenteredString(font, label, rect[0] + rect[2] / 2,
                rect[1] + (rect[3] - font.lineHeight) / 2 + 1,
                hover ? TEXT : MUTED);
    }

    /** 已解锁的随身工具（打开界面时算一次；背包界面本身不会改属性）。 */
    private PlayerStats clientStats() {
        if (minecraft == null || minecraft.player == null) return null;
        return minecraft.player.getCapability(PlayerStatsProvider.PLAYER_STATS).orElse(null);
    }

    /** 工具条格子的矩形（两列，自上而下逐行填充；坐标 = 面板局部坐标）。 */
    private int[] toolCellRect(int index) {
        int col = index % RAIL_COLS;
        int row = index / RAIL_COLS;
        return new int[]{RAIL_X + col * (RAIL_CELL_W + RAIL_GAP),
                RAIL_Y + row * (RAIL_CELL_H + RAIL_GAP),
                RAIL_CELL_W, RAIL_CELL_H};
    }

    /** 数量角标：右下角，78% 缩放右对齐，z 抬到图标之上。 */
    private void drawStackCount(GuiGraphics g, ItemStack stack, int x, int y) {
        if (stack.getCount() <= 1) return;
        String count = formatCount(stack.getCount());
        // 数量是 long，可能出现 "12.3M" 这类长串：先缩到 78% 再右对齐，
        // 否则文字会从槽位左边溢出去。z 抬高一层，避免被物品图标压住。
        g.pose().pushPose();
        g.pose().translate(x + 16, y + 10, 200);
        g.pose().scale(0.78f, 0.78f, 1f);
        g.drawString(font, count, -font.width(count), 0, 0xFFFFFFFF, true);
        g.pose().popPose();
    }

    /**
     * 下方常驻物品栏：原版容器那样 3×9 主背包 + 单独一行快捷栏。
     * <p>
     * 数据直接读客户端玩家（就是服务端同步下来的那份），捡东西立刻能看到，不用额外发包。
     */
    private void drawInventorySection(GuiGraphics g, int mouseX, int mouseY) {
        g.fill(INV_LEFT - 2, INV_TOP - 2, INV_LEFT + INV_COLS * CELL + 2, INV_TOP + INV_H + 2,
                0xFF101018);
        g.fill(8, INV_TITLE_Y - 5, W - 8, INV_TITLE_Y - 4, LINE);
        g.drawString(font, Component.translatable("screen.infinitestats.bag.inventory_title"),
                8, INV_TITLE_Y, MUTED, false);
        // 右侧一句手势提示：滑动是隐藏操作，不写出来没人会想到
        Component hint = Component.translatable("screen.infinitestats.bag.swipe_hint");
        g.drawString(font, hint, W - 8 - font.width(hint), INV_TITLE_Y, 0xFF64748B, false);

        for (int i = 0; i < 36; i++) {
            int[] r = invSlotRect(i);
            ItemStack stack = invStack(i);
            boolean hover = !stack.isEmpty() && inside(r[0], r[1], r[2], r[3], mouseX, mouseY);
            drawSlot(g, r[0], r[1], hover);
            if (stack.isEmpty()) continue;
            g.renderItem(stack, r[0] + 1, r[1] + 1);
            drawStackCount(g, stack, r[0], r[1]);
            if (hover || (swipeDeposit && swipeSlotIds.contains(i))) drawSlotHighlight(g, r[0], r[1]);
        }
    }

    /** 显示槽位 → Inventory 下标：上三行是主背包 9..35，最后一行是快捷栏 0..8。 */
    @SuppressWarnings("unused")
    private static int invIndexOf(int displaySlot) {
        return displaySlot < 27 ? displaySlot + 9 : displaySlot - 27;
    }

    private static int[] invSlotRect(int displaySlot) {
        int col = displaySlot % INV_COLS;
        int row = displaySlot / INV_COLS;
        int x = INV_LEFT + col * CELL;
        int y = INV_TOP + row * CELL + (row >= 3 ? INV_GAP : 0);
        return new int[]{x, y, CELL, CELL};
    }

    /** 槽位内容取的是菜单里的同步副本 —— 手持、拖拽中的状态和原版完全一致。 */
    private ItemStack invStack(int displaySlot) {
        if (menu == null || displaySlot < 0 || displaySlot >= menu.slots.size()) return ItemStack.EMPTY;
        return menu.slots.get(displaySlot).getItem();
    }

    private int invSlotAt(int mx, int my) {
        for (int i = 0; i < 36; i++) {
            int[] r = invSlotRect(i);
            if (inside(r[0], r[1], r[2], r[3], mx, my)) return i;
        }
        return -1;
    }

    // ===== 原版槽位点击（全部转发给 AbstractContainerMenu） =====

    /** {@code AbstractContainerMenu.getQuickcraftMask}：低 2 位是阶段，高位是左/右键类型。 */
    private static int quickMask(int header, int type) {
        return header & 3 | type << 2;
    }

    private void sendSlotClick(int slotId, int button, net.minecraft.world.inventory.ClickType type) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.gameMode == null || mc.player == null || menu == null) return;
        mc.gameMode.handleInventoryMouseClick(menu.containerId, slotId, button, type, mc.player);
    }

    /** 物品栏格子被按下：拾取 / 分堆 / Shift 整组 / 开始拖动分配 / 双击收集。 */
    private void clickInventorySlot(int index, int button) {
        if (button != 0 && button != 1) return;
        net.minecraft.world.inventory.ClickType type = net.minecraft.world.inventory.ClickType.PICKUP;
        if (Screen.hasShiftDown() && button == 0) {
            type = net.minecraft.world.inventory.ClickType.QUICK_MOVE;
        }

        long now = System.currentTimeMillis();
        boolean doubleClick = button == 0 && index == lastSlotClicked && now - lastSlotClickAt < 250L
                && menu != null && !menu.getCarried().isEmpty();
        lastSlotClicked = index;
        lastSlotClickAt = now;

        if (doubleClick) {
            // 双击：把同类物品一次性收过来
            sendSlotClick(index, button, net.minecraft.world.inventory.ClickType.PICKUP_ALL);
            return;
        }

        if (type == net.minecraft.world.inventory.ClickType.PICKUP && menu != null
                && !menu.getCarried().isEmpty()) {
            // 手上有东西：原版的「按住拖动分配」——左键均分、右键每格 1 个
            draggingSlots = true;
            dragType = button == 0 ? 0 : 1;
            dragSlots.clear();
            sendSlotClick(-999, quickMask(0, dragType), net.minecraft.world.inventory.ClickType.QUICK_CRAFT);
            addDragSlot(index);
            return;
        }

        sendSlotClick(index, button, type);
    }

    private void addDragSlot(int index) {
        if (!draggingSlots || !dragSlots.add(index)) return;
        sendSlotClick(index, quickMask(1, dragType), net.minecraft.world.inventory.ClickType.QUICK_CRAFT);
    }

    private void endDrag() {
        if (!draggingSlots) return;
        draggingSlots = false;
        dragSlots.clear();
        sendSlotClick(-999, quickMask(2, dragType), net.minecraft.world.inventory.ClickType.QUICK_CRAFT);
    }

    /** 网格右侧的随身工具条：两列图标，未解锁的也显示（带小锁），左键解锁 / 打开，右键退还。 */
    private void drawToolRail(GuiGraphics g, int mouseX, int mouseY) {
        PlayerStats stats = clientStats();
        for (int i = 0; i < BagTools.IDS.size(); i++) {
            String id = BagTools.IDS.get(i);
            int[] r = toolCellRect(i);
            boolean hover = inside(r, mouseX, mouseY);
            boolean unlocked = BagTools.unlocked(stats, id);

            roundedRect(g, r[0], r[1], r[2], r[3], 3, hover ? BTN_BG_HOVER : BTN_BG);
            roundedBorder(g, r[0], r[1], r[2], r[3], 3, unlocked ? 0x604ADE80 : BORDER_LIGHT);

            ItemStack icon = BagTools.icon(id);
            if (!icon.isEmpty()) g.renderItem(icon, r[0] + 2, r[1] + 2);
            if (unlocked) {
                // 左侧绿条：表示这是可用的随身站点
                g.fill(r[0] + 1, r[1] + 2, r[0] + 2, r[1] + r[3] - 2, ACCENT);
            } else {
                // 未解锁：压暗图标并盖一个小锁，一眼能看出「还不能用」
                g.fill(r[0] + 1, r[1] + 1, r[0] + r[2] - 1, r[1] + r[3] - 1, 0xA0101018);
                drawLockIcon(g, r[0] + r[2] - 8, r[1] + r[3] - 8);
            }

            if (!hover) continue;
            List<String> lines = new java.util.ArrayList<>();
            lines.add(Component.translatable("stat.infinitestats." + id).getString());
            if (unlocked) {
                lines.add("§7" + Component.translatable(
                        "screen.infinitestats.bag.tool.left_open").getString());
            } else {
                lines.add("§e" + Component.translatable(
                        "screen.infinitestats.bag.tool.left_unlock",
                        BagTools.unlockCost(stats, id)).getString());
            }
            lines.add("§7" + Component.translatable(
                    "screen.infinitestats.bag.tool.right_refund").getString());
            queueTooltip(g, mouseX, mouseY, lines, EditorUi.INFO);
        }
    }

    /** 小锁图标（7×6 像素，几何绘制，不依赖贴图）。 */
    private void drawLockIcon(GuiGraphics g, int x, int y) {
        int c = 0xFFE2E8F0;
        g.fill(x + 1, y, x + 5, y + 1, c);
        g.fill(x, y + 1, x + 1, y + 4, c);
        g.fill(x + 5, y + 1, x + 6, y + 4, c);
        g.fill(x, y + 3, x + 6, y + 6, c);
    }

    /** 搜索行的图标按钮：全部存入（向下箭头 + 底槽）。 */
    private void drawToolButton(GuiGraphics g, int[] rect, int icon, boolean hover) {
        int x = rect[0], y = rect[1], w = rect[2], h = rect[3];
        roundedRect(g, x, y, w, h, 3, hover ? BTN_BG_HOVER : BTN_BG);
        roundedBorder(g, x, y, w, h, 3, hover ? 0x60FFFFFF : BORDER_LIGHT);

        int color = hover ? ACCENT : MUTED;
        int cx = x + w / 2, cy = y + h / 2;
        g.fill(cx - 1, cy - 5, cx + 1, cy + 1, color);
        g.fill(cx - 3, cy, cx + 3, cy + 1, color);
        g.fill(cx - 2, cy + 1, cx + 2, cy + 2, color);
        g.fill(cx - 1, cy + 2, cx + 1, cy + 3, color);
        g.fill(cx - 5, cy + 5, cx + 5, cy + 6, color);
    }

    /** 底栏：左侧统计（按面板宽度截断），右侧主色「完成」。 */
    private void drawFooter(GuiGraphics g, boolean network, int mouseX, int mouseY) {
        if (source == ItemBagProvider.SOURCE_FLUID) {
            int totalKinds = ClientFluidBag.fluids().size();
            long totalMb = ClientFluidBag.totalAmount();
            Component stats = Component.translatable("screen.infinitestats.bag.fluid_stats",
                    filteredFluids.size(), totalKinds, formatCount(totalMb));
            g.drawString(font, font.plainSubstrByWidth(stats.getString(), DONE_X - 16),
                    8, FOOTER_Y + 8, MUTED, false);
            int[] done = doneButton();
            drawPill(g, done, Component.translatable("gui.done"), true,
                    inside(done, mouseX, mouseY));
            return;
        }
        int totalKinds = ClientItemBag.items(source).size();
        long totalItems = countItems();
        Component stats = network && ClientItemBag.networkTotalKinds() > totalKinds
                ? Component.translatable("screen.infinitestats.bag.stats_truncated",
                        filtered.size(), ClientItemBag.networkTotalKinds(), totalItems, totalKinds)
                : Component.translatable("screen.infinitestats.bag.stats",
                        filtered.size(), totalKinds, totalItems);
        g.drawString(font, font.plainSubstrByWidth(stats.getString(), NET_X - 16),
                8, FOOTER_Y + 8, MUTED, false);

        int[] net = networkStoreButton();
        boolean netHover = inside(net, mouseX, mouseY);
        drawPill(g, net, Component.translatable("screen.infinitestats.bag.button.network"),
                false, netHover);
        if (netHover) {
            queueTooltip(g, mouseX, mouseY,
                    List.of(Component.translatable("screen.infinitestats.bag.tip.network").getString()),
                    EditorUi.INFO);
        }

        int[] done = doneButton();
        drawPill(g, done, Component.translatable("gui.done"), true,
                inside(done, mouseX, mouseY));
    }

    /**
     * 圆角按钮：主按钮（完成）绿底白字，次按钮深色底浅字。
     * 半径固定 4px，用三条填充近似圆角（角落留空，透出面板底色）。
     */
    private void drawPill(GuiGraphics g, int[] rect, Component label, boolean primary, boolean hover) {
        int x = rect[0], y = rect[1], w = rect[2], h = rect[3];
        int face = primary
                ? (hover ? 0xFF3A9A70 : BTN_BG_PRIMARY)
                : (hover ? BTN_BG_HOVER : BTN_BG);
        roundedRect(g, x, y, w, h, 4, face);
        roundedBorder(g, x, y, w, h, 4, primary ? 0x40FFFFFF : BORDER_LIGHT);
        g.drawCenteredString(font, label, x + w / 2, y + (h - font.lineHeight) / 2 + 1,
                primary ? 0xFFFFFFFF : TEXT);
    }

    private static void roundedRect(GuiGraphics g, int x, int y, int w, int h, int r, int color) {
        g.fill(x + r, y, x + w - r, y + h, color);
        g.fill(x, y + r, x + r, y + h - r, color);
        g.fill(x + w - r, y + r, x + w, y + h - r, color);
    }

    private static void roundedBorder(GuiGraphics g, int x, int y, int w, int h, int r, int color) {
        g.fill(x + r, y, x + w - r, y + 1, color);
        g.fill(x + r, y + h - 1, x + w - r, y + h, color);
        g.fill(x, y + r, x + 1, y + h - r, color);
        g.fill(x + w - 1, y + r, x + w, y + h - r, color);
    }

    private static boolean inside(int[] rect, int mx, int my) {
        return inside(rect[0], rect[1], rect[2], rect[3], mx, my);
    }

    /**
     * 大数量用 K / M / B 后缀。尽量控制在 4 个字符内（槽位只有 16px 宽）：
     * 万以下直接用原数字（最多 4 位），十万级四舍五入到整数 K，百万以上同理。
     * <p>
     * 结果缓存：一帧要画 63 个格子，{@code String.format} 每次都分配一堆临时对象，
     * 长列表滚动时这部分是实打实的帧时间。
     */
    private static String formatCount(long count) {
        if (count < 10_000L) return Long.toString(count);
        String cached = COUNT_TEXT.get(count);
        if (cached != null) return cached;

        String text;
        if (count >= 1_000_000_000L) {
            text = shortUnit(count / 1_000_000_000.0D, "B");
        } else if (count >= 1_000_000L) {
            text = shortUnit(count / 1_000_000.0D, "M");
        } else {
            long k = Math.round(count / 1_000.0D);
            text = k >= 1000 ? shortUnit(count / 1_000_000.0D, "M") : k + "K";
        }
        if (COUNT_TEXT.size() > 512) COUNT_TEXT.clear();
        COUNT_TEXT.put(count, text);
        return text;
    }

    /** 10 以下保留一位小数（1.2M），再大就取整（12M），避免文字过长。 */
    private static String shortUnit(double value, String unit) {
        return (value < 10 ? String.format(Locale.ROOT, "%.1f", value)
                : Long.toString(Math.round(value))) + unit;
    }

    /**
     * 关界面时把 JEI 的物品列表过滤清掉。
     * <p>
     * 不清的话玩家搜过的词会一直留在 JEI 里 —— 下次打开别的容器界面，物品列表还是只剩
     * 上次搜出来的那几样，看着像 JEI 坏了。{@link #removed()} 也会调一次（双保险，幂等）。
     */
    @Override
    public void removed() {
        super.removed();
        lastJeiQuery = null;
        JeiBridge.syncFilter("");
    }

    @Override
    public void onClose() {
        JeiBridge.syncFilter("");
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && menu != null) {
            // 关菜单：先让客户端把「手上拿着的那摞」还回背包（原版 AbstractContainerScreen 也这么做），
            // 再把 containerMenu 换回默认背包菜单 —— 否则服务端的关闭回包会 setScreen(null)，
            // 把要返回的上一级界面冲掉。
            mc.player.closeContainer();
            menu.removed(mc.player);
            mc.player.containerMenu = mc.player.inventoryMenu;
        }
        if (parent != null && minecraft != null) {
            minecraft.setScreen(parent);
            return;
        }
        super.onClose();
    }

    @Override
    public boolean isPauseScreen() {
        return true;
    }
}
