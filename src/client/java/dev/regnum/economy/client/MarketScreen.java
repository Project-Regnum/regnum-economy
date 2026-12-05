package dev.regnum.economy.client;

import dev.regnum.economy.market.MarketPackets;
import dev.regnum.economy.market.MarketPackets.Row;
import dev.sakhno.regnum.ui.client.RegnumUi;
import dev.sakhno.regnum.ui.client.PlayerFaces;
import dev.sakhno.regnum.ui.client.RoyalConfirmationScreen;
import dev.sakhno.regnum.ui.client.RoyalControlButton;
import dev.sakhno.regnum.ui.client.RoyalGraphics;
import dev.sakhno.regnum.ui.client.RoyalGraphics.Icon;
import dev.sakhno.regnum.ui.client.RoyalScreen;
import dev.sakhno.regnum.ui.client.RoyalTabs;
import dev.sakhno.regnum.ui.client.UiFormats;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Locale;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

/**
 * City market screen. Everything shown comes from the server's last {@link MarketPackets.State};
 * every button sends a request with the session token, revision and a new request ID, and waits
 * for the server's answer before allowing another change.
 */
final class MarketScreen extends RoyalScreen {
    private static final String TEXT = "screen.regnum-economy.market.";
    private static final long TIMEOUT_MS = 8_000;
    private static final int GRID_COLUMNS = 9;

    private MarketPackets.State state;
    private RegnumUi.FolioBounds bounds;
    private int top, listWidth, detailX;
    private int selected;
    private boolean posting, buyOrder;
    private int postSlot = -1;
    private long nextRequest, pending, sentAt;
    private int lastAction = -1, ownBefore;
    private Component feedback;
    private EditBox quantity, postQuantity, postPrice, search;
    private String query = "";
    private final Map<Integer, MarketPackets.Party> parties = new HashMap<>();
    private String quantityValue = "1", postQuantityValue = "", postPriceValue = "";
    private final List<ListingRow> rows = new ArrayList<>();
    private final List<SlotButton> slots = new ArrayList<>();
    /** Layout checks render the picker without a live player. */
    private net.minecraft.world.entity.player.Inventory testInventory;

    private net.minecraft.world.entity.player.Inventory inventory() {
        var player = Minecraft.getInstance().player;
        return testInventory != null ? testInventory : player == null ? null : player.getInventory();
    }

    MarketScreen(MarketPackets.State state) {
        super(text("title"));
        this.state = state;
        feedback = state.result();
    }

    private static Component text(String key, Object... args) {
        return Component.translatable(TEXT + key, args);
    }

    /** Apply a server reply for this screen; replies to older requests are ignored. */
    void accept(MarketPackets.State next) {
        if (!next.screen().equals(state.screen()) || next.request() != 0 && next.request() < pending) return;
        boolean answered = next.request() != 0 && next.request() == pending;
        if (answered) pending = 0;
        boolean posted = answered && (lastAction == MarketPackets.SELL || lastAction == MarketPackets.ORDER) && next.own() > ownBefore;
        state = next;
        parties.clear();
        feedback = next.result();
        if (selected >= next.rows().size()) selected = Math.max(0, next.rows().size() - 1);
        if (posted) {
            // The offer exists now: return to the list and start the next one from scratch.
            posting = false;
            postSlot = -1;
            postQuantityValue = postPriceValue = "";
            if (postQuantity != null) postQuantity.setValue("");
            if (postPrice != null) postPrice.setValue("");
        } else if (posting && postSlotChanged()) {
            postSlot = -1;
        }
        rebuildWidgets();
    }

    void acceptParties(MarketPackets.Parties page) {
        if (!state.screen().equals(page.screen()) || !state.session().equals(page.session())
                || state.request() != page.request() || state.revision() != page.revision()) return;
        parties.clear();
        for (var party : page.entries()) parties.put(party.order(), party);
    }

