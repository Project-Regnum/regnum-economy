package dev.regnum.economy.market;

import com.mojang.logging.LogUtils;
import dev.sakhno.regnum.nations.api.v1.EntityRef;
import dev.regnum.economy.money.WalletPersistence;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntSupplier;

final class MarketData extends SavedData {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int VERSION = 5;
    private static final String FILE_ID = "regnum_economy_markets";
    static final int MAX_ORDERS = 128;
    static final int MAX_QUANTITY = 2304;
    static final int MAX_CLAIM_STACKS = MAX_QUANTITY;
    private static final Factory<MarketData> FACTORY = new Factory<>(MarketData::new, MarketData::load, null);
    private static final MarketData UNAVAILABLE = new MarketData();

    static {
        UNAVAILABLE.unreadable = new CompoundTag();
    }

    record Site(ResourceLocation dimension, BlockPos position) {
        Site {
            position = position.immutable();
        }

        static Site at(ServerLevel level, BlockPos position) {
            return new Site(level.dimension().location(), position);
        }
    }

    enum Kind {
        SELL, BUY
    }

    static final class Market {
        final Site site;
        final UUID city;
        final UUID founder;
        final String name;
        final boolean standalone;
        final Map<Integer, Order> orders = new LinkedHashMap<>();
        final Map<UUID, Claim> claims = new HashMap<>();

        Market(Site site, UUID city, UUID founder, String name, boolean standalone) {
            this.site = site;
            this.city = city;
            this.founder = founder;
            this.name = name;
            this.standalone = standalone;
        }

        Claim claim(UUID player) {
            return claims.computeIfAbsent(player, ignored -> new Claim());
        }
    }

    static final class Order {
        final int id;
        final Kind kind;
        final UUID owner;
        final ItemStack item;
        final long price;
        final int taxRate;
        int quantity;
        int taxRemainder;
        /** Real-time milliseconds when the order was posted, or when version 3 data was migrated. */
        long created;
        private HolderLookup.Provider cachedRegistries;
        private Tag cachedItem;

        Order(int id, Kind kind, UUID owner, ItemStack item, int quantity, long price, int taxRate) {
            if (id < 1 || item.isEmpty() || item.getCount() != 1 || quantity < 1 || quantity > MAX_QUANTITY
                    || price < 1 || price > Long.MAX_VALUE / quantity || taxRate < 0 || taxRate > 100) {
                throw new IllegalArgumentException("Invalid market order");
            }
            this.id = id;
            this.kind = kind;
            this.owner = owner;
            this.item = item;
            this.quantity = quantity;
            this.price = price;
            this.taxRate = taxRate;
        }

        Tag saveItem(HolderLookup.Provider registries) {
            if (cachedRegistries != registries || cachedItem == null) {
                cachedItem = item.save(registries);
                cachedRegistries = registries;
            }
            return cachedItem.copy();
        }

        long total(int amount) {
            return price * amount;
        }

        long tax(int amount) {
            long gross = total(amount);
            return gross / 100 * taxRate + (gross % 100 * taxRate + taxRemainder) / 100;
        }
    }

    static final class Claim {
        final List<ItemStack> items = new ArrayList<>();
        long coins;

        int extraStacks(ItemStack item, int quantity) {
            int max = item.getMaxStackSize();
            for (ItemStack stack : items) {
                if (ItemStack.isSameItemSameComponents(stack, item)) {
                    quantity -= Math.max(0, max - stack.getCount());
                    if (quantity <= 0) {
                        return 0;
                    }
                }
            }
            return Math.ceilDiv(quantity, max);
        }

        void addItems(ItemStack item, int quantity) {
            int max = item.getMaxStackSize();
            for (ItemStack stack : items) {
                if (ItemStack.isSameItemSameComponents(stack, item)) {
                    int moved = Math.min(quantity, Math.max(0, max - stack.getCount()));
                    stack.grow(moved);
                    quantity -= moved;
                    if (quantity == 0) {
                        return;
                    }
                }
            }
            while (quantity > 0) {
                int moved = Math.min(quantity, max);
                items.add(item.copyWithCount(moved));
                quantity -= moved;
            }
        }

