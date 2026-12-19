package dev.fugu.chatai.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.chatai.consent.ConsentPolicy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class PlayerDataSnapshotTest {

    private static final Pattern UUID_LIKE =
            Pattern.compile(
                    "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    @Test
    void formatForModelRendersTypedSectionsAndMarkers() {
        PlayerDataSnapshot snapshot = sampleSnapshot();
        String text =
                snapshot.formatForModel(
                        ConsentPolicy.Scope.LOCAL_VERIFIED,
                        Set.of(),
                        Set.of(ConsentPolicy.Category.values()));

        assertTrue(text.contains("所持金"), text);
        assertTrue(text.contains("12,345"), text);
        assertTrue(text.contains("採掘師"), text);
        assertTrue(text.contains("レベル10"), text);
        assertTrue(text.contains("次レベルまで残り375"), text);
        assertTrue(text.contains("最大レベル"), text);
        assertTrue(text.contains("石炭の採掘"), text);
        assertTrue(text.contains("[進行中]") || text.contains("進行中"), text);
        assertTrue(text.contains("戦闘職ハンター"), text);
        assertTrue(text.contains("算出SP 9"), text);
        assertTrue(text.contains("20秒程度遅延"), text);
        // Jobs remaining unknown is rendered as unconfirmed, never as zero.
        assertTrue(text.contains("（未確認）"), text);
        // Unavailable fishing section is explicit.
        assertTrue(text.contains("（取得できませんでした）"), text);
        assertFalse(UUID_LIKE.matcher(text).find(), "model text must not contain a UUID: " + text);
    }

    @Test
    void formatForModelRejectsFreeFormCatalogText() {
        PlayerDataSnapshot snapshot =
                new PlayerDataSnapshot(
                        "2026-12-19",
                        0L,
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.available(
                                List.of(
                                        new PlayerDataSnapshot.JobLevel(
                                                "悪意ある。文章です", 1L, 0L, 120L))),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable());
        String text =
                snapshot.formatForModel(
                        ConsentPolicy.Scope.LOCAL_VERIFIED,
                        Set.of(),
                        Set.of(ConsentPolicy.Category.LIFE_JOBS));
        assertFalse(text.contains("悪意ある"), text);
        assertTrue(text.contains("不明な職"), text);
        assertTrue(
                snapshot.allowedFields().stream()
                        .noneMatch(field -> field.key().endsWith(".name")),
                "free-form catalog name must not become an allowed field");
    }

    @Test
    void formatForModelExternalKeepsApprovedCategoriesOnly() {
        PlayerDataSnapshot snapshot = sampleSnapshot();
        String text =
                snapshot.formatForModel(
                        ConsentPolicy.Scope.EXTERNAL,
                        Set.of(ConsentPolicy.Category.BALANCE),
                        Set.of(ConsentPolicy.Category.values()));
        assertTrue(text.contains("所持金"), text);
        assertFalse(text.contains("生活職"), text);
        assertTrue(text.contains("12,345"), text);

        String none =
                snapshot.formatForModel(
                        ConsentPolicy.Scope.EXTERNAL, Set.of(), Set.of(ConsentPolicy.Category.BALANCE));
        assertEquals("", none);
    }

    @Test
    void formatForModelFailsClosedOnNullScopeOrEmptyNeed() {
        PlayerDataSnapshot snapshot = sampleSnapshot();
        assertEquals(
                "",
                snapshot.formatForModel(null, Set.of(), Set.of(ConsentPolicy.Category.BALANCE)));
        assertEquals(
                "",
                snapshot.formatForModel(
                        ConsentPolicy.Scope.LOCAL_VERIFIED, Set.of(), Set.of()));
        assertEquals(
                "",
                snapshot.formatForModel(
                        ConsentPolicy.Scope.LOCAL_VERIFIED, Set.of(), null));
    }

    @Test
    void formatForModelTruncatesToSnapshotLimit() {
        // 900 rows render to roughly 11,600 chars before truncation (600 rows would fit
        // entirely under the 8,000 limit). Equal amounts sort by catalog name, so the
        // lexicographically last material is the one omission must drop.
        List<PlayerDataSnapshot.MaterialCount> materials = new ArrayList<>();
        for (int i = 0; i < 900; i++) {
            materials.add(new PlayerDataSnapshot.MaterialCount("マテリアル" + i, 1L));
        }
        PlayerDataSnapshot snapshot =
                new PlayerDataSnapshot(
                        "2026-12-19",
                        0L,
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.available(materials));
        String text =
                snapshot.formatForModel(
                        ConsentPolicy.Scope.LOCAL_VERIFIED,
                        Set.of(),
                        Set.of(ConsentPolicy.Category.INVENTORY));
        assertTrue(
                text.length() <= FieldAllowList.MAX_SNAPSHOT_CHARS,
                "length=" + text.length());
        assertTrue(text.contains("マテリアル0 ×1"), "first materials must be kept");
        assertFalse(text.contains("マテリアル899"), "later materials must be truncated");
    }

    @Test
    void lifeQuestLabelsDistinguishClaimStates() {
        PlayerDataSnapshot.LifeQuestSlot claiming =
                new PlayerDataSnapshot.LifeQuestSlot(
                        "採掘師", "初級", "石炭の採掘", 10L, 10L, 100_000L, 250L,
                        PlayerDataSnapshot.LifeQuestStatus.CLAIMING);
        PlayerDataSnapshot.LifeQuestSlot completed =
                new PlayerDataSnapshot.LifeQuestSlot(
                        "漁師", "中級", "鯉釣り", 5L, 5L, 250_000L, 600L,
                        PlayerDataSnapshot.LifeQuestStatus.COMPLETED);
        PlayerDataSnapshot.LifeQuestSlot claimed =
                new PlayerDataSnapshot.LifeQuestSlot(
                        "錬金術師", "上級", "秘薬の醸造", 3L, 3L, 400_000L, 1_200L,
                        PlayerDataSnapshot.LifeQuestStatus.CLAIMED);
        PlayerDataSnapshot snapshot =
                new PlayerDataSnapshot(
                        "2026-12-19",
                        0L,
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.available(
                                new PlayerDataSnapshot.LifeQuestSet(
                                        "2026-12-19", List.of(claiming, completed, claimed), true)),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable());
        String text =
                snapshot.formatForModel(
                        ConsentPolicy.Scope.LOCAL_VERIFIED,
                        Set.of(),
                        Set.of(ConsentPolicy.Category.LIFE_QUESTS));
        assertTrue(text.contains("受取処理中（案内のみ）"), text);
        assertTrue(text.contains("完了（受取案内のみ）"), text);
        assertTrue(text.contains("受取済み"), text);
        assertTrue(text.contains("依頼セット全体が隔離されています"), text);
        assertTrue(text.contains("再受取は勧めません"), text);
    }

    @Test
    void emptySnapshotRendersUnavailableMarkersOnly() {
        PlayerDataSnapshot snapshot = PlayerDataSnapshot.empty("2026-12-19", 1L);
        String text =
                snapshot.formatForModel(
                        ConsentPolicy.Scope.LOCAL_VERIFIED,
                        Set.of(),
                        Set.of(ConsentPolicy.Category.BALANCE, ConsentPolicy.Category.RPG));
        assertTrue(text.contains("（取得できませんでした）"), text);
        assertFalse(text.contains("0"), "unavailable values must never render as zero: " + text);
        assertTrue(snapshot.allowedFields().isEmpty());
    }

    @Test
    void hunterSpMatchesCombatCurve() {
        assertEquals(9L, PlayerDataSnapshot.jobPoolTotalSp(1_600L));
        assertEquals(5L, PlayerDataSnapshot.jobPoolTotalSp(0L));
        assertEquals(6L, PlayerDataSnapshot.jobPoolTotalSp(150L));
    }

    @Test
    void lifeHistoryRendersLocallyWithDateJobTemplateAndStatus() {
        PlayerDataSnapshot snapshot = snapshotWithHistory();
        String text =
                snapshot.formatForModel(
                        ConsentPolicy.Scope.LOCAL_VERIFIED,
                        Set.of(),
                        Set.of(ConsentPolicy.Category.LIFE_QUESTS));
        assertTrue(text.contains("過去の依頼履歴（直近7日）"), text);
        assertTrue(text.contains("2026-12-18"), text);
        assertTrue(text.contains("採掘師"), text);
        assertTrue(text.contains("石の採掘"), text);
        assertTrue(text.contains("受取済み"), text);
        assertTrue(text.contains("完了（受取未完了）"), text);
        assertTrue(
                snapshot.allowedFields().stream()
                        .anyMatch(field -> field.key().equals("lifehistory.0.day_key")),
                "history must be projected through typed fields");
    }

    @Test
    void lifeHistoryNeverRendersExternallyEvenWhenApproved() {
        PlayerDataSnapshot snapshot = snapshotWithHistory();
        String text =
                snapshot.formatForModel(
                        ConsentPolicy.Scope.EXTERNAL,
                        Set.of(ConsentPolicy.Category.values()),
                        Set.of(ConsentPolicy.Category.values()));
        assertFalse(text.contains("過去の依頼履歴"), text);
        assertFalse(text.contains("2026-12-18"), text);
        assertFalse(text.contains("石の採掘"), text);
    }

    @Test
    void huntLabelStatesRetentionScope() {
        PlayerDataSnapshot snapshot =
                new PlayerDataSnapshot(
                        "2026-12-19",
                        0L,
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.unavailable(),
                        PlayerDataSnapshot.Section.available(
                                new PlayerDataSnapshot.HuntSummary(7L, "")),
                        PlayerDataSnapshot.Section.unavailable());
        String text =
                snapshot.formatForModel(
                        ConsentPolicy.Scope.LOCAL_VERIFIED,
                        Set.of(),
                        Set.of(ConsentPolicy.Category.HUNT));
        assertTrue(text.contains("直近（当日+前日保持）の残滓受取記録数: 7"), text);
    }

    private static PlayerDataSnapshot snapshotWithHistory() {
        return new PlayerDataSnapshot(
                "2026-12-19",
                1_700_000_100_000L,
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.available(
                        new PlayerDataSnapshot.LifeQuestSet(
                                "2026-12-19",
                                List.of(
                                        new PlayerDataSnapshot.LifeQuestSlot(
                                                "採掘師", "初級", "石炭の採掘", 3L, 10L,
                                                100_000L, 250L,
                                                PlayerDataSnapshot.LifeQuestStatus.ACTIVE)),
                                false)),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.available(
                        List.of(
                                new PlayerDataSnapshot.LifeHistoryEntry(
                                        "2026-12-18", "採掘師", "石の採掘",
                                        PlayerDataSnapshot.LifeQuestStatus.CLAIMED),
                                new PlayerDataSnapshot.LifeHistoryEntry(
                                        "2026-12-13", "鍛冶職人", "鉄の加工",
                                        PlayerDataSnapshot.LifeQuestStatus.COMPLETED))));
    }

    private static PlayerDataSnapshot sampleSnapshot() {
        return new PlayerDataSnapshot(
                "2026-12-19",
                1_700_000_000_000L,
                PlayerDataSnapshot.Section.available(12_345L),
                PlayerDataSnapshot.Section.available(
                        List.of(
                                new PlayerDataSnapshot.JobLevel("採掘師", 10L, 100L, 375L),
                                new PlayerDataSnapshot.JobLevel("漁師", 100L, 0L, null))),
                PlayerDataSnapshot.Section.available(
                        new PlayerDataSnapshot.LifeQuestSet(
                                "2026-12-19",
                                List.of(
                                        new PlayerDataSnapshot.LifeQuestSlot(
                                                "採掘師", "初級", "石炭の採掘", 3L, 10L,
                                                100_000L, 250L,
                                                PlayerDataSnapshot.LifeQuestStatus.ACTIVE)),
                                false)),
                PlayerDataSnapshot.Section.available(
                        new PlayerDataSnapshot.CombatSummary(
                                "ハンター",
                                Map.of("ハンター", 1_600L),
                                600L,
                                900L,
                                9L,
                                2L,
                                3L,
                                1)),
                PlayerDataSnapshot.Section.available(
                        new PlayerDataSnapshot.JobLevel("ハンター", 0L, 1_600L, null)),
                PlayerDataSnapshot.Section.available(
                        List.of(
                                new PlayerDataSnapshot.JobLevel("Hunter", 5L, 40L, null))),
                PlayerDataSnapshot.Section.available(new PlayerDataSnapshot.RpgSummary(12_000L, 3L, 2)),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.available(
                        List.of(new PlayerDataSnapshot.MaterialCount("IRON_SWORD", 1L))));
    }
}
