package com.infinitestats.client.screen;

import com.infinitestats.bag.ItemBagProvider;
import com.infinitestats.menu.ItemBagMenu;
import com.infinitestats.network.NetworkHandler;
import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.PlayerStatsProvider;
import com.infinitestats.itemedit.ItemCategory;
import com.infinitestats.itemedit.ItemSearch;
import com.infinitestats.itemedit.ItemSort;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.MenuAccess;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import com.infinitestats.client.ui.BagTools;
import com.infinitestats.client.ClientSettings;
import com.infinitestats.client.ui.EditorUi;
import com.infinitestats.client.ClientItemBag;
import com.infinitestats.network.packet.bag.ItemBagActionPacket;
import com.infinitestats.network.packet.bag.OpenBagPacket;

/**
 * 「无尽背包 + 随身站点」的合并界面。
 * <p>
 * 在背包右侧工具条里点一个已解锁的工具时，不是跳到那个界面，而是把它的原有界面
 * <b>嵌进背包窗口</b>：左边仍是无尽背包（网格 / 搜索 / 工具条），右边是那个工具自己的
 * 槽位与按钮。整个过程中不需要重写任何一个工具的界面 —— 我们只是代为持有它、
 * 把它画在指定位置，并把鼠标 / 键盘事件换算后转发过去。
 *
 * <h2>为什么能这样嵌</h2>
 * 原版一个界面只能挂一个容器菜单。点工具时服务端会正常打开那个工具的菜单
 * （右侧那些槽位的点击、Shift 移动、拖拽分配全部由原版菜单执行），
 * 这个界面只负责「多画一层背包外壳」并把落在右侧区域的事件转发给子界面。
 *
 * <h2>关闭</h2>
 * Esc / E / 底部「返回背包」都会重新打开无尽背包；从工具切到工具则直接换页，不经过背包。
 */
public final class BagStationScreen extends PanelScreen implements MenuAccess<AbstractContainerMenu> {

    // ===== 布局（面板局部坐标） =====
    private static final int GRID_COLS = 10;
    private static final int GRID_ROWS = 7;
    private static final int CELL = 18;
    private static final int GRID_X = 8;
    /** 网格上沿：上面留出「分类标签」一行（和背包界面同一套控件）。 */
    private static final int GRID_Y = 68;
    private static final int GRID_W = GRID_COLS * CELL;
    private static final int GRID_H = GRID_ROWS * CELL;
    private static final int SCROLL_X = 190;
    private static final int SCROLL_W = 10;

    private static final int RAIL_X = 202;
    private static final int RAIL_Y = 68;
    private static final int RAIL_W = 44;
    private static final int RAIL_COLS = 2;
    private static final int RAIL_GAP = 1;
    private static final int RAIL_CELL_W = (RAIL_W - RAIL_GAP) / RAIL_COLS;
    private static final int RAIL_CELL_H = 20;

    private static final int SEARCH_X = 8;
    private static final int SEARCH_Y = 26;
    /** 搜索框只占左半边，右边三个按钮（主排序 / 次排序 / 存入）与背包界面一致。 */
    private static final int SEARCH_W = 132;
    private static final int SEARCH_H = 14;

    // ===== 顶部工具行 / 分类标签（与 ItemBagScreen 对齐） =====
    private static final int TOOL_Y = 27;
    private static final int TOOL_H = 17;
    private static final int TOOL_W = 36;
    private static final int SORT_X = SEARCH_X + SEARCH_W + 4;
    private static final int SUBSORT_X = SORT_X + TOOL_W + 4;
    private static final int DEPOSIT_X = SUBSORT_X + TOOL_W + 4;

    private static final int TAB_W = 36;
    private static final int TAB_H = 16;
    private static final int TAB_GAP = 2;
    private static final int TAB_Y = 4;

    private static final int CATEGORY_X = 8;
    private static final int CATEGORY_Y = 48;
    private static final int CATEGORY_W = 30;
    private static final int CATEGORY_H = 14;
    private static final int CATEGORY_GAP = 2;

    /** 标题栏「属性」按钮：紧跟标题后面，宽度固定。 */
    private static final int STATS_W = 30;
    /** 标题栏「补料」开关：跟在「属性」后面。 */
    private static final int REFILL_W = 36;

    /** 右侧子界面区域：留够 320×280，所有随身界面（最大 300×222 / 248×266）都放得下。 */
    private static final int CHILD_X = 262;
    private static final int CHILD_Y = 28;
    private static final int CHILD_W = 320;
    private static final int CHILD_H = 280;

    private static final int W = CHILD_X + CHILD_W + 8;
    private static final int H = 344;
    /** 来源标签靠「背包列」右边缘对齐，不压到右侧子界面上。 */
    private static final int TAB_X = CHILD_X - 8 - TAB_W * 2 - TAB_GAP;

    private static final int BACK_W = 74;
    private static final int BACK_H = 18;
    private static final int BACK_X = W - 8 - BACK_W;
    private static final int BACK_Y = H - 26;
    /** 底栏「存入网络」按钮：贴在返回背包左边，与背包界面同一套功能。 */
    private static final int NET_W = 56;

