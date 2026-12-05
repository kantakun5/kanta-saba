package dev.fugu.companion.client.raid;

/** Thread-safe singleton state holder for the active raid HUD overlay. */
public final class RaidHudState {
    private static final RaidHudState INSTANCE = new RaidHudState();

    private volatile RaidHudSnapshot latest = RaidHudSnapshot.inactive();
    private volatile long lastUpdatedMs;

    public RaidHudState() {}

    public static RaidHudState get() {
        return INSTANCE;
    }

    public RaidHudSnapshot onPayloadBytes(byte[] bytes) {
        RaidHudSnapshot decoded = RaidHudProtocolCodec.decodeS2C(bytes);
        this.latest = decoded;
        this.lastUpdatedMs = System.currentTimeMillis();
        return decoded;
    }

    public RaidHudSnapshot snapshot() {
        return latest;
    }

    public long lastUpdatedMs() {
        return lastUpdatedMs;
    }

    public void reset() {
        this.latest = RaidHudSnapshot.inactive();
        this.lastUpdatedMs = 0L;
    }
}
