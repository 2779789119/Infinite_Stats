package com.infinitestats.client.screen;

import com.infinitestats.crafting.PortableSalvage;
import com.infinitestats.crafting.PortableSalvageMenu;
import com.infinitestats.network.NetworkHandler;
import com.infinitestats.util.EnchantText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import com.infinitestats.network.packet.crafting.SalvageActionPacket;

/**
 * 随身「装备回收台」界面：按配方把装备拆回材料（钻石甲 → 钻石、铁镐 → 铁锭 + 木棍），
 * 配方来自任意工作方块（工作台 / 锻造台 / 切石机 / 熔炉系 / 模组机器），附魔则单独变成附魔书。
 * <p>
 * 界面构成：
 * <ul>
 *   <li>左上角一个装备槽，只收能查到配方的物品；</li>
 *   <li>右侧是回收产出的预览：材料 / 附魔书的图标 + 名称 + 数量，全部由客户端的纯函数现算；</li>
 *   <li>同一件物品有多条配方时，预览标题行右侧出现「&lt; 1 / 3 &gt;」，点箭头或滚轮切换，
 *       预览与结算都按选中的那一条；</li>
 *   <li>底部一个「回收」按钮，<b>第一次点击只进入确认</b>，2.5 秒内再点一次才真正提交；</li>
 *   <li>材料和附魔书直接进背包，背包满时掉在脚下（由服务端的返还逻辑处理）。</li>
 * </ul>
 * 预览与服务端同源（{@link PortableSalvage}），客户端算出来的数字只是展示，
 * 真正扣物品 / 发产出全在服务端重新校验。
 */
public class PortableSalvageScreen extends AbstractContainerScreen<PortableSalvageMenu> {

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
    private static final int TEXT_WARN = 0xFFFF6B6B;

    // ===== 产出预览区 =====
    private static final int PREVIEW_X = 48;
    private static final int PREVIEW_Y = 24;
    private static final int PREVIEW_W = 254;
    private static final int PREVIEW_H = 132;
    private static final int PREVIEW_HEADER_Y = PREVIEW_Y + 5;
    private static final int ROWS_Y = PREVIEW_Y + 20;
    private static final int ROW_H = 16;
    private static final int VISIBLE_ROWS = 7;

    // ===== 按钮 / 提示 =====
    private static final int BTN_X = 48;
    private static final int BTN_Y = 162;
    private static final int BTN_W = 76;
    private static final int BTN_H = 20;
    private static final int NOTE_X = 128;
    private static final int NOTE_Y = 168;

    /** 确认窗口：第一次点「回收」后，2.5 秒内再点一次才真正提交。 */
    private static final long CONFIRM_MS = 2500L;

    private Button salvageButton;

    /** 上次见到的装备：靠它发现「物品换了 / 回收生效回传了」并刷新预览。 */
    private ItemStack cachedItem = ItemStack.EMPTY;
    /** 当前预览的产出（空表 = 不能回收）。 */
    private List<ItemStack> outputs = List.of();
    private boolean supported;
    /** 当前物品可选的全部合成配方（已按「给得最多」排序），界面可逐条切换。 */
    private List<PortableSalvage.Option> options = List.of();
    private int optionIndex;
    /** 上一次点击「回收」的时间（0 = 未待确认）。 */
    private long armedAt;

    public PortableSalvageScreen(PortableSalvageMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageWidth = GUI_W;
        this.imageHeight = GUI_H;
    }

    private static Component text(String key, Object... args) {
        return Component.translatable("gui.infinitestats.salvage." + key, args);
    }

    private ItemStack inputItem() {
        return this.menu.getSlot(PortableSalvageMenu.SLOT_ITEM).getItem();
    }

    @Override
    protected void init() {
        super.init();
        refresh();
        salvageButton = addRenderableWidget(Button.builder(text("do"), b -> onSalvagePressed())
                .bounds(leftPos + BTN_X, topPos + BTN_Y, BTN_W, BTN_H)
                .tooltip(Tooltip.create(text("button_tip")))
                .build());
        refreshButton();
    }

    // ===== 状态维护 =====

    /** 物品变了就重算可选的配方列表，并取消正在等确认的那次点击。 */
    private void refresh() {
        ItemStack item = inputItem();
        this.cachedItem = item.copy();
        this.options = PortableSalvage.options(item, Minecraft.getInstance().level);
        this.optionIndex = 0;
        this.armedAt = 0L;
        recomputeOutputs();
    }

    /** 按当前选中的配方重算预览（材料 + 附魔书）。 */
    private void recomputeOutputs() {
        this.supported = !this.options.isEmpty();
        if (!this.supported) {
            this.outputs = List.of();
            return;
        }
        PortableSalvage.Option picked = this.options.get(this.optionIndex);
        List<ItemStack> out = new ArrayList<>(picked.materials().size() + 4);
        for (ItemStack part : picked.materials()) out.add(part.copy());
        out.addAll(PortableSalvage.enchantBooks(inputItem()));
        this.outputs = out;
    }

