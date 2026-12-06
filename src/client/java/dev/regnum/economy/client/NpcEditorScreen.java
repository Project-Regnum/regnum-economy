package dev.regnum.economy.client;

import dev.regnum.economy.market.NpcMerchants;
import dev.regnum.economy.npc.NpcAppearance;
import dev.regnum.economy.npc.NpcEditor;
import dev.regnum.economy.npc.NpcEditor.Request;
import dev.regnum.economy.npc.NpcEditor.Snapshot;
import dev.regnum.economy.npc.RegnumNpc;
import dev.sakhno.regnum.ui.client.RegnumUi;
import dev.sakhno.regnum.ui.client.RoyalConfirmationScreen;
import dev.sakhno.regnum.ui.client.RoyalControlButton;
import dev.sakhno.regnum.ui.client.RoyalGraphics;
import dev.sakhno.regnum.ui.client.RoyalGraphics.Icon;
import dev.sakhno.regnum.ui.client.RoyalScreen;
import dev.sakhno.regnum.ui.client.RoyalTabs;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.item.ItemStack;

/**
 * One editor for an NPC, in tabs. Values typed here are drafts until the server confirms them;
 * every reply carries the full state, so the screen always shows what the server has.
 * Cosmetic changes (identity and dialogue) are saved together; anything that moves money or items
 * asks for confirmation first and is a separate request.
 */
final class NpcEditorScreen extends RoyalScreen {
    static final int OVERVIEW = 0, IDENTITY = 1, DIALOGUE = 2, CATALOGUE = 3, ESCROW = 4;
    private static final long ANSWER_MS = 8_000;
    /** The editor that receives states, also while a confirmation is shown on top of it. */
    static NpcEditorScreen active;

    private NpcEditor.State state;
    private Snapshot snapshot;
    private boolean closed;
    private int tab;
    private long nextRequest = 1, latest, pending, sentAt;
    private int pendingAction = -1;
    private Component status = Component.empty();
    private boolean statusOk = true;
    // Drafts of the cosmetic fields, saved together.
    private String name, roleTitle, appearance, greeting, details;
    private int preset;
    // Catalogue and escrow drafts.
    private int offerPage;
    private UUID selected;
    private boolean heldSelected;
    private String quantity = "", ask = "", bid = "";
    private String fundsAmount = "", stockAmount = "";
    private int stockOffer;

    private RegnumUi.FolioBounds bounds;
    private int top, bottom, statusY;
    private final List<Text> texts = new ArrayList<>();
    private final Map<String, AbstractWidget> keyed = new HashMap<>();
    private String resizeFocus;
    private Component hoverText;
    private int hoverX, hoverY, hoverW, hoverH;
    private ItemStack hoverItem = ItemStack.EMPTY;
    private int itemX = -100, itemY;
    private ItemStack shownItem = ItemStack.EMPTY;
    /** Where the "buy price above sale price" warning goes on the catalogue tab, or -1. */
    private int warningX = -1, warningY, warningW;
    /** Set once the player confirmed closing with unsaved changes. */
    private boolean discard;
    /** Confirmation screen currently opened on top of this editor, or null. */
    private Screen confirmation;
    /** Label column x of the term fields, for the live coin preview under "Sells for" and "Buys for". */
    private int termLabelX = -1, termLabelW;
    /** Y coordinate of the Escrow Funds heading line for right-aligned live coin preview, or -1. */
    private int escrowFundsPreviewY = -1;
    /** Replaces sending in the offline UI checks. Null in the game. */
    private Consumer<Request> testSend;

    private record Text(Component text, int x, int y, int width, int color) { }

    NpcEditorScreen(NpcEditor.State state) {
        super(Component.translatable("npc.regnum-economy.editor.title"));
        active = this;
        this.state = state;
        this.snapshot = state.snapshot();
        this.latest = state.request();
        loadDrafts();
        loadTerms();
    }

    UUID session() { return state.session(); }

    Screen confirmation() { return confirmation; }

    @Override
    public void added() {
        super.added();
        active = this;
        confirmation = null;
    }

    /** A reply from the server. Older replies than one already shown are ignored. */
    void accept(NpcEditor.State reply) {
        if (reply.request() < latest) return;
        latest = reply.request();
        boolean answered = reply.request() == pending;
        if (answered) pending = 0;
        if (!reply.open()) {
            closed = true;
            pending = 0;
            status = reply.result();
            statusOk = reply.ok();
            rebuildWidgets();
            return;
        }
        boolean identityDirty = identityDirty();
        boolean termsDirty = termsDirty();
        int action = answered ? pendingAction : -1;
        state = reply;
        snapshot = reply.snapshot();
        if (!identityDirty || reply.ok() && (action == NpcEditor.SAVE || action == NpcEditor.PRESET)) loadDrafts();
        boolean addedHeld = reply.ok() && action == NpcEditor.OFFER_HELD;
        if (addedHeld) {
            heldSelected = false;
            if (!snapshot.held().isEmpty()) {
                snapshot.offers().stream()
                        .filter(offer -> ItemStack.isSameItemSameComponents(offer.item(), snapshot.held()))
                        .findFirst().ifPresent(offer -> selected = offer.id());
            }
        }
        boolean selectionLost = selected != null && snapshot.offers().stream().noneMatch(offer -> offer.id().equals(selected));
        if (selectionLost) selected = null;
        if (!heldSelected && (!termsDirty || selectionLost || addedHeld
                || reply.ok() && (action == NpcEditor.OFFER_UPDATE || action == NpcEditor.OFFER_REMOVE))) {
            loadTerms();
        }
        if (reply.ok() && (action == NpcEditor.FUNDS_DEPOSIT || action == NpcEditor.FUNDS_COLLECT)) fundsAmount = "";
        if (reply.ok() && (action == NpcEditor.STOCK_DEPOSIT || action == NpcEditor.STOCK_COLLECT)) stockAmount = "";
        if (answered || !reply.result().getString().isEmpty()) {
            status = reply.result();
            statusOk = reply.ok();
        }
        rebuildWidgets();
    }

