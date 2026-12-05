package dev.regnum.economy.market;

import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Per-player token bucket for market and treasury actions that write the journal.
 *
 * <p>A player may make a burst of {@link #BURST} actions, then {@link #PER_SECOND} per second.
 * Callers always answer a limited request (chat message or a treasury reply), so nothing is
 * silently dropped and the client never waits for a reply that will not come.
 */
public final class ActionLimiter {
    public static final int BURST = 6;
    public static final double PER_SECOND = 3.0;
    private static final Map<UUID, Bucket> BUCKETS = new HashMap<>();

    private static final class Bucket {
        double tokens = BURST;
        long updated = System.nanoTime();
    }

    private ActionLimiter() {
    }

    static void register() {
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> BUCKETS.remove(handler.player.getUUID()));
    }

    /** Consume one action for this player, or return false if they must wait. Server thread only. */
    public static boolean allow(ServerPlayer player) {
        long now = System.nanoTime();
        Bucket bucket = BUCKETS.computeIfAbsent(player.getUUID(), ignored -> new Bucket());
        bucket.tokens = Math.min(BURST, bucket.tokens + (now - bucket.updated) / 1e9 * PER_SECOND);
        bucket.updated = now;
        if (bucket.tokens < 1) return false;
        bucket.tokens -= 1;
        return true;
    }

    /** Test support: forget a player's history. */
    public static void reset(ServerPlayer player) {
        BUCKETS.remove(player.getUUID());
    }
}
