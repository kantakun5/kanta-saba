package dev.fugu.companion.client.treasury;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;

/** Thread-safe client state holder for {@code fugu:treasury_s2c} snapshots. */
public final class TreasuryClientState {
    private static final TreasuryClientState INSTANCE = new TreasuryClientState();
    private final AtomicReference<TreasurySnapshot> latest = new AtomicReference<>();

    private TreasuryClientState() {}

    public static TreasuryClientState get() {
        return INSTANCE;
    }

    public TreasurySnapshot onSnapshotBytes(byte[] payload) throws IOException {
        TreasurySnapshot decoded = TreasuryProtocolCodec.decodeSnapshotS2C(payload);
        latest.set(decoded);
        return decoded;
    }

    public void setSnapshot(TreasurySnapshot snapshot) {
        latest.set(snapshot);
    }

    public boolean hasSnapshot() {
        return latest.get() != null;
    }

    public TreasurySnapshot snapshot() {
        TreasurySnapshot snap = latest.get();
        return snap != null ? snap : TreasurySnapshot.empty();
    }

    public void clear() {
        latest.set(null);
    }
}
