package dev.regnum.economy.market;

import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActionLimiterTest {
    @Test
    void burstExhaustsThenRefillsAtConfiguredRate() {
        UUID player = UUID.randomUUID();
        long t0 = 1_000_000_000L;
        try {
            for (int i = 0; i < ActionLimiter.BURST; i++) {
                assertTrue(ActionLimiter.allow(player, t0), "Burst action " + i + " should be allowed");
            }
            assertFalse(ActionLimiter.allow(player, t0), "Action beyond burst should be rejected");

            // Less than one token interval (~333ms) is still rejected.
            assertFalse(ActionLimiter.allow(player, t0 + 200_000_000L));

            // After 400ms (> 1/3s), one token has refilled.
            long t1 = t0 + 400_000_000L;
            assertTrue(ActionLimiter.allow(player, t1));
            assertFalse(ActionLimiter.allow(player, t1));

            // Long idle refills up to BURST and no higher.
            long t2 = t1 + 60_000_000_000L;
            for (int i = 0; i < ActionLimiter.BURST; i++) {
                assertTrue(ActionLimiter.allow(player, t2));
            }
            assertFalse(ActionLimiter.allow(player, t2));
        } finally {
            ActionLimiter.reset(player);
        }
    }

    @Test
    void playersHaveIndependentBucketsAndResetRestoresBurst() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        long t0 = 5_000_000_000L;
        try {
            for (int i = 0; i < ActionLimiter.BURST; i++) {
                assertTrue(ActionLimiter.allow(a, t0));
            }
            assertFalse(ActionLimiter.allow(a, t0));
            assertTrue(ActionLimiter.allow(b, t0), "Another player's bucket must remain full");

            // Backwards clock must not break or drain tokens.
            assertTrue(ActionLimiter.allow(b, t0 - 1_000_000_000L));

            ActionLimiter.reset(a);
            assertTrue(ActionLimiter.allow(a, t0), "Reset must restore full burst");
        } finally {
            ActionLimiter.reset(a);
            ActionLimiter.reset(b);
        }
    }
}
