package dev.fugu.map.core.protocol;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * FMP1 v1 state codec (Paper -&gt; Companion, {@code fugu:map_state_s2c}).
 * Header: magic(4) version(1) op(1) stateGen(8) page(4) totalPages(4) payloadLen(4), then op payload.
 * The explicit payload length makes trailing-byte rejection exact.
 * All frames are strictly validated on decode (limit / magic / version / UTF-8 /
 * negative lengths / non-finite numbers / trailing bytes).
 */
public final class MapStateCodec {
    /** Actor flag bit 0: position is approximate (non-party actors). */
    public static final int ACTOR_FLAG_APPROXIMATE = 1 << 0;
    /** Actor flag bit 1: actor is in the viewer's party. */
    public static final int ACTOR_FLAG_IN_PARTY = 1 << 1;
    /** Actor flag bit 2: actor is the viewer themselves. */
    public static final int ACTOR_FLAG_SELF = 1 << 2;

    private MapStateCodec() {
    }

    public enum StateOp {
        ACTOR_DELTA(1),
        PINS_PAGE(2),
        DEATHS_PAGE(3),
        EVENTS_SYNC(4),
        PARTY_SYNC(5),
        NAV_STATE(6);

        private final int code;

        StateOp(int code) {
            this.code = code;
        }

        public int code() {
            return code;
        }

        public static StateOp fromCode(int code) {
            for (StateOp op : values()) {
                if (op.code == code) {
                    return op;
                }
            }
            throw new IllegalArgumentException("Unknown FMP1 op code: " + code);
        }
    }

    /** Raw frame; payload is the op-specific body built by the payload helpers below. */
    public record Frame(StateOp op, long stateGen, int page, int totalPages, byte[] payload) {
        public Frame {
            Objects.requireNonNull(op, "op");
            Objects.requireNonNull(payload, "payload");
            payload = payload.clone();
            validateHeader(stateGen, page, totalPages);
        }

        @Override
        public byte[] payload() {
            return payload.clone();
        }
    }

    public record ActorEntry(UUID uuid, double x, double y, double z, float yaw, float pitch, int flags) {
        public ActorEntry {
            Objects.requireNonNull(uuid, "uuid");
            MapProtocolConstants.requireFinite(x, "actor x");
            MapProtocolConstants.requireFinite(y, "actor y");
            MapProtocolConstants.requireFinite(z, "actor z");
            MapProtocolConstants.requireFinite(yaw, "actor yaw");
            MapProtocolConstants.requireFinite(pitch, "actor pitch");
        }
    }

    public record PinEntry(UUID pinId, String worldName, double x, double y, double z, String name,
            String dyeColorId, long createdAtMs) {
        public PinEntry {
            Objects.requireNonNull(pinId, "pinId");
            Objects.requireNonNull(worldName, "worldName");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(dyeColorId, "dyeColorId");
            MapProtocolConstants.requireFinite(x, "pin x");
            MapProtocolConstants.requireFinite(y, "pin y");
            MapProtocolConstants.requireFinite(z, "pin z");
            MapProtocolConstants.checkStringLength(name, MapProtocolConstants.MAX_PIN_NAME_CHARS, "pin name");
            MapDyeColor.fromId(dyeColorId);
        }
    }

    public record DeathEntry(UUID deathId, String worldName, double x, double y, double z, String state,
            long diedAtMs, int remainingStacks, int recoveredStacks, int lostStacks) {
        public DeathEntry {
            Objects.requireNonNull(deathId, "deathId");
            Objects.requireNonNull(worldName, "worldName");
            Objects.requireNonNull(state, "state");
            MapProtocolConstants.requireFinite(x, "death x");
            MapProtocolConstants.requireFinite(y, "death y");
            MapProtocolConstants.requireFinite(z, "death z");
            if (remainingStacks < 0 || recoveredStacks < 0 || lostStacks < 0) {
                throw new IllegalArgumentException("death stack counts must be >= 0");
            }
        }
    }

