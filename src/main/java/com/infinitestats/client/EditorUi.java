package com.infinitestats.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * 物品编辑器系列界面（主编辑 / 条目选择 / 元数据编辑）的统一视觉规范。
 * <p>
 * 集中管理配色、尺寸常量与公共绘制（面板、标题栏、分隔线、滚动条、浮窗），
 * 让三个界面的风格与间距保持一致，避免各自维护一套魔法数字。
 */
final class EditorUi {

    private EditorUi() {}

    // ======================== 配色 ========================

    /** 标题与强调（绿） */
    static final int ACCENT = 0xFF4ADE80;
    /** 分区标题与数值（金） */
    static final int GOLD = 0xFFFFD166;
    /** 主文本 */
    static final int PRIMARY = 0xFFE2E8F0;
    /** 次要文本 */
    static final int SECONDARY = 0xFF94A3B8;
    /** 危险 / 错误 */
    static final int DANGER = 0xFFF87171;
    /** 信息 / 高亮（蓝） */
    static final int INFO = 0xFF60A5FA;

    static final int BG_PANEL = 0xE81A1A2E;
    static final int BG_HEADER = 0xFF1E293B;
    static final int BG_ITEM_BAR = 0xFF16202E;
    static final int BG_ROW = 0x50252535;
    static final int BG_ROW_HOVER = 0x80353550;
    static final int BG_ROW_DRAG = 0x80506A50;
    static final int BG_DEL = 0x504A2A1A;
    static final int BG_DEL_HOVER = 0x80AA4040;
    static final int BG_DIVIDER = 0x40252540;
    static final int BG_SB_TRACK = 0x30151520;
    static final int BG_SB = 0x80555570;
    static final int BG_SB_HOVER = 0xB08888A0;
    static final int BG_BAR_TRACK = 0xFF2A2A3A;

    // ======================== 尺寸 ========================

    /** 标题栏高度，三个界面统一 */
    static final int HEADER_H = 24;
    /** 列表行高 */
    static final int ROW_H = 22;
    /** 面板内边距 */
    static final int GAP = 8;
    /** 滚动条宽度 */
    static final int SCROLL_W = 5;
    /** 行内删除按钮边长 */
    static final int DEL_SIZE = 16;

    // ======================== 绘制 ========================

    /** 面板底色 + 标题栏底色（不含标题文字）。 */
    static void panel(GuiGraphics g, int x, int y, int w, int h) {
        g.fill(x, y, x + w, y + h, BG_PANEL);
        g.fill(x, y, x + w, y + HEADER_H, BG_HEADER);
    }

    /** 居中标题，垂直居中于标题栏。 */
    static void title(GuiGraphics g, Font font, int x, int y, int w, String text) {
        g.drawCenteredString(font, text, x + w / 2, y + (HEADER_H - font.lineHeight) / 2 + 1, ACCENT);
    }

    static void dividerH(GuiGraphics g, int x, int y, int w) {
        g.fill(x, y, x + w, y + 1, BG_DIVIDER);
    }

    static void dividerV(GuiGraphics g, int x, int y, int h) {
        g.fill(x, y, x + 1, y + h, BG_DIVIDER);
    }

    /** 分区标题（左侧色条 + 金色文字）。 */
    static void section(GuiGraphics g, Font font, int x, int y, String text) {
        g.fill(x, y, x + 2, y + font.lineHeight, GOLD);
        g.drawString(font, text, x + 6, y, GOLD);
    }

    /**
     * 滚动条：仅在内容超出可见范围时绘制。
     *
     * @param visible 可见行数，用于计算滑块比例
     */
    static void scrollbar(GuiGraphics g, int mx, int my, int x, int y, int h,
                          int scroll, int maxScroll, int visible) {
        if (maxScroll <= 0 || h <= 0) return;
        g.fill(x, y, x + SCROLL_W, y + h, BG_SB_TRACK);
        int sliderH = scrollThumbH(h, maxScroll, visible);
        int sliderY = scrollThumbY(y, h, scroll, maxScroll, visible);
        boolean hover = mx >= x && mx < x + SCROLL_W && my >= sliderY && my < sliderY + sliderH;
        g.fill(x, sliderY, x + SCROLL_W, sliderY + sliderH, hover ? BG_SB_HOVER : BG_SB);
    }

    /** 滑块高度：绘制 / 命中判定 / 拖拽共用同一套算法，保证三者一致。 */
    static int scrollThumbH(int trackH, int maxScroll, int visible) {
        return Math.min(trackH, Math.max(16, (int) ((float) visible / (maxScroll + visible) * trackH)));
    }

