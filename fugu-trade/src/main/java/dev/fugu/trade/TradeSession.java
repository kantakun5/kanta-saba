package dev.fugu.trade;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/** In-memory trade session. Items in offer slots are escrowed (removed from player inventory). */
public final class TradeSession {
    public enum Phase {
        OFFERING,
        SETTLING,
        PARTIAL_CAPTURED,
        CAPTURED,
        DONE
    }

    private final UUID id;
    private final UUID leftId;
    private final UUID rightId;
    private String leftName;
    private String rightName;
    private final ItemStack[] leftItems = new ItemStack[TradeLogic.OFFER_SLOTS];
    private final ItemStack[] rightItems = new ItemStack[TradeLogic.OFFER_SLOTS];
    private long leftCoinsMinor;
    private long rightCoinsMinor;
    private final TradeLogic.ConfirmState confirm = new TradeLogic.ConfirmState();
    private Phase phase = Phase.OFFERING;
    private long settleAttempt;
    private long settleControlEpoch;
    private long settleLeftOffered;
    private long settleRightOffered;
    private int settleTaxPercent;
    private String leftHoldOp;
    private String rightHoldOp;
    private String leftTaxHoldOp;
    private String rightTaxHoldOp;
    private boolean leftTaxReleased;
    private boolean rightTaxReleased;
    private boolean leftTaxDone;
    private boolean rightTaxDone;
    private long leftTaxTreasuryPaid;
    private long leftTaxBurned;
    private long rightTaxTreasuryPaid;
    private long rightTaxBurned;
    private boolean leftTaxFallback;
    private boolean rightTaxFallback;
    private boolean leftCaptured;
    private boolean rightCaptured;
    private boolean capturePhaseStarted;
    private boolean rollbackPending;
    private boolean cancelAfterRollback;
    private String leftTreasuryHoldOp;
    private String rightTreasuryHoldOp;
    private transient boolean loadedFromBoot;
    private boolean settlementRunning;
    private final List<ItemStack> deliverLeft = new ArrayList<>();
    private final List<ItemStack> deliverRight = new ArrayList<>();
    private final long createdAtMs = System.currentTimeMillis();

    public TradeSession(UUID id, UUID leftId, String leftName, UUID rightId, String rightName) {
        this.id = id;
        this.leftId = leftId;
        this.rightId = rightId;
        this.leftName = leftName;
        this.rightName = rightName;
    }

    public UUID id() {
        return id;
    }

    public UUID leftId() {
        return leftId;
    }

    public UUID rightId() {
        return rightId;
    }

    public synchronized String leftName() {
        return leftName;
    }

    public synchronized String rightName() {
        return rightName;
    }

    public synchronized void updateNames(String left, String right) {
        if (left != null && !left.isBlank()) {
            this.leftName = left;
        }
        if (right != null && !right.isBlank()) {
            this.rightName = right;
        }
    }

    public UUID partnerId(UUID viewer) {
        return viewer.equals(leftId) ? rightId : leftId;
    }

    public synchronized String partnerName(UUID viewer) {
        return viewer.equals(leftId) ? rightName : leftName;
    }

    public boolean isLeft(UUID playerId) {
        return leftId.equals(playerId);
    }

    public boolean isParticipant(UUID playerId) {
        return leftId.equals(playerId) || rightId.equals(playerId);
    }

    public synchronized Phase phase() {
        return phase;
    }

    public synchronized void setPhase(Phase phase) {
        this.phase = phase;
    }

    public synchronized long settleAttempt() {
        return settleAttempt;
    }

    public synchronized long settleControlEpoch() {
        return settleControlEpoch;
    }

    public synchronized long settleLeftOffered() {
        return settleLeftOffered;
    }

    public synchronized long settleRightOffered() {
        return settleRightOffered;
    }

    public synchronized int settleTaxPercent() {
        return settleTaxPercent;
    }

