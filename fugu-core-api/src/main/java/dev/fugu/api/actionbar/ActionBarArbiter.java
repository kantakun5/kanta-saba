package dev.fugu.api.actionbar;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.bukkit.Bukkit;

/**
 * Main-thread-only lease arbiter over a single {@link ActionBarPublisher} (B-272).
 *
 * <p>State is keyed by the full {@link SessionRef} (player, login generation, enable generation),
 * at most one lease per connection. {@code show}/{@code acquire} publish first and only create a
 * lease (replacing any previous holder) when the publisher returns {@link
 * ActionBarPublishResult#ACCEPTED}; {@link ActionBarPublishResult#NOT_SENT} preserves a
 * still-valid previous lease, while {@link ActionBarPublishResult#UNKNOWN} discards it and marks
 * the session unavailable until a later accepted send or {@link #clear(SessionRef)}. {@code
 * renew} extends the deadline by the TTL remembered at issuance only for the current token inside
 * its deadline after a newly accepted non-blank send. All deadline arithmetic uses the injected
 * monotonic {@code nowMs} supplier; wall-clock time is never consulted.
 *
 * <p>Definitely-blank detection walks the component tree: only {@link TextComponent} nodes with
 * whitespace-only concatenated content are blank. Any other node type (translatable, score,
 * selector, keybind, ...) has indeterminate visible content and is always sendable; components
 * are passed to the publisher unmodified. Every operation checks the injected main-thread
 * supplier before touching state, so off-main calls fail closed without mutating the map.
 */
public final class ActionBarArbiter implements ActionBarService {
    public static final long DEFAULT_DURATION_MS = 2_000L;
    public static final long MIN_DURATION_MS = 100L;
    public static final long MAX_DURATION_MS = 15_000L;

    /** Maximum rendered length of the normalized owner display name. */
    static final int MAX_OWNER_LENGTH = 32;

    private final ActionBarPublisher publisher;
    private final LongSupplier nowMs;
    private final BooleanSupplier mainThread;
    private final long enableGeneration;
    private final Map<SessionRef, SessionState> states = new HashMap<>();
    private long nextLeaseSequence = 1L;
    private volatile boolean invalidated;

    /**
     * Production convenience constructor: Bukkit primary-thread check, enable generation 0.
     * Sessions must carry enable generation 0 to be accepted by this instance.
     */
    public ActionBarArbiter(ActionBarPublisher publisher, LongSupplier nowMs) {
        this(publisher, nowMs, ActionBarArbiter::isBukkitPrimaryThread, 0L);
    }

    /** Full constructor for the Paper service and for unit tests (fake clock / thread checks). */
    public ActionBarArbiter(
            ActionBarPublisher publisher,
            LongSupplier nowMs,
            BooleanSupplier mainThread,
            long enableGeneration) {
        this.publisher = Objects.requireNonNull(publisher, "publisher");
        this.nowMs = Objects.requireNonNull(nowMs, "nowMs");
        this.mainThread = Objects.requireNonNull(mainThread, "mainThread");
        this.enableGeneration = enableGeneration;
    }

    public static long clampTtlMs(long ttlMs) {
        return Math.max(MIN_DURATION_MS, Math.min(MAX_DURATION_MS, ttlMs));
    }

    static boolean isBukkitPrimaryThread() {
        try {
            return Bukkit.isPrimaryThread();
        } catch (RuntimeException ex) {
            // No server (unit tests without injection): fail closed, never assume main.
            return false;
        }
    }

    /**
     * True only when every node is a {@link TextComponent} and the concatenated text content is
     * empty or whitespace-only. Any non-text node makes the visible content indeterminate.
     */
    static boolean isDefinitelyBlank(Component component) {
        if (component == null) {
            return true;
        }
        StringBuilder content = new StringBuilder();
        if (!collectTextOnly(component, content)) {
            return false;
        }
        // String.isBlank() misses NBSP and other space chars, so check both predicates.
        return content
                .toString()
                .codePoints()
                .allMatch(cp -> Character.isWhitespace(cp) || Character.isSpaceChar(cp));
    }

