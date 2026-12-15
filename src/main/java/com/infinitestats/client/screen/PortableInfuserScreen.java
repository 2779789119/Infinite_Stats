package com.infinitestats.client.screen;

import com.infinitestats.crafting.PortableInfuser;
import com.infinitestats.crafting.PortableInfuserMenu;
import com.infinitestats.network.NetworkHandler;
import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.PlayerStatsProvider;
import com.infinitestats.util.EnchantLimits;
import com.infinitestats.util.EnchantText;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.infinitestats.client.ui.InfuserPresets;
import com.infinitestats.network.packet.crafting.InfuserActionPacket;

/**
 * 随身「进阶高级附魔台」界面 —— 自己挑附魔，不用随机（参考 Enchanting Infuser 的进阶档）。
 * <p>
 * 界面构成：
 * <ul>
 *   <li>左上角一个物品槽 + 一条可滚动的附魔清单：每行「附魔名 · 等级 · 价格」，
 *       点 {@code <} / {@code >} 调等级（0 = 不附 / 拆掉），按住 Shift 点击直接清零或拉到满级；</li>
 *   <li>价格列显示每条自己的价，底部一行显示<b>本次实付</b>（按差额算：物品已有的附魔不重复收费、
 *       降级退差价）与当前钱包；</li>
 *   <li>底部三个按钮：附魔 / 修复（花等级把耐久修满）/ 回收（拆掉全部附魔换回等级）；</li>
 *   <li>右上角切换付款方式：经验等级 ⇄ 可用属性点数（两种都不消耗青金石）。</li>
 * </ul>
 * <b>清单与价格全部在客户端现算</b>（{@link PortableInfuser} 的双端同源纯函数），
 * 所以点一下箭头界面立刻就变；只有点「附魔 / 修复 / 回收」才发包，服务端会整体重算一遍
 * —— 界面上的数字只是展示，不是凭据，改过的客户端既拿不到附魔也少不了钱。
 * <p>
 * <b>为什么整张清单自己画，而不是摆一堆按钮控件：</b>清单要能滚动、每行还带两个小箭头，
 * 用 {@code Button} 控件既无法随滚动整体移动，也很难只画在清单底板范围内。
 * 这里是纯 {@code fill} + 文本绘制，与原版槽位渲染共存。
 */
public class PortableInfuserScreen extends AbstractContainerScreen<PortableInfuserMenu> {

    // ===== 总尺寸与配色（沿用随身工具面板那套深色扁平风） =====
    private static final int GUI_W = 316;
    private static final int GUI_H = 266;
    private static final int BG_PANEL = 0xE81A1A2E;
    private static final int BORDER_COLOR = 0x403B82F6;
    private static final int PANEL_INSET = 0x66000000;
    private static final int SLOT_BORDER = 0x50FFFFFF;
    private static final int TEXT_TITLE = 0xFFFFD166;
    private static final int TEXT_NORMAL = 0xFFE2E8F0;
    private static final int TEXT_DIM = 0xFF64748B;
    private static final int TEXT_PRICE = 0xFF94A3B8;
    private static final int TEXT_CHANGED = 0xFF55FF55;
    private static final int TEXT_LACK = 0xFFFF6B6B;
    private static final int ROW_PICKED = 0x30FFFFFF;

    // ===== 附魔清单区域 =====
    private static final int LIST_X = 46;
    private static final int LIST_Y = 24;
    private static final int LIST_W = 194;
    private static final int LIST_H = 112;
    private static final int ROW_H = 18;
    private static final int VISIBLE_ROWS = LIST_H / ROW_H;

    /** 行内：名称列 / 等级列 / ⟨ ⟩ 箭头 / 价格列（右对齐）。 */
    private static final int NAME_X = LIST_X + 4;
    private static final int NAME_W = 74;
    private static final int MINUS_X = LIST_X + 86;
    private static final int PLUS_X = LIST_X + 128;
    private static final int ARROW_W = 14;
    private static final int ARROW_H = 16;
    private static final int LEVEL_CX = LIST_X + 114;
    private static final int PRICE_RIGHT = LIST_X + LIST_W - 6;

    // ===== 按钮行 / 结算行 =====
    private static final int BTN_Y = 140;
    private static final int BTN_H = 20;
    private static final int INFO_Y = 165;

    // ===== 左侧：步长 / 清空 =====
    private static final int STEP_X = 2;
    private static final int STEP_Y = 52;
    private static final int STEP_W = 40;
    private static final int STEP_H = 16;
    private static final int CLEAR_Y = 72;
    /** 每次点击调整的等级数（循环切换）。 */
    private static final int[] STEP_VALUES = {1, 5, 10, 50, 100};

