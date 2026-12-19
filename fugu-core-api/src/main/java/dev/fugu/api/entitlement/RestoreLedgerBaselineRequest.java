package dev.fugu.api.entitlement;

import dev.fugu.contracts.control.ControlContext;
import java.util.Objects;

/** Read-only restore-ledger baseline query (B-302 L0 patrol A): the verified generation and
 * minimum Core operations count a guarded {@code minion_reward} issuance must match. */
public record RestoreLedgerBaselineRequest(ControlContext controlContext) {

    public RestoreLedgerBaselineRequest {
        Objects.requireNonNull(controlContext, "controlContext");
    }
}
