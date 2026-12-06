package dev.fugu.companion.client.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.fishing.FishingSnapshot.TourneyState;
import java.util.List;
import org.junit.jupiter.api.Test;

class FishingClientStateTest {

    @Test
    void singletonAndStateTransitionsUpdateRevisionAndTimestampCleanly() {
        assertSame(FishingClientState.get(), FishingClientState.get());

        FishingClientState state = new FishingClientState();
        assertFalse(state.hasSnapshot());
        assertEquals(0L, state.revision());
        assertEquals(0L, state.lastUpdatedMs());
        assertEquals(FishingSnapshot.empty(), state.snapshot());

        FishingSnapshot snap1 =
                new FishingSnapshot(
                        true,
                        1L,
                        FishingSnapshot.TAB_DEX,
                        "funa",
                        FishingSnapshot.FILTER_ALL,
                        "フナを釣った！",
                        FishingSnapshot.TONE_OK,
                        1_200L,
                        60L,
                        25_000L,
                        1,
                        35,
                        1,
                        true,
                        false,
                        "",
                        "エビ餌",
                        5,
                        false,
                        0,
                        6,
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        TourneyState.EMPTY,
                        List.of());
        byte[] wire1 = FishingProtocolCodec.encodeSnapshotS2C(snap1);

        FishingSnapshot decoded1 = state.onSnapshotBytes(wire1, 1_700_000_000_000L);
        assertEquals(snap1, decoded1);
        assertEquals(snap1, state.snapshot());
        assertTrue(state.hasSnapshot());
        assertEquals(1L, state.revision());
        assertEquals(1_700_000_000_000L, state.lastUpdatedMs());

        // Invalid payload must throw without overwriting valid state
        assertThrows(
                IllegalArgumentException.class, () -> state.onSnapshotBytes(new byte[] {1, 2, 3}));
        assertEquals(snap1, state.snapshot());
        assertEquals(1L, state.revision());

        // Default timestamp overload updates lastUpdatedMs > 0
        FishingSnapshot snap2 = FishingSnapshot.empty();
        state.onSnapshotBytes(FishingProtocolCodec.encodeSnapshotS2C(snap2));
        assertEquals(2L, state.revision());
        assertTrue(state.lastUpdatedMs() > 0L);

        state.clear();
        assertFalse(state.hasSnapshot());
        assertEquals(0L, state.revision());
        assertEquals(0L, state.lastUpdatedMs());
        assertEquals(FishingSnapshot.empty(), state.snapshot());
    }
}
