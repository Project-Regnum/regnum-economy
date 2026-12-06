package dev.regnum.economy.npc;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import dev.regnum.economy.RegnumEconomy;
import dev.regnum.economy.TestPlayers;
import java.util.HashMap;
import java.util.Map;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.phys.Vec3;

public final class NpcPresetTests implements FabricGameTest {
    static final int BUILT_IN = 19;

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_presets_builtin")
    public void builtInPresetsLoadWithSpreadsAndSkipMissingModItems(GameTestHelper h) {
        h.assertTrue(NpcPresets.all().stream().filter(p -> p.id().getNamespace().equals(RegnumEconomy.MOD_ID)).count() == BUILT_IN,
                "All built-in presets load; found " + NpcPresets.all().size());
        var baker = NpcPresets.find(RegnumEconomy.id("baker"));
        h.assertTrue(baker != null && baker.role() == NpcRole.MERCHANT && baker.catalogue().size() == 4
                        && baker.catalogue().stream().allMatch(offer -> offer.item().getItem() != Items.AIR),
                "The optional-mod flour offer is skipped and the vanilla offers remain");
        var innkeeper = NpcPresets.find(RegnumEconomy.id("innkeeper"));
        h.assertTrue(innkeeper.catalogue().stream().anyMatch(offer -> offer.item().is(Items.POTION)
                        && offer.item().get(DataComponents.POTION_CONTENTS).is(Potions.WATER)),
                "Item components (a water bottle) decode with the server registries");
        for (var preset : NpcPresets.all()) {
            h.assertTrue(!preset.role().isSystemBuyer(), "No preset creates a Crown Factor");
            h.assertTrue(preset.catalogue().isEmpty() || preset.role().usesMerchantStock(), "Only traders have catalogues");
            h.assertTrue(preset.charter().isPresent() && preset.charter().get().price() >= 1 && preset.charter().get().limit() >= 1,
                    preset.id() + " defines valid charter terms");
            for (var offer : preset.catalogue()) {
                h.assertTrue(NpcPreset.termsProblem(preset.role(), offer.quantity(), offer.ask(), offer.bid()) == null,
                        preset.id() + " offer terms are valid");
            }
        }
        // Every item a merchant preset sells for more per unit than any buyer preset pays for it.
        for (var seller : NpcPresets.all()) {
            for (var sold : seller.catalogue()) {
                if (sold.ask() == 0) continue;
                for (var buyer : NpcPresets.all()) {
                    for (var bought : buyer.catalogue()) {
                        if (bought.bid() == 0 || !net.minecraft.world.item.ItemStack.isSameItemSameComponents(sold.item(), bought.item())) continue;
                        h.assertTrue(sold.ask() * bought.quantity() > bought.bid() * sold.quantity(),
                                seller.id() + " sells " + sold.item() + " above what " + buyer.id() + " pays");
                    }
                }
            }
        }
        h.assertTrue(baker.pickName("uk_ua", h.getLevel().random).codePoints().anyMatch(c -> c >= 0x400 && c < 0x500)
                && baker.pickName("de_de", h.getLevel().random).chars().allMatch(c -> c < 128),
                "Names come from the creator's language with an English fallback");
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_presets_reload")
    public void invalidPresetsAreSkippedAndOverridesReplaceBuiltIns(GameTestHelper h) {
        var server = h.getLevel().getServer();
        Map<ResourceLocation, JsonElement> files = new HashMap<>();
        files.put(id("valid"), json("""
                {"role":"regnum-economy:merchant","appearance":"guard","name":"Armourer","names":{"en_us":["Ada"]},
                 "catalogue":[{"item":{"id":"minecraft:shield"},"quantity":1,"ask":30},
                              {"item":{"id":"minecraft:bread"},"quantity":1,"ask":1},
                              {"item":{"id":"missing-mod:thing"},"quantity":1,"ask":30}]}"""));
        files.put(RegnumEconomy.id("baker"), json("""
                {"role":"regnum-economy:merchant","appearance":"banker","name":"Override","names":{"en_us":["Bea"]}}"""));
        files.put(id("bid_above_ask"), json("""
                {"role":"regnum-economy:merchant","appearance":"merchant","name":"Loop","names":{"en_us":["Lo"]},
                 "catalogue":[{"item":{"id":"minecraft:bread"},"quantity":1,"ask":5,"bid":6}]}"""));
        files.put(id("buyer_ask"), json("""
                {"role":"regnum-economy:buyer","appearance":"merchant","name":"Buyer","names":{"en_us":["Bo"]},
                 "catalogue":[{"item":{"id":"minecraft:bread"},"quantity":1,"ask":5,"bid":1}]}"""));
        files.put(id("service_catalogue"), json("""
                {"role":"regnum-economy:guard","appearance":"guard","name":"Guard","names":{"en_us":["Gu"]},
                 "catalogue":[{"item":{"id":"minecraft:bread"},"quantity":1,"ask":5}]}"""));
        files.put(id("crown"), json("""
                {"role":"regnum-economy:system_buyer","appearance":"official","name":"Crown","names":{"en_us":["Cr"]}}"""));
        files.put(id("unknown_role"), json("""
                {"role":"regnum-economy:wizard","appearance":"default","name":"Wiz","names":{"en_us":["Wi"]}}"""));
        files.put(id("no_english"), json("""
                {"role":"regnum-economy:generic","appearance":"default","name":"Nobody","names":{"uk_ua":["Ні"]}}"""));
        files.put(id("control_text"), json("""
                {"role":"regnum-economy:generic","appearance":"default","name":"Bad","names":{"en_us":["A"]},"greeting":"line\\nbreak"}"""));
        files.put(id("lot_too_big"), json("""
                {"role":"regnum-economy:merchant","appearance":"merchant","name":"Big","names":{"en_us":["Bi"]},
                 "catalogue":[{"item":{"id":"minecraft:bread"},"quantity":65,"ask":5}]}"""));
        files.put(id("bad_charter_price"), json("""
                {"role":"regnum-economy:generic","appearance":"default","name":"Free","names":{"en_us":["Fr"]},
                 "charter":{"price":0,"limit":2}}"""));
        files.put(id("bad_charter_limit"), json("""
                {"role":"regnum-economy:generic","appearance":"default","name":"Many","names":{"en_us":["Ma"]},
                 "charter":{"price":1000,"limit":0}}"""));
        files.put(id("not_an_object"), json("[1, 2, 3]"));
        // Keys this build does not know are ignored, while valid charter blocks parse cleanly.
        files.put(id("future_keys"), json("""
                {"role":"regnum-economy:generic","appearance":"default","name":"Later","names":{"en_us":["La"]},
                 "charter":{"price":25000,"limit":2},"unknown_future_field":{"enabled":true}}"""));
        try {
            h.assertTrue(NpcPresets.load(server, files) == 3, "Only the valid presets and the override load");
            var future = NpcPresets.find(id("future_keys"));
            h.assertTrue(future != null && future.charter().isPresent()
                            && future.charter().get().price() == 25_000 && future.charter().get().limit() == 2,
                    "Unknown keys are ignored and valid charter blocks parse cleanly");
            var valid = NpcPresets.find(id("valid"));
            h.assertTrue(valid != null && valid.catalogue().size() == 2 && valid.appearance() == NpcAppearance.GUARD
                            && valid.charter().isEmpty(),
                    "The unregistered item is skipped without rejecting the preset; selling below the Crown Factor only warns");
            h.assertTrue(NpcPresets.find(RegnumEconomy.id("baker")).appearance() == NpcAppearance.BANKER,
                    "A data pack overrides a built-in preset by ID");
        } finally {
            h.assertTrue(NpcPresets.reloadFrom(server) == BUILT_IN, "Reloading the data packs restores the built-ins");
        }
        h.assertTrue(NpcPresets.find(id("valid")) == null
                && NpcPresets.find(RegnumEconomy.id("baker")).appearance() == NpcAppearance.MERCHANT, "Built-ins are back");
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "npc_presets_builtin")
    public void presetKeyIsOptionalAndUnknownPresetsFallBack(GameTestHelper h) {
        var level = h.getLevel();
        var owner = TestPlayers.create(h);
        var origin = h.absolutePos(BlockPos.ZERO);
        var npc = Npcs.TYPE.create(level);
        npc.setPos(new Vec3(origin.getX() + 0.5, 64, origin.getZ() + 0.5));
        var baker = NpcPresets.find(RegnumEconomy.id("baker"));
        npc.configure(owner.getUUID(), null, NpcRole.MERCHANT, "Hilda", baker);
        h.assertTrue(baker.id().equals(npc.preset()) && npc.appearance() == baker.appearance()
                        && key(npc.greetingText()).equals("npc.regnum-economy.preset.baker.greeting")
                        && key(npc.roleLabel()).equals("npc.regnum-economy.preset.baker.title"),
                "A preset NPC shows the preset's localized text");
        npc.greeting("Custom words");
        h.assertTrue(npc.greetingText().getString().equals("Custom words"), "Custom literal text wins over the preset");
        npc.greeting("");

        CompoundTag saved = npc.saveWithoutId(new CompoundTag());
        var withKey = load(level, saved);
        h.assertTrue(withKey.active() && baker.id().equals(withKey.preset())
                && key(withKey.detailsText()).equals("npc.regnum-economy.preset.baker.details"), "The preset key round-trips");

        CompoundTag legacy = saved.copy();
        legacy.getCompound("RegnumNpc").remove("preset");
        var old = load(level, legacy);
        h.assertTrue(old.active() && old.preset() == null && key(old.greetingText()).equals("npc.regnum-economy.greeting")
                && old.roleLabel().getString().equals(NpcRole.MERCHANT.label().getString()),
                "A version-1 NPC saved before presets loads unchanged with role defaults");

        CompoundTag unknown = saved.copy();
        unknown.getCompound("RegnumNpc").putString("preset", "removed-pack:baker");
        var orphan = load(level, unknown);
        h.assertTrue(orphan.active() && orphan.preset().toString().equals("removed-pack:baker")
                        && key(orphan.greetingText()).equals("npc.regnum-economy.greeting")
                        && orphan.saveWithoutId(new CompoundTag()).getCompound("RegnumNpc").getString("preset").equals("removed-pack:baker"),
                "A missing preset falls back to role defaults, keeps its ID and stays active");

        CompoundTag badText = saved.copy();
        badText.getCompound("RegnumNpc").putString("preset", "Not A:Valid Id");
        CompoundTag badType = saved.copy();
        badType.getCompound("RegnumNpc").putInt("preset", 7);
        for (var malformed : new CompoundTag[]{badText, badType}) {
            var rejected = load(level, malformed);
            h.assertTrue(!rejected.active() && rejected.proprietor() == null
                            && rejected.saveWithoutId(new CompoundTag()).get("RegnumNpc").equals(malformed.get("RegnumNpc")),
                    "A malformed preset key keeps the NPC inactive and preserves its data");
        }
        h.succeed();
    }

    private static RegnumNpc load(net.minecraft.server.level.ServerLevel level, CompoundTag tag) {
        var npc = Npcs.TYPE.create(level);
        npc.load(tag.copy());
        return npc;
    }

    private static String key(Component text) {
        return text.getContents() instanceof TranslatableContents translatable ? translatable.getKey() : "";
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("preset-test", path);
    }

    private static JsonElement json(String text) {
        return JsonParser.parseString(text);
    }
}
