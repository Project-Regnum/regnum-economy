package dev.regnum.economy.client;

import dev.regnum.economy.market.NpcCharterPackets;
import dev.regnum.economy.market.NpcCharterPackets.CatalogOption;
import dev.regnum.economy.market.NpcCharterPackets.OwnedCharter;
import dev.regnum.economy.market.NpcCharterPackets.Request;
import dev.sakhno.regnum.nations.api.client.v1.EconomyContext;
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
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/**
 * City NPC charter folio: buy chartered NPC presets from the city treasury, place unplaced charters
 * where the player stands, and release charters whose NPC entity is gone.
 */
final class CharterScreen extends RoyalScreen {
    static final int BUY = 0, OWNED = 1;
    private static final UUID NONE = new UUID(0, 0);
    private static final int ROW_H = 18;
    static CharterScreen active;

    private final UUID screen = UUID.randomUUID();
    private final EconomyContext context;
    private final Screen returnTo;
    private RegnumUi.FolioBounds bounds;
    private NpcCharterPackets.State state;
    private int tab = BUY;
    private int catalogPage, ownedPage;
    private String selectedPreset;
    private UUID selectedCharter;
    private long nextRequest, latestRequest, pending, sentAt, lastReadAt;
    private boolean needsRefresh, needsContext;
    private Component feedback = t("loading");
    private boolean feedbackError;
    private int top, bottom, infoY, statusY;
    private final List<Text> texts = new ArrayList<>();
    private final Map<String, AbstractWidget> keyed = new HashMap<>();
    private String portraitAppearance;
    private int portraitX = -100, portraitY;
    private Component hoverText;
    private Screen confirmation;
    /** Replaces packet sending in offline UI checks. Null in the game. */
    private Consumer<Request> testSend;

    private record Text(Component text, int x, int y, int width, int color, Component tooltip) { }

    CharterScreen(EconomyContext context, Screen returnTo) {
        super(t("title"));
        this.context = context;
        this.returnTo = returnTo;
        active = this;
    }

    UUID screenId() { return screen; }
    Screen confirmation() { return confirmation; }

    @Override
    public void added() {
        super.added();
        active = this;
        confirmation = null;
    }

    @Override
    protected void init() {
        texts.clear();
        keyed.clear();
        portraitAppearance = null;
        portraitX = -100;
        bounds = RegnumUi.folioBounds(width, height, 448, 300);
        int left = bounds.left(), content = bounds.contentWidth();
        int size = RegnumUi.CONTROL;
        addRenderableWidget(new RoyalControlButton(bounds.x() + bounds.width() - 12 - size, bounds.y() + 7, size,
                Component.translatable("npc.regnum-economy.close"), Icon.CLOSE, true, ignored -> onClose()));
        int tabsY = bounds.y() + 34;
        var tabs = RoyalTabs.tabs(font, left, tabsY, content, List.of(t("tab.buy"), t("tab.owned")), tab,
                RoyalGraphics.GOLD, selected -> { tab = selected; rebuildWidgets(); }, true);
        for (int i = 0; i < tabs.size(); i++) key("tab" + i, addRenderableWidget(tabs.get(i)));
        infoY = tabsY + size + 5;
        top = infoY + 13;
        statusY = bounds.footerY() - font.lineHeight - 4;
        bottom = statusY - 4;

        Component cityLine = needsContext ? t("stale_identity") : Component.literal(context.entity().name());
        if (state != null && state.balance() >= 0) {
            Component summary = t("header_summary", CoinText.compact(state.balance()), state.charters().size(), state.cityCap());
            int summaryW = Math.min(font.width(summary), content / 2 + 24);
            text(cityLine, left, infoY, content - summaryW - 6, needsContext ? RegnumUi.ERROR : RegnumUi.INK, null);
            text(summary, bounds.right() - summaryW, infoY, summaryW, RegnumUi.GOLD,
                    t("header_tooltip", CoinText.exact(state.balance()), state.charters().size(), state.cityCap()));
        } else {
            text(cityLine, left, infoY, content, needsContext ? RegnumUi.ERROR : RegnumUi.MUTED, null);
        }

        if (state != null && state.balance() >= 0 && !needsContext) {
            if (tab == BUY) buyTab(left, content);
            else ownedTab(left, content);
        }

        int btnW = Math.min(76, (content - RegnumUi.GAP) / 2);
        key("back", addRenderableWidget(new RegnumUi.RoyalButton(left, bounds.footerY(), btnW, t("back"), ignored -> onClose())));
        var refresh = key("refresh", addRenderableWidget(new RegnumUi.RoyalButton(bounds.right() - btnW, bounds.footerY(), btnW,
                t("refresh"), ignored -> {
                    if (needsContext) onClose();
                    else send(NpcCharterPackets.OPEN, "", NONE);
                })));
        refresh.active = pending == 0;

        if (state == null && pending == 0) send(NpcCharterPackets.OPEN, "", NONE);
    }

