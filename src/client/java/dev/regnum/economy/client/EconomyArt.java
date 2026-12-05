package dev.regnum.economy.client;

import dev.regnum.economy.RegnumEconomy;
import dev.sakhno.regnum.ui.client.RoyalGraphics;
import dev.sakhno.regnum.ui.client.RoyalGraphics.Icon;
import dev.sakhno.regnum.ui.client.RoyalGraphics.Scene;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

final class EconomyArt {
    static final Scene MARKET = scene("market"), LEDGER = scene("ledger"), TREASURY = scene("treasury");

    private EconomyArt() { }

    private static Scene scene(String key) {
        return new Scene(RegnumEconomy.id("textures/gui/folio/" + key + ".png"), 384, 128);
    }

    static void folio(GuiGraphics g, Font font, Component title, int x, int y, int width, int height, Icon icon, Scene scene) {
        RoyalGraphics.surface(g, x, y, width, height, scene);
        RoyalGraphics.icon(g, icon, x + 12, y + 8, 18);
        RoyalGraphics.heading(g, font, title, x + 34, y + 10, width - 80, 1.15f);
    }

}
