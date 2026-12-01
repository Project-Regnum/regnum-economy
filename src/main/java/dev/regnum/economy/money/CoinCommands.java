package dev.regnum.economy.money;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.logging.LogUtils;
import dev.regnum.economy.integration.AuthAccess;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.HoverEvent;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.EntityArgument;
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
                    .then(literal("history").requires(source -> source.hasPermission(2))
                            .then(argument("player", EntityArgument.player())
                                    .executes(context -> history(context.getSource(), EntityArgument.getPlayer(context, "player"), 1))
                                    .then(argument("page", IntegerArgumentType.integer(1))
                                            .executes(context -> history(context.getSource(), EntityArgument.getPlayer(context, "player"),
                                                    IntegerArgumentType.getInteger(context, "page")))))));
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
        if (signedOut(source)) {
            source.sendFailure(Component.translatable("message.regnum-economy.wallet.invalid"));
            return 0;
        }
        var server = source.getServer();
        Path directory = Ledger.directory(server);
        String account = Ledger.player(target.getUUID());
        String name = target.getGameProfile().getName();
        CompletableFuture.supplyAsync(() -> {
            try {
                return Ledger.history(directory, account, (page - 1) * HISTORY_PAGE, HISTORY_PAGE + 1);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }, Util.ioPool()).whenComplete((lines, failure) -> server.execute(() -> {
            if (failure != null) {
                LogUtils.getLogger().error("Could not read the economy ledger", failure);
                source.sendFailure(Component.translatable("message.regnum-economy.history.failed"));
                return;
            }
            showHistory(source, name, account, page, lines);
        }));
        return 1;
    }

    private static void showHistory(CommandSourceStack source, String name, String account, int page, List<Ledger.Line> lines) {
        source.sendSuccess(() -> Component.translatable("message.regnum-economy.history.title", name, page), false);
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
            String command = "/economy history " + name + " " + (page + 1);
            source.sendSuccess(() -> Component.translatable("message.regnum-economy.history.next").withStyle(style -> style
                    .withColor(ChatFormatting.GOLD).withUnderlined(true)
                    .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))), false);
        }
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
}
