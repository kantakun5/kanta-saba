package dev.fugu.companion.client.boss;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class HuntLobbyCodecAndLayoutTest {
    private static HuntLobbySnapshot sampleSnapshot() {
        List<HuntLobbySnapshot.BossEntry> bosses =
                List.of(
                        new HuntLobbySnapshot.BossEntry(
                                "nikillum",
                                "ニッキルム",
                                "★★☆☆ 鋸刃",
                                0xFFFF55,
                                "2〜6人（ソロ可）",
                                400L,
                                940L,
                                false,
                                1.0f,
                                "minecraft:iron_sword",
                                List.of("・のこぎり", "・回転はさみ", "・ビーム", "・ビームからのこ")),
                        new HuntLobbySnapshot.BossEntry(
                                "chogath",
                                "チョガス",
                                "★★★☆ 虚無",
                                0xFF55FF,
                                "2〜6人（ソロ可）",
                                440L,
                                1034L,
                                false,
                                1.1f,
                                "minecraft:amethyst_shard",
                                List.of("・地割れ", "・棘", "・雄叫び", "・捕食")),
                        new HuntLobbySnapshot.BossEntry(
                                "ignis_rex",
                                "紅蓮竜帝・イグニスレックス",
                                "★★★☆ 紅蓮",
                                0xFF5555,
                                "2〜6人（ソロ可）",
                                500L,
                                1175L,
                                false,
                                1.25f,
                                "minecraft:blaze_powder",
                                List.of("・炎竜ブレス掃射", "・紅蓮尾撃", "・メテオストンプ", "・インフェルノノヴァ")),
                        new HuntLobbySnapshot.BossEntry(
                                "glacies_mech",
                                "氷結機神・グラキエス",
                                "★★★★ 氷結",
                                0x55FFFF,
                                "2〜6人（ソロ可）",
                                540L,
                                1269L,
                                false,
                                1.35f,
                                "minecraft:blue_ice",
                                List.of("・氷槍三連射", "・氷牢拘束", "・ブリザードリング", "・アブソリュートゼロ")),
                        new HuntLobbySnapshot.BossEntry(
                                "ashvald",
                                "灰燼の覇王・アシュヴァルド",
                                "★★★★★ 絶望",
                                0xD9381E,
                                "2〜6人（ソロ可）",
                                10000L,
                                23500L,
                                true,
                                1.0f,
                                "minecraft:netherite_sword",
                                List.of("・灰燼の大振り", "・偽装硬直", "・溶鉄覚醒", "・天墜滅砕")));

        return new HuntLobbySnapshot(
                true,
                false,
                true,
                true,
                "ashvald",
                List.of("待機中", "選択中のボス: 灰燼の覇王・アシュヴァルド"),
                bosses);
    }

    @Test
    void fhl1AndFha1RoundTripMatchesExactly() {
        HuntLobbySnapshot original = sampleSnapshot();
        byte[] encodedS2c = HuntLobbyProtocolCodec.encodeS2c(original);
        HuntLobbySnapshot decoded = HuntLobbyProtocolCodec.decodeS2c(encodedS2c);
        assertEquals(original, decoded);
        assertNotNull(decoded.selectedBoss());
        assertEquals("ashvald", decoded.selectedBoss().id());
        assertTrue(decoded.selectedBoss().virtualHp());

        List<String> actions =
                List.of("select:ashvald", "join", "start", "vote", "leave", "stop", "menu", "close");
        for (String action : actions) {
            byte[] encodedC2s = HuntLobbyProtocolCodec.encodeC2s(action);
            assertEquals(action, HuntLobbyProtocolCodec.decodeC2s(encodedC2s));
        }
    }

    @Test
    void clientStateTracksSnapshotAndClears() {
        HuntLobbyClientState state = HuntLobbyClientState.get();
        state.clear();
        assertFalse(state.current().open());
        assertNull(state.current().selectedBoss());

        HuntLobbySnapshot snap = sampleSnapshot();
        byte[] bytes = HuntLobbyProtocolCodec.encodeS2c(snap);
        HuntLobbySnapshot updated = state.onSnapshotBytes(bytes);
        assertEquals(snap, updated);
        assertEquals(snap, state.current());

        state.clear();
        assertEquals(HuntLobbySnapshot.EMPTY, state.current());
    }

    @Test
    void codecRejectsMalformedPackets() {
        assertThrows(IllegalArgumentException.class, () -> HuntLobbyProtocolCodec.decodeS2c(null));
        assertThrows(
                IllegalArgumentException.class,
                () -> HuntLobbyProtocolCodec.decodeS2c(new byte[] {'B', 'A', 'D', '1', 1}));
        assertThrows(
                IllegalArgumentException.class,
                () -> HuntLobbyProtocolCodec.decodeS2c(new byte[] {'F', 'H', 'L', '1', 2}));
        assertThrows(IllegalArgumentException.class, () -> HuntLobbyProtocolCodec.encodeC2s(" "));
        assertThrows(
                IllegalArgumentException.class,
                () -> HuntLobbyProtocolCodec.decodeC2s(new byte[] {'F', 'H', 'L', '1', 1, 0, 1, 'x'}));
    }

    @Test
    void layoutFitsWithinViewportWithoutOverlapAcrossResolutions() {
        int[][] sizes = {{427, 240}, {640, 360}, {854, 480}};
        boolean[] adminFlags = {false, true};

        for (int[] size : sizes) {
            int screenW = size[0];
            int screenH = size[1];
            for (boolean isAdmin : adminFlags) {
                HuntLobbyLayoutMath.LobbyLayout layout =
                        HuntLobbyLayoutMath.compute(screenW, screenH, 5, isAdmin);

                HuntLobbyLayoutMath.Rect panel = layout.panel();
                assertTrue(panel.x() >= 0 && panel.y() >= 0, "panel top-left in bounds");
                assertTrue(panel.right() <= screenW && panel.bottom() <= screenH, "panel bottom-right in bounds");
                assertEquals(5, layout.bossCards().size());

                if (isAdmin) {
                    assertTrue(layout.btnStop().width() > 0 && layout.btnStop().height() > 0);
                } else {
                    assertEquals(0, layout.btnStop().width());
                }

                List<HuntLobbyLayoutMath.Rect> elements = new ArrayList<>();
                elements.add(layout.header());
                elements.add(layout.statusBar());
                elements.addAll(layout.bossCards());
                elements.add(layout.detailWell());
                elements.add(layout.btnBack());
                elements.add(layout.btnJoin());
                elements.add(layout.btnStart());
                elements.add(layout.btnVote());
                elements.add(layout.btnLeave());
                if (isAdmin) {
                    elements.add(layout.btnStop());
                }

                for (HuntLobbyLayoutMath.Rect r : elements) {
                    assertTrue(r.width() > 0 && r.height() > 0, "element has positive dimensions: " + r);
                    assertTrue(
                            r.x() >= panel.x()
                                    && r.y() >= panel.y()
                                    && r.right() <= panel.right()
                                    && r.bottom() <= panel.bottom(),
                            "element " + r + " must fit inside panel " + panel);
                    assertTrue(r.contains(r.x() + 0.5, r.y() + 0.5));
                    assertFalse(r.contains(r.right(), r.bottom()));
                }

                for (int i = 0; i < elements.size(); i++) {
                    for (int j = i + 1; j < elements.size(); j++) {
                        assertFalse(
                                elements.get(i).intersects(elements.get(j)),
                                "elements must not overlap at "
                                        + screenW
                                        + "x"
                                        + screenH
                                        + " admin="
                                        + isAdmin
                                        + ": "
                                        + elements.get(i)
                                        + " vs "
                                        + elements.get(j));
                    }
                }
            }
        }
    }
}