    private static boolean collectTextOnly(Component component, StringBuilder out) {
        if (!(component instanceof TextComponent text)) {
            return false;
        }
        String textContent = text.content();
        if (textContent != null) {
            out.append(textContent);
        }
        for (Component child : component.children()) {
            if (!collectTextOnly(child, out)) {
                return false;
            }
        }
        return true;
    }

    /** Null/blank owners become {@code "unknown"}; display names are trimmed and truncated. */
    static String normalizeOwner(String owner) {
        if (owner == null || owner.isBlank()) {
            return "unknown";
        }
        String trimmed = owner.strip();
        return trimmed.length() <= MAX_OWNER_LENGTH
                ? trimmed
                : trimmed.substring(0, MAX_OWNER_LENGTH);
    }

    @Override
    public Optional<LeaseToken> show(String owner, SessionRef session, Component text, long ttlMs) {
        return publishNewLease(owner, session, text, ttlMs);
    }

    @Override
    public Optional<LeaseToken> acquire(
            String owner, SessionRef session, Component firstText, long ttlMs) {
        return publishNewLease(owner, session, firstText, ttlMs);
    }

    private Optional<LeaseToken> publishNewLease(
            String owner, SessionRef session, Component text, long ttlMs) {
        if (invalidated || session == null || session.enableGeneration() != enableGeneration) {
            return Optional.empty();
        }
        if (!mainThread.getAsBoolean()) {
            return Optional.empty();
        }
        if (isDefinitelyBlank(text)) {
            return Optional.empty();
        }
        long clampedTtl = clampTtlMs(ttlMs);
        String normalizedOwner = normalizeOwner(owner);
        ActionBarPublishResult result = publishSafely(session, text);
        long now = nowMs.getAsLong();
        if (result == ActionBarPublishResult.ACCEPTED) {
            LeaseToken token = LeaseToken.issue(session, normalizedOwner);
            SessionState state = states.computeIfAbsent(session, key -> new SessionState());
            state.owner = normalizedOwner;
            state.token = token;
            state.leaseId = "L-" + (nextLeaseSequence++);
            state.ttlMs = clampedTtl;
            state.expiresAtMs = saturatingAdd(now, clampedTtl);
            state.unavailable = false;
            return Optional.of(token);
        }
        if (result == ActionBarPublishResult.UNKNOWN) {
            SessionState state = states.computeIfAbsent(session, key -> new SessionState());
            state.clearLease();
            state.unavailable = true;
            return Optional.empty();
        }
        // NOT_SENT: keep a still-valid previous lease; prune it only if already expired.
        SessionState existing = states.get(session);
        if (existing != null) {
            pruneIfExpired(existing, now);
            cleanupIfEmpty(session, existing);
        }
        return Optional.empty();
    }

    @Override
    public boolean renew(SessionRef session, LeaseToken lease, Component text) {
        if (invalidated || session == null || lease == null) {
            return false;
        }
        if (session.enableGeneration() != enableGeneration
                || lease.enableGeneration() != enableGeneration) {
            return false;
        }
        if (!mainThread.getAsBoolean()) {
            return false;
        }
        if (isDefinitelyBlank(text)) {
            return false;
        }
        SessionState state = states.get(session);
        if (state == null || state.token == null) {
            return false;
        }
        if (!lease.equals(state.token) || !lease.matchesSession(session)) {
            return false;
        }
        long now = nowMs.getAsLong();
        if (now >= state.expiresAtMs) {
            state.clearLease();
            cleanupIfEmpty(session, state);
            return false;
        }
        ActionBarPublishResult result = publishSafely(session, text);
        if (result == ActionBarPublishResult.ACCEPTED) {
            // Re-read the clock after publishing: if the old deadline passed during the
            // send, the lease is gone and must not be reported renewed with a stale now.
            long nowAfterPublish = nowMs.getAsLong();
            if (nowAfterPublish >= state.expiresAtMs) {
                state.clearLease();
                cleanupIfEmpty(session, state);
                return false;
            }
            state.expiresAtMs = saturatingAdd(nowAfterPublish, state.ttlMs);
            return true;
        }
        if (result == ActionBarPublishResult.UNKNOWN) {
            state.clearLease();
            state.unavailable = true;
        }
        return false;
    }