    // ===== 右侧：预设栏 =====
    private static final int PRESET_X = 248;
    private static final int PRESET_W = 62;
    private static final int PRESET_HEADER_Y = 26;
    private static final int PRESET_Y = 42;
    private static final int PRESET_ROW_H = 20;
    private static final int PRESET_ROWS = InfuserPresets.MAX_PER_ITEM;
    private static final int PRESET_SAVE_Y = 146;

    /** 当前选择：目标等级（0 = 不附 / 拆掉）。缺省即 0。 */
    private final Map<Enchantment, Integer> selection = new LinkedHashMap<>();
    /** 当前物品可选的附魔（顺序固定，不随选择变化，见 PortableInfuser#applicable）。 */
    private List<Enchantment> enchantments = new ArrayList<>();
    /** 上次见到的物品：靠它发现「物品换了 / 附魔生效回传了」并整表重算。 */
    private ItemStack cachedItem = ItemStack.EMPTY;
    private int scroll;
    private PortableInfuser.Payment payment = PortableInfuser.Payment.LEVELS;
    /** 当前步长下标（{@link #STEP_VALUES}）。 */
    private int stepIndex;

    private Button applyButton;
    private Button repairButton;
    private Button recycleButton;
    private Button paymentButton;
    private Button stepButton;
    private Button clearButton;
    private Button presetSaveButton;

    /** 「清空附魔」二次确认：上一次点击的时间（0 = 未待确认）。 */
    private long clearArmedAt;
    /** 预设删除二次确认：待确认的下标与时间。 */
    private int presetDeleteArmed = -1;
    private long presetDeleteArmedAt;

    public PortableInfuserScreen(PortableInfuserMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageWidth = GUI_W;
        this.imageHeight = GUI_H;
    }

    private static Component text(String key, Object... args) {
        return Component.translatable("gui.infinitestats.infuser." + key, args);
    }

    private static PlayerStats clientStats() {
        Minecraft mc = Minecraft.getInstance();
        return mc.player == null ? null
                : mc.player.getCapability(PlayerStatsProvider.PLAYER_STATS).orElse(null);
    }

    private static long availablePoints() {
        PlayerStats stats = clientStats();
        return stats == null ? 0L : stats.getAvailablePoints();
    }

    private static int experienceLevels() {
        Minecraft mc = Minecraft.getInstance();
        return mc.player == null ? 0 : mc.player.experienceLevel;
    }

    private ItemStack inputItem() {
        return this.menu.getSlot(PortableInfuserMenu.SLOT_ITEM).getItem();
    }

    private Map<Enchantment, Integer> currentEnchantments() {
        ItemStack item = inputItem();
        return item.isEmpty() ? Map.of() : EnchantmentHelper.getEnchantments(item);
    }

    @Override
    protected void init() {
        super.init();
        refresh();

        int y = topPos + BTN_Y;
        applyButton = addRenderableWidget(Button.builder(text("do_enchant"), b -> sendEnchant())
                .bounds(leftPos + LIST_X, y, 70, BTN_H).build());
        repairButton = addRenderableWidget(Button.builder(text("do_repair"),
                        b -> sendSimple(InfuserActionPacket.ACTION_REPAIR))
                .bounds(leftPos + 120, y, 56, BTN_H).build());
        recycleButton = addRenderableWidget(Button.builder(text("do_recycle"),
                        b -> sendSimple(InfuserActionPacket.ACTION_RECYCLE))
                .bounds(leftPos + 180, y, 56, BTN_H).build());
        paymentButton = addRenderableWidget(Button.builder(Component.empty(), b -> {
            payment = payment == PortableInfuser.Payment.LEVELS
                    ? PortableInfuser.Payment.POINTS
                    : PortableInfuser.Payment.LEVELS;
            refreshWidgets();
        }).bounds(leftPos + GUI_W - 96, topPos + 4, 92, 18).build());

        // 左侧：调整步长 / 清空全部附魔（二次确认）
        stepButton = addRenderableWidget(Button.builder(stepLabel(), b -> {
            stepIndex = (stepIndex + 1) % STEP_VALUES.length;
            playClick();
            refreshWidgets();
        }).bounds(leftPos + STEP_X, topPos + STEP_Y, STEP_W, STEP_H)
                .tooltip(Tooltip.create(text("step_tip"))).build());
        clearButton = addRenderableWidget(Button.builder(text("clear"), b -> onClearPressed())
                .bounds(leftPos + STEP_X, topPos + CLEAR_Y, STEP_W, STEP_H)
                .tooltip(Tooltip.create(text("clear_tip"))).build());

        // 右侧：保存当前选择为预设
        presetSaveButton = addRenderableWidget(Button.builder(text("preset_save"), b -> savePreset())
                .bounds(leftPos + PRESET_X, topPos + PRESET_SAVE_Y, PRESET_W, 16)
                .tooltip(Tooltip.create(text("preset_save_tip"))).build());
    }

