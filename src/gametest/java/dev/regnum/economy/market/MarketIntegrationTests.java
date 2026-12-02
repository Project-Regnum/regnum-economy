package dev.regnum.economy.market;

import dev.regnum.economy.RegnumEconomy;
import dev.regnum.economy.TestPlayers;
import dev.regnum.economy.integration.NationsAccess;
import dev.sakhno.regnum.nations.api.v1.EconomyPermission;
import dev.sakhno.regnum.nations.api.v1.EntityRef;
import dev.sakhno.regnum.nations.block.CityObeliskBlockEntity;
import dev.sakhno.regnum.nations.block.ModBlocks;
import dev.sakhno.regnum.nations.kingdom.FoundingException;
import dev.sakhno.regnum.nations.kingdom.KingdomService;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

public final class MarketIntegrationTests implements FabricGameTest {
    private static final long DAY = 86_400_000L;

    @GameTest(template = EMPTY_STRUCTURE, batch = "market_integration")
    public void perPlayerLimitExpiryAndModerationKeepAssetsWithTheirOwner(GameTestHelper h) {
        // Far from the shared test grid: the founded city and its claim persist for later batches,
        // and must not turn a later wilderness NPC fixture into city territory.
        var obelisk = new BlockPos(8_200_004, 64, 8_200_008);
        var chunk = new ChunkPos(obelisk);
        h.getLevel().setChunkForced(chunk.x, chunk.z, true);
        h.runAfterDelay(10, () -> {
            try {
                checkLimitsExpiryAndModeration(h, obelisk);
            } catch (FoundingException failure) {
                throw new IllegalStateException("Could not prepare the market city fixture", failure);
            } finally {
                h.getLevel().setChunkForced(chunk.x, chunk.z, false);
            }
        });
    }

