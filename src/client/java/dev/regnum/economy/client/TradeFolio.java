package dev.regnum.economy.client;

import dev.sakhno.regnum.ui.client.RegnumUi;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;

/** Engraved rules within the trade ledger. */
final class TradeFolio {
    static final int BRASS = RegnumUi.BRASS;
    static final int LIGHT_BRASS = 0xffd3bc89;

    private static final ResourceLocation ORNAMENTS =
            ResourceLocation.fromNamespaceAndPath("regnum-nations", "textures/gui/atlas/ornaments.png");

    private TradeFolio() {}

    static void rule(GuiGraphics graphics, int left, int right, int y, int accent) {
        graphics.fill(left, y, right, y + 1, accent);
        graphics.fill(left, y + 1, right, y + 2, RegnumUi.RECESS);
    }

    static void headerRule(GuiGraphics graphics, int left, int right, int y) {
        rule(graphics, left, right, y, 0xff77715a);
        ornament(graphics, (left + right) / 2 - 16, y - 4, 32, 16, 32, 8);
    }

    private static void ornament(GuiGraphics graphics, int x, int y, int u, int v, int width, int height) {
        graphics.blit(ORNAMENTS, x, y, (float) u, (float) v, width, height, 256, 128);
    }
}
