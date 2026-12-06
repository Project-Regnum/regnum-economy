package dev.regnum.economy.market;

import dev.regnum.economy.TestPlayers;
import dev.regnum.economy.market.NpcMerchants.Result;
import dev.regnum.economy.money.CoinBalances;
import dev.regnum.economy.money.Ledger;
import dev.regnum.economy.npc.NpcRole;
import dev.regnum.economy.npc.Npcs;
import dev.regnum.economy.npc.RegnumNpc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.ServerOpListEntry;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

public final class AlphaHardeningEconomyTests implements FabricGameTest {
    private static Vec3 aboveTest(GameTestHelper h) {
        return Vec3.atBottomCenterOf(h.absolutePos(new net.minecraft.core.BlockPos(1, 2, 1)));
    }

    private static RegnumNpc spawnNpc(GameTestHelper h, ServerPlayer actor, String roleId, String name, NpcRole expectedRole) throws Exception {
        var dispatcher = actor.server.getCommands().getDispatcher();
        int res = dispatcher.execute("economy npc create " + roleId + " " + name, actor.createCommandSourceStack());
        if (res != 1) return null;
        return h.getLevel().getEntitiesOfClass(RegnumNpc.class, actor.getBoundingBox().inflate(4),
                entity -> entity.role() == expectedRole && name.equals(entity.getName().getString())).getFirst();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "alpha_hardening_economy")
    public void systemBuyerAccessAndOrdinaryNpcCannotMint(GameTestHelper h) throws Exception {
        var op = TestPlayers.create(h);
        var player = TestPlayers.create(h);
        var pos = aboveTest(h);
        op.setPos(pos);
        player.setPos(pos.add(1.5, 0, 0));

        h.assertTrue(spawnNpc(h, player, "regnum-economy:system_buyer", "UnauthorizedFactor", NpcRole.SYSTEM_BUYER) == null,
                "Non-OP player cannot spawn a system buyer");

        var players = op.server.getPlayerList();
        players.getOps().add(new ServerOpListEntry(op.getGameProfile(), 2, false));
        try {
            SystemBuyerConfig.overrideForTests(true, 24, 1000, 500, 5000, List.of(
                    new SystemBuyerConfig.Offer("bread", ResourceLocation.parse("minecraft:bread"), 4, 50, true)));
            RegnumNpc factor = spawnNpc(h, op, "regnum-economy:system_buyer", "CrownFactor", NpcRole.SYSTEM_BUYER);
            op.setPos(pos.add(0, 0, 2));
            RegnumNpc ordinaryBuyer = spawnNpc(h, op, "regnum-economy:buyer", "LocalMiller", NpcRole.BUYER);
            h.assertTrue(factor != null && ordinaryBuyer != null, "OP can create both system buyer and ordinary buyer");
            h.assertTrue(!Npcs.canManageStock(op, factor), "System buyer does not expose merchant escrow management");
            op.getInventory().setItem(0, new ItemStack(Items.BREAD, 8));
            h.assertTrue(NpcMerchants.offer(op, factor, 4, 0, 50) == Result.PERMISSION,
                    "Merchant offer API rejects system buyers");

            var catalog = SystemBuyers.catalog(player, factor);
            h.assertTrue(catalog.available() && catalog.goods().size() == 1, "System buyer exposes configured offers");
            player.getInventory().setItem(0, new ItemStack(Items.BREAD, 8));
            h.assertTrue(SystemBuyers.sell(player, ordinaryBuyer, catalog.goods().getFirst(), 1) == Result.UNAVAILABLE,
                    "Ordinary buyer NPC cannot mint via SystemBuyers");
            h.assertTrue(CoinBalances.get(player) == 0 && player.getInventory().getItem(0).getCount() == 8,
                    "Rejected ordinary-buyer mint leaves wallet and inventory untouched");
        } finally {
            SystemBuyerConfig.clearTestOverride();
            players.deop(op.getGameProfile());
        }
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "alpha_hardening_economy")
    public void systemBuyerCapsPeriodRolloverAndRestartPersistence(GameTestHelper h) throws Exception {
        var op = TestPlayers.create(h);
        var alice = TestPlayers.create(h);
        var bob = TestPlayers.create(h);
        var charlie = TestPlayers.create(h);
        var pos = aboveTest(h);
        op.setPos(pos);
        alice.setPos(pos.add(1.5, 0, 0));
        bob.setPos(pos.add(1.5, 0, 1));
        charlie.setPos(pos.add(0, 0, 1.5));

        var players = op.server.getPlayerList();
        players.getOps().add(new ServerOpListEntry(op.getGameProfile(), 2, false));
        AtomicLong now = new AtomicLong(1_700_000_000_000L);
        try {
            SystemBuyers.setClockForTests(now::get);
            SystemBuyerConfig.overrideForTests(true, 24, 250, 150, 400, List.of(
                    new SystemBuyerConfig.Offer("iron_block", ResourceLocation.parse("minecraft:iron_block"), 2, 100, true)));
            MarketData data = MarketData.get(op.server);
            data.systemIssuance.periodId = Long.MIN_VALUE;
            data.systemIssuance.periodMinted = 0;
            data.systemIssuance.totalMinted = 0;
            data.systemIssuance.playerPeriodMinted.clear();

            RegnumNpc factor = spawnNpc(h, op, "regnum-economy:system_buyer", "CapFactor", NpcRole.SYSTEM_BUYER);
            h.assertTrue(factor != null, "System buyer created");
            var quote = SystemBuyers.catalog(alice, factor).goods().getFirst();

            alice.getInventory().setItem(0, new ItemStack(Items.IRON_BLOCK, 10));
            bob.getInventory().setItem(0, new ItemStack(Items.IRON_BLOCK, 10));
            charlie.getInventory().setItem(0, new ItemStack(Items.IRON_BLOCK, 10));

            h.assertTrue(SystemBuyers.sell(alice, factor, quote, 1) == Result.SUCCESS, "Alice first sale succeeds");
            h.assertTrue(CoinBalances.get(alice) == 100 && alice.getInventory().getItem(0).getCount() == 8,
                    "Alice paid 100 copper and 2 iron blocks removed");

            Path ledgerDir = op.server.getWorldPath(LevelResource.ROOT).resolve("regnum_economy_ledger");
            var aliceLedger = Ledger.history(ledgerDir, Ledger.player(alice.getUUID()), 0, 10);
            h.assertTrue(aliceLedger.size() == 1
                            && aliceLedger.getFirst().entry().type().equals("system_buyer")
                            && aliceLedger.getFirst().entry().source().equals(Ledger.MINT)
                            && aliceLedger.getFirst().entry().amount() == 100,
                    "System buyer sale recorded in ledger as MINT");

            h.assertTrue(SystemBuyers.sell(alice, factor, quote, 1) == Result.PLAYER_LIMIT,
                    "Alice cannot exceed per-player period limit");
            h.assertTrue(SystemBuyers.sell(bob, factor, quote, 1) == Result.SUCCESS,
                    "Bob can still sell within server period budget");
            h.assertTrue(SystemBuyers.sell(bob, factor, quote, 1) == Result.BUDGET_EXCEEDED,
                    "Bob blocked once server period budget would be exceeded");

            // Verify NBT persistence across server restart.
            CompoundTag saved = data.save(new CompoundTag(), op.server.registryAccess());
            MarketData reloaded = MarketData.load(saved, op.server.registryAccess());
            long period = Math.floorDiv(now.get(), 24L * 3_600_000L);
            h.assertTrue(reloaded.systemIssuance.periodMintedFor(period) == 200
                            && reloaded.systemIssuance.totalMinted == 200
                            && reloaded.systemIssuance.playerMintedFor(period, alice.getUUID()) == 100
                            && reloaded.systemIssuance.playerMintedFor(period, bob.getUUID()) == 100,
                    "System issuance quotas survive MarketData save/load across restarts");

            // Advance to next 24h period.
            now.addAndGet(25L * 3_600_000L);
            h.assertTrue(SystemBuyers.sell(alice, factor, quote, 1) == Result.SUCCESS,
                    "Alice can sell again in new period");
            h.assertTrue(SystemBuyers.sell(bob, factor, quote, 1) == Result.SUCCESS,
                    "Bob reaches total mint cap (400)");
            h.assertTrue(SystemBuyers.sell(charlie, factor, quote, 1) == Result.TOTAL_CAP,
                    "Charlie blocked by total system issuance cap");

            SystemBuyerConfig.overrideForTests(false, 24, 250, 150, 1000, List.of(
                    new SystemBuyerConfig.Offer("iron_block", ResourceLocation.parse("minecraft:iron_block"), 2, 100, true)));
            h.assertTrue(SystemBuyers.sell(charlie, factor, quote, 1) == Result.ISSUANCE_DISABLED,
                    "Disabled system buyer blocks sales");
        } finally {
            SystemBuyers.setClockForTests(null);
            SystemBuyerConfig.clearTestOverride();
            players.deop(op.getGameProfile());
        }
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "alpha_hardening_economy")
    public void systemBuyerRejectsStaleQuotesAndRollsBackOnSaveFailure(GameTestHelper h) throws Exception {
        var op = TestPlayers.create(h);
        var seller = TestPlayers.create(h);
        var pos = aboveTest(h);
        op.setPos(pos);
        seller.setPos(pos.add(1.5, 0, 0));

        var players = op.server.getPlayerList();
        players.getOps().add(new ServerOpListEntry(op.getGameProfile(), 2, false));
        try {
            SystemBuyerConfig.overrideForTests(true, 24, 10_000, 10_000, 100_000, List.of(
                    new SystemBuyerConfig.Offer("bread", ResourceLocation.parse("minecraft:bread"), 4, 40, true)));
            MarketData data = MarketData.get(op.server);
            data.systemIssuance.periodId = Long.MIN_VALUE;
            data.systemIssuance.periodMinted = 0;
            data.systemIssuance.totalMinted = 0;
            data.systemIssuance.playerPeriodMinted.clear();

            RegnumNpc factor = spawnNpc(h, op, "regnum-economy:system_buyer", "StaleFactor", NpcRole.SYSTEM_BUYER);
            var oldQuote = SystemBuyers.catalog(seller, factor).goods().getFirst();
            seller.getInventory().setItem(0, new ItemStack(Items.BREAD, 8));

            // Change config price -> revision increments, old quote must be rejected as STALE.
            SystemBuyerConfig.overrideForTests(true, 24, 10_000, 10_000, 100_000, List.of(
                    new SystemBuyerConfig.Offer("bread", ResourceLocation.parse("minecraft:bread"), 4, 45, true)));
            h.assertTrue(SystemBuyers.sell(seller, factor, oldQuote, 1) == Result.STALE,
                    "Stale quote from prior config revision is rejected");
            h.assertTrue(CoinBalances.get(seller) == 0 && seller.getInventory().getItem(0).getCount() == 8,
                    "Stale quote changes nothing");

            var currentQuote = SystemBuyers.catalog(seller, factor).goods().getFirst();
            Path root = op.server.getWorldPath(LevelResource.ROOT);
            Path dataDir = root.resolve("data");
            Path backup = root.resolve("data-system-buyer-failure-fixture");
            Files.move(dataDir, backup);
            try {
                Files.createFile(dataDir);
                h.assertTrue(SystemBuyers.sell(seller, factor, currentQuote, 1) == Result.SAVE_FAILED,
                        "Persistence failure returns SAVE_FAILED");
            } finally {
                Files.deleteIfExists(dataDir);
                Files.move(backup, dataDir);
            }
            MarketData afterRollback = MarketData.get(op.server);
            h.assertTrue(CoinBalances.get(seller) == 0 && seller.getInventory().getItem(0).getCount() == 8
                            && afterRollback.systemIssuance.totalMinted == 0 && afterRollback.systemIssuance.periodMinted == 0,
                    "Save failure rolls back wallet, inventory, and issuance quotas completely");
        } finally {
            SystemBuyerConfig.clearTestOverride();
            players.deop(op.getGameProfile());
        }
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "alpha_hardening_economy")
    public void actionLimiterAppliesToSystemBuyerAndAdminCommandWorks(GameTestHelper h) throws Exception {
        var op = TestPlayers.create(h);
        var seller = TestPlayers.create(h);
        var pos = aboveTest(h);
        op.setPos(pos);
        seller.setPos(pos.add(1.5, 0, 0));

        var players = op.server.getPlayerList();
        players.getOps().add(new ServerOpListEntry(op.getGameProfile(), 2, false));
        try {
            SystemBuyerConfig.overrideForTests(true, 24, 100_000, 100_000, 1_000_000, List.of(
                    new SystemBuyerConfig.Offer("bread", ResourceLocation.parse("minecraft:bread"), 1, 10, true)));
            RegnumNpc factor = spawnNpc(h, op, "regnum-economy:system_buyer", "RateFactor", NpcRole.SYSTEM_BUYER);
            var quote = SystemBuyers.catalog(seller, factor).goods().getFirst();
            seller.getInventory().setItem(0, new ItemStack(Items.BREAD, 64));
            ActionLimiter.reset(seller);

            int successes = 0;
            Result limited = null;
            for (int i = 0; i < ActionLimiter.BURST + 3; i++) {
                Result r = SystemBuyers.sell(seller, factor, quote, 1);
                if (r == Result.SUCCESS) successes++;
                else if (r == Result.RATE_LIMITED) {
                    limited = r;
                    break;
                }
            }
            // The bucket refills in real time (PER_SECOND), and each sale fsyncs the market file, so a slow
            // disk can earn back a token or two during the loop. The limit must still be reached.
            h.assertTrue(successes >= ActionLimiter.BURST && successes < ActionLimiter.BURST + 3
                            && limited == Result.RATE_LIMITED,
                    "ActionLimiter enforces burst limit on system buyer trades (" + successes + " allowed)");

            var dispatcher = op.server.getCommands().getDispatcher();
            h.assertTrue(dispatcher.execute("economy systembuyer status", op.createCommandSourceStack()) == 1,
                    "OP can query /economy systembuyer status");
        } finally {
            ActionLimiter.reset(seller);
            SystemBuyerConfig.clearTestOverride();
            players.deop(op.getGameProfile());
        }
        h.succeed();
    }
}