    private void loadDrafts() {
        if (snapshot == null) return;
        name = snapshot.name();
        roleTitle = snapshot.roleTitle();
        appearance = snapshot.appearance();
        greeting = snapshot.greeting();
        details = snapshot.details();
        preset = Math.max(0, indexOfPreset(snapshot.preset()));
    }

    private int indexOfPreset(String id) {
        for (int i = 0; i < snapshot.presets().size(); i++) if (snapshot.presets().get(i).id().equals(id)) return i;
        return -1;
    }

    private void loadTerms() {
        var offer = selectedOffer();
        if (heldSelected || offer == null) {
            var match = snapshot == null ? null : snapshot.offers().stream()
                    .filter(candidate -> ItemStack.isSameItemSameComponents(candidate.item(), snapshot.held())).findFirst().orElse(null);
            quantity = match == null ? "1" : Integer.toString(match.quantity());
            ask = match == null ? "" : Long.toString(match.ask());
            bid = match == null ? "" : Long.toString(match.bid());
            if (snapshot != null && snapshot.has(Snapshot.BUYER)) ask = "0";
        } else {
            quantity = Integer.toString(offer.quantity());
            ask = Long.toString(offer.ask());
            bid = Long.toString(offer.bid());
        }
    }

    private boolean identityDirty() {
        return snapshot != null && !(name.equals(snapshot.name()) && roleTitle.equals(snapshot.roleTitle())
                && appearance.equals(snapshot.appearance()) && greeting.equals(snapshot.greeting())
                && details.equals(snapshot.details()));
    }

    private boolean termsDirty() {
        var offer = selectedOffer();
        if (heldSelected || offer == null) return false;
        return !(quantity.equals(Integer.toString(offer.quantity())) && ask.equals(Long.toString(offer.ask()))
                && bid.equals(Long.toString(offer.bid())));
    }

    private NpcEditor.Offer selectedOffer() {
        if (snapshot == null || snapshot.offers().isEmpty() || heldSelected) return null;
        if (selected == null) selected = snapshot.offers().getFirst().id();
        for (var offer : snapshot.offers()) if (offer.id().equals(selected)) return offer;
        return snapshot.offers().getFirst();
    }

    private boolean idle() { return !closed && pending == 0; }

    private boolean catalogue() { return snapshot != null && snapshot.has(Snapshot.CATALOGUE); }

    private List<Component> tabLabels() {
        var labels = new ArrayList<Component>(List.of(t("tab.overview"), t("tab.identity"), t("tab.dialogue")));
        if (catalogue()) {
            labels.add(t("tab.catalogue"));
            labels.add(t("tab.escrow"));
        }
        return labels;
    }

    @Override
    protected void repositionElements() {
        resizeFocus = null;
        keyed.forEach((key, widget) -> { if (widget == getFocused()) resizeFocus = key; });
        super.repositionElements();
    }

    @Override
    public void rebuildWidgets() {
        if (resizeFocus == null) keyed.forEach((key, widget) -> { if (widget == getFocused()) resizeFocus = key; });
        super.rebuildWidgets();
    }

    @Override
    protected void init() {
        String focus = resizeFocus;
        resizeFocus = null;
        texts.clear();
        keyed.clear();
        shownItem = ItemStack.EMPTY;
        itemX = -100;
        warningX = -1;
        termLabelX = -1;
        escrowFundsPreviewY = -1;
        if (!catalogue() && tab > DIALOGUE) tab = OVERVIEW;
        bounds = RegnumUi.folioBounds(width, height, 448, 300);
        int left = bounds.left(), content = bounds.contentWidth();
        int size = RegnumUi.CONTROL;
        addRenderableWidget(new RoyalControlButton(bounds.x() + bounds.width() - 12 - size, bounds.y() + 7, size,
                Component.translatable("npc.regnum-economy.close"), Icon.CLOSE, true, ignored -> onClose()));
        int tabsY = bounds.y() + 34;
        var tabs = RoyalTabs.tabs(font, left, tabsY, content, tabLabels(), tab, RoyalGraphics.GOLD, selected -> {
            tab = selected;
            rebuildWidgets();
        }, !closed);
        for (int i = 0; i < tabs.size(); i++) key("tab" + i, addRenderableWidget(tabs.get(i)));
        top = tabsY + size + 8;
        statusY = bounds.footerY() - font.lineHeight - 4;
        bottom = statusY - 4;
        if (snapshot != null && !closed) {
            switch (tab) {
                case IDENTITY -> identity(left, content);
                case DIALOGUE -> dialogue(left, content);
                case CATALOGUE -> catalogueTab(left, content);
                case ESCROW -> escrow(left, content);
                default -> overview(left, content);
            }
        }
        footer(left, content);
        var restore = focus == null ? null : keyed.get(focus);
        if (restore != null && restore.visible) setInitialFocus(restore);
        else if (keyed.get("tab" + tab) != null) setInitialFocus(keyed.get("tab" + tab));
    }

    private <W extends AbstractWidget> W key(String key, W widget) {
        keyed.put(key, widget);
        return widget;
    }

    private void text(Component value, int x, int y, int width, int color) {
        texts.add(new Text(value, x, y, width, color));
    }

    /** A label to the left of a control; returns the control's x. */
    private int labelColumn(int left, int content) {
        return left + Math.min(120, Math.max(64, content / 4));
    }

    // ---- Overview ------------------------------------------------------------------------------

