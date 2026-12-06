package dev.regnum.economy.client;

import dev.regnum.economy.RegnumEconomy;
import dev.regnum.economy.npc.NpcAppearance;
import dev.regnum.economy.npc.RegnumNpc;
import dev.sakhno.regnum.ui.client.RegnumUi;
import dev.sakhno.regnum.ui.client.RoyalGraphics;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.resources.ResourceLocation;

/** NPC portrait: the live entity when the client has it loaded, otherwise the face of its skin. */
final class NpcPortrait {
    private NpcPortrait() { }

    static ResourceLocation skin(String appearance) {
        var known = NpcAppearance.find(appearance);
        return RegnumEconomy.id("textures/entity/npc/" + (known == null ? NpcAppearance.DEFAULT : known).id() + ".png");
    }

    /** Framed portrait. {@code entity} is a network ID, or -1. */
    static void draw(GuiGraphics g, int entity, String appearance, int x, int y, int w, int h, int mouseX, int mouseY) {
        RoyalGraphics.panel(g, x, y, w, h);
        g.fill(x + 3, y + 3, x + w - 3, y + h - 3, RegnumUi.RECESS);
        var level = Minecraft.getInstance().level;
        if (entity >= 0 && level != null && level.getEntity(entity) instanceof RegnumNpc npc && npc.isAlive() && h >= 24) {
            // A bust: about one block (head and chest) fills the frame; the scissor cuts the legs.
            int scale = Math.max(8, (h - 6) * 9 / 10);
            InventoryScreen.renderEntityInInventoryFollowsMouse(g, x + 3, y + 3, x + w - 3, y + h - 3, scale,
                    0.45F, mouseX, mouseY, npc);
            return;
        }
        face(g, appearance, x + 3, y + 3, w - 6, h - 6);
    }

    /** The skin's face (with hat layer), centered in the box. */
    static void face(GuiGraphics g, String appearance, int x, int y, int w, int h) {
        // Whole multiples of the 8-pixel face keep the pixels square.
        int size = Math.max(8, Math.min(w, h) / 8 * 8);
        PlayerFaceRenderer.draw(g, skin(appearance), x + (w - size) / 2, y + (h - size) / 2, size);
    }
}
