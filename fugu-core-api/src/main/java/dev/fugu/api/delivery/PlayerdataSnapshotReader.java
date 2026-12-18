package dev.fugu.api.delivery;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Asynchronous authoritative-{@code .dat} snapshot reader (B-238 design §7.2).
 *
 * <p>Implemented in {@code fugu-core-plugin} on the claim-io worker ({@code PlayerdataNbtInspector}
 * + canonical slot fingerprints) and registered in the Bukkit {@code ServicesManager} before the
 * MAINTENANCE early return, so trader-sell and lounge-migration recovery can prove physical
 * removal from disk instead of trusting live inventory. The modern {@code players/data/<uuid>.dat}
 * layout is the only authoritative path; an ambiguous or unreadable candidate is reported as
 * {@link ReadStatus#AMBIGUOUS_OR_UNREADABLE}, never as a readable absence.
 */
public interface PlayerdataSnapshotReader {

    /** Reads the authoritative playerdata image off the main thread. */
    default CompletableFuture<PlayerdataSnapshot> readAuthoritativeSnapshotAsync(UUID playerUuid) {
        throw new UnsupportedOperationException("readAuthoritativeSnapshotAsync");
    }

    /** Whether the authoritative image could be resolved and parsed. */
    enum ReadStatus {
        /** The modern-layout {@code .dat} was read and parsed. */
        READABLE,
        /** Candidate resolution or parsing failed; nothing about the image may be inferred. */
        AMBIGUOUS_OR_UNREADABLE,
        /** No authoritative {@code .dat} exists for this player. */
        NOT_FOUND
    }

    /**
     * Parsed view of one authoritative {@code .dat} image.
     *
     * <p>{@code slotFingerprintsBySlot} maps inventory slot index to its canonical slot fingerprint
     * hex. {@code inventoryStringPdcBySlotKey} keys STRING PDC entries as {@code
     * "<slotIndex>|<namespace>:<key>"} so callers can independently check physical presence of
     * items such as {@code fugu_lounge:claim_op_id} or dummy origin ids after a save.
     */
    record PlayerdataSnapshot(
            ReadStatus status,
            String playerUuid,
            String savedDatSha256OrNull,
            long claimSaveGen,
            long sellSaveGen,
            Map<Integer, String> slotFingerprintsBySlot,
            Set<String> inventoryClaimAttemptIds,
            Map<String, String> inventoryStringPdcBySlotKey) {

        public PlayerdataSnapshot {
            Objects.requireNonNull(status, "status");
            if (playerUuid == null || playerUuid.isBlank()) {
                throw new IllegalArgumentException("playerUuid must not be blank");
            }
            slotFingerprintsBySlot =
                    slotFingerprintsBySlot == null ? Map.of() : Map.copyOf(slotFingerprintsBySlot);
            inventoryClaimAttemptIds =
                    inventoryClaimAttemptIds == null ? Set.of() : Set.copyOf(inventoryClaimAttemptIds);
            inventoryStringPdcBySlotKey =
                    inventoryStringPdcBySlotKey == null ? Map.of() : Map.copyOf(inventoryStringPdcBySlotKey);
        }

        public boolean isReadable() {
            return status == ReadStatus.READABLE;
        }

        /** Canonical fingerprint of one slot, or {@code null} when the slot is empty/unreadable. */
        public String slotFingerprintOrNull(int slotIndex) {
            return slotFingerprintsBySlot.get(slotIndex);
        }

        /** STRING PDC value for {@code slotIndex|namespacedKey}, or {@code null} when absent. */
        public String stringPdcOrNull(int slotIndex, String namespacedKey) {
            return inventoryStringPdcBySlotKey.get(slotIndex + "|" + namespacedKey);
        }

        public static PlayerdataSnapshot unreadable(UUID playerUuid) {
            Objects.requireNonNull(playerUuid, "playerUuid");
            return new PlayerdataSnapshot(
                    ReadStatus.AMBIGUOUS_OR_UNREADABLE, playerUuid.toString(), null, 0L, 0L,
                    Map.of(), Set.of(), Map.of());
        }

        public static PlayerdataSnapshot notFound(UUID playerUuid) {
            Objects.requireNonNull(playerUuid, "playerUuid");
            return new PlayerdataSnapshot(
                    ReadStatus.NOT_FOUND, playerUuid.toString(), null, 0L, 0L, Map.of(), Set.of(), Map.of());
        }
    }
}
