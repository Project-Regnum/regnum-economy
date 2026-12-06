package dev.regnum.economy.client;

import dev.regnum.economy.npc.NpcPackets;
import dev.sakhno.regnum.ui.client.RegnumUi;
import dev.sakhno.regnum.ui.client.RoyalControlButton;
import dev.sakhno.regnum.ui.client.RoyalScreen;
import dev.sakhno.regnum.ui.client.RoyalGraphics;
import dev.sakhno.regnum.ui.client.RoyalGraphics.Icon;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.Util;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.FittingMultiLineTextWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.lwjgl.glfw.GLFW;

final class NpcScreen extends RoyalScreen {
    private NpcPackets.Page page;
    private RegnumUi.FolioBounds bounds;
    private final List<AbstractButton> choices = new ArrayList<>();
    private Paragraph paragraph;
    private NpcShopPanel shopPanel;
    private String displayName;
    private long sentAt;
    private Component feedback = Component.empty();
    private boolean timedOut;
    private GuiEventListener resizeFocus;
    /** Dialogue replies in display order, and the page choice each one sends. */
    private final List<ReplyRow> replies = new ArrayList<>();
    private final List<Integer> replyChoices = new ArrayList<>();
    private RegnumUi.RoyalButton headerBack;
    private int portraitX, portraitY, portraitW, portraitH, textX, speechY, speechH, infoY, statusY;

    NpcScreen(NpcPackets.Page page) {
        super(page.name());
        this.page = page;
    }

    void update(NpcPackets.Page replacement) {
        page = replacement;
        sentAt = 0;
        timedOut = false;
        feedback = Component.empty();
        paragraph = null;
        shopPanel = null;
        choices.clear();
        replies.clear();
        replyChoices.clear();
        rebuildWidgets();
    }

    @Override
    protected void repositionElements() {
        resizeFocus = getFocused();
        super.repositionElements();
    }

    @Override
    protected void init() {
        var focusedWidget = resizeFocus;
        resizeFocus = null;
        int focused = choices.indexOf(focusedWidget);
        boolean wasParagraph = focusedWidget != null && focusedWidget == paragraph;
        double offset = paragraph == null ? 0 : paragraph.offset();
        choices.clear();
        replies.clear();
        replyChoices.clear();
        headerBack = null;
        int maxHeight = page.shop() == null ? 280 : page.shop().review() ? 208 : 224;
        bounds = RegnumUi.folioBounds(width, height, 424, maxHeight);
        displayName = RegnumUi.ellipsize(font, page.name(), bounds.contentWidth());
        if (page.shop() != null) {
            shopPanel = new NpcShopPanel(font, page, bounds);
            choices.addAll(shopPanel.buttons(this::select, this::onClose, sentAt != 0));
            choices.forEach(this::addRenderableWidget);
            headerControls(page.shop().review() ? -1 : page.shop().actions().indexOf(NpcPackets.ShopAction.BACK));
            if (focused >= 0 && focused < choices.size() && choices.get(focused).active) {
                setInitialFocus(choices.get(focused));
            } else {
                choices.stream().filter(button -> button.active).findFirst().ifPresent(this::setInitialFocus);
            }
            return;
        }
        initConversation(focused, offset, wasParagraph);
    }

    /** Small icon controls in the title banner: the same place on every NPC page. */
    private void headerControls(int back) {
        int size = RegnumUi.CONTROL;
        int x = bounds.x() + bounds.width() - 12 - size;
        int y = bounds.y() + 7;
        var close = new RoyalControlButton(x, y, size, npc("close"), RoyalGraphics.Icon.CLOSE, true, ignored -> onClose());
        addRenderableWidget(close);
        if (back >= 0) {
            headerBack = addRenderableWidget(new RoyalControlButton(x - size - 4, y, size, page.choices().get(back),
                    RoyalGraphics.Icon.BACK, true, ignored -> select(back)));
            headerBack.active = sentAt == 0;
        }
    }

