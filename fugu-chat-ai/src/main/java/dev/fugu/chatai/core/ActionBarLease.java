package dev.fugu.chatai.core;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.api.actionbar.ActionBarStatus;
import dev.fugu.api.actionbar.LeaseToken;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.bukkit.entity.Player;

/**
 * Optional Core-adapter boundary for the B-272 action-bar arbiter (additional-design
 * section 5). This is the ONLY B-270 class that links {@code dev.fugu.api.actionbar} types:
 * startup, commands and basic chat keep working (chat-only) when Core is absent, is an old
 * API, or the service is stopped. The {@link LeaseToken} never leaves this class.
 *
 * <p>Contract: owner {@code FuguChatAi}; acquire at most once per request, only when the
 * verified status is {@code NONE}; every renew (progress or terminal) requires at least 4
 * ticks since the previous send and a monotonic start younger than 30s; a {@code false}
 * renew stops this lease permanently (no re-acquire, no retry) without claiming the bar was
 * not drawn; release only ever tries this lease's own token; empty text is never sent here.
 *
 * <p><strong>Fail-closed by default:</strong> {@link #outboxGateway()} returns a disabled
 * gateway — {@code isFree} is always false and nothing is ever sent — so until the separate
 * B-270 owner-use approval and B-270-specific evidence exist (additional-design section 5,
 * Dot audit P1), production stays chat-only. {@link #outboxGateway(boolean)} exists only as
 * the explicit enablement boundary: pass {@code true} only after that separate approval;
 * tests instead inject a fake {@link Gateway}. Likewise {@link #tryStart} must be called at
 * most once per request by the caller (on the main thread, so the {@code NONE} check and
 * the single {@code acquire} form one continuous section), and only for a request that is
 * still display-valid (same player/connection/generations/permission/consent/deadline);
 * this class cannot re-check those service-level gates.
 *
 * <p>Renew results are server-acceptance signals only, never a render guarantee:
 * {@code renew=true} means the arbiter accepted the send for this token; {@code false}
 * (including local interval/blank/expiry rejections, which never reach the gateway) never
 * proves the client did or did not draw anything.
 */
public final class ActionBarLease {

    /** Gateway seam so L1 tests can fake the verified Core service. */
    public interface Gateway {
        /** True only when the verified same-generation status is {@code NONE}. */
        boolean isFree(Player player);

        Optional<LeaseToken> acquire(Player player, Component firstText, long ttlMs);

        boolean renew(Player player, LeaseToken token, Component text);

        void release(Player player, LeaseToken token);
    }

    public static final String OWNER = "FuguChatAi";
    public static final long MAX_DISPLAY_MS = 30_000L;
    public static final long MIN_RENEW_INTERVAL_TICKS = 4L;

    /** Matches the B-272 arbiter default TTL; never extends the B-270 30s send window. */
    private static final long DEFAULT_TTL_MS = 2_000L;

    private final Gateway gateway;
    private final UUID requestId;
    private final Player player;
    private final LeaseToken token;
    private final long startedNanos;
    private long lastSentTick;
    private boolean stopped;
    private boolean releaseAttempted;

    private ActionBarLease(
            Gateway gateway,
            UUID requestId,
            Player player,
            LeaseToken token,
            long startedNanos,
            long lastSentTick) {
        this.gateway = gateway;
        this.requestId = requestId;
        this.player = player;
        this.token = token;
        this.startedNanos = startedNanos;
        this.lastSentTick = lastSentTick;
    }

    /**
     * Disabled (chat-only) gateway. This is the production default until the separate B-270
     * owner-use approval exists; callers must not expect any bar output from it.
     */
    public static Gateway outboxGateway() {
        return outboxGateway(false);
    }

    /**
     * Real {@code ActionBarOutbox} gateway when {@code ownerUseApproved} is true; the
     * disabled gateway otherwise. Passing {@code true} is the explicit approval boundary —
     * do not wire it in production wiring before the separate approval and B-270-specific
     * evidence required by additional-design section 5 are in place. Core absence, old API
     * ({@link LinkageError}) and unregistered/stopped services all fail closed to chat-only.
     */
    public static Gateway outboxGateway(boolean ownerUseApproved) {
        if (!ownerUseApproved) {
            return new Gateway() {
                @Override
                public boolean isFree(Player player) {
                    return false;
                }

                @Override
                public Optional<LeaseToken> acquire(Player player, Component firstText, long ttlMs) {
                    return Optional.empty();
                }

                @Override
                public boolean renew(Player player, LeaseToken token, Component text) {
                    return false;
                }

                @Override
                public void release(Player player, LeaseToken token) {
                    // Disabled gateway: nothing was acquired, nothing to release.
                }
            };
        }
        return new Gateway() {
            @Override
            public boolean isFree(Player player) {
                if (player == null) {
                    return false;
                }
                try {
                    ActionBarStatus status = ActionBarOutbox.status(player);
                    return status != null && status.state() == ActionBarStatus.State.NONE;
                } catch (LinkageError | RuntimeException ex) {
                    return false;
                }
            }

            @Override
            public Optional<LeaseToken> acquire(Player player, Component firstText, long ttlMs) {
                if (player == null || firstText == null) {
                    return Optional.empty();
                }
                try {
                    Optional<LeaseToken> result =
                            ActionBarOutbox.acquire(OWNER, player, firstText, ttlMs);
                    return result == null ? Optional.empty() : result;
                } catch (LinkageError | RuntimeException ex) {
                    return Optional.empty();
                }
            }

            @Override
            public boolean renew(Player player, LeaseToken token, Component text) {
                if (player == null || token == null || text == null) {
                    return false;
                }
                try {
                    return ActionBarOutbox.renew(player, token, text);
                } catch (LinkageError | RuntimeException ex) {
                    return false;
                }
            }

            @Override
            public void release(Player player, LeaseToken token) {
                if (player == null || token == null) {
                    return;
                }
                try {
                    ActionBarOutbox.release(player, token);
                } catch (LinkageError | RuntimeException ex) {
                    // Release is void/best-effort: never propagate into game logic.
                }
            }
        };
    }