    @Override
    public void release(SessionRef session, LeaseToken lease) {
        if (invalidated || session == null || lease == null) {
            return;
        }
        if (!mainThread.getAsBoolean()) {
            return;
        }
        SessionState state = states.get(session);
        if (state == null || state.token == null) {
            return;
        }
        if (!lease.equals(state.token) || !lease.matchesSession(session)) {
            return;
        }
        // A live token and the unavailable flag never coexist, so the entry can go entirely.
        states.remove(session);
    }

    @Override
    public void clear(SessionRef session) {
        if (session == null) {
            return;
        }
        if (!mainThread.getAsBoolean()) {
            return;
        }
        // Keyed by the full SessionRef: clearing a departed login generation cannot
        // touch a reconnected session of the same player.
        states.remove(session);
    }

    @Override
    public ActionBarStatus status(SessionRef session) {
        if (session == null || invalidated) {
            return ActionBarStatus.unavailable();
        }
        if (session.enableGeneration() != enableGeneration) {
            return ActionBarStatus.unavailable();
        }
        if (!mainThread.getAsBoolean()) {
            return ActionBarStatus.unavailable();
        }
        SessionState state = states.get(session);
        if (state == null) {
            return ActionBarStatus.none();
        }
        if (state.unavailable) {
            return ActionBarStatus.unavailable();
        }
        if (state.token == null) {
            return ActionBarStatus.none();
        }
        long now = nowMs.getAsLong();
        if (now >= state.expiresAtMs) {
            state.clearLease();
            states.remove(session);
            return ActionBarStatus.none();
        }
        return ActionBarStatus.active(state.owner, state.leaseId, state.expiresAtMs - now);
    }

    /**
     * Stops accepting leases and drops all state (plugin disable). Afterwards every operation
     * fails closed and {@link #status} reports {@link ActionBarStatus.State#UNAVAILABLE}.
     *
     * <p>The disable path is assumed to run on the main thread, but calling this off-main is
     * safe-side: the volatile {@code invalidated} flag is always set, while the state map is
     * only mutated after the main-thread check passes. An off-main call therefore never mutates
     * state concurrently, and every subsequent operation is rejected by the flag alone.
     */
    public void invalidateAll() {
        invalidated = true;
        if (mainThread.getAsBoolean()) {
            states.clear();
        }
    }

    public boolean isInvalidated() {
        return invalidated;
    }

    public long enableGeneration() {
        return enableGeneration;
    }

    private ActionBarPublishResult publishSafely(SessionRef session, Component text) {
        ActionBarPublishResult result;
        try {
            result = publisher.publish(session, text);
        } catch (RuntimeException ex) {
            return ActionBarPublishResult.UNKNOWN;
        }
        return result == null ? ActionBarPublishResult.UNKNOWN : result;
    }

    private static void pruneIfExpired(SessionState state, long now) {
        if (state.token != null && now >= state.expiresAtMs) {
            state.clearLease();
        }
    }

    private void cleanupIfEmpty(SessionRef session, SessionState state) {
        if (state.token == null && !state.unavailable) {
            states.remove(session);
        }
    }

    private static long saturatingAdd(long left, long right) {
        long result = left + right;
        if (((left ^ result) & (right ^ result)) < 0L) {
            return right > 0L ? Long.MAX_VALUE : Long.MIN_VALUE;
        }
        return result;
    }

    private static final class SessionState {
        private String owner;
        private LeaseToken token;
        private String leaseId;
        private long ttlMs;
        private long expiresAtMs;
        private boolean unavailable;

        private void clearLease() {
            owner = null;
            token = null;
            leaseId = null;
            ttlMs = 0L;
            expiresAtMs = 0L;
        }
    }
}
