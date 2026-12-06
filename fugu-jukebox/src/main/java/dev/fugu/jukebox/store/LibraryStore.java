package dev.fugu.jukebox.store;

import dev.fugu.jukebox.core.model.Album;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import dev.fugu.jukebox.core.protocol.StrictJson;
import dev.fugu.jukebox.core.security.JukeboxToken;
import dev.fugu.jukebox.core.viz.VizFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Crash-atomic persistence for per-player tracks, albums, settings, and global hash-deduplicated media index.
 * Supports post-import album management, 0-second hash-sharing track grab, and LRU .viz caching.
 */
public final class LibraryStore {
    public static final int MAX_ALBUM_TRACKS = 120;
    public static final int MAX_ALBUMS_PER_USER = 64;
    public static final int MAX_TRACKS_PER_USER = 500;
    private static final int VIZ_CACHE_MAX_ENTRIES = 32;

    public record MediaAssetEntry(
            String audioHash,
            String format,
            long sizeBytes,
            long durationMs,
            String defaultCoverHash,
            long firstAddedEpochSec
    ) {
    }

    private static final class PlayerLibrary {
        final LinkedHashMap<String, TrackMeta> tracks = new LinkedHashMap<>();
        final LinkedHashMap<String, Album> albums = new LinkedHashMap<>();
        PlayerJukeboxSettings settings;
        boolean tracksDirty;
        boolean albumsDirty;
        boolean settingsDirty;

        PlayerLibrary(PlayerJukeboxSettings settings) {
            this.settings = settings;
        }
    }

    private final Path dataRoot;
    private final Path mediaRoot;
    private final Path playersDir;
    private final Path mediaIndexFile;
    private final boolean defaultMobHeadbang;

