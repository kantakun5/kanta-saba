package dev.fugu.cooking.catalog;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.api.combat.BossPrepService;
import dev.fugu.api.item.BossResidueCatalog;
import dev.fugu.cooking.core.CookingBuffCaps;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.items.ItemTokenResolver;
import dev.fugu.cooking.station.CookingPotState;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** B-251 ボス料理「覇王の饗宴」4 種のカタログ・残滓トークン・解禁ゲートの単体テスト。 */
class BossDishCatalogTest {

    private record ExpectedBossDish(
            String id,
            String displayName,
            DishStation station,
            String refinedId,
            String refinedName,
            Map<BossPrepService.Kind, Double> bossPrep,
            List<String> normalIngredientTokens) {}

    private static final List<ExpectedBossDish> EXPECTED = List.of(
            new ExpectedBossDish(
                    "boss_ignis_grill", "紅蓮の炭火焼き", DishStation.SKILLET,
                    "ignis_rex_refined", "精錬・紅蓮の残滓",
                    Map.of(
                            BossPrepService.Kind.DISH_ELEMENT_FIRE, 0.10,
                            BossPrepService.Kind.DISH_OFFENSE, 0.03),
                    List.of("ing:chili", "ing:tomato", "ing:rice")),
            new ExpectedBossDish(
                    "boss_glacies_soup", "氷結の冷製スープ", DishStation.CAULDRON,
                    "glacies_mech_refined", "精錬・氷結の残滓",
                    Map.of(
                            BossPrepService.Kind.DISH_ELEMENT_ICE, 0.10,
                            BossPrepService.Kind.DISH_STATUS, 0.25),
                    List.of("ing:tomato", "ing:onion", "ing:herb")),
            new ExpectedBossDish(
                    "boss_ashvald_course", "灰燼の特製コース", DishStation.STONE_OVEN,
                    "ashvald_refined", "精錬・灰燼の残滓",
                    Map.of(
                            BossPrepService.Kind.DISH_DEFENSE, 0.08,
                            BossPrepService.Kind.DISH_STATUS, 0.15),
                    List.of("ing:rice", "ing:onion", "ing:tea_leaf")),
            new ExpectedBossDish(
                    "boss_void_feast", "深淵の饗宴", DishStation.SMOKER_HEARTH,
                    "void_sovereign_refined", "精錬・虚核の残滓",
                    Map.of(
                            BossPrepService.Kind.DISH_DEFENSE, 0.10,
                            BossPrepService.Kind.DISH_OFFENSE, 0.03),
                    List.of("ing:chili", "ing:herb", "ing:tea_leaf")));

    @Test
    void bossDishesHaveExactIdsNamesStationsIngredientsAndBossPrep() {
        List<DishDefinition> boss = DishCatalog.bossDishes();
        assertEquals(4, boss.size());
        for (int i = 0; i < EXPECTED.size(); i++) {
            ExpectedBossDish exp = EXPECTED.get(i);
            DishDefinition dish = boss.get(i);
            assertEquals(exp.id(), dish.id());
            assertEquals(exp.displayName(), dish.displayName());
            assertEquals(DishCategory.BOSS_FEAST, dish.category());
            assertEquals("覇王の饗宴", dish.category().displayName());
            assertEquals(exp.station(), dish.preferredStation(), dish.id());
            assertEquals(exp.bossPrep(), dish.bossPrep(), "bossPrep: " + dish.id());
            assertTrue(dish.isBossDish(), dish.id());
            assertEquals(600, dish.baseDurationSeconds(), dish.id());
            assertTrue(DishCatalog.isBossDish(dish.id()), dish.id());
            assertEquals(dish, DishCatalog.byId(dish.id()).orElseThrow(), dish.id());

            // 食材マルチセット（通常食材3種 + 精錬残滓1種）
            assertEquals(4, dish.ingredients().size(), dish.id());
            Set<IngredientToken> expectedTokens = new HashSet<>();
            for (String raw : exp.normalIngredientTokens()) {
                expectedTokens.add(IngredientToken.parse(raw));
            }
            expectedTokens.add(IngredientToken.ofRefinedResidue(exp.refinedId()));
            assertEquals(expectedTokens, new HashSet<>(dish.ingredients()), dish.id());

            // バニラバフは既存Caps内（10分上限）で不変に収まる
            assertFalse(dish.buffs().isEmpty(), dish.id());
            for (BuffSpec buff : dish.buffs()) {
                BuffSpec clamped = CookingBuffCaps.clamp(buff).orElseThrow(
                        () -> new AssertionError("boss buff must pass caps: " + dish.id() + " -> " + buff));
                assertEquals(buff.amplifier(), clamped.amplifier(), dish.id());
                assertEquals(buff.durationSeconds(), clamped.durationSeconds(), dish.id());
                assertTrue(CookingBuffCaps.isAllowedPositive(buff.effectType()), dish.id());
                assertTrue(buff.durationSeconds() <= CookingBuffCaps.MAX_DURATION_SECONDS, dish.id());
            }
        }
    }

