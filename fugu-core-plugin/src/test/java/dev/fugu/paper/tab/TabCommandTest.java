package dev.fugu.paper.tab;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * {@code /fugu tab trade} concealment decision. The command reply itself needs a live Bukkit
 * server (no MockBukkit in this module), so this pins the pure predicate that {@code
 * TabCommand.trade} applies before dispatching {@code /trade}: hidden from an unprivileged,
 * non-self viewer means "answer OFFLINE and never dispatch", identical to a genuinely offline
 * target. Live vanish and a missing snapshot row both fail closed.
 */
class TabCommandTest {
    private static final UUID VIEWER = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
    private static final UUID TARGET = UUID.fromString("00000000-0000-4000-8000-0000000000bb");

    private static TabSnapshot.Row row(UUID id, boolean concealed) {
        long now = System.currentTimeMillis();
        return new TabSnapshot.Row(
                id,
                "P",
                concealed,
                concealed
                        ? TabFieldValue.hidden(TabFieldKind.COORDINATES, now)
                        : TabFieldValue.visibleText(TabFieldKind.COORDINATES, "world 0 64 0", now),
                concealed ? null : "world");
    }

    private static boolean hidden(TabSnapshot.Row row, boolean liveVanished, boolean canSee) {
        return TabCommand.isConcealedFromViewer(row, liveVanished, VIEWER, TARGET, canSee);
    }

    @Test
    void concealedRowIsHiddenFromUnprivilegedViewerExceptSelfAndPrivilege() {
        assertTrue(hidden(row(TARGET, true), false, false));
        assertFalse(hidden(row(TARGET, true), false, true));
        assertFalse(hidden(row(TARGET, false), false, false));
        // Self-view is never hidden by this rule (the guard answers SELF instead).
        assertFalse(
                TabCommand.isConcealedFromViewer(row(VIEWER, true), false, VIEWER, VIEWER, false));
        assertFalse(TabCommand.isConcealedFromViewer(null, true, VIEWER, VIEWER, false));
    }

    @Test
    void liveVanishHidesEvenWhenTheSnapshotRowStillLooksVisible() {
        assertTrue(hidden(row(TARGET, false), true, false));
        assertFalse(hidden(row(TARGET, false), true, true));
    }

    @Test
    void missingSnapshotRowFailsClosedForUnprivilegedViewer() {
        assertTrue(hidden(null, false, false));
        assertFalse(hidden(null, false, true));
    }
}