    private void buyTab(int left, int content) {
        int listW = content >= 360 ? content / 2 : content * 9 / 20;
        var catalog = state.catalog();
        int rows = Math.max(1, (bottom - top - RegnumUi.CONTROL - 4) / ROW_H);
        int pages = Math.max(1, Math.ceilDiv(catalog.size(), rows));
        catalogPage = Math.clamp(catalogPage, 0, pages - 1);
        CatalogOption current = selectedOption(catalog);
        for (int i = catalogPage * rows; i < Math.min(catalog.size(), (catalogPage + 1) * rows); i++) {
            var opt = catalog.get(i);
            int rowY = top + (i - catalogPage * rows) * ROW_H;
            var btn = new RegnumUi.RoyalButton(left, rowY, listW, opt.name(), ignored -> {
                selectedPreset = opt.presetId();
                rebuildWidgets();
            });
            btn.setHeight(ROW_H - 1);
            btn.selected(current != null && opt.presetId().equals(current.presetId()));
            btn.setTooltip(Tooltip.create(t("catalog_tooltip", opt.role(), CoinText.exact(opt.price()), opt.owned(), opt.limit())));
            key("catalog" + i, addRenderableWidget(btn));
        }
        if (pages > 1) {
            int navY = bottom - RegnumUi.CONTROL;
            var prev = key("page-", addRenderableWidget(new RegnumUi.RoyalButton(left, navY, RegnumUi.CONTROL,
                    Component.literal("‹"), ignored -> { catalogPage--; rebuildWidgets(); })));
            prev.active = catalogPage > 0;
            var next = key("page+", addRenderableWidget(new RegnumUi.RoyalButton(left + RegnumUi.CONTROL + 2, navY,
                    RegnumUi.CONTROL, Component.literal("›"), ignored -> { catalogPage++; rebuildWidgets(); })));
            next.active = catalogPage < pages - 1;
            Component pageText = t("page", catalogPage + 1, pages);
            int px = left + (RegnumUi.CONTROL + 2) * 2 + 4;
            text(pageText, px, navY + 6, listW - (px - left), RegnumUi.MUTED, null);
        }

        int x = left + listW + RegnumUi.GAP + 4, detailW = bounds.right() - x;
        if (current == null) {
            text(t("no_catalog"), x, top + 4, detailW, RegnumUi.MUTED, null);
            return;
        }
        portraitAppearance = current.appearance();
        portraitX = x;
        portraitY = top;
        text(current.name(), x + 22, top + 1, detailW - 22, RegnumUi.GOLD, null);
        text(current.role(), x + 22, top + 11, detailW - 22, RegnumUi.MUTED, null);
        int y = top + 24;
        text(t("price", CoinText.compact(current.price())), x, y, detailW, RegnumUi.GOLD, CoinText.exact(current.price()));
        y += 12;
        text(t("owned_limit", current.owned(), current.limit()), x, y, detailW,
                current.owned() >= current.limit() ? RegnumUi.ERROR : RegnumUi.INK, null);
        y += 12;
        int totalOwned = state.charters().size();
        text(t("city_cap", totalOwned, state.cityCap()), x, y, detailW,
                totalOwned >= state.cityCap() ? RegnumUi.ERROR : RegnumUi.MUTED, null);

        boolean ready = ready();
        boolean enoughFunds = state.balance() >= current.price();
        boolean underPreset = current.owned() < current.limit();
        boolean underCity = totalOwned < state.cityCap();
        var buyBtn = key("buy", addRenderableWidget(new RegnumUi.RoyalButton(x, bottom - RegnumUi.CONTROL, detailW,
                t("buy"), ignored -> confirmBuy(current), RegnumUi.ButtonStyle.PRIMARY)));
        buyBtn.active = ready && state.canBuy() && enoughFunds && underPreset && underCity;
        String tip = !state.canBuy() ? "tip.permission_buy"
                : !underCity ? "tip.city_limit"
                : !underPreset ? "tip.preset_limit"
                : !enoughFunds ? "tip.funds"
                : "tip.buy";
        buyBtn.setTooltip(Tooltip.create(t(tip)));
    }