    public synchronized long beginSettleAttempt(int taxPercent, long controlEpoch) {
        this.settleAttempt += 1L;
        this.phase = Phase.SETTLING;
        this.settleControlEpoch = controlEpoch;
        this.settleLeftOffered = leftCoinsMinor;
        this.settleRightOffered = rightCoinsMinor;
        this.settleTaxPercent = TradeLogic.clampTaxPercent(taxPercent);
        clearAttemptStateOnly();
        return this.settleAttempt;
    }

    public synchronized void resetToOfferingAfterRollback() {
        clearAttemptStateOnly();
        this.phase = Phase.OFFERING;
        this.confirm.onOfferChanged();
    }

    private void clearAttemptStateOnly() {
        this.leftHoldOp = null;
        this.rightHoldOp = null;
        this.leftTaxHoldOp = null;
        this.rightTaxHoldOp = null;
        this.leftTaxReleased = false;
        this.rightTaxReleased = false;
        this.leftTaxDone = false;
        this.rightTaxDone = false;
        this.leftTaxTreasuryPaid = 0L;
        this.leftTaxBurned = 0L;
        this.rightTaxTreasuryPaid = 0L;
        this.rightTaxBurned = 0L;
        this.leftTaxFallback = false;
        this.rightTaxFallback = false;
        this.leftCaptured = false;
        this.rightCaptured = false;
        this.capturePhaseStarted = false;
        this.rollbackPending = false;
        this.cancelAfterRollback = false;
        this.leftTreasuryHoldOp = null;
        this.rightTreasuryHoldOp = null;
    }

    /** Treasury share for this side already failed and must be burned, not paid again. */
    public synchronized boolean taxFallback(String side) {
        return "right".equals(side) ? rightTaxFallback : leftTaxFallback;
    }

    public synchronized void setTaxFallback(String side, boolean pending) {
        if ("right".equals(side)) {
            rightTaxFallback = pending;
        } else {
            leftTaxFallback = pending;
        }
    }

    public synchronized boolean offering() {
        return phase == Phase.OFFERING;
    }

    public long createdAtMs() {
        return createdAtMs;
    }

    public synchronized long coins(UUID playerId) {
        return isLeft(playerId) ? leftCoinsMinor : rightCoinsMinor;
    }

    public synchronized long leftCoinsMinor() {
        return leftCoinsMinor;
    }

    public synchronized long rightCoinsMinor() {
        return rightCoinsMinor;
    }

    public synchronized boolean setCoins(UUID playerId, long minor) {
        if (phase != Phase.OFFERING) {
            return false;
        }
        long clamped = Math.max(0L, minor);
        if (isLeft(playerId)) {
            if (leftCoinsMinor == clamped) {
                return false;
            }
            leftCoinsMinor = clamped;
        } else {
            if (rightCoinsMinor == clamped) {
                return false;
            }
            rightCoinsMinor = clamped;
        }
        confirm.onOfferChanged();
        return true;
    }

    public synchronized ItemStack item(UUID playerId, int index) {
        ItemStack[] arr = isLeft(playerId) ? leftItems : rightItems;
        ItemStack stack = arr[index];
        return stack == null ? null : stack.clone();
    }

    public synchronized ItemStack[] itemsSnapshot(UUID playerId) {
        ItemStack[] src = isLeft(playerId) ? leftItems : rightItems;
        ItemStack[] out = new ItemStack[src.length];
        for (int i = 0; i < src.length; i++) {
            out[i] = src[i] == null ? null : src[i].clone();
        }
        return out;
    }

    public synchronized List<ItemStack> itemsPresent(UUID playerId) {
        List<ItemStack> out = new ArrayList<>();
        for (ItemStack stack : isLeft(playerId) ? leftItems : rightItems) {
            if (!isEmpty(stack)) {
                out.add(stack.clone());
            }
        }
        return out;
    }

    public synchronized int itemCount(UUID playerId) {
        int n = 0;
        for (ItemStack stack : isLeft(playerId) ? leftItems : rightItems) {
            if (!isEmpty(stack)) {
                n++;
            }
        }
        return n;
    }

