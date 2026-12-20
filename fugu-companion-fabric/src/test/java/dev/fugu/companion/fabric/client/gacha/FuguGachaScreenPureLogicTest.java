package dev.fugu.companion.fabric.client.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.gacha.GachaLayoutMath;
import dev.fugu.companion.client.gacha.GachaSnapshot;
import dev.fugu.companion.client.gacha.GachaSnapshot.CodexEntry;
import dev.fugu.companion.client.gacha.GachaSnapshot.HistoryEntry;
import dev.fugu.companion.client.gacha.GachaSnapshot.TicketStock;
import dev.fugu.companion.fabric.client.gacha.FuguGachaScreen.PureRules;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * B-279 C-03 (B-1 pending judgment) plus the pure decisions behind C-01 (codex collected
 * total) and C-06 (pending-aware ticket count). {@link PureRules} holds no Minecraft types,
 * so these run without initializing {@code FuguGachaScreen}; the screen still owns the
 * pending-field mutations and the actual sends.
 */
class FuguGachaScreenPureLogicTest {

    // ---- B-1: pending rarity selection ----

    @Test
    void echoMatchesOnlyOnCaseInsensitiveExactMatch() {
        assertTrue(PureRules.echoMatches("EPIC", "epic"));
        assertTrue(PureRules.echoMatches("epic", "EPIC"));
        assertFalse(PureRules.echoMatches("EPIC", "RARE"));
        assertFalse(PureRules.echoMatches("EPIC", ""));
        assertFalse(PureRules.echoMatches("EPIC", null));
        assertFalse(PureRules.echoMatches(null, "EPIC"));
        assertFalse(PureRules.echoMatches("", "EPIC"));
        assertFalse(PureRules.echoMatches("", ""));
    }

    @Test
    void pendingExpiresStrictlyAfterTwoSeconds() {
        long since = 10_000L;
        assertFalse(PureRules.pendingExpired(since, since));
        // Boundary: exactly at the timeout the pending selection is still active.
        assertFalse(PureRules.pendingExpired(since, since + 2_000L));
        assertTrue(PureRules.pendingExpired(since, since + 2_001L));
        // Clock skew backwards never expires early.
        assertFalse(PureRules.pendingExpired(since, since - 5_000L));
    }

    @Test
    void activeRarityPrefersPendingThenSnapshotThenCommon() {
        assertEquals("EPIC", PureRules.activeRarity("EPIC", true, "RARE"));
        assertEquals("RARE", PureRules.activeRarity("EPIC", false, "RARE"));
        assertEquals("RARE", PureRules.activeRarity(null, false, "RARE"));
        assertEquals("RARE", PureRules.activeRarity("", true, "RARE"));
        assertEquals("COMMON", PureRules.activeRarity(null, false, ""));
        assertEquals("COMMON", PureRules.activeRarity("EPIC", false, null));
        assertEquals("COMMON", PureRules.activeRarity(null, false, null));
    }

    @Test
    void failedSendClearsPendingSuccessfulSendKeepsIt() {
        assertTrue(PureRules.shouldClearPendingAfterSend(false));
        assertFalse(PureRules.shouldClearPendingAfterSend(true));
    }

    // ---- Fix-5 B-1: causal selection echo (requestId + rarity + epoch + screenGen) ----

