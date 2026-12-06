package dev.regnum.economy.market;

import dev.regnum.economy.RegnumEconomy;
import dev.regnum.economy.integration.AuthAccess;
import dev.regnum.economy.integration.NationsAccess;
import dev.regnum.economy.money.WalletPersistence;
import dev.regnum.economy.npc.NpcPresetActions;
import dev.regnum.economy.npc.NpcPresets;
import dev.sakhno.regnum.nations.api.v1.ApiResult;
import dev.sakhno.regnum.nations.api.v1.EconomyPermission;
import dev.sakhno.regnum.nations.api.v1.EntityRef;
import dev.sakhno.regnum.nations.api.v1.NationsApi;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Versioned session-and-revision packets for the city NPC charter screen, mirroring {@link TreasuryPackets}.
 */
public final class NpcCharterPackets {
    public static final int OPEN = 0, BUY = 1, PLACE = 2, RELEASE = 3, CLOSE = 4;
    private static final int MAX_ENTRIES = 64;
    private static final UUID NONE = new UUID(0, 0);
    private static final Map<UUID, Session> SESSIONS = new HashMap<>();

    private static final class Session {
        final ServerPlayer player;
        final UUID screen;
        final UUID token = UUID.randomUUID();
        final EntityRef entity;
        long revision;
        long lastRequest;
        long accessed = System.nanoTime();
        String lastResult = "ready";

        Session(ServerPlayer player, Request request) {
            this.player = player;
            this.screen = request.screen();
            this.entity = request.entity();
            this.lastRequest = request.request();
        }

        boolean matches(ServerPlayer actor, Request request) {
            return player == actor && screen.equals(request.screen()) && token.equals(request.session())
                    && entity.equals(request.entity());
        }
    }

    private NpcCharterPackets() { }

