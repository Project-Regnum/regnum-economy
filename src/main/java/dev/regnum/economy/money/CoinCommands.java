package dev.regnum.economy.money;

import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.logging.LogUtils;
import dev.regnum.economy.integration.AuthAccess;
import dev.regnum.economy.trade.Trades;
import java.time.Instant;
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
                    .then(literal("debit")
                            .then(argument("player", EntityArgument.player())
                                    .then(argument("amount", LongArgumentType.longArg(1))
                                            .executes(CoinCommands::debit)))));
        });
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

    private static int debit(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var source = context.getSource();
        var server = source.getServer();
        var actor = source.getEntity();
        if (!source.hasPermission(2) || actor instanceof ServerPlayer player
                && (player.hasDisconnected() || !AuthAccess.permits(player))) return debitFailure(source, "permission");
        if (!WalletPersistence.canBegin(server)) return debitFailure(source, "unavailable");
        ServerPlayer target = EntityArgument.getPlayer(context, "player");
        long amount = LongArgumentType.getLong(context, "amount");
        if (target.getServer() != server || server.getPlayerList().getPlayer(target.getUUID()) != target
                || target.hasDisconnected() || !target.isAlive() || target.isSpectator()
                || !AuthAccess.permits(target)) return debitFailure(source, "target");
        if (Trades.hasActiveTrade(target) || target.containerMenu != target.inventoryMenu
                || !target.inventoryMenu.getCarried().isEmpty() || !target.inventoryMenu.getCraftSlots().isEmpty()) {
            return debitFailure(source, "busy");
        }
        long before = CoinBalances.get(target);
        if (amount > before) return debitFailure(source, "funds");
        boolean committed;
        try (var operation = WalletPersistence.begin(target)) {
            committed = CoinBalances.debit(target, amount) && operation.commit();
        } catch (RuntimeException failure) {
            LogUtils.getLogger().error("Administrative wallet debit failed", failure);
            committed = false;
        }
        boolean available = WalletPersistence.available(server);
        if (!committed) return debitFailure(source, available ? "save_failed" : "unavailable");

        long after = before - amount;
        String actorName = actor instanceof ServerPlayer player ? player.getGameProfile().getName() : source.getTextName();
        LogUtils.getLogger().info("Currency debit: timestamp={}, actor={}, actorUuid={}, target={}, targetUuid={}, copper={}, before={}, after={}",
                Instant.now(), actorName, actor == null ? null : actor.getUUID(),
                target.getGameProfile().getName(), target.getUUID(), amount, before, after);
        try {
            source.sendSuccess(() -> Component.translatable("message.regnum-economy.debit.sent", Long.toString(amount),
                    target.getDisplayName(), Long.toString(after)), false);
            if (actor != target) {
                target.sendSystemMessage(Component.translatable("message.regnum-economy.debit.received", Long.toString(amount)));
            }
            if (!available) source.sendSystemMessage(Component.translatable("message.regnum-economy.debit.recovery_pending"));
        } catch (RuntimeException failure) {
            LogUtils.getLogger().warn("Committed debit for {} could not deliver feedback", target.getUUID(), failure);
        }
        return 1;
    }

    private static int debitFailure(CommandSourceStack source, String reason) {
        source.sendFailure(Component.translatable("message.regnum-economy.debit." + reason));
        return 0;
    }
}
