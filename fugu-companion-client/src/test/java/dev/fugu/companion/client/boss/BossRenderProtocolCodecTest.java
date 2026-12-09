package dev.fugu.companion.client.boss;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BossRenderProtocolCodecTest {

    private static BossRenderSnapshot sampleActive() {
        return new BossRenderSnapshot(
                true,
                UUID.fromString("12345678-1234-5678-9abc-def012345678"),
                "ashvald",
                "灰燼の覇王・アシュヴァルド",
                "★★★★★ 絶望",
                128.5,
                64.0,
                -42.25,
                135.5f,
                4.25f,
                6420.5,
                10000.0,
                2,
                BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT,
                950,
                2400,
                132.0,
                64.0,
                -38.0,
                0.85f,
                BossRenderSnapshot.FLAG_MOLTEN_IGNITED | BossRenderSnapshot.FLAG_SLASH_BURST,
                42);
    }

    @Test
    void roundTripsActiveStateSnapshotExactly() {
        BossRenderSnapshot original = sampleActive();
        byte[] bytes = BossRenderProtocolCodec.encode(original);
        assertEquals('F', bytes[0]);
        assertEquals('B', bytes[1]);
        assertEquals('R', bytes[2]);
        assertEquals('1', bytes[3]);
        assertEquals(1, bytes[4]);
        assertEquals(1, bytes[5]);

        Optional<BossRenderSnapshot> decoded = BossRenderProtocolCodec.decode(bytes);
        assertTrue(decoded.isPresent());
        assertEquals(original, decoded.get());
        assertTrue(decoded.get().isMoltenIgnited());
        assertTrue(decoded.get().isSlashBurst());
        assertFalse(decoded.get().isWeaponDragging());
    }

    @Test
    void roundTripsClearPacketAsSixBytes() {
        byte[] clear = BossRenderProtocolCodec.encodeClear();
        assertEquals(BossRenderProtocolCodec.HEADER_BYTES, clear.length);
        assertEquals(0, clear[5]);

        Optional<BossRenderSnapshot> decoded = BossRenderProtocolCodec.decode(clear);
        assertTrue(decoded.isPresent());
        assertFalse(decoded.get().active());
        assertNull(decoded.get().entityUuid());
    }

    @Test
    void rejectsCorruptHeaderUnknownVersionAndTrailingBytes() {
        assertTrue(BossRenderProtocolCodec.decode(null).isEmpty());
        assertTrue(BossRenderProtocolCodec.decode(new byte[0]).isEmpty());
        assertTrue(BossRenderProtocolCodec.decode(new byte[] {'F', 'B', 'R', '1', 1}).isEmpty());

        byte[] badMagic = BossRenderProtocolCodec.encodeClear();
        badMagic[0] = 'X';
        assertTrue(BossRenderProtocolCodec.decode(badMagic).isEmpty());

        byte[] badVersion = BossRenderProtocolCodec.encodeClear();
        badVersion[4] = 2;
        assertTrue(BossRenderProtocolCodec.decode(badVersion).isEmpty());

        byte[] badKind = BossRenderProtocolCodec.encodeClear();
        badKind[5] = 9;
        assertTrue(BossRenderProtocolCodec.decode(badKind).isEmpty());

        byte[] clearWithTrailing = new byte[] {'F', 'B', 'R', '1', 1, 0, 99};
        assertTrue(BossRenderProtocolCodec.decode(clearWithTrailing).isEmpty());

        byte[] truncatedState = new byte[20];
        System.arraycopy(BossRenderProtocolCodec.encode(sampleActive()), 0, truncatedState, 0, 20);
        assertTrue(BossRenderProtocolCodec.decode(truncatedState).isEmpty());
    }

    @Test
    void rejectsNanInfinityAndOversizedStringsDefensively() throws Exception {
        // Construct raw wire packet containing NaN for x
        byte[] valid = BossRenderProtocolCodec.encode(sampleActive());
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.write(BossRenderProtocolCodec.MAGIC_BYTES);
        out.writeByte(1);
        out.writeByte(1);
        out.writeLong(1L);
        out.writeLong(2L);
        out.writeUTF("ashvald");
        out.writeUTF("Ashvald");
        out.writeUTF("Sub");
        out.writeDouble(Double.NaN);
        out.writeDouble(64.0);
        out.writeDouble(0.0);
        out.writeFloat(0.0f);
        out.writeFloat(0.0f);
        out.writeDouble(5000.0);
        out.writeDouble(10000.0);
        out.writeByte(1);
        out.writeByte(0);
        out.writeInt(0);
        out.writeInt(1000);
        out.writeDouble(0.0);
        out.writeDouble(64.0);
        out.writeDouble(0.0);
        out.writeFloat(0.0f);
        out.writeByte(0);
        out.writeInt(1);
        assertTrue(BossRenderProtocolCodec.decode(baos.toByteArray()).isEmpty());

        // Construct raw wire packet with oversized displayName (> 128 chars)
        ByteArrayOutputStream bigStr = new ByteArrayOutputStream();
        DataOutputStream out2 = new DataOutputStream(bigStr);
        out2.write(BossRenderProtocolCodec.MAGIC_BYTES);
        out2.writeByte(1);
        out2.writeByte(1);
        out2.writeLong(1L);
        out2.writeLong(2L);
        out2.writeUTF("ashvald");
        out2.writeUTF("A".repeat(129));
        out2.writeUTF("Sub");
        out2.writeDouble(0.0);
        out2.writeDouble(64.0);
        out2.writeDouble(0.0);
        out2.writeFloat(0.0f);
        out2.writeFloat(0.0f);
        out2.writeDouble(5000.0);
        out2.writeDouble(10000.0);
        out2.writeByte(1);
        out2.writeByte(0);
        out2.writeInt(0);
        out2.writeInt(1000);
        out2.writeDouble(0.0);
        out2.writeDouble(64.0);
        out2.writeDouble(0.0);
        out2.writeFloat(0.0f);
        out2.writeByte(0);
        out2.writeInt(1);
        assertTrue(BossRenderProtocolCodec.decode(bigStr.toByteArray()).isEmpty());
        assertNotNull(valid);
    }
}
