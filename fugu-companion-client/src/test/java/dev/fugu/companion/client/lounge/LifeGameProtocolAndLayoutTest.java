package dev.fugu.companion.client.lounge;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.companion.client.lounge.LifeGameLayoutMath.CompactLayout;
import dev.fugu.companion.client.lounge.LifeGameLayoutMath.FullLayout;
import dev.fugu.companion.client.lounge.LifeGameSnapshot.NodeView;
import dev.fugu.companion.client.lounge.LifeGameSnapshot.OptionView;
import dev.fugu.companion.client.lounge.LifeGameSnapshot.SeatView;
import dev.fugu.companion.client.lounge.LoungeCardLayoutMath.Rect;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LifeGameProtocolAndLayoutTest {

    @Test
    void fll1RoundTripWithAndWithoutNodesAndFlb1All15Actions() {
        LifeGameSnapshot emptyDecoded =
                LifeGameProtocolCodec.decodeSnapshotS2C(
                        LifeGameProtocolCodec.encodeSnapshotS2C(LifeGameSnapshot.empty()));
        assertEquals(LifeGameSnapshot.empty(), emptyDecoded);

        List<NodeView> nodes = sampleBranchingNodes();
        List<SeatView> seats = sampleSixSeats();
        List<OptionView> options =
                List.of(
                        new OptionView(0, "opt_hunter", "討伐ハンター", "ボス報酬2倍", 0L, true),
                        new OptionView(1, "opt_fisher", "伝説の釣り師", "大物+$20,000", 20_000L, true),
                        new OptionView(2, "opt_raid", "深淵探索者", "遺物査定1.5倍", -15_000L, true),
                        new OptionView(3, "opt_locked", "修行中", "条件未達", 0L, false));

        LifeGameSnapshot fullWithNodes =
                new LifeGameSnapshot(
                        true,
                        "life-01",
                        "3D フグ人生ゲーム",
                        "navy",
                        true,
                        "LONG_68",
                        2,
                        500_000L,
                        false,
                        "BRANCH_CHOICE",
                        7L,
                        42L,
                        15L,
                        0,
                        0,
                        true,
                        8,
                        45,
                        80,
                        123456789L,
                        19,
                        true,
                        false,
                        true,
                        true,
                        16L,
                        1_250_000L,
                        "分岐選択中！",
                        99,
                        "OPEN",
                        "Taro が 8 を出して深淵ルート分岐へ到達！",
                        25_000L,
                        2,
                        true,
                        nodes,
                        seats,
                        options,
                        List.of("[T14] Hanako 給料日 +$36,000", "[T15] Taro 出目 8"),
                        List.of("n0", "n1", "n2", "n3", "n4"));

        byte[] wireWithNodes = LifeGameProtocolCodec.encodeSnapshotS2C(fullWithNodes);
        assertEquals('F', (char) wireWithNodes[0]);
        assertEquals('L', (char) wireWithNodes[1]);
        assertEquals('L', (char) wireWithNodes[2]);
        assertEquals('1', (char) wireWithNodes[3]);
        assertEquals(1, Byte.toUnsignedInt(wireWithNodes[4]));
        assertEquals(fullWithNodes, LifeGameProtocolCodec.decodeSnapshotS2C(wireWithNodes));

        LifeGameSnapshot deltaWithoutNodes =
                new LifeGameSnapshot(
                        true,
                        "life-01",
                        "3D フグ人生ゲーム",
                        "navy",
                        true,
                        "LONG_68",
                        2,
                        500_000L,
                        false,
                        "MOVING",
                        7L,
                        43L,
                        16L,
                        1,
                        0,
                        true,
                        5,
                        0,
                        80,
                        987654321L,
                        24,
                        true,
                        false,
                        false,
                        true,
                        17L,
                        1_250_000L,
                        "Bot が移動中",
                        100,
                        "MOVE",
                        "Hanako が 5 マス進んだ",
                        -5_000L,
                        2,
                        false,
                        List.of(),
                        seats,
                        List.of(),
                        List.of("[T16] Hanako 出目 5"),
                        List.of("n0", "n1"));

        byte[] wireWithoutNodes = LifeGameProtocolCodec.encodeSnapshotS2C(deltaWithoutNodes);
        assertTrue(wireWithoutNodes.length < wireWithNodes.length);
        LifeGameSnapshot decodedDelta = LifeGameProtocolCodec.decodeSnapshotS2C(wireWithoutNodes);
        assertEquals(deltaWithoutNodes, decodedDelta);
        assertFalse(decodedDelta.nodesIncluded());
        assertTrue(decodedDelta.nodes().isEmpty());

        // All 15 FLB1 actions
        String id = "life-01";
        List<LifeGameAction> actions =
                List.of(
                        LifeGameAction.joinSeat(id, 7L, 42L, 15L, 99, 2),
                        LifeGameAction.leaveSeat(id, 7L, 42L, 15L, 99),
                        LifeGameAction.addBot(id, 7L, 42L, 15L, 99, 1),
                        LifeGameAction.removeBot(id, 7L, 42L, 15L, 99, 3),
                        LifeGameAction.setCourse(id, 7L, 42L, 15L, 99, 1),
                        LifeGameAction.setRateTier(id, 7L, 42L, 15L, 99, 4),
                        LifeGameAction.readyToggle(id, 7L, 42L, 15L, 99),
                        LifeGameAction.startMatch(id, 7L, 42L, 15L, 99),
                        LifeGameAction.spinWheel(id, 7L, 42L, 15L, 99),
                        LifeGameAction.chooseBranch(id, 7L, 42L, 15L, 99, 1, "n2b"),
                        LifeGameAction.chooseOption(id, 7L, 42L, 15L, 99, 2),
                        LifeGameAction.goalPredictHighLow(id, 7L, 42L, 15L, 99, true),
                        LifeGameAction.goalPredictHighLow(id, 7L, 42L, 15L, 99, false),
                        LifeGameAction.toggleFastBot(id, 7L, 42L, 15L, 99),
                        LifeGameAction.forfeitMatch(id, 7L, 42L, 15L, 99),
                        LifeGameAction.closeUi(id, 7L, 42L, 15L, 99));
        for (LifeGameAction act : actions) {
            assertTrue(act.isValid(), () -> "Expected valid action: " + act);
            byte[] c2sWire = LifeGameProtocolCodec.encodeActionC2S(act);
            assertEquals('F', (char) c2sWire[0]);
            assertEquals('L', (char) c2sWire[1]);
            assertEquals('B', (char) c2sWire[2]);
            assertEquals('1', (char) c2sWire[3]);
            assertEquals(1, Byte.toUnsignedInt(c2sWire[4]));
            assertEquals(act, LifeGameProtocolCodec.decodeActionC2S(c2sWire));
        }
        assertEquals(1, LifeGameAction.ACT_JOIN_SEAT);
        assertEquals(15, LifeGameAction.ACT_CLOSE_UI);
    }

    @Test
    void rejectsOversizedCorruptCountsAndInvalidUtf8Payloads() throws IOException {
        byte[] validS2c =
                LifeGameProtocolCodec.encodeSnapshotS2C(
                        LifeGameSnapshot.empty().withNodes(sampleBranchingNodes()));
        byte[] validC2s =
                LifeGameProtocolCodec.encodeActionC2S(
                        LifeGameAction.spinWheel("life-01", 1L, 1L, 1L, 1));

        // Oversized S2C & C2S
        byte[] oversizedS2c = new byte[LifeGameProtocolCodec.MAX_S2C_BYTES + 1];
        ByteBuffer.wrap(oversizedS2c)
                .putInt(LifeGameProtocolCodec.S2C_MAGIC)
                .put((byte) LifeGameProtocolCodec.PROTOCOL_VERSION);
        assertThrows(
                IllegalArgumentException.class,
                () -> LifeGameProtocolCodec.decodeSnapshotS2C(oversizedS2c));

        byte[] oversizedC2s = new byte[LifeGameProtocolCodec.MAX_C2S_BYTES + 1];
        ByteBuffer.wrap(oversizedC2s)
                .putInt(LifeGameProtocolCodec.C2S_MAGIC)
                .put((byte) LifeGameProtocolCodec.PROTOCOL_VERSION);
        assertThrows(
                IllegalArgumentException.class,
                () -> LifeGameProtocolCodec.decodeActionC2S(oversizedC2s));

        // Wrong magic / version / trailing / truncated
        byte[] badMagic = validS2c.clone();
        badMagic[0] = 'X';
        assertThrows(
                IllegalArgumentException.class,
                () -> LifeGameProtocolCodec.decodeSnapshotS2C(badMagic));
        assertThrows(
                IllegalArgumentException.class,
                () -> LifeGameProtocolCodec.decodeActionC2S(validS2c));

        byte[] badVer = validC2s.clone();
        badVer[4] = 2;
        assertThrows(
                IllegalArgumentException.class,
                () -> LifeGameProtocolCodec.decodeActionC2S(badVer));

        byte[] trailing = new byte[validC2s.length + 1];
        System.arraycopy(validC2s, 0, trailing, 0, validC2s.length);
        assertThrows(
                IllegalArgumentException.class,
                () -> LifeGameProtocolCodec.decodeActionC2S(trailing));

        byte[] truncated = new byte[validS2c.length - 3];
        System.arraycopy(validS2c, 0, truncated, 0, truncated.length);
        assertThrows(
                IllegalArgumentException.class,
                () -> LifeGameProtocolCodec.decodeSnapshotS2C(truncated));

        // Invalid UTF-8 in C2S installId
        ByteArrayOutputStream badUtf8Out = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(badUtf8Out);
        dos.writeInt(LifeGameProtocolCodec.C2S_MAGIC);
        dos.writeByte(LifeGameProtocolCodec.PROTOCOL_VERSION);
        dos.writeByte(LifeGameAction.ACT_SPIN_WHEEL);
        dos.writeShort(2);
        dos.write(new byte[] {(byte) 0xFF, (byte) 0xFE});
        dos.writeLong(1L);
        dos.writeLong(1L);
        dos.writeLong(1L);
        dos.writeInt(1);
        dos.writeInt(0);
        dos.writeShort(0);
        dos.flush();
        assertThrows(
                IllegalArgumentException.class,
                () -> LifeGameProtocolCodec.decodeActionC2S(badUtf8Out.toByteArray()));

        // Oversized nodeCount (129 > MAX_NODES) & negative nodeCount (-1)
        for (int badNodeCount : new int[] {-1, LifeGameProtocolCodec.MAX_NODES + 1}) {
            byte[] crafted = craftS2cHeaderWithNodeCount(badNodeCount);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> LifeGameProtocolCodec.decodeSnapshotS2C(crafted));
        }

        // Invalid actions
        assertFalse(LifeGameAction.joinSeat("life-01", 1, 1, 1, 1, 6).isValid());
        assertFalse(LifeGameAction.addBot("life-01", 1, 1, 1, 1, 3).isValid());
        assertFalse(LifeGameAction.setCourse("life-01", 1, 1, 1, 1, 2).isValid());
        assertFalse(LifeGameAction.setRateTier("life-01", 1, 1, 1, 1, 5).isValid());
        assertFalse(new LifeGameAction(99, "life-01", 1, 1, 1, 1, 0, "").isValid());
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        LifeGameProtocolCodec.encodeActionC2S(
                                LifeGameAction.setRateTier("life-01", 1, 1, 1, 1, 9)));
    }

    @Test
    void clientStateCachesNodesPerBoardRevisionRestoresOnDeltaAndGuardsAutoOpen() {
        LifeGameClientState state = LifeGameClientState.get();
        state.clear();
        long v0 = state.version();
        assertEquals(LifeGameSnapshot.empty(), state.current());

        List<NodeView> rev1Nodes = sampleBranchingNodes();
        LifeGameSnapshot fullRev1 =
                new LifeGameSnapshot(
                        true,
                        "life-01",
                        "Fugu Life",
                        "green",
                        true,
                        "SHORT_36",
                        0,
                        0L,
                        true,
                        "TURN_READY",
                        1L,
                        1L,
                        1L,
                        0,
                        0,
                        true,
                        0,
                        0,
                        0,
                        0L,
                        25,
                        false,
                        false,
                        true,
                        false,
                        0L,
                        0L,
                        "Open",
                        1,
                        "OPEN",
                        "",
                        0L,
                        1,
                        true,
                        rev1Nodes,
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());
        state.onSnapshotBytes(LifeGameProtocolCodec.encodeSnapshotS2C(fullRev1));
        assertEquals(v0 + 1, state.version());
        assertEquals(rev1Nodes, state.current().nodes());

        // Delta packet with nodesIncluded=false for boardRevision=1 must auto-restore cached nodes
        LifeGameSnapshot deltaRev1 =
                new LifeGameSnapshot(
                        true,
                        "life-01",
                        "Fugu Life",
                        "green",
                        true,
                        "SHORT_36",
                        0,
                        0L,
                        true,
                        "SPINNING",
                        1L,
                        2L,
                        1L,
                        0,
                        0,
                        true,
                        7,
                        10,
                        80,
                        555L,
                        20,
                        false,
                        false,
                        false,
                        false,
                        0L,
                        0L,
                        "Spinning",
                        2,
                        "SPIN",
                        "7!",
                        0L,
                        1,
                        false,
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());
        LifeGameSnapshot resolved = state.onSnapshotBytes(LifeGameProtocolCodec.encodeSnapshotS2C(deltaRev1));
        assertFalse(resolved.nodesIncluded());
        assertEquals(rev1Nodes, resolved.nodes());
        assertEquals(rev1Nodes, state.current().nodes());
        assertEquals(v0 + 2, state.version());

        // Different boardRevision=2 with no cache yet keeps nodes empty until sent
        LifeGameSnapshot deltaRev2 =
                new LifeGameSnapshot(
                        true,
                        "life-01",
                        "Fugu Life",
                        "green",
                        true,
                        "LONG_68",
                        0,
                        0L,
                        true,
                        "LOBBY",
                        2L,
                        1L,
                        0L,
                        -1,
                        0,
                        false,
                        0,
                        0,
                        0,
                        0L,
                        0,
                        false,
                        true,
                        false,
                        false,
                        0L,
                        0L,
                        "Course changed",
                        3,
                        "COURSE",
                        "",
                        0L,
                        2,
                        false,
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());
        state.onSnapshotBytes(LifeGameProtocolCodec.encodeSnapshotS2C(deltaRev2));
        assertTrue(state.current().nodes().isEmpty());

        // clear() resets snapshot and board node cache
        state.clear();
        assertEquals(LifeGameSnapshot.empty(), state.current());
        assertTrue(state.cachedNodesForRevision(1).isEmpty());
        state.onSnapshotBytes(LifeGameProtocolCodec.encodeSnapshotS2C(deltaRev1));
        assertTrue(state.current().nodes().isEmpty());
        state.clear();

        // Auto-open helper
        assertTrue(LifeGameClientState.shouldAutoOpenLifeGame("OPEN"));
        assertTrue(LifeGameClientState.shouldAutoOpenLifeGame(" open "));
        assertFalse(LifeGameClientState.shouldAutoOpenLifeGame(null));
        assertFalse(LifeGameClientState.shouldAutoOpenLifeGame(""));
        assertFalse(LifeGameClientState.shouldAutoOpenLifeGame("SPIN"));
        assertFalse(LifeGameClientState.shouldAutoOpenLifeGame("MOVING"));
        assertFalse(LifeGameClientState.shouldAutoOpenLifeGame("SETTLEMENT"));
    }

    @Test
    void layoutMathFullAndCompactNoOverlapsAndCenterOpennessAndReachableBfs() {
        int[][] resolutions = {
            {640, 360},
            {480, 270},
            {427, 240},
            {320, 200}
        };

        for (int[] res : resolutions) {
            int sw = res[0];
            int sh = res[1];
            String ctx = sw + "x" + sh;

            FullLayout full = LifeGameLayoutMath.computeFullLayout(sw, sh);
            Rect screen = new Rect(0, 0, sw, sh);
            Rect panel = full.panel();
            assertTrue(screen.containsRect(panel), "panel escapes screen@" + ctx);
            assertTrue(panel.x() > 0 && panel.y() > 0 && panel.right() < sw && panel.bottom() < sh,
                    "panel must keep 4-sided world margin@" + ctx);

            if (sw >= 480 && sh >= 270) {
                assertEquals(460, panel.w());
                assertEquals(264, panel.h());
                assertEquals(122, full.leftDock().w());
                assertEquals(4, full.rightShelf().x() - full.leftDock().right());
                assertTrue(full.rightShelf().w() >= 334);
            }

            assertNoOverlapsContained(
                    panel, List.of(full.leftDock(), full.rightShelf()), "topCols@" + ctx);

            assertNoOverlapsContained(
                    full.leftDock(),
                    List.of(
                            full.backToMenuBtn(),
                            full.courseRatePill(),
                            full.seatListArea(),
                            full.miniWheelArea(),
                            full.spinPrimaryBtn()),
                    "leftDock@" + ctx);
            assertNoOverlapsContained(
                    full.seatListArea(), full.seatRows(6), "seatRows@" + ctx);

            assertNoOverlapsContained(
                    full.rightShelf(),
                    List.of(full.tabBar(), full.contentWell(), full.actionBar()),
                    "rightShelf@" + ctx);

            assertEquals(4, full.tabButtons().size());
            List<Rect> tabBarItems = new java.util.ArrayList<>(full.tabButtons());
            tabBarItems.add(full.compactToggleBtn());
            tabBarItems.add(full.closeBtn());
            assertNoOverlapsContained(full.tabBar(), tabBarItems, "tabBar@" + ctx);

            assertNoOverlapsContained(
                    full.actionBar(),
                    List.of(full.timerBar(), full.choiceArea(), full.fastBotToggleBtn()),
                    "actionBar@" + ctx);
            assertNoOverlapsContained(
                    full.choiceArea(), full.choiceButtons(3), "choiceButtons@" + ctx);

            // Compact mode
            CompactLayout compact = LifeGameLayoutMath.computeCompactLayout(sw, sh);
            assertTrue(screen.containsRect(compact.panel()), "compact panel escapes@" + ctx);
            assertNoOverlapsContained(
                    compact.panel(),
                    List.of(
                            compact.miniWheel(),
                            compact.seatStrip(),
                            compact.expandButton(),
                            compact.actionButtonsArea()),
                    "compact@" + ctx);
            assertNoOverlapsContained(
                    compact.actionButtonsArea(), compact.actionButtons(3), "compactBtns@" + ctx);

            if (sw >= 427 && sh >= 240) {
                double opaqueRatio = LifeGameLayoutMath.opaqueAreaRatio(sw, sh);
                assertTrue(
                        opaqueRatio <= 0.25,
                        "Expected >=75% open center at " + ctx + ", got opaqueRatio=" + opaqueRatio);
                assertTrue(
                        compact.panel().y() > sh / 2,
                        "Compact bar must stay below screen center@" + ctx);
            }
        }

        // Wheel kinematics convergence for 1..10
        for (int roll = 1; roll <= 10; roll++) {
            double finalAngle = LifeGameLayoutMath.computeWheelAngleDeg(roll, 777L, 1.0f);
            double expected = LifeGameLayoutMath.sectorAngleDeg(roll);
            assertEquals(expected, finalAngle, 1e-6);
        }
        assertTrue(Double.isFinite(LifeGameLayoutMath.computeWheelAngleDeg(5, 1L, Float.NaN)));

        // Branching + cyclic BFS reachability for 1..10 steps
        List<NodeView> nodes = sampleBranchingNodes();
        Set<String> step1to2 = LifeGameLayoutMath.computeReachableNodeIds(nodes, "n0", 1, 2);
        assertEquals(Set.of("n1", "n2a", "n2b"), step1to2);

        Set<String> step1to10 = LifeGameLayoutMath.computeReachableNodeIds(nodes, "n0", 1, 10);
        assertTrue(step1to10.containsAll(List.of("n1", "n2a", "n2b", "n3", "n4")));
        assertTrue(step1to10.contains("n0")); // cycle n4 -> n0

        assertTrue(LifeGameLayoutMath.computeReachableNodeIds(nodes, "missing", 1, 10).isEmpty());
    }

    private static List<NodeView> sampleBranchingNodes() {
        return List.of(
                new NodeView("n0", 0.1f, 0.5f, "START", "S", "スタート", List.of("n1")),
                new NodeView("n1", 0.25f, 0.5f, "BRANCH", "B", "分岐", List.of("n2a", "n2b")),
                new NodeView("n2a", 0.45f, 0.3f, "PAYDAY", "P", "給料日", List.of("n3")),
                new NodeView("n2b", 0.45f, 0.7f, "RAID", "R", "深淵", List.of("n3")),
                new NodeView("n3", 0.65f, 0.5f, "EVENT", "E", "イベント", List.of("n4")),
                new NodeView("n4", 0.85f, 0.5f, "GOAL", "G", "ゴール", List.of("n0")));
    }

    private static List<SeatView> sampleSixSeats() {
        String[] colors = {"red", "blue", "yellow", "green", "purple", "white"};
        List<SeatView> seats = new java.util.ArrayList<>(6);
        for (int i = 0; i < 6; i++) {
            boolean bot = i >= 2;
            seats.add(
                    new SeatView(
                            i,
                            true,
                            !bot,
                            bot,
                            bot ? "STEADY" : "",
                            "Player" + i,
                            colors[i],
                            true,
                            true,
                            false,
                            i == 0,
                            i == 0 ? 1 : 0,
                            "n" + (i % 5),
                            100_000L + i * 10_000L,
                            i % 2,
                            "HUNTER",
                            "討伐ハンター",
                            "熟練",
                            i % 2 == 0,
                            i % 3,
                            i == 0 ? List.of("チビ狼", "黄金フグ") : List.of("チビ猫"),
                            Math.min(6, 1 + i),
                            30_000L * i,
                            120_000L + i * 15_000L,
                            (i - 2) * 500L,
                            (i - 2) * 500L,
                            i == 0,
                            i % 2 == 0));
        }
        return List.copyOf(seats);
    }

    private static byte[] craftS2cHeaderWithNodeCount(int nodeCount) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeInt(LifeGameProtocolCodec.S2C_MAGIC);
        out.writeByte(LifeGameProtocolCodec.PROTOCOL_VERSION);
        out.writeBoolean(true);
        LifeGameProtocolCodec.writeStr(out, "life-01");
        LifeGameProtocolCodec.writeStr(out, "Title");
        LifeGameProtocolCodec.writeStr(out, "green");
        out.writeBoolean(true);
        LifeGameProtocolCodec.writeStr(out, "SHORT_36");
        out.writeInt(0);
        out.writeLong(0L);
        out.writeBoolean(true);
        LifeGameProtocolCodec.writeStr(out, "LOBBY");
        out.writeLong(1L);
        out.writeLong(1L);
        out.writeLong(0L);
        out.writeInt(-1);
        out.writeInt(0);
        out.writeBoolean(false);
        out.writeInt(0);
        out.writeInt(0);
        out.writeInt(0);
        out.writeLong(0L);
        out.writeInt(0);
        out.writeBoolean(false);
        out.writeBoolean(false);
        out.writeBoolean(false);
        out.writeBoolean(false);
        out.writeLong(0L);
        out.writeLong(0L);
        LifeGameProtocolCodec.writeStr(out, "");
        out.writeInt(0);
        LifeGameProtocolCodec.writeStr(out, "");
        LifeGameProtocolCodec.writeStr(out, "");
        out.writeLong(0L);
        out.writeInt(1);
        out.writeBoolean(true); // nodesIncluded
        out.writeShort(nodeCount);
        out.flush();
        return baos.toByteArray();
    }

    private static void assertNoOverlapsContained(Rect container, List<Rect> items, String context) {
        for (int i = 0; i < items.size(); i++) {
            final int idx = i;
            Rect a = items.get(i);
            assertFalse(a.isEmpty(), () -> "Empty rect at " + idx + " in " + context);
            assertTrue(
                    container.containsRect(a),
                    () -> "Rect " + idx + " " + a + " escapes " + container + " in " + context);
            for (int j = i + 1; j < items.size(); j++) {
                final int jdx = j;
                Rect b = items.get(j);
                assertFalse(
                        a.intersects(b),
                        () -> "Rect " + idx + " " + a + " overlaps " + jdx + " " + b + " in " + context);
            }
        }
    }
}
