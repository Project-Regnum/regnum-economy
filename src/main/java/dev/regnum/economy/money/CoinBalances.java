package dev.regnum.economy.money;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.regnum.economy.RegnumEconomy;
import com.mojang.logging.LogUtils;
import dev.regnum.economy.integration.AuthAccess;
import dev.regnum.economy.market.PendingPenalties;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleFactory;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameRules;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class CoinBalances {
    private record LegacyBalance(int copper, int silver, int gold) {
        private static final Codec<Integer> COUNT = Codec.intRange(0, Integer.MAX_VALUE);
        private static final Codec<LegacyBalance> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                COUNT.fieldOf("copper").forGetter(LegacyBalance::copper),
                COUNT.fieldOf("silver").forGetter(LegacyBalance::silver),
                COUNT.fieldOf("gold").forGetter(LegacyBalance::gold)
        ).apply(instance, LegacyBalance::new));

        private long value() {
            return copper + (long) silver * Denomination.SILVER.copperValue()
                    + (long) gold * Denomination.GOLD.copperValue();
        }
    }

    private static final Codec<Long> NONNEGATIVE_BALANCE = Codec.LONG.validate(value -> value >= 0
            ? DataResult.success(value) : DataResult.error(() -> "Coin balance cannot be negative"));

    // Keep the attachment ID and read the old pouch format so existing worlds retain their balances.
    private static final AttachmentType<Long> BALANCE = AttachmentRegistry.<Long>builder()
            .persistent(Codec.withAlternative(NONNEGATIVE_BALANCE, LegacyBalance.CODEC, LegacyBalance::value))
            .copyOnDeath()
            .buildAndRegister(RegnumEconomy.id("pouch"));

    private static final GameRules.Key<GameRules.IntegerValue> KILL_REWARD_PERCENT = GameRuleRegistry.register(
            "regnumEconomyDeathDropPercent", GameRules.Category.DROPS, GameRuleFactory.createIntRule(10, 0, 100));

    private static final Map<UUID, ServerPlayer> SYNCED = new HashMap<>();

    public enum TransferResult {
        SUCCESS,
        SAME_PLAYER,
        INSUFFICIENT_FUNDS,
        RECIPIENT_LIMIT,
        SAVE_FAILED
    }

    private CoinBalances() {
    }

    public static void register() {
        DungeonRewards.register();
        WalletPersistence.registerPlayerState(player -> {
            Long before = player.getAttached(BALANCE);
            return () -> player.setAttached(BALANCE, before);
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> syncAfterLogin(handler.player));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
                SYNCED.remove(handler.player.getUUID(), handler.player));
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTickCount() % 20 == 0) {
                for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                    syncAfterLogin(player);
                }
            }
        });
    }

    private static void syncAfterLogin(ServerPlayer player) {
        if (!AuthAccess.permits(player)) {
            if (SYNCED.remove(player.getUUID()) != null) {
                BalancePayload.hideFrom(player);
            }
            return;
        }
        if (SYNCED.put(player.getUUID(), player) == player) {
            return;
        }
        BalancePayload.sendTo(player);
    }

    static void set(ServerPlayer player, long amount) {
        if (!player.getServer().isSameThread() || !WalletPersistence.changing(player) || amount < 0) {
            throw new IllegalStateException("Invalid wallet mutation");
        }
        player.setAttached(BALANCE, amount);
    }

    public static long get(ServerPlayer player) {
        return player.getAttachedOrElse(BALANCE, 0L);
    }

    public static void sync(ServerPlayer player) {
        if (AuthAccess.permits(player)) BalancePayload.sendTo(player);
        else BalancePayload.hideFrom(player);
        player.containerMenu.broadcastChanges();
    }

    public static boolean credit(ServerPlayer player, long amount) {
        long balance = get(player);
        if (!WalletPersistence.changing(player) || !WalletPersistence.available(player.getServer())
                || amount < 1 || amount > Long.MAX_VALUE - balance) {
            return false;
        }
        set(player, balance + amount);
        return true;
    }

    public static boolean debit(ServerPlayer player, long amount) {
        long balance = get(player);
        if (!WalletPersistence.changing(player) || !WalletPersistence.available(player.getServer())
                || amount < 1 || amount > balance) {
            return false;
        }
        set(player, balance - amount);
        return true;
    }

    public static TransferResult transfer(ServerPlayer from, ServerPlayer to, long amount) {
        return transfer(from, to, amount, "transfer", "");
    }

    /** Move copper between two online wallets in one journaled operation, recorded as {@code type}. */
    public static TransferResult transfer(ServerPlayer from, ServerPlayer to, long amount, String type, String context) {
        if (from.getServer() != to.getServer() || !WalletPersistence.available(from.getServer())) {
            return TransferResult.INSUFFICIENT_FUNDS;
        }
        if (from.getUUID().equals(to.getUUID())) {
            return TransferResult.SAME_PLAYER;
        }
        long available = get(from);
        if (amount < 1 || amount > available) {
            return TransferResult.INSUFFICIENT_FUNDS;
        }
        long recipientBalance = get(to);
        if (amount > Long.MAX_VALUE - recipientBalance) {
            return TransferResult.RECIPIENT_LIMIT;
        }

        if (!from.containerMenu.getCarried().isEmpty() || !to.containerMenu.getCarried().isEmpty()) {
            return TransferResult.SAVE_FAILED;
        }
        try (var operation = WalletPersistence.begin(from, to)) {
            set(from, available - amount);
            set(to, recipientBalance + amount);
            operation.record(type, Ledger.player(from.getUUID()), Ledger.player(to.getUUID()), amount, from.getStringUUID(), context);
            return operation.commit() ? TransferResult.SUCCESS : TransferResult.SAVE_FAILED;
        }
    }

    public static boolean exchange(ServerPlayer first, long firstOffer, ServerPlayer second, long secondOffer) {
        long firstBalance = get(first);
        long secondBalance = get(second);
        if (first.getUUID().equals(second.getUUID()) || first.getServer() != second.getServer()
                || !WalletPersistence.available(first.getServer())
                || !WalletPersistence.changing(first) || !WalletPersistence.changing(second)
                || firstOffer < 0 || secondOffer < 0
                || firstOffer > firstBalance || secondOffer > secondBalance) {
            return false;
        }
        long firstRemaining = firstBalance - firstOffer;
        long secondRemaining = secondBalance - secondOffer;
        if (secondOffer > Long.MAX_VALUE - firstRemaining || firstOffer > Long.MAX_VALUE - secondRemaining) {
            return false;
        }

        if (firstOffer != secondOffer) {
            set(first, firstRemaining + secondOffer);
            set(second, secondRemaining + firstOffer);
        }
        return true;
    }

    /**
     * Fixes the penalty when the victim dies and settles it exactly once.
     *
     * <p>Vanilla does not close a dying player's menu, and player files do not contain cursor or
     * crafting-grid items. The victim's menu is closed first, so those items join the normal death
     * drops. If the killer cannot receive now, the victim is still debited immediately and the
     * killer is paid later from a persisted pending penalty.
     */
    public static void rewardKiller(ServerPlayer victim) {
        if (!(victim.getKillCredit() instanceof ServerPlayer killer) || killer == victim
                || killer.getUUID().equals(victim.getUUID())
                || !AuthAccess.permits(victim) || !AuthAccess.permits(killer)) {
            return;
        }

        int percent = victim.level().getGameRules().getInt(KILL_REWARD_PERCENT);
        long balance = get(victim);
        long reward = balance / 100 * percent + balance % 100 * percent / 100;
        if (reward < 1 || !WalletPersistence.available(victim.getServer())) {
            return;
        }
        try {
            if (victim.containerMenu != victim.inventoryMenu || !victim.containerMenu.getCarried().isEmpty()
                    || !victim.inventoryMenu.getCraftSlots().isEmpty()) {
                victim.closeContainer();
            }
            if (PendingPenalties.canReceive(killer) && reward <= Long.MAX_VALUE - get(killer)) {
                if (transfer(victim, killer, reward, "death_penalty", "killed by " + killer.getGameProfile().getName())
                        == TransferResult.SUCCESS) {
                    killer.sendSystemMessage(Component.translatable("message.regnum-economy.kill.reward",
                            Long.toString(reward), victim.getDisplayName()));
                    victim.sendSystemMessage(Component.translatable("message.regnum-economy.kill.loss",
                            Long.toString(reward), killer.getDisplayName()));
                } else {
                    LogUtils.getLogger().error("Death penalty of {} from {} to {} could not be saved",
                            reward, victim.getUUID(), killer.getUUID());
                }
                return;
            }
            if (PendingPenalties.defer(victim, killer, reward)) {
                victim.sendSystemMessage(Component.translatable("message.regnum-economy.kill.loss",
                        Long.toString(reward), killer.getDisplayName()));
                killer.sendSystemMessage(Component.translatable("message.regnum-economy.kill.pending", Long.toString(reward)));
            } else {
                LogUtils.getLogger().error("Death penalty of {} from {} to {} could not be recorded",
                        reward, victim.getUUID(), killer.getUUID());
            }
        } catch (RuntimeException failure) {
            // Never let an economy failure interrupt vanilla death handling.
            LogUtils.getLogger().error("Death penalty for {} failed; no copper moved", victim.getUUID(), failure);
        }
    }
}
