package dev.regnum.economy.market;

import com.mojang.logging.LogUtils;
import dev.regnum.economy.integration.AuthAccess;
import dev.regnum.economy.money.CoinBalances;
import dev.regnum.economy.money.Ledger;
import dev.regnum.economy.money.WalletPersistence;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Death penalties that could not be paid to the killer at the moment of death.
 *
 * <p>The victim's copper is removed when they die, in the same journaled transaction that records
 * the debt in market data. The killer is credited later, in one transaction that also deletes the
 * record, so the amount moves exactly once even across disconnects, failed saves and restarts.
 */
public final class PendingPenalties {
    private PendingPenalties() {
    }

    static void register() {
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTickCount() % 20 == 0) settleAll(server);
        });
    }

    /** Whether a killer can receive copper now without checkpointing a cursor or crafting-grid item. */
    public static boolean canReceive(ServerPlayer player) {
        return player.isAlive() && !player.hasDisconnected() && AuthAccess.permits(player)
                && player.getServer().getPlayerList().getPlayer(player.getUUID()) == player
                && player.containerMenu.getCarried().isEmpty() && player.inventoryMenu.getCarried().isEmpty()
                && player.inventoryMenu.getCraftSlots().isEmpty();
    }

    /** Take {@code amount} from the victim now and owe it to the killer. Returns false if nothing changed. */
    public static boolean defer(ServerPlayer victim, ServerPlayer killer, long amount) {
        MarketData data = MarketData.get(victim.getServer());
        if (amount < 1 || !data.available()) return false;
        return data.transaction(victim, () -> {
            if (!CoinBalances.debit(victim, amount)) return 0;
            var penalty = new MarketData.Penalty(UUID.randomUUID(), victim.getUUID(),
                    victim.getGameProfile().getName(), killer.getUUID(), amount, System.currentTimeMillis());
            data.penalties.put(penalty.id(), penalty);
            Ledger.record(victim.getServer(), "death_penalty_hold", Ledger.player(victim.getUUID()), Ledger.penalty(penalty.id()),
                    amount, victim.getStringUUID(), "killed by " + killer.getGameProfile().getName());
            data.setDirty();
            return 1;
        }) == 1;
    }

    /** Copper owed to this killer and not yet paid. */
    public static long owedTo(MinecraftServer server, UUID killer) {
        return MarketData.get(server).penalties.values().stream()
                .filter(penalty -> penalty.killer().equals(killer)).mapToLong(MarketData.Penalty::amount).sum();
    }

    public static void settleAll(MinecraftServer server) {
        if (!WalletPersistence.available(server)) return;
        MarketData data = MarketData.get(server);
        if (!data.available() || data.penalties.isEmpty()) return;
        var killers = data.penalties.values().stream().map(MarketData.Penalty::killer).distinct().toList();
        for (UUID id : killers) {
            ServerPlayer killer = server.getPlayerList().getPlayer(id);
            if (killer != null && canReceive(killer)) settle(killer);
        }
    }

    /** Pay every penalty owed to an online killer in one transaction. */
    static boolean settle(ServerPlayer killer) {
        MarketData data = MarketData.get(killer.getServer());
        List<MarketData.Penalty> owed = new ArrayList<>();
        data.penalties.values().stream().filter(penalty -> penalty.killer().equals(killer.getUUID())).forEach(owed::add);
        if (owed.isEmpty() || !canReceive(killer)) return false;
        try {
            return data.transaction(killer, () -> {
                for (var penalty : owed) {
                    if (!CoinBalances.credit(killer, penalty.amount())) return 0;
                    data.penalties.remove(penalty.id());
                    Ledger.record(killer.getServer(), "death_penalty_settle", Ledger.penalty(penalty.id()),
                            Ledger.player(killer.getUUID()), penalty.amount(), killer.getStringUUID(), "victim " + penalty.victimName());
                    data.success(killer, Component.translatable("message.regnum-economy.kill.reward",
                            Long.toString(penalty.amount()), penalty.victimName()));
                }
                data.setDirty();
                return 1;
            }) == 1;
        } catch (RuntimeException failure) {
            LogUtils.getLogger().error("Could not settle pending death penalties for {}", killer.getUUID(), failure);
            return false;
        }
    }
}
