package dev.fugu.api.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.ids.PlayerId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class CompanionSessionServiceTest {
    private static final PlayerId PLAYER = new PlayerId("00000000-0000-0000-0000-0000000000c1");
    private static final UUID PLAYER_UUID = UUID.fromString(PLAYER.value());

    @Test
    void helloAllocatesMonotonicGenerationsAndReHelloRevokesPrevious() {
        CompanionSessionService sessions = new CompanionSessionService.InMemory();
        var first = sessions.recordHello(PLAYER, "hub", "1.2.3", 100L, true);
        assertEquals(PLAYER, first.playerId());
        assertEquals("hub", first.clientKind());
        assertEquals("1.2.3", first.clientVersionOrNull());
        assertEquals(100L, first.connectedAtMillis());
        assertTrue(first.compatible());
        assertTrue(sessions.verifyCurrent(PLAYER, first.generation()));
        assertTrue(sessions.verifyCurrent(PLAYER));
        assertTrue(sessions.verifyCurrent(PLAYER, "minion_reward"));
        assertEquals(first, sessions.current(PLAYER).orElseThrow());

        var second = sessions.recordHello(PLAYER, "hub", "1.2.3", 200L, true);
        assertTrue(second.generation() > first.generation());
        assertFalse(sessions.verifyCurrent(PLAYER, first.generation()));
        assertTrue(sessions.verifyCurrent(PLAYER, second.generation()));
    }

    @Test
    void quitInvalidatesAndNextHelloGetsHigherGeneration() {
        CompanionSessionService sessions = new CompanionSessionService.InMemory();
        var first = sessions.recordHello(PLAYER_UUID, "hub", null, 100L, true);
        assertNull(first.clientVersionOrNull());
        sessions.invalidate(PLAYER_UUID);
        assertTrue(sessions.current(PLAYER_UUID).isEmpty());
        assertFalse(sessions.verifyCurrent(PLAYER_UUID, first.generation()));
        assertFalse(sessions.verifyCurrent(PLAYER_UUID));

        var rejoined = sessions.recordHello(PLAYER_UUID, "hub", "2.0.0", 300L, true);
        assertTrue(rejoined.generation() > first.generation());
        assertTrue(sessions.verifyCurrent(PLAYER_UUID, rejoined.generation()));
    }

    @Test
    void incompatibleHelloAdvancesGenerationButNeverVerifies() {
        CompanionSessionService sessions = new CompanionSessionService.InMemory();
        var good = sessions.recordHello(PLAYER, "hub", "1.0.0", 100L, true);
        var bad = sessions.recordHello(PLAYER, "hub", "0.0.1", 200L, false);
        assertTrue(bad.generation() > good.generation());
        assertFalse(bad.compatible());
        assertEquals(bad, sessions.current(PLAYER).orElseThrow());
        assertFalse(sessions.verifyCurrent(PLAYER, bad.generation()));
        assertFalse(sessions.verifyCurrent(PLAYER));
        assertFalse(sessions.verifyCurrent(PLAYER, "minion_reward"));
    }

    @Test
    void verifyCurrentByEntitlementTypeOnlyAcceptsMinionReward() {
        CompanionSessionService sessions = new CompanionSessionService.InMemory();
        sessions.recordHello(PLAYER, "hub", "1.0.0", 100L, true);
        assertTrue(sessions.verifyCurrent(PLAYER, "minion_reward"));
        assertFalse(sessions.verifyCurrent(PLAYER, "item"));
        assertFalse(sessions.verifyCurrent(PLAYER, (String) null));
        assertFalse(sessions.verifyCurrent(new PlayerId("00000000-0000-0000-0000-0000000000ff"), "minion_reward"));
        assertFalse(sessions.verifyCurrent(PLAYER, 0L));
        assertFalse(sessions.verifyCurrent(PLAYER, -1L));
    }

    @Test
    void concurrentHellosAllocateUniqueIncreasingGenerations() throws Exception {
        CompanionSessionService sessions = new CompanionSessionService.InMemory();
        int threads = 8;
        int perThread = 50;
        List<Long> generations = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int t = 0; t < threads; t++) {
                pool.submit(() -> {
                    for (int i = 0; i < perThread; i++) {
                        generations.add(sessions.recordHello(PLAYER, "hub", "1", 1L, true).generation());
                    }
                });
            }
        } finally {
            pool.shutdown();
        }
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        assertEquals(threads * perThread, generations.size());
        assertEquals(threads * perThread, generations.stream().distinct().count());
        long max = generations.stream().mapToLong(Long::longValue).max().orElseThrow();
        assertEquals(max, sessions.current(PLAYER).orElseThrow().generation());
        assertTrue(sessions.verifyCurrent(PLAYER, max));
    }
}