    /**
     * 滑块顶端 Y：绘制 / 命中判定 / 拖拽共用同一套算法。
     * <p>
     * 之前各界面各自用 {@code Math.max(20, ...)} 算滑块高度、自己写整除，
     * 结果「画出来的滑块」和「拖拽用的滑块」不是同一个矩形：点在滑块上没反应、
     * 或者一拖就跳一截。这里统一收口。
     */
    static int scrollThumbY(int trackY, int trackH, int scroll, int maxScroll, int visible) {
        if (maxScroll <= 0 || trackH <= 0) return trackY;
        int thumbH = scrollThumbH(trackH, maxScroll, visible);
        int range = trackH - thumbH;
        if (range <= 0) return trackY;
        int s = Math.max(0, Math.min(maxScroll, scroll));
        return trackY + range * s / maxScroll;
    }

    /** 鼠标是否压在滑块本体上（区分「抓住滑块」与「点击空白轨道」）。 */
    static boolean onScrollThumb(int mouseY, int trackY, int trackH,
                                 int scroll, int maxScroll, int visible) {
        if (maxScroll <= 0 || trackH <= 0) return false;
        int thumbH = scrollThumbH(trackH, maxScroll, visible);
        int thumbY = scrollThumbY(trackY, trackH, scroll, maxScroll, visible);
        return mouseY >= thumbY && mouseY < thumbY + thumbH;
    }

    /**
     * 按 {@code 滑块顶端} 换算滚动位置 —— 抓住滑块本体拖动时用，滑块不会跳一下再跟手。
     *
     * <h2>为什么不用「增量累加」</h2>
     * 老实现记录按下位置、每次拖动累加位移量。滑块被夹到两端后位移量继续累积，
     * 回到中间时偏移量已经失真 —— 拖到底再拖回来会卡住甚至跳回原处（玩家说的「回弹」）。
     * 这里改成纯函数：滑块顶 = 鼠标 Y - 固定抓取偏移，每次从鼠标位置现算，不带任何累加状态。
     *
     * @param grabOffset 按下瞬间「鼠标 Y - 滑块顶端 Y」，整个拖动过程保持不变
     */
    static int scrollFromThumbTop(int mouseY, int grabOffset, int trackY, int trackH,
                                  int maxScroll, int visible) {
        if (maxScroll <= 0 || trackH <= 0) return 0;
        int thumbH = scrollThumbH(trackH, maxScroll, visible);
        int range = trackH - thumbH;
        if (range <= 0) return 0;
        float progress = (mouseY - grabOffset - trackY) / (float) range;
        return Math.max(0, Math.min(maxScroll, Math.round(progress * maxScroll)));
    }

    /** 鼠标是否落在滚动条轨道上（左右各放宽 3px，方便点中）。 */
    static boolean onScrollbar(int mouseX, int mouseY, int trackX, int trackY, int trackH) {
        return mouseX >= trackX - 3 && mouseX < trackX + SCROLL_W + 3
                && mouseY >= trackY - 2 && mouseY < trackY + trackH + 2;
    }

    /** 滚动条按「鼠标位置即滑块中心」现算目标行（点击轨道直接跳过去用）。 */
    static int scrollFromMouseY(int mouseY, int trackY, int trackH, int maxScroll, int visible) {
        if (maxScroll <= 0 || trackH <= 0) return 0;
        int thumbH = scrollThumbH(trackH, maxScroll, visible);
        return scrollFromThumbTop(mouseY, thumbH / 2, trackY, trackH, maxScroll, visible);
    }
    /** 分段进度条（耐久 / 权重等），返回填充色。 */
    static int bar(GuiGraphics g, int x, int y, int w, int h, float ratio) {
        g.fill(x, y, x + w, y + h, BG_BAR_TRACK);
        ratio = Math.max(0f, Math.min(1f, ratio));
        int color = ratio > 0.5f ? ACCENT : ratio > 0.25f ? GOLD : DANGER;
        if (ratio > 0f) g.fill(x, y, x + Math.max(1, (int) (w * ratio)), y + h, color);
        return color;
    }

    /** 深色浮窗的最大文本宽度（超过自动折行）。 */
    private static final int TT_MAX_WIDTH = 210;
    /** 浮窗内边距。 */
    private static final int TT_PAD = 6;

