package dev.fugu.companion.fabric.jukebox;

import dev.fugu.jukebox.core.ingest.CatalogSearchModels;
import dev.fugu.jukebox.core.model.Album;
import dev.fugu.jukebox.core.model.EqProfile;
import dev.fugu.jukebox.core.model.ListeningEntry;
import dev.fugu.jukebox.core.model.PlayerEqState;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.policy.EqPolicy;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import dev.fugu.jukebox.core.protocol.StrictJson;
import dev.fugu.jukebox.core.security.JukeboxToken;
import dev.fugu.jukebox.core.viz.VisualizerLookaheadBuffer;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Strictly isolated Jukebox client state store (JB-14).
 * Owns sessions, Sync Listen state/targets/clocks, tokens, visualizer lookahead buffers,
 * vanilla disc interrupt snapshots, library pages, nearby sessions, TAB roster (zero tokens, JB-05),
 * ingest status, and settings.
 */
public final class JukeboxClientState {
    public static final double VANILLA_DISC_MATCH_RADIUS_METERS = 0.6;

    public enum SessionMode {
        PLACED,
        BACKPACK,
        VANILLA_DISC;

        public static SessionMode parse(String raw) {
            if (raw == null) {
                return PLACED;
            }
            return switch (raw.trim().toUpperCase(Locale.ROOT)) {
                case "BACKPACK" -> BACKPACK;
                case "VANILLA_DISC" -> VANILLA_DISC;
                default -> PLACED;
            };
        }
    }

    public record ClientJukeboxSession(
            String sessionId,
            String instanceId,
            String ownerUuid,
            String ownerName,
            SessionMode mode,
            String world,
            double x,
            double y,
            double z,
            double maxRange,
            TrackMeta track,
            String discSoundId,
            long interruptEpoch,
            String audioUrl,
            String coverUrl,
            long startedAtServerMs,
            long serverNowMs,
            long receivedAtClientMs,
            long positionMs,
            boolean paused,
            EqProfile emitterEq,
            long emitterEqRevision,
            boolean syncListen,
            String syncHostUuid,
            String syncHostName,
            long syncSeq) {
        public ClientJukeboxSession(
                String sessionId,
                String instanceId,
                String ownerUuid,
                String ownerName,
                SessionMode mode,
                String world,
                double x,
                double y,
                double z,
                double maxRange,
                TrackMeta track,
                String discSoundId,
                long interruptEpoch,
                String audioUrl,
                String coverUrl,
                long startedAtServerMs,
                long serverNowMs,
                long receivedAtClientMs,
                long positionMs,
                boolean paused,
                EqProfile emitterEq,
                long emitterEqRevision) {
            this(
                    sessionId,
                    instanceId,
                    ownerUuid,
                    ownerName,
                    mode,
                    world,
                    x,
                    y,
                    z,
                    maxRange,
                    track,
                    discSoundId,
                    interruptEpoch,
                    audioUrl,
                    coverUrl,
                    startedAtServerMs,
                    serverNowMs,
                    receivedAtClientMs,
                    positionMs,
                    paused,
                    emitterEq,
                    emitterEqRevision,
                    false,
                    "",
                    "",
                    0L);
        }

        public ClientJukeboxSession withClock(long nextServerNowMs, long nextClientMs, long nextPositionMs, boolean nextPaused, long nextSyncSeq) {
            return new ClientJukeboxSession(
                    sessionId,
                    instanceId,
                    ownerUuid,
                    ownerName,
                    mode,
                    world,
                    x,
                    y,
                    z,
                    maxRange,
                    track,
                    discSoundId,
                    interruptEpoch,
                    audioUrl,
                    coverUrl,
                    startedAtServerMs,
                    nextServerNowMs,
                    nextClientMs,
                    nextPositionMs,
                    nextPaused,
                    emitterEq,
                    emitterEqRevision,
                    syncListen,
                    syncHostUuid,
                    syncHostName,
                    nextSyncSeq);
        }

        public long estimatedPositionMs(long nowClientMs) {
            if (paused) {
                return Math.max(0L, positionMs);
            }
            long elapsed = Math.max(0L, nowClientMs - receivedAtClientMs);
            long pos = Math.max(0L, positionMs) + elapsed;
            if (track != null && track.durationMs() > 0L) {
                return Math.min(pos, track.durationMs());
            }
            return pos;
        }
    }

    /**
     * Immutable snapshot entry for lock-free SoundEngineMixin vanilla disc interrupt matching (JB-12).
     */
    public record VanillaDiscInterrupt(
            String sessionId,
            String instanceId,
            String ownerUuid,
            String world,
            double x,
            double y,
            double z,
            double maxRange,
            String discSoundId,
            long interruptEpoch,
            EqProfile emitterEq) {
        public boolean matches(String clientWorld, double soundX, double soundY, double soundZ, String soundId) {
            if (interruptEpoch <= 0L) {
                return false;
            }
            if (!worldsMatch(world, clientWorld)) {
                return false;
            }
            if (!soundIdsMatch(discSoundId, soundId)) {
                return false;
            }
            double distDirect = dist3d(soundX, soundY, soundZ, x, y, z);
            if (distDirect <= VANILLA_DISC_MATCH_RADIUS_METERS) {
                return true;
            }
            // Support servers sending integer block origin (bx, by, bz) while Minecraft plays at block center (+0.5)
            if (isWholeNumber(x) && isWholeNumber(y) && isWholeNumber(z)
                    && isHalfCentered(soundX) && isHalfCentered(soundY) && isHalfCentered(soundZ)) {
                return dist3d(soundX, soundY, soundZ, x + 0.5, y + 0.5, z + 0.5)
                        <= VANILLA_DISC_MATCH_RADIUS_METERS;
            }
            return false;
        }
    }

