package dev.fugu.api.life;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import dev.fugu.api.life.LifeStoreGenerationQuery.LookupResult;
import dev.fugu.contracts.error.FuguErrorCode;

class LifeStoreGenerationQueryTest {

    @Test
    void okFactoryCarriesGenerationTuple() {
        LookupResult result = LookupResult.ok(1_700_000_000_000L, "2026-12-13", 42L, 1_700_000_000_000L, 42L);
        assertTrue(result.ok());
        assertEquals(FuguErrorCode.OK, result.errorCode());
        assertEquals(1_700_000_000_000L, result.clockWatermarkMaxAcceptedAtMs());
        assertEquals("2026-12-13", result.clockWatermarkMaxDayKey());
        assertEquals(42L, result.maxActivitySeq());
        assertEquals(1_700_000_000_000L, result.maxAcceptedAtMs());
        assertEquals(42L, result.activityParentCount());
        assertNull(result.detail());
    }

    @Test
    void emptyStoreIsSuccessfulZeroGeneration() {
        LookupResult result = LookupResult.ok(0L, null, 0L, 0L, 0L);
        assertTrue(result.ok());
        assertEquals(FuguErrorCode.OK, result.errorCode());
        assertNull(result.clockWatermarkMaxDayKey());
    }

    @Test
    void errorFactoryIsFailClosedWithZeroValues() {
        LookupResult result = LookupResult.error(FuguErrorCode.INTERNAL, "unavailable");
        assertFalse(result.ok());
        assertEquals(FuguErrorCode.INTERNAL, result.errorCode());
        assertEquals(0L, result.clockWatermarkMaxAcceptedAtMs());
        assertNull(result.clockWatermarkMaxDayKey());
        assertEquals(0L, result.maxActivitySeq());
        assertEquals(0L, result.maxAcceptedAtMs());
        assertEquals(0L, result.activityParentCount());
        assertEquals("unavailable", result.detail());
    }

    @Test
    void errorNeverReportsOkCodeAndDirectConstructionNormalizes() {
        LookupResult viaFactory = LookupResult.error(FuguErrorCode.OK);
        assertFalse(viaFactory.ok());
        assertEquals(FuguErrorCode.INTERNAL, viaFactory.errorCode());

        LookupResult directFailure = new LookupResult(
                FuguErrorCode.OK, false, 0L, null, 0L, 0L, 0L, "x");
        assertEquals(FuguErrorCode.INTERNAL, directFailure.errorCode());

        LookupResult directOk = new LookupResult(
                FuguErrorCode.INTERNAL, true, 1L, "2026-12-13", 1L, 1L, 1L, null);
        assertEquals(FuguErrorCode.OK, directOk.errorCode());
    }

    @Test
    void negativeGenerationValuesAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> LookupResult.ok(-1L, null, 0L, 0L, 0L));
        assertThrows(IllegalArgumentException.class,
                () -> LookupResult.ok(0L, null, -1L, 0L, 0L));
    }

    @Test
    void noopFailsClosed() {
        LookupResult result = LifeStoreGenerationQuery.NOOP.query();
        assertFalse(result.ok());
        assertEquals(FuguErrorCode.INTERNAL, result.errorCode());
    }
}
