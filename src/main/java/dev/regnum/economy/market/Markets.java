package dev.regnum.economy.market;

import dev.regnum.economy.RegnumEconomy;
import dev.regnum.economy.integration.AuthAccess;
import dev.regnum.economy.integration.NationsAccess;
import dev.regnum.economy.inventory.InventoryPlan;
import dev.regnum.economy.money.CoinBalances;
import dev.regnum.economy.money.Denomination;
import dev.regnum.economy.money.Ledger;
import dev.regnum.economy.money.WalletPersistence;
import dev.regnum.economy.npc.Npcs;
import dev.sakhno.regnum.nations.api.v1.ApiResult;
import dev.sakhno.regnum.nations.api.v1.EconomyPermission;
import dev.sakhno.regnum.nations.api.v1.EntityRef;
import dev.sakhno.regnum.nations.api.v1.NationsApi;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import com.mojang.logging.LogUtils;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleFactory;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleRegistry;
import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.level.GameRules;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntSupplier;

import static dev.regnum.economy.market.MarketData.*;

public final class Markets {
    private static final String TEXT = "message.regnum-economy.market.";
    private static final int PAGE_SIZE = 8;
    private static final Map<UUID, Site> SELECTED = new HashMap<>();
    private static final Block BLOCK = new Block(BlockBehaviour.Properties.of()
            .strength(2.5f, 1200f).pushReaction(PushReaction.BLOCK));
    static final GameRules.Key<GameRules.IntegerValue> ORDERS_PER_PLAYER = GameRuleRegistry.register(
            "regnumEconomyMarketOrdersPerPlayer", GameRules.Category.MISC, GameRuleFactory.createIntRule(8, 1, MAX_ORDERS));
    static final GameRules.Key<GameRules.IntegerValue> ORDER_EXPIRY_DAYS = GameRuleRegistry.register(
            "regnumEconomyMarketOrderExpiryDays", GameRules.Category.MISC, GameRuleFactory.createIntRule(7, 0, 3650));
    static final GameRules.Key<GameRules.IntegerValue> LISTING_FEE = GameRuleRegistry.register(
            "regnumEconomyMarketListingFee", GameRules.Category.MISC, GameRuleFactory.createIntRule(0, 0));
    static final GameRules.Key<GameRules.IntegerValue> REGISTRATION_FEE = GameRuleRegistry.register(
            "regnumEconomyMarketRegistrationFee", GameRules.Category.MISC, GameRuleFactory.createIntRule(0, 0));
    private static final long DAY_MILLIS = 86_400_000L;
    private static final java.util.Set<UUID> SUMMARIZED = new java.util.HashSet<>();
    /** Set only while the market screen runs an action: use this site, not the block in view. */
    private static Site forcedSite;
    /** Set only while the market screen runs an action: collect results for the screen instead of chat. */
    private static java.util.function.Consumer<Component> sink;

    private Markets() {
    }

    public static boolean blocksSave(Object data) {
        return data instanceof MarketData && WalletPersistence.blocksMarketSave();
    }