    public record EventEntry(String eventId, String category, String title, String worldName, double x, double y,
            double z, double radius, long startsAtMs, long expiresAtMs) {
        public EventEntry {
            Objects.requireNonNull(eventId, "eventId");
            Objects.requireNonNull(category, "category");
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(worldName, "worldName");
            MapProtocolConstants.requireFinite(x, "event x");
            MapProtocolConstants.requireFinite(y, "event y");
            MapProtocolConstants.requireFinite(z, "event z");
            MapProtocolConstants.requireFinite(radius, "event radius");
            if (radius < 0) {
                throw new IllegalArgumentException("event radius must be >= 0: " + radius);
            }
        }
    }

    public record PartyEntry(UUID partyId, UUID leaderUuid, List<UUID> memberUuids, long createdAtMs) {
        public PartyEntry {
            Objects.requireNonNull(partyId, "partyId");
            Objects.requireNonNull(leaderUuid, "leaderUuid");
            memberUuids = List.copyOf(Objects.requireNonNull(memberUuids, "memberUuids"));
            if (memberUuids.size() > 8) {
                throw new IllegalArgumentException("party members exceed 8: " + memberUuids.size());
            }
        }
    }

    public record NavEntry(String kind, String worldName, double x, double y, double z, boolean active) {
        public NavEntry {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(worldName, "worldName");
            MapProtocolConstants.requireFinite(x, "nav x");
            MapProtocolConstants.requireFinite(y, "nav y");
            MapProtocolConstants.requireFinite(z, "nav z");
        }
    }

    /**
     * Rejects a hostile element count before any allocation proportional to it:
     * each entry costs at least {@code minEntryBytes} on the wire, so a count larger
     * than {@code remaining / minEntryBytes} can never be satisfied by this buffer.
     */
    private static void requireCountWithinRemaining(int count, ByteBuffer buf, int minEntryBytes, String label) {
        if (count > buf.remaining() / minEntryBytes) {
            throw new IllegalArgumentException(label + " count " + count + " exceeds remaining bytes "
                    + buf.remaining() + " (min entry " + minEntryBytes + "B)");
        }
    }

    private static final int HEADER_BYTES = 4 + 1 + 1 + 8 + 4 + 4 + 4;
    private static final int MAX_STRING_BYTES = 512;
    private static final int MAX_NAME_BYTES = 256;

    static void validateHeader(long stateGen, int page, int totalPages) {
        if (stateGen < 0) {
            throw new IllegalArgumentException("stateGen must be >= 0: " + stateGen);
        }
        if (totalPages < 0) {
            throw new IllegalArgumentException("totalPages must be >= 0: " + totalPages);
        }
        if (page < 0) {
            throw new IllegalArgumentException("page must be >= 0: " + page);
        }
        if (totalPages == 0 && page != 0) {
            throw new IllegalArgumentException("page must be 0 when totalPages is 0: " + page);
        }
        if (totalPages > 0 && page >= totalPages) {
            throw new IllegalArgumentException("page " + page + " out of range for totalPages " + totalPages);
        }
    }

