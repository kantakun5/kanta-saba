package dev.fugu.api.trade;

import java.util.UUID;

/**
 * Minimal read-only view of FuguTrade's in-memory sessions for the B-135 trade entry (read only;
 * no hold/capture/settlement API).
 *
 * <p>FuguTrade registers one implementation in Bukkit Services. Core checks {@link #status} before
 * dispatching {@code /trade}, and checks it again after dispatch to report success only when a
 * session between the two players actually exists.
 */
public interface TradeSessionView {
    enum Status {
        /** No session for either player. */
        AVAILABLE,
        /** A session between this exact pair already exists; {@code /trade} resumes/opens it. */
        RESUME,
        VIEWER_BUSY,
        TARGET_BUSY,
        BOTH_BUSY,
        /** One of the sessions is settling (or captured); the new trade must not start. */
        SETTLING,
        /** FuguTrade did not provide the view. */
        UNAVAILABLE
    }

    /** @return the current status for starting/resuming a trade between viewer and target. */
    Status status(UUID viewerId, UUID targetId);

    /**
     * Pure resolution used by the FuguTrade implementation and by tests.
     *
     * @param sameSession a session between this exact pair exists
     * @param viewerHasSession the viewer is in any session
     * @param targetHasSession the target is in any session
     * @param settling one of the involved sessions is SETTLING/CAPTURED
     */
    static Status resolve(
            boolean sameSession,
            boolean viewerHasSession,
            boolean targetHasSession,
            boolean settling) {
        if (sameSession) {
            return settling ? Status.SETTLING : Status.RESUME;
        }
        if (settling) {
            return Status.SETTLING;
        }
        if (viewerHasSession && targetHasSession) {
            return Status.BOTH_BUSY;
        }
        if (viewerHasSession) {
            return Status.VIEWER_BUSY;
        }
        if (targetHasSession) {
            return Status.TARGET_BUSY;
        }
        return Status.AVAILABLE;
    }
}