        boolean empty() {
            return coins == 0 && items.isEmpty();
        }
    }

    static final class Treasury {
        int taxRate;
        long coins;
    }

    /** Copper already taken from a victim and owed to the credited killer. */
    record Penalty(UUID id, UUID victim, String victimName, UUID killer, long amount, long created) {
        Penalty {
            if (amount < 1 || victimName.length() > 64 || victim.equals(killer)) {
                throw new IllegalArgumentException("Invalid pending death penalty");
            }
        }
    }

    static final class SystemIssuance {
        long periodId = -1;
        long periodMinted;
        long totalMinted;
        final Map<UUID, Long> playerPeriodMinted = new HashMap<>();

        long periodMintedFor(long currentPeriod) {
            return periodId == currentPeriod ? periodMinted : 0;
        }

        long playerMintedFor(long currentPeriod, UUID player) {
            return periodId == currentPeriod ? playerPeriodMinted.getOrDefault(player, 0L) : 0L;
        }

        void rollTo(long currentPeriod) {
            if (periodId != currentPeriod) {
                periodId = currentPeriod;
                periodMinted = 0;
                playerPeriodMinted.clear();
            }
        }
    }

    record Notice(UUID player, Component message) {
    }

    /** A city's right to place one NPC from a preset. {@code placed} is null while unplaced. */
    record Charter(UUID id, UUID city, ResourceLocation preset, long bought, UUID buyer, UUID placed) {
        Charter {
            java.util.Objects.requireNonNull(id);
            java.util.Objects.requireNonNull(city);
            java.util.Objects.requireNonNull(preset);
            java.util.Objects.requireNonNull(buyer);
            if (bought < 0) throw new IllegalArgumentException("Invalid charter purchase time");
        }

        Charter withPlaced(UUID npc) {
            return new Charter(id, city, preset, bought, buyer, npc);
        }
    }

    final Map<Site, Market> markets = new HashMap<>();
    final Map<EntityRef, Treasury> treasuries = new HashMap<>();
    final Map<UUID, MerchantStock> merchants = new HashMap<>();
    final Map<UUID, Penalty> penalties = new LinkedHashMap<>();
    final Map<UUID, Charter> charters = new LinkedHashMap<>();
    final SystemIssuance systemIssuance = new SystemIssuance();
    int nextOrder = 1;
    private CompoundTag unreadable;
    private List<Component> transactionMessages;
    private List<Notice> transactionNotices;

    static MarketData get(MinecraftServer server) {
        var storage = server.overworld().getDataStorage();
        MarketData data = storage.get(FACTORY, FILE_ID);
        if (data != null) {
            return data;
        }
        // Vanilla returns null both when the file is missing and when decoding it fails.
        if (!Files.notExists(server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(FILE_ID + ".dat"))) {
            return UNAVAILABLE;
        }
        data = new MarketData();
        storage.set(FILE_ID, data);
        return data;
    }

    boolean available() {
        return unreadable == null;
    }

