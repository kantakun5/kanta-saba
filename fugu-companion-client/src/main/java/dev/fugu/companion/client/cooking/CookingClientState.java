package dev.fugu.companion.client.cooking;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import dev.fugu.companion.client.cooking.CookingSnapshot.ShopItem;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe client state for the latest {@link CookingSnapshot} plus the received
 * {@link CookingVisualData} cache (LRU, 256 entries) and deletion tombstones
 * ({@code visualKey -> deleted revision}). A delayed {@code VISUAL_DATA} whose revision is
 * at or below the tombstoned revision is always ignored so deleted art can never resurrect.
 */
public final class CookingClientState {
    public static final int MAX_VISUAL_ENTRIES = 256;
    public static final int MAX_DELETED_REVISIONS = 512;

    /**
     * Outcome of {@link #applyPacketBytes(byte[])}: the decoded packet, whether it actually
     * changed state (not stale/tombstoned), and the snapshot retained afterwards (the new
     * one when accepted, the previous latest one when a stale snapshot was rejected).
     */
    public record ApplyResult(
            CookingProtocolCodec.S2cPacket packet, boolean accepted, CookingSnapshot activeSnapshot) {}

    private static final CookingClientState INSTANCE = new CookingClientState();

    private final AtomicReference<CookingSnapshot> snapshot = new AtomicReference<>(CookingSnapshot.empty());
    private final AtomicLong revision = new AtomicLong(0L);
    private final AtomicLong lastUpdatedMs = new AtomicLong(0L);

