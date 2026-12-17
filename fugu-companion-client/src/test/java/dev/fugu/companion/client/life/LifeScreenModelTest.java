package dev.fugu.companion.client.life;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.life.LifeScreenModel.EconomyView;
import dev.fugu.companion.client.life.LifeScreenModel.LifeRosterView;
import dev.fugu.companion.client.life.LifeScreenModel.MilestoneRowView;
import dev.fugu.companion.client.life.LifeScreenModel.QuestRowView;
import dev.fugu.companion.client.life.LifeScreenModel.QuestStatus;
import dev.fugu.companion.client.life.LifeScreenModel.SettingsFlagsView;
import dev.fugu.companion.client.life.LifeScreenModel.SkillSlotView;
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

        LifeRosterView mainSecond = LifeRosterView.of(4, 25, 3, 0, 800, List.of(2, 4));
        assertEquals(1, mainSecond.mainSlot());
        assertEquals("一人前", mainSecond.rankTitle());

        LifeRosterView notMain = LifeRosterView.of(0, 1, 1, 0, 120, List.of(2, 4));
        assertFalse(notMain.main());
        assertEquals(-1, notMain.mainSlot());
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
}
