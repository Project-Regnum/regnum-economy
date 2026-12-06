package dev.regnum.economy.market;

import dev.regnum.economy.integration.NationsAccess;
import dev.regnum.economy.inventory.InventoryPlan;
import dev.regnum.economy.money.CoinBalances;
import dev.regnum.economy.money.Ledger;
import dev.regnum.economy.npc.NpcRole;
import dev.regnum.economy.npc.Npcs;
import dev.regnum.economy.npc.RegnumNpc;
import dev.sakhno.regnum.nations.api.v1.EconomyPermission;
import dev.sakhno.regnum.nations.api.v1.EntityRef;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleFactory;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleRegistry;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;

public final class NpcMerchants {
    public static final int OFFER_LIMIT = 16;
    public static final int STOCK_LIMIT = 2304;
    public static final int LOT_LIMIT = 64;
    public static final GameRules.Key<GameRules.BooleanValue> NPC_TAX_ENABLED = GameRuleRegistry.register(
            "regnumEconomyNpcTaxEnabled", GameRules.Category.MISC, GameRuleFactory.createBooleanRule(false));
    public static final GameRules.Key<GameRules.BooleanValue> BLOCK_INVERTED_SPREAD = GameRuleRegistry.register(
            "regnumEconomyBlockInvertedNpcSpread", GameRules.Category.MISC, GameRuleFactory.createBooleanRule(false));

    private NpcMerchants() { }

    public enum Result {
        SUCCESS, UNAVAILABLE, STALE, INVALID, PERMISSION, STOCK, STOCK_FULL, ITEM, SPACE, FUNDS, MERCHANT_FUNDS, LIMIT, SAVE_FAILED,
        RATE_LIMITED, ISSUANCE_DISABLED, BUDGET_EXCEEDED, PLAYER_LIMIT, TOTAL_CAP;

        public Component message() {
            return Npcs.text("result." + name().toLowerCase(Locale.ROOT));
        }
    }

    /** Prices are per lot. Zero disables that direction. */
    public record Quote(UUID id, ItemStack item, int quantity, long ask, long bid, int stock) {
        static Quote of(MerchantStock.Good good) {
            return new Quote(good.id, good.sample.copy(), good.quantity, good.ask, good.bid, good.stock);
        }

        boolean matches(MerchantStock.Good good) {
            return quantity == good.quantity && ask == good.ask && bid == good.bid
                    && ItemStack.isSameItemSameComponents(item, good.sample);
        }

        public long price(boolean purchase) {
            return purchase ? ask : bid;
        }

        /** These terms repeated {@code lots} times, or null if the totals would overflow. */
        public Quote times(int lots) {
            if (lots < 1 || quantity > Integer.MAX_VALUE / lots || ask > Long.MAX_VALUE / lots || bid > Long.MAX_VALUE / lots) {
                return null;
            }
            return new Quote(id, item, quantity * lots, ask * lots, bid * lots, stock);
        }
    }

    /** City tax applied to an NPC trade when {@link #NPC_TAX_ENABLED} is enabled. Zero otherwise. */
    public static long tradeTax(MinecraftServer server, RegnumNpc npc, long price) {
        if (price <= 0 || npc == null || npc.city() == null || !server.getGameRules().getBoolean(NPC_TAX_ENABLED)) return 0;
        var treasury = MarketData.get(server).treasuries.get(EntityRef.city(npc.city()));
        int rate = treasury == null ? 0 : treasury.taxRate;
        if (rate <= 0) return 0;
        return price / 100 * rate + (price % 100 * rate) / 100;
    }

    /** Most lots (up to {@code cap}) that would currently pass every settlement check. Read-only. */
    public static int maxLots(ServerPlayer player, Quote quote, long merchantFunds, boolean purchase, int cap) {
        return maxLots(player, null, quote, merchantFunds, purchase, cap);
    }

    /** Most lots (up to {@code cap}) passing settlement checks, including optional city trade tax. Read-only. */
    public static int maxLots(ServerPlayer player, RegnumNpc npc, Quote quote, long merchantFunds, boolean purchase, int cap) {
        int best = 0;
        for (int lots = 1; lots <= cap; lots++) {
            Quote scaled = quote.times(lots);
            if (scaled == null || preview(player, npc, scaled, merchantFunds, purchase) != Result.SUCCESS) break;
            best = lots;
        }
        return best;
    }

