package dev.fugu.api.actionbar;

import java.util.Optional;
import net.kyori.adventure.text.Component;

/**
 * Shared action-bar arbitration service (B-272). At most one lease exists per {@link SessionRef};
 * a newly accepted {@code show}/{@code acquire} replaces the previous holder (last-wins).
 *
 * <p>All operations are main-thread confined: calls from any other thread send nothing and fail
 * ({@code Optional.empty()} / {@code false} / no-op / {@link ActionBarStatus.State#UNAVAILABLE}).
 * Definitely-blank text ({@code null}, empty, or whitespace-only text components) is never sent
 * and never changes an existing lease; components whose visible content cannot be determined
 * locally (translatable, score, selector, keybind, ...) are always treated as sendable and are
 * passed through unmodified. Lease expiry sends no clearing packet; the client fades naturally.
 *
 * <p>{@code show}/{@code acquire} create a lease only when the publisher accepted the first
 * send. {@link ActionBarPublishResult#NOT_SENT} keeps a still-valid previous lease, while {@link
 * ActionBarPublishResult#UNKNOWN} discards the previous lease and marks the session {@link
 * ActionBarStatus.State#UNAVAILABLE} until a new accepted send (or {@link #clear}) resolves it.
 * {@code renew} succeeds only for the current token inside its deadline with a newly accepted
 * non-blank send, extending the deadline by the TTL remembered at issuance (clamped to
 * 100..15,000 ms). {@code clear} removes exactly the given connection generation and is reserved
 * for FuguCore login-lifecycle handling.
 */
public interface ActionBarService {
    Optional<LeaseToken> show(String owner, SessionRef session, Component text, long ttlMs);

    Optional<LeaseToken> acquire(String owner, SessionRef session, Component firstText, long ttlMs);

    boolean renew(SessionRef session, LeaseToken lease, Component text);

    void release(SessionRef session, LeaseToken lease);

    void clear(SessionRef session);

    ActionBarStatus status(SessionRef session);
}
