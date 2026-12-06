package dev.fugu.companion.client.koma;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.companion.client.koma.KomaSnapshot.BattleView;
import dev.fugu.companion.client.koma.KomaSnapshot.EntryView;
import dev.fugu.companion.client.koma.KomaSnapshot.OutcomeRow;
import dev.fugu.companion.client.koma.KomaSnapshot.ParticipantView;
import dev.fugu.companion.client.koma.KomaSnapshot.ResultView;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class KomaProtocolCodecTest {

    @Test
    void s2cRoundTripAllPhasesAndTwelveParticipants() {
        List<ParticipantView> participants = new ArrayList<>();
        List<UUID> contenders = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            UUID id = new UUID(100L + i, 200L + i);
            contenders.add(id);
            participants.add(
                    new ParticipantView(
                            id,
                            "Player" + i,
                            i == 0 ? 1.25f : 1.0f,
                            i == 0 ? "MVP 1.25x" : "",
                            i % 8,
                            i % 2 == 0,
                            i < 6 ? "entry-0" : "entry-1"));
        }
        UUID viewerId = participants.get(0).playerId();
        List<EntryView> entries = List.of(
                new EntryView(
                        "entry-0",
                        "GRAND",
                        "虹色ニッキルムの大剣",
                        "minecraft:netherite_sword",
                        true,
                        500,
                        2,
                        "MYTHIC",
                        2,
                        3,
                        List.of("攻撃力 +42", "MVPボーナス対象"),
                        null,
                        "ignoredName"),
                new EntryView(
                        "entry-1",
                        "MEDIUM",
                        "狩人の証パック",
                        "minecraft:emerald",
                        false,
                        150,
                        4,
                        "",
                        0,
                        0,
                        List.of(),
                        viewerId,
                        "Player0"));

        BattleView battle = new BattleView(
                987654321L,
                "entry-0",
                1,
                3,
                4200,
                1150,
                contenders,
                contenders);
        ResultView result = new ResultView(
                "決戦終了！",
                true,
                50,
                1,
                List.of(
                        new OutcomeRow("entry-0", "虹色ニッキルムの大剣", "GRAND", "minecraft:netherite_sword", viewerId, "Player0"),
                        new OutcomeRow("entry-1", "狩人の証パック", "MEDIUM", "minecraft:emerald", participants.get(1).playerId(), "Player1")));

        for (String phase : List.of("SELECTING", "RESELECTING", "ANIMATING_BATTLE", "RESULT")) {
            KomaSnapshot orig = new KomaSnapshot(
                    true,
                    "enc-42",
                    "ニッキルム コマバトル",
                    "HUNT",
                    phase,
                    false,
                    14,
                    20,
                    50,
                    1,
                    viewerId,
                    "entry-0",
                    true,
                    participants,
                    entries,
                    "ANIMATING_BATTLE".equals(phase) ? battle : null,
                    "RESULT".equals(phase) ? result : null);

            byte[] wire = KomaProtocolCodec.encodeSnapshotS2C(orig);
            assertEquals('F', (char) wire[0]);
            assertEquals('K', (char) wire[1]);
            assertEquals('M', (char) wire[2]);
            assertEquals('1', (char) wire[3]);
            assertEquals(1, wire[4]);

            KomaSnapshot decoded = KomaProtocolCodec.decodeSnapshotS2C(wire);
            assertEquals(orig, decoded);
            assertEquals("", decoded.entries().get(0).confirmedWinnerName());
            assertEquals(viewerId, decoded.entries().get(1).confirmedWinnerId());
        }
    }

    @Test
    void c2sRoundTripAllFourVerbsAndValidation() {
        List<KomaAction> actions = List.of(
                KomaAction.select("enc-1", "entry-7"),
                KomaAction.cancel("enc-1"),
                KomaAction.classic("enc-1"),
                KomaAction.close("enc-1"));
        for (KomaAction action : actions) {
            assertTrue(action.isValid());
            byte[] wire = KomaProtocolCodec.encodeActionC2S(action);
            assertEquals('F', (char) wire[0]);
            assertEquals('K', (char) wire[1]);
            assertEquals('A', (char) wire[2]);
            assertEquals('1', (char) wire[3]);
            assertEquals(1, wire[4]);
            assertEquals(action, KomaProtocolCodec.decodeActionC2S(wire));
        }

        assertFalse(KomaAction.select("enc-1", "  ").isValid());
        assertFalse(new KomaAction("enc-1", "UNKNOWN", "").isValid());
        assertFalse(new KomaAction("enc-1", "CLOSE", "extra").isValid());
        assertThrows(IllegalArgumentException.class, () -> KomaProtocolCodec.encodeActionC2S(KomaAction.select("enc", "")));
    }

    @Test
    void rejectsInvalidMagicVersionOversizeAndCorruptPayloads() {
        assertThrows(IllegalArgumentException.class, () -> KomaProtocolCodec.decodeSnapshotS2C(null));
        assertThrows(IllegalArgumentException.class, () -> KomaProtocolCodec.decodeSnapshotS2C(new byte[] {1, 2, 3}));
        assertThrows(IllegalArgumentException.class, () -> KomaProtocolCodec.decodeSnapshotS2C(new byte[] {'B', 'A', 'D', '1', 1}));
        assertThrows(IllegalArgumentException.class, () -> KomaProtocolCodec.decodeSnapshotS2C(new byte[] {'F', 'K', 'M', '1', 2, 0}));
        assertThrows(IllegalArgumentException.class, () -> KomaProtocolCodec.decodeActionC2S(new byte[] {'F', 'K', 'M', '1', 1, 0}));
        assertThrows(IllegalArgumentException.class, () -> KomaProtocolCodec.decodeActionC2S(new byte[] {'F', 'K', 'A', '1', 9, 0}));

        byte[] oversize = new byte[KomaProtocolCodec.MAX_PACKET_BYTES + 1];
        assertThrows(IllegalArgumentException.class, () -> KomaProtocolCodec.decodeSnapshotS2C(oversize));

        // Corrupt string length claiming 9999 bytes on a tiny packet
        byte[] corruptStr = ByteBuffer.allocate(16)
                .putInt(KomaProtocolCodec.S2C_MAGIC)
                .put((byte) 1)
                .put((byte) 1)
                .putShort((short) 9999)
                .array();
        assertThrows(IllegalArgumentException.class, () -> KomaProtocolCodec.decodeSnapshotS2C(corruptStr));
    }
}
