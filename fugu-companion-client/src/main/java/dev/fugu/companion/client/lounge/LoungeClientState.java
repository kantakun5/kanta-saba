package dev.fugu.companion.client.lounge;

/**
 * Thread-safe singleton client state holder for the latest {@link LoungeSnapshot} and monotonic
 * version counter.
 */
public final class LoungeClientState {
    private static final LoungeClientState INSTANCE = new LoungeClientState();

    private final Object lock = new Object();
    private LoungeSnapshot snapshot = LoungeSnapshot.EMPTY;
    private long version;

    private LoungeClientState() {}

    public static LoungeClientState get() {
        return INSTANCE;
    }

    public LoungeSnapshot current() {
        synchronized (lock) {
            return snapshot;
        }
    }

    public long version() {
        synchronized (lock) {
            return version;
        }
    }

    public LoungeSnapshot onSnapshotBytes(byte[] bytes) {
        LoungeSnapshot decoded = LoungeProtocolCodec.decodeSnapshotS2C(bytes);
        synchronized (lock) {
            snapshot = decoded;
            version++;
            return decoded;
        }
    }

    public void setSnapshotForTest(LoungeSnapshot next) {
        synchronized (lock) {
            snapshot = next == null ? LoungeSnapshot.EMPTY : next;
            version++;
        }
    }

    /** Clears state on client disconnect. */
    public void clear() {
        synchronized (lock) {
            snapshot = LoungeSnapshot.EMPTY;
            version++;
        }
    }
}
