package dev.fugu.raid;

import dev.fugu.raid.RaidMailboxFallback.DeliveryOutcome;
import dev.fugu.raid.RaidRecoveryStore.StoredPendingItem;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.bukkit.inventory.ItemStack;

/**
 * Pure-Java crash-atomic reconciliation engine (R3-P0-02 + R4-P0-02 + R4-P1-01).
 *
 * <p>Consults the player PDC {@link ClaimLedger} before replaying or inserting to guarantee
 * at-most-once inventory grants across crash boundaries, replays the exact stored idempotency
 * key and payload to the mail gateway before attempting {@code addItem()}, flushes playerdata via
 * {@link StateFlusher} before removing/advancing queue entries, retains {@code CORRUPT_PAYLOAD}
 * entries without silent loss, and abolishes non-atomic ground drops.
 */
public final class RaidRecoveryReconciler {
    private RaidRecoveryReconciler() {}

    public enum PutStatus {
        ADDED_ALL,
        PARTIAL,
        NO_SPACE,
        CORRUPT_PAYLOAD
    }

    @FunctionalInterface
    public interface MailReplayGateway {
        DeliveryOutcome send(String idempotencyKey, String itemB64, int count);
    }

    public record PutResult(
            PutStatus status, int addedAmount, StoredPendingItem remainderOrNull) {
        public PutResult {
            Objects.requireNonNull(status, "status");
            if (addedAmount < 0) {
                throw new IllegalArgumentException("addedAmount must be >= 0");
            }
        }

        public static PutResult addedAll(int addedAmount) {
            return new PutResult(PutStatus.ADDED_ALL, Math.max(0, addedAmount), null);
        }

        public static PutResult partial(int addedAmount, StoredPendingItem remainder) {
            return new PutResult(
                    PutStatus.PARTIAL,
                    Math.max(0, addedAmount),
                    Objects.requireNonNull(remainder, "remainder"));
        }

        public static PutResult noSpace() {
            return new PutResult(PutStatus.NO_SPACE, 0, null);
        }

        public static PutResult corrupt() {
            return new PutResult(PutStatus.CORRUPT_PAYLOAD, 0, null);
        }
    }

    @FunctionalInterface
    public interface InventoryPutHandler {
        PutResult tryPut(StoredPendingItem item);
    }

    public interface ClaimLedger {
        int claimedAmount(String idempotencyKey);

        void recordClaimed(String idempotencyKey, int addedAmount);
    }

    @FunctionalInterface
    public interface StateFlusher {
        boolean flush();
    }

    @FunctionalInterface
    public interface CountAdjuster {
        String adjustCount(String itemB64, int newCount);
    }

    public record ReconcileResult(
            List<StoredPendingItem> remainingItems,
            int deliveredByMailCount,
            int addedToInventoryCount,
            int retainedUnknownCount,
            int corruptCount) {
        public ReconcileResult {
            remainingItems = remainingItems == null ? List.of() : List.copyOf(remainingItems);
        }
    }

    public static String nextRemainderKey(String currentKey, int nextRemSeq) {
        if (currentKey == null || currentKey.isBlank()) {
            return "raid:p4:unknown:rem" + nextRemSeq;
        }
        int idx = currentKey.lastIndexOf(":rem");
        if (idx >= 0 && idx + 4 < currentKey.length()) {
            String suffix = currentKey.substring(idx + 4);
            boolean allDigits = !suffix.isEmpty();
            for (int i = 0; i < suffix.length(); i++) {
                if (!Character.isDigit(suffix.charAt(i))) {
                    allDigits = false;
                    break;
                }
            }
            if (allDigits) {
                return currentKey.substring(0, idx) + ":rem" + nextRemSeq;
            }
        }
        return currentKey + ":rem" + nextRemSeq;
    }