    private static void lookAtMarket(ServerPlayer player, BlockPos market, int offset) {
        player.setPos(Vec3.atBottomCenterOf(market.offset(offset, 0, 2)));
        player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(market));
    }

    private static void checkLimitsExpiryAndModeration(GameTestHelper h, BlockPos obelisk) throws FoundingException {
        var level = h.getLevel();
        var server = level.getServer();
        var rules = server.getGameRules();
        var owner = TestPlayers.create(h);
        var seller = TestPlayers.create(h);
        owner.setPos(Vec3.atCenterOf(obelisk));
        level.setBlockAndUpdate(obelisk, ModBlocks.CITY_OBELISK.defaultBlockState());
        var service = KingdomService.get(server);
        service.cities().select(owner, obelisk);
        var city = service.cities().found(owner, ((CityObeliskBlockEntity) level.getBlockEntity(obelisk)).getObeliskId(),
                "Market Integration", 2);
        var marketPos = obelisk.offset(6, 0, 0);
        level.setBlockAndUpdate(marketPos, BuiltInRegistries.BLOCK.get(RegnumEconomy.id("market")).defaultBlockState());
        lookAtMarket(owner, marketPos, 0);
        h.assertTrue(Markets.registerMarket(owner, null) == 1, "The city owner registers a market in the claim");
        var data = MarketData.get(server);
        var market = data.markets.get(new MarketData.Site(level.dimension().location(), marketPos));
        h.assertTrue(market != null && market.city.equals(city.id()), "Market is bound to the city");

        rules.getRule(Markets.ORDERS_PER_PLAYER).set(2, server);
        try {
            lookAtMarket(seller, marketPos, 1);
            seller.getInventory().setItem(seller.getInventory().selected, new ItemStack(Items.DIRT, 10));
            int first = data.nextOrder;
            h.assertTrue(Markets.post(seller, MarketData.Kind.SELL, seller.getMainHandItem(), 1, 5) == 1
                    && Markets.post(seller, MarketData.Kind.SELL, seller.getMainHandItem(), 2, 5) == 1,
                    "Two offers fit the per-player limit");
            h.assertTrue(Markets.post(seller, MarketData.Kind.SELL, seller.getMainHandItem(), 1, 5) == 0
                    && seller.getMainHandItem().getCount() == 7 && market.orders.size() == 2,
                    "A third offer is rejected without taking items");

            // A rejected operation rolls back by replacing MarketData, so re-read the live market.
            market = MarketData.get(server).markets.get(market.site);
            // Expiry is checked when the market is accessed, and the items go to the owner's claim.
            market.orders.get(first).created = System.currentTimeMillis() - 8 * DAY;
            h.assertTrue(Markets.hasExpired(market, server), "An eight-day-old order is expired under the 7-day default");
            h.assertTrue(Markets.list(seller, 1, true) == 1, "Listing the market still works");
            market = MarketData.get(server).markets.get(market.site);
            h.assertTrue(!market.orders.containsKey(first) && market.claims.get(seller.getUUID()) != null
                    && market.claims.get(seller.getUUID()).items.getFirst().getCount() == 1,
                    "The expired order's item is in its owner's claim: orders=" + market.orders.keySet() + ", first=" + first
                            + ", claim=" + (market.claims.get(seller.getUUID()) == null ? null : market.claims.get(seller.getUUID()).items));
            h.assertTrue(Markets.post(seller, MarketData.Kind.SELL, seller.getMainHandItem(), 1, 5) == 1,
                    "Expiry frees a slot under the per-player limit");

            int second = first + 1;
            h.assertTrue(Markets.remove(seller, second) == 0
                            && MarketData.get(server).markets.get(market.site).orders.containsKey(second),
                    "A player without ECONOMY_MANAGE_MARKET cannot remove an order");
            lookAtMarket(owner, marketPos, 0);
            var ownerInventory = owner.getInventory().save(new net.minecraft.nbt.ListTag());
            h.assertTrue(Markets.remove(owner, second) == 1, "The city official removes an order");
            market = MarketData.get(server).markets.get(market.site);
            var claim = market.claims.get(seller.getUUID());
            h.assertTrue(!market.orders.containsKey(second) && claim.items.stream().mapToInt(ItemStack::getCount).sum() == 3
                            && market.claims.get(owner.getUUID()) == null
                            && ownerInventory.equals(owner.getInventory().save(new net.minecraft.nbt.ListTag())),
                    "Removed goods go to the order owner's claim, never to the moderator");
            h.assertTrue(Markets.remove(owner, second) == 0, "A repeated removal finds no order");

            // Phase 4: pending claims and the login summary.
            var waiting = Markets.pendingClaims(server, seller.getUUID());
            h.assertTrue(waiting.size() == 1 && waiting.getFirst().items() == 3 && waiting.getFirst().coins() == 0
                            && Markets.loginSummary(server, seller.getUUID()) != null
                            && Markets.loginSummary(server, owner.getUUID()) == null && Markets.pending(seller) == 1,
                    "Pending claims list the market with its item count; only players with claims get a summary");

            // Phase 4: the listing fee is destroyed with the post, in the same transaction.
            rules.getRule(Markets.ORDERS_PER_PLAYER).set(8, server);
            rules.getRule(Markets.LISTING_FEE).set(7, server);
            ActionLimiter.reset(seller);
            lookAtMarket(seller, marketPos, 1);
            try (var operation = dev.regnum.economy.money.WalletPersistence.begin(seller)) {
                dev.regnum.economy.money.CoinBalances.credit(seller, 10);
                operation.record("grant", dev.regnum.economy.money.Ledger.MINT,
                        dev.regnum.economy.money.Ledger.player(seller.getUUID()), 10, "test", "fixture");
                h.assertTrue(operation.commit(), "Fee fixture commits");
            }
            int orders = MarketData.get(server).markets.get(market.site).orders.size();
            h.assertTrue(Markets.post(seller, MarketData.Kind.SELL, seller.getMainHandItem(), 1, 5) == 1
                            && dev.regnum.economy.money.CoinBalances.get(seller) == 3,
                    "Posting charges the listing fee");
            h.assertTrue(Markets.post(seller, MarketData.Kind.SELL, seller.getMainHandItem(), 1, 5) == 0
                            && dev.regnum.economy.money.CoinBalances.get(seller) == 3
                            && MarketData.get(server).markets.get(market.site).orders.size() == orders + 1,
                    "Without enough copper for the fee nothing is posted or charged");
            rules.getRule(Markets.LISTING_FEE).set(0, server);

            rules.getRule(Markets.ORDER_EXPIRY_DAYS).set(0, server);
            market = MarketData.get(server).markets.get(market.site);
            market.orders.values().forEach(order -> order.created = 0);
            h.assertTrue(!Markets.hasExpired(market, server), "An expiry of 0 days disables expiry");
        } finally {
            rules.getRule(Markets.ORDERS_PER_PLAYER).set(8, server);
            rules.getRule(Markets.ORDER_EXPIRY_DAYS).set(7, server);
            rules.getRule(Markets.LISTING_FEE).set(0, server);
        }
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "market_integration")
    public void marketScreenRequestsAreCheckedAndIdempotent(GameTestHelper h) {
        var obelisk = new BlockPos(8_300_004, 64, 8_300_008);
        var chunk = new ChunkPos(obelisk);
        h.getLevel().setChunkForced(chunk.x, chunk.z, true);
        h.runAfterDelay(10, () -> {
            try {
                checkMarketScreen(h, obelisk);
            } catch (FoundingException failure) {
                throw new IllegalStateException("Could not prepare the market screen fixture", failure);
            } finally {
                h.getLevel().setChunkForced(chunk.x, chunk.z, false);
            }
        });
    }

    private static MarketPackets.Request request(MarketPackets.State state, long id, int action, int a, int b, long c, int d, int e) {
        return new MarketPackets.Request(state.screen(), id, state.session(), state.revision(), action, 1,
                MarketPackets.FILTER_ALL, a, b, c, d, e);
    }

    private static void credit(GameTestHelper h, ServerPlayer player, long amount) {
        try (var operation = dev.regnum.economy.money.WalletPersistence.begin(player)) {
            dev.regnum.economy.money.CoinBalances.credit(player, amount);
            operation.record("grant", dev.regnum.economy.money.Ledger.MINT,
                    dev.regnum.economy.money.Ledger.player(player.getUUID()), amount, "test", "fixture");
            h.assertTrue(operation.commit(), "Test balance commits");
        }
    }

    private static void checkMarketScreen(GameTestHelper h, BlockPos obelisk) throws FoundingException {
        var level = h.getLevel();
        var server = level.getServer();
        var owner = TestPlayers.create(h);
        var seller = TestPlayers.create(h);
        var buyer = TestPlayers.create(h);
        owner.setPos(Vec3.atCenterOf(obelisk));
        level.setBlockAndUpdate(obelisk, ModBlocks.CITY_OBELISK.defaultBlockState());
        var service = KingdomService.get(server);
        service.cities().select(owner, obelisk);
        var city = service.cities().found(owner, ((CityObeliskBlockEntity) level.getBlockEntity(obelisk)).getObeliskId(), "Screen Market", 2);
        var marketPos = obelisk.offset(6, 0, 0);
        level.setBlockAndUpdate(marketPos, BuiltInRegistries.BLOCK.get(RegnumEconomy.id("market")).defaultBlockState());
        lookAtMarket(owner, marketPos, 0);
        h.assertTrue(Markets.registerMarket(owner, null) == 1, "Register the market");
        var site = new MarketData.Site(level.dimension().location(), marketPos);
        lookAtMarket(seller, marketPos, 1);
        lookAtMarket(buyer, marketPos, -1);
        for (var player : java.util.List.of(owner, seller, buyer)) ActionLimiter.reset(player);

        // Post from the screen: the server reads its own slot and rejects a view that no longer matches.
        seller.getInventory().setItem(3, new ItemStack(Items.EMERALD, 10));
        var view = MarketPackets.open(seller, site);
        int emerald = BuiltInRegistries.ITEM.getId(Items.EMERALD);
        var mismatch = MarketPackets.handle(seller, request(view, 1, MarketPackets.SELL, 3, 4, 25, emerald, 9));
        h.assertTrue(mismatch.rows().isEmpty() && seller.getInventory().getItem(3).getCount() == 10,
                "A stale inventory view (wrong count) posts nothing");
        var posted = MarketPackets.handle(seller, request(mismatch, 2, MarketPackets.SELL, 3, 4, 25, emerald, 10));
        h.assertTrue(posted.rows().size() == 1 && posted.rows().getFirst().quantity() == 4 && posted.rows().getFirst().price() == 25
                        && posted.rows().getFirst().own() && seller.getInventory().getItem(3).getCount() == 6,
                "The screen posts the server-side items at the requested terms");
        int id = posted.rows().getFirst().id();

        credit(h, buyer, 100);
        var shop = MarketPackets.open(buyer, site);
        var ruler = TestPlayers.create(h);
        var statePos = obelisk.offset(0, 0, 32);
        ruler.setPos(Vec3.atCenterOf(statePos));
        level.setBlockAndUpdate(statePos, ModBlocks.KINGDOM_OBELISK.defaultBlockState());
        service.select(ruler, statePos);
        var state = service.found(ruler, "Screen Market Realm");
        var cityAccount = EntityRef.city(city.id());
        var stateAccount = EntityRef.kingdom(state.id());
        var data = MarketData.get(server);
        h.assertTrue(data.transaction(owner, () -> {
            data.treasury(cityAccount).coins = 130;
            data.treasury(stateAccount).coins = 270;
            return 1;
        }) == 1, "Seed separate city and state treasuries");
        service.cities().invite(ruler, owner);
        service.cities().join(owner, state.id());
        var attached = NationsAccess.cityAt(level, marketPos);
        h.assertTrue(attached.id().equals(city.id()) && data.markets.get(site).orders.containsKey(id),
                "A change of sovereignty retains the city claim and its market escrow");
        h.assertTrue(data.treasury(cityAccount).coins == 130 && data.treasury(stateAccount).coins == 270
                        && NationsAccess.permits(owner, cityAccount, EconomyPermission.ECONOMY_WITHDRAW_TREASURY)
                        && !NationsAccess.permits(ruler, cityAccount, EconomyPermission.ECONOMY_WITHDRAW_TREASURY),
                "A change of sovereignty preserves balances and municipal authority");
        var wrongPrice = MarketPackets.handle(buyer, request(shop, 1, MarketPackets.BUY, id, 1, 24, 0, 0));
        h.assertTrue(dev.regnum.economy.money.CoinBalances.get(buyer) == 100 && wrongPrice.rows().getFirst().quantity() == 4,
                "A purchase at a price the order does not have is refused");
        var bought = MarketPackets.handle(buyer, request(wrongPrice, 2, MarketPackets.BUY, id, 2, 25, 0, 0));
        var retry = MarketPackets.handle(buyer, request(wrongPrice, 2, MarketPackets.BUY, id, 2, 25, 0, 0));
        h.assertTrue(dev.regnum.economy.money.CoinBalances.get(buyer) == 50 && bought.rows().getFirst().quantity() == 2
                        && retry.result().equals(bought.result()) && retry.revision() == bought.revision(),
                "A repeated request ID returns the first answer and never buys twice");
        var stale = MarketPackets.handle(buyer, request(wrongPrice, 3, MarketPackets.BUY, id, 1, 25, 0, 0));
        h.assertTrue(dev.regnum.economy.money.CoinBalances.get(buyer) == 50 && stale.rows().getFirst().quantity() == 2,
                "A request made from an older revision is refused");
        var forged = MarketPackets.handle(seller, request(bought, 9, MarketPackets.CANCEL, id, 0, 0, 0, 0));
        h.assertTrue(!forged.open() && MarketData.get(server).markets.get(site).orders.containsKey(id),
                "Another player's session token is rejected");
        var notOfficial = MarketPackets.handle(buyer, request(bought, 4, MarketPackets.REMOVE, id, 0, 0, 0, 0));
        h.assertTrue(!notOfficial.moderator() && MarketData.get(server).markets.get(site).orders.containsKey(id),
                "Removal needs ECONOMY_MANAGE_MARKET");
        var claimed = MarketPackets.handle(buyer, request(notOfficial, 5, MarketPackets.CLAIM, 0, 0, 0, 0, 0));
        h.assertTrue(buyer.getInventory().countItem(Items.EMERALD) == 2 && claimed.claimItems() == 0,
                "Collecting from the screen delivers the bought items");
        buyer.setPos(Vec3.atCenterOf(marketPos).add(30, 0, 0));
        var away = MarketPackets.handle(buyer, request(claimed, 6, MarketPackets.REFRESH, 0, 0, 0, 0, 0));
        h.assertTrue(!away.open(), "Walking away closes the session view");
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "market_integration")
    public void listingsShowTheFullItemAndExposeRenamedItems(GameTestHelper h) {
        var renamed = new ItemStack(Items.STICK);
        renamed.set(DataComponents.CUSTOM_NAME, Component.literal("Diamond Sword"));
        var label = Markets.itemLabel(renamed);
        var hover = label.getStyle().getHoverEvent();
        h.assertTrue(hover != null && hover.getAction() == HoverEvent.Action.SHOW_ITEM
                        && ItemStack.matches(hover.getValue(HoverEvent.Action.SHOW_ITEM).getItemStack(), renamed),
                "The row carries the exact item for its tooltip");
        h.assertTrue(label.getContents() instanceof TranslatableContents renamedText
                        && renamedText.getKey().equals("message.regnum-economy.market.item_renamed")
                        && renamedText.getArgs()[1] instanceof Component base
                        && base.getContents() instanceof TranslatableContents baseText
                        && baseText.getKey().equals(Items.STICK.getDescriptionId()),
                "A renamed item also shows its real item type");

        var sword = new ItemStack(Items.DIAMOND_SWORD);
        var sharpness = h.getLevel().registryAccess().registryOrThrow(Registries.ENCHANTMENT).getHolderOrThrow(Enchantments.SHARPNESS);
        sword.enchant(sharpness, 3);
        sword.setDamageValue(100);
        var order = new MarketData.Order(1, MarketData.Kind.SELL, java.util.UUID.randomUUID(), sword.copy(), 1, 10, 0);
        var row = Markets.row(order);
        var item = ((TranslatableContents) row.getContents()).getArgs()[2];
        var shown = ((Component) item).getStyle().getHoverEvent().getValue(HoverEvent.Action.SHOW_ITEM).getItemStack();
        h.assertTrue(ItemStack.matches(shown, sword) && !(((Component) item).getContents() instanceof TranslatableContents t
                        && t.getKey().endsWith("item_renamed")),
                "Enchantments and damage are in the tooltip, and an unrenamed item is not marked as renamed");
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "market_integration")
    public void rateLimitAnswersAndRejectedCommandsSkipTheJournal(GameTestHelper h) {
        var player = TestPlayers.create(h);
        ActionLimiter.reset(player);
        for (int i = 0; i < ActionLimiter.BURST; i++) {
            h.assertTrue(ActionLimiter.allow(player), "A short burst of actions is allowed");
        }
        h.assertTrue(!ActionLimiter.allow(player), "The next immediate action is limited");
        ActionLimiter.reset(player);

        var before = MarketData.get(h.getLevel().getServer());
        h.assertTrue(Markets.cancel(player, 999_999) == 0, "A request away from any market is rejected");
        h.assertTrue(MarketData.get(h.getLevel().getServer()) == before,
                "Rejected before a transaction: market data was not serialized, rolled back or replaced");
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "market_integration")
    public void marketBlockHasASurvivalRecipe(GameTestHelper h) {
        var recipe = h.getLevel().getServer().getRecipeManager().byKey(RegnumEconomy.id("market"));
        h.assertTrue(recipe.isPresent() && recipe.get().value().getResultItem(h.getLevel().registryAccess())
                        .is(BuiltInRegistries.ITEM.get(RegnumEconomy.id("market"))),
                "The market block can be crafted");
        h.assertTrue(recipe.get().value().getIngredients().stream().noneMatch(ingredient ->
                        java.util.Arrays.stream(ingredient.getItems()).anyMatch(stack -> dev.regnum.economy.money.Denomination.of(stack) != null)),
                "The recipe does not use or create coins");
        h.succeed();
    }
}
