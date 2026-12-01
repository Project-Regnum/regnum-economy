package dev.regnum.economy.client;

import dev.sakhno.regnum.nations.client.ui.KingdomUi;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

/** One compact catalogue row: item icon, name and price. Focusable and narrated like a button. */
final class ListingRow extends AbstractButton {
    static final int HEIGHT = 18;
    private final ItemStack item;
    private final Component name;
    private final Component price;
    private final Runnable action;
    private final boolean selected;

    ListingRow(int x, int y, int width, ItemStack item, Component name, Component price, boolean selected, Runnable action) {
        super(x, y, width, HEIGHT, Component.empty().append(name).append(" · ").append(price));
        this.item = item;
        this.name = name;
        this.price = price;
        this.action = action;
        this.selected = selected;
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
        int border = selected ? KingdomUi.GOLD : isHoveredOrFocused() && active ? KingdomUi.SELECTED : KingdomUi.BORDER;
        graphics.fill(getX(), getY(), right, bottom, border);
        graphics.fill(getX() + 1, getY() + 1, right - 1, bottom - 1,
                selected ? KingdomUi.HOVER : isHoveredOrFocused() && active ? KingdomUi.HOVER : KingdomUi.RECESS);
        graphics.renderItem(item, getX() + 1, getY() + 1);
        int priceWidth = Math.min(font.width(price), width / 2);
        String fittedPrice = KingdomUi.ellipsize(font, price, priceWidth);
        int priceX = right - 4 - font.width(fittedPrice);
        graphics.drawString(font, fittedPrice, priceX, getY() + 5, active ? KingdomUi.GOLD : KingdomUi.MUTED, false);
        int nameX = getX() + 20;
        graphics.drawString(font, KingdomUi.ellipsize(font, name, priceX - nameX - 4), nameX, getY() + 5,
                active ? KingdomUi.INK : KingdomUi.MUTED, false);
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
    }
}
