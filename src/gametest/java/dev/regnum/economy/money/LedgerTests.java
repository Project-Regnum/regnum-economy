package dev.regnum.economy.money;

import dev.regnum.economy.TestPlayers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.attachment.v1.AttachmentTarget;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

public final class LedgerTests implements FabricGameTest {
    private static List<Ledger.Line> records(ServerPlayer player) throws Exception {
        return Ledger.history(Ledger.directory(player.getServer()), Ledger.player(player.getUUID()), 0, 1000);
    }

    private static void issuance(GameTestHelper h, boolean enabled) {
        var server = h.getLevel().getServer();
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(),
                "gamerule regnumEconomyIssuanceEnabled " + enabled);
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "ledger")
    public void committedOperationsAreRecordedOnceAndRollbacksNever(GameTestHelper h) throws Exception {
        var server = h.getLevel().getServer();
        var player = TestPlayers.create(h);
        var source = server.createCommandSourceStack();
        issuance(h, true);
        try {
            h.assertTrue(CoinIssuance.issue(source, player, 500) == null, "Grant commits");
            try (var operation = WalletPersistence.begin(player)) {
                CoinBalances.credit(player, 50);
                operation.record("grant", Ledger.MINT, Ledger.player(player.getUUID()), 50, "test", "never committed");
            }
            var lines = records(player);
            h.assertTrue(lines.size() == 1 && lines.getFirst().entry().type().equals("grant")
                            && lines.getFirst().entry().amount() == 500 && lines.getFirst().entry().source().equals(Ledger.MINT)
                            && CoinBalances.get(player) == 500,
                    "Exactly one record for the committed grant and none for the rolled-back operation: " + lines);

            h.assertTrue(CoinIssuance.take(source, player, 501) != null && CoinBalances.get(player) == 500,
                    "Take never goes below zero");
            var weak = source.withPermission(0);
            h.assertTrue(CoinIssuance.take(weak, player, 1) != null && CoinBalances.get(player) == 500,
                    "Take requires permission level 2");
            h.assertTrue(CoinIssuance.take(source, player, 120) == null && CoinBalances.get(player) == 380, "Take destroys copper");
            lines = records(player);
            h.assertTrue(lines.size() == 2 && lines.getFirst().entry().type().equals("take")
                    && lines.getFirst().entry().destination().equals(Ledger.BURN), "History is newest first and take is recorded");
            h.assertTrue(Ledger.history(Ledger.directory(server), Ledger.player(player.getUUID()), 1, 1).getFirst().entry().type().equals("grant"),
                    "Paging skips newer records");

            // A failed journal write records nothing.
            var root = server.getWorldPath(LevelResource.ROOT);
            var directory = root.resolve("data");
            var backup = root.resolve("data-ledger-failure-fixture");
            Files.move(directory, backup);
            try {
                Files.createFile(directory);
                h.assertTrue(CoinIssuance.take(source, player, 10) != null, "Take fails when the journal cannot be written");
            } finally {
                Files.deleteIfExists(directory);
                Files.move(backup, directory);
            }
            h.assertTrue(records(player).size() == 2 && CoinBalances.get(player) == 380, "A failed save leaves no record");
        } finally {
            issuance(h, false);
        }
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "ledger")
    public void unrecordedWalletChangesAreStillCaptured(GameTestHelper h) throws Exception {
        var player = TestPlayers.create(h);
        try (var operation = WalletPersistence.begin(player)) {
            CoinBalances.set(player, 42);
            h.assertTrue(operation.commit(), "Test balance commits");
        }
        var lines = records(player);
        h.assertTrue(lines.size() == 1 && lines.getFirst().entry().type().equals("unclassified")
                        && lines.getFirst().entry().amount() == 42 && lines.getFirst().entry().source().equals(Ledger.UNKNOWN),
                "A code path without a record is captured as unclassified");
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "ledger")
    public void journalReplayAppendsExactlyOnceEvenAfterATornWrite(GameTestHelper h) throws Exception {
        var server = h.getLevel().getServer();
        var player = TestPlayers.create(h);
        try (var operation = WalletPersistence.begin(player)) {
            CoinBalances.set(player, 7);
            operation.record("grant", Ledger.MINT, Ledger.player(player.getUUID()), 7, "test", "fixture");
            h.assertTrue(operation.commit(), "Fixture commits");
        }
        var root = server.getWorldPath(LevelResource.ROOT);
        String playerPath = "playerdata/" + player.getStringUUID() + ".dat";
        var account = "player:" + UUID.randomUUID();
        var tx = UUID.randomUUID();
        long time = System.currentTimeMillis();
        var records = List.of(new Ledger.Entry("grant", Ledger.MINT, account, 3, "test", "one"),
                new Ledger.Entry("take", account, Ledger.BURN, 1, "test", "two"));
        var transaction = new CompoundTag();
        transaction.putInt("version", 2);
        transaction.putUUID("tx", tx);
        transaction.putLong("time", time);
        transaction.put("ledger", Ledger.save(records));
        var entries = new ListTag();
        var entry = new CompoundTag();
        entry.putString("path", playerPath);
        entry.put("data", NbtIo.readCompressed(root.resolve(playerPath), NbtAccounter.unlimitedHeap()));
        entries.add(entry);
        transaction.put("entries", entries);
        var journal = root.resolve("data/regnum_economy_transaction.dat");

        // Interrupted after the first record was appended and while the second was half written.
        Ledger.append(server, tx, time, records.subList(0, 1));
        var ledgerFile = Ledger.directory(server).resolve(java.time.YearMonth.now(java.time.ZoneOffset.UTC) + ".jsonl");
        Files.writeString(ledgerFile, "{\"tx\":\"" + tx + "\",\"seq\":1,\"ti", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        NbtIo.writeCompressed(transaction, journal);
        WalletPersistence.recover(server);
        // A second startup finds no journal and changes nothing.
        WalletPersistence.recover(server);
        var lines = Ledger.history(Ledger.directory(server), account, 0, 100);
        h.assertTrue(Files.notExists(journal) && lines.size() == 2 && lines.stream().allMatch(line -> line.tx().equals(tx))
                        && lines.get(0).seq() == 1 && lines.get(1).seq() == 0,
                "Replay repairs the torn line and writes each record exactly once: " + lines);
        h.assertTrue(Files.readString(ledgerFile).lines().allMatch(text -> Ledger.parse(text) != null),
                "Every ledger line is complete JSON after recovery");
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "ledger")
    public void oldIssuanceReceiptsArePrunedAfterArchivingTheirHistory(GameTestHelper h) throws Exception {
        var server = h.getLevel().getServer();
        var player = TestPlayers.create(h);
        var tag = player.saveWithoutId(new CompoundTag());
        var attachments = tag.getCompound(AttachmentTarget.NBT_ATTACHMENT_KEY);
        var receipts = new ListTag();
        for (long age : new long[]{10, 3}) {
            var receipt = new CompoundTag();
            receipt.putString("actor", "old-admin");
            receipt.putLong("time", System.currentTimeMillis() - age * 86_400_000L);
            receipt.putLong("amount", 100 + age);
            receipts.add(receipt);
        }
        attachments.put("regnum-economy:issuance", receipts);
        tag.put(AttachmentTarget.NBT_ATTACHMENT_KEY, attachments);
        player.load(tag);
        issuance(h, true);
        try {
            h.assertTrue(CoinIssuance.issue(server.createCommandSourceStack(), player, 5) == null, "Grant commits");
            h.assertTrue(CoinIssuance.issue(server.createCommandSourceStack(), player, 6) == null, "Second grant commits");
        } finally {
            issuance(h, false);
        }
        var kept = player.saveWithoutId(new CompoundTag()).getCompound(AttachmentTarget.NBT_ATTACHMENT_KEY)
                .getList("regnum-economy:issuance", net.minecraft.nbt.Tag.TAG_COMPOUND);
        var lines = records(player);
        long archived = lines.stream().filter(line -> line.entry().type().equals("issuance_archive")).count();
        h.assertTrue(kept.size() == 2 && kept.getCompound(0).getBoolean("ledger") && archived == 2
                        && CoinBalances.get(player) == 11 && lines.stream().filter(line -> line.entry().type().equals("grant")).count() == 2,
                "Only today's receipts are kept; older ones were archived to the ledger once, without moving copper");
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "ledger")
    public void tailCacheRecoversAfterTornLineAndDeduplicates(GameTestHelper h) throws Exception {
        var server = h.getLevel().getServer();
        UUID tx1 = UUID.randomUUID();
        UUID tx2 = UUID.randomUUID();
        long now = System.currentTimeMillis();
        String acc = "player:" + UUID.randomUUID();
        Ledger.append(server, tx1, now, List.of(new Ledger.Entry("system_buyer", Ledger.MINT, acc, 10, "a", "one")));
        // Repeat identical tx while tail cache is warm -> must not duplicate.
        Ledger.append(server, tx1, now, List.of(new Ledger.Entry("system_buyer", Ledger.MINT, acc, 10, "a", "one")));
        // Corrupt the tail externally with a torn JSON line.
        var file = Ledger.file(server, now);
        Files.writeString(file, "{\"v\":1,\"tx\":\"broken", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        // Next append must detect file change, repair torn line, and append tx2 cleanly.
        Ledger.append(server, tx2, now + 10, List.of(new Ledger.Entry("system_buyer", Ledger.MINT, acc, 20, "a", "two")));
        var history = Ledger.history(Ledger.directory(server), acc, 0, 10);
        h.assertTrue(history.size() == 2 && history.get(0).entry().amount() == 20 && history.get(1).entry().amount() == 10,
                "Ledger tail cache recovers from torn lines and deduplicates: " + history);
        h.succeed();
    }
}
