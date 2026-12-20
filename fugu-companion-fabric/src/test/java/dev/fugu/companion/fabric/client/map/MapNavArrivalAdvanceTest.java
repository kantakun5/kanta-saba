package dev.fugu.companion.fabric.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.map.MapClientState;
import org.junit.jupiter.api.Test;

/**
 * B-296 L3: MapNav arrival episode identity and the blocked-toast decision. The cancel
 * send itself needs a live connection, so the once-only/toast contract is pinned at the
 * pure decision helpers plus the null-player tick path.
 */
class MapNavArrivalAdvanceTest {

    private static MapClientState.NavGuidance guidance(
            String kind, double x, double y, double z, boolean arrived) {
        return new MapClientState.NavGuidance(
                true, kind, "world", x, y, z, true, arrived ? 3.0 : 30.0, 0.0, arrived);
    }

    @Test
    void arrivalSignatureIsStablePerTargetAndSensitiveToChanges() {
        String a = MapNavHudOverlay.arrivalSignature(guidance("pin", 10.0, 64.0, -5.0, true));
        String b = MapNavHudOverlay.arrivalSignature(guidance("pin", 10.0, 64.0, -5.0, false));
        assertEquals(a, b, "same target episode keeps one signature (arrived flag excluded)");

        assertFalse(a.equals(MapNavHudOverlay.arrivalSignature(guidance("pin", 11.0, 64.0, -5.0, true))));
        assertFalse(a.equals(MapNavHudOverlay.arrivalSignature(guidance("death", 10.0, 64.0, -5.0, true))));
        assertFalse(a.equals(""));
    }

    @Test
    void arrivalToastTruthTable() {
        assertTrue(MapNavHudOverlay.shouldShowArrivalToast(true, true));
        assertFalse(MapNavHudOverlay.shouldShowArrivalToast(true, false));
        assertFalse(MapNavHudOverlay.shouldShowArrivalToast(false, true));
        assertFalse(MapNavHudOverlay.shouldShowArrivalToast(false, false));
    }

    @Test
    void tickAdvanceWithoutPlayerNeverToastsOrThrows() {
        MapClientState state = MapClientState.get();
        state.reset();
        MapNavHudOverlay.resetArrivalTracking();

        MapNavHudOverlay.advanceArrival(null, state, MapClientState.NavGuidance.inactive());
        MapNavHudOverlay.advanceArrival(null, state, guidance("pin", 10.0, 64.0, -5.0, true));
        MapNavHudOverlay.advanceArrival(null, state, guidance("pin", 10.0, 64.0, -5.0, true));

        assertTrue(state.toastMessage().isEmpty(), "no player/connection: no arrival toast");
    }
}
