package dev.regnum.economy.npc;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.JsonOps;
import dev.regnum.economy.RegnumEconomy;
import dev.regnum.economy.market.SystemBuyerConfig;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.resource.IdentifiableResourceReloadListener;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;

/**
 * Loaded NPC presets. Data packs add or override presets by ID, and {@code /reload} applies them.
 *
 * <p>The reload listener only collects the JSON files. They are parsed when the reload has
 * succeeded, with the server's registries, so item components that refer to data-driven
 * registries (enchantments, potions) decode correctly. An invalid file is logged and skipped;
 * a failed reload keeps the previous set.
 */
public final class NpcPresets {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static volatile Map<ResourceLocation, NpcPreset> loaded = Map.of();
    private static volatile Map<ResourceLocation, JsonElement> staged;

    private NpcPresets() { }

    static void register() {
        ResourceManagerHelper.get(PackType.SERVER_DATA).registerReloadListener(new Listener());
        ServerLifecycleEvents.SERVER_STARTED.register(NpcPresets::commitStaged);
        ServerLifecycleEvents.END_DATA_PACK_RELOAD.register((server, resources, success) -> {
            if (success) commitStaged(server);
            else {
                staged = null;
                LOGGER.warn("Data pack reload failed; keeping {} NPC presets from the previous load", loaded.size());
            }
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            loaded = Map.of();
            staged = null;
        });
    }

    public static NpcPreset find(ResourceLocation id) {
        return id == null ? null : loaded.get(id);
    }

    /** All presets in stable ID order. */
    public static Collection<NpcPreset> all() {
        return loaded.values();
    }

    private static void commitStaged(MinecraftServer server) {
        Map<ResourceLocation, JsonElement> files = staged;
        staged = null;
        if (files != null) load(server, files);
    }

    /** Load presets from the server's current data packs, as {@code /reload} would. */
    public static int reloadFrom(MinecraftServer server) {
        Map<ResourceLocation, JsonElement> files = new java.util.HashMap<>();
        SimpleJsonResourceReloadListener.scanDirectory(server.getResourceManager(), NpcPreset.DIRECTORY, new Gson(), files);
        return load(server, files);
    }

    /**
     * Replace the loaded presets with the valid ones among {@code files}. Also used by tests.
     *
     * @return the number of presets loaded
     */
    public static int load(MinecraftServer server, Map<ResourceLocation, JsonElement> files) {
        try {
            var ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
            Map<ResourceLocation, NpcPreset> presets = new TreeMap<>();
            for (var file : new TreeMap<>(files).entrySet()) {
                List<String> skipped = new ArrayList<>();
                try {
                    var preset = NpcPreset.parse(file.getKey(), file.getValue(), ops, skipped::add);
                    presets.put(file.getKey(), preset);
                    if (!skipped.isEmpty()) {
                        LOGGER.info("NPC preset {}: skipped offers for items that are not installed: {}", file.getKey(), skipped);
                    }
                    warnAboutCrownResale(preset);
                } catch (NpcPreset.Invalid | RuntimeException failure) {
                    LOGGER.error("Skipping invalid NPC preset {}: {}", file.getKey(), failure.getMessage());
                }
            }
            loaded = java.util.Collections.unmodifiableMap(presets);
            LOGGER.info("Loaded {} NPC presets", presets.size());
            return presets.size();
        } catch (RuntimeException failure) {
            LOGGER.error("Could not load NPC presets; keeping the previous {}", loaded.size(), failure);
            return -1;
        }
    }

    /** Selling below the Crown Factor's payout per unit would let players buy here and resell at a profit. */
    private static void warnAboutCrownResale(NpcPreset preset) {
        for (var offer : preset.catalogue()) {
            if (offer.ask() <= 0) continue;
            for (var crown : SystemBuyerConfig.get().offers()) {
                if (!crown.enabled()) continue;
                ItemStack bought = crown.resolveItem();
                if (bought.isEmpty() || !ItemStack.isSameItemSameComponents(bought, offer.item())) continue;
                // ask / quantity < payout / crownQuantity, without division or 64-bit overflow.
                var askScaled = java.math.BigInteger.valueOf(offer.ask()).multiply(java.math.BigInteger.valueOf(crown.quantity()));
                var payoutScaled = java.math.BigInteger.valueOf(crown.payout()).multiply(java.math.BigInteger.valueOf(offer.quantity()));
                if (askScaled.compareTo(payoutScaled) < 0) {
                    LOGGER.warn("NPC preset {} sells {} for {} copper per {}, below the Crown Factor payout of {} per {}",
                            preset.id(), crown.itemId(), offer.ask(), offer.quantity(), crown.payout(), crown.quantity());
                }
            }
        }
    }

    private static final class Listener extends SimpleJsonResourceReloadListener implements IdentifiableResourceReloadListener {
        Listener() {
            super(new Gson(), NpcPreset.DIRECTORY);
        }

        @Override
        public ResourceLocation getFabricId() {
            return RegnumEconomy.id("npc_presets");
        }

        @Override
        protected void apply(Map<ResourceLocation, JsonElement> files, ResourceManager manager, ProfilerFiller profiler) {
            staged = Map.copyOf(files);
        }
    }
}
