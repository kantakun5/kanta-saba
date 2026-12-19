package dev.fugu.api.currency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService.ChargeLookupRequest;
import dev.fugu.api.currency.CurrencyService.ChargeLookupResult;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.OperationStatus;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * B-279 design §3.6: the default {@code lookupSinkChargeAsync} must fail closed with {@code
 * UNSUPPORTED} so pre-B-279 implementers keep compiling and callers keep their frozen handling.
 */
class CurrencyServiceChargeLookupDefaultTest {

    /** Minimal pre-B-279 implementer: only the two abstract methods, everything else default. */
    private static CurrencyService minimalService() {
        return new CurrencyService() {
            @Override
            public BalanceResult getBalance(BalanceRequest request) {
                return BalanceResult.error(
                        dev.fugu.contracts.error.FuguErrorCode.INTERNAL);
            }

            @Override
            public PostingResult postSourceReward(PostingRequest request) {
                return PostingResult.error(dev.fugu.contracts.error.FuguErrorCode.INTERNAL);
            }
        };
    }

    private static ChargeLookupRequest request() {
        return new ChargeLookupRequest(
                new IdempotencyKey("gacha-charge-1234"),
                new PlayerId("00000000-0000-0000-0000-000000000001"),
                "fugu_coin",
                "system:sink",
                10_000L,
                "GACHA_PULL_COIN");
    }

    @Test
    void defaultLookupReturnsUnsupportedFailClosed() {
        ChargeLookupResult result = minimalService().lookupSinkChargeAsync(request()).join();
        assertEquals(ChargeLookupResult.Status.UNSUPPORTED, result.status());
        assertTrue(result.operationId().isEmpty());
        assertTrue(result.operationStatus().isEmpty());
        assertEquals(ChargeLookupResult.unsupported(), result);
    }

    @Test
    void defaultLookupRejectsNullRequest() {
        assertThrows(
                NullPointerException.class,
                () -> minimalService().lookupSinkChargeAsync(null));
    }

    @Test
    void requestNormalizesNullStringsAndRequiresKeys() {
        // currencyId is required (Fix-5 §4.5): non-null/non-blank, stored trimmed.
        ChargeLookupRequest req =
                new ChargeLookupRequest(
                        new IdempotencyKey("k1"),
                        new PlayerId("p1"),
                        " fugu_coin ",
                        null,
                        100L,
                        null);
        assertEquals("fugu_coin", req.currencyId());
        assertEquals("", req.sinkAccountId());
        assertEquals("", req.reason());
        assertThrows(
                IllegalArgumentException.class,
                () -> new ChargeLookupRequest(
                        new IdempotencyKey("k1"), new PlayerId("p1"), null, "", 0L, ""));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ChargeLookupRequest(
                        new IdempotencyKey("k1"), new PlayerId("p1"), "", "", 0L, ""));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ChargeLookupRequest(
                        new IdempotencyKey("k1"), new PlayerId("p1"), "   ", "", 0L, ""));
        assertThrows(
                NullPointerException.class,
                () -> new ChargeLookupRequest(null, new PlayerId("p1"), "fugu_coin", "", 0L, ""));
        assertThrows(
                NullPointerException.class,
                () -> new ChargeLookupRequest(
                        new IdempotencyKey("k1"), null, "fugu_coin", "", 0L, ""));
    }

    @Test
    void resultFactoriesAndOptionalNormalization() {
        OperationId opId = new OperationId("op-1");
        ChargeLookupResult found = ChargeLookupResult.found(opId, OperationStatus.COMMITTED);
        assertEquals(ChargeLookupResult.Status.FOUND, found.status());
        assertEquals(Optional.of(opId), found.operationId());
        assertEquals(Optional.of(OperationStatus.COMMITTED), found.operationStatus());

        assertEquals(ChargeLookupResult.Status.NOT_FOUND, ChargeLookupResult.notFound().status());
        assertEquals(
                ChargeLookupResult.Status.PAYLOAD_MISMATCH,
                ChargeLookupResult.payloadMismatch().status());
        assertEquals(ChargeLookupResult.Status.ERROR, ChargeLookupResult.error().status());

        ChargeLookupResult raw =
                new ChargeLookupResult(ChargeLookupResult.Status.ERROR, null, null);
        assertTrue(raw.operationId().isEmpty());
        assertTrue(raw.operationStatus().isEmpty());
        assertThrows(
                NullPointerException.class,
                () -> new ChargeLookupResult(null, Optional.empty(), Optional.empty()));
    }
}
