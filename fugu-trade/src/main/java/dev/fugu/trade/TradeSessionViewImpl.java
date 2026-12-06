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
        if (viewerId == null || targetId == null) {
            return Status.UNAVAILABLE;
        }
        TradeSession viewerSession = service.sessionOf(viewerId);
        TradeSession targetSession = service.sessionOf(targetId);
        boolean sameSession =
                viewerSession != null && viewerSession.isParticipant(targetId);
        boolean settling = busy(viewerSession) || busy(targetSession);
        return TradeSessionView.resolve(
                sameSession, viewerSession != null, targetSession != null, settling);
    }

    private static boolean busy(TradeSession session) {
        if (session == null) {
            return false;
        }
        TradeSession.Phase phase = session.phase();
        return phase == TradeSession.Phase.SETTLING || phase == TradeSession.Phase.CAPTURED;
    }
}
