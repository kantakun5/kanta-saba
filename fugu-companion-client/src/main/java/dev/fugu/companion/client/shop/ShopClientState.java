package dev.fugu.companion.client.shop;

/** Thread-safe client state holder for the 2-pane Companion shop screen. */
public final class ShopClientState {
    private static final ShopClientState INSTANCE = new ShopClientState();

    private volatile ShopSnapshot latest = ShopSnapshot.EMPTY;
    private volatile long receivedAtMs;
    private volatile boolean pendingAiThinking;

    public ShopClientState() {}

    public static ShopClientState get() {
        return INSTANCE;
    }

    public ShopSnapshot onSnapshotBytes(byte[] bytes) {
        ShopSnapshot decoded = ShopProtocolCodec.decodeSnapshotS2C(bytes);
        this.latest = decoded;
        this.receivedAtMs = System.currentTimeMillis();
        this.pendingAiThinking = decoded.aiThinking();
        return decoded;
    }

    public ShopSnapshot onSnapshot(ShopSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        this.latest = snapshot;
        this.receivedAtMs = System.currentTimeMillis();
        this.pendingAiThinking = snapshot.aiThinking();
        return snapshot;
    }

    public ShopSnapshot snapshot() {
        return latest;
    }

    public long receivedAtMs() {
        return receivedAtMs;
    }

    public boolean hasSnapshot() {
        return receivedAtMs > 0L;
    }

    public boolean isAiThinking() {
        return pendingAiThinking || latest.aiThinking();
    }

    public void setPendingAiThinking(boolean pendingAiThinking) {
        this.pendingAiThinking = pendingAiThinking;
    }

    public void clear() {
        this.latest = ShopSnapshot.EMPTY;
        this.receivedAtMs = 0L;
        this.pendingAiThinking = false;
    }
}
