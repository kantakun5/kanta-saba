package dev.fugu.companion.fabric.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.raid.RaidCodexCatalog;
import dev.fugu.companion.client.raid.RaidCodexCatalog.CodexEntry;
import dev.fugu.companion.client.raid.RaidUiAction;
import dev.fugu.companion.client.raid.RaidUiClientState;
import dev.fugu.companion.client.raid.RaidUiProtocolCodec;
import dev.fugu.companion.client.raid.RaidUiSnapshot;
import dev.fugu.companion.client.raid.RaidUiSnapshot.IncomingInviteInfo;
import dev.fugu.companion.client.raid.RaidUiSnapshot.OnlineCandidateInfo;
import dev.fugu.companion.client.raid.RaidUiSnapshot.PartyMemberInfo;
import dev.fugu.companion.client.raid.RaidUiSnapshot.PersonalStats;
import dev.fugu.companion.client.raid.RaidUiSnapshot.RankingRow;
import dev.fugu.companion.client.raid.RaidUiSnapshot.TierInfo;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.raid.RaidUiNetworking;
import dev.fugu.companion.fabric.raid.RaidUiViewHelpers;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RaidUiFabricContractTest {

    @BeforeEach
    @AfterEach
    void resetState() {
        RaidUiClientState.get().reset();
    }

    @Test
    void channelIdsMatchProtocolSpec() {
        assertEquals(
                Identifier.fromNamespaceAndPath("fugu", "raid_ui_s2c"),
                RaidUiNetworking.RAID_UI_S2C_CHANNEL);
        assertEquals(
                Identifier.fromNamespaceAndPath("fugu", "raid_ui_c2s"),
                RaidUiNetworking.RAID_UI_C2S_CHANNEL);
        assertEquals(RaidUiProtocolCodec.S2C_CHANNEL, RaidUiNetworking.RAID_UI_S2C_CHANNEL.toString());
        assertEquals(RaidUiProtocolCodec.C2S_CHANNEL, RaidUiNetworking.RAID_UI_C2S_CHANNEL.toString());
    }

    @Test
    void protocolCodecRoundtripAndOversizeRejection() {
        RaidUiSnapshot sample = sampleSnapshot(12L, true);
        byte[] s2cBytes = RaidUiProtocolCodec.encodeSnapshotS2C(sample);
        assertTrue(s2cBytes.length > RaidUiProtocolCodec.HEADER_BYTES);
        assertTrue(s2cBytes.length <= RaidUiProtocolCodec.MAX_S2C_BYTES);
        RaidUiSnapshot decoded = RaidUiProtocolCodec.decodeSnapshotS2C(s2cBytes);
        assertEquals(sample, decoded);

        RaidUiAction action = RaidUiAction.opRebuild("seed-42");
        assertTrue(action.isValid());
        byte[] c2sBytes = RaidUiProtocolCodec.encodeActionC2S(action);
        assertTrue(c2sBytes.length > RaidUiProtocolCodec.HEADER_BYTES);
        assertTrue(c2sBytes.length <= RaidUiProtocolCodec.MAX_C2S_BYTES);
        assertEquals(action, RaidUiProtocolCodec.decodeActionC2S(c2sBytes));

        byte[] oversizedS2C = new byte[RaidUiProtocolCodec.MAX_S2C_BYTES + 1];
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidUiProtocolCodec.decodeSnapshotS2C(oversizedS2C));

        byte[] oversizedC2S = new byte[RaidUiProtocolCodec.MAX_C2S_BYTES + 1];
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidUiProtocolCodec.decodeActionC2S(oversizedC2S));
    }

    @Test
    void clientStateProtectsAgainstOutOfOrderSequences() {
        RaidUiClientState state = RaidUiClientState.get();
        byte[] seq10 = RaidUiProtocolCodec.encodeSnapshotS2C(sampleSnapshot(10L, true));
        byte[] seq9 = RaidUiProtocolCodec.encodeSnapshotS2C(sampleSnapshot(9L, false));
        byte[] seq11 = RaidUiProtocolCodec.encodeSnapshotS2C(sampleSnapshot(11L, false));

        RaidUiSnapshot applied10 = state.onSnapshotBytes(seq10);
        assertEquals(10L, applied10.seq());
        assertTrue(state.latest().isAdmin());

        RaidUiSnapshot ignored9 = state.onSnapshotBytes(seq9);
        assertEquals(10L, ignored9.seq());
        assertEquals(10L, state.latest().seq());
        assertTrue(state.latest().isAdmin());

        RaidUiSnapshot applied11 = state.onSnapshotBytes(seq11);
        assertEquals(11L, applied11.seq());
        assertFalse(state.latest().isAdmin());

        state.reset();
        assertFalse(state.latest().open());
        assertEquals(0L, state.latest().seq());
    }

    @Test
    void codexCatalogHas31EntriesWithValidFuguRaidIdentifiers() {
        List<CodexEntry> all = RaidCodexCatalog.all();
        assertEquals(31, all.size());
        assertEquals(25, RaidCodexCatalog.byFilter(1).size());
        assertEquals(6, RaidCodexCatalog.byFilter(2).size());

        Set<String> seenIds = new HashSet<>();
        Set<String> seenModelKeys = new HashSet<>();
        for (CodexEntry entry : all) {
            assertTrue(seenIds.add(entry.id()), "Duplicate codex id: " + entry.id());
            assertTrue(seenModelKeys.add(entry.modelKey()), "Duplicate modelKey: " + entry.modelKey());
            Identifier itemModelId = Identifier.tryParse("fugu_raid:" + entry.modelKey());
            assertNotNull(itemModelId, "Invalid fugu_raid identifier for " + entry.modelKey());
            assertEquals("fugu_raid", itemModelId.getNamespace());
            assertEquals(entry.modelKey(), itemModelId.getPath());

            Identifier vanillaId = Identifier.tryParse("minecraft:" + entry.vanillaMaterial());
            assertNotNull(vanillaId, "Invalid vanilla material for " + entry.id());
        }
        assertEquals("t5_singularity_core", all.get(24).id());
    }

    @Test
    void runStateFormattingAndProgressMatchServerEnumValues() {
        assertEquals("待機中", RaidUiViewHelpers.formatRunStateJa("IDLE"));
        assertEquals("準備中", RaidUiViewHelpers.formatRunStateJa("STARTING"));
        assertEquals("探索中", RaidUiViewHelpers.formatRunStateJa("ACTIVE"));
        assertEquals("精算終了中", RaidUiViewHelpers.formatRunStateJa("FINISHING"));
        assertEquals("終了済み", RaidUiViewHelpers.formatRunStateJa("ENDED"));
        assertEquals("探索中", RaidUiViewHelpers.formatRunStateJa("RUNNING"));
        assertEquals("精算終了中", RaidUiViewHelpers.formatRunStateJa("ENDING"));
        assertEquals("待機中", RaidUiViewHelpers.formatRunStateJa(null));
        assertEquals("待機中", RaidUiViewHelpers.formatRunStateJa("   "));
        assertEquals("待機中", RaidUiViewHelpers.formatRunStateJa("unknown_state"));

        assertFalse(RaidUiViewHelpers.isRunInProgress("IDLE"));
        assertTrue(RaidUiViewHelpers.isRunInProgress("STARTING"));
        assertTrue(RaidUiViewHelpers.isRunInProgress("ACTIVE"));
        assertTrue(RaidUiViewHelpers.isRunInProgress("FINISHING"));
        assertFalse(RaidUiViewHelpers.isRunInProgress("ENDED"));
        assertTrue(RaidUiViewHelpers.isRunInProgress("RUNNING"));
        assertTrue(RaidUiViewHelpers.isRunInProgress("ENDING"));
        assertFalse(RaidUiViewHelpers.isRunInProgress(null));
        assertFalse(RaidUiViewHelpers.isRunInProgress(""));

        assertEquals(McUiPalette.INK_GREEN, RaidUiViewHelpers.runStatusTextColor("ACTIVE", true));
        assertEquals(McUiPalette.INK_AMBER, RaidUiViewHelpers.runStatusTextColor("STARTING", true));
        assertEquals(McUiPalette.INK_AMBER, RaidUiViewHelpers.runStatusTextColor("FINISHING", true));
        assertEquals(McUiPalette.TEXT_TITLE, RaidUiViewHelpers.runStatusTextColor("IDLE", false));
        assertEquals(McUiPalette.TEXT_TITLE, RaidUiViewHelpers.runStatusTextColor("ENDED", false));
    }

    @Test
    void stickyNoticePersistsAcrossBlankSnapshotsOverwritesAndExpiresAfterTtl() {
        RaidUiViewHelpers.StickyNotice sticky = new RaidUiViewHelpers.StickyNotice();
        assertEquals("Fugu Raid Companion UI", sticky.activeText(1_000L, "Fugu Raid Companion UI"));
        assertEquals("info", sticky.activeTone(1_000L));

        sticky.onSnapshot("パーティを作成しました", "ok", 1_000L);
        assertEquals("パーティを作成しました", sticky.activeText(1_500L, "Fugu Raid Companion UI"));
        assertEquals("ok", sticky.activeTone(1_500L));

        // Periodic 1s blank snapshots must not erase active notice before TTL
        sticky.onSnapshot("", "info", 2_000L);
        sticky.onSnapshot("   ", "info", 3_000L);
        assertEquals("パーティを作成しました", sticky.activeText(5_499L, "Fugu Raid Companion UI"));
        assertEquals("ok", sticky.activeTone(5_499L));

        // New non-blank notice overwrites previous and resets TTL
        sticky.onSnapshot("リーダーのみ出撃できます", "warn", 4_000L);
        assertEquals("リーダーのみ出撃できます", sticky.activeText(5_500L, "Fugu Raid Companion UI"));
        assertEquals("warn", sticky.activeTone(5_500L));

        // Expires exactly at nowMs + 4500ms
        assertEquals("リーダーのみ出撃できます", sticky.activeText(8_499L, "Fugu Raid Companion UI"));
        assertEquals("Fugu Raid Companion UI", sticky.activeText(8_500L, "Fugu Raid Companion UI"));
        assertEquals("info", sticky.activeTone(8_500L));

        sticky.onSnapshot("", "info", 9_000L);
        assertEquals("Fugu Raid Companion UI", sticky.activeText(9_000L, "Fugu Raid Companion UI"));
    }

    @Test
    void compactBossNameExtractsQuotedNameWithTrimmedFallback() {
        assertEquals(
                "アイアン・ウォーデン",
                RaidUiViewHelpers.compactBossName("施設監督機「アイアン・ウォーデン」"));
        assertEquals(
                "アーカイブ・リッチ",
                RaidUiViewHelpers.compactBossName("  禁書庫の主「アーカイブ・リッチ」  "));
        assertEquals(
                "アイアン・ウォーデン",
                RaidUiViewHelpers.compactBossName("  アイアン・ウォーデン  "));
        assertEquals("テスト「」", RaidUiViewHelpers.compactBossName("テスト「」"));
        assertEquals("", RaidUiViewHelpers.compactBossName("   "));
        assertEquals("", RaidUiViewHelpers.compactBossName(null));
    }

    @Test
    void wrapTextPreservesSpaceDelimitedTokensAndOnlyBreaksOverlongTokens() {
        String metrics =
                "state=IDLE chests=0 sizeRange=8-25 maxTickMs=0.00 workers=4 participants=0";
        List<String> wrapped = RaidUiViewHelpers.wrapText(metrics, 30, String::length);
        assertEquals(
                List.of(
                        "state=IDLE chests=0",
                        "sizeRange=8-25 maxTickMs=0.00",
                        "workers=4 participants=0"),
                wrapped);

        List<String> brokenLongToken =
                RaidUiViewHelpers.wrapText("abcdef0123456789 tail", 10, String::length);
        assertEquals(List.of("abcdef0123", "456789", "tail"), brokenLongToken);
    }

    @Test
    void wrapTextHandlesNonBmpSurrogatePairsWithoutInfiniteLoopOrSplitting() {
        // Case 1: "a" fits (5 <= 10) while "a\uD83D\uDE00" exceeds (15 > 10)
        List<String> repro =
                RaidUiViewHelpers.wrapText("a\uD83D\uDE00b", 10, str -> str.length() * 5);
        assertEquals(List.of("a", "\uD83D\uDE00", "b"), repro);
        assertNoLoneSurrogates(repro);

        // Case 2: consecutive emoji token joins back identically and has no lone surrogates
        String multiEmojiToken = "ab\uD83D\uDE00\uD83D\uDE80cd";
        List<String> multiLines =
                RaidUiViewHelpers.wrapText(
                        multiEmojiToken,
                        10,
                        str -> str.codePointCount(0, str.length()) * 4);
        assertEquals(multiEmojiToken, String.join("", multiLines));
        assertNoLoneSurrogates(multiLines);

        // Case 3: leading emoji alone exceeds maxWidth -> advances by full code point
        List<String> overwideLeadingEmoji =
                RaidUiViewHelpers.wrapText(
                        "\uD83D\uDE00x", 6, str -> str.codePointCount(0, str.length()) * 10);
        assertEquals(List.of("\uD83D\uDE00", "x"), overwideLeadingEmoji);
        assertNoLoneSurrogates(overwideLeadingEmoji);
    }

    private static void assertNoLoneSurrogates(List<String> lines) {
        for (String line : lines) {
            for (int i = 0; i < line.length(); i++) {
                char ch = line.charAt(i);
                if (Character.isHighSurrogate(ch)) {
                    assertTrue(
                            i + 1 < line.length() && Character.isLowSurrogate(line.charAt(i + 1)),
                            "Unpaired high surrogate in line: " + line);
                    i++;
                } else {
                    assertFalse(
                            Character.isLowSurrogate(ch),
                            "Unpaired low surrogate in line: " + line);
                }
            }
        }
    }

    private static RaidUiSnapshot sampleSnapshot(long seq, boolean isAdmin) {
        return new RaidUiSnapshot(
                true,
                seq,
                0,
                isAdmin,
                125_000L,
                100L,
                "深淵の開拓者",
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
                "tier1",
                List.of(
                        new TierInfo(
                                "tier1",
                                "Tier 1: 浅層",
                                2,
                                480,
                                0L,
                                120,
                                0L,
                                false,
                                "アイアン・ウォーデン",
                                3_000L,
                                12_000L,
                                195),
                        new TierInfo(
                                "tier2",
                                "Tier 2: 古書庫",
                                3,
                                600,
                                500L,
                                180,
                                45L,
                                true,
                                "アーカイヴ・リッチ",
                                8_000L,
                                24_000L,
                                0)),
                true,
                true,
                true,
                4,
                List.of(new PartyMemberInfo("u-1", "fugubot1", true, true, true)),
                List.of(new IncomingInviteInfo("u-2", "fugubot2", "Tier 1: 浅層", 1, 4, 55L)),
                List.of(new OnlineCandidateInfo("u-3", "fugubot3", false)),
                2,
                4_500L,
                false,
                new PersonalStats(5, 4, 1, 0, 3, 42_000L, 15_000L),
                List.of(new RankingRow("fugubot1", 4L, "深淵の開拓者")),
                List.of(new RankingRow("fugubot1", 15_000L, "深淵の開拓者")),
                List.of(new RankingRow("fugubot1", 3L, "深淵の開拓者")),
                "templates=8/8 mobs=0/0",
                "IDLE (参加者 0)",
                List.of(),
                "準備完了",
                "ok");
    }
}
