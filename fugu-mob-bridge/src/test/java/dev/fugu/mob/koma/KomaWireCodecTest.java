package dev.fugu.mob.koma;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class KomaWireCodecTest {
    @Test
    void roundTripS2CSnapshotWithActiveBattleAndResult() {
        UUID p1 = UUID.fromString("11111111-1111-1111-1111-111111111111");
        UUID p2 = UUID.fromString("22222222-2222-2222-2222-222222222222");
        KomaWireCodec.KomaSnapshot snapshot =
                new KomaWireCodec.KomaSnapshot(
                        true,
                        "demo:hunt:abc123",
                        "§6§l[DEMO] 協力ハント報酬",
                        "DEMO",
                        "ANIMATING_BATTLE",
                        false,
                        12,
                        20,
                        50,
                        1,
                        p1,
                        "e1",
                        false,
                        List.of(
                                new KomaWireCodec.ParticipantView(
                                        p1, "§aAlice", 1.25f, "§6MVP", 0, false, "e1"),
                                new KomaWireCodec.ParticipantView(
                                        p2, "Bob", 1.0f, null, 1, true, "e2")),
                        List.of(
                                new KomaWireCodec.EntryView(
                                        "e1",
                                        "GRAND",
                                        "§6§l最強の剣",
                                        "minecraft:netherite_sword",
                                        true,
                                        350,
                                        2,
                                        "LEGENDARY",
                                        1,
                                        3,
                                        List.of("§7[DEMO] 大当たり", "§b追加効果あり"),
                                        false,
                                        null,
                                        null),
                                new KomaWireCodec.EntryView(
                                        "e2",
                                        "SMALL",
                                        "RARE チケット",
                                        "minecraft:paper",
                                        false,
                                        100,
                                        1,
                                        "RARE",
                                        1,
                                        0,
                                        List.of(),
                                        true,
                                        p2,
                                        "Bob")),
                        new KomaWireCodec.ActiveBattleView(
                                987654321012345L,
                                "e1",
                                1,
                                2,
                                4200,
                                1250,
                                List.of(p1, p2),
                                List.of(p2, p1)),
                        new KomaWireCodec.ResultView(
                                "§a獲得確定: 最強の剣",
                                true,
                                50,
                                1,
                                List.of(
                                        new KomaWireCodec.ResultOutcomeView(
                                                "e1",
                                                "§6最強の剣",
                                                "GRAND",
                                                "minecraft:netherite_sword",
                                                p1,
                                                "§aAlice"))));

        byte[] encoded = KomaWireCodec.encodeSnapshotS2C(snapshot);
        assertEquals(0x46, encoded[0] & 0xFF);
        assertEquals(0x4B, encoded[1] & 0xFF);
        assertEquals(0x4D, encoded[2] & 0xFF);
        assertEquals(0x31, encoded[3] & 0xFF);
        assertEquals(1, encoded[4] & 0xFF);

        KomaWireCodec.KomaSnapshot decoded = KomaWireCodec.decodeSnapshotS2C(encoded);
        assertTrue(decoded.open());
        assertEquals("demo:hunt:abc123", decoded.encounterId());
        assertEquals("[DEMO] 協力ハント報酬", decoded.title());
        assertEquals("DEMO", decoded.sourceKind());
        assertEquals("ANIMATING_BATTLE", decoded.phase());
        assertFalse(decoded.soloDraft());
        assertEquals(12, decoded.remainingSeconds());
        assertEquals(20, decoded.totalPhaseSeconds());
        assertEquals(50, decoded.consolationCoins());
        assertEquals(1, decoded.consolationProofs());
        assertEquals(p1, decoded.viewerId());
        assertEquals("e1", decoded.viewerChoiceEntryId());
        assertFalse(decoded.viewerConfirmed());

        assertEquals(2, decoded.participants().size());
        assertEquals("Alice", decoded.participants().get(0).name());
        assertEquals("MVP", decoded.participants().get(0).mvpLabel());
        assertEquals(1.25f, decoded.participants().get(0).weight());
        assertEquals("", decoded.participants().get(1).mvpLabel());
        assertTrue(decoded.participants().get(1).confirmed());

        assertEquals(2, decoded.entries().size());
        KomaWireCodec.EntryView e1 = decoded.entries().get(0);
        assertEquals("最強の剣", e1.displayName());
        assertEquals("minecraft:netherite_sword", e1.iconMaterialKey());
        assertTrue(e1.enchantedGlint());
        assertEquals(List.of("[DEMO] 大当たり", "追加効果あり"), e1.loreLines());
        assertFalse(e1.hasWinner());
        assertNull(e1.winnerId());

        KomaWireCodec.EntryView e2 = decoded.entries().get(1);
        assertTrue(e2.hasWinner());
        assertEquals(p2, e2.winnerId());
        assertEquals("Bob", e2.winnerName());

        assertNotNull(decoded.activeBattle());
        assertEquals(987654321012345L, decoded.activeBattle().battleSeed());
        assertEquals("e1", decoded.activeBattle().contestedEntryId());
        assertEquals(1, decoded.activeBattle().battleIndex());
        assertEquals(2, decoded.activeBattle().totalBattles());
        assertEquals(4200, decoded.activeBattle().durationMs());
        assertEquals(1250, decoded.activeBattle().elapsedMs());
        assertEquals(List.of(p1, p2), decoded.activeBattle().contenders());
        assertEquals(List.of(p2, p1), decoded.activeBattle().eliminationOrder());

        assertNotNull(decoded.result());
        assertEquals("獲得確定: 最強の剣", decoded.result().headline());
        assertTrue(decoded.result().viewerLostAnyBattle());
        assertEquals(50, decoded.result().consolationCoinsGranted());
        assertEquals(1, decoded.result().consolationProofsGranted());
        assertEquals(1, decoded.result().outcomes().size());
        assertEquals("最強の剣", decoded.result().outcomes().get(0).entryName());
        assertEquals("Alice", decoded.result().outcomes().get(0).winnerName());
    }

    @Test
    void roundTripS2CSnapshotWithoutBattleOrResult() {
        UUID viewer = UUID.randomUUID();
        KomaWireCodec.KomaSnapshot snapshot =
                new KomaWireCodec.KomaSnapshot(
                        false,
                        "enc-close",
                        "Title",
                        "CRAZY_PACK",
                        "SELECTING",
                        true,
                        0,
                        15,
                        50,
                        1,
                        viewer,
                        "",
                        false,
                        List.of(),
                        List.of(),
                        null,
                        null);
        KomaWireCodec.KomaSnapshot decoded =
                KomaWireCodec.decodeSnapshotS2C(KomaWireCodec.encodeSnapshotS2C(snapshot));
        assertFalse(decoded.open());
        assertTrue(decoded.soloDraft());
        assertNull(decoded.activeBattle());
        assertNull(decoded.result());
    }

    @Test
    void roundTripC2SActions() {
        byte[] selectBytes =
                KomaWireCodec.encodeActionC2S(
                        new KomaWireCodec.Action("enc-1", "SELECT", "entry-9"));
        assertEquals(0x46, selectBytes[0] & 0xFF);
        assertEquals(0x4B, selectBytes[1] & 0xFF);
        assertEquals(0x41, selectBytes[2] & 0xFF);
        assertEquals(0x31, selectBytes[3] & 0xFF);
        assertEquals(1, selectBytes[4] & 0xFF);
        KomaWireCodec.Action select = KomaWireCodec.decodeActionC2S(selectBytes);
        assertEquals("enc-1", select.encounterId());
        assertEquals("SELECT", select.verb());
        assertEquals("entry-9", select.entryId());

        for (String verb : List.of("CANCEL", "CLASSIC", "CLOSE")) {
            KomaWireCodec.Action decoded =
                    KomaWireCodec.decodeActionC2S(
                            KomaWireCodec.encodeActionC2S(
                                    new KomaWireCodec.Action("enc-1", verb, "ignored-entry")));
            assertEquals(verb, decoded.verb());
            assertEquals("", decoded.entryId());
        }
    }

    @Test
    void rejectsBadMagicVersionBoundsAndTruncation() {
        byte[] validS2C =
                KomaWireCodec.encodeSnapshotS2C(
                        new KomaWireCodec.KomaSnapshot(
                                true,
                                "enc",
                                "t",
                                "DEMO",
                                "SELECTING",
                                false,
                                10,
                                20,
                                50,
                                1,
                                UUID.randomUUID(),
                                "",
                                false,
                                List.of(),
                                List.of(),
                                null,
                                null));
        byte[] badMagic = validS2C.clone();
        badMagic[0] = 'X';
        assertThrows(IllegalArgumentException.class, () -> KomaWireCodec.decodeSnapshotS2C(badMagic));

        byte[] badVer = validS2C.clone();
        badVer[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> KomaWireCodec.decodeSnapshotS2C(badVer));

        assertThrows(
                IllegalArgumentException.class,
                () -> KomaWireCodec.decodeSnapshotS2C(new byte[] {0x46, 0x4B, 0x4D, 0x31, 1, 1}));
        assertThrows(
                IllegalArgumentException.class,
                () -> KomaWireCodec.decodeSnapshotS2C(new byte[KomaWireCodec.MAX_PACKET_BYTES + 1]));

        byte[] validC2S =
                KomaWireCodec.encodeActionC2S(new KomaWireCodec.Action("enc", "CLOSE", ""));
        byte[] badC2SMagic = validC2S.clone();
        badC2SMagic[3] = '9';
        assertThrows(
                IllegalArgumentException.class, () -> KomaWireCodec.decodeActionC2S(badC2SMagic));
        byte[] badC2SVer = validC2S.clone();
        badC2SVer[4] = 9;
        assertThrows(
                IllegalArgumentException.class, () -> KomaWireCodec.decodeActionC2S(badC2SVer));
        assertThrows(
                IllegalArgumentException.class,
                () -> KomaWireCodec.decodeActionC2S(new byte[] {0x46, 0x4B, 0x41, 0x31, 1}));

        // Exceeding participant limit on encode
        List<KomaWireCodec.ParticipantView> tooManyParticipants = new ArrayList<>();
        for (int i = 0; i < KomaWireCodec.MAX_PARTICIPANTS + 1; i++) {
            tooManyParticipants.add(
                    new KomaWireCodec.ParticipantView(
                            UUID.randomUUID(), "P" + i, 1.0f, "", i, false, ""));
        }
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        KomaWireCodec.encodeSnapshotS2C(
                                new KomaWireCodec.KomaSnapshot(
                                        true,
                                        "enc",
                                        "t",
                                        "DEMO",
                                        "SELECTING",
                                        false,
                                        10,
                                        20,
                                        50,
                                        1,
                                        UUID.randomUUID(),
                                        "",
                                        false,
                                        tooManyParticipants,
                                        List.of(),
                                        null,
                                        null)));

        // Tampered participantCount > 128 on wire decode
        int countOffset = findFirstParticipantCountOffset(validS2C);
        byte[] tamperedCount = validS2C.clone();
        ByteBuffer.wrap(tamperedCount).putInt(countOffset, KomaWireCodec.MAX_PARTICIPANTS + 1);
        assertThrows(
                IllegalArgumentException.class,
                () -> KomaWireCodec.decodeSnapshotS2C(tamperedCount));
    }

    @Test
    void stripSectionColorsAndDeterministicSeedWorkAsSpecified() {
        assertEquals("", KomaWireCodec.stripSectionColors(null));
        assertEquals("", KomaWireCodec.stripSectionColors(""));
        assertEquals("Hello World", KomaWireCodec.stripSectionColors("§aHello §b§lWorld§"));
        assertEquals("HexText", KomaWireCodec.stripSectionColors("§x§f§f§0§0§0§0HexText"));

        long seedA = KomaWireCodec.computeBattleSeed("enc-1", "entry-a", 1);
        long seedB = KomaWireCodec.computeBattleSeed("enc-1", "entry-a", 1);
        long seedC = KomaWireCodec.computeBattleSeed("enc-1", "entry-a", 2);
        long seedD = KomaWireCodec.computeBattleSeed("enc-2", "entry-a", 1);
        assertEquals(seedA, seedB);
        assertNotEquals(seedA, seedC);
        assertNotEquals(seedA, seedD);
    }

    @Test
    void writeStrClampsLongUtf8StringsWithoutCorruptingMultiByteChars() throws Exception {
        String big = "あ".repeat(25_000); // 75,000 UTF-8 bytes > 65535
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream dos = new DataOutputStream(baos)) {
            KomaWireCodec.writeStr(dos, big);
        }
        byte[] wire = baos.toByteArray();
        int byteLen = ((wire[0] & 0xFF) << 8) | (wire[1] & 0xFF);
        assertTrue(byteLen <= 65_535);
        assertEquals(0, byteLen % 3); // 3-byte Japanese chars never split mid-codepoint
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(wire))) {
            String readBack = KomaWireCodec.readStr(dis);
            assertTrue(readBack.startsWith("あああ"));
            assertEquals(byteLen / 3, readBack.length());
        }
    }

    private static int findFirstParticipantCountOffset(byte[] packet) {
        // Header(5) + open(1) + 4 strings + soloDraft(1) + 4 ints(16) + uuid(16) + str + viewerConfirmed(1)
        // For "enc", "t", "DEMO", "SELECTING", "":
        // 5 + 1 + (2+3) + (2+1) + (2+4) + (2+9) + 1 + 16 + 16 + (2+0) + 1 = 68
        return 68;
    }
}
