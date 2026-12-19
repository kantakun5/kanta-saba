package dev.fugu.cooking.catalog;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.api.skill.BossProcessingRewards;
import dev.fugu.api.skill.LifeSkillService;
import dev.fugu.cooking.ai.CookingAiClient;
import dev.fugu.cooking.core.BossCookXpRecorder;
import dev.fugu.cooking.core.BossDishLevels;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * B-268: 生活職レベル解禁（Lv10/30）の純ロジック・可視件数・ステーション拒否・XP記録条件。
 * 実機の投入/消費有無はライブテストで確認する（本テストは共通ヘルパと照合を固定する）。
 */
class BossDishUnlockLevelTest {

    private static DishDefinition dish(String id) {
        return DishCatalog.byId(id).orElseThrow();
    }

    @Test
    void requiredLevelsForKnownAndUnknownDishes() {
        assertEquals(10, BossDishUnlock.requiredLevelForDishId("boss_ignis_grill"));
        assertEquals(10, BossDishUnlock.requiredLevelForDishId("boss_glacies_soup"));
        assertEquals(30, BossDishUnlock.requiredLevelForDishId("boss_ashvald_course"));
        assertEquals(30, BossDishUnlock.requiredLevelForDishId("boss_void_feast"));
        // 定番・未知の非ボスID・null/blank は要件なし
        assertEquals(0, BossDishUnlock.requiredLevelForDishId("miso_soup"));
        assertEquals(0, BossDishUnlock.requiredLevelForDishId("unknown_dish"));
        assertEquals(0, BossDishUnlock.requiredLevelForDishId(null));
        assertEquals(0, BossDishUnlock.requiredLevelForDishId("  "));
        // 未知 boss_* は fail-closed
        assertEquals(Integer.MAX_VALUE, BossDishUnlock.requiredLevelForDishId("boss_unknown_future"));

        assertEquals(10, BossDishUnlock.requiredLevelForDish(dish("boss_ignis_grill")));
        assertEquals(30, BossDishUnlock.requiredLevelForDish(dish("boss_void_feast")));
        assertEquals(0, BossDishUnlock.requiredLevelForDish(dish("miso_soup")));
        assertEquals(0, BossDishUnlock.requiredLevelForDish(null));

        assertEquals("農林料理師 Lv10 で解禁", BossDishUnlock.lockedMessage(10));
        assertEquals("農林料理師 Lv30 で解禁", BossDishUnlock.lockedMessageForDishId("boss_ashvald_course"));
        assertEquals("", BossDishUnlock.lockedMessage(0));
    }

    @Test
    void requiredLevelsForRefinedResidueTokens() {
        assertEquals(10, BossDishUnlock.requiredLevelForRefinedId("ignis_rex_refined"));
        assertEquals(10, BossDishUnlock.requiredLevelForRefinedId("glacies_mech_refined"));
        assertEquals(30, BossDishUnlock.requiredLevelForRefinedId("ashvald_refined"));
        assertEquals(30, BossDishUnlock.requiredLevelForRefinedId("void_sovereign_refined"));
        // ボス料理に使わない精錬残滓も投入下限は Lv10
        assertEquals(10, BossDishUnlock.requiredLevelForRefinedId("chogath_refined"));
        assertEquals(10, BossDishUnlock.requiredLevelForToken(
                IngredientToken.ofRefinedResidue("chogath_refined")));
        assertEquals(Integer.MAX_VALUE, BossDishUnlock.requiredLevelForRefinedId("no_such_refined"));
        assertEquals(Integer.MAX_VALUE, BossDishUnlock.requiredLevelForRefinedId(null));

        assertEquals(10, BossDishUnlock.requiredLevelForToken(
                IngredientToken.ofRefinedResidue("ignis_rex_refined")));
        assertEquals(30, BossDishUnlock.requiredLevelForToken(
                IngredientToken.ofRefinedResidue("ashvald_refined")));
        assertEquals(0, BossDishUnlock.requiredLevelForToken(IngredientToken.parse("ing:chili")));
        assertEquals(0, BossDishUnlock.requiredLevelForToken(null));
    }