    public static void register() {
        var id = RegnumEconomy.id("market");
        Registry.register(BuiltInRegistries.BLOCK, id, BLOCK);
        Item item = Registry.register(BuiltInRegistries.ITEM, id, new BlockItem(BLOCK, new Item.Properties()));
        ItemGroupEvents.modifyEntriesEvent(CreativeModeTabs.FUNCTIONAL_BLOCKS).register(entries -> entries.accept(item));

        // Consume only a normal click on the market itself. Other interactions still reach Nations.
        var event = UseBlockCallback.EVENT;
        var phase = RegnumEconomy.id("public_market");
        event.addPhaseOrdering(phase, Event.DEFAULT_PHASE);
        event.register(phase, (player, level, hand, hit) -> {
            BlockPos pos = hit.getBlockPos();
            if (!level.getBlockState(pos).is(BLOCK) || player.isShiftKeyDown()) {
                return InteractionResult.PASS;
            }
            if (player instanceof ServerPlayer serverPlayer && hand == InteractionHand.MAIN_HAND
                    && serverPlayer.canInteractWithBlock(pos, 0)) {
                open(serverPlayer, Site.at(serverPlayer.serverLevel(), pos), 1);
            }
            return InteractionResult.SUCCESS;
        });

        PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, entity) -> {
            if (level instanceof ServerLevel serverLevel && state.is(BLOCK)) {
                var data = MarketData.get(serverLevel.getServer());
                if (!data.available() || data.markets.containsKey(Site.at(serverLevel, pos))) {
                    player.displayClientMessage(text("protected"), true);
                    return false;
                }
            }
            return true;
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            SELECTED.remove(handler.player.getUUID());
            SUMMARIZED.remove(handler.player.getUUID());
        });
        // One short summary per session, once the player is signed in.
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTickCount() % 20 != 0) return;
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (!SUMMARIZED.contains(player.getUUID()) && AuthAccess.permits(player) && !player.hasDisconnected()) {
                    SUMMARIZED.add(player.getUUID());
                    Component summary = loginSummary(server, player.getUUID());
                    if (summary != null) player.sendSystemMessage(summary);
                }
            }
        });
        MarketCommands.register();
        TreasuryPackets.register();
        PendingPenalties.register();
        ActionLimiter.register();
        MarketPackets.register();
        NpcCharterPackets.register();
    }

    /** Deliver a message to an online, signed-in player. Offline players see their claims later. */
    static void notify(MinecraftServer server, UUID player, Component message) {
        try {
            ServerPlayer target = server.getPlayerList().getPlayer(player);
            if (target != null && !target.hasDisconnected() && AuthAccess.permits(target)) target.sendSystemMessage(message);
        } catch (RuntimeException failure) {
            LogUtils.getLogger().warn("Could not notify {} about a committed market change", player, failure);
        }
    }

    static Component text(String key, Object... args) {
        return Component.translatable(TEXT + key, args);
    }

    static int fail(ServerPlayer player, String key) {
        tell(player, text(key).copy().withStyle(ChatFormatting.RED));
        return 0;
    }

    static void tell(ServerPlayer player, Component message) {
        if (sink != null) sink.accept(message);
        else player.sendSystemMessage(message);
    }

    /** Run a market operation for the screen: pinned to {@code site}, results to {@code messages}. Server thread. */
    static int atSite(Site site, java.util.function.Consumer<Component> messages, IntSupplier action) {
        Site previousSite = forcedSite;
        var previousSink = sink;
        forcedSite = site;
        sink = messages;
        try {
            return action.getAsInt();
        } finally {
            forcedSite = previousSite;
            sink = previousSink;
        }
    }

    static boolean canUse(ServerPlayer player) {
        return player.isAlive() && !player.isSpectator() && !player.hasDisconnected() && AuthAccess.permits(player)
                && player.getServer().getPlayerList().getPlayer(player.getUUID()) == player
                && player.containerMenu == player.inventoryMenu && player.containerMenu.getCarried().isEmpty();
    }

    private static Site lookingAtMarket(ServerPlayer player) {
        HitResult target = player.pick(player.blockInteractionRange(), 1.0f, false);
        if (target instanceof BlockHitResult blockHit && target.getType() == HitResult.Type.BLOCK
                && player.serverLevel().getBlockState(blockHit.getBlockPos()).is(BLOCK)) {
            return Site.at(player.serverLevel(), blockHit.getBlockPos());
        }
        return null;
    }

    static boolean nearby(ServerPlayer player, Site site) {
        ServerLevel level = player.serverLevel();
        return site != null && level.dimension().location().equals(site.dimension())
                && player.canInteractWithBlock(site.position(), 0)
                && level.getBlockState(site.position()).is(BLOCK);
    }

    private static Market selected(ServerPlayer player, MarketData data) {
        if (!canUse(player)) {
            fail(player, "login");
            return null;
        }
        if (!data.available()) {
            fail(player, "unavailable");
            return null;
        }
        Site site = forcedSite != null ? forcedSite : lookingAtMarket(player);
        if (forcedSite == null && !nearby(player, site)) {
            site = SELECTED.get(player.getUUID());
        }
        if (!nearby(player, site)) {
            fail(player, "nearby");
            return null;
        }
        Market market = data.markets.get(site);
        if (market == null) {
            fail(player, "unregistered");
            return null;
        }
        SELECTED.put(player.getUUID(), site);
        if (data.inTransaction()) expireOrders(data, market, player.getServer());
        return market;
    }

    static String marketId(Market market) {
        var pos = market.site.position();
        return market.site.dimension() + "@" + pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    /** Select the market inside a transaction, which also returns any expired orders. */
    static int resolve(ServerPlayer player, MarketData data) {
        return selected(player, data) == null ? 0 : 1;
    }

    private static long expiryMillis(MinecraftServer server) {
        return server.getGameRules().getInt(ORDER_EXPIRY_DAYS) * DAY_MILLIS;
    }

    static boolean hasExpired(Market market, MinecraftServer server) {
        long ttl = expiryMillis(server);
        long now = System.currentTimeMillis();
        return ttl > 0 && market.orders.values().stream().anyMatch(order -> now - order.created >= ttl);
    }

    /** Return expired orders to their owners' claims. Runs only inside a market transaction. */
    private static void expireOrders(MarketData data, Market market, MinecraftServer server) {
        if (!hasExpired(market, server)) return;
        long ttl = expiryMillis(server);
        long now = System.currentTimeMillis();
        for (Order order : new ArrayList<>(market.orders.values())) {
            if (now - order.created >= ttl && returnToClaim(server, market, order, "market_expiry", "")) {
                market.orders.remove(order.id);
                data.notice(order.owner, text("expired_notice", order.id, itemLabel(order.item), market.name));
                data.setDirty();
            }
        }
    }

    /** Move an order's unsold items or reserved coins into its owner's claim at this market. */
    private static boolean returnToClaim(MinecraftServer server, Market market, Order order, String type, String actor) {
        if (order.kind == Kind.SELL) {
            // Posting reserved claim space for these stacks.
            market.claim(order.owner).addItems(order.item, order.quantity);
            return true;
        }
        long refund = order.total(order.quantity);
        Claim existing = market.claims.get(order.owner);
        if (existing != null && refund > Long.MAX_VALUE - existing.coins) return false;
        market.claim(order.owner).coins += refund;
        Ledger.record(server, type, Ledger.order(order.id), Ledger.claim(marketId(market), order.owner), refund, actor,
                "order #" + order.id);
        return true;
    }

    static NationsAccess.City owningCity(ServerPlayer player, Market market) {
        if (market.standalone) {
            return null;
        }
        var city = NationsAccess.cityAt(player.serverLevel(), market.site.position());
        return city != null && city.id().equals(market.city) ? city : null;
    }

    static boolean active(Market market, NationsAccess.City city) {
        return market.standalone ? !NationsAccess.installed() : city != null;
    }

    static boolean manages(ServerPlayer player, Market market, EconomyPermission permission) {
        // Old standalone sites have no political entity; only explicit admin recovery remains.
        return market.standalone ? player.hasPermissions(3)
                : NationsAccess.permits(player, market.city, permission);
    }

    @FunctionalInterface
    private interface Check {
        /** Read-only. Returns a failure message key, or null if the request may succeed. */
        String problem(MarketData data, Market market);
    }

    /**
     * Rate-limit, then run cheap read-only checks before opening a journaled transaction.
     * The transaction repeats every check, so the prechecks only avoid needless disk writes.
     */
    private static int guarded(ServerPlayer player, Check check, IntSupplier action) {
        if (!ActionLimiter.allow(player)) {
            return fail(player, "rate_limited");
        }
        var data = MarketData.get(player.server);
        Market market = selected(player, data);
        if (market == null) {
            return 0;
        }
        // Expired orders are resolved inside the transaction and can change the answer.
        if (check != null && !hasExpired(market, player.getServer())) {
            String problem = check.problem(data, market);
            if (problem != null) {
                return failKey(player, problem);
            }
        }
        return data.transaction(player, action);
    }

    private static int failKey(ServerPlayer player, String key) {
        if (key.equals("player_limit")) {
            tell(player, text(key, player.getServer().getGameRules().getInt(ORDERS_PER_PLAYER))
                    .copy().withStyle(ChatFormatting.RED));
            return 0;
        }
        return fail(player, key);
    }

    record PendingClaim(Market market, long items, long coins) {
    }

    /** Every market where this player has goods or coins to collect. Read-only. */
    static java.util.List<PendingClaim> pendingClaims(MinecraftServer server, UUID player) {
        var data = MarketData.get(server);
        if (!data.available()) return java.util.List.of();
        return data.markets.values().stream()
                .filter(market -> market.claims.containsKey(player) && !market.claims.get(player).empty())
                .map(market -> {
                    Claim claim = market.claims.get(player);
                    return new PendingClaim(market, claim.items.stream().mapToLong(ItemStack::getCount).sum(), claim.coins);
                })
                .sorted(java.util.Comparator.comparing(pending -> marketId(pending.market())))
                .toList();
    }

    static Component loginSummary(MinecraftServer server, UUID player) {
        var pending = pendingClaims(server, player);
        int attention = npcAttentionCount(server, player);
        if (pending.isEmpty() && attention == 0) return null;
        MutableComponent result = null;
        if (!pending.isEmpty()) {
            long items = pending.stream().mapToLong(PendingClaim::items).sum();
            long coins = pending.stream().mapToLong(PendingClaim::coins).sum();
            result = text("login_summary", pending.size(), items, Long.toString(coins)).copy().withStyle(ChatFormatting.GOLD)
                    .append(" ").append(action("pending_action", "/market pending", ClickEvent.Action.RUN_COMMAND));
        }
        if (attention > 0) {
            MutableComponent npcLine = Npcs.text("notice.login_attention", attention).copy().withStyle(ChatFormatting.GOLD)
                    .append(" ").append(action("npc_list_action", "/economy npc list", ClickEvent.Action.RUN_COMMAND));
            result = result == null ? npcLine : result.append("\n").append(npcLine);
        }
        return result;
    }

    private static int npcAttentionCount(MinecraftServer server, UUID player) {
        var data = MarketData.get(server);
        if (!data.available()) return 0;
        int count = 0;
        for (var merchant : data.merchants.values()) {
            if (merchant.city != null || !player.equals(merchant.proprietor)) continue;
            boolean needsAttention = false;
            for (var good : merchant.goods) {
                if ((good.ask > 0 && good.stock < good.quantity) || (good.bid > 0 && merchant.coins < good.bid)) {
                    needsAttention = true;
                    break;
                }
            }
            if (needsAttention) count++;
        }
        return count;
    }

    static int pending(ServerPlayer player) {
        if (!AuthAccess.permits(player) || player.hasDisconnected()) {
            return fail(player, "login");
        }
        var data = MarketData.get(player.server);
        if (!data.available()) {
            return fail(player, "unavailable");
        }
        var pending = pendingClaims(player.server, player.getUUID());
        if (pending.isEmpty()) {
            player.sendSystemMessage(text("pending_none"));
            return 1;
        }
        player.sendSystemMessage(text("pending_title", pending.size()).copy().withStyle(ChatFormatting.GOLD));
        int shown = 0;
        for (PendingClaim claim : pending) {
            if (++shown > 20) {
                player.sendSystemMessage(text("pending_more", pending.size() - 20));
                break;
            }
            var pos = claim.market().site.position();
            player.sendSystemMessage(text("pending_row", claim.market().name, claim.market().site.dimension().toString(),
                    pos.getX(), pos.getY(), pos.getZ(), claim.items(), Long.toString(claim.coins())));
        }
        player.sendSystemMessage(text("pending_hint").copy().withStyle(ChatFormatting.GRAY));
        return 1;
    }

    static int registerMarket(ServerPlayer player, String testName) {
        if (!ActionLimiter.allow(player)) {
            return fail(player, "rate_limited");
        }
        return MarketData.get(player.server).transaction(player, () -> registerMarketImpl(player, testName));
    }

    private static int registerMarketImpl(ServerPlayer player, String testName) {
        if (!canUse(player)) {
            return fail(player, "login");
        }
        var data = MarketData.get(player.server);
        if (!data.available()) {
            return fail(player, "unavailable");
        }
        Site site = lookingAtMarket(player);
        if (site == null || !nearby(player, site)) {
            return fail(player, "nearby");
        }
        if (data.markets.containsKey(site)) {
            return fail(player, "already_registered");
        }

        var city = NationsAccess.cityAt(player.serverLevel(), site.position());
        boolean standalone = !NationsAccess.installed();
        if (!standalone && city == null) {
            return fail(player, "needs_city");
        }
        if (standalone ? !player.hasPermissions(3)
                : !NationsAccess.permits(player, city.id(), EconomyPermission.ECONOMY_CREATE_MARKET)) {
            return fail(player, "permission");
        }
        String name = standalone ? testName == null ? site.position().toShortString() : testName.strip() : city.name();
        if (name.isEmpty() || name.length() > 48) {
            return fail(player, "name");
        }
        long fee = player.getServer().getGameRules().getInt(REGISTRATION_FEE);
        if (fee > 0) {
            if (!CoinBalances.debit(player, fee)) {
                return fail(player, "funds");
            }
            Ledger.record(player.server, "market_registration_fee", Ledger.player(player.getUUID()), Ledger.BURN, fee,
                    player.getStringUUID(), name);
        }
        Market market = new Market(site, standalone ? UUID.randomUUID() : city.id(),
                player.getUUID(), name, standalone);
        data.markets.put(site, market);
        data.setDirty();
        SELECTED.put(player.getUUID(), site);
        data.success(player, fee > 0 ? text("registered_fee", name, Long.toString(fee)) : text("registered", name));
        return 1;
    }

    static int closeMarket(ServerPlayer player) {
        return guarded(player, (data, market) -> manages(player, market, EconomyPermission.ECONOMY_MANAGE_MARKET)
                ? null : "permission", () -> closeMarketImpl(player));
    }

    private static int closeMarketImpl(ServerPlayer player) {
        var data = MarketData.get(player.server);
        Market market = selected(player, data);
        if (market == null) {
            return 0;
        }
        if (!manages(player, market, EconomyPermission.ECONOMY_MANAGE_MARKET)) {
            return fail(player, "permission");
        }
        if (!market.orders.isEmpty() || market.claims.values().stream().anyMatch(claim -> !claim.empty())) {
            return fail(player, "assets_pending");
        }
        var treasury = data.treasuries.get(EntityRef.city(market.city));
        if (treasury != null && treasury.coins > 0
                && data.markets.values().stream().noneMatch(other -> other != market && other.city.equals(market.city))) {
            return fail(player, "treasury_pending");
        }
        data.markets.remove(market.site);
        if (market.standalone) {
            data.treasuries.remove(EntityRef.city(market.city));
        }
        SELECTED.remove(player.getUUID());
        data.setDirty();
        data.success(player, text("closed"));
        return 1;
    }

    private static void open(ServerPlayer player, Site site, int page) {
        if (!canUse(player)) {
            fail(player, "login");
            return;
        }
        if (nearby(player, site)) {
            SELECTED.put(player.getUUID(), site);
            var data = MarketData.get(player.server);
            if (data.available() && data.markets.containsKey(site)
                    && net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.canSend(player, MarketPackets.State.TYPE)) {
                MarketPackets.open(player, site);
            } else {
                list(player, page, false);
            }
        }
    }

    static int list(ServerPlayer player, int page, boolean own) {
        var data = MarketData.get(player.server);
        Market market = selected(player, data);
        if (market == null) {
            return 0;
        }
        if (hasExpired(market, player.getServer())) {
            // Expiry changes ownership, so it is journaled like any other market operation.
            var current = data;
            current.transaction(player, () -> selected(player, current) == null ? 0 : 1);
            data = MarketData.get(player.server);
            market = data.markets.get(market.site);
            if (market == null) return fail(player, "unregistered");
        }
        var city = owningCity(player, market);
        String name = city == null ? market.name : city.name();
        player.sendSystemMessage(text(own ? "my_orders" : "title", name).copy().withStyle(ChatFormatting.GOLD));
        boolean open = active(market, city);
        player.sendSystemMessage(text("list_help").copy().withStyle(ChatFormatting.GRAY));
        if (!open) {
            player.sendSystemMessage(text("inactive"));
        }
        var orders = market.orders.values().stream().filter(order -> !own || order.owner.equals(player.getUUID())).toList();
        int pages = Math.max(1, (orders.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        int current = Math.min(page, pages);
        if (orders.isEmpty()) {
            player.sendSystemMessage(text("empty"));
        }
        for (int i = (current - 1) * PAGE_SIZE; i < Math.min(current * PAGE_SIZE, orders.size()); i++) {
            Order order = orders.get(i);
            MutableComponent line = row(order);
            long total = order.total(order.quantity);
            if (order.taxRate > 0) {
                line.append(" ").append(text("net", Long.toString(total - order.tax(order.quantity)), order.taxRate));
            }
            if (order.owner.equals(player.getUUID())) {
                line.append(" ").append(action("cancel_action", "/market cancel " + order.id, ClickEvent.Action.SUGGEST_COMMAND));
            } else if (open) {
                boolean sale = order.kind == Kind.SELL;
                line.append(" ").append(action(sale ? "buy_action" : "deliver_action",
                        "/market " + (sale ? "buy " : "deliver ") + order.id + " 1", ClickEvent.Action.SUGGEST_COMMAND));
            }
            player.sendSystemMessage(line);
        }
        String command = own ? "/market mine " : "/market list ";
        MutableComponent navigation = text("page", current, pages).copy();
        if (current > 1) {
            navigation.append(" ").append(action("previous", command + (current - 1), ClickEvent.Action.RUN_COMMAND));
        }
        if (current < pages) {
            navigation.append(" ").append(action("next", command + (current + 1), ClickEvent.Action.RUN_COMMAND));
        }
        navigation.append(" ").append(action(own ? "list_action" : "mine_action", own ? "/market list" : "/market mine",
                ClickEvent.Action.RUN_COMMAND));
        Claim claim = market.claims.get(player.getUUID());
        if (own) {
            long mine = market.orders.values().stream().filter(order -> order.owner.equals(player.getUUID())).count();
            navigation.append(" ").append(text("order_count", mine, player.getServer().getGameRules().getInt(ORDERS_PER_PLAYER)));
        }
        if (claim != null && !claim.empty()) {
            long items = claim.items.stream().mapToLong(ItemStack::getCount).sum();
            navigation.append(" ").append(text("pending", items, Long.toString(claim.coins)))
                    .append(" ").append(action("claim_action", "/market claim", ClickEvent.Action.RUN_COMMAND));
        }
        player.sendSystemMessage(navigation);
        int fee = player.getServer().getGameRules().getInt(LISTING_FEE);
        if (open && fee > 0) player.sendSystemMessage(text("fee_notice", Integer.toString(fee)).copy().withStyle(ChatFormatting.GRAY));
        if (open) player.sendSystemMessage(action("sell_action", "/market sell ", ClickEvent.Action.SUGGEST_COMMAND)
                .append(" ").append(action("order_action", "/market order ", ClickEvent.Action.SUGGEST_COMMAND)));
        return 1;
    }

    static MutableComponent row(Order order) {
        return text(order.kind == Kind.SELL ? "sell_row" : "buy_row",
                order.id, order.quantity, itemLabel(order.item), Long.toString(order.price)).copy();
    }

    /**
     * The item's name with its full tooltip on hover. A renamed item also shows its real item type,
     * so a renamed stick cannot pass for a diamond in chat.
     */
    static MutableComponent itemLabel(ItemStack stack) {
        ItemStack sample = stack.copyWithCount(1);
        Component base = Component.translatable(sample.getItem().getDescriptionId());
        MutableComponent label = sample.has(DataComponents.CUSTOM_NAME)
                ? text("item_renamed", sample.getHoverName(), base).copy()
                : sample.getHoverName().copy();
        return label.withStyle(style -> style.withColor(sample.getRarity().color())
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_ITEM, new HoverEvent.ItemStackInfo(sample))));
    }

    private static MutableComponent action(String label, String command, ClickEvent.Action type) {
        return text(label).copy().withStyle(style ->
                style.withColor(ChatFormatting.GOLD).withUnderlined(true).withClickEvent(new ClickEvent(type, command))
                        .withHoverEvent(new net.minecraft.network.chat.HoverEvent(net.minecraft.network.chat.HoverEvent.Action.SHOW_TEXT,
                                text(type == ClickEvent.Action.SUGGEST_COMMAND ? "suggest_help" : "action_help", command))));
    }

    static int post(ServerPlayer player, Kind kind, ItemStack item, int quantity, long price) {
        return guarded(player, (data, market) -> postProblem(player, data, market, kind, item, quantity, price),
                () -> postImpl(player, kind, item, quantity, price));
    }

    private static String postProblem(ServerPlayer player, MarketData data, Market market, Kind kind, ItemStack item,
                                      int quantity, long price) {
        if (!active(market, owningCity(player, market))) {
            return "inactive";
        }
        if (market.orders.size() >= MAX_ORDERS || data.nextOrder == Integer.MAX_VALUE) {
            return "full";
        }
        int limit = player.getServer().getGameRules().getInt(ORDERS_PER_PLAYER);
        if (market.orders.values().stream().filter(order -> order.owner.equals(player.getUUID())).count() >= limit) {
            return "player_limit";
        }
        if (quantity < 1 || quantity > MAX_QUANTITY || price < 1 || price > Long.MAX_VALUE / quantity
                || item.isEmpty() || Denomination.of(item) != null || (kind == Kind.SELL && quantity > item.getCount())) {
            return "offer_invalid";
        }
        if (kind == Kind.SELL && !hasClaimSpace(market, player.getUUID(), Math.ceilDiv(quantity, item.getMaxStackSize()))) {
            return "claim_storage";
        }
        long fee = player.getServer().getGameRules().getInt(LISTING_FEE);
        long required = (kind == Kind.BUY ? price * quantity : 0);
        if (fee > Long.MAX_VALUE - required || required + fee > CoinBalances.get(player)) {
            return "funds";
        }
        return null;
    }

    private static int postImpl(ServerPlayer player, Kind kind, ItemStack item, int quantity, long price) {
        var data = MarketData.get(player.server);
        Market market = selected(player, data);
        if (market == null) {
            return 0;
        }
        String problem = postProblem(player, data, market, kind, item, quantity, price);
        if (problem != null) {
            return failKey(player, problem);
        }
        var order = new Order(data.nextOrder, kind, player.getUUID(), item.copyWithCount(1),
                quantity, price, data.treasury(market.city).taxRate);
        order.created = System.currentTimeMillis();
        long fee = player.getServer().getGameRules().getInt(LISTING_FEE);
        if (fee > 0) {
            // Destroyed, not refunded: a money sink charged in the same transaction as the post.
            if (!CoinBalances.debit(player, fee)) {
                return fail(player, "funds");
            }
            Ledger.record(player.server, "listing_fee", Ledger.player(player.getUUID()), Ledger.BURN, fee,
                    player.getStringUUID(), marketId(market) + " order #" + order.id);
            data.success(player, text("fee_charged", Long.toString(fee)));
        }
        if (kind == Kind.BUY) {
            if (!CoinBalances.debit(player, order.total(quantity))) {
                return fail(player, "funds");
            }
            Ledger.record(player.server, "market_post", Ledger.player(player.getUUID()), Ledger.order(order.id),
                    order.total(quantity), player.getStringUUID(), marketId(market));
        } else {
            item.shrink(quantity);
            player.getInventory().setChanged();
        }
        market.orders.put(order.id, order);
        data.nextOrder++;
        data.setDirty();
        data.success(player, text("posted", order.id, Long.toString(order.total(quantity)),
                Long.toString(order.total(quantity) - order.tax(quantity))));
        return 1;
    }

    static int fulfill(ServerPlayer player, Kind kind, int id, int quantity) {
        return guarded(player, (data, market) -> fulfillProblem(player, data, market, kind, id, quantity),
                () -> fulfillImpl(player, kind, id, quantity));
    }

    private static String fulfillProblem(ServerPlayer player, MarketData data, Market market, Kind kind, int id, int quantity) {
        if (!active(market, owningCity(player, market))) {
            return "inactive";
        }
        Order order = market.orders.get(id);
        if (order == null || order.kind != kind || quantity < 1 || quantity > order.quantity) {
            return "order_missing";
        }
        if (order.owner.equals(player.getUUID())) {
            return "own_order";
        }
        long gross = order.total(quantity);
        long tax = order.tax(quantity);
        long net = gross - tax;
        var treasury = data.treasuries.get(EntityRef.city(market.city));
        long treasuryCoins = treasury == null ? 0 : treasury.coins;
        var sellerId = kind == Kind.SELL ? order.owner : player.getUUID();
        var buyerId = kind == Kind.SELL ? player.getUUID() : order.owner;
        Claim buyer = market.claims.get(buyerId);
        int extraStacks = buyer == null ? Math.ceilDiv(quantity, order.item.getMaxStackSize())
                : buyer.extraStacks(order.item, quantity);
        if (!hasClaimSpace(market, buyerId, extraStacks)) {
            return "claim_storage";
        }
        Claim seller = market.claims.get(sellerId);
        long pending = seller == null ? 0 : seller.coins;
        if (net > Long.MAX_VALUE - pending || tax > Long.MAX_VALUE - treasuryCoins) {
            return "capacity";
        }
        if (kind == Kind.SELL ? gross > CoinBalances.get(player) : countMatching(player.getInventory(), order.item) < quantity) {
            return kind == Kind.SELL ? "funds" : "items";
        }
        return null;
    }

    private static int fulfillImpl(ServerPlayer player, Kind kind, int id, int quantity) {
        var data = MarketData.get(player.server);
        Market market = selected(player, data);
        if (market == null) {
            return 0;
        }
        String problem = fulfillProblem(player, data, market, kind, id, quantity);
        if (problem != null && !problem.equals("funds") && !problem.equals("items")) {
            return failKey(player, problem);
        }
        Order order = market.orders.get(id);
        long gross = order.total(quantity);
        long tax = order.tax(quantity);
        long net = gross - tax;
        var treasury = data.treasury(market.city);
        var sellerId = kind == Kind.SELL ? order.owner : player.getUUID();
        var buyerId = kind == Kind.SELL ? player.getUUID() : order.owner;

        if (kind == Kind.SELL) {
            if (!CoinBalances.debit(player, gross)) {
                return fail(player, "funds");
            }
        } else if (!removeItems(player.getInventory(), order.item, quantity)) {
            return fail(player, "items");
        }

        market.claim(buyerId).addItems(order.item, quantity);
        if (net > 0) {
            market.claim(sellerId).coins += net;
        }
        treasury.coins += tax;
        String payer = kind == Kind.SELL ? Ledger.player(player.getUUID()) : Ledger.order(order.id);
        Ledger.record(player.server, "market_fill", payer, Ledger.claim(marketId(market), sellerId), net,
                player.getStringUUID(), "order #" + order.id);
        Ledger.record(player.server, "market_tax", payer, Ledger.treasury("city", market.city), tax,
                player.getStringUUID(), "order #" + order.id);
        order.taxRemainder = (int) ((gross % 100 * order.taxRate + order.taxRemainder) % 100);
        order.quantity -= quantity;
        if (order.quantity == 0) {
            market.orders.remove(id);
        }
        data.setDirty();
        data.notice(order.owner, text(kind == Kind.SELL ? "sold_notice" : "bought_notice", order.id, quantity,
                itemLabel(order.item), market.name, Long.toString(kind == Kind.SELL ? net : gross)));
        data.success(player, text("filled", quantity, itemLabel(order.item), Long.toString(gross),
                Long.toString(net)).copy().append(" ").append(action("claim_action", "/market claim", ClickEvent.Action.RUN_COMMAND)));
        return 1;
    }

    private static boolean hasClaimSpace(Market market, UUID player, int extraStacks) {
        if (extraStacks == 0) {
            return true;
        }
        Claim pending = market.claims.get(player);
        int used = pending == null ? 0 : pending.items.size();
        for (Order order : market.orders.values()) {
            // Reserve enough space to return every unsold stack if the owner cancels the listing.
            if (order.kind == Kind.SELL && order.owner.equals(player)) {
                used += Math.ceilDiv(order.quantity, order.item.getMaxStackSize());
            }
        }
        return extraStacks <= MAX_CLAIM_STACKS - used;
    }

    private static long countMatching(Inventory inventory, ItemStack template) {
        long available = 0;
        for (ItemStack stack : inventory.items) {
            if (ItemStack.isSameItemSameComponents(stack, template)) {
                available += stack.getCount();
            }
        }
        return available;
    }

    private static boolean removeItems(Inventory inventory, ItemStack template, int quantity) {
        if (countMatching(inventory, template) < quantity) {
            return false;
        }
        for (int slot = 0; slot < inventory.items.size() && quantity > 0; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (ItemStack.isSameItemSameComponents(stack, template)) {
                int removed = Math.min(quantity, stack.getCount());
                inventory.removeItem(slot, removed);
                quantity -= removed;
            }
        }
        inventory.setChanged();
        return true;
    }

    static int cancel(ServerPlayer player, int id) {
        return guarded(player, (data, market) -> {
            Order order = market.orders.get(id);
            return order == null || !order.owner.equals(player.getUUID()) ? "order_missing" : null;
        }, () -> cancelImpl(player, id));
    }

    private static int cancelImpl(ServerPlayer player, int id) {
        var data = MarketData.get(player.server);
        Market market = selected(player, data);
        if (market == null) {
            return 0;
        }
        Order order = market.orders.get(id);
        if (order == null || !order.owner.equals(player.getUUID())) {
            return fail(player, "order_missing");
        }
        Claim claim = market.claim(player.getUUID());
        if (order.kind == Kind.SELL) {
            claim.addItems(order.item, order.quantity);
        } else {
            long refund = order.total(order.quantity);
            if (refund > Long.MAX_VALUE - claim.coins) {
                return fail(player, "capacity");
            }
            claim.coins += refund;
            Ledger.record(player.server, "market_cancel", Ledger.order(order.id), Ledger.claim(marketId(market), order.owner),
                    refund, player.getStringUUID(), "order #" + order.id);
        }
        market.orders.remove(id);
        data.setDirty();
        data.success(player, text("cancelled").copy().append(" ")
                .append(action("claim_action", "/market claim", ClickEvent.Action.RUN_COMMAND)));
        return 1;
    }

    static int remove(ServerPlayer player, int id) {
        return guarded(player, (data, market) -> !manages(player, market, EconomyPermission.ECONOMY_MANAGE_MARKET) ? "permission"
                : market.orders.containsKey(id) ? null : "order_missing", () -> removeImpl(player, id));
    }

    /** Moderation: the order's assets always go to its owner's claim, never to the moderator. */
    private static int removeImpl(ServerPlayer player, int id) {
        var data = MarketData.get(player.server);
        Market market = selected(player, data);
        if (market == null) {
            return 0;
        }
        if (!manages(player, market, EconomyPermission.ECONOMY_MANAGE_MARKET)) {
            return fail(player, "permission");
        }
        Order order = market.orders.get(id);
        if (order == null) {
            return fail(player, "order_missing");
        }
        if (!returnToClaim(player.server, market, order, "market_removal", player.getStringUUID())) {
            return fail(player, "capacity");
        }
        market.orders.remove(id);
        data.setDirty();
        if (!order.owner.equals(player.getUUID())) {
            data.notice(order.owner, text("removed_notice", order.id, itemLabel(order.item), market.name));
        }
        data.success(player, text("removed", order.id));
        return 1;
    }

    static int claim(ServerPlayer player) {
        return guarded(player, (data, market) -> {
            Claim claim = market.claims.get(player.getUUID());
            return claim == null || claim.empty() ? "nothing_to_claim" : null;
        }, () -> claimImpl(player));
    }

    private static int claimImpl(ServerPlayer player) {
        var data = MarketData.get(player.server);
        Market market = selected(player, data);
        if (market == null) {
            return 0;
        }
        Claim claim = market.claims.get(player.getUUID());
        if (claim == null || claim.empty()) {
            return fail(player, "nothing_to_claim");
        }

        InventoryPlan plan = new InventoryPlan(player.getInventory());
        var remaining = new ArrayList<ItemStack>();
        long receivedItems = 0;
        for (ItemStack item : claim.items) {
            ItemStack left = plan.add(item);
            receivedItems += item.getCount() - left.getCount();
            if (!left.isEmpty()) {
                remaining.add(left);
            }
        }
        long coins = Math.min(claim.coins, Long.MAX_VALUE - CoinBalances.get(player));
        if (receivedItems == 0 && coins == 0) {
            return fail(player, "claim_full");
        }
        if (coins > 0 && !CoinBalances.credit(player, coins)) {
            return fail(player, "claim_full");
        }
        plan.apply();
        claim.coins -= coins;
        Ledger.record(player.server, "market_claim", Ledger.claim(marketId(market), player.getUUID()),
                Ledger.player(player.getUUID()), coins, player.getStringUUID(), "");
        claim.items.clear();
        claim.items.addAll(remaining);
        if (claim.empty()) {
            market.claims.remove(player.getUUID());
        }
        data.setDirty();
        data.success(player, text("claimed", receivedItems, Long.toString(coins)));
        return 1;
    }

    static int treasury(ServerPlayer player, Integer rate, long withdraw) {
        if (rate == null && withdraw == 0) {
            return treasuryImpl(player, null, 0);
        }
        return guarded(player, (data, market) -> {
            EconomyPermission permission = rate != null ? EconomyPermission.ECONOMY_SET_TAX : EconomyPermission.ECONOMY_WITHDRAW_TREASURY;
            if (!manages(player, market, permission) || !manages(player, market, EconomyPermission.ECONOMY_VIEW_TREASURY)
                    || (rate != null && !active(market, owningCity(player, market)))) {
                return "permission";
            }
            var treasury = data.treasuries.get(EntityRef.city(market.city));
            return withdraw > (treasury == null ? 0 : treasury.coins) ? "funds" : null;
        }, () -> treasuryImpl(player, rate, withdraw));
    }

    private static int treasuryImpl(ServerPlayer player, Integer rate, long withdraw) {
        var data = MarketData.get(player.server);
        Market market = selected(player, data);
        if (market == null) {
            return 0;
        }
        var city = owningCity(player, market);
        EconomyPermission permission = rate != null ? EconomyPermission.ECONOMY_SET_TAX
                : withdraw > 0 ? EconomyPermission.ECONOMY_WITHDRAW_TREASURY : EconomyPermission.ECONOMY_VIEW_TREASURY;
        if (!manages(player, market, permission) || !manages(player, market, EconomyPermission.ECONOMY_VIEW_TREASURY)
                || (rate != null && !active(market, city))) {
            return fail(player, "permission");
        }
        Treasury treasury = data.treasury(market.city);
        if (rate != null) {
            treasury.taxRate = rate;
            data.setDirty();
        }
        if (withdraw > 0) {
            if (withdraw > treasury.coins) {
                return fail(player, "funds");
            }
            if (!CoinBalances.credit(player, withdraw)) {
                return fail(player, "capacity");
            }
            treasury.coins -= withdraw;
            Ledger.record(player.server, "treasury_withdraw", Ledger.treasury("city", market.city),
                    Ledger.player(player.getUUID()), withdraw, player.getStringUUID(), "market command");
            data.setDirty();
        }
        data.success(player, text("treasury", Long.toString(treasury.coins), treasury.taxRate));
        return 1;
    }

    /** Live snapshot of economy balances across loaded wallets, treasuries, escrows and markets. */
    public record Summary(long onlineWallets, int onlinePlayers, long cityTreasuries, int cityCount,
                          long kingdomTreasuries, int kingdomCount, long npcEscrows, int npcCount,
                          long marketOrders, long marketClaims, long pendingPenalties, int marketCount,
                          int charterCount) { }

    public static Summary economySummary(MinecraftServer server) {
        MarketData data = MarketData.get(server);
        if (!data.available()) return null;
        long onlineWallets = 0;
        var players = server.getPlayerList().getPlayers();
        for (ServerPlayer player : players) {
            onlineWallets = addSaturated(onlineWallets, CoinBalances.get(player));
        }
        long cityTreasuries = 0;
        int cityCount = 0;
        long kingdomTreasuries = 0;
        int kingdomCount = 0;
        for (var entry : data.treasuries.entrySet()) {
            if (entry.getKey().scope() == EntityRef.Scope.CITY) {
                cityCount++;
                cityTreasuries = addSaturated(cityTreasuries, entry.getValue().coins);
            } else if (entry.getKey().scope() == EntityRef.Scope.KINGDOM) {
                kingdomCount++;
                kingdomTreasuries = addSaturated(kingdomTreasuries, entry.getValue().coins);
            }
        }
        long npcEscrows = 0;
        for (var merchant : data.merchants.values()) {
            npcEscrows = addSaturated(npcEscrows, merchant.coins);
        }
        long marketOrders = 0;
        long marketClaims = 0;
        for (var market : data.markets.values()) {
            for (var order : market.orders.values()) {
                if (order.kind == Kind.BUY) marketOrders = addSaturated(marketOrders, order.total(order.quantity));
            }
            for (var claim : market.claims.values()) {
                marketClaims = addSaturated(marketClaims, claim.coins);
            }
        }
        long pendingPenalties = 0;
        for (var penalty : data.penalties.values()) {
            pendingPenalties = addSaturated(pendingPenalties, penalty.amount());
        }
        return new Summary(onlineWallets, players.size(), cityTreasuries, cityCount, kingdomTreasuries, kingdomCount,
                npcEscrows, data.merchants.size(), marketOrders, marketClaims, pendingPenalties,
                data.markets.size(), data.charters.size());
    }

    /** A treasury record whose Nations city or kingdom no longer exists. */
    public record OrphanTreasury(EntityRef ref, long coins, int taxRate) { }

    /** Treasuries confirmed missing by Nations and not backing any active market. Read-only. */
    public static java.util.List<OrphanTreasury> orphanTreasuries(MinecraftServer server) {
        MarketData data = MarketData.get(server);
        if (!data.available()) return null;
        if (!NationsAccess.installed()) return java.util.List.of();
        var api = NationsApi.get(server);
        var result = new ArrayList<OrphanTreasury>();
        for (var entry : data.treasuries.entrySet()) {
            EntityRef ref = entry.getKey();
            if (hasActiveMarket(data, ref)) continue;
            if (api.resolve(ref).status() == ApiResult.Status.MISSING) {
                result.add(new OrphanTreasury(ref, entry.getValue().coins, entry.getValue().taxRate));
            }
        }
        result.sort(java.util.Comparator.comparing((OrphanTreasury o) -> o.ref().scope().name())
                .thenComparing(o -> o.ref().id().toString()));
        return java.util.List.copyOf(result);
    }

    public record SweepResult(String status, long burned) { }

    /** Burn and remove one orphaned treasury record. Never touches active or unresolved entities. */
    public static SweepResult sweepOrphanTreasury(MinecraftServer server, EntityRef ref, String actor) {
        MarketData data = MarketData.get(server);
        if (!data.available() || !NationsAccess.installed()) return new SweepResult("unavailable", 0);
        if (ref == null || (ref.scope() != EntityRef.Scope.CITY && ref.scope() != EntityRef.Scope.KINGDOM)) {
            return new SweepResult("invalid", 0);
        }
        if (!data.treasuries.containsKey(ref)) return new SweepResult("missing", 0);
        if (hasActiveMarket(data, ref)) return new SweepResult("active", 0);
        var resolved = NationsApi.get(server).resolve(ref);
        if (resolved.valid()) return new SweepResult("active", 0);
        if (resolved.status() != ApiResult.Status.MISSING) return new SweepResult("unavailable", 0);
        long[] burned = {0};
        String[] failure = {null};
        int committed = data.serverTransaction(server, () -> {
            Treasury treasury = data.treasuries.get(ref);
            if (treasury == null) {
                failure[0] = "missing";
                return 0;
            }
            if (hasActiveMarket(data, ref) || NationsApi.get(server).resolve(ref).status() != ApiResult.Status.MISSING) {
                failure[0] = "active";
                return 0;
            }
            long coins = treasury.coins;
            if (coins > 0) {
                String scope = ref.scope() == EntityRef.Scope.CITY ? "city" : "kingdom";
                Ledger.record(server, "orphan_treasury_sweep", Ledger.treasury(scope, ref.id()), Ledger.BURN,
                        coins, actor == null ? "" : actor, "");
            }
            data.treasuries.remove(ref);
            data.setDirty();
            burned[0] = coins;
            return 1;
        });
        if (failure[0] != null) return new SweepResult(failure[0], 0);
        return committed > 0 ? new SweepResult("ok", burned[0]) : new SweepResult("save_failed", 0);
    }

    private static boolean hasActiveMarket(MarketData data, EntityRef ref) {
        return ref.scope() == EntityRef.Scope.CITY
                && data.markets.values().stream().anyMatch(market -> market.city.equals(ref.id()));
    }

    private static long addSaturated(long a, long b) {
        return b > Long.MAX_VALUE - a ? Long.MAX_VALUE : a + b;
    }
}
