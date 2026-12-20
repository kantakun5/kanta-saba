package dev.fugu.core.entitlement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.entitlement.RestoreLedgerBaselineRequest;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.core.B238ClaimTestSupport;
import dev.fugu.core.FuguCore;
import org.junit.jupiter.api.Test;

/**
 * B-302 patrol A: {@code EntitlementService.restoreLedgerBaseline} — the verified
 * restore-ledger generation/minimum L1 passes back into {@code executeRewardGuarded}.
 */
class RestoreLedgerBaselineTest {
    private static final PlayerId PLAYER = new PlayerId("00000000-0000-0000-0000-0000000000d9");
    private static final DeploymentId DEPLOYMENT = new DeploymentId("dep-baseline-test");

    private static ControlContext activate(FuguCore core, B238ClaimTestSupport.FakeJournalReader reader) {
        ControlContext ctx = B238ClaimTestSupport.activate(core, DEPLOYMENT, 1L);
        if (reader != null) {
            core.setClaimProofJournalReader(reader);
            ((EntitlementCore) core.entitlements()).setClaimProofJournalReader(reader);
        }
        B238ClaimTestSupport.joinPlayer(core, PLAYER);
        core.setAllowUnsealedItemPayloadForTesting(true);
        return ctx;
    }

    @Test
    void baselineReturnsVerifiedGenerationAndMinimum() {
        try (FuguCore core = FuguCore.openInMemory()) {
            var reader = new B238ClaimTestSupport.FakeJournalReader();
            ControlContext ctx = activate(core, reader);

            var result = core.entitlements().restoreLedgerBaseline(new RestoreLedgerBaselineRequest(ctx));
            assertTrue(result.ok());
            assertEquals(FuguErrorCode.OK, result.errorCode());
            assertEquals(1L, result.restoreLedgerGeneration());
            assertEquals(0L, result.minCoreOperationsCount());
            assertEquals(B238ClaimTestSupport.CHECKPOINT, result.restoreCheckpointId());
        }
    }

    @Test
    void baselinePropagatesLedgerMinimumOnceOperationsReachIt() {
        try (FuguCore core = FuguCore.openInMemory()) {
            var reader = new B238ClaimTestSupport.FakeJournalReader();
            reader.minOps = 2L;
            ControlContext ctx = activate(core, reader);
            // Two committed operations move the Core count to the ledger minimum.
            for (int i = 0; i < 2; i++) {
                var reward = core.operations().executeReward(new OperationService.RewardOperationRequest(
                        new IdempotencyKey("baseline-fill-" + i), PLAYER,
                        Money.ofMinor(new CurrencyId("fugu_coin"), 0L), "item", "{}", ctx));
                assertEquals(FuguErrorCode.OK, reward.errorCode());
            }

            var result = core.entitlements().restoreLedgerBaseline(new RestoreLedgerBaselineRequest(ctx));
            assertTrue(result.ok());
            assertEquals(2L, result.minCoreOperationsCount());
            assertEquals(1L, result.restoreLedgerGeneration());
        }
    }

    @Test
    void baselineFailsClosedWhenReaderNotInjected() {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, null);

            var result = core.entitlements().restoreLedgerBaseline(new RestoreLedgerBaselineRequest(ctx));
            assertFalse(result.ok());
            assertEquals(FuguErrorCode.INTERNAL, result.errorCode());
            assertEquals(0L, result.restoreLedgerGeneration());
            assertNull(result.restoreCheckpointId());
        }
    }

    @Test
    void baselineFailsClosedWhenVerificationFails() {
        try (FuguCore core = FuguCore.openInMemory()) {
            var reader = new B238ClaimTestSupport.FakeJournalReader();
            reader.ok = false;
            ControlContext ctx = activate(core, reader);

            var result = core.entitlements().restoreLedgerBaseline(new RestoreLedgerBaselineRequest(ctx));
            assertFalse(result.ok());
            assertEquals(FuguErrorCode.INTERNAL, result.errorCode());
            assertEquals(0L, result.restoreLedgerGeneration());
            assertEquals(0L, result.minCoreOperationsCount());
        }
    }
}
