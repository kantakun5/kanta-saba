package dev.fugu.paper.companion;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class CompanionHudDetectTest {
    @Test
    void actionBarOnlyWhenCompanionIsUnknown() {
        assertFalse(CompanionHudPublisher.hasCompanionHud(false, List.of()));
        assertFalse(CompanionHudPublisher.hasCompanionHud(false, List.of("minecraft:brand")));
        assertTrue(CompanionHudPublisher.hasCompanionHud(true, List.of()));
        assertTrue(CompanionHudPublisher.hasCompanionHud(false, List.of("fugu:notice_s2c")));
        assertTrue(CompanionHudPublisher.hasCompanionHud(false, List.of("FUGU:STATE_S2C")));
    }
}
