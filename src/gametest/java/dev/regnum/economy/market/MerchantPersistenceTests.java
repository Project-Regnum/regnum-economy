package dev.regnum.economy.market;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.core.HolderLookup;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

public final class MerchantPersistenceTests implements FabricGameTest {
    public static boolean fundCity(net.minecraft.server.level.ServerPlayer player, UUID city, long amount) {
        var data = MarketData.get(player.server);
        return data.transaction(player, () -> {
            if (!dev.regnum.economy.money.CoinBalances.debit(player, amount)) return 0;
            data.treasury(city).coins += amount;
            dev.regnum.economy.money.Ledger.record(player.server, "treasury_deposit",
                    dev.regnum.economy.money.Ledger.player(player.getUUID()),
                    dev.regnum.economy.money.Ledger.treasury("city", city), amount, player.getStringUUID(), "test");
            return 1;
        }) == 1;
    }

    public static long cityFunds(net.minecraft.server.level.ServerPlayer player, UUID city) {
        return MarketData.get(player.server).treasury(city).coins;
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_integration")
    public void malformedEscrowLocksAndPreservesOriginalData(GameTestHelper h) throws Exception {
        var registries = h.getLevel().registryAccess();
        var original = new MarketData();
        UUID id = UUID.randomUUID();
        var stock = new MerchantStock(UUID.randomUUID(), null);
        stock.coins = 19;
        stock.goods.add(new MerchantStock.Good(UUID.randomUUID(), new ItemStack(Items.STONE), 2, 10, 8, 2304));
        original.merchants.put(id, stock);
        var serialized = original.save(new CompoundTag(), registries);
        var load = MarketData.class.getDeclaredMethod("load", CompoundTag.class, HolderLookup.Provider.class);
        load.setAccessible(true);
        var restored = (MarketData) load.invoke(null, serialized.copy(), registries);
        h.assertTrue(restored.available() && restored.merchants.get(id).coins == 19
                && restored.merchants.get(id).goods.getFirst().stock == 2304, "Maximum escrow round-trips exactly");
        List<Consumer<CompoundTag>> corruptions = List.of(
                tag -> tag.putInt("version", 5),
                tag -> merchant(tag).putLong("coins", -1),
                tag -> merchant(tag).putInt("coins", 19),
                tag -> good(tag).putInt("stock", 2305),
                tag -> good(tag).putInt("quantity", 0),
                tag -> good(tag).putLong("bid", -1),
                tag -> merchant(tag).getList("goods", Tag.TAG_COMPOUND).add(good(tag).copy()),
                tag -> good(tag).getCompound("sample").putInt("count", 2),
                tag -> good(tag).getCompound("sample").putString("id", "regnum-economy:missing_item"),
                tag -> tag.getList("merchants", Tag.TAG_COMPOUND).add(merchant(tag).copy()));
        for (var corrupt : corruptions) {
            var damaged = serialized.copy();
            corrupt.accept(damaged);
            var rejected = (MarketData) load.invoke(null, damaged, registries);
            h.assertTrue(!rejected.available() && rejected.save(new CompoundTag(), registries).equals(damaged),
                    "Malformed escrow is locked and its exact original NBT survives save");
        }
        h.succeed();
    }

    private static MarketData loadData(CompoundTag tag, HolderLookup.Provider registries) throws Exception {
        var load = MarketData.class.getDeclaredMethod("load", CompoundTag.class, HolderLookup.Provider.class);
        load.setAccessible(true);
        return (MarketData) load.invoke(null, tag, registries);
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_integration")
    public void version4OrderTimesAndPenaltiesRoundTripAndMigrate(GameTestHelper h) throws Exception {
        var registries = h.getLevel().registryAccess();
        var original = new MarketData();
        var site = new MarketData.Site(net.minecraft.resources.ResourceLocation.withDefaultNamespace("overworld"),
                new net.minecraft.core.BlockPos(1, 2, 3));
        var market = new MarketData.Market(site, UUID.randomUUID(), UUID.randomUUID(), "Test", false);
        var order = new MarketData.Order(1, MarketData.Kind.SELL, UUID.randomUUID(), new ItemStack(Items.STONE), 5, 3, 0);
        order.created = 123_456L;
        market.orders.put(1, order);
        original.markets.put(site, market);
        original.nextOrder = 2;
        var penalty = new MarketData.Penalty(UUID.randomUUID(), UUID.randomUUID(), "Victim", UUID.randomUUID(), 77, 9_000L);
        original.penalties.put(penalty.id(), penalty);
        var serialized = original.save(new CompoundTag(), registries);
        h.assertTrue(serialized.getInt("version") == 4, "New data is written as version 4");
        var restored = loadData(serialized.copy(), registries);
        h.assertTrue(restored.available() && restored.markets.get(site).orders.get(1).created == 123_456L
                && restored.penalties.get(penalty.id()).equals(penalty), "Order times and pending penalties round-trip");

        // Version 3 data has no order times or penalties: orders stay valid and start expiring at migration.
        var legacy = serialized.copy();
        legacy.putInt("version", 3);
        legacy.remove("penalties");
        legacy.getList("markets", Tag.TAG_COMPOUND).getCompound(0).getList("orders", Tag.TAG_COMPOUND).getCompound(0).remove("created");
        long before = System.currentTimeMillis();
        var migrated = loadData(legacy, registries);
        long after = System.currentTimeMillis();
        var kept = migrated.available() ? migrated.markets.get(site).orders.get(1) : null;
        h.assertTrue(kept != null && kept.quantity == 5 && kept.price == 3 && kept.created >= before && kept.created <= after
                && migrated.penalties.isEmpty() && migrated.isDirty(), "Version 3 orders migrate with the migration time");

        List<Consumer<CompoundTag>> corruptions = List.of(
                tag -> tag.getList("penalties", Tag.TAG_COMPOUND).getCompound(0).putLong("amount", 0),
                tag -> tag.getList("penalties", Tag.TAG_COMPOUND).getCompound(0).remove("created"),
                tag -> tag.getList("penalties", Tag.TAG_COMPOUND).add(tag.getList("penalties", Tag.TAG_COMPOUND).getCompound(0).copy()),
                tag -> tag.getList("markets", Tag.TAG_COMPOUND).getCompound(0).getList("orders", Tag.TAG_COMPOUND).getCompound(0).remove("created"));
        for (var corrupt : corruptions) {
            var damaged = serialized.copy();
            corrupt.accept(damaged);
            var rejected = loadData(damaged, registries);
            h.assertTrue(!rejected.available() && rejected.save(new CompoundTag(), registries).equals(damaged),
                    "Malformed version 4 data is locked and preserved exactly");
        }
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_integration")
    public void legacyVersionsMigrateWithEmptyEscrowAndPenalties(GameTestHelper h) throws Exception {
        var registries = h.getLevel().registryAccess();
        var load = MarketData.class.getDeclaredMethod("load", CompoundTag.class, HolderLookup.Provider.class);
        load.setAccessible(true);
        for (int version : new int[]{1, 2, 3}) {
            var legacy = new MarketData().save(new CompoundTag(), registries);
            legacy.putInt("version", version);
            legacy.remove("penalties");
            if (version < 3) legacy.remove("merchants");
            var migrated = (MarketData) load.invoke(null, legacy, registries);
            h.assertTrue(migrated.available() && migrated.merchants.isEmpty() && migrated.penalties.isEmpty(), "Legacy market versions migrate with empty NPC escrow and no pending penalties");
        }
        h.succeed();
    }

    private static CompoundTag merchant(CompoundTag tag) {
        return tag.getList("merchants", Tag.TAG_COMPOUND).getCompound(0);
    }

    private static CompoundTag good(CompoundTag tag) {
        return merchant(tag).getList("goods", Tag.TAG_COMPOUND).getCompound(0);
    }
}
