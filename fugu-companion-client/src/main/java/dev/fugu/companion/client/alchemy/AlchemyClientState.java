package dev.fugu.companion.client.alchemy;

import dev.fugu.companion.client.alchemy.AlchemySnapshot.FuguEntry;
import dev.fugu.companion.client.alchemy.AlchemySnapshot.VanillaEntry;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Thread-safe client-side state holder for the latest {@link AlchemySnapshot}. */
public final class AlchemyClientState {
    private static final AlchemyClientState INSTANCE = new AlchemyClientState();
    public static final long CLOSE_SUPPRESS_NANOS = 900_000_000L;

    private final AtomicReference<AlchemySnapshot> current =
            new AtomicReference<>(AlchemySnapshot.EMPTY);
    private final AtomicReference<String> localSelectedFuguId = new AtomicReference<>("");
    private final AtomicReference<String> localSelectedVanillaId = new AtomicReference<>("");
    private final AtomicReference<String> vanillaModifier =
            new AtomicReference<>(AlchemyAction.MOD_NONE);
    private final AtomicLong closeSuppressUntilNanos = new AtomicLong(0L);

    private AlchemyClientState() {}

    public static AlchemyClientState get() {
        return INSTANCE;
    }

    public AlchemySnapshot snapshot() {
        return current.get();
    }

    public AlchemySnapshot onSnapshotBytes(byte[] bytes) {
        AlchemySnapshot decoded = AlchemyProtocolCodec.decodeSnapshotS2C(bytes);
        current.set(decoded);
        if (!decoded.open()) {
            closeSuppressUntilNanos.set(0L);
        }
        if (!decoded.selectedId().isEmpty()) {
            if (decoded.findFugu(decoded.selectedId()) != null) {
                localSelectedFuguId.set(decoded.selectedId());
            }
            if (decoded.findVanilla(decoded.selectedId()) != null) {
                localSelectedVanillaId.set(decoded.selectedId());
            }
        }
        return decoded;
    }

    public void markLocalClose(long nowNanos) {
        closeSuppressUntilNanos.set(nowNanos + CLOSE_SUPPRESS_NANOS);
    }

    public void clearCloseSuppression() {
        closeSuppressUntilNanos.set(0L);
    }

    public boolean isAutoOpenSuppressed(long nowNanos) {
        long until = closeSuppressUntilNanos.get();
        if (until <= 0L) {
            return false;
        }
        if (nowNanos >= until) {
            closeSuppressUntilNanos.compareAndSet(until, 0L);
            return false;
        }
        return true;
    }

    public void setSnapshotForTest(AlchemySnapshot snap) {
        AlchemySnapshot safe = snap == null ? AlchemySnapshot.EMPTY : snap;
        current.set(safe);
        if (!safe.selectedId().isEmpty()) {
            if (safe.findFugu(safe.selectedId()) != null || safe.fuguEntries().isEmpty()) {
                localSelectedFuguId.set(safe.selectedId());
            }
            if (safe.findVanilla(safe.selectedId()) != null) {
                localSelectedVanillaId.set(safe.selectedId());
            }
        } else {
            localSelectedFuguId.set("");
            localSelectedVanillaId.set("");
        }
    }

    public String effectiveSelectedFuguId(List<FuguEntry> entries) {
        String local = localSelectedFuguId.get();
        if (!local.isEmpty() && containsFugu(entries, local)) {
            return local;
        }
        AlchemySnapshot snap = current.get();
        if (!snap.selectedId().isEmpty() && containsFugu(entries, snap.selectedId())) {
            return snap.selectedId();
        }
        return (entries == null || entries.isEmpty()) ? local : entries.get(0).id();
    }

    public String effectiveSelectedVanillaId(List<VanillaEntry> entries) {
        String local = localSelectedVanillaId.get();
        if (!local.isEmpty() && containsVanilla(entries, local)) {
            return local;
        }
        AlchemySnapshot snap = current.get();
        if (!snap.selectedId().isEmpty() && containsVanilla(entries, snap.selectedId())) {
            return snap.selectedId();
        }
        return (entries == null || entries.isEmpty()) ? local : entries.get(0).id();
    }

    public String effectiveSelectedId() {
        AlchemySnapshot snap = current.get();
        if (!snap.selectedId().isEmpty()) {
            return snap.selectedId();
        }
        String fugu = localSelectedFuguId.get();
        return !fugu.isEmpty() ? fugu : localSelectedVanillaId.get();
    }

    public void setLocalSelectedFuguId(String id) {
        localSelectedFuguId.set(id == null ? "" : id);
    }

    public void setLocalSelectedVanillaId(String id) {
        localSelectedVanillaId.set(id == null ? "" : id);
    }

    public String vanillaModifier() {
        return vanillaModifier.get();
    }

    public void cycleVanillaModifier() {
        vanillaModifier.updateAndGet(AlchemyAction::nextModifier);
    }

    public void setVanillaModifier(String modifier) {
        if (modifier != null && AlchemyAction.VALID_MODIFIERS.contains(modifier)) {
            vanillaModifier.set(modifier);
        }
    }

    public void reset() {
        current.set(AlchemySnapshot.EMPTY);
        localSelectedFuguId.set("");
        localSelectedVanillaId.set("");
        vanillaModifier.set(AlchemyAction.MOD_NONE);
        closeSuppressUntilNanos.set(0L);
    }

    private static boolean containsFugu(List<FuguEntry> entries, String id) {
        if (entries == null || id == null || id.isEmpty()) {
            return false;
        }
        for (FuguEntry e : entries) {
            if (e.id().equalsIgnoreCase(id)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsVanilla(List<VanillaEntry> entries, String id) {
        if (entries == null || id == null || id.isEmpty()) {
            return false;
        }
        for (VanillaEntry e : entries) {
            if (e.id().equalsIgnoreCase(id)) {
                return true;
            }
        }
        return false;
    }
}
