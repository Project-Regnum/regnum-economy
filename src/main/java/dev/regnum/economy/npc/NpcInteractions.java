package dev.regnum.economy.npc;

import dev.regnum.economy.market.NpcMerchants;
import dev.regnum.economy.market.SystemBuyers;
import dev.regnum.economy.inventory.InventoryPlan;
import dev.regnum.economy.npc.NpcPackets.ShopAction;
import dev.regnum.economy.npc.NpcPackets.ShopView;
import dev.regnum.economy.money.CoinBalances;
import dev.regnum.economy.money.WalletMenu;
import dev.sakhno.regnum.nations.api.v1.NationsApi;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.Util;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import static dev.regnum.economy.npc.Npcs.text;

final class NpcInteractions {
    private static final long SESSION_MS = 60_000;
    private static final long OPEN_COOLDOWN_MS = 200;
    private static final Map<ServerPlayer, Session> SESSIONS = new HashMap<>();
    private static final List<ShopAction> LISTING_ACTIONS = ShopAction.LISTINGS;
    private static final int ESCROW_PAGE = 5;

    /** Repeat the last successful trade from the catalogue, still through a review. */
    private record Again(boolean purchase, int lots) { }

    record Choice(Component label, Consumer<String> action) { }
    private record Field(int limit, Component hint, String value) {
        static final Field NONE = new Field(0, Component.empty(), "");
    }
    record Ticket(UUID token, long opened, int choices, int inputLimit) {
        boolean accepts(NpcPackets.Select request, long now) {
            return token.equals(request.token()) && now - opened < SESSION_MS
                    && request.choice() >= 0 && request.choice() < choices
                    && RegnumNpc.validText(request.input(), inputLimit);
        }
    }
    private record Session(RegnumNpc npc, Ticket ticket, boolean editing, List<Choice> choices) { }

    private NpcInteractions() { }