    /**
     * 全模组统一的深色浮窗：暗底 + 1px 边 + 顶部强调线，自动折行、避让屏幕边缘。
     *
     * <h2>为什么这里又回到自绘</h2>
     * 原版浮窗是灰底渐变，放在这套深色存储终端界面里像贴了张纸条。这里统一成
     * 与面板同源的深色底（{@code 0xF2181828}），顶部用调用方传进来的 {@code accent}
     * 拉一条 1px 强调线，文字用浅色 + 阴影。
     *
     * <h2>为什么前后都要 flush</h2>
     * {@link GuiGraphics} 按 {@code RenderType} 分批：所有 {@code fill} 一批、所有文字一批。
     * 不先 flush，浮窗背景会跟着「所有背景」那批排在面板文字之前，被文字穿透；
     * 画完再 flush 一次，后面的内容才不会盖到浮窗上。
     * （原版全流程还有 {@code GuiGraphicsTooltipMixin} 兜底，这里再明确一次。）
     *
     * @param accent 顶部强调线颜色（传 0 不画）
     */
    static void tooltip(GuiGraphics g, int mx, int my, List<String> lines, int accent) {
        if (lines == null || lines.isEmpty()) return;
        Font font = Minecraft.getInstance().font;

        // 超宽的行先折好（wrap 会保留 § 颜色码）
        List<String> wrapped = new java.util.ArrayList<>();
        for (String line : lines) {
            wrapped.addAll(wrap(font, line == null ? "" : line, TT_MAX_WIDTH));
        }
        if (wrapped.isEmpty()) return;

        int textW = 0;
        for (String line : wrapped) textW = Math.max(textW, font.width(line));
        int w = textW + TT_PAD * 2;
        int lineH = font.lineHeight + 2;
        int h = wrapped.size() * lineH + TT_PAD * 2 - 2;

        var window = Minecraft.getInstance().getWindow();
        int screenW = window.getGuiScaledWidth();
        int screenH = window.getGuiScaledHeight();
        int x = mx + 10;
        int y = my - 12;
        if (x + w > screenW - 2) x = mx - w - 6;
        if (y + h > screenH - 2) y = my - h - 6;
        x = Math.max(2, Math.min(x, screenW - w - 2));
        y = Math.max(2, Math.min(y, screenH - h - 2));

        g.flush();
        // 物品图标是在 z≈100~200 上画的（GuiGraphics#renderItem 自己会抬 z），
        // 浮窗若留在 z=0 会被图标按深度盖住、只露出底下的深色块。
        // 这里整体抬到 z=400（原版 tooltip 用的也是这个层级）。
        g.pose().pushPose();
        g.pose().translate(0.0F, 0.0F, 400.0F);
        // 外阴影 → 底 → 边框
        g.fill(x + 2, y + 2, x + w + 2, y + h + 2, 0x50000000);
        g.fill(x, y, x + w, y + h, 0xF2181828);
        g.fill(x, y, x + w, y + 1, 0x40FFFFFF);
        g.fill(x, y + h - 1, x + w, y + h, 0x80000000);
        g.fill(x, y, x + 1, y + h, 0x30FFFFFF);
        g.fill(x + w - 1, y, x + w, y + h, 0x80000000);
        if (accent != 0) {
            g.fill(x + 1, y, x + w - 1, y + 1, (accent & 0x00FFFFFF) | 0x60000000);
        }

        int ty = y + TT_PAD;
        for (String line : wrapped) {
            // § 颜色码交给字体渲染器；阴影在深色底上更容易读
            g.drawString(font, line, x + TT_PAD, ty, PRIMARY, true);
            ty += lineH;
        }
        g.pose().popPose();
        g.flush();
    }

    /** 原版物品浮窗（内容由原版收集：名称 / 附魔 / 词条 / 模组追加说明）。 */
    static void itemTooltip(GuiGraphics g, net.minecraft.world.item.ItemStack stack, int mx, int my) {
        g.flush();
        g.renderTooltip(Minecraft.getInstance().font, stack, mx, my);
        g.flush();
    }

    /** 原版 Component 浮窗（单段文本，内部换行由原版处理）。 */
    static void vanillaTooltip(GuiGraphics g, Component text, int mx, int my) {
        g.flush();
        g.renderTooltip(Minecraft.getInstance().font, text, mx, my);
        g.flush();
    }

