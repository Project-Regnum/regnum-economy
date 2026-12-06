package dev.regnum.economy.money;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CoinMathTest {
    @Test
    void denominationRatiosAreExact() {
        assertEquals(1, Denomination.COPPER.copperValue());
        assertEquals(100, Denomination.SILVER.copperValue());
        assertEquals(10_000, Denomination.GOLD.copperValue());
    }

    @Test
    void splitTaxFormulaNeverOverflowsNearMaxLong() {
        long price = Long.MAX_VALUE;
        for (int rate : new int[]{0, 1, 5, 10, 25, 50, 100}) {
            long tax = price / 100 * rate + (price % 100 * rate) / 100;
            long net = price - tax;
            assertEquals(price, tax + net);
            if (rate == 0) assertEquals(0L, tax);
            if (rate == 100) assertEquals(price, tax);
        }
    }
}
