package dev.fugu.life.placed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import dev.fugu.life.placed.LifePlacedBlockTracker.BrewLot;
import dev.fugu.life.placed.LifePlacedBlockTracker.BlockKey;
import dev.fugu.life.placed.LifePlacedBlockTracker.Bucket;
import dev.fugu.life.placed.LifePlacedBlockTracker.ChunkKey;
import dev.fugu.life.placed.LifePlacedBlockTracker.FurnaceLot;
import dev.fugu.life.placed.LifePlacedBlockTracker.Origin;
import dev.fugu.life.placed.LifePlacedBlockTracker.TrackResult;

class LifePlacedBlockTrackerTest {

    private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-000000000002");

    @Test
    void trackedPlacementIsPlayerPlacedAndUntrackedIsNatural() {
        LifePlacedBlockTracker tracker = LifePlacedBlockTracker.withDefaultFurnaceInputs();
        BlockKey placed = new BlockKey("world", 16, 64, 16);
        BlockKey natural = new BlockKey("world", 17, 64, 16);
        assertEquals(Origin.NATURAL, tracker.originOf(placed, Bucket.HIGH_VALUE));
        assertEquals(TrackResult.TRACKED, tracker.trackPlacement(placed, Bucket.HIGH_VALUE, OWNER));
        assertEquals(TrackResult.ALREADY_TRACKED, tracker.trackPlacement(placed, Bucket.HIGH_VALUE, OWNER));
        assertEquals(Origin.PLAYER_PLACED, tracker.originOf(placed, Bucket.HIGH_VALUE));
        assertEquals(Origin.NATURAL, tracker.originOf(natural, Bucket.HIGH_VALUE));
        assertTrue(tracker.removePlacement(placed));
        assertEquals(Origin.NATURAL, tracker.originOf(placed, Bucket.HIGH_VALUE));
        assertFalse(tracker.removePlacement(placed));
    }

    @Test
    void bucketsAreIndependentAndCappedAt2048() {
        LifePlacedBlockTracker tracker = LifePlacedBlockTracker.withDefaultFurnaceInputs();
        for (int i = 0; i < 2048; i++) {
            assertEquals(TrackResult.TRACKED,
                    tracker.trackPlacement(new BlockKey("w", i, 64, 0), Bucket.HIGH_VALUE, OWNER));
        }
        assertEquals(2048, tracker.trackedCount(Bucket.HIGH_VALUE));
        assertEquals(0, tracker.trackedCount(Bucket.GENERAL));
        // general bucket still has room
        assertEquals(TrackResult.TRACKED,
                tracker.trackPlacement(new BlockKey("w", 99999, 64, 0), Bucket.GENERAL, OWNER));
        assertEquals(1, tracker.trackedCount(Bucket.GENERAL));
    }

    @Test
    void overflowNeverEvictsAndMarksChunkPermanentlyUnknown() {
        LifePlacedBlockTracker tracker = LifePlacedBlockTracker.withDefaultFurnaceInputs();
        BlockKey first = new BlockKey("w", 0, 64, 0);
        tracker.trackPlacement(first, Bucket.HIGH_VALUE, OWNER);
        for (int i = 1; i < 2048; i++) {
            tracker.trackPlacement(new BlockKey("w", i, 64, 0), Bucket.HIGH_VALUE, OWNER);
        }
        BlockKey overflowBlock = new BlockKey("w", 5000, 64, 5000);
        assertEquals(TrackResult.ORIGIN_UNKNOWN_OVERFLOW,
                tracker.trackPlacement(overflowBlock, Bucket.HIGH_VALUE, OWNER));
        // no FIFO eviction: the very first entry is still tracked as placed
        assertEquals(2048, tracker.trackedCount(Bucket.HIGH_VALUE));
        assertEquals(Origin.PLAYER_PLACED, tracker.originOf(first, Bucket.HIGH_VALUE));
        // the overflow chunk (and only that bucket scope) is permanently unknown
        ChunkKey chunk = overflowBlock.chunkKey();
        assertTrue(tracker.isChunkOriginUnknown(chunk, Bucket.HIGH_VALUE));
        assertFalse(tracker.isChunkOriginUnknown(chunk, Bucket.GENERAL));
        assertEquals(Origin.ORIGIN_UNKNOWN, tracker.originOf(overflowBlock, Bucket.HIGH_VALUE));
        assertEquals(Origin.ORIGIN_UNKNOWN,
                tracker.originOf(new BlockKey("w", 5001, 64, 5000), Bucket.HIGH_VALUE));
        // further placements in the poisoned chunk scope stay unknown, still no eviction
        assertEquals(TrackResult.ORIGIN_UNKNOWN_OVERFLOW,
                tracker.trackPlacement(new BlockKey("w", 5002, 64, 5000), Bucket.HIGH_VALUE, OWNER));
        assertEquals(2048, tracker.trackedCount(Bucket.HIGH_VALUE));
        // other chunks remain natural/trusted
        assertEquals(Origin.NATURAL, tracker.originOf(new BlockKey("w", 6000, 64, 6000), Bucket.HIGH_VALUE));
    }

