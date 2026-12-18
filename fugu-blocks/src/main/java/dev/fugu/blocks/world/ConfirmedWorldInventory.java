package dev.fugu.blocks.world;

import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.codec.Sha256;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Previous externally-confirmed world inventory (B-233b design 2.4 separation table):
 * the reconstructed {@code confirmedWorldInventory[lastVerifiedAnchorSeq]} pre-image against
 * which every physical operation is checked.
 *
 * <p>Non-subtraction invariant: reserving cells for an in-flight attempt, live pulse power,
 * or any uncommitted attempt <em>never</em> removes a confirmed cell. Only a
 * {@code COMMITTED} finalize applies its self-delta (adds/removes); {@code ABORTED} and
 * {@code UNKNOWN} leave the confirmed set bit-for-bit unchanged. The digest is recomputed
 * from the sorted confirmed set so tests and the anchor lane can pin it.
 *
 * <p>Deliberately non-{@code final} so tests can inject a post-commit
 * {@link #applyCommittedDelta} failure double (P2-10: verifying the authority halts
 * class-4 when the in-memory update fails after the DB commit). Production code must
 * use this exact implementation; any override must delegate to {@code super}.
 */
public class ConfirmedWorldInventory {

    /** One externally-confirmed placed cell identity. */
    public record ConfirmedCell(
            String worldUuid,
            int x,
            int y,
            int z,
            String placementId,
            long placementGen,
            String blockDefId,
            long defRevision) {

        public ConfirmedCell {
            if (!CustomBlockContract.isValidCanonicalUuid(worldUuid)) {
                throw new IllegalArgumentException("worldUuid must be canonical: " + worldUuid);
            }
            if (y < -64 || y > 319) {
                throw new IllegalArgumentException("y must be in -64..319: " + y);
            }
            if (placementId == null || placementId.isBlank()) {
                throw new IllegalArgumentException("placementId must not be blank");
            }
            if (placementGen < 1) {
                throw new IllegalArgumentException("placementGen must be >= 1");
            }
            if (!CustomBlockContract.isValidBlockDefId(blockDefId)) {
                throw new IllegalArgumentException("invalid blockDefId: " + blockDefId);
            }
            if (defRevision < 0) {
                throw new IllegalArgumentException("defRevision must be >= 0");
            }
        }

        public static ConfirmedCell of(WorldCell cell, String placementId, long placementGen,
                String blockDefId, long defRevision) {
            Objects.requireNonNull(cell, "cell");
            return new ConfirmedCell(cell.worldUuid(), cell.x(), cell.y(), cell.z(),
                    placementId, placementGen, blockDefId, defRevision);
        }

        public WorldCell cell() {
            return new WorldCell(worldUuid, x, y, z);
        }

        public String sortKey() {
            return worldUuid + "|" + x + "|" + y + "|" + z + "|" + placementId + "|" + placementGen
                    + "|" + blockDefId + "|" + defRevision;
        }
    }

    /** Immutable point-in-time view of the confirmed inventory. */
    public record InventorySnapshot(
            long lastVerifiedAnchorSeq,
            Set<ConfirmedCell> cells,
            String worldIndependentDigest) {

        public InventorySnapshot {
            cells = Collections.unmodifiableSet(new LinkedHashSet<>(cells));
            Objects.requireNonNull(worldIndependentDigest, "worldIndependentDigest");
        }

        public boolean containsCell(WorldCell cell) {
            for (ConfirmedCell confirmed : cells) {
                if (confirmed.cell().equals(cell)) {
                    return true;
                }
            }
            return false;
        }
    }

    private final Set<ConfirmedCell> confirmed = new LinkedHashSet<>();
    private final Set<String> inFlightAttemptIds = new HashSet<>();
    private long lastVerifiedAnchorSeq;
    private String digest;

    public ConfirmedWorldInventory(long lastVerifiedAnchorSeq, Set<ConfirmedCell> initialCells) {
        if (lastVerifiedAnchorSeq < 0) {
            throw new IllegalArgumentException("lastVerifiedAnchorSeq must be >= 0");
        }
        this.lastVerifiedAnchorSeq = lastVerifiedAnchorSeq;
        if (initialCells != null) {
            this.confirmed.addAll(initialCells);
        }
        this.digest = computeDigest(this.confirmed);
    }

    public static ConfirmedWorldInventory emptyAt(long anchorSeq) {
        return new ConfirmedWorldInventory(anchorSeq, Set.of());
    }

    public synchronized InventorySnapshot snapshot() {
        return new InventorySnapshot(lastVerifiedAnchorSeq, confirmed, digest);
    }

    public synchronized long lastVerifiedAnchorSeq() {
        return lastVerifiedAnchorSeq;
    }

    public synchronized String worldIndependentDigest() {
        return digest;
    }

    public synchronized int size() {
        return confirmed.size();
    }

    public synchronized boolean contains(ConfirmedCell cell) {
        return confirmed.contains(cell);
    }

    public synchronized boolean containsCell(WorldCell cell) {
        for (ConfirmedCell confirmedCell : confirmed) {
            if (confirmedCell.cell().equals(cell)) {
                return true;
            }
        }
        return false;
    }

