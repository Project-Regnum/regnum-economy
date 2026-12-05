package dev.regnum.economy.market;

import dev.regnum.economy.inventory.InventoryPlan;
import dev.regnum.economy.money.CoinBalances;
import dev.regnum.economy.money.Ledger;
import dev.regnum.economy.npc.NpcPackets;
import dev.regnum.economy.npc.Npcs;
import dev.regnum.economy.npc.RegnumNpc;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.LongSupplier;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/**
 * Controlled currency issuance through server-owned Crown Factor (system buyer) NPCs.
 *
 * <p>Ordinary merchant/buyer NPCs remain strictly escrow-funded and never call this class.
 * Every system-buyer sale runs inside {@link MarketData#transaction} with persistent period
 * and lifetime counters stored in {@link MarketData} so limits survive server restarts and
 * roll back cleanly on any persistence failure.
 */
public final class SystemBuyers {
    private static LongSupplier clock = System::currentTimeMillis;

    private SystemBuyers() { }

    public record Status(boolean enabled, boolean configValid, long periodId, int periodHours,
                         long periodMinted, long serverPeriodBudget, long playerPeriodLimit,
                         long totalMinted, long totalMintCap, int activeOffers) { }

    static long currentPeriod(SystemBuyerConfig.Snapshot config) {
        return Math.floorDiv(clock.getAsLong(), config.periodMillis());
    }

    /** Test support: substitute wall clock for deterministic period rollover checks. */
    public static void setClockForTests(LongSupplier customClock) {
        clock = customClock == null ? System::currentTimeMillis : customClock;
    }

    public static Status status(MinecraftServer server) {
        SystemBuyerConfig.Snapshot config = SystemBuyerConfig.get();
        MarketData data = MarketData.get(server);
        long period = currentPeriod(config);
        int active = 0;
        for (SystemBuyerConfig.Offer offer : config.offers()) {
            if (offer.enabled() && !offer.resolveItem().isEmpty()) active++;
        }
        long periodMinted = data.available() ? data.systemIssuance.periodMintedFor(period) : 0;
        long totalMinted = data.available() ? data.systemIssuance.totalMinted : 0;
        return new Status(config.enabled(), config.loadedFromValidFile(), period, config.periodHours(),
                periodMinted, config.serverPeriodBudget(), config.playerPeriodLimit(),
                totalMinted, config.totalMintCap(), active);
    }

    public static long remainingForPlayer(ServerPlayer player) {
        SystemBuyerConfig.Snapshot config = SystemBuyerConfig.get();
        if (!config.enabled()) return 0;
        MarketData data = MarketData.get(player.server);
        if (!data.available()) return 0;
        long period = currentPeriod(config);
        long serverRem = Math.max(0, config.serverPeriodBudget() - data.systemIssuance.periodMintedFor(period));
        long playerRem = Math.max(0, config.playerPeriodLimit() - data.systemIssuance.playerMintedFor(period, player.getUUID()));
        long capRem = config.totalMintCap() > 0
                ? Math.max(0, config.totalMintCap() - data.systemIssuance.totalMinted)
                : Long.MAX_VALUE;
        return Math.min(capRem, Math.min(serverRem, playerRem));
    }

    public static Component budgetSummary(ServerPlayer player) {
        SystemBuyerConfig.Snapshot config = SystemBuyerConfig.get();
        if (!config.enabled()) {
            return Npcs.text("result.issuance_disabled");
        }
        MarketData data = MarketData.get(player.server);
        if (!data.available()) {
            return Npcs.text("result.unavailable");
        }
        long period = currentPeriod(config);
        long playerRem = Math.max(0, config.playerPeriodLimit() - data.systemIssuance.playerMintedFor(period, player.getUUID()));
        long serverRem = Math.max(0, config.serverPeriodBudget() - data.systemIssuance.periodMintedFor(period));
        return Npcs.text("system_buyer.budget", Long.toString(playerRem), Long.toString(serverRem));
    }

    public static NpcMerchants.Catalog catalog(ServerPlayer player, RegnumNpc npc) {
        if (!npc.role().isSystemBuyer()) return new NpcMerchants.Catalog(List.of(), 0, false);
        MarketData data = MarketData.get(player.server);
        if (!data.available()) return new NpcMerchants.Catalog(List.of(), 0, false);
        SystemBuyerConfig.Snapshot config = SystemBuyerConfig.get();
        List<NpcMerchants.Quote> quotes = new ArrayList<>();
        for (SystemBuyerConfig.Offer offer : config.offers()) {
            if (!offer.enabled()) continue;
            ItemStack item = offer.resolveItem();
            if (item.isEmpty()) continue;
            quotes.add(new NpcMerchants.Quote(offer.quoteId(config.revision()), item, offer.quantity(), 0, offer.payout(), 0));
        }
        return new NpcMerchants.Catalog(List.copyOf(quotes), remainingForPlayer(player), true);
    }

    public static NpcMerchants.Result preview(ServerPlayer player, NpcMerchants.Quote quote) {
        if (quote == null || quote.bid() <= 0) return NpcMerchants.Result.STALE;
        SystemBuyerConfig.Snapshot config = SystemBuyerConfig.get();
        if (!config.enabled()) return NpcMerchants.Result.ISSUANCE_DISABLED;
        MarketData data = MarketData.get(player.server);
        if (!data.available()) return NpcMerchants.Result.UNAVAILABLE;
        NpcMerchants.Result capCheck = checkCaps(data, config, player.getUUID(), quote.bid(), CoinBalances.get(player));
        if (capCheck != NpcMerchants.Result.SUCCESS) return capCheck;
        InventoryPlan inventory = new InventoryPlan(player.getInventory());
        return inventory.remove(quote.item(), quote.quantity()) ? NpcMerchants.Result.SUCCESS : NpcMerchants.Result.ITEM;
    }