    @Test
    void selectionEchoConfirmedOnlyOnFullCausalMatch() {
        // requestId + rarity (case-insensitive) + epoch + gen all match.
        assertTrue(
                PureRules.selectionEchoConfirmed(
                        "req-1", "EPIC", 7L, 3L, "epic", "req-1", 7L, 3L));
        assertTrue(
                PureRules.selectionEchoConfirmed(
                        "req-1", "epic", 7L, 3L, "EPIC", "req-1", 7L, 3L));
        // Request id mismatch / missing on either side never confirms (old servers echo "").
        assertFalse(
                PureRules.selectionEchoConfirmed(
                        "req-1", "EPIC", 7L, 3L, "EPIC", "req-2", 7L, 3L));
        assertFalse(
                PureRules.selectionEchoConfirmed(
                        "req-1", "EPIC", 7L, 3L, "EPIC", "", 7L, 3L));
        assertFalse(
                PureRules.selectionEchoConfirmed(
                        "", "EPIC", 7L, 3L, "EPIC", "", 7L, 3L));
        assertFalse(
                PureRules.selectionEchoConfirmed(
                        null, "EPIC", 7L, 3L, "EPIC", "req-1", 7L, 3L));
        // Rarity mismatch never confirms, even with the echoed id.
        assertFalse(
                PureRules.selectionEchoConfirmed(
                        "req-1", "EPIC", 7L, 3L, "RARE", "req-1", 7L, 3L));
        assertFalse(
                PureRules.selectionEchoConfirmed(
                        "req-1", "", 7L, 3L, "", "req-1", 7L, 3L));
        assertFalse(
                PureRules.selectionEchoConfirmed(
                        "req-1", null, 7L, 3L, "EPIC", "req-1", 7L, 3L));
        // Epoch / generation mismatch never confirms.
        assertFalse(
                PureRules.selectionEchoConfirmed(
                        "req-1", "EPIC", 7L, 3L, "EPIC", "req-1", 8L, 3L));
        assertFalse(
                PureRules.selectionEchoConfirmed(
                        "req-1", "EPIC", 7L, 3L, "EPIC", "req-1", 7L, 4L));
    }

    /** Snapshot built through the legacy 28-arg constructor (tail defaults: epoch/gen 0, echo ""). */
    private static GachaSnapshot snapshotWith(
            long seq, long pullCostMinor, int scale, String selectedRarity) {
        return new GachaSnapshot(
                false,
                seq,
                0L,
                0L,
                scale,
                pullCostMinor,
                0L,
                0,
                90,
                0,
                5,
                0,
                false,
                false,
                List.of(),
                selectedRarity,
                "IDLE",
                "COMMON",
                false,
                false,
                false,
                List.of(),
                List.of(),
                false,
                0L,
                0L,
                0L,
                "");
    }

    @Test
    void selectionEchoConfirmedSnapshotOverloadReadsSnapshotFields() {
        GachaSnapshot snap =
                snapshotWith(12L, 10_000L, 2, "epic")
                        .withConnectionEpochScreenGen(7L, 3L)
                        .withSelectionEcho("req-1");
        assertTrue(PureRules.selectionEchoConfirmed("req-1", "EPIC", 7L, 3L, snap));
        // Wrong echoed id, epoch, or generation do not confirm against the same snapshot.
        assertFalse(PureRules.selectionEchoConfirmed("req-2", "EPIC", 7L, 3L, snap));
        assertFalse(PureRules.selectionEchoConfirmed("req-1", "EPIC", 8L, 3L, snap));
        assertFalse(PureRules.selectionEchoConfirmed("req-1", "EPIC", 7L, 4L, snap));
        assertFalse(PureRules.selectionEchoConfirmed("req-1", "EPIC", 7L, 3L, null));
    }

    @Test
    void pendingGenerationMismatchDetectsEpochAndGenChanges() {
        assertFalse(PureRules.pendingGenerationMismatch(7L, 3L, 7L, 3L));
        assertTrue(PureRules.pendingGenerationMismatch(7L, 3L, 8L, 3L));
        assertTrue(PureRules.pendingGenerationMismatch(7L, 3L, 7L, 4L));
        // Legacy servers carry epoch/gen 0 on both sides: no mismatch.
        assertFalse(PureRules.pendingGenerationMismatch(0L, 0L, 0L, 0L));
    }

    // ---- Fix-5 B-7: server-confirmed coin price known/unknown boundaries ----

