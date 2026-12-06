package dev.fugu.companion.client.lounge;

/**
 * Thread-safe singleton client state holder for the latest {@link RouletteSnapshot} and monotonic
 * version counter.
 */
public final class RouletteClientState {
    private static final RouletteClientState INSTANCE = new RouletteClientState();

    private final Object lock = new Object();
    private RouletteSnapshot snapshot = RouletteSnapshot.EMPTY;
    private long version;

    private RouletteClientState() {}

    public static RouletteClientState get() {
        return INSTANCE;
    }

    public RouletteSnapshot current() {
        synchronized (lock) {
            return snapshot;
        }
    }

    public long version() {
        synchronized (lock) {
            return version;
        }
    }

    public RouletteSnapshot onSnapshotBytes(byte[] bytes) {
        RouletteSnapshot decoded = RouletteProtocolCodec.decodeSnapshotS2C(bytes);
        return onSnapshot(decoded);
    }

    public RouletteSnapshot onSnapshot(RouletteSnapshot next) {
        RouletteSnapshot stored = next == null ? RouletteSnapshot.EMPTY : next;
        synchronized (lock) {
            snapshot = stored;
            version++;
            return stored;
        }
    }

    /** Clears state on client disconnect. */
    public void clear() {
        synchronized (lock) {
            snapshot = RouletteSnapshot.EMPTY;
            version++;
        }
    }
}
