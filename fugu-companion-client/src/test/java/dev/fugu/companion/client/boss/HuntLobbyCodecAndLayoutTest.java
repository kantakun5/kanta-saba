package dev.fugu.companion.client.boss;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
    void layoutUsesRoomy1Point0fHeightsAt640x360AndCompactHeightsAt427x240() {
        assertEquals(480, HuntLobbyLayoutMath.MAX_PANEL_WIDTH);
        assertEquals(284, HuntLobbyLayoutMath.MAX_PANEL_HEIGHT);

        // GUI Scale 2 (640x360): full spec allocation — header 22 / status 26 / cards 76 /
        // detail 110 / buttons 22 (all tall enough for unscaled 1.0f text).
        HuntLobbyLayoutMath.LobbyLayout roomy = HuntLobbyLayoutMath.compute(640, 360, 5, false);
        assertEquals(480, roomy.panel().width());
        assertEquals(284, roomy.panel().height());
        assertEquals(22, roomy.header().height());
        assertEquals(26, roomy.statusBar().height());
        assertEquals(76, roomy.bossCards().get(0).height());
        assertTrue(roomy.bossCards().get(0).height() >= 68 && roomy.bossCards().get(0).height() <= 76);
        assertTrue(
                roomy.detailWell().height() >= 104 && roomy.detailWell().height() <= 122,
                "detail well height at 640x360: " + roomy.detailWell().height());
        assertEquals(22, roomy.btnStart().height());

        // GUI Scale 3 (427x240): panel shrinks inside the viewport, every region still
        // tall enough for 1.0f text (font 9px) and inside the panel.
        HuntLobbyLayoutMath.LobbyLayout compact = HuntLobbyLayoutMath.compute(427, 240, 5, false);
        assertTrue(compact.panel().width() <= 427 && compact.panel().height() <= 240);
        assertTrue(compact.header().height() >= 18 && compact.header().height() <= 22);
        assertTrue(compact.statusBar().height() >= 22 && compact.statusBar().height() <= 26);
        assertTrue(compact.bossCards().get(0).height() >= 56 && compact.bossCards().get(0).height() <= 68);
        assertTrue(compact.detailWell().height() >= 64, "detail well at 427x240: " + compact.detailWell());
        assertTrue(compact.btnStart().height() >= 18 && compact.btnStart().height() <= 22);
    }

    @Test
    void layoutFitsWithinViewportWithoutOverlapAcrossResolutions() {
        int[][] sizes = {{427, 240}, {640, 360}, {854, 480}, {960, 540}};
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

    @Test
    void statusCompactionFitsNarrowBarAndDropsVerboseArenaWording() {
        List<String> raw =
                List.of(
                        "状態: 待機中",
                        "必要 1人（アリーナ参加者）",
                        "アリーナ参加者 1人",
                        "オンライン 1人",
                        "アリーナ 専用コロシアム（自動生成）",
                        "選択中のボス: 灰燼の覇王・アシュヴァルド",
                        "目安HP(1人): 10,000（人数補正 +45%/人）");
        List<String> compacted =
                raw.stream().map(HuntLobbyLayoutMath::compactStatusLine).toList();
        assertEquals(
                List.of(
                        "待機中",
                        "必要1人",
                        "参加者1人",
                        "オンライン1人",
                        "専用アリーナ",
                        "選択中: アシュヴァルド",
                        "目安HP(1人): 10,000（人数補正 +45%/人）"),
                compacted);

        String line1 = String.join(" / ", compacted.subList(0, 6));
        // 427x240 (GUI scale 3): status text budget is 389px at unscaled 1.0f.
        assertTrue(
                HuntLobbyLayoutMath.estimateTextWidthPx(line1) <= 389,
                "status line1 width at 427px: " + HuntLobbyLayoutMath.estimateTextWidthPx(line1));
        assertTrue(HuntLobbyLayoutMath.estimateTextWidthPx(compacted.get(6)) <= 389);
        assertFalse(line1.contains("自動生成"));
        assertFalse(line1.contains("…"));

        assertEquals("アリーナ", HuntLobbyLayoutMath.compactStatusLine("アリーナ my_world 100,64,-200"));
        assertEquals(
                "選択中: イグニスレックス",
                HuntLobbyLayoutMath.compactStatusLine("選択中のボス: 紅蓮竜帝・イグニスレックス"));
        assertEquals("オンライン12人", HuntLobbyLayoutMath.compactStatusLine("オンライン 12人"));
        assertEquals("", HuntLobbyLayoutMath.compactStatusLine(null));
    }

    @Test
    void ashvaldGuideCompactionFitsNarrowColumnWithoutLosingMechanics() {
        List<String> raw =
                List.of(
                        "・灰燼の大振り / 地引き突進: 溜めディレイ二連薙ぎと14m突進斬り上げ",
                        "・偽装硬直 / 灰の落雷: 片膝の罠から360°逆襲＆同一座標の時間差二次爆発",
                        "・溶鉄覚醒〔55%〕: 大剣を突き立て無敵点火、第2形態へ移行",
                        "・天墜滅砕 / 処刑三連〔第2形態〕: 急降下→外周衝撃波＆超ディレイ三連＋溶鉄裂波");
        List<String> compacted =
                raw.stream().map(HuntLobbyLayoutMath::compactGuideLine).toList();
        for (String line : compacted) {
            assertFalse(line.contains("…"), line);
            // 427x240 right guide column budget is 218px at 1.0f; keep estimator margin.
            assertTrue(
                    HuntLobbyLayoutMath.estimateTextWidthPx(line) <= 205,
                    line + " width=" + HuntLobbyLayoutMath.estimateTextWidthPx(line));
        }
        assertTrue(compacted.get(0).contains("灰燼の大振り"));
        assertTrue(compacted.get(0).contains("地引き突進"));
        assertTrue(compacted.get(0).contains("二連"));
        assertTrue(compacted.get(0).contains("14m"));
        assertTrue(compacted.get(1).contains("偽装硬直"));
        assertTrue(compacted.get(1).contains("灰の落雷"));
        assertTrue(compacted.get(1).contains("360°"));
        assertTrue(compacted.get(1).contains("再爆発"));
        assertTrue(compacted.get(1).contains("時間差"));
        assertTrue(compacted.get(2).contains("溶鉄覚醒"));
        assertTrue(compacted.get(2).contains("55%"));
        assertTrue(compacted.get(2).contains("第2形態"));
        assertTrue(compacted.get(3).contains("天墜滅砕"));
        assertTrue(compacted.get(3).contains("処刑三連"));
        assertTrue(compacted.get(3).contains("遅い三撃目"));
        assertTrue(compacted.get(3).contains("外周"));
        assertTrue(compacted.get(3).contains("衝撃波"));
    }

    @Test
    void otherBossGuideCompactionKeepsCountermeasureAndPassesThroughPlainLines() {
        assertEquals(
                "・のこぎり: 横歩きで回避",
                HuntLobbyLayoutMath.compactGuideLine("・のこぎり: 前方扇状の2連斬撃（横歩きで回避）"));
        assertEquals(
                "・氷牢拘束: 円の外へ・醸造で解除",
                HuntLobbyLayoutMath.compactGuideLine("・氷牢拘束: 足元凍結＋鈍足（円の外へ / 醸造で解除）"));
        // No parenthesised countermeasure: unchanged (screen shows it verbatim when it
        // fits and offers the same text on hover otherwise — no silent information loss).
        String plain = "・ブリザードリング〔70%〕: 外周吹雪・ボス近傍の内側が安全地帯";
        assertEquals(plain, HuntLobbyLayoutMath.compactGuideLine(plain));
        assertTrue(
                HuntLobbyLayoutMath.estimateTextWidthPx("・のこぎり: 横歩きで回避") <= 205);
        assertTrue(
                HuntLobbyLayoutMath.estimateTextWidthPx("・氷牢拘束: 円の外へ・醸造で解除") <= 205);
        assertEquals("", HuntLobbyLayoutMath.compactGuideLine(null));
    }

    @Test
    void weaknessGuideLinesKeepElementNameWhenCompacted() {
        // P1-1（パトロール3）: サーバー生成の弱点行（HuntKitKind.weaknessLoreLine 相当）を
        // 圧縮しても元素名を含む「弱点: <元素>」が必ず残ること（5 ボス分）。
        Map<String, String> cases = new LinkedHashMap<>();
        cases.put("・弱点: 雷（弱点命中で体勢蓄積×2）", "・弱点: 雷（蓄積×2）");
        cases.put("・弱点: 光（弱点命中で体勢蓄積×2）", "・弱点: 光（蓄積×2）");
        cases.put("・弱点: 氷（弱点命中で体勢蓄積×2）", "・弱点: 氷（蓄積×2）");
        cases.put("・弱点: 炎（弱点命中で体勢蓄積×2）", "・弱点: 炎（蓄積×2）");
        // アシュヴァルド（可視化専用）は常時圧縮されても元素が残る
        cases.put("・弱点: 自然（弱点表示のみ・既存体勢は不変）", "・弱点: 自然");

        for (Map.Entry<String, String> e : cases.entrySet()) {
            String compacted = HuntLobbyLayoutMath.compactGuideLine(e.getKey());
            assertEquals(e.getValue(), compacted, e.getKey());
            assertTrue(compacted.contains("弱点: "), compacted);
            assertTrue(
                    HuntLobbyLayoutMath.estimateTextWidthPx(compacted) <= 205,
                    compacted + " width=" + HuntLobbyLayoutMath.estimateTextWidthPx(compacted));
        }
        // 括弧なしの弱点行もそのまま残る
        assertEquals("・弱点: 雷", HuntLobbyLayoutMath.compactGuideLine("・弱点: 雷"));
    }

    @Test
    void narrow427DetailWellStaysWideEnoughForTwoColumnGuide() {
        HuntLobbyLayoutMath.LobbyLayout layout = HuntLobbyLayoutMath.compute(427, 240, 5, false);
        // Screen switches to two columns at detail width >= 250; the 427px panel keeps
        // a ~399px detail well, leaving the ~218px right-column budget asserted above.
        assertTrue(layout.detailWell().width() >= 390, "detail well at 427x240: " + layout.detailWell());
        assertTrue(layout.statusBar().width() >= 390, "status bar at 427x240: " + layout.statusBar());
        assertEquals(5, layout.bossCards().size());
    }
}
