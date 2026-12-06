package dev.fugu.companion.client.casino;

import java.util.concurrent.atomic.AtomicReference;

/** Singleton client-side holder for the latest {@link CasinoSnapshot}. */
public final class CasinoClientState {
    private static final CasinoClientState INSTANCE = new CasinoClientState();
    private final AtomicReference<CasinoSnapshot> current = new AtomicReference<>(CasinoSnapshot.EMPTY);

    private CasinoClientState() {}

    public static CasinoClientState get() {
        return INSTANCE;
    }

    public CasinoSnapshot snapshot() {
        return current.get();
    }

    public CasinoSnapshot onSnapshotBytes(byte[] bytes) {
        CasinoSnapshot decoded = CasinoProtocolCodec.decodeSnapshotS2C(bytes);
        current.set(decoded);
        return decoded;
    }

    public void setSnapshotForTest(CasinoSnapshot snap) {
        current.set(snap == null ? CasinoSnapshot.EMPTY : snap);
    }

    public void reset() {
        current.set(CasinoSnapshot.EMPTY);
    }
}
