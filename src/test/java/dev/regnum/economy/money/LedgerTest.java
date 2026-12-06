package dev.regnum.economy.money;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LedgerTest {
    @TempDir
    Path dir;

    @Test
    void entryValidationAndClipping() {
        assertThrows(IllegalArgumentException.class, () -> new Ledger.Entry("grant", Ledger.MINT, "player:1", 0, "", ""));
        assertThrows(IllegalArgumentException.class, () -> new Ledger.Entry("grant", "player:1", "player:1", 10, "", ""));
        String longText = "x".repeat(250);
        var entry = new Ledger.Entry("trade", "player:1", "player:2", 50, longText, longText);
        assertEquals(160, entry.actor().length());
        assertEquals(160, entry.context().length());
    }

    @Test
    void parseHandlesValidAndCorruptLines() {
        UUID tx = UUID.randomUUID();
        String json = "{\"tx\":\"" + tx + "\",\"seq\":2,\"time\":1700000000000,\"type\":\"npc_tax\","
                + "\"source\":\"player:a\",\"destination\":\"treasury:city:b\",\"amount\":42,\"actor\":\"a\",\"context\":\"lot\"}";
        Ledger.Line parsed = Ledger.parse(json);
        assertEquals(tx, parsed.tx());
        assertEquals(2, parsed.seq());
        assertEquals("npc_tax", parsed.entry().type());
        assertEquals(42L, parsed.entry().amount());

        assertNull(Ledger.parse("{not valid json"));
        assertNull(Ledger.parse("{\"tx\":\"bad\",\"seq\":0,\"time\":0,\"type\":\"x\",\"source\":\"a\",\"destination\":\"b\",\"amount\":1,\"actor\":\"\",\"context\":\"\"}"));
    }

    @Test
    void historyOrdersNewestFirstSupportsTypeFilterAndMonthlyFlow() throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID city = UUID.randomUUID();
        String playerAcc = Ledger.player(p1);
        String cityAcc = Ledger.treasury("city", city);

        Path jan = dir.resolve("2026-01.jsonl");
        Path feb = dir.resolve("2026-02.jsonl");
        Files.writeString(jan, line(1, "grant", Ledger.MINT, playerAcc, 1000)
                + line(2, "npc_tax", playerAcc, cityAcc, 50), StandardCharsets.UTF_8);
        Files.writeString(feb, line(3, "grant", Ledger.MINT, playerAcc, 500)
                + line(4, "npc_charter", cityAcc, Ledger.BURN, 15000)
                + line(5, "legacy_archive", Ledger.MINT, playerAcc, 99999)
                + "{torn line without newline", StandardCharsets.UTF_8);

        var all = Ledger.history(dir, playerAcc, 0, 10);
        assertEquals(4, all.size());
        assertEquals(5, all.get(0).time());
        assertEquals(3, all.get(1).time());
        assertEquals(2, all.get(2).time());
        assertEquals(1, all.get(3).time());

        var grantsOnly = Ledger.history(dir, playerAcc, "grant", 0, 10);
        assertEquals(2, grantsOnly.size());
        assertEquals(3, grantsOnly.get(0).time());
        assertEquals(1, grantsOnly.get(1).time());

        var paged = Ledger.history(dir, playerAcc, null, 1, 2);
        assertEquals(2, paged.size());
        assertEquals(3, paged.get(0).time());
        assertEquals(2, paged.get(1).time());

        var febFlow = Ledger.monthlyFlow(dir, YearMonth.of(2026, 2));
        assertEquals(500L, febFlow.minted(), "Archive entries must not count toward minted flow");
        assertEquals(15000L, febFlow.burned());

        var emptyFlow = Ledger.monthlyFlow(dir, YearMonth.of(2025, 12));
        assertEquals(0L, emptyFlow.minted());
        assertEquals(0L, emptyFlow.burned());
    }

    @Test
    void playerDeltasSkipArchiveRecords() {
        var deltas = Ledger.playerDeltas(List.of(
                new Ledger.Entry("grant", Ledger.MINT, "player:a", 100, "", ""),
                new Ledger.Entry("trade", "player:a", "player:b", 40, "", ""),
                new Ledger.Entry("old_archive", Ledger.MINT, "player:a", 999, "", "")));
        assertEquals(60L, deltas.get("player:a"));
        assertEquals(40L, deltas.get("player:b"));
    }

    private static String line(long time, String type, String src, String dst, long amount) {
        return "{\"tx\":\"" + UUID.randomUUID() + "\",\"seq\":0,\"time\":" + time + ",\"type\":\"" + type
                + "\",\"source\":\"" + src + "\",\"destination\":\"" + dst + "\",\"amount\":" + amount
                + ",\"actor\":\"\",\"context\":\"\"}\n";
    }
}