    int transaction(ServerPlayer player, IntSupplier action) {
        if (!available() || !WalletPersistence.available(player.getServer())) {
            Markets.tell(player, Component.translatable("message.regnum-economy.market.unavailable"));
            return 0;
        }
        CompoundTag beforeMarket = save(new CompoundTag(), player.registryAccess());
        List<Component> feedback = new ArrayList<>();
        List<Notice> notices = new ArrayList<>();
        int result = 0;
        boolean committed = false;
        try (var operation = WalletPersistence.begin(player)) {
            operation.onRollback(() -> {
                MarketData restored = load(beforeMarket, player.registryAccess());
                restored.setDirty();
                player.getServer().overworld().getDataStorage().set(FILE_ID, restored);
            });
            transactionMessages = feedback;
            transactionNotices = notices;
            result = action.getAsInt();
            if (result != 0) committed = operation.commit(save(new CompoundTag(), player.registryAccess()));
        } catch (RuntimeException failure) {
            LOGGER.error("Regnum market operation failed; restoring its original state", failure);
            Markets.tell(player, Component.translatable("message.regnum-economy.wallet.save_failed"));
            return 0;
        } finally {
            transactionMessages = null;
            transactionNotices = null;
        }
        if (result == 0) return 0;
        if (!committed) {
            Markets.tell(player, Component.translatable("message.regnum-economy.wallet.save_failed"));
            return 0;
        }
        for (Component message : feedback) {
            try { Markets.tell(player, message); }
            catch (RuntimeException failure) { LOGGER.warn("Committed market operation could not deliver feedback", failure); }
        }
        for (Notice notice : notices) Markets.notify(player.getServer(), notice.player(), notice.message());
        return result;
    }

    /** Journaled market-only transaction without player participants (used for console/admin maintenance). */
    int serverTransaction(MinecraftServer server, IntSupplier action) {
        if (!available() || !WalletPersistence.available(server)) return 0;
        var registries = server.registryAccess();
        CompoundTag beforeMarket = save(new CompoundTag(), registries);
        int result = 0;
        boolean committed = false;
        try (var operation = WalletPersistence.beginMarketOnly(server)) {
            operation.onRollback(() -> {
                MarketData restored = load(beforeMarket, registries);
                restored.setDirty();
                server.overworld().getDataStorage().set(FILE_ID, restored);
            });
            result = action.getAsInt();
            if (result != 0) committed = operation.commit(save(new CompoundTag(), registries));
        } catch (RuntimeException failure) {
            LOGGER.error("Regnum market server operation failed; restoring its original state", failure);
            return 0;
        }
        return committed ? result : 0;
    }

    boolean inTransaction() {
        return transactionMessages != null;
    }

    /** Queue a message for another player, delivered only after this transaction commits. */
    void notice(UUID player, Component message) {
        if (transactionNotices == null) throw new IllegalStateException("Notices require a market transaction");
        transactionNotices.add(new Notice(player, message.copy()));
    }

    void success(ServerPlayer player, Component message) {
        if (transactionMessages == null) player.sendSystemMessage(message);
        else transactionMessages.add(message.copy());
    }

    Treasury treasury(UUID city) {
        return treasury(EntityRef.city(city));
    }

    Treasury treasury(EntityRef entity) {
        return treasuries.computeIfAbsent(entity, ignored -> new Treasury());
    }