    // ===== 状态维护 =====

    /** 物品变了就整表重算：清单换一套、选择回到「物品当前的样子」。 */
    private void refresh() {
        ItemStack item = inputItem();
        this.cachedItem = item.copy();
        this.enchantments = PortableInfuser.applicable(item);
        this.selection.clear();
        Map<Enchantment, Integer> current = currentEnchantments();
        for (Enchantment enchantment : this.enchantments) {
            this.selection.put(enchantment, current.getOrDefault(enchantment, 0));
        }
        this.scroll = 0;
        // 换了物品，正在等确认的删除 / 清空都按新物品重来，别误删别的物品的预设
        this.presetDeleteArmed = -1;
        this.clearArmedAt = 0L;
    }

    @Override
    public void containerTick() {
        super.containerTick();
        // 物品被换掉 / 附魔生效回传 / 数量变化 —— 都靠这一处比对触发重算
        if (!ItemStack.matches(this.cachedItem, inputItem())) {
            refresh();
        }
        refreshWidgets();
    }

    /** 按钮文案、可用状态与提示（每 tick 刷新，随选择与钱包实时变化）。 */
    private void refreshWidgets() {
        if (paymentButton != null) {
            paymentButton.setMessage(payment == PortableInfuser.Payment.POINTS
                    ? text("pay_points", availablePoints())
                    : text("pay_levels", experienceLevels()));
            paymentButton.setTooltip(Tooltip.create(text("pay_tip")));
        }

        long delta = costDelta();
        if (applyButton != null) {
            applyButton.active = delta != 0L && canPay(Math.max(delta, 0L));
            applyButton.setTooltip(Tooltip.create(text("apply_tip", deltaText(delta))));
        }

        ItemStack item = inputItem();
        if (repairButton != null) {
            int cost = PortableInfuser.repairCost(item);
            repairButton.active = cost > 0 && canPay(cost);
            repairButton.setTooltip(Tooltip.create(cost > 0
                    ? text("repair_tip", PortableInfuser.priceText(payment, cost))
                    : text("repair_none")));
        }
        if (recycleButton != null) {
            int refund = PortableInfuser.recycleRefund(item);
            recycleButton.active = refund > 0;
            recycleButton.setTooltip(Tooltip.create(refund > 0
                    ? text("recycle_tip", PortableInfuser.priceText(payment, refund))
                    : text("recycle_none")));
        }

        // 左侧步长 / 清空：清空要在「有附魔可拆」或「已经点过一次等确认」时才亮
        if (stepButton != null) stepButton.setMessage(stepLabel());
        if (clearButton != null) {
            boolean armed = clearArmedActive();
            clearButton.setMessage(text(armed ? "clear_armed" : "clear"));
            clearButton.active = armed || selectedAny() || !currentEnchantments().isEmpty();
        }
        // 右侧保存：没有选择 / 物品为空 / 已经存满时置灰
        if (presetSaveButton != null) {
            boolean hasSelection = false;
            for (Integer level : selection.values()) {
                if (level != null && level > 0) {
                    hasSelection = true;
                    break;
                }
            }
            presetSaveButton.active = hasSelection && !inputItem().isEmpty()
                    && InfuserPresets.forItem(itemId()).size() < InfuserPresets.MAX_PER_ITEM;
        }
    }

    private Component stepLabel() {
        return text("step", STEP_VALUES[stepIndex % STEP_VALUES.length]);
    }

    private int step() {
        return STEP_VALUES[stepIndex % STEP_VALUES.length];
    }

    /** 附魔台槽里物品的注册名（预设按它分组），空槽返回空串。 */
    private String itemId() {
        ItemStack item = inputItem();
        if (item.isEmpty()) return "";
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(item.getItem());
        return id == null ? "" : id.toString();
    }

    private boolean clearArmedActive() {
        return clearArmedAt > 0L && System.currentTimeMillis() - clearArmedAt <= 2500L;
    }

    /** 选择表里是否还有 &gt; 0 的条目（用于判断「清空」按钮亮不亮）。 */
    private boolean selectedAny() {
        for (Integer level : selection.values()) {
            if (level != null && level > 0) return true;
        }
        return false;
    }

