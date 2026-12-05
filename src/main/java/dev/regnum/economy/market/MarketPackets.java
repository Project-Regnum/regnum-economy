package dev.regnum.economy.market;

import dev.regnum.economy.RegnumEconomy;
import dev.regnum.economy.money.CoinBalances;
import dev.sakhno.regnum.nations.api.v1.EconomyPermission;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static dev.regnum.economy.market.MarketData.*;

/**
 * The market screen. The server owns the session (bound to one market site), a revision that
 * every change bumps, and request IDs that make retries idempotent. Each action reruns the same
 * {@link Markets} operation as the commands, pinned to the session's market, so distance, claim,
 * permissions, rate limits and the journal apply unchanged. Client values are requests only:
 * orders are matched by ID, kind and exact price, and posted items are read from the server's own
 * inventory slot.
 */
public final class MarketPackets {
    public static final int REFRESH = 0, BUY = 1, DELIVER = 2, SELL = 3, ORDER = 4, CANCEL = 5, CLAIM = 6, REMOVE = 7, CLOSE = 8;
    public static final int FILTER_ALL = 0, FILTER_MINE = 1, FILTER_SALES = 2, FILTER_ORDERS = 3;
    public static final int SEARCH_LIMIT = 48, SEARCH_ITEMS = 2048;
    public static final int PAGE_SIZE = 5;
    private static final UUID NONE = new UUID(0, 0);
    private static final long SESSION_NANOS = TimeUnit.MINUTES.toNanos(5);
    private static final Map<UUID, Session> SESSIONS = new HashMap<>();

    private static final class Session {
        final ServerPlayer player;
        final Site site;
        final UUID screen = UUID.randomUUID();
        final UUID token = UUID.randomUUID();
        String query = "";
        Set<Integer> matching = Set.of();
        long revision;
        long lastRequest;
        Component lastResult = Component.empty();
        long accessed = System.nanoTime();

        Session(ServerPlayer player, Site site) {
            this.player = player;
            this.site = site;
        }

        boolean matches(ServerPlayer actor, Request request) {
            return player == actor && screen.equals(request.screen()) && token.equals(request.session());
        }
    }

    private MarketPackets() {
    }

    static void register() {
        PayloadTypeRegistry.playC2S().register(Request.TYPE, Request.CODEC);
        PayloadTypeRegistry.playS2C().register(State.TYPE, State.CODEC);
        PayloadTypeRegistry.playS2C().register(Parties.TYPE, Parties.CODEC);
        PayloadTypeRegistry.playC2S().register(Search.TYPE, Search.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(Search.TYPE, (payload, context) ->
                context.server().execute(() -> handle(context.player(), new Request(payload.screen(), payload.request(),
                        payload.session(), 0, REFRESH, 1, payload.filter(), 0, 0, 0, 0, 0), payload)));
        ServerPlayNetworking.registerGlobalReceiver(Request.TYPE, (payload, context) ->
                context.server().execute(() -> handle(context.player(), payload)));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> SESSIONS.remove(handler.player.getUUID()));
        ServerLifecycleEvents.SERVER_STOPPED.register(server ->
                SESSIONS.values().removeIf(session -> session.player.getServer() == server));
    }

    /** Open (or replace) the screen for a market the player just right-clicked. */
    static State open(ServerPlayer player, Site site) {
        var session = new Session(player, site);
        SESSIONS.put(player.getUUID(), session);
        return send(player, state(player, session, 0, 1, FILTER_ALL, Component.empty()));
    }

    /** Handle one request and return the state sent back (null when nothing is sent). */
    static State handle(ServerPlayer player, Request request) {
        return handle(player, request, null);
    }

    private static State handle(ServerPlayer player, Request request, Search search) {
        if (request.request() < 1) return null;
        Session session = SESSIONS.get(player.getUUID());
        if (request.action() == CLOSE) {
            if (session != null && session.matches(player, request)) SESSIONS.remove(player.getUUID());
            return null;
        }
        if (session == null || !session.matches(player, request) || System.nanoTime() - session.accessed > SESSION_NANOS) {
            return send(player, closed(request.screen(), request.request(), Markets.text("screen_expired")));
        }
        if (request.request() <= session.lastRequest) {
            // A retry of an answered request: report the same result, never repeat the action.
            return send(player, state(player, session, request.request(), request.page(), request.filter(),
                    request.request() == session.lastRequest ? session.lastResult : Markets.text("stale")));
        }
        session.lastRequest = request.request();
        session.accessed = System.nanoTime();
        if (search != null) {
            session.query = search.query().strip().toLowerCase(Locale.ROOT);
            session.matching = session.query.isEmpty() ? Set.of() : Set.copyOf(search.itemIds());
        }
        Component result = Component.empty();
        if (request.action() != REFRESH) {
            if (request.revision() != session.revision || session.revision == Long.MAX_VALUE) {
                result = Markets.text("stale");
            } else {
                session.revision++;
                result = perform(player, session, request);
            }
        }
        session.lastResult = result;
        return send(player, state(player, session, request.request(), request.page(), request.filter(), result));
    }

