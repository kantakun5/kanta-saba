package dev.fugu.trade;

import dev.fugu.contracts.codec.Sha256;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/** Pure trade math: configurable FLOOR tax (default 0% per B-180), 3s final window, stable idempotency keys, offer fingerprint. */
public final class TradeLogic {
    public static final int DEFAULT_TAX_PERCENT = 0;
    public static final long DEFAULT_FINAL_WINDOW_MS = 3_000L;
    public static final int OFFER_SLOTS = 16;

    public enum OpenAction {
        OPEN_NOW,
        SEND_INVITE,
        REJECT_SELF,
        REJECT_OFFLINE,
        REJECT_DEAD_SELF,
        REJECT_DEAD_TARGET,
        REJECT_BUSY_SELF,
        REJECT_BUSY_TARGET,
        REJECT_COOLDOWN
    }

    public enum RecoveryAction {
        NONE,
        MIGRATE_CAPTURED_TO_PENDING,
        RESUME_SETTLE,
        ROLLBACK_AND_CANCEL
    }

    private TradeLogic() {}

    /** Cancelling is only safe before the settlement chain starts. */
    public static boolean canCancel(TradeSession.Phase phase) {
        return phase == TradeSession.Phase.OFFERING;
    }

    public static int clampTaxPercent(int raw) {
        return TaxSplit.clampPercent(raw);
    }

    public static long taxMinor(long offeredMinor, int taxPercent) {
        int pct = clampTaxPercent(taxPercent);
        if (offeredMinor <= 0 || pct <= 0) {
            return 0L;
        }
        return BigInteger.valueOf(offeredMinor)
                .multiply(BigInteger.valueOf(pct))
                .divide(BigInteger.valueOf(100L))
                .longValueExact();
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
        if (leftTax <= 0L && rightTax <= 0L) {
            return "税 0（対面直接取引は非課税）";
        }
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

    /** Attempt-scoped key: trade-{sessionId}-a{attempt}-{step}. */
    public static String idempotencyKey(UUID sessionId, long attempt, String step) {
        if (sessionId == null || attempt <= 0L || step == null || step.isBlank()) {
            throw new IllegalArgumentException("sessionId/attempt/step");
        }
        return "trade-" + sessionId + "-a" + attempt + "-" + step;
    }

    public static boolean isDefaultPlayerInventoryType(String typeName) {
        if (typeName == null || typeName.isBlank()) {
            return true;
        }
        return "CRAFTING".equals(typeName)
                || "PLAYER".equals(typeName)
                || "CREATIVE".equals(typeName);
    }

    public static OpenAction decideTradeStart(
            boolean selfDead,
            boolean targetOnline,
            boolean targetDead,
            boolean selfInOtherTrade,
            boolean targetInOtherTrade,
            boolean sameExistingSession,
            boolean onCooldown,
            String targetOpenTopInvType) {
        if (selfDead) {
            return OpenAction.REJECT_DEAD_SELF;
        }
        if (!targetOnline) {
            return OpenAction.REJECT_OFFLINE;
        }
        if (targetDead) {
            return OpenAction.REJECT_DEAD_TARGET;
        }
        if (sameExistingSession) {
            return OpenAction.OPEN_NOW;
        }
        if (selfInOtherTrade) {
            return OpenAction.REJECT_BUSY_SELF;
        }
        if (targetInOtherTrade) {
            return OpenAction.REJECT_BUSY_TARGET;
        }
        if (onCooldown) {
            return OpenAction.REJECT_COOLDOWN;
        }
        if (isDefaultPlayerInventoryType(targetOpenTopInvType)) {
            return OpenAction.OPEN_NOW;
        }
        return OpenAction.SEND_INVITE;
    }

    public static RecoveryAction decideRecovery(
            TradeSession.Phase phase,
            boolean leftCaptured,
            boolean rightCaptured,
            boolean leftTaxDone,
            boolean rightTaxDone) {
        return decideRecovery(phase, leftCaptured, rightCaptured, leftTaxDone, rightTaxDone, false);
    }

    public static RecoveryAction decideRecovery(
            TradeSession.Phase phase,
            boolean leftCaptured,
            boolean rightCaptured,
            boolean leftTaxDone,
            boolean rightTaxDone,
            boolean capturePhaseStarted) {
        if (phase == null || phase == TradeSession.Phase.DONE) {
            return RecoveryAction.NONE;
        }
        if (phase == TradeSession.Phase.CAPTURED) {
            return RecoveryAction.MIGRATE_CAPTURED_TO_PENDING;
        }
        if (phase == TradeSession.Phase.PARTIAL_CAPTURED) {
            return RecoveryAction.RESUME_SETTLE;
        }
        if (phase == TradeSession.Phase.SETTLING) {
            if (leftCaptured
                    || rightCaptured
                    || capturePhaseStarted
                    || (leftTaxDone && rightTaxDone)) {
                return RecoveryAction.RESUME_SETTLE;
            }
            return RecoveryAction.ROLLBACK_AND_CANCEL;
        }
        return RecoveryAction.ROLLBACK_AND_CANCEL;
    }

    public static boolean recoveryRequiresCoreActive(
            TradeSession.Phase phase,
            boolean hasAnyHold,
            boolean leftTaxDone,
            boolean rightTaxDone,
            long leftTaxTreasuryPaid,
            long leftTaxBurned,
            long rightTaxTreasuryPaid,
            long rightTaxBurned) {
        if (phase == null || phase == TradeSession.Phase.DONE || phase == TradeSession.Phase.CAPTURED) {
            return false;
        }
        return phase == TradeSession.Phase.SETTLING
                || phase == TradeSession.Phase.PARTIAL_CAPTURED
                || hasAnyHold
                || leftTaxDone
                || rightTaxDone
                || leftTaxTreasuryPaid > 0L
                || leftTaxBurned > 0L
                || rightTaxTreasuryPaid > 0L
                || rightTaxBurned > 0L;
    }

    /**
     * Pure virtual slot-fit selector across queued items so delivery only removes items guaranteed
     * to fit into storage slots without a destructive clear-all window.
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
