package dev.fugu.map.core.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.map.core.protocol.MapStateCodec.ActorEntry;
import dev.fugu.map.core.protocol.MapStateCodec.DeathEntry;
import dev.fugu.map.core.protocol.MapStateCodec.EventEntry;
import dev.fugu.map.core.protocol.MapStateCodec.Frame;
import dev.fugu.map.core.protocol.MapStateCodec.NavEntry;
import dev.fugu.map.core.protocol.MapStateCodec.PartyEntry;
import dev.fugu.map.core.protocol.MapStateCodec.PinEntry;
import dev.fugu.map.core.protocol.MapStateCodec.StateOp;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MapStateCodecTest {
    private static final UUID A = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID B = UUID.fromString("22222222-2222-2222-2222-222222222222");

    @Test
    void roundTripHeaderAndPayload() {
        Frame frame = new Frame(StateOp.PINS_PAGE, 42L, 1, 3, new byte[] { 1, 2, 3 });
        byte[] enc = MapStateCodec.encode(frame);
        assertEquals(MapProtocolConstants.MAGIC_FMP1, ((enc[0] & 0xFF) << 24) | ((enc[1] & 0xFF) << 16)
                | ((enc[2] & 0xFF) << 8) | (enc[3] & 0xFF));
        Frame dec = MapStateCodec.decode(enc);
        assertEquals(StateOp.PINS_PAGE, dec.op());
        assertEquals(42L, dec.stateGen());
        assertEquals(1, dec.page());
        assertEquals(3, dec.totalPages());
        assertArrayEquals(new byte[] { 1, 2, 3 }, dec.payload());
    }

    @Test
    void payloadDefensiveCopies() {
        byte[] payload = { 9 };
        Frame frame = new Frame(StateOp.ACTOR_DELTA, 0, 0, 0, payload);
        payload[0] = 1;
        assertEquals(9, frame.payload()[0]);
        frame.payload()[0] = 2;
        assertEquals(9, frame.payload()[0]);
    }

    @Test
    void actorDeltaPayloadRoundTrip() {
        List<ActorEntry> actors = List.of(
                new ActorEntry(A, 1.5, 64, -2.5, 90f, -10f, 3),
                new ActorEntry(B, 0, 0, 0, 0f, 0f, 0));
        Frame dec = MapStateCodec.decode(MapStateCodec.encode(
                new Frame(StateOp.ACTOR_DELTA, 7, 0, 0, MapStateCodec.actorDeltaPayload(actors))));
        assertEquals(actors, MapStateCodec.parseActorDeltaPayload(dec.payload()));
    }

    @Test
    void pinsPayloadRoundTripAndValidation() {
        List<PinEntry> pins = List.of(new PinEntry(A, "world", 1, 2, 3, "拠点", "forest_green", 100L));
        assertEquals(pins, MapStateCodec.parsePinsPagePayload(MapStateCodec.pinsPagePayload(pins)));
        assertThrows(IllegalArgumentException.class,
                () -> new PinEntry(A, "world", 1, 2, 3, "x".repeat(33), "forest_green", 0));
        assertThrows(IllegalArgumentException.class,
                () -> new PinEntry(A, "world", 1, 2, 3, "ok", "neon", 0));
        assertThrows(IllegalArgumentException.class,
                () -> new PinEntry(A, "world", Double.NaN, 2, 3, "ok", "forest_green", 0));
    }

    @Test
    void deathsEventsPartyNavPayloadRoundTrips() {
        List<DeathEntry> deaths = List.of(new DeathEntry(A, "world", 1, 2, 3, "DROPPED_ON_GROUND", 5L, 2, 1, 0));
        assertEquals(deaths, MapStateCodec.parseDeathsPagePayload(MapStateCodec.deathsPagePayload(deaths)));

        List<EventEntry> events = List.of(new EventEntry("e1", "FISHING", "大会", "world", 1, 2, 3, 50, 10L, 20L));
        assertEquals(events, MapStateCodec.parseEventsPayload(MapStateCodec.eventsPayload(events)));
        assertThrows(IllegalArgumentException.class,
                () -> new EventEntry("e", "c", "t", "w", 0, 0, 0, -1, 0, 0));

        PartyEntry party = new PartyEntry(A, B, List.of(B, A), 99L);
        assertEquals(Optional.of(party), MapStateCodec.parsePartySyncPayload(MapStateCodec.partySyncPayload(party)));
        assertEquals(Optional.empty(), MapStateCodec.parsePartySyncPayload(MapStateCodec.partySyncPayload(null)));

        NavEntry nav = new NavEntry("PIN", "world", 1, 2, 3, true);
        assertEquals(Optional.of(nav), MapStateCodec.parseNavStatePayload(MapStateCodec.navStatePayload(nav)));
        assertEquals(Optional.empty(), MapStateCodec.parseNavStatePayload(new byte[] { 0 }));
    }

    @Test
    void headerValidation() {
        assertThrows(IllegalArgumentException.class, () -> new Frame(StateOp.ACTOR_DELTA, -1, 0, 0, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new Frame(StateOp.PINS_PAGE, 0, 1, 1, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new Frame(StateOp.PINS_PAGE, 0, 1, 0, new byte[0]));
        // page 0 of 1 is valid
        new Frame(StateOp.PINS_PAGE, 0, 0, 1, new byte[0]);
    }

    @Test
    void strictDecodeRejections() {
        byte[] good = MapStateCodec.encode(new Frame(StateOp.ACTOR_DELTA, 1, 0, 0, new byte[] { 5 }));

        byte[] badMagic = good.clone();
        badMagic[0] ^= 0x01;
        assertThrows(IllegalArgumentException.class, () -> MapStateCodec.decode(badMagic));

        byte[] badVersion = good.clone();
        badVersion[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> MapStateCodec.decode(badVersion));

        byte[] badOp = good.clone();
        badOp[5] = 99;
        assertThrows(IllegalArgumentException.class, () -> MapStateCodec.decode(badOp));

        assertThrows(IllegalArgumentException.class,
                () -> MapStateCodec.decode(Arrays.copyOf(good, good.length + 1)));
        assertThrows(IllegalArgumentException.class,
                () -> MapStateCodec.decode(Arrays.copyOf(good, good.length - 1)));
        assertThrows(IllegalArgumentException.class, () -> MapStateCodec.decode(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> MapStateCodec.decode(new byte[] { 1, 2, 3 }));

        byte[] oversize = Arrays.copyOf(good, MapProtocolConstants.MAX_FMP1_BYTES + 1);
        assertThrows(IllegalArgumentException.class, () -> MapStateCodec.decode(oversize));
        assertThrows(IllegalArgumentException.class, () -> MapStateCodec.encode(
                new Frame(StateOp.ACTOR_DELTA, 0, 0, 0, new byte[MapProtocolConstants.MAX_FMP1_BYTES])));
    }

    @Test
    void payloadStrictRejections() {
        // negative count
        assertThrows(IllegalArgumentException.class, () -> MapStateCodec.parseActorDeltaPayload(new byte[] {
                (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF }));
        // trailing payload bytes
        byte[] payload = MapStateCodec.actorDeltaPayload(List.of());
        assertThrows(IllegalArgumentException.class,
                () -> MapStateCodec.parseActorDeltaPayload(Arrays.copyOf(payload, payload.length + 1)));
        // truncated entry
        byte[] actor = MapStateCodec.actorDeltaPayload(List.of(new ActorEntry(A, 1, 2, 3, 0, 0, 0)));
        assertThrows(IllegalArgumentException.class,
                () -> MapStateCodec.parseActorDeltaPayload(Arrays.copyOf(actor, actor.length - 1)));
        // party member count > 8 on the wire
        assertThrows(IllegalArgumentException.class, () -> new PartyEntry(A, B, List.of(
                A, A, A, A, A, A, A, A, A), 0));
    }

    @Test
    void invalidUtf8InPinPayloadRejected() throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);
        dos.writeInt(1);
        dos.writeLong(A.getMostSignificantBits());
        dos.writeLong(A.getLeastSignificantBits());
        dos.writeInt(1);
        dos.writeByte(0xFF); // invalid UTF-8 world name
        dos.writeDouble(0);
        dos.writeDouble(0);
        dos.writeDouble(0);
        dos.writeInt(0);
        dos.writeInt(0);
        dos.writeLong(0);
        dos.flush();
        byte[] payload = baos.toByteArray();
        assertThrows(IllegalArgumentException.class, () -> MapStateCodec.parsePinsPagePayload(payload));
        assertTrue(StateOp.values().length == 6);
    }

    @Test
    void hostileCountsRejectedBeforeAllocation() {
        // P0-1 regression: count = Integer.MAX_VALUE with a 4-byte payload must fail
        // fast with IllegalArgumentException instead of attempting a huge allocation.
        byte[] payload = new byte[] { 0x7F, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF };
        assertThrows(IllegalArgumentException.class, () -> MapStateCodec.parseActorDeltaPayload(payload));
        assertThrows(IllegalArgumentException.class, () -> MapStateCodec.parsePinsPagePayload(payload));
        assertThrows(IllegalArgumentException.class, () -> MapStateCodec.parseDeathsPagePayload(payload));
        assertThrows(IllegalArgumentException.class, () -> MapStateCodec.parseEventsPayload(payload));
    }

    @Test
    void actorFlagConstantsAndRoundTrip() {
        // B-242b U-P1-04: named flag bits shared by Paper producer / Companion consumer.
        assertEquals(1 << 0, MapStateCodec.ACTOR_FLAG_APPROXIMATE);
        assertEquals(1 << 1, MapStateCodec.ACTOR_FLAG_IN_PARTY);
        assertEquals(1 << 2, MapStateCodec.ACTOR_FLAG_SELF);
        int all = MapStateCodec.ACTOR_FLAG_APPROXIMATE | MapStateCodec.ACTOR_FLAG_IN_PARTY
                | MapStateCodec.ACTOR_FLAG_SELF;
        assertEquals(0b111, all);

        int[] combos = {
                0,
                MapStateCodec.ACTOR_FLAG_APPROXIMATE,
                MapStateCodec.ACTOR_FLAG_IN_PARTY,
                MapStateCodec.ACTOR_FLAG_SELF,
                MapStateCodec.ACTOR_FLAG_APPROXIMATE | MapStateCodec.ACTOR_FLAG_IN_PARTY,
                MapStateCodec.ACTOR_FLAG_APPROXIMATE | MapStateCodec.ACTOR_FLAG_SELF,
                MapStateCodec.ACTOR_FLAG_IN_PARTY | MapStateCodec.ACTOR_FLAG_SELF,
                all };
        List<ActorEntry> actors = new java.util.ArrayList<>();
        for (int i = 0; i < combos.length; i++) {
            actors.add(new ActorEntry(UUID.fromString(
                    String.format("33333333-3333-3333-3333-33333333333%d", i)), i, 64, -i, 0f, 0f, combos[i]));
        }
        List<ActorEntry> decoded = MapStateCodec.parseActorDeltaPayload(MapStateCodec.actorDeltaPayload(actors));
        assertEquals(actors, decoded, "every flag combination survives the ACTOR_DELTA round trip");
        for (int i = 0; i < combos.length; i++) {
            int flags = decoded.get(i).flags();
            assertEquals(combos[i], flags, "combo " + i);
            assertEquals((combos[i] & MapStateCodec.ACTOR_FLAG_APPROXIMATE) != 0,
                    (flags & MapStateCodec.ACTOR_FLAG_APPROXIMATE) != 0);
            assertEquals((combos[i] & MapStateCodec.ACTOR_FLAG_IN_PARTY) != 0,
                    (flags & MapStateCodec.ACTOR_FLAG_IN_PARTY) != 0);
            assertEquals((combos[i] & MapStateCodec.ACTOR_FLAG_SELF) != 0,
                    (flags & MapStateCodec.ACTOR_FLAG_SELF) != 0);
        }
        assertFalse(MapStateCodec.ACTOR_FLAG_APPROXIMATE == MapStateCodec.ACTOR_FLAG_IN_PARTY);
        assertFalse(MapStateCodec.ACTOR_FLAG_IN_PARTY == MapStateCodec.ACTOR_FLAG_SELF);
    }

    @Test
    void actorNaNRejected() {
        assertThrows(IllegalArgumentException.class, () -> new ActorEntry(A, Double.NaN, 0, 0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new ActorEntry(A, 0, 0, 0, Float.POSITIVE_INFINITY, 0, 0));
    }
}
