package dev.regnum.economy.npc;

import dev.regnum.economy.RegnumEconomy;
import dev.regnum.economy.TestPlayers;
import dev.regnum.economy.market.ActionLimiter;
import dev.regnum.economy.market.MerchantPersistenceTests;
import dev.regnum.economy.market.NpcCharters;
import dev.regnum.economy.market.NpcMerchants;
import dev.regnum.economy.money.Ledger;
import dev.sakhno.regnum.nations.block.CityObeliskBlockEntity;
import dev.sakhno.regnum.nations.block.ModBlocks;
import dev.sakhno.regnum.nations.kingdom.FoundingException;
import dev.sakhno.regnum.nations.kingdom.KingdomService;
import java.io.IOException;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

public final class NpcCharterTests implements FabricGameTest {
    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_charters")
    public void charterBuyPlaceRemoveAndReleaseLifecycle(GameTestHelper h) {
        var center = h.absolutePos(BlockPos.ZERO);
        var pos = new BlockPos((center.getX() & ~15) + 8, 64, (center.getZ() & ~15) + 40);
        var chunk = new ChunkPos(pos);
        h.getLevel().setChunkForced(chunk.x, chunk.z, true);
        h.runAfterDelay(10, () -> {
            try {
                runLifecycle(h, pos);
            } catch (FoundingException | IOException failure) {
                throw new IllegalStateException("Charter lifecycle test failed", failure);
            } finally {
                h.getLevel().setChunkForced(chunk.x, chunk.z, false);
            }
        });
    }