    @Test
    void explicitChunkUnknownIsPermanentInModel() {
        LifePlacedBlockTracker tracker = LifePlacedBlockTracker.withDefaultFurnaceInputs();
        ChunkKey chunk = new ChunkKey("w", 4, -2);
        tracker.markChunkOriginUnknown(chunk, Bucket.GENERAL);
        BlockKey inside = new BlockKey("w", 64, 64, -32);
        assertEquals(new ChunkKey("w", 4, -2), inside.chunkKey());
        assertEquals(Origin.ORIGIN_UNKNOWN, tracker.originOf(inside, Bucket.GENERAL));
        assertEquals(Origin.NATURAL, tracker.originOf(inside, Bucket.HIGH_VALUE));
        tracker.removePlacement(inside);
        assertEquals(Origin.ORIGIN_UNKNOWN, tracker.originOf(inside, Bucket.GENERAL));
    }

    @Test
    void furnaceLotClaimsOnlyOwnerActualProducedUpToInput() {
        LifePlacedBlockTracker tracker = LifePlacedBlockTracker.withDefaultFurnaceInputs();
        FurnaceLot lot = tracker.registerFurnaceInput(OWNER, "furnace-1", "raw_iron", 10, Origin.NATURAL);
        assertThrows(IllegalArgumentException.class, () ->
                tracker.registerFurnaceInput(OWNER, "f", "raw_iron", 65, Origin.NATURAL));
        assertThrows(IllegalArgumentException.class, () ->
                tracker.registerFurnaceInput(OWNER, "f", "diamond", 1, Origin.NATURAL));
        assertFalse(tracker.recordSmeltOutput(lot.lotId(), 11));
        assertTrue(tracker.recordSmeltOutput(lot.lotId(), 7));
        assertEquals(0, tracker.claimSmelted(lot.lotId(), OTHER, 7));
        assertEquals(3, tracker.claimSmelted(lot.lotId(), OWNER, 3));
        assertEquals(4, tracker.claimSmelted(lot.lotId(), OWNER, 99));
        assertEquals(0, tracker.claimSmelted(lot.lotId(), OWNER, 1));
        assertEquals(7, lot.claimedCount());
    }

    @Test
    void furnaceLotWithUnknownOriginClaimsZero() {
        LifePlacedBlockTracker tracker = LifePlacedBlockTracker.withDefaultFurnaceInputs();
        FurnaceLot lot = tracker.registerFurnaceInput(OWNER, "furnace-2", "ancient_debris", 2,
                Origin.ORIGIN_UNKNOWN);
        assertTrue(tracker.recordSmeltOutput(lot.lotId(), 2));
        assertEquals(0, tracker.claimSmelted(lot.lotId(), OWNER, 2));
    }

    // F2-P2: self-placed furnace input never yields a claimable lot.
    @Test
    void furnaceLotWithPlayerPlacedOriginClaimsZero() {
        LifePlacedBlockTracker tracker = LifePlacedBlockTracker.withDefaultFurnaceInputs();
        FurnaceLot lot = tracker.registerFurnaceInput(OWNER, "furnace-p", "raw_iron", 4,
                Origin.PLAYER_PLACED);
        assertTrue(tracker.recordSmeltOutput(lot.lotId(), 4));
        assertEquals(0, tracker.claimSmelted(lot.lotId(), OWNER, 4));
        assertEquals(0, lot.claimedCount());
    }

    // F2-P2: EnumSet-backed chunk marks are synchronized across concurrent writers/readers.
    @Test
    void concurrentChunkUnknownMarksDoNotCorrupt() throws Exception {
        LifePlacedBlockTracker tracker = LifePlacedBlockTracker.withDefaultFurnaceInputs();
        ChunkKey chunk = new ChunkKey("w", 7, 7);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread[] threads = new Thread[8];
        for (int i = 0; i < threads.length; i++) {
            Bucket bucket = i % 2 == 0 ? Bucket.HIGH_VALUE : Bucket.GENERAL;
            threads[i] = new Thread(() -> {
                try {
                    for (int round = 0; round < 200; round++) {
                        tracker.markChunkOriginUnknown(chunk, bucket);
                        tracker.isChunkOriginUnknown(chunk, Bucket.HIGH_VALUE);
                        tracker.isChunkOriginUnknown(chunk, Bucket.GENERAL);
                        tracker.originOf(new BlockKey("w", 112, 64, 112), bucket);
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            });
        }
        for (Thread thread : threads) {
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
        assertTrue(failure.get() == null, () -> String.valueOf(failure.get()));
        assertTrue(tracker.isChunkOriginUnknown(chunk, Bucket.HIGH_VALUE));
        assertTrue(tracker.isChunkOriginUnknown(chunk, Bucket.GENERAL));
        assertEquals(1, tracker.originUnknownChunkCount());
    }

    @Test
    void brewLotClaimsOnlyStampedBottlesByOwner() {
        LifePlacedBlockTracker tracker = LifePlacedBlockTracker.withDefaultFurnaceInputs();
        BrewLot lot = tracker.registerBrewLot(OWNER, "stand-1", "blaze_powder", 3);
        assertThrows(IllegalArgumentException.class, () ->
                tracker.registerBrewLot(OWNER, "s", "x", 4));
        assertFalse(tracker.recordBrewOutput(lot.lotId(), 4));
        assertTrue(tracker.recordBrewOutput(lot.lotId(), 2));
        assertEquals(0, tracker.claimBrewed(lot.lotId(), OTHER, 2));
        assertEquals(2, tracker.claimBrewed(lot.lotId(), OWNER, 3));
        assertEquals(0, tracker.claimBrewed(lot.lotId(), OWNER, 1));
        assertEquals(2, lot.claimedCount());
    }
}
