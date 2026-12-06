package dev.regnum.economy.client;

import dev.regnum.economy.npc.NpcPackets;
import dev.regnum.economy.npc.NpcPackets.ShopAction;
import dev.regnum.economy.npc.NpcPackets.ShopView;
import dev.sakhno.regnum.ui.client.RegnumUi;
import dev.sakhno.regnum.ui.client.RoyalGraphics;
import dev.sakhno.regnum.ui.client.UiFormats;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

/**
 * Catalogue and review layout for merchant and buyer NPCs. Every control maps to a server-issued
 * action; the client never decides terms, prices or lot counts on its own.
 */
final class NpcShopPanel {
    private static final List<ShopAction> NAVIGATION = List.of(ShopAction.PREVIOUS, ShopAction.NEXT);
    private static final int LIST_TOP = 18;
    private static final int PANEL_HEIGHT = 113;

    private final Font font;
    private final NpcPackets.Page page;
    private final NpcPackets.Shop shop;
    private final RegnumUi.FolioBounds bounds;
    private final int top;
    private final int listWidth;
    private final int detailX;
    private final List<ClippedText> clipped = new ArrayList<>();
    private final List<ListingRow> rows = new ArrayList<>();
    private int feedbackWidth;

    NpcShopPanel(Font font, NpcPackets.Page page, RegnumUi.FolioBounds bounds) {
        this.font = font;
        this.page = page;
        this.shop = page.shop();
        this.bounds = bounds;
        top = bounds.y() + 52;
        // Roomy folios give item names more space; the detail panel needs about 180 pixels.
        listWidth = bounds.contentWidth() >= 360 ? bounds.contentWidth() / 2 : bounds.contentWidth() * 9 / 20;
        detailX = bounds.left() + listWidth + RegnumUi.GAP;
        feedbackWidth = bounds.contentWidth();
    }

    List<AbstractButton> buttons(IntConsumer select, Runnable close, boolean pending) {
        List<AbstractButton> buttons = new ArrayList<>();
        rows.clear();
        int left = bounds.left();
        int footer = bounds.footerY();
        if (shop.review()) {
            int column = (bounds.contentWidth() - RegnumUi.GAP) / 2;
            buttons.add(button(ShopAction.CANCEL, left, footer, column, npc("cancel"), select, pending));
            int stepperX = bounds.right() - 10 - RegnumUi.CONTROL;
            buttons.add(button(ShopAction.MORE, stepperX, top + 36, RegnumUi.CONTROL, Component.literal("+"), select, pending));
            buttons.add(button(ShopAction.LESS, stepperX - 44 - RegnumUi.CONTROL, top + 36, RegnumUi.CONTROL,
                    Component.literal("−"), select, pending));
            buttons.add(button(ShopAction.CONFIRM, bounds.right() - column, footer, column,
                    shopText(shop.view() == ShopView.PURCHASE ? "confirm_buy" : "confirm_sell"), select, pending));
            return buttons;
        }

        for (int i = 0; i < shop.listings().size(); i++) {
            int index = shop.actions().indexOf(ShopAction.LISTINGS.get(i));
            var item = shop.listings().get(i);
            Component name = index >= 0 ? page.choices().get(index) : item.getHoverName();
            long price = shop.price(i);
            int listingStock = shop.stock(i);
            boolean outOfStock = shop.view() == ShopView.CATALOGUE && price > 0 && listingStock == 0;
            var row = new ListingRow(left + 6, top + LIST_TOP + i * ListingRow.HEIGHT, listWidth - 12, item, name,
                    price == 0 ? shopText("disabled_short") : CoinText.compact(price), i == shop.selected(),
                    () -> select.accept(index), null, outOfStock);
            row.active = index >= 0 && !pending;
            if (outOfStock) {
                row.setTooltip(Tooltip.create(CoinText.exact(price).copy().append(" · ").append(shopText("out_of_stock"))));
            } else if (price > 0 && listingStock > 0) {
                row.setTooltip(Tooltip.create(CoinText.exact(price).copy().append(" · ").append(shopText("in_stock", listingStock))));
            } else if (price > 0) {
                row.setTooltip(Tooltip.create(CoinText.exact(price)));
            }
            rows.add(row);
            buttons.add(row);
        }
        if (!shop.listings().isEmpty()) {
            int actionWidth = Math.min(96, (bounds.right() - detailX - 18) / 2);
            int x = bounds.right() - actionWidth - 8;
            if (shop.view() == ShopView.CATALOGUE) {
                buttons.add(button(ShopAction.BUY, x, top + 48, actionWidth, shopText("buy_lot"), select, pending));
            }
            buttons.add(button(ShopAction.SELL, x, top + saleOffset(), actionWidth, shopText("sell_lot"), select, pending));
        }
        int again = shop.actions().indexOf(ShopAction.AGAIN);
        if (again >= 0) {
            Component label = page.choices().get(again);
            int width = Math.min(bounds.contentWidth() / 2, font.width(label) + 32);
            buttons.add(button(ShopAction.AGAIN, bounds.right() - width, bounds.footerY() - 26, width, label, select, pending));
            feedbackWidth = bounds.contentWidth() - width - RegnumUi.GAP;
        }

        // Back to the dialogue and Close are banner controls (NpcScreen). Page buttons appear only when needed.
        if (shop.pages() > 1) {
            int column = (bounds.contentWidth() - RegnumUi.GAP * 3) / 4;
            for (int i = 0; i < NAVIGATION.size(); i++) {
                ShopAction action = NAVIGATION.get(i);
                if (shop.actions().contains(action)) {
                    int x = action == ShopAction.PREVIOUS ? left : bounds.right() - column;
                    buttons.add(button(action, x, footer, column,
                            shopText(action == ShopAction.PREVIOUS ? "previous" : "next"), select, pending));
                }
            }
        }
        return buttons;
    }