    public synchronized ItemStack takeSlot(UUID playerId, int index) {
        if (phase != Phase.OFFERING) {
            return null;
        }
        ItemStack[] arr = isLeft(playerId) ? leftItems : rightItems;
        ItemStack had = arr[index];
        arr[index] = null;
        if (!isEmpty(had)) {
            confirm.onOfferChanged();
        }
        return had;
    }

    public synchronized ItemStack swapSlot(UUID playerId, int index, ItemStack incoming) {
        if (phase != Phase.OFFERING) {
            return incoming;
        }
        ItemStack[] arr = isLeft(playerId) ? leftItems : rightItems;
        ItemStack had = arr[index];
        arr[index] = isEmpty(incoming) ? null : incoming.clone();
        confirm.onOfferChanged();
        return had;
    }

    public synchronized int firstEmpty(UUID playerId) {
        ItemStack[] arr = isLeft(playerId) ? leftItems : rightItems;
        for (int i = 0; i < arr.length; i++) {
            if (isEmpty(arr[i])) {
                return i;
            }
        }
        return -1;
    }

    public synchronized List<ItemStack> takeAll(UUID playerId) {
        ItemStack[] arr = isLeft(playerId) ? leftItems : rightItems;
        List<ItemStack> out = new ArrayList<>();
        for (int i = 0; i < arr.length; i++) {
            if (!isEmpty(arr[i])) {
                out.add(arr[i]);
                arr[i] = null;
            }
        }
        return out;
    }

    public synchronized void restoreItems(UUID playerId, ItemStack[] items) {
        ItemStack[] arr = isLeft(playerId) ? leftItems : rightItems;
        for (int i = 0; i < arr.length; i++) {
            arr[i] = null;
        }
        if (items == null) {
            return;
        }
        int n = Math.min(arr.length, items.length);
        for (int i = 0; i < n; i++) {
            arr[i] = isEmpty(items[i]) ? null : items[i].clone();
        }
    }

    public synchronized boolean confirmFrom(UUID playerId, long nowMs) {
        return confirm.confirm(isLeft(playerId), nowMs);
    }

    public synchronized boolean finalFrom(UUID playerId, long nowMs, long windowMs) {
        return confirm.markFinal(isLeft(playerId), nowMs, windowMs);
    }

    public synchronized void resetConfirms() {
        confirm.onOfferChanged();
    }

    public synchronized TradeLogic.ConfirmState confirm() {
        return confirm;
    }

    public synchronized boolean bothSidesEmpty() {
        return TradeLogic.bothSidesEmpty(
                leftCoinsMinor, itemCount(leftId), rightCoinsMinor, itemCount(rightId));
    }

    public synchronized String fingerprint(UUID playerId) {
        List<byte[]> payloads = new ArrayList<>();
        for (ItemStack stack : isLeft(playerId) ? leftItems : rightItems) {
            if (isEmpty(stack)) {
                payloads.add(null);
            } else {
                payloads.add(stack.clone().serializeAsBytes());
            }
        }
        return TradeLogic.offerFingerprint(coins(playerId), payloads);
    }

    public synchronized String leftHoldOp() {
        return leftHoldOp;
    }

    public synchronized String rightHoldOp() {
        return rightHoldOp;
    }

    public synchronized void setLeftHoldOp(String op) {
        this.leftHoldOp = op;
    }

    public synchronized void setRightHoldOp(String op) {
        this.rightHoldOp = op;
    }

    public synchronized String leftTaxHoldOp() {
        return leftTaxHoldOp;
    }

    public synchronized String rightTaxHoldOp() {
        return rightTaxHoldOp;
    }

    public synchronized void setLeftTaxHoldOp(String op) {
        this.leftTaxHoldOp = op;
    }

    public synchronized void setRightTaxHoldOp(String op) {
        this.rightTaxHoldOp = op;
    }

    public synchronized boolean leftTaxReleased() {
        return leftTaxReleased;
    }

    public synchronized boolean rightTaxReleased() {
        return rightTaxReleased;
    }

    public synchronized void setLeftTaxReleased(boolean released) {
        this.leftTaxReleased = released;
    }

