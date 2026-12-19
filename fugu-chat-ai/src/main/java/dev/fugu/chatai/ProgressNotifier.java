package dev.fugu.chatai;

import dev.fugu.chatai.core.ActionBarLease;
import java.util.UUID;
import org.bukkit.entity.Player;

/**
 * Per-request stage display (design section 3): chat is the standard path and never depends
 * on action-bar arbitration; every chat or bar output is rechecked against the display gate
 * (same player/connection/request/generations/permission/consent/deadline) immediately before
 * sending. Fast answers simply skip unsent stages; stages never delay the answer.
 */
public final class ProgressNotifier {

    public enum Stage {
        ACCEPTED,
        THINKING,
        INVESTIGATING,
        COMPOSING
    }

    /** Revalidation callback supplied by the service; false suppresses all output. */
    public interface DisplayGate {
        boolean canDisplay(Player player, UUID requestId);
    }

    public static final long THINKING_MIN_MS = 300L;
    public static final long INVESTIGATING_MIN_MS = 500L;

    private final ActionBarLease.Gateway actionBarGateway;

    public ProgressNotifier() {
        this(ActionBarLease.outboxGateway());
    }

    public ProgressNotifier(ActionBarLease.Gateway actionBarGateway) {
        this.actionBarGateway = actionBarGateway;
    }

    /** Starts tracking one accepted request and shows the acceptance stage when gated in. */
    public void begin(Player player, UUID requestId, DisplayGate gate) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Shows a progress stage if its minimum display time has passed and the gate allows. */
    public void stage(Player player, UUID requestId, Stage stage, DisplayGate gate) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Sends the final answer (chat splits rechecked per message); the bar renews only in-window. */
    public void complete(Player player, UUID requestId, String answer, DisplayGate gate) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public void fail(Player player, UUID requestId, DisplayGate gate) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Stops one request and tries to release only its own bar token, if any. */
    public void cancel(UUID requestId) {
        // L0 skeleton: no requests are tracked yet.
    }

    /** Stops every request of a disconnecting player. */
    public void cancelPlayer(UUID playerId) {
        // L0 skeleton: no requests are tracked yet.
    }

    /** Read-only snapshot for {@code /ai status}; never mutates leases. */
    public boolean isTracking(UUID requestId) {
        return false;
    }

    public ActionBarLease.Gateway actionBarGateway() {
        return actionBarGateway;
    }
}
