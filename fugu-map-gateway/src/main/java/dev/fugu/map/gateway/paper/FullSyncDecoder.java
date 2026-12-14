package dev.fugu.map.gateway.paper;

import dev.fugu.map.core.visibility.MapVisibilityEngine;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Strict decoder for Paper {@code FULL_SYNC} v2/v3 payloads produced by
 * {@code FuguMapPlugin.buildFullSyncPayloadOnMainThread()} (v3 adds event
 * {@code title} / {@code startsAtMs} / {@code expiresAtMs} to Section 4).
 */
public final class FullSyncDecoder {
    public static final int FORMAT_VERSION = 2;
    public static final int FORMAT_VERSION_V3 = 3;
    public static final int MAX_STRING_BYTES = 16_384;
    public static final int MAX_ACTORS = 4_096;
    public static final int MAX_PARTIES = 4_096;
    public static final int MAX_PARTY_MEMBERS = 256;
    public static final int MAX_JUKEBOX_SESSIONS = 1_024;
    public static final int MAX_EVENTS = 4_096;
    public static final int MAX_CHUNK_REVISIONS = 65_536;

    private static final int MIN_ACTOR_BYTES = 16 + 4 + 4 + 1 + 4 + 1 + 1 + 8 * 3 + 4 * 2;
    private static final int MIN_PARTY_BYTES = 16 + 16 + 4 + 8;
    private static final int MIN_JUKEBOX_BYTES = 4 + 16 + 4 + 4 + 8 * 3;
    private static final int MIN_EVENT_BYTES = 4 + 4 + 4 + 1 + 8 * 4;
    private static final int MIN_EVENT_BYTES_V3 = 4 + 4 + 4 + 4 + 1 + 8 * 4 + 8 * 2;
    private static final int MIN_CHUNK_REV_BYTES = 4 + 8;

