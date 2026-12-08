package dev.fugu.companion.client.lounge;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.companion.client.lounge.LoungeSnapshot.LauncherView;
import dev.fugu.companion.client.lounge.LoungeSnapshot.SeatView;
import dev.fugu.companion.client.lounge.LoungeSnapshot.StatRow;
import dev.fugu.companion.client.lounge.LoungeSnapshot.TableView;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LoungeProtocolCodecTest {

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
            LoungeSnapshot snap =
                    new LoungeSnapshot(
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

            byte[] wire = LoungeProtocolCodec.encodeSnapshotS2C(snap);
            assertEquals('F', (char) wire[0]);
            assertEquals('L', (char) wire[1]);
            assertEquals('G', (char) wire[2]);
            assertEquals('1', (char) wire[3]);
            assertEquals(1, Byte.toUnsignedInt(wire[4]));

            LoungeSnapshot decoded = LoungeProtocolCodec.decodeSnapshotS2C(wire);
            assertEquals(snap, decoded);
            assertTrue(decoded.hasLauncher());
            assertFalse(decoded.hasTable());
        }
    }

    @Test
    void roundTripsUnoTableSnapshot() {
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
        LoungeSnapshot snap =
                new LoungeSnapshot(
                        true,
                        "TABLE",
                        "card-01",
                        "CARD_TABLE",
                        "カードテーブル (UNO)",
                        "NAVY",
                        true,
                        true,
                        25_000L,
                        100L,
                        "PLAY",
                        "UNO! 宣言チャンス",
                        7,
                        "UNO_CALL",
                        null,
                        uno);
        assertEquals(snap, LoungeProtocolCodec.decodeSnapshotS2C(LoungeProtocolCodec.encodeSnapshotS2C(snap)));
    }

    @Test
    void roundTripsDaifugoSevensAndSpeedSnapshots() {
        // Daifugo with revolution + shibari + rank badges + jokers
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
        LoungeSnapshot dfSnap =
                new LoungeSnapshot(
                        true, "TABLE", "df-1", "CARD_TABLE", "大富豪", "WINE", false, false,
                        10_000L, 500L, "PLAY", "革命！", 10, "REVOLUTION", null, daifugo);
        assertEquals(dfSnap, LoungeProtocolCodec.decodeSnapshotS2C(LoungeProtocolCodec.encodeSnapshotS2C(dfSnap)));

        // Sevens with full 52-card board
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
        LoungeSnapshot sevensSnap =
                new LoungeSnapshot(
                        true, "TABLE", "sev-1", "CARD_TABLE", "7並べ", "GREEN", true, true,
                        5_000L, 0L, "PLAY", "", 1, "PLAY_CARD", null, sevens);
        LoungeSnapshot decodedSevens =
                LoungeProtocolCodec.decodeSnapshotS2C(LoungeProtocolCodec.encodeSnapshotS2C(sevensSnap));
        assertEquals(sevensSnap, decodedSevens);
        assertEquals(52, decodedSevens.table().sevensBoard().size());

        // Speed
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
        LoungeSnapshot speedSnap =
                new LoungeSnapshot(
                        true, "TABLE", "spd-1", "CARD_TABLE", "スピード", "NAVY", true, true,
                        1_000L, 0L, "PLAY", "せーの！", 2, "SPEED_PLAY", null, speed);
        assertEquals(speedSnap, LoungeProtocolCodec.decodeSnapshotS2C(LoungeProtocolCodec.encodeSnapshotS2C(speedSnap)));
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
        LoungeSnapshot snap =
                new LoungeSnapshot(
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
        LoungeSnapshot decoded =
                LoungeProtocolCodec.decodeSnapshotS2C(LoungeProtocolCodec.encodeSnapshotS2C(snap));
        assertEquals(snap, decoded);
        assertEquals(List.of("HA", "CK"), decoded.table().seats().get(1).revealedCards());
        assertEquals("ロイヤルフラッシュ", decoded.table().viewerHandRankJp());
    }

    @Test
    void roundTripsAllActionFactoriesAndValidatesConstraints() {
        String id = "inst-01";
        List<LoungeAction> actions =
                List.of(
                        LoungeAction.openTab(id, "CUSTOM"),
                        LoungeAction.selectGame(id, "POKER"),
                        LoungeAction.setStake(id, 1_000L),
                        LoungeAction.setMaxPlayers(id, 6),
                        LoungeAction.toggleBots(id),
                        LoungeAction.toggleBots(id, true, 3),
                        LoungeAction.setBotDiff(id, "HARD"),
                        LoungeAction.toggleRule(id, 1),
                        LoungeAction.setPokerBlinds(id, 50L, 2_000L),
                        LoungeAction.startOrOpen(id),
                        LoungeAction.joinLobby(id),
                        LoungeAction.startLobbyNow(id),
                        LoungeAction.leaveMatch(id),
                        LoungeAction.forfeit(id),
                        LoungeAction.rerack(id),
                        LoungeAction.setTheme(id, "WINE"),
                        LoungeAction.toggleLamp(id),
                        LoungeAction.pickupFurniture(id),
                        LoungeAction.openClassic(id),
                        LoungeAction.close(id),
                        LoungeAction.playCards(id, List.of(0, 2, 3)),
                        LoungeAction.drawCard(id),
                        LoungeAction.passTurn(id),
                        LoungeAction.callUno(id),
                        LoungeAction.catchUno(id, 2),
                        LoungeAction.pickUnoColor(id, "BLUE"),
                        LoungeAction.pickSwapSeat(id, 1),
                        LoungeAction.pickOldMaidCard(id, 4),
                        LoungeAction.shuffleHand(id),
                        LoungeAction.speedPlay(id, 1, 0),
                        LoungeAction.speedFlip(id),
                        LoungeAction.pokerFold(id),
                        LoungeAction.pokerCheck(id),
                        LoungeAction.pokerCall(id),
                        LoungeAction.pokerRaise(id, 400L),
                        LoungeAction.pokerAllIn(id),
                        LoungeAction.pokerNextHand(id),
                        LoungeAction.pokerLeave(id));

        for (LoungeAction act : actions) {
            assertTrue(act.isValid(), () -> "Expected valid action: " + act);
            byte[] wire = LoungeProtocolCodec.encodeActionC2S(act);
            assertEquals('F', (char) wire[0]);
            assertEquals('L', (char) wire[1]);
            assertEquals('A', (char) wire[2]);
            assertEquals('1', (char) wire[3]);
            assertEquals(1, Byte.toUnsignedInt(wire[4]));
            assertEquals(act, LoungeProtocolCodec.decodeActionC2S(wire));
        }

        assertFalse(LoungeAction.selectGame(id, "").isValid());
        assertFalse(LoungeAction.setMaxPlayers(id, 1).isValid());
        assertFalse(LoungeAction.setMaxPlayers(id, 7).isValid());
        assertFalse(LoungeAction.toggleRule(id, 4).isValid());
        assertFalse(LoungeAction.playCards(id, List.of()).isValid());
        assertFalse(LoungeAction.playCards(id, List.of(-1)).isValid());
        assertFalse(LoungeAction.speedPlay(id, 0, 2).isValid());
        assertFalse(LoungeAction.pokerRaise(id, 0L).isValid());
        assertFalse(new LoungeAction(id, "DROP_TABLE", "", 0, 0, 0L, List.of()).isValid());
        assertThrows(
                IllegalArgumentException.class,
                () -> LoungeProtocolCodec.encodeActionC2S(LoungeAction.pokerRaise(id, -10L)));
    }

    @Test
    void rejectsCorruptMagicVersionOversizedTruncatedNegativeLengthsAndTrailingGarbage() throws IOException {
        byte[] validS2c = LoungeProtocolCodec.encodeSnapshotS2C(LoungeSnapshot.EMPTY);
        byte[] validC2s = LoungeProtocolCodec.encodeActionC2S(LoungeAction.close("id-1"));

        // Bad magic
        byte[] badMagic = validS2c.clone();
        badMagic[0] = 'X';
        assertThrows(IllegalArgumentException.class, () -> LoungeProtocolCodec.decodeSnapshotS2C(badMagic));
        assertThrows(IllegalArgumentException.class, () -> LoungeProtocolCodec.decodeActionC2S(validS2c));

        // Bad version
        byte[] badVer = validC2s.clone();
        badVer[4] = 9;
        assertThrows(IllegalArgumentException.class, () -> LoungeProtocolCodec.decodeActionC2S(badVer));

        // Oversized
        byte[] oversized = new byte[LoungeProtocolCodec.MAX_PACKET_BYTES + 1];
        ByteBuffer.wrap(oversized).putInt(LoungeProtocolCodec.S2C_MAGIC).put((byte) 1);
        assertThrows(IllegalArgumentException.class, () -> LoungeProtocolCodec.decodeSnapshotS2C(oversized));

        // Truncated
        byte[] truncated = new byte[validS2c.length - 3];
        System.arraycopy(validS2c, 0, truncated, 0, truncated.length);
        assertThrows(IllegalArgumentException.class, () -> LoungeProtocolCodec.decodeSnapshotS2C(truncated));

        // Trailing garbage
        byte[] trailing = new byte[validC2s.length + 2];
        System.arraycopy(validC2s, 0, trailing, 0, validC2s.length);
        trailing[trailing.length - 1] = 0x7F;
        assertThrows(IllegalArgumentException.class, () -> LoungeProtocolCodec.decodeActionC2S(trailing));

        // Negative intList length in C2S
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);
        dos.writeInt(LoungeProtocolCodec.C2S_MAGIC);
        dos.writeByte(LoungeProtocolCodec.PROTOCOL_VERSION);
        LoungeProtocolCodec.writeStr(dos, "id");
        LoungeProtocolCodec.writeStr(dos, "CLOSE");
        LoungeProtocolCodec.writeStr(dos, "");
        dos.writeInt(0);
        dos.writeInt(0);
        dos.writeLong(0L);
        dos.writeInt(-5);
        dos.flush();
        assertThrows(IllegalArgumentException.class, () -> LoungeProtocolCodec.decodeActionC2S(baos.toByteArray()));
    }

    @Test
    void clientStateStoresTracksVersionAndClearsCleanly() {
        LoungeClientState state = LoungeClientState.get();
        state.clear();
        long v0 = state.version();
        assertEquals(LoungeSnapshot.EMPTY, state.current());

        LoungeSnapshot snap =
                new LoungeSnapshot(
                        true, "LAUNCHER", "l-9", "CARD_TABLE", "ラウンジ", "GREEN", true, true,
                        1_000L, 100L, "PLAY", "更新", 1, "LOBBY", null, null);
        LoungeSnapshot decoded = state.onSnapshotBytes(LoungeProtocolCodec.encodeSnapshotS2C(snap));
        assertEquals(snap, decoded);
        assertEquals(snap, state.current());
        assertEquals(v0 + 1, state.version());

        state.clear();
        assertEquals(LoungeSnapshot.EMPTY, state.current());
        assertEquals(v0 + 2, state.version());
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