    @Test
    void standard40AreUnchangedAndCarryNoBossPrep() {
        List<DishDefinition> standard = DishCatalog.allDishes();
        assertEquals(40, standard.size(), "allDishes() は定番40種のまま");
        Set<String> bossIds = new HashSet<>();
        for (DishDefinition boss : DishCatalog.bossDishes()) {
            bossIds.add(boss.id());
        }
        for (DishDefinition dish : standard) {
            assertFalse(bossIds.contains(dish.id()), "standard にボス料理が混ざらない: " + dish.id());
            assertTrue(dish.bossPrep().isEmpty(), "定番は bossPrep 空（挙動不変）: " + dish.id());
            assertFalse(dish.isBossDish(), dish.id());
            assertNotEquals(DishCategory.BOSS_FEAST, dish.category(), dish.id());
        }
        assertEquals(44, DishCatalog.allDishesWithBoss().size());
        assertEquals(4, DishCatalog.byCategory(DishCategory.BOSS_FEAST).size());
    }

    @Test
    void bossIngredientMultisetsDoNotCollideWithStandard40OrEachOther() {
        List<DishDefinition> boss = DishCatalog.bossDishes();
        List<DishDefinition> standard = DishCatalog.allDishes();
        for (DishDefinition b : boss) {
            for (DishDefinition s : standard) {
                assertFalse(recipesCanCollide(b, s),
                        "boss recipe must not collide with standard: " + b.id() + " vs " + s.id());
            }
            for (DishDefinition other : boss) {
                if (other == b) {
                    continue;
                }
                assertFalse(recipesCanCollide(b, other),
                        "boss recipes must not collide: " + b.id() + " vs " + other.id());
            }
        }
    }

    private static boolean recipesCanCollide(DishDefinition a, DishDefinition b) {
        List<IngredientToken> reqA = a.ingredients();
        List<IngredientToken> reqB = b.ingredients();
        if (reqA.size() != reqB.size()) {
            return false;
        }
        return canMatch(reqA, reqB, 0, new boolean[reqB.size()]);
    }

    private static boolean canMatch(List<IngredientToken> reqA, List<IngredientToken> reqB, int idx, boolean[] used) {
        if (idx == reqA.size()) {
            return true;
        }
        for (int k = 0; k < reqB.size(); k++) {
            if (!used[k] && requirementsIntersect(reqA.get(idx), reqB.get(k))) {
                used[k] = true;
                if (canMatch(reqA, reqB, idx + 1, used)) {
                    return true;
                }
                used[k] = false;
            }
        }
        return false;
    }

    private static boolean requirementsIntersect(IngredientToken a, IngredientToken b) {
        boolean aTag = a.kind() == IngredientToken.Kind.TAG;
        boolean bTag = b.kind() == IngredientToken.Kind.TAG;
        if (aTag && bTag) {
            return a.id().equals(b.id());
        }
        if (aTag) {
            return a.matches(b);
        }
        if (bTag) {
            return b.matches(a);
        }
        return a.equals(b);
    }

    @Test
    void bossRecipesMatchOnlyWhenGateOnAndOnlyAtPreferredStation() {
        for (ExpectedBossDish exp : EXPECTED) {
            DishDefinition dish = DishCatalog.byId(exp.id()).orElseThrow();
            List<IngredientToken> concrete = new ArrayList<>(dish.ingredients());

            RecipeMatcher.MatchResult on = RecipeMatcher.match(exp.station(), concrete, true);
            assertTrue(on.isStandardDish(), "gate ON @ preferred: " + exp.id());
            assertEquals(exp.id(), on.dish().orElseThrow().id());
            assertTrue(on.preferredStationMatched(), exp.id());

            RecipeMatcher.MatchResult off = RecipeMatcher.match(exp.station(), concrete, false);
            assertTrue(off.isAiCustom(), "gate OFF は STANDARD_DISH にしない: " + exp.id());
            assertTrue(off.dish().isEmpty(), exp.id());

            // 旧2引数matchはゲートOFF互換（定番40種のみ）
            assertTrue(RecipeMatcher.match(exp.station(), concrete).isAiCustom(), exp.id());

            for (DishStation station : DishStation.values()) {
                if (station == exp.station()) {
                    continue;
                }
                RecipeMatcher.MatchResult wrong = RecipeMatcher.match(station, concrete, true);
                assertTrue(wrong.isAiCustom(),
                        "wrong station は AI_CUSTOM: " + exp.id() + " @ " + station);
            }
        }
    }