    public record CoverTokenEntry(String hash, String coverUrl, String coverToken) {}

    public record LibrarySnapshot(int page, int totalPages, List<TrackMeta> tracks, List<Album> albums) {
        public static final LibrarySnapshot EMPTY = new LibrarySnapshot(0, 1, List.of(), List.of());
    }

    public record NearbyPlayingEntry(
            String sessionId,
            String ownerUuid,
            String ownerName,
            String trackId,
            String title,
            String artist,
            String coverHash,
            long durationMs,
            double distance) {}

    public record OpenUiRequest(String instanceId, String ownerUuid, boolean isOwner, String tab) {}

    public record IngestStatus(String jobId, String state, String message, String trackTitle, long updatedAtMs) {
        public static final IngestStatus IDLE = new IngestStatus("", "IDLE", "", "", 0L);
    }

    public record ToastMessage(String level, String message, long receivedAtMs) {}

    public record SearchResultSnapshot(
            String requestId,
            CatalogSearchModels.SearchSource source,
            String query,
            List<CatalogSearchModels.CatalogSearchItem> items,
            String error,
            boolean searching,
            long updatedAtMs) {
        public static final SearchResultSnapshot EMPTY =
                new SearchResultSnapshot("", CatalogSearchModels.SearchSource.APPLE, "", List.of(), "", false, 0L);
    }

    public interface StateEventListener {
        default void onHelloAck(long epoch, String mediaBaseUrl, String gatewayMode, PlayerJukeboxSettings settings) {}
        default void onSettingsSync(PlayerJukeboxSettings settings) {}
        default void onSessionUpsert(ClientJukeboxSession session) {}
        default void onSessionStop(String sessionId, String instanceId, long interruptEpoch) {}
        default void onSessionTokenRefresh(String sessionId) {}
        default void onSyncState(JukeboxProtocol.SyncState syncState) {}
        default void onSyncTargets(List<JukeboxProtocol.SyncTarget> syncTargets) {}
        default void onSyncClock(JukeboxProtocol.SyncClock syncClock, long nowClientMs) {}
        default void onCoverToken(CoverTokenEntry entry) {}
        default void onOpenUi(OpenUiRequest request) {}
        default void onToast(ToastMessage toast) {}
        default void onReset(boolean disconnect) {}
    }

    private static final JukeboxProtocol.SyncState EMPTY_SYNC_STATE =
            new JukeboxProtocol.SyncState(false, "", "", "", JukeboxProtocol.SPATIAL_MODE_NONE);

    private final JukeboxVolumeController volumeController;
    private volatile long connectionEpoch;
    private volatile boolean helloReceived;
    private volatile String mediaBaseUrl = "";
    private volatile String gatewayMode = "GATEWAY";
    private volatile PlayerJukeboxSettings settings = PlayerJukeboxSettings.defaults();

    private final ConcurrentHashMap<String, ClientJukeboxSession> sessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Integer, String> sessionHashToId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, VisualizerLookaheadBuffer> vizBuffers = new ConcurrentHashMap<>();
    private final AtomicReference<List<VanillaDiscInterrupt>> interruptSnapshot = new AtomicReference<>(List.of());

    // Isolated token store (never shared with FuguCompanion upload SESSION/tokens)
    private final ConcurrentHashMap<String, String> sessionAudioTokens = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> sessionCoverTokens = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CoverTokenEntry> coverTokensByHash = new ConcurrentHashMap<>();
    private final Set<String> requestedCoverHashes = ConcurrentHashMap.newKeySet();

    private volatile LibrarySnapshot library = LibrarySnapshot.EMPTY;
    private volatile List<NearbyPlayingEntry> nearbyPlaying = List.of();
    private volatile JukeboxProtocol.SyncState syncState = EMPTY_SYNC_STATE;
    private volatile List<JukeboxProtocol.SyncTarget> syncTargets = List.of();
    private volatile JukeboxProtocol.SyncClock lastSyncClock;
    private final ConcurrentHashMap<UUID, ListeningEntry> tabRoster = new ConcurrentHashMap<>();
    private volatile IngestStatus ingestStatus = IngestStatus.IDLE;
    private volatile ToastMessage lastToast;
    private volatile SearchResultSnapshot searchResults = SearchResultSnapshot.EMPTY;

    private volatile Consumer<String> coverTokenRequester = hash -> {};
    private volatile Predicate<String> coverCachedChecker = hash -> false;
    private volatile StateEventListener eventListener = new StateEventListener() {};