    public record FullSyncSnapshot(
            int formatVersion,
            byte[] dailySalt,
            List<GatewayWorldState.AuthoritativeActor> actors,
            List<GatewayWorldState.PartyEntry> parties,
            List<GatewayWorldState.JukeboxEntry> jukeboxSessions,
            List<GatewayWorldState.EventEntry> events,
            Map<String, Long> chunkRevisions) {
        public FullSyncSnapshot {
            if (formatVersion != FORMAT_VERSION && formatVersion != FORMAT_VERSION_V3) {
                throw new IllegalArgumentException("unsupported FULL_SYNC formatVersion: " + formatVersion);
            }
            Objects.requireNonNull(dailySalt, "dailySalt");
            dailySalt = dailySalt.clone();
            actors = List.copyOf(Objects.requireNonNull(actors, "actors"));
            parties = List.copyOf(Objects.requireNonNull(parties, "parties"));
            jukeboxSessions = List.copyOf(Objects.requireNonNull(jukeboxSessions, "jukeboxSessions"));
            events = List.copyOf(Objects.requireNonNull(events, "events"));
            chunkRevisions = Map.copyOf(Objects.requireNonNull(chunkRevisions, "chunkRevisions"));
        }

        @Override
        public byte[] dailySalt() {
            return dailySalt.clone();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof FullSyncSnapshot other)) {
                return false;
            }
            return formatVersion == other.formatVersion
                    && Arrays.equals(dailySalt, other.dailySalt)
                    && actors.equals(other.actors)
                    && parties.equals(other.parties)
                    && jukeboxSessions.equals(other.jukeboxSessions)
                    && events.equals(other.events)
                    && chunkRevisions.equals(other.chunkRevisions);
        }

        @Override
        public int hashCode() {
            int h = Objects.hash(formatVersion, actors, parties, jukeboxSessions, events, chunkRevisions);
            return 31 * h + Arrays.hashCode(dailySalt);
        }
    }

    private FullSyncDecoder() {
    }

    public static FullSyncSnapshot decode(byte[] payload) {
        if (payload == null) {
            throw new IllegalArgumentException("FULL_SYNC payload must not be null");
        }
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int formatVersion = readInt(buf, "formatVersion");
        if (formatVersion != FORMAT_VERSION && formatVersion != FORMAT_VERSION_V3) {
            throw new IllegalArgumentException("unsupported FULL_SYNC formatVersion: " + formatVersion);
        }
        String dailySaltHex = readUtf8(buf, "dailySaltHex");
        byte[] dailySalt = parseDailySalt(dailySaltHex);

        // Section 1: authoritative actors
        int actorCount = readCount(buf, MAX_ACTORS, MIN_ACTOR_BYTES, "actorCount");
        List<GatewayWorldState.AuthoritativeActor> actors = new ArrayList<>(actorCount);
        for (int i = 0; i < actorCount; i++) {
            UUID playerUuid = readUuid(buf, "actor.playerUuid");
            String name = readUtf8(buf, "actor.name");
            String rawWorldName = readUtf8(buf, "actor.rawWorldName");
            boolean mappedWorld = readBoolean(buf, "actor.mappedWorld");
            String visibilityName = readUtf8(buf, "actor.visibility");
            MapVisibilityEngine.VisibilitySetting visibility = parseVisibility(visibilityName);
            boolean invisible = readBoolean(buf, "actor.invisible");
            boolean spectator = readBoolean(buf, "actor.spectator");
            double x = readFiniteDouble(buf, "actor.x");
            double y = readFiniteDouble(buf, "actor.y");
            double z = readFiniteDouble(buf, "actor.z");
            float yaw = readFiniteFloat(buf, "actor.yaw");
            float pitch = readFiniteFloat(buf, "actor.pitch");
            if (!mappedWorld) {
                x = 0d;
                y = 0d;
                z = 0d;
                yaw = 0f;
                pitch = 0f;
            }
            actors.add(new GatewayWorldState.AuthoritativeActor(
                    playerUuid, name, rawWorldName, mappedWorld,
                    x, y, z, yaw, pitch, visibility, invisible, spectator));
        }

        // Section 2: parties
        int partyCount = readCount(buf, MAX_PARTIES, MIN_PARTY_BYTES, "partyCount");
        List<GatewayWorldState.PartyEntry> parties = new ArrayList<>(partyCount);
        for (int i = 0; i < partyCount; i++) {
            UUID partyId = readUuid(buf, "party.partyId");
            UUID leaderUuid = readUuid(buf, "party.leaderUuid");
            int memberCount = readCount(buf, MAX_PARTY_MEMBERS, 16, "party.memberCount");
            List<UUID> members = new ArrayList<>(memberCount);
            for (int m = 0; m < memberCount; m++) {
                members.add(readUuid(buf, "party.memberUuid"));
            }
            long createdAtMs = readLong(buf, "party.createdAtMs");
            if (createdAtMs < 0) {
                throw new IllegalArgumentException("party createdAtMs must be >= 0: " + createdAtMs);
            }
            parties.add(new GatewayWorldState.PartyEntry(partyId, leaderUuid, members, createdAtMs));
        }

        // Section 3: jukebox sessions
        int jukeboxCount = readCount(buf, MAX_JUKEBOX_SESSIONS, MIN_JUKEBOX_BYTES, "jukeboxCount");
        List<GatewayWorldState.JukeboxEntry> jukeboxSessions = new ArrayList<>(jukeboxCount);
        for (int i = 0; i < jukeboxCount; i++) {
            String sessionId = readUtf8(buf, "jukebox.sessionId");
            UUID ownerUuid = readUuid(buf, "jukebox.ownerUuid");
            String mode = readUtf8(buf, "jukebox.mode");
            String worldName = readUtf8(buf, "jukebox.worldName");
            double x = readFiniteDouble(buf, "jukebox.x");
            double y = readFiniteDouble(buf, "jukebox.y");
            double z = readFiniteDouble(buf, "jukebox.z");
            jukeboxSessions.add(new GatewayWorldState.JukeboxEntry(sessionId, mode, ownerUuid, worldName, x, y, z));
        }

        // Section 4: events (v3 inserts title after category and starts/expires after radius)
        int minEventBytes = formatVersion == FORMAT_VERSION_V3 ? MIN_EVENT_BYTES_V3 : MIN_EVENT_BYTES;
        int eventCount = readCount(buf, MAX_EVENTS, minEventBytes, "eventCount");
        List<GatewayWorldState.EventEntry> events = new ArrayList<>(eventCount);
        for (int i = 0; i < eventCount; i++) {
            String eventId = readUtf8(buf, "event.eventId");
            String category = readUtf8(buf, "event.category");
            String title = "";
            if (formatVersion == FORMAT_VERSION_V3) {
                title = readUtf8(buf, "event.title");
            }
            String worldName = readUtf8(buf, "event.worldName");
            boolean locationVisible = readBoolean(buf, "event.locationVisible");
            double x = readFiniteDouble(buf, "event.x");
            double y = readFiniteDouble(buf, "event.y");
            double z = readFiniteDouble(buf, "event.z");
            double radius = readFiniteDouble(buf, "event.radius");
            if (radius < 0d) {
                throw new IllegalArgumentException("event radius must be >= 0: " + radius);
            }
            long startsAtMs = 0L;
            long expiresAtMs = 0L;
            if (formatVersion == FORMAT_VERSION_V3) {
                startsAtMs = readLong(buf, "event.startsAtMs");
                if (startsAtMs < 0L) {
                    throw new IllegalArgumentException("event startsAtMs must be >= 0: " + startsAtMs);
                }
                expiresAtMs = readLong(buf, "event.expiresAtMs");
                if (expiresAtMs < 0L) {
                    throw new IllegalArgumentException("event expiresAtMs must be >= 0: " + expiresAtMs);
                }
            }
            if (!locationVisible) {
                x = 0d;
                y = 0d;
                z = 0d;
            }
            if (formatVersion == FORMAT_VERSION_V3) {
                events.add(new GatewayWorldState.EventEntry(
                        eventId, category, title, worldName, x, y, z, radius,
                        startsAtMs, expiresAtMs, locationVisible));
            } else {
                events.add(new GatewayWorldState.EventEntry(eventId, category, worldName, locationVisible, x, y, z, radius));
            }
        }

        // Section 5: chunk revisions
        int revCount = readCount(buf, MAX_CHUNK_REVISIONS, MIN_CHUNK_REV_BYTES, "chunkRevisionCount");
        Map<String, Long> chunkRevisions = new LinkedHashMap<>(Math.min(revCount, 1024));
        for (int i = 0; i < revCount; i++) {
            String key = readUtf8(buf, "chunkRev.key");
            long rev = readLong(buf, "chunkRev.rev");
            chunkRevisions.put(key, rev);
        }

        if (buf.hasRemaining()) {
            throw new IllegalArgumentException("FULL_SYNC has trailing bytes: " + buf.remaining());
        }
        return new FullSyncSnapshot(
                formatVersion, dailySalt, actors, parties, jukeboxSessions, events, chunkRevisions);
    }

    private static byte[] parseDailySalt(String hex) {
        if (hex.isEmpty()) {
            return new byte[0];
        }
        try {
            return HexFormat.of().parseHex(hex);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("invalid dailySaltHex", ex);
        }
    }

    private static MapVisibilityEngine.VisibilitySetting parseVisibility(String raw) {
        try {
            return MapVisibilityEngine.VisibilitySetting.valueOf(raw);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("invalid actor visibility: " + raw, ex);
        }
    }

    private static int readCount(ByteBuffer buf, int maxCount, int minBytesPerEntry, String label) {
        int count = readInt(buf, label);
        if (count < 0 || count > maxCount) {
            throw new IllegalArgumentException(label + " out of range 0.." + maxCount + ": " + count);
        }
        if ((long) count * minBytesPerEntry > buf.remaining()) {
            throw new IllegalArgumentException(
                    label + " (" + count + ") exceeds remaining bytes " + buf.remaining());
        }
        return count;
    }

    private static int readInt(ByteBuffer buf, String label) {
        requireRemaining(buf, 4, label);
        return buf.getInt();
    }

    private static long readLong(ByteBuffer buf, String label) {
        requireRemaining(buf, 8, label);
        return buf.getLong();
    }

    private static boolean readBoolean(ByteBuffer buf, String label) {
        requireRemaining(buf, 1, label);
        byte b = buf.get();
        if (b != 0 && b != 1) {
            throw new IllegalArgumentException(label + " invalid boolean byte: " + b);
        }
        return b == 1;
    }

    private static double readFiniteDouble(ByteBuffer buf, String label) {
        requireRemaining(buf, 8, label);
        double v = buf.getDouble();
        if (!Double.isFinite(v)) {
            throw new IllegalArgumentException(label + " must be finite: " + v);
        }
        return v;
    }

    private static float readFiniteFloat(ByteBuffer buf, String label) {
        requireRemaining(buf, 4, label);
        float v = buf.getFloat();
        if (!Float.isFinite(v)) {
            throw new IllegalArgumentException(label + " must be finite: " + v);
        }
        return v;
    }

    private static UUID readUuid(ByteBuffer buf, String label) {
        long msb = readLong(buf, label + ".msb");
        long lsb = readLong(buf, label + ".lsb");
        return new UUID(msb, lsb);
    }

    private static String readUtf8(ByteBuffer buf, String label) {
        int len = readInt(buf, label + ".len");
        if (len < 0 || len > MAX_STRING_BYTES) {
            throw new IllegalArgumentException(label + " length out of range 0.." + MAX_STRING_BYTES + ": " + len);
        }
        requireRemaining(buf, len, label);
        byte[] bytes = new byte[len];
        buf.get(bytes);
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException(label + " is not valid UTF-8", ex);
        }
    }

    private static void requireRemaining(ByteBuffer buf, int needed, String label) {
        if (buf.remaining() < needed) {
            throw new IllegalArgumentException(
                    label + " truncated: need " + needed + " byte(s), have " + buf.remaining());
        }
    }
}
