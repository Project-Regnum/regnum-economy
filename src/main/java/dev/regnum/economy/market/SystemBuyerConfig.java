package dev.regnum.economy.market;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;

/**
 * Configurable catalog and issuance limits for Crown Factor (system buyer) NPCs.
 *
 * <p>Stored at {@code config/regnum-economy-system-buyers.json}. If the file is missing,
 * conservative alpha defaults oriented around regional and profession goods are generated.
 * If an existing file is corrupt, system-buyer issuance fails closed without overwriting it.
 */
public final class SystemBuyerConfig {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final String FILE_NAME = "regnum-economy-system-buyers.json";

    public record Offer(String id, ResourceLocation itemId, int quantity, long payout, boolean enabled) {
        public Offer {
            if (id == null || id.isBlank() || itemId == null || quantity < 1 || quantity > NpcMerchants.LOT_LIMIT || payout < 1) {
                throw new IllegalArgumentException("Invalid system buyer offer");
            }
        }

        public ItemStack resolveItem() {
            if (!BuiltInRegistries.ITEM.containsKey(itemId)) return ItemStack.EMPTY;
            Item item = BuiltInRegistries.ITEM.get(itemId);
            return item == Items.AIR ? ItemStack.EMPTY : new ItemStack(item, 1);
        }

        public UUID quoteId(long revision) {
            return UUID.nameUUIDFromBytes(("regnum-economy:system_buyer:" + revision + ":" + id).getBytes(StandardCharsets.UTF_8));
        }
    }

    public record Snapshot(boolean enabled, int periodHours, long serverPeriodBudget, long playerPeriodLimit,
                           long totalMintCap, List<Offer> offers, long revision, boolean loadedFromValidFile) {
        public long periodMillis() {
            return (long) periodHours * 3_600_000L;
        }
    }

    private static volatile long revisionCounter = 1;
    private static volatile Snapshot current;

    private SystemBuyerConfig() { }

    public static Snapshot get() {
        Snapshot snapshot = current;
        if (snapshot == null) {
            snapshot = reload();
        }
        return snapshot;
    }

    public static synchronized Snapshot reload() {
        Path path = configPath();
        if (Files.notExists(path)) {
            Snapshot defaults = createDefaults(++revisionCounter);
            try {
                write(path, defaults);
            } catch (IOException e) {
                LOGGER.warn("Could not write default system buyer config to {}", path, e);
            }
            current = defaults;
            return defaults;
        }
        try {
            String raw = Files.readString(path, StandardCharsets.UTF_8);
            Snapshot parsed = parse(raw, ++revisionCounter);
            current = parsed;
            return parsed;
        } catch (IOException | RuntimeException e) {
            LOGGER.error("Failed to load {} — system buyer issuance is disabled until repaired", path, e);
            Snapshot locked = new Snapshot(false, 24, 0, 0, 0, List.of(), ++revisionCounter, false);
            current = locked;
            return locked;
        }
    }

    public static synchronized boolean setEnabled(boolean enabled) {
        Snapshot previous = get();
        if (!previous.loadedFromValidFile()) {
            return false;
        }
        Snapshot updated = new Snapshot(enabled, previous.periodHours(), previous.serverPeriodBudget(),
                previous.playerPeriodLimit(), previous.totalMintCap(), previous.offers(), ++revisionCounter, true);
        try {
            write(configPath(), updated);
            current = updated;
            return true;
        } catch (IOException e) {
            LOGGER.error("Could not persist system buyer toggle to {}", configPath(), e);
            return false;
        }
    }

    /** Test-only override that never touches disk. */
    public static synchronized void overrideForTests(boolean enabled, int periodHours, long serverPeriodBudget,
                                                     long playerPeriodLimit, long totalMintCap, List<Offer> offers) {
        current = new Snapshot(enabled, Math.max(1, periodHours), Math.max(0, serverPeriodBudget),
                Math.max(0, playerPeriodLimit), Math.max(0, totalMintCap), List.copyOf(offers), ++revisionCounter, true);
    }

    public static synchronized void clearTestOverride() {
        current = null;
    }

    private static Path configPath() {
        return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
    }