    /** 切换配方（delta = ±1，循环），选了别的配方就重新走一遍确认。 */
    private void switchRecipe(int delta) {
        if (this.options.size() <= 1) return;
        this.optionIndex = Math.floorMod(this.optionIndex + delta, this.options.size());
        this.armedAt = 0L;
        recomputeOutputs();
        refreshButton();
        playClick();
    }

    @Override
    public void containerTick() {
        super.containerTick();
        if (!ItemStack.matches(this.cachedItem, inputItem())) {
            refresh();
        }
        refreshButton();
    }

    private boolean armedActive() {
        return armedAt > 0L && System.currentTimeMillis() - armedAt <= CONFIRM_MS;
    }

    private void refreshButton() {
        if (salvageButton == null) return;
        boolean armed = armedActive();
        salvageButton.setMessage(text(armed ? "do_armed" : "do"));
        salvageButton.active = supported && !inputItem().isEmpty();
    }

    private void onSalvagePressed() {
        if (!supported || inputItem().isEmpty()) return;
        long now = System.currentTimeMillis();
        if (!armedActive()) {
            armedAt = now;
            playClick();
            message(text("confirm"));
            refreshButton();
            return;
        }
        armedAt = 0L;
        playClick();
        // 把选中的配方 id 一起发过去，服务端只按这条配方结账
        ResourceLocation recipeId = this.options.isEmpty() ? null : this.options.get(this.optionIndex).id();
        NetworkHandler.CHANNEL.sendToServer(new SalvageActionPacket(recipeId));
        refreshButton();
    }

    // ===== 配方切换 =====

    /** 切换箭头的横向位置：[0] 左箭头文字 x，[1] 计数文字 x，[2] 右箭头文字 x（界面坐标）。 */
    private int[] switchLayout() {
        String page = text("recipe_page", this.optionIndex + 1, this.options.size()).getString();
        int rightX = PREVIEW_X + PREVIEW_W - 12;
        int pageX = rightX - 4 - font.width(page);
        return new int[]{pageX - 10, pageX, rightX};
    }

    private boolean insideArrow(double mouseX, double mouseY, int arrowX) {
        return mouseX >= leftPos + arrowX - 2 && mouseX <= leftPos + arrowX + 9
                && mouseY >= topPos + PREVIEW_HEADER_Y - 4 && mouseY <= topPos + PREVIEW_HEADER_Y + 10;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0 && this.options.size() > 1) {
            int[] layout = switchLayout();
            if (insideArrow(mouseX, mouseY, layout[0])) {
                switchRecipe(-1);
                return true;
            }
            if (insideArrow(mouseX, mouseY, layout[2])) {
                switchRecipe(1);
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    /** 预览区里滚轮也能翻配方，顺手。 */
    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (this.options.size() > 1
                && mouseX >= leftPos + PREVIEW_X && mouseX <= leftPos + PREVIEW_X + PREVIEW_W
                && mouseY >= topPos + PREVIEW_Y && mouseY <= topPos + PREVIEW_Y + PREVIEW_H) {
            switchRecipe(delta > 0 ? -1 : 1);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    private void message(Component text) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.displayClientMessage(text, true);
    }

    private void playClick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getSoundManager() != null) {
            mc.getSoundManager().play(
                    net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(
                            net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK, 1.0F));
        }
    }

    // ===== 绘制 =====