    static void register() {
        NpcPackets.register();
        ServerPlayNetworking.registerGlobalReceiver(NpcPackets.Select.TYPE, (request, context) -> select(context.player(), request));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> SESSIONS.remove(handler.player));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> SESSIONS.keySet().removeIf(player -> player.server == server));
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTickCount() % 100 == 0) {
                long now = Util.getMillis();
                SESSIONS.entrySet().removeIf(entry -> entry.getKey().server == server && now - entry.getValue().ticket.opened() >= SESSION_MS);
            }
        });
    }

    static void open(ServerPlayer player, RegnumNpc npc) {
        var current = SESSIONS.get(player);
        if (current != null && Util.getMillis() - current.ticket.opened() < OPEN_COOLDOWN_MS) return;
        if (player.containerMenu != player.inventoryMenu || !ServerPlayNetworking.canSend(player, NpcPackets.Page.TYPE)) {
            player.displayClientMessage(text("result.unavailable"), true);
            return;
        }
        if (!npc.active() && Npcs.canManage(player, npc)) {
            edit(player, npc);
        } else if (Npcs.canInteract(player, npc)) {
            npc.lookAt(player, 180, 45);
            npc.setYBodyRot(npc.getYHeadRot());
            if (npc.role().feature() == NpcRole.Feature.BUYER || npc.role().feature() == NpcRole.Feature.SYSTEM_BUYER) {
                browse(player, npc, 0, Component.empty());
            } else welcome(player, npc);
        } else {
            player.displayClientMessage(text("result.unavailable"), true);
        }
    }

    static void select(ServerPlayer player, NpcPackets.Select request) {
        Session session = SESSIONS.get(player);
        if (session == null || !session.ticket.accepts(request, Util.getMillis())) return;
        SESSIONS.remove(player);
        if (player.containerMenu != player.inventoryMenu
                || !(session.editing ? Npcs.canManage(player, session.npc) : Npcs.canInteract(player, session.npc))) {
            if (ServerPlayNetworking.canSend(player, NpcPackets.Page.TYPE)) {
                show(player, session.npc, false, text("result.unavailable"), ItemStack.EMPTY, Field.NONE, List.of());
            }
            return;
        }
        session.choices.get(request.choice()).action.accept(request.input());
    }

    private static void welcome(ServerPlayer player, RegnumNpc npc) {
        List<Choice> choices = new ArrayList<>();
        switch (npc.role().feature()) {
            case MERCHANT, BUYER, SYSTEM_BUYER -> choices.add(choice("browse", () -> browse(player, npc, 0, Component.empty())));
            case WALLET -> choices.add(choice("bank", () -> bank(player, npc)));
            case CITY, DIALOGUE -> { }
        }
        choices.add(choice("more", () -> details(player, npc)));
        if (Npcs.city(player, npc) != null) choices.add(choice("city", () -> city(player, npc)));
        boolean primaryAction = npc.role().feature() != NpcRole.Feature.CITY && npc.role().feature() != NpcRole.Feature.DIALOGUE;
        if (Npcs.canManage(player, npc)) choices.add(choice("edit", () -> edit(player, npc)));
        conversation(player, npc, npc.greetingText(), choices, List.of(), primaryAction ? 0 : -1, -1);
    }

    private static void details(ServerPlayer player, RegnumNpc npc) {
        conversation(player, npc, npc.detailsText(), List.of(back(player, npc)), List.of(), -1, 0);
    }

    private static void city(ServerPlayer player, RegnumNpc npc) {
        var city = Npcs.city(player, npc);
        if (city == null) { welcome(player, npc); return; }
        var owner = player.server.getPlayerList().getPlayer(city.owner());
        Component ownerLabel = owner == null ? Component.literal(city.owner().toString()) : owner.getDisplayName();
        Component kingdom = city.kingdom().map(id -> NationsApi.get(player.server).kingdom(id).value()
                .<Component>map(sovereign -> Component.literal(sovereign.name())).orElse(text("city.unknown")))
                .orElse(text("city.independent"));
        conversation(player, npc, text("city.intro"), List.of(back(player, npc)), List.of(
                NpcPackets.InfoRow.text(text("city.label.city"), Component.literal(city.name())),
                NpcPackets.InfoRow.text(text("city.label.owner"), ownerLabel),
                NpcPackets.InfoRow.text(text("city.label.kingdom"), kingdom)), -1, 0);
    }

    private static void bank(ServerPlayer player, RegnumNpc npc) {
        conversation(player, npc, text("bank.intro"),
                List.of(choice("bank.open", () -> WalletMenu.open(player)), back(player, npc)), List.of(
                        NpcPackets.InfoRow.coins(text("bank.label.wallet"), CoinBalances.get(player)),
                        NpcPackets.InfoRow.text(text("bank.label.rates"), text("bank.rates"))), 0, 1);
    }

    private static void browse(ServerPlayer player, RegnumNpc npc, int index, Component feedback) {
        browse(player, npc, index, feedback, null);
    }

    private static void browse(ServerPlayer player, RegnumNpc npc, int index, Component feedback, Again again) {
        boolean systemBuyer = npc.role().isSystemBuyer();
        var catalog = systemBuyer ? SystemBuyers.catalog(player, npc) : NpcMerchants.catalog(player, npc);
        boolean buyer = npc.role().feature() == NpcRole.Feature.BUYER || systemBuyer;
        ShopView view = buyer ? ShopView.BUYER : ShopView.CATALOGUE;
        Component header = systemBuyer ? withFeedback(feedback, SystemBuyers.budgetSummary(player)) : feedback;
        Map<ShopAction, Choice> choices = new LinkedHashMap<>();
        if (catalog.goods().isEmpty()) {
            choices.put(ShopAction.BACK, choice("shop.dialogue", () -> welcome(player, npc)));
            var empty = new NpcPackets.Shop(view, CoinBalances.get(player), List.of(), 0, 0, 0, 0, 0, 0, 0, 0,
                    Component.empty(), Component.empty(), List.copyOf(choices.keySet()));
            Component message = text(catalog.available() ? "shop.empty" : "result.unavailable");
            showShop(player, npc, withFeedback(header, message), ItemStack.EMPTY, empty, choices);
            return;
        }
        int slot = Math.clamp(index, 0, catalog.goods().size() - 1);
        int pageSize = NpcPackets.SHOP_PAGE_SIZE;
        int start = slot / pageSize * pageSize;
        var visible = catalog.goods().subList(start, Math.min(start + pageSize, catalog.goods().size()));
        for (int i = 0; i < visible.size(); i++) {
            int selection = start + i;
            choices.put(LISTING_ACTIONS.get(i), new Choice(visible.get(i).item().getHoverName(),
                    ignored -> browse(player, npc, selection, Component.empty())));
        }
        var quote = catalog.goods().get(slot);
        Component buyIssue = offerIssue(player, quote, buyer ? 0 : quote.ask(), catalog.funds(), true, systemBuyer);
        Component sellIssue = offerIssue(player, quote, quote.bid(), catalog.funds(), false, systemBuyer);
        if (buyIssue.equals(Component.empty())) choices.put(ShopAction.BUY,
                choice("shop.buy_lot", () -> review(player, npc, slot, quote, true, 1)));
        if (sellIssue.equals(Component.empty())) choices.put(ShopAction.SELL,
                choice("shop.sell_lot", () -> review(player, npc, slot, quote, false, 1)));
        if (again != null && (again.purchase() ? buyIssue : sellIssue).equals(Component.empty())) {
            choices.put(ShopAction.AGAIN, choice(again.purchase() ? "shop.buy_again" : "shop.sell_again",
                    () -> review(player, npc, slot, quote, again.purchase(), again.lots())));
        }
        if (start > 0) choices.put(ShopAction.PREVIOUS,
                choice("shop.previous", () -> browse(player, npc, start - pageSize, Component.empty())));
        if (start + pageSize < catalog.goods().size()) choices.put(ShopAction.NEXT,
                choice("shop.next", () -> browse(player, npc, start + pageSize, Component.empty())));
        choices.put(ShopAction.BACK, choice("shop.dialogue", () -> welcome(player, npc)));
        var shop = new NpcPackets.Shop(view, CoinBalances.get(player), visible.stream().map(NpcMerchants.Quote::item).toList(),
                slot - start, start / pageSize + 1, Math.ceilDiv(catalog.goods().size(), pageSize), quote.quantity(), quote.stock(),
                InventoryPlan.countMatching(player.getInventory(), quote.item()), quote.ask(), quote.bid(),
                buyIssue, sellIssue, List.copyOf(choices.keySet()),
                visible.stream().map(entry -> buyer ? entry.bid() : entry.ask()).toList(), 1, 1);
        showShop(player, npc, header, quote.item(), shop, choices);
    }

    private static Component withFeedback(Component feedback, Component body) {
        return feedback.equals(Component.empty()) ? body : feedback.copy().append("\n").append(body);
    }

    private static Component offerIssue(ServerPlayer player, NpcMerchants.Quote quote, long price, long funds,
                                        boolean purchase, boolean systemBuyer) {
        if (price == 0) return text("shop.disabled");
        NpcMerchants.Result preview = systemBuyer
                ? SystemBuyers.preview(player, quote)
                : NpcMerchants.preview(player, quote, funds, purchase);
        return switch (preview) {
            case SUCCESS -> Component.empty();
            case STOCK -> text("shop.out_of_stock");
            case STOCK_FULL -> text("shop.stock_full");
            case FUNDS -> text("shop.no_wallet_funds");
            case ITEM -> text("shop.no_matching");
            case SPACE -> text("shop.no_space");
            case MERCHANT_FUNDS -> text("shop.no_escrow");
            case LIMIT -> text("shop.balance_limit");
            case ISSUANCE_DISABLED -> text("shop.issuance_disabled");
            case BUDGET_EXCEEDED -> text("shop.budget_exceeded");
            case PLAYER_LIMIT -> text("shop.player_limit");
            case TOTAL_CAP -> text("shop.total_cap");
            case RATE_LIMITED -> text("result.rate_limited");
            default -> text("result.unavailable");
        };
    }

    /**
     * Review {@code requested} lots. The stepper only changes the count shown; the server recomputes
     * the maximum each time and settles all lots in one transaction against the per-lot quote.
     */
    private static void review(ServerPlayer player, RegnumNpc npc, int slot, NpcMerchants.Quote quote, boolean purchase,
                               int requested) {
        boolean systemBuyer = npc.role().isSystemBuyer();
        if (systemBuyer && purchase) {
            browse(player, npc, slot, NpcMerchants.Result.UNAVAILABLE.message());
            return;
        }
        int max;
        if (systemBuyer) {
            max = Math.max(1, SystemBuyers.maxLots(player, quote, NpcPackets.MAX_LOTS));
        } else {
            var catalog = NpcMerchants.catalog(player, npc);
            max = Math.max(1, NpcMerchants.maxLots(player, quote, catalog.funds(), purchase, NpcPackets.MAX_LOTS));
        }
        int lots = Math.clamp(requested, 1, max);
        var total = quote.times(lots);
        Map<ShopAction, Choice> choices = new LinkedHashMap<>();
        choices.put(ShopAction.CANCEL, choice("cancel", () -> browse(player, npc, slot, Component.empty())));
        if (lots > 1) choices.put(ShopAction.LESS, new Choice(Component.literal("−"),
                ignored -> review(player, npc, slot, quote, purchase, lots - 1)));
        if (lots < max) choices.put(ShopAction.MORE, new Choice(Component.literal("+"),
                ignored -> review(player, npc, slot, quote, purchase, lots + 1)));
        choices.put(ShopAction.CONFIRM, choice(purchase ? "shop.confirm_buy" : "shop.confirm_sell", () -> {
            var result = systemBuyer
                    ? SystemBuyers.sell(player, npc, quote, lots)
                    : NpcMerchants.trade(player, npc, quote, purchase, lots);
            browse(player, npc, slot, result.message(),
                    result == NpcMerchants.Result.SUCCESS ? new Again(purchase, lots) : null);
        }));
        var shop = new NpcPackets.Shop(purchase ? ShopView.PURCHASE : ShopView.SALE, CoinBalances.get(player),
                List.of(), 0, 0, 0, total.quantity(), quote.stock(), 0, total.ask(), total.bid(),
                Component.empty(), Component.empty(), List.copyOf(choices.keySet()), List.of(), lots, max);
        showShop(player, npc, systemBuyer ? SystemBuyers.budgetSummary(player) : Component.empty(), quote.item(), shop, choices);
    }

    static boolean edit(ServerPlayer player, RegnumNpc npc) {
        if (!Npcs.canManage(player, npc) || !ServerPlayNetworking.canSend(player, NpcPackets.Page.TYPE)
                || player.containerMenu != player.inventoryMenu) return false;
        List<Choice> choices = new ArrayList<>();
        choices.add(choice("edit_appearance", () -> editAppearance(player, npc)));
        choices.add(choice("edit_greeting", () -> editText(player, npc, "edit_greeting", RegnumNpc.DIALOGUE_LIMIT,
                npc.greeting(), npc::greeting)));
        choices.add(choice("edit_details", () -> editText(player, npc, "edit_details", RegnumNpc.DIALOGUE_LIMIT,
                npc.details(), npc::details)));
        choices.add(choice(npc.active() ? "deactivate" : "activate", () -> {
            npc.active(!npc.active());
            edit(player, npc);
        }));
        if (npc.role().usesMerchantStock() && Npcs.canManageStock(player, npc)) {
            choices.add(choice("edit_offer", () -> editOffer(player, npc, Component.empty())));
            choices.add(choice("escrow.manage", () -> manage(player, npc, Component.empty())));
        }
        if (npc.active()) choices.add(back(player, npc));
        show(player, npc, true, text("admin.info", npc.getStringUUID()), ItemStack.EMPTY, Field.NONE, choices);
        return true;
    }

    private static void editText(ServerPlayer player, RegnumNpc npc, String key, int limit, String initial, Consumer<String> save) {
        show(player, npc, true, text(key), ItemStack.EMPTY, new Field(limit, text(key), initial), List.of(
                choice("cancel", () -> edit(player, npc)),
                new Choice(text("save"), value -> {
                    if (key.equals("name") && value.isBlank()) {
                        editText(player, npc, key, limit, initial, save);
                        return;
                    }
                    save.accept(value);
                    edit(player, npc);
                })));
    }

    private static void editAppearance(ServerPlayer player, RegnumNpc npc) {
        show(player, npc, true, text("edit_appearance"), ItemStack.EMPTY, Field.NONE, List.of(
                choice("name", () -> editText(player, npc, "name", RegnumNpc.NAME_LIMIT,
                        npc.getName().getString(), value -> npc.setCustomName(Component.literal(value)))),
                choice("role_title", () -> editText(player, npc, "role_title", RegnumNpc.NAME_LIMIT, npc.roleTitle(), npc::roleTitle)),
                choice("appearance", () -> appearance(player, npc)),
                choice("back", () -> edit(player, npc))));
    }

    private static void appearance(ServerPlayer player, RegnumNpc npc) {
        List<Choice> choices = new ArrayList<>();
        for (var appearance : NpcAppearance.values()) {
            choices.add(choice("appearance." + appearance.id(), () -> {
                npc.appearance(appearance);
                edit(player, npc);
            }));
        }
        choices.add(choice("back", () -> edit(player, npc)));
        show(player, npc, true, text("appearance"), ItemStack.EMPTY, Field.NONE, choices);
    }

    private static void editOffer(ServerPlayer player, RegnumNpc npc, Component feedback) {
        if (!Npcs.canManageStock(player, npc)) { edit(player, npc); return; }
        var held = player.getMainHandItem().copyWithCount(1);
        var catalog = NpcMerchants.catalog(player, npc);
        var current = catalog.goods().stream().filter(quote -> ItemStack.isSameItemSameComponents(quote.item(), held))
                .findFirst().orElse(null);
        String initial = current == null ? "" : current.quantity() + " " + current.ask() + " " + current.bid();
        boolean buyer = npc.role().feature() == NpcRole.Feature.BUYER;
        var body = text(buyer ? "form.buyer_body" : "form.merchant_body", Long.toString(catalog.funds()));
        var hint = text(buyer ? "shop.buyer_hint" : "admin.offer_hint");
        int form = buyer ? NpcPackets.FORM_BUYER_OFFER : NpcPackets.FORM_MERCHANT_OFFER;
        show(player, npc, true, withFeedback(feedback, body), held, new Field(45, hint, initial), 1, form, List.of(
                choice("back", () -> edit(player, npc)),
                new Choice(text("save"), value -> {
                    var result = NpcMerchants.Result.INVALID;
                    String[] terms = value.strip().split(" +");
                    if (terms.length == 3 && ItemStack.isSameItemSameComponents(held, player.getMainHandItem())) {
                        try {
                            result = NpcMerchants.offer(player, npc, Integer.parseInt(terms[0]),
                                    Long.parseLong(terms[1]), Long.parseLong(terms[2]));
                        } catch (NumberFormatException ignored) { }
                    }
                    editOffer(player, npc, result.message());
                })));
    }

    private static void manage(ServerPlayer player, RegnumNpc npc, Component feedback) {
        if (!npc.role().usesMerchantStock() || !Npcs.canManageStock(player, npc)) { edit(player, npc); return; }
        var catalog = NpcMerchants.catalog(player, npc);
        var body = Component.empty().append(text("escrow.funds_line", Long.toString(catalog.funds())));
        for (int i = 0; i < catalog.goods().size(); i++) {
            var quote = catalog.goods().get(i);
            body.append("\n").append(text("escrow.stock_line", i + 1, quote.item().getHoverName(), quote.stock(), quote.quantity()));
        }
        if (catalog.goods().isEmpty()) body.append("\n").append(text("escrow.no_offers"));
        List<Choice> choices = new ArrayList<>();
        choices.add(choice("escrow.funds", () -> funds(player, npc, Component.empty())));
        if (!catalog.goods().isEmpty()) choices.add(choice("escrow.stock", () -> stockList(player, npc, 0)));
        choices.add(choice("back", () -> edit(player, npc)));
        show(player, npc, true, withFeedback(feedback, body), ItemStack.EMPTY, Field.NONE, choices, 0, NpcPackets.FORM_NONE);
    }

    private static long amount(String value) {
        String text = value.strip();
        if (text.isEmpty() || text.length() > 18 || !text.chars().allMatch(Character::isDigit)) return -1;
        return Long.parseLong(text);
    }

    private static void funds(ServerPlayer player, RegnumNpc npc, Component feedback) {
        var catalog = NpcMerchants.catalog(player, npc);
        var body = text("escrow.funds_info", Long.toString(catalog.funds()),
                text(npc.city() == null ? "escrow.source_wallet" : "escrow.source_city"));
        show(player, npc, true, withFeedback(feedback, body), ItemStack.EMPTY,
                new Field(18, text("escrow.amount_hint"), ""), -1, NpcPackets.FORM_NONE, List.of(
                new Choice(text("escrow.deposit"), value -> funds(player, npc, fundsResult(player, npc, value, true))),
                new Choice(text("escrow.collect"), value -> funds(player, npc, fundsResult(player, npc, value, false))),
                choice("back", () -> manage(player, npc, Component.empty()))));
    }

    private static Component fundsResult(ServerPlayer player, RegnumNpc npc, String value, boolean deposit) {
        long amount = amount(value);
        return (amount < 1 ? NpcMerchants.Result.INVALID : NpcMerchants.transferFunds(player, npc, amount, deposit)).message();
    }

    private static void stockList(ServerPlayer player, RegnumNpc npc, int start) {
        var goods = NpcMerchants.catalog(player, npc).goods();
        if (goods.isEmpty()) { manage(player, npc, Component.empty()); return; }
        int first = Math.clamp(start, 0, (goods.size() - 1) / ESCROW_PAGE * ESCROW_PAGE);
        List<Choice> choices = new ArrayList<>();
        for (int i = first; i < Math.min(first + ESCROW_PAGE, goods.size()); i++) {
            int index = i;
            var quote = goods.get(i);
            choices.add(new Choice(text("escrow.stock_choice", quote.item().getHoverName(), quote.stock()),
                    ignored -> stock(player, npc, index, quote.id(), Component.empty())));
        }
        if (first > 0) choices.add(choice("shop.previous", () -> stockList(player, npc, first - ESCROW_PAGE)));
        if (first + ESCROW_PAGE < goods.size()) choices.add(choice("shop.next", () -> stockList(player, npc, first + ESCROW_PAGE)));
        choices.add(choice("back", () -> manage(player, npc, Component.empty())));
        show(player, npc, true, text("escrow.stock_pick"), ItemStack.EMPTY, Field.NONE, choices);
    }

    /** Stock of one offer. The offer ID is rechecked so a concurrent catalogue edit cannot redirect it. */
    private static void stock(ServerPlayer player, RegnumNpc npc, int index, UUID offer, Component feedback) {
        var goods = NpcMerchants.catalog(player, npc).goods();
        if (index >= goods.size() || !goods.get(index).id().equals(offer)) {
            manage(player, npc, NpcMerchants.Result.STALE.message());
            return;
        }
        var quote = goods.get(index);
        int carried = InventoryPlan.countMatching(player.getInventory(), quote.item());
        show(player, npc, true, withFeedback(feedback, text("escrow.stock_info", quote.stock(), carried)), quote.item(),
                new Field(4, text("escrow.amount_hint"), ""), -1, NpcPackets.FORM_NONE, List.of(
                new Choice(text("escrow.deposit"), value -> stock(player, npc, index, offer, stockResult(player, npc, index, offer, value, true))),
                new Choice(text("escrow.collect"), value -> stock(player, npc, index, offer, stockResult(player, npc, index, offer, value, false))),
                choice("back", () -> stockList(player, npc, index / ESCROW_PAGE * ESCROW_PAGE))));
    }

    private static Component stockResult(ServerPlayer player, RegnumNpc npc, int index, UUID offer, String value, boolean deposit) {
        var goods = NpcMerchants.catalog(player, npc).goods();
        if (index >= goods.size() || !goods.get(index).id().equals(offer)) return NpcMerchants.Result.STALE.message();
        long amount = amount(value);
        return (amount < 1 || amount > NpcMerchants.STOCK_LIMIT ? NpcMerchants.Result.INVALID
                : NpcMerchants.transferStock(player, npc, index + 1, (int) amount, deposit)).message();
    }

    private static Choice back(ServerPlayer player, RegnumNpc npc) {
        return choice("back", () -> welcome(player, npc));
    }

    private static Choice choice(String key, Runnable action) {
        return new Choice(text(key), ignored -> action.run());
    }

    private static void show(ServerPlayer player, RegnumNpc npc, boolean editing, Component body, ItemStack item,
                             Field field, List<Choice> choices) {
        show(player, npc, editing, body, item, field, choices, -1, NpcPackets.FORM_NONE);
    }

    private static void show(ServerPlayer player, RegnumNpc npc, boolean editing, Component body, ItemStack item,
                             Field field, int primary, int form, List<Choice> choices) {
        show(player, npc, editing, body, item, field, choices, primary, form);
    }

    private static void show(ServerPlayer player, RegnumNpc npc, boolean editing, Component body, ItemStack item,
                             Field field, List<Choice> choices, int primary, int form) {
        UUID token = issue(player, npc, editing, field.limit, choices);
        ServerPlayNetworking.send(player, new NpcPackets.Page(token, npc.getName(), npc.roleLabel(), body, item,
                choices.stream().map(Choice::label).toList(), field.limit, field.hint, field.value, null, primary, form));
    }

    private static void showShop(ServerPlayer player, RegnumNpc npc, Component feedback, ItemStack item,
                                 NpcPackets.Shop shop, Map<ShopAction, Choice> actions) {
        var choices = List.copyOf(actions.values());
        UUID token = issue(player, npc, false, 0, choices);
        ServerPlayNetworking.send(player, new NpcPackets.Page(token, npc.getName(), npc.roleLabel(), feedback, item,
                choices.stream().map(Choice::label).toList(), 0, Component.empty(), "", shop, -1, NpcPackets.FORM_NONE,
                speaker(player, npc), List.of(), -1));
    }

    /** A dialogue page: speaker header, spoken text, optional labeled rows and replies. */
    private static void conversation(ServerPlayer player, RegnumNpc npc, Component body, List<Choice> choices,
                                     List<NpcPackets.InfoRow> info, int primary, int back) {
        UUID token = issue(player, npc, false, 0, choices);
        ServerPlayNetworking.send(player, new NpcPackets.Page(token, npc.getName(), npc.roleLabel(), body, ItemStack.EMPTY,
                choices.stream().map(Choice::label).toList(), 0, Component.empty(), "", null, primary, NpcPackets.FORM_NONE,
                speaker(player, npc), info, back));
    }

    /** Portrait and affiliation line, read from Nations at interaction time. */
    static NpcPackets.Speaker speaker(ServerPlayer player, RegnumNpc npc) {
        Component affiliation;
        if (npc.role().isSystemBuyer()) {
            affiliation = text("affiliation.crown");
        } else if (npc.city() == null) {
            affiliation = text("affiliation.wilderness");
        } else {
            var city = Npcs.city(player, npc);
            if (city == null) affiliation = Component.empty();
            else affiliation = city.kingdom().flatMap(id -> NationsApi.get(player.server).kingdom(id).value())
                    .<Component>map(kingdom -> text("affiliation.city_kingdom", city.name(), kingdom.name()))
                    .orElseGet(() -> text("affiliation.city", city.name()));
        }
        return new NpcPackets.Speaker(npc.getId(), npc.appearance().id(), affiliation);
    }

    static UUID issue(ServerPlayer player, RegnumNpc npc, boolean editing, int inputLimit, List<Choice> choices) {
        UUID token = UUID.randomUUID();
        SESSIONS.put(player, new Session(npc, new Ticket(token, Util.getMillis(), choices.size(), inputLimit), editing, List.copyOf(choices)));
        return token;
    }
}
