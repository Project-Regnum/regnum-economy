package dev.regnum.economy.client;

import dev.regnum.economy.money.Denomination;
import dev.sakhno.regnum.ui.client.UiFormats;
import net.minecraft.network.chat.Component;

/** Economy owns the ratios. Regnum UI renders the ledger amounts. */
final class CoinText {
    private CoinText() { }

    static Component compact(long copper) {
        if (copper < 0) return Component.literal("—");
        return UiFormats.coins(count(copper, Denomination.GOLD), count(copper, Denomination.SILVER),
                count(copper, Denomination.COPPER));
    }

    static Component exact(long copper) {
        return copper < 0 ? Component.literal("—") : UiFormats.copper(copper);
    }

    static long count(long copper, Denomination coin) {
        return switch (coin) {
            case GOLD -> copper / coin.copperValue();
            case SILVER -> copper % Denomination.GOLD.copperValue() / coin.copperValue();
            case COPPER -> copper % Denomination.SILVER.copperValue();
        };
    }
}
