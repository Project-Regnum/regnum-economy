package dev.regnum.economy.npc;

import dev.regnum.economy.RegnumEconomy;
import dev.regnum.economy.TestPlayers;
import dev.regnum.economy.market.ActionLimiter;
import dev.regnum.economy.market.MerchantPersistenceTests;
import dev.regnum.economy.market.NpcMerchants;
import dev.regnum.economy.market.NpcMerchants.Result;
import dev.regnum.economy.money.CoinBalances;
import dev.regnum.economy.money.WalletPersistence;
import dev.sakhno.regnum.nations.api.v1.EconomyPermission;
import dev.sakhno.regnum.nations.api.v1.EntityRef;
import dev.sakhno.regnum.nations.api.v1.NationsApi;
import dev.sakhno.regnum.nations.block.CityObeliskBlockEntity;
import dev.sakhno.regnum.nations.block.ModBlocks;
import dev.sakhno.regnum.nations.kingdom.FoundingException;
import dev.sakhno.regnum.nations.kingdom.KingdomService;
import java.util.List;
import java.util.Set;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.ServerOpListEntry;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

public final class NpcPresetCommandTests implements FabricGameTest {
    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_preset_commands", timeoutTicks = 200)
    public void everyBuiltInPresetPlacesInWildernessWithoutMovingAssets(GameTestHelper h) {
        var owner = TestPlayers.create(h);
        var stranger = TestPlayers.create(h);
        var position = above(h);
        owner.setPos(position);
        stranger.setPos(position.add(3, 0, 0));
        owner.getInventory().setItem(0, new ItemStack(Items.BREAD, 5));
        credit(h, owner, 50);
        var inventory = owner.getInventory().save(new ListTag());
        var players = owner.server.getPlayerList();
        var commands = owner.server.getCommands().getDispatcher();
        h.assertTrue(run(stranger, "economy npc preset create regnum-economy:baker") == 0 && near(stranger).isEmpty(),
                "Wilderness placement from a preset still needs operator access");
        h.assertTrue(run(stranger, "economy npc preset list") == 0, "The list offers nothing where the caller cannot place");
        players.getOps().add(new ServerOpListEntry(owner.getGameProfile(), 2, false));
        try {
            h.assertTrue(run(owner, "economy npc preset create regnum-economy:missing") == 0 && near(owner).isEmpty(),
                    "An unknown or rejected preset ID creates nothing");
            h.assertTrue(run(owner, "economy npc preset list") == 1 && run(owner, "economy npc preset list 3") == 1,
                    "An operator sees the placeable presets, paged");
            for (var preset : NpcPresets.all()) {
                ActionLimiter.reset(owner);
                h.assertTrue(run(owner, "economy npc preset create " + preset.id()) == 1, "Create " + preset.id());
                var placed = near(owner);
                h.assertTrue(placed.size() == 1, preset.id() + " places exactly one NPC");
                var npc = placed.getFirst();
                h.assertTrue(npc.role() == preset.role() && npc.appearance() == preset.appearance()
                                && preset.id().equals(npc.preset()) && npc.city() == null && npc.active()
                                && preset.names().get("en_us").contains(npc.getName().getString())
                                && npc.roleLabel().getString().equals(preset.roleTitle().orElseThrow().getString()),
                        preset.id() + " has its role, skin, a pooled name and the preset texts");
                var catalog = NpcMerchants.catalog(owner, npc);
                h.assertTrue(catalog.goods().size() == preset.catalogue().size() && catalog.funds() == 0
                                && catalog.goods().stream().allMatch(quote -> quote.stock() == 0),
                        preset.id() + " starts with every installed offer and no stock or funds");
                h.assertTrue(CoinBalances.get(owner) == 50 && inventory.equals(owner.getInventory().save(new ListTag())),
                        preset.id() + " moves no copper or items");
                ActionLimiter.reset(owner);
                h.assertTrue(run(owner, "economy npc remove " + npc.getStringUUID()) == 1, "An empty preset NPC can be removed");
            }
            ActionLimiter.reset(owner);
            h.assertTrue(run(owner, "economy npc preset create regnum-economy:herald Old Tom") == 1
                    && near(owner).getFirst().getName().getString().equals("Old Tom"), "An explicit name replaces the pool");
            near(owner).forEach(RegnumNpc::discard);
            owner.disconnect();
            h.assertTrue(!NpcPresetActions.create(owner, NpcPresets.find(RegnumEconomy.id("herald")), null).success()
                    && near(owner).isEmpty(), "A player who may not act (disconnected or not signed in) creates nothing");
        } finally {
            players.deop(owner.getGameProfile());
        }
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_preset_commands")
    public void applyKeepsNameAndExistingOffersAndRejectsOtherRoles(GameTestHelper h) {
        var owner = TestPlayers.create(h);
        var position = above(h).add(6, 0, 6);
        var npc = Npcs.TYPE.create(h.getLevel());
        npc.setPos(position);
        npc.configure(owner.getUUID(), null, NpcRole.MERCHANT, "Hilde");
        h.assertTrue(h.getLevel().addFreshEntity(npc), "Fixture merchant");
        owner.setPos(position.add(-2, 0, 0));
        owner.getInventory().setItem(0, new ItemStack(Items.BREAD, 6));
        owner.getInventory().selected = 0;
        credit(h, owner, 20);
        ActionLimiter.reset(owner);
        h.assertTrue(NpcMerchants.offer(owner, npc, 2, 30, 0) == Result.SUCCESS
                && NpcMerchants.transferStock(owner, npc, 1, 4, true) == Result.SUCCESS
                && NpcMerchants.transferFunds(owner, npc, 5, true) == Result.SUCCESS, "Prepare a stocked bread offer");
        npc.greeting("My own words");
        npc.roleTitle("Breadwife");
        var before = NpcMerchants.catalog(owner, npc);
        var inventory = owner.getInventory().save(new ListTag());
        ActionLimiter.reset(owner);
        var miller = NpcPresetActions.apply(owner, npc, NpcPresets.find(RegnumEconomy.id("miller")));
        h.assertTrue(!miller.success() && npc.preset() == null && npc.greeting().equals("My own words"),
                "A preset for another role is rejected and changes nothing");
        ActionLimiter.reset(owner);
        var baker = NpcPresets.find(RegnumEconomy.id("baker"));
        var applied = NpcPresetActions.apply(owner, npc, baker);
        var after = NpcMerchants.catalog(owner, npc);
        var bread = after.goods().stream().filter(quote -> quote.item().is(Items.BREAD)).toList();
        h.assertTrue(applied.success() && baker.id().equals(npc.preset()) && npc.getName().getString().equals("Hilde")
                        && npc.greeting().isEmpty() && npc.roleTitle().isEmpty() && npc.appearance() == baker.appearance(),
                "Apply sets the preset and skin, clears custom texts and keeps the name");
        h.assertTrue(bread.size() == 1 && bread.getFirst().id().equals(before.goods().getFirst().id())
                        && bread.getFirst().quantity() == 2 && bread.getFirst().ask() == 30 && bread.getFirst().stock() == 4
                        && after.goods().size() == baker.catalogue().size() && after.funds() == 5,
                "The stocked offer keeps its terms and stock; only missing offers are added");
        h.assertTrue(CoinBalances.get(owner) == 15 && inventory.equals(owner.getInventory().save(new ListTag())),
                "Applying a preset moves no copper or items");
        ActionLimiter.reset(owner);
        var again = NpcPresetActions.apply(owner, npc, baker);
        h.assertTrue(again.success() && NpcMerchants.catalog(owner, npc).goods().size() == baker.catalogue().size(),
                "Applying twice adds nothing new");
        var visitor = TestPlayers.create(h);
        visitor.setPos(position.add(2, 0, 0));
        h.assertTrue(!NpcPresetActions.apply(visitor, npc, baker).success(), "Only a manager can apply a preset");
        ActionLimiter.reset(owner);
        h.assertTrue(NpcMerchants.settle(owner, npc.getUUID()) == Result.SUCCESS, "Clean up escrow");
        npc.discard();
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_preset_city")
    public void cityPlacementNeedsTreasuryAuthorityForTheCatalogue(GameTestHelper h) {
        var center = h.absolutePos(BlockPos.ZERO);
        var pos = new BlockPos((center.getX() & ~15) + 8, 64, (center.getZ() & ~15) + 40);
        var chunk = new net.minecraft.world.level.ChunkPos(pos);
        h.getLevel().setChunkForced(chunk.x, chunk.z, true);
        h.runAfterDelay(10, () -> {
            try {
                checkCity(h, pos);
            } catch (FoundingException failure) {
                throw new IllegalStateException("Could not prepare the preset city fixture", failure);
            } finally {
                h.getLevel().setChunkForced(chunk.x, chunk.z, false);
            }
        });
    }

    private static void checkCity(GameTestHelper h, BlockPos pos) throws FoundingException {
        var owner = TestPlayers.create(h);
        var citizen = TestPlayers.create(h);
        var level = h.getLevel();
        owner.setPos(Vec3.atCenterOf(pos));
        level.setBlockAndUpdate(pos, ModBlocks.CITY_OBELISK.defaultBlockState());
        var service = KingdomService.get(level.getServer());
        var block = (CityObeliskBlockEntity) level.getBlockEntity(pos);
        service.cities().select(owner, pos);
        var city = service.cities().found(owner, block.getObeliskId(), "Preset Town", 2);
        var ref = EntityRef.city(city.id());
        var api = NationsApi.get(level.getServer());
        service.citizenship().invite(owner, citizen);
        service.citizenship().accept(citizen, city.id());
        citizen.setPos(Vec3.atBottomCenterOf(pos.offset(3, 0, 0)));
        h.assertTrue(run(citizen, "economy npc preset create regnum-economy:baker") == 0 && near(citizen).isEmpty(),
                "A citizen without the market permission cannot place a preset");
        h.assertTrue(api.setRolePermissions(owner, ref, "CITIZEN", Set.of(EconomyPermission.ECONOMY_CREATE_MARKET)).valid(),
                "Delegate market creation only");
        ActionLimiter.reset(citizen);
        var placed = NpcPresetActions.create(citizen, NpcPresets.find(RegnumEconomy.id("baker")), "Citizen baker");
        h.assertTrue(placed.success() && placed.npc() != null && city.id().equals(placed.npc().city())
                        && NpcMerchants.catalog(owner, placed.npc()).goods().isEmpty() && placed.messages().size() == 2,
                "Placement succeeds without the catalogue and says so");
        h.assertTrue(api.setRolePermissions(owner, ref, "CITIZEN", Set.of(
                        EconomyPermission.ECONOMY_CREATE_MARKET, EconomyPermission.ECONOMY_WITHDRAW_TREASURY)).valid(),
                "Delegate market creation and treasury withdrawal, without market management");
        citizen.setPos(Vec3.atBottomCenterOf(pos.offset(0, 0, 3)));
        ActionLimiter.reset(citizen);
        var withoutManage = NpcPresetActions.create(citizen, NpcPresets.find(RegnumEconomy.id("baker")), "Citizen baker 2");
        h.assertTrue(withoutManage.success() && withoutManage.npc() != null && city.id().equals(withoutManage.npc().city())
                        && NpcMerchants.catalog(owner, withoutManage.npc()).goods().isEmpty() && withoutManage.messages().size() == 2,
                "Withdrawing treasury without market management still places the NPC without starter offers");
        owner.setPos(Vec3.atBottomCenterOf(pos.offset(-3, 0, 0)));
        long funds = MerchantPersistenceTests.cityFunds(owner, city.id());
        ActionLimiter.reset(owner);
        var full = NpcPresetActions.create(owner, NpcPresets.find(RegnumEconomy.id("miller")), null);
        h.assertTrue(full.success() && NpcMerchants.catalog(owner, full.npc()).goods().size()
                        == NpcPresets.find(RegnumEconomy.id("miller")).catalogue().size()
                        && MerchantPersistenceTests.cityFunds(owner, city.id()) == funds
                        && NpcMerchants.catalog(owner, full.npc()).funds() == 0,
                "The city owner gets the starter catalogue; the treasury is untouched");
        ActionLimiter.reset(owner);
        h.assertTrue(NpcMerchants.settle(owner, full.npc().getUUID()) == Result.SUCCESS, "Clean up the catalogue record");
        placed.npc().discard();
        withoutManage.npc().discard();
        full.npc().discard();
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_preset_failure")
    public void failedCatalogueWriteLeavesNoNpc(GameTestHelper h) throws Exception {
        var owner = TestPlayers.create(h);
        owner.setPos(above(h).add(-6, 0, -6));
        var players = owner.server.getPlayerList();
        players.getOps().add(new ServerOpListEntry(owner.getGameProfile(), 2, false));
        var root = owner.server.getWorldPath(LevelResource.ROOT);
        var directory = root.resolve("data");
        var backup = root.resolve("data-preset-failure-fixture");
        java.nio.file.Files.move(directory, backup);
        try {
            java.nio.file.Files.createFile(directory);
            ActionLimiter.reset(owner);
            h.assertTrue(run(owner, "economy npc preset create regnum-economy:mason") == 0,
                    "A failed catalogue write reports failure");
        } finally {
            java.nio.file.Files.deleteIfExists(directory);
            java.nio.file.Files.move(backup, directory);
            players.deop(owner.getGameProfile());
        }
        h.assertTrue(near(owner).isEmpty() && WalletPersistence.available(owner.server),
                "The half-made NPC is removed and persistence stays available");
        h.succeed();
    }

    private static int run(ServerPlayer player, String command) {
        try {
            return player.server.getCommands().getDispatcher().execute(command, player.createCommandSourceStack());
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException failure) {
            return -1;
        }
    }

    private static List<RegnumNpc> near(ServerPlayer player) {
        return player.serverLevel().getEntitiesOfClass(RegnumNpc.class, player.getBoundingBox().inflate(1.5), RegnumNpc::isAlive);
    }

    private static Vec3 above(GameTestHelper h) {
        return NpcTestSites.wilderness(h);
    }

    private static void credit(GameTestHelper h, ServerPlayer player, long amount) {
        try (var operation = WalletPersistence.begin(player)) {
            h.assertTrue(CoinBalances.credit(player, amount) && operation.commit(), "Test balance commits");
        }
    }
}