    private final LinkedHashMap<String, CookingVisualData> visuals =
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CookingVisualData> eldest) {
                    return size() > MAX_VISUAL_ENTRIES;
                }
            };
    private final LinkedHashMap<String, Integer> deletedRevisions =
            new LinkedHashMap<>(512, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest) {
                    return size() > MAX_DELETED_REVISIONS;
                }
            };

    public CookingClientState() {}

    public static CookingClientState get() {
        return INSTANCE;
    }

    public CookingSnapshot snapshot() {
        return snapshot.get();
    }

    public boolean hasSnapshot() {
        return revision.get() > 0L;
    }

    public long revision() {
        return revision.get();
    }

    public long lastUpdatedMs() {
        return lastUpdatedMs.get();
    }

    public synchronized CookingSnapshot onSnapshotBytes(byte[] payload) {
        return onSnapshotBytes(payload, System.currentTimeMillis());
    }

    public synchronized CookingSnapshot onSnapshotBytes(byte[] payload, long nowMs) {
        CookingProtocolCodec.S2cPacket packet = CookingProtocolCodec.decodeS2C(payload);
        if (packet instanceof CookingProtocolCodec.SnapshotPacket sp) {
            return applySnapshotLocked(sp.snapshot(), nowMs);
        }
        throw new IllegalArgumentException("expected SNAPSHOT packet, got: " + packet);
    }

    public synchronized CookingProtocolCodec.S2cPacket onPacketBytes(byte[] payload) {
        return onPacketBytes(payload, System.currentTimeMillis());
    }

    public synchronized CookingProtocolCodec.S2cPacket onPacketBytes(byte[] payload, long nowMs) {
        return applyPacketBytes(payload, nowMs).packet();
    }

    /**
     * Applies one S2C payload and reports whether it was accepted. A stale-generation
     * {@code SNAPSHOT}, a stale/tombstoned {@code VISUAL_DATA}, and a no-op
     * {@code VISUAL_DELETE} all report {@code accepted == false} with
     * {@code activeSnapshot} still pointing at the latest retained snapshot, so callers
     * can skip GPU-cache invalidation and screen updates for rejected packets.
     */
    public synchronized ApplyResult applyPacketBytes(byte[] payload) {
        return applyPacketBytes(payload, System.currentTimeMillis());
    }

    public synchronized ApplyResult applyPacketBytes(byte[] payload, long nowMs) {
        CookingProtocolCodec.S2cPacket packet = CookingProtocolCodec.decodeS2C(payload);
        boolean accepted = applyPacketLocked(packet, nowMs);
        return new ApplyResult(packet, accepted, snapshot.get());
    }

    /** Alias for {@link #onPacketBytes(byte[])}. */
    public synchronized CookingProtocolCodec.S2cPacket onS2cBytes(byte[] payload) {
        return onPacketBytes(payload, System.currentTimeMillis());
    }

    public synchronized CookingProtocolCodec.S2cPacket applyPacket(CookingProtocolCodec.S2cPacket packet) {
        if (packet == null) {
            throw new IllegalArgumentException("packet must not be null");
        }
        applyPacketLocked(packet, System.currentTimeMillis());
        return packet;
    }

    /** Strict B-238 guard on the latest snapshot root ({@code equipmentContractVersion == 2}). */
    public boolean hasStrictEquipmentContract() {
        return snapshot.get().hasStrictEquipmentContract();
    }

    /** True when the given utensil row may be bought against the latest snapshot root. */
    public boolean isEquipmentPurchasable(ShopItem item) {
        CookingSnapshot current = snapshot.get();
        return item != null
                && item.equipment()
                && item.hasUsableEquipmentQuote(current.equipmentContractVersion())
                && item.resolveEquipmentRejectReason(current.equipmentContractVersion()) == null;
    }

    /** Player-facing reject reason for a shop row, or {@code null} when purchasable. */
    public EquipmentRejectReason equipmentRejectReason(ShopItem item) {
        if (item == null) {
            return EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED;
        }
        return item.resolveEquipmentRejectReason(snapshot.get().equipmentContractVersion());
    }

    public synchronized CookingSnapshot applySnapshot(CookingSnapshot incoming) {
        return applySnapshotLocked(incoming, System.currentTimeMillis());
    }

    /**
     * @return {@code true} if accepted (stored), {@code false} if ignored as stale/tombstoned
     */
    public synchronized boolean applyVisualData(CookingVisualData incoming) {
        if (incoming == null || incoming.visualKey() == null || incoming.visualKey().isBlank()) {
            return false;
        }
        Integer tombstone = deletedRevisions.get(incoming.visualKey());
        if (tombstone != null && incoming.revision() <= tombstone) {
            return false;
        }
        CookingVisualData existing = visuals.get(incoming.visualKey());
        if (existing != null && existing.revision() >= incoming.revision()) {
            return false;
        }
        visuals.put(incoming.visualKey(), incoming);
        // A newer revision than the tombstone means the art was re-created: clear the
        // tombstone so isDeleted() does not keep reporting it as deleted forever.
        deletedRevisions.remove(incoming.visualKey());
        return true;
    }

    /**
     * Records a tombstone and drops any cached copy that is not newer than the deletion.
     *
     * @return {@code true} if the tombstone was newly recorded/advanced or a cached copy
     *     was removed; {@code false} for a duplicate/stale deletion that changes nothing
     */
    public synchronized boolean applyVisualDelete(CookingVisualDelete incoming) {
        if (incoming == null || incoming.visualKey() == null || incoming.visualKey().isBlank()) {
            return false;
        }
        String key = incoming.visualKey();
        CookingVisualData existing = visuals.get(key);
        if (existing != null && existing.revision() > incoming.revision()) {
            return false;
        }
        Integer before = deletedRevisions.get(key);
        deletedRevisions.merge(key, incoming.revision(), Math::max);
        boolean tombstoneUpdated =
                before == null || incoming.revision() > before;
        if (existing != null && existing.revision() <= incoming.revision()) {
            visuals.remove(key);
            return true;
        }
        return tombstoneUpdated;
    }

    public synchronized CookingVisualData visual(String visualKey) {
        if (visualKey == null || visualKey.isBlank()) {
            return null;
        }
        return visuals.get(visualKey.trim());
    }

    /** Alias for {@link #visual(String)}. */
    public synchronized CookingVisualData getVisual(String visualKey) {
        return visual(visualKey);
    }

    public synchronized boolean containsVisual(String visualKey) {
        return visual(visualKey) != null;
    }

    public synchronized int visualCount() {
        return visuals.size();
    }

    public synchronized List<String> visualKeys() {
        return new ArrayList<>(visuals.keySet());
    }

    public synchronized Map<String, CookingVisualData> visualMap() {
        return new LinkedHashMap<>(visuals);
    }

    /** Tombstoned revision for {@code visualKey}, or {@code -1} when not tombstoned. */
    public synchronized int deletedRevision(String visualKey) {
        if (visualKey == null || visualKey.isBlank()) {
            return -1;
        }
        Integer rev = deletedRevisions.get(visualKey.trim());
        return rev == null ? -1 : rev;
    }

    public synchronized boolean isDeleted(String visualKey) {
        if (visualKey == null || visualKey.isBlank()) {
            return false;
        }
        return visuals.get(visualKey.trim()) == null && deletedRevision(visualKey) >= 0;
    }

    /** Defensive copy of the tombstone map ({@code visualKey -> deleted revision}). */
    public synchronized Map<String, Integer> deletedRevisions() {
        return new LinkedHashMap<>(deletedRevisions);
    }

    public synchronized void clear() {
        snapshot.set(CookingSnapshot.empty());
        lastUpdatedMs.set(0L);
        revision.set(0L);
        visuals.clear();
        deletedRevisions.clear();
    }

    private CookingSnapshot applySnapshotLocked(CookingSnapshot incoming, long nowMs) {
        if (incoming == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        CookingSnapshot current = snapshot.get();
        if (revision.get() > 0L && incoming.generation() < current.generation()) {
            return current;
        }
        snapshot.set(incoming);
        lastUpdatedMs.set(Math.max(0L, nowMs));
        revision.incrementAndGet();
        return incoming;
    }

    private boolean applyPacketLocked(CookingProtocolCodec.S2cPacket packet, long nowMs) {
        if (packet instanceof CookingProtocolCodec.SnapshotPacket sp) {
            CookingSnapshot applied = applySnapshotLocked(sp.snapshot(), nowMs);
            return applied == sp.snapshot();
        } else if (packet instanceof CookingProtocolCodec.VisualDataPacket vp) {
            boolean accepted = applyVisualData(vp.visual());
            lastUpdatedMs.set(Math.max(0L, nowMs));
            return accepted;
        } else if (packet instanceof CookingProtocolCodec.VisualDeletePacket dp) {
            boolean accepted = applyVisualDelete(dp.deletion());
            lastUpdatedMs.set(Math.max(0L, nowMs));
            return accepted;
        }
        return false;
    }
}