    static MarketData load(CompoundTag tag, HolderLookup.Provider registries) {
        MarketData data = new MarketData();
        long migrated = System.currentTimeMillis();
        try {
            int version = tag.getInt("version");
            if (!tag.contains("version", Tag.TAG_INT) || version < 1 || version > VERSION) {
                throw new IllegalArgumentException("Unsupported market data");
            }
            data.nextOrder = tag.getInt("next_order");
            if (!tag.contains("next_order", Tag.TAG_INT) || data.nextOrder < 1) {
                throw new IllegalArgumentException("Invalid market order counter");
            }
            var orderIds = new HashSet<Integer>();
            for (Tag value : compounds(tag, "markets")) {
                Market market = loadMarket((CompoundTag) value, registries, version, migrated);
                for (int id : market.orders.keySet()) {
                    if (id >= data.nextOrder || !orderIds.add(id)) {
                        throw new IllegalArgumentException("Duplicate or invalid market order ID");
                    }
                }
                if (data.markets.putIfAbsent(market.site, market) != null) {
                    throw new IllegalArgumentException("Duplicate market location");
                }
            }
            for (Tag value : compounds(tag, "treasuries")) {
                CompoundTag entry = (CompoundTag) value;
                Treasury treasury = new Treasury();
                EntityRef entity = version == 1 ? EntityRef.city(entry.getUUID("city"))
                        : new EntityRef(EntityRef.Scope.valueOf(entry.getString("scope")), entry.getUUID("entity"));
                treasury.taxRate = entry.getInt("rate");
                treasury.coins = entry.getLong("coins");
                if (!entry.contains("rate", Tag.TAG_INT) || !entry.contains("coins", Tag.TAG_LONG)
                        || treasury.taxRate < 0 || treasury.taxRate > 100 || treasury.coins < 0
                        || data.treasuries.putIfAbsent(entity, treasury) != null) {
                    throw new IllegalArgumentException("Invalid treasury");
                }
            }
            if (version >= 3) {
                for (Tag value : compounds(tag, "merchants")) {
                    CompoundTag entry = (CompoundTag) value;
                    UUID npc = entry.getUUID("npc");
                    if (data.merchants.putIfAbsent(npc, MerchantStock.load(entry, registries)) != null) {
                        throw new IllegalArgumentException("Duplicate merchant escrow");
                    }
                }
            }
            if (version >= 4) {
                for (Tag value : compounds(tag, "penalties")) {
                    CompoundTag entry = (CompoundTag) value;
                    if (!entry.contains("amount", Tag.TAG_LONG) || !entry.contains("created", Tag.TAG_LONG)
                            || !entry.contains("victim_name", Tag.TAG_STRING)) {
                        throw new IllegalArgumentException("Invalid pending death penalty fields");
                    }
                    Penalty penalty = new Penalty(entry.getUUID("id"), entry.getUUID("victim"), entry.getString("victim_name"),
                            entry.getUUID("killer"), entry.getLong("amount"), entry.getLong("created"));
                    if (data.penalties.putIfAbsent(penalty.id(), penalty) != null) {
                        throw new IllegalArgumentException("Duplicate pending death penalty");
                    }
                }
            } else {
                // Version 3 and older: existing orders start their expiry period now. Save the migration.
                data.setDirty();
            }
            if (version >= 4 && tag.contains("system_issuance", Tag.TAG_COMPOUND)) {
                CompoundTag issuance = tag.getCompound("system_issuance");
                if (!issuance.contains("period_id", Tag.TAG_LONG)
                        || !issuance.contains("period_minted", Tag.TAG_LONG)
                        || !issuance.contains("total_minted", Tag.TAG_LONG)) {
                    throw new IllegalArgumentException("Invalid system issuance fields");
                }
                data.systemIssuance.periodId = issuance.getLong("period_id");
                data.systemIssuance.periodMinted = issuance.getLong("period_minted");
                data.systemIssuance.totalMinted = issuance.getLong("total_minted");
                if (data.systemIssuance.periodMinted < 0 || data.systemIssuance.totalMinted < 0) {
                    throw new IllegalArgumentException("Negative system issuance totals");
                }
                for (Tag value : compounds(issuance, "players")) {
                    CompoundTag entry = (CompoundTag) value;
                    if (!entry.contains("minted", Tag.TAG_LONG)) {
                        throw new IllegalArgumentException("Invalid system issuance player entry");
                    }
                    long minted = entry.getLong("minted");
                    if (minted < 0 || data.systemIssuance.playerPeriodMinted.putIfAbsent(entry.getUUID("player"), minted) != null) {
                        throw new IllegalArgumentException("Invalid or duplicate system issuance player entry");
                    }
                }
            }
            if (version >= 5) {
                var placedNpcs = new HashSet<UUID>();
                for (Tag value : compounds(tag, "charters")) {
                    CompoundTag entry = (CompoundTag) value;
                    if (!entry.contains("bought", Tag.TAG_LONG) || !entry.contains("preset", Tag.TAG_STRING)) {
                        throw new IllegalArgumentException("Invalid charter fields");
                    }
                    ResourceLocation preset = ResourceLocation.tryParse(entry.getString("preset"));
                    if (preset == null) {
                        throw new IllegalArgumentException("Invalid charter preset");
                    }
                    UUID placed = entry.contains("placed") ? entry.getUUID("placed") : null;
                    if (placed != null && !placedNpcs.add(placed)) {
                        throw new IllegalArgumentException("Duplicate placed charter NPC");
                    }
                    Charter charter = new Charter(entry.getUUID("id"), entry.getUUID("city"), preset,
                            entry.getLong("bought"), entry.getUUID("buyer"), placed);
                    if (data.charters.putIfAbsent(charter.id(), charter) != null) {
                        throw new IllegalArgumentException("Duplicate charter ID");
                    }
                }
            }
        } catch (RuntimeException e) {
            LOGGER.error("Regnum Economy could not read the market data. Markets are locked until it is repaired.", e);
            data.unreadable = tag.copy();
        }
        return data;
    }