    public record Catalog(List<Quote> goods, long funds, boolean available) { }

    static boolean validTerms(int quantity, long ask, long bid) {
        return quantity >= 1 && quantity <= LOT_LIMIT && ask >= 0 && bid >= 0;
    }

    public static Catalog catalog(ServerPlayer player, RegnumNpc npc) {
        MarketData data = MarketData.get(player.server);
        MerchantStock merchant = data.merchants.get(npc.getUUID());
        if (!data.available() || !matches(npc, merchant)) return new Catalog(List.of(), 0, false);
        return merchant == null ? new Catalog(List.of(), 0, true)
                : new Catalog(merchant.goods.stream().map(Quote::of).toList(), merchant.coins, true);
    }

    /** Coins an escrow deposit would draw from: the player's wallet, or the city treasury for a city NPC. Read-only. */
    public static long fundingBalance(ServerPlayer player, RegnumNpc npc) {
        if (npc.city() == null) return CoinBalances.get(player);
        var treasury = MarketData.get(player.server).treasuries.get(EntityRef.city(npc.city()));
        return treasury == null ? 0 : treasury.coins;
    }

    /** True when the NPC has no merchant escrow or its coins and stock are all zero. Read-only. */
    public static boolean isEscrowEmpty(MinecraftServer server, RegnumNpc npc) {
        MarketData data = MarketData.get(server);
        if (!data.available()) return false;
        MerchantStock merchant = data.merchants.get(npc.getUUID());
        return merchant == null || (matches(npc, merchant) && merchant.empty());
    }

    /** Called with a server-created quote held by the current interaction session. */
    public static Result trade(ServerPlayer player, RegnumNpc npc, Quote quote, boolean purchase) {
        return trade(player, npc, quote, purchase, 1);
    }

    /** Trade {@code lots} lots of a server-created quote in one transaction. Terms are rechecked per lot. */
    public static Result trade(ServerPlayer player, RegnumNpc npc, Quote quote, boolean purchase, int lots) {
        if (!isMerchant(npc) || !Npcs.canInteract(player, npc)) return Result.UNAVAILABLE;
        if (purchase && npc.role().feature() == NpcRole.Feature.BUYER) return Result.STALE;
        MarketData data = MarketData.get(player.server);
        MerchantStock merchant = data.merchants.get(npc.getUUID());
        if (!data.available() || !matches(npc, merchant)) return Result.UNAVAILABLE;
        if (merchant == null || quote.price(purchase) <= 0) return Result.STALE;
        var good = merchant.goods.stream().filter(entry -> entry.id.equals(quote.id())).findFirst().orElse(null);
        if (good == null || !quote.matches(good)) return Result.STALE;
        Quote total = Quote.of(good).times(lots);
        if (total == null || lots > dev.regnum.economy.npc.NpcPackets.MAX_LOTS) return Result.LIMIT;
        long price = total.price(purchase);
        int amount = total.quantity();
        long tax = tradeTax(player.server, npc, price);
        long treasuryCoins = tax > 0 ? fundingBalance(player, npc) : 0;
        InventoryPlan inventory = new InventoryPlan(player.getInventory());
        Result readiness = prepare(inventory, total, CoinBalances.get(player), merchant.coins, purchase, tax, treasuryCoins);
        if (readiness != Result.SUCCESS) return readiness;
        return commit(data, player, () -> {
            long liveTax = tradeTax(player.server, npc, price);
            long net = price - liveTax;
            MarketData.Treasury treasury = liveTax > 0 ? data.treasury(npc.city()) : null;
            if (treasury != null && liveTax > Long.MAX_VALUE - treasury.coins) return Result.LIMIT;
            if (purchase) {
                if (net > Long.MAX_VALUE - merchant.coins) return Result.LIMIT;
                if (!CoinBalances.debit(player, price)) return Result.FUNDS;
            } else {
                if (price > merchant.coins) return Result.MERCHANT_FUNDS;
                if (net > 0 && !CoinBalances.credit(player, net)) return Result.LIMIT;
            }
            int stockBefore = good.stock;
            long coinsBefore = merchant.coins;
            merchant.coins += purchase ? net : -price;
            if (treasury != null && liveTax > 0) treasury.coins += liveTax;
            good.stock += purchase ? -amount : amount;
            String wallet = Ledger.player(player.getUUID());
            String escrow = Ledger.npc(npc.getUUID());
            String context = (purchase ? "buy " : "sell ") + amount + " " + good.sample.getItem()
                    + (lots > 1 ? " (" + lots + " lots)" : "");
            if (net > 0) {
                Ledger.record(player.server, "npc_trade", purchase ? wallet : escrow, purchase ? escrow : wallet, net,
                        player.getStringUUID(), context);
            }
            if (liveTax > 0) {
                Ledger.record(player.server, "npc_tax", purchase ? wallet : escrow, Ledger.treasury("city", npc.city()),
                        liveTax, player.getStringUUID(), context);
            }
            if (npc.city() == null && !npc.proprietor().equals(player.getUUID())) {
                if (purchase && good.ask > 0 && stockBefore >= good.quantity && good.stock < good.quantity) {
                    data.notice(npc.proprietor(), Npcs.text("notice.out_of_stock", npc.getName(), good.sample.getHoverName()));
                }
                if (!purchase && good.bid > 0 && coinsBefore >= good.bid && merchant.coins < good.bid) {
                    data.notice(npc.proprietor(), Npcs.text("notice.low_funds", npc.getName(), good.sample.getHoverName()));
                }
            }
            inventory.apply();
            data.setDirty();
            return Result.SUCCESS;
        });
    }