    @Test
    void coinPriceKnownRequiresRealSnapshotWithKnownPrice() {
        assertFalse(PureRules.coinPriceKnown(null));
        // EMPTY sentinel: seq 0 means no server snapshot was ever received.
        assertFalse(PureRules.coinPriceKnown(GachaSnapshot.EMPTY));
        assertFalse(PureRules.coinPriceKnown(snapshotWith(0L, 10_000L, 2, "COMMON")));
        assertFalse(PureRules.coinPriceKnown(snapshotWith(-1L, 10_000L, 2, "COMMON")));
        // Negative price or scale is unknown even on a real snapshot.
        assertFalse(PureRules.coinPriceKnown(snapshotWith(1L, -1L, 2, "COMMON")));
        assertFalse(PureRules.coinPriceKnown(snapshotWith(1L, 10_000L, -1, "COMMON")));
        // Confirmed price: any seq > 0 with pullCostMinor >= 0 and scale >= 0 (0 is known).
        assertTrue(PureRules.coinPriceKnown(snapshotWith(1L, 10_000L, 2, "COMMON")));
        assertTrue(PureRules.coinPriceKnown(snapshotWith(1L, 0L, 0, "COMMON")));
    }

    // ---- C-06: pending-aware ticket count ----

    @Test
    void ticketCountForMatchesRarityCaseInsensitively() {
        List<TicketStock> tickets =
                List.of(
                        new TicketStock("COMMON", "コモン", 3, 0xB8C0CC),
                        new TicketStock("EPIC", "エピック", 7, 0xE066FF));
        assertEquals(7, PureRules.ticketCountFor(tickets, "epic"));
        assertEquals(3, PureRules.ticketCountFor(tickets, "COMMON"));
    }

    @Test
    void ticketCountForNeverFallsBackToAnotherRarity() {
        List<TicketStock> tickets =
                List.of(new TicketStock("COMMON", "コモン", 3, 0xB8C0CC));
        // The pending rarity has no stock row: 0, not the first ticket's count.
        assertEquals(0, PureRules.ticketCountFor(tickets, "EPIC"));
        assertEquals(0, PureRules.ticketCountFor(tickets, null));
        assertEquals(0, PureRules.ticketCountFor(tickets, ""));
        assertEquals(0, PureRules.ticketCountFor(null, "COMMON"));
        assertEquals(0, PureRules.ticketCountFor(List.of(), "COMMON"));
    }

    // ---- C-01: codex collected total (server definition) ----

    private static CodexEntry rarityRow(String rarity, int ownedCount) {
        return new CodexEntry(rarity, rarity, 1, 9, 10, 10, ownedCount, "", false);
    }

    private static CodexEntry gokujoPrizeRow(String prizeId, boolean won) {
        return new CodexEntry("GOKUJO", prizeId, 0, 0, 0, 0, 0, prizeId, won);
    }

    @Test
    void codexCollectedTotalSumsRarityOwnedCountsPlusWonGokujoRows() {
        List<CodexEntry> codex =
                List.of(
                        rarityRow("COMMON", 20),
                        rarityRow("EPIC", 3),
                        rarityRow("GOKUJO", 1),
                        gokujoPrizeRow("prize_a", true),
                        gokujoPrizeRow("prize_b", true),
                        gokujoPrizeRow("prize_c", false));
        // Rarity ownedCount sum (20+3, trusted as sent; GOKUJO rarity row excluded — see below)
        // + won gokujo prize rows (2).
        assertEquals(25, PureRules.codexCollectedTotal(codex));
    }

    @Test
    void codexCollectedTotalCountsGokujoPrizeRowsByWonOnly() {
        // Prize rows carry ownedCount=0 on the wire; even if a row carried a count, the
        // won flag is its contribution so a prize is never counted twice.
        CodexEntry prizeWithCount =
                new CodexEntry("GOKUJO", "prize_a", 0, 0, 0, 0, 5, "prize_a", true);
        assertEquals(1, PureRules.codexCollectedTotal(List.of(prizeWithCount)));
        assertEquals(
                0, PureRules.codexCollectedTotal(List.of(gokujoPrizeRow("prize_b", false))));
    }

