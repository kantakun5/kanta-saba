package dev.fugu.companion.client.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.raid.RaidUiSnapshot.IncomingInviteInfo;
import dev.fugu.companion.client.raid.RaidUiSnapshot.OnlineCandidateInfo;
import dev.fugu.companion.client.raid.RaidUiSnapshot.PartyMemberInfo;
import dev.fugu.companion.client.raid.RaidUiSnapshot.PersonalStats;
import dev.fugu.companion.client.raid.RaidUiSnapshot.RankingRow;
import dev.fugu.companion.client.raid.RaidUiSnapshot.TierInfo;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class RaidUiProtocolCodecTest {

    private static RaidUiSnapshot sampleSnapshot() {
        List<TierInfo> tiers =
                List.of(
                        new TierInfo(
                                "TIER_1",
                                "T1 廃棄施設",
                                3,
                                600,
                                500L,
                                120,
                                0L,
                                false,
                                "鉄腕ガーディアン",
                                4000L,
                                12000L,
                                245),
                        new TierInfo(
                                "TIER_2",
                                "T2 古書庫",
                                4,
                                780,
                                1500L,
                                180,
                                45L,
                                true,
                                "司書長リッチ",
                                12000L,
                                32000L,
                                0));
        return new RaidUiSnapshot(
                true,
                15L,
                2,
                true,
                125_000L,
                100L,
                "深層探索者",
                false,
                "ACTIVE",
                false,
                "run-42",
                "TIER_2",
                "T2 古書庫",
                312L,
                2,
                true,
                false,
                "TIER_1",
                tiers,
                true,
                true,
                false,
                4,
                List.of(
                        new PartyMemberInfo("uuid-1", "fugubot1", true, true, true),
                        new PartyMemberInfo("uuid-2", "fugubot2", false, false, true)),
                List.of(
                        new IncomingInviteInfo("uuid-3", "LeaderThree", "T3 金庫", 2, 4, 48L)),
                List.of(
                        new OnlineCandidateInfo("uuid-4", "AllyFour", false),
                        new OnlineCandidateInfo("uuid-5", "AllyFive", true)),
                3,
                14_500L,
                false,
                new PersonalStats(12, 9, 2, 1, 7, 180_000L, 42_000L),
                List.of(new RankingRow("TopOne", 33L, "深淵の覇者")),
                List.of(new RankingRow("RichTwo", 155_000L, "黄金猟師")),
                List.of(new RankingRow("BossThree", 28L, "討伐王")),
                "chunks=24 entities=18 tps=20.0",
                "ACTIVE run-42 (2人)",
                List.of("fugubot1", "fugubot2"),
                "査定完了: 3件 (14,500 コイン)",
                "ok");
    }

    @Test
    void s2cSnapshotRoundTripPreservesAllFieldsAndJapaneseText() {
        RaidUiSnapshot orig = sampleSnapshot();
        byte[] wire = RaidUiProtocolCodec.encodeSnapshotS2C(orig);
        assertEquals('F', (char) wire[0]);
        assertEquals('R', (char) wire[1]);
        assertEquals('U', (char) wire[2]);
        assertEquals('1', (char) wire[3]);
        assertEquals(1, Byte.toUnsignedInt(wire[4]));

        RaidUiSnapshot decoded = RaidUiProtocolCodec.decodeSnapshotS2C(wire);
        assertEquals(orig, decoded);
        assertEquals(5, decoded.visibleTabCount());
        assertNotNull(decoded.selectedTierInfo());
        assertEquals("TIER_1", decoded.selectedTierInfo().id());
    }

    @Test
    void closedSnapshotAndNegativeBalanceRoundTripCleanly() {
        RaidUiSnapshot closed = RaidUiSnapshot.closed();
        assertFalse(closed.open());
        assertEquals(4, closed.visibleTabCount());
        assertEquals(-1L, closed.balanceMinor());
        assertNull(closed.selectedTierInfo());

        byte[] wire = RaidUiProtocolCodec.encodeSnapshotS2C(closed);
        RaidUiSnapshot decoded = RaidUiProtocolCodec.decodeSnapshotS2C(wire);
        assertEquals(closed, decoded);
    }

    @Test
    void longAdminLinesAndBossNameSurviveRoundTripWithoutTruncationAndCapsMatchServer() {
        assertEquals(8, RaidUiSnapshot.MAX_TIERS);
        assertEquals(8, RaidUiSnapshot.MAX_PARTY_MEMBERS);
        assertEquals(16, RaidUiSnapshot.MAX_INVITES);
        assertEquals(32, RaidUiSnapshot.MAX_CANDIDATES);
        assertEquals(10, RaidUiSnapshot.MAX_RANKINGS);
        assertEquals(32, RaidUiSnapshot.MAX_PARTICIPANTS);
        assertEquals(512, RaidUiSnapshot.MAX_LINE_CHARS);
        assertEquals(96, RaidUiSnapshot.MAX_BOSS_NAME_CHARS);

        String bossName80 = "B".repeat(80);
        String adminMetrics400 = "M".repeat(400);
        String adminStatus400 = "S".repeat(400);
        RaidUiSnapshot base = sampleSnapshot();
        RaidUiSnapshot longSnap =
                new RaidUiSnapshot(
                        base.open(),
                        base.seq(),
                        base.initialTab(),
                        true,
                        base.balanceMinor(),
                        base.minorPerCoin(),
                        base.rankName(),
                        base.inRaidWorld(),
                        base.runState(),
                        base.runBusy(),
                        base.activeRunId(),
                        base.activeRunTier(),
                        base.activeRunTierName(),
                        base.activeRunRemainingSec(),
                        base.activeRunParticipants(),
                        base.canJoinActiveRun(),
                        base.canCancelWait(),
                        base.selectedTier(),
                        List.of(
                                new TierInfo(
                                        "TIER_4",
                                        "T4 深淵",
                                        5,
                                        900,
                                        5000L,
                                        300,
                                        0L,
                                        true,
                                        bossName80,
                                        30000L,
                                        80000L,
                                        0)),
                        base.inParty(),
                        base.isPartyLeader(),
                        base.partyAllReady(),
                        base.partyMaxMembers(),
                        base.partyMembers(),
                        base.incomingInvites(),
                        base.onlineCandidates(),
                        base.carriedArtifactCount(),
                        base.carriedArtifactCoins(),
                        base.exchangeInFlight(),
                        base.stats(),
                        base.topExtractions(),
                        base.topBestRunCoins(),
                        base.topBossKills(),
                        adminMetrics400,
                        adminStatus400,
                        base.adminParticipantNames(),
                        base.notice(),
                        base.noticeTone());

        byte[] wire = RaidUiProtocolCodec.encodeSnapshotS2C(longSnap);
        RaidUiSnapshot decoded = RaidUiProtocolCodec.decodeSnapshotS2C(wire);
        assertEquals(bossName80, decoded.tiers().get(0).bossName());
        assertEquals(400, decoded.adminMetricsLine().length());
        assertEquals(adminMetrics400, decoded.adminMetricsLine());
        assertEquals(400, decoded.adminStatusLine().length());
        assertEquals(adminStatus400, decoded.adminStatusLine());
    }

    @Test
    void c2sAllEighteenActionsRoundTripAndValidateArgBounds() {
        List<RaidUiAction> actions =
                List.of(
                        RaidUiAction.refresh(),
                        RaidUiAction.close(),
                        RaidUiAction.selectTier("TIER_3"),
                        RaidUiAction.startRun(),
                        RaidUiAction.joinRun(),
                        RaidUiAction.cancelWait(),
                        RaidUiAction.partyCreate(),
                        RaidUiAction.partyLeave(),
                        RaidUiAction.partyReady(),
                        RaidUiAction.partyInvite("fugubot2"),
                        RaidUiAction.partyAccept("uuid-leader"),
                        RaidUiAction.partyKick("uuid-member"),
                        RaidUiAction.sellArtifacts(),
                        RaidUiAction.openClassic(),
                        RaidUiAction.opEnd(),
                        RaidUiAction.opRebuild("123456"),
                        RaidUiAction.opResetCooldown("fugubot1"),
                        RaidUiAction.opGiveSamples());
        assertEquals(18, RaidUiAction.VALID_ACTIONS.size());
        assertEquals(18, actions.size());

        for (RaidUiAction action : actions) {
            assertTrue(action.isValid(), "Expected valid: " + action);
            byte[] wire = RaidUiProtocolCodec.encodeActionC2S(action);
            assertEquals('F', (char) wire[0]);
            assertEquals('R', (char) wire[1]);
            assertEquals('A', (char) wire[2]);
            assertEquals('1', (char) wire[3]);
            assertEquals(1, Byte.toUnsignedInt(wire[4]));
            RaidUiAction decoded = RaidUiProtocolCodec.decodeActionC2S(wire);
            assertEquals(action, decoded);
        }

        RaidUiAction exactMaxArg = RaidUiAction.partyInvite("a".repeat(64));
        assertTrue(exactMaxArg.isValid());
        assertEquals(exactMaxArg, RaidUiProtocolCodec.decodeActionC2S(RaidUiProtocolCodec.encodeActionC2S(exactMaxArg)));

        RaidUiAction tooLongArg = RaidUiAction.partyInvite("a".repeat(65));
        assertFalse(tooLongArg.isValid());
        assertThrows(IllegalArgumentException.class, () -> RaidUiProtocolCodec.encodeActionC2S(tooLongArg));

        RaidUiAction unknown = new RaidUiAction("op_hack", "");
        assertFalse(unknown.isValid());
        assertThrows(IllegalArgumentException.class, () -> RaidUiProtocolCodec.encodeActionC2S(unknown));
    }

    @Test
    void rejectsInvalidMagicVersionUtf8AndPayloadSize() {
        byte[] validS2C = RaidUiProtocolCodec.encodeSnapshotS2C(RaidUiSnapshot.closed());
        byte[] badMagic = validS2C.clone();
        badMagic[0] = 'X';
        assertThrows(IllegalArgumentException.class, () -> RaidUiProtocolCodec.decodeSnapshotS2C(badMagic));

        byte[] badVersion = validS2C.clone();
        badVersion[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> RaidUiProtocolCodec.decodeSnapshotS2C(badVersion));

        byte[] badUtf8 = new byte[] {'F', 'R', 'U', '1', 1, (byte) 0xFF, (byte) 0xFE};
        assertThrows(IllegalArgumentException.class, () -> RaidUiProtocolCodec.decodeSnapshotS2C(badUtf8));

        byte[] arrayRoot = frameRaw(RaidUiProtocolCodec.MAGIC_S2C, "[]");
        assertThrows(IllegalArgumentException.class, () -> RaidUiProtocolCodec.decodeSnapshotS2C(arrayRoot));

        byte[] invalidActionJson = frameRaw(RaidUiProtocolCodec.MAGIC_C2S, "{\"action\":\"bad\",\"arg\":\"\"}");
        assertThrows(IllegalArgumentException.class, () -> RaidUiProtocolCodec.decodeActionC2S(invalidActionJson));
    }

    @Test
    void clientStateEnforcesSequenceGuardAndAlwaysAcceptsCloseOrZeroSeq() {
        RaidUiClientState state = RaidUiClientState.get();
        state.reset();
        try {
            assertFalse(state.latest().open());

            RaidUiSnapshot seq10 = withSeq(sampleSnapshot(), true, 10L);
            state.onSnapshotBytes(RaidUiProtocolCodec.encodeSnapshotS2C(seq10));
            assertEquals(10L, state.latest().seq());
            assertTrue(state.lastReceivedAtMs() > 0L);

            // Stale out-of-order seq=9 is ignored while open
            RaidUiSnapshot seq9 = withSeq(sampleSnapshot(), true, 9L);
            RaidUiSnapshot afterStale = state.onSnapshotBytes(RaidUiProtocolCodec.encodeSnapshotS2C(seq9));
            assertEquals(10L, afterStale.seq());
            assertEquals(10L, state.latest().seq());

            // Newer seq=11 updates state
            RaidUiSnapshot seq11 = withSeq(sampleSnapshot(), true, 11L);
            state.onSnapshotBytes(RaidUiProtocolCodec.encodeSnapshotS2C(seq11));
            assertEquals(11L, state.latest().seq());

            // seq=0 is always accepted
            RaidUiSnapshot seq0 = withSeq(sampleSnapshot(), true, 0L);
            state.onSnapshotBytes(RaidUiProtocolCodec.encodeSnapshotS2C(seq0));
            assertEquals(0L, state.latest().seq());

            // Re-advance to 20, then close with seq=5 (open=false always wins)
            RaidUiSnapshot seq20 = withSeq(sampleSnapshot(), true, 20L);
            state.onSnapshotBytes(RaidUiProtocolCodec.encodeSnapshotS2C(seq20));
            RaidUiSnapshot closed5 = withSeq(RaidUiSnapshot.closed(), false, 5L);
            state.onSnapshotBytes(RaidUiProtocolCodec.encodeSnapshotS2C(closed5));
            assertFalse(state.latest().open());
            assertEquals(5L, state.latest().seq());
        } finally {
            state.reset();
        }
    }

    private static RaidUiSnapshot withSeq(RaidUiSnapshot base, boolean open, long seq) {
        return new RaidUiSnapshot(
                open,
                seq,
                base.initialTab(),
                base.isAdmin(),
                base.balanceMinor(),
                base.minorPerCoin(),
                base.rankName(),
                base.inRaidWorld(),
                base.runState(),
                base.runBusy(),
                base.activeRunId(),
                base.activeRunTier(),
                base.activeRunTierName(),
                base.activeRunRemainingSec(),
                base.activeRunParticipants(),
                base.canJoinActiveRun(),
                base.canCancelWait(),
                base.selectedTier(),
                base.tiers(),
                base.inParty(),
                base.isPartyLeader(),
                base.partyAllReady(),
                base.partyMaxMembers(),
                base.partyMembers(),
                base.incomingInvites(),
                base.onlineCandidates(),
                base.carriedArtifactCount(),
                base.carriedArtifactCoins(),
                base.exchangeInFlight(),
                base.stats(),
                base.topExtractions(),
                base.topBestRunCoins(),
                base.topBossKills(),
                base.adminMetricsLine(),
                base.adminStatusLine(),
                base.adminParticipantNames(),
                base.notice(),
                base.noticeTone());
    }

    private static byte[] frameRaw(int magic, String json) {
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(5 + utf8.length);
        buf.putInt(magic);
        buf.put((byte) 1);
        buf.put(utf8);
        return buf.array();
    }
}
