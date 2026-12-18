package dev.fugu.life.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LifeWireCodecTest {
    static final String GOLDEN_1_FLK_SWITCH =
            "464C4B3101010000000000000001000000000000000100057265712D310000000000000000000000000000000000000A323032362D31322D313302000300";
    static final String GOLDEN_2A1_STATE_PAGE_1 =
            "464C46310101000000000000000100000000000000010000000000000003000000020002010022000A323032362D31322D313301020003000000000016E36000000000000000000000060008010000FF00000000";
    static final String GOLDEN_2A2_STATE_PAGE_2 =
            "464C463101010000000000000001000000000000000100000000000000030001000200020201190700000A02000000000000006400000000000001DB00000000000009EC0100000000000000000000010100010100000000000000000000000000000078000000000000000000000000000000000000000002000101000000000000000000000000000000780000000000000000000000000000000000000000030001010000000000000000000000000000007800000000000000000100000000000000000000010400010100000000000000000000000000000078000000000000000000000000000000000000000005000101000000000000000000000000000000780000000000000000000000000000000000000000060001010000000000000000000000000000007800000000000000000000000000000000000000000300BE00FF03000A323032362D31322D3133000000000C625F6D696E65725F636F616C000000010000000000000001000000030000000A00000000000186A0000000FA00000A323032362D31322D3133010103000E695F736D6974685F7265706169720000000100000000000000000000000000000005000000000003D0900000025800000A323032362D31322D3133020204000B655F616C63685F6272657700000001000000000000000000000000000000030000000000061A80000004B000";
    static final String GOLDEN_2B_ACTION_RESULT =
            "464C463101020000000000000001000000000000000100057265712D310100024F4B000000000000000100";
    static final String GOLDEN_2C_CONSENT_STATUS =
            "464C46310104000000000000000100000000000000010005636F6E2D31000000000000000100000000000000010000000000004000800000000000000100000000000040008000000000000002030207000000000000000102000001A26CB375300000000000000000";
    static final String GOLDEN_3A_HUD_SNAPSHOT =
            "464C483101010000000000000001000000000000000100000000000000010100000A000000000000006400000000000001DB01000100003A980000AFC8000102000000000000000014";
    static final String GOLDEN_3B_HUD_DELTA =
            "464C483101020000000000000001000000000000000100000000000000010000000000000002020100010000000000000000";
    static final String GOLDEN_3C_HUD_DELTA_PINNED =
            "464C483101020000000000000001000000000000000100000000000000020000000000000003040100000000030000000A00";
    static final String GOLDEN_4_WAND_GHOST =
            "464C5631010200000000000000010000000000000001000000000000000100000000000000000000000000000001000007D00000020000000A00000040FFFFFFFB000000000B00000040FFFFFFFB01";

    static byte[] hexToBytes(String hex) {
        return HexFormat.of().parseHex(hex);
    }

    static byte[] goldenBytes(String hex) {
        return hexToBytes(hex);
    }

    static LifeWireCodec.SwitchMainJobs goldenSwitch() {
        return LifeWireCodec.SwitchMainJobs.free(1L, 1L, "req-1", 0L, "2026-12-13", List.of(0, 3));
    }

    static LifeWireCodec.StatePage goldenStatePage1() {
        var profile = new LifeWireCodec.ProfileHeader("2026-12-13", true, List.of(0, 3),
                1_500_000L, 0L, 0, false);
        var settings = new LifeWireCodec.SettingsAndFlags(true, 0, false, -1, 0L);
        return new LifeWireCodec.StatePage(1L, 1L, 3L, 0, 2, List.of(
                new LifeWireCodec.SectionEntry(1, profile),
                new LifeWireCodec.SectionEntry(6, settings)));
    }

    static LifeWireCodec.StatePage goldenStatePage2() {
        List<LifeWireCodec.JobProgressRow> rows = new java.util.ArrayList<>();
        for (int job = 0; job <= 6; job++) {
            boolean main = job == 0 || job == 3;
            if (job == 0) {
                rows.add(new LifeWireCodec.JobProgressRow(0, 10, 2, 100L, 475L, 2540L, true, 0, 0, false, 1L));
            } else {
                rows.add(new LifeWireCodec.JobProgressRow(job, 1, 1, 0L, 120L, 0L, main, 0, 0, false,
                        main ? 1L : 0L));
            }
        }
        var jobs = new LifeWireCodec.JobProgressList(rows);
        var quests = new LifeWireCodec.QuestList(false, -1, List.of(
                new LifeWireCodec.QuestRow("2026-12-13", 0, 0, 0, "b_miner_coal", 1, 1L, 3, 10, 100_000L, 250, 0),
                new LifeWireCodec.QuestRow("2026-12-13", 1, 1, 3, "i_smith_repair", 1, 0L, 0, 5, 250_000L, 600, 0),
                new LifeWireCodec.QuestRow("2026-12-13", 2, 2, 4, "e_alch_brew", 1, 0L, 0, 3, 400_000L, 1_200, 0)));
        return new LifeWireCodec.StatePage(1L, 1L, 3L, 1, 2, List.of(
                new LifeWireCodec.SectionEntry(2, jobs),
                new LifeWireCodec.SectionEntry(3, quests)));
    }

    static LifeWireCodec.ActionResult goldenActionResult() {
        return new LifeWireCodec.ActionResult(1L, 1L, "req-1", 1, "OK", 1L, false, null);
    }

    static LifeWireCodec.ConsentStatus goldenConsentStatus() {
        return new LifeWireCodec.ConsentStatus(1L, 1L, "con-1", 1L, 1L,
                UUID.fromString("00000000-0000-4000-8000-000000000001"),
                UUID.fromString("00000000-0000-4000-8000-000000000002"),
                3, 2, 7, 1L, 2, 1_797_120_030_000L, 0L);
    }

    static LifeWireCodec.HudSnapshot goldenHudSnapshot() {
        return new LifeWireCodec.HudSnapshot(1L, 1L, 1L,
                List.of(new LifeWireCodec.MainJobEntry(0, 10, 100L, 475L)),
                List.of(new LifeWireCodec.CooldownEntry(0, 1, 15_000, 45_000)),
                false, null,
                List.of(new LifeWireCodec.FloatEntry(2, 0, 20L)));
    }

    static LifeWireCodec.HudDelta goldenHudDeltaDelete() {
        return new LifeWireCodec.HudDelta(1L, 1L, 1L, 2L, 0x02, null,
                List.of(new LifeWireCodec.CooldownEntry(0, 1, 0, 0)), null, null, null);
    }

    static LifeWireCodec.HudDelta goldenHudDeltaPinned() {
        return new LifeWireCodec.HudDelta(1L, 1L, 2L, 3L, 0x04, null, null,
                Boolean.TRUE, new LifeWireCodec.PinnedQuest(0, 3, 10, 0), null);
    }

    static LifeWireCodec.WandGhost goldenWandGhost() {
        return new LifeWireCodec.WandGhost(1L, 1L, 1L, UUID.fromString("00000000-0000-0000-0000-000000000001"),
                2000, 0, List.of(
                        new LifeWireCodec.WandCell(10, 64, -5, 0),
                        new LifeWireCodec.WandCell(11, 64, -5, 1)));
    }

    private static void assertGolden(byte[] golden, int expectedLength, LifeWireCodec.WireMessage expected) {
        assertEquals(expectedLength, golden.length);
        assertEquals(expected, LifeWireCodec.decode(golden));
        assertArrayEquals(golden, LifeWireCodec.encode(expected));
        assertArrayEquals(golden, LifeWireCodec.encode(LifeWireCodec.decode(golden)));
    }

    private static void assertReject(String reasonCode, byte[] frame) {
        LifeWireCodec.WireFormatException ex = assertThrows(LifeWireCodec.WireFormatException.class,
                () -> LifeWireCodec.decode(frame));
        assertEquals(reasonCode, ex.reasonCode());
    }

    @Test
    void golden1FlkSwitch62Bytes() {
        assertGolden(goldenBytes(GOLDEN_1_FLK_SWITCH), 62, goldenSwitch());
    }

    @Test
    void golden2a1StatePage84Bytes() {
        assertGolden(goldenBytes(GOLDEN_2A1_STATE_PAGE_1), 84, goldenStatePage1());
    }

    @Test
    void golden2a2StatePage513Bytes() {
        assertGolden(goldenBytes(GOLDEN_2A2_STATE_PAGE_2), 513, goldenStatePage2());
    }

    @Test
    void golden2bActionResult43Bytes() {
        assertGolden(goldenBytes(GOLDEN_2B_ACTION_RESULT), 43, goldenActionResult());
    }

    @Test
    void golden2cConsentStatus105Bytes() {
        assertGolden(goldenBytes(GOLDEN_2C_CONSENT_STATUS), 105, goldenConsentStatus());
    }

    @Test
    void golden3aHudSnapshot73BytesCrossFieldSameJob() {
        // MINER appears in mains, cooldowns and floats simultaneously: must be accepted.
        assertGolden(goldenBytes(GOLDEN_3A_HUD_SNAPSHOT), 73, goldenHudSnapshot());
    }

    @Test
    void golden3bHudDelta50Bytes() {
        assertGolden(goldenBytes(GOLDEN_3B_HUD_DELTA), 50, goldenHudDeltaDelete());
    }

    @Test
    void golden3cHudDeltaPinned50Bytes() {
        assertGolden(goldenBytes(GOLDEN_3C_HUD_DELTA_PINNED), 50, goldenHudDeltaPinned());
    }

    @Test
    void golden4WandGhost79Bytes() {
        assertGolden(goldenBytes(GOLDEN_4_WAND_GHOST), 79, goldenWandGhost());
    }

    @Test
    void otherMessageTypesRoundTrip() {
        UUID caster = UUID.fromString("00000000-0000-4000-8000-000000000001");
        UUID other = UUID.fromString("00000000-0000-4000-8000-000000000002");
        List<LifeWireCodec.WireMessage> messages = List.of(
                LifeWireCodec.SwitchMainJobs.paid(1L, 1L, "req-p", 3L, 9_999L, "2026-12-13",
                        List.of(3, 0), "quote-1", 100_000L, 1_800_000_000_000L),
                new LifeWireCodec.AssignSkill(1L, 1L, "req-a", 3L, 0L, 3, 2, 1),
                new LifeWireCodec.CastSkill(1L, 1L, "cast-1", 3L, 0L, 3, 2, 7, 1L,
                        true, other, true, "con-1", 1L, 1L),
                new LifeWireCodec.CastSkill(1L, 1L, "cast-2", 3L, 0L, 0, 1, 0, 0L,
                        false, null, false, null, 0L, 0L),
                new LifeWireCodec.ConsentResponse(1L, 1L, "resp-1", 0L, 0L, "con-1", 1L, 1L, 1),
                new LifeWireCodec.QuestClaim(1L, 1L, "req-q", 4L, 0L, "2026-12-13", 0, 1, 1L),
                new LifeWireCodec.QuestReroll(1L, 1L, "req-r", 4L, 0L, "2026-12-13", 1, 1, 0L, true),
                new LifeWireCodec.QuestBonusQuery(1L, 1L, "req-b", 0L, 0L, "2026-12-13"),
                new LifeWireCodec.MilestoneClaim(1L, 1L, "req-m", 4L, 0L, 0, 10),
                new LifeWireCodec.ToggleSetting(1L, 1L, "req-t", 4L, 0L, 4, -1),
                new LifeWireCodec.SyncStateRequest(1L, 1L, "sync-1", 0L, 0L, 1),
                new LifeWireCodec.ActionResult(1L, 1L, "req-x", 3, "REJECTED", 4L, true, "hello"),
                new LifeWireCodec.ConsentPrompt(1L, 1L, 1L, 1L, "con-2", 2L, 3L, caster, other,
                        0, 1, 1, 5L, 2, "item:fingerprint:x", "a".repeat(64), 1_800_000_000_000L),
                new LifeWireCodec.ConsentStatus(1L, 1L, "con-2", 2L, 3L, caster, other,
                        0, 1, 1, 5L, 8, 1_800_000_000_000L, 1_800_000_060_000L),
                new LifeWireCodec.HudClear(1L, 1L, 9L, 2),
                new LifeWireCodec.SonarPoints(1L, 1L, 4L, UUID.fromString("00000000-0000-0000-0000-000000000009"),
                        15_000, List.of(new LifeWireCodec.SonarPoint(-1, 64, 2, 3))),
                new LifeWireCodec.VfxClear(1L, 1L, 5L, 0));
        for (LifeWireCodec.WireMessage message : messages) {
            byte[] encoded = LifeWireCodec.encode(message);
            assertEquals(message, LifeWireCodec.decode(encoded), message.getClass().getSimpleName());
            assertArrayEquals(encoded, LifeWireCodec.encode(LifeWireCodec.decode(encoded)));
        }
    }

    @Test
    void statePageSections4And5RoundTrip() {
        var bonus = new LifeWireCodec.QuestBonusStatus("2026-12-13", 0, 250_000L, 500, 1);
        var milestones = new LifeWireCodec.MilestoneList(List.of(
                new LifeWireCodec.MilestoneRow(0, 10, 150_000L, 1),
                new LifeWireCodec.MilestoneRow(0, 25, 350_000L, 0)));
        var page = new LifeWireCodec.StatePage(2L, 3L, 4L, 0, 1, List.of(
                new LifeWireCodec.SectionEntry(4, bonus),
                new LifeWireCodec.SectionEntry(5, milestones)));
        assertEquals(page, LifeWireCodec.decode(LifeWireCodec.encode(page)));
    }

    // ---- Reject vectors on GOLDEN 1 (spec 3.6.4 items 1-11) ----

    @Test
    void rejectBadMagic() {
        byte[] frame = goldenBytes(GOLDEN_1_FLK_SWITCH);
        frame[2] = 0x41; // FLK1 -> FLA1
        assertReject(LifeWireCodec.REJECT_BAD_MAGIC, frame);
    }

    @Test
    void rejectUnsupportedVersion() {
        byte[] frame = goldenBytes(GOLDEN_1_FLK_SWITCH);
        frame[4] = 0x02;
        assertReject(LifeWireCodec.REJECT_UNSUPPORTED_VERSION, frame);
    }

    @Test
    void rejectUnknownMsgTypeDelegatedBand() {
        byte[] frame = goldenBytes(GOLDEN_1_FLK_SWITCH);
        frame[5] = (byte) 0x80;
        assertReject(LifeWireCodec.REJECT_UNKNOWN_MSG_TYPE, frame);
    }

    @Test
    void rejectFreeSwitchWithQuote() {
        byte[] frame = goldenBytes(GOLDEN_1_FLK_SWITCH);
        frame[61] = 0x01;
        assertReject(LifeWireCodec.REJECT_UNEXPECTED_QUOTE_FOR_FREE_SWITCH, frame);
    }

    @Test
    void rejectDuplicateJobInField() {
        byte[] frame = goldenBytes(GOLDEN_1_FLK_SWITCH);
        frame[59] = 0x00;
        frame[60] = 0x00;
        assertReject(LifeWireCodec.REJECT_DUPLICATE_JOB_IN_FIELD, frame);
    }

    @Test
    void switchJobOrderIsIrrelevantAtCodecLayer() {
        byte[] frame = goldenBytes(GOLDEN_1_FLK_SWITCH);
        frame[59] = 0x03;
        frame[60] = 0x00;
        LifeWireCodec.SwitchMainJobs decoded =
                (LifeWireCodec.SwitchMainJobs) LifeWireCodec.decode(frame);
        assertEquals(List.of(3, 0), decoded.jobIds());
    }

    @Test
    void rejectOutOfRangeJob() {
        byte[] frame = goldenBytes(GOLDEN_1_FLK_SWITCH);
        frame[60] = 0x07;
        assertReject(LifeWireCodec.REJECT_OUT_OF_RANGE_JOB, frame);
    }

    @Test
    void rejectTrailingByte() {
        byte[] frame = Arrays.copyOf(goldenBytes(GOLDEN_1_FLK_SWITCH), 63);
        assertReject(LifeWireCodec.REJECT_TRAILING_BYTES, frame);
    }

    @Test
    void rejectInvalidBool() {
        byte[] frame = goldenBytes(GOLDEN_1_FLK_SWITCH);
        frame[61] = 0x02;
        assertReject(LifeWireCodec.REJECT_INVALID_BOOL, frame);
    }

    @Test
    void rejectStringTooLong() {
        byte[] frame = goldenBytes(GOLDEN_1_FLK_SWITCH);
        frame[22] = 0x00;
        frame[23] = 0x41; // 65 > 64
        assertReject(LifeWireCodec.REJECT_STRING_TOO_LONG, frame);
    }

    @Test
    void rejectInvalidUtf8() {
        byte[] frame = goldenBytes(GOLDEN_1_FLK_SWITCH);
        frame[27] = (byte) 0xFF;
        frame[28] = (byte) 0xFE;
        assertReject(LifeWireCodec.REJECT_INVALID_UTF8, frame);
    }

    @Test
    void rejectFrameTooLong() {
        byte[] frame = Arrays.copyOf(goldenBytes(GOLDEN_1_FLK_SWITCH), 8_193);
        assertReject(LifeWireCodec.REJECT_FRAME_OR_COUNT_LIMIT, frame);
    }

    @Test
    void rejectFlvCountLimits() {
        byte[] wand = goldenBytes(GOLDEN_4_WAND_GHOST);
        wand[51] = 0x00;
        wand[52] = 0x1C; // cellCount 28 > 27
        assertReject(LifeWireCodec.REJECT_FRAME_OR_COUNT_LIMIT, wand);

        byte[] sonar = LifeWireCodec.encode(new LifeWireCodec.SonarPoints(1L, 1L, 1L,
                UUID.fromString("00000000-0000-0000-0000-000000000001"), 1000, List.of()));
        sonar[50] = 0x00;
        sonar[51] = 0x41; // pointCount 65 > 64
        assertReject(LifeWireCodec.REJECT_FRAME_OR_COUNT_LIMIT, sonar);
    }

    // ---- Section integrity (spec 3.6.4 item 12) ----

    @Test
    void rejectFeatureFlagUndefinedBit() {
        byte[] frame = goldenBytes(GOLDEN_2A1_STATE_PAGE_1);
        frame[frame.length - 1] = 0x10; // featureFlagsMask bit4
        assertReject(LifeWireCodec.REJECT_SECTION_OR_PAGE_INTEGRITY, frame);
    }

    @Test
    void rejectInvalidCalendarDayInSection() {
        byte[] frame = goldenBytes(GOLDEN_2A1_STATE_PAGE_1);
        byte[] badDay = "2026-02-30".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        System.arraycopy(badDay, 0, frame, 41, 10);
        LifeWireCodec.WireFormatException ex = assertThrows(LifeWireCodec.WireFormatException.class,
                () -> LifeWireCodec.decode(frame));
        assertEquals("REJECT_INVALID_DAY_KEY", ex.reasonCode());
    }

    @Test
    void rejectSectionPayloadLenOverrun() {
        byte[] frame = goldenBytes(GOLDEN_2A1_STATE_PAGE_1);
        // Second entry (section 6) payloadLen at bytes 74..75; 8 -> 9 exceeds the frame.
        frame[75] = 0x09;
        assertReject(LifeWireCodec.REJECT_SECTION_OR_PAGE_INTEGRITY, frame);
    }

    @Test
    void rejectRerollSlotContradiction() {
        byte[] frame = goldenBytes(GOLDEN_2A2_STATE_PAGE_2);
        // QUEST_LIST payload: dailyRerollUsed=false at 323, rerolledSlot at 324.
        frame[324] = 0x01;
        assertReject(LifeWireCodec.REJECT_SECTION_OR_PAGE_INTEGRITY, frame);
    }

    // ---- Consent / skill codec consistency (spec 3.6.4 item 16) ----

    @Test
    void rejectSelfConsentStatus() {
        byte[] frame = goldenBytes(GOLDEN_2C_CONSENT_STATUS);
        System.arraycopy(frame, 45, frame, 61, 16); // beneficiary := caster
        assertReject(LifeWireCodec.REJECT_SELF_CONSENT_STATUS, frame);
    }

    @Test
    void rejectConsentWithoutTargetDecoded() {
        UUID other = UUID.fromString("00000000-0000-4000-8000-000000000002");
        byte[] valid = LifeWireCodec.encode(new LifeWireCodec.CastSkill(1L, 1L, "cast-1", 3L, 0L,
                3, 2, 7, 1L, false, null, false, null, 0L, 0L));
        // Layout: header 0..5, envelope 6..45 (requestId len 6), body job@46 slot@47 skill@48
        // assignVersion@49..56 hasTarget@57 hasConsent@58.
        byte[] crafted = Arrays.copyOf(valid, valid.length + 25);
        crafted[58] = 0x01;
        int p = valid.length;
        crafted[p++] = 0x00;
        crafted[p++] = 0x05;
        crafted[p++] = 'c'; crafted[p++] = 'o'; crafted[p++] = 'n'; crafted[p++] = '-'; crafted[p++] = '1';
        for (int i = 0; i < 8; i++) {
            crafted[p++] = 0;
        }
        crafted[p - 1] = 1; // consentGen = 1
        for (int i = 0; i < 8; i++) {
            crafted[p++] = 0;
        }
        crafted[p - 1] = 1; // expectedEffectBindingEpoch = 1
        assertReject(LifeWireCodec.REJECT_CONSENT_WITHOUT_TARGET, crafted);
        // The same combination is rejected when encoding an object.
        LifeWireCodec.WireFormatException ex = assertThrows(LifeWireCodec.WireFormatException.class,
                () -> LifeWireCodec.encode(new LifeWireCodec.CastSkill(1L, 1L, "cast-1", 3L, 0L,
                        3, 2, 7, 1L, false, null, true, "con-1", 1L, 1L)));
        assertEquals(LifeWireCodec.REJECT_CONSENT_WITHOUT_TARGET, ex.reasonCode());
        // Sanity: the valid target+consent form encodes fine.
        LifeWireCodec.encode(new LifeWireCodec.CastSkill(1L, 1L, "cast-1", 3L, 0L,
                3, 2, 7, 1L, true, other, true, "con-1", 1L, 1L));
    }

    @Test
    void rejectResolvedSkillMismatch() {
        // jobId=3 allows only resolvedSkillId in {6, 7} (jobId*2, jobId*2+1); 8 is out of range.
        assertThrows(LifeWireCodec.WireFormatException.class,
                () -> LifeWireCodec.encode(new LifeWireCodec.ConsentStatus(1L, 1L, "con-1", 1L, 1L,
                        UUID.fromString("00000000-0000-4000-8000-000000000001"),
                        UUID.fromString("00000000-0000-4000-8000-000000000002"),
                        3, 2, 8, 1L, 2, 1_800_000_000_000L, 0L)));
    }

    @Test
    void rejectConsentStatusEffectExpiryMismatch() {
        // APPROVED (non-continuous) must carry effectExpiresAtMs == 0.
        assertThrows(LifeWireCodec.WireFormatException.class,
                () -> LifeWireCodec.encode(new LifeWireCodec.ConsentStatus(1L, 1L, "con-1", 1L, 1L,
                        UUID.fromString("00000000-0000-4000-8000-000000000001"),
                        UUID.fromString("00000000-0000-4000-8000-000000000002"),
                        3, 2, 7, 1L, 2, 1_800_000_000_000L, 1_800_000_060_000L)));
        // ACTIVE_CONTINUOUS must carry effectExpiresAtMs > 0.
        assertThrows(LifeWireCodec.WireFormatException.class,
                () -> LifeWireCodec.encode(new LifeWireCodec.ConsentStatus(1L, 1L, "con-1", 1L, 1L,
                        UUID.fromString("00000000-0000-4000-8000-000000000001"),
                        UUID.fromString("00000000-0000-4000-8000-000000000002"),
                        3, 2, 7, 1L, 8, 1_800_000_000_000L, 0L)));
    }

    @Test
    void rejectHudSnapshotZeroCooldownDecoded() {
        byte[] frame = goldenBytes(GOLDEN_3A_HUD_SNAPSHOT);
        // Cooldown remaining@53..56 total@57..60 -> (0,0) is delta-only.
        for (int i = 53; i <= 60; i++) {
            frame[i] = 0;
        }
        LifeWireCodec.WireFormatException ex = assertThrows(LifeWireCodec.WireFormatException.class,
                () -> LifeWireCodec.decode(frame));
        assertEquals("REJECT_OUT_OF_RANGE", ex.reasonCode());
    }

    @Test
    void rejectHudDeltaBaseSeqMax() {
        assertThrows(LifeWireCodec.WireFormatException.class,
                () -> LifeWireCodec.encode(new LifeWireCodec.HudDelta(1L, 1L, Long.MAX_VALUE, 0L, 0x02, null,
                        List.of(new LifeWireCodec.CooldownEntry(0, 1, 0, 0)), null, null, null)));
    }

    @Test
    void rejectLockedSlotSkillOrdinalInSection() {
        // Encode-side: a Lv10 job row with slot1SkillOrd=1 violates slot2Unlocked=false rules.
        LifeWireCodec.JobProgressRow bad = new LifeWireCodec.JobProgressRow(0, 10, 2, 100L, 475L, 2540L,
                true, 1, 0, false, 1L);
        assertThrows(LifeWireCodec.WireFormatException.class,
                () -> LifeWireCodec.encode(new LifeWireCodec.StatePage(1L, 1L, 3L, 0, 1,
                        List.of(new LifeWireCodec.SectionEntry(2, new LifeWireCodec.JobProgressList(List.of(bad)))))));
    }
}
