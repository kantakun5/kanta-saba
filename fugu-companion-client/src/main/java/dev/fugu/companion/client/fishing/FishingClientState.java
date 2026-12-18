package dev.fugu.companion.client.fishing;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import dev.fugu.companion.client.fishing.FishingSnapshot.ShopItemEntry;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Thread-safe client state holder for the latest decoded {@link FishingSnapshot}. */
public final class FishingClientState {
    private static final FishingClientState INSTANCE = new FishingClientState();

    private final AtomicReference<FishingSnapshot> snapshot =
            new AtomicReference<>(FishingSnapshot.empty());
    private final AtomicLong revision = new AtomicLong(0L);
    private final AtomicLong lastUpdatedMs = new AtomicLong(0L);

    public FishingClientState() {}

    public static FishingClientState get() {
        return INSTANCE;
    }

    public FishingSnapshot snapshot() {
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

    public FishingSnapshot onSnapshotBytes(byte[] payload) {
        return onSnapshotBytes(payload, System.currentTimeMillis());
    }

    public synchronized FishingSnapshot onSnapshotBytes(byte[] payload, long nowMs) {
        FishingSnapshot decoded = FishingProtocolCodec.decodeSnapshotS2C(payload);
        snapshot.set(decoded);
        lastUpdatedMs.set(Math.max(0L, nowMs));
        revision.incrementAndGet();
        return decoded;
    }

    /** Strict B-238 guard on the latest snapshot root ({@code equipmentContractVersion == 2}). */
    public boolean hasStrictEquipmentContract() {
        return snapshot.get().hasStrictEquipmentContract();
    }

    /** True when the given shop row may be bought against the latest snapshot root. */
    public boolean isEquipmentPurchasable(ShopItemEntry entry) {
        return entry != null
                && entry.equipment()
                && entry.hasUsableEquipmentQuote(snapshot.get().equipmentContractVersion())
                && entry.resolveEquipmentRejectReason(snapshot.get().equipmentContractVersion()) == null;
    }

    /** Player-facing reject reason for a shop row, or {@code null} when purchasable. */
    public EquipmentRejectReason equipmentRejectReason(ShopItemEntry entry) {
        if (entry == null) {
            return EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED;
        }
        return entry.resolveEquipmentRejectReason(snapshot.get().equipmentContractVersion());
    }

    public synchronized void clear() {
        snapshot.set(FishingSnapshot.empty());
        lastUpdatedMs.set(0L);
        revision.set(0L);
    }
}
