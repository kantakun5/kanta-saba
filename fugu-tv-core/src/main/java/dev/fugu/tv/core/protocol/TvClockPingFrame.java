package dev.fugu.tv.core.protocol;

/** {@code FTK1} client-to-server clock ping (direction byte 0x02). */
public record TvClockPingFrame(
        String pingId,
        long subscriptionGeneration,
        long clientSendMonoMs,
        long serverEpochMs,
        long expiresAtEpochMs) {

    public TvClockPingFrame {
        TvStateAnchorFrame.requireNonBlank(pingId, "pingId");
        if (subscriptionGeneration < 0 || clientSendMonoMs < 0 || serverEpochMs < 0 || expiresAtEpochMs < 0) {
            throw new IllegalArgumentException("clock frame values must not be negative");
        }
    }

    public static TvClockPingFrame ping(String pingId, long subscriptionGeneration, long clientSendMonoMs,
            long expiresAtEpochMs) {
        return new TvClockPingFrame(pingId, subscriptionGeneration, clientSendMonoMs, 0L, expiresAtEpochMs);
    }
}