    private static Market loadMarket(CompoundTag entry, HolderLookup.Provider registries, int version, long migrated) {
        if (!entry.contains("pos", Tag.TAG_LONG) || !entry.contains("standalone", Tag.TAG_BYTE)
                || entry.getString("name").isBlank()) {
            throw new IllegalArgumentException("Invalid market location or name");
        }
        Site site = new Site(ResourceLocation.parse(entry.getString("dimension")), BlockPos.of(entry.getLong("pos")));
        Market market = new Market(site, entry.getUUID("city"), entry.getUUID("founder"), entry.getString("name"), entry.getBoolean("standalone"));
        for (Tag value : compounds(entry, "orders")) {
            CompoundTag order = (CompoundTag) value;
            if (!order.contains("id", Tag.TAG_INT) || !order.contains("quantity", Tag.TAG_INT)
                    || !order.contains("price", Tag.TAG_LONG) || !order.contains("tax_rate", Tag.TAG_INT)
                    || !order.contains("tax_remainder", Tag.TAG_INT)) {
                throw new IllegalArgumentException("Invalid market order fields");
            }
            ItemStack item = ItemStack.parse(registries, order.get("item")).orElseThrow();
            Order loaded = new Order(order.getInt("id"), Kind.valueOf(order.getString("kind")), order.getUUID("owner"),
                    item, order.getInt("quantity"), order.getLong("price"), order.getInt("tax_rate"));
            loaded.taxRemainder = order.getInt("tax_remainder");
            if (version >= 4 && !order.contains("created", Tag.TAG_LONG)) {
                throw new IllegalArgumentException("Missing market order time");
            }
            loaded.created = version >= 4 ? order.getLong("created") : migrated;
            if (loaded.created < 0 || loaded.taxRemainder < 0 || loaded.taxRemainder >= 100
                    || market.orders.putIfAbsent(loaded.id, loaded) != null) {
                throw new IllegalArgumentException("Invalid market order ID");
            }
        }
        for (Tag value : compounds(entry, "claims")) {
            CompoundTag claim = (CompoundTag) value;
            Claim loaded = new Claim();
            loaded.coins = claim.getLong("coins");
            for (Tag item : compounds(claim, "items")) {
                loaded.items.add(ItemStack.parse(registries, item).orElseThrow());
            }
            if (!claim.contains("coins", Tag.TAG_LONG) || loaded.coins < 0
                    || market.claims.putIfAbsent(claim.getUUID("player"), loaded) != null) {
                throw new IllegalArgumentException("Invalid market claim");
            }
        }
        return market;
    }

