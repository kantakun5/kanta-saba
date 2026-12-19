package dev.fugu.api.entitlement;

import dev.fugu.contracts.error.FuguErrorCode;
import java.util.Objects;

/**
 * Verified restore-ledger baseline (B-302): {@code restoreLedgerGeneration} and
 * {@code minCoreOperationsCount} from the claim-proof restore ledger snapshot Core currently
 * verifies against. Callers pass these values back into {@code executeRewardGuarded} so a
 * rolled-back or partially restored Core cannot silently re-issue rewards. {@code ok == false}
 * is fail-closed: no baseline is available and guarded issuance must refuse new rewards.
 */
public record RestoreLedgerBaselineResult(
        FuguErrorCode errorCode,
        boolean ok,
        long restoreLedgerGeneration,
        long minCoreOperationsCount,
        String restoreCheckpointId,
        String detail) {

    public RestoreLedgerBaselineResult {
        Objects.requireNonNull(errorCode, "errorCode");
        if (ok) {
            errorCode = FuguErrorCode.OK;
        } else if (errorCode == FuguErrorCode.OK) {
            errorCode = FuguErrorCode.INTERNAL;
        }
    }

    public static RestoreLedgerBaselineResult ok(
            long restoreLedgerGeneration, long minCoreOperationsCount, String restoreCheckpointId) {
        return new RestoreLedgerBaselineResult(
                FuguErrorCode.OK, true, restoreLedgerGeneration, minCoreOperationsCount, restoreCheckpointId, null);
    }

    public static RestoreLedgerBaselineResult error(FuguErrorCode code) {
        return error(code, null);
    }

    public static RestoreLedgerBaselineResult error(FuguErrorCode code, String detail) {
        Objects.requireNonNull(code, "code");
        return new RestoreLedgerBaselineResult(
                code == FuguErrorCode.OK ? FuguErrorCode.INTERNAL : code, false, 0L, 0L, null, detail);
    }
}