    public JukeboxClientState() {
        this(new JukeboxVolumeController());
    }

    public JukeboxClientState(JukeboxVolumeController volumeController) {
        this.volumeController = Objects.requireNonNull(volumeController, "volumeController");
    }

    public JukeboxVolumeController volumeController() {
        return volumeController;
    }

    public void setCoverTokenRequester(Consumer<String> requester) {
        this.coverTokenRequester = requester == null ? hash -> {} : requester;
    }

    public void setCoverCachedChecker(Predicate<String> checker) {
        this.coverCachedChecker = checker == null ? hash -> false : checker;
    }

    public void setEventListener(StateEventListener listener) {
        this.eventListener = listener == null ? new StateEventListener() {} : listener;
    }

    public void handleS2cBytes(byte[] bytes) {
        handleS2cBytes(bytes, System.currentTimeMillis());
    }

    public void handleS2cBytes(byte[] bytes, long nowClientMs) {
        if (bytes == null || bytes.length == 0 || bytes.length > JukeboxProtocol.MAX_FRAME_BYTES) {
            return;
        }
        if (JukeboxProtocol.isVizBundleFrame(bytes)) {
            JukeboxProtocol.VizBundle bundle = JukeboxProtocol.decodeVizBundle(bytes);
            handleVizBundle(bundle);
            return;
        }
        JukeboxProtocol.Envelope env = JukeboxProtocol.decodeEnvelope(bytes);
        Map<String, Object> p = env.payload();
        switch (env.op()) {
            case "HELLO_ACK" -> handleHelloAck(p);
            case "SETTINGS_SYNC" -> handleSettingsSync(p);
            case "SESSION_UPSERT" -> handleSessionUpsert(p, nowClientMs);
            case "SESSION_STOP" -> handleSessionStop(p);
            case "SESSION_TOKEN_REFRESH" -> handleSessionTokenRefresh(p);
            case JukeboxProtocol.OP_SYNC_STATE -> handleSyncState(p);
            case JukeboxProtocol.OP_SYNC_TARGETS -> handleSyncTargets(p);
            case JukeboxProtocol.OP_SYNC_CLOCK -> handleSyncClock(p, nowClientMs);
            case "COVER_TOKEN" -> handleCoverToken(p);
            case "LIBRARY_PAGE" -> handleLibraryPage(p);
            case "NEARBY_PLAYING" -> handleNearbyPlaying(p);
            case "TAB_ROSTER" -> handleTabRoster(p);
            case "OPEN_UI" -> handleOpenUi(p);
            case "INGEST_STATUS" -> handleIngestStatus(p, nowClientMs);
            case JukeboxProtocol.OP_SEARCH_RESULTS -> handleSearchResults(p, nowClientMs);
            case "TOAST" -> handleToast(p, nowClientMs);
            default -> {
                // Ignore unknown forward-compatible ops cleanly
            }
        }
    }

    private void handleHelloAck(Map<String, Object> p) {
        long epoch = StrictJson.requireLong(p, "epoch");
        String base = StrictJson.optString(p, "mediaBaseUrl", "").trim();
        String mode = StrictJson.optString(p, "gatewayMode", "GATEWAY").trim().toUpperCase(Locale.ROOT);
        if (!"STANDALONE".equals(mode)) {
            mode = "GATEWAY";
        }
        PlayerJukeboxSettings incoming =
                p.containsKey("settings") && p.get("settings") instanceof Map<?, ?>
                        ? JukeboxProtocol.settingsFromMap(StrictJson.requireObject(p, "settings"))
                        : PlayerJukeboxSettings.defaults();
        this.connectionEpoch = epoch;
        this.mediaBaseUrl = base;
        this.gatewayMode = mode;
        this.settings = incoming;
        this.helloReceived = true;
        this.volumeController.onHelloAck(
                epoch, incoming.volumeRevision(), incoming.ownVolume(), incoming.othersVolume());
        eventListener.onHelloAck(epoch, base, mode, incoming);
    }

    private void handleSettingsSync(Map<String, Object> p) {
        if (!helloReceived) {
            return;
        }
        long epoch = optLong(p, "epoch", this.connectionEpoch);
        if (epoch != this.connectionEpoch) {
            return;
        }
        long ackSeq = optLong(p, "ackSeq", 0L);
        PlayerJukeboxSettings incoming =
                JukeboxProtocol.settingsFromMap(StrictJson.requireObject(p, "settings"));
        volumeController.onServerSync(
                epoch, incoming.volumeRevision(), ackSeq, incoming.ownVolume(), incoming.othersVolume());
        PlayerJukeboxSettings current = this.settings;
        PlayerEqState mergedEq = EqPolicy.applyServerSync(current.eq(), incoming.eq());
        PlayerJukeboxSettings merged =
                new PlayerJukeboxSettings(
                        volumeController.ownVolume(),
                        volumeController.othersVolume(),
                        Math.max(current.volumeRevision(), incoming.volumeRevision()),
                        mergedEq,
                        incoming.mobHeadbangEnabled(),
                        incoming.allowSyncListen());
        this.settings = merged;
        eventListener.onSettingsSync(merged);
    }