    /** Read-only preview using the same inventory and balance checks as settlement. */
    public static Result preview(ServerPlayer player, Quote quote, long merchantFunds, boolean purchase) {
        return preview(player, null, quote, merchantFunds, purchase);
    }

    /** Read-only preview including optional city trade tax when {@code npc} is provided. */
    public static Result preview(ServerPlayer player, RegnumNpc npc, Quote quote, long merchantFunds, boolean purchase) {
        long price = quote.price(purchase);
        long tax = tradeTax(player.server, npc, price);
        long treasuryCoins = tax > 0 ? fundingBalance(player, npc) : 0;
        return prepare(new InventoryPlan(player.getInventory()), quote, CoinBalances.get(player), merchantFunds,
                purchase, tax, treasuryCoins);
    }

    private static Result prepare(InventoryPlan inventory, Quote quote, long wallet, long merchantFunds,
                                  boolean purchase, long tax, long treasuryCoins) {
        long price = quote.price(purchase);
        if (price <= 0) return Result.STALE;
        long net = price - tax;
        if (tax > 0 && tax > Long.MAX_VALUE - treasuryCoins) return Result.LIMIT;
        if (purchase) {
            if (quote.quantity() > quote.stock()) return Result.STOCK;
            if (price > wallet) return Result.FUNDS;
            if (net > Long.MAX_VALUE - merchantFunds) return Result.LIMIT;
            return inventory.add(quote.item().copyWithCount(quote.quantity())).isEmpty() ? Result.SUCCESS : Result.SPACE;
        }
        if (quote.quantity() > STOCK_LIMIT - quote.stock()) return Result.STOCK_FULL;
        if (price > merchantFunds) return Result.MERCHANT_FUNDS;
        if (net > Long.MAX_VALUE - wallet) return Result.LIMIT;
        return inventory.remove(quote.item(), quote.quantity()) ? Result.SUCCESS : Result.ITEM;
    }

    /** Who may set offer terms. Shared by held-item, template and editor offers. */
    private static boolean canSetTerms(ServerPlayer player, RegnumNpc npc) {
        return isMerchant(npc) && Npcs.canManageStock(player, npc) && Npcs.inOriginalTerritory(player, npc);
    }

