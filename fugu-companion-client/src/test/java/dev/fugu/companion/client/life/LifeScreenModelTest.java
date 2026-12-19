package dev.fugu.companion.client.life;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.life.LifeScreenModel.CodexJobView;
import dev.fugu.companion.client.life.LifeScreenModel.EconomyView;
import dev.fugu.companion.client.life.LifeScreenModel.LifeRosterView;
import dev.fugu.companion.client.life.LifeScreenModel.MasteryView;
import dev.fugu.companion.client.life.LifeScreenModel.MilestoneRowView;
import dev.fugu.companion.client.life.LifeScreenModel.QuestRowView;
import dev.fugu.companion.client.life.LifeScreenModel.QuestStatus;
import dev.fugu.companion.client.life.LifeScreenModel.SettingsFlagsView;
import dev.fugu.companion.client.life.LifeScreenModel.SkillSlotView;
import dev.fugu.companion.client.life.LifeScreenModel.WeeklyTrialRowView;
import dev.fugu.companion.client.life.LifeScreenModel.WeeklyTrialView;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LifeScreenModelTest {
    @Test
    void sevenJobsMatchConfirmedNamesAndWireOrdinals() {
        assertEquals(7, LifeJob.values().length);
        assertEquals("採掘師", LifeJob.MINER.japaneseName());
        assertEquals("農林料理師", LifeJob.HARVESTER_CHEF.japaneseName());
        assertEquals("漁師", LifeJob.ANGLER.japaneseName());
        assertEquals("鍛冶職人", LifeJob.BLACKSMITH.japaneseName());
        assertEquals("錬金術師", LifeJob.ALCHEMIST.japaneseName());
        assertEquals("建築士", LifeJob.ARCHITECT.japaneseName());
        assertEquals("探検家", LifeJob.EXPLORER.japaneseName());
        for (LifeJob job : LifeJob.values()) {
            assertEquals(job.ordinal(), job.wireOrdinal(), job.name());
        }
        assertEquals(LifeJob.ANGLER, LifeJob.fromOrdinal(2));
        assertNull(LifeJob.fromOrdinal(7));
        assertNull(LifeJob.fromOrdinal(-1));
        assertEquals("", LifeJob.japaneseNameOf(99));
    }

    @Test
    void directCommandTableCoversSection61Commands() {
        assertEquals("fish", LifeJob.ANGLER.directCommand());
        assertEquals("/fish", LifeJob.ANGLER.directCommandDisplay());
        assertEquals("alchemy", LifeJob.ALCHEMIST.directCommand());
        assertEquals("cook", LifeJob.HARVESTER_CHEF.directCommand());
        assertEquals("forge", LifeJob.BLACKSMITH.directCommand());
        assertEquals(List.of("forge", "craftlevel"), LifeJob.BLACKSMITH.directCommands());
        assertEquals("shop", LifeJob.MINER.directCommand());
        assertFalse(LifeJob.ARCHITECT.hasDirectCommand());
        assertFalse(LifeJob.EXPLORER.hasDirectCommand());
        assertEquals("", LifeJob.ARCHITECT.directCommandDisplay());

        Set<String> union = new HashSet<>();
        for (LifeJob job : LifeJob.values()) {
            union.addAll(job.directCommands());
        }
        assertEquals(
                Set.of("fish", "alchemy", "craftlevel", "forge", "cook", "shop"), union);
        assertEquals(Set.copyOf(LifeJob.SECTION_6_1_COMMANDS), union);
    }

    @Test
    void fiveTabsMatchSpecOrderAndLabels() {
        assertEquals(5, LifeTab.values().length);
        assertEquals("生活職一覧", LifeTab.ROSTER.label());
        assertEquals("スキル＆熟練", LifeTab.SKILLS.label());
        assertEquals("ギルド依頼", LifeTab.QUESTS.label());
        assertEquals("収支・税・国庫", LifeTab.ECONOMY.label());
        assertEquals("実績＆マルチ特典", LifeTab.MILESTONES.label());
        assertEquals(LifeTab.QUESTS, LifeTab.fromIndex(2));
        assertEquals(LifeTab.MILESTONES, LifeTab.fromIndex(99));
        assertEquals(LifeTab.ROSTER, LifeTab.fromIndex(-3));
    }

    @Test
    void rosterViewDerivesMainRankAndXpDisplay() {
        LifeRosterView main2 = LifeRosterView.of(2, 10, 2, 100, 475, List.of(2, 4));
        assertEquals("漁師", main2.jobName());
        assertEquals("Lv10", main2.levelLabel());
        assertEquals("徒弟", main2.rankTitle());
        assertTrue(main2.main());
        assertEquals(0, main2.mainSlot());
        assertEquals("fish", main2.directCommand());
        // B-284 tags: mains show +20%, non-mains show sub XP 50%.
        assertEquals("（メイン +20%）", main2.mainTagLabel());
        assertEquals("（メイン1 +20%）", main2.mainSlotTagLabel());

        LifeRosterView mainSecond = LifeRosterView.of(4, 25, 3, 0, 800, List.of(2, 4));
        assertEquals(1, mainSecond.mainSlot());
        assertEquals("一人前", mainSecond.rankTitle());
        assertEquals("（メイン +20%）", mainSecond.mainTagLabel());
        assertEquals("（メイン2 +20%）", mainSecond.mainSlotTagLabel());

        LifeRosterView notMain = LifeRosterView.of(0, 1, 1, 0, 120, List.of(2, 4));
        assertFalse(notMain.main());
        assertEquals(-1, notMain.mainSlot());
        assertEquals("（サブ XP 50%）", notMain.mainTagLabel());
        assertEquals("（サブ XP 50%）", notMain.mainSlotTagLabel());
        assertEquals("shop", notMain.directCommand());

        assertEquals(100.0 / 475.0, main2.xpFraction(), 1e-9);
        assertEquals(21, main2.xpPercent());

        LifeRosterView maxed = LifeRosterView.of(6, 100, 10, 0, 0, false, -1);
        assertTrue(maxed.isMaxLevel());
        assertEquals(1.0, maxed.xpFraction());
        assertEquals("究極", maxed.rankTitle());

        // Negative raw values are sanitized for display only.
        LifeRosterView sanitized = LifeRosterView.of(1, 0, 0, -5, -1, false, -1);
        assertEquals(1, sanitized.level());
        assertEquals(1, sanitized.rankTier());
        assertEquals(0L, sanitized.xpInLevel());
    }

    @Test
    void rankTierBoundariesMirrorXpCurve() {
        assertEquals(1, LifeRosterView.rankTierForLevel(1));
        assertEquals(1, LifeRosterView.rankTierForLevel(9));
        assertEquals(2, LifeRosterView.rankTierForLevel(10));
        assertEquals(2, LifeRosterView.rankTierForLevel(19));
        assertEquals(3, LifeRosterView.rankTierForLevel(20));
        assertEquals(8, LifeRosterView.rankTierForLevel(79));
        assertEquals(9, LifeRosterView.rankTierForLevel(80));
        assertEquals(9, LifeRosterView.rankTierForLevel(99));
        assertEquals(10, LifeRosterView.rankTierForLevel(100));
        assertEquals("見習い", LifeRosterView.rankTitleForTier(1));
        assertEquals("匠", LifeRosterView.rankTitleForTier(5));
        assertEquals("伝説", LifeRosterView.rankTitleForTier(9));
    }

    @Test
    void skillSlotViewComputesSkillIdAndUnlockRule() {
        SkillSlotView miner1 = SkillSlotView.of(0, 1, 0, true);
        assertEquals(0, miner1.skillId());
        assertEquals("スロット1", miner1.slotLabel());

        SkillSlotView explorer2 = SkillSlotView.of(6, 2, 1, 25);
        assertEquals(13, explorer2.skillId());
        assertTrue(explorer2.unlocked());

        SkillSlotView locked = SkillSlotView.of(6, 2, 1, 24);
        assertFalse(locked.unlocked());

        SkillSlotView invalidJob = SkillSlotView.of(9, 1, 0, true);
        assertEquals(-1, invalidJob.skillId());
        assertEquals("", invalidJob.jobName());
    }

    @Test
    void questRowViewDerivesClaimableAndRerollableFromWireStatus() {
        QuestRowView completed = QuestRowView.of(0, 0, 0, "mine_iron", 10, 10, 100_000L, 250L, 1, false);
        assertTrue(completed.claimable());
        assertFalse(completed.rerollable());
        assertTrue(completed.isComplete());
        assertEquals(1.0, completed.progressFraction());
        assertEquals("採掘師", completed.jobName());
        assertEquals("初級", completed.tierLabel());
        assertEquals(QuestStatus.COMPLETED, completed.statusEnum());
        assertEquals("完了（受取可能）", completed.statusLabel());

        QuestRowView active = QuestRowView.of(1, 1, 2, "catch_fish", 3, 10, 250_000L, 600L, 0, false);
        assertFalse(active.claimable());
        assertTrue(active.rerollable(), "ACTIVE + unused daily reroll is rerollable");
        assertEquals("中級", active.tierLabel());

        QuestRowView activeUsed = QuestRowView.of(1, 1, 2, "catch_fish", 3, 10, 250_000L, 600L, 0, true);
        assertFalse(activeUsed.rerollable(), "daily reroll already used");

        QuestRowView claiming = QuestRowView.of(2, 2, 3, "forge_item", 5, 5, 400_000L, 1_200L, 2, false);
        assertFalse(claiming.claimable());
        assertFalse(claiming.rerollable());
        assertEquals("熟練", claiming.tierLabel());
        assertEquals(QuestStatus.CLAIMING, claiming.statusEnum());
    }

    @Test
    void economyViewTaxDisplayUsesConfirmedTiers() {
        EconomyView free = EconomyView.of(1_000_000L, 0L, 0, false, false);
        assertEquals("0%", free.taxTierLabel());
        assertEquals(1_000_000L, free.netMinor());
        assertEquals(1_000_000.0 / 1_500_000.0, free.tier1ProgressFraction(), 1e-9);
        assertEquals(0.0, free.tier2ProgressFraction());
        assertTrue(free.canFreeSwitchToday());

        EconomyView mid = EconomyView.of(3_000_000L, 75_000L, 1, true, false);
        assertEquals("5%", mid.taxTierLabel());
        assertEquals(2_925_000L, mid.netMinor());
        assertEquals(1.0, mid.tier1ProgressFraction());
        assertEquals(1_500_000.0 / 3_500_000.0, mid.tier2ProgressFraction(), 1e-9);
        assertFalse(mid.canFreeSwitchToday());

        EconomyView high = EconomyView.of(9_000_000L, 575_000L, 2, false, true);
        assertEquals("10%", high.taxTierLabel());
        assertEquals(1.0, high.tier2ProgressFraction());
        assertFalse(high.canFreeSwitchToday(), "pending switch blocks free switch display");

        EconomyView empty = EconomyView.of(0L, 0L, 0, false, false);
        assertEquals(0L, empty.netMinor());
        assertEquals(0.0, empty.tier1ProgressFraction());
    }

    @Test
    void milestoneAndSettingsViewsKeepWireSemantics() {
        MilestoneRowView claimable = MilestoneRowView.of(3, 40, 700_000L, 1);
        assertTrue(claimable.claimable());
        assertEquals("鍛冶職人", claimable.jobName());
        assertTrue(claimable.reachedAt(40));
        assertFalse(claimable.reachedAt(39));
        assertFalse(MilestoneRowView.of(3, 40, 700_000L, 0).claimable(), "LOCKED is not claimable");
        assertTrue(MilestoneRowView.isMilestoneLevel(25));
        assertFalse(MilestoneRowView.isMilestoneLevel(26));

        SettingsFlagsView settings = SettingsFlagsView.of(false, 2, true, 1, 0xFFL);
        assertFalse(settings.hudEnabled());
        assertTrue(settings.autoConsentDeny());
        assertEquals("ゴースト表示", settings.wandModeLabel());
        assertEquals(0xFL, settings.featureFlagsMask(), "undefined flag bits masked out");
        assertTrue(settings.isPaidSwitchEnabled());
        assertTrue(settings.isRealPayoutEnabled());
        assertTrue(settings.hasPinnedQuest());
        assertEquals("依頼枠2", settings.pinnedSlotLabel());

        SettingsFlagsView sandbox = SettingsFlagsView.of(true, 0, false, -1, 0L);
        assertFalse(sandbox.isPaidSwitchEnabled());
        assertFalse(sandbox.isWandExecEnabled());
        assertFalse(sandbox.isEscrowEnabled());
        assertFalse(sandbox.isRealPayoutEnabled());
        assertEquals("なし", sandbox.pinnedSlotLabel());
        assertEquals("オフ", sandbox.wandModeLabel());
    }

    @Test
    void milestoneMainOnlyLabelAppliesOnlyToReachedNonMainLv60Plus() {
        // B-284: non-main job that already reached Lv60/80/100 (server LOCKED)
        // is shown as メイン限定 and stays non-claimable.
        LifeRosterView subLv65 = LifeRosterView.of(0, 65, 7, 0, 1000, List.of(2, 4));
        MilestoneRowView sub60 = MilestoneRowView.of(0, 60, 1_200_000L, 0);
        assertTrue(sub60.mainOnly(subLv65));
        assertTrue(sub60.mainOnly(false, 65));
        assertEquals("メイン限定", sub60.statusLabel(subLv65));
        assertEquals("メイン限定", sub60.statusLabel(false, 65));
        assertFalse(sub60.claimable(), "main-only rows must stay non-claimable");
        assertEquals("ロック中", sub60.statusLabel(), "plain label stays available");

        MilestoneRowView sub100 = MilestoneRowView.of(0, 100, 3_500_000L, 0);
        LifeRosterView subLv100 = LifeRosterView.of(0, 100, 10, 0, 0, List.of(2, 4));
        assertTrue(sub100.mainOnly(subLv100));
        assertEquals("メイン限定", sub100.statusLabel(subLv100));

        // Not reached yet: plain locked even for a non-main Lv60+ milestone.
        LifeRosterView subLv59 = LifeRosterView.of(0, 59, 6, 0, 1000, List.of(2, 4));
        assertFalse(sub60.mainOnly(subLv59));
        assertEquals("ロック中", sub60.statusLabel(subLv59));
        LifeRosterView subLv80 = LifeRosterView.of(0, 80, 9, 0, 1000, List.of(2, 4));
        assertFalse(sub100.mainOnly(subLv80), "Lv80 has not reached the Lv100 milestone");
        assertEquals("ロック中", sub100.statusLabel(subLv80));

        // Main job rows are never main-only.
        LifeRosterView mainLv65 = LifeRosterView.of(2, 65, 7, 0, 1000, List.of(2, 4));
        MilestoneRowView main60Locked = MilestoneRowView.of(2, 60, 1_200_000L, 0);
        assertFalse(main60Locked.mainOnly(mainLv65));
        assertEquals("ロック中", main60Locked.statusLabel(mainLv65));
        MilestoneRowView main60Claimable = MilestoneRowView.of(2, 60, 1_200_000L, 1);
        assertFalse(main60Claimable.mainOnly(mainLv65));
        assertEquals("受取可能", main60Claimable.statusLabel(mainLv65));

        // Lv10/25/40 keep the plain locked label for non-mains.
        MilestoneRowView sub40 = MilestoneRowView.of(0, 40, 700_000L, 0);
        assertFalse(sub40.mainOnly(subLv65));
        assertEquals("ロック中", sub40.statusLabel(subLv65));

        // Non-locked statuses are never main-only, and a missing roster falls back.
        MilestoneRowView sub60Claimable = MilestoneRowView.of(0, 60, 1_200_000L, 1);
        assertFalse(sub60Claimable.mainOnly(subLv65));
        assertEquals("受取可能", sub60Claimable.statusLabel(subLv65));
        assertFalse(sub60.mainOnly(null));
        assertEquals("ロック中", sub60.statusLabel((LifeRosterView) null));

        // Strict match with the core rule: only 60/80/100 are main-only.
        assertTrue(MilestoneRowView.isMainOnlyMilestoneLevel(60));
        assertTrue(MilestoneRowView.isMainOnlyMilestoneLevel(80));
        assertTrue(MilestoneRowView.isMainOnlyMilestoneLevel(100));
        assertFalse(MilestoneRowView.isMainOnlyMilestoneLevel(40));
        assertFalse(MilestoneRowView.isMainOnlyMilestoneLevel(25));
        assertFalse(MilestoneRowView.isMainOnlyMilestoneLevel(10));
        assertFalse(MilestoneRowView.isMainOnlyMilestoneLevel(59));
        assertFalse(MilestoneRowView.isMainOnlyMilestoneLevel(61));
        assertFalse(MilestoneRowView.isMainOnlyMilestoneLevel(70));
        assertFalse(MilestoneRowView.isMainOnlyMilestoneLevel(79));
        assertFalse(MilestoneRowView.isMainOnlyMilestoneLevel(81));
        assertFalse(MilestoneRowView.isMainOnlyMilestoneLevel(99));
        assertFalse(MilestoneRowView.isMainOnlyMilestoneLevel(101));
        assertFalse(MilestoneRowView.isMainOnlyMilestoneLevel(0));
        assertFalse(MilestoneRowView.isMainOnlyMilestoneLevel(-1));

        // A hypothetical non-milestone level between 60 and 100 is never main-only.
        MilestoneRowView sub70 = MilestoneRowView.of(0, 70, 0L, 0);
        assertFalse(sub70.mainOnly(subLv100));
        assertEquals("ロック中", sub70.statusLabel(subLv100));
    }

    @Test
    void screenModelAssemblesWithHelpersAndEmpties() {
        LifeScreenModel model =
                new LifeScreenModel(
                        List.of(
                                LifeRosterView.of(4, 30, 4, 10, 900, List.of(2, 4)),
                                LifeRosterView.of(2, 10, 2, 5, 475, List.of(2, 4)),
                                LifeRosterView.of(0, 5, 1, 0, 200, List.of(2, 4))),
                        List.of(SkillSlotView.of(2, 1, 0, true), SkillSlotView.of(2, 2, 1, 10)),
                        List.of(
                                QuestRowView.of(0, 0, 0, "mine_iron", 10, 10, 100_000L, 250L, 1, false),
                                QuestRowView.of(1, 1, 2, "catch_fish", 2, 10, 250_000L, 600L, 0, false)),
                        EconomyView.of(500_000L, 0L, 0, false, false),
                        List.of(MilestoneRowView.of(2, 10, 150_000L, 1)),
                        SettingsFlagsView.of(true, 1, false, -1, 0L),
                        "2026-12-16",
                        42L);

        assertEquals("2026-12-16", model.dayKey());
        assertEquals(42L, model.stateVersion());
        assertEquals(List.of(2, 4), model.mainJobIds(), "mains in slot order (2 first, then 4)");
        assertEquals(1, model.claimableQuests().size());
        assertEquals(1, model.rerollableQuests().size());
        assertEquals(1, model.claimableMilestones().size());
        assertEquals(2, model.skillSlotsForJob(2).size());
        assertTrue(model.questBySlot(0).isPresent());
        assertTrue(model.rosterForJob(0).isPresent());

        LifeScreenModel empty = LifeScreenModel.empty();
        assertTrue(empty.roster().isEmpty());
        assertTrue(empty.mainJobs().isEmpty());
        assertEquals(0L, empty.economy().dailyGrossMinor());

        LifeScreenModel nulls = new LifeScreenModel(null, null, null, null, null, null, null, -1L);
        assertTrue(nulls.roster().isEmpty());
        assertEquals("", nulls.dayKey());
        assertEquals(0L, nulls.stateVersion());
    }

    @Test
    void masteryViewRankXpAndMilestonesDeriveFromClampedServerValues() {
        assertEquals(25_000L, MasteryView.XP_PER_RANK);
        assertEquals(250_000L, MasteryView.MAX_XP);
        assertEquals(5_000L, MasteryView.WEEKLY_REWARD_XP);
        assertEquals(2_000, MasteryView.WEEKLY_XP_GOAL);
        assertEquals(10, MasteryView.MAX_RANK);

        MasteryView zero = MasteryView.zero(3);
        assertEquals(3, zero.jobId());
        assertEquals("鍛冶職人", zero.jobName());
        assertEquals("M0", zero.rankLabel());
        assertEquals(0, zero.xpIntoRank());
        assertEquals(25_000L, zero.xpToNextRank());
        assertEquals(0.0, zero.xpFraction(), 1e-9);
        assertEquals(0, zero.cooldownReductionPercent());
        assertFalse(zero.isMaxRank());
        assertFalse(zero.badgeUnlocked());
        assertFalse(zero.recipeUnlocked());
        assertFalse(zero.ultimateUnlocked());

        MasteryView m1 = MasteryView.of(0, 27_500L, 1, 0);
        assertEquals("M1", m1.rankLabel());
        assertEquals(2_500, m1.xpIntoRank());
        assertEquals(22_500L, m1.xpToNextRank());
        assertEquals(0.1, m1.xpFraction(), 1e-9);
        assertEquals(1, m1.cooldownReductionPercent());
        assertTrue(m1.badgeUnlocked());
        assertTrue(m1.milestoneUnlocked(1));
        assertFalse(m1.milestoneUnlocked(2));

        MasteryView m5 = MasteryView.of(2, 125_000L, 5, 2);
        assertEquals(0, m5.xpIntoRank());
        assertEquals(2, m5.passiveTier());
        assertEquals(5, m5.cooldownReductionPercent());
        assertFalse(m5.recipeUnlocked());
        assertTrue(m5.milestoneUnlocked(5));
        assertFalse(m5.milestoneUnlocked(8));
        assertFalse(m5.milestoneUnlocked(3), "3 is not a fixed milestone");
        assertFalse(m5.milestoneUnlocked(0), "0 is not a fixed milestone");

        MasteryView m10 = MasteryView.of(6, 250_000L, 10, 1);
        assertEquals("M10", m10.rankLabel());
        assertEquals(250_000, m10.xpIntoRank());
        assertEquals(0L, m10.xpToNextRank());
        assertEquals(1.0, m10.xpFraction(), 1e-9);
        assertEquals(10, m10.cooldownReductionPercent());
        assertTrue(m10.isMaxRank());
        assertTrue(m10.recipeUnlocked());
        assertTrue(m10.ultimateUnlocked());
        assertTrue(m10.milestoneUnlocked(10));

        // Display-only sanitization; rank is trusted after clamping, never re-derived.
        MasteryView clamped = MasteryView.of(99, -1L, 99, -3);
        assertEquals(6, clamped.jobId());
        assertEquals(0L, clamped.masteryXp());
        assertEquals(10, clamped.rank());
        assertEquals(0, clamped.proofCount());
        assertEquals(0, MasteryView.of(-1, 999_999L, -1, 0).jobId());
        assertEquals(250_000L, MasteryView.of(-1, 999_999L, -1, 0).masteryXp());
        assertEquals(0, MasteryView.of(-1, 999_999L, -1, 0).rank());
    }

    @Test
    void masteryPassiveDisplayMirrorsServerTable() {
        // rank gate: NONE below M2, tier I at M2, tier II at M5.
        assertEquals(0, MasteryView.of(0, 25_000L, 1, 0).passiveTier());
        assertEquals("未解禁（M2）", MasteryView.of(0, 25_000L, 1, 0).passiveTierLabel());
        assertEquals("―", MasteryView.of(0, 25_000L, 1, 0).passiveValueLabel());
        assertEquals(1, MasteryView.of(0, 50_000L, 2, 0).passiveTier());
        assertEquals("極意 I（M2）", MasteryView.of(0, 50_000L, 2, 0).passiveTierLabel());
        assertEquals(2, MasteryView.of(0, 125_000L, 5, 0).passiveTier());
        assertEquals("極意 II（M5）", MasteryView.of(0, 125_000L, 5, 0).passiveTierLabel());

        assertPassiveDisplay(0, "鉱脈ソナー持続", "1.0秒", "2.0秒");
        assertPassiveDisplay(1, "料理★率", "+0.5%pt", "+1%pt");
        assertPassiveDisplay(2, "撒き餌・ナブラ持続", "5.0秒", "10.0秒");
        assertPassiveDisplay(3, "砥石持続", "+2分30秒", "+5分");
        assertPassiveDisplay(4, "ボス霊薬持続", "15.0秒", "30.0秒");
        assertPassiveDisplay(5, "空中足場持続", "1.0秒", "2.0秒");
        assertPassiveDisplay(6, "秘宝コンパス範囲", "+2m", "+4m");
    }

    private static void assertPassiveDisplay(int jobId, String name, String tier1, String tier2) {
        assertEquals(name, MasteryView.of(jobId, 50_000L, 2, 0).passiveName(), "job " + jobId);
        assertEquals(tier1, MasteryView.of(jobId, 50_000L, 2, 0).passiveValueLabel(), "job " + jobId + " I");
        assertEquals(tier2, MasteryView.of(jobId, 125_000L, 5, 0).passiveValueLabel(), "job " + jobId + " II");
    }

    @Test
    void weeklyTrialRowDerivesChoiceAndStatusLabels() {
        assertEquals(0, WeeklyTrialRowView.CHOICE_NONE);
        assertEquals(1, WeeklyTrialRowView.CHOICE_BOSS_ITEM);
        assertEquals(2, WeeklyTrialRowView.CHOICE_JOB_XP);
        assertEquals(0, WeeklyTrialRowView.STATUS_ACTIVE);
        assertEquals(1, WeeklyTrialRowView.STATUS_COMPLETED);
        assertEquals(2, WeeklyTrialRowView.STATUS_CLAIMED);

        WeeklyTrialRowView none = WeeklyTrialRowView.of(3, 0, 0, 0, true);
        assertEquals("鍛冶職人", none.jobName());
        assertFalse(none.selected());
        assertTrue(none.canChoose());
        assertFalse(none.claimable());
        assertFalse(none.claimed());
        assertEquals(0.0, none.progressFraction(), 1e-9);
        assertEquals("未選択", none.choiceLabel());
        assertEquals("進行中", none.statusLabel());
        assertFalse(WeeklyTrialRowView.of(3, 0, 0, 0, false).canChoose(), "not eligible");

        WeeklyTrialRowView boss = WeeklyTrialRowView.of(0, 1, 1, 0, true);
        assertTrue(boss.selected());
        assertTrue(boss.isBossItemChoice());
        assertFalse(boss.canChoose());
        assertTrue(boss.claimable());
        assertFalse(boss.claimed());
        assertEquals("①ボス加工品納品", boss.choiceLabel());
        assertEquals("受取可能", boss.statusLabel());

        WeeklyTrialRowView xp = WeeklyTrialRowView.of(2, 2, 0, 1_000, true);
        assertTrue(xp.isJobXpChoice());
        assertFalse(xp.claimable());
        assertEquals(0.5, xp.progressFraction(), 1e-9);
        assertEquals("②作業XP 2,000", xp.choiceLabel());
        assertEquals("進行中", xp.statusLabel());

        WeeklyTrialRowView claimed = WeeklyTrialRowView.of(6, 2, 2, 2_000, false);
        assertEquals(1.0, claimed.progressFraction(), 1e-9);
        assertTrue(claimed.claimed());
        assertFalse(claimed.claimable());
        assertEquals("受取済み", claimed.statusLabel());

        WeeklyTrialRowView clamped = WeeklyTrialRowView.of(99, 9, -9, 9_999, true);
        assertEquals(6, clamped.jobId());
        assertEquals(2, clamped.choice());
        assertEquals(0, clamped.status());
        assertEquals(2_000, clamped.progressXp());
        assertEquals(0, WeeklyTrialRowView.of(-1, -1, 0, -5, false).progressXp());
    }

    @Test
    void codexJobViewCountsSlotsAndDecorations() {
        assertEquals(5, CodexJobView.SLOT_COUNT);
        assertEquals("王殺しの霊薬", CodexJobView.slotLabel(0));
        assertEquals("ボス料理", CodexJobView.slotLabel(1));
        assertEquals("砥石・補強", CodexJobView.slotLabel(2));
        assertEquals("極意品", CodexJobView.slotLabel(3));
        assertEquals("週次納品", CodexJobView.slotLabel(4));
        assertEquals("霊薬", CodexJobView.slotShortLabel(0));
        assertEquals("料理", CodexJobView.slotShortLabel(1));
        assertEquals("砥具", CodexJobView.slotShortLabel(2));
        assertEquals("極意", CodexJobView.slotShortLabel(3));
        assertEquals("週次", CodexJobView.slotShortLabel(4));

        CodexJobView empty = CodexJobView.of(4, 0);
        assertEquals("錬金術師", empty.jobName());
        assertEquals(0, empty.unlockedCount());
        assertFalse(empty.titleUnlocked());
        assertFalse(empty.badgeUnlocked());
        assertFalse(empty.particleUnlocked());
        assertEquals(0, empty.decorationMask());

        CodexJobView bits = CodexJobView.of(0, 0b00101);
        assertTrue(bits.slotUnlocked(0));
        assertFalse(bits.slotUnlocked(1));
        assertTrue(bits.slotUnlocked(2));
        assertFalse(bits.slotUnlocked(3));
        assertFalse(bits.slotUnlocked(4));
        assertFalse(bits.slotUnlocked(-1));
        assertFalse(bits.slotUnlocked(5));
        assertEquals(2, bits.unlockedCount());

        CodexJobView three = CodexJobView.of(0, 0b00111);
        assertTrue(three.titleUnlocked());
        assertFalse(three.badgeUnlocked());
        assertEquals(1, three.decorationMask());

        CodexJobView four = CodexJobView.of(0, 0b01111);
        assertTrue(four.badgeUnlocked());
        assertFalse(four.particleUnlocked());
        assertEquals(3, four.decorationMask());

        CodexJobView full = CodexJobView.of(0, 31);
        assertEquals(5, full.unlockedCount());
        assertTrue(full.titleUnlocked());
        assertTrue(full.badgeUnlocked());
        assertTrue(full.particleUnlocked());
        assertEquals(7, full.decorationMask());

        assertEquals(6, CodexJobView.of(99, 99).jobId());
        assertEquals(31, CodexJobView.of(99, 99).slotMask());
        assertEquals(0, CodexJobView.of(-1, -1).jobId());
        assertEquals(0, CodexJobView.of(-1, -1).slotMask());
    }

    @Test
    void waveCSectionsKeepEightArgCompatibilityAndNullNormalization() {
        // Legacy 8-arg constructor: new sections default to empty.
        LifeScreenModel legacy = new LifeScreenModel(null, null, null, null, null, null, null, -1L);
        assertTrue(legacy.mastery().isEmpty());
        assertEquals(WeeklyTrialView.EMPTY, legacy.weeklyTrial());
        assertEquals("", legacy.weeklyTrial().weekKey());
        assertTrue(legacy.weeklyTrial().rows().isEmpty());
        assertTrue(legacy.codex().isEmpty());
        assertEquals(0, legacy.totalCodexUnlocked());
        assertEquals(0L, legacy.totalProofCount());
        assertTrue(legacy.masteryForJob(0).isEmpty());
        assertTrue(legacy.codexForJob(0).isEmpty());
        assertTrue(legacy.weeklyTrialRowForJob(0).isEmpty());
        assertTrue(LifeScreenModel.empty().mastery().isEmpty());
        assertEquals(WeeklyTrialView.EMPTY, LifeScreenModel.empty().weeklyTrial());

        // Full constructor normalizes null Wave C sections the same way.
        LifeScreenModel nullSections =
                new LifeScreenModel(
                        null, null, null, null, null, null, null, 0L, null, null, null);
        assertTrue(nullSections.mastery().isEmpty());
        assertEquals(WeeklyTrialView.EMPTY, nullSections.weeklyTrial());
        assertTrue(nullSections.codex().isEmpty());

        WeeklyTrialView weekly =
                new WeeklyTrialView(
                        null,
                        List.of(
                                WeeklyTrialRowView.of(2, 2, 0, 1_000, true),
                                WeeklyTrialRowView.of(4, 0, 0, 0, true)));
        assertEquals("", weekly.weekKey());
        assertEquals(2, weekly.rows().size());
        assertTrue(weekly.rowForJob(2).isPresent());
        assertEquals("漁師", weekly.rowForJob(2).orElseThrow().jobName());
        assertTrue(weekly.rowForJob(0).isEmpty());
        assertFalse(weekly.isEmpty());
        assertTrue(new WeeklyTrialView("2026-12-21", null).rows().isEmpty());
        assertTrue(new WeeklyTrialView(null, null).rows().isEmpty());

        LifeScreenModel model =
                new LifeScreenModel(
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        "2026-12-21",
                        9L,
                        List.of(
                                MasteryView.of(2, 50_000L, 2, 3),
                                MasteryView.of(4, 0L, 0, 1)),
                        weekly,
                        List.of(CodexJobView.of(2, 0b00111), CodexJobView.of(4, 31)));
        assertTrue(model.masteryForJob(2).isPresent());
        assertEquals(3, model.masteryForJob(2).orElseThrow().proofCount());
        assertTrue(model.codexForJob(4).isPresent());
        assertEquals(8, model.totalCodexUnlocked());
        assertEquals(4L, model.totalProofCount());
        assertTrue(model.weeklyTrialRowForJob(4).isPresent());
        assertEquals(0, model.weeklyTrial().claimableRows().size(), "no claimable rows yet");
    }
}