    private final Map<UUID, PlayerLibrary> players = new HashMap<>();
    private final Map<String, MediaAssetEntry> mediaIndex = new LinkedHashMap<>();
    private final Map<String, VizFile> vizCache = Collections.synchronizedMap(
            new LinkedHashMap<>(VIZ_CACHE_MAX_ENTRIES + 1, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, VizFile> eldest) {
                    return size() > VIZ_CACHE_MAX_ENTRIES;
                }
            }
    );
    private final Set<UUID> dirtySettingsPlayers = ConcurrentHashMap.newKeySet();

    public LibraryStore(Path dataRoot, Path mediaRoot, boolean defaultMobHeadbang) {
        this.dataRoot = Objects.requireNonNull(dataRoot, "dataRoot").toAbsolutePath().normalize();
        this.mediaRoot = Objects.requireNonNull(mediaRoot, "mediaRoot").toAbsolutePath().normalize();
        this.playersDir = this.dataRoot.resolve("players");
        this.mediaIndexFile = this.dataRoot.resolve("media-index.ndjson");
        this.defaultMobHeadbang = defaultMobHeadbang;
    }

    public Path mediaRoot() { return mediaRoot; }
    public Path audioDir() { return mediaRoot.resolve("audio"); }
    public Path coversDir() { return mediaRoot.resolve("covers"); }
    public Path vizDir() { return mediaRoot.resolve("viz"); }

    public Path audioFilePath(String audioHash, String format) {
        if (!JukeboxToken.isValidSha256Hex(audioHash)) {
            throw new IllegalArgumentException("Invalid audioHash");
        }
        String ext = "flac".equalsIgnoreCase(format) ? ".flac" : ".ogg";
        return audioDir().resolve(audioHash + ext);
    }

    public Optional<Path> resolveExistingAudioFile(String audioHash) {
        if (!JukeboxToken.isValidSha256Hex(audioHash)) {
            return Optional.empty();
        }
        Path ogg = audioDir().resolve(audioHash + ".ogg");
        if (Files.isRegularFile(ogg)) {
            return Optional.of(ogg);
        }
        Path flac = audioDir().resolve(audioHash + ".flac");
        if (Files.isRegularFile(flac)) {
            return Optional.of(flac);
        }
        return Optional.empty();
    }

    public Path coverFilePath(String coverHash) {
        if (!JukeboxToken.isValidSha256Hex(coverHash)) {
            throw new IllegalArgumentException("Invalid coverHash");
        }
        return coversDir().resolve(coverHash + ".png");
    }

    public Path vizFilePath(String audioHash) {
        if (!JukeboxToken.isValidSha256Hex(audioHash)) {
            throw new IllegalArgumentException("Invalid audioHash");
        }
        return vizDir().resolve(audioHash + ".viz");
    }

    public synchronized void load() throws IOException {
        Files.createDirectories(audioDir());
        Files.createDirectories(coversDir());
        Files.createDirectories(vizDir());
        Files.createDirectories(playersDir);

        mediaIndex.clear();
        if (Files.isRegularFile(mediaIndexFile)) {
            for (Map<String, Object> m : AtomicFileStore.readNdjson(mediaIndexFile)) {
                try {
                    String hash = StrictJson.requireString(m, "audioHash");
                    if (!JukeboxToken.isValidSha256Hex(hash)) {
                        continue;
                    }
                    MediaAssetEntry entry = new MediaAssetEntry(
                            hash,
                            StrictJson.optString(m, "format", "opus"),
                            StrictJson.requireLong(m, "sizeBytes"),
                            StrictJson.requireLong(m, "durationMs"),
                            StrictJson.optString(m, "defaultCoverHash", ""),
                            StrictJson.requireLong(m, "firstAddedEpochSec")
                    );
                    mediaIndex.put(hash, entry);
                } catch (IllegalArgumentException ignored) {
                }
            }
        }

        players.clear();
        if (Files.isDirectory(playersDir)) {
            try (var stream = Files.list(playersDir)) {
                for (Path dir : stream.toList()) {
                    if (!Files.isDirectory(dir)) {
                        continue;
                    }
                    UUID uuid;
                    try {
                        uuid = UUID.fromString(dir.getFileName().toString());
                    } catch (IllegalArgumentException ignored) {
                        continue;
                    }
                    loadPlayerDirectory(uuid, dir);
                }
            }
        }
    }

    private void loadPlayerDirectory(UUID uuid, Path dir) {
        PlayerJukeboxSettings settings = defaultSettings();
        Path settingsFile = dir.resolve("settings.json");
        if (Files.isRegularFile(settingsFile)) {
            try {
                settings = JukeboxProtocol.settingsFromMap(AtomicFileStore.readJsonObject(settingsFile));
            } catch (Exception ignored) {
            }
        }
        PlayerLibrary lib = new PlayerLibrary(settings);
        Path tracksFile = dir.resolve("tracks.ndjson");
        if (Files.isRegularFile(tracksFile)) {
            try {
                for (Map<String, Object> m : AtomicFileStore.readNdjson(tracksFile)) {
                    try {
                        TrackMeta t = JukeboxProtocol.trackMetaFromMap(m);
                        lib.tracks.put(t.trackId(), t);
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            } catch (IOException ignored) {
            }
        }
        Path albumsFile = dir.resolve("albums.ndjson");
        if (Files.isRegularFile(albumsFile)) {
            try {
                for (Map<String, Object> m : AtomicFileStore.readNdjson(albumsFile)) {
                    try {
                        Album a = JukeboxProtocol.albumFromMap(m);
                        lib.albums.put(a.albumId(), a);
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            } catch (IOException ignored) {
            }
        }
        players.put(uuid, lib);
    }

    private PlayerJukeboxSettings defaultSettings() {
        PlayerJukeboxSettings d = PlayerJukeboxSettings.defaults();
        return new PlayerJukeboxSettings(
                d.ownVolume(), d.othersVolume(), d.volumeRevision(), d.eq(), defaultMobHeadbang, d.allowSyncListen()
        );
    }

    private PlayerLibrary getOrCreatePlayer(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        return players.computeIfAbsent(playerUuid, k -> new PlayerLibrary(defaultSettings()));
    }

    public synchronized void registerMediaAsset(MediaAssetEntry entry) throws IOException {
        Objects.requireNonNull(entry, "entry");
        mediaIndex.put(entry.audioHash(), entry);
        saveMediaIndex();
    }

    public synchronized Optional<MediaAssetEntry> findMediaAsset(String audioHash) {
        if (audioHash == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(mediaIndex.get(audioHash));
    }

    public synchronized Map<UUID, Long> estimatePerUserBytes() {
        Map<UUID, Long> usage = new HashMap<>();
        for (Map.Entry<UUID, PlayerLibrary> pe : players.entrySet()) {
            Set<String> seenHashes = new HashSet<>();
            long bytes = 0L;
            for (TrackMeta t : pe.getValue().tracks.values()) {
                if (seenHashes.add(t.audioHash())) {
                    MediaAssetEntry asset = mediaIndex.get(t.audioHash());
                    if (asset != null) {
                        bytes += asset.sizeBytes();
                    }
                }
            }
            if (bytes > 0L) {
                usage.put(pe.getKey(), bytes);
            }
        }
        return usage;
    }

    public synchronized TrackMeta addTrack(UUID ownerUuid, TrackMeta track) throws IOException {
        Objects.requireNonNull(track, "track");
        PlayerLibrary lib = getOrCreatePlayer(ownerUuid);
        if (lib.tracks.size() >= MAX_TRACKS_PER_USER && !lib.tracks.containsKey(track.trackId())) {
            throw new IllegalStateException("Track library limit reached (" + MAX_TRACKS_PER_USER + ")");
        }
        lib.tracks.put(track.trackId(), track);
        savePlayerTracks(ownerUuid, lib);
        return track;
    }

    public synchronized Optional<TrackMeta> getTrack(UUID ownerUuid, String trackId) {
        if (ownerUuid == null || trackId == null || trackId.isBlank()) {
            return Optional.empty();
        }
        PlayerLibrary lib = players.get(ownerUuid);
        return lib == null ? Optional.empty() : Optional.ofNullable(lib.tracks.get(trackId));
    }

    public synchronized List<TrackMeta> listTracks(UUID ownerUuid) {
        PlayerLibrary lib = players.get(ownerUuid);
        if (lib == null) {
            return List.of();
        }
        return List.copyOf(lib.tracks.values());
    }

    public synchronized Optional<TrackMeta> findTrackByQuery(UUID ownerUuid, String query) {
        if (ownerUuid == null || query == null || query.isBlank()) {
            return Optional.empty();
        }
        PlayerLibrary lib = players.get(ownerUuid);
        if (lib == null) {
            return Optional.empty();
        }
        TrackMeta exact = lib.tracks.get(query.trim());
        if (exact != null) {
            return Optional.of(exact);
        }
        String lower = query.trim().toLowerCase(Locale.ROOT);
        for (TrackMeta t : lib.tracks.values()) {
            if (t.trackId().toLowerCase(Locale.ROOT).startsWith(lower)
                    || t.title().toLowerCase(Locale.ROOT).contains(lower)
                    || t.artist().toLowerCase(Locale.ROOT).contains(lower)) {
                return Optional.of(t);
            }
        }
        return Optional.empty();
    }

    public synchronized Optional<TrackMeta> updateTrackCover(
            UUID ownerUuid,
            String trackId,
            String coverHash,
            String coverSource
    ) throws IOException {
        PlayerLibrary lib = players.get(ownerUuid);
        if (lib == null) {
            return Optional.empty();
        }
        TrackMeta existing = lib.tracks.get(trackId);
        if (existing == null) {
            return Optional.empty();
        }
        TrackMeta updated = new TrackMeta(
                existing.trackId(),
                existing.audioHash(),
                coverHash == null ? "" : coverHash,
                existing.title(),
                existing.artist(),
                existing.durationMs(),
                existing.sourceKey(),
                existing.format(),
                coverSource == null ? "" : coverSource,
                existing.addedAtEpochSec()
        );
        lib.tracks.put(trackId, updated);
        savePlayerTracks(ownerUuid, lib);
        return Optional.of(updated);
    }

    public synchronized boolean removeTrack(UUID ownerUuid, String trackId) throws IOException {
        PlayerLibrary lib = players.get(ownerUuid);
        if (lib == null || !lib.tracks.containsKey(trackId)) {
            return false;
        }
        lib.tracks.remove(trackId);
        boolean albumChanged = false;
        long now = Instant.now().getEpochSecond();
        for (Map.Entry<String, Album> entry : new ArrayList<>(lib.albums.entrySet())) {
            Album a = entry.getValue();
            if (a.trackIds().contains(trackId)) {
                List<String> remaining = new ArrayList<>(a.trackIds());
                remaining.removeIf(id -> id.equals(trackId));
                String nextCover = computeAlbumCover(lib, remaining, a.coverHash());
                lib.albums.put(a.albumId(), new Album(
                        a.albumId(), a.name(), remaining, nextCover, a.createdAtEpochSec(), now
                ));
                albumChanged = true;
            }
        }
        savePlayerTracks(ownerUuid, lib);
        if (albumChanged) {
            savePlayerAlbums(ownerUuid, lib);
        }
        return true;
    }

    /**
     * 0-second hash-sharing track grab from another player's track.
     * Reuses the exact audioHash and coverHash on disk without re-downloading.
     */
    public synchronized TrackMeta grabTrack(TrackMeta sourceTrack, UUID targetOwnerUuid) throws IOException {
        Objects.requireNonNull(sourceTrack, "sourceTrack");
        Objects.requireNonNull(targetOwnerUuid, "targetOwnerUuid");
        PlayerLibrary targetLib = getOrCreatePlayer(targetOwnerUuid);
        for (TrackMeta existing : targetLib.tracks.values()) {
            if (existing.audioHash().equals(sourceTrack.audioHash())) {
                return existing;
            }
        }
        if (targetLib.tracks.size() >= MAX_TRACKS_PER_USER) {
            throw new IllegalStateException("Track library limit reached (" + MAX_TRACKS_PER_USER + ")");
        }
        String newTrackId = shortId("trk");
        TrackMeta copy = new TrackMeta(
                newTrackId,
                sourceTrack.audioHash(),
                sourceTrack.coverHash(),
                sourceTrack.title(),
                sourceTrack.artist(),
                sourceTrack.durationMs(),
                sourceTrack.sourceKey(),
                sourceTrack.format(),
                sourceTrack.coverSource(),
                Instant.now().getEpochSecond()
        );
        targetLib.tracks.put(newTrackId, copy);
        savePlayerTracks(targetOwnerUuid, targetLib);
        return copy;
    }

    public synchronized Album createAlbum(UUID ownerUuid, String name, List<String> initialTrackIds) throws IOException {
        String cleanName = sanitizeName(name, "Album");
        PlayerLibrary lib = getOrCreatePlayer(ownerUuid);
        if (lib.albums.size() >= MAX_ALBUMS_PER_USER) {
            throw new IllegalStateException("Album limit reached (" + MAX_ALBUMS_PER_USER + ")");
        }
        List<String> validIds = new ArrayList<>();
        if (initialTrackIds != null) {
            for (String tid : initialTrackIds) {
                if (tid != null && lib.tracks.containsKey(tid) && validIds.size() < MAX_ALBUM_TRACKS) {
                    validIds.add(tid);
                }
            }
        }
        long now = Instant.now().getEpochSecond();
        String albumId = shortId("alb");
        String cover = computeAlbumCover(lib, validIds, "");
        Album album = new Album(albumId, cleanName, validIds, cover, now, now);
        lib.albums.put(albumId, album);
        savePlayerAlbums(ownerUuid, lib);
        return album;
    }

    public synchronized Album renameAlbum(UUID ownerUuid, String albumId, String newName) throws IOException {
        String cleanName = sanitizeName(newName, "Album");
        PlayerLibrary lib = requirePlayer(ownerUuid);
        Album existing = requireAlbum(lib, albumId);
        Album updated = new Album(
                existing.albumId(),
                cleanName,
                existing.trackIds(),
                existing.coverHash(),
                existing.createdAtEpochSec(),
                Instant.now().getEpochSecond()
        );
        lib.albums.put(albumId, updated);
        savePlayerAlbums(ownerUuid, lib);
        return updated;
    }

    public synchronized boolean deleteAlbum(UUID ownerUuid, String albumId) throws IOException {
        PlayerLibrary lib = players.get(ownerUuid);
        if (lib == null || lib.albums.remove(albumId) == null) {
            return false;
        }
        savePlayerAlbums(ownerUuid, lib);
        return true;
    }

    public synchronized Album addTrackToAlbum(UUID ownerUuid, String albumId, String trackId) throws IOException {
        PlayerLibrary lib = requirePlayer(ownerUuid);
        Album existing = requireAlbum(lib, albumId);
        if (trackId == null || !lib.tracks.containsKey(trackId)) {
            throw new IllegalArgumentException("Unknown trackId: " + trackId);
        }
        if (existing.trackIds().size() >= MAX_ALBUM_TRACKS) {
            throw new IllegalStateException("Album track limit reached (" + MAX_ALBUM_TRACKS + ")");
        }
        List<String> updatedIds = new ArrayList<>(existing.trackIds());
        updatedIds.add(trackId);
        String cover = computeAlbumCover(lib, updatedIds, existing.coverHash());
        Album updated = new Album(
                existing.albumId(),
                existing.name(),
                updatedIds,
                cover,
                existing.createdAtEpochSec(),
                Instant.now().getEpochSecond()
        );
        lib.albums.put(albumId, updated);
        savePlayerAlbums(ownerUuid, lib);
        return updated;
    }

    public synchronized Album removeTrackFromAlbum(UUID ownerUuid, String albumId, String trackId) throws IOException {
        PlayerLibrary lib = requirePlayer(ownerUuid);
        Album existing = requireAlbum(lib, albumId);
        List<String> updatedIds = new ArrayList<>(existing.trackIds());
        updatedIds.remove(trackId);
        String cover = computeAlbumCover(lib, updatedIds, existing.coverHash());
        Album updated = new Album(
                existing.albumId(),
                existing.name(),
                updatedIds,
                cover,
                existing.createdAtEpochSec(),
                Instant.now().getEpochSecond()
        );
        lib.albums.put(albumId, updated);
        savePlayerAlbums(ownerUuid, lib);
        return updated;
    }

    public synchronized Album reorderAlbumTrack(UUID ownerUuid, String albumId, int fromIndex, int toIndex)
            throws IOException {
        PlayerLibrary lib = requirePlayer(ownerUuid);
        Album existing = requireAlbum(lib, albumId);
        List<String> updatedIds = new ArrayList<>(existing.trackIds());
        if (fromIndex < 0 || fromIndex >= updatedIds.size() || toIndex < 0 || toIndex >= updatedIds.size()) {
            throw new IndexOutOfBoundsException("Album reorder indices out of bounds");
        }
        if (fromIndex != toIndex) {
            String moved = updatedIds.remove(fromIndex);
            updatedIds.add(toIndex, moved);
        }
        String cover = computeAlbumCover(lib, updatedIds, existing.coverHash());
        Album updated = new Album(
                existing.albumId(),
                existing.name(),
                updatedIds,
                cover,
                existing.createdAtEpochSec(),
                Instant.now().getEpochSecond()
        );
        lib.albums.put(albumId, updated);
        savePlayerAlbums(ownerUuid, lib);
        return updated;
    }

    public synchronized Optional<Album> getAlbum(UUID ownerUuid, String albumId) {
        if (ownerUuid == null || albumId == null || albumId.isBlank()) {
            return Optional.empty();
        }
        PlayerLibrary lib = players.get(ownerUuid);
        return lib == null ? Optional.empty() : Optional.ofNullable(lib.albums.get(albumId));
    }

    public synchronized List<Album> listAlbums(UUID ownerUuid) {
        PlayerLibrary lib = players.get(ownerUuid);
        if (lib == null) {
            return List.of();
        }
        return List.copyOf(lib.albums.values());
    }

    public synchronized List<TrackMeta> resolveAlbumTracks(UUID ownerUuid, String albumId) {
        PlayerLibrary lib = players.get(ownerUuid);
        if (lib == null) {
            return List.of();
        }
        Album album = lib.albums.get(albumId);
        if (album == null) {
            return List.of();
        }
        List<TrackMeta> resolved = new ArrayList<>(album.trackIds().size());
        for (String tid : album.trackIds()) {
            TrackMeta t = lib.tracks.get(tid);
            if (t != null) {
                resolved.add(t);
            }
        }
        return resolved;
    }

    public synchronized boolean ownsCoverHash(UUID ownerUuid, String coverHash) {
        if (ownerUuid == null || coverHash == null || coverHash.isEmpty()) {
            return false;
        }
        PlayerLibrary lib = players.get(ownerUuid);
        if (lib == null) {
            return false;
        }
        for (TrackMeta t : lib.tracks.values()) {
            if (coverHash.equals(t.coverHash())) {
                return true;
            }
        }
        for (Album a : lib.albums.values()) {
            if (coverHash.equals(a.coverHash())) {
                return true;
            }
        }
        return false;
    }

    public synchronized PlayerJukeboxSettings getSettings(UUID playerUuid) {
        return getOrCreatePlayer(playerUuid).settings;
    }

    public synchronized PlayerJukeboxSettings updateSettings(UUID playerUuid, PlayerJukeboxSettings updated) {
        Objects.requireNonNull(updated, "updated");
        PlayerLibrary lib = getOrCreatePlayer(playerUuid);
        lib.settings = updated;
        lib.settingsDirty = true;
        dirtySettingsPlayers.add(playerUuid);
        return updated;
    }

    public void flushDirtySettings() {
        List<UUID> pending = new ArrayList<>(dirtySettingsPlayers);
        for (UUID uuid : pending) {
            PlayerJukeboxSettings snapshot;
            synchronized (this) {
                PlayerLibrary lib = players.get(uuid);
                if (lib == null || !lib.settingsDirty) {
                    dirtySettingsPlayers.remove(uuid);
                    continue;
                }
                snapshot = lib.settings;
                lib.settingsDirty = false;
                dirtySettingsPlayers.remove(uuid);
            }
            try {
                Path settingsFile = playersDir.resolve(uuid.toString()).resolve("settings.json");
                AtomicFileStore.writeJsonObjectAtomic(settingsFile, JukeboxProtocol.settingsToMap(snapshot));
            } catch (IOException ignored) {
                synchronized (this) {
                    PlayerLibrary lib = players.get(uuid);
                    if (lib != null) {
                        lib.settingsDirty = true;
                        dirtySettingsPlayers.add(uuid);
                    }
                }
            }
        }
    }

    public synchronized void flushAll() {
        flushDirtySettings();
        for (Map.Entry<UUID, PlayerLibrary> entry : players.entrySet()) {
            try {
                if (entry.getValue().tracksDirty) {
                    savePlayerTracks(entry.getKey(), entry.getValue());
                }
                if (entry.getValue().albumsDirty) {
                    savePlayerAlbums(entry.getKey(), entry.getValue());
                }
            } catch (IOException ignored) {
            }
        }
    }

    public Optional<VizFile> loadVizFile(String audioHash) {
        if (!JukeboxToken.isValidSha256Hex(audioHash)) {
            return Optional.empty();
        }
        VizFile cached = vizCache.get(audioHash);
        if (cached != null) {
            return Optional.of(cached);
        }
        Path path = vizFilePath(audioHash);
        if (!Files.isRegularFile(path)) {
            return Optional.empty();
        }
        try (InputStream in = Files.newInputStream(path)) {
            VizFile viz = VizFile.readFrom(in);
            vizCache.put(audioHash, viz);
            return Optional.of(viz);
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    public void cacheVizFile(String audioHash, VizFile viz) {
        if (JukeboxToken.isValidSha256Hex(audioHash) && viz != null) {
            vizCache.put(audioHash, viz);
        }
    }

    private void savePlayerTracks(UUID ownerUuid, PlayerLibrary lib) throws IOException {
        List<Map<String, Object>> records = new ArrayList<>(lib.tracks.size());
        for (TrackMeta t : lib.tracks.values()) {
            records.add(JukeboxProtocol.trackMetaToMap(t));
        }
        Path file = playersDir.resolve(ownerUuid.toString()).resolve("tracks.ndjson");
        AtomicFileStore.writeNdjsonAtomic(file, records);
        lib.tracksDirty = false;
    }

    private void savePlayerAlbums(UUID ownerUuid, PlayerLibrary lib) throws IOException {
        List<Map<String, Object>> records = new ArrayList<>(lib.albums.size());
        for (Album a : lib.albums.values()) {
            records.add(JukeboxProtocol.albumToMap(a));
        }
        Path file = playersDir.resolve(ownerUuid.toString()).resolve("albums.ndjson");
        AtomicFileStore.writeNdjsonAtomic(file, records);
        lib.albumsDirty = false;
    }

    private void saveMediaIndex() throws IOException {
        List<Map<String, Object>> records = new ArrayList<>(mediaIndex.size());
        for (MediaAssetEntry e : mediaIndex.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("audioHash", e.audioHash());
            m.put("format", e.format());
            m.put("sizeBytes", e.sizeBytes());
            m.put("durationMs", e.durationMs());
            m.put("defaultCoverHash", e.defaultCoverHash());
            m.put("firstAddedEpochSec", e.firstAddedEpochSec());
            records.add(m);
        }
        AtomicFileStore.writeNdjsonAtomic(mediaIndexFile, records);
    }

    private PlayerLibrary requirePlayer(UUID ownerUuid) {
        PlayerLibrary lib = players.get(ownerUuid);
        if (lib == null) {
            throw new IllegalArgumentException("Player library not found");
        }
        return lib;
    }

    private Album requireAlbum(PlayerLibrary lib, String albumId) {
        if (albumId == null || albumId.isBlank()) {
            throw new IllegalArgumentException("albumId must not be blank");
        }
        Album album = lib.albums.get(albumId);
        if (album == null) {
            throw new IllegalArgumentException("Unknown albumId: " + albumId);
        }
        return album;
    }

    private static String computeAlbumCover(PlayerLibrary lib, List<String> trackIds, String fallback) {
        for (String tid : trackIds) {
            TrackMeta t = lib.tracks.get(tid);
            if (t != null && !t.coverHash().isEmpty()) {
                return t.coverHash();
            }
        }
        return fallback == null ? "" : fallback;
    }

    private static String sanitizeName(String raw, String fallback) {
        if (raw == null) {
            throw new IllegalArgumentException("Name must not be blank");
        }
        String s = raw.trim().replaceAll("[\r\n\t]", " ");
        if (s.isEmpty()) {
            throw new IllegalArgumentException("Name must not be blank");
        }
        if (s.length() > 64) {
            s = s.substring(0, 64);
        }
        return s.isEmpty() ? fallback : s;
    }

    private static String shortId(String prefix) {
        return prefix + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }
}
