package dev.regnum.economy.client;

import dev.regnum.economy.npc.NpcPackets;
import dev.regnum.economy.npc.RegnumNpc;
import dev.sakhno.regnum.nations.client.ui.KingdomUi;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.Util;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.FittingMultiLineTextWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

final class NpcScreen extends Screen {
    private NpcPackets.Page page;
    private KingdomUi.FolioBounds bounds;
    private final List<AbstractButton> choices = new ArrayList<>();
    private EditBox input;
    /** Labeled offer fields (quantity, ask, bid). The server still receives "quantity ask bid". */
    private final List<EditBox> form = new ArrayList<>();
    private final List<Component> formLabels = new ArrayList<>();
    private Paragraph paragraph;
    private NpcShopPanel shopPanel;
    private int itemX;
    private int itemY;
    private String displayName;
    private long sentAt;
    private Component feedback = Component.empty();
    private boolean timedOut;
    private GuiEventListener resizeFocus;

    NpcScreen(NpcPackets.Page page) {
        super(page.name());
        this.page = page;
    }

    void update(NpcPackets.Page replacement) {
        page = replacement;
        sentAt = 0;
        timedOut = false;
        feedback = Component.empty();
        input = null;
        paragraph = null;
        shopPanel = null;
        choices.clear();
        form.clear();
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
        boolean wasInput = focusedWidget != null && focusedWidget == input;
        boolean wasParagraph = focusedWidget != null && focusedWidget == paragraph;
        String value = input == null ? page.inputValue() : input.getValue();
        String formValue = form.isEmpty() ? page.inputValue() : formValue();
        int focusedField = form.indexOf(focusedWidget);
        double offset = paragraph == null ? 0 : paragraph.offset();
        choices.clear();
        input = null;
        form.clear();
        formLabels.clear();
        int maxHeight = page.shop() == null ? 280 : page.shop().review() ? 208 : 224;
        bounds = KingdomUi.folioBounds(width, height, 424, maxHeight);
        int left = bounds.left(), content = bounds.contentWidth();
        displayName = KingdomUi.ellipsize(font, page.name(), content);
        if (page.shop() != null) {
            shopPanel = new NpcShopPanel(font, page, bounds);
            choices.addAll(shopPanel.buttons(this::select, this::onClose, sentAt != 0));
            choices.forEach(this::addRenderableWidget);
            if (focused >= 0 && focused < choices.size() && choices.get(focused).active) {
                setInitialFocus(choices.get(focused));
            } else {
                choices.stream().filter(button -> button.active).findFirst().ifPresent(this::setInitialFocus);
            }
            return;
        }
        int count = page.choices().size() + 1;
        int stride = KingdomUi.CONTROL + KingdomUi.GAP;
        int actionsTop = bounds.footerY() - (Math.ceilDiv(count, 2) - 1) * stride;
        int bodyTop = bounds.y() + 54;
        itemX = left + 4;
        itemY = bodyTop + 5;
        int itemSpace = page.item().isEmpty() ? 0 : 30;
        boolean offerForm = page.form() != NpcPackets.FORM_NONE && page.inputLimit() > 0;
        int fieldSpace = offerForm ? stride + 12 : page.inputLimit() > 0 ? stride : 0;
        int bodyHeight = Math.max(12, actionsTop - bodyTop - fieldSpace - 19);
        paragraph = addRenderableWidget(new Paragraph(font, left + itemSpace, bodyTop, content - itemSpace - 7,
                bodyHeight, page.body()));
        paragraph.offset(offset);

        if (offerForm) {
            buildForm(left, actionsTop - stride, content, formValue);
        } else if (page.inputLimit() > 0) {
            input = addRenderableWidget(KingdomUi.field(font, left, actionsTop - stride, content, page.inputHint()));
            input.setMaxLength(Math.clamp(page.inputLimit(), 1, RegnumNpc.DIALOGUE_LIMIT));
            input.setHint(page.inputHint());
            input.setValue(value);
            input.setEditable(sentAt == 0);
        }
        int column = (content - KingdomUi.GAP) / 2;
        for (int index = 0; index < count; index++) {
            boolean close = index == count - 1;
            int x = left + (index % 2) * (column + KingdomUi.GAP);
            int y = actionsTop + index / 2 * stride;
            int buttonWidth = close && index % 2 == 0 ? content : (index % 2 == 0 ? column : content - column - KingdomUi.GAP);
            int selection = index;
            Component label = close ? Component.translatable("npc.regnum-economy.close") : page.choices().get(index);
            var style = !close && index == page.primary() ? KingdomUi.ButtonStyle.PRIMARY : KingdomUi.ButtonStyle.NORMAL;
            var button = addRenderableWidget(new KingdomUi.RoyalButton(x, y, buttonWidth, label,
                    ignored -> { if (close) onClose(); else select(selection); }, style));
            if (font.width(label) > buttonWidth - 12) button.setTooltip(Tooltip.create(label));
            button.active = close || sentAt == 0;
            choices.add(button);
        }
        if (wasParagraph) setInitialFocus(paragraph);
        else if (focusedField >= 0 && focusedField < form.size()) setInitialFocus(form.get(focusedField));
        else if (!form.isEmpty() && focused < 0) setInitialFocus(form.getFirst());
        else if (wasInput && input != null) setInitialFocus(input);
        else if (focused >= 0 && focused < choices.size()) setInitialFocus(choices.get(focused));
        else setInitialFocus(input == null ? choices.getFirst() : input);
    }

