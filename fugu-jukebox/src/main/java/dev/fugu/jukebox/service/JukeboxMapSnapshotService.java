package dev.fugu.jukebox.service;

import dev.fugu.api.map.JukeboxMapSnapshotSpi;
import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.security.JukeboxToken;
import dev.fugu.jukebox.core.viz.VizFile;
import dev.fugu.jukebox.store.LibraryStore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Paper-side implementation of {@link JukeboxMapSnapshotSpi} exposing active jukebox playback
 * snapshots and short-lived (90s) read tokens for the FuguMap gateway.
 */
public final class JukeboxMapSnapshotService implements JukeboxMapSnapshotSpi {
    private static final long MAP_READ_TOKEN_TTL_SECONDS = 90L;
    private static final int VIZ_NEGATIVE_CACHE_MAX_ENTRIES = 64;
    private static final long VIZ_NEGATIVE_TTL_MS = 10_000L;

    private final PlaybackManager playbackManager;
    private final LibraryStore libraryStore;
    private final Supplier<JukeboxConfig> configSupplier;
    private final LongSupplier clock;
    private final Map<String, Long> vizNegativeCache = Collections.synchronizedMap(
            new LinkedHashMap<>(VIZ_NEGATIVE_CACHE_MAX_ENTRIES + 1, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                    return size() > VIZ_NEGATIVE_CACHE_MAX_ENTRIES;
                }
            }
    );

    public JukeboxMapSnapshotService(
            PlaybackManager playbackManager,
            LibraryStore libraryStore,
            JukeboxConfig jukeboxConfig
    ) {
        this(
                playbackManager,
                libraryStore,
                () -> Objects.requireNonNull(jukeboxConfig, "jukeboxConfig"),
                System::currentTimeMillis
        );
    }

    public JukeboxMapSnapshotService(
            PlaybackManager playbackManager,
            LibraryStore libraryStore,
            Supplier<JukeboxConfig> configSupplier
    ) {
        this(playbackManager, libraryStore, configSupplier, System::currentTimeMillis);
    }

    JukeboxMapSnapshotService(
            PlaybackManager playbackManager,
            LibraryStore libraryStore,
            Supplier<JukeboxConfig> configSupplier,
            LongSupplier clock
    ) {
        this.playbackManager = Objects.requireNonNull(playbackManager, "playbackManager");
        this.libraryStore = Objects.requireNonNull(libraryStore, "libraryStore");
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
        this.clock = clock != null ? clock : System::currentTimeMillis;
    }

    @Override
    public List<JukeboxSessionSnapshot> snapshotActiveSessions() {
        long nowMs = Math.max(0L, clock.getAsLong());
        List<JukeboxSessionSnapshot> snapshots = new ArrayList<>();
        for (PlaybackSession session : playbackManager.activeSessions()) {
            if (session == null) {
                continue;
            }
            PlaybackSession.Snapshot snap = session.captureSnapshot(nowMs);
            long rawPositionMs = Math.max(0L, snap.positionMs());
            boolean paused = snap.paused();
            double x = finiteOrZero(snap.x());
            double y = finiteOrZero(snap.y());
            double z = finiteOrZero(snap.z());
            double maxRange = Double.isFinite(snap.maxRange()) ? Math.max(0.0, snap.maxRange()) : 0.0;
            String ownerName = nonNull(snap.ownerName());
            String bukkitWorldName = nonNull(snap.bukkitWorldName());

            if (snap.mode() == PlaybackSession.Mode.VANILLA_DISC) {
                snapshots.add(new JukeboxSessionSnapshot(
                        snap.sessionId(),
                        JukeboxMode.VANILLA_DISC,
                        snap.ownerUuid(),
                        ownerName,
                        bukkitWorldName,
                        x,
                        y,
                        z,
                        maxRange,
                        nonBlank(snap.discDisplayTitle(), snap.discSoundId()),
                        "",
                        "",
                        "",
                        rawPositionMs,
                        0L,
                        paused,
                        new byte[0]
                ));
                continue;
            }

            TrackMeta track = snap.track();
            if (track == null) {
                continue; // Fail-closed: skip malformed non-disc session without track metadata.
            }

            JukeboxMode mode = snap.mode() == PlaybackSession.Mode.BACKPACK
                    ? JukeboxMode.BACKPACK
                    : JukeboxMode.PLACED;
            String audioHash = nonNull(track.audioHash());
            String coverHash = nonNull(track.coverHash());
            long durationMs = Math.max(0L, track.durationMs());
            long positionMs = durationMs > 0L ? Math.min(rawPositionMs, durationMs) : rawPositionMs;
            byte[] vizSample8 = (!paused && !audioHash.isEmpty())
                    ? computeVizSample8(audioHash, positionMs, nowMs)
                    : new byte[0];

            snapshots.add(new JukeboxSessionSnapshot(
                    snap.sessionId(),
                    mode,
                    snap.ownerUuid(),
                    ownerName,
                    bukkitWorldName,
                    x,
                    y,
                    z,
                    maxRange,
                    nonNull(track.title()),
                    nonNull(track.artist()),
                    audioHash,
                    coverHash,
                    positionMs,
                    durationMs,
                    paused,
                    vizSample8
            ));
        }
        return List.copyOf(snapshots);
    }

    @Override
    public JukeboxReadTokenResult mintReadToken(
            UUID viewerMcUuid,
            String sessionId,
            JukeboxMediaKind kind,
            long nowMs
    ) {
        if (viewerMcUuid == null || sessionId == null || sessionId.isBlank() || kind == null) {
            return denied("session_not_found");
        }
        PlaybackSession session = playbackManager.findSessionById(sessionId).orElse(null);
        if (session == null) {
            return denied("session_not_found");
        }
        PlaybackSession.Snapshot snap = session.captureSnapshot(nowMs);
        if (snap.mode() == PlaybackSession.Mode.VANILLA_DISC) {
            return denied("vanilla_disc_unsupported");
        }
        TrackMeta track = snap.track();
        if (track == null) {
            return denied("session_not_found");
        }
        if (!viewerMcUuid.equals(snap.ownerUuid())
                && !libraryStore.getSettings(snap.ownerUuid()).allowSyncListen()) {
            return denied("sync_listen_disabled");
        }
        String targetHash = kind == JukeboxMediaKind.AUDIO ? track.audioHash() : track.coverHash();
        if (!JukeboxToken.isValidSha256Hex(targetHash)) {
            return denied("media_hash_missing");
        }
        JukeboxConfig cfg = configSupplier.get();
        String secret = cfg != null ? cfg.sharedSecret() : null;
        String deploymentId = cfg != null ? cfg.deploymentId() : null;
        if (secret == null || secret.isBlank() || deploymentId == null || deploymentId.isBlank()) {
            return denied("secret_not_configured");
        }
        long expEpochSec = Math.max(1L, (nowMs / 1000L) + MAP_READ_TOKEN_TTL_SECONDS);
        long expiresAtMs = expEpochSec * 1000L;
        String tokenKind = kind == JukeboxMediaKind.AUDIO ? JukeboxToken.KIND_AUDIO : JukeboxToken.KIND_COVER;
        String token = JukeboxToken.mint(
                secret,
                viewerMcUuid.toString(),
                deploymentId,
                targetHash,
                tokenKind,
                expEpochSec
        );
        return new JukeboxReadTokenResult(true, "", token, targetHash, expiresAtMs);
    }

    private byte[] computeVizSample8(String audioHash, long positionMs, long nowMs) {
        if (!JukeboxToken.isValidSha256Hex(audioHash)) {
            return new byte[0];
        }
        VizFile viz = loadVizWithNegativeCache(audioHash, nowMs);
        if (viz == null || viz.frameCount() <= 0 || viz.frameStepMs() <= 0) {
            return new byte[0];
        }
        long rawIdx = Math.max(0L, positionMs / viz.frameStepMs());
        int frameIndex = (int) Math.min(viz.frameCount() - 1L, rawIdx);
        return ListeningRosterService.downsample16To8(viz.frameBytes(frameIndex));
    }

    private VizFile loadVizWithNegativeCache(String audioHash, long nowMs) {
        Long failedAtMs = vizNegativeCache.get(audioHash);
        if (failedAtMs != null) {
            if (nowMs >= failedAtMs && (nowMs - failedAtMs) < VIZ_NEGATIVE_TTL_MS) {
                return null;
            }
            vizNegativeCache.remove(audioHash, failedAtMs);
        }
        try {
            Optional<VizFile> loaded = libraryStore.loadVizFile(audioHash);
            if (loaded.isPresent()) {
                vizNegativeCache.remove(audioHash);
                return loaded.get();
            }
            vizNegativeCache.put(audioHash, nowMs);
        } catch (RuntimeException ignored) {
            vizNegativeCache.put(audioHash, nowMs);
        }
        return null;
    }

    private static JukeboxReadTokenResult denied(String reason) {
        return new JukeboxReadTokenResult(false, reason, "", "", 0L);
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }

    private static String nonBlank(String primary, String fallback) {
        if (primary != null && !primary.isBlank()) {
            return primary;
        }
        if (fallback != null && !fallback.isBlank()) {
            return fallback;
        }
        return "";
    }

    private static double finiteOrZero(double value) {
        return Double.isFinite(value) ? value : 0.0;
    }
}
