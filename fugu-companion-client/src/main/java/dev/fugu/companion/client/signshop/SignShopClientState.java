package dev.fugu.companion.client.signshop;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;

/** Thread-safe client state holder for {@code fugu:signshop_s2c} snapshots. */
public final class SignShopClientState {
    private static final SignShopClientState INSTANCE = new SignShopClientState();
    private final AtomicReference<SignShopSnapshot> latest = new AtomicReference<>();

    private SignShopClientState() {}

    public static SignShopClientState get() {
        return INSTANCE;
    }

    public SignShopSnapshot onSnapshotBytes(byte[] payload) throws IOException {
        SignShopSnapshot decoded = SignShopProtocolCodec.decodeSnapshotS2C(payload);
        latest.set(decoded);
        return decoded;
    }

    public void setSnapshot(SignShopSnapshot snapshot) {
        latest.set(snapshot);
    }

    public boolean hasSnapshot() {
        return latest.get() != null;
    }

    public SignShopSnapshot snapshot() {
        SignShopSnapshot snap = latest.get();
        return snap != null ? snap : SignShopSnapshot.empty();
    }

    public void clear() {
        latest.set(null);
    }
}