    private static boolean validOffer(ServerPlayer player, RegnumNpc npc, ItemStack sample, int quantity, long ask, long bid) {
        return validTerms(quantity, ask, bid) && !sample.isEmpty()
                && !(npc.role().feature() == NpcRole.Feature.BUYER && ask != 0)
                && !(ask > 0 && bid > ask && player.server.getGameRules().getBoolean(BLOCK_INVERTED_SPREAD));
    }

    public static Result offer(ServerPlayer player, RegnumNpc npc, int quantity, long ask, long bid) {
        if (!canSetTerms(player, npc)) return Result.PERMISSION;
        if (!validOffer(player, npc, player.getMainHandItem(), quantity, ask, bid)) return Result.INVALID;
        ItemStack sample = player.getMainHandItem().copyWithCount(1);
        MarketData data = MarketData.get(player.server);
        if (!matches(npc, data.merchants.get(npc.getUUID()))) return Result.UNAVAILABLE;
        return commit(data, player, () -> {
            MerchantStock merchant = data.merchants.computeIfAbsent(npc.getUUID(),
                    ignored -> new MerchantStock(npc.proprietor(), npc.city()));
            for (var good : merchant.goods) {
                if (ItemStack.isSameItemSameComponents(good.sample, sample)) {
                    good.quantity = quantity;
                    good.ask = ask;
                    good.bid = bid;
                    return Result.SUCCESS;
                }
            }
            if (merchant.goods.size() >= OFFER_LIMIT) return Result.LIMIT;
            merchant.goods.add(new MerchantStock.Good(UUID.randomUUID(), sample, quantity, ask, bid, 0));
            return Result.SUCCESS;
        });
    }

    /** Offer terms from a server-side template (a preset). The client never supplies the item. */
    public record Template(ItemStack item, int quantity, long ask, long bid) { }

    /** Outcome of {@link #addTemplates}: how many offers were added, already listed, or did not fit. */
    public record TemplateResult(Result result, int added, int existing, int full) { }

    /**
     * Add the templates that are not yet listed, with zero stock, in one transaction. Existing offers
     * (same item and components) are never changed, because they may hold stock. Moves no money or items.
     */
    public static TemplateResult addTemplates(ServerPlayer player, RegnumNpc npc, List<Template> templates) {
        return addTemplates(player, npc, templates, true);
    }

    /** @param charge false when the caller already charged the action limiter for this action */
    public static TemplateResult addTemplates(ServerPlayer player, RegnumNpc npc, List<Template> templates, boolean charge) {
        if (!canSetTerms(player, npc)) return new TemplateResult(Result.PERMISSION, 0, 0, 0);
        for (var template : templates) {
            if (!validOffer(player, npc, template.item(), template.quantity(), template.ask(), template.bid())) {
                return new TemplateResult(Result.INVALID, 0, 0, 0);
            }
        }
        MarketData data = MarketData.get(player.server);
        MerchantStock current = data.merchants.get(npc.getUUID());
        if (!data.available() || !matches(npc, current)) return new TemplateResult(Result.UNAVAILABLE, 0, 0, 0);
        List<Template> missing = new java.util.ArrayList<>();
        int existing = 0;
        for (var template : templates) {
            boolean listed = current != null && current.goods.stream()
                    .anyMatch(good -> ItemStack.isSameItemSameComponents(good.sample, template.item()))
                    || missing.stream().anyMatch(prior -> ItemStack.isSameItemSameComponents(prior.item(), template.item()));
            if (listed) existing++;
            else missing.add(template);
        }
        int room = OFFER_LIMIT - (current == null ? 0 : current.goods.size());
        int added = Math.max(0, Math.min(room, missing.size()));
        int full = missing.size() - added;
        if (added == 0) return new TemplateResult(Result.SUCCESS, 0, existing, full);
        Result result = commit(data, player, charge, () -> {
            MerchantStock merchant = data.merchants.computeIfAbsent(npc.getUUID(),
                    ignored -> new MerchantStock(npc.proprietor(), npc.city()));
            if (merchant.goods.size() + added > OFFER_LIMIT) return Result.LIMIT;
            for (var template : missing.subList(0, added)) {
                merchant.goods.add(new MerchantStock.Good(UUID.randomUUID(), template.item().copyWithCount(1),
                        template.quantity(), template.ask(), template.bid(), 0));
            }
            return Result.SUCCESS;
        });
        return new TemplateResult(result, result == Result.SUCCESS ? added : 0, existing, full);
    }