    private void overview(int left, int content) {
        int portraitH = Math.min(84, bottom - top - 4), portraitW = Math.max(24, portraitH * 3 / 4);
        texts.add(new Text(null, left, top, portraitW, portraitH));
        int x = left + portraitW + 10, width = bounds.right() - x;
        text(Component.literal(snapshot.name()), x, top, width, RegnumUi.GOLD);
        text(roleText(), x, top + 12, width, RegnumUi.INK);
        text(snapshot.affiliation(), x, top + 24, width, RegnumUi.MUTED);
        text(snapshot.preset().isEmpty() ? t("no_preset") : t("preset_line", snapshot.presetName()), x, top + 36, width, RegnumUi.MUTED);
        text(snapshot.active() ? t("status.active") : t("status.inactive"), x, top + 48, width,
                snapshot.active() ? RoyalGraphics.GREEN : RegnumUi.ERROR);
        int y = Math.max(top + 64, top + portraitH + 6);
        List<Object[]> rows = new ArrayList<>();
        if (catalogue()) {
            long attention = snapshot.offers().stream().filter(o ->
                    (o.ask() > 0 && o.stock() < o.quantity()) || (o.bid() > 0 && snapshot.funds() < o.bid())).count();
            if (attention > 0) {
                rows.add(new Object[]{t("attention"), t("attention_value", attention), RegnumUi.ERROR});
            }
            long units = snapshot.offers().stream().mapToLong(NpcEditor.Offer::stock).sum();
            rows.add(new Object[]{t("offers"), t("offers_value", snapshot.offers().size(), 16), RegnumUi.INK});
            rows.add(new Object[]{t("stock_total"), Component.literal(Long.toString(units)), RegnumUi.INK});
            rows.add(new Object[]{t("funds"), CoinText.compact(snapshot.funds()), RegnumUi.INK});
        }
        rows.add(new Object[]{t("id"), Component.literal(snapshot.uuid()), RegnumUi.INK});
        for (var row : rows) {
            if (y + 11 > bottom) break;
            Component label = (Component) row[0], value = (Component) row[1];
            int color = (Integer) row[2];
            text(label, left, y, content / 3, color == RegnumUi.ERROR ? RegnumUi.ERROR : RegnumUi.MUTED);
            int valueWidth = Math.min(font.width(value), content - content / 3 - 8);
            text(value, bounds.right() - valueWidth, y, valueWidth, color);
            y += 12;
        }
    }

    private Component roleText() {
        return snapshot.roleTitle().isEmpty() ? snapshot.defaultRoleTitle() : Component.literal(snapshot.roleTitle());
    }

    // ---- Identity ------------------------------------------------------------------------------

    private void identity(int left, int content) {
        int fieldX = labelColumn(left, content), fieldW = bounds.right() - fieldX;
        int stride = RegnumUi.CONTROL + 4, y = top;
        text(t("name"), left, y + 6, fieldX - left - 6, RegnumUi.MUTED);
        var nameField = key("name", addRenderableWidget(RegnumUi.field(font, fieldX, y, fieldW, t("name"))));
        nameField.setMaxLength(RegnumNpc.NAME_LIMIT);
        nameField.setValue(name);
        nameField.setResponder(value -> { name = value; refreshIdentity(); });
        nameField.setEditable(idle());
        y += stride;
        text(t("role_title"), left, y + 6, fieldX - left - 6, RegnumUi.MUTED);
        var roleField = key("role", addRenderableWidget(RegnumUi.field(font, fieldX, y, fieldW, t("role_title"))));
        roleField.setMaxLength(RegnumNpc.NAME_LIMIT);
        roleField.setHint(t("default_hint", snapshot.defaultRoleTitle()));
        roleField.setValue(roleTitle);
        roleField.setResponder(value -> { roleTitle = value; refreshIdentity(); });
        roleField.setTooltip(Tooltip.create(t("role_title_help", snapshot.defaultRoleTitle())));
        roleField.setEditable(idle());
        y += stride;
        text(t("appearance"), left, y + 6, fieldX - left - 6, RegnumUi.MUTED);
        cycler("appearance", fieldX, y, fieldW, Component.translatable("npc.regnum-economy.appearance." + appearance), step -> {
            var values = NpcAppearance.values();
            int index = 0;
            for (int i = 0; i < values.length; i++) if (values[i].id().equals(appearance)) index = i;
            appearance = values[Math.floorMod(index + step, values.length)].id();
            rebuildWidgets();
        }, true);
        y += stride + 6;
        text(t("preset"), left, y + 6, fieldX - left - 6, RegnumUi.MUTED);
        if (snapshot.presets().isEmpty()) {
            text(t("no_presets"), fieldX, y + 6, fieldW, RegnumUi.MUTED);
            return;
        }
        var choice = snapshot.presets().get(Math.min(preset, snapshot.presets().size() - 1));
        int applyW = Math.min(96, fieldW / 3);
        cycler("preset", fieldX, y, fieldW - applyW - RegnumUi.GAP, choice.name(), step -> {
            preset = Math.floorMod(preset + step, snapshot.presets().size());
            rebuildWidgets();
        }, snapshot.presets().size() > 1);
        var apply = key("apply", addRenderableWidget(new RegnumUi.RoyalButton(bounds.right() - applyW, y, applyW, t("apply"),
                ignored -> confirm(t("apply_title", choice.name()), t("apply_body", choice.offers()), false,
                        () -> send(NpcEditor.PRESET, request -> request.withText(choice.id()))))));
        apply.active = idle() && !identityDirty();
        if (identityDirty()) apply.setTooltip(Tooltip.create(t("apply_unsaved")));
        y += stride;
        if (y + 10 <= bottom) text(choice.id().equals(snapshot.preset()) ? t("preset_current") : t("preset_hint", choice.offers()),
                fieldX, y, fieldW, RegnumUi.MUTED);
    }

    private void refreshIdentity() {
        boolean dirty = identityDirty();
        enable("save", idle() && dirty && !name.isBlank());
        enable("revert", idle() && dirty);
        var apply = keyed.get("apply");
        if (apply != null) {
            apply.active = idle() && !dirty;
            apply.setTooltip(dirty ? Tooltip.create(t("apply_unsaved")) : null);
        }
    }