    /**
     * Dialogue layout: portrait and speech on top, labeled rows, then numbered replies read top to
     * bottom. Back and Close are banner controls, never replies.
     */
    private void initConversation(int focused, double offset, boolean wasParagraph) {
        headerControls(page.back() >= 0 && page.back() < page.choices().size() ? page.back() : -1);
        boolean tight = bounds.height() < 200;
        int left = bounds.left(), content = bounds.contentWidth();
        int top = bounds.y() + 34;
        statusY = bounds.y() + bounds.height() - 10 - font.lineHeight;
        int bottom = statusY - 3;
        for (int i = 0; i < page.choices().size(); i++) if (i != page.back()) replyChoices.add(i);
        int rows = replyChoices.size();
        int rowHeight = tight ? 14 : 18, rowGap = 2;
        int infoHeight = page.info().isEmpty() ? 0 : page.info().size() * 12 + 6;
        int repliesHeight = rows == 0 ? 0 : rows * rowHeight + (rows - 1) * rowGap;
        int block = bottom - top - repliesHeight - infoHeight - (rows == 0 ? 0 : RegnumUi.GAP) - (infoHeight == 0 ? 0 : RegnumUi.GAP);
        if (block < 40 && rows > 0) {
            rowHeight = 12;
            rowGap = 1;
            repliesHeight = rows * rowHeight + (rows - 1) * rowGap;
            block = bottom - top - repliesHeight - infoHeight - RegnumUi.GAP * 2;
        }
        int available = Math.max(30, block);
        portraitH = Math.min(available, tight ? 48 : 84);
        portraitW = Math.max(24, portraitH * 3 / 4);
        portraitX = left;
        portraitY = top;
        textX = left + portraitW + 8;
        speechY = top + 23;
        // The speech box fits its text: at least down to the portrait's foot, at most the space left (then it scrolls).
        int minimum = font.lineHeight + 8;
        int wanted = font.split(page.body(), bounds.right() - textX - 16).size() * font.lineHeight + 8;
        speechH = Math.clamp(wanted, Math.max(minimum, portraitH - 23), Math.max(minimum, available - 23));
        block = Math.max(portraitH, 23 + speechH);
        paragraph = addRenderableWidget(new Paragraph(font, textX + 5, speechY + 4, bounds.right() - textX - 10,
                speechH - 8, page.body()));
        paragraph.offset(offset);
        infoY = top + Math.max(block, speechY + speechH - top) + RegnumUi.GAP;
        int y = infoY + infoHeight + (infoHeight == 0 ? 0 : RegnumUi.GAP);
        for (int i = 0; i < rows; i++) {
            int choice = replyChoices.get(i);
            var row = addRenderableWidget(new ReplyRow(left, y, content, rowHeight, i + 1, page.choices().get(choice),
                    choice == page.primary(), () -> select(choice)));
            row.active = sentAt == 0;
            replies.add(row);
            choices.add(row);
            y += rowHeight + rowGap;
        }
        if (wasParagraph) setInitialFocus(paragraph);
        else if (focused >= 0 && focused < choices.size()) setInitialFocus(choices.get(focused));
        else if (!replies.isEmpty()) {
            int primary = replyChoices.indexOf(page.primary());
            setInitialFocus(replies.get(primary >= 0 ? primary : 0));
        } else if (headerBack != null) setInitialFocus(headerBack);
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if (shopPanel == null && key >= GLFW.GLFW_KEY_1 && key <= GLFW.GLFW_KEY_8) {
            int reply = key - GLFW.GLFW_KEY_1;
            if (reply < replies.size() && replies.get(reply).active) {
                replies.get(reply).onPress();
                return true;
            }
        }
        return super.keyPressed(key, scan, modifiers);
    }

    private static MutableComponent npc(String key, Object... args) {
        return Component.translatable("npc.regnum-economy." + key, args);
    }

    /** Replaces sending in the offline UI checks, which have no server connection. Null in the game. */
    private java.util.function.IntConsumer testSelect;

    private void select(int choice) {
        if (sentAt != 0 || testSelect == null && !ClientPlayNetworking.canSend(NpcPackets.Select.TYPE)) return;
        sentAt = Util.getMillis();
        feedback = Component.translatable("npc.regnum-economy.pending");
        choices.forEach(control -> control.active = false);
        if (headerBack != null) headerBack.active = false;
        if (testSelect != null) testSelect.accept(choice);
        else ClientPlayNetworking.send(new NpcPackets.Select(page.token(), choice, ""));
    }

    @Override
    public void tick() {
        if (sentAt != 0 && !timedOut && Util.getMillis() - sentAt >= 8_000) {
            timedOut = true;
            feedback = Component.translatable("npc.regnum-economy.reopen");
        }
    }


