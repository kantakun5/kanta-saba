package dev.fugu.companion.client.gacha;

import java.util.concurrent.atomic.AtomicReference;

/** Thread-safe singleton client-side holder for the latest {@link GachaSnapshot}. */
public final class GachaClientState {
    private static final GachaClientState INSTANCE = new GachaClientState();
    private final AtomicReference<GachaSnapshot> current = new AtomicReference<>(GachaSnapshot.EMPTY);

    private GachaClientState() {}

    public static GachaClientState get() {
        return INSTANCE;
    }

    public GachaSnapshot snapshot() {
        return current.get();
    }

    public GachaSnapshot onSnapshotBytes(byte[] bytes) {
        GachaSnapshot decoded = GachaProtocolCodec.decodeSnapshotS2C(bytes);
        current.set(decoded);
        return decoded;
    }

    public void setSnapshotForTest(GachaSnapshot snap) {
        current.set(snap == null ? GachaSnapshot.EMPTY : snap);
    }

    public void reset() {
        current.set(GachaSnapshot.EMPTY);
    }
}