    private static Component perform(ServerPlayer player, Session session, Request request) {
        List<Component> messages = new ArrayList<>();
        Markets.atSite(session.site, messages::add, () -> switch (request.action()) {
            case BUY, DELIVER -> {
                Kind kind = request.action() == BUY ? Kind.SELL : Kind.BUY;
                Market market = MarketData.get(player.server).markets.get(session.site);
                Order order = market == null ? null : market.orders.get(request.a());
                // The terms the player saw must still be the order's terms.
                if (order == null || order.kind != kind || order.price != request.c()
                        || request.d() > 0 && request.d() - 1 != order.taxRemainder) {
                    messages.add(Markets.text("stale"));
                    yield 0;
                }
                yield Markets.fulfill(player, kind, request.a(), request.b());
            }
            case SELL, ORDER -> {
                var inventory = player.getInventory();
                if (request.a() < 0 || request.a() >= inventory.items.size()) {
                    messages.add(Markets.text("offer_invalid"));
                    yield 0;
                }
                ItemStack stack = inventory.getItem(request.a());
                // Reject a desynchronized view: the slot must still hold the item type and count the player saw.
                if (stack.isEmpty() || BuiltInRegistries.ITEM.getId(stack.getItem()) != request.d()
                        || stack.getCount() != request.e()) {
                    messages.add(Markets.text("stale"));
                    yield 0;
                }
                yield request.action() == SELL
                        ? Markets.post(player, Kind.SELL, stack, request.b(), request.c())
                        : Markets.post(player, Kind.BUY, stack.copyWithCount(1), request.b(), request.c());
            }
            case CANCEL -> Markets.cancel(player, request.a());
            case CLAIM -> Markets.claim(player);
            case REMOVE -> Markets.remove(player, request.a());
            default -> {
                messages.add(Markets.text("offer_invalid"));
                yield 0;
            }
        });
        var result = Component.empty();
        for (int i = 0; i < messages.size(); i++) {
            if (i > 0) result.append(" ");
            result.append(messages.get(i));
        }
        return result;
    }

    /** One bounded page of the session's market, as the player is currently allowed to see it. */
    static State state(ServerPlayer player, Session session, long request, int page, int filter, Component result) {
        var data = MarketData.get(player.server);
        if (!Markets.canUse(player)) return closed(session.screen, request, Markets.text("login"));
        if (!data.available()) return closed(session.screen, request, Markets.text("unavailable"));
        Market market = data.markets.get(session.site);
        if (market == null) return closed(session.screen, request, Markets.text("unregistered"));
        if (!Markets.nearby(player, session.site)) return closed(session.screen, request, Markets.text("nearby"));
        if (Markets.hasExpired(market, player.server)) {
            // Expiry changes ownership, so it runs in a journaled transaction like any other change.
            var current = data;
            Markets.atSite(session.site, ignored -> { }, () -> current.transaction(player, () -> Markets.resolve(player, current)));
            data = MarketData.get(player.server);
            market = data.markets.get(session.site);
            if (market == null) return closed(session.screen, request, Markets.text("unregistered"));
        }
        UUID self = player.getUUID();
        int section = Math.clamp(filter, FILTER_ALL, FILTER_ORDERS);
        var orders = market.orders.values().stream().filter(order -> switch (section) {
                    case FILTER_MINE -> order.owner.equals(self);
                    case FILTER_SALES -> order.kind == Kind.SELL;
                    case FILTER_ORDERS -> order.kind == Kind.BUY;
                    default -> true;
                }).filter(order -> session.query.isEmpty() || matches(player, order, session))
                .sorted(Comparator.comparingInt(order -> order.id)).toList();
        int pages = Math.max(1, Math.ceilDiv(orders.size(), PAGE_SIZE));
        int current = Math.clamp(page, 1, pages);
        List<Row> rows = new ArrayList<>();
        for (int i = (current - 1) * PAGE_SIZE; i < Math.min(current * PAGE_SIZE, orders.size()); i++) {
            Order order = orders.get(i);
            rows.add(new Row(order.id, order.kind == Kind.SELL, order.owner.equals(self), order.item.copy(), order.quantity,
                    order.price, order.taxRate));
        }
        Claim claim = market.claims.get(self);
        var city = Markets.owningCity(player, market);
        String name = city == null ? market.name : city.name();
        var treasury = data.treasuries.get(dev.sakhno.regnum.nations.api.v1.EntityRef.city(market.city));
        int own = (int) market.orders.values().stream().filter(order -> order.owner.equals(self)).count();
        return new State(session.screen, request, session.token, session.revision, result,
                name.length() > 64 ? name.substring(0, 64) : name, Markets.active(market, city),
                Markets.manages(player, market, EconomyPermission.ECONOMY_MANAGE_MARKET), CoinBalances.get(player),
                player.server.getGameRules().getInt(Markets.LISTING_FEE), treasury == null ? 0 : treasury.taxRate,
                current, pages, section, rows,
                claim == null ? 0 : claim.items.stream().mapToLong(ItemStack::getCount).sum(), claim == null ? 0 : claim.coins,
                own, player.server.getGameRules().getInt(Markets.ORDERS_PER_PLAYER));
    }

