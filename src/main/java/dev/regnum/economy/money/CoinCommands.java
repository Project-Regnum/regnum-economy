package dev.regnum.economy.money;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.logging.LogUtils;
import dev.regnum.economy.integration.AuthAccess;
import dev.regnum.economy.market.Markets;
import dev.regnum.economy.market.SystemBuyerConfig;
import dev.regnum.economy.market.SystemBuyers;
import dev.sakhno.regnum.nations.api.v1.EntityRef;
import dev.sakhno.regnum.nations.api.v1.NationsApi;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.HoverEvent;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

public final class CoinCommands {
    private CoinCommands() {
    }

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            dispatcher.register(literal("wallet").executes(context ->
                    WalletMenu.open(context.getSource().getPlayerOrException()) ? 1 : 0));

            var history = literal("history").requires(source -> source.hasPermission(2))
                    .then(literal("player").then(argument("target", StringArgumentType.word())
                            .executes(ctx -> historyPlayer(ctx.getSource(), StringArgumentType.getString(ctx, "target"), 1, null))
                            .then(argument("page", IntegerArgumentType.integer(1))
                                    .executes(ctx -> historyPlayer(ctx.getSource(), StringArgumentType.getString(ctx, "target"),
                                            IntegerArgumentType.getInteger(ctx, "page"), null))
                                    .then(argument("type", StringArgumentType.word())
                                            .executes(ctx -> historyPlayer(ctx.getSource(), StringArgumentType.getString(ctx, "target"),
                                                    IntegerArgumentType.getInteger(ctx, "page"), StringArgumentType.getString(ctx, "type")))))))
                    .then(literal("city").then(argument("id", UuidArgument.uuid())
                            .executes(ctx -> historyEntity(ctx.getSource(), "city", UuidArgument.getUuid(ctx, "id"), 1, null))
                            .then(argument("page", IntegerArgumentType.integer(1))
                                    .executes(ctx -> historyEntity(ctx.getSource(), "city", UuidArgument.getUuid(ctx, "id"),
                                            IntegerArgumentType.getInteger(ctx, "page"), null))
                                    .then(argument("type", StringArgumentType.word())
                                            .executes(ctx -> historyEntity(ctx.getSource(), "city", UuidArgument.getUuid(ctx, "id"),
                                                    IntegerArgumentType.getInteger(ctx, "page"), StringArgumentType.getString(ctx, "type")))))))
                    .then(literal("kingdom").then(argument("id", UuidArgument.uuid())
                            .executes(ctx -> historyEntity(ctx.getSource(), "kingdom", UuidArgument.getUuid(ctx, "id"), 1, null))
                            .then(argument("page", IntegerArgumentType.integer(1))
                                    .executes(ctx -> historyEntity(ctx.getSource(), "kingdom", UuidArgument.getUuid(ctx, "id"),
                                            IntegerArgumentType.getInteger(ctx, "page"), null))
                                    .then(argument("type", StringArgumentType.word())
                                            .executes(ctx -> historyEntity(ctx.getSource(), "kingdom", UuidArgument.getUuid(ctx, "id"),
                                                    IntegerArgumentType.getInteger(ctx, "page"), StringArgumentType.getString(ctx, "type")))))))
                    .then(literal("npc").then(argument("id", UuidArgument.uuid())
                            .executes(ctx -> historyNpc(ctx.getSource(), UuidArgument.getUuid(ctx, "id"), 1, null))
                            .then(argument("page", IntegerArgumentType.integer(1))
                                    .executes(ctx -> historyNpc(ctx.getSource(), UuidArgument.getUuid(ctx, "id"),
                                            IntegerArgumentType.getInteger(ctx, "page"), null))
                                    .then(argument("type", StringArgumentType.word())
                                            .executes(ctx -> historyNpc(ctx.getSource(), UuidArgument.getUuid(ctx, "id"),
                                                    IntegerArgumentType.getInteger(ctx, "page"), StringArgumentType.getString(ctx, "type")))))))
                    .then(argument("player", EntityArgument.player())
                            .executes(context -> history(context.getSource(), EntityArgument.getPlayer(context, "player"), 1))
                            .then(argument("page", IntegerArgumentType.integer(1))
                                    .executes(context -> history(context.getSource(), EntityArgument.getPlayer(context, "player"),
                                            IntegerArgumentType.getInteger(context, "page")))));

