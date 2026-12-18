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
 * B-245b Slice 3: bamboo 40-per-minute sliding window and per-entity
 * 30-second milk cooldown, driven by a controllable fake clock.
 */
class LifeHarvestGuardTest {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID COW_A = UUID.fromString("00000000-0000-4000-8000-00000000000a");
    private static final UUID COW_B = UUID.fromString("00000000-0000-4000-8000-00000000000b");

    private final AtomicLong now = new AtomicLong(1_000_000L);
    private LifeHarvestGuard guard;

    @BeforeEach
    void setUp() {
        guard = new LifeHarvestGuard(now::get);
    }

    @Test
    void bambooAllowsFortyAndRejectsTheFortyFirstWithoutRecordingIt() {
        for (int i = 1; i <= 40; i++) {
            assertTrue(guard.tryConsumeBamboo(PLAYER), "bamboo #" + i);
        }
        assertFalse(guard.tryConsumeBamboo(PLAYER), "41st bamboo in the window");
        // Failed attempts record nothing: still full just before the window slides,
        // and free again once the successes age out (exactly one window later).
        now.addAndGet(59_999L);
        assertFalse(guard.tryConsumeBamboo(PLAYER));
        now.addAndGet(1L);
        assertTrue(guard.tryConsumeBamboo(PLAYER));
    }

    @Test
    void bambooWindowSlidesPerSuccessNotPerPlayerBlock() {
        for (int i = 0; i < 39; i++) {
            assertTrue(guard.tryConsumeBamboo(PLAYER));
        }
        now.addAndGet(30_000L);
        assertTrue(guard.tryConsumeBamboo(PLAYER), "40th success at +30s");
        assertFalse(guard.tryConsumeBamboo(PLAYER), "window full at +30s");
        // At +60s the first 39 expire; only the +30s success remains in-window.
        now.addAndGet(30_000L);
        for (int i = 1; i <= 39; i++) {
            assertTrue(guard.tryConsumeBamboo(PLAYER), "refill #" + i);
        }
        assertFalse(guard.tryConsumeBamboo(PLAYER), "refilled window is full again");
    }

    @Test
    void bambooWindowsArePerPlayer() {
        for (int i = 0; i < 40; i++) {
            assertTrue(guard.tryConsumeBamboo(PLAYER));
        }
        assertFalse(guard.tryConsumeBamboo(PLAYER));
        assertTrue(guard.tryConsumeBamboo(OTHER), "other player has an independent window");
    }

    @Test
    void milkCooldownIsThirtySecondsPerPlayerAndEntity() {
        assertTrue(guard.tryMilk(PLAYER, COW_A));
        assertFalse(guard.tryMilk(PLAYER, COW_A), "immediate re-milk is on cooldown");
        assertTrue(guard.tryMilk(PLAYER, COW_B), "different entity is independent");
        assertTrue(guard.tryMilk(OTHER, COW_A), "different player is independent");
        now.addAndGet(29_999L);
        assertFalse(guard.tryMilk(PLAYER, COW_A), "still cooling down at +29.999s");
        now.addAndGet(1L);
        assertTrue(guard.tryMilk(PLAYER, COW_A), "cooldown expires at +30s");
        assertFalse(guard.tryMilk(PLAYER, COW_A), "the new success restarts the cooldown");
    }

    @Test
    void clearResetsOnlyThatPlayerAndClearAllResetsEveryone() {
        for (int i = 0; i < 40; i++) {
            assertTrue(guard.tryConsumeBamboo(PLAYER));
        }
        assertTrue(guard.tryMilk(PLAYER, COW_A));
        assertTrue(guard.tryConsumeBamboo(OTHER));

        guard.clear(PLAYER);
        assertTrue(guard.tryConsumeBamboo(PLAYER), "cleared bamboo window");
        assertTrue(guard.tryMilk(PLAYER, COW_A), "cleared milk cooldown");

        for (int i = 0; i < 40; i++) {
            guard.tryConsumeBamboo(OTHER);
        }
        assertFalse(guard.tryConsumeBamboo(OTHER), "other player filled up independently");
        guard.clearAll();
        assertTrue(guard.tryConsumeBamboo(OTHER), "clearAll drops every player");
    }

    @Test
    void nullInputsFailClosedAndNullClockIsRejected() {
        assertFalse(guard.tryConsumeBamboo(null));
        assertFalse(guard.tryMilk(null, COW_A));
        assertFalse(guard.tryMilk(PLAYER, null));
        assertFalse(guard.tryMilk(null, null));
        guard.clear(null);
        guard.clearAll();
        assertTrue(guard.tryConsumeBamboo(PLAYER), "guard still works after null calls");
        assertThrows(NullPointerException.class, () -> new LifeHarvestGuard(null));
        assertEquals(60_000L, LifeHarvestGuard.BAMBOO_WINDOW_MS);
        assertEquals(40, LifeHarvestGuard.BAMBOO_MAX_PER_WINDOW);
        assertEquals(30_000L, LifeHarvestGuard.MILK_COOLDOWN_MS);
    }
}