    private static State closed(UUID screen, long request, Component result) {
        return new State(screen, request, NONE, -1, result, "", false, false, -1, 0, 0, 1, 1, FILTER_ALL, List.of(), 0, 0, 0, 0);
    }

    private static boolean matches(ServerPlayer player, Order order, Session session) {
        return session.matching.contains(BuiltInRegistries.ITEM.getId(order.item.getItem()))
                || order.item.getHoverName().getString().toLowerCase(Locale.ROOT).contains(session.query)
                || profileName(player, order.owner).toLowerCase(Locale.ROOT).contains(session.query)
                || BuiltInRegistries.ITEM.getKey(order.item.getItem()).getPath().contains(session.query);
    }

    private static String profileName(ServerPlayer viewer, UUID id) {
        var online = viewer.server.getPlayerList().getPlayer(id);
        if (online != null) return online.getGameProfile().getName();
        var cache = viewer.server.getProfileCache();
        return cache == null ? "" : cache.get(id).map(profile -> profile.getName()).orElse("");
    }

    private static State send(ServerPlayer player, State state) {
        if (player.hasDisconnected() || !ServerPlayNetworking.canSend(player, State.TYPE)) return state;
        ServerPlayNetworking.send(player, state);
        if (!state.open() || !ServerPlayNetworking.canSend(player, Parties.TYPE)) return state;
        Session session = SESSIONS.get(player.getUUID());
        if (session == null || !session.screen.equals(state.screen()) || !session.token.equals(state.session())) return state;
        Market market = MarketData.get(player.server).markets.get(session.site);
        if (market == null) return state;
        List<Party> parties = new ArrayList<>();
        for (Row row : state.rows()) {
            Order order = market.orders.get(row.id());
            if (order == null) continue;
            String name = profileName(player, order.owner);
            parties.add(new Party(row.id(), order.owner, name.substring(0, Math.min(64, name.length())), order.taxRemainder));
        }
        ServerPlayNetworking.send(player, new Parties(state.screen(), state.session(), state.request(), state.revision(), parties));
        return state;
    }

