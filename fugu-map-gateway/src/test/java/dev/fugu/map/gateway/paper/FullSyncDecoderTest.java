package dev.fugu.map.gateway.paper;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FullSyncDecoderTest {
    private static final byte[] DAILY_SALT = "daily-salt-0123456789abcdef01234".getBytes(StandardCharsets.UTF_8);
    private static final UUID ACTOR_ID = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final long STARTS_MS = 1_765_584_000_000L;
    private static final long EXPIRES_MS = STARTS_MS + 3_600_000L;

    @Test
    void v3DecodesEventTitleStartsAndExpires() throws Exception {
        byte[] payload = buildPayload(
                FullSyncDecoder.FORMAT_VERSION_V3, "釣り大会", true, 10d, 63d, 20d, 32d, STARTS_MS, EXPIRES_MS);
        FullSyncDecoder.FullSyncSnapshot snap = FullSyncDecoder.decode(payload);

        assertEquals(FullSyncDecoder.FORMAT_VERSION_V3, snap.formatVersion());
        assertArrayEquals(DAILY_SALT, snap.dailySalt());
        assertEquals(1, snap.actors().size());
        assertEquals("Steve", snap.actors().get(0).name());
        assertEquals(1, snap.events().size());
        GatewayWorldState.EventEntry event = snap.events().get(0);
        assertEquals("ev-1", event.eventId());
        assertEquals("FISHING", event.category());
        assertEquals("釣り大会", event.title());
        assertEquals("world", event.worldName());
        assertEquals(10d, event.x(), 1e-9);
        assertEquals(63d, event.y(), 1e-9);
        assertEquals(20d, event.z(), 1e-9);
        assertEquals(32d, event.radius(), 1e-9);
        assertEquals(STARTS_MS, event.startsAtMs());
        assertEquals(EXPIRES_MS, event.expiresAtMs());
        assertTrue(event.locationVisible());
        assertEquals(7L, snap.chunkRevisions().get("world:1:-2"));
    }

    @Test
    void v3HiddenLocationZeroesCoordinatesButKeepsTitleAndTimes() throws Exception {
        byte[] payload = buildPayload(
                3, "Boss Hunt", false, 99d, 99d, 99d, 16d, STARTS_MS, EXPIRES_MS);
        GatewayWorldState.EventEntry event = FullSyncDecoder.decode(payload).events().get(0);

        assertFalse(event.locationVisible());
        assertEquals(0d, event.x(), 1e-9);
        assertEquals(0d, event.y(), 1e-9);
        assertEquals(0d, event.z(), 1e-9);
        assertEquals("Boss Hunt", event.title());
        assertEquals(STARTS_MS, event.startsAtMs());
        assertEquals(EXPIRES_MS, event.expiresAtMs());
    }

    @Test
    void v3RejectsNegativeRadiusStartsAndExpires() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> FullSyncDecoder.decode(buildPayload(
                3, "T", true, 1d, 2d, 3d, -1d, STARTS_MS, EXPIRES_MS)));
        assertThrows(IllegalArgumentException.class, () -> FullSyncDecoder.decode(buildPayload(
                3, "T", true, 1d, 2d, 3d, 4d, -1L, EXPIRES_MS)));
        assertThrows(IllegalArgumentException.class, () -> FullSyncDecoder.decode(buildPayload(
                3, "T", true, 1d, 2d, 3d, 4d, STARTS_MS, -1L)));
    }

    @Test
    void v2RemainsFullyBackwardCompatible() throws Exception {
        byte[] payload = buildPayload(
                FullSyncDecoder.FORMAT_VERSION, "ignored-in-v2", true, 10d, 63d, 20d, 32d, STARTS_MS, EXPIRES_MS);
        FullSyncDecoder.FullSyncSnapshot snap = FullSyncDecoder.decode(payload);

        assertEquals(2, snap.formatVersion());
        GatewayWorldState.EventEntry event = snap.events().get(0);
        assertEquals("ev-1", event.eventId());
        assertEquals("FISHING", event.category());
        assertEquals("", event.title());
        assertEquals("world", event.worldName());
        assertEquals(10d, event.x(), 1e-9);
        assertEquals(32d, event.radius(), 1e-9);
        assertEquals(0L, event.startsAtMs());
        assertEquals(0L, event.expiresAtMs());
        assertTrue(event.locationVisible());
    }

    @Test
    void snapshotConstructorAcceptsV2AndV3ButRejectsOthers() {
        var v2 = new FullSyncDecoder.FullSyncSnapshot(2, DAILY_SALT, List.of(), List.of(), List.of(), List.of(), Map.of());
        var v3 = new FullSyncDecoder.FullSyncSnapshot(3, DAILY_SALT, List.of(), List.of(), List.of(), List.of(), Map.of());
        assertEquals(2, v2.formatVersion());
        assertEquals(3, v3.formatVersion());
        assertThrows(IllegalArgumentException.class, () -> new FullSyncDecoder.FullSyncSnapshot(
                1, DAILY_SALT, List.of(), List.of(), List.of(), List.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new FullSyncDecoder.FullSyncSnapshot(
                4, DAILY_SALT, List.of(), List.of(), List.of(), List.of(), Map.of()));
    }

    @Test
    void decodeRejectsUnsupportedVersionsAndV3TrailingBytes() throws Exception {
        byte[] v3 = buildPayload(3, "T", true, 1d, 2d, 3d, 4d, STARTS_MS, EXPIRES_MS);

        byte[] version4 = v3.clone();
        version4[3] = 4;
        assertThrows(IllegalArgumentException.class, () -> FullSyncDecoder.decode(version4));

        byte[] version1 = v3.clone();
        version1[3] = 1;
        assertThrows(IllegalArgumentException.class, () -> FullSyncDecoder.decode(version1));

        byte[] trailing = new byte[v3.length + 1];
        System.arraycopy(v3, 0, trailing, 0, v3.length);
        assertThrows(IllegalArgumentException.class, () -> FullSyncDecoder.decode(trailing));
    }

    /**
     * Builds a minimal valid FULL_SYNC payload. Section 4 is encoded in the wire
     * order for the requested version: v2 has no title/times, v3 inserts title
     * after category and starts/expires after radius.
     */
    private static byte[] buildPayload(
            int version, String title, boolean locationVisible,
            double x, double y, double z, double radius, long startsAtMs, long expiresAtMs) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);
        dos.writeInt(version);
        writeUtf8(dos, HexFormat.of().formatHex(DAILY_SALT));
        // Section 1: 1 actor.
        dos.writeInt(1);
        writeUuid(dos, ACTOR_ID);
        writeUtf8(dos, "Steve");
        writeUtf8(dos, "world");
        dos.writeByte(1);
        writeUtf8(dos, "PUBLIC");
        dos.writeByte(0);
        dos.writeByte(0);
        dos.writeDouble(1d);
        dos.writeDouble(64d);
        dos.writeDouble(2d);
        dos.writeFloat(45f);
        dos.writeFloat(-10f);
        // Section 2: no parties. Section 3: no jukebox sessions.
        dos.writeInt(0);
        dos.writeInt(0);
        // Section 4: 1 event.
        dos.writeInt(1);
        writeUtf8(dos, "ev-1");
        writeUtf8(dos, "FISHING");
        if (version == FullSyncDecoder.FORMAT_VERSION_V3) {
            writeUtf8(dos, title);
        }
        writeUtf8(dos, "world");
        dos.writeByte(locationVisible ? 1 : 0);
        dos.writeDouble(x);
        dos.writeDouble(y);
        dos.writeDouble(z);
        dos.writeDouble(radius);
        if (version == FullSyncDecoder.FORMAT_VERSION_V3) {
            dos.writeLong(startsAtMs);
            dos.writeLong(expiresAtMs);
        }
        // Section 5: 1 chunk revision.
        dos.writeInt(1);
        writeUtf8(dos, "world:1:-2");
        dos.writeLong(7L);
        dos.flush();
        return baos.toByteArray();
    }

    private static void writeUuid(DataOutputStream dos, UUID uuid) throws IOException {
        dos.writeLong(uuid.getMostSignificantBits());
        dos.writeLong(uuid.getLeastSignificantBits());
    }

    private static void writeUtf8(DataOutputStream dos, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        dos.writeInt(b.length);
        dos.write(b);
    }
}