    /** "‹ value ›" control: two arrows around a label. */
    private void cycler(String key, int x, int y, int width, Component value, java.util.function.IntConsumer step, boolean enabled) {
        int size = RegnumUi.CONTROL;
        var previous = key(key + "-", addRenderableWidget(new RegnumUi.RoyalButton(x, y, size, Component.literal("‹"),
                ignored -> step.accept(-1))));
        var next = key(key + "+", addRenderableWidget(new RegnumUi.RoyalButton(x + width - size, y, size, Component.literal("›"),
                ignored -> step.accept(1))));
        previous.active = next.active = enabled && idle();
        previous.setTooltip(Tooltip.create(t("previous_value")));
        next.setTooltip(Tooltip.create(t("next_value")));
        int inner = width - size * 2 - 8;
        int textWidth = Math.min(font.width(value), inner);
        text(value, x + size + 4 + (inner - textWidth) / 2, y + 6, inner, RegnumUi.INK);
    }

    // ---- Dialogue ------------------------------------------------------------------------------

    private void dialogue(int left, int content) {
        int each = (bottom - top - 24) / 2;
        text(t("greeting"), left, top, content, RegnumUi.MUTED);
        var greetingBox = key("greeting", addRenderableWidget(new MultiLineEditBox(font, left, top + 11, content, each,
                snapshot.defaultGreeting(), t("greeting"))));
        greetingBox.setCharacterLimit(RegnumNpc.DIALOGUE_LIMIT);
        greetingBox.setValue(greeting);
        greetingBox.setValueListener(value -> { greeting = value.replace('\n', ' '); refreshIdentity(); });
        greetingBox.active = idle();
        int y = top + 11 + each + 2;
        text(t("details"), left, y, content, RegnumUi.MUTED);
        var detailsBox = key("details", addRenderableWidget(new MultiLineEditBox(font, left, y + 11, content, each,
                snapshot.defaultDetails(), t("details"))));
        detailsBox.setCharacterLimit(RegnumNpc.DIALOGUE_LIMIT);
        detailsBox.setValue(details);
        detailsBox.setValueListener(value -> { details = value.replace('\n', ' '); refreshIdentity(); });
        detailsBox.active = idle();
    }

    // ---- Catalogue -----------------------------------------------------------------------------

    private int listWidth(int content) {
        return content >= 360 ? content / 2 : content * 9 / 20;
    }

    private void catalogueTab(int left, int content) {
        boolean buyer = snapshot.has(Snapshot.BUYER);
        boolean authority = snapshot.has(Snapshot.STOCK);
        int listW = listWidth(content);
        int rows = Math.max(1, (bottom - top - 14 - RegnumUi.CONTROL - 4) / ListingRow.HEIGHT);
        var offers = snapshot.offers();
        int pages = Math.max(1, Math.ceilDiv(offers.size(), rows));
        offerPage = Math.clamp(offerPage, 0, pages - 1);
        text(t("offers_heading", offers.size(), 16), left, top, listW, RegnumUi.MUTED);
        var current = selectedOffer();
        for (int i = offerPage * rows; i < Math.min(offers.size(), (offerPage + 1) * rows); i++) {
            var offer = offers.get(i);
            Component price = buyer ? CoinText.compact(offer.bid()) : CoinText.compact(offer.ask());
            var row = new ListingRow(left, top + 12 + (i - offerPage * rows) * ListingRow.HEIGHT, listW, offer.item(),
                    offer.item().getHoverName(), price, !heldSelected && current != null && offer.id().equals(current.id()), () -> {
                        heldSelected = false;
                        selected = offer.id();
                        loadTerms();
                        rebuildWidgets();
                    });
            row.setTooltip(Tooltip.create(t("offer_tooltip", offer.quantity(), CoinText.exact(offer.ask()),
                    CoinText.exact(offer.bid()), offer.stock())));
            key("offer" + i, addRenderableWidget(row));
        }
        int controlsY = top + 12 + rows * ListingRow.HEIGHT + 4;
        int half = listW;
        if (pages > 1) {
            var previous = key("page-", addRenderableWidget(new RegnumUi.RoyalButton(left, controlsY, RegnumUi.CONTROL,
                    Component.literal("‹"), ignored -> { offerPage--; rebuildWidgets(); })));
            previous.active = offerPage > 0;
            var next = key("page+", addRenderableWidget(new RegnumUi.RoyalButton(left + RegnumUi.CONTROL + 2, controlsY,
                    RegnumUi.CONTROL, Component.literal("›"), ignored -> { offerPage++; rebuildWidgets(); })));
            next.active = offerPage < pages - 1;
            half = listW - (RegnumUi.CONTROL + 2) * 2;
        }
        var addHeld = key("held", addRenderableWidget(new RegnumUi.RoyalButton(left + listW - half, controlsY, half, t("add_held"),
                ignored -> { heldSelected = true; loadTerms(); rebuildWidgets(); },
                heldSelected ? RegnumUi.ButtonStyle.PRIMARY : RegnumUi.ButtonStyle.NORMAL)));
        addHeld.active = idle() && authority;
        addHeld.setTooltip(Tooltip.create(t(authority ? "add_held_help" : "needs_authority")));

        int x = left + listW + RegnumUi.GAP + 4, width = bounds.right() - x;
        int y = top;
        ItemStack item = heldSelected ? snapshot.held() : current == null ? ItemStack.EMPTY : current.item();
        if (!heldSelected && current == null) {
            text(t("no_offers"), x, y + 4, width, RegnumUi.MUTED);
            return;
        }
        if (heldSelected && item.isEmpty()) {
            text(t("hold_item"), x, y + 4, width, RegnumUi.MUTED);
            return;
        }
        shownItem = item;
        itemX = x;
        itemY = y;
        text(item.getHoverName(), x + 22, y + 1, width - 22, RegnumUi.GOLD);
        text(heldSelected ? t("new_offer") : t("stock_line", current.stock()), x + 22, y + 11, width - 22, RegnumUi.MUTED);
        y += 24;
        int fieldX = x + Math.min(72, width / 2 - 8), fieldW = bounds.right() - fieldX;
        y = termField("quantity", x, fieldX, fieldW, y, quantity, 2, value -> quantity = value);
        if (!buyer) y = termField("ask", x, fieldX, fieldW, y, ask, 19, value -> ask = value);
        y = termField("bid", x, fieldX, fieldW, y, bid, 19, value -> bid = value);
        warningX = buyer ? -1 : x;
        warningY = y;
        warningW = width;
        int buttonW = (width - RegnumUi.GAP) / 2;
        // Two buttons side by side when their labels fit, otherwise stacked at full width.
        boolean stacked = Math.max(font.width(t(heldSelected ? "add_offer" : "save_terms")),
                font.width(t(heldSelected ? "cancel" : "remove"))) + 28 > buttonW;
        int needed = stacked ? RegnumUi.CONTROL * 2 + 4 : RegnumUi.CONTROL;
        int buttonsY = Math.max(y + 12, bottom - needed);
        int secondX = stacked ? x : x + width - buttonW, secondY = stacked ? buttonsY + RegnumUi.CONTROL + 4 : buttonsY;
        int firstW = stacked ? width : buttonW;
        if (stacked) buttonW = width;
        boolean valid = termsValid();
        if (heldSelected) {
            var add = key("add", addRenderableWidget(new RegnumUi.RoyalButton(secondX, secondY, buttonW, t("add_offer"),
                    ignored -> submitOffer(true, null, buyer), RegnumUi.ButtonStyle.PRIMARY)));
            add.active = idle() && authority && valid;
            var cancel = key("cancel", addRenderableWidget(new RegnumUi.RoyalButton(x, buttonsY, firstW, t("cancel"),
                    ignored -> { heldSelected = false; loadTerms(); rebuildWidgets(); })));
            cancel.active = idle();
            return;
        }
        var offer = current;
        var remove = key("remove", addRenderableWidget(new RegnumUi.RoyalButton(x, buttonsY, firstW, t("remove"),
                ignored -> confirm(t("remove_title", offer.item().getHoverName()), t("remove_body"), true,
                        () -> send(NpcEditor.OFFER_REMOVE, request -> request.withOffer(offer.id(), 0, 0, 0))),
                RegnumUi.ButtonStyle.DANGER)));
        remove.active = idle() && authority && offer.stock() == 0;
        if (offer.stock() > 0) remove.setTooltip(Tooltip.create(t("remove_stocked")));
        var save = key("save-terms", addRenderableWidget(new RegnumUi.RoyalButton(secondX, secondY, buttonW,
                t("save_terms"), ignored -> submitOffer(false, offer.id(), buyer), RegnumUi.ButtonStyle.PRIMARY)));
        save.active = idle() && authority && valid && termsDirty();
        if (!authority) save.setTooltip(Tooltip.create(t("needs_authority")));
    }