    public synchronized void setRightTaxReleased(boolean released) {
        this.rightTaxReleased = released;
    }

    public synchronized boolean leftTaxDone() {
        return leftTaxDone;
    }

    public synchronized boolean rightTaxDone() {
        return rightTaxDone;
    }

    public synchronized void setLeftTaxDone(boolean done) {
        this.leftTaxDone = done;
    }

    public synchronized void setRightTaxDone(boolean done) {
        this.rightTaxDone = done;
    }

    public synchronized long leftTaxTreasuryPaid() {
        return leftTaxTreasuryPaid;
    }

    public synchronized long leftTaxBurned() {
        return leftTaxBurned;
    }

    public synchronized long rightTaxTreasuryPaid() {
        return rightTaxTreasuryPaid;
    }

    public synchronized long rightTaxBurned() {
        return rightTaxBurned;
    }

    public synchronized void recordTaxPaid(String side, long treasuryPaid, long burned) {
        if ("right".equals(side)) {
            this.rightTaxTreasuryPaid = Math.max(0L, treasuryPaid);
            this.rightTaxBurned = Math.max(0L, burned);
        } else {
            this.leftTaxTreasuryPaid = Math.max(0L, treasuryPaid);
            this.leftTaxBurned = Math.max(0L, burned);
        }
    }

    public synchronized void clearTaxPaid(String side) {
        if ("right".equals(side)) {
            this.rightTaxTreasuryPaid = 0L;
            this.rightTaxBurned = 0L;
            this.rightTaxDone = false;
        } else {
            this.leftTaxTreasuryPaid = 0L;
            this.leftTaxBurned = 0L;
            this.leftTaxDone = false;
        }
    }

    public synchronized boolean leftCaptured() {
        return leftCaptured;
    }

    public synchronized boolean rightCaptured() {
        return rightCaptured;
    }

    public synchronized void setLeftCaptured(boolean captured) {
        this.leftCaptured = captured;
    }

    public synchronized void setRightCaptured(boolean captured) {
        this.rightCaptured = captured;
    }

    public synchronized boolean rollbackPending() {
        return rollbackPending;
    }

    public synchronized void setRollbackPending(boolean rollbackPending) {
        this.rollbackPending = rollbackPending;
    }

    public synchronized boolean capturePhaseStarted() {
        return capturePhaseStarted;
    }

    public synchronized void setCapturePhaseStarted(boolean capturePhaseStarted) {
        this.capturePhaseStarted = capturePhaseStarted;
    }

    public synchronized boolean cancelAfterRollback() {
        return cancelAfterRollback;
    }

    public synchronized void setCancelAfterRollback(boolean cancelAfterRollback) {
        this.cancelAfterRollback = cancelAfterRollback;
    }

    public synchronized String leftTreasuryHoldOp() {
        return leftTreasuryHoldOp;
    }

    public synchronized String rightTreasuryHoldOp() {
        return rightTreasuryHoldOp;
    }

    public synchronized void recordTreasuryHeldOp(String side, String opId) {
        String clean = (opId == null || opId.isBlank()) ? null : opId;
        if ("right".equals(side)) {
            this.rightTreasuryHoldOp = clean;
        } else {
            this.leftTreasuryHoldOp = clean;
        }
    }

    public boolean loadedFromBoot() {
        return loadedFromBoot;
    }

    public void setLoadedFromBoot(boolean loadedFromBoot) {
        this.loadedFromBoot = loadedFromBoot;
    }

    public synchronized boolean hasAnyHold() {
        return (leftHoldOp != null && !leftHoldOp.isBlank())
                || (rightHoldOp != null && !rightHoldOp.isBlank())
                || (leftTaxHoldOp != null && !leftTaxHoldOp.isBlank())
                || (rightTaxHoldOp != null && !rightTaxHoldOp.isBlank())
                || (leftTreasuryHoldOp != null && !leftTreasuryHoldOp.isBlank())
                || (rightTreasuryHoldOp != null && !rightTreasuryHoldOp.isBlank());
    }