    private void handleSessionUpsert(Map<String, Object> p, long nowClientMs) {
        String sessionId = StrictJson.requireString(p, "sessionId");
        String instanceId = StrictJson.optString(p, "instanceId", "");
        String ownerUuid = StrictJson.optString(p, "ownerUuid", "");
        String ownerName = StrictJson.optString(p, "ownerName", "");
        SessionMode mode = SessionMode.parse(StrictJson.optString(p, "mode", "PLACED"));
        String world = StrictJson.optString(p, "world", "");
        double x = optDouble(p, "x", 0.0);
        double y = optDouble(p, "y", 0.0);
        double z = optDouble(p, "z", 0.0);
        double maxRange = optDouble(p, "maxRange", 48.0);
        TrackMeta track = null;
        Object rawTrack = p.get("track");
        if (rawTrack instanceof Map<?, ?>) {
            track = JukeboxProtocol.trackMetaFromMap(StrictJson.requireObject(p, "track"));
        }
        String discSoundId = StrictJson.optString(p, "discSoundId", "");
        long interruptEpoch = optLong(p, "interruptEpoch", 0L);
        String audioUrl = StrictJson.optString(p, "audioUrl", "");
        String coverUrl = StrictJson.optString(p, "coverUrl", "");
        String audioToken = StrictJson.optString(p, "audioToken", "");
        String coverToken = StrictJson.optString(p, "coverToken", "");
        long startedAtServerMs = optLong(p, "startedAtServerMs", 0L);
        long serverNowMs = optLong(p, "serverNowMs", startedAtServerMs);
        long positionMs = optLong(p, "positionMs", 0L);
        boolean paused = optBoolean(p, "paused", false);
        EqProfile emitterEq = null;
        Object rawEq = p.get("emitterEq");
        if (rawEq instanceof Map<?, ?>) {
            emitterEq = JukeboxProtocol.eqProfileFromMap(StrictJson.requireObject(p, "emitterEq"));
        }
        long emitterEqRevision = optLong(p, "emitterEqRevision", 0L);
        JukeboxProtocol.SessionSyncInfo syncInfo = JukeboxProtocol.sessionSyncInfoFromMap(p);

        ClientJukeboxSession prev = sessions.get(sessionId);
        if (prev != null && emitterEqRevision < prev.emitterEqRevision() && prev.emitterEq() != null) {
            emitterEq = prev.emitterEq();
            emitterEqRevision = prev.emitterEqRevision();
        }

        ClientJukeboxSession session =
                new ClientJukeboxSession(
                        sessionId,
                        instanceId,
                        ownerUuid,
                        ownerName,
                        mode,
                        world,
                        x,
                        y,
                        z,
                        maxRange,
                        track,
                        discSoundId,
                        interruptEpoch,
                        audioUrl,
                        coverUrl,
                        startedAtServerMs,
                        serverNowMs,
                        nowClientMs,
                        positionMs,
                        paused,
                        emitterEq,
                        emitterEqRevision,
                        syncInfo.syncListen(),
                        syncInfo.syncHostUuid(),
                        syncInfo.syncHostName(),
                        syncInfo.syncSeq());

        sessions.put(sessionId, session);
        sessionHashToId.put(JukeboxProtocol.hashSessionId(sessionId), sessionId);
        vizBuffers.computeIfAbsent(sessionId, ignored -> new VisualizerLookaheadBuffer());

        if (!audioToken.isBlank()) {
            sessionAudioTokens.put(sessionId, audioToken);
        }
        if (!coverToken.isBlank()) {
            sessionCoverTokens.put(sessionId, coverToken);
            if (track != null && JukeboxToken.isValidSha256Hex(track.coverHash()) && !coverUrl.isBlank()) {
                coverTokensByHash.put(
                        track.coverHash(), new CoverTokenEntry(track.coverHash(), coverUrl, coverToken));
            }
        }

        rebuildInterruptSnapshot();
        eventListener.onSessionUpsert(session);
    }

    private void handleSessionStop(Map<String, Object> p) {
        String sessionId = StrictJson.optString(p, "sessionId", "");
        String instanceId = StrictJson.optString(p, "instanceId", "");
        long interruptEpoch = optLong(p, "interruptEpoch", 0L);
        System.out.println("[jb-diag] handleSessionStop sessionId=" + sessionId + " instanceId=" + instanceId);

        if (!sessionId.isBlank()) {
            removeSession(sessionId);
        } else if (!instanceId.isBlank()) {
            for (ClientJukeboxSession s : List.copyOf(sessions.values())) {
                if (instanceId.equals(s.instanceId())) {
                    removeSession(s.sessionId());
                }
            }
        }
        rebuildInterruptSnapshot();
        eventListener.onSessionStop(sessionId, instanceId, interruptEpoch);
    }

    private void removeSession(String sessionId) {
        System.out.println("[jb-diag] removeSession id=" + sessionId + " present=" + sessions.containsKey(sessionId) + " sessions=" + sessions.size());
        sessions.remove(sessionId);
        sessionHashToId.remove(JukeboxProtocol.hashSessionId(sessionId));
        sessionAudioTokens.remove(sessionId);
        sessionCoverTokens.remove(sessionId);
        VisualizerLookaheadBuffer buf = vizBuffers.remove(sessionId);
        if (buf != null) {
            buf.clear();
        }
    }