    private void submitOffer(boolean held, UUID offerId, boolean buyer) {
        int qty = (int) parse(quantity);
        long askVal = buyer ? 0 : parse(ask);
        long bidVal = parse(bid);
        Runnable submit = () -> send(held ? NpcEditor.OFFER_HELD : NpcEditor.OFFER_UPDATE,
                request -> request.withOffer(offerId, qty, askVal, bidVal));
        if (!buyer && askVal > 0 && bidVal > askVal) {
            confirm(t("inverted_spread_title"), t("inverted_spread_body", CoinText.exact(bidVal), CoinText.exact(askVal)),
                    true, submit);
        } else {
            submit.run();
        }
    }

    private int termField(String key, int x, int fieldX, int fieldW, int y, String value, int length, Consumer<String> responder) {
        // Label above a live preview (unit or gold/silver/copper), both left of the field.
        text(t("term." + key), x, key.equals("quantity") ? y + 6 : y + 1, fieldX - x - 4, RegnumUi.MUTED);
        termLabelX = x;
        termLabelW = fieldX - x - 4;
        var field = key(key, addRenderableWidget(RegnumUi.field(font, fieldX, y, fieldW, t("term." + key))));
        field.setMaxLength(length);
        field.setFilter(text -> text.chars().allMatch(Character::isDigit));
        field.setValue(value);
        field.setResponder(text -> { responder.accept(text); refreshButtons(); });
        field.setTooltip(Tooltip.create(t("term." + key + "_help")));
        field.setHint(t(key.equals("quantity") ? "unit.items" : "unit.copper_per_lot"));
        field.setEditable(idle() && snapshot.has(Snapshot.STOCK));
        return y + RegnumUi.CONTROL + 4;
    }

    private boolean termsValid() {
        boolean buyer = snapshot != null && snapshot.has(Snapshot.BUYER);
        long qty = parse(quantity), askValue = buyer ? 0 : parse(ask), bidValue = parse(bid);
        return qty >= 1 && qty <= NpcMerchants.LOT_LIMIT && askValue >= 0 && bidValue >= 0
                && (askValue > 0 || bidValue > 0);
    }

    /** Typing changes which buttons are enabled; rebuild without losing the caret's field. */
    private void refreshButtons() {
        var save = keyed.get("save-terms");
        var add = keyed.get("add");
        if (save == null && add == null) return;
        boolean valid = termsValid();
        boolean authority = snapshot.has(Snapshot.STOCK);
        if (save != null) save.active = idle() && authority && valid && termsDirty();
        if (add != null) add.active = idle() && authority && valid;
    }