    @Test
    void unlockMatrixGateAndLevel() {
        DishDefinition basic = dish("boss_ignis_grill");
        DishDefinition advanced = dish("boss_void_feast");
        DishDefinition standard = dish("miso_soup");

        // ゲートOFFはレベルによらずボス料理不可、定番は常時可
        for (int level : List.of(1, 10, 30, 100)) {
            assertFalse(BossDishUnlock.isUnlocked(basic, false, level), "gateOFF basic Lv" + level);
            assertFalse(BossDishUnlock.isUnlocked(advanced, false, level), "gateOFF advanced Lv" + level);
            assertTrue(BossDishUnlock.isUnlocked(standard, false, level), "standard Lv" + level);
            assertFalse(DishCatalog.isVisibleOnGate(basic, false, level));
            assertTrue(DishCatalog.isVisibleOnGate(standard, false, level));
        }
        // ゲートON: Lv<10 / Lv10 / Lv29 / Lv30
        assertFalse(BossDishUnlock.isUnlocked(basic, true, 1));
        assertFalse(BossDishUnlock.isUnlocked(basic, true, 9));
        assertTrue(BossDishUnlock.isUnlocked(basic, true, 10));
        assertFalse(BossDishUnlock.isUnlocked(advanced, true, 10));
        assertFalse(BossDishUnlock.isUnlocked(advanced, true, 29));
        assertTrue(BossDishUnlock.isUnlocked(advanced, true, 30));
        assertFalse(BossDishUnlock.isUnlocked((DishDefinition) null, true, 100));
        assertFalse(BossDishUnlock.isUnlocked((String) null, true, 100));
        assertFalse(BossDishUnlock.isUnlocked("  ", true, 100));
        assertTrue(BossDishUnlock.isUnlocked("miso_soup", false, 1));
        assertFalse(DishCatalog.isVisibleOnGate(null, true, 100));
    }

    @Test
    void visibleDishCountsByGateAndLevel() {
        assertEquals(40, DishCatalog.visibleDishes(false, 1).size());
        assertEquals(40, DishCatalog.visibleDishes(false, 100).size());
        assertEquals(40, DishCatalog.visibleDishes(true, 1).size());
        assertEquals(40, DishCatalog.visibleDishes(true, 9).size());

        List<DishDefinition> lv10 = DishCatalog.visibleDishes(true, 10);
        assertEquals(42, lv10.size());
        assertTrue(lv10.stream().anyMatch(d -> d.id().equals("boss_ignis_grill")));
        assertTrue(lv10.stream().anyMatch(d -> d.id().equals("boss_glacies_soup")));
        assertTrue(lv10.stream().noneMatch(d -> d.id().equals("boss_ashvald_course")));
        assertTrue(lv10.stream().noneMatch(d -> d.id().equals("boss_void_feast")));

        assertEquals(42, DishCatalog.visibleDishes(true, 29).size());
        List<DishDefinition> lv30 = DishCatalog.visibleDishes(true, 30);
        assertEquals(44, lv30.size());
        assertTrue(lv30.stream().anyMatch(d -> d.id().equals("boss_void_feast")));

        // カテゴリ別もレベルで絞る（BOSS_FEAST: 0 / 2 / 4）
        assertEquals(0, DishCatalog.byCategory(DishCategory.BOSS_FEAST, true, 9).size());
        assertEquals(2, DishCatalog.byCategory(DishCategory.BOSS_FEAST, true, 10).size());
        assertEquals(4, DishCatalog.byCategory(DishCategory.BOSS_FEAST, true, 30).size());
        assertEquals(0, DishCatalog.byCategory(DishCategory.BOSS_FEAST, false, 100).size());
        // 従来のゲートのみ一覧・カテゴリは後方互換で不変
        assertEquals(44, DishCatalog.visibleDishes(true).size());
        assertEquals(4, DishCatalog.byCategory(DishCategory.BOSS_FEAST).size());
    }

