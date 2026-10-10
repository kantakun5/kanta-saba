package dev.fugu.auction;

import java.math.BigDecimal;
import java.util.UUID;

/** Pure auction rules: integer bids, 2% FLOOR, debounce, +15s extension, restart, stable keys. */
public final class AuctionLogic {
    public static final int DEFAULT_TAX_PERCENT = 2;
    public static final long DEFAULT_DEBOUNCE_MS = 500L;
    public static final long DEFAULT_EXTEND_WITHIN_MS = 10_000L;
    public static final long DEFAULT_EXTEND_BY_MS = 15_000L;

    public enum RestartDecision {
        NONE,
        CANCEL,
        SETTLE
    }

    private AuctionLogic() {}

    /** Positive ASCII integer only. Rejects decimals, commas, signs, and Unicode digits. */
    public static Long parseMajor(String text) {
        if (text == null || !text.matches("[1-9][0-9]*")) {
            return null;
        }
        try {
            long value = Long.parseLong(text);
            return value > 0 ? value : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    public static long toMinor(long major, int scale) {
        if (major <= 0) {
            throw new IllegalArgumentException("major");
        }
        int digits = scale < 0 ? 0 : scale;
        long factor = 1L;
        for (int i = 0; i < digits; i++) {
            factor = Math.multiplyExact(factor, 10L);
        }
        return Math.multiplyExact(major, factor);
    }

    public static Long parseBidMinor(String text, int scale, long maxMinor) {
        Long major = parseMajor(text);
        if (major == null) {
            return null;
        }
        try {
            long minor = toMinor(major, scale);
            if (minor <= 0 || minor > maxMinor) {
                return null;
            }
            return minor;
        } catch (ArithmeticException ex) {
            return null;
        }
    }

    public static long taxMinor(long amountMinor, int taxPercent) {
        if (amountMinor <= 0 || taxPercent <= 0) {
            return 0L;
        }
        return Math.multiplyExact(amountMinor, taxPercent) / 100L;
    }

    public static long netMinor(long amountMinor, int taxPercent) {
        if (amountMinor <= 0) {
            return 0L;
        }
        return Math.subtractExact(amountMinor, taxMinor(amountMinor, taxPercent));
    }

    public static String formatMinor(long amountMinor, int scale) {
        if (amountMinor == 0) {
            return "0";
        }
        int digits = Math.max(0, scale);
        return BigDecimal.valueOf(amountMinor, digits).stripTrailingZeros().toPlainString();
    }

    /** True when this attempt is inside the 0.5s window and must be ignored. */
    public static boolean debounced(long lastAcceptedMs, long nowMs, long debounceMs) {
        if (lastAcceptedMs <= 0 || debounceMs <= 0) {
            return false;
        }
        return nowMs - lastAcceptedMs <= debounceMs;
    }

    /**
     * Extend only when the bid is still before the end and the remaining time is within the window.
     * Returns the same end when no extension applies. No cap on consecutive calls.
     */
    public static long applyExtension(long endsAtMs, long nowMs, long withinMs, long byMs) {
        long remaining = endsAtMs - nowMs;
        if (remaining > 0 && remaining <= withinMs && byMs > 0) {
            return endsAtMs + byMs;
        }
        return endsAtMs;
    }

    public static boolean consumeChat(boolean bidding, boolean participant, boolean seller, String text) {
        return bidding && participant && !seller && parseMajor(text) != null;
    }

    /**
     * @return null when the bid may be held, otherwise a stable reason code
     */
    public static String rejectBid(
            boolean seller,
            boolean participant,
            boolean bidding,
            long amountMinor,
            long minMinor,
            long currentHighMinor,
            long lastAcceptedMs,
            long nowMs,
            long debounceMs) {
        if (!bidding) {
            return "closed";
        }
        if (seller) {
            return "seller";
        }
        if (!participant) {
            return "outsider";
        }
        if (debounced(lastAcceptedMs, nowMs, debounceMs)) {
            return "debounce";
        }
        if (amountMinor < minMinor) {
            return "min";
        }
        if (currentHighMinor > 0 && amountMinor <= currentHighMinor) {
            return "low";
        }
        return null;
    }

    /**
     * Deadline passed and a standing hold exists on the same epoch → settle once.
     * Anything else still open (announce, live bidding, no bid, other epoch) → cancel.
     * Money already sunk or captured is finished, even if the epoch changed.
     */
    public static RestartDecision decideRestart(
            AuctionLot.Phase phase,
            long nowMs,
            long bidEndsAtMs,
            boolean hasStandingHold,
            boolean captureDone,
            boolean sinkDone,
            long storedEpoch,
            boolean epochKnown,
            long currentEpoch) {
        if (phase == null || phase == AuctionLot.Phase.SETTLED || phase == AuctionLot.Phase.CANCELLED) {
            return RestartDecision.NONE;
        }
        if (captureDone || sinkDone) {
            return RestartDecision.SETTLE;
        }
        if (phase == AuctionLot.Phase.SETTLING) {
            if (!epochKnown || currentEpoch != storedEpoch) {
                return RestartDecision.CANCEL;
            }
            return RestartDecision.SETTLE;
        }
        boolean deadlinePassed = phase == AuctionLot.Phase.BIDDING && nowMs >= bidEndsAtMs;
        boolean epochOk = epochKnown && currentEpoch == storedEpoch;
        if (deadlinePassed && hasStandingHold && epochOk) {
            return RestartDecision.SETTLE;
        }
        return RestartDecision.CANCEL;
    }

    /** Stable key: auction-{lotId}-{step}. Never include currentTimeMillis. */
    public static String idempotencyKey(UUID lotId, String step) {
        if (lotId == null || step == null || step.isBlank()) {
            throw new IllegalArgumentException("lotId/step");
        }
        return "auction-" + lotId + "-" + step;
    }
}
