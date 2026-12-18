package dev.fugu.companion.client.life;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.life.LifeVfxPreviewState.CellBounds;
import dev.fugu.companion.client.life.LifeVfxPreviewState.SonarPointView;
import dev.fugu.companion.client.life.LifeVfxPreviewState.SonarTier;
import dev.fugu.companion.client.life.LifeVfxPreviewState.VfxKind;
import dev.fugu.companion.client.life.LifeVfxPreviewState.WandCellStatus;
import dev.fugu.companion.client.life.LifeVfxPreviewState.WandCellView;
import dev.fugu.companion.client.life.LifeVfxPreviewState.WandMode;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LifeVfxPreviewStateTest {
    @Test
    void sonarVisibleUntilTtlBoundaryThenExpires() {
        LifeVfxPreviewState state = new LifeVfxPreviewState();
        state.setSonarPoints(
                List.of(SonarPointView.of(10, 64, -5, 2), SonarPointView.of(12, 64, -5, 0)),
                5_000,
                1_000L);
        assertTrue(state.visible(1_000L));
        assertTrue(state.sonarVisible(5_999L));
        assertEquals(1L, state.remainingMs(VfxKind.SONAR, 5_999L));
        assertFalse(state.sonarVisible(6_000L), "expired at received + ttl");
        assertTrue(state.sonarPoints().isEmpty());
        assertFalse(state.visible(6_000L));
    }

    @Test
    void wandVisibleWithModeAndIndependentExpiry() {
        LifeVfxPreviewState state = new LifeVfxPreviewState();
        state.setSonarPoints(List.of(SonarPointView.of(0, 0, 0, 1)), 15_000, 0L);
        state.setWandGhost(
                List.of(WandCellView.of(1, 2, 3, 0), WandCellView.of(2, 2, 3, 1)),
                WandMode.PLANE_3X3,
                2_000,
                0L);
        assertEquals(WandMode.PLANE_3X3, state.wandMode());
        assertTrue(state.visible(VfxKind.WAND_GHOST, 1_999L));
        assertFalse(state.wandVisible(2_000L), "wand expired");
        assertNull(state.wandMode());
        assertTrue(state.sonarVisible(2_000L), "sonar unaffected by wand expiry");
        assertFalse(state.checkTimeout(2_000L), "already expired; nothing new expires");
    }

    @Test
    void ttlAwareAccessorsReflectExpiryWhileRawAccessorsStayUnfiltered() {
        LifeVfxPreviewState state = new LifeVfxPreviewState();
        state.setSonarPoints(List.of(SonarPointView.of(10, 64, -5, 1)), 5_000, 1_000L);
        state.setWandGhost(
                List.of(WandCellView.of(1, 2, 3, 0)), WandMode.LINE, 2_000, 1_000L);

        // Before expiry the TTL-aware accessors return the held data. Query in time order:
        // a later checkTimeout would already expire the shorter-lived wand channel.
        assertEquals(1, state.wandCells(2_999L).size());
        assertEquals(WandMode.LINE, state.wandMode(2_999L));
        assertEquals(1, state.sonarPoints(5_999L).size());

        // The 5_999 query expired the wand channel (ttl 2_000 from 1_000), so even the raw
        // accessors now reflect its expiry; neither leaks the stale ghost.
        assertTrue(state.wandCells().isEmpty(), "wand cleared by the TTL-aware sonar query");
        assertNull(state.wandMode());

        // TTL-aware sonar access at/after the boundary expires and clears the raw view too.
        assertTrue(state.sonarPoints(6_000L).isEmpty(), "sonar expired at received + ttl");
        assertTrue(state.sonarPoints().isEmpty(), "raw accessor now reflects the expiry");
        assertEquals(-1L, state.sonarReceivedMonoMs(6_000L));

        // Independent wand expiry through the TTL-aware accessors on a fresh state.
        LifeVfxPreviewState fresh = new LifeVfxPreviewState();
        fresh.setWandGhost(List.of(WandCellView.of(0, 0, 0, 0)), WandMode.REPLACE, 2_000, 0L);
        assertEquals(WandMode.REPLACE, fresh.wandMode(1_999L));
        assertTrue(fresh.wandCells(2_000L).isEmpty(), "wand expired at received + ttl");
        assertNull(fresh.wandMode(2_000L));
    }

    @Test
    void clearByKindLeavesOtherChannelIntact() {
        LifeVfxPreviewState state = new LifeVfxPreviewState();
        state.setSonarPoints(List.of(SonarPointView.of(0, 0, 0, 0)), 10_000, 0L);
        state.setWandGhost(List.of(WandCellView.of(1, 1, 1, 0)), 0, 10_000, 0L);

        state.clear(VfxKind.SONAR);
        assertFalse(state.sonarVisible(100L));
        assertTrue(state.wandVisible(100L));

        state.clear(VfxKind.SONAR);
        assertTrue(state.wandVisible(100L), "repeated clear is a no-op");

        state.clear(VfxKind.ALL);
        assertFalse(state.visible(100L));
        assertNull(state.wandMode());
    }

    @Test
    void emptyPacketsAndZeroTtlClearChannel() {
        LifeVfxPreviewState state = new LifeVfxPreviewState();
        state.setSonarPoints(List.of(SonarPointView.of(0, 0, 0, 0)), 10_000, 0L);
        state.setSonarPoints(List.of(), 10_000, 100L);
        assertFalse(state.sonarVisible(100L), "empty packet is an explicit clear");

        state.setWandGhost(List.of(WandCellView.of(1, 1, 1, 0)), 0, 10_000, 0L);
        state.setWandGhost(List.of(WandCellView.of(2, 2, 2, 0)), 0, 0, 100L);
        assertFalse(state.wandVisible(100L), "non-positive TTL clears");
    }

    @Test
    void ttlIsClampedToWireRanges() {
        LifeVfxPreviewState state = new LifeVfxPreviewState();
        state.setSonarPoints(List.of(SonarPointView.of(0, 0, 0, 0)), 999_999, 0L);
        assertEquals(15_000L, state.remainingMs(VfxKind.SONAR, 0L));
        assertTrue(state.sonarVisible(14_999L));
        assertFalse(state.sonarVisible(15_000L));

        state.setWandGhost(List.of(WandCellView.of(0, 0, 0, 0)), 0, 999_999, 0L);
        assertEquals(5_000L, state.remainingMs(VfxKind.WAND_GHOST, 0L));
    }

    @Test
    void duplicatesDeduplicatedAndCountsCapped() {
        LifeVfxPreviewState state = new LifeVfxPreviewState();
        state.setSonarPoints(
                List.of(
                        SonarPointView.of(1, 64, 1, 3),
                        SonarPointView.of(1, 64, 1, 0),
                        SonarPointView.of(2, 64, 1, 1)),
                10_000,
                0L);
        assertEquals(2, state.sonarPoints().size(), "duplicate coordinate removed");
        assertEquals(SonarTier.ANCIENT, state.sonarPoints().get(0).tier(), "first occurrence kept");

        List<SonarPointView> many = new ArrayList<>();
        for (int i = 0; i < 80; i++) {
            many.add(SonarPointView.of(i, 64, 0, 0));
        }
        state.setSonarPoints(many, 10_000, 100L);
        assertEquals(LifeVfxPreviewState.MAX_SONAR_POINTS, state.sonarPoints().size());

        List<WandCellView> manyCells = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            manyCells.add(WandCellView.of(i, 64, 0, 0));
        }
        state.setWandGhost(manyCells, 2, 10_000, 100L);
        assertEquals(LifeVfxPreviewState.MAX_WAND_CELLS, state.wandCells().size());
        assertEquals(WandMode.REPLACE, state.wandMode());
    }

    @Test
    void cellCenterAndBoundsConversions() {
        SonarPointView p = SonarPointView.of(-3, 64, 10, 1);
        assertEquals(-2.5, p.centerX());
        assertEquals(64.5, p.centerY());
        assertEquals(10.5, p.centerZ());

        CellBounds bounds = p.bounds();
        assertEquals(-3.0, bounds.minX());
        assertEquals(-2.0, bounds.maxX());
        assertTrue(bounds.contains(p.centerX(), p.centerY(), p.centerZ()));
        assertTrue(bounds.contains(-3.0, 64.0, 10.0), "min edge inclusive");
        assertFalse(bounds.contains(-2.0, 64.5, 10.5), "max edge exclusive");
        assertFalse(bounds.contains(-3.5, 64.5, 10.5));

        double[] center = LifeVfxPreviewState.cellCenter(5, -1, 7);
        assertEquals(5.5, center[0]);
        assertEquals(-0.5, center[1]);
        assertEquals(7.5, center[2]);

        WandCellView cell = WandCellView.of(5, -1, 7, 2);
        assertEquals(5.5, cell.centerX());
        assertEquals(cell.bounds(), LifeVfxPreviewState.cellBounds(5, -1, 7));
    }

    @Test
    void tierStatusAndModeClassificationMatchesWireEnum() {
        assertEquals(SonarTier.COMMON, SonarTier.fromWire(0));
        assertEquals(SonarTier.RARE, SonarTier.fromWire(1));
        assertEquals(SonarTier.EPIC, SonarTier.fromWire(2));
        assertEquals(SonarTier.ANCIENT, SonarTier.fromWire(3));
        assertEquals(SonarTier.ANCIENT, SonarTier.fromWire(99), "clamped to highest tier");
        assertEquals(SonarTier.COMMON, SonarTier.fromWire(-4));

        assertEquals(WandCellStatus.OK, WandCellStatus.fromWire(0));
        assertEquals(WandCellStatus.DENIED_PROTECTION, WandCellStatus.fromWire(1));
        assertEquals(WandCellStatus.DENIED_MATERIAL, WandCellStatus.fromWire(2));
        assertEquals(WandCellStatus.DENIED_STOCK, WandCellStatus.fromWire(3));
        assertEquals(WandCellStatus.DENIED_UNSUPPORTED, WandCellStatus.fromWire(4));
        assertEquals(WandCellStatus.UNKNOWN, WandCellStatus.fromWire(77));

        assertEquals(WandMode.LINE, WandMode.fromWire(0));
        assertEquals(WandMode.PLANE_3X3, WandMode.fromWire(1));
        assertEquals(WandMode.REPLACE, WandMode.fromWire(2));

        assertEquals(VfxKind.ALL, VfxKind.fromWire(0));
        assertEquals(VfxKind.SONAR, VfxKind.fromWire(1));
        assertEquals(VfxKind.WAND_GHOST, VfxKind.fromWire(2));
        assertEquals(VfxKind.ALL, VfxKind.fromWire(9));
    }
}