    private RegnumUi.RoyalButton button(ShopAction action, int x, int y, int width, Component fallback,
                                         IntConsumer select, boolean pending) {
        int index = shop.actions().indexOf(action);
        Component label = index >= 0 ? page.choices().get(index) : fallback;
        var style = switch (action) {
            case BUY, CONFIRM, AGAIN -> RegnumUi.ButtonStyle.PRIMARY;
            default -> RegnumUi.ButtonStyle.NORMAL;
        };
        var button = new RegnumUi.RoyalButton(x, y, width, label, ignored -> select.accept(index), style);
        button.active = index >= 0 && !pending;
        Component issue = action == ShopAction.BUY ? shop.buyIssue() : action == ShopAction.SELL ? shop.sellIssue() : Component.empty();
        if (action == ShopAction.LESS || action == ShopAction.MORE) {
            issue = shopText(action == ShopAction.LESS ? "fewer_lots" : "more_lots");
        }
        if (!issue.equals(Component.empty())) button.setTooltip(Tooltip.create(issue));
        return button;
    }

    void render(GuiGraphics graphics, Component pending) {
        clipped.clear();
        int left = bounds.left();
        int right = bounds.right();
        int header = bounds.y() + 37;
        String heading = switch (shop.view()) {
            case BUYER -> "buyer";
            case CATALOGUE -> "catalogue";
            case PURCHASE -> "purchase";
            case SALE -> "sale";
        };
        NpcPortrait.face(graphics, page.speaker().appearance(), left - 1, header - 3, 14, 14);
        line(graphics, shopText(heading), left + 16, header, listWidth - 16, RegnumUi.GOLD);
        Component wallet = shopText("wallet_compact", CoinText.compact(shop.wallet()));
        int walletWidth = Math.min(font.width(wallet), bounds.contentWidth() - listWidth - RegnumUi.GAP);
        line(graphics, wallet, right - walletWidth, header, walletWidth, RegnumUi.INK);

        if (shop.review()) renderReview(graphics);
        else if (!shop.listings().isEmpty()) renderCatalogue(graphics);

        Component message = pending.equals(Component.empty()) ? page.body() : pending;
        if (!message.equals(Component.empty())) {
            int y = shop.listings().isEmpty() && !shop.review() ? top + 8 : bounds.footerY() - 26;
            var lines = font.split(message, feedbackWidth);
            for (int i = 0; i < Math.min(2, lines.size()); i++) {
                graphics.drawString(font, lines.get(i), left, y + 10 * i, RegnumUi.GOLD, false);
            }
            if (lines.size() > 2) clipped.add(new ClippedText(message, left, y, feedbackWidth, 20));
        }
    }

