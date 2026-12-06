package dev.regnum.economy.client;

import dev.sakhno.regnum.ui.client.RegnumUi;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import java.util.function.Supplier;

/** One compact catalogue row: item icon, name and price. Focusable and narrated like a button. */
final class ListingRow extends AbstractButton {
    static final int HEIGHT = 18;
    private final ItemStack item;
    private final Component name;
    private final Component price;
    private final Runnable action;
    private final boolean selected;
    private final Supplier<Component> detail;
    private final boolean mutedPrice;

    ListingRow(int x, int y, int width, ItemStack item, Component name, Component price, boolean selected, Runnable action) {
        this(x, y, width, item, name, price, selected, action, null, false);
    }

    ListingRow(int x, int y, int width, ItemStack item, Component name, Component price, boolean selected,
               Runnable action, Supplier<Component> detail) {
        this(x, y, width, item, name, price, selected, action, detail, false);
    }

    ListingRow(int x, int y, int width, ItemStack item, Component name, Component price, boolean selected,
               Runnable action, Supplier<Component> detail, boolean mutedPrice) {
        super(x, y, width, HEIGHT, Component.empty().append(name).append(" · ").append(price));
        this.item = item;
        this.name = name;
        this.price = price;
        this.action = action;
        this.selected = selected;
        this.detail = detail;
        this.mutedPrice = mutedPrice;
    }

    ItemStack item() { return item; }

    @Override
    public void onPress() {
        action.run();
    }

    @Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        var font = Minecraft.getInstance().font;
        int right = getX() + width, bottom = getY() + height;
        int border = selected ? RegnumUi.GOLD : isHoveredOrFocused() && active ? RegnumUi.SELECTED : RegnumUi.BORDER;
        graphics.fill(getX(), getY(), right, bottom, border);
        graphics.fill(getX() + 1, getY() + 1, right - 1, bottom - 1,
                selected ? RegnumUi.HOVER : isHoveredOrFocused() && active ? RegnumUi.HOVER : RegnumUi.RECESS);
        graphics.renderItem(item, getX() + 1, getY() + 1);
        // The name gets the space first: a long price yields to the name, and the tooltip keeps the exact amount.
        int nameRoom = width - 20 - 8;
        int priceWidth = Math.min(font.width(price), Math.max(width / 3, nameRoom - font.width(name) - 6));
        String fittedPrice = RegnumUi.ellipsize(font, price, Math.min(priceWidth, width / 2));
        int priceX = right - 4 - font.width(fittedPrice);
        int textY = getY() + (detail == null ? 5 : 1);
        graphics.drawString(font, fittedPrice, priceX, textY, active && !mutedPrice ? RegnumUi.GOLD : RegnumUi.MUTED, false);
        int nameX = getX() + 20;
        graphics.drawString(font, RegnumUi.ellipsize(font, name, priceX - nameX - 4), nameX, textY,
                active ? RegnumUi.INK : RegnumUi.MUTED, false);
        if (detail != null) graphics.drawString(font, RegnumUi.ellipsize(font, detail.get(), right - nameX - 4),
                nameX, getY() + 9, RegnumUi.MUTED, false);
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
    }
}
