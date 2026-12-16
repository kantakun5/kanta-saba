package dev.fugu.api.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.fugu.api.economy.TreasuryBoostSpi.BoostContext;
import dev.fugu.api.economy.TreasuryBoostSpi.BoostResult;
import dev.fugu.api.economy.TreasuryBoostSpi.BoostStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TreasuryBoostSpiTest {
    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final Instant T0 = Instant.parse("2026-12-13T00:00:00Z");

    private static BoostContext context() {
        return new BoostContext(true, 1L, 500, 100_000L, T0);
    }

    @Test
    void exactlyThreeNestedTypesAndFixedStatuses() {
        assertEquals(3, TreasuryBoostSpi.class.getDeclaredClasses().length);
        assertEquals(
                List.of(
                        BoostStatus.NOT_APPLICABLE,
                        BoostStatus.APPLIED,
                        BoostStatus.UNKNOWN,
                        BoostStatus.REJECTED),
                List.of(BoostStatus.values()));
    }

    @Test
    void noopReportsNotApplicableWithNoIdsOrAmount() {
        BoostResult result =
                TreasuryBoostSpi.NOOP.tryApplyLifeJobsBoost(
                        "boost-1", "base-1", PLAYER, 100_000L, context());
        assertEquals(BoostStatus.NOT_APPLICABLE, result.status());
        assertEquals(null, result.reservationId());
        assertEquals(null, result.ledgerEntryId());
        assertEquals(0L, result.boostMinor());
    }

    @Test
    void contextValidation() {
        BoostContext ok = context();
        assertEquals(true, ok.applicable());
        assertEquals(1L, ok.generation());
        assertEquals(500, ok.rateBps());
        assertEquals(100_000L, ok.baseGrossMinor());
        assertEquals(T0, ok.decidedAt());
        // Boundary rates and a not-applicable decision are legal frozen contexts.
        new BoostContext(false, 1L, 0, 0L, T0);
        new BoostContext(true, 2L, 10_000, 1L, T0);

        assertThrows(
                IllegalArgumentException.class, () -> new BoostContext(true, 0L, 500, 1L, T0));
        assertThrows(
                IllegalArgumentException.class, () -> new BoostContext(true, 1L, -1, 1L, T0));
        assertThrows(
                IllegalArgumentException.class, () -> new BoostContext(true, 1L, 10_001, 1L, T0));
        assertThrows(
                IllegalArgumentException.class, () -> new BoostContext(true, 1L, 500, -1L, T0));
        assertThrows(
                NullPointerException.class, () -> new BoostContext(true, 1L, 500, 1L, null));
    }

    @Test
    void resultPairingRules() {
        BoostResult applied = new BoostResult(BoostStatus.APPLIED, "res-1", "led-1", 5_000L);
        assertEquals("res-1", applied.reservationId());
        assertEquals(5_000L, applied.boostMinor());
        // UNKNOWN may keep the frozen reservation id, but never a ledger id or amount.
        new BoostResult(BoostStatus.UNKNOWN, "res-1", null, 0L);
        new BoostResult(BoostStatus.UNKNOWN, null, null, 0L);
        new BoostResult(BoostStatus.REJECTED, null, null, 0L);
        new BoostResult(BoostStatus.NOT_APPLICABLE, null, null, 0L);

        assertThrows(
                IllegalArgumentException.class,
                () -> new BoostResult(BoostStatus.APPLIED, null, "led-1", 1L));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BoostResult(BoostStatus.APPLIED, "res-1", null, 1L));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BoostResult(BoostStatus.NOT_APPLICABLE, "res-1", null, 0L));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BoostResult(BoostStatus.NOT_APPLICABLE, null, null, 1L));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BoostResult(BoostStatus.UNKNOWN, "res-1", "led-1", 0L));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BoostResult(BoostStatus.REJECTED, null, null, 5L));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BoostResult(BoostStatus.APPLIED, "", "led-1", 1L));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BoostResult(BoostStatus.APPLIED, "res-1", "led-1", -1L));
        assertThrows(
                NullPointerException.class, () -> new BoostResult(null, null, null, 0L));
    }
}
