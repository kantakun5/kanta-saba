package dev.fugu.trade;

import dev.fugu.api.trade.TradeSessionView;
import java.util.Objects;
import java.util.UUID;

/**
 * Read-only adapter over {@link TradeService}'s in-memory session maps. It never starts, cancels or
 * settles a trade; it only answers whether a new {@code /trade} would be allowed to start.
 */
final class TradeSessionViewImpl implements TradeSessionView {
    private final TradeService service;

    TradeSessionViewImpl(TradeService service) {
        this.service = Objects.requireNonNull(service, "service");
    }

    @Override
    public Status status(UUID viewerId, UUID targetId) {
        if (viewerId == null || targetId == null || viewerId.equals(targetId)) {
            return Status.UNAVAILABLE;
        }
        TradeSession viewerSession = service.sessionOf(viewerId);
        TradeSession targetSession = service.sessionOf(targetId);
        return resolveStatus(viewerId, targetId, viewerSession, targetSession);
    }

    /**
     * Pure phase-to-status mapping over already-fetched sessions (also used by tests, which build
     * real {@link TradeSession}s without a running server). A self-pair or a null id is
     * unavailable. A {@code DONE} session is treated as absent: {@code TradeService.unregister}
     * removes it from the live map, so {@code DONE} only ever appears here defensively.
     */
    static Status resolveStatus(
            UUID viewerId, UUID targetId, TradeSession viewerSession, TradeSession targetSession) {
        if (viewerId == null || targetId == null || viewerId.equals(targetId)) {
            return Status.UNAVAILABLE;
        }
        TradeSession viewer = live(viewerSession);
        TradeSession target = live(targetSession);
        boolean sameSession = viewer != null && viewer.isParticipant(targetId);
        boolean settling = busy(viewer) || busy(target);
        return TradeSessionView.resolve(
                sameSession, viewer != null, target != null, settling);
    }

    private static TradeSession live(TradeSession session) {
        if (session == null || session.phase() == TradeSession.Phase.DONE) {
            return null;
        }
        return session;
    }

    private static boolean busy(TradeSession session) {
        return session != null && isBusyPhase(session.phase());
    }

    /** Settling-side phases: a new trade must not start, and an existing pair must not resume. */
    static boolean isBusyPhase(TradeSession.Phase phase) {
        return phase == TradeSession.Phase.SETTLING
                || phase == TradeSession.Phase.PARTIAL_CAPTURED
                || phase == TradeSession.Phase.CAPTURED;
    }
}
