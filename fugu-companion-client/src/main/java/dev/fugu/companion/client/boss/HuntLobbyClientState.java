package dev.fugu.companion.client.boss;

import java.util.concurrent.atomic.AtomicReference;

/** Singleton pure-Java client state holder for the latest {@link HuntLobbySnapshot}. */
public final class HuntLobbyClientState {
    private static final HuntLobbyClientState INSTANCE = new HuntLobbyClientState();

    private final AtomicReference<HuntLobbySnapshot> current =
            new AtomicReference<>(HuntLobbySnapshot.EMPTY);

    private HuntLobbyClientState() {}

    public static HuntLobbyClientState get() {
        return INSTANCE;
    }

    /** Decodes incoming {@code FHL1} v1 bytes and updates the current snapshot. */
    public HuntLobbySnapshot onSnapshotBytes(byte[] data) {
        HuntLobbySnapshot decoded = HuntLobbyProtocolCodec.decodeS2c(data);
        current.set(decoded);
        return decoded;
    }

    public HuntLobbySnapshot current() {
        return current.get();
    }

    public void clear() {
        current.set(HuntLobbySnapshot.EMPTY);
    }
}