    private static void runLifecycle(GameTestHelper h, BlockPos pos) throws FoundingException, IOException {
        var owner = TestPlayers.create(h);
        var citizen = TestPlayers.create(h);
        var level = h.getLevel();
        var server = level.getServer();
        owner.setPos(Vec3.atBottomCenterOf(pos));
        level.setBlockAndUpdate(pos, ModBlocks.CITY_OBELISK.defaultBlockState());
        var service = KingdomService.get(server);
        var block = (CityObeliskBlockEntity) level.getBlockEntity(pos);
        service.cities().select(owner, pos);
        var city = service.cities().found(owner, block.getObeliskId(), "Charter Town", 2);
        service.citizenship().invite(owner, citizen);
        service.citizenship().accept(citizen, city.id());
        citizen.setPos(Vec3.atBottomCenterOf(pos.offset(2, 0, 0)));

        var bakerId = RegnumEconomy.id("baker");
        var baker = NpcPresets.find(bakerId);
        h.assertTrue(baker != null && baker.charter().isPresent(), "Baker preset defines charter terms");
        long bakerPrice = baker.charter().get().price();

        MerchantPersistenceTests.fundCity(owner, city.id(), 50_000);
        long startFunds = MerchantPersistenceTests.cityFunds(owner, city.id());

        // Citizen without treasury withdrawal permission cannot buy charters.
        ActionLimiter.reset(citizen);
        var denied = NpcCharters.buy(citizen, city.id(), bakerId);
        h.assertTrue(denied.result() == NpcCharters.Result.PERMISSION && denied.charterId() == null,
                "Buying a charter requires city treasury withdrawal permission");

        // Owner buys a baker charter; copper is burned and recorded in the ledger.
        ActionLimiter.reset(owner);
        var bought = NpcCharters.buy(owner, city.id(), bakerId);
        h.assertTrue(bought.result() == NpcCharters.Result.SUCCESS && bought.charterId() != null,
                "Owner can buy a baker charter from the city treasury");
        h.assertTrue(MerchantPersistenceTests.cityFunds(owner, city.id()) == startFunds - bakerPrice,
                "Charter purchase debits the exact charter price from city treasury");
        var ledger = Ledger.history(Ledger.directory(server), Ledger.treasury("city", city.id()), "npc_charter", 0, 5);
        h.assertTrue(!ledger.isEmpty() && ledger.getFirst().entry().destination().equals(Ledger.BURN)
                        && ledger.getFirst().entry().amount() == bakerPrice,
                "Charter purchase burns copper in the ledger");
        var entry = NpcCharters.find(server, bought.charterId());
        h.assertTrue(entry != null && entry.placed() == null && NpcCharters.forCity(server, city.id()).size() == 1,
                "Bought charter starts unplaced");

        // Placing outside the city claim fails.
        owner.setPos(NpcTestSites.wilderness(h));
        ActionLimiter.reset(owner);
        var outside = NpcPresetActions.placeCharter(owner, bought.charterId(), "Outside Baker");
        h.assertTrue(!outside.success() && "wrong_city".equals(outside.failureCode())
                        && NpcCharters.find(server, bought.charterId()).placed() == null,
                "Charters can only be placed inside their owning city");

        // Placing inside the city spawns the NPC with starter offers and marks the charter placed.
        owner.setPos(Vec3.atBottomCenterOf(pos.offset(-2, 0, 0)));
        ActionLimiter.reset(owner);
        var placed = NpcPresetActions.placeCharter(owner, bought.charterId(), "Town Baker");
        h.assertTrue(placed.success() && placed.npc() != null, "Placing charter inside city spawns the NPC");
        var npc = placed.npc();
        h.assertTrue(city.id().equals(npc.city()) && NpcCharters.find(server, bought.charterId()).placed().equals(npc.getUUID())
                        && !NpcMerchants.catalog(owner, npc).goods().isEmpty(),
                "Placed charter records entity UUID and seeds starter offers");

        // Placing an already-placed charter fails.
        ActionLimiter.reset(owner);
        var twice = NpcPresetActions.placeCharter(owner, bought.charterId(), "Duplicate");
        h.assertTrue(!twice.success() && "already_placed".equals(twice.failureCode()),
                "A placed charter cannot be placed twice");

        // Releasing while the NPC entity is loaded is refused.
        ActionLimiter.reset(owner);
        h.assertTrue(NpcCharters.release(owner, bought.charterId()) == NpcCharters.Result.NPC_EXISTS,
                "Releasing a charter whose NPC is loaded is refused");

        // Fund NPC, discard entity without settling -> release blocked by non-empty escrow.
        ActionLimiter.reset(owner);
        h.assertTrue(NpcMerchants.transferFunds(owner, npc, 100, true) == NpcMerchants.Result.SUCCESS,
                "Fund placed NPC");
        var npcId = npc.getUUID();
        npc.discard();
        ActionLimiter.reset(owner);
        h.assertTrue(NpcCharters.release(owner, bought.charterId()) == NpcCharters.Result.ESCROW_NOT_EMPTY,
                "Releasing a lost NPC with non-empty escrow is refused");

        // Settle escrow, then release succeeds with no copper refund.
        ActionLimiter.reset(owner);
        h.assertTrue(NpcMerchants.settle(owner, npcId) == NpcMerchants.Result.SUCCESS, "Settle discarded NPC escrow");
        long beforeRelease = MerchantPersistenceTests.cityFunds(owner, city.id());
        ActionLimiter.reset(owner);
        h.assertTrue(NpcCharters.release(owner, bought.charterId()) == NpcCharters.Result.SUCCESS
                        && NpcCharters.find(server, bought.charterId()).placed() == null
                        && MerchantPersistenceTests.cityFunds(owner, city.id()) == beforeRelease,
                "Releasing an empty discarded NPC returns charter to unplaced with no refund");

        // Re-place and cleanly remove via clearForRemoval -> returns charter to unplaced.
        ActionLimiter.reset(owner);
        var replaced = NpcPresetActions.placeCharter(owner, bought.charterId(), "Town Baker II");
        h.assertTrue(replaced.success() && replaced.npc() != null, "Released charter can be placed again");
        ActionLimiter.reset(owner);
        h.assertTrue(NpcMerchants.clearForRemoval(owner, replaced.npc()) == NpcMerchants.Result.SUCCESS,
                "Clean removal clears merchant escrow and unplaces charter");
        replaced.npc().discard();
        h.assertTrue(NpcCharters.find(server, bought.charterId()).placed() == null,
                "Clean removal leaves charter unplaced");

        // Service NPC charter (banker) also returns to unplaced on clearForRemoval.
        var bankerId = RegnumEconomy.id("banker");
        ActionLimiter.reset(owner);
        var bankerBuy = NpcCharters.buy(owner, city.id(), bankerId);
        h.assertTrue(bankerBuy.result() == NpcCharters.Result.SUCCESS, "Buy service NPC charter");
        ActionLimiter.reset(owner);
        var bankerPlace = NpcPresetActions.placeCharter(owner, bankerBuy.charterId(), "Town Banker");
        h.assertTrue(bankerPlace.success() && bankerPlace.npc() != null, "Place banker charter");
        ActionLimiter.reset(owner);
        h.assertTrue(NpcMerchants.clearForRemoval(owner, bankerPlace.npc()) == NpcMerchants.Result.SUCCESS,
                "Clean removal unplaces service NPC charter too");
        bankerPlace.npc().discard();
        h.assertTrue(NpcCharters.find(server, bankerBuy.charterId()).placed() == null,
                "Service NPC charter returns to unplaced after removal");

        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_charters_limits")
    public void charterLimitsAreEnforcedPerPresetAndPerCity(GameTestHelper h) {
        var center = h.absolutePos(BlockPos.ZERO);
        var pos = new BlockPos((center.getX() & ~15) + 8, 64, (center.getZ() & ~15) + 88);
        var chunk = new ChunkPos(pos);
        h.getLevel().setChunkForced(chunk.x, chunk.z, true);
        h.runAfterDelay(10, () -> {
            var server = h.getLevel().getServer();
            var limitRule = server.getGameRules().getRule(NpcCharters.CITY_CHARTER_LIMIT);
            int originalLimit = limitRule.get();
            try {
                var owner = TestPlayers.create(h);
                var level = h.getLevel();
                owner.setPos(Vec3.atBottomCenterOf(pos));
                level.setBlockAndUpdate(pos, ModBlocks.CITY_OBELISK.defaultBlockState());
                var service = KingdomService.get(server);
                var block = (CityObeliskBlockEntity) level.getBlockEntity(pos);
                service.cities().select(owner, pos);
                var city = service.cities().found(owner, block.getObeliskId(), "Cap Town", 2);
                MerchantPersistenceTests.fundCity(owner, city.id(), 100_000);

                // Banker preset has limit = 1.
                var banker = RegnumEconomy.id("banker");
                ActionLimiter.reset(owner);
                h.assertTrue(NpcCharters.buy(owner, city.id(), banker).result() == NpcCharters.Result.SUCCESS,
                        "First banker charter succeeds");
                long fundsAfterFirst = MerchantPersistenceTests.cityFunds(owner, city.id());
                ActionLimiter.reset(owner);
                h.assertTrue(NpcCharters.buy(owner, city.id(), banker).result() == NpcCharters.Result.PRESET_LIMIT
                                && MerchantPersistenceTests.cityFunds(owner, city.id()) == fundsAfterFirst,
                        "Second banker charter is blocked by per-preset limit without debiting funds");

                // City-wide gamerule cap = 2.
                limitRule.set(2, server);
                ActionLimiter.reset(owner);
                h.assertTrue(NpcCharters.buy(owner, city.id(), RegnumEconomy.id("baker")).result() == NpcCharters.Result.SUCCESS,
                        "Second charter up to city cap succeeds");
                ActionLimiter.reset(owner);
                h.assertTrue(NpcCharters.buy(owner, city.id(), RegnumEconomy.id("blacksmith")).result() == NpcCharters.Result.CITY_LIMIT,
                        "Third charter beyond city cap is refused");
                h.succeed();
            } catch (FoundingException failure) {
                throw new IllegalStateException("Charter limit test failed", failure);
            } finally {
                limitRule.set(originalLimit, server);
                h.getLevel().setChunkForced(chunk.x, chunk.z, false);
            }
        });
    }
}