    public static int maxLots(ServerPlayer player, NpcMerchants.Quote quote, int cap) {
        int best = 0;
        for (int lots = 1; lots <= cap; lots++) {
            NpcMerchants.Quote scaled = quote.times(lots);
            if (scaled == null || preview(player, scaled) != NpcMerchants.Result.SUCCESS) break;
            best = lots;
        }
        return best;
    }

    public static NpcMerchants.Result sell(ServerPlayer player, RegnumNpc npc, NpcMerchants.Quote quote, int lots) {
        if (npc == null || !npc.role().isSystemBuyer() || !Npcs.canInteract(player, npc)) {
            return NpcMerchants.Result.UNAVAILABLE;
        }
        if (!ActionLimiter.allow(player)) {
            return NpcMerchants.Result.RATE_LIMITED;
        }
        if (quote == null || lots < 1 || lots > NpcPackets.MAX_LOTS) {
            return NpcMerchants.Result.INVALID;
        }
        SystemBuyerConfig.Snapshot config = SystemBuyerConfig.get();
        if (!config.enabled()) {
            return NpcMerchants.Result.ISSUANCE_DISABLED;
        }
        MarketData data = MarketData.get(player.server);
        if (!data.available()) {
            return NpcMerchants.Result.UNAVAILABLE;
        }
        if (!Npcs.canAct(player) || player.containerMenu != player.inventoryMenu
                || !player.containerMenu.getCarried().isEmpty()
                || !player.inventoryMenu.getCraftSlots().isEmpty()) {
            return NpcMerchants.Result.UNAVAILABLE;
        }

        SystemBuyerConfig.Offer matched = findOffer(config, quote);
        if (matched == null) {
            return NpcMerchants.Result.STALE;
        }
        ItemStack template = matched.resolveItem();
        if (template.isEmpty() || !ItemStack.isSameItemSameComponents(template, quote.item())) {
            return NpcMerchants.Result.STALE;
        }
        NpcMerchants.Quote total = new NpcMerchants.Quote(quote.id(), template, matched.quantity(), 0, matched.payout(), 0).times(lots);
        if (total == null) {
            return NpcMerchants.Result.LIMIT;
        }

        long payout = total.bid();
        int amount = total.quantity();
        NpcMerchants.Result capCheck = checkCaps(data, config, player.getUUID(), payout, CoinBalances.get(player));
        if (capCheck != NpcMerchants.Result.SUCCESS) {
            return capCheck;
        }
        InventoryPlan inventory = new InventoryPlan(player.getInventory());
        if (!inventory.remove(template, amount)) {
            return NpcMerchants.Result.ITEM;
        }

        NpcMerchants.Result[] result = {NpcMerchants.Result.SAVE_FAILED};
        int committed = data.transaction(player, () -> {
            long period = currentPeriod(config);
            NpcMerchants.Result recheck = checkCaps(data, config, player.getUUID(), payout, CoinBalances.get(player));
            if (recheck != NpcMerchants.Result.SUCCESS) {
                result[0] = recheck;
                return 0;
            }
            if (!CoinBalances.credit(player, payout)) {
                result[0] = NpcMerchants.Result.LIMIT;
                return 0;
            }
            data.systemIssuance.rollTo(period);
            data.systemIssuance.periodMinted += payout;
            data.systemIssuance.totalMinted += payout;
            data.systemIssuance.playerPeriodMinted.merge(player.getUUID(), payout, Long::sum);
            data.setDirty();
            Ledger.record(player.server, "system_buyer", Ledger.MINT, Ledger.player(player.getUUID()), payout,
                    player.getStringUUID(), "sell " + amount + " " + matched.itemId()
                            + (lots > 1 ? " (" + lots + " lots)" : ""));
            inventory.apply();
            result[0] = NpcMerchants.Result.SUCCESS;
            return 1;
        });
        return committed == 0 && result[0] == NpcMerchants.Result.SUCCESS ? NpcMerchants.Result.SAVE_FAILED : result[0];
    }

    private static SystemBuyerConfig.Offer findOffer(SystemBuyerConfig.Snapshot config, NpcMerchants.Quote quote) {
        for (SystemBuyerConfig.Offer offer : config.offers()) {
            if (!offer.enabled()) continue;
            if (offer.quoteId(config.revision()).equals(quote.id())
                    && offer.quantity() == quote.quantity()
                    && offer.payout() == quote.bid()) {
                return offer;
            }
        }
        return null;
    }

    private static NpcMerchants.Result checkCaps(MarketData data, SystemBuyerConfig.Snapshot config,
                                                 UUID playerId, long payout, long wallet) {
        if (payout < 1 || payout > Long.MAX_VALUE - wallet) {
            return NpcMerchants.Result.LIMIT;
        }
        long period = currentPeriod(config);
        long totalMinted = data.systemIssuance.totalMinted;
        if (config.totalMintCap() > 0 && (payout > config.totalMintCap() || totalMinted > config.totalMintCap() - payout)) {
            return NpcMerchants.Result.TOTAL_CAP;
        }
        long periodMinted = data.systemIssuance.periodMintedFor(period);
        if (payout > config.serverPeriodBudget() || periodMinted > config.serverPeriodBudget() - payout) {
            return NpcMerchants.Result.BUDGET_EXCEEDED;
        }
        long playerMinted = data.systemIssuance.playerMintedFor(period, playerId);
        if (payout > config.playerPeriodLimit() || playerMinted > config.playerPeriodLimit() - payout) {
            return NpcMerchants.Result.PLAYER_LIMIT;
        }
        return NpcMerchants.Result.SUCCESS;
    }
}
