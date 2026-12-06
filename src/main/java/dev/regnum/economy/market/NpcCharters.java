package dev.regnum.economy.market;

import dev.regnum.economy.integration.NationsAccess;
import dev.regnum.economy.money.Ledger;
import dev.regnum.economy.npc.NpcPreset;
import dev.regnum.economy.npc.NpcPresets;
import dev.regnum.economy.npc.Npcs;
import dev.regnum.economy.npc.RegnumNpc;
import dev.sakhno.regnum.nations.api.v1.EconomyPermission;
import dev.sakhno.regnum.nations.api.v1.NationsApi;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleFactory;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleRegistry;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;

/**
 * City NPC charters: purchased from a city treasury (burning copper), stored in {@link MarketData},
 * placed inside the city's claim, and returned to unplaced when the NPC is removed or released.
 */
public final class NpcCharters {
    public static final GameRules.Key<GameRules.IntegerValue> CITY_CHARTER_LIMIT = GameRuleRegistry.register(
            "regnumEconomyCityCharterLimit", GameRules.Category.MISC, GameRuleFactory.createIntRule(8, 0, 64));

    private NpcCharters() { }

    public record Entry(UUID id, UUID city, ResourceLocation preset, long bought, UUID buyer, UUID placed) {
        static Entry of(MarketData.Charter charter) {
            return new Entry(charter.id(), charter.city(), charter.preset(), charter.bought(), charter.buyer(), charter.placed());
        }
    }

    public enum Result {
        SUCCESS, UNAVAILABLE, INVALID, PERMISSION, FUNDS, PRESET_LIMIT, CITY_LIMIT, RATE_LIMITED, SAVE_FAILED,
        ALREADY_PLACED, NOT_PLACED, NPC_EXISTS, ESCROW_NOT_EMPTY, WRONG_CITY, SPOT_BLOCKED, PRESET_MISSING;

        public Component message() {
            return Npcs.text("charter.result." + name().toLowerCase(Locale.ROOT));
        }
    }

    public record Outcome(Result result, UUID charterId) { }

    public static int cityCap(MinecraftServer server) {
        return server.getGameRules().getInt(CITY_CHARTER_LIMIT);
    }

    public static boolean isNpcLoaded(MinecraftServer server, UUID npcId) {
        if (npcId == null) return false;
        for (var level : server.getAllLevels()) {
            if (level.getEntity(npcId) instanceof RegnumNpc) return true;
        }
        return false;
    }

    /** Active charters owned by {@code city}. Dissolved cities have no active charters. Read-only. */
    public static List<Entry> forCity(MinecraftServer server, UUID city) {
        MarketData data = MarketData.get(server);
        if (!data.available() || !NationsApi.get(server).city(city).valid()) return List.of();
        List<Entry> result = new ArrayList<>();
        for (var charter : data.charters.values()) {
            if (charter.city().equals(city)) result.add(Entry.of(charter));
        }
        return List.copyOf(result);
    }

    /** Look up one charter, returning null if missing or if its city was dissolved. Read-only. */
    public static Entry find(MinecraftServer server, UUID charterId) {
        MarketData data = MarketData.get(server);
        if (!data.available() || charterId == null) return null;
        var charter = data.charters.get(charterId);
        if (charter == null || !NationsApi.get(server).city(charter.city()).valid()) return null;
        return Entry.of(charter);
    }

    /** Buy one charter for {@code city} from its treasury, burning the copper. */
    public static Outcome buy(ServerPlayer player, UUID city, ResourceLocation presetId) {
        return buy(player, city, presetId, true);
    }

    /** @param charge false when the caller already charged {@link ActionLimiter} */
    public static Outcome buy(ServerPlayer player, UUID city, ResourceLocation presetId, boolean charge) {
        if (!canTransact(player)) return new Outcome(Result.UNAVAILABLE, null);
        if (city == null || presetId == null) return new Outcome(Result.INVALID, null);
        if (!NationsApi.get(player.server).city(city).valid()
                || !NationsAccess.permits(player, city, EconomyPermission.ECONOMY_WITHDRAW_TREASURY)) {
            return new Outcome(Result.PERMISSION, null);
        }
        NpcPreset preset = NpcPresets.find(presetId);
        if (preset == null || preset.charter().isEmpty()) return new Outcome(Result.INVALID, null);
        var terms = preset.charter().get();
        MarketData data = MarketData.get(player.server);
        if (!data.available()) return new Outcome(Result.UNAVAILABLE, null);
        if (charge && !ActionLimiter.allow(player)) return new Outcome(Result.RATE_LIMITED, null);

        Result[] outcome = {Result.SAVE_FAILED};
        UUID[] created = {null};
        int committed = data.transaction(player, () -> {
            int cityCount = 0;
            int presetCount = 0;
            for (var existing : data.charters.values()) {
                if (existing.city().equals(city)) {
                    cityCount++;
                    if (existing.preset().equals(presetId)) presetCount++;
                }
            }
            if (cityCount >= cityCap(player.server)) {
                outcome[0] = Result.CITY_LIMIT;
                return 0;
            }
            if (presetCount >= terms.limit()) {
                outcome[0] = Result.PRESET_LIMIT;
                return 0;
            }
            var treasury = data.treasury(city);
            if (treasury.coins < terms.price()) {
                outcome[0] = Result.FUNDS;
                return 0;
            }
            treasury.coins -= terms.price();
            UUID id = UUID.randomUUID();
            data.charters.put(id, new MarketData.Charter(id, city, presetId, System.currentTimeMillis(), player.getUUID(), null));
            Ledger.record(player.server, "npc_charter", Ledger.treasury("city", city), Ledger.BURN,
                    terms.price(), player.getStringUUID(), presetId + " " + id);
            data.setDirty();
            created[0] = id;
            outcome[0] = Result.SUCCESS;
            return 1;
        });
        if (committed == 0 && outcome[0] == Result.SUCCESS) return new Outcome(Result.SAVE_FAILED, null);
        return new Outcome(outcome[0], outcome[0] == Result.SUCCESS ? created[0] : null);
    }