    /**
     * Change the terms of an existing offer, found by its ID, without holding the item. Same permission
     * and validation as {@link #offer}; the item, its components and the stock are not changed.
     */
    public static Result updateOffer(ServerPlayer player, RegnumNpc npc, UUID offer, int quantity, long ask, long bid) {
        if (!canSetTerms(player, npc)) return Result.PERMISSION;
        MarketData data = MarketData.get(player.server);
        MerchantStock merchant = data.merchants.get(npc.getUUID());
        if (!matches(npc, merchant)) return Result.UNAVAILABLE;
        var good = goodWithId(merchant, offer);
        if (good == null) return Result.STALE;
        if (!validOffer(player, npc, good.sample, quantity, ask, bid)) return Result.INVALID;
        return commit(data, player, () -> {
            good.quantity = quantity;
            good.ask = ask;
            good.bid = bid;
            return Result.SUCCESS;
        });
    }

    /** {@link #removeOffer(ServerPlayer, RegnumNpc, int)} for the offer with this ID, or STALE if it is gone. */
    public static Result removeOffer(ServerPlayer player, RegnumNpc npc, UUID offer) {
        if (!isMerchant(npc) || !Npcs.canManageStock(player, npc)) return Result.PERMISSION;
        int slot = slotOf(MarketData.get(player.server).merchants.get(npc.getUUID()), offer);
        return slot < 1 ? Result.STALE : removeOffer(player, npc, slot);
    }

    /** {@link #transferStock(ServerPlayer, RegnumNpc, int, int, boolean)} for the offer with this ID, or STALE. */
    public static Result transferStock(ServerPlayer player, RegnumNpc npc, UUID offer, int amount, boolean deposit) {
        if (!isMerchant(npc) || !Npcs.canManageStock(player, npc)
                || (deposit && !Npcs.inOriginalTerritory(player, npc))) return Result.PERMISSION;
        int slot = slotOf(MarketData.get(player.server).merchants.get(npc.getUUID()), offer);
        return slot < 1 ? Result.STALE : transferStock(player, npc, slot, amount, deposit);
    }

    private static MerchantStock.Good goodWithId(MerchantStock merchant, UUID offer) {
        int slot = slotOf(merchant, offer);
        return slot < 1 ? null : merchant.goods.get(slot - 1);
    }

    private static int slotOf(MerchantStock merchant, UUID offer) {
        if (merchant == null || offer == null) return 0;
        for (int i = 0; i < merchant.goods.size(); i++) if (merchant.goods.get(i).id.equals(offer)) return i + 1;
        return 0;
    }

    public static Result removeOffer(ServerPlayer player, RegnumNpc npc, int slot) {
        if (!isMerchant(npc) || !Npcs.canManageStock(player, npc)) return Result.PERMISSION;
        MarketData data = MarketData.get(player.server);
        MerchantStock merchant = data.merchants.get(npc.getUUID());
        if (!matches(npc, merchant)) return Result.UNAVAILABLE;
        var good = goodAt(merchant, slot);
        if (good == null) return Result.INVALID;
        if (good.stock != 0) return Result.STOCK;
        return commit(data, player, () -> {
            merchant.goods.remove(good);
            return Result.SUCCESS;
        });
    }

    public static Result transferStock(ServerPlayer player, RegnumNpc npc, int slot, int amount, boolean deposit) {
        if (!isMerchant(npc) || !Npcs.canManageStock(player, npc)
                || (deposit && !Npcs.inOriginalTerritory(player, npc))) return Result.PERMISSION;
        MarketData data = MarketData.get(player.server);
        MerchantStock merchant = data.merchants.get(npc.getUUID());
        if (!matches(npc, merchant)) return Result.UNAVAILABLE;
        var good = goodAt(merchant, slot);
        if (good == null || amount <= 0 || amount > STOCK_LIMIT) return Result.INVALID;
        if (deposit ? amount > STOCK_LIMIT - good.stock : amount > good.stock) return Result.STOCK;
        InventoryPlan inventory = new InventoryPlan(player.getInventory());
        if (deposit) {
            if (!inventory.remove(good.sample, amount)) return Result.ITEM;
        } else if (!inventory.add(good.sample.copyWithCount(amount)).isEmpty()) return Result.SPACE;
        return commit(data, player, () -> {
            good.stock += deposit ? amount : -amount;
            inventory.apply();
            return Result.SUCCESS;
        });
    }