    /**
     * Tries the single initial send for one request. Returns empty (chat-only) when the bar
     * is not verified free, the text is empty, or the gateway refuses.
     *
     * <p>Must be called on the main thread, immediately after the service's display gate
     * passes, and at most once per request: the {@code NONE} verification ({@code isFree})
     * and the one {@code acquire} happen back-to-back here so an existing managed lease is
     * never stolen. A definitely-blank {@code firstText} is rejected before the gateway is
     * consulted at all.
     */
    public static Optional<ActionBarLease> tryStart(
            Gateway gateway,
            UUID requestId,
            Player player,
            Component firstText,
            long currentTick,
            long nowNanos) {
        if (gateway == null || requestId == null || player == null) {
            return Optional.empty();
        }
        if (isDefinitelyBlank(firstText)) {
            return Optional.empty();
        }
        boolean free;
        try {
            free = gateway.isFree(player);
        } catch (LinkageError | RuntimeException ex) {
            return Optional.empty();
        }
        if (!free) {
            return Optional.empty();
        }
        Optional<LeaseToken> token;
        try {
            token = gateway.acquire(player, firstText, DEFAULT_TTL_MS);
        } catch (LinkageError | RuntimeException ex) {
            return Optional.empty();
        }
        if (token == null || token.isEmpty()) {
            return Optional.empty();
        }
        // The initial send is the origin of the renew interval.
        return Optional.of(
                new ActionBarLease(gateway, requestId, player, token.get(), nowNanos, currentTick));
    }

    /**
     * Renews only when held, at least 4 ticks since the last send, and under 30s monotonic.
     *
     * <p>Local rejections never reach the gateway and never send empty text: a blank text or
     * an elapsed 30s window stops this lease permanently; too-early ticks (< 4 since the
     * last send, including the terminal-within-4-ticks case) return {@code false} without
     * stopping, so the caller can simply release its own token. A gateway {@code false}
     * (or a thrown linkage/runtime failure) stops the lease permanently — no re-acquire and
     * no retry — without claiming anything about client rendering.
     */
    public boolean renew(Component text, long currentTick, long nowNanos) {
        if (releaseAttempted || stopped) {
            return false;
        }
        if (isDefinitelyBlank(text)) {
            stopped = true;
            return false;
        }
        long elapsedNanos = nowNanos - startedNanos;
        if (elapsedNanos >= MAX_DISPLAY_MS * 1_000_000L) {
            stopped = true;
            return false;
        }
        if (elapsedNanos < 0L) {
            return false;
        }
        if (currentTick - lastSentTick < MIN_RENEW_INTERVAL_TICKS) {
            return false;
        }
        boolean accepted;
        try {
            accepted = gateway.renew(player, token, text);
        } catch (LinkageError | RuntimeException ex) {
            stopped = true;
            return false;
        }
        if (!accepted) {
            stopped = true;
            return false;
        }
        lastSentTick = currentTick;
        return true;
    }

    /**
     * Tries to release only this lease's own token, at most once. Safe (and a gateway no-op)
     * when repeated, and still attempted after a renew failure stopped the lease.
     */
    public void release() {
        if (releaseAttempted) {
            return;
        }
        releaseAttempted = true;
        stopped = true;
        try {
            gateway.release(player, token);
        } catch (LinkageError | RuntimeException ex) {
            // Void best-effort release: failures never propagate into game logic.
        }
    }

    public boolean isHeld() {
        return !stopped && !releaseAttempted && token != null;
    }

    public UUID requestId() {
        return requestId;
    }

    public Player player() {
        return player;
    }

    /**
     * Blank means: every node is a text component and the concatenated content is empty or
     * whitespace/space-only. Any non-text node (translatable, score, selector, ...) has
     * indeterminate visible content and is sendable, mirroring the B-272 arbiter rule.
     */
    private static boolean isDefinitelyBlank(Component component) {
        if (component == null) {
            return true;
        }
        StringBuilder content = new StringBuilder();
        if (!collectTextOnly(component, content)) {
            return false;
        }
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
}