    public synchronized boolean tryEnterSettlementRunner() {
        if (settlementRunning) {
            return false;
        }
        settlementRunning = true;
        return true;
    }

    public synchronized void exitSettlementRunner() {
        settlementRunning = false;
    }

    public synchronized boolean isSettlementRunning() {
        return settlementRunning;
    }

    /** After coin capture: left offers go to right, right offers go to left. */
    public synchronized void markCapturedMoveOffers() {
        deliverRight.addAll(takeAll(leftId));
        deliverLeft.addAll(takeAll(rightId));
        phase = Phase.CAPTURED;
    }

    public synchronized List<ItemStack> deliverSnapshot(UUID playerId) {
        List<ItemStack> src = isLeft(playerId) ? deliverLeft : deliverRight;
        List<ItemStack> out = new ArrayList<>();
        for (ItemStack stack : src) {
            if (!isEmpty(stack)) {
                out.add(stack.clone());
            }
        }
        return out;
    }

    public synchronized void replaceDeliver(UUID playerId, List<ItemStack> remaining) {
        List<ItemStack> dest = isLeft(playerId) ? deliverLeft : deliverRight;
        dest.clear();
        if (remaining == null) {
            return;
        }
        for (ItemStack stack : remaining) {
            if (!isEmpty(stack)) {
                dest.add(stack.clone());
            }
        }
    }

    public synchronized void clearDeliverBoth() {
        deliverLeft.clear();
        deliverRight.clear();
    }

    public synchronized boolean deliverEmpty() {
        return deliverLeft.isEmpty() && deliverRight.isEmpty();
    }

    public synchronized void loadPersisted(
            long leftCoins,
            long rightCoins,
            ItemStack[] left,
            ItemStack[] right,
            Phase phase,
            String leftHold,
            String rightHold,
            ItemStack[] deliverLeftItems,
            ItemStack[] deliverRightItems) {
        loadPersisted(
                leftCoins,
                rightCoins,
                left,
                right,
                phase,
                0L,
                0L,
                leftCoins,
                rightCoins,
                TradeLogic.DEFAULT_TAX_PERCENT,
                leftHold,
                rightHold,
                null,
                null,
                false,
                false,
                false,
                false,
                0L,
                0L,
                0L,
                0L,
                false,
                false,
                false,
                false,
                false,
                deliverLeftItems,
                deliverRightItems);
    }

    public synchronized void loadPersisted(
            long leftCoins,
            long rightCoins,
            ItemStack[] left,
            ItemStack[] right,
            Phase phase,
            long settleAttempt,
            long settleControlEpoch,
            long settleLeftOffered,
            long settleRightOffered,
            int settleTaxPercent,
            String leftHold,
            String rightHold,
            String leftTaxHold,
            String rightTaxHold,
            boolean leftTaxReleased,
            boolean rightTaxReleased,
            boolean leftTaxDone,
            boolean rightTaxDone,
            long leftTaxTreasuryPaid,
            long leftTaxBurned,
            long rightTaxTreasuryPaid,
            long rightTaxBurned,
            boolean leftTaxFallback,
            boolean rightTaxFallback,
            boolean leftCaptured,
            boolean rightCaptured,
            boolean rollbackPending,
            ItemStack[] deliverLeftItems,
            ItemStack[] deliverRightItems) {
        loadPersisted(
                leftCoins,
                rightCoins,
                left,
                right,
                phase,
                settleAttempt,
                settleControlEpoch,
                settleLeftOffered,
                settleRightOffered,
                settleTaxPercent,
                leftHold,
                rightHold,
                leftTaxHold,
                rightTaxHold,
                leftTaxReleased,
                rightTaxReleased,
                leftTaxDone,
                rightTaxDone,
                leftTaxTreasuryPaid,
                leftTaxBurned,
                rightTaxTreasuryPaid,
                rightTaxBurned,
                leftTaxFallback,
                rightTaxFallback,
                leftCaptured,
                rightCaptured,
                false,
                rollbackPending,
                false,
                null,
                null,
                deliverLeftItems,
                deliverRightItems);
    }

