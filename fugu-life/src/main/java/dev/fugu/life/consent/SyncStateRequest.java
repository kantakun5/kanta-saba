package dev.fugu.life.consent;

import java.util.Objects;
import java.util.UUID;

/**
 * FLK1 0x0A SYNC_STATE_REQUEST (spec 3.6.2/3.6.5): read-only re-synchronisation.
 * Scope 1=FULL_UI_AND_CONSENT, 2=HUD_ONLY, 3=ACTIVE_CONSENTS_ONLY.
 */
public record SyncStateRequest(UUID callerUuid, long sessionGen, long worldTransitionGen,
                               int syncScope) {

    public SyncStateRequest {
        Objects.requireNonNull(callerUuid, "callerUuid");
        if (sessionGen < 1 || worldTransitionGen < 1 || syncScope < 1 || syncScope > 3) {
            throw new IllegalArgumentException("sync request fields invalid");
        }
    }
}
