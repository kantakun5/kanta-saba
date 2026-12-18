package dev.fugu.life.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * B-245b Slice 3: architect anti-farm windows — same-material self-break
 * cancellation (60 s), same-coordinate history (15 min, refreshed by every
 * attempt) and the 35-per-minute rewarded-placement cap.
 */
class LifeArchitectGuardTest {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final String WORLD = "world";
    private static final String MAT = "OAK_PLANKS";

    private final AtomicLong now = new AtomicLong(10_000_000L);
    private LifeArchitectGuard guard;

    @BeforeEach
    void setUp() {
        guard = new LifeArchitectGuard(now::get);
    }

    private boolean place(UUID player, String world, int x) {
        return guard.allowPlacement(player, world, x, 64, 0, MAT);
    }

    @Test
    void sameCoordinateIsDeniedForFifteenMinutesAndAttemptsRefreshIt() {
        assertTrue(place(PLAYER, WORLD, 1));
        assertFalse(place(PLAYER, WORLD, 1), "immediate re-placement at the same coordinate");
        assertTrue(place(PLAYER, WORLD, 2), "a different coordinate is allowed");
        assertTrue(place(OTHER, WORLD, 1), "coordinates are per-player");
        assertTrue(place(PLAYER, "world_nether", 1), "coordinates are per-world");

        // The denied attempt above refreshed coordinate 1's history.
        now.addAndGet(800_000L);
        assertFalse(place(PLAYER, WORLD, 1), "still inside the refreshed 15-minute window");
        now.addAndGet(800_000L);
        assertFalse(place(PLAYER, WORLD, 1),
                "more than 15 minutes after the first placement but inside the refreshed window");
        now.addAndGet(900_000L);
        assertTrue(place(PLAYER, WORLD, 1), "window expires 15 minutes after the last attempt");
    }

    @Test
    void coordinateWindowExpiresExactlyAfterFifteenMinutes() {
        assertTrue(place(PLAYER, WORLD, 7));
        now.addAndGet(899_999L);
        assertFalse(place(PLAYER, WORLD, 7));
        // That denial refreshed the coordinate, so expiry is measured from it.
        now.addAndGet(900_000L);
        assertTrue(place(PLAYER, WORLD, 7));
    }

    @Test
    void recentSelfBreakOfSameMaterialCancelsPlacementForSixtySeconds() {
        guard.recordBreak(PLAYER, WORLD, MAT);
        assertFalse(place(PLAYER, WORLD, 10), "same material broken within the last minute");
        assertTrue(guard.allowPlacement(PLAYER, WORLD, 11, 64, 0, "STONE_BRICKS"),
                "a different material is not cancelled");
        assertTrue(place(OTHER, WORLD, 10), "breaks are per-player");
        assertTrue(place(PLAYER, "world_nether", 10), "breaks are per-world");

        now.addAndGet(59_999L);
        assertFalse(place(PLAYER, WORLD, 12), "break still inside the 60-second window");
        now.addAndGet(1L);
        assertTrue(place(PLAYER, WORLD, 13), "break window expires at +60s");
    }

    @Test
    void breakDenialStillRefreshesCoordinateHistory() {
        guard.recordBreak(PLAYER, WORLD, MAT);
        assertFalse(place(PLAYER, WORLD, 20));
        now.addAndGet(60_000L);
        assertFalse(place(PLAYER, WORLD, 20),
                "the 60-second break denial at t0 still blocks the coordinate for 15 minutes");
        assertTrue(place(PLAYER, WORLD, 21), "other coordinates are free once the break ages out");
    }

    @Test
    void breakMaterialIsNormalised() {
        guard.recordBreak(PLAYER, WORLD, " oak_planks ");
        assertFalse(guard.allowPlacement(PLAYER, WORLD, 30, 64, 0, "OAK_PLANKS"));
        guard.recordBreak(PLAYER, WORLD, "stone_bricks");
        assertFalse(guard.allowPlacement(PLAYER, WORLD, 31, 64, 0, "STONE_BRICKS"));
    }

    @Test
    void thirtyFiveRewardedPlacementsPerMinuteCap() {
        for (int i = 0; i < 35; i++) {
            assertTrue(place(PLAYER, WORLD, 100 + i), "rewarded placement #" + (i + 1));
        }
        assertFalse(place(PLAYER, WORLD, 200), "36th rewarded placement inside the minute");
        assertTrue(place(OTHER, WORLD, 200), "the cap is per-player");
        now.addAndGet(59_999L);
        assertFalse(place(PLAYER, WORLD, 201), "still capped just before the window slides");
        now.addAndGet(1L);
        assertFalse(place(PLAYER, WORLD, 200),
                "the capped attempt refreshed this coordinate for 15 minutes");
        assertFalse(place(PLAYER, WORLD, 201),
                "the +59.999s capped attempt also refreshed its coordinate");
        assertTrue(place(PLAYER, WORLD, 202), "rewarded window expires at +60s");
    }

    @Test
    void clearResetsPlayerStateAndClearAllResetsEveryone() {
        assertTrue(place(PLAYER, WORLD, 1));
        guard.recordBreak(PLAYER, WORLD, MAT);
        guard.clear(PLAYER);
        assertTrue(place(PLAYER, WORLD, 1), "clear drops coordinate and break history");
        assertTrue(place(PLAYER, WORLD, 2), "clear also drops the break cancellation");

        for (int i = 0; i < 40; i++) {
            place(OTHER, WORLD, 300 + i);
        }
        assertFalse(place(OTHER, WORLD, 400), "other player is capped");
        guard.clearAll();
        assertTrue(place(OTHER, WORLD, 400), "clearAll drops every player's cap");
    }

    @Test
    void nullInputsFailClosedAndConstantsMatchTheFrozenWindows() {
        assertFalse(guard.allowPlacement(null, WORLD, 1, 64, 0, MAT));
        assertFalse(guard.allowPlacement(PLAYER, null, 1, 64, 0, MAT));
        assertFalse(guard.allowPlacement(PLAYER, WORLD, 1, 64, 0, null));
        assertFalse(guard.allowPlacement(PLAYER, WORLD, 1, 64, 0, "  "));
        guard.recordBreak(null, WORLD, MAT);
        guard.recordBreak(PLAYER, null, MAT);
        guard.recordBreak(PLAYER, WORLD, null);
        guard.clear(null);
        assertTrue(place(PLAYER, WORLD, 1), "guard still works after null calls");
        assertThrows(NullPointerException.class, () -> new LifeArchitectGuard(null));
        assertEquals(60_000L, LifeArchitectGuard.BREAK_WINDOW_MS);
        assertEquals(900_000L, LifeArchitectGuard.COORD_WINDOW_MS);
        assertEquals(60_000L, LifeArchitectGuard.REWARD_WINDOW_MS);
        assertEquals(35, LifeArchitectGuard.MAX_REWARDED_PER_WINDOW);
    }
}
