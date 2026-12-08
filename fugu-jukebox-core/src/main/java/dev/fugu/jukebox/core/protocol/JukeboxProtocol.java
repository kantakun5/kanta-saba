package dev.fugu.jukebox.core.protocol;

import dev.fugu.jukebox.core.ingest.CatalogSearchModels;
import dev.fugu.jukebox.core.model.Album;
import dev.fugu.jukebox.core.model.EqBand;
import dev.fugu.jukebox.core.model.EqProfile;
import dev.fugu.jukebox.core.model.ListeningEntry;
import dev.fugu.jukebox.core.model.PlayerEqState;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.model.TrackMeta;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Plugin-channel framing contract for fugu:jb_s2c and fugu:jb_c2s:
 * strict JSON envelopes and compact binary VizBundle frames (JB-13).
 */
public final class JukeboxProtocol {
    public static final String CHANNEL_S2C = "fugu:jb_s2c";
    public static final String CHANNEL_C2S = "fugu:jb_c2s";
    public static final int MAX_FRAME_BYTES = 28672;
    public static final int PROTOCOL_VERSION = 1;

    // C2S & S2C op constants (Sync Listen v1 backward-compatible extensions)
    public static final String OP_SYNC_LISTEN = "SYNC_LISTEN";
    public static final String OP_SYNC_STOP = "SYNC_STOP";
    public static final String OP_SYNC_ALLOW_TOGGLE = "SYNC_ALLOW_TOGGLE";
    public static final String OP_SYNC_STATE = "SYNC_STATE";
    public static final String OP_SYNC_TARGETS = "SYNC_TARGETS";
    public static final String OP_SYNC_CLOCK = "SYNC_CLOCK";

    // C2S & S2C op constants (B-203 In-game catalog search & instant play)
    public static final String OP_CATALOG_SEARCH = "CATALOG_SEARCH";
    public static final String OP_SEARCH_RESULTS = "SEARCH_RESULTS";
    public static final String OP_INGEST_SEARCH = "INGEST_SEARCH";

    public static final String SPATIAL_MODE_3D = "3D";
    public static final String SPATIAL_MODE_2D = "2D";
    public static final String SPATIAL_MODE_NONE = "NONE";

    public static final byte VIZ_MAGIC_0 = 0x4A; // 'J'
    public static final byte VIZ_MAGIC_1 = 0x56; // 'V'
    public static final int VIZ_VERSION = 1;
    public static final int VIZ_MAX_FRAMES = 8;
    public static final int VIZ_BAND_COUNT = 16;
    public static final int VIZ_HEADER_BYTES = 15;

