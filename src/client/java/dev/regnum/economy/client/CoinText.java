package dev.regnum.economy.client;

import dev.regnum.economy.money.Denomination;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/** Short coin amounts for tight layouts, such as "1g 23s 45c". Tooltips should still show exact copper. */
final class CoinText {
    private static final String KEY = "screen.regnum-economy.coins.";

    private CoinText() { }

    static Component compact(long copper) {
        if (copper < 0) return Component.literal("—");
        long gold = copper / Denomination.GOLD.copperValue();
        long silver = copper % Denomination.GOLD.copperValue() / Denomination.SILVER.copperValue();
        long rest = copper % Denomination.SILVER.copperValue();
        MutableComponent text = Component.empty();
        append(text, "gold", gold);
        append(text, "silver", silver);
        if (rest > 0 || text.getSiblings().isEmpty()) append(text, "copper", rest);
        return text;
    }

    static Component exact(long copper) {
        return Component.translatable(KEY + "exact", Long.toString(copper));
    }

    private static void append(MutableComponent text, String unit, long amount) {
        if (amount == 0 && !unit.equals("copper")) return;
        if (!text.getSiblings().isEmpty()) text.append(" ");
        text.append(Component.translatable(KEY + unit, Long.toString(amount)));
    }
}