    private Component seller(Row row) {
        if (row.own()) return text("your_listing");
        var party = parties.get(row.id());
        return party == null || party.name().isBlank() ? text("seller_unknown") : Component.literal(party.name());
    }

    private void search() {
        if (!idle() || !ClientPlayNetworking.canSend(MarketPackets.Search.TYPE)) return;
        query = search.getValue().strip();
        String needle = query.toLowerCase(Locale.ROOT);
        var ids = needle.isEmpty() ? List.<Integer>of() : BuiltInRegistries.ITEM.stream()
                .filter(item -> Component.translatable(item.getDescriptionId()).getString().toLowerCase(Locale.ROOT).contains(needle))
                .limit(MarketPackets.SEARCH_ITEMS).map(BuiltInRegistries.ITEM::getId).toList();
        pending = ++nextRequest; sentAt = Util.getMillis(); lastAction = MarketPackets.REFRESH;
        selected = 0;
        ClientPlayNetworking.send(new MarketPackets.Search(state.screen(), state.session(), pending, state.filter(), query, ids));
    }

    private boolean postSlotChanged() {
        var inventory = inventory();
        return inventory == null || postSlot < 0 || inventory.getItem(postSlot).isEmpty();
    }

    private void send(int action, int a, int b, long c, int d, int e) {
        if (pending != 0 || !state.open() || !ClientPlayNetworking.canSend(MarketPackets.Request.TYPE)) return;
        long request = ++nextRequest;
        pending = request;
        sentAt = Util.getMillis();
        lastAction = action;
        ownBefore = state.own();
        feedback = text("pending");
        ClientPlayNetworking.send(new MarketPackets.Request(state.screen(), request, state.session(), state.revision(), action,
                state.page(), state.filter(), a, b, c, d, e));
        rebuildWidgets();
    }

    private void refresh(int page, int filter) {
        if (pending != 0 || !state.open() || !ClientPlayNetworking.canSend(MarketPackets.Request.TYPE)) return;
        long request = ++nextRequest;
        pending = request;
        sentAt = Util.getMillis();
        ClientPlayNetworking.send(new MarketPackets.Request(state.screen(), request, state.session(), state.revision(),
                MarketPackets.REFRESH, page, filter, 0, 0, 0, 0, 0));
        rebuildWidgets();
    }

    @Override
    public void tick() {
        if (pending != 0 && Util.getMillis() - sentAt >= TIMEOUT_MS) {
            pending = 0;
            feedback = text("timeout");
            rebuildWidgets();
        }
    }

    @Override
    protected void init() {
        if (quantity != null) quantityValue = quantity.getValue();
        if (postQuantity != null) postQuantityValue = postQuantity.getValue();
        if (postPrice != null) postPriceValue = postPrice.getValue();
        quantity = postQuantity = postPrice = search = null;
        rows.clear();
        slots.clear();
        bounds = RegnumUi.folioBounds(width, height, 424, 240);
        top = bounds.y() + (posting ? 52 : 57);
        listWidth = bounds.contentWidth() * 49 / 100;
        detailX = bounds.left() + listWidth + RegnumUi.GAP;
        if (!state.open()) {
            setInitialFocus(addRenderableWidget(new RegnumUi.RoyalButton(bounds.right() - 80, bounds.footerY(), 80,
                    text("close"), button -> onClose())));
            return;
        }
        if (posting) initPost();
        else initBrowse();
    }

    private boolean idle() {
        return pending == 0 && state.open();
    }

