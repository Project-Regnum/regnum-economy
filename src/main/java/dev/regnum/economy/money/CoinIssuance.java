package dev.regnum.economy.money;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.regnum.economy.RegnumEconomy;
import dev.regnum.economy.integration.AuthAccess;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleFactory;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleRegistry;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameRules;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

public final class CoinIssuance {
    /** {@code ledger} is true when the grant was also written to the ledger (this build and later). */
    private record Receipt(String actor, long time, long amount, boolean ledger) {
        private static final Codec<Receipt> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.STRING.fieldOf("actor").forGetter(Receipt::actor),
                Codec.LONG.fieldOf("time").forGetter(Receipt::time),
                Codec.LONG.validate(amount -> amount > 0 ? DataResult.success(amount)
                        : DataResult.error(() -> "Invalid issuance amount")).fieldOf("amount").forGetter(Receipt::amount),
                // Optional, so receipts written by older builds still load (as not yet in the ledger).
                Codec.BOOL.optionalFieldOf("ledger", false).forGetter(Receipt::ledger)
        ).apply(instance, Receipt::new));
    }

    private static final AttachmentType<List<Receipt>> RECEIPTS = AttachmentRegistry.<List<Receipt>>builder()
            .persistent(Receipt.CODEC.listOf()).copyOnDeath().buildAndRegister(RegnumEconomy.id("issuance"));
    private static final GameRules.Key<GameRules.BooleanValue> ENABLED = GameRuleRegistry.register(
            "regnumEconomyIssuanceEnabled", GameRules.Category.MISC, GameRuleFactory.createBooleanRule(false));
    private static final GameRules.Key<GameRules.IntegerValue> PER_GRANT = GameRuleRegistry.register(
            "regnumEconomyIssuanceMaxGrant", GameRules.Category.MISC, GameRuleFactory.createIntRule(1_000_000, 0));
    private static final GameRules.Key<GameRules.IntegerValue> PER_DAY = GameRuleRegistry.register(
            "regnumEconomyIssuanceDailyPlayerLimit", GameRules.Category.MISC, GameRuleFactory.createIntRule(10_000_000, 0));

    private CoinIssuance() {
    }

    static void register() {
        WalletPersistence.registerPlayerState(player -> {
            List<Receipt> before = player.getAttached(RECEIPTS);
            return () -> player.setAttached(RECEIPTS, before);
        });
    }

    /** Same validation for grant and take: an online, signed-in, idle target and a valid operator. */
    private static boolean invalidTarget(CommandSourceStack source, ServerPlayer player) {
        return !source.hasPermission(2) || !player.getServer().isSameThread()
                || !WalletPersistence.available(player.getServer()) || !player.isAlive()
                || player.hasDisconnected() || player.containerMenu != player.inventoryMenu
                || player.isSpectator() || !AuthAccess.permits(player)
                || player.getServer().getPlayerList().getPlayer(player.getUUID()) != player
                || source.getServer() != player.getServer()
                || source.getEntity() instanceof ServerPlayer actor && (!AuthAccess.permits(actor) || actor.hasDisconnected())
                || !player.containerMenu.getCarried().isEmpty();
    }

    static String actor(CommandSourceStack source) {
        return source.getEntity() == null ? source.getTextName() : source.getEntity().getStringUUID();
    }

    public static String issue(CommandSourceStack source, ServerPlayer player, long amount) {
        if (invalidTarget(source, player)) {
            return "invalid";
        }
        var rules = player.getServer().getGameRules();
        if (!rules.getBoolean(ENABLED)) {
            return "issuance_disabled";
        }
        if (amount < 1 || amount > rules.getInt(PER_GRANT)) {
            return "issuance_limit";
        }
        List<Receipt> previous = player.getAttachedOrElse(RECEIPTS, List.of());
        long day = LocalDate.now(ZoneOffset.UTC).toEpochDay();
        long issuedToday = 0;
        for (Receipt receipt : previous) {
            if (Math.floorDiv(receipt.time(), 86_400_000L) == day) {
                if (receipt.amount() > Long.MAX_VALUE - issuedToday) {
                    return "issuance_limit";
                }
                issuedToday += receipt.amount();
            }
        }
        if (amount > (long) rules.getInt(PER_DAY) - issuedToday) {
            return "issuance_limit";
        }
        long balance = CoinBalances.get(player);
        if (amount > Long.MAX_VALUE - balance) {
            return "capacity";
        }
        String actor = actor(source);
        // The daily limit only needs today's receipts. Older receipts are dropped once their history
        // is in the ledger; receipts from before the ledger existed are archived to it first.
        List<Receipt> receipts = new ArrayList<>();
        try (var operation = WalletPersistence.begin(player)) {
            for (Receipt receipt : previous) {
                if (Math.floorDiv(receipt.time(), 86_400_000L) == day) {
                    receipts.add(receipt);
                } else if (!receipt.ledger()) {
                    operation.record("issuance_archive", Ledger.MINT, Ledger.player(player.getUUID()), receipt.amount(),
                            receipt.actor(), "historical grant at " + java.time.Instant.ofEpochMilli(receipt.time())
                                    + "; recorded for history, no copper moved now");
                }
            }
            receipts.add(new Receipt(actor, System.currentTimeMillis(), amount, true));
            player.setAttached(RECEIPTS, List.copyOf(receipts));
            CoinBalances.set(player, balance + amount);
            operation.record("grant", Ledger.MINT, Ledger.player(player.getUUID()), amount, actor, "");
            if (!operation.commit()) return "save_failed";
        }
        LogUtils.getLogger().info("Currency issuance: actor={}, recipient={}, amount={}", actor, player.getUUID(), amount);
        return null;
    }

    /** Destroy copper from an online wallet. Never takes more than the balance. */
    public static String take(CommandSourceStack source, ServerPlayer player, long amount) {
        if (invalidTarget(source, player)) {
            return "invalid";
        }
        long balance = CoinBalances.get(player);
        if (amount < 1 || amount > balance) {
            return "take_funds";
        }
        String actor = actor(source);
        try (var operation = WalletPersistence.begin(player)) {
            CoinBalances.set(player, balance - amount);
            operation.record("take", Ledger.player(player.getUUID()), Ledger.BURN, amount, actor, "");
            if (!operation.commit()) return "save_failed";
        }
        LogUtils.getLogger().info("Currency take: actor={}, target={}, amount={}", actor, player.getUUID(), amount);
        return null;
    }
}