    @Test
    void codexCollectedTotalExcludesGokujoRarityRowOwnedCount() {
        // B-07: the GOKUJO rarity row's ownedCount is the gokujo_hit=1 distinct (1 whenever
        // any gokujo prize was won). Counting it would double-count the won prize rows, so a
        // lone GOKUJO rarity row (empty gokujoPrizeId, ownedCount=1) contributes nothing.
        assertEquals(0, PureRules.codexCollectedTotal(List.of(rarityRow("GOKUJO", 1))));
        // Case-insensitive: lowercase "gokujo" rarity is excluded the same way.
        assertEquals(0, PureRules.codexCollectedTotal(List.of(rarityRow("gokujo", 1))));
        // Null rarity (normalized to "" by the wire record) is not GOKUJO and still counts.
        assertEquals(
                2,
                PureRules.codexCollectedTotal(
                        List.of(new CodexEntry(null, "x", 1, 9, 10, 10, 2, "", false))));
    }

    @Test
    void codexCollectedTotalCountsOnlyWonPrizeRowsWhenGokujoRarityRowPresent() {
        // With a GOKUJO rarity row present, only won prize rows add to the total (+1 over
        // the rarity-row sum), never the GOKUJO rarity row's own ownedCount.
        List<CodexEntry> codex =
                List.of(
                        rarityRow("COMMON", 4),
                        rarityRow("GOKUJO", 1),
                        gokujoPrizeRow("prize_a", true),
                        gokujoPrizeRow("prize_b", false));
        assertEquals(5, PureRules.codexCollectedTotal(codex));
        // No prize won yet: GOKUJO rarity row alone adds nothing.
        assertEquals(
                4,
                PureRules.codexCollectedTotal(
                        List.of(rarityRow("COMMON", 4), rarityRow("GOKUJO", 1))));
    }

    @Test
    void codexCollectedTotalIsNullAndEmptySafe() {
        assertEquals(0, PureRules.codexCollectedTotal(null));
        assertEquals(0, PureRules.codexCollectedTotal(List.of()));
        assertEquals(
                4, PureRules.codexCollectedTotal(Arrays.asList(null, rarityRow("RARE", 4), null)));
    }

    // ---- Fix-5: history/codex reference-display note (tooltip only) ----

    @Test
    void referenceDisplayNoteIsThePinnedTooltipWording() {
        assertEquals("※参照表示（受領権の判断は権威台帳）", PureRules.REFERENCE_DISPLAY_NOTE_JA);
    }

    // ---- B-279 Visual QA Fix-4: history/codex row fitting ----