    @Override
    protected void renderBg(GuiGraphics gfx, float partialTick, int mouseX, int mouseY) {
        int x0 = leftPos;
        int y0 = topPos;
        gfx.fill(x0 - 2, y0 - 2, x0 + GUI_W + 2, y0 + GUI_H + 2, BORDER_COLOR);
        gfx.fill(x0, y0, x0 + GUI_W, y0 + GUI_H, BG_PANEL);

        // 产出预览底板
        gfx.fill(x0 + PREVIEW_X, y0 + PREVIEW_Y,
                x0 + PREVIEW_X + PREVIEW_W, y0 + PREVIEW_Y + PREVIEW_H, PANEL_INSET);

        // 自绘背景，原版槽位贴图没有了，边框得自己补
        drawSlotFrame(gfx, x0 + PortableSalvageMenu.ITEM_SLOT_X, y0 + PortableSalvageMenu.ITEM_SLOT_Y);
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                drawSlotFrame(gfx, x0 + PortableSalvageMenu.INV_X + col * 18,
                        y0 + PortableSalvageMenu.INV_Y + row * 18);
            }
        }
        for (int col = 0; col < 9; col++) {
            drawSlotFrame(gfx, x0 + PortableSalvageMenu.INV_X + col * 18,
                    y0 + PortableSalvageMenu.HOTBAR_Y);
        }
    }

    private static void drawSlotFrame(GuiGraphics gfx, int x, int y) {
        gfx.fill(x - 1, y - 1, x + 17, y + 17, SLOT_BORDER);
        gfx.fill(x, y, x + 16, y + 16, 0x80000000);
    }

    @Override
    protected void renderLabels(GuiGraphics gfx, int mouseX, int mouseY) {
        gfx.drawString(font, title, 8, 10, TEXT_TITLE, false);
        gfx.drawString(font, text("output"), PREVIEW_X + 6, PREVIEW_HEADER_Y, TEXT_DIM, false);

        // 配方切换：多条合成方式时，标题行右侧给一组「< 1 / 3 >」
        if (this.options.size() > 1) {
            int[] layout = switchLayout();
            boolean hoverLeft = insideArrow(mouseX, mouseY, layout[0]);
            boolean hoverRight = insideArrow(mouseX, mouseY, layout[2]);
            gfx.drawString(font, "<", layout[0], PREVIEW_HEADER_Y,
                    hoverLeft ? TEXT_NORMAL : TEXT_DIM, false);
            gfx.drawString(font, text("recipe_page", this.optionIndex + 1, this.options.size()),
                    layout[1], PREVIEW_HEADER_Y, TEXT_NORMAL, false);
            gfx.drawString(font, ">", layout[2], PREVIEW_HEADER_Y,
                    hoverRight ? TEXT_NORMAL : TEXT_DIM, false);
        }

        if (inputItem().isEmpty()) {
            gfx.drawString(font, text("put_item"), PREVIEW_X + 6, ROWS_Y, TEXT_DIM, false);
        } else if (!supported) {
            gfx.drawString(font, text("unsupported"), PREVIEW_X + 6, ROWS_Y, TEXT_WARN, false);
        } else {
            int shown = visibleCount();
            for (int i = 0; i < shown; i++) {
                ItemStack stack = outputs.get(i);
                int rowY = ROWS_Y + i * ROW_H;
                gfx.renderItem(stack, PREVIEW_X + 6, rowY);
                gfx.renderItemDecorations(font, stack, PREVIEW_X + 6, rowY);
                String name = trim(labelOf(stack) + (stack.getCount() > 1
                        ? " ×" + stack.getCount() : ""), PREVIEW_W - 34);
                gfx.drawString(font, name, PREVIEW_X + 28, rowY + 4, TEXT_NORMAL, false);
            }
            // 产出多到一屏放不下时（附魔书容易堆），最后一行改成「还有 N 项」，不静默吞掉
            if (outputs.size() > VISIBLE_ROWS) {
                gfx.drawString(font, text("more", outputs.size() - shown),
                        PREVIEW_X + 6, ROWS_Y + shown * ROW_H + 4, TEXT_DIM, false);
            }
        }

        // 按钮右侧一句提示：附魔不会丢，会变成附魔书
        if (!inputItem().isEmpty() && supported) {
            gfx.drawString(font, text("hint"), NOTE_X, NOTE_Y, TEXT_DIM, false);
        }
    }

    /** 产出行的显示名：附魔书显示具体附魔（否则一列「附魔书」看不出区别），其余用物品名。 */
    private String labelOf(ItemStack stack) {
        if (stack.is(Items.ENCHANTED_BOOK)) {
            Map<Enchantment, Integer> stored = EnchantmentHelper.getEnchantments(stack);
            if (stored.size() == 1) {
                Map.Entry<Enchantment, Integer> only = stored.entrySet().iterator().next();
                return EnchantText.name(only.getKey(), only.getValue()).getString();
            }
        }
        return stack.getHoverName().getString();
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
        // 原版容器界面不会自动画物品悬浮提示，必须自己触发一次（与 PortableInfuserScreen 一致）
        this.renderTooltip(gfx, mouseX, mouseY);
        if (this.options.size() > 1) {
            int[] layout = switchLayout();
            if (insideArrow(mouseX, mouseY, layout[0]) || insideArrow(mouseX, mouseY, layout[2])) {
                gfx.renderTooltip(font, text("recipe_switch_tip"), mouseX, mouseY);
                return;
            }
        }
        renderOutputTooltip(gfx, mouseX, mouseY);
    }

    /** 悬停产出预览里的材料时显示原版物品提示框。 */
    private void renderOutputTooltip(GuiGraphics gfx, int mouseX, int mouseY) {
        int index = outputIndexAt(mouseX, mouseY);
        if (index < 0) return;
        gfx.renderTooltip(font, outputs.get(index), mouseX, mouseY);
    }

    /** 真正画成「图标 + 名字」的行数（放不下时留最后一行给「还有 N 项」）。 */
    private int visibleCount() {
        return outputs.size() > VISIBLE_ROWS ? VISIBLE_ROWS - 1 : outputs.size();
    }

    /** 鼠标（屏幕绝对坐标）落在第几行产出上，没落在预览里返回 -1。 */
    private int outputIndexAt(double mouseX, double mouseY) {
        if (inputItem().isEmpty() || !supported) return -1;
        double x = mouseX - leftPos - PREVIEW_X;
        double y = mouseY - topPos - ROWS_Y;
        if (x < 0 || x >= PREVIEW_W || y < 0) return -1;
        int index = (int) (y / ROW_H);
        return index >= 0 && index < visibleCount() ? index : -1;
    }
}
