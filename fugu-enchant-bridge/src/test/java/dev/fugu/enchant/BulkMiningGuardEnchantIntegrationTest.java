package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.skill.BulkMiningGuard;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/**
 * B-245b: {@code BulkMiningGuard.shared()} integration for the enchant-bridge bulk paths
 * (Efficiency AoE, Aqua Tunnel, forceBreak). Listeners need a Bukkit {@code JavaPlugin}, so
 * this pins the pure budget computation plus the exact shared-guard sequence the loops use:
 * nested acquire denied, {@code tryConsume} stops at the cap/deadline, {@code release} frees
 * only the held lease.
 */
final class BulkMiningGuardEnchantIntegrationTest {

    @Test
    void efficiencyMaxBlocksUsesConfiguredCapWhenPositive() {
        assertEquals(48, ToolEnchantListener.efficiencyBulkMaxBlocks(48, 1, 0));
        assertEquals(48, ToolEnchantListener.efficiencyBulkMaxBlocks(48, 10, 10));
        assertEquals(1, ToolEnchantListener.efficiencyBulkMaxBlocks(1, 0, 0));
    }

    @Test
    void efficiencyMaxBlocksUsesTheoreticalLoopBoundWhenCapDisabled() {
        // (2*half+1)^2 * (depth+1) - 1, origin excluded.
        assertEquals(8, ToolEnchantListener.efficiencyBulkMaxBlocks(0, 1, 0));
        assertEquals(24, ToolEnchantListener.efficiencyBulkMaxBlocks(0, 2, 0));
        assertEquals(17, ToolEnchantListener.efficiencyBulkMaxBlocks(-5, 1, 1));
        assertEquals(3, ToolEnchantListener.efficiencyBulkMaxBlocks(0, 0, 3));
        assertEquals(26, ToolEnchantListener.efficiencyBulkMaxBlocks(0, 1, 2));
    }

    @Test
    void efficiencyMaxBlocksCapsOverflowAndFloorsAtOne() {
        assertEquals(1, ToolEnchantListener.efficiencyBulkMaxBlocks(0, 0, 0));
        assertEquals(
                Integer.MAX_VALUE,
                ToolEnchantListener.efficiencyBulkMaxBlocks(
                        0, Integer.MAX_VALUE, Integer.MAX_VALUE));
        assertEquals(
                Integer.MAX_VALUE,
                ToolEnchantListener.efficiencyBulkMaxBlocks(0, 1_000_000, 1_000_000));
    }

    @Test
    void sharedGuardNestedAcquireDeniedConsumeStopsAtCapAndReleaseFreesSlot() {
        UUID id = UUID.randomUUID();
        BulkMiningGuard guard = BulkMiningGuard.shared();
        try {
            BulkMiningGuard.AcquireResult parent =
                    guard.tryAcquire(
                            id,
                            "enchant_eff_aoe:" + UUID.randomUUID(),
                            0L,
                            2,
                            Duration.ofSeconds(5));
            assertEquals(BulkMiningGuard.AcquireStatus.ACQUIRED, parent.status());
            BulkMiningGuard.Lease lease = parent.lease();
            assertNotNull(lease);
            assertEquals(Duration.ofSeconds(5), Duration.between(lease.acquiredAt(), lease.deadlineAt()));
            assertEquals(0L, lease.generation());
            // The early-return expression used by both listeners and the silk-proc gate.
            assertTrue(guard.currentLease(id).isPresent());
            assertFalse(
                    ToolEnchantListener.isSilkChestProcAttempt(
                            true, guard.currentLease(id).isPresent(), false, true, 100, 0.005, 0.0));

            BulkMiningGuard.AcquireResult nested =
                    guard.tryAcquire(
                            id,
                            "enchant_aqua_tunnel:" + UUID.randomUUID(),
                            1L,
                            9,
                            Duration.ofSeconds(5));
            assertEquals(BulkMiningGuard.AcquireStatus.ALREADY_ACTIVE, nested.status());
            assertNull(nested.lease());

            assertTrue(guard.tryConsume(lease, 1));
            assertEquals(1, guard.remainingBlocks(lease));
            assertTrue(guard.tryConsume(lease, 1));
            assertEquals(0, guard.remainingBlocks(lease));
            // Cap reached: the loop must stop here instead of breaking another block.
            assertFalse(guard.tryConsume(lease, 1));

            assertTrue(guard.release(lease));
            assertFalse(guard.currentLease(id).isPresent());
            assertFalse(guard.release(lease));
        } finally {
            guard.currentLease(id).ifPresent(guard::release);
        }
    }

    @Test
    void expiredLeaseConsumeFailsUntilExactLeaseReleased() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-18T00:00:00Z"));
        BulkMiningGuard guard = BulkMiningGuard.create(clock);
        UUID id = UUID.randomUUID();
        BulkMiningGuard.AcquireResult parent =
                guard.tryAcquire(
                        id, "enchant_aqua_tunnel:test", 0L, 3, Duration.ofSeconds(5));
        assertEquals(BulkMiningGuard.AcquireStatus.ACQUIRED, parent.status());
        BulkMiningGuard.Lease lease = parent.lease();
        assertTrue(guard.tryConsume(lease, 1));

        clock.advance(Duration.ofSeconds(5));
        assertTrue(guard.isAbortRequested(lease));
        assertFalse(guard.tryConsume(lease, 1));
        // Deadline passing only requests abort; the slot stays held until release.
        assertTrue(guard.currentLease(id).isPresent());
        assertEquals(
                BulkMiningGuard.AcquireStatus.ALREADY_ACTIVE,
                guard.tryAcquire(id, "enchant_eff_aoe:test", 1L, 3, Duration.ofSeconds(5)).status());

        assertTrue(guard.release(lease));
        BulkMiningGuard.AcquireResult next =
                guard.tryAcquire(id, "enchant_force_break:test", 2L, 1, Duration.ofSeconds(5));
        assertEquals(BulkMiningGuard.AcquireStatus.ACQUIRED, next.status());
        assertTrue(guard.release(next.lease()));
    }

    @Test
    void bothBulkListenersHoldMonotonicGenerationCounters() throws Exception {
        assertEquals(
                AtomicLong.class,
                ToolEnchantListener.class.getDeclaredField("bulkGeneration").getType());
        assertEquals(
                AtomicLong.class,
                MovementEnchantListener.class.getDeclaredField("bulkGeneration").getType());
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