    public static Result transferFunds(ServerPlayer player, RegnumNpc npc, long amount, boolean deposit) {
        if (!isMerchant(npc) || !Npcs.canManageStock(player, npc)
                || (deposit && !Npcs.inOriginalTerritory(player, npc))) return Result.PERMISSION;
        if (amount <= 0) return Result.INVALID;
        if (npc.city() != null && !deposit
                && !NationsAccess.permits(player, npc.city(), EconomyPermission.ECONOMY_DEPOSIT_TREASURY)) {
            return Result.PERMISSION;
        }
        MarketData data = MarketData.get(player.server);
        if (!matches(npc, data.merchants.get(npc.getUUID()))) return Result.UNAVAILABLE;
        return commit(data, player, () -> {
            MerchantStock merchant = data.merchants.computeIfAbsent(npc.getUUID(),
                    ignored -> new MerchantStock(npc.proprietor(), npc.city()));
            MarketData.Treasury treasury = npc.city() == null ? null : data.treasury(npc.city());
            long source = treasury == null ? CoinBalances.get(player) : treasury.coins;
            if (deposit ? amount > source : amount > merchant.coins) return Result.FUNDS;
            if (deposit ? amount > Long.MAX_VALUE - merchant.coins : amount > Long.MAX_VALUE - source) return Result.LIMIT;
            if (treasury != null) {
                treasury.coins += deposit ? -amount : amount;
            } else {
                boolean transferred = deposit ? CoinBalances.debit(player, amount) : CoinBalances.credit(player, amount);
                if (!transferred) return Result.FUNDS;
            }
            merchant.coins += deposit ? amount : -amount;
            String account = treasury == null ? Ledger.player(player.getUUID()) : Ledger.treasury("city", npc.city());
            Ledger.record(player.server, deposit ? "npc_funding" : "npc_funding_return", deposit ? account : Ledger.npc(npc.getUUID()),
                    deposit ? Ledger.npc(npc.getUUID()) : account, amount, player.getStringUUID(), "");
            return Result.SUCCESS;
        });
    }

    /** Return the entire escrow even if its entity is missing. Political accounts are never reassigned. */
    public static Result settle(ServerPlayer player, UUID npc) {
        if (!Npcs.canAct(player)) return Result.PERMISSION;
        MarketData data = MarketData.get(player.server);
        if (!data.available()) return Result.UNAVAILABLE;
        MerchantStock merchant = data.merchants.get(npc);
        if (merchant == null) return Result.INVALID;
        if (!canSettle(player, merchant)) return Result.PERMISSION;
        InventoryPlan inventory = new InventoryPlan(player.getInventory());
        for (var good : merchant.goods) {
            if (good.stock > 0 && !inventory.add(good.sample.copyWithCount(good.stock)).isEmpty()) return Result.SPACE;
        }
        return commit(data, player, () -> {
            if (merchant.city == null) {
                if (merchant.coins > 0 && !CoinBalances.credit(player, merchant.coins)) return Result.LIMIT;
            } else {
                var treasury = data.treasury(merchant.city);
                if (merchant.coins > Long.MAX_VALUE - treasury.coins) return Result.LIMIT;
                treasury.coins += merchant.coins;
            }
            Ledger.record(player.server, "npc_settlement", Ledger.npc(npc), merchant.city == null
                    ? Ledger.player(player.getUUID()) : Ledger.treasury("city", merchant.city), merchant.coins, player.getStringUUID(), "");
            inventory.apply();
            data.merchants.remove(npc);
            return Result.SUCCESS;
        });
    }