    private void ownedTab(int left, int content) {
        int listW = content >= 360 ? content / 2 : content * 9 / 20;
        var charters = state.charters();
        int rows = Math.max(1, (bottom - top - RegnumUi.CONTROL - 4) / ROW_H);
        int pages = Math.max(1, Math.ceilDiv(charters.size(), rows));
        ownedPage = Math.clamp(ownedPage, 0, pages - 1);
        OwnedCharter current = selectedOwned(charters);
        for (int i = ownedPage * rows; i < Math.min(charters.size(), (ownedPage + 1) * rows); i++) {
            var charter = charters.get(i);
            int rowY = top + (i - ownedPage * rows) * ROW_H;
            var btn = new RegnumUi.RoyalButton(left, rowY, listW, charter.presetName(), ignored -> {
                selectedCharter = charter.id();
                rebuildWidgets();
            });
            btn.setHeight(ROW_H - 1);
            btn.selected(current != null && charter.id().equals(current.id()));
            btn.setTooltip(Tooltip.create(charterState(charter)));
            key("owned" + i, addRenderableWidget(btn));
        }
        if (pages > 1) {
            int navY = bottom - RegnumUi.CONTROL;
            var prev = key("page-", addRenderableWidget(new RegnumUi.RoyalButton(left, navY, RegnumUi.CONTROL,
                    Component.literal("‹"), ignored -> { ownedPage--; rebuildWidgets(); })));
            prev.active = ownedPage > 0;
            var next = key("page+", addRenderableWidget(new RegnumUi.RoyalButton(left + RegnumUi.CONTROL + 2, navY,
                    RegnumUi.CONTROL, Component.literal("›"), ignored -> { ownedPage++; rebuildWidgets(); })));
            next.active = ownedPage < pages - 1;
            Component pageText = t("page", ownedPage + 1, pages);
            int px = left + (RegnumUi.CONTROL + 2) * 2 + 4;
            text(pageText, px, navY + 6, listW - (px - left), RegnumUi.MUTED, null);
        }

        int x = left + listW + RegnumUi.GAP + 4, detailW = bounds.right() - x;
        if (current == null) {
            text(t("no_charters"), x, top + 4, detailW, RegnumUi.MUTED, null);
            return;
        }
        text(current.presetName(), x, top + 1, detailW, RegnumUi.GOLD, null);
        int stateColor = !current.placed() ? RoyalGraphics.GREEN : current.loaded() ? RegnumUi.INK : RegnumUi.ERROR;
        text(charterState(current), x, top + 14, detailW, stateColor, null);
        text(Component.literal(current.id().toString()), x, top + 27, detailW, RegnumUi.MUTED,
                Component.literal(current.id().toString()));
        Component hint = !current.placed() ? t("hint.unplaced")
                : current.loaded() ? t("hint.placed") : t("hint.not_loaded");
        if (top + 42 + 10 <= bottom - RegnumUi.CONTROL - 4) {
            text(hint, x, top + 42, detailW, RegnumUi.MUTED, hint);
        }

        boolean ready = ready();
        if (!current.placed()) {
            var placeBtn = key("place", addRenderableWidget(new RegnumUi.RoyalButton(x, bottom - RegnumUi.CONTROL, detailW,
                    t("place"), ignored -> send(NpcCharterPackets.PLACE, "", current.id()), RegnumUi.ButtonStyle.PRIMARY)));
            placeBtn.active = ready && state.canPlace();
            placeBtn.setTooltip(Tooltip.create(t(state.canPlace() ? "tip.place" : "tip.place_location")));
        } else {
            var releaseBtn = key("release", addRenderableWidget(new RegnumUi.RoyalButton(x, bottom - RegnumUi.CONTROL, detailW,
                    t("release"), ignored -> confirmRelease(current), RegnumUi.ButtonStyle.DANGER)));
            releaseBtn.active = ready && state.canRelease() && !current.loaded();
            String tip = current.loaded() ? "tip.release_loaded"
                    : !state.canRelease() ? "tip.permission_release"
                    : "tip.release";
            releaseBtn.setTooltip(Tooltip.create(t(tip)));
        }
    }