    public synchronized Set<String> inFlightAttemptIds() {
        return Set.copyOf(inFlightAttemptIds);
    }

    /**
     * Begins an in-flight attempt. This is the non-subtraction point of the whole design:
     * taking a cell reservation for a new attempt must not drop any previously confirmed cell
     * from the inventory (the attempt lives in {@code placed_block_intents}/{@code
     * cell_reservations}, the pre-image stays intact).
     */
    public synchronized void beginAttempt(String attemptId, WorldCell... reservedCells) {
        Objects.requireNonNull(attemptId, "attemptId");
        inFlightAttemptIds.add(attemptId);
        // Deliberately no removal from `confirmed` here.
    }

    /**
     * Pre-validates a committed delta <em>without</em> applying it (P-2 #11): every remove
     * must already be confirmed, and no add may collide — at the same coordinate with a
     * different identity (after this delta's own removes are taken into account, so chained
     * piston moves stay legal) or as an exact duplicate. The authority runs this before
     * its DB transaction so a memory-side collision can never leave a DB-committed row
     * behind.
     */
    public synchronized void validateCommittedDelta(
            Set<ConfirmedCell> adds, Set<ConfirmedCell> removes) {
        Objects.requireNonNull(adds, "adds");
        Objects.requireNonNull(removes, "removes");
        for (ConfirmedCell remove : removes) {
            if (!confirmed.contains(remove)) {
                throw new IllegalStateException(
                        "committed delta removes an unconfirmed cell: " + remove.sortKey());
            }
        }
        Set<ConfirmedCell> simulated = new LinkedHashSet<>(confirmed);
        simulated.removeAll(removes);
        for (ConfirmedCell add : adds) {
            for (ConfirmedCell existing : simulated) {
                if (existing.cell().equals(add.cell())) {
                    throw new IllegalStateException(
                            "committed delta collides at " + add.cell() + ": existing="
                                    + existing.sortKey() + " add=" + add.sortKey()
                                    + (existing.equals(add) ? " (exact duplicate)" : ""));
                }
            }
            simulated.add(add);
        }
    }

    /**
     * Applies the self-delta of a locally committed ({@code FINALIZE_LOCAL} COMMITTED) attempt.
     * Removes must already be confirmed with the exact placement identity; adds must not
     * collide with a different confirmed identity at the same coordinate.
     */
    public synchronized void applyCommittedDelta(
            Set<ConfirmedCell> adds, Set<ConfirmedCell> removes) {
        Objects.requireNonNull(adds, "adds");
        Objects.requireNonNull(removes, "removes");
        for (ConfirmedCell remove : removes) {
            if (!confirmed.contains(remove)) {
                throw new IllegalStateException(
                        "committed delta removes an unconfirmed cell: " + remove.sortKey());
            }
        }
        Set<ConfirmedCell> next = new LinkedHashSet<>(confirmed);
        next.removeAll(removes);
        for (ConfirmedCell add : adds) {
            for (ConfirmedCell existing : next) {
                if (existing.cell().equals(add.cell()) && !existing.equals(add)) {
                    throw new IllegalStateException(
                            "committed delta collides at " + add.cell() + ": existing="
                                    + existing.sortKey() + " add=" + add.sortKey());
                }
            }
            next.add(add);
        }
        confirmed.clear();
        confirmed.addAll(next);
        digest = computeDigest(confirmed);
    }

    /** ABORTED / UNKNOWN finalizes: the confirmed inventory is bit-for-bit unchanged. */
    public synchronized void endAttemptWithoutDelta(String attemptId) {
        inFlightAttemptIds.remove(attemptId);
    }

    /** Ends an attempt after its committed delta was applied (paired with applyCommittedDelta). */
    public synchronized void endAttemptAfterCommit(String attemptId) {
        inFlightAttemptIds.remove(attemptId);
    }

    /**
     * Advances the verified anchor frontier after the external anchor commit sync proved this
     * inventory at {@code anchorSeq}. Monotonic: a stale seq never rewinds the frontier.
     */
    public synchronized boolean advanceVerifiedAnchorSeq(long anchorSeq) {
        if (anchorSeq < lastVerifiedAnchorSeq) {
            return false;
        }
        lastVerifiedAnchorSeq = anchorSeq;
        return true;
    }

    public static String computeDigest(Set<ConfirmedCell> cells) {
        List<String> keys = new ArrayList<>(cells.size());
        for (ConfirmedCell cell : cells) {
            keys.add(cell.sortKey());
        }
        keys.sort(Comparator.naturalOrder());
        StringBuilder sb = new StringBuilder();
        for (String key : keys) {
            sb.append(key).append('\n');
        }
        return Sha256.hexOfUtf8(sb.toString());
    }

    /** Canonical map form used by tests/diagnostics (sorted by cell identity). */
    public synchronized Map<String, Object> toDebugMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("lastVerifiedAnchorSeq", lastVerifiedAnchorSeq);
        map.put("worldIndependentDigest", digest);
        map.put("size", (long) confirmed.size());
        return map;
    }
}
