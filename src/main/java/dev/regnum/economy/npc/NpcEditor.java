package dev.regnum.economy.npc;

import dev.regnum.economy.RegnumEconomy;
import dev.regnum.economy.integration.NationsAccess;
import dev.regnum.economy.inventory.InventoryPlan;
import dev.regnum.economy.market.ActionLimiter;
import dev.regnum.economy.market.NpcMerchants;
import dev.sakhno.regnum.nations.api.v1.EconomyPermission;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.Util;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import static dev.regnum.economy.npc.Npcs.text;

/**
 * The NPC editor: one screen for identity, dialogue, catalogue and escrow.
 *
 * <p>The server owns every value. The client sends a request with the session token, a request ID
 * that only grows, and the revision it was looking at. The revision covers configuration only
 * (texts, skin, preset, activity and offer terms), so trades that change stock or funds do not make
 * an open editor stale; a changed configuration does, and the request is answered with a fresh state
 * instead of being applied. Every action goes through the same code as the commands.
 */
public final class NpcEditor {
    public static final int REFRESH = 0, SAVE = 1, ACTIVE = 2, PRESET = 3, OFFER_HELD = 4, OFFER_UPDATE = 5,
            OFFER_REMOVE = 6, STOCK_DEPOSIT = 7, STOCK_COLLECT = 8, FUNDS_DEPOSIT = 9, FUNDS_COLLECT = 10, CLOSE = 11,
            FACE = 12, REMOVE = 13;
    /** Idle time after which a session expires. Longer than a dialogue page: editing takes a while. */
    static final long SESSION_MS = 10 * 60_000;
    private static final UUID NONE = new UUID(0, 0);
    private static final int PRESET_LIMIT = 64;
    private static final Map<UUID, Session> SESSIONS = new HashMap<>();

    private static final class Session {
        final ServerPlayer player;
        final RegnumNpc npc;
        final UUID token = UUID.randomUUID();
        long lastRequest;
        long touched = Util.getMillis();
        Component lastResult = Component.empty();
        boolean lastOk = true;

        Session(ServerPlayer player, RegnumNpc npc) {
            this.player = player;
            this.npc = npc;
        }
    }

    private NpcEditor() { }

