package dev.fugu.api.map;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Jukebox map snapshot SPI (pure Java, no Bukkit/Paper types).
 *
 * <p>Provides the active jukebox sessions for map rendering and mints short-lived read tokens so
 * the map gateway can fetch audio/cover media without holding any media-gateway secret.
 */
public interface JukeboxMapSnapshotSpi {

    enum JukeboxMode {
        PLACED,
        BACKPACK,
        VANILLA_DISC
    }

    enum JukeboxMediaKind {
        AUDIO,
        COVER
    }

    /**
     * Immutable session snapshot. {@code audioHash} / {@code coverHash} may be empty for
     * {@link JukeboxMode#VANILLA_DISC}. {@code vizSample8} is defensively copied on construction
     * and on every accessor call, and is at most {@link #MAX_VIZ_SAMPLE_BYTES} bytes.
     */
    record JukeboxSessionSnapshot(
            String sessionId,
            JukeboxMode mode,
            UUID ownerUuid,
            String ownerName,
            String worldName,
            double x,
            double y,
            double z,
            double maxRange,
            String trackTitle,
            String artist,
            String audioHash,
            String coverHash,
            long positionMs,
            long durationMs,
            boolean paused,
            byte[] vizSample8) {

        public static final int MAX_VIZ_SAMPLE_BYTES = 8;

        public JukeboxSessionSnapshot {
            Objects.requireNonNull(sessionId, "sessionId");
            Objects.requireNonNull(mode, "mode");
            Objects.requireNonNull(ownerUuid, "ownerUuid");
            Objects.requireNonNull(ownerName, "ownerName");
            Objects.requireNonNull(worldName, "worldName");
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                throw new IllegalArgumentException("x/y/z must be finite");
            }
            if (!Double.isFinite(maxRange) || maxRange < 0) {
                throw new IllegalArgumentException(
                        "maxRange must be finite and >= 0: " + maxRange);
            }
            Objects.requireNonNull(trackTitle, "trackTitle");
            Objects.requireNonNull(artist, "artist");
            Objects.requireNonNull(audioHash, "audioHash");
            Objects.requireNonNull(coverHash, "coverHash");
            if (positionMs < 0) {
                throw new IllegalArgumentException("positionMs must be >= 0: " + positionMs);
            }
            if (durationMs < 0) {
                throw new IllegalArgumentException("durationMs must be >= 0: " + durationMs);
            }
            Objects.requireNonNull(vizSample8, "vizSample8");
            if (vizSample8.length > MAX_VIZ_SAMPLE_BYTES) {
                throw new IllegalArgumentException(
                        "vizSample8 length must be <= "
                                + MAX_VIZ_SAMPLE_BYTES
                                + ": "
                                + vizSample8.length);
            }
            vizSample8 = vizSample8.clone();
        }

        /** Returns a fresh copy so callers can never mutate the stored sample. */
        @Override
        public byte[] vizSample8() {
            return vizSample8.clone();
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof JukeboxSessionSnapshot other)) {
                return false;
            }
            return paused == other.paused
                    && Double.compare(x, other.x) == 0
                    && Double.compare(y, other.y) == 0
                    && Double.compare(z, other.z) == 0
                    && Double.compare(maxRange, other.maxRange) == 0
                    && positionMs == other.positionMs
                    && durationMs == other.durationMs
                    && sessionId.equals(other.sessionId)
                    && mode == other.mode
                    && ownerUuid.equals(other.ownerUuid)
                    && ownerName.equals(other.ownerName)
                    && worldName.equals(other.worldName)
                    && trackTitle.equals(other.trackTitle)
                    && artist.equals(other.artist)
                    && audioHash.equals(other.audioHash)
                    && coverHash.equals(other.coverHash)
                    && Arrays.equals(vizSample8, other.vizSample8);
        }

        @Override
        public int hashCode() {
            int result =
                    Objects.hash(
                            sessionId,
                            mode,
                            ownerUuid,
                            ownerName,
                            worldName,
                            x,
                            y,
                            z,
                            maxRange,
                            trackTitle,
                            artist,
                            audioHash,
                            coverHash,
                            positionMs,
                            durationMs,
                            paused);
            result = 31 * result + Arrays.hashCode(vizSample8);
            return result;
        }

        @Override
        public String toString() {
            return "JukeboxSessionSnapshot[sessionId="
                    + sessionId
                    + ", mode="
                    + mode
                    + ", ownerUuid="
                    + ownerUuid
                    + ", ownerName="
                    + ownerName
                    + ", worldName="
                    + worldName
                    + ", x="
                    + x
                    + ", y="
                    + y
                    + ", z="
                    + z
                    + ", maxRange="
                    + maxRange
                    + ", trackTitle="
                    + trackTitle
                    + ", artist="
                    + artist
                    + ", audioHash="
                    + audioHash
                    + ", coverHash="
                    + coverHash
                    + ", positionMs="
                    + positionMs
                    + ", durationMs="
                    + durationMs
                    + ", paused="
                    + paused
                    + ", vizSample8="
                    + Arrays.toString(vizSample8)
                    + "]";
        }
    }

    record JukeboxReadTokenResult(
            boolean allowed,
            String denialReason,
            String bearerToken,
            String targetHash,
            long expiresAtMs) {
        public JukeboxReadTokenResult {
            Objects.requireNonNull(denialReason, "denialReason");
            Objects.requireNonNull(bearerToken, "bearerToken");
            Objects.requireNonNull(targetHash, "targetHash");
            if (expiresAtMs < 0) {
                throw new IllegalArgumentException("expiresAtMs must be >= 0: " + expiresAtMs);
            }
            if (!allowed && !bearerToken.isEmpty()) {
                throw new IllegalArgumentException(
                        "denied result must not carry a bearerToken");
            }
            if (allowed && bearerToken.isEmpty()) {
                throw new IllegalArgumentException("allowed result must carry a bearerToken");
            }
        }

        /** Masks the bearer token so results are safe to log. */
        @Override
        public String toString() {
            return "JukeboxReadTokenResult[allowed="
                    + allowed
                    + ", denialReason="
                    + denialReason
                    + ", bearerToken=<redacted>"
                    + ", targetHash="
                    + targetHash
                    + ", expiresAtMs="
                    + expiresAtMs
                    + "]";
        }
    }

    /** Immutable snapshot of currently active sessions. */
    List<JukeboxSessionSnapshot> snapshotActiveSessions();

    JukeboxReadTokenResult mintReadToken(
            UUID viewerMcUuid, String sessionId, JukeboxMediaKind kind, long nowMs);
}