    private CatalogOption selectedOption(List<CatalogOption> catalog) {
        if (catalog.isEmpty()) return null;
        if (selectedPreset != null) {
            for (var opt : catalog) if (opt.presetId().equals(selectedPreset)) return opt;
        }
        selectedPreset = catalog.getFirst().presetId();
        return catalog.getFirst();
    }

    private OwnedCharter selectedOwned(List<OwnedCharter> charters) {
        if (charters.isEmpty()) return null;
        if (selectedCharter != null) {
            for (var charter : charters) if (charter.id().equals(selectedCharter)) return charter;
        }
        selectedCharter = charters.getFirst().id();
        return charters.getFirst();
    }

    private static Component charterState(OwnedCharter charter) {
        return Component.translatable("npc.regnum-economy.charter.state."
                + (!charter.placed() ? "unplaced" : charter.loaded() ? "placed" : "not_loaded"));
    }

    private boolean ready() {
        return pending == 0 && !needsRefresh && !needsContext && state != null && state.balance() >= 0;
    }

    private void confirmBuy(CatalogOption option) {
        long rev = state.revision();
        UUID session = state.session();
        openConfirmation(new RoyalConfirmationScreen(this, t("confirm_buy_title", option.name()),
                t("confirm_buy_body", CoinText.exact(option.price()), context.entity().name()), false, () -> {
            if (state != null && state.revision() == rev && state.session().equals(session)) {
                send(NpcCharterPackets.BUY, option.presetId(), NONE);
            } else {
                feedback = t("result.stale");
                feedbackError = true;
            }
        }));
    }

    private void confirmRelease(OwnedCharter charter) {
        long rev = state.revision();
        UUID session = state.session();
        openConfirmation(new RoyalConfirmationScreen(this, t("confirm_release_title", charter.presetName()),
                t("confirm_release_body"), true, () -> {
            if (state != null && state.revision() == rev && state.session().equals(session)) {
                send(NpcCharterPackets.RELEASE, "", charter.id());
            } else {
                feedback = t("result.stale");
                feedbackError = true;
            }
        }));
    }

    private void openConfirmation(Screen screen) {
        confirmation = screen;
        minecraft.setScreen(screen);
    }

    private void send(int action, String preset, UUID charterId) {
        if (pending != 0 || nextRequest == Long.MAX_VALUE) return;
        if (testSend == null && !ClientPlayNetworking.canSend(Request.TYPE)) return;
        if (action != NpcCharterPackets.OPEN && !ready()) return;
        pending = latestRequest = ++nextRequest;
        sentAt = System.currentTimeMillis();
        feedback = t("loading");
        feedbackError = false;
        var request = new Request(screen, pending, state == null ? NONE : state.session(),
                state == null ? 0 : state.revision(), action, context.entity().ref(), preset == null ? "" : preset,
                charterId == null ? NONE : charterId);
        if (testSend != null) testSend.accept(request);
        else ClientPlayNetworking.send(request);
        rebuildWidgets();
    }