    private void renderCatalogue(GuiGraphics graphics) {
        int left = bounds.left();
        int right = bounds.right();
        RoyalGraphics.panel(graphics, left, top, listWidth, PANEL_HEIGHT);
        RoyalGraphics.panel(graphics, detailX, top, right - detailX, PANEL_HEIGHT);
        line(graphics, shopText("page", shop.page(), shop.pages()), left + 9, top + 7, listWidth - 18, RegnumUi.MUTED);

        int x = detailX + 9;
        int width = right - x - 9;
        int headerX = detailX + 8;
        int headerY = top + 7;
        int headerW = right - detailX - 16;
        int headerH = 26;
        graphics.fill(headerX, headerY, headerX + headerW, headerY + headerH, RegnumUi.BORDER);
        graphics.fill(headerX + 1, headerY + 1, headerX + headerW - 1, headerY + headerH - 1, RegnumUi.RECESS);
        if (!page.item().isEmpty()) graphics.renderItem(page.item(), headerX + 4, headerY + 5);
        line(graphics, page.item().getHoverName(), headerX + 24, headerY + 4, headerW - 29, RegnumUi.INK);
        line(graphics, shopText("lot_stock", shop.quantity(), shop.stock()), headerX + 24, headerY + 15, headerW - 29, RegnumUi.MUTED);
        line(graphics, shopText("matching", shop.matching()), x, top + 37, width, RegnumUi.MUTED);
        if (shop.view() == ShopView.CATALOGUE) {
            renderTerms(graphics, x, width, top + 48, "cost", shop.ask(), shop.buyIssue(), RegnumUi.GOLD);
        }
        renderTerms(graphics, x, width, top + saleOffset(), "payout", shop.bid(), shop.sellIssue(), RegnumUi.INK);
    }

    private void renderTerms(GuiGraphics graphics, int x, int width, int y, String label, long price, Component issue, int accent) {
        graphics.fill(x, y - 3, x + width, y - 2, RegnumUi.BORDER);
        line(graphics, shopText(label), x, y + 1, width / 2 - 4, RegnumUi.MUTED);
        line(graphics, price == 0 ? shopText("disabled") : npc("merchant.copper", Long.toString(price)),
                x, y + 11, width / 2 - 4, accent);
        if (price > 0 && !issue.equals(Component.empty())) {
            line(graphics, issue, x, y + 22, width, RegnumUi.ERROR);
        }
    }

    private int saleOffset() { return shop.view() == ShopView.BUYER ? 55 : 79; }

    Component narration() {
        var message = shopText("wallet", Long.toString(shop.wallet())).copy().append(". ");
        if (!page.item().isEmpty()) {
            message.append(page.item().getHoverName()).append(". ");
            if (shop.review()) {
                boolean purchase = shop.view() == ShopView.PURCHASE;
                message.append(shopText("lots", shop.lots(), shop.maxLots())).append(". ")
                        .append(shopText("quantity", shop.quantity())).append(". ")
                        .append(shopText(purchase ? "total_cost" : "total_payout", UiFormats.number(purchase ? shop.ask() : shop.bid())));
            } else {
                message.append(shopText("lot_stock", shop.quantity(), shop.stock())).append(". ")
                        .append(shopText("matching", shop.matching())).append(". ");
                if (shop.view() == ShopView.CATALOGUE) narrateTerms(message, "cost", shop.ask(), shop.buyIssue());
                narrateTerms(message, "payout", shop.bid(), shop.sellIssue());
            }
        }
        return message.append(". ").append(page.body());
    }