    private static ListTag compounds(CompoundTag tag, String key) {
        if (!(tag.get(key) instanceof ListTag list) || (!list.isEmpty() && list.getElementType() != Tag.TAG_COMPOUND)) {
            throw new IllegalArgumentException("Invalid market data list: " + key);
        }
        return list;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        if (unreadable != null) {
            return unreadable.copy();
        }
        tag.putInt("version", VERSION);
        tag.putInt("next_order", nextOrder);
        ListTag locations = new ListTag();
        for (Market market : markets.values()) {
            locations.add(saveMarket(market, registries));
        }
        tag.put("markets", locations);
        ListTag balances = new ListTag();
        for (var entry : treasuries.entrySet()) {
            CompoundTag treasury = new CompoundTag();
            treasury.putUUID("entity", entry.getKey().id());
            treasury.putString("scope", entry.getKey().scope().name());
            treasury.putInt("rate", entry.getValue().taxRate);
            treasury.putLong("coins", entry.getValue().coins);
            balances.add(treasury);
        }
        tag.put("treasuries", balances);
        ListTag escrow = new ListTag();
        merchants.forEach((npc, merchant) -> escrow.add(merchant.save(npc, registries)));
        tag.put("merchants", escrow);
        ListTag owed = new ListTag();
        for (Penalty penalty : penalties.values()) {
            CompoundTag entry = new CompoundTag();
            entry.putUUID("id", penalty.id());
            entry.putUUID("victim", penalty.victim());
            entry.putString("victim_name", penalty.victimName());
            entry.putUUID("killer", penalty.killer());
            entry.putLong("amount", penalty.amount());
            entry.putLong("created", penalty.created());
            owed.add(entry);
        }
        tag.put("penalties", owed);
        CompoundTag issuance = new CompoundTag();
        issuance.putLong("period_id", systemIssuance.periodId);
        issuance.putLong("period_minted", systemIssuance.periodMinted);
        issuance.putLong("total_minted", systemIssuance.totalMinted);
        ListTag players = new ListTag();
        for (var entry : systemIssuance.playerPeriodMinted.entrySet()) {
            if (entry.getValue() > 0) {
                CompoundTag playerEntry = new CompoundTag();
                playerEntry.putUUID("player", entry.getKey());
                playerEntry.putLong("minted", entry.getValue());
                players.add(playerEntry);
            }
        }
        issuance.put("players", players);
        tag.put("system_issuance", issuance);
        ListTag charterList = new ListTag();
        for (Charter charter : charters.values()) {
            CompoundTag entry = new CompoundTag();
            entry.putUUID("id", charter.id());
            entry.putUUID("city", charter.city());
            entry.putString("preset", charter.preset().toString());
            entry.putLong("bought", charter.bought());
            entry.putUUID("buyer", charter.buyer());
            if (charter.placed() != null) entry.putUUID("placed", charter.placed());
            charterList.add(entry);
        }
        tag.put("charters", charterList);
        return tag;
    }

    private static CompoundTag saveMarket(Market market, HolderLookup.Provider registries) {
        CompoundTag tag = new CompoundTag();
        tag.putString("dimension", market.site.dimension().toString());
        tag.putLong("pos", market.site.position().asLong());
        tag.putUUID("city", market.city);
        tag.putUUID("founder", market.founder);
        tag.putString("name", market.name);
        tag.putBoolean("standalone", market.standalone);
        ListTag orders = new ListTag();
        for (Order order : market.orders.values()) {
            CompoundTag entry = new CompoundTag();
            entry.putInt("id", order.id);
            entry.putString("kind", order.kind.name());
            entry.putUUID("owner", order.owner);
            entry.put("item", order.saveItem(registries));
            entry.putInt("quantity", order.quantity);
            entry.putLong("price", order.price);
            entry.putInt("tax_rate", order.taxRate);
            entry.putInt("tax_remainder", order.taxRemainder);
            entry.putLong("created", order.created);
            orders.add(entry);
        }
        tag.put("orders", orders);
        ListTag claims = new ListTag();
        for (var claim : market.claims.entrySet()) {
            if (!claim.getValue().empty()) {
                CompoundTag entry = new CompoundTag();
                entry.putUUID("player", claim.getKey());
                entry.putLong("coins", claim.getValue().coins);
                ListTag items = new ListTag();
                for (ItemStack stack : claim.getValue().items) {
                    items.add(stack.save(registries));
                }
                entry.put("items", items);
                claims.add(entry);
            }
        }
        tag.put("claims", claims);
        return tag;
    }
}
