package dev.regnum.economy.npc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class NpcPresetCharterTest {
    @Test
    void charterValidationEnforcesBounds() {
        var valid = new NpcPreset.Charter(15_000, 2);
        assertEquals(15_000L, valid.price());
        assertEquals(2, valid.limit());
        assertNull(NpcPreset.charterProblem(valid));

        var max = new NpcPreset.Charter(Long.MAX_VALUE, NpcPreset.CHARTER_LIMIT_CAP);
        assertEquals(NpcPreset.CHARTER_LIMIT_CAP, max.limit());
        assertNull(NpcPreset.charterProblem(max));

        assertNotNull(NpcPreset.charterProblem(null));
        assertNotNull(NpcPreset.charterProblem(new NpcPreset.Charter(0, 1)));
        assertNotNull(NpcPreset.charterProblem(new NpcPreset.Charter(-10, 1)));
        assertNotNull(NpcPreset.charterProblem(new NpcPreset.Charter(100, 0)));
        assertNotNull(NpcPreset.charterProblem(new NpcPreset.Charter(100, NpcPreset.CHARTER_LIMIT_CAP + 1)));
    }

    @Test
    void appearanceLookupMatchesKnownIdsAndRejectsUnknown() {
        for (NpcAppearance appearance : NpcAppearance.values()) {
            assertNotNull(appearance.id());
            assertEquals(appearance, NpcAppearance.find(appearance.id()));
        }
        assertNull(NpcAppearance.find("nonexistent"));
        assertNull(NpcAppearance.find(""));
    }
}
