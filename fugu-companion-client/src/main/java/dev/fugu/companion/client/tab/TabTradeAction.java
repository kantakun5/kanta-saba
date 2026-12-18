package dev.fugu.companion.client.tab;

import java.util.UUID;

/**
 * UX pre-checks for the trade button and the pay entry (B-135 §6.3 / §6.4).
 *
 * <p>The server re-checks everything: the client's only job is to avoid offering an action that is
 * obviously impossible (offline, self, stale) and to never show "accepted" before the server says so.
 * Plugin availability and permission are not knowable on the client; the caller passes them in so
 * the rule is testable, and the real button relies on the server's answer for those two.
 */
public final class TabTradeAction {
    public static final long MAX_DETAIL_AGE_MS = TabResponseInbox.CACHE_MS;

    public enum Reason {
        OK,
        NO_TARGET,
        SELF,
        OFFLINE,
        STALE,
        PLUGIN_UNAVAILABLE,
        NO_PERMISSION
    }

    public record Decision(Reason reason) {
        public boolean allowed() {
            return reason == Reason.OK;
        }
    }

    public enum PayReason {
        READY,
        NO_TARGET,
        SELF,
        SERVICE_UNAVAILABLE
    }

    public record PayEntry(boolean available, String label, PayReason reason) {}

    private TabTradeAction() {}

    public static Decision validate(
            TabDetail detail,
            UUID viewerId,
            boolean pluginEnabled,
            boolean permission,
            long detailAgeMs,
            long maxAgeMs) {
        if (detail == null || viewerId == null) {
            return new Decision(Reason.NO_TARGET);
        }
        if (detail.playerId().equals(viewerId)) {
            return new Decision(Reason.SELF);
        }
        if (!detail.online() || !detail.tradeEligible(viewerId)) {
            return new Decision(Reason.OFFLINE);
        }
        // Age is measured on the client clock only; the server's builtAt is never compared to it.
        if (maxAgeMs >= 0L && (detailAgeMs < 0L || detailAgeMs > maxAgeMs)) {
            return new Decision(Reason.STALE);
        }
        if (!pluginEnabled) {
            return new Decision(Reason.PLUGIN_UNAVAILABLE);
        }
        if (!permission) {
            return new Decision(Reason.NO_PERMISSION);
        }
        return new Decision(Reason.OK);
    }

    /**
     * The pay entry only navigates into B-136's existing {@code /pay} flow: intent creation, a
     * 3-second delay, then the player's final confirmation GUI. The client never transfers money and
     * never searches accounts. Until the server's command tree advertises {@code /pay}, the entry is
     * disabled and says so; offline targets are still distinguished from "no such target" because
     * the server's directory decides whether an offline player can be paid. This helper only
     * reflects the caller's {@code payCommandAvailable} argument (retained for Phase 2); in B-215R
     * Phase 1 {@link TabOverlayState} always passes {@code false} via {@code payUsable()}.
     */
    public static PayEntry payEntry(
            TabDetail detail, UUID viewerId, boolean payCommandAvailable) {
        if (detail == null || viewerId == null) {
            return new PayEntry(false, "送金画面へ", PayReason.NO_TARGET);
        }
        if (detail.playerId().equals(viewerId)) {
            return new PayEntry(false, "送金画面へ", PayReason.SELF);
        }
        if (!payCommandAvailable) {
            return new PayEntry(
                    false,
                    detail.online() ? "送金画面へ（未対応）" : "送金画面へ（オフライン・未対応）",
                    PayReason.SERVICE_UNAVAILABLE);
        }
        return new PayEntry(true, "送金画面へ", PayReason.READY);
    }

    public static String payReasonText(PayReason reason) {
        return switch (reason) {
            case READY -> "";
            case NO_TARGET -> "相手が選ばれていません";
            case SELF -> "自分には送金できません";
            case SERVICE_UNAVAILABLE -> TabPayEntry.UNAVAILABLE_NOTE;
        };
    }
}
