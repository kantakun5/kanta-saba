package dev.fugu.qol.feature.creeper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CreeperRestorePlannerTest {

    private static ChunkSealTracker.CellKey cell(UUID w, int x, int y, int z) {
        return new ChunkSealTracker.CellKey(w, x, y, z);
    }

    private static CreeperRestorePlanner.Candidate cand(UUID w, int x, int y, int z, String data) {
        return new CreeperRestorePlanner.Candidate(cell(w, x, y, z), data, true, true);
    }

    @Test
    void caps128And1024() {
        UUID w = UUID.randomUUID();
        List<CreeperRestorePlanner.Candidate> many = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            many.add(cand(w, i % 16, 64, i / 16, "minecraft:stone"));
        }
        assertEquals(128, CreeperRestorePlanner.capCaptured(many, 0, 128, 1024).size());
        assertEquals(24, CreeperRestorePlanner.capCaptured(many, 1000, 128, 1024).size());
        assertEquals(0, CreeperRestorePlanner.capCaptured(many, 1024, 128, 1024).size());
        assertTrue(CreeperRestorePlanner.capCaptured(null, 0, 128, 1024).isEmpty());
    }

    @Test
    void eligibilityRequiresNatural24AndExposureOrBand() {
        UUID w = UUID.randomUUID();
        assertTrue(CreeperRestorePlanner.isEligible(cand(w, 0, 64, 0, "minecraft:grass_block")));
        var sand = new CreeperRestorePlanner.Candidate(cell(w, 0, 64, 0), "minecraft:sand", true, true);
        assertFalse(CreeperRestorePlanner.isEligible(sand));
        var buried = new CreeperRestorePlanner.Candidate(cell(w, 0, 10, 0), "minecraft:stone", false, false);
        assertFalse(CreeperRestorePlanner.isEligible(buried));
        var bandOnly = new CreeperRestorePlanner.Candidate(cell(w, 0, 60, 0), "minecraft:stone", false, true);
        assertTrue(CreeperRestorePlanner.isEligible(bandOnly));
    }

    @Test
    void restoreOrderYAscending() {
        UUID w = UUID.randomUUID();
        var ordered =
                CreeperRestorePlanner.restoreOrderYAscending(
                        Set.of(cell(w, 5, 70, 0), cell(w, 1, 60, 9), cell(w, 2, 60, 1)));
        assertEquals(60, ordered.get(0).y());
        assertEquals(1, ordered.get(0).x(), "x order within same y/chunk");
        assertEquals(2, ordered.get(1).x());
        assertEquals(70, ordered.get(2).y());
    }

    @Test
    void pass1NeighborRules() {
        UUID w = UUID.randomUUID();
        var capNeighbor = cell(w, 1, 64, 0);
        var vanNeighbor = cell(w, -1, 64, 0);
        var plainNeighbor = cell(w, 0, 65, 0);
        var capturedOrigins = Map.of(cell(w, 0, 64, 0), "minecraft:stone", capNeighbor, "minecraft:dirt");
        var sealed = Map.of(vanNeighbor, "minecraft:grass_block", plainNeighbor, "minecraft:stone");
        var van = Set.of(vanNeighbor);
        // cap neighbor still at origin
        assertEquals(
                CreeperRestorePlanner.AdjacencyVerdict.OK,
                CreeperRestorePlanner.checkNeighborPass1(capNeighbor, "minecraft:dirt", sealed, capturedOrigins, van));
        // cap neighbor changed
        assertEquals(
                CreeperRestorePlanner.AdjacencyVerdict.FAIL,
                CreeperRestorePlanner.checkNeighborPass1(capNeighbor, "minecraft:air", sealed, capturedOrigins, van));
        // van neighbor at sealed value or AIR
        assertEquals(
                CreeperRestorePlanner.AdjacencyVerdict.OK,
                CreeperRestorePlanner.checkNeighborPass1(vanNeighbor, "minecraft:grass_block", sealed, capturedOrigins, van));
        assertEquals(
                CreeperRestorePlanner.AdjacencyVerdict.OK,
                CreeperRestorePlanner.checkNeighborPass1(vanNeighbor, "minecraft:air", sealed, capturedOrigins, van));
        assertEquals(
                CreeperRestorePlanner.AdjacencyVerdict.FAIL,
                CreeperRestorePlanner.checkNeighborPass1(vanNeighbor, "minecraft:stone", sealed, capturedOrigins, van));
        // plain neighbor must equal sealed
        assertEquals(
                CreeperRestorePlanner.AdjacencyVerdict.OK,
                CreeperRestorePlanner.checkNeighborPass1(plainNeighbor, "minecraft:stone", sealed, capturedOrigins, van));
        assertEquals(
                CreeperRestorePlanner.AdjacencyVerdict.FAIL,
                CreeperRestorePlanner.checkNeighborPass1(plainNeighbor, "minecraft:dirt", sealed, capturedOrigins, van));
        // missing sealed entry fails closed
        assertEquals(
                CreeperRestorePlanner.AdjacencyVerdict.FAIL,
                CreeperRestorePlanner.checkNeighborPass1(cell(w, 7, 64, 7), "minecraft:stone", sealed, capturedOrigins, van));
    }

    @Test
    void restoreNeighborTaintIsolation() {
        UUID w = UUID.randomUUID();
        var tracker = new ChunkSealTracker(1);
        var capNeighbor = cell(w, 1, 64, 0);
        var capturedOrigins = Map.of(capNeighbor, "minecraft:dirt");
        // clean memory: AIR neighbor ok, origin neighbor ok
        tracker.initCell(capNeighbor);
        assertEquals(
                CreeperRestorePlanner.AdjacencyVerdict.OK,
                CreeperRestorePlanner.checkNeighborRestore(capNeighbor, "minecraft:air", Map.of(), capturedOrigins, Set.of(), tracker));
        assertEquals(
                CreeperRestorePlanner.AdjacencyVerdict.OK,
                CreeperRestorePlanner.checkNeighborRestore(capNeighbor, "minecraft:dirt", Map.of(), capturedOrigins, Set.of(), tracker));
        // tainted neighbor fails closed even at the origin value
        tracker.externalMutation(capNeighbor);
        assertEquals(
                CreeperRestorePlanner.AdjacencyVerdict.FAIL,
                CreeperRestorePlanner.checkNeighborRestore(capNeighbor, "minecraft:dirt", Map.of(), capturedOrigins, Set.of(), tracker));
    }

    @Test
    void conflictBudgetAndScanDeadline() {
        assertFalse(CreeperRestorePlanner.conflictRetryExhausted(4));
        assertTrue(CreeperRestorePlanner.conflictRetryExhausted(5));
        assertFalse(CreeperRestorePlanner.scanDeadlineExceeded(0, 25_000_000L));
        assertTrue(CreeperRestorePlanner.scanDeadlineExceeded(0, 25_000_001L));
    }
}