    private void handleSessionTokenRefresh(Map<String, Object> p) {
        String sessionId = StrictJson.requireString(p, "sessionId");
        String audioToken = StrictJson.optString(p, "audioToken", "");
        String coverToken = StrictJson.optString(p, "coverToken", "");
        if (!audioToken.isBlank()) {
            sessionAudioTokens.put(sessionId, audioToken);
        }
        if (!coverToken.isBlank()) {
            sessionCoverTokens.put(sessionId, coverToken);
            ClientJukeboxSession s = sessions.get(sessionId);
            if (s != null
                    && s.track() != null
                    && JukeboxToken.isValidSha256Hex(s.track().coverHash())
                    && !s.coverUrl().isBlank()) {
                coverTokensByHash.put(
                        s.track().coverHash(),
                        new CoverTokenEntry(s.track().coverHash(), s.coverUrl(), coverToken));
            }
        }
        eventListener.onSessionTokenRefresh(sessionId);
    }

    private void handleSyncState(Map<String, Object> p) {
        JukeboxProtocol.SyncState next = JukeboxProtocol.syncStateFromMap(p);
        this.syncState = next;
        eventListener.onSyncState(next);
    }

    @SuppressWarnings("unchecked")
    private void handleSyncTargets(Map<String, Object> p) {
        List<JukeboxProtocol.SyncTarget> out = new ArrayList<>();
        Object raw = p.get("entries");
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> rawMap) {
                    JukeboxProtocol.SyncTarget target =
                            JukeboxProtocol.syncTargetFromMap((Map<String, Object>) rawMap);
                    out.add(target);
                    requestCoverTokenIfNeeded(target.coverHash());
                }
            }
        }
        List<JukeboxProtocol.SyncTarget> immutable = List.copyOf(out);
        this.syncTargets = immutable;
        eventListener.onSyncTargets(immutable);
    }

    private void handleSyncClock(Map<String, Object> p, long nowClientMs) {
        JukeboxProtocol.SyncClock clock = JukeboxProtocol.syncClockFromMap(p);
        this.lastSyncClock = clock;
        ClientJukeboxSession existing = sessions.get(clock.sessionId());
        if (existing != null && clock.syncSeq() >= existing.syncSeq()) {
            sessions.put(
                    clock.sessionId(),
                    existing.withClock(
                            clock.serverNowMs(),
                            nowClientMs,
                            clock.positionMs(),
                            clock.paused(),
                            clock.syncSeq()));
        }
        eventListener.onSyncClock(clock, nowClientMs);
    }

    private void handleCoverToken(Map<String, Object> p) {
        String hash = StrictJson.requireString(p, "hash");
        if (!JukeboxToken.isValidSha256Hex(hash)) {
            return;
        }
        String coverUrl = StrictJson.optString(p, "coverUrl", "");
        String coverToken = StrictJson.optString(p, "coverToken", "");
        if (coverToken.isBlank()) {
            return;
        }
        CoverTokenEntry entry = new CoverTokenEntry(hash, coverUrl, coverToken);
        coverTokensByHash.put(hash, entry);
        eventListener.onCoverToken(entry);
    }

    private void handleVizBundle(JukeboxProtocol.VizBundle bundle) {
        String sessionId = sessionHashToId.get(bundle.sessionIdHash32());
        if (sessionId == null) {
            return;
        }
        VisualizerLookaheadBuffer buf = vizBuffers.computeIfAbsent(sessionId, k -> new VisualizerLookaheadBuffer());
        buf.pushBundle(bundle);
    }

    @SuppressWarnings("unchecked")
    private void handleLibraryPage(Map<String, Object> p) {
        int page = (int) optLong(p, "page", 0L);
        int totalPages = Math.max(1, (int) optLong(p, "totalPages", 1L));
        List<TrackMeta> tracks = new ArrayList<>();
        Object rawTracks = p.get("tracks");
        if (rawTracks instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    tracks.add(JukeboxProtocol.trackMetaFromMap((Map<String, Object>) m));
                }
            }
        }
        List<Album> albums = new ArrayList<>();
        Object rawAlbums = p.get("albums");
        if (rawAlbums instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    albums.add(JukeboxProtocol.albumFromMap((Map<String, Object>) m));
                }
            }
        }
        this.library = new LibrarySnapshot(page, totalPages, List.copyOf(tracks), List.copyOf(albums));
        for (TrackMeta t : tracks) {
            requestCoverTokenIfNeeded(t.coverHash());
        }
    }

    @SuppressWarnings("unchecked")
    private void handleNearbyPlaying(Map<String, Object> p) {
        List<NearbyPlayingEntry> out = new ArrayList<>();
        Object raw = p.get("entries");
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> rawMap) {
                    Map<String, Object> m = (Map<String, Object>) rawMap;
                    String coverHash = StrictJson.optString(m, "coverHash", "");
                    out.add(
                            new NearbyPlayingEntry(
                                    StrictJson.optString(m, "sessionId", ""),
                                    StrictJson.optString(m, "ownerUuid", ""),
                                    StrictJson.optString(m, "ownerName", ""),
                                    StrictJson.optString(m, "trackId", ""),
                                    StrictJson.optString(m, "title", ""),
                                    StrictJson.optString(m, "artist", ""),
                                    coverHash,
                                    optLong(m, "durationMs", 0L),
                                    optDouble(m, "distance", 0.0)));
                    requestCoverTokenIfNeeded(coverHash);
                }
            }
        }
        this.nearbyPlaying = List.copyOf(out);
    }

    @SuppressWarnings("unchecked")
    private void handleTabRoster(Map<String, Object> p) {
        Map<UUID, ListeningEntry> next = new LinkedHashMap<>();
        Object raw = p.get("entries");
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> rawMap) {
                    Map<String, Object> m = (Map<String, Object>) rawMap;
                    // TAB_ROSTER carries ZERO tokens (JB-05). Never read or store tokens from TAB_ROSTER.
                    ListeningEntry entry = JukeboxProtocol.listeningEntryFromMap(m);
                    try {
                        UUID uuid = UUID.fromString(entry.listenerUuid());
                        next.put(uuid, entry);
                        requestCoverTokenIfNeeded(entry.coverHash());
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }
        }
        tabRoster.clear();
        tabRoster.putAll(next);
    }

    private void handleOpenUi(Map<String, Object> p) {
        OpenUiRequest req =
                new OpenUiRequest(
                        StrictJson.optString(p, "instanceId", ""),
                        StrictJson.optString(p, "ownerUuid", ""),
                        optBoolean(p, "isOwner", true),
                        StrictJson.optString(p, "tab", "library"));
        eventListener.onOpenUi(req);
    }

    private void handleIngestStatus(Map<String, Object> p, long nowClientMs) {
        this.ingestStatus =
                new IngestStatus(
                        StrictJson.optString(p, "jobId", ""),
                        StrictJson.optString(p, "state", "IDLE"),
                        StrictJson.optString(p, "message", ""),
                        StrictJson.optString(p, "trackTitle", ""),
                        nowClientMs);
    }

    @SuppressWarnings("unchecked")
    private void handleSearchResults(Map<String, Object> p, long nowClientMs) {
        String reqId = StrictJson.optString(p, "requestId", "");
        CatalogSearchModels.SearchSource src = CatalogSearchModels.SearchSource.parse(
                StrictJson.optString(p, "source", "APPLE"));
        String query = StrictJson.optString(p, "query", "");
        String error = StrictJson.optString(p, "error", "");
        List<CatalogSearchModels.CatalogSearchItem> items = new ArrayList<>();
        Object rawItems = p.get("items");
        if (rawItems instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    items.add(JukeboxProtocol.catalogSearchItemFromMap((Map<String, Object>) m));
                }
            }
        }
        SearchResultSnapshot cur = this.searchResults;
        if (!cur.requestId().isBlank() && !reqId.isBlank() && !cur.requestId().equals(reqId)) {
            return; // Ignore stale out-of-order response
        }
        this.searchResults = new SearchResultSnapshot(reqId, src, query, List.copyOf(items), error, false, nowClientMs);
    }

    public void markSearchInFlight(String requestId, CatalogSearchModels.SearchSource source, String query) {
        this.searchResults = new SearchResultSnapshot(
                requestId == null ? "" : requestId,
                source == null ? CatalogSearchModels.SearchSource.APPLE : source,
                query == null ? "" : query,
                List.of(),
                "",
                true,
                System.currentTimeMillis());
    }

    public SearchResultSnapshot searchResults() {
        return searchResults;
    }

    private void handleToast(Map<String, Object> p, long nowClientMs) {
        ToastMessage toast =
                new ToastMessage(
                        StrictJson.optString(p, "level", "INFO"),
                        StrictJson.optString(p, "message", ""),
                        nowClientMs);
        this.lastToast = toast;
        eventListener.onToast(toast);
    }

    /**
     * Triggers a per-self REQUEST_COVER_TOKEN once per uncached valid 64-hex cover hash.
     */
    public void requestCoverTokenIfNeeded(String coverHash) {
        if (!JukeboxToken.isValidSha256Hex(coverHash)) {
            return;
        }
        if (coverTokensByHash.containsKey(coverHash) || coverCachedChecker.test(coverHash)) {
            return;
        }
        if (requestedCoverHashes.add(coverHash)) {
            coverTokenRequester.accept(coverHash);
        }
    }

    public void applyOptimisticEqState(PlayerEqState nextEq) {
        if (nextEq == null) {
            return;
        }
        PlayerJukeboxSettings cur = this.settings;
        this.settings =
                new PlayerJukeboxSettings(
                        cur.ownVolume(),
                        cur.othersVolume(),
                        cur.volumeRevision(),
                        nextEq,
                        cur.mobHeadbangEnabled(),
                        cur.allowSyncListen());
    }

    public void applyOptimisticHeadbang(boolean enabled) {
        PlayerJukeboxSettings cur = this.settings;
        this.settings =
                new PlayerJukeboxSettings(
                        cur.ownVolume(),
                        cur.othersVolume(),
                        cur.volumeRevision(),
                        cur.eq(),
                        enabled,
                        cur.allowSyncListen());
    }

    public void applyOptimisticAllowSyncListen(boolean allow) {
        this.settings = this.settings.withAllowSyncListen(allow);
    }

    /**
     * Lock-free lookup for SoundEngineMixin (JB-12).
     * Returns a match ONLY when an active server-authoritative VANILLA_DISC interrupt matches
     * world, coordinate radius <= 0.6m, disc sound id, and active interruptEpoch.
     */
    public Optional<VanillaDiscInterrupt> matchVanillaDiscInterrupt(
            String clientWorld, double soundX, double soundY, double soundZ, String soundId) {
        List<VanillaDiscInterrupt> snapshot = interruptSnapshot.get();
        if (snapshot.isEmpty() || soundId == null || soundId.isBlank()) {
            return Optional.empty();
        }
        for (VanillaDiscInterrupt entry : snapshot) {
            if (entry.matches(clientWorld, soundX, soundY, soundZ, soundId)) {
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    /**
     * Resolves a media URL using gateway routing (loopback short-circuit in GATEWAY mode) or standalone URL.
     * Strips any query component to uphold header-only auth (JB-05).
     */
    public Optional<URI> resolveMediaUri(String urlOrPath, String activeGatewayBase) {
        if (urlOrPath == null || urlOrPath.isBlank()) {
            return Optional.empty();
        }
        try {
            String trimmed = urlOrPath.trim();
            String base =
                    "GATEWAY".equals(gatewayMode) && activeGatewayBase != null && !activeGatewayBase.isBlank()
                            ? activeGatewayBase.trim()
                            : mediaBaseUrl;
            URI resolved;
            if (trimmed.startsWith("/")) {
                if (base == null || base.isBlank()) {
                    return Optional.empty();
                }
                resolved = URI.create(stripTrailingSlash(base) + trimmed);
            } else {
                URI parsed = URI.create(trimmed);
                if ("GATEWAY".equals(gatewayMode)
                        && activeGatewayBase != null
                        && !activeGatewayBase.isBlank()
                        && parsed.getRawPath() != null
                        && parsed.getRawPath().startsWith("/v1/jukebox/")) {
                    resolved = URI.create(stripTrailingSlash(activeGatewayBase.trim()) + parsed.getRawPath());
                } else {
                    resolved = parsed;
                }
            }
            // Strip query/fragment (JB-05 header-only auth)
            URI clean =
                    new URI(
                            resolved.getScheme(),
                            null,
                            resolved.getHost(),
                            resolved.getPort(),
                            resolved.getRawPath(),
                            null,
                            null);
            return Optional.of(clean);
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    /** Clears world-scoped playback, tokens, interrupts, and HUD state on level change (JB-14). */
    public void onLevelChange() {
        System.out.println("[jb-diag] onLevelChange sessions=" + sessions.size());
        clearPlaybackAndTokens();
        this.nearbyPlaying = List.of();
        this.lastSyncClock = null;
        eventListener.onReset(false);
    }

    /** Deterministically clears ALL Jukebox client state on disconnect (JB-14). */
    public void onDisconnect() {
        System.out.println("[jb-diag] onDisconnect sessions=" + sessions.size());
        clearPlaybackAndTokens();
        this.helloReceived = false;
        this.mediaBaseUrl = "";
        this.gatewayMode = "GATEWAY";
        this.settings = PlayerJukeboxSettings.defaults();
        this.library = LibrarySnapshot.EMPTY;
        this.nearbyPlaying = List.of();
        this.syncState = EMPTY_SYNC_STATE;
        this.syncTargets = List.of();
        this.lastSyncClock = null;
        this.tabRoster.clear();
        this.ingestStatus = IngestStatus.IDLE;
        this.lastToast = null;
        this.searchResults = SearchResultSnapshot.EMPTY;
        this.volumeController.onDisconnect();
        eventListener.onReset(true);
    }

    private void clearPlaybackAndTokens() {
        System.out.println("[jb-diag] clearPlaybackAndTokens sessions=" + sessions.size());
        sessions.clear();
        sessionHashToId.clear();
        for (VisualizerLookaheadBuffer buf : vizBuffers.values()) {
            buf.clear();
        }
        vizBuffers.clear();
        interruptSnapshot.set(List.of());
        sessionAudioTokens.clear();
        sessionCoverTokens.clear();
        coverTokensByHash.clear();
        requestedCoverHashes.clear();
    }

    private void rebuildInterruptSnapshot() {
        List<VanillaDiscInterrupt> list = new ArrayList<>();
        for (ClientJukeboxSession s : sessions.values()) {
            if (s.mode() == SessionMode.VANILLA_DISC && s.interruptEpoch() > 0L && !s.discSoundId().isBlank()) {
                list.add(
                        new VanillaDiscInterrupt(
                                s.sessionId(),
                                s.instanceId(),
                                s.ownerUuid(),
                                s.world(),
                                s.x(),
                                s.y(),
                                s.z(),
                                s.maxRange(),
                                s.discSoundId(),
                                s.interruptEpoch(),
                                s.emitterEq()));
            }
        }
        interruptSnapshot.set(list.isEmpty() ? List.of() : List.copyOf(list));
    }

    // Accessors

    public long connectionEpoch() {
        return connectionEpoch;
    }

    public boolean isHelloReceived() {
        return helloReceived;
    }

    public String mediaBaseUrl() {
        return mediaBaseUrl;
    }

    public String gatewayMode() {
        return gatewayMode;
    }

    public PlayerJukeboxSettings settings() {
        return settings;
    }

    public Collection<ClientJukeboxSession> sessions() {
        return Collections.unmodifiableCollection(sessions.values());
    }

    public ClientJukeboxSession session(String sessionId) {
        return sessionId == null ? null : sessions.get(sessionId);
    }

    public VisualizerLookaheadBuffer vizBuffer(String sessionId) {
        return sessionId == null ? null : vizBuffers.get(sessionId);
    }

    public List<VanillaDiscInterrupt> vanillaDiscInterrupts() {
        return interruptSnapshot.get();
    }

    public String audioToken(String sessionId) {
        return sessionId == null ? null : sessionAudioTokens.get(sessionId);
    }

    public String coverTokenForSession(String sessionId) {
        return sessionId == null ? null : sessionCoverTokens.get(sessionId);
    }

    public CoverTokenEntry coverTokenForHash(String hash) {
        return hash == null ? null : coverTokensByHash.get(hash);
    }

    public boolean hasAnyTokens() {
        return !sessionAudioTokens.isEmpty()
                || !sessionCoverTokens.isEmpty()
                || !coverTokensByHash.isEmpty();
    }

    public LibrarySnapshot library() {
        return library;
    }

    public List<NearbyPlayingEntry> nearbyPlaying() {
        return nearbyPlaying;
    }

    public JukeboxProtocol.SyncState syncState() {
        return syncState;
    }

    public List<JukeboxProtocol.SyncTarget> syncTargets() {
        return syncTargets;
    }

    public JukeboxProtocol.SyncClock lastSyncClock() {
        return lastSyncClock;
    }

    public ListeningEntry tabEntry(UUID playerUuid) {
        return playerUuid == null ? null : tabRoster.get(playerUuid);
    }

    public Map<UUID, ListeningEntry> tabRosterSnapshot() {
        return Map.copyOf(tabRoster);
    }

    public IngestStatus ingestStatus() {
        return ingestStatus;
    }

    public ToastMessage lastToast() {
        return lastToast;
    }

    public void clearToastForTest() {
        this.lastToast = null;
    }

    // Helpers

    public static boolean worldsMatch(String serverWorld, String clientWorld) {
        if (serverWorld == null || serverWorld.isBlank() || clientWorld == null || clientWorld.isBlank()) {
            return true;
        }
        String a = canonicalWorldKey(serverWorld);
        String b = canonicalWorldKey(clientWorld);
        return a.equals(b);
    }

    private static String canonicalWorldKey(String raw) {
        String s = raw.trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "world", "overworld", "minecraft:overworld" -> "minecraft:overworld";
            case "world_nether", "the_nether", "minecraft:the_nether" -> "minecraft:the_nether";
            case "world_the_end", "the_end", "minecraft:the_end" -> "minecraft:the_end";
            default -> s;
        };
    }

    public static boolean soundIdsMatch(String expected, String actual) {
        if (expected == null || expected.isBlank() || actual == null || actual.isBlank()) {
            return false;
        }
        return stripMinecraftNamespace(expected).equals(stripMinecraftNamespace(actual));
    }

    private static String stripMinecraftNamespace(String id) {
        String s = id.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("minecraft:")) {
            return s.substring("minecraft:".length());
        }
        return s;
    }

    private static double dist3d(double ax, double ay, double az, double bx, double by, double bz) {
        double dx = ax - bx;
        double dy = ay - by;
        double dz = az - bz;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static boolean isWholeNumber(double v) {
        return Double.isFinite(v) && Math.abs(v - Math.rint(v)) < 1e-6;
    }

    private static boolean isHalfCentered(double v) {
        return Double.isFinite(v) && Math.abs((v - Math.floor(v)) - 0.5) < 1e-3;
    }

    private static String stripTrailingSlash(String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    private static long optLong(Map<String, Object> m, String key, long def) {
        Object v = m.get(key);
        if (v instanceof Long l) {
            return l;
        }
        if (v instanceof Integer i) {
            return i.longValue();
        }
        if (v instanceof Number n && Double.isFinite(n.doubleValue())) {
            return n.longValue();
        }
        return def;
    }

    private static double optDouble(Map<String, Object> m, String key, double def) {
        Object v = m.get(key);
        if (v instanceof Number n && Double.isFinite(n.doubleValue())) {
            return n.doubleValue();
        }
        return def;
    }

    private static boolean optBoolean(Map<String, Object> m, String key, boolean def) {
        Object v = m.get(key);
        if (v instanceof Boolean b) {
            return b;
        }
        return def;
    }
}