            var treasury = literal("treasury").requires(source -> source.hasPermission(2))
                    .then(literal("orphans").executes(context -> treasuryOrphans(context.getSource())))
                    .then(literal("sweep")
                            .then(literal("city").then(argument("id", UuidArgument.uuid())
                                    .executes(ctx -> treasurySweep(ctx.getSource(), EntityRef.city(UuidArgument.getUuid(ctx, "id"))))))
                            .then(literal("kingdom").then(argument("id", UuidArgument.uuid())
                                    .executes(ctx -> treasurySweep(ctx.getSource(), EntityRef.kingdom(UuidArgument.getUuid(ctx, "id")))))));

            dispatcher.register(literal("economy")
                    .then(literal("grant").requires(source -> source.hasPermission(2))
                            .then(argument("player", EntityArgument.player())
                                    .then(argument("amount", LongArgumentType.longArg(1))
                                            .executes(context -> grant(context.getSource(),
                                                    EntityArgument.getPlayer(context, "player"),
                                                    LongArgumentType.getLong(context, "amount"))))))
                    .then(literal("take").requires(source -> source.hasPermission(2))
                            .then(argument("player", EntityArgument.player())
                                    .then(argument("amount", LongArgumentType.longArg(1))
                                            .executes(context -> take(context.getSource(),
                                                    EntityArgument.getPlayer(context, "player"),
                                                    LongArgumentType.getLong(context, "amount"))))))
                    .then(literal("balance").requires(source -> source.hasPermission(2))
                            .then(argument("player", EntityArgument.player())
                                    .executes(context -> balance(context.getSource(), EntityArgument.getPlayer(context, "player")))))
                    .then(history)
                    .then(literal("summary").requires(source -> source.hasPermission(2))
                            .executes(context -> summary(context.getSource())))
                    .then(treasury)
                    .then(literal("systembuyer").requires(source -> source.hasPermission(2))
                            .then(literal("status").executes(context -> systemBuyerStatus(context.getSource())))
                            .then(literal("reload").executes(context -> systemBuyerReload(context.getSource())))
                            .then(literal("enable").executes(context -> systemBuyerToggle(context.getSource(), true)))
                            .then(literal("disable").executes(context -> systemBuyerToggle(context.getSource(), false)))));
        });
    }

    static final int HISTORY_PAGE = 10;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC);

    private static boolean signedOut(CommandSourceStack source) {
        return source.getEntity() instanceof ServerPlayer actor && (!AuthAccess.permits(actor) || actor.hasDisconnected());
    }

    private static int take(CommandSourceStack source, ServerPlayer target, long amount) {
        String failure = CoinIssuance.take(source, target, amount);
        if (failure != null) {
            source.sendFailure(Component.translatable("message.regnum-economy.wallet." + failure));
            return 0;
        }
        long remaining = CoinBalances.get(target);
        source.sendSuccess(() -> Component.translatable("message.regnum-economy.take.sent", Long.toString(amount),
                target.getDisplayName(), Long.toString(remaining)), true);
        if (source.getEntity() != target) {
            target.sendSystemMessage(Component.translatable("message.regnum-economy.take.received", Long.toString(amount)));
        }
        return 1;
    }

    private static int balance(CommandSourceStack source, ServerPlayer target) {
        if (signedOut(source)) {
            source.sendFailure(Component.translatable("message.regnum-economy.wallet.invalid"));
            return 0;
        }
        source.sendSuccess(() -> Component.translatable("message.regnum-economy.balance.show", target.getDisplayName(),
                Long.toString(CoinBalances.get(target))), false);
        return 1;
    }

    /** Ledger files are read on the I/O pool; results return to the server thread. */
    private static int history(CommandSourceStack source, ServerPlayer target, int page) {
        String name = target.getGameProfile().getName();
        return queryHistory(source, name, Ledger.player(target.getUUID()), page, null, "/economy history " + name + " ");
    }

    private static int historyPlayer(CommandSourceStack source, String target, int page, String typeFilter) {
        if (signedOut(source)) {
            source.sendFailure(Component.translatable("message.regnum-economy.wallet.invalid"));
            return 0;
        }
        var server = source.getServer();
        UUID uuid = null;
        String label = target;
        ServerPlayer online = server.getPlayerList().getPlayerByName(target);
        if (online != null) {
            uuid = online.getUUID();
            label = online.getGameProfile().getName();
        } else {
            try {
                uuid = UUID.fromString(target);
                ServerPlayer byId = server.getPlayerList().getPlayer(uuid);
                if (byId != null) {
                    label = byId.getGameProfile().getName();
                } else {
                    var cache = server.getProfileCache();
                    if (cache != null) {
                        label = cache.get(uuid).map(com.mojang.authlib.GameProfile::getName).orElse(uuid.toString());
                    }
                }
            } catch (IllegalArgumentException ignored) {
                var cache = server.getProfileCache();
                var cached = cache == null ? java.util.Optional.<com.mojang.authlib.GameProfile>empty() : cache.get(target);
                if (cached.isPresent()) {
                    uuid = cached.get().getId();
                    label = cached.get().getName();
                }
            }
        }
        if (uuid == null) {
            source.sendFailure(Component.translatable("message.regnum-economy.history.unknown_player", target));
            return 0;
        }
        return queryHistory(source, label, Ledger.player(uuid), page, typeFilter,
                "/economy history player " + target + " ");
    }

    private static int historyEntity(CommandSourceStack source, String scope, UUID id, int page, String typeFilter) {
        var api = NationsApi.get(source.getServer());
        var snap = scope.equals("city") ? api.city(id) : api.kingdom(id);
        String label = snap.value().map(e -> e.name() + " (" + scope + ")").orElse(scope + ":" + id);
        return queryHistory(source, label, Ledger.treasury(scope, id), page, typeFilter,
                "/economy history " + scope + " " + id + " ");
    }

    private static int historyNpc(CommandSourceStack source, UUID id, int page, String typeFilter) {
        return queryHistory(source, "npc:" + id, Ledger.npc(id), page, typeFilter,
                "/economy history npc " + id + " ");
    }

    private static int queryHistory(CommandSourceStack source, String label, String account, int page, String typeFilter,
                                    String nextPrefix) {
        if (signedOut(source)) {
            source.sendFailure(Component.translatable("message.regnum-economy.wallet.invalid"));
            return 0;
        }
        var server = source.getServer();
        Path directory = Ledger.directory(server);
        CompletableFuture.supplyAsync(() -> {
            try {
                return Ledger.history(directory, account, typeFilter, (page - 1) * HISTORY_PAGE, HISTORY_PAGE + 1);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }, Util.ioPool()).whenComplete((lines, failure) -> server.execute(() -> {
            if (failure != null) {
                LogUtils.getLogger().error("Could not read the economy ledger", failure);
                source.sendFailure(Component.translatable("message.regnum-economy.history.failed"));
                return;
            }
            showHistory(source, label, account, page, typeFilter, nextPrefix, lines);
        }));
        return 1;
    }

    private static void showHistory(CommandSourceStack source, String name, String account, int page, String typeFilter,
                                    String nextPrefix, List<Ledger.Line> lines) {
        source.sendSuccess(() -> typeFilter == null
                ? Component.translatable("message.regnum-economy.history.title", name, page)
                : Component.translatable("message.regnum-economy.history.title_filtered", name, typeFilter, page), false);
        if (lines.isEmpty()) {
            source.sendSuccess(() -> Component.translatable("message.regnum-economy.history.empty"), false);
            return;
        }
        for (Ledger.Line line : lines.subList(0, Math.min(HISTORY_PAGE, lines.size()))) {
            var entry = line.entry();
            boolean incoming = entry.destination().equals(account);
            String amount = (incoming ? "+" : "-") + entry.amount();
            String other = incoming ? entry.source() : entry.destination();
            Component row = Component.translatable("message.regnum-economy.history.row", TIME.format(Instant.ofEpochMilli(line.time())),
                    entry.type(), Component.literal(amount).withStyle(incoming ? ChatFormatting.GREEN : ChatFormatting.RED), other,
                    entry.context()).withStyle(style -> style.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                    Component.literal("tx " + line.tx() + " #" + line.seq() + "\nactor " + entry.actor()))));
            source.sendSuccess(() -> row, false);
        }
        if (lines.size() > HISTORY_PAGE) {
            String command = nextPrefix + (page + 1) + (typeFilter == null ? "" : " " + typeFilter);
            source.sendSuccess(() -> Component.translatable("message.regnum-economy.history.next").withStyle(style -> style
                    .withColor(ChatFormatting.GOLD).withUnderlined(true)
                    .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))), false);
        }
    }

    private static int summary(CommandSourceStack source) {
        if (signedOut(source)) {
            source.sendFailure(Component.translatable("message.regnum-economy.wallet.invalid"));
            return 0;
        }
        var server = source.getServer();
        var snap = Markets.economySummary(server);
        if (snap == null) {
            source.sendFailure(Component.translatable("message.regnum-economy.market.unavailable"));
            return 0;
        }
        YearMonth month = YearMonth.now(ZoneOffset.UTC);
        Path directory = Ledger.directory(server);
        CompletableFuture.supplyAsync(() -> {
            try {
                return Ledger.monthlyFlow(directory, month);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }, Util.ioPool()).whenComplete((flow, failure) -> server.execute(() -> {
            source.sendSuccess(() -> Component.translatable("message.regnum-economy.summary.title")
                    .withStyle(ChatFormatting.GOLD), false);
            source.sendSuccess(() -> Component.translatable("message.regnum-economy.summary.wallets",
                    Long.toString(snap.onlineWallets()), snap.onlinePlayers()), false);
            source.sendSuccess(() -> Component.translatable("message.regnum-economy.summary.treasuries",
                    Long.toString(snap.cityTreasuries()), snap.cityCount(),
                    Long.toString(snap.kingdomTreasuries()), snap.kingdomCount()), false);
            source.sendSuccess(() -> Component.translatable("message.regnum-economy.summary.escrow",
                    Long.toString(snap.npcEscrows()), snap.npcCount(),
                    Long.toString(snap.marketOrders()), Long.toString(snap.marketClaims()),
                    snap.marketCount(), snap.charterCount()), false);
            source.sendSuccess(() -> Component.translatable("message.regnum-economy.summary.penalties",
                    Long.toString(snap.pendingPenalties())), false);
            if (failure != null) {
                LogUtils.getLogger().error("Could not read monthly ledger flow", failure);
                source.sendFailure(Component.translatable("message.regnum-economy.history.failed"));
            } else {
                source.sendSuccess(() -> Component.translatable("message.regnum-economy.summary.flow",
                        month.toString(), Long.toString(flow.minted()), Long.toString(flow.burned())), false);
            }
        }));
        return 1;
    }

    private static int treasuryOrphans(CommandSourceStack source) {
        if (signedOut(source)) {
            source.sendFailure(Component.translatable("message.regnum-economy.wallet.invalid"));
            return 0;
        }
        var orphans = Markets.orphanTreasuries(source.getServer());
        if (orphans == null) {
            source.sendFailure(Component.translatable("message.regnum-economy.market.unavailable"));
            return 0;
        }
        if (orphans.isEmpty()) {
            source.sendSuccess(() -> Component.translatable("message.regnum-economy.treasury.orphans.none"), false);
            return 1;
        }
        source.sendSuccess(() -> Component.translatable("message.regnum-economy.treasury.orphans.title", orphans.size())
                .withStyle(ChatFormatting.GOLD), false);
        for (var orphan : orphans) {
            String scope = orphan.ref().scope() == EntityRef.Scope.CITY ? "city" : "kingdom";
            String id = orphan.ref().id().toString();
            String cmd = "/economy treasury sweep " + scope + " " + id;
            Component idLink = Component.literal(id).withStyle(style -> style.withColor(ChatFormatting.GOLD).withUnderlined(true)
                    .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, cmd))
                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                            Component.translatable("message.regnum-economy.treasury.orphans.sweep_hint"))));
            source.sendSuccess(() -> Component.translatable("message.regnum-economy.treasury.orphans.row",
                    scope, idLink, Long.toString(orphan.coins()), orphan.taxRate()), false);
        }
        return 1;
    }

    private static int treasurySweep(CommandSourceStack source, EntityRef ref) {
        if (signedOut(source)) {
            source.sendFailure(Component.translatable("message.regnum-economy.wallet.invalid"));
            return 0;
        }
        String actor = source.getEntity() instanceof ServerPlayer player ? player.getStringUUID() : source.getTextName();
        var result = Markets.sweepOrphanTreasury(source.getServer(), ref, actor);
        if (!"ok".equals(result.status())) {
            source.sendFailure(Component.translatable("message.regnum-economy.treasury.sweep." + result.status()));
            return 0;
        }
        String scope = ref.scope() == EntityRef.Scope.CITY ? "city" : "kingdom";
        source.sendSuccess(() -> Component.translatable("message.regnum-economy.treasury.sweep.ok",
                scope, ref.id().toString(), Long.toString(result.burned())), true);
        return 1;
    }

    private static int grant(CommandSourceStack source, ServerPlayer recipient, long amount) {
        String failure = CoinIssuance.issue(source, recipient, amount);
        if (failure != null) {
            source.sendFailure(Component.translatable("message.regnum-economy.wallet." + failure));
            return 0;
        }

        source.sendSuccess(() -> Component.translatable("message.regnum-economy.grant.sent", amount, recipient.getDisplayName()), false);
        if (source.getEntity() != recipient) {
            recipient.sendSystemMessage(Component.translatable("message.regnum-economy.grant.received", amount));
        }
        return 1;
    }

    private static int systemBuyerStatus(CommandSourceStack source) {
        if (signedOut(source)) {
            source.sendFailure(Component.translatable("message.regnum-economy.wallet.invalid"));
            return 0;
        }
        var status = SystemBuyers.status(source.getServer());
        String stateKey = !status.configValid()
                ? "message.regnum-economy.systembuyer.state_invalid"
                : status.enabled()
                        ? "message.regnum-economy.systembuyer.state_enabled"
                        : "message.regnum-economy.systembuyer.state_disabled";
        String totalCap = status.totalMintCap() > 0 ? Long.toString(status.totalMintCap()) : "∞";
        source.sendSuccess(() -> Component.translatable("message.regnum-economy.systembuyer.status",
                Component.translatable(stateKey),
                status.activeOffers(),
                status.periodHours(),
                Long.toString(status.periodMinted()),
                Long.toString(status.serverPeriodBudget()),
                Long.toString(status.playerPeriodLimit()),
                Long.toString(status.totalMinted()),
                totalCap), false);
        return 1;
    }

    private static int systemBuyerReload(CommandSourceStack source) {
        if (signedOut(source)) {
            source.sendFailure(Component.translatable("message.regnum-economy.wallet.invalid"));
            return 0;
        }
        var reloaded = SystemBuyerConfig.reload();
        if (!reloaded.loadedFromValidFile()) {
            source.sendFailure(Component.translatable("message.regnum-economy.systembuyer.reload_failed"));
            return 0;
        }
        source.sendSuccess(() -> Component.translatable("message.regnum-economy.systembuyer.reloaded"), true);
        return systemBuyerStatus(source);
    }

    private static int systemBuyerToggle(CommandSourceStack source, boolean enabled) {
        if (signedOut(source)) {
            source.sendFailure(Component.translatable("message.regnum-economy.wallet.invalid"));
            return 0;
        }
        if (!SystemBuyerConfig.setEnabled(enabled)) {
            source.sendFailure(Component.translatable("message.regnum-economy.systembuyer.toggle_failed"));
            return 0;
        }
        source.sendSuccess(() -> Component.translatable(enabled
                ? "message.regnum-economy.systembuyer.enabled"
                : "message.regnum-economy.systembuyer.disabled"), true);
        return 1;
    }
}