    /** 原版行列表浮窗（已折好行的 {@code FormattedCharSequence}）。 */
    static void vanillaTooltip(GuiGraphics g, List<net.minecraft.util.FormattedCharSequence> lines,
                               int mx, int my) {
        if (lines == null || lines.isEmpty()) return;
        g.flush();
        // 1.21.1 存的是 List<? extends FormattedCharSequence>，直接传会命中不了的擦除歧义，先包一层
        g.renderTooltip(Minecraft.getInstance().font,
                new java.util.ArrayList<net.minecraft.util.FormattedCharSequence>(lines), mx, my);
        g.flush();
    }

    /**
     * 原版浮窗底框（暗底 + 紫渐变边框），给「不是浮窗但需要压在内容之上」的浮层用，
     * 例如成就管理器的模组下拉列表 —— 让自绘浮层和浮窗观感统一。
     * <p>
     * 底色调成<b>完全不透明</b>：原版浮窗是 94% 不透明，垫在下拉列表上会透出底下的
     * 列表文字（看起来像「菜单没盖住」），浮层必须实心。
     */
    static void vanillaBackdrop(GuiGraphics g, int x, int y, int w, int h) {
        g.fill(x, y, x + w, y + h, 0xFF101010);
        // 原版浮窗边框：上蓝紫 → 下深紫，上下各 1px 渐变
        g.fillGradient(x, y, x + w, y + 1, 0xFF5000FF, 0xFF28007F);
        g.fillGradient(x, y + h - 1, x + w, y + h, 0xFF28007F, 0xFF5000FF);
        g.fill(x, y + 1, x + 1, y + h - 1, 0xFF28007F);
        g.fill(x + w - 1, y + 1, x + w, y + h - 1, 0xFF28007F);
    }

    /**
     * 按像素宽度折行（保留原文换行），中英文通用的逐字符折行，用于浮窗里的长文本。
     *
     * <h2>折行时必须把 {@code §} 格式码带到下一行</h2>
     * 调用点普遍是「前缀一个颜色码 + 一整段文字」（例如 {@code "§7" + 说明}）。
     * 如果只按字符切，颜色码留在第一行末尾，后面几行就没有任何格式码了 ——
     * 渲染出来是<b>默认白色</b>，在深色浮窗上看起来像「第二行颜色变了」。
     * 所以这里跟踪当前生效的颜色与样式，每开一行都重新写一遍。
     */
    static List<String> wrap(Font font, String text, int maxWidth) {
        List<String> out = new java.util.ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        for (String para : text.split("\n", -1)) {
            if (para.isEmpty()) { out.add(""); continue; }

            StringBuilder color = new StringBuilder();
            StringBuilder styles = new StringBuilder();
            StringBuilder line = new StringBuilder();
            // 本行已有的可见字符数：只有它 > 0 才允许折行，否则「前缀 + 一个超宽字符」会反复空折
            int visible = 0;

            for (int i = 0; i < para.length(); i++) {
                char c = para.charAt(i);

                if (c == '§' && i + 1 < para.length()) {
                    char code = Character.toLowerCase(para.charAt(i + 1));
                    if ((code >= '0' && code <= '9') || (code >= 'a' && code <= 'f')) {
                        color.setLength(0);
                        color.append('§').append(para.charAt(i + 1));
                    } else if (code == 'r') {
                        color.setLength(0);
                        styles.setLength(0);
                    } else if (code == 'l' || code == 'o' || code == 'n' || code == 'm' || code == 'k') {
                        if (styles.indexOf("§" + code) < 0) styles.append('§').append(code);
                    }
                    line.append(c).append(para.charAt(i + 1));
                    i++;
                    continue;
                }

                if (visible > 0 && font.width(line.toString() + c) > maxWidth) {
                    out.add(line.toString());
                    line.setLength(0);
                    line.append(color).append(styles);
                    visible = 0;
                }
                line.append(c);
                visible++;
            }
            if (visible > 0) out.add(line.toString());
        }
        return out;
    }

    /** 末尾省略号截断。 */
    static String ellipsize(Font font, String text, int maxWidth) {
        if (text == null) return "";
        if (font.width(text) <= maxWidth) return text;
        return font.plainSubstrByWidth(text, Math.max(4, maxWidth - font.width("…"))) + "…";
    }

    /** 数值格式化：整数不带小数，小数最多保留 4 位并去掉尾随 0。 */
    static String amount(double v) {
        if (!Double.isFinite(v)) return String.valueOf(v);
        if (v == Math.rint(v) && Math.abs(v) < 1e9) return String.valueOf((long) v);
        String s = String.format(java.util.Locale.ROOT, "%.4f", v);
        s = s.replaceAll("0+$", "");
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s;
    }
}
