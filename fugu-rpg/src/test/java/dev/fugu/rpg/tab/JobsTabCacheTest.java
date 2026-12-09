package dev.fugu.rpg.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.rpg.jobskill.JobsMembership.JoinedJob;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JobsTabCacheTest {
    private static final long TTL = 5_000L;

    @Test
    void freshSnapshotIsReturned() {
        JobsTabCache cache = new JobsTabCache();
        UUID id = UUID.randomUUID();
        cache.put(id, JobsTabCache.Snapshot.ok(List.of(new JoinedJob("Miner", "", 1)), 1_000L));
        assertTrue(cache.find(id, 1_000L, TTL).isPresent());
        assertTrue(cache.find(id, 6_000L, TTL).isPresent());
    }

    @Test
    void staleSnapshotIsEmptySoTheRowCanBecomeUnknown() {
        JobsTabCache cache = new JobsTabCache();
        UUID id = UUID.randomUUID();
        cache.put(id, JobsTabCache.Snapshot.ok(List.of(new JoinedJob("Miner", "", 1)), 1_000L));
        assertTrue(cache.find(id, 6_001L, TTL).isEmpty());
    }

    @Test
    void missingTargetIsEmptyNotNotJoined() {
        assertTrue(new JobsTabCache().find(UUID.randomUUID(), 0L, TTL).isEmpty());
    }

    @Test
    void replaceAllDropsPlayersWhoLeft() {
        JobsTabCache cache = new JobsTabCache();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        cache.put(a, JobsTabCache.Snapshot.ok(List.of(), 1L));
        cache.put(b, JobsTabCache.Snapshot.failed(1L));
        cache.replaceAll(Map.of(a, JobsTabCache.Snapshot.ok(List.of(), 2L)));
        assertEquals(1, cache.size());
        assertTrue(cache.find(b, 2L, TTL).isEmpty());
    }

    @Test
    void failedAndUncertainStatusesAreKeptForTheProvider() {
        JobsTabCache cache = new JobsTabCache();
        UUID failed = UUID.randomUUID();
        UUID uncertain = UUID.randomUUID();
        cache.put(failed, JobsTabCache.Snapshot.failed(10L));
        cache.put(
                uncertain,
                JobsTabCache.Snapshot.uncertain(
                        List.of(new JoinedJob("Miner", "", 1)), 10L));
        assertEquals(
                JobsTabCache.ReadStatus.FAILED,
                cache.find(failed, 10L, TTL).orElseThrow().status());
        assertEquals(
                JobsTabCache.ReadStatus.UNCERTAIN,
                cache.find(uncertain, 10L, TTL).orElseThrow().status());
    }
}
