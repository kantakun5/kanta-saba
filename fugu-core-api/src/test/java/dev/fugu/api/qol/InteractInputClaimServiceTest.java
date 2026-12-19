package dev.fugu.api.qol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class InteractInputClaimServiceTest {

    private static final UUID PLAYER = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();
    private static final UUID WORLD = UUID.randomUUID();
    private static final BlockPosKey POS = new BlockPosKey(WORLD, 1, 64, -3);

    @Test
    void sharedSingletonIsStable() {
        assertSame(InteractInputClaimService.shared(), InteractInputClaimService.shared());
    }

    @Test
    void blockClaimMatchesExactlyAndDoesNotLeakAcrossHandTickActionPlayerOrPos() {
        var service = new InteractInputClaimService();
        service.claimBlockInteract(
                PLAYER, 100L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_BLOCK, POS, "FuguQoL");

        assertTrue(
                service.isClaimed(
                        PLAYER, 100L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_BLOCK, POS));
        assertFalse(
                service.isClaimed(
                        PLAYER, 100L, HandKind.OFF_HAND, InteractActionKind.RIGHT_CLICK_BLOCK, POS));
        assertFalse(
                service.isClaimed(
                        PLAYER, 101L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_BLOCK, POS));
        assertFalse(
                service.isClaimed(
                        PLAYER, 100L, HandKind.MAIN_HAND, InteractActionKind.LEFT_CLICK_BLOCK, POS));
        assertFalse(
                service.isClaimed(
                        OTHER, 100L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_BLOCK, POS));
        assertFalse(
                service.isClaimed(
                        PLAYER,
                        100L,
                        HandKind.MAIN_HAND,
                        InteractActionKind.RIGHT_CLICK_BLOCK,
                        new BlockPosKey(WORLD, 2, 64, -3)));
        // A block claim never satisfies an air (null pos) query.
        assertFalse(
                service.isClaimed(
                        PLAYER, 100L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_BLOCK, null));
    }

    @Test
    void airClaimMatchesOnlyAirQueries() {
        var service = new InteractInputClaimService();
        service.claimAirInteract(
                PLAYER, 50L, HandKind.OFF_HAND, InteractActionKind.RIGHT_CLICK_AIR, "FuguPotions");

        assertTrue(
                service.isClaimed(
                        PLAYER, 50L, HandKind.OFF_HAND, InteractActionKind.RIGHT_CLICK_AIR, null));
        assertFalse(
                service.isClaimed(
                        PLAYER, 50L, HandKind.OFF_HAND, InteractActionKind.RIGHT_CLICK_AIR, POS));
        assertFalse(
                service.isClaimed(
                        PLAYER, 50L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_AIR, null));
    }

    @Test
    void entityClaimMatchesAnyEntityForHandAndSpecificEntityOverload() {
        var service = new InteractInputClaimService();
        UUID entity = UUID.randomUUID();
        UUID otherEntity = UUID.randomUUID();
        service.claimEntityInteract(PLAYER, 7L, HandKind.MAIN_HAND, entity, "FuguQoL");

        assertTrue(service.isEntityInteractClaimed(PLAYER, 7L, HandKind.MAIN_HAND));
        assertTrue(service.isEntityInteractClaimed(PLAYER, 7L, HandKind.MAIN_HAND, entity));
        assertFalse(service.isEntityInteractClaimed(PLAYER, 7L, HandKind.MAIN_HAND, otherEntity));
        assertFalse(service.isEntityInteractClaimed(PLAYER, 7L, HandKind.OFF_HAND));
        assertFalse(service.isEntityInteractClaimed(PLAYER, 8L, HandKind.MAIN_HAND));
        assertFalse(service.isEntityInteractClaimed(OTHER, 7L, HandKind.MAIN_HAND));
        // Entity claims are separate from block/air claims.
        assertFalse(
                service.isClaimed(
                        PLAYER, 7L, HandKind.MAIN_HAND, InteractActionKind.INTERACT_ENTITY, null));
    }

    @Test
    void wildcardEntityClaimMatchesAnyEntityAndGenericInteractEntityQuery() {
        var service = new InteractInputClaimService();
        UUID entity = UUID.randomUUID();
        service.claimEntityInteract(PLAYER, 42L, HandKind.MAIN_HAND);

        assertTrue(service.isEntityInteractClaimed(PLAYER, 42L, HandKind.MAIN_HAND));
        assertTrue(
                service.isEntityInteractClaimed(PLAYER, 42L, HandKind.MAIN_HAND, entity),
                "wildcard claim must match any specific entity query");
        assertTrue(
                service.isClaimed(
                        PLAYER, 42L, HandKind.MAIN_HAND, InteractActionKind.INTERACT_ENTITY, null),
                "wildcard claim must also match the generic INTERACT_ENTITY query");
        assertFalse(
                service.isClaimed(
                        PLAYER, 42L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_AIR, null));
        assertFalse(service.isEntityInteractClaimed(PLAYER, 42L, HandKind.OFF_HAND));
        assertFalse(service.isEntityInteractClaimed(OTHER, 42L, HandKind.MAIN_HAND));
        assertEquals(1, service.trackedClaimCount());
        assertFalse(service.isEntityInteractClaimed(PLAYER, 43L, HandKind.MAIN_HAND));
    }

    @Test
    void tickRegressionClearsStaleClaimsSoOldEpochCannotFalseHit() {
        var service = new InteractInputClaimService();
        service.claimBlockInteract(
                PLAYER, 100L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_BLOCK, POS, "A");
        service.claimEntityInteract(PLAYER, 100L, HandKind.MAIN_HAND);
        assertEquals(2, service.trackedClaimCount());

        // Tick goes backwards: the regressing operation must safely clear the stale claims.
        service.claimAirInteract(
                PLAYER, 90L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_AIR, "A");
        assertEquals(1, service.trackedClaimCount(), "only the post-regression claim remains");
        assertTrue(
                service.isClaimed(
                        PLAYER, 90L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_AIR, null));
        assertFalse(
                service.isClaimed(
                        PLAYER, 100L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_BLOCK, POS),
                "old-epoch block claim must not false-hit at tick 100 again");
        assertFalse(service.isEntityInteractClaimed(PLAYER, 100L, HandKind.MAIN_HAND));
        assertFalse(
                service.isClaimed(
                        PLAYER, 100L, HandKind.MAIN_HAND, InteractActionKind.INTERACT_ENTITY, null));
    }

    @Test
    void clearPlayerRemovesOnlyThatPlayersClaims() {
        var service = new InteractInputClaimService();
        service.claimBlockInteract(
                PLAYER, 10L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_BLOCK, POS, "A");
        service.claimAirInteract(PLAYER, 10L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_AIR, "A");
        service.claimEntityInteract(PLAYER, 10L, HandKind.MAIN_HAND, UUID.randomUUID(), "A");
        service.claimBlockInteract(
                OTHER, 10L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_BLOCK, POS, "B");

        service.clearPlayer(PLAYER);

        assertFalse(
                service.isClaimed(
                        PLAYER, 10L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_BLOCK, POS));
        assertFalse(
                service.isClaimed(
                        PLAYER, 10L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_AIR, null));
        assertFalse(service.isEntityInteractClaimed(PLAYER, 10L, HandKind.MAIN_HAND));
        assertTrue(
                service.isClaimed(
                        OTHER, 10L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_BLOCK, POS));
        service.clearPlayer(null);
    }

    @Test
    void claimsOlderThanRetentionWindowArePruned() {
        var service = new InteractInputClaimService();
        service.claimBlockInteract(
                PLAYER, 100L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_BLOCK, POS, "A");

        // Claims match their exact tick; an operation at tick 120 (age exactly 20) still retains
        // the tick-100 entry, while an operation at tick 121 (age 21) prunes it.
        assertTrue(
                service.isClaimed(
                        PLAYER, 100L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_BLOCK, POS));
        assertFalse(
                service.isClaimed(
                        PLAYER, 120L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_BLOCK, POS));
        assertEquals(1, service.trackedClaimCount(), "age-20 entry must still be retained");
        service.claimAirInteract(PLAYER, 121L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_AIR, "A");
        assertEquals(1, service.trackedClaimCount(), "only the fresh air claim remains");
        assertFalse(
                service.isClaimed(
                        PLAYER, 100L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_BLOCK, POS));

        var expiring = new InteractInputClaimService();
        expiring.claimAirInteract(PLAYER, 100L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_AIR, "A");
        assertFalse(
                expiring.isClaimed(
                        PLAYER, 121L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_AIR, null));
        assertEquals(0, expiring.trackedClaimCount());
    }

    @Test
    void nullHandlingFailsClosedAndClaimArgumentsAreRequired() {
        var service = new InteractInputClaimService();
        assertFalse(service.isClaimed(null, 1L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_AIR, null));
        assertFalse(service.isClaimed(PLAYER, 1L, null, InteractActionKind.RIGHT_CLICK_AIR, null));
        assertFalse(service.isClaimed(PLAYER, 1L, HandKind.MAIN_HAND, null, null));
        assertFalse(service.isEntityInteractClaimed(null, 1L, HandKind.MAIN_HAND));
        assertThrows(
                NullPointerException.class,
                () ->
                        service.claimBlockInteract(
                                PLAYER, 1L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_BLOCK, null, "A"));
        assertThrows(
                NullPointerException.class,
                () -> new BlockPosKey(null, 0, 0, 0));
    }

    @Test
    void concurrentClaimsAreAllRecorded() throws Exception {
        var service = new InteractInputClaimService();
        int threads = 8;
        int perThread = 100;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch done = new CountDownLatch(threads);
        List<UUID> players = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            UUID player = UUID.randomUUID();
            players.add(player);
            pool.submit(
                    () -> {
                        try {
                            for (int i = 0; i < perThread; i++) {
                                service.claimAirInteract(
                                        player,
                                        500L,
                                        HandKind.MAIN_HAND,
                                        InteractActionKind.RIGHT_CLICK_AIR,
                                        "stress");
                            }
                        } finally {
                            done.countDown();
                        }
                    });
        }
        assertTrue(done.await(30, TimeUnit.SECONDS));
        pool.shutdownNow();
        for (UUID player : players) {
            assertTrue(
                    service.isClaimed(
                            player, 500L, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_AIR, null));
        }
        assertEquals(threads, service.trackedClaimCount());
    }
}