    @Test
    void recipeMatcherLevelOverload() {
        DishDefinition ignis = dish("boss_ignis_grill");
        DishDefinition ashvald = dish("boss_ashvald_course");
        List<IngredientToken> ignisTokens = new ArrayList<>(ignis.ingredients());
        List<IngredientToken> ashvaldTokens = new ArrayList<>(ashvald.ingredients());

        // Lv9: 基本料理も候補から外れる（AI_CUSTOMへ倒れる＝ステーション側で開始拒否する入力）
        assertTrue(RecipeMatcher.match(ignis.preferredStation(), ignisTokens, true, 9).isAiCustom());
        // Lv10: 基本のみ一致、上位はまだ一致しない
        var basicAt10 = RecipeMatcher.match(ignis.preferredStation(), ignisTokens, true, 10);
        assertTrue(basicAt10.isStandardDish());
        assertEquals("boss_ignis_grill", basicAt10.dish().orElseThrow().id());
        assertTrue(RecipeMatcher.match(ashvald.preferredStation(), ashvaldTokens, true, 10).isAiCustom());
        assertTrue(RecipeMatcher.match(ashvald.preferredStation(), ashvaldTokens, true, 29).isAiCustom());
        // Lv30: 上位も一致
        var advancedAt30 = RecipeMatcher.match(ashvald.preferredStation(), ashvaldTokens, true, 30);
        assertTrue(advancedAt30.isStandardDish());
        assertEquals("boss_ashvald_course", advancedAt30.dish().orElseThrow().id());
        // ゲートOFFはレベル無関係で一致しない
        assertTrue(RecipeMatcher.match(ignis.preferredStation(), ignisTokens, false, 100).isAiCustom());
        // レガシー3引数（ゲートのみ）は全ボス料理一致のまま（後方互換）
        assertTrue(RecipeMatcher.match(ashvald.preferredStation(), ashvaldTokens, true).isStandardDish());
        assertTrue(RecipeMatcher.match(ashvald.preferredStation(), ashvaldTokens).isAiCustom());
        // 定番料理はレベル・ゲートによらず従来どおり
        DishDefinition miso = dish("miso_soup");
        assertTrue(RecipeMatcher.match(
                miso.preferredStation(), new ArrayList<>(miso.ingredients()), false, 1).isStandardDish());
    }

    @Test
    void refinedResidueLevelBlockingForInput() {
        IngredientToken ignis = IngredientToken.ofRefinedResidue("ignis_rex_refined");
        IngredientToken glacies = IngredientToken.ofRefinedResidue("glacies_mech_refined");
        IngredientToken ashvald = IngredientToken.ofRefinedResidue("ashvald_refined");
        IngredientToken voidToken = IngredientToken.ofRefinedResidue("void_sovereign_refined");
        IngredientToken normal = IngredientToken.parse("ing:chili");

        // ゲートOFF: 全精錬残滓を全レベルで拒否、通常食材は拒否しない
        for (IngredientToken token : List.of(ignis, glacies, ashvald, voidToken)) {
            assertTrue(BossResidueTokens.isBlockedForLevel(token, false, 100), token.toString());
            assertTrue(BossResidueTokens.containsBlockedForLevel(List.of(token), false, 100));
        }
        assertFalse(BossResidueTokens.isBlockedForLevel(normal, false, 1));

        // ゲートON Lv<10: 全精錬残滓を拒否
        for (IngredientToken token : List.of(ignis, glacies, ashvald, voidToken)) {
            assertTrue(BossResidueTokens.isBlockedForLevel(token, true, 9), token.toString());
        }
        // Lv10: 基本2種だけ許可、上位2種は拒否
        assertFalse(BossResidueTokens.isBlockedForLevel(ignis, true, 10));
        assertFalse(BossResidueTokens.isBlockedForLevel(glacies, true, 10));
        assertTrue(BossResidueTokens.isBlockedForLevel(ashvald, true, 10));
        assertTrue(BossResidueTokens.isBlockedForLevel(voidToken, true, 29));
        assertFalse(BossResidueTokens.isBlockedForLevel(voidToken, true, 30));
        assertFalse(BossResidueTokens.isBlockedForLevel(normal, true, 1));
        assertFalse(BossResidueTokens.isBlockedForLevel(null, true, 1));
        assertEquals(ashvald, BossResidueTokens.firstBlockedForLevel(
                List.of(ignis, ashvald), true, 10).orElseThrow());
    }

