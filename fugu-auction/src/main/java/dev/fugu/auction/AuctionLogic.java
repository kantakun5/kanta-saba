package dev.fugu.auction;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/** Pure auction rules: integer bids, 2% FLOOR, debounce, +15s extension, restart, stable keys. */
public final class AuctionLogic {
    public static final int DEFAULT_TAX_PERCENT = 2;

    /** Same sentence as the /trade tax lore. Shown under the auction tax line. */
    public static final String TAX_DESTINATION = "税の半分は国庫へ、半分は消える";

    public static final long DEFAULT_DEBOUNCE_MS = 500L;
    public static final long DEFAULT_EXTEND_WITHIN_MS = 10_000L;
    public static final long DEFAULT_EXTEND_BY_MS = 15_000L;
    public static final int DEFAULT_MAX_EXTENSIONS = 5;

    public enum RestartDecision {
        NONE,
        CANCEL,
        SETTLE
    }

    /** How a chat line should be treated during bidding. */
    public enum ChatKind {
        /** Positive ASCII integer, eligible to bid. */
        BID,
        /** Digits mixed with spaces, commas, dots, or symbols. Not ordinary chat. */
        MALFORMED,
        /** Ordinary chat, including words that happen to contain a number. */
        PLAIN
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
        if (amountMinor <= 0) {
            return 0L;
        }
        int pct = TaxSplit.clampPercent(taxPercent);
        if (pct <= 0) {
            return 0L;
        }
        return BigInteger.valueOf(amountMinor)
                .multiply(BigInteger.valueOf(pct))
                .divide(BigInteger.valueOf(100L))
                .longValueExact();
    }

    public static long netMinor(long amountMinor, int taxPercent) {
        if (amountMinor <= 0) {
            return 0L;
        }
        return Math.subtractExact(amountMinor, taxMinor(amountMinor, taxPercent));
    }

    /** Treasury share of an already-floored tax. Odd minor stays with {@link #burnMinor}. */
    public static long treasuryMinor(long tax, int treasurySharePercent) {
        return TaxSplit.Shares.of(tax, treasurySharePercent).treasuryMinor();
    }

    public static long burnMinor(long tax, int treasurySharePercent) {
        return TaxSplit.Shares.of(tax, treasurySharePercent).burnMinor();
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

    /**
     * Extend up to {@code maxExtensions} times when the bid falls inside the extension window.
     * A negative {@code maxExtensions} leaves extensions uncapped.
     */
    public static long applyExtension(
            long endsAtMs, long nowMs, long withinMs, long byMs, int extensionCount, int maxExtensions) {
        if (maxExtensions >= 0 && extensionCount >= maxExtensions) {
            return endsAtMs;
        }
        return applyExtension(endsAtMs, nowMs, withinMs, byMs);
    }

    /**
     * BID for {@code 25}. MALFORMED for {@code ２５}, {@code 2.5}, {@code 1,000}, {@code 25!}.
     * PLAIN for ordinary speech such as {@code 25 だよ}.
     */
    public static ChatKind classifyChat(String text) {
        if (parseMajor(text) != null) {
            return ChatKind.BID;
        }
        if (text == null || text.isEmpty()) {
            return ChatKind.PLAIN;
        }
        boolean numeric = false;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (!isNumberPiece(cp)) {
                return ChatKind.PLAIN;
            }
            int type = Character.getType(cp);
            if (Character.isDigit(cp) || type == Character.OTHER_NUMBER) {
                numeric = true;
            }
        }
        return numeric ? ChatKind.MALFORMED : ChatKind.PLAIN;
    }

    /**
     * Cancel a participant's or the seller's number-like line so it does not enter public chat.
     * Outsiders and ordinary sentences stay in chat.
     */
    public static boolean consumeChat(boolean bidding, boolean participant, boolean seller, String text) {
        if (!bidding) {
            return false;
        }
        ChatKind kind = classifyChat(text);
        if (kind == ChatKind.PLAIN) {
            return false;
        }
        return participant || seller;
    }

    /** True when a global high-bid line may be sent. A non-positive last time means "never sent". */
    public static boolean highAnnounceDue(long lastAtMs, long nowMs, long gapMs) {
        if (lastAtMs <= 0L || gapMs <= 0L) {
            return true;
        }
        return nowMs - lastAtMs >= gapMs;
    }

    /** Whole coins with US grouping: 1000 → {@code 1,000}. Fractional amounts keep scale digits. */
    public static String formatGroupedNumber(long minor, int scale) {
        int digits = Math.max(0, scale);
        long factor = pow10(digits);
        if (minor % factor == 0L) {
            return String.format(Locale.US, "%,d", minor / factor);
        }
        return formatExactNumber(minor, scale);
    }

    /** Always {@code scale} fraction digits: 490 at scale 2 → {@code 4.90}. */
    public static String formatExactNumber(long minor, int scale) {
        int digits = Math.max(0, scale);
        return BigDecimal.valueOf(minor, digits).toPlainString();
    }

    public static String formatBidCoins(long minor, int scale) {
        return formatGroupedNumber(minor, scale) + "コイン";
    }

    public static String formatSettleCoins(long minor, int scale) {
        return formatExactNumber(minor, scale) + "コイン";
    }

    /** Remaining time as {@code m:ss}, rounding up partial seconds so a fresh 2:00 stays 2:00. */
    public static String formatClock(long remainingMs) {
        long sec = (Math.max(0L, remainingMs) + 999L) / 1000L;
        long min = sec / 60L;
        long s = sec % 60L;
        return min + ":" + (s < 10 ? "0" : "") + s;
    }