    public record Envelope(int version, String op, Map<String, Object> payload) {
        public Envelope {
            Objects.requireNonNull(op, "op");
            if (op.isBlank()) {
                throw new IllegalArgumentException("op must not be blank");
            }
            payload = payload == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(payload));
        }
    }

    public record VizBundle(
            int sessionIdHash32,
            long startFrameMs,
            int stepMs,
            int beatEnergy,
            byte[][] frames
    ) {
        public VizBundle {
            if (startFrameMs < 0L || startFrameMs > 0xFFFFFFFFL) {
                throw new IllegalArgumentException("startFrameMs out of unsigned 32-bit range: " + startFrameMs);
            }
            if (stepMs <= 0 || stepMs > 0xFFFF) {
                throw new IllegalArgumentException("stepMs out of range [1, 65535]: " + stepMs);
            }
            if (beatEnergy < 0 || beatEnergy > 255) {
                throw new IllegalArgumentException("beatEnergy out of range [0, 255]: " + beatEnergy);
            }
            Objects.requireNonNull(frames, "frames");
            if (frames.length > VIZ_MAX_FRAMES) {
                throw new IllegalArgumentException("frameCount exceeds max " + VIZ_MAX_FRAMES + ": " + frames.length);
            }
            byte[][] copy = new byte[frames.length][];
            for (int i = 0; i < frames.length; i++) {
                byte[] frame = Objects.requireNonNull(frames[i], "frame[" + i + "]");
                if (frame.length != VIZ_BAND_COUNT) {
                    throw new IllegalArgumentException("Each viz frame must have " + VIZ_BAND_COUNT + " bytes");
                }
                copy[i] = frame.clone();
            }
            frames = copy;
        }

        @Override
        public byte[][] frames() {
            byte[][] copy = new byte[frames.length][];
            for (int i = 0; i < frames.length; i++) {
                copy[i] = frames[i].clone();
            }
            return copy;
        }

        public int frameCount() {
            return frames.length;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof VizBundle that)) return false;
            return sessionIdHash32 == that.sessionIdHash32
                    && startFrameMs == that.startFrameMs
                    && stepMs == that.stepMs
                    && beatEnergy == that.beatEnergy
                    && Arrays.deepEquals(frames, that.frames);
        }

        @Override
        public int hashCode() {
            int result = Objects.hash(sessionIdHash32, startFrameMs, stepMs, beatEnergy);
            result = 31 * result + Arrays.deepHashCode(frames);
            return result;
        }
    }

    private JukeboxProtocol() {
    }

    public static byte[] encodeEnvelope(String op, Map<String, Object> fields) {
        Objects.requireNonNull(op, "op");
        if (op.isBlank()) {
            throw new IllegalArgumentException("op must not be blank");
        }
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("v", PROTOCOL_VERSION);
        envelope.put("op", op);
        if (fields != null) {
            for (Map.Entry<String, Object> entry : fields.entrySet()) {
                String k = entry.getKey();
                if ("v".equals(k) || "op".equals(k)) {
                    continue;
                }
                envelope.put(k, entry.getValue());
            }
        }
        byte[] encoded = StrictJson.stringifyUtf8(envelope);
        if (encoded.length > MAX_FRAME_BYTES) {
            throw new IllegalArgumentException(
                    "Encoded envelope exceeds MAX_FRAME_BYTES (" + MAX_FRAME_BYTES + "): " + encoded.length
            );
        }
        return encoded;
    }

    public static Envelope decodeEnvelope(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("Empty protocol frame");
        }
        if (bytes.length > MAX_FRAME_BYTES) {
            throw new IllegalArgumentException(
                    "Protocol frame exceeds MAX_FRAME_BYTES (" + MAX_FRAME_BYTES + "): " + bytes.length
            );
        }
        Map<String, Object> map = StrictJson.parseObjectUtf8(bytes);
        int version = StrictJson.requireInt(map, "v");
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("Unsupported protocol version: " + version);
        }
        String op = StrictJson.requireString(map, "op");
        if (op.isBlank()) {
            throw new IllegalArgumentException("Blank op in envelope");
        }
        return new Envelope(version, op, map);
    }

    public static boolean isVizBundleFrame(byte[] bytes) {
        return bytes != null && bytes.length >= 2 && bytes[0] == VIZ_MAGIC_0 && bytes[1] == VIZ_MAGIC_1;
    }

    public static byte[] encodeVizBundle(VizBundle bundle) {
        Objects.requireNonNull(bundle, "bundle");
        int frameCount = bundle.frameCount();
        int totalBytes = VIZ_HEADER_BYTES + frameCount * VIZ_BAND_COUNT;
        if (totalBytes > MAX_FRAME_BYTES) {
            throw new IllegalArgumentException("VizBundle exceeds MAX_FRAME_BYTES");
        }
        ByteBuffer buf = ByteBuffer.allocate(totalBytes).order(ByteOrder.BIG_ENDIAN);
        buf.put(VIZ_MAGIC_0);
        buf.put(VIZ_MAGIC_1);
        buf.put((byte) VIZ_VERSION);
        buf.putInt(bundle.sessionIdHash32());
        buf.putInt((int) bundle.startFrameMs());
        buf.putShort((short) bundle.stepMs());
        buf.put((byte) bundle.beatEnergy());
        buf.put((byte) frameCount);
        byte[][] frames = bundle.frames();
        for (int i = 0; i < frameCount; i++) {
            buf.put(frames[i]);
        }
        return buf.array();
    }

    public static VizBundle decodeVizBundle(byte[] bytes) {
        if (bytes == null || bytes.length < VIZ_HEADER_BYTES) {
            throw new IllegalArgumentException("Truncated VizBundle frame");
        }
        if (bytes.length > MAX_FRAME_BYTES) {
            throw new IllegalArgumentException("VizBundle frame exceeds MAX_FRAME_BYTES");
        }
        if (bytes[0] != VIZ_MAGIC_0 || bytes[1] != VIZ_MAGIC_1) {
            throw new IllegalArgumentException("Invalid VizBundle magic");
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
        buf.position(2);
        int version = buf.get() & 0xFF;
        if (version != VIZ_VERSION) {
            throw new IllegalArgumentException("Unsupported VizBundle version: " + version);
        }
        int sessionIdHash32 = buf.getInt();
        long startFrameMs = Integer.toUnsignedLong(buf.getInt());
        int stepMs = Short.toUnsignedInt(buf.getShort());
        int beatEnergy = buf.get() & 0xFF;
        int frameCount = buf.get() & 0xFF;
        if (frameCount > VIZ_MAX_FRAMES) {
            throw new IllegalArgumentException("VizBundle frameCount exceeds max " + VIZ_MAX_FRAMES + ": " + frameCount);
        }
        int expectedLength = VIZ_HEADER_BYTES + frameCount * VIZ_BAND_COUNT;
        if (bytes.length != expectedLength) {
            throw new IllegalArgumentException(
                    "VizBundle length mismatch: expected " + expectedLength + ", got " + bytes.length
            );
        }
        byte[][] frames = new byte[frameCount][VIZ_BAND_COUNT];
        for (int i = 0; i < frameCount; i++) {
            buf.get(frames[i]);
        }
        return new VizBundle(sessionIdHash32, startFrameMs, stepMs, beatEnergy, frames);
    }

    /**
     * Deterministic 32-bit FNV-1a hash of a sessionId string for compact binary VizBundle frames.
     */
    public static int hashSessionId(String sessionId) {
        Objects.requireNonNull(sessionId, "sessionId");
        byte[] utf8 = sessionId.getBytes(StandardCharsets.UTF_8);
        int hash = 0x811c9dc5;
        for (byte b : utf8) {
            hash ^= (b & 0xFF);
            hash *= 0x01000193;
        }
        return hash;
    }

    // Model <-> StrictJson Map serialization helpers

    public static Map<String, Object> eqBandToMap(EqBand band) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("freqHz", band.freqHz());
        m.put("gainDb", band.gainDb());
        m.put("q", band.q());
        m.put("type", band.type().name());
        return m;
    }

    public static EqBand eqBandFromMap(Map<String, Object> m) {
        double freqHz = StrictJson.requireDouble(m, "freqHz");
        double gainDb = StrictJson.requireDouble(m, "gainDb");
        double q = StrictJson.requireDouble(m, "q");
        String typeName = StrictJson.requireString(m, "type");
        EqBand.FilterType type = EqBand.FilterType.valueOf(typeName);
        return new EqBand(freqHz, gainDb, q, type);
    }

    public static Map<String, Object> eqProfileToMap(EqProfile profile) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", profile.id());
        m.put("name", profile.name());
        m.put("builtIn", profile.builtIn());
        m.put("preampDb", profile.preampDb());
        List<Map<String, Object>> bands = new ArrayList<>(EqProfile.BAND_COUNT);
        for (EqBand band : profile.bands()) {
            bands.add(eqBandToMap(band));
        }
        m.put("bands", bands);
        return m;
    }

    @SuppressWarnings("unchecked")
    public static EqProfile eqProfileFromMap(Map<String, Object> m) {
        String id = StrictJson.requireString(m, "id");
        String name = StrictJson.requireString(m, "name");
        boolean builtIn = StrictJson.requireBoolean(m, "builtIn");
        double preampDb = StrictJson.requireDouble(m, "preampDb");
        List<Object> rawBands = StrictJson.requireArray(m, "bands");
        List<EqBand> bands = new ArrayList<>(rawBands.size());
        for (Object item : rawBands) {
            if (!(item instanceof Map<?, ?> bm)) {
                throw new IllegalArgumentException("Expected band object");
            }
            bands.add(eqBandFromMap((Map<String, Object>) bm));
        }
        return new EqProfile(id, name, builtIn, preampDb, bands);
    }

    public static Map<String, Object> playerEqStateToMap(PlayerEqState state) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("revision", state.revision());
        m.put("activeProfileId", state.activeProfileId());
        List<Map<String, Object>> custom = new ArrayList<>(state.customProfiles().size());
        for (EqProfile p : state.customProfiles().values()) {
            custom.add(eqProfileToMap(p));
        }
        m.put("customProfiles", custom);
        m.put("othersOverrideEnabled", state.othersOverrideEnabled());
        m.put("othersProfile", eqProfileToMap(state.othersProfile()));
        m.put("bypassEmitterEq", state.bypassEmitterEq());
        return m;
    }

    @SuppressWarnings("unchecked")
    public static PlayerEqState playerEqStateFromMap(Map<String, Object> m) {
        long revision = StrictJson.requireLong(m, "revision");
        String activeProfileId = StrictJson.requireString(m, "activeProfileId");
        List<Object> rawCustom = StrictJson.requireArray(m, "customProfiles");
        Map<String, EqProfile> custom = new LinkedHashMap<>();
        for (Object item : rawCustom) {
            if (!(item instanceof Map<?, ?> pm)) {
                throw new IllegalArgumentException("Expected custom profile object");
            }
            EqProfile p = eqProfileFromMap((Map<String, Object>) pm);
            custom.put(p.id(), p);
        }
        boolean othersOverrideEnabled = StrictJson.requireBoolean(m, "othersOverrideEnabled");
        EqProfile othersProfile = eqProfileFromMap(StrictJson.requireObject(m, "othersProfile"));
        boolean bypassEmitterEq = StrictJson.requireBoolean(m, "bypassEmitterEq");
        return new PlayerEqState(
                revision, activeProfileId, custom, othersOverrideEnabled, othersProfile, bypassEmitterEq
        );
    }

    public static Map<String, Object> settingsToMap(PlayerJukeboxSettings settings) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ownVolume", settings.ownVolume());
        m.put("othersVolume", settings.othersVolume());
        m.put("volumeRevision", settings.volumeRevision());
        m.put("eq", playerEqStateToMap(settings.eq()));
        m.put("mobHeadbangEnabled", settings.mobHeadbangEnabled());
        m.put("allowSyncListen", settings.allowSyncListen());
        return m;
    }

    public static PlayerJukeboxSettings settingsFromMap(Map<String, Object> m) {
        double ownVolume = StrictJson.requireDouble(m, "ownVolume");
        double othersVolume = StrictJson.requireDouble(m, "othersVolume");
        long volumeRevision = StrictJson.requireLong(m, "volumeRevision");
        PlayerEqState eq = playerEqStateFromMap(StrictJson.requireObject(m, "eq"));
        boolean mobHeadbang = StrictJson.requireBoolean(m, "mobHeadbangEnabled");
        boolean allowSyncListen = (m.containsKey("allowSyncListen") && m.get("allowSyncListen") != null)
                ? StrictJson.requireBoolean(m, "allowSyncListen")
                : PlayerJukeboxSettings.DEFAULT_ALLOW_SYNC_LISTEN;
        return new PlayerJukeboxSettings(ownVolume, othersVolume, volumeRevision, eq, mobHeadbang, allowSyncListen);
    }

    public static Map<String, Object> trackMetaToMap(TrackMeta meta) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("trackId", meta.trackId());
        m.put("audioHash", meta.audioHash());
        m.put("coverHash", meta.coverHash());
        m.put("title", meta.title());
        m.put("artist", meta.artist());
        m.put("durationMs", meta.durationMs());
        m.put("sourceKey", meta.sourceKey());
        m.put("format", meta.format());
        m.put("coverSource", meta.coverSource());
        m.put("addedAtEpochSec", meta.addedAtEpochSec());
        return m;
    }

    public static TrackMeta trackMetaFromMap(Map<String, Object> m) {
        return new TrackMeta(
                StrictJson.requireString(m, "trackId"),
                StrictJson.requireString(m, "audioHash"),
                StrictJson.optString(m, "coverHash", ""),
                StrictJson.optString(m, "title", ""),
                StrictJson.optString(m, "artist", ""),
                StrictJson.requireLong(m, "durationMs"),
                StrictJson.optString(m, "sourceKey", ""),
                StrictJson.optString(m, "format", "opus"),
                StrictJson.optString(m, "coverSource", ""),
                StrictJson.requireLong(m, "addedAtEpochSec")
        );
    }

    public static Map<String, Object> albumToMap(Album album) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("albumId", album.albumId());
        m.put("name", album.name());
        m.put("trackIds", album.trackIds());
        m.put("coverHash", album.coverHash());
        m.put("createdAtEpochSec", album.createdAtEpochSec());
        m.put("updatedAtEpochSec", album.updatedAtEpochSec());
        return m;
    }

    public static Album albumFromMap(Map<String, Object> m) {
        List<Object> rawIds = StrictJson.requireArray(m, "trackIds");
        List<String> ids = new ArrayList<>(rawIds.size());
        for (Object item : rawIds) {
            if (!(item instanceof String s)) {
                throw new IllegalArgumentException("Expected string trackId");
            }
            ids.add(s);
        }
        return new Album(
                StrictJson.requireString(m, "albumId"),
                StrictJson.requireString(m, "name"),
                ids,
                StrictJson.optString(m, "coverHash", ""),
                StrictJson.requireLong(m, "createdAtEpochSec"),
                StrictJson.requireLong(m, "updatedAtEpochSec")
        );
    }

    public static Map<String, Object> listeningEntryToMap(ListeningEntry entry) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("listenerUuid", entry.listenerUuid());
        m.put("listenerName", entry.listenerName());
        m.put("sessionId", entry.sessionId());
        m.put("ownerUuid", entry.ownerUuid());
        m.put("ownerName", entry.ownerName());
        m.put("trackTitle", entry.trackTitle());
        m.put("trackArtist", entry.trackArtist());
        m.put("coverHash", entry.coverHash());
        m.put("ownSession", entry.ownSession());
        byte[] bands = entry.miniBands8();
        List<Integer> bandInts = new ArrayList<>(ListeningEntry.MINI_BAND_COUNT);
        for (byte b : bands) {
            bandInts.add(b & 0xFF);
        }
        m.put("miniBands8", bandInts);
        return m;
    }

    public static ListeningEntry listeningEntryFromMap(Map<String, Object> m) {
        List<Object> rawBands = StrictJson.requireArray(m, "miniBands8");
        byte[] bands = new byte[ListeningEntry.MINI_BAND_COUNT];
        for (int i = 0; i < Math.min(rawBands.size(), bands.length); i++) {
            Object item = rawBands.get(i);
            if (!(item instanceof Number n)) {
                throw new IllegalArgumentException("Expected numeric miniBands8 element");
            }
            int v = Math.max(0, Math.min(255, n.intValue()));
            bands[i] = (byte) v;
        }
        return new ListeningEntry(
                StrictJson.requireString(m, "listenerUuid"),
                StrictJson.optString(m, "listenerName", ""),
                StrictJson.requireString(m, "sessionId"),
                StrictJson.optString(m, "ownerUuid", ""),
                StrictJson.optString(m, "ownerName", ""),
                StrictJson.optString(m, "trackTitle", ""),
                StrictJson.optString(m, "trackArtist", ""),
                StrictJson.optString(m, "coverHash", ""),
                StrictJson.requireBoolean(m, "ownSession"),
                bands
        );
    }

    public record SessionSyncInfo(
            boolean syncListen,
            String syncHostUuid,
            String syncHostName,
            long syncSeq
    ) {
    }

    public record SyncState(
            boolean active,
            String hostUuid,
            String hostName,
            String sessionId,
            String spatialMode
    ) {
    }

    /**
     * Token-free online sync target summary (JB-05: intentionally carries ZERO tokens/URLs).
     */
    public record SyncTarget(
            String playerUuid,
            String playerName,
            String sessionId,
            String ownerUuid,
            String ownerName,
            String trackId,
            String title,
            String artist,
            String coverHash,
            long durationMs,
            long positionMs,
            double distance,
            boolean sameWorld,
            boolean inRange3d,
            int syncedCount
    ) {
    }

    public record SyncClock(
            String sessionId,
            long serverNowMs,
            long positionMs,
            boolean paused,
            long syncSeq
    ) {
    }

    public static SessionSyncInfo sessionSyncInfoFromMap(Map<String, Object> m) {
        boolean syncListen = optBoolean(m, "syncListen", false);
        String syncHostUuid = StrictJson.optString(m, "syncHostUuid", "");
        String syncHostName = StrictJson.optString(m, "syncHostName", "");
        long syncSeq = optLong(m, "syncSeq", 0L);
        return new SessionSyncInfo(syncListen, syncHostUuid, syncHostName, syncSeq);
    }

    public static Map<String, Object> syncStateToMap(SyncState state) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("active", state.active());
        m.put("hostUuid", state.hostUuid() == null ? "" : state.hostUuid());
        m.put("hostName", state.hostName() == null ? "" : state.hostName());
        m.put("sessionId", state.sessionId() == null ? "" : state.sessionId());
        m.put("spatialMode", state.spatialMode() == null ? SPATIAL_MODE_NONE : state.spatialMode());
        return m;
    }

    public static SyncState syncStateFromMap(Map<String, Object> m) {
        return new SyncState(
                StrictJson.requireBoolean(m, "active"),
                StrictJson.optString(m, "hostUuid", ""),
                StrictJson.optString(m, "hostName", ""),
                StrictJson.optString(m, "sessionId", ""),
                StrictJson.optString(m, "spatialMode", SPATIAL_MODE_NONE)
        );
    }

    public static Map<String, Object> syncTargetToMap(SyncTarget target) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("playerUuid", target.playerUuid());
        m.put("playerName", target.playerName() == null ? "" : target.playerName());
        m.put("sessionId", target.sessionId() == null ? "" : target.sessionId());
        m.put("ownerUuid", target.ownerUuid() == null ? "" : target.ownerUuid());
        m.put("ownerName", target.ownerName() == null ? "" : target.ownerName());
        m.put("trackId", target.trackId() == null ? "" : target.trackId());
        m.put("title", target.title() == null ? "" : target.title());
        m.put("artist", target.artist() == null ? "" : target.artist());
        m.put("coverHash", target.coverHash() == null ? "" : target.coverHash());
        m.put("durationMs", target.durationMs());
        m.put("positionMs", target.positionMs());
        m.put("distance", target.distance());
        m.put("sameWorld", target.sameWorld());
        m.put("inRange3d", target.inRange3d());
        m.put("syncedCount", target.syncedCount());
        return m;
    }

    public static SyncTarget syncTargetFromMap(Map<String, Object> m) {
        return new SyncTarget(
                StrictJson.requireString(m, "playerUuid"),
                StrictJson.optString(m, "playerName", ""),
                StrictJson.optString(m, "sessionId", ""),
                StrictJson.optString(m, "ownerUuid", ""),
                StrictJson.optString(m, "ownerName", ""),
                StrictJson.optString(m, "trackId", ""),
                StrictJson.optString(m, "title", ""),
                StrictJson.optString(m, "artist", ""),
                StrictJson.optString(m, "coverHash", ""),
                StrictJson.requireLong(m, "durationMs"),
                StrictJson.requireLong(m, "positionMs"),
                StrictJson.requireDouble(m, "distance"),
                StrictJson.requireBoolean(m, "sameWorld"),
                StrictJson.requireBoolean(m, "inRange3d"),
                StrictJson.requireInt(m, "syncedCount")
        );
    }

    public static Map<String, Object> syncClockToMap(SyncClock clock) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sessionId", clock.sessionId());
        m.put("serverNowMs", clock.serverNowMs());
        m.put("positionMs", clock.positionMs());
        m.put("paused", clock.paused());
        m.put("syncSeq", clock.syncSeq());
        return m;
    }

    public static SyncClock syncClockFromMap(Map<String, Object> m) {
        return new SyncClock(
                StrictJson.requireString(m, "sessionId"),
                StrictJson.requireLong(m, "serverNowMs"),
                StrictJson.requireLong(m, "positionMs"),
                StrictJson.requireBoolean(m, "paused"),
                StrictJson.requireLong(m, "syncSeq")
        );
    }

    public static Map<String, Object> catalogSearchItemToMap(CatalogSearchModels.CatalogSearchItem item) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("source", item.source().name());
        m.put("title", item.title());
        m.put("artist", item.artist());
        m.put("album", item.album());
        m.put("durationMs", item.durationMs());
        m.put("url", item.url());
        m.put("coverUrl", item.coverUrl());
        m.put("sourceKey", item.sourceKey());
        return m;
    }

    public static CatalogSearchModels.CatalogSearchItem catalogSearchItemFromMap(Map<String, Object> m) {
        return new CatalogSearchModels.CatalogSearchItem(
                CatalogSearchModels.SearchSource.parse(StrictJson.optString(m, "source", "APPLE")),
                StrictJson.optString(m, "title", ""),
                StrictJson.optString(m, "artist", ""),
                StrictJson.optString(m, "album", ""),
                optLong(m, "durationMs", 0L),
                StrictJson.optString(m, "url", ""),
                StrictJson.optString(m, "coverUrl", ""),
                StrictJson.optString(m, "sourceKey", "")
        );
    }

    private static boolean optBoolean(Map<String, Object> m, String key, boolean defaultValue) {
        Object v = m.get(key);
        if (v == null) {
            return defaultValue;
        }
        if (!(v instanceof Boolean b)) {
            throw new IllegalArgumentException("Expected boolean for key '" + key + "'");
        }
        return b;
    }

    private static long optLong(Map<String, Object> m, String key, long defaultValue) {
        Object v = m.get(key);
        if (v == null) {
            return defaultValue;
        }
        if (v instanceof Long l) {
            return l;
        }
        if (v instanceof Integer i) {
            return i.longValue();
        }
        throw new IllegalArgumentException("Expected integer for key '" + key + "'");
    }
}
