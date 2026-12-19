package dev.fugu.chatai.core;

import dev.fugu.api.actionbar.LeaseToken;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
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
 * Until the separate B-270 owner-use approval and evidence exist, callers stay chat-only.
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

    private final Gateway gateway;
    private final UUID requestId;
    private final Player player;
    private final LeaseToken token;
    private final long startedNanos;

    private ActionBarLease(Gateway gateway, UUID requestId, Player player, LeaseToken token, long startedNanos) {
        this.gateway = gateway;
        this.requestId = requestId;
        this.player = player;
        this.token = token;
        this.startedNanos = startedNanos;
    }

    /** Fail-closed stub gateway for L0; L1 wires the real {@code ActionBarOutbox} gateway. */
    public static Gateway outboxGateway() {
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
                // Fail-closed no-op in the L0 stub gateway.
            }
        };
    }

    /**
     * Tries the single initial send for one request. Returns empty (chat-only) when the bar is
     * not verified free, the text is empty, or the gateway refuses. L1 implements the
     * same-main-thread, same-generation rules.
     */
    public static Optional<ActionBarLease> tryStart(
            Gateway gateway,
            UUID requestId,
            Player player,
            Component firstText,
            long currentTick,
            long nowNanos) {
        // L0 skeleton: fail closed to chat-only.
        return Optional.empty();
    }

    /** Renews only when held, at least 4 ticks since the last send, and under 30s monotonic. */
    public boolean renew(Component text, long currentTick, long nowNanos) {
        return false;
    }

    /** Tries to release only this lease's own token. Safe to call repeatedly. */
    public void release() {
        // L0 skeleton: no Core lease is ever held here.
    }

    public boolean isHeld() {
        return false;
    }

    public UUID requestId() {
        return requestId;
    }

    public Player player() {
        return player;
    }
}