    /** Announce lead-in: {@code 2分}, {@code 1分20秒}, or {@code 20秒}. */
    public static String formatLead(long durationMs) {
        long sec = Math.max(1L, (Math.max(0L, durationMs) + 999L) / 1000L);
        long min = sec / 60L;
        long s = sec % 60L;
        if (min > 0 && s == 0) {
            return min + "分";
        }
        if (min > 0) {
            return min + "分" + s + "秒";
        }
        return sec + "秒";
    }

    private static boolean isNumberPiece(int cp) {
        if (Character.isDigit(cp) || Character.getType(cp) == Character.OTHER_NUMBER) {
            return true;
        }
        if (Character.isWhitespace(cp)) {
            return true;
        }
        return switch (Character.getType(cp)) {
            case Character.DASH_PUNCTUATION,
                    Character.START_PUNCTUATION,
                    Character.END_PUNCTUATION,
                    Character.CONNECTOR_PUNCTUATION,
                    Character.OTHER_PUNCTUATION,
                    Character.INITIAL_QUOTE_PUNCTUATION,
                    Character.FINAL_QUOTE_PUNCTUATION,
                    Character.MATH_SYMBOL,
                    Character.CURRENCY_SYMBOL,
                    Character.MODIFIER_SYMBOL,
                    Character.OTHER_SYMBOL -> true;
            default -> false;
        };
    }

    private static long pow10(int digits) {
        long factor = 1L;
        for (int i = 0; i < digits; i++) {
            factor = Math.multiplyExact(factor, 10L);
        }
        return factor;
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

    /**
     * Rejects /auction sell until startup recovery finishes, while store is unreadable or busy,
     * or while any previous lot has not reached {@link AuctionLot.Phase#SETTLED}.
     */
    public static String sellBlockReason(
            boolean recovered, boolean brokenFile, boolean busy, AuctionLot.Phase phase) {
        if (!recovered) {
            return "recovering";
        }
        if (brokenFile) {
            return "broken";
        }
        if (busy) {
            return "busy";
        }
        if (phase != null && phase != AuctionLot.Phase.SETTLED) {
            return phase == AuctionLot.Phase.CANCELLED ? "cancelling" : "active";
        }
        return null;
    }

    /**
     * True only when an open hold belongs to ordinary auction bidding and is neither an active
     * keep-hold nor any hold routed to the treasury player.
     */
    public static boolean shouldSweepHold(
            String holdOp,
            String reason,
            String sellerId,
            String keepNetHoldId,
            String keepTaxHoldId,
            String treasuryId) {
        if (holdOp == null || holdOp.isBlank()) {
            return false;
        }
        if (!AuctionEconomy.REASON.equals(reason)) {
            return false;
        }
        if (treasuryId != null && !treasuryId.isBlank() && treasuryId.equals(sellerId)) {
            return false;
        }
        if (keepNetHoldId != null && keepNetHoldId.equals(holdOp)) {
            return false;
        }
        if (keepTaxHoldId != null && keepTaxHoldId.equals(holdOp)) {
            return false;
        }
        return true;
    }

    /**
     * Pure virtual slot-fit selector across queued items so pending delivery never deletes
     * non-fitting items from pending-items.yml when inventory has no space.
     */
    public static <T> List<Integer> selectFittableIndices(
            T[] storage,
            List<T> items,
            Predicate<T> isEmpty,
            BiPredicate<T, T> isSimilar,
            ToIntFunction<T> amountFn,
            ToIntFunction<T> maxStackFn) {
        if (storage == null || items == null || items.isEmpty()) {
            return List.of();
        }
        int n = storage.length;
        @SuppressWarnings("unchecked")
        T[] simItems = (T[]) new Object[n];
        int[] simAmounts = new int[n];
        for (int i = 0; i < n; i++) {
            T slot = storage[i];
            if (slot != null && !isEmpty.test(slot)) {
                int amt = amountFn.applyAsInt(slot);
                if (amt > 0) {
                    simItems[i] = slot;
                    simAmounts[i] = amt;
                }
            }
        }
        List<Integer> selected = new ArrayList<>();
        for (int idx = 0; idx < items.size(); idx++) {
            T item = items.get(idx);
            if (item == null || isEmpty.test(item)) {
                continue;
            }
            int need = amountFn.applyAsInt(item);
            if (need <= 0) {
                continue;
            }
            int maxStack = Math.max(1, maxStackFn.applyAsInt(item));
            int rem = need;
            int[] planAdd = new int[n];
            boolean[] fillEmpty = new boolean[n];
            for (int s = 0; s < n && rem > 0; s++) {
                if (simItems[s] != null
                        && isSimilar.test(simItems[s], item)
                        && simAmounts[s] < maxStack) {
                    int take = Math.min(rem, maxStack - simAmounts[s]);
                    planAdd[s] = take;
                    rem -= take;
                }
            }
            for (int s = 0; s < n && rem > 0; s++) {
                if (simItems[s] == null) {
                    int take = Math.min(rem, maxStack);
                    planAdd[s] = take;
                    fillEmpty[s] = true;
                    rem -= take;
                }
            }
            if (rem == 0) {
                for (int s = 0; s < n; s++) {
                    if (planAdd[s] > 0) {
                        if (fillEmpty[s]) {
                            simItems[s] = item;
                        }
                        simAmounts[s] += planAdd[s];
                    }
                }
                selected.add(idx);
            }
        }
        return selected;
    }
}