    static void register() {
        PayloadTypeRegistry.playC2S().register(Request.TYPE, Request.CODEC);
        PayloadTypeRegistry.playS2C().register(State.TYPE, State.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(Request.TYPE, (payload, context) ->
                context.server().execute(() -> handle(context.player(), payload)));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> SESSIONS.remove(handler.player.getUUID()));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> SESSIONS.values().removeIf(session -> session.player.getServer() == server));
    }

    /** Political events invalidate open charter sessions so stale permissions cannot act. */
    public static void invalidate(MinecraftServer server) {
        for (Iterator<Session> iterator = SESSIONS.values().iterator(); iterator.hasNext();) {
            Session session = iterator.next();
            if (session.player.getServer() != server) continue;
            iterator.remove();
            send(session.player, closed(session.screen, 0, "stale_context"));
        }
    }

    private static void handle(ServerPlayer player, Request request) {
        if (request.request() < 1) return;
        Session session = SESSIONS.get(player.getUUID());
        if (request.action() == CLOSE) {
            if (session != null && session.matches(player, request)) SESSIONS.remove(player.getUUID());
            return;
        }
        if (request.entity().scope() != EntityRef.Scope.CITY) {
            reject(player, request, "invalid");
            return;
        }
        if (!player.isAlive() || player.isSpectator() || player.hasDisconnected() || !AuthAccess.permits(player)
                || player.getServer().getPlayerList().getPlayer(player.getUUID()) != player) {
            reject(player, request, "permission");
            return;
        }
        var api = NationsApi.get(player.getServer());
        var authority = api.authorize(player, request.entity(), EconomyPermission.ECONOMY_VIEW_TREASURY);
        if (!authority.valid()) {
            SESSIONS.remove(player.getUUID());
            reject(player, request, failure(authority.status()));
            return;
        }
        MarketData data = MarketData.get(player.getServer());
        if (!data.available() || !WalletPersistence.available(player.getServer())) {
            reject(player, request, "unavailable");
            return;
        }
        if (request.action() == OPEN) {
            session = new Session(player, request);
            SESSIONS.put(player.getUUID(), session);
        } else {
            if (session == null || !session.matches(player, request)
                    || System.nanoTime() - session.accessed > TimeUnit.SECONDS.toNanos(60)) {
                reject(player, request, "session_mismatch");
                return;
            }
            if (request.request() <= session.lastRequest) {
                reply(player, request.request(), session,
                        request.request() == session.lastRequest ? session.lastResult : "stale");
                return;
            }
            if (!ActionLimiter.allow(player)) {
                reply(player, request.request(), session, "rate_limited");
                return;
            }
            session.lastRequest = request.request();
            if (request.revision() != session.revision || session.revision == Long.MAX_VALUE) {
                session.lastResult = "stale";
                reply(player, request.request(), session, session.lastResult);
                return;
            }
            session.revision++;
            session.lastResult = switch (request.action()) {
                case BUY -> {
                    ResourceLocation preset = ResourceLocation.tryParse(request.preset());
                    var outcome = NpcCharters.buy(player, session.entity.id(), preset, false);
                    yield outcome.result() == NpcCharters.Result.SUCCESS
                            ? "bought" : outcome.result().name().toLowerCase(Locale.ROOT);
                }
                case PLACE -> {
                    var target = NpcCharters.find(player.server, request.charterId());
                    if (target == null || !target.city().equals(session.entity.id())) yield "invalid";
                    var outcome = NpcPresetActions.placeCharter(player, request.charterId(), null, false);
                    yield outcome.success() ? "placed" : outcome.failureCode();
                }
                case RELEASE -> {
                    var target = NpcCharters.find(player.server, request.charterId());
                    if (target == null || !target.city().equals(session.entity.id())) yield "invalid";
                    var res = NpcCharters.release(player, request.charterId(), false);
                    yield res == NpcCharters.Result.SUCCESS ? "released" : res.name().toLowerCase(Locale.ROOT);
                }
                default -> "invalid";
            };
        }
        session.accessed = System.nanoTime();
        reply(player, request.request(), session, session.lastResult);
    }

    private static String failure(ApiResult.Status status) {
        return switch (status) {
            case MISSING -> "missing_entity";
            case UNAVAILABLE -> "unavailable";
            case INVALID -> "invalid";
            default -> "permission";
        };
    }

    private static void reply(ServerPlayer player, long request, Session session, String result) {
        var api = NationsApi.get(player.getServer());
        var authority = api.authorize(player, session.entity, EconomyPermission.ECONOMY_VIEW_TREASURY);
        if (!AuthAccess.permits(player) || !authority.valid()) {
            SESSIONS.remove(player.getUUID());
            send(player, closed(session.screen, request, authority.valid() ? "permission" : failure(authority.status())));
            return;
        }
        MarketData data = MarketData.get(player.getServer());
        if (!data.available()) {
            send(player, closed(session.screen, request, "unavailable"));
            return;
        }
        UUID cityId = session.entity.id();
        var treasury = data.treasuries.get(session.entity);
        long balance = treasury == null ? 0 : treasury.coins;
        var owned = NpcCharters.forCity(player.server, cityId);
        Map<ResourceLocation, Integer> perPreset = new HashMap<>();
        List<OwnedCharter> charters = new ArrayList<>();
        for (var entry : owned) {
            perPreset.merge(entry.preset(), 1, Integer::sum);
            if (charters.size() < MAX_ENTRIES) {
                var preset = NpcPresets.find(entry.preset());
                Component name = preset == null ? Component.literal(entry.preset().toString()) : preset.name();
                boolean placed = entry.placed() != null;
                boolean loaded = placed && NpcCharters.isNpcLoaded(player.server, entry.placed());
                charters.add(new OwnedCharter(entry.id(), entry.preset().toString(), name, placed, loaded));
            }
        }
        List<CatalogOption> catalog = new ArrayList<>();
        for (var preset : NpcPresets.all()) {
            if (preset.charter().isEmpty() || catalog.size() >= MAX_ENTRIES) continue;
            var terms = preset.charter().get();
            catalog.add(new CatalogOption(preset.id().toString(), preset.name(), preset.role().label(),
                    preset.appearance().id(), terms.price(), terms.limit(), perPreset.getOrDefault(preset.id(), 0)));
        }
        boolean canBuy = api.authorize(player, session.entity, EconomyPermission.ECONOMY_WITHDRAW_TREASURY).valid();
        var standingCity = NationsAccess.cityAt(player.serverLevel(), player.blockPosition());
        boolean canPlace = standingCity != null && standingCity.id().equals(cityId)
                && api.authorize(player, session.entity, EconomyPermission.ECONOMY_CREATE_MARKET).valid();
        boolean canRelease = api.authorize(player, session.entity, EconomyPermission.ECONOMY_MANAGE_MARKET).valid();
        send(player, new State(session.screen, request, session.token, session.revision, balance,
                NpcCharters.cityCap(player.server), canBuy, canPlace, canRelease, catalog, charters, result));
    }

    private static State closed(UUID screen, long request, String result) {
        return new State(screen, request, NONE, -1, -1, 0, false, false, false, List.of(), List.of(), result);
    }

    private static void reject(ServerPlayer player, Request request, String result) {
        send(player, closed(request.screen(), request.request(), result));
    }

    private static void send(ServerPlayer player, State state) {
        if (!player.hasDisconnected() && ServerPlayNetworking.canSend(player, State.TYPE)) {
            ServerPlayNetworking.send(player, state);
        }
    }

    public record CatalogOption(String presetId, Component name, Component role, String appearance,
                                long price, int limit, int owned) {
        static final StreamCodec<RegistryFriendlyByteBuf, CatalogOption> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUtf(value.presetId, 128);
            ComponentSerialization.STREAM_CODEC.encode(buf, value.name);
            ComponentSerialization.STREAM_CODEC.encode(buf, value.role);
            buf.writeUtf(value.appearance, 32);
            buf.writeVarLong(value.price);
            buf.writeVarInt(value.limit);
            buf.writeVarInt(value.owned);
        }, buf -> new CatalogOption(buf.readUtf(128), ComponentSerialization.STREAM_CODEC.decode(buf),
                ComponentSerialization.STREAM_CODEC.decode(buf), buf.readUtf(32),
                buf.readVarLong(), buf.readVarInt(), buf.readVarInt()));
    }

    public record OwnedCharter(UUID id, String presetId, Component presetName, boolean placed, boolean loaded) {
        static final StreamCodec<RegistryFriendlyByteBuf, OwnedCharter> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.id);
            buf.writeUtf(value.presetId, 128);
            ComponentSerialization.STREAM_CODEC.encode(buf, value.presetName);
            buf.writeBoolean(value.placed);
            buf.writeBoolean(value.loaded);
        }, buf -> new OwnedCharter(buf.readUUID(), buf.readUtf(128), ComponentSerialization.STREAM_CODEC.decode(buf),
                buf.readBoolean(), buf.readBoolean()));
    }

    public record Request(UUID screen, long request, UUID session, long revision, int action, EntityRef entity,
                          String preset, UUID charterId) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(RegnumEconomy.id("npc_charter_request_v1"));
        static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.screen);
            buf.writeVarLong(value.request);
            buf.writeUUID(value.session);
            buf.writeVarLong(value.revision);
            buf.writeVarInt(value.action);
            buf.writeBoolean(value.entity.scope() == EntityRef.Scope.KINGDOM);
            buf.writeUUID(value.entity.id());
            buf.writeUtf(value.preset == null ? "" : value.preset, 128);
            buf.writeUUID(value.charterId == null ? NONE : value.charterId);
        }, buf -> new Request(buf.readUUID(), buf.readVarLong(), buf.readUUID(), buf.readVarLong(), buf.readVarInt(),
                new EntityRef(buf.readBoolean() ? EntityRef.Scope.KINGDOM : EntityRef.Scope.CITY, buf.readUUID()),
                buf.readUtf(128), buf.readUUID()));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record State(UUID screen, long request, UUID session, long revision, long balance, int cityCap,
                        boolean canBuy, boolean canPlace, boolean canRelease,
                        List<CatalogOption> catalog, List<OwnedCharter> charters, String result)
            implements CustomPacketPayload {
        public static final Type<State> TYPE = new Type<>(RegnumEconomy.id("npc_charter_state_v1"));
        private static final StreamCodec<RegistryFriendlyByteBuf, List<CatalogOption>> CATALOG =
                CatalogOption.CODEC.apply(ByteBufCodecs.list(MAX_ENTRIES));
        private static final StreamCodec<RegistryFriendlyByteBuf, List<OwnedCharter>> CHARTERS =
                OwnedCharter.CODEC.apply(ByteBufCodecs.list(MAX_ENTRIES));
        static final StreamCodec<RegistryFriendlyByteBuf, State> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.screen);
            buf.writeVarLong(value.request);
            buf.writeUUID(value.session);
            buf.writeVarLong(value.revision);
            buf.writeVarLong(value.balance);
            buf.writeVarInt(value.cityCap);
            buf.writeBoolean(value.canBuy);
            buf.writeBoolean(value.canPlace);
            buf.writeBoolean(value.canRelease);
            CATALOG.encode(buf, value.catalog);
            CHARTERS.encode(buf, value.charters);
            buf.writeUtf(value.result, 32);
        }, buf -> new State(buf.readUUID(), buf.readVarLong(), buf.readUUID(), buf.readVarLong(),
                buf.readVarLong(), buf.readVarInt(), buf.readBoolean(), buf.readBoolean(), buf.readBoolean(),
                CATALOG.decode(buf), CHARTERS.decode(buf), buf.readUtf(32)));

        @Override public Type<State> type() { return TYPE; }
    }
}