    public static ReconcileResult reconcile(
            List<StoredPendingItem> pendingItems,
            MailReplayGateway replay,
            InventoryPutHandler inventoryPut,
            ClaimLedger claimLedger,
            StateFlusher stateFlusher,
            CountAdjuster countAdjuster) {
        Objects.requireNonNull(replay, "replay");
        Objects.requireNonNull(inventoryPut, "inventoryPut");
        Objects.requireNonNull(claimLedger, "claimLedger");
        Objects.requireNonNull(stateFlusher, "stateFlusher");
        Objects.requireNonNull(countAdjuster, "countAdjuster");
        if (pendingItems == null || pendingItems.isEmpty()) {
            return new ReconcileResult(List.of(), 0, 0, 0, 0);
        }

        List<StoredPendingItem> remaining = new ArrayList<>();
        int deliveredByMail = 0;
        int addedToInventory = 0;
        int retainedUnknown = 0;
        int corruptCount = 0;

        for (StoredPendingItem item : pendingItems) {
            if (item == null) {
                continue;
            }

            // Crash-Atomic check: if playerdata already committed this key to PDC+inventory,
            // never replay mail or re-run inventoryPut.
            int priorClaimed = claimLedger.claimedAmount(item.idempotencyKey());
            if (priorClaimed > 0) {
                if (priorClaimed >= item.count()) {
                    if (!stateFlusher.flush()) {
                        remaining.add(item);
                        continue;
                    }
                    addedToInventory++;
                    continue;
                }
                int remCount = item.count() - priorClaimed;
                String remB64 = countAdjuster.adjustCount(item.itemB64(), remCount);
                if (remB64 == null || remB64.isBlank()) {
                    corruptCount++;
                    remaining.add(item);
                    continue;
                }
                if (!stateFlusher.flush()) {
                    remaining.add(item);
                    continue;
                }
                int nextSeq = item.remSeq() + 1;
                String nextKey = nextRemainderKey(item.idempotencyKey(), nextSeq);
                remaining.add(
                        new StoredPendingItem(
                                nextKey,
                                remB64,
                                remCount,
                                false,
                                item.overworld(),
                                nextSeq));
                continue;
            }

            DeliveryOutcome outcome =
                    replay.send(item.idempotencyKey(), item.itemB64(), item.count());
            if (outcome == null) {
                outcome = DeliveryOutcome.OUTCOME_UNKNOWN;
            }

            if (outcome == DeliveryOutcome.DELIVERED) {
                deliveredByMail++;
                continue;
            }

            if (outcome == DeliveryOutcome.OUTCOME_UNKNOWN || item.outcomeUnknown()) {
                remaining.add(
                        new StoredPendingItem(
                                item.idempotencyKey(),
                                item.itemB64(),
                                item.count(),
                                true,
                                item.overworld(),
                                item.remSeq()));
                retainedUnknown++;
                continue;
            }

            // Guaranteed uncommitted (item.outcomeUnknown()==false and CORE_UNAVAILABLE or EXPLICIT_REJECTED)
            StoredPendingItem resolvedUncommitted =
                    new StoredPendingItem(
                            item.idempotencyKey(),
                            item.itemB64(),
                            item.count(),
                            false,
                            item.overworld(),
                            item.remSeq());
            PutResult put = inventoryPut.tryPut(resolvedUncommitted);
            if (put == null) {
                remaining.add(resolvedUncommitted);
                continue;
            }
            switch (put.status()) {
                case CORRUPT_PAYLOAD -> {
                    corruptCount++;
                    remaining.add(resolvedUncommitted);
                }
                case NO_SPACE -> remaining.add(resolvedUncommitted);
                case ADDED_ALL -> {
                    int added =
                            put.addedAmount() > 0
                                    ? put.addedAmount()
                                    : resolvedUncommitted.count();
                    claimLedger.recordClaimed(resolvedUncommitted.idempotencyKey(), added);
                    if (stateFlusher.flush()) {
                        addedToInventory++;
                    } else {
                        remaining.add(resolvedUncommitted);
                    }
                }
                case PARTIAL -> {
                    int added = put.addedAmount();
                    StoredPendingItem rem = put.remainderOrNull();
                    if (added <= 0) {
                        remaining.add(resolvedUncommitted);
                    } else if (rem == null || rem.count() <= 0) {
                        claimLedger.recordClaimed(resolvedUncommitted.idempotencyKey(), added);
                        if (stateFlusher.flush()) {
                            addedToInventory++;
                        } else {
                            remaining.add(resolvedUncommitted);
                        }
                    } else {
                        claimLedger.recordClaimed(resolvedUncommitted.idempotencyKey(), added);
                        if (stateFlusher.flush()) {
                            int nextSeq = resolvedUncommitted.remSeq() + 1;
                            String nextKey =
                                    nextRemainderKey(resolvedUncommitted.idempotencyKey(), nextSeq);
                            remaining.add(
                                    new StoredPendingItem(
                                            nextKey,
                                            rem.itemB64(),
                                            rem.count(),
                                            false,
                                            resolvedUncommitted.overworld(),
                                            nextSeq));
                        } else {
                            remaining.add(resolvedUncommitted);
                        }
                    }
                }
            }
        }

        return new ReconcileResult(
                remaining, deliveredByMail, addedToInventory, retainedUnknown, corruptCount);
    }

    /**
     * Clears raid loot tags from a recovered item stack via
     * {@link RaidLootTag#clearToVanilla(ItemStack)}, normalizing clean P5 treasure to pure vanilla
     * while preserving custom metadata on player-owned gear (P0-01).
     */
    public static boolean clearRecoveredLoot(ItemStack stack) {
        return RaidLootTag.clearToVanilla(stack);
    }

    /**
     * Adjusts {@code stack} to {@code count} and clears raid loot tags via
     * {@link RaidLootTag#clearToVanilla(ItemStack)} whenever the recovered item is raid loot
     * ({@code !overworldSelfGear}) or still carries raid tags.
     */
    public static ItemStack prepareRecoveredStack(
            ItemStack stack, int count, boolean overworldSelfGear) {
        if (stack == null || stack.getType().isAir() || count < 1) {
            return null;
        }
        stack.setAmount(count);
        if (!overworldSelfGear || RaidLootTag.isRaidLoot(stack)) {
            RaidLootTag.clearToVanilla(stack);
        }
        return stack;
    }
}
