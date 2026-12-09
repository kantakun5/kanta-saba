package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AshvaldCompanionCodecTest {
    @Test
    void encodeClearMatchesExactFbr1Contract() {
        byte[] bytes = AshvaldCompanionBridge.encodeClear();
        assertArrayEquals(new byte[] {'F', 'B', 'R', '1', 1, 0}, bytes);
    }

    @Test
    void encodeStateMatchesExactBigEndianFbr1v1BinaryLayout() throws Exception {
        UUID uuid = UUID.fromString("12345678-9abc-def0-1234-56789abcdef0");
        byte flags =
                (byte)
                        (AshvaldCompanionBridge.FLAG_MOLTEN_IGNITED
                                | AshvaldCompanionBridge.FLAG_WEAPON_DRAGGING
                                | AshvaldCompanionBridge.FLAG_STAGGER_WINDOW
                                | AshvaldCompanionBridge.FLAG_SLASH_BURST);
        AshvaldCompanionBridge.StatePayload payload =
                new AshvaldCompanionBridge.StatePayload(
                        uuid,
                        "ashvald",
                        "灰燼の覇王・アシュヴァルド",
                        "第2形態・溶鉄覚醒",
                        12.5d,
                        64.0d,
                        -8.25d,
                        135.5f,
                        0.42f,
                        18_750.5d,
                        23_500.0d,
                        (byte) 2,
                        AshvaldCompanionBridge.MOTION_MOLTEN_JUDGMENT,
                        1450,
                        4400,
                        20.0d,
                        64.0d,
                        -12.0d,
                        0.85f,
                        flags,
                        42);

        byte[] encoded = AshvaldCompanionBridge.encodeState(payload);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(encoded))) {
            byte[] magic = new byte[4];
            in.readFully(magic);
            assertArrayEquals(new byte[] {'F', 'B', 'R', '1'}, magic);
            assertEquals((byte) 1, in.readByte());
            assertEquals((byte) 1, in.readByte());
            assertEquals(uuid.getMostSignificantBits(), in.readLong());
            assertEquals(uuid.getLeastSignificantBits(), in.readLong());
            assertEquals("ashvald", in.readUTF());
            assertEquals("灰燼の覇王・アシュヴァルド", in.readUTF());
            assertEquals("第2形態・溶鉄覚醒", in.readUTF());
            assertEquals(12.5d, in.readDouble(), 1.0e-9d);
            assertEquals(64.0d, in.readDouble(), 1.0e-9d);
            assertEquals(-8.25d, in.readDouble(), 1.0e-9d);
            assertEquals(135.5f, in.readFloat(), 1.0e-6f);
            assertEquals(0.42f, in.readFloat(), 1.0e-6f);
            assertEquals(18_750.5d, in.readDouble(), 1.0e-9d);
            assertEquals(23_500.0d, in.readDouble(), 1.0e-9d);
            assertEquals((byte) 2, in.readByte());
            assertEquals(AshvaldCompanionBridge.MOTION_MOLTEN_JUDGMENT, in.readByte());
            assertEquals(1450, in.readInt());
            assertEquals(4400, in.readInt());
            assertEquals(20.0d, in.readDouble(), 1.0e-9d);
            assertEquals(64.0d, in.readDouble(), 1.0e-9d);
            assertEquals(-12.0d, in.readDouble(), 1.0e-9d);
            assertEquals(0.85f, in.readFloat(), 1.0e-6f);
            assertEquals((byte) 0x0F, in.readByte());
            assertEquals(42, in.readInt());
            assertEquals(0, in.available(), "No trailing bytes allowed in FBR1 v1 packet");
        }
    }

    @Test
    void clampsCameraShakeAndSanitizesNonFiniteInputs() throws Exception {
        UUID uuid = UUID.randomUUID();
        AshvaldCompanionBridge.StatePayload payload =
                new AshvaldCompanionBridge.StatePayload(
                        uuid,
                        null,
                        null,
                        null,
                        Double.NaN,
                        Double.POSITIVE_INFINITY,
                        Double.NEGATIVE_INFINITY,
                        Float.NaN,
                        -5.0f,
                        -10.0d,
                        0.0d,
                        (byte) 1,
                        AshvaldCompanionBridge.MOTION_IDLE,
                        -100,
                        -50,
                        Double.NaN,
                        0.0d,
                        0.0d,
                        2.5f,
                        (byte) 0,
                        1);

        byte[] encoded = AshvaldCompanionBridge.encodeState(payload);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(encoded))) {
            in.skipBytes(6 + 16);
            assertEquals("", in.readUTF());
            assertEquals("", in.readUTF());
            assertEquals("", in.readUTF());
            assertEquals(0.0d, in.readDouble(), 1.0e-9d);
            assertEquals(0.0d, in.readDouble(), 1.0e-9d);
            assertEquals(0.0d, in.readDouble(), 1.0e-9d);
            assertEquals(0.0f, in.readFloat(), 1.0e-6f);
            assertEquals(0.0f, in.readFloat(), 1.0e-6f);
            assertEquals(0.0d, in.readDouble(), 1.0e-9d);
            assertEquals(1.0d, in.readDouble(), 1.0e-9d);
            assertEquals((byte) 1, in.readByte());
            assertEquals(AshvaldCompanionBridge.MOTION_IDLE, in.readByte());
            assertEquals(0, in.readInt());
            assertEquals(0, in.readInt());
            assertEquals(0.0d, in.readDouble(), 1.0e-9d);
            assertEquals(0.0d, in.readDouble(), 1.0e-9d);
            assertEquals(0.0d, in.readDouble(), 1.0e-9d);
            assertEquals(1.0f, in.readFloat(), 1.0e-6f);
            assertEquals((byte) 0, in.readByte());
            assertEquals(1, in.readInt());
            assertEquals(0, in.available());
        }
    }
}
