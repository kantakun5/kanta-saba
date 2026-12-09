package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.raid.RaidUiWireCodec.Action;
import dev.fugu.raid.RaidUiWireCodec.IncomingInviteInfo;
import dev.fugu.raid.RaidUiWireCodec.OnlineCandidateInfo;
import dev.fugu.raid.RaidUiWireCodec.PartyMemberInfo;
import dev.fugu.raid.RaidUiWireCodec.PlayerStatsInfo;
import dev.fugu.raid.RaidUiWireCodec.RankingRowInfo;
import dev.fugu.raid.RaidUiWireCodec.Snapshot;
import dev.fugu.raid.RaidUiWireCodec.TierInfo;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

final class RaidUiWireCodecTest {
    @Test
    void s2cSnapshotRoundTripPreservesAllFields() {
        Snapshot original =
                new Snapshot(
                        true,
                        42L,
                        2,
                        true,
                        125_000L,
                        100L,
                        "深淵の探索者",
                        false,
                        "ACTIVE",
                        true,
                        "run-42",
                        "TIER_2",
                        "Tier 2",
                        485L,
                        3,
                        true,
                        false,
                        "TIER_3",
                        List.of(
                                new TierInfo(
                                        "TIER_1",
                                        "Tier 1",
                                        2,
                                        600,
                                        0L,
                                        0,
                                        0L,
                                        false,
                                        "ボス1",
                                        500L,
                                        1500L,
                                        195),
                                new TierInfo(
                                        "TIER_3",
                                        "Tier 3",
                                        4,
                                        900,
                                        2500L,
                                        300,
                                        45L,
                                        true,
                                        "深淵の守護者",
                                        2000L,
                                        8000L,
                                        0)),
                        true,
                        true,
                        false,
                        4,
                        List.of(
                                new PartyMemberInfo("uuid-1", "Alice", true, true, true),
                                new PartyMemberInfo("uuid-2", "Bob", false, false, true)),
                        List.of(
                                new IncomingInviteInfo(
                                        "uuid-3", "Carol", "Tier 2", 2, 4, 53L)),
                        List.of(
                                new OnlineCandidateInfo("uuid-4", "Dave", true),
                                new OnlineCandidateInfo("uuid-5", "Eve", false)),
                        7,
                        3_400L,
                        true,
                        new PlayerStatsInfo(12, 9, 2, 1, 5, 45_000L, 9_800L),
                        List.of(new RankingRowInfo("Alice", 9L, "深淵の探索者")),
                        List.of(new RankingRowInfo("Bob", 12_000L, "ベテラン")),
                        List.of(new RankingRowInfo("Carol", 7L, "熟練")),
                        "metrics=ok gen=3",
                        "world=fugu_raid built=true",
                        List.of("Alice", "Bob"),
                        "準備完了しました",
                        "ok");

        byte[] encoded = RaidUiWireCodec.encodeSnapshotS2C(original);
        Snapshot decoded = RaidUiWireCodec.decodeSnapshotS2C(encoded);
        assertEquals(original, decoded);
    }

    @Test
    void nonAdminSnapshotStripsAdminFieldsAndClampsAdminTab() {
        Snapshot nonAdmin =
                new Snapshot(
                        true,
                        1L,
                        4,
                        false,
                        500L,
                        100L,
                        "見習い",
                        false,
                        "IDLE",
                        false,
                        "",
                        "",
                        "",
                        0L,
                        0,
                        false,
                        false,
                        "TIER_1",
                        List.of(),
                        false,
                        false,
                        false,
                        4,
                        List.of(),
                        List.of(),
                        List.of(),
                        0,
                        0L,
                        false,
                        PlayerStatsInfo.empty(),
                        List.of(),
                        List.of(),
                        List.of(),
                        "secret-metrics",
                        "secret-status",
                        List.of("SecretPlayer"),
                        "ok",
                        "info");

        assertEquals(0, nonAdmin.initialTab());
        assertEquals("", nonAdmin.adminMetricsLine());
        assertEquals("", nonAdmin.adminStatusLine());
        assertTrue(nonAdmin.adminParticipantNames().isEmpty());

        byte[] encoded = RaidUiWireCodec.encodeSnapshotS2C(nonAdmin);
        String rawJson = new String(encoded, RaidUiWireCodec.HEADER_BYTES, encoded.length - RaidUiWireCodec.HEADER_BYTES, StandardCharsets.UTF_8);
        assertFalse(rawJson.contains("secret-metrics"));
        assertFalse(rawJson.contains("secret-status"));
        assertFalse(rawJson.contains("SecretPlayer"));
    }

    @Test
    void c2sSupportsEveryAllowedActionAndStripsControlChars() {
        for (String act : RaidUiWireCodec.VALID_ACTIONS) {
            Action input = new Action(act, "arg-" + act);
            byte[] framed = RaidUiWireCodec.encodeActionC2S(input);
            Action decoded = RaidUiWireCodec.decodeActionC2S(framed);
            assertEquals(act, decoded.action());
            assertEquals("arg-" + act, decoded.arg());
        }

        Action withControls = new Action("party_invite", "  Alice\u0000\u0007\n  ");
        assertEquals("Alice", withControls.arg());
        assertTrue(withControls.isValid());
    }

    @Test
    void rejectsInvalidActionLengthMagicVersionAndCorruptPayloads() {
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidUiWireCodec.encodeActionC2S(new Action("evil_action", "")));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidUiWireCodec.encodeActionC2S(new Action("party_invite", "x".repeat(65))));

        byte[] validC2s = RaidUiWireCodec.encodeActionC2S(new Action("refresh", ""));
        byte[] badMagic = validC2s.clone();
        badMagic[0] = 'X';
        assertThrows(IllegalArgumentException.class, () -> RaidUiWireCodec.decodeActionC2S(badMagic));

        byte[] badVersion = validC2s.clone();
        badVersion[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> RaidUiWireCodec.decodeActionC2S(badVersion));

        byte[] truncated = new byte[] {0x46, 0x52, 0x41, 0x31, 1}; // no JSON body
        assertThrows(IllegalArgumentException.class, () -> RaidUiWireCodec.decodeActionC2S(truncated));

        byte[] oversized = new byte[RaidUiWireCodec.MAX_C2S_BYTES + 1];
        ByteBuffer.wrap(oversized).putInt(RaidUiWireCodec.MAGIC_C2S).put((byte) 1);
        assertThrows(IllegalArgumentException.class, () -> RaidUiWireCodec.decodeActionC2S(oversized));

        byte[] nonObjectJson =
                ByteBuffer.allocate(5 + 2)
                        .putInt(RaidUiWireCodec.MAGIC_C2S)
                        .put((byte) 1)
                        .put("[]".getBytes(StandardCharsets.UTF_8))
                        .array();
        assertThrows(IllegalArgumentException.class, () -> RaidUiWireCodec.decodeActionC2S(nonObjectJson));
    }
}