    private void buildForm(int left, int y, int content, String value) {
        boolean buyer = page.form() == NpcPackets.FORM_BUYER_OFFER;
        String[] terms = value.strip().split(" +");
        List<String> keys = buyer ? List.of("quantity", "bid") : List.of("quantity", "ask", "bid");
        int columns = keys.size();
        int width = (content - KingdomUi.GAP * (columns - 1)) / columns;
        for (int i = 0; i < columns; i++) {
            String key = keys.get(i);
            Component label = Component.translatable("npc.regnum-economy.form." + key);
            var field = KingdomUi.field(font, left + i * (width + KingdomUi.GAP), y, width, label);
            field.setMaxLength(key.equals("quantity") ? 2 : 18);
            field.setFilter(text -> text.chars().allMatch(Character::isDigit));
            int term = key.equals("quantity") ? 0 : key.equals("ask") ? 1 : 2;
            field.setValue(terms.length == 3 ? terms[term] : "");
            field.setHint(Component.translatable("npc.regnum-economy.form." + key + "_hint"));
            field.setTooltip(Tooltip.create(Component.translatable("npc.regnum-economy.form." + key + "_help")));
            field.setEditable(sentAt == 0);
            form.add(addRenderableWidget(field));
            formLabels.add(label);
        }
    }

    /** Join the labeled fields into the "quantity ask bid" text the server already validates. */
    private String formValue() {
        if (form.isEmpty()) return "";
        boolean buyer = page.form() == NpcPackets.FORM_BUYER_OFFER;
        String quantity = form.get(0).getValue();
        String ask = buyer ? "0" : form.get(1).getValue();
        String bid = form.get(buyer ? 1 : 2).getValue();
        return quantity + " " + ask + " " + bid;
    }

    private void select(int choice) {
        if (sentAt != 0 || !ClientPlayNetworking.canSend(NpcPackets.Select.TYPE)) return;
        sentAt = Util.getMillis();
        feedback = Component.translatable("npc.regnum-economy.pending");
        int serverControls = page.shop() != null && page.shop().review() ? choices.size() : choices.size() - 1;
        for (int i = 0; i < serverControls; i++) choices.get(i).active = false;
        if (input != null) input.setEditable(false);
        form.forEach(field -> field.setEditable(false));
        String value = !form.isEmpty() ? formValue() : input == null ? "" : input.getValue();
        ClientPlayNetworking.send(new NpcPackets.Select(page.token(), choice, value));
    }

    @Override
    public void tick() {
        if (sentAt != 0 && !timedOut && Util.getMillis() - sentAt >= 8_000) {
            timedOut = true;
            feedback = Component.translatable("npc.regnum-economy.reopen");
        }
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public Component getNarrationMessage() {
        var message = page.name().copy().append(". ").append(page.role()).append(". ");
        if (page.shop() != null) message.append(shopPanel.narration()).append(". ");
        return message.append(feedback);
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float delta) { }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        graphics.fill(0, 0, width, height, KingdomUi.BACKGROUND);
        KingdomUi.frame(graphics, font, page.name(), bounds.x(), bounds.y(), bounds.width(), bounds.height());
        if (shopPanel != null) {
            shopPanel.render(graphics, feedback);
        } else {
            KingdomUi.heading(graphics, font, page.role(), bounds.left(), bounds.y() + 38, bounds.contentWidth());
        }
        if (shopPanel == null && !page.item().isEmpty()) {
            KingdomUi.panel(graphics, itemX - 3, itemY - 3, itemX + 19, itemY + 19);
            graphics.renderItem(page.item(), itemX, itemY);
        }
        for (int i = 0; i < form.size(); i++) {
            var field = form.get(i);
            graphics.drawString(font, KingdomUi.ellipsize(font, formLabels.get(i), field.getWidth()), field.getX(),
                    field.getY() - 11, KingdomUi.MUTED, false);
        }
        if (shopPanel == null && sentAt != 0) {
            int y = paragraph.getBottom() + 4;
            graphics.drawString(font, KingdomUi.ellipsize(font, feedback, bounds.contentWidth()),
                    bounds.left(), y, KingdomUi.GOLD, false);
        }
        super.render(graphics, mouseX, mouseY, delta);
        if (shopPanel != null) shopPanel.renderTooltip(graphics, mouseX, mouseY);
        if (shopPanel == null && !page.item().isEmpty() && mouseX >= itemX - 3 && mouseX < itemX + 19 && mouseY >= itemY - 3 && mouseY < itemY + 19) {
            graphics.renderTooltip(font, page.item(), mouseX, mouseY);
        } else if (!displayName.equals(page.name().getString()) && mouseX >= bounds.left() && mouseX <= bounds.right()
                && mouseY >= bounds.y() + 8 && mouseY <= bounds.y() + 26) {
            KingdomUi.tooltip(graphics, font, page.name(), mouseX, mouseY);
        }
    }

    private static final class Paragraph extends FittingMultiLineTextWidget {
        Paragraph(Font font, int x, int y, int width, int height, Component message) {
            super(x, y, width, height, message, font);
            setColor(KingdomUi.INK);
        }

        @Override protected void renderBackground(GuiGraphics graphics) {
            if (showingScrollBar() || isFocused()) {
                KingdomUi.panel(graphics, getX() - 1, getY() - 1, getRight() + 1, getBottom() + 1);
            }
        }

        double offset() { return scrollAmount(); }
        void offset(double saved) { setScrollAmount(saved); }
    }

}