    @Test
    void refinedResidueTokenParseCanonicalJapaneseNameAndMatching() {
        IngredientToken ignis = IngredientToken.ofRefinedResidue("ignis_rex_refined");
        assertEquals(IngredientToken.Kind.BOSS_REFINED_RESIDUE, ignis.kind());
        assertEquals("ignis_rex_refined", ignis.id());
        assertEquals("ing:refined_ignis", ignis.canonical());
        assertEquals("精錬・紅蓮の残滓", ignis.japaneseName());
        assertTrue(ignis.asRefinedResidue().isPresent());
        assertEquals("ignis_rex", ignis.asRefinedResidue().orElseThrow().bossId());
        assertEquals("ignis_rex_refined", ignis.asRefinedResidue().orElseThrow().refinedId());
        assertTrue(ignis.asIngredient().isEmpty(), "精錬残滓は通常食材ではない");

        // パース表記ゆれは同一トークンへ正規化される
        assertEquals(ignis, IngredientToken.parse("ing:refined_ignis"));
        assertEquals(ignis, IngredientToken.parse("ing:refined_ignis_rex_refined"));
        assertEquals(ignis, IngredientToken.parse("refined:ignis_rex_refined"));

        IngredientToken glacies = IngredientToken.ofRefinedResidue("glacies_mech_refined");
        assertEquals("ing:refined_glacies", glacies.canonical());
        assertEquals("精錬・氷結の残滓", glacies.japaneseName());
        assertFalse(ignis.matches(glacies), "別ボス精錬残滓は一致しない");
        assertTrue(ignis.matches(IngredientToken.ofRefinedResidue("ignis_rex_refined")));
        assertFalse(ignis.matches(IngredientToken.ofMaterial("BLAZE_POWDER")),
                "PDCなし同名Materialは精錬残滓要求を満たさない");

        // 生残滓ID・未知IDではトークンを作れない（精錬工程の迂回を防ぐ）
        assertThrows(IllegalArgumentException.class,
                () -> IngredientToken.ofRefinedResidue("ignis_flame_residue"));
        assertThrows(IllegalArgumentException.class,
                () -> IngredientToken.parse("ing:refined_unknown"));
        assertThrows(IllegalArgumentException.class,
                () -> IngredientToken.parse("ing:residue_ignis"));
    }

    @Test
    void pdcRefinedJudgementAcceptsOnlyCorrectRefinedResidue() {
        IngredientToken ignisReq = IngredientToken.ofRefinedResidue("ignis_rex_refined");

        // 正しい精錬残滓のみ受付
        assertTrue(BossResidueTokens.isRefinedResidueId("ignis_rex_refined"));
        assertTrue(BossResidueTokens.matches(ignisReq, "ignis_rex_refined"));
        assertEquals(ignisReq,
                BossResidueTokens.tokenForPdcRefinedId("ignis_rex_refined").orElseThrow());

        // 別ボスの精錬残滓は拒否
        assertFalse(BossResidueTokens.matches(ignisReq, "glacies_mech_refined"));
        assertFalse(BossResidueTokens.matches(ignisReq, "void_sovereign_refined"));

        // 生残滓は拒否（精錬工程を経ていないものは材料にならない）
        assertFalse(BossResidueTokens.isRefinedResidueId("ignis_flame_residue"));
        assertTrue(BossResidueTokens.tokenForPdcRefinedId("ignis_flame_residue").isEmpty());
        assertFalse(BossResidueTokens.matches(ignisReq, "ignis_flame_residue"));
        assertFalse(BossResidueTokens.matches(ignisReq, "glacies_frost_residue"));

        // PDCなし同名Material相当（Material名文字列）・null・blank・未知は拒否
        assertTrue(BossResidueTokens.tokenForPdcRefinedId("BLAZE_POWDER").isEmpty());
        assertFalse(BossResidueTokens.matches(ignisReq, "BLAZE_POWDER"));
        assertTrue(BossResidueTokens.tokenForPdcRefinedId(null).isEmpty());
        assertTrue(BossResidueTokens.tokenForPdcRefinedId("").isEmpty());
        assertTrue(BossResidueTokens.tokenForPdcRefinedId("   ").isEmpty());
        assertTrue(BossResidueTokens.tokenForPdcRefinedId("no_such_refined").isEmpty());

        // 要求側が精錬残滓トークンでなければ常にfalse
        assertFalse(BossResidueTokens.matches(
                IngredientToken.ofIngredient(IngredientId.CHILI), "ignis_rex_refined"));
        assertFalse(BossResidueTokens.matches(null, "ignis_rex_refined"));

        // カタログ9種すべてが精錬残滓として解決でき、生残滓IDは9種すべて拒否される
        for (BossResidueCatalog.Residue residue : BossResidueCatalog.all()) {
            assertTrue(BossResidueTokens.isRefinedResidueId(residue.refinedId()), residue.refinedId());
            assertFalse(BossResidueTokens.isRefinedResidueId(residue.residueId()), residue.residueId());
            assertEquals(
                    IngredientToken.ofRefinedResidue(residue.refinedId()),
                    BossResidueTokens.tokenForPdcRefinedId(residue.refinedId()).orElseThrow(),
                    residue.refinedId());
        }
    }