    @Test
    void refinedStartBlockedUnlessUnlockedBossDishMatches() {
        DishDefinition ignis = dish("boss_ignis_grill");
        List<IngredientToken> ignisTokens = ignis.ingredients();

        // Lv9（ロック中）→ 開始拒否
        var matchLv9 = RecipeMatcher.match(ignis.preferredStation(), ignisTokens, true, 9);
        assertTrue(BossResidueTokens.isRefinedStartBlocked(ignisTokens, true, 9, matchLv9));
        // Lv10で一致 → 開始可
        var matchLv10 = RecipeMatcher.match(ignis.preferredStation(), ignisTokens, true, 10);
        assertFalse(BossResidueTokens.isRefinedStartBlocked(ignisTokens, true, 10, matchLv10));
        // ゲートOFF Lv100 → 開始拒否
        assertTrue(BossResidueTokens.isRefinedStartBlocked(ignisTokens, false, 100, matchLv10));

        // 精錬残滓を含むが素材違い（解禁済みでもボス料理に一致しない）→ AI創作で消費させず開始拒否
        List<IngredientToken> wrongIngredients = List.of(
                IngredientToken.ofRefinedResidue("ignis_rex_refined"),
                IngredientToken.parse("ing:chili"));
        var wrongMatch = RecipeMatcher.match(DishStation.SKILLET, wrongIngredients, true, 30);
        assertTrue(wrongMatch.isAiCustom());
        assertTrue(BossResidueTokens.isRefinedStartBlocked(wrongIngredients, true, 30, wrongMatch));

        // 別器具でボス料理食材 → 一致しないため開始拒否
        var wrongStation = RecipeMatcher.match(DishStation.CAULDRON, ignisTokens, true, 30);
        assertTrue(wrongStation.isAiCustom());
        assertTrue(BossResidueTokens.isRefinedStartBlocked(ignisTokens, true, 30, wrongStation));

        // 精錬残滓なしの通常AI創作・定番は従来どおり開始可
        List<IngredientToken> normalAi = List.of(
                IngredientToken.parse("ing:chili"), IngredientToken.parse("ing:tomato"));
        var normalMatch = RecipeMatcher.match(DishStation.CAULDRON, normalAi, true, 1);
        assertTrue(normalMatch.isAiCustom());
        assertFalse(BossResidueTokens.isRefinedStartBlocked(normalAi, true, 1, normalMatch));
        assertFalse(BossResidueTokens.isRefinedStartBlocked(normalAi, false, 1, normalMatch));
    }

    @Test
    void chefSuggestionTargetDroppedWhenLocked() {
        String advancedPayload = "{\"title\":\"灰燼おすすめ\",\"advice\":\"精錬残滓とお米で作りましょう\","
                + "\"target_dish_id\":\"boss_ashvald_course\"}";
        // Lv10では上位ボス料理targetを受理しない（提案自体は成立）
        var lv10 = CookingAiClient.parseChefSuggestion(advancedPayload, true, 10).orElseThrow();
        assertEquals("", lv10.targetDishId());
        assertFalse(lv10.title().isBlank());
        // Lv30では受理する
        assertEquals("boss_ashvald_course",
                CookingAiClient.parseChefSuggestion(advancedPayload, true, 30).orElseThrow().targetDishId());
        // ゲートOFFはレベル無関係で受理しない
        assertEquals("", CookingAiClient.parseChefSuggestion(advancedPayload, false, 100)
                .orElseThrow().targetDishId());
        // 定番targetはLv1/ゲートOFFでも従来どおり
        String standardPayload = "{\"title\":\"定番おすすめ\",\"advice\":\"いつもの味噌汁で温まりましょう\","
                + "\"target_dish_id\":\"miso_soup\"}";
        assertEquals("miso_soup",
                CookingAiClient.parseChefSuggestion(standardPayload, false, 1).orElseThrow().targetDishId());
    }

    /** 記録呼び出しを数えるフェイクサービス。 */
    private static final class RecordingService implements LifeSkillService {
        final List<LifeSkillService.LifeActivityEvent> events = new ArrayList<>();