    static void register() {
        PayloadTypeRegistry.playS2C().register(State.TYPE, State.CODEC);
        PayloadTypeRegistry.playC2S().register(Request.TYPE, Request.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(Request.TYPE, (request, context) -> {
            var state = handle(context.player(), request);
            if (state != null) send(context.player(), state);
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> SESSIONS.remove(handler.player.getUUID()));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> SESSIONS.values().removeIf(session -> session.player.server == server));
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTickCount() % 200 == 0) {
                long now = Util.getMillis();
                SESSIONS.values().removeIf(session -> session.player.server == server && now - session.touched >= SESSION_MS);
            }
        });
    }

    /** Open the editor for a manager. Returns false (and sends nothing) if they may not edit it now. */
    public static boolean open(ServerPlayer player, RegnumNpc npc) {
        if (!Npcs.canManage(player, npc) || player.containerMenu != player.inventoryMenu
                || !ServerPlayNetworking.canSend(player, State.TYPE)) return false;
        send(player, start(player, npc));
        return true;
    }

    /** Start a session and return its first state (request 0). Package-private for tests. */
    static State start(ServerPlayer player, RegnumNpc npc) {
        var session = new Session(player, npc);
        SESSIONS.put(player.getUUID(), session);
        return state(session, 0);
    }

    /** Apply a request. Returns the reply, or null when nothing should be sent. */
    static State handle(ServerPlayer player, Request request) {
        if (request.request() < 1) return null;
        Session session = SESSIONS.get(player.getUUID());
        boolean matches = session != null && session.player == player && session.token.equals(request.session());
        if (request.action() == CLOSE) {
            if (matches) SESSIONS.remove(player.getUUID());
            return null;
        }
        if (!matches) return closed(request.request(), "editor.expired");
        long now = Util.getMillis();
        if (now - session.touched >= SESSION_MS) {
            SESSIONS.remove(player.getUUID());
            return closed(request.request(), "editor.expired");
        }
        if (session.npc.isRemoved() || !Npcs.canAct(player) || !Npcs.canManage(player, session.npc)
                || player.containerMenu != player.inventoryMenu) {
            SESSIONS.remove(player.getUUID());
            return closed(request.request(), "editor.unavailable");
        }
        session.touched = now;
        // A repeated or older request is answered with the last result and applies nothing.
        if (request.request() <= session.lastRequest) return state(session, request.request());
        session.lastRequest = request.request();
        if (request.action() == REFRESH) return result(session, request.request(), Component.empty(), true);
        if (request.revision() != revision(player, session.npc)) {
            return result(session, request.request(), text("editor.stale"), false);
        }
        return apply(session, request);
    }

    private static State apply(Session session, Request request) {
        var player = session.player;
        var npc = session.npc;
        long id = request.request();
        return switch (request.action()) {
            case SAVE -> {
                var problem = textProblem(request);
                if (problem != null) yield result(session, id, problem, false);
                if (!ActionLimiter.allow(player)) yield result(session, id, text("result.rate_limited"), false);
                if (!request.name().equals(npc.getName().getString())) npc.setCustomName(Component.literal(request.name()));
                npc.roleTitle(request.roleTitle());
                npc.greeting(request.greeting());
                npc.details(request.details());
                npc.appearance(NpcAppearance.find(request.appearance()));
                yield result(session, id, text("editor.saved"), true);
            }
            case ACTIVE -> {
                if (request.amount() != 0 && request.amount() != 1) yield result(session, id, text("result.invalid"), false);
                if (!ActionLimiter.allow(player)) yield result(session, id, text("result.rate_limited"), false);
                npc.active(request.amount() == 1);
                yield result(session, id, text(npc.active() ? "editor.activated" : "editor.deactivated"), true);
            }
            case PRESET -> {
                var preset = NpcPresets.find(ResourceLocation.tryParse(request.text()));
                var outcome = NpcPresetActions.apply(player, npc, preset);
                var message = Component.empty();
                for (int i = 0; i < outcome.messages().size(); i++) {
                    if (i > 0) message.append(" ");
                    message.append(outcome.messages().get(i));
                }
                yield result(session, id, message, outcome.success());
            }
            case OFFER_HELD -> merchant(session, id, npc.role().usesMerchantStock()
                    ? NpcMerchants.offer(player, npc, request.quantity(), request.ask(), request.bid()) : NpcMerchants.Result.INVALID);
            case OFFER_UPDATE -> merchant(session, id, npc.role().usesMerchantStock()
                    ? NpcMerchants.updateOffer(player, npc, request.offer(), request.quantity(), request.ask(), request.bid())
                    : NpcMerchants.Result.INVALID);
            case OFFER_REMOVE -> merchant(session, id, NpcMerchants.removeOffer(player, npc, request.offer()));
            case STOCK_DEPOSIT, STOCK_COLLECT -> merchant(session, id, request.amount() < 1 || request.amount() > NpcMerchants.STOCK_LIMIT
                    ? NpcMerchants.Result.INVALID
                    : NpcMerchants.transferStock(player, npc, request.offer(), (int) request.amount(), request.action() == STOCK_DEPOSIT));
            case FUNDS_DEPOSIT, FUNDS_COLLECT -> merchant(session, id, request.amount() < 1 ? NpcMerchants.Result.INVALID
                    : NpcMerchants.transferFunds(player, npc, request.amount(), request.action() == FUNDS_DEPOSIT));
            case FACE -> {
                if (!ActionLimiter.allow(player)) yield result(session, id, text("result.rate_limited"), false);
                npc.lookAt(player, 180, 45);
                npc.setYBodyRot(npc.getYHeadRot());
                yield result(session, id, text("editor.faced"), true);
            }
            case REMOVE -> {
                if (!Npcs.canRemove(player, npc)) yield result(session, id, text("result.permission"), false);
                if (!ActionLimiter.allow(player)) yield result(session, id, text("result.rate_limited"), false);
                var cleared = NpcMerchants.clearForRemoval(player, npc, false);
                if (cleared != NpcMerchants.Result.SUCCESS) yield result(session, id, cleared.message(), false);
                Component removedName = npc.getName();
                npc.discard();
                SESSIONS.remove(player.getUUID());
                yield new State(NONE, id, -1, text("removed", removedName), true, null);
            }
            default -> result(session, id, text("result.invalid"), false);
        };
    }

    private static Component textProblem(Request request) {
        if (request.name().isBlank() || !RegnumNpc.validText(request.name(), RegnumNpc.NAME_LIMIT)) return text("editor.invalid_name");
        if (!RegnumNpc.validText(request.roleTitle(), RegnumNpc.NAME_LIMIT)) return text("editor.invalid_role_title");
        if (!RegnumNpc.validText(request.greeting(), RegnumNpc.DIALOGUE_LIMIT)
                || !RegnumNpc.validText(request.details(), RegnumNpc.DIALOGUE_LIMIT)) return text("editor.invalid_dialogue");
        if (NpcAppearance.find(request.appearance()) == null) return text("result.invalid");
        return null;
    }

    private static State merchant(Session session, long id, NpcMerchants.Result result) {
        boolean ok = result == NpcMerchants.Result.SUCCESS;
        return result(session, id, ok ? text("editor.done") : result.message(), ok);
    }

    private static State result(Session session, long id, Component message, boolean ok) {
        session.lastResult = message;
        session.lastOk = ok;
        return state(session, id);
    }

    private static State closed(long request, String key) {
        return new State(NONE, request, -1, text(key), false, null);
    }

    private static State state(Session session, long request) {
        return new State(session.token, request, revision(session.player, session.npc), session.lastResult, session.lastOk,
                snapshot(session.player, session.npc));
    }

    /** Hash of everything the editor can change except stock and funds. */
    static long revision(ServerPlayer player, RegnumNpc npc) {
        long hash = 1125899906842597L;
        hash = 31 * hash + npc.getName().getString().hashCode();
        hash = 31 * hash + npc.roleTitle().hashCode();
        hash = 31 * hash + npc.greeting().hashCode();
        hash = 31 * hash + npc.details().hashCode();
        hash = 31 * hash + npc.appearance().id().hashCode();
        hash = 31 * hash + Objects.hashCode(npc.preset());
        hash = 31 * hash + (npc.active() ? 1 : 0);
        if (npc.role().usesMerchantStock()) {
            for (var quote : NpcMerchants.catalog(player, npc).goods()) {
                hash = 31 * hash + quote.id().hashCode();
                hash = 31 * hash + quote.quantity();
                hash = 31 * hash + Long.hashCode(quote.ask());
                hash = 31 * hash + Long.hashCode(quote.bid());
            }
        }
        return hash;
    }

    static Snapshot snapshot(ServerPlayer player, RegnumNpc npc) {
        boolean catalogue = npc.role().usesMerchantStock();
        boolean stock = catalogue && Npcs.canManageStock(player, npc);
        boolean returnFunds = stock && (npc.city() == null
                || NationsAccess.permits(player, npc.city(), EconomyPermission.ECONOMY_DEPOSIT_TREASURY));
        List<Offer> offers = new ArrayList<>();
        long funds = 0;
        boolean available = true;
        if (catalogue) {
            var catalog = NpcMerchants.catalog(player, npc);
            available = catalog.available();
            funds = catalog.funds();
            for (var quote : catalog.goods()) {
                offers.add(new Offer(quote.id(), quote.item(), quote.quantity(), quote.ask(), quote.bid(), quote.stock(),
                        InventoryPlan.countMatching(player.getInventory(), quote.item())));
            }
        }
        List<PresetChoice> presets = new ArrayList<>();
        for (var preset : NpcPresets.all()) {
            if (preset.role() == npc.role() && presets.size() < PRESET_LIMIT) {
                presets.add(new PresetChoice(preset.id().toString(), preset.name(), preset.catalogue().size()));
            }
        }
        var definition = npc.preset() == null ? null : NpcPresets.find(npc.preset());
        Component presetName = npc.preset() == null ? Component.empty()
                : definition == null ? Component.literal(npc.preset().toString()) : definition.name();
        boolean canRemove = Npcs.canRemove(player, npc);
        boolean emptyEscrow = !catalogue || NpcMerchants.isEscrowEmpty(player.server, npc);
        var held = player.getMainHandItem().copyWithCount(1);
        return new Snapshot(npc.getId(), npc.getStringUUID(), npc.getName().getString(), npc.roleTitle(), npc.greeting(),
                npc.details(), npc.appearance().id(), npc.preset() == null ? "" : npc.preset().toString(), presetName,
                npc.role().label(), npc.defaultRoleLabel(), npc.defaultGreeting(), npc.defaultDetails(),
                NpcInteractions.speaker(player, npc).affiliation(), npc.active(),
                (catalogue ? Snapshot.CATALOGUE : 0) | (stock ? Snapshot.STOCK : 0)
                        | (npc.role().feature() == NpcRole.Feature.BUYER ? Snapshot.BUYER : 0)
                        | (npc.city() != null ? Snapshot.CITY : 0) | (available ? Snapshot.AVAILABLE : 0)
                        | (returnFunds ? Snapshot.RETURN : 0) | (canRemove ? Snapshot.REMOVE : 0)
                        | (emptyEscrow ? Snapshot.EMPTY_ESCROW : 0),
                funds, NpcMerchants.fundingBalance(player, npc), offers, presets, held);
    }

    private static void send(ServerPlayer player, State state) {
        if (!player.hasDisconnected() && ServerPlayNetworking.canSend(player, State.TYPE)) ServerPlayNetworking.send(player, state);
    }

    /** One catalogue offer. {@code carried} is how many matching items the editor holds now. */
    public record Offer(UUID id, ItemStack item, int quantity, long ask, long bid, int stock, int carried) {
        static final StreamCodec<RegistryFriendlyByteBuf, Offer> CODEC = StreamCodec.of((buf, offer) -> {
            buf.writeUUID(offer.id);
            ItemStack.STREAM_CODEC.encode(buf, offer.item);
            buf.writeVarInt(offer.quantity);
            buf.writeVarLong(offer.ask);
            buf.writeVarLong(offer.bid);
            buf.writeVarInt(offer.stock);
            buf.writeVarInt(offer.carried);
        }, buf -> new Offer(buf.readUUID(), ItemStack.STREAM_CODEC.decode(buf), buf.readVarInt(), buf.readVarLong(),
                buf.readVarLong(), buf.readVarInt(), buf.readVarInt()));
    }

    /** A preset with the NPC's role. */
    public record PresetChoice(String id, Component name, int offers) {
        static final StreamCodec<RegistryFriendlyByteBuf, PresetChoice> CODEC = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(256), PresetChoice::id, ComponentSerialization.STREAM_CODEC, PresetChoice::name,
                ByteBufCodecs.VAR_INT, PresetChoice::offers, PresetChoice::new);
    }

    /**
     * Everything the editor shows. Custom texts are empty when the default (preset or role) is used;
     * the defaults are sent so the client can show them as hints.
     */
    public record Snapshot(int entity, String uuid, String name, String roleTitle, String greeting, String details,
                           String appearance, String preset, Component presetName, Component role,
                           Component defaultRoleTitle, Component defaultGreeting, Component defaultDetails,
                           Component affiliation, boolean active, int flags, long funds, long wallet,
                           List<Offer> offers, List<PresetChoice> presets, ItemStack held) {
        public static final int CATALOGUE = 1, STOCK = 2, BUYER = 4, CITY = 8, AVAILABLE = 16, RETURN = 32,
                REMOVE = 64, EMPTY_ESCROW = 128;
        private static final StreamCodec<RegistryFriendlyByteBuf, List<Offer>> OFFERS =
                Offer.CODEC.apply(ByteBufCodecs.list(NpcMerchants.OFFER_LIMIT));
        private static final StreamCodec<RegistryFriendlyByteBuf, List<PresetChoice>> PRESETS =
                PresetChoice.CODEC.apply(ByteBufCodecs.list(PRESET_LIMIT));

        public boolean has(int flag) { return (flags & flag) != 0; }

        static final StreamCodec<RegistryFriendlyByteBuf, Snapshot> CODEC = StreamCodec.of((buf, s) -> {
            buf.writeVarInt(s.entity);
            buf.writeUtf(s.uuid, 36);
            buf.writeUtf(s.name, RegnumNpc.NAME_LIMIT * 4);
            buf.writeUtf(s.roleTitle, RegnumNpc.NAME_LIMIT * 4);
            buf.writeUtf(s.greeting, RegnumNpc.DIALOGUE_LIMIT * 4);
            buf.writeUtf(s.details, RegnumNpc.DIALOGUE_LIMIT * 4);
            buf.writeUtf(s.appearance, 32);
            buf.writeUtf(s.preset, 256);
            for (var component : List.of(s.presetName, s.role, s.defaultRoleTitle, s.defaultGreeting, s.defaultDetails, s.affiliation)) {
                ComponentSerialization.STREAM_CODEC.encode(buf, component);
            }
            buf.writeBoolean(s.active);
            buf.writeVarInt(s.flags);
            buf.writeVarLong(s.funds);
            buf.writeVarLong(s.wallet);
            OFFERS.encode(buf, s.offers);
            PRESETS.encode(buf, s.presets);
            ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, s.held);
        }, buf -> new Snapshot(buf.readVarInt(), buf.readUtf(36), buf.readUtf(RegnumNpc.NAME_LIMIT * 4),
                buf.readUtf(RegnumNpc.NAME_LIMIT * 4), buf.readUtf(RegnumNpc.DIALOGUE_LIMIT * 4),
                buf.readUtf(RegnumNpc.DIALOGUE_LIMIT * 4), buf.readUtf(32), buf.readUtf(256),
                ComponentSerialization.STREAM_CODEC.decode(buf), ComponentSerialization.STREAM_CODEC.decode(buf),
                ComponentSerialization.STREAM_CODEC.decode(buf), ComponentSerialization.STREAM_CODEC.decode(buf),
                ComponentSerialization.STREAM_CODEC.decode(buf), ComponentSerialization.STREAM_CODEC.decode(buf),
                buf.readBoolean(), buf.readVarInt(), buf.readVarLong(), buf.readVarLong(), OFFERS.decode(buf),
                PRESETS.decode(buf), ItemStack.OPTIONAL_STREAM_CODEC.decode(buf)));
    }

    /**
     * Server to client. {@code session} is all zeros when the editor is closed (expired, no permission);
     * then {@code snapshot} is null and {@code result} says why.
     */
    public record State(UUID session, long request, long revision, Component result, boolean ok, Snapshot snapshot)
            implements CustomPacketPayload {
        public static final Type<State> TYPE = new Type<>(RegnumEconomy.id("npc_editor_state_v1"));
        static final StreamCodec<RegistryFriendlyByteBuf, State> CODEC = StreamCodec.of((buf, state) -> {
            buf.writeUUID(state.session);
            buf.writeVarLong(state.request);
            buf.writeLong(state.revision);
            ComponentSerialization.STREAM_CODEC.encode(buf, state.result);
            buf.writeBoolean(state.ok);
            buf.writeBoolean(state.snapshot != null);
            if (state.snapshot != null) Snapshot.CODEC.encode(buf, state.snapshot);
        }, buf -> new State(buf.readUUID(), buf.readVarLong(), buf.readLong(), ComponentSerialization.STREAM_CODEC.decode(buf),
                buf.readBoolean(), buf.readBoolean() ? Snapshot.CODEC.decode(buf) : null));

        public boolean open() { return !NONE.equals(session) && snapshot != null; }

        @Override public Type<State> type() { return TYPE; }
    }

    /**
     * Client to server. Unused fields are zero or empty. {@code text} carries the preset ID; the
     * cosmetic fields are only read by {@link #SAVE}, which saves them together.
     */
    public record Request(UUID session, long request, long revision, int action, UUID offer, int quantity, long ask, long bid,
                          long amount, String name, String roleTitle, String greeting, String details, String appearance,
                          String text) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(RegnumEconomy.id("npc_editor_request_v1"));
        static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, r) -> {
            buf.writeUUID(r.session);
            buf.writeVarLong(r.request);
            buf.writeLong(r.revision);
            buf.writeVarInt(r.action);
            buf.writeUUID(r.offer == null ? NONE : r.offer);
            buf.writeVarInt(r.quantity);
            buf.writeVarLong(r.ask);
            buf.writeVarLong(r.bid);
            buf.writeVarLong(r.amount);
            buf.writeUtf(r.name, RegnumNpc.NAME_LIMIT * 4);
            buf.writeUtf(r.roleTitle, RegnumNpc.NAME_LIMIT * 4);
            buf.writeUtf(r.greeting, RegnumNpc.DIALOGUE_LIMIT * 4);
            buf.writeUtf(r.details, RegnumNpc.DIALOGUE_LIMIT * 4);
            buf.writeUtf(r.appearance, 32);
            buf.writeUtf(r.text, 256);
        }, buf -> new Request(buf.readUUID(), buf.readVarLong(), buf.readLong(), buf.readVarInt(), buf.readUUID(),
                buf.readVarInt(), buf.readVarLong(), buf.readVarLong(), buf.readVarLong(), buf.readUtf(RegnumNpc.NAME_LIMIT * 4),
                buf.readUtf(RegnumNpc.NAME_LIMIT * 4), buf.readUtf(RegnumNpc.DIALOGUE_LIMIT * 4),
                buf.readUtf(RegnumNpc.DIALOGUE_LIMIT * 4), buf.readUtf(32), buf.readUtf(256)));

        /** A request with no payload (refresh, close, activate, remove...). */
        public static Request of(UUID session, long request, long revision, int action) {
            return new Request(session, request, revision, action, NONE, 0, 0, 0, 0, "", "", "", "", "", "");
        }

        public Request withOffer(UUID offer, int quantity, long ask, long bid) {
            return new Request(session, request, revision, action, offer, quantity, ask, bid, amount, name, roleTitle,
                    greeting, details, appearance, text);
        }

        public Request withAmount(long value) {
            return new Request(session, request, revision, action, offer, quantity, ask, bid, value, name, roleTitle,
                    greeting, details, appearance, text);
        }

        public Request withText(String value) {
            return new Request(session, request, revision, action, offer, quantity, ask, bid, amount, name, roleTitle,
                    greeting, details, appearance, value);
        }

        public Request withIdentity(String name, String roleTitle, String appearance, String greeting, String details) {
            return new Request(session, request, revision, action, offer, quantity, ask, bid, amount, name, roleTitle,
                    greeting, details, appearance, text);
        }

        @Override public Type<Request> type() { return TYPE; }
    }
}
