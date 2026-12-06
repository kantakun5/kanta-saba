package dev.fugu.companion.client.fishing;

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

    public synchronized void clear() {
        snapshot.set(FishingSnapshot.empty());
        lastUpdatedMs.set(0L);
        revision.set(0L);
    }
}
