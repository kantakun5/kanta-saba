package dev.fugu.tv.core.protocol;

/** {@code FTK1} server-to-client clock pong (direction byte 0x01). */
public record TvClockPongFrame(
        String pingId,
        long subscriptionGeneration,
        long clientSendMonoMs,
        long serverEpochMs,
        long expiresAtEpochMs) {

    public TvClockPongFrame {
        TvStateAnchorFrame.requireNonBlank(pingId, "pingId");
        if (subscriptionGeneration < 0 || clientSendMonoMs < 0 || serverEpochMs < 0 || expiresAtEpochMs < 0) {
            throw new IllegalArgumentException("clock frame values must not be negative");
        }
    }

    public static TvClockPongFrame pong(String pingId, long subscriptionGeneration, long clientSendMonoMs,
            long serverEpochMs, long expiresAtEpochMs) {
        return new TvClockPongFrame(pingId, subscriptionGeneration, clientSendMonoMs, serverEpochMs, expiresAtEpochMs);
    }
}