    private void narrateTerms(net.minecraft.network.chat.MutableComponent message, String label, long price, Component issue) {
        message.append(shopText(label)).append(" ")
                .append(price == 0 ? shopText("disabled") : npc("merchant.copper", Long.toString(price)))
                .append(". ").append(issue).append(". ");
    }

    private void renderReview(GuiGraphics graphics) {
        int left = bounds.left();
        int right = bounds.right();
        int x = left + 39;
        int width = right - x - 10;
        boolean purchase = shop.view() == ShopView.PURCHASE;
        RoyalGraphics.panel(graphics, left, top, right - left, 96);
        icon(graphics, page.item(), left + 10, top + 8);
        line(graphics, page.item().getHoverName(), x, top + 14, width, RegnumUi.INK);
        int stepperRight = right - 10 - RegnumUi.CONTROL;
        int valueLeft = stepperRight - 44;
        line(graphics, shopText("lots_label"), left + 10, top + 42, valueLeft - RegnumUi.CONTROL - left - 16, RegnumUi.MUTED);
        Component count = Component.literal(Integer.toString(shop.lots()));
        graphics.drawString(font, count, valueLeft + (44 - font.width(count)) / 2, top + 42, RegnumUi.INK, false);
        line(graphics, shopText("max_lots", shop.maxLots()), left + 10, top + 52, valueLeft - RegnumUi.CONTROL - left - 16,
                RegnumUi.MUTED);
        graphics.fill(left + 10, top + 62, right - 10, top + 63, RegnumUi.BORDER);
        line(graphics, shopText("quantity", shop.quantity()), left + 10, top + 67, right - left - 20, RegnumUi.INK);
        line(graphics, shopText(purchase ? "total_cost" : "total_payout", UiFormats.number(purchase ? shop.ask() : shop.bid())),
                left + 10, top + 79, right - left - 20, RegnumUi.GOLD);
    }

    private void icon(GuiGraphics graphics, ItemStack item, int x, int y) {
        graphics.fill(x, y, x + 20, y + 20, RegnumUi.BORDER);
        graphics.fill(x + 1, y + 1, x + 19, y + 19, RegnumUi.RECESS);
        graphics.renderItem(item, x + 2, y + 2);
    }

    private void line(GuiGraphics graphics, Component text, int x, int y, int width, int color) {
        if (width <= 0) return;
        graphics.drawString(font, RegnumUi.ellipsize(font, text, width), x, y, color, false);
        if (font.width(text) > width) clipped.add(new ClippedText(text, x, y, width, font.lineHeight));
    }

    void renderTooltip(GuiGraphics graphics, int x, int y) {
        for (var row : rows) {
            if (x >= row.getX() && x < row.getX() + 18 && y >= row.getY() && y < row.getY() + ListingRow.HEIGHT) {
                graphics.renderTooltip(font, row.item(), x, y);
                return;
            }
        }
        if (shop.review() && x >= bounds.left() + 10 && x < bounds.left() + 30 && y >= top + 8 && y < top + 28) {
            graphics.renderTooltip(font, page.item(), x, y);
            return;
        }
        for (var line : clipped) {
            if (x >= line.x && x < line.x + line.width && y >= line.y && y < line.y + line.height) {
                RegnumUi.tooltip(graphics, font, line.text, x, y);
                return;
            }
        }
    }

    private static Component npc(String key, Object... args) { return Component.translatable("npc.regnum-economy." + key, args); }
    private static Component shopText(String key, Object... args) { return npc("shop." + key, args); }
    private record ClippedText(Component text, int x, int y, int width, int height) { }
}
