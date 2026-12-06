package dev.regnum.economy.npc;

import dev.regnum.economy.RegnumEconomy;
import dev.regnum.economy.TestPlayers;
import dev.regnum.economy.market.ActionLimiter;
import dev.regnum.economy.market.MerchantPersistenceTests;
import dev.regnum.economy.market.NpcMerchants;
import dev.regnum.economy.money.CoinBalances;
import dev.regnum.economy.money.WalletPersistence;
import dev.regnum.economy.npc.NpcEditor.Request;
import dev.regnum.economy.npc.NpcEditor.State;
import dev.sakhno.regnum.nations.api.v1.EconomyPermission;
import dev.sakhno.regnum.nations.api.v1.EntityRef;
import dev.sakhno.regnum.nations.api.v1.NationsApi;
import dev.sakhno.regnum.nations.block.CityObeliskBlockEntity;
import dev.sakhno.regnum.nations.block.ModBlocks;
import dev.sakhno.regnum.nations.kingdom.FoundingException;
import dev.sakhno.regnum.nations.kingdom.KingdomService;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.ServerOpListEntry;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

public final class NpcEditorTests implements FabricGameTest {
    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_editor")
    public void sessionsRequestIdsAndRevisionsGuardCosmeticEdits(GameTestHelper h) throws Exception {
        var owner = TestPlayers.create(h);
        var admin = TestPlayers.create(h);
        var visitor = TestPlayers.create(h);
        var position = above(h);
        owner.setPos(position);
        admin.setPos(position.add(1, 0, 0));
        visitor.setPos(position.add(-1, 0, 0));
        var ops = owner.server.getPlayerList().getOps();
        ops.add(new ServerOpListEntry(owner.getGameProfile(), 2, false));
        ops.add(new ServerOpListEntry(admin.getGameProfile(), 3, false));
        RegnumNpc npc = null;
        try {
            ActionLimiter.reset(owner);
            npc = place(h, owner, "baker", "Hilda");
            var first = NpcEditor.start(owner, npc);
            UUID session = first.session();
            long revision = first.revision();
            h.assertTrue(first.open() && first.request() == 0 && first.snapshot().offers().size() == 4
                            && first.snapshot().has(NpcEditor.Snapshot.STOCK) && first.snapshot().preset().equals("regnum-economy:baker")
                            && first.snapshot().presets().stream().allMatch(p -> NpcPresets.find(net.minecraft.resources.ResourceLocation.parse(p.id())).role() == NpcRole.MERCHANT),
                    "The editor opens with the server's values, offers and same-role presets");
            h.assertTrue(NpcEditor.handle(owner, Request.of(session, 0, revision, NpcEditor.REFRESH)) == null,
                    "Request IDs start at 1");
            CompoundTag before = npc.saveWithoutId(new CompoundTag());
            var wrong = NpcEditor.handle(owner, save(UUID.randomUUID(), 1, revision, "Forged", "", "merchant", "", ""));
            var foreign = NpcEditor.handle(visitor, save(session, 1, revision, "Forged", "", "merchant", "", ""));
            h.assertTrue(!wrong.open() && !foreign.open() && key(wrong.result()).equals("npc.regnum-economy.editor.expired")
                            && npc.saveWithoutId(new CompoundTag()).equals(before),
                    "Another session token or another player's request changes nothing");

            ActionLimiter.reset(owner);
            var saved = NpcEditor.handle(owner, save(session, 1, revision, "Hilda the Baker", "Head baker", "banker",
                    "Fresh loaves!", "We bake at dawn."));
            h.assertTrue(saved.ok() && saved.request() == 1 && npc.getName().getString().equals("Hilda the Baker")
                            && npc.roleLabel().getString().equals("Head baker") && npc.greetingText().getString().equals("Fresh loaves!")
                            && npc.detailsText().getString().equals("We bake at dawn.") && npc.appearance() == NpcAppearance.BANKER
                            && saved.revision() != revision,
                    "Save applies every cosmetic field at once and changes the revision");
            long current = saved.revision();
            var replay = NpcEditor.handle(owner, save(session, 1, current, "Replayed", "", "merchant", "", ""));
            h.assertTrue(replay.open() && npc.getName().getString().equals("Hilda the Baker"),
                    "A repeated request ID is answered but not applied twice");
            var stale = NpcEditor.handle(owner, save(session, 2, revision, "Stale", "", "merchant", "", ""));
            h.assertTrue(stale.open() && !stale.ok() && key(stale.result()).equals("npc.regnum-economy.editor.stale")
                            && stale.revision() == current && npc.getName().getString().equals("Hilda the Baker"),
                    "A request built on an older revision is refused with the fresh state");

            before = npc.saveWithoutId(new CompoundTag());
            long id = 3;
            for (var bad : new Request[]{
                    save(session, id++, current, " ", "", "merchant", "", ""),
                    save(session, id++, current, "Hilda", "", "merchant", "line\nbreak", ""),
                    save(session, id++, current, "Hilda", "", "merchant", "", "x".repeat(RegnumNpc.DIALOGUE_LIMIT + 1)),
                    save(session, id++, current, "Hilda", "r".repeat(RegnumNpc.NAME_LIMIT + 1), "merchant", "", ""),
                    save(session, id++, current, "Hilda", "", "dragon", "", "")}) {
                ActionLimiter.reset(owner);
                var refused = NpcEditor.handle(owner, bad);
                h.assertTrue(refused.open() && !refused.ok() && npc.saveWithoutId(new CompoundTag()).equals(before),
                        "Invalid text or skin is refused without changing any field");
            }
            ActionLimiter.reset(owner);
            var defaults = NpcEditor.handle(owner, save(session, id++, current, "Hilda", "", "merchant", "", ""));
            h.assertTrue(defaults.ok() && key(npc.roleLabel()).equals("npc.regnum-economy.preset.baker.title")
                            && key(npc.greetingText()).equals("npc.regnum-economy.preset.baker.greeting"),
                    "Empty texts fall back to the preset's localized defaults");
            current = defaults.revision();

            // A second manager's change makes the first editor's view stale.
            ActionLimiter.reset(admin);
            var other = NpcEditor.start(admin, npc);
            var adminSave = NpcEditor.handle(admin, save(other.session(), 1, other.revision(), "Hilda", "", "merchant", "Admin words", ""));
            ActionLimiter.reset(owner);
            var raced = NpcEditor.handle(owner, save(session, id++, current, "Owner words", "", "merchant", "", ""));
            h.assertTrue(adminSave.ok() && !raced.ok() && npc.greetingText().getString().equals("Admin words")
                            && npc.getName().getString().equals("Hilda") && raced.snapshot().greeting().equals("Admin words"),
                    "Concurrent edits never overwrite each other silently");
            current = raced.revision();

            // Rate limit: a burst of saves is cut off and the rest are not applied.
            ActionLimiter.reset(owner);
            int applied = 0, limited = 0;
            for (int i = 0; i < ActionLimiter.BURST + 3; i++) {
                var reply = NpcEditor.handle(owner, save(session, id++, current, "Burst " + i, "", "merchant", "", ""));
                if (reply.ok()) {
                    applied++;
                    current = reply.revision();
                } else if (key(reply.result()).equals("npc.regnum-economy.result.rate_limited")) limited++;
            }
            h.assertTrue(limited > 0 && applied >= ActionLimiter.BURST && applied < ActionLimiter.BURST + 3
                            && npc.getName().getString().equals("Burst " + (applied - 1)),
                    "Editor saves share the per-player rate limit (" + applied + " applied)");

            ActionLimiter.reset(owner);
            var off = NpcEditor.handle(owner, Request.of(session, id++, current, NpcEditor.ACTIVE).withAmount(0));
            h.assertTrue(off.ok() && !npc.active() && !Npcs.canInteract(visitor, npc), "Deactivation hides the NPC from players");
            ActionLimiter.reset(owner);
            var on = NpcEditor.handle(owner, Request.of(session, id++, off.revision(), NpcEditor.ACTIVE).withAmount(1));
            h.assertTrue(on.ok() && npc.active(), "Activation restores it");

            owner.setPos(position.add(40, 0, 0));
            var away = NpcEditor.handle(owner, Request.of(session, id++, on.revision(), NpcEditor.REFRESH));
            owner.setPos(position);
            var after = NpcEditor.handle(owner, Request.of(session, id++, on.revision(), NpcEditor.REFRESH));
            h.assertTrue(!away.open() && key(away.result()).equals("npc.regnum-economy.editor.unavailable")
                            && !after.open() && key(after.result()).equals("npc.regnum-economy.editor.expired"),
                    "Losing the right to manage closes the session for good");

            var fresh = NpcEditor.start(owner, npc);
            age(owner, NpcEditor.SESSION_MS);
            var expired = NpcEditor.handle(owner, Request.of(fresh.session(), 1, fresh.revision(), NpcEditor.REFRESH));
            h.assertTrue(!expired.open(), "An idle session expires");
            var closing = NpcEditor.start(owner, npc);
            h.assertTrue(NpcEditor.handle(owner, Request.of(closing.session(), 1, closing.revision(), NpcEditor.CLOSE)) == null
                            && !NpcEditor.handle(owner, Request.of(closing.session(), 2, closing.revision(), NpcEditor.REFRESH)).open(),
                    "Close ends the session");
        } finally {
            if (npc != null) npc.discard();
            ops.remove(owner.getGameProfile());
            ops.remove(admin.getGameProfile());
        }
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_editor")
    public void offersAreEditedByIdAndStockAndFundsDoNotStaleTheEditor(GameTestHelper h) {
        var owner = TestPlayers.create(h);
        owner.setPos(above(h));
        var ops = owner.server.getPlayerList().getOps();
        ops.add(new ServerOpListEntry(owner.getGameProfile(), 2, false));
        RegnumNpc npc = null;
        try {
            ActionLimiter.reset(owner);
            npc = place(h, owner, "baker", "Hilda");
            credit(h, owner, 100);
            var state = NpcEditor.start(owner, npc);
            var session = state.session();
            var offer = state.snapshot().offers().getFirst();
            long id = 1;

            ActionLimiter.reset(owner);
            var updated = NpcEditor.handle(owner, Request.of(session, id++, state.revision(), NpcEditor.OFFER_UPDATE)
                    .withOffer(offer.id(), 8, 300, 50));
            var quote = quote(owner, npc, offer.id());
            h.assertTrue(updated.ok() && quote.quantity() == 8 && quote.ask() == 300 && quote.bid() == 50 && quote.stock() == 0
                            && ItemStack.isSameItemSameComponents(quote.item(), offer.item()) && owner.getMainHandItem().isEmpty()
                            && updated.revision() != state.revision(),
                    "Terms change by offer ID without holding the item; item and stock stay");
            long revision = updated.revision();
            // Both prices 0 is allowed by the existing offer rules (a listed offer that does not trade); only presets refuse it.
            for (var bad : new int[][]{{65, 300, 50}, {0, 300, 50}, {8, -1, 50}}) {
                ActionLimiter.reset(owner);
                var refused = NpcEditor.handle(owner, Request.of(session, id++, revision, NpcEditor.OFFER_UPDATE)
                        .withOffer(offer.id(), bad[0], bad[1], bad[2]));
                h.assertTrue(!refused.ok() && quote(owner, npc, offer.id()).quantity() == 8, "Invalid terms are refused");
            }
            ActionLimiter.reset(owner);
            var missing = NpcEditor.handle(owner, Request.of(session, id++, revision, NpcEditor.OFFER_UPDATE)
                    .withOffer(UUID.randomUUID(), 8, 300, 50));
            h.assertTrue(!missing.ok() && key(missing.result()).equals("npc.regnum-economy.result.stale"),
                    "An unknown offer ID is stale, never another offer");

            owner.getInventory().setItem(0, offer.item().copyWithCount(20));
            ActionLimiter.reset(owner);
            var deposited = NpcEditor.handle(owner, Request.of(session, id++, revision, NpcEditor.STOCK_DEPOSIT)
                    .withOffer(offer.id(), 0, 0, 0).withAmount(12));
            h.assertTrue(deposited.ok() && quote(owner, npc, offer.id()).stock() == 12 && owner.getInventory().getItem(0).getCount() == 8
                            && deposited.revision() == revision,
                    "Stock moves exactly and does not change the configuration revision");
            ActionLimiter.reset(owner);
            var tooMuch = NpcEditor.handle(owner, Request.of(session, id++, revision, NpcEditor.FUNDS_DEPOSIT).withAmount(101));
            h.assertTrue(!tooMuch.ok() && CoinBalances.get(owner) == 100 && NpcMerchants.catalog(owner, npc).funds() == 0,
                    "A deposit larger than the wallet moves nothing");
            ActionLimiter.reset(owner);
            var funded = NpcEditor.handle(owner, Request.of(session, id++, revision, NpcEditor.FUNDS_DEPOSIT).withAmount(40));
            h.assertTrue(funded.ok() && CoinBalances.get(owner) == 60 && NpcMerchants.catalog(owner, npc).funds() == 40
                            && funded.revision() == revision && funded.snapshot().funds() == 40 && funded.snapshot().wallet() == 60,
                    "Funds move exactly, with the same revision");
            ActionLimiter.reset(owner);
            var stocked = NpcEditor.handle(owner, Request.of(session, id++, revision, NpcEditor.OFFER_REMOVE)
                    .withOffer(offer.id(), 0, 0, 0));
            h.assertTrue(!stocked.ok() && key(stocked.result()).equals("npc.regnum-economy.result.stock")
                    && quote(owner, npc, offer.id()) != null, "An offer with stock cannot be removed");
            ActionLimiter.reset(owner);
            var collected = NpcEditor.handle(owner, Request.of(session, id++, revision, NpcEditor.STOCK_COLLECT)
                    .withOffer(offer.id(), 0, 0, 0).withAmount(12));
            ActionLimiter.reset(owner);
            var removed = NpcEditor.handle(owner, Request.of(session, id++, revision, NpcEditor.OFFER_REMOVE)
                    .withOffer(offer.id(), 0, 0, 0));
            h.assertTrue(collected.ok() && owner.getInventory().getItem(0).getCount() == 20 && removed.ok()
                            && quote(owner, npc, offer.id()) == null && removed.snapshot().offers().size() == 3
                            && removed.revision() != revision,
                    "Collected stock returns exactly; then the offer can be removed");
            ActionLimiter.reset(owner);
            var gone = NpcEditor.handle(owner, Request.of(session, id++, removed.revision(), NpcEditor.STOCK_COLLECT)
                    .withOffer(offer.id(), 0, 0, 0).withAmount(1));
            h.assertTrue(!gone.ok() && key(gone.result()).equals("npc.regnum-economy.result.stale"),
                    "A removed offer's ID is never redirected to the offer that took its place");
            ActionLimiter.reset(owner);
            var back = NpcEditor.handle(owner, Request.of(session, id++, removed.revision(), NpcEditor.FUNDS_COLLECT).withAmount(40));
            h.assertTrue(back.ok() && CoinBalances.get(owner) == 100 && NpcMerchants.catalog(owner, npc).funds() == 0,
                    "Funds come back exactly");
            ActionLimiter.reset(owner);
            h.assertTrue(NpcMerchants.settle(owner, npc.getUUID()) == NpcMerchants.Result.SUCCESS, "Clean up");
        } finally {
            if (npc != null) npc.discard();
            ops.remove(owner.getGameProfile());
        }
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_editor")
    public void presetsAndBuyerOffersGoThroughTheSameRules(GameTestHelper h) {
        var owner = TestPlayers.create(h);
        owner.setPos(above(h));
        var ops = owner.server.getPlayerList().getOps();
        ops.add(new ServerOpListEntry(owner.getGameProfile(), 2, false));
        RegnumNpc npc = null;
        try {
            credit(h, owner, 30);
            ActionLimiter.reset(owner);
            npc = place(h, owner, "miller", "Miller");
            var state = NpcEditor.start(owner, npc);
            var inventory = owner.getInventory().save(new ListTag());
            long id = 1;
            ActionLimiter.reset(owner);
            var mismatch = NpcEditor.handle(owner, Request.of(state.session(), id++, state.revision(), NpcEditor.PRESET)
                    .withText("regnum-economy:baker"));
            h.assertTrue(!mismatch.ok() && npc.preset().equals(RegnumEconomy.id("miller")), "A preset of another role is refused");
            ActionLimiter.reset(owner);
            var tanner = NpcPresets.find(RegnumEconomy.id("tanner"));
            var applied = NpcEditor.handle(owner, Request.of(state.session(), id++, state.revision(), NpcEditor.PRESET)
                    .withText(tanner.id().toString()));
            h.assertTrue(applied.ok() && npc.preset().equals(tanner.id()) && npc.appearance() == tanner.appearance()
                            && npc.getName().getString().equals("Miller") && CoinBalances.get(owner) == 30
                            && inventory.equals(owner.getInventory().save(new ListTag()))
                            && applied.snapshot().offers().size() > NpcPresets.find(RegnumEconomy.id("miller")).catalogue().size(),
                    "Applying a preset from the editor keeps the name, adds offers and moves nothing");
            var offer = applied.snapshot().offers().getFirst();
            ActionLimiter.reset(owner);
            var ask = NpcEditor.handle(owner, Request.of(state.session(), id++, applied.revision(), NpcEditor.OFFER_UPDATE)
                    .withOffer(offer.id(), offer.quantity(), 10, offer.bid()));
            h.assertTrue(!ask.ok() && quote(owner, npc, offer.id()).ask() == 0, "A buyer never gets a sale price");
            owner.getInventory().setItem(owner.getInventory().selected, new ItemStack(net.minecraft.world.item.Items.FLINT, 3));
            ActionLimiter.reset(owner);
            var held = NpcEditor.handle(owner, Request.of(state.session(), id++, applied.revision(), NpcEditor.OFFER_HELD)
                    .withOffer(null, 4, 0, 6));
            h.assertTrue(held.ok() && held.snapshot().offers().stream().anyMatch(candidate -> candidate.item().is(net.minecraft.world.item.Items.FLINT)
                            && candidate.bid() == 6 && candidate.stock() == 0) && owner.getMainHandItem().getCount() == 3,
                    "The held item becomes an offer with zero stock; the item stays in hand");
            ActionLimiter.reset(owner);
            h.assertTrue(NpcMerchants.settle(owner, npc.getUUID()) == NpcMerchants.Result.SUCCESS, "Clean up");
        } finally {
            if (npc != null) npc.discard();
            ops.remove(owner.getGameProfile());
        }
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_editor_failure")
    public void blockedOrFailedFinancialActionsMoveNothing(GameTestHelper h) throws Exception {
        var owner = TestPlayers.create(h);
        var position = above(h).add(4, 0, 4);
        owner.setPos(position);
        var ops = owner.server.getPlayerList().getOps();
        ops.add(new ServerOpListEntry(owner.getGameProfile(), 2, false));
        var level = h.getLevel();
        RegnumNpc npc = null;
        try {
            ActionLimiter.reset(owner);
            npc = place(h, owner, "baker", "Hilda");
            credit(h, owner, 100);
            var state = NpcEditor.start(owner, npc);
            var offer = state.snapshot().offers().getFirst();
            owner.getInventory().setItem(0, offer.item().copyWithCount(20));
            long revision = state.revision(), id = 1;
            var session = state.session();

            // Items on the cursor or in the crafting grid are not part of the saved inventory.
            owner.containerMenu.setCarried(new ItemStack(net.minecraft.world.item.Items.STONE));
            ActionLimiter.reset(owner);
            var carried = NpcEditor.handle(owner, Request.of(session, id++, revision, NpcEditor.FUNDS_DEPOSIT).withAmount(10));
            owner.containerMenu.setCarried(ItemStack.EMPTY);
            owner.inventoryMenu.getCraftSlots().setItem(0, new ItemStack(net.minecraft.world.item.Items.STONE));
            ActionLimiter.reset(owner);
            var crafting = NpcEditor.handle(owner, Request.of(session, id++, revision, NpcEditor.STOCK_DEPOSIT)
                    .withOffer(offer.id(), 0, 0, 0).withAmount(5));
            owner.inventoryMenu.getCraftSlots().setItem(0, ItemStack.EMPTY);
            h.assertTrue(!carried.ok() && !crafting.ok() && CoinBalances.get(owner) == 100
                            && owner.getInventory().getItem(0).getCount() == 20 && NpcMerchants.catalog(owner, npc).funds() == 0
                            && quote(owner, npc, offer.id()).stock() == 0,
                    "A cursor or crafting-grid item blocks funds and stock moves");

            // A failed save rolls back wallet, inventory, funds and stock.
            var root = owner.server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT);
            var directory = root.resolve("data");
            var backup = root.resolve("data-editor-failure-fixture");
            java.nio.file.Files.move(directory, backup);
            State funds, stock;
            try {
                java.nio.file.Files.createFile(directory);
                ActionLimiter.reset(owner);
                funds = NpcEditor.handle(owner, Request.of(session, id++, revision, NpcEditor.FUNDS_DEPOSIT).withAmount(10));
                ActionLimiter.reset(owner);
                stock = NpcEditor.handle(owner, Request.of(session, id++, revision, NpcEditor.STOCK_DEPOSIT)
                        .withOffer(offer.id(), 0, 0, 0).withAmount(5));
            } finally {
                java.nio.file.Files.deleteIfExists(directory);
                java.nio.file.Files.move(backup, directory);
            }
            h.assertTrue(!funds.ok() && !stock.ok() && key(funds.result()).equals("npc.regnum-economy.result.save_failed")
                            && CoinBalances.get(owner) == 100 && owner.getInventory().getItem(0).getCount() == 20
                            && NpcMerchants.catalog(owner, npc).funds() == 0 && quote(owner, npc, offer.id()).stock() == 0,
                    "A journal write failure moves no copper or items");
            ActionLimiter.reset(owner);
            var retry = NpcEditor.handle(owner, Request.of(session, id++, revision, NpcEditor.FUNDS_DEPOSIT).withAmount(10));
            h.assertTrue(retry.ok() && CoinBalances.get(owner) == 90 && NpcMerchants.catalog(owner, npc).funds() == 10,
                    "After recovery the same action commits exactly once");

            // A wall between the manager and the NPC closes the editor.
            var between = BlockPos.containing(npc.position()).offset(2, 0, 0);
            owner.setPos(npc.position().add(4, 0, 0));
            level.setBlockAndUpdate(between, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(between.above(), net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
            var blind = NpcEditor.handle(owner, Request.of(session, id++, revision, NpcEditor.REFRESH));
            level.removeBlock(between, false);
            level.removeBlock(between.above(), false);
            h.assertTrue(!blind.open(), "Without line of sight the session closes");

            owner.setPos(npc.position());
            ActionLimiter.reset(owner);
            h.assertTrue(NpcMerchants.settle(owner, npc.getUUID()) == NpcMerchants.Result.SUCCESS
                    && CoinBalances.get(owner) == 100, "Clean up: settlement returns the funds");
            var again = NpcEditor.start(owner, npc);
            owner.disconnect();
            var offline = NpcEditor.handle(owner, save(again.session(), 1, again.revision(), "Offline", "", "merchant", "", ""));
            h.assertTrue(!offline.open() && npc.getName().getString().equals("Hilda"),
                    "A player who may not act (disconnected or not signed in) changes nothing");
        } finally {
            if (npc != null) npc.discard();
            ops.remove(owner.getGameProfile());
        }
        h.assertTrue(WalletPersistence.available(owner.server), "Persistence stays available");
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_editor_city")
    public void cityManagersWithoutTreasuryAuthorityEditOnlyCosmetics(GameTestHelper h) {
        var center = h.absolutePos(BlockPos.ZERO);
        var pos = new BlockPos((center.getX() & ~15) + 8, 64, (center.getZ() & ~15) + 40);
        var chunk = new net.minecraft.world.level.ChunkPos(pos);
        h.getLevel().setChunkForced(chunk.x, chunk.z, true);
        h.runAfterDelay(10, () -> {
            try {
                checkCity(h, pos);
            } catch (FoundingException failure) {
                throw new IllegalStateException("Could not prepare the editor city fixture", failure);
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
        var city = service.cities().found(owner, block.getObeliskId(), "Editor Town", 2);
        var ref = EntityRef.city(city.id());
        service.citizenship().invite(owner, citizen);
        service.citizenship().accept(citizen, city.id());
        citizen.setPos(Vec3.atBottomCenterOf(pos.offset(2, 0, 0)));
        owner.setPos(Vec3.atBottomCenterOf(pos.offset(-2, 0, 0)));
        ActionLimiter.reset(owner);
        var npc = place(h, owner, "baker", "Town baker");
        h.assertTrue(NationsApi.get(level.getServer()).setRolePermissions(owner, ref, "CITIZEN",
                Set.of(EconomyPermission.ECONOMY_MANAGE_MARKET)).valid(), "Delegate market management only");
        var state = NpcEditor.start(citizen, npc);
        long funds = MerchantPersistenceTests.cityFunds(owner, city.id());
        var offer = state.snapshot().offers().getFirst();
        h.assertTrue(state.open() && !state.snapshot().has(NpcEditor.Snapshot.STOCK)
                        && !state.snapshot().has(NpcEditor.Snapshot.RETURN) && state.snapshot().has(NpcEditor.Snapshot.CITY)
                        && state.snapshot().wallet() == funds,
                "A market manager without treasury authority sees the catalogue read-only with the city treasury balance");
        long id = 1;
        for (var request : new Request[]{
                Request.of(state.session(), id++, state.revision(), NpcEditor.OFFER_UPDATE).withOffer(offer.id(), 1, 1, 0),
                Request.of(state.session(), id++, state.revision(), NpcEditor.FUNDS_COLLECT).withAmount(1),
                Request.of(state.session(), id++, state.revision(), NpcEditor.OFFER_REMOVE).withOffer(offer.id(), 0, 0, 0)}) {
            ActionLimiter.reset(citizen);
            var refused = NpcEditor.handle(citizen, request);
            h.assertTrue(!refused.ok() && key(refused.result()).equals("npc.regnum-economy.result.permission"),
                    "Catalogue and escrow actions need treasury authority (got " + key(refused.result()) + ", open " + refused.open() + ")");
        }
        ActionLimiter.reset(citizen);
        var cosmetic = NpcEditor.handle(citizen, save(state.session(), id++, state.revision(), "Town baker", "", "merchant",
                "Welcome to Editor Town!", ""));
        h.assertTrue(cosmetic.ok() && npc.greetingText().getString().equals("Welcome to Editor Town!")
                        && quote(owner, npc, offer.id()).quantity() == offer.quantity()
                        && MerchantPersistenceTests.cityFunds(owner, city.id()) == funds,
                "Cosmetic edits work; terms and the treasury are untouched");
        var managed = NpcEditor.start(owner, npc);
        ActionLimiter.reset(owner);
        var terms = NpcEditor.handle(owner, Request.of(managed.session(), 1, managed.revision(), NpcEditor.OFFER_UPDATE)
                .withOffer(offer.id(), offer.quantity(), offer.ask() + 1, offer.bid()));
        h.assertTrue(managed.snapshot().has(NpcEditor.Snapshot.STOCK) && managed.snapshot().has(NpcEditor.Snapshot.RETURN)
                        && managed.snapshot().wallet() == funds && terms.ok(), "The city owner may change terms");
        ActionLimiter.reset(owner);
        h.assertTrue(NpcMerchants.settle(owner, npc.getUUID()) == NpcMerchants.Result.SUCCESS, "Clean up");
        npc.discard();
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_editor")
    public void faceRemoveAndInvertedSpreadRule(GameTestHelper h) {
        var owner = TestPlayers.create(h);
        var position = above(h);
        owner.setPos(position);
        var ops = owner.server.getPlayerList().getOps();
        ops.add(new ServerOpListEntry(owner.getGameProfile(), 2, false));
        var spreadRule = owner.server.getGameRules().getRule(NpcMerchants.BLOCK_INVERTED_SPREAD);
        boolean originalSpread = spreadRule.get();
        RegnumNpc npc = null;
        try {
            ActionLimiter.reset(owner);
            npc = place(h, owner, "baker", "Hilda");
            credit(h, owner, 100);
            var state = NpcEditor.start(owner, npc);
            var session = state.session();
            long rev = state.revision(), id = 1;
            var offer = state.snapshot().offers().getFirst();

            // Inverted spread gamerule blocks bid > ask when enabled.
            spreadRule.set(true, owner.server);
            ActionLimiter.reset(owner);
            var inverted = NpcEditor.handle(owner, Request.of(session, id++, rev, NpcEditor.OFFER_UPDATE)
                    .withOffer(offer.id(), 4, 10, 20));
            h.assertTrue(!inverted.ok() && key(inverted.result()).equals("npc.regnum-economy.result.invalid"),
                    "Inverted spread is refused when regnumEconomyBlockInvertedNpcSpread is true");
            ActionLimiter.reset(owner);
            var validSpread = NpcEditor.handle(owner, Request.of(session, id++, rev, NpcEditor.OFFER_UPDATE)
                    .withOffer(offer.id(), 4, 20, 10));
            h.assertTrue(validSpread.ok(), "Normal spread succeeds when inverted spreads are blocked");
            rev = validSpread.revision();

            // FACE rotates the NPC toward the manager.
            npc.setYRot(0f);
            owner.setPos(npc.position().add(2, 0, 0));
            ActionLimiter.reset(owner);
            var faced = NpcEditor.handle(owner, Request.of(session, id++, rev, NpcEditor.FACE));
            h.assertTrue(faced.ok() && Math.abs(npc.getYRot() - (-90f)) < 5f,
                    "Face action turns the NPC toward the manager");

            // REMOVE is blocked while escrow holds funds, then succeeds once emptied.
            ActionLimiter.reset(owner);
            var funded = NpcEditor.handle(owner, Request.of(session, id++, rev, NpcEditor.FUNDS_DEPOSIT).withAmount(25));
            h.assertTrue(funded.ok() && !funded.snapshot().has(NpcEditor.Snapshot.EMPTY_ESCROW),
                    "Non-empty escrow clears EMPTY_ESCROW flag");
            ActionLimiter.reset(owner);
            var blocked = NpcEditor.handle(owner, Request.of(session, id++, rev, NpcEditor.REMOVE));
            h.assertTrue(blocked.open() && !blocked.ok() && !npc.isRemoved(),
                    "Editor remove refuses to delete an NPC with funds in escrow");
            ActionLimiter.reset(owner);
            var collected = NpcEditor.handle(owner, Request.of(session, id++, rev, NpcEditor.FUNDS_COLLECT).withAmount(25));
            h.assertTrue(collected.ok() && collected.snapshot().has(NpcEditor.Snapshot.EMPTY_ESCROW),
                    "Emptying escrow restores EMPTY_ESCROW flag");
            ActionLimiter.reset(owner);
            var removed = NpcEditor.handle(owner, Request.of(session, id++, rev, NpcEditor.REMOVE));
            h.assertTrue(!removed.open() && removed.ok() && npc.isRemoved(),
                    "Editor remove discards the NPC and closes the session with ok=true");
            npc = null;
        } finally {
            spreadRule.set(originalSpread, owner.server);
            if (npc != null) npc.discard();
            ops.remove(owner.getGameProfile());
        }
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_editor_tax")
    public void cityNpcTradeTaxAndOrphanTreasurySweep(GameTestHelper h) {
        var center = h.absolutePos(BlockPos.ZERO);
        var pos = new BlockPos((center.getX() & ~15) + 8, 64, (center.getZ() & ~15) + 88);
        var chunk = new net.minecraft.world.level.ChunkPos(pos);
        h.getLevel().setChunkForced(chunk.x, chunk.z, true);
        h.runAfterDelay(10, () -> {
            var server = h.getLevel().getServer();
            var taxRule = server.getGameRules().getRule(NpcMerchants.NPC_TAX_ENABLED);
            boolean originalTax = taxRule.get();
            RegnumNpc npc = null;
            try {
                var owner = TestPlayers.create(h);
                var buyer = TestPlayers.create(h);
                var level = h.getLevel();
                owner.setPos(Vec3.atBottomCenterOf(pos));
                level.setBlockAndUpdate(pos, ModBlocks.CITY_OBELISK.defaultBlockState());
                var service = KingdomService.get(server);
                var block = (CityObeliskBlockEntity) level.getBlockEntity(pos);
                service.cities().select(owner, pos);
                var city = service.cities().found(owner, block.getObeliskId(), "Tax Town", 2);
                buyer.setPos(Vec3.atBottomCenterOf(pos.offset(2, 0, 0)));
                owner.setPos(Vec3.atBottomCenterOf(pos.offset(-2, 0, 0)));

                MerchantPersistenceTests.fundCity(owner, city.id(), 1_000);
                MerchantPersistenceTests.setCityTaxRate(owner, city.id(), 10);
                taxRule.set(true, server);

                ActionLimiter.reset(owner);
                npc = place(h, owner, "baker", "Taxed Baker");
                var offer = NpcMerchants.catalog(owner, npc).goods().getFirst();
                ActionLimiter.reset(owner);
                h.assertTrue(NpcMerchants.updateOffer(owner, npc, offer.id(), 1, 100, 50) == NpcMerchants.Result.SUCCESS,
                        "Set known prices for tax calculation");
                owner.getInventory().setItem(0, offer.item().copyWithCount(4));
                ActionLimiter.reset(owner);
                h.assertTrue(NpcMerchants.transferStock(owner, npc, offer.id(), 4, true) == NpcMerchants.Result.SUCCESS,
                        "Stock merchant");
                ActionLimiter.reset(owner);
                h.assertTrue(NpcMerchants.transferFunds(owner, npc, 200, true) == NpcMerchants.Result.SUCCESS,
                        "Fund merchant");

                // Purchase: buyer pays 100, merchant gets 90, city treasury gets 10.
                credit(h, buyer, 500);
                long treasuryBefore = MerchantPersistenceTests.cityFunds(owner, city.id());
                long escrowBefore = NpcMerchants.catalog(owner, npc).funds();
                var liveQuote = quote(buyer, npc, offer.id());
                ActionLimiter.reset(buyer);
                h.assertTrue(NpcMerchants.trade(buyer, npc, liveQuote, true, 1) == NpcMerchants.Result.SUCCESS,
                        "Taxed purchase succeeds");
                h.assertTrue(CoinBalances.get(buyer) == 400
                                && NpcMerchants.catalog(owner, npc).funds() == escrowBefore + 90
                                && MerchantPersistenceTests.cityFunds(owner, city.id()) == treasuryBefore + 10,
                        "10% city trade tax splits purchase 90/10 between merchant escrow and city treasury");

                // Sale: merchant pays 50, seller gets 45, city treasury gets 5.
                treasuryBefore = MerchantPersistenceTests.cityFunds(owner, city.id());
                escrowBefore = NpcMerchants.catalog(owner, npc).funds();
                liveQuote = quote(buyer, npc, offer.id());
                ActionLimiter.reset(buyer);
                h.assertTrue(NpcMerchants.trade(buyer, npc, liveQuote, false, 1) == NpcMerchants.Result.SUCCESS,
                        "Taxed sale succeeds");
                h.assertTrue(CoinBalances.get(buyer) == 445
                                && NpcMerchants.catalog(owner, npc).funds() == escrowBefore - 50
                                && MerchantPersistenceTests.cityFunds(owner, city.id()) == treasuryBefore + 5,
                        "10% city trade tax splits sale 45/5 between seller and city treasury");

                // Orphan treasury detection & sweep.
                var activeRef = EntityRef.city(city.id());
                var orphanRef = EntityRef.city(UUID.randomUUID());
                MerchantPersistenceTests.fundCity(owner, orphanRef.id(), 500);
                var orphans = dev.regnum.economy.market.Markets.orphanTreasuries(server);
                h.assertTrue(orphans.stream().noneMatch(o -> o.ref().equals(activeRef))
                                && orphans.stream().anyMatch(o -> o.ref().equals(orphanRef) && o.coins() == 500),
                        "Orphan list excludes active city and includes missing city treasury");
                h.assertTrue("active".equals(dev.regnum.economy.market.Markets.sweepOrphanTreasury(server, activeRef, "test").status()),
                        "Sweep refuses an active city treasury");
                var swept = dev.regnum.economy.market.Markets.sweepOrphanTreasury(server, orphanRef, "test");
                h.assertTrue("ok".equals(swept.status()) && swept.burned() == 500
                                && dev.regnum.economy.market.Markets.orphanTreasuries(server).stream().noneMatch(o -> o.ref().equals(orphanRef)),
                        "Sweep burns orphan treasury coins and removes the record");

                ActionLimiter.reset(owner);
                h.assertTrue(NpcMerchants.settle(owner, npc.getUUID()) == NpcMerchants.Result.SUCCESS, "Clean up");
                npc.discard();
                npc = null;
                h.succeed();
            } catch (FoundingException failure) {
                throw new IllegalStateException("Tax and orphan sweep test failed", failure);
            } finally {
                taxRule.set(originalTax, server);
                if (npc != null) npc.discard();
                h.getLevel().setChunkForced(chunk.x, chunk.z, false);
            }
        });
    }

    private static RegnumNpc place(GameTestHelper h, ServerPlayer owner, String preset, String name) {
        var outcome = NpcPresetActions.create(owner, NpcPresets.find(RegnumEconomy.id(preset)), name);
        h.assertTrue(outcome.success(), "Place " + preset + ": " + outcome.messages().stream().map(Component::getString).toList());
        return outcome.npc();
    }

    private static Request save(UUID session, long request, long revision, String name, String roleTitle, String appearance,
                                String greeting, String details) {
        return Request.of(session, request, revision, NpcEditor.SAVE).withIdentity(name, roleTitle, appearance, greeting, details);
    }

    private static NpcMerchants.Quote quote(ServerPlayer player, RegnumNpc npc, UUID offer) {
        return NpcMerchants.catalog(player, npc).goods().stream().filter(quote -> quote.id().equals(offer)).findFirst().orElse(null);
    }

    /** Move the player's editor session's last activity into the past. */
    private static void age(ServerPlayer player, long millis) throws Exception {
        var field = NpcEditor.class.getDeclaredField("SESSIONS");
        field.setAccessible(true);
        var session = ((Map<?, ?>) field.get(null)).get(player.getUUID());
        var touched = session.getClass().getDeclaredField("touched");
        touched.setAccessible(true);
        touched.setLong(session, touched.getLong(session) - millis);
    }

    private static String key(Component text) {
        return text.getContents() instanceof TranslatableContents translatable ? translatable.getKey() : text.getString();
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
