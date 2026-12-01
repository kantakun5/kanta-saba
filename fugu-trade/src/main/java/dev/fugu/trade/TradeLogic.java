package dev.fugu.trade;

import dev.fugu.contracts.codec.Sha256;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/** Pure trade math: 2% FLOOR tax, 3s final window, stable idempotency keys, offer fingerprint. */
public final class TradeLogic {
    public static final int DEFAULT_TAX_PERCENT = 2;
    public static final long DEFAULT_FINAL_WINDOW_MS = 3_000L;
    public static final int OFFER_SLOTS = 16;

    private TradeLogic() {}

    /** Restart recovery decision for a persisted trade session (BUG-006). */
    public enum RestartAction {
        CANCEL,
        RESUME_SETTLE,
        DELIVER_CAPTURED
    }

    /** Cancelling is only safe before the settlement chain starts. */
    public static boolean canCancel(TradeSession.Phase phase) {
        return phase == TradeSession.Phase.OFFERING;
    }

    /**
     * Once irreversible tax/capture settlement has started ({@code commitStarted == true}),
     * restart must resume settlement rather than cancelling and returning offers to owners.
     */
    public static RestartAction decideRestart(TradeSession.Phase phase, boolean commitStarted) {
        if (phase == TradeSession.Phase.CAPTURED) {
            return RestartAction.DELIVER_CAPTURED;
        }
        if (phase == TradeSession.Phase.SETTLING && commitStarted) {
            return RestartAction.RESUME_SETTLE;
        }
        return RestartAction.CANCEL;
    }

    public static long taxMinor(long offeredMinor, int taxPercent) {
        if (offeredMinor <= 0 || taxPercent <= 0) {
            return 0L;
        }
        return Math.multiplyExact(offeredMinor, taxPercent) / 100L;
    }

    public static long netMinor(long offeredMinor, int taxPercent) {
        if (offeredMinor <= 0) {
            return 0L;
        }
        return Math.subtractExact(offeredMinor, taxMinor(offeredMinor, taxPercent));
    }

    /** Treasury share of an already-floored tax. Odd minor stays with {@link #burnMinor}. */
    public static long treasuryMinor(long tax, int treasurySharePercent) {
        return TaxSplit.Shares.of(tax, treasurySharePercent).treasuryMinor();
    }

    public static long burnMinor(long tax, int treasurySharePercent) {
        return TaxSplit.Shares.of(tax, treasurySharePercent).burnMinor();
    }

    public static String settlementTaxLine(long leftTax, long rightTax, int scale) {
        return "税 "
                + formatMinor(leftTax, scale)
                + " / "
                + formatMinor(rightTax, scale)
                + "（半分は国庫へ）";
    }

    public record SettlePlan(
            long leftOffered,
            long rightOffered,
            long leftTax,
            long rightTax,
            long leftNet,
            long rightNet) {
        public static SettlePlan of(long leftOffered, long rightOffered, int taxPercent) {
            return new SettlePlan(
                    leftOffered,
                    rightOffered,
                    taxMinor(leftOffered, taxPercent),
                    taxMinor(rightOffered, taxPercent),
                    netMinor(leftOffered, taxPercent),
                    netMinor(rightOffered, taxPercent));
        }

        public boolean coinsInvolved() {
            return leftOffered > 0 || rightOffered > 0;
        }
    }

    public static String formatMinor(long amountMinor, int scale) {
        if (scale < 0) {
            scale = 0;
        }
        return BigDecimal.valueOf(amountMinor, scale).toPlainString();
    }

    public static boolean emptyOffer(long coinsMinor, int itemCount) {
        return coinsMinor <= 0 && itemCount <= 0;
    }

    public static boolean bothSidesEmpty(long leftCoins, int leftItems, long rightCoins, int rightItems) {
        return emptyOffer(leftCoins, leftItems) && emptyOffer(rightCoins, rightItems);
    }

    public static boolean finalUnlocked(long bothConfirmedAtMs, long nowMs, long windowMs) {
        return bothConfirmedAtMs > 0 && nowMs >= bothConfirmedAtMs + windowMs;
    }

    public static long remainingWindowMs(long bothConfirmedAtMs, long nowMs, long windowMs) {
        if (bothConfirmedAtMs <= 0) {
            return windowMs;
        }
        long remaining = bothConfirmedAtMs + windowMs - nowMs;
        return Math.max(0L, remaining);
    }

    /** Stable key: trade-{sessionId}-{step}. Never include currentTimeMillis. */
    public static String idempotencyKey(UUID sessionId, String step) {
        if (sessionId == null || step == null || step.isBlank()) {
            throw new IllegalArgumentException("sessionId/step");
        }
        return "trade-" + sessionId + "-" + step;
    }

    public static String offerFingerprint(long coinsMinor, List<byte[]> itemPayloads) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeUtf8(out, Long.toString(coinsMinor));
        writeUtf8(out, "\n");
        if (itemPayloads == null) {
            writeUtf8(out, "null-items\n");
        } else {
            for (byte[] payload : itemPayloads) {
                if (payload == null || payload.length == 0) {
                    writeUtf8(out, "empty\n");
                } else {
                    writeUtf8(out, Sha256.hex(Sha256.digest(payload)));
                    writeUtf8(out, "\n");
                }
            }
        }
        return Sha256.hex(Sha256.digest(out.toByteArray()));
    }

    private static void writeUtf8(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }

    /** Confirm / final flags. Content change clears both sides. */
    public static final class ConfirmState {
        private boolean leftConfirmed;
        private boolean rightConfirmed;
        private boolean leftFinal;
        private boolean rightFinal;
        private long bothConfirmedAtMs;

        public void onOfferChanged() {
            leftConfirmed = false;
            rightConfirmed = false;
            leftFinal = false;
            rightFinal = false;
            bothConfirmedAtMs = 0L;
        }

        public boolean confirm(boolean left, long nowMs) {
            if (left) {
                leftConfirmed = true;
            } else {
                rightConfirmed = true;
            }
            if (leftConfirmed && rightConfirmed && bothConfirmedAtMs == 0L) {
                bothConfirmedAtMs = nowMs;
            }
            return leftConfirmed && rightConfirmed;
        }

        public boolean markFinal(boolean left, long nowMs, long windowMs) {
            if (!finalUnlocked(bothConfirmedAtMs, nowMs, windowMs)) {
                return false;
            }
            if (left) {
                leftFinal = true;
            } else {
                rightFinal = true;
            }
            return leftFinal && rightFinal;
        }

        public boolean leftConfirmed() {
            return leftConfirmed;
        }

        public boolean rightConfirmed() {
            return rightConfirmed;
        }

        public boolean leftFinal() {
            return leftFinal;
        }

        public boolean rightFinal() {
            return rightFinal;
        }

        public boolean bothConfirmed() {
            return leftConfirmed && rightConfirmed;
        }

        public boolean bothFinal() {
            return leftFinal && rightFinal;
        }

        public long bothConfirmedAtMs() {
            return bothConfirmedAtMs;
        }
    }
}
