package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import dev.fugu.contracts.error.FuguErrorCode;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/**
 * R3-P0-01/R3-P0-02 mailbox contract: exact idempotency-key format, all four
 * {@link RaidMailboxFallback.DeliveryOutcome} values, exception-to-UNKNOWN handling and idempotent
 * replay through the test gateway. The key is built and asserted directly here (no live-scenario
 * dependency).
 */
final class RaidMailboxFallbackTest {
    private static final Logger LOGGER = Logger.getLogger("RaidMailboxFallbackTest");
    private static final UUID PLAYER =
            UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final String B64 = "QUJD";
    private static final String KEY = "raid:p4:run-1:" + PLAYER + ":extract:craft1";

    static {
        LOGGER.setLevel(Level.OFF);
    }

    private static RaidMailboxFallback fallback() {
        return new RaidMailboxFallback(TestPluginSupport.plugin(null, LOGGER));
    }

    private static RaidMailboxFallback withGateway(RaidMailboxFallback.MailGateway gateway) {
        return new RaidMailboxFallback(LOGGER, gateway);
    }

    @Test
    void buildIdempotencyKeyUsesTheExactStableFormat() {
        assertEquals(
                "raid:p4:run-1:" + PLAYER + ":extract:craft1",
                RaidMailboxFallback.buildIdempotencyKey(
                        "run-1", PLAYER, "extract", "craft1"));
        assertEquals(
                "raid:p4:run-2:" + PLAYER + ":timeout:slot41:rem1",
                RaidMailboxFallback.buildIdempotencyKey(
                        "run-2", PLAYER, "timeout", "slot41:rem1"));
    }

    @Test
    void buildIdempotencyKeyNormalizesNullAndBlankFields() {
        assertEquals(
                "raid:p4:unknown:" + PLAYER + ":extract:slot0",
                RaidMailboxFallback.buildIdempotencyKey(null, PLAYER, null, null));
        assertEquals(
                "raid:p4:unknown:" + PLAYER + ":extract:slot0",
                RaidMailboxFallback.buildIdempotencyKey("   ", PLAYER, "  ", " "));
        assertEquals(
                "raid:p4:unknown:unknown:extract:slot0",
                RaidMailboxFallback.buildIdempotencyKey(null, null, null, null));
        assertEquals(
                "raid:p4:run-3:unknown:timeout:slot0",
                RaidMailboxFallback.buildIdempotencyKey("run-3", null, "timeout", ""));
    }

    @Test
    void deliverByKeyReturnsEveryGatewayOutcome() {
        for (RaidMailboxFallback.DeliveryOutcome expected :
                RaidMailboxFallback.DeliveryOutcome.values()) {
            RaidMailboxFallback fallback =
                    withGateway((player, key, itemB64, count) -> expected);
            assertEquals(expected, fallback.deliverByKey(PLAYER, KEY, B64, 3), expected.name());
        }
    }

    @Test
    void nullGatewayOutcomeAndRuntimeExceptionsBecomeOutcomeUnknown() {
        assertEquals(
                RaidMailboxFallback.DeliveryOutcome.OUTCOME_UNKNOWN,
                withGateway((player, key, itemB64, count) -> null)
                        .deliverByKey(PLAYER, KEY, B64, 3));
        assertEquals(
                RaidMailboxFallback.DeliveryOutcome.OUTCOME_UNKNOWN,
                withGateway(
                                (player, key, itemB64, count) -> {
                                    throw new IllegalStateException("gateway boom");
                                })
                        .deliverByKey(PLAYER, KEY, B64, 3));
        assertEquals(
                RaidMailboxFallback.DeliveryOutcome.OUTCOME_UNKNOWN,
                withGateway(
                                (player, key, itemB64, count) -> {
                                    throw new LinkageError("bridge missing");
                                })
                        .deliverByKey(PLAYER, KEY, B64, 3));
    }

