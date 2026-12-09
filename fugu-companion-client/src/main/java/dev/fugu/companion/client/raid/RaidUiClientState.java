package dev.fugu.companion.client.raid;

/**
 * Thread-safe singleton client-side holder for the latest {@link RaidUiSnapshot}, with
 * out-of-order sequence protection.
 */
public final class RaidUiClientState {
    private static final RaidUiClientState INSTANCE = new RaidUiClientState();

    private volatile RaidUiSnapshot latest = RaidUiSnapshot.closed();
    private volatile long lastReceivedAtMs;

    private RaidUiClientState() {}

    public static RaidUiClientState get() {
        return INSTANCE;
    }

    public synchronized RaidUiSnapshot onSnapshotBytes(byte[] bytes) {
        RaidUiSnapshot decoded = RaidUiProtocolCodec.decodeSnapshotS2C(bytes);
        RaidUiSnapshot current = this.latest;
        if (decoded.open()
                && decoded.seq() > 0L
                && current.open()
                && current.seq() > 0L
                && decoded.seq() < current.seq()) {
            return current;
        }
        this.latest = decoded;
        this.lastReceivedAtMs = System.currentTimeMillis();
        return decoded;
    }

    public RaidUiSnapshot latest() {
        return latest;
    }

    public long lastReceivedAtMs() {
        return lastReceivedAtMs;
    }

    public synchronized void setSnapshotForTest(RaidUiSnapshot snapshot) {
        this.latest = snapshot == null ? RaidUiSnapshot.closed() : snapshot;
        this.lastReceivedAtMs = System.currentTimeMillis();
    }

    public synchronized void reset() {
        this.latest = RaidUiSnapshot.closed();
        this.lastReceivedAtMs = 0L;
    }
}
