package dev.fugu.lounge.companion;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.lounge.companion.LoungeWireSnapshot.LauncherView;
import dev.fugu.lounge.companion.LoungeWireSnapshot.SeatView;
import dev.fugu.lounge.companion.LoungeWireSnapshot.StatRow;
import dev.fugu.lounge.companion.LoungeWireSnapshot.TableView;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LoungeWireCodecTest {

    @Test
    void verifiesChannelConstantsAndExactHeaderBytes() {
        assertEquals("fugu:lounge_s2c", LoungeWireCodec.S2C_CHANNEL);
        assertEquals("fugu:lounge_c2s", LoungeWireCodec.C2S_CHANNEL);
        assertEquals(0x464C4731, LoungeWireCodec.S2C_MAGIC);
        assertEquals(0x464C4131, LoungeWireCodec.C2S_MAGIC);
        assertEquals(1, LoungeWireCodec.PROTOCOL_VERSION);
        assertEquals(262_144, LoungeWireCodec.MAX_PACKET_BYTES);

        byte[] s2c = LoungeWireCodec.encodeSnapshotS2C(LoungeWireSnapshot.EMPTY);
        assertTrue(s2c.length >= 5);
        assertEquals((byte) 0x46, s2c[0]);
        assertEquals((byte) 0x4C, s2c[1]);
        assertEquals((byte) 0x47, s2c[2]);
        assertEquals((byte) 0x31, s2c[3]);
        assertEquals((byte) 0x01, s2c[4]);

        byte[] c2s = LoungeWireCodec.encodeActionC2S(LoungeWireAction.close("inst-1"));
        assertTrue(c2s.length >= 5);
        assertEquals((byte) 0x46, c2s[0]);
        assertEquals((byte) 0x4C, c2s[1]);
        assertEquals((byte) 0x41, c2s[2]);
        assertEquals((byte) 0x31, c2s[3]);
        assertEquals((byte) 0x01, c2s[4]);
    }

    @Test
    void matchesExactByteLayoutForEmptySnapshotAndPlayCardsAction() throws IOException {
        byte[] actualS2c = LoungeWireCodec.encodeSnapshotS2C(LoungeWireSnapshot.EMPTY);

        ByteArrayOutputStream expectedS2c = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(expectedS2c);
        dos.write(new byte[] {0x46, 0x4C, 0x47, 0x31, 0x01});
        dos.writeBoolean(false);
        writeUtf8(dos, "");
        writeUtf8(dos, "");
        writeUtf8(dos, "");
        writeUtf8(dos, "");
        writeUtf8(dos, "GREEN");
        dos.writeBoolean(true);
        dos.writeBoolean(false);
        dos.writeLong(0L);
        dos.writeLong(0L);
        writeUtf8(dos, "PLAY");
        writeUtf8(dos, "");
        dos.writeInt(0);
        writeUtf8(dos, "");
        dos.writeBoolean(false); // hasLauncher
        dos.writeBoolean(false); // hasTable
        dos.flush();
        assertArrayEquals(expectedS2c.toByteArray(), actualS2c);
        assertEquals(LoungeWireSnapshot.EMPTY, LoungeWireCodec.decodeSnapshotS2C(actualS2c));

        LoungeWireAction play = LoungeWireAction.playCards("table-7", List.of(1, 3, 5));
        byte[] actualC2s = LoungeWireCodec.encodeActionC2S(play);

        ByteArrayOutputStream expectedC2s = new ByteArrayOutputStream();
        DataOutputStream ados = new DataOutputStream(expectedC2s);
        ados.write(new byte[] {0x46, 0x4C, 0x41, 0x31, 0x01});
        writeUtf8(ados, "table-7");
        writeUtf8(ados, "PLAY_CARDS");
        writeUtf8(ados, "");
        ados.writeInt(0);
        ados.writeInt(0);
        ados.writeLong(0L);
        ados.writeInt(3);
        ados.writeInt(1);
        ados.writeInt(3);
        ados.writeInt(5);
        ados.flush();
        assertArrayEquals(expectedC2s.toByteArray(), actualC2s);
        assertEquals(play, LoungeWireCodec.decodeActionC2S(actualC2s));
    }

    @Test
    void roundTripsLauncherSnapshotsForBilliardsAndDarts() {
        for (String game : List.of("BILLIARDS", "DARTS")) {
            LauncherView lv =
                    new LauncherView(
                            game,
                            4,
                            true,
                            2,
                            "NORMAL",
                            true,
                            false,
                            true,
                            100L,
                            2_000L,
                            "WAITING",
                            "ホスト待機中 (2/4)",
                            true,
                            true,
                            List.of("Taro", "Bot-Kanta"),
                            List.of(
                                    new StatRow("通算勝利", "18"),
                                    new StatRow("連勝記録", "5"),
                                    new StatRow("獲得コイン", "¥12,500")));
            LoungeWireSnapshot snap =
                    new LoungeWireSnapshot(
                            true,
                            "LAUNCHER",
                            "lounge-bill-01",
                            game,
                            game.equals("BILLIARDS") ? "ビリヤード台" : "ダーツボード",
                            "GREEN",
                            true,
                            true,
                            50_000L,
                            500L,
                            "PLAY",
                            "準備完了！",
                            3,
                            "LOBBY_UPDATE",
                            lv,
                            null);

            byte[] wire = LoungeWireCodec.encodeSnapshotS2C(snap);
            assertEquals((byte) 0x46, wire[0]);
            assertEquals((byte) 0x4C, wire[1]);
            assertEquals((byte) 0x47, wire[2]);
            assertEquals((byte) 0x31, wire[3]);
            assertEquals((byte) 0x01, wire[4]);

            LoungeWireSnapshot decoded = LoungeWireCodec.decodeSnapshotS2C(wire);
            assertEquals(snap, decoded);
            assertTrue(decoded.hasLauncher());
            assertFalse(decoded.hasTable());
        }
    }

    @Test
    void roundTripsUnoDaifugoSevensSpeedOldMaidAndCombinedSnapshots() {
        TableView uno =
                new TableView(
                        "UNO",
                        "PLAYING",
                        4,
                        1,
                        0,
                        0,
                        18,
                        "RED",
                        2,
                        false,
                        false,
                        "",
                        42,
                        List.of("U:RD2"),
                        List.of(),
                        List.of("U:R7", "U:BSK", "U:WW4", "U:G0"),
                        List.of(0, 2),
                        false,
                        true,
                        true,
                        1,
                        false,
                        -1,
                        0,
                        0L,
                        0L,
                        0L,
                        0L,
                        0,
                        "",
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        List.of(
                                seat(0, "You", false, true, 4, false, "ドロー2重ね", List.of()),
                                seat(1, "Bot-A", true, false, 1, true, "U:R9", List.of()),
                                seat(2, "Bot-B", true, false, 6, false, "パス", List.of())),
                        List.of("You が U:RD2 を出した", "Bot-A の残り1枚!"),
                        "");
        LoungeWireSnapshot unoSnap =
                new LoungeWireSnapshot(
                        true, "TABLE", "card-01", "CARD_TABLE", "カードテーブル (UNO)", "NAVY",
                        true, true, 25_000L, 100L, "PLAY", "UNO! 宣言チャンス", 7, "UNO_CALL", null, uno);
        assertEquals(unoSnap, LoungeWireCodec.decodeSnapshotS2C(LoungeWireCodec.encodeSnapshotS2C(unoSnap)));

        TableView daifugo =
                new TableView(
                        "DAIFUGO",
                        "PLAYING",
                        2,
                        1,
                        1,
                        0,
                        12,
                        "",
                        0,
                        true,
                        true,
                        "SH",
                        0,
                        List.of("S8", "H8"),
                        List.of(),
                        List.of("S3", "JR", "JB", "DA", "C2"),
                        List.of(1, 2),
                        true,
                        false,
                        false,
                        -1,
                        false,
                        -1,
                        0,
                        0L,
                        0L,
                        0L,
                        0L,
                        0,
                        "",
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        List.of(
                                new SeatView(
                                        0, "You", false, true, 5, 0L, 0L, false, false, false, 0, "大富豪", 0,
                                        false, false, "8切り", List.of()),
                                new SeatView(
                                        1, "Momo", false, false, 3, 0L, 0L, false, false, true, 1, "平民", 1,
                                        false, false, "上がり", List.of())),
                        List.of("革命発動！"),
                        "");
        LoungeWireSnapshot dfSnap =
                new LoungeWireSnapshot(
                        true, "TABLE", "df-1", "CARD_TABLE", "大富豪", "WINE", false, false,
                        10_000L, 500L, "PLAY", "革命！", 10, "REVOLUTION", null, daifugo);
        assertEquals(dfSnap, LoungeWireCodec.decodeSnapshotS2C(LoungeWireCodec.encodeSnapshotS2C(dfSnap)));

        List<String> board52 = new ArrayList<>(52);
        String[] suits = {"S", "H", "D", "C"};
        String[] ranks = {"A", "2", "3", "4", "5", "6", "7", "8", "9", "T", "J", "Q", "K"};
        for (String s : suits) {
            for (String r : ranks) {
                board52.add(s + r);
            }
        }
        TableView sevens =
                new TableView(
                        "SEVENS", "PLAYING", 1, 1, 0, 0, 20, "", 0, false, false, "", 0,
                        List.of(), board52, List.of("S6", "H8"), List.of(0, 1), true, false,
                        false, -1, false, -1, 0, 0L, 0L, 0L, 0L, 0, "", false, false, false,
                        false, false, false, List.of(seat(0, "You", false, true, 2, false, "S7", List.of())),
                        List.of("S7 設置"), "");
        LoungeWireSnapshot sevensSnap =
                new LoungeWireSnapshot(
                        true, "TABLE", "sev-1", "CARD_TABLE", "7並べ", "GREEN", true, true,
                        5_000L, 0L, "PLAY", "", 1, "PLAY_CARD", null, sevens);
        LoungeWireSnapshot decodedSevens =
                LoungeWireCodec.decodeSnapshotS2C(LoungeWireCodec.encodeSnapshotS2C(sevensSnap));
        assertEquals(sevensSnap, decodedSevens);
        assertEquals(52, decodedSevens.table().sevensBoard().size());

        TableView speed =
                new TableView(
                        "SPEED", "PLAYING", 1, 1, 0, 0, 0, "", 0, false, false, "", 14,
                        List.of("S7", "HK"), List.of(), List.of("S8", "H6", "DQ", "C2"),
                        List.of(0, 2), false, false, false, -1, true, -1, 0, 0L, 0L, 0L, 0L,
                        0, "", false, false, false, false, false, false,
                        List.of(
                                seat(0, "You", false, true, 4, false, "せーの！", List.of()),
                                seat(1, "Bot-Hard", true, false, 3, false, "S9", List.of())),
                        List.of("せーの！"), "");
        LauncherView lv =
                new LauncherView(
                        "SPEED", 2, true, 1, "HARD", false, false, false, 0L, 0L,
                        "PLAYING", "対戦中", true, true, List.of("You", "Bot-Hard"), List.of());
        LoungeWireSnapshot combinedSnap =
                new LoungeWireSnapshot(
                        true, "TABLE", "spd-1", "CARD_TABLE", "スピード", "NAVY", true, true,
                        1_000L, 0L, "PLAY", "せーの！", 2, "SPEED_PLAY", lv, speed);
        LoungeWireSnapshot decodedCombined =
                LoungeWireCodec.decodeSnapshotS2C(LoungeWireCodec.encodeSnapshotS2C(combinedSnap));
        assertEquals(combinedSnap, decodedCombined);
        assertTrue(decodedCombined.hasLauncher());
        assertTrue(decodedCombined.hasTable());

        TableView oldMaid =
                new TableView(
                        "OLD_MAID", "PLAYING", 1, 1, 0, 0, 15, "", 0, false, false, "", 0,
                        List.of(), List.of(), List.of("S5", "JR", "HK"), List.of(), false, false,
                        false, -1, false, 1, 4, 0L, 0L, 0L, 0L, 0, "", false, false, false,
                        false, false, false,
                        List.of(
                                seat(0, "You", false, true, 3, false, "ペア捨て", List.of()),
                                new SeatView(1, "Riku", false, false, 4, 0L, 0L, false, false, false,
                                        0, "", 0, false, true, "切断中", List.of())),
                        List.of("Riku から1枚引く"), "");
        LoungeWireSnapshot oldMaidSnap =
                new LoungeWireSnapshot(
                        true, "TABLE", "om-1", "CARD_TABLE", "ババ抜き", "GREEN", true, false,
                        2_000L, 50L, "PLAY", "引いてください", 4, "TURN", null, oldMaid);
        assertEquals(oldMaidSnap, LoungeWireCodec.decodeSnapshotS2C(LoungeWireCodec.encodeSnapshotS2C(oldMaidSnap)));
    }

    @Test
    void roundTripsPokerShowdownSnapshotWithRevealedCards() {
        TableView poker =
                new TableView(
                        "POKER",
                        "SHOWDOWN",
                        5,
                        1,
                        0,
                        0,
                        0,
                        "",
                        0,
                        false,
                        false,
                        "",
                        0,
                        List.of("SA", "SK", "SQ", "DJ", "HT"),
                        List.of(),
                        List.of("ST", "SJ"),
                        List.of(),
                        false,
                        false,
                        false,
                        -1,
                        false,
                        -1,
                        0,
                        12_400L,
                        1_000L,
                        2_000L,
                        0L,
                        1,
                        "ロイヤルフラッシュ",
                        true,
                        false,
                        true,
                        true,
                        true,
                        true,
                        List.of(
                                new SeatView(
                                        0, "You", false, true, 2, 18_500L, 1_000L, false, false,
                                        true, 1, "フルハウス", 0, false, false, "レイズ ¥1,000",
                                        List.of("ST", "SJ")),
                                new SeatView(
                                        1, "Kanta", false, false, 2, 0L, 1_000L, false, true,
                                        false, 0, "ツーペア", 0, false, false, "オールイン",
                                        List.of("HA", "CK"))),
                        List.of("You が ロイヤルフラッシュ で勝利！ (+¥12,400)"),
                        "勝者: You (ロイヤルフラッシュ)");
        LoungeWireSnapshot snap =
                new LoungeWireSnapshot(
                        true,
                        "TABLE",
                        "poker-01",
                        "POKER_TABLE",
                        "ラグジュアリーポーカー卓",
                        "WINE",
                        true,
                        true,
                        95_000L,
                        5_000L,
                        "PLAY",
                        "You WIN! +¥12,400",
                        15,
                        "WIN",
                        null,
                        poker);
        LoungeWireSnapshot decoded =
                LoungeWireCodec.decodeSnapshotS2C(LoungeWireCodec.encodeSnapshotS2C(snap));
        assertEquals(snap, decoded);
        assertEquals(List.of("HA", "CK"), decoded.table().seats().get(1).revealedCards());
        assertEquals("ロイヤルフラッシュ", decoded.table().viewerHandRankJp());
    }

    @Test
    void roundTripsAllActionFactoriesAndValidatesConstraints() {
        String id = "inst-01";
        List<LoungeWireAction> actions =
                List.of(
                        LoungeWireAction.openTab(id, "CUSTOM"),
                        LoungeWireAction.selectGame(id, "POKER"),
                        LoungeWireAction.setStake(id, 1_000L),
                        LoungeWireAction.setMaxPlayers(id, 6),
                        LoungeWireAction.toggleBots(id),
                        LoungeWireAction.toggleBots(id, true, 3),
                        LoungeWireAction.setBotDiff(id, "HARD"),
                        LoungeWireAction.toggleRule(id, 1),
                        LoungeWireAction.setPokerBlinds(id, 50L, 2_000L),
                        LoungeWireAction.startOrOpen(id),
                        LoungeWireAction.joinLobby(id),
                        LoungeWireAction.startLobbyNow(id),
                        LoungeWireAction.leaveMatch(id),
                        LoungeWireAction.forfeit(id),
                        LoungeWireAction.rerack(id),
                        LoungeWireAction.setTheme(id, "WINE"),
                        LoungeWireAction.toggleLamp(id),
                        LoungeWireAction.pickupFurniture(id),
                        LoungeWireAction.openClassic(id),
                        LoungeWireAction.close(id),
                        LoungeWireAction.playCards(id, List.of(0, 2, 3)),
                        LoungeWireAction.drawCard(id),
                        LoungeWireAction.passTurn(id),
                        LoungeWireAction.callUno(id),
                        LoungeWireAction.catchUno(id, 2),
                        LoungeWireAction.pickUnoColor(id, "BLUE"),
                        LoungeWireAction.pickSwapSeat(id, 1),
                        LoungeWireAction.pickOldMaidCard(id, 4),
                        LoungeWireAction.shuffleHand(id),
                        LoungeWireAction.speedPlay(id, 1, 0),
                        LoungeWireAction.speedFlip(id),
                        LoungeWireAction.pokerFold(id),
                        LoungeWireAction.pokerCheck(id),
                        LoungeWireAction.pokerCall(id),
                        LoungeWireAction.pokerRaise(id, 400L),
                        LoungeWireAction.pokerAllIn(id),
                        LoungeWireAction.pokerNextHand(id),
                        LoungeWireAction.pokerLeave(id));

        for (LoungeWireAction act : actions) {
            assertTrue(act.isValid(), () -> "Expected valid action: " + act);
            byte[] wire = LoungeWireCodec.encodeActionC2S(act);
            assertEquals((byte) 0x46, wire[0]);
            assertEquals((byte) 0x4C, wire[1]);
            assertEquals((byte) 0x41, wire[2]);
            assertEquals((byte) 0x31, wire[3]);
            assertEquals((byte) 0x01, wire[4]);
            assertEquals(act, LoungeWireCodec.decodeActionC2S(wire));
        }

        assertFalse(LoungeWireAction.selectGame(id, "").isValid());
        assertFalse(LoungeWireAction.setMaxPlayers(id, 1).isValid());
        assertFalse(LoungeWireAction.setMaxPlayers(id, 7).isValid());
        assertFalse(LoungeWireAction.toggleBots(id, true, 6).isValid());
        assertFalse(LoungeWireAction.toggleRule(id, 4).isValid());
        assertFalse(LoungeWireAction.setStake(id, -1L).isValid());
        assertFalse(LoungeWireAction.setPokerBlinds(id, -1L, 100L).isValid());
        assertFalse(LoungeWireAction.playCards(id, List.of()).isValid());
        assertFalse(LoungeWireAction.playCards(id, List.of(-1)).isValid());
        assertFalse(LoungeWireAction.playCards(id, List.of(64)).isValid());
        assertFalse(LoungeWireAction.catchUno(id, -1).isValid());
        assertFalse(LoungeWireAction.pickSwapSeat(id, -1).isValid());
        assertFalse(LoungeWireAction.pickOldMaidCard(id, -1).isValid());
        assertFalse(LoungeWireAction.speedPlay(id, 0, 2).isValid());
        assertFalse(LoungeWireAction.pokerRaise(id, 0L).isValid());
        assertFalse(new LoungeWireAction(id, "DROP_TABLE", "", 0, 0, 0L, List.of()).isValid());
        assertFalse(new LoungeWireAction("x".repeat(129), "CLOSE", "", 0, 0, 0L, List.of()).isValid());
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.encodeActionC2S(null));
        assertThrows(
                IllegalArgumentException.class,
                () -> LoungeWireCodec.encodeActionC2S(LoungeWireAction.pokerRaise(id, -10L)));
    }

    @Test
    void rejectsCorruptMagicVersionOversizedTruncatedNegativeLengthsAndTrailingGarbage() throws IOException {
        byte[] validS2c = LoungeWireCodec.encodeSnapshotS2C(LoungeWireSnapshot.EMPTY);
        byte[] validC2s = LoungeWireCodec.encodeActionC2S(LoungeWireAction.close("id-1"));

        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.encodeSnapshotS2C(null));
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeSnapshotS2C(null));
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeSnapshotS2C(new byte[4]));
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeActionC2S(null));
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeActionC2S(new byte[4]));

        // Bad magic & cross-channel magic
        byte[] badMagic = validS2c.clone();
        badMagic[0] = 'X';
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeSnapshotS2C(badMagic));
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeActionC2S(validS2c));
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeSnapshotS2C(validC2s));

        // Bad version
        byte[] badVerS2c = validS2c.clone();
        badVerS2c[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeSnapshotS2C(badVerS2c));
        byte[] badVerC2s = validC2s.clone();
        badVerC2s[4] = 9;
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeActionC2S(badVerC2s));

        // Oversized decode
        byte[] oversizedS2c = new byte[LoungeWireCodec.MAX_PACKET_BYTES + 1];
        ByteBuffer.wrap(oversizedS2c).putInt(LoungeWireCodec.S2C_MAGIC).put((byte) 1);
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeSnapshotS2C(oversizedS2c));

        byte[] oversizedC2s = new byte[LoungeWireCodec.MAX_PACKET_BYTES + 1];
        ByteBuffer.wrap(oversizedC2s).putInt(LoungeWireCodec.C2S_MAGIC).put((byte) 1);
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeActionC2S(oversizedC2s));

        // Truncated
        byte[] truncatedS2c = new byte[validS2c.length - 3];
        System.arraycopy(validS2c, 0, truncatedS2c, 0, truncatedS2c.length);
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeSnapshotS2C(truncatedS2c));

        byte[] truncatedC2s = new byte[validC2s.length - 3];
        System.arraycopy(validC2s, 0, truncatedC2s, 0, truncatedC2s.length);
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeActionC2S(truncatedC2s));

        // Trailing garbage
        byte[] trailingS2c = new byte[validS2c.length + 1];
        System.arraycopy(validS2c, 0, trailingS2c, 0, validS2c.length);
        trailingS2c[trailingS2c.length - 1] = 0x55;
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeSnapshotS2C(trailingS2c));

        byte[] trailingC2s = new byte[validC2s.length + 2];
        System.arraycopy(validC2s, 0, trailingC2s, 0, validC2s.length);
        trailingC2s[trailingC2s.length - 1] = 0x7F;
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeActionC2S(trailingC2s));

        // Negative & oversized intList length in C2S
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeActionC2S(rawC2sWithIntListCount(-5)));
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeActionC2S(rawC2sWithIntListCount(17)));

        // Invalid action encoded on wire (unknown actionType)
        ByteArrayOutputStream invalidAct = new ByteArrayOutputStream();
        DataOutputStream idos = new DataOutputStream(invalidAct);
        idos.writeInt(LoungeWireCodec.C2S_MAGIC);
        idos.writeByte(LoungeWireCodec.PROTOCOL_VERSION);
        LoungeWireCodec.writeStr(idos, "id");
        LoungeWireCodec.writeStr(idos, "DROP_TABLE");
        LoungeWireCodec.writeStr(idos, "");
        idos.writeInt(0);
        idos.writeInt(0);
        idos.writeLong(0L);
        idos.writeInt(0);
        idos.flush();
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeActionC2S(invalidAct.toByteArray()));

        // Invalid UTF-8 bytes in string payload
        ByteArrayOutputStream badUtf8 = new ByteArrayOutputStream();
        DataOutputStream udos = new DataOutputStream(badUtf8);
        udos.writeInt(LoungeWireCodec.C2S_MAGIC);
        udos.writeByte(LoungeWireCodec.PROTOCOL_VERSION);
        udos.writeShort(2);
        udos.write(new byte[] {(byte) 0xFF, (byte) 0xFE});
        udos.flush();
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeActionC2S(badUtf8.toByteArray()));

        // String length exceeding MAX_STR_BYTES (8192)
        ByteArrayOutputStream hugeStr = new ByteArrayOutputStream();
        DataOutputStream hdos = new DataOutputStream(hugeStr);
        hdos.writeInt(LoungeWireCodec.C2S_MAGIC);
        hdos.writeByte(LoungeWireCodec.PROTOCOL_VERSION);
        hdos.writeShort(LoungeWireCodec.MAX_STR_BYTES + 1);
        hdos.write(new byte[LoungeWireCodec.MAX_STR_BYTES + 1]);
        hdos.flush();
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeActionC2S(hugeStr.toByteArray()));

        // String length claiming more bytes than remain
        ByteArrayOutputStream claimTooLong = new ByteArrayOutputStream();
        DataOutputStream cdos = new DataOutputStream(claimTooLong);
        cdos.writeInt(LoungeWireCodec.C2S_MAGIC);
        cdos.writeByte(LoungeWireCodec.PROTOCOL_VERSION);
        cdos.writeShort(50);
        cdos.write(new byte[10]);
        cdos.flush();
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.decodeActionC2S(claimTooLong.toByteArray()));
    }

    @Test
    void enforcesMaxPacketBytesOnEncodeAndSafelyTruncatesMultiByteUtf8Strings() {
        // Multi-byte UTF-8 string truncation at MAX_STR_BYTES must remain valid UTF-8
        String longJp = "あ".repeat(4000); // 12,000 UTF-8 bytes -> truncated safely <= 8192 bytes
        LoungeWireSnapshot longTitleSnap =
                new LoungeWireSnapshot(
                        true, "LAUNCHER", "id-utf8", "CARD_TABLE", longJp, "GREEN",
                        true, false, 0L, 0L, "PLAY", "", 0, "", null, null);
        byte[] wire = LoungeWireCodec.encodeSnapshotS2C(longTitleSnap);
        LoungeWireSnapshot decoded = LoungeWireCodec.decodeSnapshotS2C(wire);
        assertTrue(decoded.title().getBytes(StandardCharsets.UTF_8).length <= LoungeWireCodec.MAX_STR_BYTES);
        assertTrue(decoded.title().length() > 2700);

        // Oversized S2C snapshot exceeding MAX_PACKET_BYTES (262_144)
        String bigCard = "X".repeat(8192);
        List<String> hugeHand = new ArrayList<>(40);
        for (int i = 0; i < 40; i++) {
            hugeHand.add(bigCard);
        }
        TableView hugeTable =
                new TableView(
                        "UNO", "PLAYING", 1, 1, 0, 0, 10, "RED", 0, false, false, "", 0,
                        List.of(), List.of(), hugeHand, List.of(), false, false, false, -1,
                        false, -1, 0, 0L, 0L, 0L, 0L, 0, "", false, false, false, false,
                        false, false, List.of(), List.of(), "");
        LoungeWireSnapshot oversizedSnap =
                new LoungeWireSnapshot(
                        true, "TABLE", "id-big", "CARD_TABLE", "title", "GREEN",
                        true, true, 0L, 0L, "PLAY", "", 0, "", null, hugeTable);
        assertThrows(IllegalArgumentException.class, () -> LoungeWireCodec.encodeSnapshotS2C(oversizedSnap));
    }

    private static byte[] rawC2sWithIntListCount(int count) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);
        dos.writeInt(LoungeWireCodec.C2S_MAGIC);
        dos.writeByte(LoungeWireCodec.PROTOCOL_VERSION);
        LoungeWireCodec.writeStr(dos, "id");
        LoungeWireCodec.writeStr(dos, "CLOSE");
        LoungeWireCodec.writeStr(dos, "");
        dos.writeInt(0);
        dos.writeInt(0);
        dos.writeLong(0L);
        dos.writeInt(count);
        dos.flush();
        return baos.toByteArray();
    }

    private static void writeUtf8(DataOutputStream dos, String s) throws IOException {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        dos.writeShort(bytes.length);
        dos.write(bytes);
    }

    private static SeatView seat(
            int idx,
            String name,
            boolean bot,
            boolean viewer,
            int cardCount,
            boolean saidUno,
            String lastAction,
            List<String> revealed) {
        return new SeatView(
                idx, name, bot, viewer, cardCount, 0L, 0L, false, false, false, 0, "", 0,
                saidUno, false, lastAction, revealed);
    }
}