    /** Optional read-only query. Existing market operations and their v1 request encoding are unchanged. */
    public record Search(UUID screen, UUID session, long request, int filter, String query, List<Integer> itemIds)
            implements CustomPacketPayload {
        public static final Type<Search> TYPE = new Type<>(RegnumEconomy.id("market_search_v1"));
        private static final StreamCodec<RegistryFriendlyByteBuf, Search> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.screen); buf.writeUUID(value.session); buf.writeVarLong(value.request);
            buf.writeVarInt(value.filter); buf.writeUtf(value.query, SEARCH_LIMIT);
            buf.writeCollection(value.itemIds, FriendlyByteBuf::writeVarInt);
        }, buf -> new Search(buf.readUUID(), buf.readUUID(), buf.readVarLong(), buf.readVarInt(), buf.readUtf(SEARCH_LIMIT),
                buf.readCollection(FriendlyByteBuf.limitValue(ArrayList::new, SEARCH_ITEMS), FriendlyByteBuf::readVarInt)));
        @Override public Type<Search> type() { return TYPE; }
    }

    public record Party(int order, UUID player, String name, int taxRemainder) { }

    /** Presentation metadata for exactly one authorized market page. */
    public record Parties(UUID screen, UUID session, long request, long revision, List<Party> entries)
            implements CustomPacketPayload {
        public static final Type<Parties> TYPE = new Type<>(RegnumEconomy.id("market_parties_v1"));
        private static final StreamCodec<RegistryFriendlyByteBuf, Parties> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.screen); buf.writeUUID(value.session); buf.writeVarLong(value.request); buf.writeVarLong(value.revision);
            buf.writeCollection(value.entries, (out, party) -> {
                out.writeVarInt(party.order); out.writeUUID(party.player); out.writeUtf(party.name, 64); out.writeVarInt(party.taxRemainder);
            });
        }, buf -> new Parties(buf.readUUID(), buf.readUUID(), buf.readVarLong(), buf.readVarLong(),
                buf.readCollection(FriendlyByteBuf.limitValue(ArrayList::new, PAGE_SIZE),
                        in -> new Party(in.readVarInt(), in.readUUID(), in.readUtf(64), in.readVarInt()))));
        @Override public Type<Parties> type() { return TYPE; }
    }

    /**
     * a, b, c, d, e: order ID, quantity and expected price for BUY/DELIVER; inventory slot, quantity,
     * price per item, expected item ID and expected count for SELL/ORDER; order ID for CANCEL/REMOVE.
     */
    public record Request(UUID screen, long request, UUID session, long revision, int action, int page, int filter,
                          int a, int b, long c, int d, int e) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(RegnumEconomy.id("market_request_v1"));
        static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.screen); buf.writeVarLong(value.request); buf.writeUUID(value.session);
            buf.writeVarLong(value.revision); buf.writeVarInt(value.action); buf.writeVarInt(value.page);
            buf.writeVarInt(value.filter); buf.writeVarInt(value.a); buf.writeVarInt(value.b); buf.writeVarLong(value.c);
            buf.writeVarInt(value.d); buf.writeVarInt(value.e);
        }, buf -> new Request(buf.readUUID(), buf.readVarLong(), buf.readUUID(), buf.readVarLong(), buf.readVarInt(),
                buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarLong(), buf.readVarInt(),
                buf.readVarInt()));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Row(int id, boolean sell, boolean own, ItemStack item, int quantity, long price, int taxRate) {
        static final StreamCodec<RegistryFriendlyByteBuf, Row> CODEC = StreamCodec.of((buf, row) -> {
            buf.writeVarInt(row.id); buf.writeBoolean(row.sell); buf.writeBoolean(row.own);
            ItemStack.STREAM_CODEC.encode(buf, row.item); buf.writeVarInt(row.quantity); buf.writeVarLong(row.price);
            buf.writeVarInt(row.taxRate);
        }, buf -> new Row(buf.readVarInt(), buf.readBoolean(), buf.readBoolean(), ItemStack.STREAM_CODEC.decode(buf),
                buf.readVarInt(), buf.readVarLong(), buf.readVarInt()));
    }

    public record State(UUID screen, long request, UUID session, long revision, Component result, String name,
                        boolean active, boolean moderator, long wallet, long fee, int tax, int page, int pages, int filter,
                        List<Row> rows, long claimItems, long claimCoins, int own, int limit) implements CustomPacketPayload {
        public static final Type<State> TYPE = new Type<>(RegnumEconomy.id("market_state_v1"));
        static final StreamCodec<RegistryFriendlyByteBuf, State> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.screen); buf.writeVarLong(value.request); buf.writeUUID(value.session);
            buf.writeVarLong(value.revision); ComponentSerialization.STREAM_CODEC.encode(buf, value.result);
            buf.writeUtf(value.name, 64); buf.writeBoolean(value.active); buf.writeBoolean(value.moderator);
            buf.writeVarLong(value.wallet); buf.writeVarLong(value.fee); buf.writeVarInt(value.tax);
            buf.writeVarInt(value.page); buf.writeVarInt(value.pages); buf.writeVarInt(value.filter);
            buf.writeCollection(value.rows, (b, row) -> Row.CODEC.encode((RegistryFriendlyByteBuf) b, row));
            buf.writeVarLong(value.claimItems); buf.writeVarLong(value.claimCoins);
            buf.writeVarInt(value.own); buf.writeVarInt(value.limit);
        }, buf -> new State(buf.readUUID(), buf.readVarLong(), buf.readUUID(), buf.readVarLong(),
                ComponentSerialization.STREAM_CODEC.decode(buf), buf.readUtf(64), buf.readBoolean(), buf.readBoolean(),
                buf.readVarLong(), buf.readVarLong(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(),
                buf.readCollection(net.minecraft.network.FriendlyByteBuf.limitValue(ArrayList::new, PAGE_SIZE),
                        b -> Row.CODEC.decode((RegistryFriendlyByteBuf) b)),
                buf.readVarLong(), buf.readVarLong(), buf.readVarInt(), buf.readVarInt()));

        @Override public Type<State> type() { return TYPE; }

        public boolean open() { return !session.equals(NONE); }
    }
}