    private void initBrowse() {
        int left = bounds.left();
        search = addRenderableWidget(RegnumUi.field(font, left, top - 24, listWidth - 25, text("search")));
        search.setHint(text("search"));
        search.setMaxLength(MarketPackets.SEARCH_LIMIT);
        search.setValue(query);
        search.active = idle();
        var searchButton = addRenderableWidget(new RoyalControlButton(left + listWidth - 21, top - 24, 21,
                text("search"), Icon.SEARCH, true, button -> search()));
        searchButton.active = idle();
        var filters = List.of(text("catalogue_all"), text("catalogue_mine"), text("catalogue_sales"), text("catalogue_orders"));
        RoyalTabs.tabs(font, detailX, top - 24, bounds.right() - detailX, filters,
                state.filter(), RoyalGraphics.GOLD, filter -> { selected = 0; refresh(1, filter); }, idle())
                .forEach(this::addRenderableWidget);
        for (int i = 0; i < state.rows().size(); i++) {
            Row row = state.rows().get(i);
            int index = i;
            Component label = text(row.sell() ? "row_sell" : "row_buy", row.quantity(), itemName(row.item()));
            var widget = new ListingRow(left + 3, top + 15 + i * ListingRow.HEIGHT, listWidth - 6, row.item(), label,
                    CoinText.compact(row.price()), i == selected, () -> { selected = index; rebuildWidgets(); }, () -> seller(row));
            widget.setTooltip(Tooltip.create(text("price_each", CoinText.exact(row.price()))));
            rows.add(addRenderableWidget(widget));
        }
        int detailWidth = bounds.right() - detailX;
        int half = (detailWidth - 12 - RegnumUi.GAP) / 2;
        Row row = selectedRow();
        if (row != null) {
            quantity = addRenderableWidget(RegnumUi.field(font, detailX + 6, top + 62, half, text("quantity")));
            quantity.setMaxLength(4);
            quantity.setFilter(value -> value.chars().allMatch(Character::isDigit));
            quantity.setValue(quantityValue);
            quantity.setHint(text("quantity_hint", row.quantity()));
            quantity.setEditable(idle() && !row.own());
            quantity.visible = !row.own();
            Component label = row.own() ? text("cancel_offer") : text(row.sell() ? "buy" : "deliver");
            var action = addRenderableWidget(new RegnumUi.RoyalButton(detailX + 6, top + 86, half, label, button -> {
                if (row.own()) send(MarketPackets.CANCEL, row.id(), 0, 0, 0, 0);
                else reviewFill(row);
            }, row.own() ? RegnumUi.ButtonStyle.NORMAL : RegnumUi.ButtonStyle.PRIMARY));
            action.active = idle() && (row.own() || state.active() && amount(quantity) >= 1 && amount(quantity) <= row.quantity());
            if (!row.own() && !state.active()) action.setTooltip(Tooltip.create(text("inactive")));
            if (state.moderator() && !row.own()) {
                var remove = addRenderableWidget(new RegnumUi.RoyalButton(detailX + 6 + half + RegnumUi.GAP, top + 86, half,
                        text("remove"), button -> send(MarketPackets.REMOVE, row.id(), 0, 0, 0, 0), RegnumUi.ButtonStyle.DANGER));
                remove.active = idle();
                remove.setTooltip(Tooltip.create(text("remove_help")));
            }
            // Update the button in place; rebuilding the screen while typing would move focus.
            quantity.setResponder(value -> action.active = row.own() ? idle() : canFill(row));
        }

        int rowA = bounds.footerY() - 26;
        var previous = addRenderableWidget(new RoyalControlButton(left, rowA, 24, text("previous"), Icon.BACK, true,
                button -> refresh(state.page() - 1, state.filter())));
        previous.active = idle() && state.page() > 1;
        previous.setTooltip(Tooltip.create(text("previous")));
        var next = addRenderableWidget(new RoyalControlButton(left + 26, rowA, 24, text("next"), Icon.NEXT, true,
                button -> refresh(state.page() + 1, state.filter())));
        next.active = idle() && state.page() < state.pages();
        next.setTooltip(Tooltip.create(text("next")));
        int column = (bounds.contentWidth() - RegnumUi.GAP * 3) / 4;
        int footer = bounds.footerY();
        var sell = addRenderableWidget(new RegnumUi.RoyalButton(left, footer, column, text("sell"), button -> startPost(false)));
        var order = addRenderableWidget(new RegnumUi.RoyalButton(left + column + RegnumUi.GAP, footer, column, text("order"),
                button -> startPost(true)));
        sell.active = order.active = idle() && state.active() && state.own() < state.limit();
        if (state.own() >= state.limit()) sell.setTooltip(Tooltip.create(text("limit_reached", state.limit())));
        var claim = addRenderableWidget(new RegnumUi.RoyalButton(left + 2 * (column + RegnumUi.GAP), footer, column,
                text("collect"), button -> send(MarketPackets.CLAIM, 0, 0, 0, 0, 0)));
        claim.active = idle() && (state.claimItems() > 0 || state.claimCoins() > 0);
        claim.setTooltip(Tooltip.create(text("collect_help", state.claimItems(), CoinText.exact(state.claimCoins()))));
        var close = addRenderableWidget(new RegnumUi.RoyalButton(bounds.right() - column, footer, column, text("close"),
                button -> onClose()));
        setInitialFocus(rows.isEmpty() ? close : rows.get(Math.min(selected, rows.size() - 1)));
    }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (search != null && search.isFocused()
                && (key == org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER || key == org.lwjgl.glfw.GLFW.GLFW_KEY_KP_ENTER)) {
            search();
            return true;
        }
        return super.keyPressed(key, scanCode, modifiers);
    }

    private void reviewFill(Row row) {
        if (!canFill(row)) return;
        int count = (int)amount(quantity);
        if (row.price() > Long.MAX_VALUE / count) return;
        long gross = row.price() * count;
        var party = parties.get(row.id());
        int remainder = party == null ? -1 : party.taxRemainder();
        var terms = text("review_quantity", UiFormats.number(count), itemName(row.item())).copy().append("\n")
                .append(text("price_each", CoinText.exact(row.price()))).append("\n")
                .append(text("total", CoinText.exact(gross))).append("\n").append(text("tax", row.taxRate()));
        if (remainder >= 0) {
            long tax = gross / 100 * row.taxRate() + (gross % 100 * row.taxRate() + remainder) / 100;
            terms.append("\n").append(text(row.sell() ? "tax_withheld" : "net_payment",
                    CoinText.exact(row.sell() ? tax : gross - tax)));
        }
        var revision = state.revision();
        minecraft.setScreen(new RoyalConfirmationScreen(this, text(row.sell() ? "buy" : "deliver"), terms, false, () -> {
            if (state.revision() != revision) return;
            send(row.sell() ? MarketPackets.BUY : MarketPackets.DELIVER, row.id(), count, row.price(), remainder + 1, 0);
        }));
    }

    private boolean canFill(Row row) {
        long amount = amount(quantity);
        return idle() && state.active() && amount >= 1 && amount <= row.quantity();
    }

    private void startPost(boolean buy) {
        posting = true;
        buyOrder = buy;
        rebuildWidgets();
    }

    private void initPost() {
        int left = bounds.left();
        var inventory = inventory();
        if (inventory != null) {
            // Show the main inventory first and the hotbar last, as in the vanilla inventory.
            for (int i = 0; i < 36; i++) {
                int slot = i < 27 ? i + 9 : i - 27;
                ItemStack stack = inventory.getItem(slot);
                var button = new SlotButton(left + 3 + (i % GRID_COLUMNS) * 18, top + 15 + (i / GRID_COLUMNS) * 18, stack,
                        slot == postSlot, () -> { postSlot = slot; rebuildWidgets(); });
                button.active = idle() && !stack.isEmpty();
                slots.add(addRenderableWidget(button));
            }
        }
        int fieldX = left + 3 + GRID_COLUMNS * 18 + RegnumUi.GAP;
        int fieldWidth = bounds.right() - fieldX;
        postQuantity = addRenderableWidget(RegnumUi.field(font, fieldX, top + 14, fieldWidth, text("post_quantity")));
        postQuantity.setMaxLength(4);
        postQuantity.setFilter(value -> value.chars().allMatch(Character::isDigit));
        postQuantity.setValue(postQuantityValue);
        postQuantity.setHint(text("post_quantity_hint"));
        postPrice = addRenderableWidget(RegnumUi.field(font, fieldX, top + 48, fieldWidth, text("post_price")));
        postPrice.setMaxLength(18);
        postPrice.setFilter(value -> value.chars().allMatch(Character::isDigit));
        postPrice.setValue(postPriceValue);
        postPrice.setHint(text("post_price_hint"));
        postQuantity.setEditable(idle());
        postPrice.setEditable(idle());

        int half = (bounds.contentWidth() - RegnumUi.GAP) / 2;
        var back = addRenderableWidget(new RegnumUi.RoyalButton(left, bounds.footerY(), half, text("back"), button -> {
            posting = false;
            rebuildWidgets();
        }));
        var post = addRenderableWidget(new RegnumUi.RoyalButton(left + half + RegnumUi.GAP, bounds.footerY(), half,
                text(buyOrder ? "post_order" : "post_sell"), button -> post(), RegnumUi.ButtonStyle.PRIMARY));
        post.active = postReady();
        post.setTooltip(Tooltip.create(text("post_help")));
        postQuantity.setResponder(value -> post.active = postReady());
        postPrice.setResponder(value -> post.active = postReady());
        setInitialFocus(postSlot >= 0 ? postQuantity : slots.isEmpty() ? back : slots.getFirst());
    }

    private ItemStack postItem() {
        var inventory = inventory();
        return inventory == null || postSlot < 0 ? ItemStack.EMPTY : inventory.getItem(postSlot);
    }

    private boolean postReady() {
        ItemStack item = postItem();
        long amount = amount(postQuantity), each = amount(postPrice);
        return idle() && !item.isEmpty() && amount >= 1 && each >= 1 && (buyOrder || amount <= item.getCount());
    }

    private void post() {
        ItemStack item = postItem();
        if (!postReady()) return;
        int amount = (int)amount(postQuantity);
        long each = amount(postPrice);
        if (each > Long.MAX_VALUE / amount) return;
        int slot = postSlot, count = item.getCount(), itemId = BuiltInRegistries.ITEM.getId(item.getItem());
        long revision = state.revision();
        int action = buyOrder ? MarketPackets.ORDER : MarketPackets.SELL;
        var terms = text("review_quantity", UiFormats.number(amount), itemName(item)).copy().append("\n")
                .append(text("price_each", CoinText.exact(each))).append("\n")
                .append(text(buyOrder ? "reserve" : "receive_gross", CoinText.exact(each * amount))).append("\n")
                .append(text("fee", CoinText.exact(state.fee()))).append("\n").append(text("tax", state.tax()));
        minecraft.setScreen(new RoyalConfirmationScreen(this, text(buyOrder ? "post_order" : "post_sell"), terms, false, () -> {
            if (state.revision() == revision) send(action, slot, amount, each, itemId, count);
        }));
    }

    private static long amount(EditBox field) {
        if (field == null) return 0;
        String value = field.getValue();
        if (value.isEmpty() || value.length() > 18) return 0;
        return Long.parseLong(value);
    }

    /** A renamed item also shows its real type, as in the chat listing. */
    static Component itemName(ItemStack stack) {
        if (!stack.has(net.minecraft.core.component.DataComponents.CUSTOM_NAME)) return stack.getHoverName();
        return Component.translatable("message.regnum-economy.market.item_renamed", stack.getHoverName(),
                Component.translatable(stack.getItem().getDescriptionId()));
    }

    private Row selectedRow() {
        return selected < state.rows().size() ? state.rows().get(selected) : null;
    }

    @Override
    public void onClose() {
        if (state.open() && ClientPlayNetworking.canSend(MarketPackets.Request.TYPE)) {
            ClientPlayNetworking.send(new MarketPackets.Request(state.screen(), ++nextRequest, state.session(), state.revision(),
                    MarketPackets.CLOSE, 1, 0, 0, 0, 0, 0, 0));
        }
        super.onClose();
    }

    @Override
    public Component getNarrationMessage() {
        var message = Component.literal(state.name()).append(". ")
                .append(text("wallet", CoinText.compact(state.wallet()))).append(". ");
        Row row = posting ? null : selectedRow();
        if (row != null) message.append(detailLine(row)).append(". ");
        return message.append(feedback);
    }

    private Component detailLine(Row row) {
        return text(row.sell() ? "row_sell" : "row_buy", row.quantity(), itemName(row.item())).copy().append(" · ")
                .append(text("price_each", CoinText.exact(row.price())));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        graphics.fill(0, 0, width, height, RegnumUi.BACKGROUND);
        Component title = state.name().isEmpty() ? text("title") : Component.literal(state.name());
        EconomyArt.folio(graphics, font, title, bounds.x(), bounds.y(), bounds.width(), bounds.height(), Icon.COINS, EconomyArt.MARKET);
        int left = bounds.left(), right = bounds.right(), header = bounds.y() + (posting ? 37 : 21);
        if (state.open()) {
            String heading = posting ? buyOrder ? "heading_order" : "heading_sell" : "heading";
            if (posting) line(graphics, text(heading), left, header, listWidth, RegnumUi.GOLD);
            Component wallet = text("wallet", CoinText.compact(state.wallet()));
            int walletWidth = Math.min(font.width(wallet), bounds.contentWidth() - listWidth - RegnumUi.GAP);
            line(graphics, wallet, right - walletWidth, header, walletWidth, RegnumUi.INK);
            if (posting) renderPost(graphics);
            else renderBrowse(graphics);
        }
        int feedbackX = state.open() && !posting ? left + 58 : left;
        int feedbackY = state.open() ? bounds.footerY() - 26 : top;
        var lines = font.split(feedback, right - feedbackX);
        for (int i = 0; i < Math.min(2, lines.size()); i++) {
            graphics.drawString(font, lines.get(i), feedbackX, feedbackY + 1 + 10 * i, RegnumUi.GOLD, false);
        }
        super.render(graphics, mouseX, mouseY, delta);
        for (var row : rows) {
            if (mouseX >= row.getX() && mouseX < row.getX() + 18 && mouseY >= row.getY() && mouseY < row.getBottom()) {
                graphics.renderTooltip(font, row.item(), mouseX, mouseY);
            }
        }
        for (var slot : slots) {
            if (slot.isHovered() && !slot.stack.isEmpty()) graphics.renderTooltip(font, slot.stack, mouseX, mouseY);
        }
        if (lines.size() > 2 && mouseY >= feedbackY && mouseY < feedbackY + 20 && mouseX >= feedbackX) {
            RegnumUi.tooltip(graphics, font, feedback, mouseX, mouseY);
        }
    }

    private void renderBrowse(GuiGraphics graphics) {
        int left = bounds.left(), right = bounds.right();
        RegnumUi.panel(graphics, left, top, left + listWidth, top + 110);
        RegnumUi.panel(graphics, detailX, top, right, top + 110);
        String filter = state.filter() == MarketPackets.FILTER_MINE ? "mine_page" : "page";
        line(graphics, text(filter, state.page(), state.pages()), left + 6, top + 4, listWidth - 12, RegnumUi.MUTED);
        if (state.rows().isEmpty()) {
            line(graphics, text(state.filter() == MarketPackets.FILTER_MINE ? "mine_empty" : "empty"), left + 6, top + 20,
                    listWidth - 12, RegnumUi.MUTED);
        }
        int x = detailX + 6, width = right - x - 6;
        Row row = selectedRow();
        if (row == null) {
            line(graphics, text(state.active() ? "select" : "inactive"), x, top + 6, width, RegnumUi.MUTED);
        } else {
            var party = parties.get(row.id());
            if (party != null) PlayerFaces.draw(graphics, party.player(), right - 24, top + 7, 16);
            line(graphics, itemName(row.item()), x, top + 6, width - 17, RegnumUi.INK);
            line(graphics, text(row.sell() ? "detail_sell" : "detail_buy", row.quantity()), x, top + 18, width, RegnumUi.MUTED);
            line(graphics, text("price_each", CoinText.exact(row.price())), x, top + 29, width, RegnumUi.GOLD);
            line(graphics, text(row.sell() ? "seller_line" : "buyer_line", seller(row)), x, top + 40, width, RegnumUi.MUTED);
            line(graphics, text("tax", row.taxRate()), x, top + 51, width, RegnumUi.MUTED);
            if (!row.own()) {
                long amount = amount(quantity);
                Component total = amount >= 1 && amount <= row.quantity() && row.price() <= Long.MAX_VALUE / amount
                        ? text("total", CoinText.exact(row.price() * amount)) : text("quantity_range", row.quantity());
                line(graphics, total, detailX + 6 + quantity.getWidth() + RegnumUi.GAP, top + 68,
                        right - detailX - quantity.getWidth() - 18, RegnumUi.INK);
            }
        }
    }

    private void renderPost(GuiGraphics graphics) {
        int left = bounds.left(), right = bounds.right();
        RegnumUi.panel(graphics, left, top, left + 6 + GRID_COLUMNS * 18, top + 110);
        line(graphics, text(buyOrder ? "pick_template" : "pick_item"), left + 6, top + 4, GRID_COLUMNS * 18 - 6, RegnumUi.MUTED);
        ItemStack item = postItem();
        line(graphics, item.isEmpty() ? text("nothing_picked") : item.getHoverName(), left + 6, top + 92,
                GRID_COLUMNS * 18 - 6, item.isEmpty() ? RegnumUi.MUTED : RegnumUi.INK);
        int x = postQuantity.getX(), width = right - x;
        line(graphics, text("post_quantity"), x, top + 3, width, RegnumUi.MUTED);
        line(graphics, text("post_price"), x, top + 37, width, RegnumUi.MUTED);
        long amount = amount(postQuantity), each = amount(postPrice);
        Component total = amount >= 1 && each >= 1 && each <= Long.MAX_VALUE / amount
                ? text(buyOrder ? "reserve" : "receive_gross", CoinText.exact(each * amount)) : text("enter_terms");
        line(graphics, total, x, top + 74, width, RegnumUi.INK);
        line(graphics, text("fee", CoinText.exact(state.fee())), x, top + 85, width, state.fee() > 0 ? RegnumUi.GOLD : RegnumUi.MUTED);
        line(graphics, text("tax", state.tax()), x, top + 96, width, RegnumUi.MUTED);
    }

    private void line(GuiGraphics graphics, Component value, int x, int y, int width, int color) {
        if (width > 0) graphics.drawString(font, RegnumUi.ellipsize(font, value, width), x, y, color, false);
    }

    /** One inventory slot to pick the item to sell, or the template for a buy order. */
    private static final class SlotButton extends AbstractButton {
        final ItemStack stack;
        private final Runnable action;
        private final boolean picked;

        SlotButton(int x, int y, ItemStack stack, boolean picked, Runnable action) {
            super(x, y, 18, 18, stack.isEmpty() ? Component.translatable(TEXT + "empty_slot") : stack.getHoverName());
            this.stack = stack;
            this.picked = picked;
            this.action = action;
        }

        @Override public void onPress() { action.run(); }

        @Override
        protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
            int border = picked ? RegnumUi.GOLD : isHoveredOrFocused() && active ? RegnumUi.SELECTED : RegnumUi.BORDER;
            graphics.fill(getX(), getY(), getX() + 18, getY() + 18, border);
            graphics.fill(getX() + 1, getY() + 1, getX() + 17, getY() + 17, picked ? RegnumUi.HOVER : RegnumUi.RECESS);
            if (!stack.isEmpty()) {
                graphics.renderItem(stack, getX() + 1, getY() + 1);
                graphics.renderItemDecorations(Minecraft.getInstance().font, stack, getX() + 1, getY() + 1);
            }
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }
}
