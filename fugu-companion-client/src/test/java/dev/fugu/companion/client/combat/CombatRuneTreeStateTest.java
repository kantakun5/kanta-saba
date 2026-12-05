package dev.fugu.companion.client.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatRuneTreeState.CanvasViewport;
import dev.fugu.companion.client.combat.CombatRuneTreeState.CanvasViewport.CameraState;
import dev.fugu.companion.client.combat.CombatRuneTreeState.CanvasViewport.MinimapViewportRect;
import dev.fugu.companion.client.combat.CombatRuneTreeState.CanvasViewport.PanOffset;
import dev.fugu.companion.client.combat.CombatRuneTreeState.CanvasViewport.ScreenPoint;
import dev.fugu.companion.client.combat.CombatRuneTreeState.CanvasViewport.TreeBounds;
import dev.fugu.companion.client.combat.CombatTreeProtocolCodec.TreeNodeView;
import dev.fugu.companion.client.combat.CombatTreeProtocolCodec.TreeSnapshot;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class CombatRuneTreeStateTest {
    @AfterEach
    void tearDown() {
        CombatRuneTreeState.get().clear();
    }

    @Test
    void roundTripsSnapshotWithJapaneseAndEscapedStrings() {
        TreeNodeView core =
                new TreeNodeView(
                        "core_origin",
                        "global",
                        "COMBAT",
                        "ORIGIN",
                        "#F59E0B",
                        "CORE",
                        "世界樹の核",
                        "全ステータス基準点",
                        "",
                        "",
                        0,
                        0,
                        0,
                        List.of(),
                        "",
                        true,
                        true,
                        false,
                        "");
        TreeNodeView keystone =
                new TreeNodeView(
                        "warrior_double_edge",
                        "global",
                        "COMBAT",
                        "BRAVERY",
                        "#EF4444",
                        "KEYSTONE",
                        "諸刃の極致\"改\"",
                        "与ダメ+35%\n会心ダメ+40%\t(反動\\極)",
                        "最大HP-25%",
                        "連撃・強撃スキル",
                        3,
                        -210,
                        -180,
                        List.of("core_origin", "bravery_notable_2"),
                        "warrior_fortress",
                        false,
                        false,
                        true,
                        "習得可能");
        TreeSnapshot original =
                new TreeSnapshot(
                        1,
                        true,
                        "global",
                        "hunter",
                        "ハンター",
                        false,
                        5,
                        12,
                        1450L,
                        4,
                        9,
                        820L,
                        3,
                        7,
                        310L,
                        "ノードを選択してください",
                        List.of("ルーン効果 [装備中 1]", "+攻撃力+15%", "-最大HP-10%", "★世界樹の核"),
                        List.of(core, keystone));

        byte[] wire = CombatTreeProtocolCodec.encodeSnapshotS2C(original);
        ByteBuffer header = ByteBuffer.wrap(wire);
        assertEquals(CombatTreeProtocolCodec.MAGIC_S2C, header.getInt());
        assertEquals(CombatTreeProtocolCodec.PROTOCOL_VERSION, Short.toUnsignedInt(header.getShort()));

        TreeSnapshot decoded = CombatTreeProtocolCodec.decodeSnapshotS2C(wire);
        assertEquals(original, decoded);
        assertEquals(2, decoded.nodes().size());
        assertEquals("諸刃の極致\"改\"", decoded.nodes().get(1).name());
        assertEquals("与ダメ+35%\n会心ダメ+40%\t(反動\\極)", decoded.nodes().get(1).benefit());
        assertEquals("最大HP-25%", decoded.nodes().get(1).drawback());
        assertEquals("連撃・強撃スキル", decoded.nodes().get(1).synergy());
        assertEquals(List.of("core_origin", "bravery_notable_2"), decoded.nodes().get(1).req());

        TreeSnapshot viaState = CombatRuneTreeState.get().onSnapshotBytes(wire);
        assertEquals(original, viaState);
        assertTrue(CombatRuneTreeState.get().hasSnapshot());
        assertEquals(original, CombatRuneTreeState.get().snapshot());

        CombatRuneTreeState.get().clear();
        assertFalse(CombatRuneTreeState.get().hasSnapshot());
        assertEquals(TreeSnapshot.EMPTY, CombatRuneTreeState.get().snapshot());
    }

    @Test
    void rejectsInvalidS2cFramingAndValidatesC2sActions() {
        assertThrows(IllegalArgumentException.class, () -> CombatTreeProtocolCodec.decodeSnapshotS2C(null));
        assertThrows(IllegalArgumentException.class, () -> CombatTreeProtocolCodec.decodeSnapshotS2C(new byte[5]));

        byte[] valid = CombatTreeProtocolCodec.encodeSnapshotJsonS2C("{}");
        byte[] badMagic = valid.clone();
        badMagic[0] = 0x00;
        assertThrows(IllegalArgumentException.class, () -> CombatTreeProtocolCodec.decodeSnapshotS2C(badMagic));

        byte[] badVersion =
                ByteBuffer.allocate(12)
                        .putInt(CombatTreeProtocolCodec.MAGIC_S2C)
                        .putShort((short) 99)
                        .putInt(2)
                        .put("{}".getBytes(StandardCharsets.UTF_8))
                        .array();
        assertThrows(IllegalArgumentException.class, () -> CombatTreeProtocolCodec.decodeSnapshotS2C(badVersion));

        byte[] tooLarge =
                ByteBuffer.allocate(10)
                        .putInt(CombatTreeProtocolCodec.MAGIC_S2C)
                        .putShort((short) 1)
                        .putInt(CombatTreeProtocolCodec.MAX_S2C_JSON_BYTES + 1)
                        .array();
        assertThrows(IllegalArgumentException.class, () -> CombatTreeProtocolCodec.decodeSnapshotS2C(tooLarge));

        byte[] notObject = CombatTreeProtocolCodec.encodeSnapshotJsonS2C("[]");
        assertThrows(IllegalArgumentException.class, () -> CombatTreeProtocolCodec.decodeSnapshotS2C(notObject));

        List<String> validActions =
                List.of(
                        "OPEN",
                        "CLOSE",
                        "REFRESH",
                        "OPEN:job",
                        "OPEN:combat",
                        "OPEN:life",
                        "OPEN:global",
                        "OPEN:hunter",
                        "OPEN:warrior",
                        "OPEN:mage",
                        "OPEN:assassin",
                        "OPEN:priest",
                        "OPEN:necromancer",
                        "VIEW:combat",
                        "VIEW:life",
                        "VIEW:global",
                        "VIEW:necromancer",
                        "UNLOCK:core_origin",
                        "UNLOCK:warrior_keystone_1",
                        "UNLOCK:" + "a".repeat(64),
                        "TOGGLE:core_origin",
                        "TOGGLE:" + "a".repeat(64),
                        "RESPEC:combat",
                        "RESPEC:life",
                        "RESPEC:job",
                        "RESPEC:job:hunter",
                        "RESPEC:job:warrior",
                        "RESPEC:job:mage",
                        "RESPEC:job:assassin",
                        "RESPEC:job:priest",
                        "RESPEC:job:necromancer");
        for (String action : validActions) {
            assertTrue(CombatTreeProtocolCodec.isValidAction(action), action);
            byte[] encoded = CombatTreeProtocolCodec.encodeActionC2S(action);
            assertEquals(action, CombatTreeProtocolCodec.decodeActionC2S(encoded));
        }

        List<String> invalidActions =
                List.of(
                        "",
                        "   ",
                        "OPEN:",
                        "OPEN:unknown",
                        "OPEN:job:hunter",
                        "VIEW:",
                        "VIEW:job",
                        "VIEW:job:necromancer",
                        "UNLOCK:",
                        "UNLOCK:bad node",
                        "UNLOCK:warrior.keystone_1",
                        "UNLOCK:" + "a".repeat(65),
                        "TOGGLE:",
                        "TOGGLE:bad node",
                        "TOGGLE:warrior.keystone_1",
                        "TOGGLE:" + "a".repeat(65),
                        "RESPEC:",
                        "RESPEC:all",
                        "RESPEC:job:",
                        "RESPEC:job:unknown",
                        "RESPEC:job:HUNTER",
                        "DELETE:core_origin",
                        "UNLOCK:" + "a".repeat(CombatTreeProtocolCodec.MAX_C2S_ACTION_BYTES));
        for (String bad : invalidActions) {
            assertThrows(IllegalArgumentException.class, () -> CombatTreeProtocolCodec.encodeActionC2S(bad), bad);
        }
        assertFalse(CombatTreeProtocolCodec.isValidAction(null));
        assertFalse(CombatTreeProtocolCodec.isValidAction("OPEN:bad space"));

        byte[] rawBadC2s =
                ByteBuffer.allocate(8 + 8)
                        .putInt(CombatTreeProtocolCodec.MAGIC_C2S)
                        .putShort((short) 1)
                        .putShort((short) 8)
                        .put("BAD:test".getBytes(StandardCharsets.UTF_8))
                        .array();
        assertThrows(IllegalArgumentException.class, () -> CombatTreeProtocolCodec.decodeActionC2S(rawBadC2s));

        assertEquals(0xEF4444, CombatTreeProtocolCodec.parseHexRgb("#EF4444", 0x112233));
        assertEquals(0x38BDF8, CombatTreeProtocolCodec.parseHexRgb("38bdf8", 0x112233));
        assertEquals(0xF59E0B, CombatTreeProtocolCodec.parseHexRgb("0xF59E0B", 0x112233));
        assertEquals(0x112233, CombatTreeProtocolCodec.parseHexRgb("#12345", 0x112233));
        assertEquals(0x112233, CombatTreeProtocolCodec.parseHexRgb("+12345", 0x112233));
        assertEquals(0x112233, CombatTreeProtocolCodec.parseHexRgb(null, 0x112233));
    }

    @Test
    void equippedFlagAndSummaryLinesRoundTripAndStateUpdatesImmediately() {
        assertFalse(CombatRuneTreeState.get().hasSummaryLines());
        assertTrue(CombatRuneTreeState.get().summaryLines().isEmpty());

        // Backward/forward resilience: absent "equipped" defaults to unlocked, absent "summary" defaults to []
        String legacyJson =
                "{\"v\":1,\"open\":true,\"view\":\"combat\",\"nodes\":["
                        + "{\"id\":\"n_unlocked\",\"unlocked\":true},"
                        + "{\"id\":\"n_locked\",\"unlocked\":false}]}";
        TreeSnapshot legacyDecoded =
                CombatTreeProtocolCodec.decodeSnapshotS2C(CombatTreeProtocolCodec.encodeSnapshotJsonS2C(legacyJson));
        assertTrue(legacyDecoded.summaryLines().isEmpty());
        assertEquals(2, legacyDecoded.nodes().size());
        assertTrue(legacyDecoded.nodes().get(0).equipped());
        assertFalse(legacyDecoded.nodes().get(1).equipped());

        TreeNodeView equippedNode =
                new TreeNodeView(
                        "combat_core",
                        "combat",
                        "COMBAT",
                        "ORIGIN",
                        "#F59E0B",
                        "CORE",
                        "闘志の核",
                        "攻撃力+10%",
                        "",
                        "",
                        0,
                        0,
                        0,
                        List.of(),
                        "",
                        true,
                        true,
                        false,
                        "");
        TreeNodeView unequippedUnlockedNode =
                new TreeNodeView(
                        "combat_berserk",
                        "combat",
                        "COMBAT",
                        "BRAVERY",
                        "#EF4444",
                        "KEYSTONE",
                        "狂戦士の誓約",
                        "与ダメ+30%",
                        "最大HP-20%",
                        "連撃",
                        3,
                        120,
                        0,
                        List.of("combat_core"),
                        "",
                        true,
                        false,
                        false,
                        "装備解除中");
        List<String> japaneseSummary =
                List.of("ルーン効果 [装備中 1]", "+攻撃力+10%", "-防御力-5%", "★闘志の核");
        TreeSnapshot first =
                new TreeSnapshot(
                        1,
                        true,
                        "combat",
                        "warrior",
                        "ウォーリアー",
                        false,
                        3,
                        8,
                        500L,
                        2,
                        4,
                        200L,
                        1,
                        3,
                        100L,
                        "",
                        japaneseSummary,
                        List.of(equippedNode, unequippedUnlockedNode));

        byte[] firstWire = CombatTreeProtocolCodec.encodeSnapshotS2C(first);
        TreeSnapshot firstDecoded = CombatRuneTreeState.get().onSnapshotBytes(firstWire);
        assertEquals(first, firstDecoded);
        assertTrue(firstDecoded.nodes().get(0).equipped());
        assertFalse(firstDecoded.nodes().get(1).equipped());
        assertTrue(firstDecoded.nodes().get(1).unlocked());
        assertEquals(japaneseSummary, CombatRuneTreeState.get().summaryLines());
        assertTrue(CombatRuneTreeState.get().hasSummaryLines());

        // Fresh snapshot with unequipped summary updates state immediately
        List<String> unequippedSummary = List.of("ルーン効果 [未装備]", "装備中のルーンはありません");
        TreeSnapshot second =
                new TreeSnapshot(
                        1,
                        true,
                        "life",
                        "warrior",
                        "ウォーリアー",
                        false,
                        3,
                        8,
                        500L,
                        2,
                        4,
                        200L,
                        1,
                        3,
                        100L,
                        "",
                        unequippedSummary,
                        List.of());
        CombatRuneTreeState.get().onSnapshotBytes(CombatTreeProtocolCodec.encodeSnapshotS2C(second));
        assertEquals(unequippedSummary, CombatRuneTreeState.get().summaryLines());
        assertTrue(CombatRuneTreeState.get().hasSummaryLines());

        // Empty summary in fresh snapshot clears previous summaryLines
        CombatRuneTreeState.get()
                .onSnapshotBytes(
                        CombatTreeProtocolCodec.encodeSnapshotJsonS2C("{\"v\":1,\"open\":false,\"summary\":[]}"));
        assertTrue(CombatRuneTreeState.get().summaryLines().isEmpty());
        assertFalse(CombatRuneTreeState.get().hasSummaryLines());

        CombatRuneTreeState.get().clear();
        assertTrue(CombatRuneTreeState.get().summaryLines().isEmpty());
        assertFalse(CombatRuneTreeState.get().hasSummaryLines());
    }

    @Test
    void worldScreenRoundTripAndZoomAroundCursorInvariant() {
        double centerX = 320.0;
        double centerY = 180.0;
        double panX = 42.5;
        double panY = -31.25;
        float zoom = 0.85f;

        double wx = -140.0;
        double wy = 95.0;
        double sx = CanvasViewport.worldToScreenX(wx, centerX, panX, zoom);
        double sy = CanvasViewport.worldToScreenY(wy, centerY, panY, zoom);
        assertEquals(wx, CanvasViewport.screenToWorldX(sx, centerX, panX, zoom), 1e-6);
        assertEquals(wy, CanvasViewport.screenToWorldY(sy, centerY, panY, zoom), 1e-6);

        double cursorX = 485.0;
        double cursorY = 112.0;
        double beforeWx = CanvasViewport.screenToWorldX(cursorX, centerX, panX, zoom);
        double beforeWy = CanvasViewport.screenToWorldY(cursorY, centerY, panY, zoom);

        CameraState zoomedIn =
                CanvasViewport.zoomAroundCursor(cursorX, cursorY, centerX, centerY, panX, panY, zoom, 1.35f);
        assertEquals(zoom * 1.35f, zoomedIn.zoom(), 1e-5f);
        double afterInWx = CanvasViewport.screenToWorldX(cursorX, centerX, zoomedIn.panX(), zoomedIn.zoom());
        double afterInWy = CanvasViewport.screenToWorldY(cursorY, centerY, zoomedIn.panY(), zoomedIn.zoom());
        assertEquals(beforeWx, afterInWx, 1e-4);
        assertEquals(beforeWy, afterInWy, 1e-4);

        CameraState zoomedOut =
                CanvasViewport.zoomAroundCursor(
                        cursorX, cursorY, centerX, centerY, zoomedIn.panX(), zoomedIn.panY(), zoomedIn.zoom(), 0.60f);
        double afterOutWx = CanvasViewport.screenToWorldX(cursorX, centerX, zoomedOut.panX(), zoomedOut.zoom());
        double afterOutWy = CanvasViewport.screenToWorldY(cursorY, centerY, zoomedOut.panY(), zoomedOut.zoom());
        assertEquals(beforeWx, afterOutWx, 1e-4);
        assertEquals(beforeWy, afterOutWy, 1e-4);

        CameraState clampedMax =
                CanvasViewport.zoomAroundCursor(cursorX, cursorY, centerX, centerY, 0.0, 0.0, 1.50f, 5.0f);
        assertEquals(CanvasViewport.MAX_ZOOM, clampedMax.zoom(), 1e-6f);

        PanOffset withinPan = CanvasViewport.clampPan(1200.0, -900.0);
        assertEquals(1200.0, withinPan.panX(), 1e-6);
        assertEquals(-900.0, withinPan.panY(), 1e-6);

        PanOffset clampedPan = CanvasViewport.clampPan(1800.0, -1600.0);
        assertEquals(CanvasViewport.PAN_LIMIT, clampedPan.panX(), 1e-6);
        assertEquals(-CanvasViewport.PAN_LIMIT, clampedPan.panY(), 1e-6);
    }

    @Test
    void hitTestsNodesAndComputesFitZoomAcrossResolutions() {
        TreeNodeView core = node("core_origin", "CORE", 0, 0);
        TreeNodeView notable = node("bravery_1", "NOTABLE", 120, -90);
        TreeNodeView nearMinor = node("minor_close", "MINOR", 125, -90);
        TreeNodeView keystone = node("keystone_top", "KEYSTONE", -220, -180);
        TreeNodeView lifeKeystone = node("keystone_bot", "KEYSTONE", 220, 180);
        List<TreeNodeView> nodes = List.of(core, notable, nearMinor, keystone, lifeKeystone);

        assertEquals(18.0, CanvasViewport.nodeRadiusPx("CORE", 1.0f), 1e-6);
        assertEquals(16.0, CanvasViewport.nodeRadiusPx("KEYSTONE", 1.0f), 1e-6);
        assertEquals(13.0, CanvasViewport.nodeRadiusPx("NOTABLE", 1.0f), 1e-6);
        assertEquals(10.0, CanvasViewport.nodeRadiusPx("MINOR", 1.0f), 1e-6);
        assertEquals(5.0, CanvasViewport.nodeRadiusPx("MINOR", 0.45f), 1e-6);

        double centerX = 320.0;
        double centerY = 180.0;
        double panX = 30.0;
        double panY = -15.0;
        float zoom = 1.10f;

        double coreSx = CanvasViewport.worldToScreenX(core.x(), centerX, panX, zoom);
        double coreSy = CanvasViewport.worldToScreenY(core.y(), centerY, panY, zoom);
        double coreEdgeOffset = CanvasViewport.nodeRadiusPx("CORE", zoom) + 2.5;
        Optional<TreeNodeView> hitCore =
                CanvasViewport.hitTestNode(
                        nodes, coreSx + coreEdgeOffset, coreSy, centerX, centerY, panX, panY, zoom);
        assertEquals(Optional.of(core), hitCore);

        Optional<TreeNodeView> missCore =
                CanvasViewport.hitTestNode(
                        nodes, coreSx + coreEdgeOffset + 2.0, coreSy, centerX, centerY, panX, panY, zoom);
        assertTrue(missCore.isEmpty());

        double minorSx = CanvasViewport.worldToScreenX(nearMinor.x(), centerX, panX, zoom);
        double minorSy = CanvasViewport.worldToScreenY(nearMinor.y(), centerY, panY, zoom);
        Optional<TreeNodeView> closest =
                CanvasViewport.hitTestNode(nodes, minorSx, minorSy, centerX, centerY, panX, panY, zoom);
        assertEquals(Optional.of(nearMinor), closest);

        assertEquals(0.14f, CanvasViewport.MIN_ZOOM, 1e-6f);

        float fitSmall = CanvasViewport.fitZoomForBounds(nodes, 427, 240);
        float fitMedium = CanvasViewport.fitZoomForBounds(nodes, 640, 360);
        float fitLarge = CanvasViewport.fitZoomForBounds(nodes, 960, 540);

        assertTrue(fitSmall >= CanvasViewport.MIN_ZOOM && fitSmall <= CanvasViewport.MAX_ZOOM);
        assertTrue(fitMedium >= CanvasViewport.MIN_ZOOM && fitMedium <= CanvasViewport.MAX_ZOOM);
        assertTrue(fitLarge >= CanvasViewport.MIN_ZOOM && fitLarge <= CanvasViewport.MAX_ZOOM);
        assertTrue(fitSmall <= fitMedium && fitMedium <= fitLarge);

        for (TreeNodeView n : nodes) {
            double sxMed = CanvasViewport.worldToScreenX(n.x(), 640.0 / 2.0, 0.0, fitMedium);
            double syMed = CanvasViewport.worldToScreenY(n.y(), 360.0 / 2.0, 0.0, fitMedium);
            assertTrue(sxMed >= 0.0 && sxMed <= 640.0, "x out of 640x360 bounds: " + sxMed);
            assertTrue(syMed >= 0.0 && syMed <= 360.0, "y out of 640x360 bounds: " + syMed);
        }

        List<TreeNodeView> fullRadialNodes =
                List.of(
                        node("core", "CORE", 0, 0),
                        node("north", "KEYSTONE", 0, -900),
                        node("south", "KEYSTONE", 0, 900),
                        node("west", "KEYSTONE", -900, 0),
                        node("east", "KEYSTONE", 900, 0));
        int canvasW = 640;
        int canvasH = 290; // 360 - TOP_BAR_H(46) - BOTTOM_BAR_H(24)
        float fitFull = CanvasViewport.fitZoomForBounds(fullRadialNodes, canvasW, canvasH);
        assertEquals(CanvasViewport.MIN_ZOOM, fitFull, 1e-6f);
        for (TreeNodeView n : fullRadialNodes) {
            double rPx = CanvasViewport.nodeRadiusPx(n.tier(), fitFull);
            double sx = CanvasViewport.worldToScreenX(n.x(), canvasW * 0.5, 0.0, fitFull);
            double sy = CanvasViewport.worldToScreenY(n.y(), canvasH * 0.5, 0.0, fitFull);
            assertTrue(sx - rPx >= 0.0 && sx + rPx <= canvasW, "r=900 node clipped horizontally: " + sx);
            assertTrue(sy - rPx >= 0.0 && sy + rPx <= canvasH, "r=900 node clipped vertically: " + sy);
        }
    }

    @Test
    void minimapBoundsProjectionClickAndViewportRect() {
        List<TreeNodeView> nodes =
                List.of(
                        node("n_tl", "MINOR", -400, -300),
                        node("n_center", "CORE", 0, 0),
                        node("n_br", "KEYSTONE", 400, 300));

        TreeBounds bounds = CanvasViewport.computeBounds(nodes);
        assertEquals(-480.0, bounds.minX(), 1e-6);
        assertEquals(480.0, bounds.maxX(), 1e-6);
        assertEquals(-380.0, bounds.minY(), 1e-6);
        assertEquals(380.0, bounds.maxY(), 1e-6);

        TreeBounds emptyBounds = CanvasViewport.computeBounds(List.of());
        assertEquals(-80.0, emptyBounds.minX(), 1e-6);
        assertEquals(80.0, emptyBounds.maxX(), 1e-6);

        int mapX = 800;
        int mapY = 400;
        int mapW = 120;
        int mapH = 120;
        ScreenPoint originPt = CanvasViewport.worldToMinimap(0.0, 0.0, bounds, mapX, mapY, mapW, mapH);
        assertEquals(mapX + mapW * 0.5, originPt.x(), 1e-6);
        assertEquals(mapY + mapH * 0.5, originPt.y(), 1e-6);

        double targetWx = 240.0;
        double targetWy = -160.0;
        ScreenPoint targetPt =
                CanvasViewport.worldToMinimap(targetWx, targetWy, bounds, mapX, mapY, mapW, mapH);
        CameraState panned =
                CanvasViewport.minimapClickToPan(targetPt.x(), targetPt.y(), bounds, mapX, mapY, mapW, mapH);
        assertEquals(-targetWx, panned.panX(), 1e-6);
        assertEquals(-targetWy, panned.panY(), 1e-6);

        MinimapViewportRect rectWide =
                CanvasViewport.viewportRectOnMinimap(1280, 720, 0.0, 0.0, 0.42f, bounds, mapX, mapY, mapW, mapH);
        MinimapViewportRect rectZoomedIn =
                CanvasViewport.viewportRectOnMinimap(1280, 720, 0.0, 0.0, 1.40f, bounds, mapX, mapY, mapW, mapH);
        assertTrue(rectWide.x() >= mapX && rectWide.y() >= mapY);
        assertTrue(rectWide.x() + rectWide.w() <= mapX + mapW);
        assertTrue(rectWide.y() + rectWide.h() <= mapY + mapH);
        assertTrue(rectZoomedIn.w() < rectWide.w() && rectZoomedIn.h() < rectWide.h());

        MinimapViewportRect rectCenter =
                CanvasViewport.viewportRectOnMinimap(1280, 720, 0.0, 0.0, 1.0f, bounds, mapX, mapY, mapW, mapH);
        MinimapViewportRect rectRight =
                CanvasViewport.viewportRectOnMinimap(1280, 720, -300.0, 0.0, 1.0f, bounds, mapX, mapY, mapW, mapH);
        assertTrue(rectRight.x() > rectCenter.x());

        MinimapViewportRect rectCanvasOffset =
                CanvasViewport.viewportRectOnMinimap(
                        640, 360, 46, 336, 0.0, 0.0, 0.50f, bounds, mapX, mapY, mapW, mapH);
        MinimapViewportRect rectCanvasH =
                CanvasViewport.viewportRectOnMinimap(
                        640, 290, 0.0, 0.0, 0.50f, bounds, mapX, mapY, mapW, mapH);
        MinimapViewportRect rectFullScreen =
                CanvasViewport.viewportRectOnMinimap(
                        640, 360, 0.0, 0.0, 0.50f, bounds, mapX, mapY, mapW, mapH);
        assertEquals(rectCanvasH, rectCanvasOffset);
        assertTrue(rectCanvasH.h() < rectFullScreen.h());
    }

    @Test
    void searchMatchesJapaneseFieldsDrawbackAliasSynergyAndFocus() {
        TreeNodeView keystone =
                new TreeNodeView(
                        "warrior_berserk",
                        "global",
                        "COMBAT",
                        "BRAVERY",
                        "#EF4444",
                        "KEYSTONE",
                        "狂戦士の誓約",
                        "近接与ダメージ+40%",
                        "被ダメージ+15%",
                        "旋風斬・ウォークライ",
                        3,
                        -850,
                        420,
                        List.of("core_origin"),
                        "warrior_fortress",
                        false,
                        false,
                        true,
                        "習得可能");
        TreeNodeView notable =
                new TreeNodeView(
                        "mage_arc",
                        "global",
                        "COMBAT",
                        "ARCANE",
                        "#38BDF8",
                        "NOTABLE",
                        "連鎖雷撃",
                        "感電付与確率+25%",
                        "",
                        "チェインライトニング",
                        2,
                        320,
                        -240,
                        List.of("core_origin"),
                        "",
                        false,
                        false,
                        true,
                        "");
        TreeNodeView farMinor =
                new TreeNodeView(
                        "outer_minor_1",
                        "global",
                        "COMBAT",
                        "SHADOW",
                        "#A855F7",
                        "MINOR",
                        "影歩",
                        "移動速度+4%",
                        "",
                        "",
                        1,
                        1600,
                        -1500,
                        List.of(),
                        "",
                        false,
                        false,
                        false,
                        "");
        List<TreeNodeView> nodes = List.of(keystone, notable, farMinor);

        assertTrue(CanvasViewport.matchesSearch(notable, "連鎖"));
        assertTrue(CanvasViewport.matchesSearch(notable, "感電"));
        assertFalse(CanvasViewport.matchesSearch(keystone, "連鎖"));

        assertTrue(CanvasViewport.matchesSearch(keystone, "旋風斬"));
        assertTrue(CanvasViewport.matchesSearch(notable, "チェインライトニング"));

        assertTrue(CanvasViewport.matchesSearch(keystone, "代償"));
        assertFalse(CanvasViewport.matchesSearch(notable, "代償"));
        assertTrue(CanvasViewport.matchesSearch(keystone, "keystone"));
        assertFalse(CanvasViewport.matchesSearch(notable, "keystone"));

        assertFalse(CanvasViewport.matchesSearch(keystone, ""));
        assertFalse(CanvasViewport.matchesSearch(null, "狂戦士"));
        assertTrue(CanvasViewport.searchNodes(nodes, "   ").isEmpty());
        assertEquals(List.of(keystone), CanvasViewport.searchNodes(nodes, "代償"));
        assertEquals(List.of(notable), CanvasViewport.searchNodes(nodes, "arcane"));

        CameraState focused = CanvasViewport.focusNode(keystone, 1.15f);
        assertEquals(850.0, focused.panX(), 1e-6);
        assertEquals(-420.0, focused.panY(), 1e-6);
        assertEquals(1.15f, focused.zoom(), 1e-6f);

        CameraState clampedFocus = CanvasViewport.focusNode(farMinor, 3.0f);
        assertEquals(-CanvasViewport.PAN_LIMIT, clampedFocus.panX(), 1e-6);
        assertEquals(CanvasViewport.PAN_LIMIT, clampedFocus.panY(), 1e-6);
        assertEquals(CanvasViewport.MAX_ZOOM, clampedFocus.zoom(), 1e-6f);
    }

    @Test
    void roundTrips157NodePoeScaleSnapshotWithin256KbBudget() {
        assertEquals(262_144, CombatTreeProtocolCodec.MAX_S2C_JSON_BYTES);

        List<TreeNodeView> nodes = new ArrayList<>(157);
        nodes.add(
                new TreeNodeView(
                        "core_origin",
                        "global",
                        "COMBAT",
                        "ORIGIN",
                        "#F59E0B",
                        "CORE",
                        "世界樹の核",
                        "全ステータス基準点",
                        "",
                        "",
                        0,
                        0,
                        0,
                        List.of(),
                        "",
                        true,
                        true,
                        false,
                        ""));
        for (int i = 1; i < 157; i++) {
            double angle = (Math.PI * 2.0 * i) / 156.0;
            int ring = 140 + (i % 6) * 165;
            int x = (int) Math.round(Math.cos(angle) * ring);
            int y = (int) Math.round(Math.sin(angle) * ring);
            boolean isKeystone = (i % 19 == 0);
            boolean isNotable = !isKeystone && (i % 5 == 0);
            String tier = isKeystone ? "KEYSTONE" : (isNotable ? "NOTABLE" : "MINOR");
            String drawback = isKeystone ? "防御力-12%" : "";
            String synergy = isKeystone ? "連撃・剛剣" : (isNotable ? "疾風ステップ" : "");
            String parentId = i <= 6 ? "core_origin" : "node_" + (i - 6);
            nodes.add(
                    new TreeNodeView(
                            "node_" + i,
                            "global",
                            i % 2 == 0 ? "COMBAT" : "LIFE",
                            isKeystone ? "BRAVERY" : "ARCANE",
                            isKeystone ? "#EF4444" : "#38BDF8",
                            tier,
                            "星盤ノード_" + i,
                            "攻撃力+" + (i % 12 + 1) + "% / 会心率+" + (i % 5 + 1) + "%",
                            drawback,
                            synergy,
                            isKeystone ? 3 : (isNotable ? 2 : 1),
                            x,
                            y,
                            List.of(parentId),
                            "",
                            i <= 3,
                            i <= 2,
                            i > 3 && i <= 10,
                            i > 10 ? "前提ノード未習得" : "習得可能"));
        }

        TreeSnapshot snapshot =
                new TreeSnapshot(
                        1,
                        true,
                        "global",
                        "warrior",
                        "ウォーリアー",
                        false,
                        18,
                        45,
                        9200L,
                        7,
                        20,
                        3100L,
                        4,
                        12,
                        1500L,
                        "457ノード対応PoE星盤プロトコル",
                        List.of("ルーン効果 [装備中 2]", "+攻撃力+12%", "★星盤コア"),
                        nodes);
        byte[] wire = CombatTreeProtocolCodec.encodeSnapshotS2C(snapshot);
        assertTrue(wire.length <= CombatTreeProtocolCodec.MAX_S2C_JSON_BYTES);

        TreeSnapshot decoded = CombatTreeProtocolCodec.decodeSnapshotS2C(wire);
        assertEquals(157, decoded.nodes().size());
        assertEquals(snapshot, decoded);

        TreeSnapshot stored = CombatRuneTreeState.get().onSnapshotBytes(wire);
        assertEquals(157, stored.nodes().size());
    }

    private static TreeNodeView node(String id, String tier, int x, int y) {
        return new TreeNodeView(
                id,
                "global",
                "COMBAT",
                "BRAVERY",
                "#EF4444",
                tier,
                id,
                "benefit",
                "",
                "",
                1,
                x,
                y,
                List.of(),
                "",
                false,
                false,
                true,
                "");
    }
}
