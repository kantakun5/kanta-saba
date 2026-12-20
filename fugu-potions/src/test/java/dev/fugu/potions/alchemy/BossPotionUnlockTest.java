package dev.fugu.potions.alchemy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.skill.BossProcessingRewards;
import dev.fugu.api.skill.LifeSkillService;
import dev.fugu.potions.PotionKind;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BossPotionUnlockTest {
    @AfterEach
    void resetBossGate() {
        // 静的ゲートの残留防止（既存 AlchemyEngineTest と同方針）。
        AlchemyRecipeCatalog.setBossPotionsEnabled(false);
    }

    @Test
    void kindRequiredLevelsAndUnlockBoundaries() {
        assertEquals(10, BossPotionUnlock.requiredLevelForKind(PotionKind.BOSS_SLAYER_GUARD));
        assertEquals(10, BossPotionUnlock.requiredLevelForKind(PotionKind.BOSS_SLAYER_FOCUS));
        assertEquals(10, BossPotionUnlock.requiredLevelForKind(PotionKind.BOSS_SLAYER_PURGE));
        assertEquals(30, BossPotionUnlock.requiredLevelForKind(PotionKind.ABYSS_ELIXIR));
        assertEquals(0, BossPotionUnlock.requiredLevelForKind(PotionKind.MAGNET));
        assertEquals(0, BossPotionUnlock.requiredLevelForKind(null));

        // Lv9/10 境界（基本3種）
        for (PotionKind kind : List.of(
                PotionKind.BOSS_SLAYER_GUARD, PotionKind.BOSS_SLAYER_FOCUS, PotionKind.BOSS_SLAYER_PURGE)) {
            assertFalse(BossPotionUnlock.isUnlocked(kind, 1), kind.name());
            assertFalse(BossPotionUnlock.isUnlocked(kind, 9), kind.name());
            assertTrue(BossPotionUnlock.isUnlocked(kind, 10), kind.name());
            assertTrue(BossPotionUnlock.isUnlocked(kind, 29), kind.name());
            assertTrue(BossPotionUnlock.isUnlocked(kind, 30), kind.name());
        }
        // Lv29/30 境界（深淵）
        assertFalse(BossPotionUnlock.isUnlocked(PotionKind.ABYSS_ELIXIR, 9));
        assertFalse(BossPotionUnlock.isUnlocked(PotionKind.ABYSS_ELIXIR, 29));
        assertTrue(BossPotionUnlock.isUnlocked(PotionKind.ABYSS_ELIXIR, 30));

        // 従来種はレベルに依存しない。null は閉じる。
        assertTrue(BossPotionUnlock.isUnlocked(PotionKind.MAGNET, 1));
        assertFalse(BossPotionUnlock.isUnlocked(null, 100));
    }

    @Test
    void refinedResidueRequiredLevels() {
        // 基本3種の精錬残滓（代替2種ずつ）は Lv10。
        for (String refinedId : List.of(
                "chogath_refined", "iron_warden_refined",
                "ignis_rex_refined", "arch_lich_refined",
                "glacies_mech_refined", "forge_titan_refined")) {
            assertEquals(10, BossPotionUnlock.requiredLevelForRefinedId(refinedId), refinedId);
            assertFalse(BossPotionUnlock.isUnlockedForRefinedId(refinedId, 9), refinedId);
            assertTrue(BossPotionUnlock.isUnlockedForRefinedId(refinedId, 10), refinedId);
        }
        // 深淵（虚核/灰燼）は Lv30。
        for (String refinedId : List.of("void_sovereign_refined", "ashvald_refined")) {
            assertEquals(30, BossPotionUnlock.requiredLevelForRefinedId(refinedId), refinedId);
            assertFalse(BossPotionUnlock.isUnlockedForRefinedId(refinedId, 29), refinedId);
            assertTrue(BossPotionUnlock.isUnlockedForRefinedId(refinedId, 30), refinedId);
        }
        // 霊薬レシピに使わない精錬残滓も「精錬残滓の投入」は Lv10 扱い。
        assertEquals(10, BossPotionUnlock.requiredLevelForRefinedId("nikillum_refined"));
        assertEquals(30, BossPotionUnlock.requiredLevelForRefinedId(" Void_Sovereign_Refined "));
        assertEquals(0, BossPotionUnlock.requiredLevelForRefinedId(null));
        assertEquals(0, BossPotionUnlock.requiredLevelForRefinedId("  "));

        // 釜の素材キー経由。
        assertEquals(30, BossPotionUnlock.requiredLevelForIngredientKey("refined:void_sovereign_refined"));
        assertEquals(10, BossPotionUnlock.requiredLevelForIngredientKey("refined:chogath_refined"));
        assertEquals(0, BossPotionUnlock.requiredLevelForIngredientKey("nether_wart"));
        assertEquals(0, BossPotionUnlock.requiredLevelForIngredientKey(null));
        assertEquals(10, BossPotionUnlock.requiredLevelForIngredientKeys(
                List.of("nether_wart", "refined:chogath_refined")));
        assertEquals(30, BossPotionUnlock.requiredLevelForIngredientKeys(
                List.of("refined:void_sovereign_refined", "refined:ashvald_refined")));
        assertEquals(0, BossPotionUnlock.requiredLevelForIngredientKeys(List.of()));
        assertEquals(0, BossPotionUnlock.requiredLevelForIngredientKeys(null));
    }

    @Test
    void unlockMessagesMatchExistingWording() {
        assertEquals("錬金術師 Lv10 で解禁", BossPotionUnlock.unlockMessage(10));
        assertEquals("錬金術師 Lv30 で解禁", BossPotionUnlock.unlockMessage(30));
        assertEquals("", BossPotionUnlock.unlockMessage(0));
    }

    @Test
    void brewXpRecordingConditions() {
        assertFalse(BossPotionUnlock.shouldRecordBrewXp(false, PotionKind.BOSS_SLAYER_GUARD, 1), "gate OFF");
        assertTrue(BossPotionUnlock.shouldRecordBrewXp(true, PotionKind.BOSS_SLAYER_GUARD, 1));
        assertTrue(BossPotionUnlock.shouldRecordBrewXp(true, PotionKind.BOSS_SLAYER_FOCUS, 2));
        assertTrue(BossPotionUnlock.shouldRecordBrewXp(true, PotionKind.ABYSS_ELIXIR, 3));
        assertFalse(BossPotionUnlock.shouldRecordBrewXp(true, PotionKind.MAGNET, 1), "legacy kinds grant no boss XP here");
        assertFalse(BossPotionUnlock.shouldRecordBrewXp(true, null, 1));
        assertFalse(BossPotionUnlock.shouldRecordBrewXp(true, PotionKind.BOSS_SLAYER_GUARD, 0));
        assertFalse(BossPotionUnlock.shouldRecordBrewXp(true, PotionKind.BOSS_SLAYER_GUARD, 4));
    }

    @Test
    void bossMatchLockMessageUsesStirringPlayersLevel() {
        // 完成/攪拌ゲートで使う共通判定: ロック時は解禁文言、解禁済み・非ボス・非FUGUは null。
        AlchemyRecipeCatalog.PotMatch guard = AlchemyRecipeCatalog.PotMatch.fugu(PotionKind.BOSS_SLAYER_GUARD, false);
        assertEquals("錬金術師 Lv10 で解禁", AlchemyCauldronManager.bossUnlockLockMessage(guard, 9));
        assertNull(AlchemyCauldronManager.bossUnlockLockMessage(guard, 10));

        AlchemyRecipeCatalog.PotMatch abyss = AlchemyRecipeCatalog.PotMatch.fugu(PotionKind.ABYSS_ELIXIR, false);
        assertEquals("錬金術師 Lv30 で解禁", AlchemyCauldronManager.bossUnlockLockMessage(abyss, 29));
        assertNull(AlchemyCauldronManager.bossUnlockLockMessage(abyss, 30));

        assertNull(AlchemyCauldronManager.bossUnlockLockMessage(
                AlchemyRecipeCatalog.PotMatch.fugu(PotionKind.MAGNET, false), 1));
        assertNull(AlchemyCauldronManager.bossUnlockLockMessage(AlchemyRecipeCatalog.PotMatch.empty(), 1));
        assertNull(AlchemyCauldronManager.bossUnlockLockMessage(null, 1));
    }

    @Test
    void bossMatchLockWithRealRecipesAndGateOff() {
        AlchemyRecipeCatalog.setBossPotionsEnabled(true);
        AlchemyRecipeCatalog.PotMatch guard = AlchemyRecipeCatalog.matchPot(
                AlchemyRecipeCatalog.BaseSpec.WATER, List.of("nether_wart", "refined:chogath_refined"));
        assertEquals(AlchemyRecipeCatalog.MatchOutcome.FUGU, guard.outcome());
        assertEquals(PotionKind.BOSS_SLAYER_GUARD, guard.fuguKind());
        assertEquals("錬金術師 Lv10 で解禁", AlchemyCauldronManager.bossUnlockLockMessage(guard, 9));
        assertNull(AlchemyCauldronManager.bossUnlockLockMessage(guard, 10));

        AlchemyRecipeCatalog.PotMatch abyss = AlchemyRecipeCatalog.matchPot(
                AlchemyRecipeCatalog.BaseSpec.WATER,
                List.of("refined:void_sovereign_refined", "refined:ashvald_refined"));
        assertEquals(PotionKind.ABYSS_ELIXIR, abyss.fuguKind());
        assertEquals("錬金術師 Lv30 で解禁", AlchemyCauldronManager.bossUnlockLockMessage(abyss, 10));

        // Gate OFF: 王殺しレシピは照合されず、ロック判定も発動しない（従来挙動）。
        AlchemyRecipeCatalog.setBossPotionsEnabled(false);
        AlchemyRecipeCatalog.PotMatch gated = AlchemyRecipeCatalog.matchPot(
                AlchemyRecipeCatalog.BaseSpec.WATER, List.of("nether_wart", "refined:chogath_refined"));
        assertFalse(gated.outcome() == AlchemyRecipeCatalog.MatchOutcome.FUGU
                && gated.fuguKind() != null && gated.fuguKind().isBossPrep());
        assertNull(AlchemyCauldronManager.bossUnlockLockMessage(gated, 1));
    }

    @Test
    void managerRefinedInsertionGateUsesResolvedAlchemistLevel(@TempDir Path dir) throws Exception {
        Logger logger = Logger.getLogger("BossPotionUnlockTest");
        AlchemyProgressStore progressStore = new AlchemyProgressStore(dir.resolve("alchemy-progress.yml"), logger);
        progressStore.load();
        AlchemyCauldronStore cauldronStore = new AlchemyCauldronStore(dir.resolve("alchemy-cauldrons.yml"), logger);
        cauldronStore.load();
        try {
            // Bukkit が無い単体テスト環境では SPI 未解決 -> Lv1 fail-closed。
            assertEquals(1, AlchemyCauldronManager.resolveAlchemistLevel(UUID.randomUUID()));
            assertEquals(1, AlchemyCauldronManager.resolveAlchemistLevel(null));
            assertEquals(1, AlchemyCauldronManager.resolveAlchemistLevel(UUID.randomUUID()));

            AlchemyCauldronManager manager =
                    new AlchemyCauldronManager(makeHost(), progressStore, cauldronStore);
            AtomicInteger level = new AtomicInteger(1);
            manager.setAlchemistLevelResolverForTest(ignored -> level.get());
            UUID playerId = UUID.randomUUID();

            level.set(9);
            assertFalse(manager.canInsertRefinedResidue(playerId, "chogath_refined"), "Lv9 cannot insert any refined residue");
            assertFalse(manager.canInsertRefinedResidue(playerId, "void_sovereign_refined"));

            level.set(10);
            assertTrue(manager.canInsertRefinedResidue(playerId, "chogath_refined"));
            assertFalse(manager.canInsertRefinedResidue(playerId, "void_sovereign_refined"), "Lv10-29: abyss residues refused");
            assertFalse(manager.canInsertRefinedResidue(playerId, "ashvald_refined"), "Lv10-29: abyss residues refused");

            level.set(29);
            assertTrue(manager.canInsertRefinedResidue(playerId, "forge_titan_refined"));
            assertFalse(manager.canInsertRefinedResidue(playerId, "ashvald_refined"));

            level.set(30);
            assertTrue(manager.canInsertRefinedResidue(playerId, "void_sovereign_refined"));
            assertTrue(manager.canInsertRefinedResidue(playerId, "ashvald_refined"));
        } finally {
            cauldronStore.shutdown();
            progressStore.shutdown();
        }
    }

    @Test
    void companionBossVisibilityFiltersByGateAndLevel() {
        assertFalse(AlchemyCompanionBridge.isBossKindVisible(PotionKind.BOSS_SLAYER_GUARD, true, 9));
        assertTrue(AlchemyCompanionBridge.isBossKindVisible(PotionKind.BOSS_SLAYER_GUARD, true, 10));
        assertFalse(AlchemyCompanionBridge.isBossKindVisible(PotionKind.ABYSS_ELIXIR, true, 29));
        assertTrue(AlchemyCompanionBridge.isBossKindVisible(PotionKind.ABYSS_ELIXIR, true, 30));
        assertFalse(AlchemyCompanionBridge.isBossKindVisible(PotionKind.ABYSS_ELIXIR, false, 30), "config gate OFF");
        assertFalse(AlchemyCompanionBridge.isBossKindVisible(PotionKind.BOSS_SLAYER_GUARD, false, 100), "config gate OFF");
        assertTrue(AlchemyCompanionBridge.isBossKindVisible(PotionKind.MAGNET, true, 1), "legacy kinds unchanged");
        assertFalse(AlchemyCompanionBridge.isBossKindVisible(PotionKind.MAGNET, false, 1));
    }

    @Test
    void bossBrewXpDispatchRecordsJobXpOnlyWithActualCount() {
        List<LifeSkillService.LifeActivityEvent> captured = new ArrayList<>();
        LifeSkillService fake = new LifeSkillService() {
            @Override
            public LifeSkillService.ActivityRecordResult recordActivity(LifeSkillService.LifeActivityEvent event) {
                captured.add(event);
                return new LifeSkillService.ActivityRecordResult(
                        LifeSkillService.ActivityRecordStatus.ACCEPTED,
                        "OK",
                        event.parentId().canonicalString(),
                        Map.of());
            }
        };
        UUID playerId = UUID.randomUUID();

        // plugin=null のヘッドレス経路では即時実行される（本番は非同期予約）。
        assertTrue(AlchemyCauldronManager.tryDispatchBossBrewXp(null, fake, playerId, "world", 2));
        assertEquals(1, captured.size());
        LifeSkillService.LifeActivityEvent event = captured.get(0);
        assertEquals(BossProcessingRewards.ACTION_BOSS_BREW, event.actionKey());
        assertEquals(LifeSkillService.LifeJobKey.ALCHEMIST, event.job());
        assertEquals(playerId, event.playerId());
        assertEquals(2, event.count(), "actual produced bottles are recorded, never inflated");
        assertEquals(Set.of(LifeSkillService.RewardBranch.JOB_XP), event.requestedBranches(),
                "JOB_XP only: no coins, quest progress or rune XP");
        assertFalse(event.requestedBranches().contains(LifeSkillService.RewardBranch.COIN_PAYOUT));

        assertFalse(AlchemyCauldronManager.tryDispatchBossBrewXp(null, fake, playerId, "world", 0));
        assertFalse(AlchemyCauldronManager.tryDispatchBossBrewXp(null, fake, playerId, "world", 4));
        assertFalse(AlchemyCauldronManager.tryDispatchBossBrewXp(null, null, playerId, "world", 1));
        assertFalse(AlchemyCauldronManager.tryDispatchBossBrewXp(null, fake, playerId, " ", 1));
        assertFalse(AlchemyCauldronManager.tryDispatchBossBrewXp(null, fake, null, "world", 1));
        assertEquals(1, captured.size(), "invalid dispatches must not record anything");
    }

    @Test
    void bossBrewXpDispatchFailureNeverPropagates() {
        LifeSkillService throwing = new LifeSkillService() {
            @Override
            public LifeSkillService.ActivityRecordResult recordActivity(LifeSkillService.LifeActivityEvent event) {
                throw new IllegalStateException("provider down");
            }
        };
        // 記録失敗はブロッキングせず例外も漏らさない。
        assertTrue(AlchemyCauldronManager.tryDispatchBossBrewXp(
                null, throwing, UUID.randomUUID(), "world", 1));

        // ゲートOFFでは recordBossBrewXp 自体が何もしない（例外なし）。
        AlchemyRecipeCatalog.setBossPotionsEnabled(false);
        AlchemyCauldronManager.recordBossBrewXp(null, UUID.randomUUID(), "world", PotionKind.BOSS_SLAYER_GUARD, 1);
        // ゲートONでも SPI 未解決（ヘッドレス）なら静かに何もしない。
        AlchemyRecipeCatalog.setBossPotionsEnabled(true);
        AlchemyCauldronManager.recordBossBrewXp(null, UUID.randomUUID(), "world", PotionKind.BOSS_SLAYER_GUARD, 1);
        AlchemyCauldronManager.recordBossBrewXp(null, UUID.randomUUID(), "world", PotionKind.MAGNET, 1);
    }

    @SuppressWarnings("unchecked")
    private static AlchemyHost makeHost() {
        InvocationHandler handler = (proxy, method, args) -> switch (method.getName()) {
            case "isAlchemyCauldronItem" -> false;
            case "maxFurnacesPerPlayer" -> 8;
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> "AlchemyHostProxy";
            default -> defaultReturn(method.getReturnType());
        };
        return (AlchemyHost) Proxy.newProxyInstance(
                AlchemyHost.class.getClassLoader(), new Class<?>[] {AlchemyHost.class}, handler);
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }
}