    /**
     * Pessimistic MC-like measurer (same convention as FuguGachaLayoutTest): fullwidth 8px,
     * digits/letters 6px, spaces 4px, narrow punctuation 3px. Deliberately at or above real
     * font widths so a pass here means the row fits in game.
     */
    private static int mcWidth(String s) {
        int w = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ' ') {
                w += 4;
            } else if (c == '★' || c == '✦' || c == '…') {
                w += 9;
            } else if (c > 127) {
                w += 8;
            } else if (c == 'i' || c == 'I' || c == 'l' || c == '.' || c == '!' || c == ':' || c == '|') {
                w += 3;
            } else if (c == 'M' || c == 'W') {
                w += 9;
            } else if (c == '-' || c == '/' || c == '[' || c == ']' || c == '(' || c == ')') {
                w += 4;
            } else {
                w += 6;
            }
        }
        return w;
    }

    private static HistoryEntry historyRow(
            String rarity, String itemNameJa, String enchantNameJa, int enchantLevel, String source) {
        return new HistoryEntry(rarity, itemNameJa, enchantNameJa, enchantLevel, "RARE", source, 0L,
                false, false, false, "");
    }

    @Test
    void sourceBadgeCompressesEverySourceToOneOrTwoChars() {
        assertEquals("金", PureRules.sourceBadgeJa("COIN"));
        assertEquals("チケ", PureRules.sourceBadgeJa("TICKET"));
        assertEquals("連", PureRules.sourceBadgeJa("MULTI"));
        assertEquals("無", PureRules.sourceBadgeJa("FREE"));
        assertEquals("再", PureRules.sourceBadgeJa("REROLL"));
        assertEquals("極", PureRules.sourceBadgeJa("GOKUJO"));
        assertEquals("金", PureRules.sourceBadgeJa("coin"));
        assertEquals("?", PureRules.sourceBadgeJa(""));
        assertEquals("?", PureRules.sourceBadgeJa(null));
        assertEquals("?", PureRules.sourceBadgeJa("CHEST"));
    }

    @Test
    void enchantShortLabelShortensKnownAndGenericNames() {
        assertEquals("ダメ増", PureRules.enchantShortLabelJa("ダメージ増加"));
        assertEquals("射撃", PureRules.enchantShortLabelJa("射撃ダメージ増加"));
        assertEquals("軽減", PureRules.enchantShortLabelJa("ダメージ軽減"));
        assertEquals("効率", PureRules.enchantShortLabelJa("効率 強化"));
        assertEquals("耐久", PureRules.enchantShortLabelJa("耐久力"));
        assertEquals("忠誠", PureRules.enchantShortLabelJa("忠誠"));
        // Generic fallback: spaces stripped, ダメージ compressed, trailing 強化 dropped.
        assertEquals("衝撃拡散", PureRules.enchantShortLabelJa("衝撃拡散 強化"));
        // generic fallback truncates to 4 chars
        assertEquals("ダメ反射", PureRules.enchantShortLabelJa("ダメージ反射率上昇"));
        assertEquals("", PureRules.enchantShortLabelJa(""));
        assertEquals("", PureRules.enchantShortLabelJa(null));
    }

    @Test
    void historyCenterKeepsFullTextWhenItFits() {
        HistoryEntry shortRow = historyRow("COMMON", "石の剣", "ダメージ増加", 7, "COIN");
        assertEquals(
                "コモン 石の剣 ダメ増Lv.7",
                PureRules.historyCenterText(shortRow, 105, FuguGachaScreenPureLogicTest::mcWidth));
        HistoryEntry gokujoRow =
                new HistoryEntry("GOKUJO", "ネザースター", "", 0, "GOKUJO", "GOKUJO", 0L,
                        false, false, false, "極上限定グッズ");
        assertEquals(
                "極上 極上限定グッズ",
                PureRules.historyCenterText(gokujoRow, 105, FuguGachaScreenPureLogicTest::mcWidth));
    }

    @Test
    void historyCenterDropsRarityPrefixBeforeTruncatingTheItemName() {
        // At the 442px center budget (173) the full item + enchant fits once the rarity prefix
        // is dropped, so nothing is truncated at all.
        assertEquals(
                "ダイヤモンドのチェストプレート 軽減Lv.210",
                PureRules.fitHistoryCenterText(
                        "エピック", "ダイヤモンドのチェストプレート", " 軽減Lv.210", 173,
                        FuguGachaScreenPureLogicTest::mcWidth));
    }

    @Test
    void historyCenterPreservesEnchantSuffixWithMedialEllipsisAtCompactWidth() {
        // At the 360px center budget (105) the long item name is middle-truncated, but the
        // shortened enchant + Lv. suffix survives intact and the ellipsis is never trailing.
        int compactBudget =
                GachaLayoutMath.historyCenterMaxWidth(200, mcWidth("[チケ]"), mcWidth("12/19 12:00"));
        assertEquals(105, compactBudget);
        HistoryEntry longRow =
                historyRow("EPIC", "ダイヤモンドのチェストプレート", "ダメージ軽減", 210, "TICKET");
        String center =
                PureRules.historyCenterText(longRow, compactBudget, FuguGachaScreenPureLogicTest::mcWidth);
        assertTrue(mcWidth(center) <= compactBudget, "center fits budget: " + center);
        assertTrue(center.endsWith("軽減Lv.210"), "enchant suffix preserved: " + center);
        assertTrue(center.contains("…"), "item name middle-truncated: " + center);
        assertFalse(center.endsWith("…"), "ellipsis must not be trailing");
        assertTrue(center.startsWith("ダイヤ"), "item name head preserved: " + center);
    }

    @Test
    void historyDateTextFormatsFixedColumnInGivenZone() {
        long ms = Instant.parse("2026-12-19T03:00:00Z").toEpochMilli();
        assertEquals("12/19 12:00", PureRules.historyDateText(ms, ZoneId.of("Asia/Tokyo")));
        assertEquals("12/19 03:00", PureRules.historyDateText(ms, ZoneId.of("UTC")));
    }

    @Test
    void codexRarityLeftVariantsMatchShortBandForms() {
        PureRules.CodexLeftVariants morimori =
                PureRules.codexRarityLeftVariants(
                        new CodexEntry("MORIMORI", "かんたもりもり", 1500, 1850, 1851, 2048, 0, "", false));
        assertEquals("もりもり 主 Lv.1500-1850 / 上 Lv.1851-2048", morimori.full());
        assertEquals("もりもり 主Lv.1500-1850/上1851-2048", morimori.compact());
        assertEquals("もりもり 主1500-1850/上1851-2048", morimori.bare());

        PureRules.CodexLeftVariants ultimate =
                PureRules.codexRarityLeftVariants(
                        new CodexEntry("ULTIMATE", "アルティメット", 200, 420, 421, 700, 2, "", false));
        assertEquals("アルティ 主 Lv.200-420 / 上 Lv.421-700", ultimate.full());

        PureRules.CodexLeftVariants dirt =
                PureRules.codexRarityLeftVariants(
                        new CodexEntry("DIRT", "ダート", 1, 4, 5, 5, 12, "", false));
        assertEquals("ダート 主 Lv.1-4 / 上 Lv.5", dirt.full());
        assertEquals("ダート 主Lv.1-4/上5", dirt.compact());
        assertEquals("ダート 主1-4/上5", dirt.bare());

        PureRules.CodexLeftVariants gokujo =
                PureRules.codexRarityLeftVariants(
                        new CodexEntry("GOKUJO", "極上", 0, 0, 0, 0, 1, "", false));
        assertEquals("極上（実物景品抽選）", gokujo.full());
        assertEquals(gokujo.full(), gokujo.compact());
        assertEquals(gokujo.full(), gokujo.bare());
    }

    @Test
    void codexOwnedRightLabelIsCompressed() {
        assertEquals("12回", PureRules.codexOwnedRightLabel(12));
        assertEquals("0回", PureRules.codexOwnedRightLabel(0));
        assertEquals("0回", PureRules.codexOwnedRightLabel(-3));
    }

    @Test
    void codexLeftLabelsFitBothStageWidthsForEveryDemoRarityRow() {
        // Mirrors the demo codex injected by triggerDemoHistoryCodexForTest (bot shots 12/12b).
        List<CodexEntry> demo =
                List.of(
                        new CodexEntry("DIRT", "ダート", 1, 4, 5, 5, 12, "", false),
                        new CodexEntry("POTETO", "ポテト", 1, 6, 7, 7, 8, "", false),
                        new CodexEntry("COMMON", "コモン", 1, 9, 10, 10, 20, "", false),
                        new CodexEntry("UNCOMMON", "アンコモン", 12, 30, 31, 45, 6, "", false),
                        new CodexEntry("RARE", "レア", 28, 58, 59, 95, 4, "", false),
                        new CodexEntry("EPIC", "エピック", 70, 150, 151, 280, 3, "", false),
                        new CodexEntry("ULTIMATE", "アルティメット", 200, 420, 421, 700, 2, "", false),
                        new CodexEntry("LEGENDARY", "レジェンダリー", 500, 1000, 1001, 1550, 1, "", false),
                        new CodexEntry("GODLIKE", "ゴッド", 1000, 1550, 1551, 1900, 0, "", false),
                        new CodexEntry("MORIMORI", "かんたもりもり", 1500, 1850, 1851, 2048, 0, "", false),
                        new CodexEntry("GOKUJO", "極上", 0, 0, 0, 0, 1, "", false));
        for (CodexEntry entry : demo) {
            PureRules.CodexLeftVariants v = PureRules.codexRarityLeftVariants(entry);
            String right = PureRules.codexOwnedRightLabel(entry.ownedCount());
            for (int innerW : new int[] {200, 268}) {
                int budget = GachaLayoutMath.codexLeftMaxWidth(innerW, mcWidth(right));
                String picked =
                        PureRules.pickCodexLeftLabel(
                                v.full(), v.compact(), v.bare(), budget,
                                FuguGachaScreenPureLogicTest::mcWidth);
                assertTrue(
                        mcWidth(picked) <= budget,
                        entry.rarity() + " innerW=" + innerW + " picked=" + picked
                                + " width=" + mcWidth(picked) + " budget=" + budget);
                assertFalse(picked.endsWith("…"), "no trailing ellipsis for " + entry.rarity());
            }
        }
        // DIRT still gets the faithful full form at 360px; MORIMORI needs the compact form.
        PureRules.CodexLeftVariants dirt = PureRules.codexRarityLeftVariants(demo.get(0));
        assertEquals(
                dirt.full(),
                PureRules.pickCodexLeftLabel(dirt.full(), dirt.compact(), dirt.bare(), 169,
                        FuguGachaScreenPureLogicTest::mcWidth));
        PureRules.CodexLeftVariants morimori = PureRules.codexRarityLeftVariants(demo.get(9));
        assertEquals(
                morimori.compact(),
                PureRules.pickCodexLeftLabel(morimori.full(), morimori.compact(), morimori.bare(), 175,
                        FuguGachaScreenPureLogicTest::mcWidth));
        // Worst case ownedCount=300 at 360px: even the compact MORIMORI form is too wide, so
        // the bare variant (still showing every number) is picked.
        int worstBudget = GachaLayoutMath.codexLeftMaxWidth(200, mcWidth("300回"));
        assertEquals(163, worstBudget);
        assertEquals(
                morimori.bare(),
                PureRules.pickCodexLeftLabel(
                        morimori.full(), morimori.compact(), morimori.bare(), worstBudget,
                        FuguGachaScreenPureLogicTest::mcWidth));
    }

    @Test
    void collectedPrizeLabelShortensEnchantAndFitsCompactWidth() {
        String label =
                PureRules.collectedPrizeLabel("ダイヤモンドのチェストプレート", "ダメージ軽減");
        assertEquals("ダイヤモンドのチェストプレート（軽減）", label);
        assertEquals("焼きジャガイモ", PureRules.collectedPrizeLabel("焼きジャガイモ", ""));
        // Unique-list row at 360px: "・" + label + ribbon offset + right reserve fits 200.
        int budget = GachaLayoutMath.codexLeftMaxWidth(200, mcWidth("1回"));
        assertTrue(mcWidth("・" + label) <= budget, "unique label fits: " + label);
    }

    @Test
    void rarityColorArgbMatchesTicketShelfTokens() {
        assertEquals(0xFFE066FF, PureRules.rarityColorArgb("EPIC"));
        assertEquals(0xFFFF4455, PureRules.rarityColorArgb("GOKUJO"));
        assertEquals(0xFF32CD32, PureRules.rarityColorArgb("morimori"));
        assertEquals(0xFFB8C0CC, PureRules.rarityColorArgb("UNKNOWN"));
        assertEquals(0xFFB8C0CC, PureRules.rarityColorArgb(null));
    }

    @Test
    void multiHeaderStripsDecorationsAtNarrowWidthWithoutEllipsis() {
        // 360x226 stage: header budget is stageW - 18 = 194.
        String narrow =
                PureRules.multiHeaderText(
                        10, "MYTHIC", true, 194, FuguGachaScreenPureLogicTest::mcWidth);
        assertEquals("まとめ開封 ×10連 — 最高 [MYTHIC] 昇格!", narrow);
        assertTrue(mcWidth(narrow) <= 194, "narrow header fits");
        assertFalse(narrow.endsWith("✦"), "no trailing decoration at narrow width");
        assertFalse(narrow.contains("…"), "no ellipsis in the narrow header");
        // Max stage (280 - 18 = 262) keeps the decorated form.
        assertEquals(
                "✦ まとめ開封 ×10連 — 最高 [MYTHIC] ✦昇格!",
                PureRules.multiHeaderText(
                        10, "MYTHIC", true, 262, FuguGachaScreenPureLogicTest::mcWidth));
        // LEGENDARY without fakeout fits even at narrow width in the decorated form.
        assertEquals(
                "✦ まとめ開封 ×10連 — 最高 [LEGENDARY]",
                PureRules.multiHeaderText(
                        10, "LEGENDARY", false, 194, FuguGachaScreenPureLogicTest::mcWidth));
    }
}
