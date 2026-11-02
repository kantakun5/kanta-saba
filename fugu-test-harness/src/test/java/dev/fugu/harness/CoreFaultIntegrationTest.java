package dev.fugu.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.core.FuguCore;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Fault/duplicate-submit behavior against the real headless Core, not a mock supplier. */
class CoreFaultIntegrationTest {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final PlayerId PLAYER = new PlayerId("fault-integration-player");
    private static final DeploymentId DEPLOYMENT = new DeploymentId("fault-integration-dep");
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");

    @Test
    void crashBeforeCommitDoesNotCreditAndRetryCreditsOnce() {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core);
            FaultInjection faults = new FaultInjection();

            faults.armCrashBeforeCommit();
            assertThrows(
                    FaultInjection.SimulatedCrashBeforeCommitException.class,
                    () -> faults.runSubmit(() -> post(core, ctx, "fault-crash-1", 100L)));
            assertEquals(0L, balance(core, ctx));

            CurrencyService.PostingResult retry =
                    faults.runSubmit(() -> post(core, ctx, "fault-crash-1", 100L));
            assertEquals(FuguErrorCode.OK, retry.errorCode());
            assertEquals(100L, balance(core, ctx));
        }
    }

    @Test
    void duplicateSubmitKeepsOneIdempotentPosting() {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core);
            FaultInjection faults = new FaultInjection();
            faults.armDuplicateSubmit(3);
            AtomicInteger calls = new AtomicInteger();

            CurrencyService.PostingResult result =
                    faults.runSubmit(
                            () -> {
                                calls.incrementAndGet();
                                return post(core, ctx, "fault-duplicate-1", 100L);
                            });
            assertEquals(3, calls.get());
            assertEquals(FuguErrorCode.OK, result.errorCode());
            assertEquals(100L, balance(core, ctx));
        }
    }

    private static CurrencyService.PostingResult post(
            FuguCore core, ControlContext ctx, String key, long minor) {
        return core.currency()
                .postSourceReward(
                        new CurrencyService.PostingRequest(
                                new IdempotencyKey(key),
                                PLAYER,
                                UNUSED_SINK,
                                Money.ofMinor(COIN, minor),
                                ctx,
                                "fault_integration"));
    }

    private static long balance(FuguCore core, ControlContext ctx) {
        CurrencyService.BalanceResult result =
                core.currency()
                        .getBalance(
                                new CurrencyService.BalanceRequest(PLAYER, COIN, ctx));
        assertEquals(FuguErrorCode.OK, result.errorCode());
        return result.balance().orElseThrow().amountMinor();
    }

    private static ControlContext activate(FuguCore core) {
        ControlPlaneService.AdoptResult adopted =
                core.controlPlane()
                        .adoptContract(
                                new ControlPlaneService.AdoptRequest(DEPLOYMENT, 1L, true));
        assertEquals(FuguErrorCode.OK, adopted.errorCode());
        return adopted.adoptedContext();
    }
}