    @Test
    void sameKeyReplayIsIdempotentAtTheGatewayBoundary() {
        List<String> calls = new ArrayList<>();
        Map<String, String> acceptedPayloads = new HashMap<>();
        AtomicInteger commits = new AtomicInteger();
        RaidMailboxFallback.MailGateway gateway =
                (player, key, itemB64, count) -> {
                    String payload = itemB64 + ":" + count;
                    calls.add(key + "|" + payload);
                    if (acceptedPayloads.putIfAbsent(key, payload) == null) {
                        commits.incrementAndGet();
                    }
                    return RaidMailboxFallback.DeliveryOutcome.DELIVERED;
                };
        RaidMailboxFallback fallback = withGateway(gateway);

        assertEquals(
                RaidMailboxFallback.DeliveryOutcome.DELIVERED,
                fallback.deliverByKey(PLAYER, KEY, B64, 3));
        assertEquals(
                RaidMailboxFallback.DeliveryOutcome.DELIVERED,
                fallback.deliverByKey(PLAYER, KEY, B64, 3));

        assertEquals(2, calls.size(), "both sends must be attempted with the same key");
        assertEquals(calls.get(0), calls.get(1), "retry must reuse key + payload + count");
        assertEquals(1, commits.get(), "the gateway must commit only once for the same key");
        assertEquals(B64 + ":3", acceptedPayloads.get(KEY));
    }

    @Test
    void mapErrorCodeDistinguishesDeliveredUnknownAndExplicitRejection() {
        assertEquals(
                RaidMailboxFallback.DeliveryOutcome.DELIVERED,
                RaidMailboxFallback.mapErrorCode(FuguErrorCode.OK));
        assertEquals(
                RaidMailboxFallback.DeliveryOutcome.OUTCOME_UNKNOWN,
                RaidMailboxFallback.mapErrorCode(FuguErrorCode.COMMIT_UNKNOWN));
        assertEquals(
                RaidMailboxFallback.DeliveryOutcome.OUTCOME_UNKNOWN,
                RaidMailboxFallback.mapErrorCode(null));
        for (FuguErrorCode code : FuguErrorCode.values()) {
            if (code == FuguErrorCode.OK || code == FuguErrorCode.COMMIT_UNKNOWN) {
                continue;
            }
            assertEquals(
                    RaidMailboxFallback.DeliveryOutcome.EXPLICIT_REJECTED,
                    RaidMailboxFallback.mapErrorCode(code),
                    code.name());
        }
    }

    @Test
    void invalidInputsRejectWithoutCallingTheGateway() {
        AtomicInteger calls = new AtomicInteger();
        RaidMailboxFallback fallback =
                withGateway(
                        (player, key, itemB64, count) -> {
                            calls.incrementAndGet();
                            return RaidMailboxFallback.DeliveryOutcome.DELIVERED;
                        });

        assertEquals(
                RaidMailboxFallback.DeliveryOutcome.EXPLICIT_REJECTED,
                fallback.deliverByKey(null, KEY, B64, 1));
        assertEquals(
                RaidMailboxFallback.DeliveryOutcome.EXPLICIT_REJECTED,
                fallback.deliverByKey(PLAYER, null, B64, 1));
        assertEquals(
                RaidMailboxFallback.DeliveryOutcome.EXPLICIT_REJECTED,
                fallback.deliverByKey(PLAYER, "  ", B64, 1));
        assertEquals(
                RaidMailboxFallback.DeliveryOutcome.EXPLICIT_REJECTED,
                fallback.deliverByKey(PLAYER, KEY, null, 1));
        assertEquals(
                RaidMailboxFallback.DeliveryOutcome.EXPLICIT_REJECTED,
                fallback.deliverByKey(PLAYER, KEY, "  ", 1));
        assertEquals(
                RaidMailboxFallback.DeliveryOutcome.EXPLICIT_REJECTED,
                fallback.deliverByKey(PLAYER, KEY, B64, 0));
        assertEquals(0, calls.get());
    }

    @Test
    void nullPlayerIsRejectedWithoutTouchingTheItem() {
        assertFalse(fallback().deliverToMailbox(null, "run-1", "extract", 0, null));
    }

    @Test
    void nullPlayerOverloadFailsClosedBeforeAnyServerLookup() {
        assertFalse(
                fallback().deliverOverflow((Player) null, "run-1", "extract", "slot0", null));
    }

    @Test
    void nullItemIsRejectedAndNeverAuthorisesSourceRemoval() {
        assertFalse(fallback().deliverToMailbox(PLAYER, "run-1", "extract", 0, null));
    }

    @Test
    void blankRunIdAndSettlementTypeStillFailClosedOnInvalidInput() {
        assertFalse(fallback().deliverToMailbox(null, "", "", 41, null));
        assertTrue(RaidMailboxFallback.buildIdempotencyKey("", null, "", "").contains(":unknown:"));
    }
}