    /**
     * Mark {@code charterId} placed for {@code npc} and optionally add starter offers in one atomic transaction.
     * Caller must have validated permissions, spot, and spawned {@code npc}; discard {@code npc} on failure.
     */
    public static Result commitPlacement(ServerPlayer player, UUID charterId, RegnumNpc npc,
                                         List<NpcMerchants.Template> templates, boolean addCatalogue) {
        if (!canTransact(player)) return Result.UNAVAILABLE;
        MarketData data = MarketData.get(player.server);
        if (!data.available()) return Result.UNAVAILABLE;
        if (addCatalogue) {
            for (var template : templates) {
                if (!NpcMerchants.validTerms(template.quantity(), template.ask(), template.bid())
                        || template.item().isEmpty()) {
                    return Result.INVALID;
                }
            }
        }
        Result[] outcome = {Result.SAVE_FAILED};
        int committed = data.transaction(player, () -> {
            var charter = data.charters.get(charterId);
            if (charter == null) {
                outcome[0] = Result.INVALID;
                return 0;
            }
            if (charter.placed() != null) {
                outcome[0] = Result.ALREADY_PLACED;
                return 0;
            }
            if (!charter.city().equals(npc.city())) {
                outcome[0] = Result.WRONG_CITY;
                return 0;
            }
            if (addCatalogue && !templates.isEmpty()) {
                MerchantStock merchant = data.merchants.computeIfAbsent(npc.getUUID(),
                        ignored -> new MerchantStock(npc.proprietor(), npc.city()));
                List<NpcMerchants.Template> missing = new ArrayList<>();
                for (var template : templates) {
                    boolean listed = merchant.goods.stream()
                            .anyMatch(good -> ItemStack.isSameItemSameComponents(good.sample, template.item()))
                            || missing.stream().anyMatch(prior -> ItemStack.isSameItemSameComponents(prior.item(), template.item()));
                    if (!listed) missing.add(template);
                }
                int room = Math.max(0, NpcMerchants.OFFER_LIMIT - merchant.goods.size());
                int added = Math.min(room, missing.size());
                for (var template : missing.subList(0, added)) {
                    merchant.goods.add(new MerchantStock.Good(UUID.randomUUID(), template.item().copyWithCount(1),
                            template.quantity(), template.ask(), template.bid(), 0));
                }
            }
            data.charters.put(charterId, charter.withPlaced(npc.getUUID()));
            data.setDirty();
            outcome[0] = Result.SUCCESS;
            return 1;
        });
        return committed == 0 && outcome[0] == Result.SUCCESS ? Result.SAVE_FAILED : outcome[0];
    }

    /**
     * Release a placed charter whose NPC entity is no longer loaded and has empty escrow.
     * Returns the charter to unplaced with no copper refund.
     */
    public static Result release(ServerPlayer player, UUID charterId) {
        return release(player, charterId, true);
    }

    /** @param charge false when the caller already charged {@link ActionLimiter} */
    public static Result release(ServerPlayer player, UUID charterId, boolean charge) {
        if (!canTransact(player)) return Result.UNAVAILABLE;
        if (charterId == null) return Result.INVALID;
        MarketData data = MarketData.get(player.server);
        if (!data.available()) return Result.UNAVAILABLE;
        var current = data.charters.get(charterId);
        if (current == null || !NationsApi.get(player.server).city(current.city()).valid()) return Result.INVALID;
        if (!NationsAccess.permits(player, current.city(), EconomyPermission.ECONOMY_MANAGE_MARKET)) {
            return Result.PERMISSION;
        }
        if (current.placed() == null) return Result.NOT_PLACED;
        if (isNpcLoaded(player.server, current.placed())) return Result.NPC_EXISTS;
        MerchantStock escrow = data.merchants.get(current.placed());
        if (escrow != null && !escrow.empty()) return Result.ESCROW_NOT_EMPTY;
        if (charge && !ActionLimiter.allow(player)) return Result.RATE_LIMITED;

        Result[] outcome = {Result.SAVE_FAILED};
        int committed = data.transaction(player, () -> {
            var charter = data.charters.get(charterId);
            if (charter == null || charter.placed() == null) {
                outcome[0] = Result.NOT_PLACED;
                return 0;
            }
            if (isNpcLoaded(player.server, charter.placed())) {
                outcome[0] = Result.NPC_EXISTS;
                return 0;
            }
            MerchantStock stock = data.merchants.get(charter.placed());
            if (stock != null && !stock.empty()) {
                outcome[0] = Result.ESCROW_NOT_EMPTY;
                return 0;
            }
            if (stock != null) data.merchants.remove(charter.placed());
            data.charters.put(charterId, charter.withPlaced(null));
            data.setDirty();
            outcome[0] = Result.SUCCESS;
            return 1;
        });
        return committed == 0 && outcome[0] == Result.SUCCESS ? Result.SAVE_FAILED : outcome[0];
    }

    static MarketData.Charter findPlaced(MarketData data, UUID npcId) {
        for (var charter : data.charters.values()) {
            if (npcId.equals(charter.placed())) return charter;
        }
        return null;
    }

    private static boolean canTransact(ServerPlayer player) {
        return Npcs.canAct(player) && player.containerMenu == player.inventoryMenu
                && player.containerMenu.getCarried().isEmpty()
                && player.inventoryMenu.getCraftSlots().isEmpty();
    }
}