    private void playClick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getSoundManager() != null) {
            mc.getSoundManager().play(
                    net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(
                            net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK, 1.0F));
        }
    }

    private boolean presetDeleteArmedActive(int index) {
        return presetDeleteArmed == index
                && System.currentTimeMillis() - presetDeleteArmedAt <= 2500L;
    }

    /** 清空附魔：第一次点击进入确认，2.5 秒内再点一次才真正提交（拆掉后按差额退还）。 */
    private void onClearPressed() {
        if (currentEnchantments().isEmpty() && !selectedAny()) return;
        long now = System.currentTimeMillis();
        if (!clearArmedActive()) {
            clearArmedAt = now;
            message(text("clear_confirm"));
            refreshWidgets();
            return;
        }
        clearArmedAt = 0L;
        // 待提交的选择也一并归零：按钮语义就是「全部清空」，别留下还没结算的加号
        for (Enchantment enchantment : enchantments) {
            selection.put(enchantment, 0);
        }
        Map<Enchantment, Integer> payload = new LinkedHashMap<>();
        for (Enchantment enchantment : currentEnchantments().keySet()) {
            payload.put(enchantment, 0);
        }
        if (!payload.isEmpty()) {
            boolean points = payment == PortableInfuser.Payment.POINTS;
            NetworkHandler.CHANNEL.sendToServer(InfuserActionPacket.enchant(points, payload));
        }
        playClick();
        refreshWidgets();
    }

    private void savePreset() {
        String id = itemId();
        Map<Enchantment, Integer> chosen = new LinkedHashMap<>();
        for (Map.Entry<Enchantment, Integer> entry : selection.entrySet()) {
            if (entry.getValue() != null && entry.getValue() > 0) chosen.put(entry.getKey(), entry.getValue());
        }
        int result = InfuserPresets.save(id, chosen);
        message(switch (result) {
            case 0 -> text("preset_saved");
            case 1 -> text("preset_full");
            default -> text("preset_empty_selection");
        });
        playClick();
        refreshWidgets();
    }

    private void message(Component text) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.displayClientMessage(text, true);
    }

    /** 钱包够不够（界面只做按钮灰显；真正结算在服务端）。突破后金额可以很大，故用 long。 */
    private boolean canPay(long cost) {
        if (cost <= 0L) return true;
        if (payment == PortableInfuser.Payment.POINTS) return availablePoints() >= cost;
        Minecraft mc = Minecraft.getInstance();
        return mc.player != null && (mc.player.isCreative() || mc.player.experienceLevel >= cost);
    }

    /**
     * 当前玩家对该附魔的等级上限。
     * <p>
     * 未解锁「附魔上限突破」时 = <b>整合包实际生效的上限</b>（装了 Apotheosis 时是它配置的等级上限，
     * 例如锋利 9 级而不是原版的 5 级）；解锁后 = int 上限。
     */
    private int capOf(Enchantment enchantment) {
        return EnchantLimits.maxLevel(Minecraft.getInstance().player, enchantment);
    }

    /** 是否已解锁「附魔上限突破」（用于提示文案）。 */
    private boolean unlimited() {
        return EnchantLimits.isUnlocked(Minecraft.getInstance().player);
    }

    /**
     * 本次「附魔」的实付差额（正 = 花，负 = 退）。
     * <p>
     * 与服务端 {@link PortableInfuser#performEnchant} 同一口径：逐条比对「目标等级」与
     * 「物品现在的等级」，只算差额 —— 界面上显示多少钱，就扣多少钱。
     */
    private long costDelta() {
        Map<Enchantment, Integer> current = currentEnchantments();
        long delta = 0L;
        for (Map.Entry<Enchantment, Integer> entry : selection.entrySet()) {
            int target = Math.max(0, entry.getValue());
            int now = current.getOrDefault(entry.getKey(), 0);
            if (target == now) continue;
            delta += (long) PortableInfuser.costOf(entry.getKey(), target)
                    - PortableInfuser.costOf(entry.getKey(), now);
        }
        return delta;
    }

    private String deltaText(long delta) {
        if (delta > 0) return text("info_cost", PortableInfuser.priceText(payment, delta)).getString();
        if (delta < 0) return text("info_refund", PortableInfuser.priceText(payment, -delta)).getString();
        return text("info_none").getString();
    }

    // 注：这里**没有**互斥附魔的拦截 —— 进阶高级附魔台允许把原版互斥的附魔配在一起
    //（锋利 + 亡灵杀手 + 节肢杀手…），所以清单里不存在「冲突」这种状态，
    // 服务端 performEnchant 也刻意不做 isCompatibleWith 校验。详见 PortableInfuser#performEnchant。

    // ===== 发包 =====

    private void sendEnchant() {
        Map<Enchantment, Integer> payload = new LinkedHashMap<>();
        for (Map.Entry<Enchantment, Integer> entry : selection.entrySet()) {
            payload.put(entry.getKey(), Math.max(0, entry.getValue()));
        }
        boolean points = payment == PortableInfuser.Payment.POINTS;
        NetworkHandler.CHANNEL.sendToServer(InfuserActionPacket.enchant(points, payload));
    }

    private void sendSimple(int action) {
        boolean points = payment == PortableInfuser.Payment.POINTS;
        NetworkHandler.CHANNEL.sendToServer(InfuserActionPacket.simple(action, points));
    }

    // ===== 交互 =====

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (handlePresetClick(mouseX, mouseY, button)) return true;
        if (handleListClick(mouseX, mouseY, button)) return true;
        return super.mouseClicked(mouseX, mouseY, button);
    }

    /** 预设栏：左键套用当前物品，右键删除（2.5 秒内再右键一次确认）。 */
    private boolean handlePresetClick(double mouseX, double mouseY, int button) {
        double x = mouseX - leftPos;
        double y = mouseY - topPos;
        if (x < PRESET_X || x > PRESET_X + PRESET_W) return false;
        if (y < PRESET_Y || y >= PRESET_Y + PRESET_ROWS * PRESET_ROW_H) return false;

        int index = (int) ((y - PRESET_Y) / PRESET_ROW_H);
        List<InfuserPresets.Preset> presets = InfuserPresets.forItem(itemId());
        if (index < 0 || index >= presets.size()) return true; // 空格子也吞掉，别透给后面的控件

        if (button == 1) {
            if (presetDeleteArmedActive(index)) {
                presetDeleteArmed = -1;
                InfuserPresets.remove(itemId(), index);
                message(text("preset_deleted"));
                playClick();
            } else {
                presetDeleteArmed = index;
                presetDeleteArmedAt = System.currentTimeMillis();
                message(text("preset_delete_confirm", index + 1));
            }
            return true;
        }
        if (button == 0) {
            applyPreset(presets.get(index));
            playClick();
            return true;
        }
        return true;
    }

    /** 套用预设：它是一套完整配置 —— 没列进去的附魔先归零，列进去的按当前上限夹一遍。 */
    private void applyPreset(InfuserPresets.Preset preset) {
        if (inputItem().isEmpty()) return;
        Map<Enchantment, Integer> target = InfuserPresets.resolved(preset, this::capOf);
        for (Enchantment enchantment : enchantments) {
            selection.put(enchantment, 0);
        }
        for (Map.Entry<Enchantment, Integer> entry : target.entrySet()) {
            if (enchantments.contains(entry.getKey())) {
                selection.put(entry.getKey(), entry.getValue());
            }
        }
        refreshWidgets();
        message(text("preset_applied"));
    }

    private boolean handleListClick(double mouseX, double mouseY, int button) {
        // 注意：鼠标事件给的是**屏幕绝对坐标**（原版 isHovering 内部也是先减 leftPos/topPos），
        // 所以这里统一换算到界面相对坐标，别拿布局常量直接比
        double x = mouseX - leftPos;
        double y = mouseY - topPos;
        if (x < LIST_X || x > LIST_X + LIST_W) return false;
        if (y < LIST_Y || y > LIST_Y + LIST_H) return false;
        int visibleRow = (int) ((y - LIST_Y) / ROW_H);
        int index = visibleRow + scroll;
        if (index < 0 || index >= enchantments.size()) return true;

        Enchantment enchantment = enchantments.get(index);
        double rowY = LIST_Y + visibleRow * ROW_H;
        boolean onArrow = y >= rowY && y <= rowY + ARROW_H;
        boolean extreme = hasShiftDown();

        if (onArrow && x >= MINUS_X && x < MINUS_X + ARROW_W) {
            adjust(enchantment, false, extreme);
            return true;
        }
        if (onArrow && x >= PLUS_X && x < PLUS_X + ARROW_W) {
            adjust(enchantment, true, extreme);
            return true;
        }
        // 行内其它位置也能调：左键 +1、右键 -1（连点比每次都对准小箭头省事）
        adjust(enchantment, button != 1, extreme);
        return true;
    }

    /**
     * 调等级：0 = 不选（已附魔的即拆掉）。
     * <p>
     * 上限取「该玩家的」上限 —— 未解锁时是整合包实际生效的上限，解锁「附魔上限突破」后不再受限。
     * 按住 Shift 是「跳到两端」：未解锁时那一端就是整合包满级（例如锋利 9）；
     * 解锁后上限是 int 上限（21 亿），真跳过去既付不起也没意义，所以仍然只跳到<b>原版满级</b>，
     * 想再往上就继续点 {@code >}。
     * <p>
     * 不带 Shift 时每次调整一个<b>步长</b>（左侧「步长」按钮循环 1 / 5 / 10 / 50 / 100），
     * 想一次加很多级不用连点几十下。
     */
    private void adjust(Enchantment enchantment, boolean increase, boolean extreme) {
        int now = selection.getOrDefault(enchantment, 0);
        int max = capOf(enchantment);
        int next;
        if (extreme) {
            int full = unlimited() ? enchantment.getMaxLevel() : max;
            next = increase ? Math.max(now, full) : 0;
        } else if (increase) {
            // 一次加一个步长（1 / 5 / 10 / 50 / 100，左侧按钮切换），并夹在上限内
            next = (int) Math.min(max, (long) now + step());
        } else {
            next = (int) Math.max(0L, (long) now - step());
        }
        if (next == now) return;
        selection.put(enchantment, next);
        refreshWidgets();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (isOverList(mouseX, mouseY)) {
            int max = Math.max(0, enchantments.size() - VISIBLE_ROWS);
            this.scroll = Math.max(0, Math.min(max, this.scroll + (delta > 0 ? -1 : 1)));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    /** 鼠标（屏幕绝对坐标）是否落在附魔清单上。 */
    private boolean isOverList(double mouseX, double mouseY) {
        return mouseX >= leftPos + LIST_X && mouseX <= leftPos + LIST_X + LIST_W
                && mouseY >= topPos + LIST_Y && mouseY <= topPos + LIST_Y + LIST_H;
    }

    // ===== 绘制 =====

    @Override
    protected void renderBg(GuiGraphics gfx, float partialTick, int mouseX, int mouseY) {
        int x0 = leftPos;
        int y0 = topPos;
        gfx.fill(x0 - 2, y0 - 2, x0 + GUI_W + 2, y0 + GUI_H + 2, BORDER_COLOR);
        gfx.fill(x0, y0, x0 + GUI_W, y0 + GUI_H, BG_PANEL);

        // 清单底板
        gfx.fill(x0 + LIST_X, y0 + LIST_Y, x0 + LIST_X + LIST_W, y0 + LIST_Y + LIST_H, PANEL_INSET);

        // 行：已选中的整行浅色高亮；箭头可点性随状态变化
        for (int row = 0; row < VISIBLE_ROWS; row++) {
            int index = scroll + row;
            if (index >= enchantments.size()) break;
            Enchantment enchantment = enchantments.get(index);
            int chosen = selection.getOrDefault(enchantment, 0);
            int rowY = y0 + LIST_Y + row * ROW_H;
            if (chosen > 0) {
                gfx.fill(x0 + LIST_X + 1, rowY, x0 + LIST_X + LIST_W - 1, rowY + ROW_H, ROW_PICKED);
            }
            drawArrow(gfx, x0 + MINUS_X, rowY + 1, "<", mouseX, mouseY, chosen > 0);
            drawArrow(gfx, x0 + PLUS_X, rowY + 1, ">", mouseX, mouseY,
                    chosen < capOf(enchantment));
        }

        drawScrollbar(gfx, x0, y0);
        drawPresetColumn(gfx, x0, y0, mouseX, mouseY);

        // 槽位描边（物品槽 + 背包 + 快捷栏）：自绘背景，所以原版槽位贴图没有了，边框得自己补
        drawSlotFrame(gfx, x0 + PortableInfuserMenu.ITEM_SLOT_X, y0 + PortableInfuserMenu.ITEM_SLOT_Y);
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                drawSlotFrame(gfx, x0 + PortableInfuserMenu.INV_X + col * 18,
                        y0 + PortableInfuserMenu.INV_Y + row * 18);
            }
        }
        for (int col = 0; col < 9; col++) {
            drawSlotFrame(gfx, x0 + PortableInfuserMenu.INV_X + col * 18, y0 + PortableInfuserMenu.HOTBAR_Y);
        }
    }

    /** 预设栏底板与行高亮（文字在 renderLabels 里画，和清单同一层）。 */
    private void drawPresetColumn(GuiGraphics gfx, int x0, int y0, int mouseX, int mouseY) {
        List<InfuserPresets.Preset> presets = InfuserPresets.forItem(itemId());
        gfx.fill(x0 + PRESET_X - 2, y0 + PRESET_Y - 2,
                x0 + PRESET_X + PRESET_W + 2, y0 + PRESET_Y + PRESET_ROWS * PRESET_ROW_H + 2,
                PANEL_INSET);
        for (int i = 0; i < PRESET_ROWS; i++) {
            int y = y0 + PRESET_Y + i * PRESET_ROW_H;
            boolean exists = i < presets.size();
            boolean hover = exists
                    && mouseX >= x0 + PRESET_X && mouseX < x0 + PRESET_X + PRESET_W
                    && mouseY >= y && mouseY < y + PRESET_ROW_H - 2;
            int color = presetDeleteArmedActive(i) ? 0x60FF6B6B
                    : hover ? 0x50FFFFFF
                    : exists ? 0x20FFFFFF : 0x10FFFFFF;
            gfx.fill(x0 + PRESET_X, y, x0 + PRESET_X + PRESET_W, y + PRESET_ROW_H - 2, color);
        }
    }

    private void drawScrollbar(GuiGraphics gfx, int x0, int y0) {        int total = enchantments.size();
        if (total <= VISIBLE_ROWS) return;
        int trackX = x0 + LIST_X + LIST_W - 4;
        gfx.fill(trackX, y0 + LIST_Y + 1, trackX + 3, y0 + LIST_Y + LIST_H - 1, 0x40FFFFFF);
        int thumbH = Math.max(12, (LIST_H - 2) * VISIBLE_ROWS / total);
        int maxScroll = total - VISIBLE_ROWS;
        int thumbY = y0 + LIST_Y + 1
                + (maxScroll == 0 ? 0 : (LIST_H - 2 - thumbH) * scroll / maxScroll);
        gfx.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, 0xA0FFFFFF);
    }

    private static void drawSlotFrame(GuiGraphics gfx, int x, int y) {
        gfx.fill(x - 1, y - 1, x + 17, y + 17, SLOT_BORDER);
        gfx.fill(x, y, x + 16, y + 16, 0x80000000);
    }

    private void drawArrow(GuiGraphics gfx, int x, int y, String glyph,
                           int mouseX, int mouseY, boolean active) {
        boolean hover = active && mouseX >= x && mouseX < x + ARROW_W && mouseY >= y && mouseY < y + ARROW_H;
        gfx.fill(x, y, x + ARROW_W, y + ARROW_H, hover ? 0x60FFFFFF : 0x30FFFFFF);
        gfx.drawString(font, glyph, x + 4, y + 4, active ? TEXT_NORMAL : TEXT_DIM, false);
    }

    @Override
    protected void renderLabels(GuiGraphics gfx, int mouseX, int mouseY) {
        gfx.drawString(font, title, 8, 10, TEXT_TITLE, false);

        // 右侧预设栏：标题 + 每一套预设（内容看悬停提示）
        gfx.drawString(font, text("preset_title"), PRESET_X, PRESET_HEADER_Y, TEXT_DIM, false);
        List<InfuserPresets.Preset> presets = InfuserPresets.forItem(itemId());
        for (int i = 0; i < PRESET_ROWS; i++) {
            int y = PRESET_Y + i * PRESET_ROW_H;
            if (i < presets.size()) {
                gfx.drawString(font, text("preset_row", i + 1), PRESET_X + 4, y + 5,
                        presetDeleteArmedActive(i) ? TEXT_LACK : TEXT_NORMAL, false);
            } else if (i == 0) {
                gfx.drawString(font, text("preset_none"), PRESET_X + 4, y + 5, TEXT_DIM, false);
            }
        }

        ItemStack item = inputItem();
        if (item.isEmpty() || enchantments.isEmpty()) {
            String hint = item.isEmpty() ? text("put_item").getString() : text("no_enchant").getString();
            gfx.drawString(font, hint, LIST_X + 4, LIST_Y + 6, TEXT_DIM, false);
        } else {
            for (int row = 0; row < VISIBLE_ROWS; row++) {
                int index = scroll + row;
                if (index >= enchantments.size()) break;
                drawRow(gfx, index, row);
            }
        }

        // 结算行：左边本次实付，右边钱包（解锁突破时额外标注「上限不限」）
        long delta = costDelta();
        gfx.drawString(font, deltaText(delta), LIST_X, INFO_Y,
                delta > 0 && !canPay(delta) ? TEXT_LACK : TEXT_NORMAL, false);
        Component wallet = unlimited()
                ? text("wallet_unlimited", experienceLevels(), availablePoints())
                : text("wallet", experienceLevels(), availablePoints());
        gfx.drawString(font, wallet, PRICE_RIGHT - font.width(wallet), INFO_Y, TEXT_DIM, false);
    }

    private void drawRow(GuiGraphics gfx, int index, int visibleRow) {
        Enchantment enchantment = this.enchantments.get(index);
        int rowY = LIST_Y + visibleRow * ROW_H;
        int target = selection.getOrDefault(enchantment, 0);
        int current = currentEnchantments().getOrDefault(enchantment, 0);
        // 只区分诅咒（红）；互斥附魔是允许共存的，所以没有「冲突压暗」这一档了
        int nameColor = enchantment.isCurse() ? TEXT_LACK : TEXT_NORMAL;

        gfx.drawString(font, trim(enchantment.getFullname(1).getString(), NAME_W),
                NAME_X, rowY + 5, nameColor, false);

        // 等级：与物品当前等级不同就用高亮色标出来（一眼看出哪些改动会被提交）
        // 超过 10 级原版没有译文（会显示成 enchantment.level.11 这种键名），交给 EnchantText
        String level = target <= 0 ? "-" : EnchantText.levelSuffix(target);
        gfx.drawString(font, level, LEVEL_CX - font.width(level) / 2, rowY + 5,
                target == current ? TEXT_PRICE : TEXT_CHANGED, false);

        // 该条自己的价（按目标等级）
        if (target > 0) {
            String price = String.valueOf(PortableInfuser.costOf(enchantment, target));
            gfx.drawString(font, price, PRICE_RIGHT - font.width(price), rowY + 5, TEXT_PRICE, false);
        }
    }

    private String trim(String value, int maxWidth) {
        if (font.width(value) <= maxWidth) return value;
        String cut = value;
        while (!cut.isEmpty() && font.width(cut + "...") > maxWidth) {
            cut = cut.substring(0, cut.length() - 1);
        }
        return cut + "...";
    }

    @Override
    public void render(GuiGraphics gfx, int mouseX, int mouseY, float partialTick) {
        super.render(gfx, mouseX, mouseY, partialTick);
        // 原版容器界面的「物品悬浮提示」必须由子类自己触发：1.20.1 的 AbstractContainerScreen#render
        // 只画背景 / 槽位 / 标签，并不调用 renderTooltip —— 各原版界面都是在自己的 render 末尾显式调一次
        // （ContainerScreen、EnchantmentScreen、ItemCombinerScreen… 全如此）。漏了这一步，
        // 放进槽里的物品悬停时就不会像原版那样弹出提示框。
        this.renderTooltip(gfx, mouseX, mouseY);
        renderRowTooltip(gfx, mouseX, mouseY);
        renderPresetTooltip(gfx, mouseX, mouseY);
    }

    /** 悬停预设行：列出这套预设包含的附魔与等级。 */
    private void renderPresetTooltip(GuiGraphics gfx, int mouseX, int mouseY) {
        double x = mouseX - leftPos;
        double y = mouseY - topPos;
        if (x < PRESET_X || x > PRESET_X + PRESET_W) return;
        if (y < PRESET_Y || y >= PRESET_Y + PRESET_ROWS * PRESET_ROW_H) return;

        int index = (int) ((y - PRESET_Y) / PRESET_ROW_H);
        List<InfuserPresets.Preset> presets = InfuserPresets.forItem(itemId());
        if (index < 0 || index >= presets.size()) return;

        List<Component> tooltip = new ArrayList<>();
        tooltip.add(text("preset_row", index + 1));
        for (String line : InfuserPresets.describe(presets.get(index))) {
            tooltip.add(Component.literal(line));
        }
        tooltip.add(Component.literal("§8" + text("preset_row_hint").getString()));

        List<FormattedCharSequence> lines = new ArrayList<>();
        for (Component line : tooltip) {
            lines.addAll(font.split(line, 220));
        }
        gfx.renderTooltip(font, lines, mouseX, mouseY);
    }

    /**
     * 悬停某一行时给出的原版提示框：<b>附魔名 / 效果描述 / 价格 / 上限提示</b>。
     * <p>
     * 效果描述走 Enchantment Descriptions 的约定键 {@code enchantment.&lt;命名空间&gt;.&lt;路径&gt;.desc}
     * （与物品编辑器同一套来源，见 {@link ItemEditorScreen#enchantDescription}）：
     * 那个模组在本整合包里是装了的，所以描述直接就有；没装时这一节自然为空、不会留下空行。
     * 描述里的 {@code §} 颜色代码由字体渲染器自行处理，这里原样透传即可。
     */
    private void renderRowTooltip(GuiGraphics gfx, int mouseX, int mouseY) {
        if (!isOverList(mouseX, mouseY)) return;
        int index = (mouseY - topPos - LIST_Y) / ROW_H + scroll;
        if (index < 0 || index >= enchantments.size()) return;

        Enchantment enchantment = enchantments.get(index);
        int target = selection.getOrDefault(enchantment, 0);

        List<Component> tooltip = new ArrayList<>();
        tooltip.add(enchantment.getFullname(Math.max(1, target)));

        String description = descriptionOf(enchantment);
        if (description != null) {
            for (String line : description.split("\n", -1)) {
                if (!line.isBlank()) {
                    tooltip.add(Component.literal(line.strip()).withStyle(ChatFormatting.GRAY));
                }
            }
            tooltip.add(Component.empty()); // 描述与价格之间空一行，避免糊成一团
        }

        tooltip.add(target <= 0
                ? text("row_none")
                : text("row_price", PortableInfuser.priceText(payment,
                PortableInfuser.costOf(enchantment, target))));
        tooltip.add(unlimited()
                ? text("row_hint_unlimited")
                : text("row_hint", capOf(enchantment)));

        // GuiGraphics 没有「Component 列表」重载，且长句要自己折行，所以走 FormattedCharSequence
        List<FormattedCharSequence> lines = new ArrayList<>();
        for (Component line : tooltip) {
            lines.addAll(font.split(line, 220));
        }
        gfx.renderTooltip(font, lines, mouseX, mouseY);
    }

    /** 该附魔的效果描述（Enchantment Descriptions 的约定键），取不到时返回 null。 */
    private static String descriptionOf(Enchantment enchantment) {
        ResourceLocation id = BuiltInRegistries.ENCHANTMENT.getKey(enchantment);
        return id == null ? null : ItemEditorScreen.enchantDescription(id);
    }
}
