package dev.regnum.economy.client;

import dev.sakhno.regnum.ui.client.RegnumUi;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;

/** One numbered dialogue reply. The primary reply is drawn in gold. Focusable and narrated like a button. */
final class ReplyRow extends AbstractButton {
    private final int number;
    private final boolean primary;
    private final Runnable action;

    ReplyRow(int x, int y, int width, int height, int number, Component label, boolean primary, Runnable action) {
        super(x, y, width, height, label);
        this.number = number;
        this.primary = primary;
        this.action = action;
        var font = Minecraft.getInstance().font;
        if (font.width(label) > width - labelOffset() - 6) setTooltip(Tooltip.create(label));
    }

    private int labelOffset() { return getHeight() + 6; }

    @Override public void onPress() { action.run(); }

    @Override
    protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float delta) {
        var font = Minecraft.getInstance().font;
        int x = getX(), y = getY(), right = x + width, bottom = y + height;
        boolean lit = active && isHoveredOrFocused();
        int border = !active ? RegnumUi.BORDER : lit ? RegnumUi.SELECTED : primary ? RegnumUi.GOLD : RegnumUi.BORDER;
        g.fill(x, y, right, bottom, border);
        g.fill(x + 1, y + 1, right - 1, bottom - 1, lit ? RegnumUi.HOVER : RegnumUi.RECESS);
        // Number badge: the key that chooses this reply.
        int badge = height - 2;
        g.fill(x + 1, y + 1, x + 1 + badge, bottom - 1, primary && active ? 0xff3b3322 : RegnumUi.PANEL);
        String digit = Integer.toString(number);
        int textY = y + (height - font.lineHeight) / 2 + 1;
        g.drawString(font, digit, x + 1 + (badge - font.width(digit)) / 2, textY,
                !active ? RegnumUi.MUTED : primary ? RegnumUi.GOLD : RegnumUi.INK, false);
        int labelX = x + labelOffset();
        g.drawString(font, RegnumUi.ellipsize(font, getMessage(), right - labelX - 6), labelX, textY,
                !active ? RegnumUi.MUTED : primary ? RegnumUi.GOLD : RegnumUi.INK, false);
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
    }
}
