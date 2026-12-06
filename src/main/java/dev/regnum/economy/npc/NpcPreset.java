package dev.regnum.economy.npc;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.regnum.economy.market.NpcMerchants;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.ExtraCodecs;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;

/**
 * A server-side NPC template loaded from {@code data/<namespace>/regnum_npc_preset/<id>.json}.
 * Applying a preset changes presentation and adds offer terms; it never adds stock or funds.
 */
public record NpcPreset(ResourceLocation id, NpcRole role, NpcAppearance appearance, Component name,
                        Map<String, List<String>> names, Optional<Component> roleTitle, Optional<Component> greeting,
                        Optional<Component> details, List<Offer> catalogue, Optional<Charter> charter) {
    public static final String DIRECTORY = "regnum_npc_preset";
    public static final String DEFAULT_LANGUAGE = "en_us";
    public static final int NAME_POOL_LIMIT = 32;
    public static final int CHARTER_LIMIT_CAP = 64;

    public NpcPreset(ResourceLocation id, NpcRole role, NpcAppearance appearance, Component name,
                     Map<String, List<String>> names, Optional<Component> roleTitle, Optional<Component> greeting,
                     Optional<Component> details, List<Offer> catalogue) {
        this(id, role, appearance, name, names, roleTitle, greeting, details, catalogue, Optional.empty());
    }

    /** Optional city charter terms: copper burned per purchase and max charters of this preset per city. */
    public record Charter(long price, int limit) {
        static final Codec<Charter> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.LONG.fieldOf("price").forGetter(Charter::price),
                Codec.INT.fieldOf("limit").forGetter(Charter::limit)
        ).apply(instance, Charter::new));
    }

    /** Terms for one starter offer. Prices are copper per lot; zero disables that direction. */
    public record Offer(ItemStack item, int quantity, long ask, long bid) {
        static final Codec<Offer> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                ItemStack.SINGLE_ITEM_CODEC.fieldOf("item").forGetter(Offer::item),
                Codec.INT.fieldOf("quantity").forGetter(Offer::quantity),
                Codec.LONG.optionalFieldOf("ask", 0L).forGetter(Offer::ask),
                Codec.LONG.optionalFieldOf("bid", 0L).forGetter(Offer::bid)
        ).apply(instance, Offer::new));

        public Offer {
            item = item.copyWithCount(1);
        }
    }

    /** The file as written; validated separately so every rejection has a readable reason. */
    private record Raw(ResourceLocation role, String appearance, Component name, Map<String, List<String>> names,
                       Optional<Component> roleTitle, Optional<Component> greeting, Optional<Component> details,
                       List<JsonElement> catalogue, Optional<Charter> charter) {
        static final Codec<Raw> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                ResourceLocation.CODEC.fieldOf("role").forGetter(Raw::role),
                Codec.STRING.fieldOf("appearance").forGetter(Raw::appearance),
                ComponentSerialization.CODEC.fieldOf("name").forGetter(Raw::name),
                Codec.unboundedMap(Codec.STRING, Codec.STRING.listOf()).fieldOf("names").forGetter(Raw::names),
                ComponentSerialization.CODEC.optionalFieldOf("role_title").forGetter(Raw::roleTitle),
                ComponentSerialization.CODEC.optionalFieldOf("greeting").forGetter(Raw::greeting),
                ComponentSerialization.CODEC.optionalFieldOf("details").forGetter(Raw::details),
                ExtraCodecs.JSON.listOf().optionalFieldOf("catalogue", List.of()).forGetter(Raw::catalogue),
                Charter.CODEC.optionalFieldOf("charter").forGetter(Raw::charter)
        ).apply(instance, Raw::new));
    }

    /** Thrown for a preset that must be skipped; the message is logged with the preset ID. */
    public static final class Invalid extends Exception {
        Invalid(String reason) { super(reason); }
    }

    /**
     * Parse and validate one preset file.
     *
     * @param ops     registry-aware JSON ops, so item components can refer to data-driven registries
     * @param skipped receives one line for each catalogue entry whose item is not registered
     */
    public static NpcPreset parse(ResourceLocation id, JsonElement json, DynamicOps<JsonElement> ops,
                                  Consumer<String> skipped) throws Invalid {
        var result = Raw.CODEC.parse(ops, json);
        if (result.error().isPresent()) throw new Invalid(result.error().get().message());
        Raw raw = result.getOrThrow();
        NpcRole role = NpcRole.find(raw.role());
        if (role == null) throw new Invalid("unknown role " + raw.role());
        if (role.isSystemBuyer()) throw new Invalid("the Crown Factor cannot be created from a preset");
        NpcAppearance appearance = NpcAppearance.find(raw.appearance());
        if (appearance == null) throw new Invalid("unknown appearance " + raw.appearance());
        text("name", Optional.of(raw.name()), RegnumNpc.NAME_LIMIT);
        text("role_title", raw.roleTitle(), RegnumNpc.NAME_LIMIT);
        text("greeting", raw.greeting(), RegnumNpc.DIALOGUE_LIMIT);
        text("details", raw.details(), RegnumNpc.DIALOGUE_LIMIT);
        if (raw.charter().isPresent()) {
            String problem = charterProblem(raw.charter().get());
            if (problem != null) throw new Invalid(problem);
        }
        Map<String, List<String>> names = new LinkedHashMap<>();
        for (var entry : raw.names().entrySet()) {
            String language = entry.getKey().toLowerCase(Locale.ROOT);
            List<String> pool = List.copyOf(entry.getValue());
            if (pool.isEmpty() || pool.size() > NAME_POOL_LIMIT) throw new Invalid("name pool " + language + " needs 1-" + NAME_POOL_LIMIT + " names");
            for (String name : pool) {
                if (name.isBlank() || !RegnumNpc.validText(name, RegnumNpc.NAME_LIMIT)) throw new Invalid("invalid name '" + name + "'");
            }
            names.put(language, pool);
        }
        if (!names.containsKey(DEFAULT_LANGUAGE)) throw new Invalid("names must include " + DEFAULT_LANGUAGE);
        if (!raw.catalogue().isEmpty() && !role.usesMerchantStock()) throw new Invalid("only merchants and buyers have a catalogue");
        if (raw.catalogue().size() > NpcMerchants.OFFER_LIMIT) throw new Invalid("more than " + NpcMerchants.OFFER_LIMIT + " offers");
        List<Offer> catalogue = new ArrayList<>();
        for (JsonElement entry : raw.catalogue()) {
            String itemId = itemId(entry);
            var item = itemId == null ? null : ResourceLocation.tryParse(itemId);
            if (item == null) throw new Invalid("catalogue entry without a valid item.id");
            if (!BuiltInRegistries.ITEM.containsKey(item)) {
                skipped.accept(item.toString());
                continue;
            }
            var parsed = Offer.CODEC.parse(ops, entry);
            if (parsed.error().isPresent()) throw new Invalid("offer " + item + ": " + parsed.error().get().message());
            Offer offer = parsed.getOrThrow();
            String problem = termsProblem(role, offer.quantity(), offer.ask(), offer.bid());
            if (problem != null) throw new Invalid("offer " + item + ": " + problem);
            if (catalogue.stream().anyMatch(prior -> ItemStack.isSameItemSameComponents(prior.item(), offer.item()))) {
                throw new Invalid("duplicate offer " + item);
            }
            catalogue.add(offer);
        }
        return new NpcPreset(id, role, appearance, raw.name(), Map.copyOf(names), raw.roleTitle(), raw.greeting(),
                raw.details(), List.copyOf(catalogue), raw.charter());
    }

    static String charterProblem(Charter charter) {
        if (charter == null) return "charter missing";
        if (charter.price() < 1) return "charter price must be at least 1";
        if (charter.limit() < 1 || charter.limit() > CHARTER_LIMIT_CAP) {
            return "charter limit must be 1-" + CHARTER_LIMIT_CAP;
        }
        return null;
    }

    /**
     * The same limits as manual offers, plus the preset-only guards: one direction must be enabled,
     * buyers never sell, and a merchant that both sells and buys must not pay more than it charges.
     */
    static String termsProblem(NpcRole role, int quantity, long ask, long bid) {
        if (quantity < 1 || quantity > NpcMerchants.LOT_LIMIT) return "quantity must be 1-" + NpcMerchants.LOT_LIMIT;
        if (ask < 0 || bid < 0) return "prices cannot be negative";
        if (ask == 0 && bid == 0) return "ask and bid are both 0";
        if (role.feature() == NpcRole.Feature.BUYER && ask != 0) return "a buyer's ask must be 0";
        if (ask > 0 && bid > ask) return "bid " + bid + " is above ask " + ask + " (buy-and-resell would drain escrow)";
        return null;
    }

    private static String itemId(JsonElement entry) {
        if (!(entry instanceof JsonObject object) || !(object.get("item") instanceof JsonObject item)
                || !item.has("id") || !item.get("id").isJsonPrimitive()) return null;
        return item.get("id").getAsString();
    }

    /** Checks the text as the server resolves it (English or the literal/fallback text). */
    private static void text(String field, Optional<Component> value, int limit) throws Invalid {
        if (value.isEmpty()) return;
        String resolved = value.get().getString();
        if (resolved.isBlank() || !RegnumNpc.validText(resolved, limit)) {
            throw new Invalid(field + " must be 1-" + limit + " characters without control characters");
        }
    }

    /** A name from the pool for the creator's client language, falling back to English. */
    public String pickName(String language, RandomSource random) {
        List<String> pool = names.getOrDefault(language == null ? DEFAULT_LANGUAGE : language.toLowerCase(Locale.ROOT),
                names.get(DEFAULT_LANGUAGE));
        return pool.get(random.nextInt(pool.size()));
    }
}
