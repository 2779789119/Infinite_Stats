package com.infinitestats.client.ui;

/**
 * 属性卡片与其内部按钮的命中判断。
 * <p>
 * 卡片列表的悬停判定原来在两个方法（内部属性 / 外部属性）里各写了一遍，
 * 删一行按钮就得多改两处、漏一处就是「内部能点、外部点不动」。
 * 这里只放几何：矩形判断和「卡片右侧按钮」的定位，配色与尺寸仍由调用方提供。
 */
public final class CardHit {

    /** 没命中任何按钮。 */
    public static final int NONE = 0;
    /** 左侧减号按钮。 */
    public static final int MINUS = 1;
    /** 右侧加号按钮。 */
    public static final int PLUS = 2;
    /** 开关型属性的胶囊开关。 */
    public static final int TOGGLE = 3;

    private CardHit() {}

    /** 点是否落在矩形内（右/下边界取开区间，避免两格交界处同时命中）。 */
    public static boolean inside(double mouseX, double mouseY, double x, double y, double width, double height) {
        return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }

    /**
     * 卡片右侧按钮的命中结果。
     * <p>
     * 开关型卡片只有一个胶囊开关，其余卡片是「减号 + 加号」两个并排按钮。
     * 按钮统一垂直居中于卡片，所以只需卡片的纵坐标与右边界。
     *
     * @return {@link #NONE} / {@link #MINUS} / {@link #PLUS} / {@link #TOGGLE}
     */
    public static int buttonAt(double mouseX, double mouseY, double cardY, double rightEdge, boolean toggle,
                               double cardHeight, double buttonWidth, double buttonHeight,
                               double toggleWidth, double toggleHeight) {
        if (toggle) {
            double x = rightEdge - toggleWidth - 2;
            double y = cardY + (cardHeight - toggleHeight) / 2.0;
            return inside(mouseX, mouseY, x, y, toggleWidth, toggleHeight) ? TOGGLE : NONE;
        }
        double buttonY = cardY + (cardHeight - buttonHeight) / 2.0;
        double minusX = rightEdge - buttonWidth * 2 - 4;
        double plusX = minusX + buttonWidth + 4;
        if (inside(mouseX, mouseY, plusX, buttonY, buttonWidth, buttonHeight)) return PLUS;
        if (inside(mouseX, mouseY, minusX, buttonY, buttonWidth, buttonHeight)) return MINUS;
        return NONE;
    }
}
