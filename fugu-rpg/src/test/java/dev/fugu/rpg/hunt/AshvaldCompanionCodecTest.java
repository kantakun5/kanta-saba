package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.util.List;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.junit.jupiter.api.Test;

class AshvaldCompanionCodecTest {
    @Test
    void faz1EncodesOverlappingTelegraphsAndEmptyReplacement() throws Exception {
        UUID id = new UUID(13, 17);
        Location at = new Location(null, 1, 64, -3);
        var shapes = List.of(
                HuntGroundAoE.ZoneSpec.circle(at, 11),
                HuntGroundAoE.ZoneSpec.cone(at, -3, 4, 9.5, 85),
                HuntGroundAoE.ZoneSpec.line(at, -3, 4, 18, 2.8),
                HuntGroundAoE.ZoneSpec.donut(at, 5.5, 13));
        var zones = shapes.stream().map(spec -> new HuntTelegraph.Ring(spec,
                HuntTelegraph.Kind.SLAM, Particle.ASH, true, 26, true, 80)).toList();
        byte[] bytes = AshvaldCompanionBridge.encodeZones(id, zones, 90);
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            assertArrayEquals(new byte[] {'F', 'A', 'Z', '1'}, in.readNBytes(4));
            assertEquals(id, new UUID(in.readLong(), in.readLong()));
            assertEquals(4, in.readUnsignedByte());
            for (int i = 0; i < shapes.size(); i++) {
                var spec = shapes.get(i);
                assertEquals(i, in.readUnsignedByte());
                assertEquals(1, in.readDouble());
                assertEquals(64, in.readDouble());
                assertEquals(-3, in.readDouble());
                assertEquals(spec.dirX(), in.readDouble());
                assertEquals(spec.dirZ(), in.readDouble());
                assertEquals(spec.primarySize(), in.readDouble());
                assertEquals(spec.secondarySize(), in.readDouble());
                assertEquals(10, in.readUnsignedShort());
                assertEquals(26, in.readUnsignedShort());
            }
            assertEquals(0, in.available());
        }
        zones.forEach(HuntTelegraph.Ring::cancel);
        var remaining = zones.stream().filter(HuntTelegraph.Ring::companionDrawn).toList();
        byte[] cleared = AshvaldCompanionBridge.encodeZones(id, remaining, 91);
        assertEquals(21, cleared.length);
        assertEquals(0, cleared[20]);
    }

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

    @Test
    void v2ConstantsMatchContract() {
        assertEquals((byte) 2, AshvaldCompanionBridge.VERSION_V2);
        assertEquals((byte) 10, AshvaldCompanionBridge.MOTION_STAGGER_KNEEL);
        assertEquals((byte) 11, AshvaldCompanionBridge.MOTION_ASH_VERTICAL_CLEAVE);
        assertEquals((byte) 12, AshvaldCompanionBridge.MOTION_STOMP_THRUST);
        assertEquals((byte) 13, AshvaldCompanionBridge.MOTION_INFERNO_WHIRLWIND);
        assertEquals((byte) 14, AshvaldCompanionBridge.MOTION_CROSS_REND);
        assertEquals(1 << 4, AshvaldCompanionBridge.FLAG_PARRY_FLASH);
        assertEquals(1 << 5, AshvaldCompanionBridge.FLAG_STANCE_BROKEN);
        assertEquals(1 << 6, AshvaldCompanionBridge.FLAG_AIRBORNE);
        assertEquals(1 << 7, AshvaldCompanionBridge.FLAG_HIT_FLINCH);
        // v1 constants unchanged.
        assertEquals((byte) 1, AshvaldCompanionBridge.VERSION);
        assertEquals(1 << 0, AshvaldCompanionBridge.FLAG_MOLTEN_IGNITED);
        assertEquals(1 << 1, AshvaldCompanionBridge.FLAG_WEAPON_DRAGGING);
        assertEquals(1 << 2, AshvaldCompanionBridge.FLAG_STAGGER_WINDOW);
        assertEquals(1 << 3, AshvaldCompanionBridge.FLAG_SLASH_BURST);
    }

    @Test
    void encodeStateCarriesNewV341MotionIds() throws Exception {
        byte[] motions = {
            AshvaldCompanionBridge.MOTION_ASH_VERTICAL_CLEAVE,
            AshvaldCompanionBridge.MOTION_STOMP_THRUST,
            AshvaldCompanionBridge.MOTION_INFERNO_WHIRLWIND,
            AshvaldCompanionBridge.MOTION_CROSS_REND
        };
        HuntAshvaldMove[] moves = {
            HuntAshvaldMove.ASH_VERTICAL_CLEAVE,
            HuntAshvaldMove.STOMP_THRUST,
            HuntAshvaldMove.INFERNO_WHIRLWIND,
            HuntAshvaldMove.CROSS_REND
        };
        assertEquals((byte) 11, motions[0]);
        assertEquals((byte) 12, motions[1]);
        assertEquals((byte) 13, motions[2]);
        assertEquals((byte) 14, motions[3]);
        for (int i = 0; i < motions.length; i++) {
            assertEquals(motions[i], moves[i].motionId(), moves[i].name());
            AshvaldCompanionBridge.StatePayload payload =
                    new AshvaldCompanionBridge.StatePayload(
                            UUID.randomUUID(),
                            "ashvald",
                            "boss",
                            "phase",
                            0.0d,
                            64.0d,
                            0.0d,
                            0.0f,
                            0.0f,
                            100.0d,
                            100.0d,
                            (byte) moves[i].minPhase(),
                            motions[i],
                            0,
                            moves[i].durationMs(),
                            0.0d,
                            64.0d,
                            0.0d,
                            0.5f,
                            (byte) AshvaldCompanionBridge.FLAG_SLASH_BURST,
                            9);
            byte[] encoded = AshvaldCompanionBridge.encodeState(payload);
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(encoded))) {
                in.skipBytes(6 + 16);
                assertEquals("ashvald", in.readUTF());
                assertEquals("boss", in.readUTF());
                assertEquals("phase", in.readUTF());
                in.readDouble();
                in.readDouble();
                in.readDouble();
                in.readFloat();
                in.readFloat();
                in.readDouble();
                in.readDouble();
                assertEquals((byte) moves[i].minPhase(), in.readByte(), moves[i].name() + " phase byte");
                assertEquals(motions[i], in.readByte(), moves[i].name() + " motion byte");
                assertEquals(0, in.readInt(), moves[i].name() + " elapsedMs");
                assertEquals(moves[i].durationMs(), in.readInt(), moves[i].name() + " durationMs");
            }
        }
    }

    @Test
    void encodeStateV2AppendsStanceAfterV1Layout() throws Exception {
        UUID uuid = UUID.fromString("12345678-9abc-def0-1234-56789abcdef0");
        byte flags =
                (byte)
                        (AshvaldCompanionBridge.FLAG_MOLTEN_IGNITED
                                | AshvaldCompanionBridge.FLAG_WEAPON_DRAGGING
                                | AshvaldCompanionBridge.FLAG_PARRY_FLASH
                                | AshvaldCompanionBridge.FLAG_STANCE_BROKEN
                                | AshvaldCompanionBridge.FLAG_AIRBORNE
                                | AshvaldCompanionBridge.FLAG_HIT_FLINCH);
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
                        AshvaldCompanionBridge.MOTION_STAGGER_KNEEL,
                        1450,
                        3000,
                        20.0d,
                        64.0d,
                        -12.0d,
                        0.75f,
                        flags,
                        42);

        byte[] v1 = AshvaldCompanionBridge.encodeState(payload);
        byte[] v2 = AshvaldCompanionBridge.encodeStateV2(payload, 73.5f, 120.0f);
        assertEquals(v1.length + 8, v2.length, "v2 appends exactly two floats to the v1 layout");
        // Shared prefix differs only at the version byte (index 4).
        for (int i = 0; i < v1.length; i++) {
            if (i == 4) {
                continue;
            }
            assertEquals(v1[i], v2[i], "v1/v2 shared field byte mismatch at index " + i);
        }

        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(v2))) {
            byte[] magic = new byte[4];
            in.readFully(magic);
            assertArrayEquals(new byte[] {'F', 'B', 'R', '1'}, magic);
            assertEquals((byte) 2, in.readByte());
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
            assertEquals(AshvaldCompanionBridge.MOTION_STAGGER_KNEEL, in.readByte());
            assertEquals(1450, in.readInt());
            assertEquals(3000, in.readInt());
            assertEquals(20.0d, in.readDouble(), 1.0e-9d);
            assertEquals(64.0d, in.readDouble(), 1.0e-9d);
            assertEquals(-12.0d, in.readDouble(), 1.0e-9d);
            assertEquals(0.75f, in.readFloat(), 1.0e-6f);
            assertEquals((byte) 0xF3, in.readByte());
            assertEquals(42, in.readInt());
            assertEquals(73.5f, in.readFloat(), 1.0e-6f);
            assertEquals(120.0f, in.readFloat(), 1.0e-6f);
            assertEquals(0, in.available(), "No trailing bytes allowed after v2 stance floats");
        }
    }

    @Test
    void encodeStateV2SanitizesNonFiniteStanceInputs() throws Exception {
        UUID uuid = UUID.randomUUID();
        AshvaldCompanionBridge.StatePayload payload =
                new AshvaldCompanionBridge.StatePayload(
                        uuid,
                        "ashvald",
                        "boss",
                        "phase1",
                        0.0d,
                        64.0d,
                        0.0d,
                        0.0f,
                        0.0f,
                        100.0d,
                        100.0d,
                        (byte) 1,
                        AshvaldCompanionBridge.MOTION_IDLE,
                        0,
                        1000,
                        0.0d,
                        64.0d,
                        0.0d,
                        0.0f,
                        (byte) 0,
                        7);
        byte[] encoded = AshvaldCompanionBridge.encodeStateV2(payload, Float.NaN, Float.POSITIVE_INFINITY);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(encoded))) {
            in.skipBytes(encoded.length - 8);
            assertEquals(0.0f, in.readFloat(), 1.0e-6f);
            assertEquals(0.0f, in.readFloat(), 1.0e-6f);
            assertEquals(0, in.available());
        }
    }
}
