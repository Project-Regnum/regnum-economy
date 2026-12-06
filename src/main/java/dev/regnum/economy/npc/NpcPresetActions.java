package dev.regnum.economy.npc;

import dev.regnum.economy.integration.NationsAccess;
import dev.regnum.economy.market.ActionLimiter;
import dev.regnum.economy.market.NpcMerchants;
import dev.sakhno.regnum.nations.api.v1.EconomyPermission;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import static dev.regnum.economy.npc.Npcs.text;

/**
 * Placing and applying presets. Commands and the editor call these, so both share every check.
 * Presets never move money or items: offers are added with zero stock.
 */
public final class NpcPresetActions {
    private NpcPresetActions() { }

    /**
     * @param npc      the created or changed NPC, or null when nothing was created or changed
     * @param messages lines to show the player, in order
     */
    public record Outcome(RegnumNpc npc, boolean success, List<Component> messages) {
        static Outcome failure(Component message) {
            return new Outcome(null, false, List.of(message));
        }
    }

    /** Presets this player could place at their current position. */
    public static List<NpcPreset> placeable(ServerPlayer player) {
        return NpcPresets.all().stream().filter(preset -> Npcs.site(player, preset.role()) != null).toList();
    }

    /** Create an NPC from a preset at the player's position. Nothing remains if the catalogue cannot be written. */
    public static Outcome create(ServerPlayer player, NpcPreset preset, String requestedName) {
        if (!Npcs.canAct(player)) return Outcome.failure(text("result.permission"));
        if (preset == null) return Outcome.failure(text("preset.unknown"));
        var site = Npcs.site(player, preset.role());
        if (site == null) return Outcome.failure(text("create_failed"));
        if (!ActionLimiter.allow(player)) return Outcome.failure(text("result.rate_limited"));
        String name = requestedName == null || requestedName.isBlank()
                ? preset.pickName(player.clientInformation().language(), player.getRandom()) : requestedName.strip();
        // Decide before spawning whether the creator may write the catalogue. In wilderness the
        // creator becomes the proprietor; in a city, offers need market + treasury authority (canManageStock).
        boolean catalogue = !templates(preset).isEmpty();
        boolean mayStock = site.city() == null
                || (NationsAccess.permits(player, site.city(), EconomyPermission.ECONOMY_MANAGE_MARKET)
                && NationsAccess.permits(player, site.city(), EconomyPermission.ECONOMY_WITHDRAW_TREASURY));
        var npc = Npcs.create(player, preset.role(), name, preset);
        if (npc == null) return Outcome.failure(text("create_failed"));
        List<Component> messages = new ArrayList<>();
        messages.add(text("preset.created", npc.getName(), preset.name(), NpcCommands.copyId(npc)));
        if (catalogue && mayStock) {
            var result = NpcMerchants.addTemplates(player, npc, templates(preset), false);
            if (result.result() != NpcMerchants.Result.SUCCESS) {
                npc.discard();
                return Outcome.failure(text("preset.catalogue_failed", result.result().message()));
            }
            messages.add(text("preset.catalogue_added", result.added()));
        } else if (catalogue) {
            messages.add(text("preset.catalogue_permission"));
        } else if (preset.role().usesMerchantStock()) {
            messages.add(text("preset.catalogue_none"));
        }
        return new Outcome(npc, true, messages);
    }

    /**
     * Apply a preset to an NPC with the same role. The skin and preset change, and the custom role
     * label and dialogue are cleared so the preset's localized text shows. The name is kept.
     * Missing catalogue offers are added; existing offers and their stock are never touched.
     */
    public static Outcome apply(ServerPlayer player, RegnumNpc npc, NpcPreset preset) {
        if (!Npcs.canAct(player)) return Outcome.failure(text("result.permission"));
        if (preset == null) return Outcome.failure(text("preset.unknown"));
        if (!Npcs.canManage(player, npc)) return Outcome.failure(text("result.permission"));
        if (preset.role() != npc.role()) return Outcome.failure(text("preset.role_mismatch", preset.role().label(), npc.role().label()));
        if (!ActionLimiter.allow(player)) return Outcome.failure(text("result.rate_limited"));
        List<Component> messages = new ArrayList<>();
        var offers = templates(preset);
        if (!offers.isEmpty()) {
            if (Npcs.canManageStock(player, npc)) {
                var result = NpcMerchants.addTemplates(player, npc, offers, false);
                if (result.result() != NpcMerchants.Result.SUCCESS) {
                    return Outcome.failure(text("preset.catalogue_failed_apply", result.result().message()));
                }
                messages.add(text("preset.catalogue_merged", result.added(), result.existing()));
                if (result.full() > 0) messages.add(text("preset.catalogue_full", result.full()));
            } else {
                messages.add(text("preset.catalogue_permission"));
            }
        }
        npc.preset(preset.id());
        npc.appearance(preset.appearance());
        npc.roleTitle("");
        npc.greeting("");
        npc.details("");
        messages.addFirst(text("preset.applied", preset.name(), npc.getName()));
        return new Outcome(npc, true, messages);
    }

    static List<NpcMerchants.Template> templates(NpcPreset preset) {
        return preset.catalogue().stream()
                .map(offer -> new NpcMerchants.Template(offer.item(), offer.quantity(), offer.ask(), offer.bid())).toList();
    }
}