    private static boolean canSettle(ServerPlayer player, MerchantStock merchant) {
        return merchant.city == null ? merchant.proprietor.equals(player.getUUID())
                : NationsAccess.permits(player, merchant.city, EconomyPermission.ECONOMY_MANAGE_MARKET)
                    && NationsAccess.permits(player, merchant.city, EconomyPermission.ECONOMY_WITHDRAW_TREASURY)
                    && NationsAccess.permits(player, merchant.city, EconomyPermission.ECONOMY_DEPOSIT_TREASURY);
    }

    /** One escrow record the caller could settle. The entity may be loaded, unloaded or gone. */
    public record EscrowRecord(UUID npc, UUID city, int listings, long stock, long funds) { }

    /** Escrow records this player is authorized to settle, in stable UUID order. Read-only. */
    public static List<EscrowRecord> settleable(ServerPlayer player) {
        MarketData data = MarketData.get(player.server);
        if (!Npcs.canAct(player) || !data.available()) return null;
        return data.merchants.entrySet().stream()
                .filter(entry -> canSettle(player, entry.getValue()))
                .sorted(java.util.Map.Entry.comparingByKey())
                .map(entry -> new EscrowRecord(entry.getKey(), entry.getValue().city, entry.getValue().goods.size(),
                        entry.getValue().goods.stream().mapToLong(good -> good.stock).sum(), entry.getValue().coins))
                .toList();
    }

    public static Result clearForRemoval(ServerPlayer player, RegnumNpc npc) {
        return clearForRemoval(player, npc, true);
    }

    public static Result clearForRemoval(ServerPlayer player, RegnumNpc npc, boolean charge) {
        MarketData data = MarketData.get(player.server);
        if (!data.available()) return Result.UNAVAILABLE;
        MerchantStock merchant = data.merchants.get(npc.getUUID());
        MarketData.Charter charter = NpcCharters.findPlaced(data, npc.getUUID());
        if (merchant == null && charter == null) return Result.SUCCESS;
        if (merchant != null && (!matches(npc, merchant) || !merchant.empty())) return Result.STOCK;
        return commit(data, player, charge, () -> {
            MerchantStock currentMerchant = data.merchants.get(npc.getUUID());
            if (currentMerchant != null) {
                if (!matches(npc, currentMerchant) || !currentMerchant.empty()) return Result.STOCK;
                data.merchants.remove(npc.getUUID());
            }
            MarketData.Charter currentCharter = NpcCharters.findPlaced(data, npc.getUUID());
            if (currentCharter != null) {
                data.charters.put(currentCharter.id(), currentCharter.withPlaced(null));
            }
            data.setDirty();
            return Result.SUCCESS;
        });
    }

    private static Result commit(MarketData data, ServerPlayer player, Supplier<Result> transaction) {
        return commit(data, player, true, transaction);
    }

    private static Result commit(MarketData data, ServerPlayer player, boolean charge, Supplier<Result> transaction) {
        if (!data.available()) return Result.UNAVAILABLE;
        // Cursor and inventory-crafting items are not included in vanilla player
        // NBT. Do not checkpoint an inventory from which they have been removed.
        if (!Npcs.canAct(player) || player.containerMenu != player.inventoryMenu
                || !player.containerMenu.getCarried().isEmpty()
                || !player.inventoryMenu.getCraftSlots().isEmpty()) return Result.UNAVAILABLE;
        if (charge && !ActionLimiter.allow(player)) return Result.RATE_LIMITED;
        Result[] result = {Result.SAVE_FAILED};
        int committed = data.transaction(player, () -> {
            result[0] = transaction.get();
            return result[0] == Result.SUCCESS ? 1 : 0;
        });
        return committed == 0 && result[0] == Result.SUCCESS ? Result.SAVE_FAILED : result[0];
    }

    private static boolean isMerchant(RegnumNpc npc) {
        return npc.role().usesMerchantStock();
    }

    private static boolean matches(RegnumNpc npc, MerchantStock merchant) {
        return merchant == null || merchant.proprietor.equals(npc.proprietor()) && Objects.equals(merchant.city, npc.city());
    }

    private static MerchantStock.Good goodAt(MerchantStock merchant, int slot) {
        return merchant == null || slot < 1 || slot > merchant.goods.size() ? null : merchant.goods.get(slot - 1);
    }
}