    public synchronized void loadPersisted(
            long leftCoins,
            long rightCoins,
            ItemStack[] left,
            ItemStack[] right,
            Phase phase,
            long settleAttempt,
            long settleControlEpoch,
            long settleLeftOffered,
            long settleRightOffered,
            int settleTaxPercent,
            String leftHold,
            String rightHold,
            String leftTaxHold,
            String rightTaxHold,
            boolean leftTaxReleased,
            boolean rightTaxReleased,
            boolean leftTaxDone,
            boolean rightTaxDone,
            long leftTaxTreasuryPaid,
            long leftTaxBurned,
            long rightTaxTreasuryPaid,
            long rightTaxBurned,
            boolean leftTaxFallback,
            boolean rightTaxFallback,
            boolean leftCaptured,
            boolean rightCaptured,
            boolean capturePhaseStarted,
            boolean rollbackPending,
            boolean cancelAfterRollback,
            String leftTreasuryHoldOp,
            String rightTreasuryHoldOp,
            ItemStack[] deliverLeftItems,
            ItemStack[] deliverRightItems) {
        this.leftCoinsMinor = Math.max(0L, leftCoins);
        this.rightCoinsMinor = Math.max(0L, rightCoins);
        restoreItems(leftId, left);
        restoreItems(rightId, right);
        this.phase = phase == null ? Phase.OFFERING : phase;
        this.settleAttempt = Math.max(0L, settleAttempt);
        this.settleControlEpoch = Math.max(0L, settleControlEpoch);
        this.settleLeftOffered = Math.max(0L, settleLeftOffered);
        this.settleRightOffered = Math.max(0L, settleRightOffered);
        this.settleTaxPercent = TradeLogic.clampTaxPercent(settleTaxPercent);
        this.leftHoldOp = leftHold;
        this.rightHoldOp = rightHold;
        this.leftTaxHoldOp = leftTaxHold;
        this.rightTaxHoldOp = rightTaxHold;
        this.leftTaxReleased = leftTaxReleased;
        this.rightTaxReleased = rightTaxReleased;
        this.leftTaxDone = leftTaxDone;
        this.rightTaxDone = rightTaxDone;
        this.leftTaxTreasuryPaid = Math.max(0L, leftTaxTreasuryPaid);
        this.leftTaxBurned = Math.max(0L, leftTaxBurned);
        this.rightTaxTreasuryPaid = Math.max(0L, rightTaxTreasuryPaid);
        this.rightTaxBurned = Math.max(0L, rightTaxBurned);
        this.leftTaxFallback = leftTaxFallback;
        this.rightTaxFallback = rightTaxFallback;
        this.leftCaptured = leftCaptured;
        this.rightCaptured = rightCaptured;
        this.capturePhaseStarted = capturePhaseStarted;
        this.rollbackPending = rollbackPending;
        this.cancelAfterRollback = cancelAfterRollback;
        this.leftTreasuryHoldOp = leftTreasuryHoldOp;
        this.rightTreasuryHoldOp = rightTreasuryHoldOp;
        confirm.onOfferChanged();
        deliverLeft.clear();
        deliverRight.clear();
        if (deliverLeftItems != null) {
            for (ItemStack stack : deliverLeftItems) {
                if (!isEmpty(stack)) {
                    deliverLeft.add(stack.clone());
                }
            }
        }
        if (deliverRightItems != null) {
            for (ItemStack stack : deliverRightItems) {
                if (!isEmpty(stack)) {
                    deliverRight.add(stack.clone());
                }
            }
        }
    }

    static boolean isEmpty(ItemStack stack) {
        if (stack == null || stack.getAmount() <= 0) {
            return true;
        }
        // Enum identity instead of Material#isAir(): same three air materials, but
        // avoids a registry lookup on this hot judgement path (B-257).
        Material type = stack.getType();
        return type == null
                || type == Material.AIR
                || type == Material.CAVE_AIR
                || type == Material.VOID_AIR;
    }
}
