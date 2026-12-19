package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelView;
import dev.fugu.api.skill.BossProcessingRewards;
import dev.fugu.api.skill.LifeSkillService;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * B-268 砥石・補強の鍛冶職人 Lv10 解禁と生活職 XP 記録条件のテスト。
 *
 * <p>イベントハンドラ自体は Bukkit サーバー必須のため、判定は純関数
 * （{@link BossToolCatalog#blacksmithUnlocked} / {@link BossToolCraftListener#toolCraftAllowed} /
 * {@link BossProcessingAccess} のサービス注入版）で固定し、XP は {@link BossProcessingRewards}
 * ヘルパ経由でフェイク {@link LifeSkillService} を検証する。</p>
 */
class BossToolLevelGateTest {
    /** レベルと記録イベントを差し替え可能なフェイク生活職サービス。 */
    static final class FakeLife implements LifeSkillService {
        int blacksmithLevel = 1;
        LifeActivityEvent recorded;
        int recordCalls;

        @Override
        public int getJobLevel(UUID playerId, LifeJobKey job) {
            return job == LifeJobKey.BLACKSMITH ? blacksmithLevel : 1;
        }

        @Override
        public ActivityRecordResult recordActivity(LifeActivityEvent event) {
            recorded = event;
            recordCalls++;
            Map<RewardBranch, BranchOutcome> outcomes = new EnumMap<>(RewardBranch.class);
            for (RewardBranch branch : event.requestedBranches()) {
                outcomes.put(
                        branch,
                        new BranchOutcome(branch, BranchState.COMPLETED, "fake-result-1"));
            }
            return new ActivityRecordResult(
                    ActivityRecordStatus.ACCEPTED,
                    "OK",
                    event.parentId().canonicalString(),
                    outcomes);
        }
    }

    @Test
    void blacksmithLevelTenIsRequiredBoundary() {
        assertEquals(10, BossToolCatalog.REQUIRED_BLACKSMITH_LEVEL);
        assertEquals("鍛冶職人 Lv10 で解禁", BossToolCatalog.LOCKED_MESSAGE);
        assertFalse(BossToolCatalog.blacksmithUnlocked(1));
        assertFalse(BossToolCatalog.blacksmithUnlocked(9));
        assertTrue(BossToolCatalog.blacksmithUnlocked(10));
        assertTrue(BossToolCatalog.blacksmithUnlocked(100));
        assertFalse(BossProcessingAccess.isUnlocked(9));
        assertTrue(BossProcessingAccess.isUnlocked(10));
    }

    @Test
    void levelAccessFailsClosedWhenServiceMissingOrThrowing() {
        UUID playerId = UUID.randomUUID();
        // 未登録（null）→ NOOP の Lv1 → 未解禁。
        assertEquals(
                1,
                BossProcessingAccess.jobLevel(null, playerId, LifeSkillService.LifeJobKey.BLACKSMITH));
        assertFalse(BossProcessingAccess.isBlacksmithUnlocked(null, playerId));
        assertFalse(BossProcessingAccess.isBlacksmithUnlocked(null, null));

        FakeLife fake = new FakeLife();
        fake.blacksmithLevel = 9;
        assertEquals(
                9,
                BossProcessingAccess.jobLevel(
                        fake, playerId, LifeSkillService.LifeJobKey.BLACKSMITH));
        assertFalse(BossProcessingAccess.isBlacksmithUnlocked(fake, playerId));
        fake.blacksmithLevel = 10;
        assertTrue(BossProcessingAccess.isBlacksmithUnlocked(fake, playerId));
        fake.blacksmithLevel = 30;
        assertTrue(BossProcessingAccess.isBlacksmithUnlocked(fake, playerId));

        LifeSkillService throwing =
                new LifeSkillService() {
                    @Override
                    public int getJobLevel(UUID id, LifeJobKey job) {
                        throw new IllegalStateException("broken");
                    }
                };
        assertEquals(
                1,
                BossProcessingAccess.jobLevel(
                        throwing, playerId, LifeSkillService.LifeJobKey.BLACKSMITH));
        assertFalse(BossProcessingAccess.isBlacksmithUnlocked(throwing, playerId));
    }

    @Test
    void toolCraftAllowedRequiresEnabledUnlockedAndMatched() {
        assertTrue(BossToolCraftListener.toolCraftAllowed(true, true, true));
        assertFalse(BossToolCraftListener.toolCraftAllowed(true, false, true));
        assertFalse(BossToolCraftListener.toolCraftAllowed(false, true, true));
        assertFalse(BossToolCraftListener.toolCraftAllowed(true, true, false));
        assertFalse(BossToolCraftListener.toolCraftAllowed(false, false, false));
    }

    @Test
    void craftGuiBossSlotsHiddenBelowLevelTenWhenEnabled() {
        assertEquals(List.of(), CraftGui.bossToolSlots(true, false));
        assertEquals(List.of(), CraftGui.bossToolSlots(false, true));
        assertEquals(List.of(), CraftGui.bossToolSlots(false, false));
        assertEquals(3, CraftGui.bossToolSlots(true, true).size());
        // 純表示互換シグネチャは現状維持（enabled のみ）。
        assertEquals(List.of(), CraftGui.bossToolSlots(false));
        assertEquals(3, CraftGui.bossToolSlots(true).size());
    }

    @Test
    void hubPanelBossSectionHiddenBelowLevelTenWhenEnabled() {
        CraftTables tables = CraftTables.defaults();
        HubPanelView locked =
                CraftingHubPanelProvider.buildView(
                        42, tables, CraftingHubPanelProvider.Tab.GUIDE, "", HubPanelView.TONE_INFO, true, false);
        assertEquals(3, locked.sections().size());
        assertFalse(
                locked.sections().stream().anyMatch(s -> s.heading().startsWith("王殺しの道具")));

        HubPanelView unlocked =
                CraftingHubPanelProvider.buildView(
                        42, tables, CraftingHubPanelProvider.Tab.GUIDE, "", HubPanelView.TONE_INFO, true, true);
        assertEquals(4, unlocked.sections().size());
        assertEquals("王殺しの道具（対ボス準備品）", unlocked.sections().get(3).heading());

        // ゲート OFF は解禁状態によらず非表示。
        HubPanelView off =
                CraftingHubPanelProvider.buildView(
                        42, tables, CraftingHubPanelProvider.Tab.GUIDE, "", HubPanelView.TONE_INFO, false, true);
        assertEquals(3, off.sections().size());
    }

    @Test
    void bossToolResultMaterialsAreNotBlacksmithEquipmentTargets() {
        // LifeBlacksmithListener は装備結果のみ対象とするため BRICK/PAPER への二重付与は起きない。
        assertEquals(GearKind.OTHER, GearKind.fromMaterialName("BRICK"));
        assertEquals(GearKind.OTHER, GearKind.fromMaterialName("PAPER"));
        assertFalse(GearKind.fromMaterialName("BRICK").craftTarget());
        assertFalse(GearKind.fromMaterialName("PAPER").craftTarget());
    }

    @Test
    void refineXpRecordsMiner8PerUnitJobXpOnlyViaHelper() {
        FakeLife fake = new FakeLife();
        UUID playerId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-19T00:00:00Z");

        LifeSkillService.ActivityRecordResult result =
                BossProcessingRewards.record(
                        fake, BossProcessingRewards.ACTION_BOSS_REFINE, playerId, "world-1", 3, now);
        assertEquals(LifeSkillService.ActivityRecordStatus.ACCEPTED, result.status());
        assertEquals(1, fake.recordCalls);
        LifeSkillService.LifeActivityEvent event = fake.recorded;
        assertEquals(BossProcessingRewards.SOURCE_ID, event.sourceId());
        assertEquals("fugu_life", event.sourceId());
        assertEquals("boss_refine", event.actionKey());
        assertEquals(LifeSkillService.LifeJobKey.MINER, event.job());
        assertEquals(playerId, event.playerId());
        assertEquals(3, event.count());
        assertEquals(now, event.completedAt());
        assertEquals(
                Set.of(LifeSkillService.RewardBranch.JOB_XP), event.requestedBranches());
        assertEquals(BossProcessingRewards.PARENT_KIND, event.parentId().entityKind());
        assertEquals(8, BossProcessingRewards.BOSS_REFINE_XP);
        assertEquals(
                8,
                BossProcessingRewards.find(BossProcessingRewards.ACTION_BOSS_REFINE)
                        .orElseThrow()
                        .baseXp());
    }

    @Test
    void bossToolXpRecordsBlacksmith20PerUnitJobXpOnlyViaHelper() {
        FakeLife fake = new FakeLife();
        UUID playerId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-19T00:00:00Z");

        LifeSkillService.ActivityRecordResult result =
                BossProcessingRewards.record(
                        fake, BossProcessingRewards.ACTION_BOSS_TOOL, playerId, "world-1", 2, now);
        assertEquals(LifeSkillService.ActivityRecordStatus.ACCEPTED, result.status());
        assertEquals(1, fake.recordCalls);
        LifeSkillService.LifeActivityEvent event = fake.recorded;
        assertEquals("boss_tool", event.actionKey());
        assertEquals(LifeSkillService.LifeJobKey.BLACKSMITH, event.job());
        assertEquals(2, event.count());
        assertEquals(
                Set.of(LifeSkillService.RewardBranch.JOB_XP), event.requestedBranches());
        assertEquals(20, BossProcessingRewards.BOSS_TOOL_XP);
        assertEquals(
                20,
                BossProcessingRewards.find(BossProcessingRewards.ACTION_BOSS_TOOL)
                        .orElseThrow()
                        .baseXp());
    }

    @Test
    void xpHelperRejectsInvalidCountsWithoutCallingService() {
        FakeLife fake = new FakeLife();
        UUID playerId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-19T00:00:00Z");

        // count 0（拒否・失敗相当）ではサービスを呼ばない。
        LifeSkillService.ActivityRecordResult rejected =
                BossProcessingRewards.record(
                        fake, BossProcessingRewards.ACTION_BOSS_TOOL, playerId, "world-1", 0, now);
        assertEquals(LifeSkillService.ActivityRecordStatus.REJECTED, rejected.status());
        assertEquals(0, fake.recordCalls);

        // null サービスでも例外なく REJECTED。
        assertEquals(
                LifeSkillService.ActivityRecordStatus.REJECTED,
                BossProcessingRewards.record(
                                null,
                                BossProcessingRewards.ACTION_BOSS_REFINE,
                                playerId,
                                "world-1",
                                1,
                                now)
                        .status());
    }
}
