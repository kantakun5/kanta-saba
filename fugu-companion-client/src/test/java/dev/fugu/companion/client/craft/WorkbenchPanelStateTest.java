package dev.fugu.companion.client.craft;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.craft.WorkbenchPanelSnapshot.RarityOdds;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class WorkbenchPanelStateTest {
    @Test
    void persistsCollapsePreferenceAndPreservesValidSnapshotOnBadBytes(@TempDir Path tempDir) {
        WorkbenchPanelState state = new WorkbenchPanelState();
        state.ensureLoaded(tempDir);
        assertFalse(state.isCollapsed());
        assertNull(state.snapshot());

        WorkbenchPanelSnapshot snap =
                new WorkbenchPanelSnapshot(
                        2,
                        5,
                        42,
                        20,
                        60,
                        18,
                        List.of(
                                new RarityOdds(546, 493),
                                new RarityOdds(261, 271),
                                new RarityOdds(119, 138),
                                new RarityOdds(52, 64),
                                new RarityOdds(22, 34)));
        assertTrue(state.onS2cBytes(WorkbenchProtocolCodec.encodeS2C(snap)));
        assertEquals(snap, state.snapshot());

        // Malformed bytes must fail cleanly without erasing the existing valid snapshot.
        assertFalse(state.onS2cBytes(new byte[] {'B', 'A', 'D', '!'}));
        assertEquals(snap, state.snapshot());

        // Toggle collapse persists to disk and survives reload + disconnect.
        assertTrue(state.toggleCollapsed());
        state.resetOnDisconnect();
        assertNull(state.snapshot());
        assertTrue(state.isCollapsed());

        WorkbenchPanelState reloaded = new WorkbenchPanelState();
        reloaded.ensureLoaded(tempDir);
        assertTrue(reloaded.isCollapsed());

        reloaded.setCollapsed(false);
        WorkbenchPanelState reloadedAgain = new WorkbenchPanelState();
        reloadedAgain.ensureLoaded(tempDir);
        assertFalse(reloadedAgain.isCollapsed());
        assertNotNull(tempDir.resolve("config").resolve("fugu-companion").resolve("workbench-panel.properties"));
    }
}