    @Test
    void bossDishesGateDefaultsOffAndVisibleListFollowsConfig() {
        assertFalse(CookingConfig.defaults().bossDishesEnabled(), "既定OFF");

        YamlConfiguration absent = new YamlConfiguration();
        assertFalse(CookingConfig.fromConfig(absent).bossDishesEnabled(), "キー欠落時は既定OFF");

        YamlConfiguration on = new YamlConfiguration();
        on.set("boss-dishes.enabled", true);
        assertTrue(CookingConfig.fromConfig(on).bossDishesEnabled());

        YamlConfiguration off = new YamlConfiguration();
        off.set("boss-dishes.enabled", false);
        assertFalse(CookingConfig.fromConfig(off).bossDishesEnabled());

        List<DishDefinition> hidden = DishCatalog.visibleDishes(false);
        assertEquals(40, hidden.size());
        for (String id : List.of("boss_ignis_grill", "boss_glacies_soup", "boss_ashvald_course", "boss_void_feast")) {
            assertTrue(hidden.stream().noneMatch(d -> d.id().equals(id)), "OFFで非表示: " + id);
        }

        List<DishDefinition> shown = DishCatalog.visibleDishes(true);
        assertEquals(44, shown.size());
        for (String id : List.of("boss_ignis_grill", "boss_glacies_soup", "boss_ashvald_course", "boss_void_feast")) {
            assertTrue(shown.stream().anyMatch(d -> d.id().equals(id)), "ONで表示: " + id);
        }
    }