    void accept(NpcCharterPackets.State incoming) {
        if (!screen.equals(incoming.screen())) return;
        if (incoming.request() != 0 && incoming.request() != latestRequest) return;
        this.state = incoming;
        pending = 0;
        lastReadAt = System.currentTimeMillis();
        String res = incoming.result();
        needsContext = res.equals("stale_context") || res.equals("missing_entity");
        needsRefresh = incoming.balance() < 0 || res.equals("stale");
        boolean ok = res.equals("ready") || res.equals("bought") || res.equals("placed") || res.equals("released");
        feedback = res.equals("ready") ? Component.empty() : t("result." + res);
        feedbackError = !ok;
        if (res.equals("bought")) tab = OWNED;
        rebuildWidgets();
    }

    @Override
    public void tick() {
        if (minecraft.player == null || minecraft.level == null) {
            if (testSend == null) minecraft.setScreen(null);
            return;
        }
        if (pending != 0 && System.currentTimeMillis() - sentAt > 10_000) {
            pending = 0;
            needsRefresh = true;
            feedback = t("result.retry");
            feedbackError = true;
            rebuildWidgets();
        }
        if (confirmation == null && pending == 0 && state != null && !needsRefresh && !needsContext
                && System.currentTimeMillis() - lastReadAt > 10_000) {
            send(NpcCharterPackets.OPEN, "", NONE);
        }
    }

    @Override
    public void onClose() {
        confirmation = null;
        if (active == this) active = null;
        if (testSend == null && minecraft != null && minecraft.player != null && minecraft.level != null
                && state != null && nextRequest < Long.MAX_VALUE && ClientPlayNetworking.canSend(Request.TYPE)) {
            ClientPlayNetworking.send(new Request(screen, ++nextRequest, state.session(), state.revision(),
                    NpcCharterPackets.CLOSE, context.entity().ref(), "", NONE));
        }
        if (minecraft != null) {
            minecraft.setScreen(minecraft.player == null || minecraft.level == null ? null : returnTo);
        }
    }

    private <W extends AbstractWidget> W key(String key, W widget) {
        keyed.put(key, widget);
        return widget;
    }

    private void text(Component value, int x, int y, int width, int color, Component tooltip) {
        texts.add(new Text(value, x, y, width, color, tooltip));
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        g.fill(0, 0, width, height, RegnumUi.BACKGROUND);
        EconomyArt.folio(g, font, title, bounds.x(), bounds.y(), bounds.width(), bounds.height(), Icon.TREASURY, EconomyArt.LEDGER);
        hoverText = null;
        if (portraitAppearance != null && portraitX >= 0) {
            NpcPortrait.face(g, portraitAppearance, portraitX, portraitY, 18, 18);
        }
        for (var text : texts) {
            RoyalGraphics.line(g, font, text.text(), text.x(), text.y(), text.width(), text.color());
            if (mouseX >= text.x() && mouseX < text.x() + text.width()
                    && mouseY >= text.y() - 1 && mouseY < text.y() + 10) {
                if (text.tooltip() != null) hoverText = text.tooltip();
                else if (font.width(text.text()) > text.width()) hoverText = text.text();
            }
        }
        Component statusLine = pending != 0 ? t("loading") : feedback;
        if (!statusLine.getString().isEmpty()) {
            RegnumUi.feedback(g, font, statusLine, bounds.left(), statusY, bounds.contentWidth(),
                    feedbackError ? RegnumUi.Feedback.ERROR : RegnumUi.Feedback.NEUTRAL);
        }
        super.render(g, mouseX, mouseY, delta);
        if (hoverText != null) RegnumUi.tooltip(g, font, hoverText, mouseX, mouseY);
    }

    @Override
    public Component getNarrationMessage() {
        return title.copy().append(". ").append(context.entity().name()).append(". ").append(feedback);
    }

    private static MutableComponent t(String key, Object... args) {
        return Component.translatable("screen.regnum-economy.charters." + key, args);
    }
}