    // ===== 配色（与 ItemBagScreen 同源） =====
    private static final int BG = 0xF01A1A2E;
    @SuppressWarnings("unused")
    private static final int BG_HEADER = 0xFF1E293B;
    private static final int LINE = 0xFF2E3A52;
    private static final int ACCENT = 0xFF4ADE80;
    private static final int TEXT = 0xFFE2E8F0;
    private static final int MUTED = 0xFF94A3B8;
    private static final int SLOT_BG = 0xFF232338;
    private static final int SLOT_HOVER = 0xFF30304C;
    private static final int FIELD_BG = 0xFF101018;
    private static final int FIELD_BORDER = 0xFF2E2E48;
    private static final int BORDER_LIGHT = 0x30FFFFFF;
    private static final int BTN_BG = 0xFF2A2A40;
    private static final int BTN_BG_HOVER = 0xFF3A3A58;
    private static final int BTN_BG_PRIMARY = 0xFF2E7D5B;

    /** 待嵌入的工具 id：由工具条点击写入，开屏事件读取后清空。 */
    private static String pendingTool;
    private static long pendingAt;

    /** 记录「点了工具，下一个开出来的容器界面要套上背包外壳」。 */
    public static void setPendingTool(String toolId) {
        pendingTool = toolId;
        pendingAt = System.currentTimeMillis();
    }

    /**
     * 开屏事件调用：需要内嵌则返回新的合并界面，否则返回 null（保持原界面）。
     * <p>
     * 3 秒超时兜底：服务端拒绝打开时不会留下一个一直等着的标记，
     * 把之后无关的容器界面误套成背包页面。
     */
    public static Screen wrapOpening(Screen original) {
        if (pendingTool == null) return null;
        if (System.currentTimeMillis() - pendingAt > 3000L) {
            pendingTool = null;
            return null;
        }
        if (!(original instanceof AbstractContainerScreen<?> container)) return null;
        if (original instanceof BagStationScreen) return null;
        // 背包 / 创造物品栏不是随身站点，别因为几秒内的误触把外壳套到它们身上
        if (original instanceof net.minecraft.client.gui.screens.inventory.InventoryScreen) return null;
        if (original instanceof net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen) return null;
        String id = pendingTool;
        pendingTool = null;
        return new BagStationScreen(container, id);
    }

    private final AbstractContainerScreen<?> child;
    private final AbstractContainerMenu menu;
    private final String toolId;

    private EditBox search;
    private byte source = ItemBagProvider.SOURCE_BAG;
    private int scrollRow;
    private int sortMode = ClientSettings.bagSortMode;
    private List<ItemStack> filtered = List.of();
    private long builtVersion = -1;
    private String builtQuery = "";
    private int builtSort = -1;
    private byte builtSource = -1;
    private long lastWithdrawAt;

    /** 底栏合计件数按来源版本号缓存，避免每帧遍历整张表。 */
    private long countedTotal;
    private long countedVersion = -1;
    private byte countedSource = -1;

    /** 鼠标是否按在右侧子界面上（松手 / 拖动只在这之后才转发）。 */
    private boolean childPressed;
    /** 已经发过「回背包」请求，避免重复发包（收到新界面前按 Esc 连点）。 */
    private boolean closingToBag;
    private long closingAt;

    BagStationScreen(AbstractContainerScreen<?> child, String toolId) {
        super(Component.translatable("screen.infinitestats.station.title",
                Component.translatable("stat.infinitestats." + toolId)));
        this.child = child;
        this.menu = child.getMenu();
        this.toolId = toolId;
    }

