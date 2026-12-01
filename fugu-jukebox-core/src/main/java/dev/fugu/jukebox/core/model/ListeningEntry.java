package dev.fugu.jukebox.core.model;

import java.util.Arrays;
import java.util.Objects;

/**
 * TAB roster entry representing a player currently listening to a jukebox session.
 * Intentionally carries NO authentication tokens or signed URLs (JB-05).
 */
public record ListeningEntry(
        String listenerUuid,
        String listenerName,
        String sessionId,
        String ownerUuid,
        String ownerName,
        String trackTitle,
        String trackArtist,
        String coverHash,
        boolean ownSession,
        byte[] miniBands8
) {
    public static final int MINI_BAND_COUNT = 8;

    public ListeningEntry {
        Objects.requireNonNull(listenerUuid, "listenerUuid");
        listenerName = listenerName == null ? "" : listenerName;
        Objects.requireNonNull(sessionId, "sessionId");
        ownerUuid = ownerUuid == null ? "" : ownerUuid;
        ownerName = ownerName == null ? "" : ownerName;
        trackTitle = trackTitle == null ? "" : trackTitle;
        trackArtist = trackArtist == null ? "" : trackArtist;
        coverHash = coverHash == null ? "" : coverHash;
        byte[] copy = new byte[MINI_BAND_COUNT];
        if (miniBands8 != null) {
            System.arraycopy(miniBands8, 0, copy, 0, Math.min(miniBands8.length, MINI_BAND_COUNT));
        }
        miniBands8 = copy;
    }

    @Override
    public byte[] miniBands8() {
        return miniBands8.clone();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ListeningEntry that)) return false;
        return ownSession == that.ownSession
                && Objects.equals(listenerUuid, that.listenerUuid)
                && Objects.equals(listenerName, that.listenerName)
                && Objects.equals(sessionId, that.sessionId)
                && Objects.equals(ownerUuid, that.ownerUuid)
                && Objects.equals(ownerName, that.ownerName)
                && Objects.equals(trackTitle, that.trackTitle)
                && Objects.equals(trackArtist, that.trackArtist)
                && Objects.equals(coverHash, that.coverHash)
                && Arrays.equals(miniBands8, that.miniBands8);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(
                listenerUuid, listenerName, sessionId, ownerUuid, ownerName,
                trackTitle, trackArtist, coverHash, ownSession
        );
        result = 31 * result + Arrays.hashCode(miniBands8);
        return result;
    }

    @Override
    public String toString() {
        return "ListeningEntry[" +
                "listenerUuid=" + listenerUuid +
                ", listenerName=" + listenerName +
                ", sessionId=" + sessionId +
                ", ownerUuid=" + ownerUuid +
                ", ownerName=" + ownerName +
                ", trackTitle=" + trackTitle +
                ", trackArtist=" + trackArtist +
                ", coverHash=" + coverHash +
                ", ownSession=" + ownSession +
                ", miniBands8=" + Arrays.toString(miniBands8) +
                ']';
    }
}
