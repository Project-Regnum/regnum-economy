package dev.regnum.economy.npc;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.regnum.economy.integration.NationsAccess;
import dev.regnum.economy.market.NpcCharters;
import dev.regnum.economy.market.NpcMerchants;
import dev.regnum.economy.market.SystemBuyers;
import dev.sakhno.regnum.nations.api.v1.EconomyPermission;
import java.util.UUID;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import static dev.regnum.economy.npc.Npcs.text;
import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

final class NpcCommands {
    private NpcCommands() { }

    static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registries, environment) -> {
            var npc = literal("npc");
            npc.then(literal("create").then(argument("role", ResourceLocationArgument.id())
                    .suggests((ctx, builder) -> SharedSuggestionProvider.suggestResource(NpcRole.ids(), builder))
                    .then(argument("name", StringArgumentType.greedyString()).executes(NpcCommands::create))));
            npc.then(literal("edit").then(target().executes(ctx -> withNpc(ctx, (player, target) ->
                    NpcInteractions.edit(player, target) ? 1 : fail(player, "result.permission")))));
            npc.then(literal("remove").then(target().executes(ctx -> withNpc(ctx, NpcCommands::remove))));
            npc.then(literal("info").then(target().executes(ctx -> withNpc(ctx, NpcCommands::info))));
            var offerTerms = argument("quantity", IntegerArgumentType.integer(1, NpcMerchants.LOT_LIMIT))
                    .then(argument("ask", LongArgumentType.longArg(0))
                            .then(argument("bid", LongArgumentType.longArg(0)).executes(NpcCommands::offer)));
            npc.then(literal("offer").then(target().then(offerTerms)));
            npc.then(literal("unlist").then(target().then(slot().executes(ctx -> withNpc(ctx, (player, target) ->
                    result(player, NpcMerchants.removeOffer(player, target, integer(ctx, "slot"))))))));
            npc.then(literal("stock").then(literal("deposit").then(stock(true))).then(literal("collect").then(stock(false))));
            npc.then(literal("funds").then(literal("deposit").then(funds(true))).then(literal("collect").then(funds(false))));
            npc.then(literal("settle").then(argument("npc", UuidArgument.uuid()).executes(ctx -> {
                var player = ctx.getSource().getPlayerOrException();
                return result(player, NpcMerchants.settle(player, UuidArgument.getUuid(ctx, "npc")));
            })));
            npc.then(literal("list").executes(ctx -> list(ctx.getSource().getPlayerOrException(), 1))
                    .then(argument("page", IntegerArgumentType.integer(1))
                            .executes(ctx -> list(ctx.getSource().getPlayerOrException(), integer(ctx, "page")))));
            var presetId = argument("preset", ResourceLocationArgument.id()).suggests((ctx, builder) ->
                    SharedSuggestionProvider.suggestResource(NpcPresets.all().stream().map(NpcPreset::id), builder));
            npc.then(literal("preset")
                    .then(literal("list").executes(ctx -> presetList(ctx.getSource().getPlayerOrException(), 1))
                            .then(argument("page", IntegerArgumentType.integer(1))
                                    .executes(ctx -> presetList(ctx.getSource().getPlayerOrException(), integer(ctx, "page")))))
                    .then(literal("create").then(presetId.executes(ctx -> presetCreate(ctx, null))
                            .then(argument("name", StringArgumentType.greedyString())
                                    .executes(ctx -> presetCreate(ctx, StringArgumentType.getString(ctx, "name"))))))
                    .then(literal("apply").then(target().then(argument("preset", ResourceLocationArgument.id())
                            .suggests((ctx, builder) -> SharedSuggestionProvider.suggestResource(
                                    NpcPresets.all().stream().map(NpcPreset::id), builder))
                            .executes(ctx -> withNpc(ctx, (player, target) -> report(player, NpcPresetActions.apply(player, target,
                                    NpcPresets.find(ResourceLocationArgument.getId(ctx, "preset"))))))))));
            var charterPreset = argument("preset", ResourceLocationArgument.id()).suggests((ctx, builder) ->
                    SharedSuggestionProvider.suggestResource(
                            NpcPresets.all().stream().filter(p -> p.charter().isPresent()).map(NpcPreset::id), builder));
            npc.then(literal("charter")
                    .then(literal("list").executes(ctx -> charterList(ctx.getSource().getPlayerOrException(), null))
                            .then(argument("city", UuidArgument.uuid())
                                    .executes(ctx -> charterList(ctx.getSource().getPlayerOrException(), UuidArgument.getUuid(ctx, "city")))))
                    .then(literal("buy").then(charterPreset.executes(NpcCommands::charterBuy)))
                    .then(literal("place").then(charterTarget(false)
                            .executes(ctx -> charterPlace(ctx, null))
                            .then(argument("name", StringArgumentType.greedyString())
                                    .executes(ctx -> charterPlace(ctx, StringArgumentType.getString(ctx, "name"))))))
                    .then(literal("release").then(charterTarget(true).executes(NpcCommands::charterRelease))));
            dispatcher.register(literal("economy").then(npc));
        });
    }

    private static RequiredArgumentBuilder<CommandSourceStack, UUID> target() {
        return argument("npc", UuidArgument.uuid()).suggests((ctx, builder) -> {
            var player = ctx.getSource().getPlayer();
            if (player == null) return builder.buildFuture();
            return SharedSuggestionProvider.suggest(player.serverLevel()
                    .getEntitiesOfClass(RegnumNpc.class, player.getBoundingBox().inflate(6), npc -> Npcs.nearby(player, npc))
                    .stream().map(RegnumNpc::getStringUUID), builder);
        });
    }

    private static RequiredArgumentBuilder<CommandSourceStack, Integer> slot() {
        return argument("slot", IntegerArgumentType.integer(1, NpcMerchants.OFFER_LIMIT));
    }

    private static RequiredArgumentBuilder<CommandSourceStack, UUID> stock(boolean deposit) {
        return target().then(slot().then(argument("amount", IntegerArgumentType.integer(1, NpcMerchants.STOCK_LIMIT))
                .executes(ctx -> withNpc(ctx, (player, npc) -> result(player, NpcMerchants.transferStock(player, npc,
                        integer(ctx, "slot"), integer(ctx, "amount"), deposit))))));
    }

    private static RequiredArgumentBuilder<CommandSourceStack, UUID> funds(boolean deposit) {
        return target().then(argument("amount", LongArgumentType.longArg(1)).executes(ctx ->
                withNpc(ctx, (player, npc) -> result(player, NpcMerchants.transferFunds(player, npc, coins(ctx, "amount"), deposit)))));
    }

    private static int offer(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        return withNpc(context, (player, target) -> result(player, NpcMerchants.offer(player, target,
                integer(context, "quantity"), coins(context, "ask"), coins(context, "bid"))));
    }

    private static int create(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var player = context.getSource().getPlayerOrException();
        var role = NpcRole.find(ResourceLocationArgument.getId(context, "role"));
        var npc = Npcs.create(player, role, StringArgumentType.getString(context, "name"));
        if (npc == null) return fail(player, "create_failed");
        player.sendSystemMessage(text("created", npc.getName(), copyId(npc)));
        return 1;
    }

    private static int presetCreate(CommandContext<CommandSourceStack> context, String name) throws CommandSyntaxException {
        var player = context.getSource().getPlayerOrException();
        return report(player, NpcPresetActions.create(player, NpcPresets.find(ResourceLocationArgument.getId(context, "preset")), name));
    }

    private static int report(ServerPlayer player, NpcPresetActions.Outcome outcome) {
        outcome.messages().forEach(player::sendSystemMessage);
        return outcome.success() ? 1 : 0;
    }

    private static final int PRESET_PAGE = 8;

    /** Presets the caller could place where they stand. Each row prepares the create command. */
    static int presetList(ServerPlayer player, int page) {
        var presets = NpcPresetActions.placeable(player);
        if (presets.isEmpty()) return fail(player, "preset.list.none");
        int pages = Math.ceilDiv(presets.size(), PRESET_PAGE);
        int current = Math.min(page, pages);
        player.sendSystemMessage(text("preset.list.title", presets.size()));
        for (int i = (current - 1) * PRESET_PAGE; i < Math.min(current * PRESET_PAGE, presets.size()); i++) {
            var preset = presets.get(i);
            String command = "/economy npc preset create " + preset.id() + " ";
            Component name = preset.name().copy().withStyle(style -> style.withColor(ChatFormatting.GOLD).withUnderlined(true)
                    .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, command))
                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                            text("preset.list.hint", Component.literal(preset.id().toString())))));
            player.sendSystemMessage(preset.role().usesMerchantStock()
                    ? text("preset.list.row", name, preset.role().label(), preset.catalogue().size())
                    : text("preset.list.row_service", name, preset.role().label()));
        }
        if (pages > 1) player.sendSystemMessage(text("preset.list.page", current, pages));
        return 1;
    }

    private static int remove(ServerPlayer player, RegnumNpc npc) {
        if (!Npcs.canRemove(player, npc)) return fail(player, "result.permission");
        var result = NpcMerchants.clearForRemoval(player, npc);
        if (result != NpcMerchants.Result.SUCCESS) return result(player, result);
        npc.discard();
        player.sendSystemMessage(text("removed", npc.getName()));
        return 1;
    }

    private static RequiredArgumentBuilder<CommandSourceStack, UUID> charterTarget(boolean placed) {
        return argument("charter", UuidArgument.uuid()).suggests((ctx, builder) -> {
            var player = ctx.getSource().getPlayer();
            if (player == null) return builder.buildFuture();
            var city = NationsAccess.cityAt(player.serverLevel(), player.blockPosition());
            if (city == null) return builder.buildFuture();
            return SharedSuggestionProvider.suggest(NpcCharters.forCity(player.server, city.id()).stream()
                    .filter(entry -> placed ? entry.placed() != null && !NpcCharters.isNpcLoaded(player.server, entry.placed())
                            : entry.placed() == null)
                    .map(entry -> entry.id().toString()), builder);
        });
    }

    private static int charterList(ServerPlayer player, UUID requestedCity) {
        if (!Npcs.canAct(player)) return fail(player, "result.permission");
        UUID cityId = requestedCity;
        String cityName;
        if (cityId == null) {
            var city = NationsAccess.cityAt(player.serverLevel(), player.blockPosition());
            if (city == null) return fail(player, "charter.result.wrong_city");
            cityId = city.id();
            cityName = city.name();
        } else {
            var snap = dev.sakhno.regnum.nations.api.v1.NationsApi.get(player.server).city(cityId);
            if (!snap.valid() || snap.value().isEmpty()) return fail(player, "charter.result.invalid");
            cityName = snap.value().get().name();
        }
        if (!NationsAccess.permits(player, cityId, EconomyPermission.ECONOMY_VIEW_TREASURY)) {
            return fail(player, "charter.result.permission");
        }
        var charters = NpcCharters.forCity(player.server, cityId);
        player.sendSystemMessage(text("charter.list.title", cityName, charters.size(), NpcCharters.cityCap(player.server)));
        if (charters.isEmpty()) {
            player.sendSystemMessage(text("charter.list.empty"));
            return 1;
        }
        for (var entry : charters) {
            var preset = NpcPresets.find(entry.preset());
            Component presetName = preset == null ? Component.literal(entry.preset().toString()) : preset.name();
            String id = entry.id().toString();
            String cmd = entry.placed() == null ? "/economy npc charter place " + id
                    : "/economy npc charter release " + id;
            Component idLink = Component.literal(id).withStyle(style -> style.withColor(ChatFormatting.GOLD).withUnderlined(true)
                    .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, cmd))
                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                            text(entry.placed() == null ? "charter.list.place_hint" : "charter.list.release_hint"))));
            Component state = entry.placed() == null ? text("charter.state.unplaced")
                    : text(NpcCharters.isNpcLoaded(player.server, entry.placed()) ? "charter.state.placed" : "charter.state.not_loaded");
            player.sendSystemMessage(text("charter.list.row", presetName, state, idLink));
        }
        return 1;
    }

    private static int charterBuy(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var player = context.getSource().getPlayerOrException();
        var city = NationsAccess.cityAt(player.serverLevel(), player.blockPosition());
        if (city == null) return fail(player, "charter.result.wrong_city");
        var presetId = ResourceLocationArgument.getId(context, "preset");
        var outcome = NpcCharters.buy(player, city.id(), presetId);
        if (outcome.result() != NpcCharters.Result.SUCCESS) {
            player.sendSystemMessage(outcome.result().message());
            return 0;
        }
        var preset = NpcPresets.find(presetId);
        Component name = preset == null ? Component.literal(presetId.toString()) : preset.name();
        String id = outcome.charterId().toString();
        Component idLink = Component.literal(id).withStyle(style -> style.withColor(ChatFormatting.GOLD).withUnderlined(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/economy npc charter place " + id)));
        player.sendSystemMessage(text("charter.bought", name, idLink));
        return 1;
    }

    private static int charterPlace(CommandContext<CommandSourceStack> context, String name) throws CommandSyntaxException {
        var player = context.getSource().getPlayerOrException();
        return report(player, NpcPresetActions.placeCharter(player, UuidArgument.getUuid(context, "charter"), name));
    }

    private static int charterRelease(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var player = context.getSource().getPlayerOrException();
        var result = NpcCharters.release(player, UuidArgument.getUuid(context, "charter"));
        player.sendSystemMessage(result.message());
        return result == NpcCharters.Result.SUCCESS ? 1 : 0;
    }

    private static int info(ServerPlayer player, RegnumNpc npc) {
        player.sendSystemMessage(text("info", npc.getName(), npc.roleLabel(), copyId(npc)));
        if (npc.role().isSystemBuyer()) {
            player.sendSystemMessage(SystemBuyers.budgetSummary(player));
        } else if (npc.role().usesMerchantStock() && Npcs.canManageStock(player, npc)) {
            var catalog = NpcMerchants.catalog(player, npc);
            if (!catalog.available()) return fail(player, "result.unavailable");
            player.sendSystemMessage(text("info.funds", Long.toString(catalog.funds())));
            for (int i = 0; i < catalog.goods().size(); i++) {
                var quote = catalog.goods().get(i);
                player.sendSystemMessage(text("info.goods", i + 1, quote.item().getHoverName(), quote.quantity(), quote.stock(),
                        Long.toString(quote.ask()), Long.toString(quote.bid())));
            }
        }
        return 1;
    }

    private static final int LIST_PAGE = 8;

    /** Escrow the caller can settle. Never settles or deletes anything; "not loaded" is not "deleted". */
    static int list(ServerPlayer player, int page) {
        var records = NpcMerchants.settleable(player);
        if (records == null) return fail(player, "result.unavailable");
        player.sendSystemMessage(text("list.title", records.size()));
        if (records.isEmpty()) {
            player.sendSystemMessage(text("list.empty"));
            return 1;
        }
        int pages = Math.ceilDiv(records.size(), LIST_PAGE);
        int current = Math.min(page, pages);
        for (int i = (current - 1) * LIST_PAGE; i < Math.min(current * LIST_PAGE, records.size()); i++) {
            var record = records.get(i);
            String id = record.npc().toString();
            Component uuid = Component.literal(id).withStyle(style -> style.withColor(ChatFormatting.GOLD).withUnderlined(true)
                    .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/economy npc settle " + id))
                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, text("list.settle_hint"))));
            player.sendSystemMessage(text("list.row", uuid, record.listings(), record.stock(), Long.toString(record.funds()),
                    text(loaded(player, record.npc()) ? "list.loaded" : "list.not_loaded"),
                    text(record.city() == null ? "list.wilderness" : "list.city")));
        }
        if (pages > 1) player.sendSystemMessage(text("list.page", current, pages));
        return 1;
    }

    static boolean loaded(ServerPlayer player, UUID npc) {
        for (var level : player.server.getAllLevels()) {
            if (level.getEntity(npc) instanceof RegnumNpc) return true;
        }
        return false;
    }

    static Component copyId(RegnumNpc npc) {
        return Component.literal(npc.getStringUUID()).withStyle(style -> style.withClickEvent(
                new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, npc.getStringUUID())));
    }

    private interface NpcCommand {
        int run(ServerPlayer player, RegnumNpc npc);
    }

    private static int withNpc(CommandContext<CommandSourceStack> context, NpcCommand command) throws CommandSyntaxException {
        var player = context.getSource().getPlayerOrException();
        if (!(player.serverLevel().getEntity(UuidArgument.getUuid(context, "npc")) instanceof RegnumNpc npc)
                || !Npcs.nearby(player, npc)) return fail(player, "result.unavailable");
        return command.run(player, npc);
    }

    private static int fail(ServerPlayer player, String key) {
        player.sendSystemMessage(text(key));
        return 0;
    }

    private static int result(ServerPlayer player, NpcMerchants.Result result) {
        player.sendSystemMessage(result.message());
        return result == NpcMerchants.Result.SUCCESS ? 1 : 0;
    }

    private static int integer(CommandContext<CommandSourceStack> context, String name) {
        return IntegerArgumentType.getInteger(context, name);
    }

    private static long coins(CommandContext<CommandSourceStack> context, String name) {
        return LongArgumentType.getLong(context, name);
    }
}