    @Override
    public AbstractContainerMenu getMenu() {
        return menu;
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
    public boolean isPauseScreen() {
        // 与各随身界面一致：世界继续跑，熔炉 / 酿造这些后台进程不会被冻住
        return false;
    }

    @Override
    protected boolean allowPanelDrag() {
        // 右键要留给右侧槽位的分堆 / 逐格放置
        return false;
    }

    @Override
    protected void init() {
        super.init();

        // 子界面在自己的坐标系里完成布局；我们只给它一块固定大小的区域，
        // 之后整体平移到右侧。leftPos / topPos 由它自己按这块区域居中算好。
        child.init(minecraft, CHILD_W, CHILD_H);

        search = new EditBox(font, SEARCH_X + 6, SEARCH_Y + 2, SEARCH_W - 12, 10,
                Component.translatable("screen.infinitestats.bag.search"));
        search.setBordered(false);
        search.setMaxLength(64);
        search.setTextColor(0xFFE2E8F0);
        search.setTextColorUneditable(0xFF7A8699);
        search.setResponder(value -> builtVersion = -1);
        addRenderableWidget(search);

        // 背包内容由服务端同步，进来时主动要一次，免得看到上一份旧数据
        NetworkHandler.CHANNEL.sendToServer(ItemBagActionPacket.request());
    }

    // ======================== 数据 ========================

    private PlayerStats clientStats() {
        if (minecraft == null || minecraft.player == null) return null;
        return minecraft.player.getCapability(PlayerStatsProvider.PLAYER_STATS).orElse(null);
    }

    private void rebuildIfNeeded() {
        String query = search == null ? "" : search.getValue().trim();
        int sort = ClientSettings.bagSortMode;
        long version = ClientItemBag.version(source);
        if (version == builtVersion && query.equals(builtQuery)
                && sort == builtSort && source == builtSource) {
            return;
        }
        builtVersion = version;
        builtQuery = query;
        builtSort = sort;
        builtSource = source;

        List<ItemStack> next = new ArrayList<>();
        int category = ItemSort.category(sort);
        for (ItemStack stack : ClientItemBag.items(source)) {
            if (stack.isEmpty()) continue;
            if (!ItemCategory.matches(stack, category)) continue;
            if (!query.isEmpty() && !ItemSearch.matches(stack, query)) continue;
            next.add(stack);
        }
        next.sort(ItemSort.comparator(sort, ClientItemBag.timeSource(source)));
        filtered = next;

        int maxScroll = maxScrollRow();
        if (scrollRow > maxScroll) scrollRow = maxScroll;
    }

    private int maxScrollRow() {
        return Math.max(0, (filtered.size() + GRID_COLS - 1) / GRID_COLS - GRID_ROWS);
    }

    private int[] toolCellRect(int index) {
        int col = index % RAIL_COLS;
        int row = index / RAIL_COLS;
        return new int[]{RAIL_X + col * (RAIL_CELL_W + RAIL_GAP),
                RAIL_Y + row * (RAIL_CELL_H + RAIL_GAP),
                RAIL_CELL_W, RAIL_CELL_H};
    }

    private ItemStack stackAt(int mx, int my) {
        if (!inside(GRID_X, GRID_Y, GRID_W, GRID_H, mx, my)) return ItemStack.EMPTY;
        int col = (mx - GRID_X) / CELL;
        int row = (my - GRID_Y) / CELL;
        int index = (scrollRow + row) * GRID_COLS + col;
        return index >= 0 && index < filtered.size() ? filtered.get(index) : ItemStack.EMPTY;
    }

    private void withdraw(ItemStack stack, int amount) {
        long now = System.currentTimeMillis();
        if (now - lastWithdrawAt < 60) return;
        lastWithdrawAt = now;
        playClick();
        NetworkHandler.CHANNEL.sendToServer(new ItemBagActionPacket(
                ItemBagActionPacket.WITHDRAW, stack, amount));
    }

    private void depositCarried() {
        NetworkHandler.CHANNEL.sendToServer(new ItemBagActionPacket(
                ItemBagActionPacket.DEPOSIT_CARRIED, ItemStack.EMPTY, 0));
    }

    /** 光标上已经拿着同种物品：继续拿，把光标这一摞补满（原版容器的手感）。 */
    private void withdrawToCursor(ItemStack stack) {
        long now = System.currentTimeMillis();
        if (now - lastWithdrawAt < 60) return;
        lastWithdrawAt = now;
        playClick();
        NetworkHandler.CHANNEL.sendToServer(new ItemBagActionPacket(
                ItemBagActionPacket.WITHDRAW_CURSOR, stack, 1));
    }

    private boolean carrying() {
        return menu != null && !menu.getCarried().isEmpty();
    }

    private void playClick() {
        if (minecraft != null) {
            minecraft.getSoundManager().play(
                    net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(
                            net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK, 1.0F));
        }
    }

    private static boolean inside(int x, int y, int w, int h, int mx, int my) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    private static boolean inside(int[] r, int mx, int my) {
        return inside(r[0], r[1], r[2], r[3], mx, my);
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

    private void closeToBag() {
        if (closingToBag) return;
        closingToBag = true;
        closingAt = System.currentTimeMillis();
        NetworkHandler.CHANNEL.sendToServer(
                new OpenBagPacket(ItemBagMenu.PARENT_NONE));
    }

    // ======================== 输入 ========================

    @Override
    protected boolean onPanelClick(int mouseX, int mouseY, int button) {
        // 面板外：原版手感，拿着东西点空处 = 丢出去（右侧槽位区域除外）
        if (!inside(0, 0, W, H, mouseX, mouseY)) {
            if (carrying()) {
                dropCarried();
                return true;
            }
            return false;
        }

        // 右侧子界面：换算成它自己的坐标后原样转发
        if (inside(CHILD_X, CHILD_Y, CHILD_W, CHILD_H, mouseX, mouseY)) {
            childPressed = true;
            return child.mouseClicked(mouseX - CHILD_X, mouseY - CHILD_Y, button);
        }

        // 工具条：左键切页 / 解锁，右键关闭并退还
        for (int i = 0; i < BagTools.IDS.size(); i++) {
            int[] r = toolCellRect(i);
            if (!inside(r[0], r[1], r[2], r[3], mouseX, mouseY)) continue;
            String id = BagTools.IDS.get(i);
            PlayerStats stats = clientStats();
            if (button == 1) {
                BagTools.refund(stats, id);
                if (id.equals(toolId)) closeToBag();
            } else if (button == 0) {
                if (id.equals(toolId)) {
                    closeToBag();
                } else if (BagTools.unlocked(stats, id)) {
                    BagTools.open(id);
                } else {
                    BagTools.requestUnlock(stats, id);
                }
            }
            playClick();
            return true;
        }

        // 返回背包
        if (inside(BACK_X, BACK_Y, BACK_W, BACK_H, mouseX, mouseY)) {
            playClick();
            closeToBag();
            return true;
        }

        // 顶部控件：来源标签 / 分类 / 排序 / 存入，与无尽背包同一套
        if (inside(statsButton(), mouseX, mouseY)) {
            playClick();
            if (minecraft != null) minecraft.setScreen(new StatsScreen());
            return true;
        }
        if (inside(refillButton(), mouseX, mouseY)) {
            playClick();
            NetworkHandler.CHANNEL.sendToServer(new ItemBagActionPacket(
                    ItemBagActionPacket.TOGGLE_GRID_REFILL, ItemStack.EMPTY, 0));
            return true;
        }
        for (int i = 0; i < 2; i++) {
            if (inside(sourceTab(i), mouseX, mouseY)) {
                playClick();
                setSource(i == 0 ? ItemBagProvider.SOURCE_BAG : ItemBagProvider.SOURCE_NETWORK);
                return true;
            }
        }
        for (int i = 0; i < ItemCategory.COUNT; i++) {
            if (inside(categoryChip(i), mouseX, mouseY)) {
                playClick();
                setCategory(i);
                return true;
            }
        }
        if (inside(sortButton(), mouseX, mouseY)) {
            playClick();
            cyclePrimarySort(Screen.hasShiftDown());
            return true;
        }
        if (inside(subSortButton(), mouseX, mouseY)) {
            playClick();
            cycleSecondarySort(Screen.hasShiftDown());
            return true;
        }
        if (inside(depositButton(), mouseX, mouseY)) {
            playClick();
            NetworkHandler.CHANNEL.sendToServer(new ItemBagActionPacket(
                    ItemBagActionPacket.DEPOSIT_ALL, ItemStack.EMPTY, 0));
            return true;
        }
        if (inside(networkStoreButton(), mouseX, mouseY)) {
            playClick();
            NetworkHandler.CHANNEL.sendToServer(new ItemBagActionPacket(
                    ItemBagActionPacket.DEPOSIT_NETWORK, ItemStack.EMPTY, 0));
            return true;
        }

        // 背包网格：左键取 1 / Shift 64 / Ctrl 全部。
        // 手上拿着东西时：同种物品 → 继续拿（把这摞补满，和原版一致）；别的物品或空格子 → 整摞存进背包
        if (inside(GRID_X, GRID_Y, GRID_W, GRID_H, mouseX, mouseY)) {
            ItemStack hovered = stackAt(mouseX, mouseY);
            int amount = Screen.hasControlDown() ? Integer.MAX_VALUE
                    : (Screen.hasShiftDown() ? 64 : 1);
            if (carrying()) {
                if (!hovered.isEmpty()
                        && ItemStack.isSameItemSameTags(menu.getCarried(), hovered)) {
                    if (Screen.hasShiftDown() || Screen.hasControlDown()) {
                        withdraw(hovered, amount);
                    } else {
                        withdrawToCursor(hovered);
                    }
                } else {
                    // 空格子也算「放进背包」：背包里没有这件东西时照样能存回去
                    depositCarried();
                }
                return true;
            }
            if (hovered.isEmpty()) return true;
            withdraw(hovered, amount);
            return true;
        }

        // 搜索框右侧清空按钮：清空后保持焦点，方便继续输入
        if (search != null && !search.getValue().isEmpty()
                && inside(clearButton(), mouseX, mouseY)) {
            playClick();
            search.setValue("");
            search.setFocused(true);
            return true;
        }

        // 搜索框交给基类的焦点处理
        if (inside(SEARCH_X, SEARCH_Y, SEARCH_W, SEARCH_H, mouseX, mouseY)) return false;

        // 滚动条
        if (inside(SCROLL_X, GRID_Y, SCROLL_W, GRID_H, mouseX, mouseY) && maxScrollRow() > 0) {
            scrollRow = EditorUi.scrollFromMouseY(mouseY, GRID_Y, GRID_H, maxScrollRow(), GRID_ROWS);
            return true;
        }
        return false;
    }

    @Override
    protected boolean onPanelDrag(int mouseX, int mouseY, int button, int dragX, int dragY) {
        if (childPressed) {
            return child.mouseDragged(mouseX - CHILD_X, mouseY - CHILD_Y,
                    button, dragX, dragY);
        }
        return false;
    }

    @Override
    protected boolean onPanelRelease(int mouseX, int mouseY, int button) {
        if (childPressed) {
            childPressed = false;
            return child.mouseReleased(mouseX - CHILD_X, mouseY - CHILD_Y, button);
        }
        return false;
    }

    @Override
    protected boolean onPanelScroll(int mouseX, int mouseY, double delta) {
        if (inside(CHILD_X, CHILD_Y, CHILD_W, CHILD_H, mouseX, mouseY)) {
            return child.mouseScrolled(mouseX - CHILD_X, mouseY - CHILD_Y, delta);
        }
        if (delta == 0 || maxScrollRow() <= 0) return false;
        if (!inside(GRID_X, GRID_Y, GRID_W, GRID_H, mouseX, mouseY)
                && !inside(SCROLL_X, GRID_Y, SCROLL_W, GRID_H, mouseX, mouseY)) return false;
        scrollRow = Mth.clamp(scrollRow + (delta > 0 ? -1 : 1), 0, maxScrollRow());
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            closeToBag();
            return true;
        }
        // E（物品栏键）在容器界面里默认是关界面：改成「回背包」，不打断操作流
        if (minecraft != null && minecraft.options != null
                && minecraft.options.keyInventory.matches(keyCode, scanCode)) {
            closeToBag();
            return true;
        }
        if (child.getFocused() != null && child.keyPressed(keyCode, scanCode, modifiers)) {
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char codePoint, int modifiers) {
        if (child.getFocused() != null && child.charTyped(codePoint, modifiers)) {
            return true;
        }
        return super.charTyped(codePoint, modifiers);
    }

    private void dropCarried() {
        if (minecraft == null || minecraft.player == null) return;
        minecraft.player.drop(false);
    }

    // ======================== 生命周期 ========================

    @Override
    public void tick() {
        super.tick();
        // 子界面的容器 tick（熔炉进度、按钮可用态）必须继续跑
        child.tick();
        rebuildIfNeeded();

        // 服务端没答应回背包（比如背包没解锁）时别把 Esc 永久锁死
        if (closingToBag && System.currentTimeMillis() - closingAt > 2000L) {
            closingToBag = false;
        }
    }

    @Override
    public void removed() {
        child.removed();
        super.removed();
    }

    @Override
    public void onClose() {
        closeToBag();
    }

    // ======================== 渲染 ========================

    @Override
    protected void renderPanel(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        rebuildIfNeeded();

        roundedRect(g, 0, 0, W, H, 5, BG);
        g.fill(0, 24, W, 25, LINE);
        g.fill(0, 25, W, H, 0x00FFFFFF);
        g.drawString(font, font.plainSubstrByWidth(title.getString(), titleRoom()), 10, 7, ACCENT, false);

        // 搜索框底
        roundedRect(g, SEARCH_X, SEARCH_Y, SEARCH_W, SEARCH_H, 3, FIELD_BG);
        roundedBorder(g, SEARCH_X, SEARCH_Y, SEARCH_W, SEARCH_H, 3, FIELD_BORDER);
        if (search != null && search.getValue().isEmpty() && !search.isFocused()) {
            g.drawString(font, Component.translatable("screen.infinitestats.bag.search"),
                    SEARCH_X + 6, SEARCH_Y + 3, 0xFF5A6B7A, false);
        }
        // 搜索框有内容时右侧显示 ×：点击清空并保持焦点
        if (search != null && !search.getValue().isEmpty()) {
            int[] b = clearButton();
            int color = inside(b, mouseX, mouseY) ? TEXT : MUTED;
            int cx = b[0] + 4, cy = b[1] + 4;
            for (int i = -3; i <= 3; i++) {
                g.fill(cx + i, cy + i, cx + i + 1, cy + i + 1, color);
                g.fill(cx + i, cy - i, cx + i + 1, cy - i + 1, color);
            }
        }

        drawGrid(g, mouseX, mouseY);
        drawRail(g, mouseX, mouseY);
        drawChild(g, mouseX, mouseY, partialTick);

        // 与无尽背包同一套控件：来源标签 / 分类 / 排序 / 存入
        drawSourceTabs(g, mouseX, mouseY);
        drawStatsButton(g, mouseX, mouseY);
        drawRefillButton(g, mouseX, mouseY);
        drawCategoryChips(g, mouseX, mouseY);
        drawSortButtons(g, mouseX, mouseY);
        drawDepositButton(g, mouseX, mouseY);

        if (inside(sortButton(), mouseX, mouseY)) {
            queueTooltip(g, mouseX, mouseY, List.of(Component.translatable(
                    "screen.infinitestats.bag.sort_tip_main",
                    Component.translatable(ItemSort.labelKey(
                            ItemSort.primary(sortMode))).getString(),
                    Component.translatable(ItemSort.arrowKey(
                            ItemSort.primaryDesc(sortMode))).getString()).getString()), EditorUi.INFO);
        } else if (inside(subSortButton(), mouseX, mouseY)) {
            int key = ItemSort.secondary(sortMode);
            queueTooltip(g, mouseX, mouseY, List.of(Component.translatable(
                    "screen.infinitestats.bag.sort_tip_sub",
                    Component.translatable(ItemSort.labelKey(key)).getString(),
                    key == ItemSort.KEY_NONE ? "" : Component.translatable(
                            ItemSort.arrowKey(ItemSort.secondaryDesc(sortMode))).getString()
            ).getString()), EditorUi.INFO);
        } else if (inside(depositButton(), mouseX, mouseY)) {
            queueTooltip(g, mouseX, mouseY, List.of(Component.translatable(
                    "screen.infinitestats.bag.side_tip_deposit").getString()), EditorUi.INFO);
        } else if (inside(refillButton(), mouseX, mouseY)) {
            queueTooltip(g, mouseX, mouseY, List.of(Component.translatable(gridRefillEnabled()
                    ? "screen.infinitestats.bag.tip.refill_on"
                    : "screen.infinitestats.bag.tip.refill_off").getString()), EditorUi.INFO);
        } else if (inside(networkStoreButton(), mouseX, mouseY)) {
            queueTooltip(g, mouseX, mouseY, List.of(Component.translatable(
                    "screen.infinitestats.bag.tip.network").getString()), EditorUi.INFO);
        }

        // 底栏：物品统计（与无尽背包同一套文案）+ 存入网络 + 返回背包
        int totalKinds = ClientItemBag.items(source).size();
        long totalItems = countItems();
        Component stats = source == ItemBagProvider.SOURCE_NETWORK
                && ClientItemBag.networkTotalKinds() > totalKinds
                ? Component.translatable("screen.infinitestats.bag.stats_truncated",
                        filtered.size(), ClientItemBag.networkTotalKinds(), totalItems, totalKinds)
                : Component.translatable("screen.infinitestats.bag.stats",
                        filtered.size(), totalKinds, totalItems);
        g.drawString(font, font.plainSubstrByWidth(stats.getString(),
                networkStoreButton()[0] - 16), 10, H - 20, MUTED, false);

        int[] net = networkStoreButton();
        boolean netHover = inside(net, mouseX, mouseY);
        roundedRect(g, net[0], net[1], net[2], net[3], 4, netHover ? BTN_BG_HOVER : BTN_BG);
        roundedBorder(g, net[0], net[1], net[2], net[3], 4, netHover ? 0x60FFFFFF : BORDER_LIGHT);
        g.drawCenteredString(font, Component.translatable("screen.infinitestats.bag.button.network"),
                net[0] + net[2] / 2, net[1] + (net[3] - font.lineHeight) / 2 + 1, TEXT);
        boolean backHover = inside(BACK_X, BACK_Y, BACK_W, BACK_H, mouseX, mouseY);
        roundedRect(g, BACK_X, BACK_Y, BACK_W, BACK_H, 4,
                backHover ? BTN_BG_HOVER : BTN_BG_PRIMARY);
        roundedBorder(g, BACK_X, BACK_Y, BACK_W, BACK_H, 4,
                backHover ? 0x60FFFFFF : BORDER_LIGHT);
        g.drawCenteredString(font, Component.translatable("screen.infinitestats.station.back"),
                BACK_X + BACK_W / 2, BACK_Y + 5, TEXT);
    }

    private void drawGrid(GuiGraphics g, int mouseX, int mouseY) {
        g.fill(GRID_X - 2, GRID_Y - 2, GRID_X + GRID_W + 2, GRID_Y + GRID_H + 2, 0xFF101018);
        for (int row = 0; row < GRID_ROWS; row++) {
            for (int col = 0; col < GRID_COLS; col++) {
                int index = (scrollRow + row) * GRID_COLS + col;
                int x = GRID_X + col * CELL;
                int y = GRID_Y + row * CELL;
                ItemStack stack = index < filtered.size() ? filtered.get(index) : ItemStack.EMPTY;
                boolean hover = !stack.isEmpty() && inside(x, y, CELL, CELL, mouseX, mouseY);
                g.fill(x, y, x + CELL - 1, y + CELL - 1, hover ? SLOT_HOVER : SLOT_BG);
                if (stack.isEmpty()) continue;
                g.renderItem(stack, x + 1, y + 1);
                drawCount(g, stack, x, y);
                if (hover) queueItemTooltip(g, mouseX, mouseY, stack);
            }
        }
        if (maxScrollRow() > 0) {
            EditorUi.scrollbar(g, mouseX, mouseY, SCROLL_X, GRID_Y, GRID_H,
                    scrollRow, maxScrollRow(), GRID_ROWS);
        }
    }

    private void drawCount(GuiGraphics g, ItemStack stack, int x, int y) {
        if (stack.getCount() <= 1) return;
        String count = formatCount(stack.getCount());
        g.pose().pushPose();
        g.pose().translate(x + CELL - 2, y + CELL - 9, 200);
        g.pose().scale(0.7f, 0.7f, 1f);
        g.drawString(font, count, -font.width(count), 0, 0xFFFFFFFF, true);
        g.pose().popPose();
    }

    /** 数量缩写：10000 以上用 K / M / B，背包界面同一套口径。 */
    private static String formatCount(long count) {
        if (count < 10_000L) return Long.toString(count);
        if (count >= 1_000_000_000L) return trimUnit(count / 1_000_000_000.0D) + "B";
        if (count >= 1_000_000L) return trimUnit(count / 1_000_000.0D) + "M";
        long k = Math.round(count / 1_000.0D);
        return k >= 1000 ? trimUnit(count / 1_000_000.0D) + "M" : k + "K";
    }

    /** 10 以下保留一位小数（1.2M），再大就取整（12M）。 */
    private static String trimUnit(double value) {
        return value >= 10
                ? Long.toString(Math.round(value))
                : String.format(java.util.Locale.ROOT, "%.1f", value);
    }

    private void drawRail(GuiGraphics g, int mouseX, int mouseY) {
        PlayerStats stats = clientStats();
        for (int i = 0; i < BagTools.IDS.size(); i++) {
            String id = BagTools.IDS.get(i);
            int[] r = toolCellRect(i);
            boolean hover = inside(r[0], r[1], r[2], r[3], mouseX, mouseY);
            boolean unlocked = BagTools.unlocked(stats, id);

            roundedRect(g, r[0], r[1], r[2], r[3], 3, hover ? BTN_BG_HOVER : BTN_BG);
            roundedBorder(g, r[0], r[1], r[2], r[3], 3, unlocked ? 0x604ADE80 : BORDER_LIGHT);
            ItemStack icon = BagTools.icon(id);
            if (!icon.isEmpty()) g.renderItem(icon, r[0] + 2, r[1] + 2);
            if (unlocked) {
                g.fill(r[0] + 1, r[1] + 2, r[0] + 2, r[1] + r[3] - 2,
                        id.equals(toolId) ? 0xFFFFD166 : ACCENT);
            } else {
                g.fill(r[0] + 1, r[1] + 1, r[0] + r[2] - 1, r[1] + r[3] - 1, 0xA0101018);
                drawLockIcon(g, r[0] + r[2] - 8, r[1] + r[3] - 8);
            }
            if (!hover) continue;
            List<String> lines = new ArrayList<>();
            lines.add(Component.translatable("stat.infinitestats." + id).getString());
            if (unlocked) {
                lines.add("§7" + Component.translatable(id.equals(toolId)
                        ? "screen.infinitestats.station.back"
                        : "screen.infinitestats.bag.tool.left_open").getString());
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

    private void drawLockIcon(GuiGraphics g, int x, int y) {
        int c = 0xFFE2E8F0;
        g.fill(x + 1, y, x + 5, y + 1, c);
        g.fill(x, y + 1, x + 1, y + 4, c);
        g.fill(x + 5, y + 1, x + 6, y + 4, c);
        g.fill(x, y + 3, x + 6, y + 6, c);
    }

    private void drawChild(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        g.fill(CHILD_X - 1, CHILD_Y - 1, CHILD_X + CHILD_W + 1, CHILD_Y + CHILD_H + 1,
                0x40101018);
        g.pose().pushPose();
        g.pose().translate(CHILD_X, CHILD_Y, 0);
        child.render(g, mouseX - CHILD_X, mouseY - CHILD_Y, partialTick);
        g.pose().popPose();
    }

    // ======================== 顶部控件（与无尽背包同一套） ========================

    private int[] sourceTab(int index) {
        return new int[]{TAB_X + index * (TAB_W + TAB_GAP), TAB_Y, TAB_W, TAB_H};
    }

    private int[] categoryChip(int index) {
        return new int[]{CATEGORY_X + index * (CATEGORY_W + CATEGORY_GAP),
                CATEGORY_Y, CATEGORY_W, CATEGORY_H};
    }

    private int[] sortButton() {
        return new int[]{SORT_X, TOOL_Y, TOOL_W, TOOL_H};
    }

    private int[] subSortButton() {
        return new int[]{SUBSORT_X, TOOL_Y, TOOL_W, TOOL_H};
    }

    private int[] depositButton() {
        return new int[]{DEPOSIT_X, TOOL_Y, TOOL_W, TOOL_H};
    }

    /** 底栏「存入网络」：结构上可以嵌进随身界面，所以原背包有的就照搬。 */
    private int[] networkStoreButton() {
        return new int[]{BACK_X - 4 - NET_W, BACK_Y, NET_W, BACK_H};
    }

    /** 搜索框右侧清空按钮（与背包界面同位置口径）。 */
    private int[] clearButton() {
        return new int[]{SEARCH_X + SEARCH_W - 13, SEARCH_Y + 4, 9, 9};
    }

    /** 合计件数：按来源版本号缓存。 */
    private long countItems() {
        long version = ClientItemBag.version(source);
        if (version == countedVersion && source == countedSource) return countedTotal;
        long total = 0L;
        for (ItemStack stack : ClientItemBag.items(source)) {
            total += stack.getCount();
        }
        countedTotal = total;
        countedVersion = version;
        countedSource = source;
        return total;
    }

    /**
     * 标题可用宽度：右侧要给「属性」「补料」和两个来源标签留位置。
     * 工具名最长的是「进阶高级附魔台」，不截断的话会把标签顶到来源标签上。
     */
    private int titleRoom() {
        return TAB_X - 10 - STATS_W - REFILL_W - 4 - 4 - 6;
    }

    /** 「属性」按钮紧跟在标题后面，标题长度随工具名变化，所以位置要按字体宽度算。 */
    private int[] statsButton() {
        return new int[]{10 + Math.min(font.width(title), titleRoom()) + 6, TAB_Y, STATS_W, TAB_H};
    }

    /** 「补料」开关紧跟在「属性」后面；开 = 绿底，关 = 深底。 */
    private int[] refillButton() {
        int[] stats = statsButton();
        return new int[]{stats[0] + stats[2] + 4, TAB_Y, REFILL_W, TAB_H};
    }

    /** 原版合成界面的自动补料是否开启（客户端属性数据未到时按默认开启显示）。 */
    private boolean gridRefillEnabled() {
        PlayerStats stats = clientStats();
        return stats == null || stats.isGridAutoRefillEnabled();
    }

    private void drawRefillButton(GuiGraphics g, int mouseX, int mouseY) {
        int[] r = refillButton();
        boolean on = gridRefillEnabled();
        boolean hover = inside(r, mouseX, mouseY);
        roundedRect(g, r[0], r[1], r[2], r[3], 3,
                on ? ACCENT : (hover ? BTN_BG_HOVER : BTN_BG));
        roundedBorder(g, r[0], r[1], r[2], r[3], 3,
                on ? 0x40FFFFFF : (hover ? 0x60FFFFFF : BORDER_LIGHT));
        String label = font.plainSubstrByWidth(
                Component.translatable("screen.infinitestats.bag.button.refill").getString(), r[2] - 2);
        g.drawCenteredString(font, label, r[0] + r[2] / 2,
                r[1] + (r[3] - font.lineHeight) / 2 + 1, on ? 0xFF122018 : MUTED);
    }

    /** 标题栏「属性」：和背包界面一样，点了直接跳属性面板。 */
    private void drawStatsButton(GuiGraphics g, int mouseX, int mouseY) {
        int[] r = statsButton();
        boolean hover = inside(r, mouseX, mouseY);
        roundedRect(g, r[0], r[1], r[2], r[3], 3, hover ? BTN_BG_HOVER : BTN_BG);
        roundedBorder(g, r[0], r[1], r[2], r[3], 3, hover ? 0x60FFFFFF : BORDER_LIGHT);
        String label = font.plainSubstrByWidth(
                Component.translatable("screen.infinitestats.bag.button.stats").getString(), r[2] - 2);
        g.drawCenteredString(font, label, r[0] + r[2] / 2,
                r[1] + (r[3] - font.lineHeight) / 2 + 1, MUTED);
    }

    /** 来源标签：无尽背包 / 存储网络。 */
    private void drawSourceTabs(GuiGraphics g, int mouseX, int mouseY) {
        for (int i = 0; i < 2; i++) {
            int[] t = sourceTab(i);
            boolean active = (i == 0) == (source == ItemBagProvider.SOURCE_BAG);
            boolean hover = inside(t, mouseX, mouseY);
            roundedRect(g, t[0], t[1], t[2], t[3], 3,
                    active ? ACCENT : (hover ? BTN_BG_HOVER : BTN_BG));
            roundedBorder(g, t[0], t[1], t[2], t[3], 3,
                    active ? 0x40FFFFFF : BORDER_LIGHT);
            g.drawCenteredString(font, Component.translatable(i == 0
                            ? "screen.infinitestats.bag.side_bag"
                            : "screen.infinitestats.bag.side_network"),
                    t[0] + t[2] / 2, t[1] + (t[3] - font.lineHeight) / 2 + 1,
                    active ? 0xFF122018 : MUTED);
        }
    }

    /** 分类标签行：选中绿底深字，未选中深底灰字。 */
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

    /** 主 / 次排序按钮：按钮上直接写当前排序键与方向。 */
    private void drawSortButtons(GuiGraphics g, int mouseX, int mouseY) {
        drawSortButton(g, sortButton(), ItemSort.primary(sortMode), ItemSort.primaryDesc(sortMode),
                mouseX, mouseY, true);
        drawSortButton(g, subSortButton(), ItemSort.secondary(sortMode),
                ItemSort.secondaryDesc(sortMode), mouseX, mouseY, false);
    }

    private void drawSortButton(GuiGraphics g, int[] rect, int key, boolean desc,
                                int mouseX, int mouseY, boolean primary) {
        boolean hover = inside(rect, mouseX, mouseY);
        roundedRect(g, rect[0], rect[1], rect[2], rect[3], 3, hover ? BTN_BG_HOVER : BTN_BG);
        roundedBorder(g, rect[0], rect[1], rect[2], rect[3], 3,
                hover ? 0x60FFFFFF : BORDER_LIGHT);
        if (primary) g.fill(rect[0] + 2, rect[1], rect[2] - 2, rect[1] + 2, ACCENT);

        String name = Component.translatable(ItemSort.labelKey(key)).getString();
        String arrow = key == ItemSort.KEY_NONE
                ? ""
                : Component.translatable(ItemSort.arrowKey(desc)).getString();
        String label = font.plainSubstrByWidth(name + arrow, rect[2] - 4);
        g.drawCenteredString(font, label, rect[0] + rect[2] / 2,
                rect[1] + (rect[3] - font.lineHeight) / 2 + 1, TEXT);
    }

    /** 存入按钮：把身上 36 格整批收进无尽背包。 */
    private void drawDepositButton(GuiGraphics g, int mouseX, int mouseY) {
        int[] r = depositButton();
        boolean hover = inside(r, mouseX, mouseY);
        roundedRect(g, r[0], r[1], r[2], r[3], 3, hover ? BTN_BG_HOVER : BTN_BG);
        roundedBorder(g, r[0], r[1], r[2], r[3], 3, hover ? 0x60FFFFFF : BORDER_LIGHT);
        g.drawCenteredString(font, "↓", r[0] + r[2] / 2,
                r[1] + (r[3] - font.lineHeight) / 2 + 1, ACCENT);
    }

    /** 切换来源；切到网络时立刻按当前搜索词重新取一次。 */
    private void setSource(byte next) {
        if (source == next) return;
        source = next;
        scrollRow = 0;
        builtVersion = -1;
        if (source == ItemBagProvider.SOURCE_NETWORK) requestNetworkNow();
    }

    private void setCategory(int category) {
        sortMode = ItemSort.withCategory(sortMode, category);
        afterSortChange();
    }

    private void cyclePrimarySort(boolean reverse) {
        sortMode = reverse
                ? ItemSort.togglePrimaryDirection(sortMode)
                : ItemSort.nextPrimary(sortMode);
        afterSortChange();
    }

    private void cycleSecondarySort(boolean reverse) {
        sortMode = reverse
                ? ItemSort.toggleSecondaryDirection(sortMode)
                : ItemSort.nextSecondary(sortMode);
        afterSortChange();
    }

    private void afterSortChange() {
        scrollRow = 0;
        builtVersion = -1;
        if (source == ItemBagProvider.SOURCE_NETWORK) requestNetworkNow();
        if (ClientSettings.bagSortMode != sortMode) {
            ClientSettings.bagSortMode = sortMode;
            ClientSettings.save();
        }
    }

    private void requestNetworkNow() {
        String query = search == null ? "" : search.getValue().trim();
        NetworkHandler.CHANNEL.sendToServer(
                ItemBagActionPacket.requestNetwork(query, sortMode));
    }
}