    private static Snapshot parse(String raw, long revision) {
        JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
        boolean enabled = !root.has("enabled") || root.get("enabled").getAsBoolean();
        int periodHours = root.has("periodHours") ? root.get("periodHours").getAsInt() : 24;
        long serverPeriodBudget = root.has("serverPeriodBudget") ? root.get("serverPeriodBudget").getAsLong() : 150_000L;
        long playerPeriodLimit = root.has("playerPeriodLimit") ? root.get("playerPeriodLimit").getAsLong() : 15_000L;
        long totalMintCap = root.has("totalMintCap") ? root.get("totalMintCap").getAsLong() : 3_000_000L;
        if (periodHours < 1 || periodHours > 720 || serverPeriodBudget < 0 || playerPeriodLimit < 0 || totalMintCap < 0) {
            throw new IllegalArgumentException("Invalid system buyer limits");
        }
        Map<String, Offer> offers = new LinkedHashMap<>();
        if (root.has("offers")) {
            JsonArray list = root.getAsJsonArray("offers");
            for (JsonElement element : list) {
                JsonObject obj = element.getAsJsonObject();
                String id = obj.get("id").getAsString();
                ResourceLocation itemId = ResourceLocation.parse(obj.get("item").getAsString());
                int quantity = obj.get("quantity").getAsInt();
                long payout = obj.get("payout").getAsLong();
                boolean offerEnabled = !obj.has("enabled") || obj.get("enabled").getAsBoolean();
                Offer offer = new Offer(id, itemId, quantity, payout, offerEnabled);
                if (offers.putIfAbsent(id, offer) != null) {
                    throw new IllegalArgumentException("Duplicate system buyer offer id: " + id);
                }
            }
        }
        return new Snapshot(enabled, periodHours, serverPeriodBudget, playerPeriodLimit, totalMintCap,
                List.copyOf(offers.values()), revision, true);
    }

    private static void write(Path path, Snapshot snapshot) throws IOException {
        Files.createDirectories(path.getParent());
        JsonObject root = new JsonObject();
        root.addProperty("enabled", snapshot.enabled());
        root.addProperty("periodHours", snapshot.periodHours());
        root.addProperty("serverPeriodBudget", snapshot.serverPeriodBudget());
        root.addProperty("playerPeriodLimit", snapshot.playerPeriodLimit());
        root.addProperty("totalMintCap", snapshot.totalMintCap());
        JsonArray offers = new JsonArray();
        for (Offer offer : snapshot.offers()) {
            JsonObject obj = new JsonObject();
            obj.addProperty("id", offer.id());
            obj.addProperty("item", offer.itemId().toString());
            obj.addProperty("quantity", offer.quantity());
            obj.addProperty("payout", offer.payout());
            obj.addProperty("enabled", offer.enabled());
            offers.add(obj);
        }
        root.add("offers", offers);
        Path tmp = Files.createTempFile(path.getParent(), FILE_NAME, ".tmp");
        try {
            Files.writeString(tmp, GSON.toJson(root) + "\n", StandardCharsets.UTF_8);
            Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * Conservative closed-alpha defaults:
     * - 24h UTC period, 150,000 copper (15 gold) server-wide period budget,
     * - 15,000 copper (1.5 gold) per-player period limit,
     * - 3,000,000 copper (300 gold) lifetime system-buyer mint cap.
     * Oriented toward processed profession goods, regional specialties, and crafted meals
     * rather than infinitely farmable raw blocks.
     */
    private static Snapshot createDefaults(long revision) {
        List<Offer> defaults = new ArrayList<>();
        // Profession & regional crafted goods (automatically active when companion mods are present)
        defaults.add(offer("steel_billet", "regnum-professions:steel_billet", 4, 120));
        defaults.add(offer("cured_hide", "regnum-professions:cured_hide", 4, 90));
        defaults.add(offer("wooden_beam", "regnum-professions:wooden_beam", 8, 80));
        defaults.add(offer("wheat_flour", "regnum-professions:wheat_flour", 8, 65));
        defaults.add(offer("travel_stew", "regnum-professions:travel_stew", 2, 75));
        defaults.add(offer("smoked_fish", "regnum-professions:smoked_fish", 4, 70));
        defaults.add(offer("herbal_extract", "regnum-professions:herbal_extract", 2, 110));
        defaults.add(offer("lanolin", "regnum-professions:lanolin", 4, 85));
        defaults.add(offer("processed_tobacco", "regnum-additions:processed_tobacco", 4, 95));
        defaults.add(offer("processed_herb", "regnum-additions:processed_herb", 4, 95));
        defaults.add(offer("beef_stew", "farmersdelight:beef_stew", 2, 70));
        defaults.add(offer("fish_stew", "farmersdelight:fish_stew", 2, 70));
        // Regional & labor-backed vanilla baselines (also ensures Day-1 viability and standalone testing)
        defaults.add(offer("iron_block", "minecraft:iron_block", 2, 90));
        defaults.add(offer("copper_block", "minecraft:copper_block", 4, 60));
        defaults.add(offer("honey_bottle", "minecraft:honey_bottle", 4, 65));
        defaults.add(offer("dried_kelp_block", "minecraft:dried_kelp_block", 8, 55));
        defaults.add(offer("bread", "minecraft:bread", 16, 40));
        return new Snapshot(true, 24, 150_000L, 15_000L, 3_000_000L, List.copyOf(defaults), revision, true);
    }

    private static Offer offer(String id, String item, int quantity, long payout) {
        return new Offer(id, ResourceLocation.parse(item), quantity, payout, true);
    }
}
