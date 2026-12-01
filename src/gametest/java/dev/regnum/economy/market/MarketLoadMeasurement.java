package dev.regnum.economy.market;

import com.mojang.logging.LogUtils;
import dev.regnum.economy.TestPlayers;
import dev.regnum.economy.money.WalletPersistence;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.IntSupplier;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;

/** Opt-in timing of market persistence with a large data set: {@code runGameTest -Peconomy_measure}. */
public final class MarketLoadMeasurement implements FabricGameTest {
    private static final int MARKETS = 64;
    private static final int RUNS = 15;

    @GameTest(template = EMPTY_STRUCTURE, batch = "measurement", timeoutTicks = 2400, required = false)
    public void measureMarketPersistenceCost(GameTestHelper h) throws Exception {
        if (!Boolean.getBoolean("regnumEconomy.measure")) {
            h.succeed();
            return;
        }
        var server = h.getLevel().getServer();
        var registries = h.getLevel().registryAccess();
        var storage = server.overworld().getDataStorage();
        var player = TestPlayers.create(h);
        var original = MarketData.get(server).save(new CompoundTag(), registries);
        try {
            var data = MarketData.get(server);
            populate(data, h);
            var size = data.save(new CompoundTag(), registries);
            var bytes = new java.io.ByteArrayOutputStream();
            net.minecraft.nbt.NbtIo.writeCompressed(size, bytes);
            log("dataset: %d markets, %d orders, %d merchants, %d claims, %d compressed bytes",
                    data.markets.size(), data.markets.values().stream().mapToInt(m -> m.orders.size()).sum(),
                    data.merchants.size(), data.markets.values().stream().mapToInt(m -> m.claims.size()).sum(), bytes.size());

            report("serialize market data (save)", () -> {
                MarketData.get(server).save(new CompoundTag(), registries);
                return 1;
            });
            report("wallet-only journal commit", () -> {
                try (var operation = WalletPersistence.begin(player)) {
                    dev.regnum.economy.money.CoinBalances.credit(player, 1);
                    return operation.commit() ? 1 : 0;
                }
            });
            report("market transaction, committed", () -> {
                var live = MarketData.get(server);
                return live.transaction(player, () -> {
                    live.treasury(UUID.nameUUIDFromBytes(new byte[]{1})).coins++;
                    return 1;
                });
            });
            report("market transaction, failed validation inside", () -> {
                var live = MarketData.get(server);
                return live.transaction(player, () -> 0);
            });
            report("market command rejected by validation (/market cancel 999999)", () -> {
                ActionLimiter.reset(player); // time the precheck, not the rate limiter
                return Markets.cancel(player, 999_999);
            });
        } finally {
            var load = MarketData.class.getDeclaredMethod("load", CompoundTag.class, net.minecraft.core.HolderLookup.Provider.class);
            load.setAccessible(true);
            var restored = (MarketData) load.invoke(null, original, registries);
            restored.setDirty();
            storage.set("regnum_economy_markets", restored);
        }
        h.succeed();
    }

    private static void populate(MarketData data, GameTestHelper h) {
        var sharpness = h.getLevel().registryAccess().registryOrThrow(Registries.ENCHANTMENT).getHolderOrThrow(Enchantments.SHARPNESS);
        int id = data.nextOrder;
        for (int m = 0; m < MARKETS; m++) {
            var site = new MarketData.Site(ResourceLocation.withDefaultNamespace("overworld"), new BlockPos(1_000_000 + m * 16, 64, 1_000_000));
            var market = new MarketData.Market(site, UUID.randomUUID(), UUID.randomUUID(), "Bench " + m, false);
            for (int o = 0; o < MarketData.MAX_ORDERS; o++) {
                var item = new ItemStack(Items.DIAMOND_SWORD);
                item.enchant(sharpness, 1 + o % 5);
                item.set(DataComponents.CUSTOM_NAME, Component.literal("Blade " + o));
                var order = new MarketData.Order(id++, o % 2 == 0 ? MarketData.Kind.SELL : MarketData.Kind.BUY,
                        UUID.randomUUID(), item, 1 + o % 64, 10 + o, 5);
                order.created = System.currentTimeMillis();
                market.orders.put(order.id, order);
            }
            for (int c = 0; c < 32; c++) {
                var claim = market.claim(UUID.randomUUID());
                claim.coins = 100 + c;
                claim.items.add(new ItemStack(Items.IRON_INGOT, 1 + c));
            }
            data.markets.put(site, market);
        }
        data.nextOrder = id;
        for (int n = 0; n < 200; n++) {
            var stock = new MerchantStock(UUID.randomUUID(), null);
            stock.coins = n;
            for (int g = 0; g < 8; g++) {
                stock.goods.add(new MerchantStock.Good(UUID.randomUUID(), new ItemStack(net.minecraft.core.registries.BuiltInRegistries.ITEM.byId(1 + g)), 4, 10, 8, g));
            }
            data.merchants.put(UUID.randomUUID(), stock);
        }
        data.setDirty();
    }

    private static void report(String label, IntSupplier action) {
        action.getAsInt(); // warm up
        long[] times = new long[RUNS];
        for (int i = 0; i < RUNS; i++) {
            long start = System.nanoTime();
            action.getAsInt();
            times[i] = System.nanoTime() - start;
        }
        Arrays.sort(times);
        log("%-62s median %7.2f ms   p90 %7.2f ms   max %7.2f ms", label,
                times[RUNS / 2] / 1e6, times[(int) (RUNS * 0.9)] / 1e6, times[RUNS - 1] / 1e6);
    }

    private static void log(String format, Object... args) {
        LogUtils.getLogger().info("ECONOMY-MEASURE " + String.format(java.util.Locale.ROOT, format, args));
    }
}
