package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import net.minecraft.client.Minecraft;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** B-296 L3: pure gate truth table (16 patterns), null-safety, and the default-OFF probe. */
class FuguHudGateTest {

    @BeforeEach
    void disableProbe() {
        FuguHudGate.setProbeEnabledForTest(false);
        FuguHudGate.resetProbesForTest();
    }

    @AfterEach
    void restoreProbeOff() {
        FuguHudGate.setProbeEnabledForTest(false);
        FuguHudGate.resetProbesForTest();
    }

    @Test
    void pureGateTruthTableAllSixteenPatterns() {
        for (int bits = 0; bits < 16; bits++) {
            boolean screenOpen = (bits & 1) != 0;
            boolean hudHidden = (bits & 2) != 0;
            boolean cutinHiding = (bits & 4) != 0;
            boolean externalSuppressed = (bits & 8) != 0;
            boolean expected = bits == 0;
            assertEquals(
                    expected,
                    FuguHudGate.allowLiveHud(screenOpen, hudHidden, cutinHiding, externalSuppressed),
                    "bits=" + bits);
        }
    }

    @Test
    void nullClientWrapperFailsClosed() {
        assertFalse(FuguHudGate.allowLiveHud((Minecraft) null, false, false));
        assertFalse(FuguHudGate.allowLiveHud((Minecraft) null, true, true));
        assertFalse(FuguHudGate.studioAllowLiveHud((Minecraft) null));
        assertFalse(FuguHudGate.studioAllowLiveHud(FuguHudGate.ID_COMBAT_STUDIO, null));
    }

    @Test
    void probeIsOffByDefaultAndCountsNothing() {
        assertFalse(FuguHudGate.isProbeEnabledForTest());
        assertTrue(FuguHudGate.allowLiveHud(FuguHudGate.ID_MONEY, false, false, false, false));
        assertFalse(FuguHudGate.allowLiveHud(FuguHudGate.ID_MONEY, true, false, false, false));
        assertEquals(0L, FuguHudGate.allowedCountForTest(FuguHudGate.ID_MONEY));
        assertEquals(0L, FuguHudGate.blockedCountForTest(FuguHudGate.ID_MONEY));
        assertTrue(FuguHudGate.snapshotProbesForTest().isEmpty());
    }

    @Test
    void probeCountsPerHudIdOnlyAtProbeAwareEntrance() {
        FuguHudGate.setProbeEnabledForTest(true);
        FuguHudGate.resetProbesForTest();

        // Non-probe pure overload must not count (single choke point = ID overload).
        assertTrue(FuguHudGate.allowLiveHud(false, false, false, false));

        assertTrue(FuguHudGate.allowLiveHud(FuguHudGate.ID_MONEY, false, false, false, false));
        assertTrue(FuguHudGate.allowLiveHud(FuguHudGate.ID_MONEY, false, false, false, false));
        assertFalse(FuguHudGate.allowLiveHud(FuguHudGate.ID_MONEY, false, true, false, false));
        assertFalse(FuguHudGate.allowLiveHud(FuguHudGate.ID_RAID, true, false, false, true));
        assertTrue(FuguHudGate.allowLiveHud(FuguHudGate.ID_RAID, false, false, false, false));

        assertEquals(2L, FuguHudGate.allowedCountForTest(FuguHudGate.ID_MONEY));
        assertEquals(1L, FuguHudGate.blockedCountForTest(FuguHudGate.ID_MONEY));
        assertEquals(1L, FuguHudGate.allowedCountForTest(FuguHudGate.ID_RAID));
        assertEquals(1L, FuguHudGate.blockedCountForTest(FuguHudGate.ID_RAID));
        assertEquals(0L, FuguHudGate.allowedCountForTest(FuguHudGate.ID_COMBAT));

        Map<String, FuguHudGate.ProbeCounts> snapshot = FuguHudGate.snapshotProbesForTest();
        assertEquals(new FuguHudGate.ProbeCounts(2L, 1L), snapshot.get(FuguHudGate.ID_MONEY));
        assertEquals(new FuguHudGate.ProbeCounts(1L, 1L), snapshot.get(FuguHudGate.ID_RAID));
        assertThrows(
                UnsupportedOperationException.class,
                () -> snapshot.put("x", new FuguHudGate.ProbeCounts(0L, 0L)));

        FuguHudGate.resetProbesForTest();
        assertEquals(0L, FuguHudGate.allowedCountForTest(FuguHudGate.ID_MONEY));
        assertTrue(FuguHudGate.snapshotProbesForTest().isEmpty());
    }

    @Test
    void studioProbeNullClientCountsBlocked() {
        FuguHudGate.setProbeEnabledForTest(true);
        FuguHudGate.resetProbesForTest();
        assertFalse(FuguHudGate.studioAllowLiveHud(FuguHudGate.ID_COMBAT_STUDIO, null));
        assertEquals(1L, FuguHudGate.blockedCountForTest(FuguHudGate.ID_COMBAT_STUDIO));
        assertEquals(0L, FuguHudGate.allowedCountForTest(FuguHudGate.ID_COMBAT_STUDIO));
    }
}