    public static byte[] encode(Frame frame) {
        Objects.requireNonNull(frame, "frame");
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(baos);
            dos.writeInt(MapProtocolConstants.MAGIC_FMP1);
            dos.writeByte(MapProtocolConstants.VERSION_1);
            dos.writeByte(frame.op().code());
            dos.writeLong(frame.stateGen());
            dos.writeInt(frame.page());
            dos.writeInt(frame.totalPages());
            dos.writeInt(frame.payload().length);
            dos.write(frame.payload());
            dos.flush();
            byte[] out = baos.toByteArray();
            MapProtocolConstants.requireFrameWithinLimit(out, MapProtocolConstants.MAX_FMP1_BYTES, "FMP1");
            return out;
        } catch (IOException e) {
            throw new IllegalArgumentException("FMP1 encode failed", e);
        }
    }

    public static Frame decode(byte[] raw) {
        ByteBuffer buf = MapProtocolConstants.wrapChecked(raw, MapProtocolConstants.MAGIC_FMP1,
                MapProtocolConstants.MAX_FMP1_BYTES, "FMP1");
        if (raw.length < HEADER_BYTES) {
            throw new IllegalArgumentException("FMP1 frame truncated: " + raw.length);
        }
        int opCode = buf.get() & 0xFF;
        StateOp op = StateOp.fromCode(opCode);
        long stateGen = MapProtocolConstants.readLong(buf, "FMP1 stateGen");
        int page = MapProtocolConstants.readInt(buf, "FMP1 page");
        int totalPages = MapProtocolConstants.readInt(buf, "FMP1 totalPages");
        validateHeader(stateGen, page, totalPages);
        int payloadLen = MapProtocolConstants.readInt(buf, "FMP1 payloadLen");
        if (payloadLen < 0) {
            throw new IllegalArgumentException("FMP1 payloadLen negative: " + payloadLen);
        }
        if (payloadLen != buf.remaining()) {
            throw new IllegalArgumentException("FMP1 payloadLen " + payloadLen
                    + " inconsistent with remaining bytes " + buf.remaining() + " (trailing or truncated)");
        }
        byte[] payload = MapProtocolConstants.readBytes(buf, payloadLen, "FMP1 payload");
        return new Frame(op, stateGen, page, totalPages, payload);
    }

    // ---- payload builders / parsers ----

    public static byte[] actorDeltaPayload(List<ActorEntry> actors) {
        Objects.requireNonNull(actors, "actors");
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(baos);
            dos.writeInt(actors.size());
            for (ActorEntry a : actors) {
                MapProtocolConstants.writeUuid(dos, a.uuid());
                dos.writeDouble(a.x());
                dos.writeDouble(a.y());
                dos.writeDouble(a.z());
                dos.writeFloat(a.yaw());
                dos.writeFloat(a.pitch());
                dos.writeInt(a.flags());
            }
            dos.flush();
            return baos.toByteArray();
        } catch (IOException e) {
            throw new IllegalArgumentException("ACTOR_DELTA payload encode failed", e);
        }
    }

    public static List<ActorEntry> parseActorDeltaPayload(byte[] payload) {
        Objects.requireNonNull(payload, "payload");
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int count = MapProtocolConstants.readInt(buf, "ACTOR_DELTA count");
        if (count < 0) {
            throw new IllegalArgumentException("ACTOR_DELTA count negative: " + count);
        }
        // Fixed-size entries (uuid16 + 3 double + 2 float + int = 52B): exact-size check
        // before allocating, so a hostile count cannot trigger a huge allocation/OOM.
        if ((long) count * 52L != buf.remaining()) {
            throw new IllegalArgumentException("ACTOR_DELTA count " + count
                    + " inconsistent with remaining bytes " + buf.remaining());
        }
        List<ActorEntry> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            UUID uuid = MapProtocolConstants.readUuid(buf, "ACTOR_DELTA uuid");
            double x = MapProtocolConstants.readFiniteDouble(buf, "actor x");
            double y = MapProtocolConstants.readFiniteDouble(buf, "actor y");
            double z = MapProtocolConstants.readFiniteDouble(buf, "actor z");
            float yaw = MapProtocolConstants.readFiniteFloat(buf, "actor yaw");
            float pitch = MapProtocolConstants.readFiniteFloat(buf, "actor pitch");
            int flags = MapProtocolConstants.readInt(buf, "actor flags");
            out.add(new ActorEntry(uuid, x, y, z, yaw, pitch, flags));
        }
        MapProtocolConstants.requireExhausted(buf, "ACTOR_DELTA payload");
        return List.copyOf(out);
    }

    public static byte[] pinsPagePayload(List<PinEntry> pins) {
        Objects.requireNonNull(pins, "pins");
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(baos);
            dos.writeInt(pins.size());
            for (PinEntry p : pins) {
                MapProtocolConstants.writeUuid(dos, p.pinId());
                MapProtocolConstants.writeString(dos, p.worldName(), MAX_STRING_BYTES, -1, "pin world");
                dos.writeDouble(p.x());
                dos.writeDouble(p.y());
                dos.writeDouble(p.z());
                MapProtocolConstants.writeString(dos, p.name(), MAX_NAME_BYTES,
                        MapProtocolConstants.MAX_PIN_NAME_CHARS, "pin name");
                MapProtocolConstants.writeString(dos, p.dyeColorId(), MAX_STRING_BYTES, -1, "pin dye");
                dos.writeLong(p.createdAtMs());
            }
            dos.flush();
            return baos.toByteArray();
        } catch (IOException e) {
            throw new IllegalArgumentException("PINS_PAGE payload encode failed", e);
        }
    }

    public static List<PinEntry> parsePinsPagePayload(byte[] payload) {
        Objects.requireNonNull(payload, "payload");
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int count = MapProtocolConstants.readInt(buf, "PINS_PAGE count");
        if (count < 0) {
            throw new IllegalArgumentException("PINS_PAGE count negative: " + count);
        }
        // Minimum pin entry: uuid16 + worldLen4 + 3*double24 + nameLen4 + dyeLen4 + created8 = 60B.
        requireCountWithinRemaining(count, buf, 60, "PINS_PAGE");
        List<PinEntry> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            UUID pinId = MapProtocolConstants.readUuid(buf, "pin id");
            String world = MapProtocolConstants.readString(buf, MAX_STRING_BYTES, "pin world");
            double x = MapProtocolConstants.readFiniteDouble(buf, "pin x");
            double y = MapProtocolConstants.readFiniteDouble(buf, "pin y");
            double z = MapProtocolConstants.readFiniteDouble(buf, "pin z");
            String name = MapProtocolConstants.readString(buf, MAX_NAME_BYTES, "pin name");
            String dye = MapProtocolConstants.readString(buf, MAX_STRING_BYTES, "pin dye");
            long created = MapProtocolConstants.readLong(buf, "pin createdAtMs");
            out.add(new PinEntry(pinId, world, x, y, z, name, dye, created));
        }
        MapProtocolConstants.requireExhausted(buf, "PINS_PAGE payload");
        return List.copyOf(out);
    }

    public static byte[] deathsPagePayload(List<DeathEntry> deaths) {
        Objects.requireNonNull(deaths, "deaths");
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(baos);
            dos.writeInt(deaths.size());
            for (DeathEntry d : deaths) {
                MapProtocolConstants.writeUuid(dos, d.deathId());
                MapProtocolConstants.writeString(dos, d.worldName(), MAX_STRING_BYTES, -1, "death world");
                dos.writeDouble(d.x());
                dos.writeDouble(d.y());
                dos.writeDouble(d.z());
                MapProtocolConstants.writeString(dos, d.state(), 64, -1, "death state");
                dos.writeLong(d.diedAtMs());
                dos.writeInt(d.remainingStacks());
                dos.writeInt(d.recoveredStacks());
                dos.writeInt(d.lostStacks());
            }
            dos.flush();
            return baos.toByteArray();
        } catch (IOException e) {
            throw new IllegalArgumentException("DEATHS_PAGE payload encode failed", e);
        }
    }

    public static List<DeathEntry> parseDeathsPagePayload(byte[] payload) {
        Objects.requireNonNull(payload, "payload");
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int count = MapProtocolConstants.readInt(buf, "DEATHS_PAGE count");
        if (count < 0) {
            throw new IllegalArgumentException("DEATHS_PAGE count negative: " + count);
        }
        // Minimum death entry: uuid16 + worldLen4 + 3*double24 + stateLen4 + died8 + 3*int12 = 68B.
        requireCountWithinRemaining(count, buf, 68, "DEATHS_PAGE");
        List<DeathEntry> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            UUID deathId = MapProtocolConstants.readUuid(buf, "death id");
            String world = MapProtocolConstants.readString(buf, MAX_STRING_BYTES, "death world");
            double x = MapProtocolConstants.readFiniteDouble(buf, "death x");
            double y = MapProtocolConstants.readFiniteDouble(buf, "death y");
            double z = MapProtocolConstants.readFiniteDouble(buf, "death z");
            String state = MapProtocolConstants.readString(buf, 64, "death state");
            long died = MapProtocolConstants.readLong(buf, "death diedAtMs");
            int rem = MapProtocolConstants.readInt(buf, "death remainingStacks");
            int rec = MapProtocolConstants.readInt(buf, "death recoveredStacks");
            int lost = MapProtocolConstants.readInt(buf, "death lostStacks");
            out.add(new DeathEntry(deathId, world, x, y, z, state, died, rem, rec, lost));
        }
        MapProtocolConstants.requireExhausted(buf, "DEATHS_PAGE payload");
        return List.copyOf(out);
    }

    public static byte[] eventsPayload(List<EventEntry> events) {
        Objects.requireNonNull(events, "events");
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(baos);
            dos.writeInt(events.size());
            for (EventEntry e : events) {
                MapProtocolConstants.writeString(dos, e.eventId(), MAX_STRING_BYTES, -1, "event id");
                MapProtocolConstants.writeString(dos, e.category(), 64, -1, "event category");
                MapProtocolConstants.writeString(dos, e.title(), MAX_STRING_BYTES, -1, "event title");
                MapProtocolConstants.writeString(dos, e.worldName(), MAX_STRING_BYTES, -1, "event world");
                dos.writeDouble(e.x());
                dos.writeDouble(e.y());
                dos.writeDouble(e.z());
                dos.writeDouble(e.radius());
                dos.writeLong(e.startsAtMs());
                dos.writeLong(e.expiresAtMs());
            }
            dos.flush();
            return baos.toByteArray();
        } catch (IOException e) {
            throw new IllegalArgumentException("EVENTS_SYNC payload encode failed", e);
        }
    }

    public static List<EventEntry> parseEventsPayload(byte[] payload) {
        Objects.requireNonNull(payload, "payload");
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int count = MapProtocolConstants.readInt(buf, "EVENTS_SYNC count");
        if (count < 0) {
            throw new IllegalArgumentException("EVENTS_SYNC count negative: " + count);
        }
        // Minimum event entry: 4 string lengths (4*4) + 4*double32 + 2*long16 = 64B.
        requireCountWithinRemaining(count, buf, 64, "EVENTS_SYNC");
        List<EventEntry> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String id = MapProtocolConstants.readString(buf, MAX_STRING_BYTES, "event id");
            String cat = MapProtocolConstants.readString(buf, 64, "event category");
            String title = MapProtocolConstants.readString(buf, MAX_STRING_BYTES, "event title");
            String world = MapProtocolConstants.readString(buf, MAX_STRING_BYTES, "event world");
            double x = MapProtocolConstants.readFiniteDouble(buf, "event x");
            double y = MapProtocolConstants.readFiniteDouble(buf, "event y");
            double z = MapProtocolConstants.readFiniteDouble(buf, "event z");
            double r = MapProtocolConstants.readFiniteDouble(buf, "event radius");
            long starts = MapProtocolConstants.readLong(buf, "event startsAtMs");
            long expires = MapProtocolConstants.readLong(buf, "event expiresAtMs");
            out.add(new EventEntry(id, cat, title, world, x, y, z, r, starts, expires));
        }
        MapProtocolConstants.requireExhausted(buf, "EVENTS_SYNC payload");
        return List.copyOf(out);
    }

    public static byte[] partySyncPayload(PartyEntry party) {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(baos);
            if (party == null) {
                dos.writeByte(0);
            } else {
                dos.writeByte(1);
                MapProtocolConstants.writeUuid(dos, party.partyId());
                MapProtocolConstants.writeUuid(dos, party.leaderUuid());
                dos.writeInt(party.memberUuids().size());
                for (UUID m : party.memberUuids()) {
                    MapProtocolConstants.writeUuid(dos, m);
                }
                dos.writeLong(party.createdAtMs());
            }
            dos.flush();
            return baos.toByteArray();
        } catch (IOException e) {
            throw new IllegalArgumentException("PARTY_SYNC payload encode failed", e);
        }
    }

    public static java.util.Optional<PartyEntry> parsePartySyncPayload(byte[] payload) {
        Objects.requireNonNull(payload, "payload");
        ByteBuffer buf = ByteBuffer.wrap(payload);
        MapProtocolConstants.requireRemaining(buf, 1, "PARTY_SYNC");
        int present = buf.get() & 0xFF;
        if (present == 0) {
            MapProtocolConstants.requireExhausted(buf, "PARTY_SYNC payload");
            return java.util.Optional.empty();
        }
        if (present != 1) {
            throw new IllegalArgumentException("PARTY_SYNC present flag invalid: " + present);
        }
        UUID partyId = MapProtocolConstants.readUuid(buf, "party id");
        UUID leader = MapProtocolConstants.readUuid(buf, "party leader");
        int count = MapProtocolConstants.readInt(buf, "party member count");
        if (count < 0 || count > 8) {
            throw new IllegalArgumentException("party member count out of range: " + count);
        }
        List<UUID> members = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            members.add(MapProtocolConstants.readUuid(buf, "party member"));
        }
        long created = MapProtocolConstants.readLong(buf, "party createdAtMs");
        MapProtocolConstants.requireExhausted(buf, "PARTY_SYNC payload");
        return java.util.Optional.of(new PartyEntry(partyId, leader, members, created));
    }

    public static byte[] navStatePayload(NavEntry nav) {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(baos);
            if (nav == null) {
                dos.writeByte(0);
            } else {
                dos.writeByte(1);
                MapProtocolConstants.writeString(dos, nav.kind(), 64, -1, "nav kind");
                MapProtocolConstants.writeString(dos, nav.worldName(), MAX_STRING_BYTES, -1, "nav world");
                dos.writeDouble(nav.x());
                dos.writeDouble(nav.y());
                dos.writeDouble(nav.z());
                dos.writeByte(nav.active() ? 1 : 0);
            }
            dos.flush();
            return baos.toByteArray();
        } catch (IOException e) {
            throw new IllegalArgumentException("NAV_STATE payload encode failed", e);
        }
    }

    public static java.util.Optional<NavEntry> parseNavStatePayload(byte[] payload) {
        Objects.requireNonNull(payload, "payload");
        ByteBuffer buf = ByteBuffer.wrap(payload);
        MapProtocolConstants.requireRemaining(buf, 1, "NAV_STATE");
        int present = buf.get() & 0xFF;
        if (present == 0) {
            MapProtocolConstants.requireExhausted(buf, "NAV_STATE payload");
            return java.util.Optional.empty();
        }
        if (present != 1) {
            throw new IllegalArgumentException("NAV_STATE present flag invalid: " + present);
        }
        String kind = MapProtocolConstants.readString(buf, 64, "nav kind");
        String world = MapProtocolConstants.readString(buf, MAX_STRING_BYTES, "nav world");
        double x = MapProtocolConstants.readFiniteDouble(buf, "nav x");
        double y = MapProtocolConstants.readFiniteDouble(buf, "nav y");
        double z = MapProtocolConstants.readFiniteDouble(buf, "nav z");
        MapProtocolConstants.requireRemaining(buf, 1, "NAV_STATE active");
        int active = buf.get() & 0xFF;
        if (active != 0 && active != 1) {
            throw new IllegalArgumentException("NAV_STATE active flag invalid: " + active);
        }
        MapProtocolConstants.requireExhausted(buf, "NAV_STATE payload");
        return java.util.Optional.of(new NavEntry(kind, world, x, y, z, active == 1));
    }
}