    private static long parse(String value) {
        if (value.isEmpty()) return 0;
        if (value.length() > 19) return -1;
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException overflow) {
            return -1;
        }
    }

    // ---- Escrow --------------------------------------------------------------------------------

    private void escrow(int left, int content) {
        boolean authority = snapshot.has(Snapshot.STOCK);
        int y = top;
        int column = (content - RegnumUi.GAP) / 2;
        // Funds.
        escrowFundsPreviewY = y;
        text(t("funds_heading"), left, y, column, RegnumUi.GOLD);
        y += 12;
        text(t("funds"), left, y, column, RegnumUi.MUTED);
        text(CoinText.compact(snapshot.funds()), left + column / 2, y, column, RegnumUi.GOLD);
        text(t(snapshot.has(Snapshot.CITY) ? "source_city" : "source_wallet", CoinText.compact(snapshot.wallet())),
                left + column + RegnumUi.GAP, y, column, RegnumUi.MUTED);
        y += 12;
        int maxW = Math.min(34, Math.max(24, content / 8));
        int rest = content - maxW - RegnumUi.GAP * 3;
        int fieldW = rest / 3;
        int btnW = (rest - fieldW) / 2;
        int collectW = content - fieldW - maxW - btnW - RegnumUi.GAP * 3;
        int maxX = left + fieldW + RegnumUi.GAP;
        int depositX = maxX + maxW + RegnumUi.GAP;
        int collectX = depositX + btnW + RegnumUi.GAP;
        var funds = key("funds-amount", addRenderableWidget(RegnumUi.field(font, left, y, fieldW, t("amount"))));
        funds.setMaxLength(19);
        funds.setFilter(text -> text.chars().allMatch(Character::isDigit));
        funds.setHint(t("amount_copper"));
        funds.setValue(fundsAmount);
        funds.setResponder(value -> { fundsAmount = value; refreshEscrow(); });
        funds.setEditable(idle() && authority);
        var fundsMax = key("funds-max", addRenderableWidget(new RegnumUi.RoyalButton(maxX, y, maxW, t("max"), ignored -> {
            long collectCap = snapshot.has(Snapshot.RETURN) ? snapshot.funds() : 0;
            long next = nextMax(fundsAmount, snapshot.wallet(), collectCap);
            if (next > 0) funds.setValue(Long.toString(next));
        })));
        fundsMax.setTooltip(Tooltip.create(t("funds_max_help")));
        key("funds-deposit", addRenderableWidget(new RegnumUi.RoyalButton(depositX, y, btnW, t("deposit"),
                ignored -> confirmFunds(true))));
        key("funds-collect", addRenderableWidget(new RegnumUi.RoyalButton(collectX, y, collectW, t("collect"),
                ignored -> confirmFunds(false))));
        y += RegnumUi.CONTROL + 10;
        // Stock of one offer.
        text(t("stock_heading"), left, y, content, RegnumUi.GOLD);
        y += 12;
        var offers = snapshot.offers();
        if (offers.isEmpty()) {
            text(t("no_offers"), left, y, content, RegnumUi.MUTED);
            refreshEscrow();
            return;
        }
        stockOffer = Math.clamp(stockOffer, 0, offers.size() - 1);
        var offer = offers.get(stockOffer);
        cycler("stock-offer", left, y, column, offer.item().getHoverName(), step -> {
            stockOffer = Math.floorMod(stockOffer + step, offers.size());
            stockAmount = "";
            rebuildWidgets();
        }, offers.size() > 1);
        text(t("stock_carried", offer.stock(), offer.carried()), left + column + RegnumUi.GAP, y + 6, column, RegnumUi.INK);
        y += RegnumUi.CONTROL + 4;
        var stock = key("stock-amount", addRenderableWidget(RegnumUi.field(font, left, y, fieldW, t("amount"))));
        stock.setMaxLength(4);
        stock.setFilter(text -> text.chars().allMatch(Character::isDigit));
        stock.setHint(t("amount_items"));
        stock.setValue(stockAmount);
        stock.setResponder(value -> { stockAmount = value; refreshEscrow(); });
        stock.setEditable(idle() && authority);
        var stockMax = key("stock-max", addRenderableWidget(new RegnumUi.RoyalButton(maxX, y, maxW, t("max"), ignored -> {
            long depositCap = Math.min(offer.carried(), Math.max(0, NpcMerchants.STOCK_LIMIT - offer.stock()));
            long next = nextMax(stockAmount, depositCap, offer.stock());
            if (next > 0) stock.setValue(Long.toString(next));
        })));
        stockMax.setTooltip(Tooltip.create(t("stock_max_help")));
        key("stock-deposit", addRenderableWidget(new RegnumUi.RoyalButton(depositX, y, btnW, t("deposit"),
                ignored -> confirmStock(offer, true))));
        key("stock-collect", addRenderableWidget(new RegnumUi.RoyalButton(collectX, y, collectW, t("collect"),
                ignored -> confirmStock(offer, false))));
        refreshEscrow();
    }

    private static long nextMax(String current, long depositMax, long collectMax) {
        if (depositMax <= 0) return Math.max(0, collectMax);
        if (collectMax <= 0) return depositMax;
        return Long.toString(depositMax).equals(current) ? collectMax : depositMax;
    }

    private void refreshEscrow() {
        boolean authority = snapshot != null && snapshot.has(Snapshot.STOCK);
        boolean returnFunds = snapshot != null && snapshot.has(Snapshot.RETURN);
        long funds = parse(fundsAmount), stock = parse(stockAmount);
        var offer = snapshot == null || snapshot.offers().isEmpty() ? null
                : snapshot.offers().get(Math.clamp(stockOffer, 0, snapshot.offers().size() - 1));
        enable("funds-max", idle() && authority && (snapshot.wallet() > 0 || (returnFunds && snapshot.funds() > 0)));
        enable("funds-deposit", idle() && authority && funds >= 1 && funds <= snapshot.wallet());
        enable("funds-collect", idle() && authority && returnFunds && funds >= 1 && funds <= snapshot.funds());
        long stockDepositCap = offer == null ? 0 : Math.min(offer.carried(), Math.max(0, NpcMerchants.STOCK_LIMIT - offer.stock()));
        enable("stock-max", idle() && authority && offer != null && (stockDepositCap > 0 || offer.stock() > 0));
        enable("stock-deposit", idle() && authority && offer != null && stock >= 1 && stock <= offer.carried());
        enable("stock-collect", idle() && authority && offer != null && stock >= 1 && stock <= offer.stock());
    }

    private void enable(String key, boolean value) {
        var widget = keyed.get(key);
        if (widget != null) widget.active = value;
    }

    private void confirmFunds(boolean deposit) {
        long amount = parse(fundsAmount);
        var source = t(snapshot.has(Snapshot.CITY) ? "city_treasury" : "your_wallet");
        confirm(t(deposit ? "funds_deposit_title" : "funds_collect_title"),
                t(deposit ? "funds_deposit_body" : "funds_collect_body", CoinText.exact(amount), source), false,
                () -> send(deposit ? NpcEditor.FUNDS_DEPOSIT : NpcEditor.FUNDS_COLLECT, request -> request.withAmount(amount)));
    }

    private void confirmStock(NpcEditor.Offer offer, boolean deposit) {
        long amount = parse(stockAmount);
        confirm(t(deposit ? "stock_deposit_title" : "stock_collect_title"),
                t(deposit ? "stock_deposit_body" : "stock_collect_body", amount, offer.item().getHoverName()), false,
                () -> send(deposit ? NpcEditor.STOCK_DEPOSIT : NpcEditor.STOCK_COLLECT,
                        request -> request.withOffer(offer.id(), 0, 0, 0).withAmount(amount)));
    }

    // ---- Footer, requests ----------------------------------------------------------------------

    private void footer(int left, int content) {
        int y = bounds.footerY();
        int column = (content - RegnumUi.GAP) / 2;
        if (closed || snapshot == null) return;
        if (tab == IDENTITY || tab == DIALOGUE) {
            var revert = key("revert", addRenderableWidget(new RegnumUi.RoyalButton(left, y, column, t("revert"), ignored -> {
                loadDrafts();
                rebuildWidgets();
            })));
            revert.active = idle() && identityDirty();
            var save = key("save", addRenderableWidget(new RegnumUi.RoyalButton(bounds.right() - column, y, column, t("save"),
                    ignored -> save(), RegnumUi.ButtonStyle.PRIMARY)));
            save.active = idle() && identityDirty() && !name.isBlank();
        } else if (tab == OVERVIEW) {
            int third = (content - RegnumUi.GAP * 2) / 3;
            int lastW = content - (third + RegnumUi.GAP) * 2;
            var face = key("face", addRenderableWidget(new RegnumUi.RoyalButton(left, y, third, t("face_me"),
                    ignored -> send(NpcEditor.FACE, UnaryOperator.identity()))));
            face.active = idle();
            face.setTooltip(Tooltip.create(t("face_me_help")));
            boolean canRemove = snapshot.has(Snapshot.REMOVE);
            boolean emptyEscrow = snapshot.has(Snapshot.EMPTY_ESCROW);
            var removeNpc = key("remove-npc", addRenderableWidget(new RegnumUi.RoyalButton(left + third + RegnumUi.GAP, y, third,
                    t("remove_npc"), ignored -> confirm(t("remove_npc_title", snapshot.name()), t("remove_npc_body"), true,
                            () -> send(NpcEditor.REMOVE, UnaryOperator.identity())), RegnumUi.ButtonStyle.DANGER)));
            removeNpc.active = idle() && canRemove && emptyEscrow;
            removeNpc.setTooltip(Tooltip.create(t(!canRemove ? "needs_authority"
                    : !emptyEscrow ? "remove_npc_escrow" : "remove_npc_help")));
            boolean activeNow = snapshot.active();
            var toggle = key("toggle", addRenderableWidget(new RegnumUi.RoyalButton(left + (third + RegnumUi.GAP) * 2, y, lastW,
                    t(activeNow ? "deactivate" : "activate"), ignored -> {
                        if (activeNow) confirm(t("deactivate_title"), t("deactivate_body"), true,
                                () -> send(NpcEditor.ACTIVE, request -> request.withAmount(0)));
                        else send(NpcEditor.ACTIVE, request -> request.withAmount(1));
                    }, activeNow ? RegnumUi.ButtonStyle.NORMAL : RegnumUi.ButtonStyle.PRIMARY)));
            toggle.active = idle();
        }
    }

    private void save() {
        send(NpcEditor.SAVE, request -> request.withIdentity(name.strip(), roleTitle.strip(), appearance, greeting.strip(), details.strip()));
    }

    private void confirm(Component title, Component body, boolean destructive, Runnable action) {
        long revision = state.revision();
        openConfirmation(new RoyalConfirmationScreen(this, title, body, destructive, () -> {
            // The terms shown in the confirmation must still be the server's.
            if (state.revision() == revision) action.run();
            else {
                status = t("changed_while_confirming");
                statusOk = false;
            }
        }));
    }

    private void openConfirmation(Screen screen) {
        confirmation = screen;
        minecraft.setScreen(screen);
    }

    private void send(int action, UnaryOperator<Request> fill) {
        if (!idle() || testSend == null && !ClientPlayNetworking.canSend(Request.TYPE)) return;
        long id = nextRequest++;
        var request = fill.apply(Request.of(state.session(), Math.max(id, latest + 1), state.revision(), action));
        nextRequest = request.request() + 1;
        pending = request.request();
        pendingAction = action;
        sentAt = Util.getMillis();
        status = Component.translatable("npc.regnum-economy.pending");
        statusOk = true;
        if (testSend != null) testSend.accept(request);
        else ClientPlayNetworking.send(request);
        rebuildWidgets();
    }

    @Override
    public void tick() {
        if (pending != 0 && Util.getMillis() - sentAt >= ANSWER_MS) {
            pending = 0;
            status = Component.translatable("npc.regnum-economy.reopen");
            statusOk = false;
            rebuildWidgets();
        }
    }

    @Override
    public void onClose() {
        if (!closed && !discard && snapshot != null && identityDirty()) {
            openConfirmation(new RoyalConfirmationScreen(this, t("discard_title"), t("discard_body"), true, () -> {
                discard = true;
                onClose();
            }));
            return;
        }
        confirmation = null;
        if (active == this) active = null;
        if (!closed && state != null && ClientPlayNetworking.canSend(Request.TYPE) && testSend == null) {
            ClientPlayNetworking.send(Request.of(state.session(), Math.max(nextRequest, latest + 1), state.revision(), NpcEditor.CLOSE));
        }
        super.onClose();
    }

    @Override
    public Component getNarrationMessage() {
        var message = Component.empty().append(getTitle()).append(". ");
        if (snapshot != null) message.append(snapshot.name()).append(". ").append(roleText()).append(". ");
        message.append(tabLabels().get(Math.min(tab, tabLabels().size() - 1))).append(". ");
        if (identityDirty()) message.append(t("unsaved")).append(". ");
        return message.append(status);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        g.fill(0, 0, width, height, RegnumUi.BACKGROUND);
        Component title = snapshot == null ? getTitle() : Component.literal(snapshot.name());
        EconomyArt.folio(g, font, title, bounds.x(), bounds.y(), bounds.width(), bounds.height(), Icon.EDIT, EconomyArt.LEDGER);
        hoverText = null;
        for (var text : texts) {
            if (text.text() == null) {
                // Portrait placeholder recorded by the overview.
                NpcPortrait.draw(g, snapshot.entity(), snapshot.appearance(), text.x(), text.y(), text.width(), text.color(),
                        mouseX, mouseY);
                continue;
            }
            RoyalGraphics.line(g, font, text.text(), text.x(), text.y(), text.width(), text.color());
            if (font.width(text.text()) > text.width() && mouseX >= text.x() && mouseX < text.x() + text.width()
                    && mouseY >= text.y() - 1 && mouseY < text.y() + 10) hoverText = text.text();
        }
        if (tab == CATALOGUE && !shownItem.isEmpty()) {
            RegnumUi.panel(g, itemX - 1, itemY - 1, itemX + 19, itemY + 19);
            g.renderItem(shownItem, itemX + 1, itemY + 1);
        }
        if (tab == CATALOGUE && warningX >= 0 && parse(ask) > 0 && parse(bid) > parse(ask)) {
            RoyalGraphics.line(g, font, t("bid_above_ask"), warningX, warningY, warningW, RegnumUi.ERROR);
            if (mouseX >= warningX && mouseX < warningX + warningW && mouseY >= warningY - 1 && mouseY < warningY + 10) {
                hoverText = t("bid_above_ask_help");
            }
        }
        if (tab == CATALOGUE && termLabelX >= 0) {
            for (var term : List.of("ask", "bid")) {
                var field = keyed.get(term);
                if (field == null) continue;
                long value = parse(term.equals("ask") ? ask : bid);
                Component preview = value < 0 ? t("unit.invalid") : CoinText.compact(value);
                RoyalGraphics.line(g, font, preview, termLabelX, field.getY() + 11, termLabelW, RegnumUi.GOLD);
                if (value >= 0 && mouseX >= termLabelX && mouseX < termLabelX + termLabelW
                        && mouseY >= field.getY() + 10 && mouseY < field.getY() + 20) {
                    hoverText = CoinText.exact(value);
                }
            }
        }
        if (tab == ESCROW && escrowFundsPreviewY >= 0 && !fundsAmount.isEmpty()) {
            long value = parse(fundsAmount);
            Component preview = value < 0 ? t("unit.invalid") : CoinText.compact(value);
            int maxW = bounds.contentWidth() / 2;
            int w = Math.min(font.width(preview), maxW);
            int px = bounds.right() - w;
            RoyalGraphics.line(g, font, preview, px, escrowFundsPreviewY, w, value < 0 ? RegnumUi.ERROR : RegnumUi.GOLD);
            if (value >= 0 && mouseX >= px && mouseX < bounds.right()
                    && mouseY >= escrowFundsPreviewY - 1 && mouseY < escrowFundsPreviewY + 10) {
                hoverText = CoinText.exact(value);
            }
        }
        if (tab == IDENTITY && snapshot != null) {
            // Face of the appearance being chosen, beside the cycler label.
            var widget = keyed.get("appearance-");
            if (widget != null && widget.getX() - bounds.left() > 24) {
                NpcPortrait.face(g, appearance, widget.getX() - 22, widget.getY() + 1, 18, 18);
            }
        }
        if (!status.getString().isEmpty() || closed) {
            RegnumUi.feedback(g, font, status, bounds.left(), statusY, bounds.contentWidth(),
                    statusOk ? RegnumUi.Feedback.NEUTRAL : RegnumUi.Feedback.ERROR);
        } else if (identityDirty() && (tab == IDENTITY || tab == DIALOGUE)) {
            RegnumUi.feedback(g, font, t("unsaved"), bounds.left(), statusY, bounds.contentWidth(), RegnumUi.Feedback.NEUTRAL);
        }
        super.render(g, mouseX, mouseY, delta);
        if (tab == CATALOGUE && !shownItem.isEmpty() && mouseX >= itemX && mouseX < itemX + 18 && mouseY >= itemY && mouseY < itemY + 18) {
            g.renderTooltip(font, shownItem, mouseX, mouseY);
        } else if (hoverText != null) {
            RegnumUi.tooltip(g, font, hoverText, mouseX, mouseY);
        }
    }

    private static MutableComponent t(String key, Object... args) {
        return Component.translatable("npc.regnum-economy.editor." + key, args);
    }
}
