package dev.regnum.economy.npc;

import dev.regnum.economy.TestPlayers;
import dev.regnum.economy.market.NpcMerchants;
import dev.regnum.economy.market.NpcMerchants.Result;
import dev.regnum.economy.money.CoinBalances;
import dev.regnum.economy.money.JournalReplay;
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
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

public final class NpcIntegrationTests implements FabricGameTest {
    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_integration")
    public void buyerUsesBidAndRejectsChangedTermsWithoutMovingAssets(GameTestHelper h) throws Exception {
        var owner = TestPlayers.create(h);
        var visitor = TestPlayers.create(h);
        var position = aboveTest(h);
        owner.setPos(position);
        visitor.setPos(position.add(2, 0, 0));
        var players = owner.server.getPlayerList();
        players.getOps().add(new net.minecraft.server.players.ServerOpListEntry(owner.getGameProfile(), 2, false));
        try {
            var dispatcher = owner.server.getCommands().getDispatcher();
            var source = owner.createCommandSourceStack();
            h.assertTrue(dispatcher.execute("economy npc create regnum-economy:buyer Miller", source) == 1,
                    "The placement command accepts the buyer role");
            var npc = h.getLevel().getEntitiesOfClass(RegnumNpc.class, owner.getBoundingBox().inflate(4),
                    entity -> entity.role() == NpcRole.BUYER && owner.getUUID().equals(entity.proprietor())).getFirst();
            var wheat = new ItemStack(Items.WHEAT, 4);
            wheat.set(DataComponents.CUSTOM_NAME, Component.literal("Miller's wheat"));
            owner.getInventory().setItem(0, wheat.copy());
            visitor.getInventory().setItem(0, wheat.copy());
            visitor.getInventory().setItem(1, new ItemStack(Items.WHEAT, 6));
            String id = npc.getStringUUID();
            var catalog = NpcMerchants.catalog(owner, npc);
            h.assertTrue(dispatcher.execute("economy npc offer " + id + " 2 10 6", source) == 0
                    && catalog.goods().isEmpty(), "The buyer rejects an ask price");
            h.assertTrue(dispatcher.execute("economy npc offer " + id + " 2 0 6", source) == 1,
                    "The existing offer command sets the buyer's bid");
            credit(h, owner, 100);
            h.assertTrue(dispatcher.execute("economy npc funds deposit " + id + " 30", source) == 1
                    && CoinBalances.get(owner) == 70, "The existing funds command funds wilderness buyer escrow");
            h.assertTrue(dev.regnum.economy.inventory.InventoryPlan.countMatching(visitor.getInventory(), wheat) == 4,
                    "Only the exact components count toward an offer");

            var reviewed = quote(owner, npc);
            UUID stale = buyerConfirmation(h, visitor, npc, reviewed, Result.STALE);
            h.assertTrue(dispatcher.execute("economy npc offer " + id + " 2 0 8", source) == 1, "Operator changes the bid");
            h.assertTrue(dispatcher.execute("economy npc offer " + id + " 2 0 6", source) == 1
                            && NpcMerchants.trade(visitor, npc, reviewed, false) == Result.STALE,
                    "Restoring the old price does not restore a superseded sale review");
            h.assertTrue(dispatcher.execute("economy npc offer " + id + " 2 0 8", source) == 1, "Operator restores the intended bid");
            NpcInteractions.select(visitor, new NpcPackets.Select(stale, 0, ""));
            var afterRejection = NpcMerchants.catalog(owner, npc);
            h.assertTrue(ItemStack.matches(visitor.getMainHandItem(), wheat) && CoinBalances.get(visitor) == 0
                    && afterRejection.goods().getFirst().stock() == 0 && afterRejection.funds() == 30,
                    "Rejected sale leaves inventory, wallet, stock and escrow unchanged");

            var current = afterRejection.goods().getFirst();
            var confirmation = new NpcPackets.Select(buyerConfirmation(h, visitor, npc, current, Result.SUCCESS), 0, "");
            NpcInteractions.select(visitor, confirmation);
            NpcInteractions.select(visitor, confirmation);
            var afterSale = NpcMerchants.catalog(owner, npc);
            h.assertTrue(ItemStack.matches(visitor.getMainHandItem(), wheat.copyWithCount(2))
                    && visitor.getInventory().getItem(1).getCount() == 6 && CoinBalances.get(visitor) == 8
                    && afterSale.goods().getFirst().stock() == 2 && afterSale.funds() == 22,
                    "One confirmed lot moves only matching items into stock and pays copper once from the escrow");
            h.assertTrue(NpcMerchants.trade(visitor, npc,
                    new NpcMerchants.Quote(current.id(), current.item(), 2, 1, 8, 2, current.termsVersion()), true) == Result.STALE,
                    "The settlement entry point refuses purchases from a buyer");
            var stocked = afterSale.goods().getFirst();
            owner.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.STONE));
            h.assertTrue(NpcMerchants.editBuyerOffer(owner, npc, stocked, 0, 40) == Result.INVALID
                            && NpcMerchants.editBuyerOffer(owner, npc, stocked, 65, 40) == Result.INVALID
                            && NpcMerchants.editBuyerOffer(owner, npc, stocked, 1, -1) == Result.INVALID
                            && NpcMerchants.editBuyerOffer(owner, npc, stocked, 1, 0) == Result.INVALID,
                    "Buyer form values are checked on the server");
            h.assertTrue(NpcMerchants.editBuyerOffer(visitor, npc, stocked, 1, 22) == Result.PERMISSION
                            && NpcMerchants.addBuyerOffer(visitor, npc, wheat, 1, 2) == Result.PERMISSION
                            && NpcMerchants.removeBuyerOffer(visitor, npc, stocked) == Result.PERMISSION,
                    "A customer cannot edit, add or remove a buy offer");
            h.assertTrue(NpcMerchants.editBuyerOffer(owner, npc, stocked, 1, 22) == Result.SUCCESS
                            && NpcMerchants.editBuyerOffer(owner, npc, stocked, 2, 9) == Result.STALE,
                    "A superseded edit cannot overwrite current terms");
            var edited = quote(owner, npc);
            h.assertTrue(edited.id().equals(stocked.id()) && edited.stock() == 2 && edited.ask() == 0
                            && edited.quantity() == 1 && edited.bid() == 22 && ItemStack.isSameItemSameComponents(edited.item(), wheat),
                    "An edit without the original item held preserves identity, components and accumulated stock");
            var buyerFile = owner.server.getWorldPath(LevelResource.ROOT).resolve("data/regnum_economy_markets.dat");
            var diskOffers = NbtIo.readCompressed(buyerFile, NbtAccounter.unlimitedHeap()).getCompound("data")
                    .getList("merchants", Tag.TAG_COMPOUND);
            boolean found = diskOffers.stream().map(CompoundTag.class::cast).filter(entry -> entry.getUUID("npc").equals(npc.getUUID()))
                    .map(entry -> entry.getList("goods", Tag.TAG_COMPOUND).getCompound(0))
                    .anyMatch(entry -> entry.getUUID("id").equals(edited.id()) && entry.getInt("quantity") == 1
                            && entry.getLong("bid") == 22 && entry.getInt("stock") == 2);
            h.assertTrue(found && NpcMerchants.removeBuyerOffer(owner, npc, edited) == Result.BUYER_STOCK,
                    "The new terms and stock are durable and the stocked offer cannot be removed");
            var another = TestPlayers.create(h);
            another.setPos(visitor.position());
            another.getInventory().setItem(0, wheat.copy());
            var firstSale = new NpcPackets.Select(buyerConfirmation(h, visitor, npc, edited, Result.SUCCESS), 0, "");
            var secondSale = new NpcPackets.Select(buyerConfirmation(h, another, npc, edited, Result.MERCHANT_FUNDS), 0, "");
            NpcInteractions.select(visitor, firstSale);
            NpcInteractions.select(another, secondSale);
            h.assertTrue(CoinBalances.get(visitor) == 30 && CoinBalances.get(another) == 0
                            && ItemStack.matches(another.getMainHandItem(), wheat) && quote(owner, npc).stock() == 3
                            && NpcMerchants.catalog(owner, npc).funds() == 0,
                    "Simultaneous reviews cannot spend the same escrow twice");
            h.assertTrue(NpcMerchants.transferFunds(owner, npc, 22, true) == Result.SUCCESS, "Refund the buyer for rejection checks");
            another.getInventory().setItem(0, new ItemStack(Items.WHEAT, 4));
            h.assertTrue(NpcMerchants.trade(another, npc, edited, false) == Result.ITEM,
                    "Plain wheat cannot satisfy the component-specific buy offer");
            another.getInventory().setItem(0, wheat.copy());
            credit(h, another, Long.MAX_VALUE);
            h.assertTrue(NpcMerchants.trade(another, npc, edited, false) == Result.LIMIT,
                    "A sale cannot overflow the customer's wallet");
            for (int index = 0; index < owner.getInventory().items.size(); index++) {
                owner.getInventory().setItem(index, wheat.copyWithCount(64));
            }
            h.assertTrue(NpcMerchants.transferStock(owner, npc, 1, NpcMerchants.STOCK_LIMIT - 3, true) == Result.SUCCESS,
                    "Fill the offer to its stock limit");
            h.assertTrue(NpcMerchants.trade(another, npc, edited, false) == Result.STOCK_FULL
                            && ItemStack.matches(another.getMainHandItem(), wheat) && CoinBalances.get(another) == Long.MAX_VALUE
                            && NpcMerchants.catalog(owner, npc).funds() == 22 && quote(owner, npc).stock() == NpcMerchants.STOCK_LIMIT,
                    "Invalid sales leave wallet, inventory, stock and escrow intact");
            h.assertTrue(dispatcher.execute("economy npc remove " + id, source) == 0 && npc.isAlive(),
                    "Buyer removal protects remaining stock and funds");
        } finally {
            players.deop(owner.getGameProfile());
        }
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_integration")
    public void buyerAddAndRemovalCheckHeldComponentsAndCatalogueCapacity(GameTestHelper h) {
        var owner = TestPlayers.create(h);
        var position = aboveTest(h);
        owner.setPos(position);
        var npc = Npcs.TYPE.create(h.getLevel());
        npc.moveTo(position.x, position.y, position.z, 0, 0);
        npc.configure(owner.getUUID(), null, NpcRole.BUYER, "Capacity test");
        h.assertTrue(h.getLevel().addFreshEntity(npc), "Buyer loads in wilderness");
        var item = new ItemStack(Items.WHEAT, 4);
        owner.setItemInHand(InteractionHand.MAIN_HAND, item);
        h.assertTrue(NpcMerchants.addBuyerOffer(owner, npc, new ItemStack(Items.IRON_INGOT), 1, 6) == Result.STALE,
                "Changing the reference item invalidates an open add form");
        for (int i = 0; i < NpcMerchants.OFFER_LIMIT; i++) {
            item.set(DataComponents.CUSTOM_NAME, Component.literal("Wheat " + i));
            h.assertTrue(NpcMerchants.addBuyerOffer(owner, npc, item.copyWithCount(1), 1, 6) == Result.SUCCESS
                            && owner.getMainHandItem().getCount() == 4,
                    "Add uses an exact template and leaves the held stack in place");
        }
        h.assertTrue(NpcMerchants.addBuyerOffer(owner, npc, item, 2, 7) == Result.OFFER_EXISTS,
                "A stale add form cannot overwrite a newly created matching offer");
        item.set(DataComponents.CUSTOM_NAME, Component.literal("Extra wheat"));
        h.assertTrue(NpcMerchants.addBuyerOffer(owner, npc, item, 1, 6) == Result.CATALOGUE_FULL,
                "A seventeenth offer is rejected");
        var removed = quote(owner, npc);
        h.assertTrue(NpcMerchants.removeBuyerOffer(owner, npc, removed) == Result.SUCCESS
                        && NpcMerchants.removeBuyerOffer(owner, npc, removed) == Result.STALE,
                "Only a currently reviewed empty offer can be removed");
        h.succeed();
    }

    private static UUID buyerConfirmation(GameTestHelper h, ServerPlayer visitor, RegnumNpc npc,
                                          NpcMerchants.Quote quote, Result expected) {
        return NpcInteractions.issue(visitor, npc, false, 0, List.of(new NpcInteractions.Choice(Component.empty(),
                ignored -> h.assertTrue(NpcMerchants.trade(visitor, npc, quote, false) == expected, "Buyer checks the reviewed terms"))));
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_integration")
    public void createdNpcUsesVanillaIdentityAndRejectsMalformedOrDuplicateData(GameTestHelper h) throws Exception {
        var proprietor = TestPlayers.create(h);
        var visitor = TestPlayers.create(h);
        var level = h.getLevel();
        Vec3 position = aboveTest(h);
        proprietor.setPos(position);
        visitor.setPos(position.add(2, 0, 0));
        h.assertTrue(Npcs.create(proprietor, NpcRole.GUARD, "Sentry") == null, "Wilderness creation requires operator access");
        var players = level.getServer().getPlayerList();
        players.getOps().add(new net.minecraft.server.players.ServerOpListEntry(proprietor.getGameProfile(), 2, false));
        RegnumNpc npc;
        try {
            npc = Npcs.create(proprietor, NpcRole.GUARD, "Sentry");
        } finally {
            players.deop(proprietor.getGameProfile());
        }
        h.assertTrue(npc != null, "Operator can place an NPC");
        h.assertTrue(Npcs.canManage(proprietor, npc) && !Npcs.canManage(visitor, npc), "Only the wilderness proprietor can edit");
        var nameTag = new ItemStack(Items.NAME_TAG);
        nameTag.set(DataComponents.CUSTOM_NAME, Component.literal("Unauthorized name"));
        visitor.setItemInHand(InteractionHand.MAIN_HAND, nameTag);
        npc.interact(visitor, InteractionHand.MAIN_HAND);
        h.assertTrue(npc.getName().getString().equals("Sentry") && nameTag.getCount() == 1,
                "Vanilla name tags cannot bypass NPC configuration permissions");
        npc.appearance(NpcAppearance.OFFICIAL);
        npc.roleTitle("Watch captain");
        npc.greeting("Welcome, traveler.");
        npc.details("The road leads east.");
        var saved = npc.saveWithoutId(new CompoundTag());
        var reloaded = Npcs.TYPE.create(level);
        reloaded.load(saved.copy());
        h.assertTrue(reloaded.getUUID().equals(npc.getUUID()) && reloaded.role() == NpcRole.GUARD
                        && reloaded.appearance() == NpcAppearance.OFFICIAL && reloaded.greeting().equals(npc.greeting())
                        && reloaded.details().equals(npc.details()) && reloaded.roleTitle().equals("Watch captain")
                        && reloaded.proprietor().equals(proprietor.getUUID()),
                "Vanilla entity serialization retains NPC identity and configuration");
        h.assertTrue(!level.addFreshEntity(reloaded), "A loaded UUID cannot be added twice");
        npc.discard();
        h.assertTrue(level.addFreshEntity(reloaded) && Npcs.canInteract(visitor, reloaded), "The restored entity is interactable");
        visitor.setPos(position.add(7, 0, 0));
        h.assertTrue(!Npcs.canInteract(visitor, reloaded), "Interaction outside the server range is denied");
        var invalid = saved.copy();
        invalid.getCompound("RegnumNpc").putInt("version", Integer.MAX_VALUE);
        var rejected = Npcs.TYPE.create(level);
        rejected.load(invalid);
        h.assertTrue(!rejected.active() && rejected.proprietor() == null
                        && rejected.saveWithoutId(new CompoundTag()).get("RegnumNpc").equals(invalid.get("RegnumNpc")),
                "Unknown NPC data stays inactive and is preserved");
        var commands = level.getServer().getCommands().getDispatcher();
        visitor.setPos(position.add(2, 0, 0));
        String remove = "economy npc remove " + reloaded.getStringUUID();
        h.assertTrue(commands.execute(remove, visitor.createCommandSourceStack()) == 0 && reloaded.isAlive(),
                "Unauthorized removal through Brigadier is rejected");
        h.assertTrue(commands.execute(remove, proprietor.createCommandSourceStack()) == 1
                        && !Npcs.canInteract(proprietor, reloaded), "The proprietor can remove the live entity");
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_integration")
    public void merchantConservesItemsAndCopperAndConsumesConfirmOnce(GameTestHelper h) throws Exception {
        var seller = TestPlayers.create(h);
        var shopper = TestPlayers.create(h);
        Vec3 position = aboveTest(h);
        var npc = placeMerchant(h, seller, position, null);
        shopper.setPos(position.add(2, 0, 0));
        var named = new ItemStack(Items.STONE, 6);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("Mason's stone"));
        seller.getInventory().setItem(0, named.copy());
        var offered = NpcMerchants.offer(seller, npc, 2, 10, 8);
        h.assertTrue(offered == Result.SUCCESS, "Owner configures both sides of an offer: " + offered
                + ", visible=" + seller.hasLineOfSight(npc) + ", tracked=" + (h.getLevel().getEntity(npc.getUUID()) == npc));
        var initial = quote(seller, npc);
        h.assertTrue(NpcMerchants.trade(shopper, npc, initial, true) == Result.STOCK, "No stock is created by a listing");
        h.assertTrue(NpcMerchants.trade(shopper, npc, initial, false) == Result.MERCHANT_FUNDS, "Empty escrow cannot pay a bid");
        h.assertTrue(NpcMerchants.transferStock(seller, npc, 1, 4, true) == Result.SUCCESS
                && seller.getMainHandItem().getCount() == 2, "Restocking moves real matching items into escrow");
        h.assertTrue(NpcMerchants.trade(shopper, npc, initial, true) == Result.FUNDS, "An empty wallet cannot purchase");
        credit(h, seller, 100);
        credit(h, shopper, 100);
        h.assertTrue(NpcMerchants.transferFunds(seller, npc, 30, true) == Result.SUCCESS
                && CoinBalances.get(seller) == 70, "Wilderness escrow is funded from the owner's wallet");
        for (int slot = 0; slot < shopper.getInventory().items.size(); slot++) {
            shopper.getInventory().setItem(slot, new ItemStack(Items.DIAMOND, 64));
        }
        h.assertTrue(NpcMerchants.trade(shopper, npc, initial, true) == Result.SPACE
                && CoinBalances.get(shopper) == 100 && quote(seller, npc).stock() == 4,
                "Full inventory leaves stock and money untouched");
        shopper.getInventory().setItem(0, named.copyWithCount(63));
        var partial = shopper.getInventory().save(new net.minecraft.nbt.ListTag());
        h.assertTrue(NpcMerchants.trade(shopper, npc, initial, true) == Result.SPACE
                && CoinBalances.get(shopper) == 100 && quote(seller, npc).stock() == 4
                && partial.equals(shopper.getInventory().save(new net.minecraft.nbt.ListTag())),
                "One free item of capacity cannot partially purchase a two-item lot");
        shopper.getInventory().clearContent();
        h.assertTrue(NpcMerchants.offer(seller, npc, 2, 11, 8) == Result.SUCCESS
                && NpcMerchants.trade(shopper, npc, initial, true) == Result.STALE, "Edited terms invalidate an open quote");

        var current = quote(seller, npc);
        UUID token = NpcInteractions.issue(shopper, npc, false, 0, List.of(new NpcInteractions.Choice(Component.empty(),
                ignored -> h.assertTrue(NpcMerchants.trade(shopper, npc, current, true) == Result.SUCCESS, "Confirmed purchase succeeds"))));
        var confirmation = new NpcPackets.Select(token, 0, "");
        NpcInteractions.select(seller, confirmation);
        NpcInteractions.select(shopper, new NpcPackets.Select(token, 1, ""));
        NpcInteractions.select(shopper, new NpcPackets.Select(token, 0, "untrusted"));
        NpcInteractions.select(shopper, confirmation);
        NpcInteractions.select(shopper, confirmation);
        h.assertTrue(CoinBalances.get(shopper) == 89 && quote(seller, npc).stock() == 2
                        && shopper.getMainHandItem().getCount() == 2
                        && ItemStack.isSameItemSameComponents(shopper.getMainHandItem(), named),
                "Only one valid request trades and delivers the exact components and lot size");

        shopper.getInventory().setItem(0, new ItemStack(Items.STONE, 2));
        h.assertTrue(NpcMerchants.trade(shopper, npc, current, false) == Result.ITEM, "A near match with different components is rejected");
        shopper.getInventory().setItem(0, named.copyWithCount(2));
        var world = h.getLevel().getServer().getWorldPath(LevelResource.ROOT);
        var marketFile = world.resolve("data/regnum_economy_markets.dat");
        var beforeSale = NbtIo.readCompressed(marketFile, NbtAccounter.unlimitedHeap());
        h.assertTrue(NpcMerchants.trade(shopper, npc, current, false) == Result.SUCCESS
                && shopper.getMainHandItem().isEmpty() && CoinBalances.get(shopper) == 97
                && NpcMerchants.catalog(seller, npc).funds() == 33 && quote(seller, npc).stock() == 4,
                "The sale moves exact items back into stock and pays out of escrow");
        JournalReplay.replayInterruptedMarketInstall(h, shopper, beforeSale);
        var market = NbtIo.readCompressed(marketFile, NbtAccounter.unlimitedHeap());
        var stored = market.getCompound("data").getList("merchants", Tag.TAG_COMPOUND);
        boolean found = stored.stream().map(CompoundTag.class::cast).anyMatch(data -> data.getUUID("npc").equals(npc.getUUID())
                && data.getLong("coins") == 33 && data.getList("goods", Tag.TAG_COMPOUND).getCompound(0).getInt("stock") == 4);
        h.assertTrue(found && !java.nio.file.Files.exists(world.resolve("data/regnum_economy_transaction.dat")),
                "Committed stock and escrow are installed durably by the shared journal");

        credit(h, shopper, Long.MAX_VALUE - CoinBalances.get(shopper));
        h.assertTrue(NpcMerchants.offer(seller, npc, 2, Long.MAX_VALUE, 8) == Result.SUCCESS
                        && NpcMerchants.trade(shopper, npc, quote(seller, npc), true) == Result.LIMIT
                        && NpcMerchants.trade(shopper, npc, quote(seller, npc), false) == Result.LIMIT,
                "Neither participant can overflow during a trade");
        npc.discard();
        h.assertTrue(NpcMerchants.settle(shopper, npc.getUUID()) == Result.PERMISSION
                        && NpcMerchants.settle(seller, npc.getUUID()) == Result.SUCCESS
                        && NpcMerchants.settle(seller, npc.getUUID()) == Result.INVALID
                        && CoinBalances.get(seller) == 103 && seller.getMainHandItem().getCount() == 6,
                "Only the proprietor can recover a missing merchant's escrow, once");
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_integration")
    public void cityAuthorityAndTerritoryAreRechecked(GameTestHelper h) {
        var center = h.absolutePos(BlockPos.ZERO);
        // Use a different chunk row from the wilderness fixtures.
        var pos = new BlockPos((center.getX() & ~15) + 8, 64, (center.getZ() & ~15) + 24);
        var chunk = new net.minecraft.world.level.ChunkPos(pos);
        h.getLevel().setChunkForced(chunk.x, chunk.z, true);
        h.runAfterDelay(10, () -> {
            try {
                checkCityAuthority(h, pos);
            } catch (FoundingException failure) {
                throw new IllegalStateException("Could not prepare the NPC city permission fixture", failure);
            } finally {
                h.getLevel().setChunkForced(chunk.x, chunk.z, false);
            }
        });
    }

    private static void checkCityAuthority(GameTestHelper h, BlockPos pos) throws FoundingException {
        var owner = TestPlayers.create(h);
        var citizen = TestPlayers.create(h);
        var level = h.getLevel();
        owner.setPos(Vec3.atCenterOf(pos));
        level.setBlockAndUpdate(pos, ModBlocks.CITY_OBELISK.defaultBlockState());
        var service = KingdomService.get(level.getServer());
        var block = (CityObeliskBlockEntity) level.getBlockEntity(pos);
        service.cities().select(owner, pos);
        var city = service.cities().found(owner, block.getObeliskId(), "NPC Integration", 2);
        var ref = EntityRef.city(city.id());
        var api = NationsApi.get(level.getServer());
        owner.setPos(Vec3.atBottomCenterOf(pos.offset(2, 0, 0)));
        var npc = Npcs.create(owner, NpcRole.MERCHANT, "City merchant");
        h.assertTrue(npc != null && city.id().equals(npc.city()), "City creation binds the live Nations city");
        owner.setPos(owner.position().add(0, 0, 2));
        var buyer = Npcs.create(owner, NpcRole.BUYER, "City buyer");
        h.assertTrue(buyer != null && Npcs.canManageBuyerOffers(owner, buyer), "Bound city owner can manage the buyer");
        citizen.setPos(npc.position().add(2, 0, 0));
        service.citizenship().invite(owner, citizen);
        service.citizenship().accept(citizen, city.id());
        h.assertTrue(!Npcs.canManage(citizen, npc), "Citizens do not inherit city management");
        h.assertTrue(api.setRolePermissions(owner, ref, "CITIZEN", Set.of(EconomyPermission.ECONOMY_MANAGE_MARKET)).valid(),
                "Owner can delegate market management");
        h.assertTrue(Npcs.canManage(citizen, npc) && !Npcs.canManageStock(citizen, npc),
                "Market management alone cannot spend city funds or stock; nearby=" + Npcs.nearby(citizen, npc)
                        + ", tracked=" + (level.getEntity(npc.getUUID()) == npc));
        h.assertTrue(!Npcs.canManageBuyerOffers(citizen, buyer), "Basic NPC editing does not grant buyer catalogue authority");
        h.assertTrue(api.setRolePermissions(owner, ref, "CITIZEN", Set.of(EconomyPermission.ECONOMY_MANAGE_MARKET,
                        EconomyPermission.ECONOMY_WITHDRAW_TREASURY)).valid() && Npcs.canManageBuyerOffers(citizen, buyer),
                "Current market plus withdrawal authority for the bound city permits buyer catalogue changes");
        Vec3 buyerPosition = buyer.position();
        Vec3 citizenPosition = citizen.position();
        double cityEdge = (pos.getX() & ~15) + 16;
        buyer.setPos(cityEdge - 0.5, buyer.getY(), buyer.getZ());
        citizen.setPos(cityEdge + 0.5, buyer.getY(), buyer.getZ());
        h.assertTrue(Npcs.nearby(citizen, buyer) && Npcs.inOriginalTerritory(citizen, buyer)
                        && !Npcs.canManageBuyerOffers(citizen, buyer),
                "Leaving the bound claim revokes catalogue access even inside interaction range");
        buyer.setPos(buyerPosition);
        citizen.setPos(citizenPosition);
        int[] buyerEdits = {0};
        var buyerAction = List.of(new NpcInteractions.Choice(Component.empty(), ignored -> buyerEdits[0]++));
        UUID buyerToken = NpcInteractions.issue(citizen, buyer, NpcInteractions.Access.BUYER_OFFERS, 0, buyerAction);
        NpcInteractions.select(owner, new NpcPackets.Select(buyerToken, 0, ""));
        h.assertTrue(buyerEdits[0] == 0, "A second player cannot use another player's buyer token");
        credit(h, owner, 100);
        h.assertTrue(dev.regnum.economy.market.MerchantPersistenceTests.fundCity(owner, city.id(), 100)
                && NpcMerchants.transferFunds(owner, npc, 30, true) == Result.SUCCESS
                && CoinBalances.get(owner) == 0
                && dev.regnum.economy.market.MerchantPersistenceTests.cityFunds(owner, city.id()) == 70,
                "City escrow uses its bound treasury, without crediting the operator wallet");
        int[] edits = {0};
        UUID editToken = NpcInteractions.issue(owner, npc, true, 0,
                List.of(new NpcInteractions.Choice(Component.empty(), ignored -> edits[0]++)));
        h.assertTrue(api.setRolePermissions(owner, ref, "CITIZEN", Set.of()).valid(), "City revokes buyer authority");
        NpcInteractions.select(citizen, new NpcPackets.Select(buyerToken, 0, ""));
        h.assertTrue(buyerEdits[0] == 0 && !Npcs.canManageBuyerOffers(citizen, buyer), "A buyer token cannot outlive revoked authority");
        h.assertTrue(api.transferCity(owner, city.id(), citizen.getUUID()).valid()
                        && Npcs.canManageStock(citizen, npc) && !Npcs.canManage(owner, npc),
                "The new city owner gets current authority and the previous owner loses it");
        NpcInteractions.select(owner, new NpcPackets.Select(editToken, 0, ""));
        h.assertTrue(edits[0] == 0, "A previously issued editing token cannot retain revoked city authority");
        h.assertTrue(NpcMerchants.transferFunds(owner, npc, 1, false) == Result.PERMISSION
                && NpcMerchants.transferFunds(citizen, npc, 71, true) == Result.FUNDS
                && NpcMerchants.transferFunds(citizen, npc, 10, false) == Result.SUCCESS
                && CoinBalances.get(citizen) == 0 && NpcMerchants.catalog(citizen, npc).funds() == 20
                && dev.regnum.economy.market.MerchantPersistenceTests.cityFunds(citizen, city.id()) == 80
                && Npcs.city(citizen, npc).owner().equals(citizen.getUUID()),
                "Current city authority and live official information reflect ownership, and escrow returns to its treasury");
        npc.setPos(npc.position().add(32, 0, 0));
        citizen.setPos(npc.position().add(2, 0, 0));
        h.assertTrue(!Npcs.inOriginalTerritory(citizen, npc) && !Npcs.canInteract(citizen, npc) && !Npcs.canManage(citizen, npc),
                "A city NPC outside its original claim is inactive");
        npc.discard();
        buyer.discard();
        h.assertTrue(NpcMerchants.settle(owner, npc.getUUID()) == Result.PERMISSION
                && NpcMerchants.settle(citizen, npc.getUUID()) == Result.SUCCESS
                && dev.regnum.economy.market.MerchantPersistenceTests.cityFunds(citizen, city.id()) == 100
                && CoinBalances.get(citizen) == 0, "The new owner can recover missing city escrow only into the original city account");
        h.succeed();
    }

    private static Vec3 aboveTest(GameTestHelper h) {
        var origin = h.absolutePos(BlockPos.ZERO);
        return new Vec3(origin.getX() + 0.5, 64, origin.getZ() + 0.5);
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_integration")
    public void bulkStockAndNonstandardStackLimitsConserveEveryItem(GameTestHelper h) {
        var seller = TestPlayers.create(h);
        var npc = placeMerchant(h, seller, aboveTest(h), null);
        for (var sample : List.of(new ItemStack(Items.STONE), new ItemStack(Items.SNOWBALL), new ItemStack(Items.IRON_SWORD))) {
            seller.getInventory().clearContent();
            int stackSize = sample.getMaxStackSize();
            int total = 36 * stackSize;
            for (int i = 0; i < 36; i++) seller.getInventory().setItem(i, sample.copyWithCount(stackSize));
            h.assertTrue(NpcMerchants.offer(seller, npc, 2, 1, 1) == Result.SUCCESS, "Configure each stack limit");
            h.assertTrue(NpcMerchants.transferStock(seller, npc, 1, total, true) == Result.SUCCESS
                    && seller.getInventory().countItem(sample.getItem()) == 0, "Deposit all " + total + " items");
            seller.getInventory().setItem(35, new ItemStack(Items.DIAMOND, 64));
            var before = seller.getInventory().save(new net.minecraft.nbt.ListTag());
            h.assertTrue(NpcMerchants.transferStock(seller, npc, 1, total, false) == Result.SPACE
                    && before.equals(seller.getInventory().save(new net.minecraft.nbt.ListTag()))
                    && quote(seller, npc).stock() == total, "Partial capacity rejects the entire transfer");
            h.assertTrue(NpcMerchants.settle(seller, npc.getUUID()) == Result.SPACE
                    && quote(seller, npc).stock() == total, "Partial settlement retains escrow");
            seller.getInventory().clearContent();
            h.assertTrue(NpcMerchants.transferStock(seller, npc, 1, total, false) == Result.SUCCESS
                    && seller.getInventory().countItem(sample.getItem()) == total
                    && seller.getInventory().items.stream().allMatch(stack -> stack.getCount() == stackSize),
                    "Collect fills legal stacks without truncation at stack limit " + stackSize);
            h.assertTrue(NpcMerchants.transferStock(seller, npc, 1, 1, false) == Result.STOCK,
                    "Repeated collection cannot duplicate stock");
            h.assertTrue(NpcMerchants.removeOffer(seller, npc, 1) == Result.SUCCESS, "Empty offer can be removed");
        }
        npc.discard();
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_integration")
    public void cursorItemsAndOtherMenusCannotBeCheckpointedByNpcOperations(GameTestHelper h) {
        var seller = TestPlayers.create(h);
        var npc = placeMerchant(h, seller, aboveTest(h), null);
        seller.getInventory().setItem(0, new ItemStack(Items.STONE, 4));
        credit(h, seller, 20);
        h.assertTrue(NpcMerchants.offer(seller, npc, 2, 1, 1) == Result.SUCCESS
                && NpcMerchants.transferStock(seller, npc, 1, 4, true) == Result.SUCCESS
                && NpcMerchants.transferFunds(seller, npc, 10, true) == Result.SUCCESS, "Prepare funded escrow");
        var current = quote(seller, npc);
        seller.inventoryMenu.setCarried(new ItemStack(Items.DIAMOND, 3));
        h.assertTrue(NpcMerchants.trade(seller, npc, current, true) == Result.UNAVAILABLE
                && NpcMerchants.transferStock(seller, npc, 1, 1, false) == Result.UNAVAILABLE
                && NpcMerchants.transferFunds(seller, npc, 1, false) == Result.UNAVAILABLE
                && NpcMerchants.settle(seller, npc.getUUID()) == Result.UNAVAILABLE
                && CoinBalances.get(seller) == 10 && quote(seller, npc).stock() == 4
                && seller.inventoryMenu.getCarried().getCount() == 3, "A nonpersistent cursor blocks every NPC checkpoint");
        seller.inventoryMenu.setCarried(ItemStack.EMPTY);
        seller.inventoryMenu.getCraftSlots().setItem(0, new ItemStack(Items.DIAMOND, 3));
        var checkpoint = new ServerPlayer(seller.server, h.getLevel(), seller.getGameProfile(),
                net.minecraft.server.level.ClientInformation.createDefault());
        TestPlayers.connect(checkpoint);
        checkpoint.load(seller.saveWithoutId(new CompoundTag()));
        h.assertTrue(checkpoint.inventoryMenu.getCraftSlots().isEmpty() && checkpoint.getInventory().countItem(Items.DIAMOND) == 0,
                "Vanilla player NBT omits inventory-crafting items");
        h.assertTrue(NpcMerchants.trade(seller, npc, current, true) == Result.UNAVAILABLE
                && NpcMerchants.settle(seller, npc.getUUID()) == Result.UNAVAILABLE
                && seller.inventoryMenu.getCraftSlots().getItem(0).getCount() == 3
                && CoinBalances.get(seller) == 10 && quote(seller, npc).stock() == 4,
                "NPC commits cannot checkpoint an inventory with transient crafting items");
        seller.inventoryMenu.getCraftSlots().clearContent();
        seller.containerMenu = dev.regnum.economy.money.WalletMenu.type().create(7, seller.getInventory());
        h.assertTrue(NpcMerchants.settle(seller, npc.getUUID()) == Result.UNAVAILABLE, "Another open menu blocks settlement");
        seller.containerMenu = seller.inventoryMenu;
        h.assertTrue(NpcMerchants.settle(seller, npc.getUUID()) == Result.SUCCESS
                && CoinBalances.get(seller) == 20 && seller.getInventory().countItem(Items.STONE) == 4, "Closing menus allows exact settlement");
        npc.discard();
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_integration")
    public void staleSessionsAndDisconnectedPlayersCannotTrade(GameTestHelper h) {
        var owner = TestPlayers.create(h);
        var npc = placeMerchant(h, owner, aboveTest(h), null);
        int[] calls = {0};
        var choices = List.of(new NpcInteractions.Choice(Component.empty(), ignored -> calls[0]++));
        var token = NpcInteractions.issue(owner, npc, false, 0, choices);
        var ticket = new NpcInteractions.Ticket(token, 1000, 1, 0);
        h.assertTrue(ticket.accepts(new NpcPackets.Select(token, 0, ""), 60_999)
                && !ticket.accepts(new NpcPackets.Select(token, 0, ""), 61_000)
                && !ticket.accepts(new NpcPackets.Select(token, -1, ""), 1001)
                && !ticket.accepts(new NpcPackets.Select(token, 0, "\n"), 1001), "Expiry, indices and control characters are validated");
        var replaced = NpcInteractions.issue(owner, npc, false, 0, choices);
        NpcInteractions.select(owner, new NpcPackets.Select(token, 0, ""));
        NpcInteractions.select(owner, new NpcPackets.Select(replaced, 0, ""));
        NpcInteractions.select(owner, new NpcPackets.Select(replaced, 0, ""));
        h.assertTrue(calls[0] == 1, "A replacement invalidates the older dialogue and each page is consumed once");
        var stale = NpcInteractions.issue(owner, npc, false, 0, choices);
        npc.discard();
        NpcInteractions.select(owner, new NpcPackets.Select(stale, 0, ""));
        h.assertTrue(calls[0] == 1, "A missing or unloaded entity cannot execute a pending action");
        var live = placeMerchant(h, owner, aboveTest(h), null);
        owner.getInventory().setItem(0, new ItemStack(Items.STONE, 2));
        h.assertTrue(NpcMerchants.offer(owner, live, 1, 1, 1) == Result.SUCCESS
                && NpcMerchants.transferStock(owner, live, 1, 2, true) == Result.SUCCESS, "Prepare disconnect fixture");
        var pending = NpcInteractions.issue(owner, live, false, 0, choices);
        owner.disconnect();
        h.assertTrue(owner.hasDisconnected() && !Npcs.canAct(owner), "Disconnect rejects the player before PlayerList removal");
        NpcInteractions.select(owner, new NpcPackets.Select(pending, 0, ""));
        h.assertTrue(calls[0] == 1 && NpcMerchants.settle(owner, live.getUUID()) == Result.PERMISSION
                && NpcMerchants.transferStock(owner, live, 1, 1, false) == Result.PERMISSION
                && quote(owner, live).stock() == 2, "Pending packets and commands cannot change escrow after disconnect");
        live.discard();
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_integration")
    public void journalWriteFailureRollsBackInventoryWalletAndStock(GameTestHelper h) throws Exception {
        var owner = TestPlayers.create(h);
        var npc = placeMerchant(h, owner, aboveTest(h), null);
        owner.getInventory().setItem(0, new ItemStack(Items.STONE, 4));
        credit(h, owner, 100);
        h.assertTrue(NpcMerchants.offer(owner, npc, 2, 10, 8) == Result.SUCCESS
                && NpcMerchants.transferStock(owner, npc, 1, 4, true) == Result.SUCCESS, "Prepare journal failure fixture");
        var root = owner.server.getWorldPath(LevelResource.ROOT);
        var directory = root.resolve("data");
        var backup = root.resolve("data-journal-failure-fixture");
        var before = java.nio.file.Files.readAllBytes(directory.resolve("regnum_economy_markets.dat"));
        var inventory = owner.getInventory().save(new net.minecraft.nbt.ListTag());
        java.nio.file.Files.move(directory, backup);
        try {
            // A real filesystem error in writeAtomic, before the journal commit point.
            java.nio.file.Files.createFile(directory);
            h.assertTrue(NpcMerchants.trade(owner, npc, quote(owner, npc), true) == Result.SAVE_FAILED,
                    "A journal write failure is reported as an unsuccessful trade");
        } finally {
            java.nio.file.Files.deleteIfExists(directory);
            java.nio.file.Files.move(backup, directory);
        }
        h.assertTrue(CoinBalances.get(owner) == 100 && quote(owner, npc).stock() == 4
                && NpcMerchants.catalog(owner, npc).funds() == 0
                && inventory.equals(owner.getInventory().save(new net.minecraft.nbt.ListTag()))
                && java.util.Arrays.equals(before, java.nio.file.Files.readAllBytes(directory.resolve("regnum_economy_markets.dat")))
                && WalletPersistence.available(owner.server), "The failed commit restores every live and durable participant");
        h.assertTrue(NpcMerchants.trade(owner, npc, quote(owner, npc), true) == Result.SUCCESS
                && CoinBalances.get(owner) == 90 && quote(owner, npc).stock() == 2,
                "A fresh retry after rollback can commit exactly once");
        npc.discard();
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_integration")
    public void npcPacketCodecsPreserveTermsAndRejectOversizedInput(GameTestHelper h) {
        var buffer = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), h.getLevel().registryAccess());
        try {
            UUID token = UUID.randomUUID();
            var request = new NpcPackets.Select(token, 1, "A valid greeting");
            NpcPackets.Select.CODEC.encode(buffer, request);
            h.assertTrue(NpcPackets.Select.CODEC.decode(buffer).equals(request), "Client selection retains its token, index and input");
            buffer.clear();
            var sample = new ItemStack(Items.STONE);
            sample.set(DataComponents.CUSTOM_NAME, Component.literal("Cut stone"));
            var shop = new NpcPackets.Shop(NpcPackets.ShopView.BUYER, Long.MAX_VALUE, List.of(sample), 0, 1, 1,
                    2, 5, 9, 0, 12, Component.empty(), Npcs.text("shop.no_escrow"), List.of(NpcPackets.ShopAction.FIRST));
            var page = new NpcPackets.Page(token, Component.literal("Buyer"), NpcRole.BUYER.label(),
                    Npcs.text("result.stale"), sample, List.of(sample.getHoverName()), 0, Component.empty(), "", shop);
            NpcPackets.Page.CODEC.encode(buffer, page);
            var decoded = NpcPackets.Page.CODEC.decode(buffer);
            h.assertTrue(decoded.token().equals(token), "Server page retains its token");
            h.assertTrue(decoded.choices().equals(page.choices()), "Server page retains its action labels");
            h.assertTrue(ItemStack.matches(decoded.item(), page.item()) && ItemStack.matches(decoded.shop().listings().getFirst(), sample),
                    "Both the selected item and catalogue entry keep exact components");
            h.assertTrue(decoded.shop().view() == shop.view() && decoded.shop().quantity() == 2 && decoded.shop().bid() == 12
                    && decoded.shop().matching() == 9 && decoded.shop().stock() == 5 && decoded.shop().wallet() == Long.MAX_VALUE
                    && decoded.shop().actions().equals(shop.actions()) && decoded.shop().sellIssue().equals(shop.sellIssue()),
                    "The page carries buyer terms, availability, and server-issued action order");
            buffer.clear();
            buffer.writeUUID(token);
            buffer.writeVarInt(0);
            buffer.writeUtf("x".repeat(RegnumNpc.DIALOGUE_LIMIT + 1));
            boolean rejected = false;
            try { NpcPackets.Select.CODEC.decode(buffer); }
            catch (io.netty.handler.codec.DecoderException expected) { rejected = true; }
            h.assertTrue(rejected, "Oversized client text is rejected by the packet decoder");
        } finally {
            buffer.release();
        }
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_integration")
    public void allRolesSupportCreationConfigurationActivationAndRemoval(GameTestHelper h) throws Exception {
        var owner = TestPlayers.create(h);
        var visitor = TestPlayers.create(h);
        var position = aboveTest(h);
        owner.setPos(position);
        visitor.setPos(position.add(2, 0, 0));
        var players = owner.server.getPlayerList();
        players.getOps().add(new net.minecraft.server.players.ServerOpListEntry(owner.getGameProfile(), 2, false));
        try {
            for (var role : new NpcRole[]{NpcRole.MERCHANT, NpcRole.BUYER, NpcRole.BANKER, NpcRole.OFFICIAL, NpcRole.GUARD, NpcRole.GENERIC}) {
                var npc = Npcs.create(owner, role, "Role fixture");
                h.assertTrue(npc != null && npc.role() == role && npc.appearance() == role.appearance()
                        && Npcs.canInteract(visitor, npc), "Create each built-in role with its intended appearance");
                npc.setCustomName(Component.literal("Edited name"));
                npc.roleTitle("Edited role");
                npc.greeting("Edited greeting");
                npc.details("Edited details");
                npc.active(false);
                h.assertTrue(!Npcs.canInteract(visitor, npc) && Npcs.canManage(owner, npc)
                        && !Npcs.canManage(visitor, npc), "Only the authorized owner can manage an inactive role");
                npc.active(true);
                h.assertTrue(Npcs.canInteract(visitor, npc) && npc.getName().getString().equals("Edited name")
                        && npc.roleLabel().getString().equals("Edited role"), "Activation preserves edited configuration");
                h.assertTrue(owner.server.getCommands().getDispatcher().execute("economy npc remove " + npc.getStringUUID(),
                        owner.createCommandSourceStack()) == 1 && !npc.isAlive(), "The authorized removal command works for every role");
            }
        } finally {
            players.deop(owner.getGameProfile());
        }
        h.succeed();
    }

    private static RegnumNpc placeMerchant(GameTestHelper h, ServerPlayer seller, Vec3 position, UUID city) {
        var npc = Npcs.TYPE.create(h.getLevel());
        npc.setPos(position);
        npc.configure(seller.getUUID(), city, NpcRole.MERCHANT, "Mason");
        h.assertTrue(h.getLevel().addFreshEntity(npc), "Test merchant joins the level");
        seller.setPos(position.add(-2, 0, 0));
        return npc;
    }

    private static NpcMerchants.Quote quote(ServerPlayer player, RegnumNpc npc) {
        return NpcMerchants.catalog(player, npc).goods().getFirst();
    }

    private static void credit(GameTestHelper h, ServerPlayer player, long amount) {
        try (var operation = WalletPersistence.begin(player)) {
            h.assertTrue(CoinBalances.credit(player, amount) && operation.commit(), "Test balance commits");
        }
    }
}