        @Override
        public LifeSkillService.ActivityRecordResult recordActivity(LifeSkillService.LifeActivityEvent event) {
            events.add(event);
            return new LifeSkillService.ActivityRecordResult(
                    LifeSkillService.ActivityRecordStatus.ACCEPTED,
                    "OK",
                    "fugu_life:boss_processing:v1:1:5/world",
                    Map.of(
                            LifeSkillService.RewardBranch.JOB_XP,
                            new LifeSkillService.BranchOutcome(
                                    LifeSkillService.RewardBranch.JOB_XP,
                                    LifeSkillService.BranchState.COMPLETED,
                                    "result-1")));
        }
    }

    @Test
    void bossCookXpRecordedOnceOnlyForCompletedBossDish() {
        UUID chef = UUID.randomUUID();
        DishDefinition boss = dish("boss_ignis_grill");
        DishDefinition standard = dish("miso_soup");
        Instant now = Instant.now();

        // ボス料理・ゲートON: 1回だけ記録され、内容は boss_cook 40XP相当（count=1・JOB_XPのみ）
        RecordingService service = new RecordingService();
        var result = BossCookXpRecorder.recordNow(service, boss, true, chef, "world", now);
        assertTrue(result.isPresent());
        assertEquals(1, service.events.size());
        LifeSkillService.LifeActivityEvent event = service.events.get(0);
        assertEquals(BossProcessingRewards.ACTION_BOSS_COOK, event.actionKey());
        assertEquals(LifeSkillService.LifeJobKey.HARVESTER_CHEF, event.job());
        assertEquals(chef, event.playerId());
        assertEquals(1, event.count(), "1品=1回の完成でcount=1（皿数で水増ししない）");
        assertEquals(40, BossProcessingRewards.BOSS_COOK_XP);
        assertEquals(
                java.util.Set.of(LifeSkillService.RewardBranch.JOB_XP),
                event.requestedBranches(),
                "コイン0・依頼/ルーンへ影響なし（JOB_XPのみ）");

        // 定番料理は記録しない
        RecordingService standardService = new RecordingService();
        assertTrue(BossCookXpRecorder.recordNow(standardService, standard, true, chef, "world", now).isEmpty());
        assertEquals(0, standardService.events.size());

        // ゲートOFFのボス料理は記録しない
        RecordingService gateOffService = new RecordingService();
        assertTrue(BossCookXpRecorder.recordNow(gateOffService, boss, false, chef, "world", now).isEmpty());
        assertEquals(0, gateOffService.events.size());

        // 料理人不明・料理不明も記録しない
        RecordingService unknownService = new RecordingService();
        assertTrue(BossCookXpRecorder.recordNow(unknownService, boss, true, null, "world", now).isEmpty());
        assertTrue(BossCookXpRecorder.recordNow(unknownService, null, true, chef, "world", now).isEmpty());
        assertEquals(0, unknownService.events.size());

        // 非同期ヘルパも対象外ではスケジュールしない前提の判定を共有する
        assertTrue(BossCookXpRecorder.shouldRecord(boss, true));
        assertFalse(BossCookXpRecorder.shouldRecord(boss, false));
        assertFalse(BossCookXpRecorder.shouldRecord(standard, true));
        assertFalse(BossCookXpRecorder.recordAsync(null, null, standard, true, chef, "world"));
        assertFalse(BossCookXpRecorder.recordAsync(null, null, boss, false, chef, "world"));
    }

    @Test
    void worldIdSanitizationAndFailClosedLevel() {
        assertEquals("world", BossCookXpRecorder.sanitizeWorldId("world"));
        assertEquals("world", BossCookXpRecorder.sanitizeWorldId(null));
        assertEquals("world", BossCookXpRecorder.sanitizeWorldId("  "));
        assertEquals("my_world_", BossCookXpRecorder.sanitizeWorldId("my world!"));
        assertEquals(64, BossCookXpRecorder.sanitizeWorldId("a".repeat(100)).length());

        // Bukkitサーバー不在/未登録でも例外を漏らさずLv1（未解禁）へ落とす
        assertEquals(1, BossDishLevels.harvesterChefLevel((UUID) null));
        assertEquals(1, BossDishLevels.harvesterChefLevel(UUID.randomUUID()));
    }
}