    @Override public Component getNarrationMessage() {
        var message = page.name().copy().append(". ").append(page.role()).append(". ");
        if (!page.speaker().affiliation().getString().isEmpty()) message.append(page.speaker().affiliation()).append(". ");
        if (page.shop() != null) return message.append(shopPanel.narration()).append(". ").append(feedback);
        message.append(page.body()).append(". ");
        for (var row : page.info()) {
            message.append(row.label()).append(": ").append(row.coins() >= 0 ? CoinText.exact(row.coins()) : row.value()).append(". ");
        }
        for (int i = 0; i < replies.size(); i++) {
            message.append(npc("reply_key", i + 1)).append(": ").append(replies.get(i).getMessage()).append(". ");
        }
        return message.append(feedback);
    }


    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        graphics.fill(0, 0, width, height, RegnumUi.BACKGROUND);
        EconomyArt.folio(graphics, font, page.name(), bounds.x(), bounds.y(), bounds.width(), bounds.height(),
                Icon.COINS, EconomyArt.MARKET);
        if (shopPanel == null) {
            renderConversation(graphics, mouseX, mouseY, delta);
            return;
        }
        shopPanel.render(graphics, feedback);
        super.render(graphics, mouseX, mouseY, delta);
        shopPanel.renderTooltip(graphics, mouseX, mouseY);
        if (!displayName.equals(page.name().getString()) && mouseX >= bounds.left() && mouseX <= bounds.right() - 50
                && mouseY >= bounds.y() + 8 && mouseY <= bounds.y() + 26) {
            RegnumUi.tooltip(graphics, font, page.name(), mouseX, mouseY);
        }
    }

    private void renderConversation(GuiGraphics g, int mouseX, int mouseY, float delta) {
        NpcPortrait.draw(g, page.speaker().entity(), page.speaker().appearance(), portraitX, portraitY, portraitW, portraitH,
                mouseX, mouseY);
        int width = bounds.right() - textX;
        RoyalGraphics.line(g, font, page.role(), textX, portraitY + 1, width, RegnumUi.GOLD);
        RoyalGraphics.line(g, font, page.speaker().affiliation(), textX, portraitY + 12, width, RegnumUi.MUTED);
        // Ruled speech panel.
        g.fill(textX, speechY, bounds.right(), speechY + speechH, RegnumUi.BORDER);
        g.fill(textX + 1, speechY + 1, bounds.right() - 1, speechY + speechH - 1, RegnumUi.RECESS);
        for (int rule = speechY + 4 + font.lineHeight + 1; rule < speechY + speechH - 3; rule += font.lineHeight) {
            g.fill(textX + 4, rule, bounds.right() - 4, rule + 1, 0x30595c4a);
        }
        g.fill(textX - 4, speechY + 6, textX + 1, speechY + 7, RegnumUi.BORDER);
        int y = infoY;
        int left = bounds.left(), right = bounds.right();
        Component hover = null;
        for (var row : page.info()) {
            int labelWidth = Math.min(font.width(row.label()), (right - left) / 2 - 4);
            RoyalGraphics.line(g, font, row.label(), left + 4, y + 2, labelWidth, RegnumUi.MUTED);
            Component value = row.coins() >= 0 ? CoinText.compact(row.coins()) : row.value();
            int valueWidth = Math.min(font.width(value), right - left - labelWidth - 16);
            RoyalGraphics.line(g, font, value, right - 4 - valueWidth, y + 2, valueWidth,
                    row.coins() >= 0 ? RegnumUi.GOLD : RegnumUi.INK);
            g.fill(left, y + 11, right, y + 12, 0x60595c4a);
            if (mouseY >= y && mouseY < y + 12 && mouseX >= left && mouseX < right) {
                if (row.coins() >= 0) hover = CoinText.exact(row.coins());
                else if (font.width(value) > valueWidth) hover = value;
            }
            y += 12;
        }
        if (sentAt != 0) {
            RegnumUi.feedback(g, font, feedback, left, statusY, bounds.contentWidth(),
                    timedOut ? RegnumUi.Feedback.ERROR : RegnumUi.Feedback.NEUTRAL);
        }
        super.render(g, mouseX, mouseY, delta);
        if (hover != null) RegnumUi.tooltip(g, font, hover, mouseX, mouseY);
        else if (!displayName.equals(page.name().getString()) && mouseX >= bounds.left() && mouseX <= bounds.right() - 50
                && mouseY >= bounds.y() + 8 && mouseY <= bounds.y() + 26) {
            RegnumUi.tooltip(g, font, page.name(), mouseX, mouseY);
        } else if (mouseX >= textX && mouseX < bounds.right() && mouseY >= portraitY + 10 && mouseY < portraitY + 21
                && font.width(page.speaker().affiliation()) > width) {
            RegnumUi.tooltip(g, font, page.speaker().affiliation(), mouseX, mouseY);
        }
    }

    private static final class Paragraph extends FittingMultiLineTextWidget {
        Paragraph(Font font, int x, int y, int width, int height, Component message) {
            super(x, y, width, height, message, font);
            setColor(RegnumUi.INK);
        }

        @Override protected void renderBackground(GuiGraphics graphics) {
            if (showingScrollBar() || isFocused()) {
                RegnumUi.panel(graphics, getX() - 1, getY() - 1, getRight() + 1, getBottom() + 1);
            }
        }

        double offset() { return scrollAmount(); }
        void offset(double saved) { setScrollAmount(saved); }
    }

}