    /**
     * 独立パトロール P2: ゲートOFF時は精錬残滓を料理ステーションへ投入できない
     * （トークンが増えず・消費されず・AI創作料理が生成されない）。
     * 各マネージャの投入経路（大釜右クリック/ドロップ吸収・スキレット・調理台系共通器具・
     * 調理開始）は全て {@link BossResidueTokens#isBlockedWhenBossDishesDisabled} /
     * {@code containsBlockedWhenBossDishesDisabled} を {@code addIngredient} と
     * 手元消費の前に確認する。本テストはその共通ヘルパーと {@link CookingPotState} の
     * 契約（既存の {@code CookingMinigameEngineTest.potStateEnforcesCapsAndTenSecondFishGuard}
     * と同じ方式）を純ロジックで固定する。実機の投入・消費有無はライブテストで確認する。
     */
    @Test
    void gateOffBlocksRefinedResidueInputAndLeavesPotEmpty() {
        // カタログ9種すべての精錬残滓: ゲートOFFで遮断、ONで従来どおり許可
        for (BossResidueCatalog.Residue residue : BossResidueCatalog.all()) {
            IngredientToken refined = IngredientToken.ofRefinedResidue(residue.refinedId());
            assertTrue(BossResidueTokens.isRefinedResidueToken(refined), residue.refinedId());
            assertTrue(BossResidueTokens.isBlockedWhenBossDishesDisabled(refined, false), residue.refinedId());
            assertFalse(BossResidueTokens.isBlockedWhenBossDishesDisabled(refined, true), residue.refinedId());
            assertTrue(BossResidueTokens.containsRefinedResidue(List.of(refined)), residue.refinedId());
            assertEquals(refined,
                    BossResidueTokens.firstRefinedResidueToken(List.of(refined)).orElseThrow());
        }

        // 通常食材・調味料・タグ・カスタム魚はゲートOFFでも遮断しない（定番40種・通常AI創作は不変）
        List<IngredientToken> normalTokens = List.of(
                IngredientToken.parse("ing:chili"),
                IngredientToken.parse("ing:rice"),
                IngredientToken.ofMaterial("EGG"),
                IngredientToken.ofSeasoning(SeasoningType.SECRET_DASHI),
                IngredientToken.ofTag(IngredientToken.TAG_ANY_FISH),
                IngredientToken.ofCustomFish("torafugu"));
        for (IngredientToken token : normalTokens) {
            assertFalse(BossResidueTokens.isRefinedResidueToken(token), token.toString());
            assertFalse(BossResidueTokens.isBlockedWhenBossDishesDisabled(token, false), token.toString());
            assertFalse(BossResidueTokens.isBlockedWhenBossDishesDisabled(token, true), token.toString());
        }
        assertFalse(BossResidueTokens.containsRefinedResidue(normalTokens));
        assertFalse(BossResidueTokens.containsBlockedWhenBossDishesDisabled(normalTokens, false));
        assertFalse(BossResidueTokens.isRefinedResidueToken(null));
        assertFalse(BossResidueTokens.isBlockedWhenBossDishesDisabled(null, false));
        assertFalse(BossResidueTokens.containsRefinedResidue(null));
        assertFalse(BossResidueTokens.containsRefinedResidue(List.of()));
        assertTrue(BossResidueTokens.firstRefinedResidueToken(normalTokens).isEmpty());
        assertTrue(BossResidueTokens.firstRefinedResidueToken(null).isEmpty());

        // ボス料理4種の食材集合はゲートOFFで遮断対象、定番40種の食材集合は一切遮断されない
        for (DishDefinition boss : DishCatalog.bossDishes()) {
            assertTrue(BossResidueTokens.containsBlockedWhenBossDishesDisabled(boss.ingredients(), false), boss.id());
            assertFalse(BossResidueTokens.containsBlockedWhenBossDishesDisabled(boss.ingredients(), true), boss.id());
        }
        for (DishDefinition standard : DishCatalog.allDishes()) {
            assertFalse(BossResidueTokens.containsRefinedResidue(standard.ingredients()), standard.id());
            assertFalse(BossResidueTokens.containsBlockedWhenBossDishesDisabled(standard.ingredients(), false),
                    standard.id());
        }

        // 投入シミュレーション（マネージャ分岐の再現）: ゲートOFFでは精錬残滓が大釜へ入らず、
        // トークンは増えないため AI創作へ進む材料自体が存在しない。ゲートONでは従来どおり入る。
        IngredientToken refined = IngredientToken.ofRefinedResidue("ignis_rex_refined");
        ItemTokenResolver.ResolvedItem refinedItem = new ItemTokenResolver.ResolvedItem(
                refined, Optional.empty(), "", false);
        CookingPotState potOff = new CookingPotState();
        if (!BossResidueTokens.isBlockedWhenBossDishesDisabled(refinedItem.token(), false)) {
            potOff.addIngredient(refinedItem, null, true, null);
        }
        assertEquals(0, potOff.totalCount(), "ゲートOFFでは精錬残滓トークンが増えない");
        assertTrue(potOff.tokens().isEmpty());
        assertFalse(BossResidueTokens.containsBlockedWhenBossDishesDisabled(potOff.tokens(), false));

        CookingPotState potOn = new CookingPotState();
        if (!BossResidueTokens.isBlockedWhenBossDishesDisabled(refinedItem.token(), true)) {
            assertTrue(potOn.addIngredient(refinedItem, null, true, null));
        }
        assertEquals(1, potOn.totalCount(), "ゲートONでは精錬残滓を投入できる（従来どおり）");
        assertTrue(BossResidueTokens.containsRefinedResidue(potOn.tokens()));

        // 精錬残滓を含まない通常AI創作の組み合わせはゲートOFFでも従来どおり AI_CUSTOM に倒れる
        RecipeMatcher.MatchResult normalAi = RecipeMatcher.match(
                DishStation.CAULDRON,
                List.of(IngredientToken.parse("ing:chili"), IngredientToken.parse("ing:tomato")),
                false);
        assertTrue(normalAi.isAiCustom(), "精錬残滓なしの通常AI創作は不変");
    }
}
