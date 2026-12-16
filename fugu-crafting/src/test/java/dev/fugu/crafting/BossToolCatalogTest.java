package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.combat.BossPrepService;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** B-251 王殺しの道具カタログ・精錬判定・マトリクス・使用対象解決の固定テスト。 */
class BossToolCatalogTest {
    private static BossToolCatalog.MatrixSlot slot(String material, String refinedId) {
        return new BossToolCatalog.MatrixSlot(material, refinedId, 1);
    }

    private static BossToolCatalog.MatrixSlot slot(String material, String refinedId, int amount) {
        return new BossToolCatalog.MatrixSlot(material, refinedId, amount);
    }

    @Test
    void definitionsAreExactlyTwoWithLockedIdsNamesValuesAndMaterials() {
        List<BossToolCatalog.Definition> all = BossToolCatalog.all();
        assertEquals(2, all.size());
        Set<String> ids = new HashSet<>();
        for (BossToolCatalog.Definition definition : all) {
            assertTrue(ids.add(definition.id()), definition.id());
        }
        assertEquals(Set.of("boss_whetstone", "boss_reinforce_kit"), ids);

        BossToolCatalog.Definition whetstone = BossToolCatalog.byId("boss_whetstone").orElseThrow();
        assertEquals("王殺しの砥石", whetstone.displayName());
        assertEquals("BRICK", whetstone.baseMaterialName());
        assertEquals(BossPrepService.Kind.WHETSTONE, whetstone.kind());
        assertEquals(0.05, whetstone.value(), 0.0);
        assertEquals(1_200_000L, whetstone.durationMillis());
        assertEquals(
                Set.of("nikillum_refined", "iron_warden_refined"), whetstone.allowedRefinedIds());

        BossToolCatalog.Definition reinforce = BossToolCatalog.byId("boss_reinforce_kit").orElseThrow();
        assertEquals("王殺しの補強", reinforce.displayName());
        assertEquals("PAPER", reinforce.baseMaterialName());
        assertEquals(BossPrepService.Kind.REINFORCE, reinforce.kind());
        assertEquals(0.50, reinforce.value(), 0.0);
        assertEquals(1_200_000L, reinforce.durationMillis());
        assertEquals(
                Set.of("forge_titan_refined", "ashvald_refined"), reinforce.allowedRefinedIds());

        assertEquals("IRON_INGOT", BossToolCatalog.COMMON_MATERIAL_NAME);
        assertEquals(0.05, BossToolCatalog.WHETSTONE_VALUE, 0.0);
        assertEquals(0.50, BossToolCatalog.REINFORCE_VALUE, 0.0);
        assertEquals(1_200_000L, BossToolCatalog.DURATION_MILLIS);

        // 道具ベース素材は付加装備対象外（クラフト XP・付加が付かない）こと。
        assertEquals(GearKind.OTHER, GearKind.fromMaterialName(whetstone.baseMaterialName()));
        assertEquals(GearKind.OTHER, GearKind.fromMaterialName(reinforce.baseMaterialName()));
        assertFalse(GearKind.fromMaterialName(whetstone.baseMaterialName()).craftTarget());
    }

    @Test
    void existingCraftingSurfaceIsUnchanged() {
        assertEquals(12, AffixKind.values().length);
        CraftTables tables = CraftTables.defaults();
        assertEquals(0, tables.thresholds()[0]);
        assertEquals(20, tables.thresholds()[1]);
        assertEquals(60, tables.thresholds()[2]);
        assertEquals(150, tables.thresholds()[3]);
        assertEquals(300, tables.thresholds()[4]);
        assertEquals(2, tables.percent(AffixKind.ATTACK, Rarity.COMMON));
        assertTrue(RerollConfig.defaults().enabled());

        // ボス道具マトリクスは既存の革染め・修理には分類されない。
        assertEquals(
                CraftRules.SpecialRecipe.NONE,
                CraftRules.classifyRecipe(
                                "BRICK",
                                List.of(
                                        new CraftRules.MatrixInput("IRON_INGOT", null),
                                        new CraftRules.MatrixInput("IRON_INGOT", null)))
                        .kind());
        assertEquals(
                CraftRules.SpecialRecipe.NONE,
                CraftRules.classifyRecipe(
                                "PAPER",
                                List.of(
                                        new CraftRules.MatrixInput("IRON_INGOT", null),
                                        new CraftRules.MatrixInput("NETHERITE_SCRAP", null)))
                        .kind());
    }

    @Test
    void refinedAcceptanceOnlyAllowsOwningBossRefinedResidue() {
        BossToolCatalog.Definition whetstone = BossToolCatalog.WHETSTONE;
        BossToolCatalog.Definition reinforce = BossToolCatalog.REINFORCE;
        assertTrue(BossToolCatalog.acceptsRefined(whetstone, "nikillum_refined"));
        assertTrue(BossToolCatalog.acceptsRefined(whetstone, "iron_warden_refined"));
        assertTrue(BossToolCatalog.acceptsRefined(whetstone, " NIKILLUM_REFINED "));
        assertFalse(BossToolCatalog.acceptsRefined(whetstone, "chogath_refined"));
        assertFalse(BossToolCatalog.acceptsRefined(whetstone, "forge_titan_refined"));
        assertFalse(BossToolCatalog.acceptsRefined(whetstone, "ashvald_refined"));
        assertFalse(BossToolCatalog.acceptsRefined(whetstone, "unknown_refined"));
        assertFalse(BossToolCatalog.acceptsRefined(whetstone, null));
        assertFalse(BossToolCatalog.acceptsRefined(whetstone, " "));
        assertFalse(BossToolCatalog.acceptsRefined(whetstone, "nikillum_blade_residue"));
        assertFalse(BossToolCatalog.acceptsRefined(null, "nikillum_refined"));

        assertTrue(BossToolCatalog.acceptsRefined(reinforce, "forge_titan_refined"));
        assertTrue(BossToolCatalog.acceptsRefined(reinforce, "ashvald_refined"));
        assertFalse(BossToolCatalog.acceptsRefined(reinforce, "nikillum_refined"));
        assertFalse(BossToolCatalog.acceptsRefined(reinforce, "iron_warden_refined"));
        assertFalse(BossToolCatalog.acceptsRefined(reinforce, null));
    }

    @Test
    void matrixMatchingRequiresOneRefinedAndOnePlainIronIngot() {
        assertEquals(
                "boss_whetstone",
                BossToolCatalog.matchesMatrix(
                                List.of(
                                        slot("IRON_INGOT", "nikillum_refined"),
                                        slot("IRON_INGOT", null)))
                        .orElseThrow()
                        .id());
        assertEquals(
                "boss_whetstone",
                BossToolCatalog.matchesMatrix(
                                List.of(
                                        slot("IRON_INGOT", null),
                                        slot("NETHERITE_INGOT", "iron_warden_refined")))
                        .orElseThrow()
                        .id());
        assertEquals(
                "boss_reinforce_kit",
                BossToolCatalog.matchesMatrix(
                                List.of(
                                        slot("MAGMA_CREAM", "forge_titan_refined"),
                                        slot("IRON_INGOT", null)))
                        .orElseThrow()
                        .id());
        assertEquals(
                "boss_reinforce_kit",
                BossToolCatalog.matchesMatrix(
                                List.of(
                                        slot("IRON_INGOT", null),
                                        slot("NETHERITE_SCRAP", "ashvald_refined", 3)))
                        .orElseThrow()
                        .id());

        // PDC なし・別ボス・素材違い・スロット数違いは拒否。
        assertTrue(
                BossToolCatalog.matchesMatrix(
                                List.of(slot("IRON_INGOT", null), slot("IRON_INGOT", null)))
                        .isEmpty());
        assertTrue(
                BossToolCatalog.matchesMatrix(
                                List.of(
                                        slot("AMETHYST_SHARD", "chogath_refined"),
                                        slot("IRON_INGOT", null)))
                        .isEmpty());
        assertTrue(
                BossToolCatalog.matchesMatrix(
                                List.of(
                                        slot("NETHERITE_SCRAP", "ashvald_refined"),
                                        slot("GOLD_INGOT", null)))
                        .isEmpty());
        assertTrue(
                BossToolCatalog.matchesMatrix(List.of(slot("IRON_INGOT", "nikillum_refined")))
                        .isEmpty());
        assertTrue(
                BossToolCatalog.matchesMatrix(
                                List.of(
                                        slot("IRON_INGOT", "nikillum_refined"),
                                        slot("IRON_INGOT", null),
                                        slot("IRON_INGOT", null)))
                        .isEmpty());
        // 精錬が 2 つ（素の鉄なし）も拒否。
        assertTrue(
                BossToolCatalog.matchesMatrix(
                                List.of(
                                        slot("IRON_INGOT", "nikillum_refined"),
                                        slot("NETHERITE_INGOT", "iron_warden_refined")))
                        .isEmpty());
        assertTrue(BossToolCatalog.matchesMatrix(List.of()).isEmpty());
        assertTrue(BossToolCatalog.matchesMatrix(null).isEmpty());
        // 空スロット混在は無視するが個数 0 は拒否。
        assertTrue(
                BossToolCatalog.matchesMatrix(
                                List.of(
                                        slot("IRON_INGOT", "nikillum_refined"),
                                        slot("IRON_INGOT", null),
                                        slot("", null, 0)))
                        .isPresent());
        assertTrue(
                BossToolCatalog.matchesMatrix(
                                List.of(
                                        slot("IRON_INGOT", "nikillum_refined", 0),
                                        slot("IRON_INGOT", null)))
                        .isEmpty());
    }

    @Test
    void rawBossResidueIronIsNotPlainCommonButPlainIronIs() {
        // F4: fugu_bosslife PDC 付き生残滓 IRON_INGOT は共通素材として拒否する。
        BossToolCatalog.MatrixSlot rawResidue =
                new BossToolCatalog.MatrixSlot("IRON_INGOT", null, 1, true);
        assertFalse(rawResidue.isPlainCommon());
        assertTrue(rawResidue.hasBossLifePdc());

        BossToolCatalog.MatrixSlot plainIron =
                new BossToolCatalog.MatrixSlot("IRON_INGOT", null, 1, false);
        assertTrue(plainIron.isPlainCommon());
        // 3引数コンストラクタ（PDCなし表現）でも従来どおり許可される。
        assertTrue(new BossToolCatalog.MatrixSlot("IRON_INGOT", null, 1).isPlainCommon());

        BossToolCatalog.MatrixSlot refined =
                new BossToolCatalog.MatrixSlot("IRON_INGOT", "nikillum_refined", 1, true);
        // 精錬残滓枠の判定は従来どおり（PDC付きでも精錬IDで受理）。
        assertTrue(BossToolCatalog.matchesMatrix(java.util.List.of(refined, plainIron)).isPresent());
        assertEquals(
                "boss_whetstone",
                BossToolCatalog.matchesMatrix(java.util.List.of(refined, plainIron))
                        .orElseThrow()
                        .id());
        // 生残滓を鉄として使う組み合わせは拒否され、クラフト回数も0。
        assertTrue(BossToolCatalog.matchesMatrix(java.util.List.of(refined, rawResidue)).isEmpty());
        assertEquals(
                0, BossToolCatalog.maxCrafts(java.util.List.of(refined, rawResidue)));
        assertEquals(
                1, BossToolCatalog.maxCrafts(java.util.List.of(refined, plainIron)));
    }

    @Test
    void maxCraftsIsMinOfRefinedAndPlainIronAmounts() {
        assertEquals(
                1,
                BossToolCatalog.maxCrafts(
                        List.of(slot("IRON_INGOT", "nikillum_refined"), slot("IRON_INGOT", null))));
        assertEquals(
                2,
                BossToolCatalog.maxCrafts(
                        List.of(
                                slot("IRON_INGOT", "nikillum_refined", 2),
                                slot("IRON_INGOT", null, 5))));
        assertEquals(
                3,
                BossToolCatalog.maxCrafts(
                        List.of(
                                slot("IRON_INGOT", "nikillum_refined", 9),
                                slot("IRON_INGOT", null, 3))));
        assertEquals(
                0,
                BossToolCatalog.maxCrafts(
                        List.of(slot("IRON_INGOT", null), slot("IRON_INGOT", null))));
        assertEquals(0, BossToolCatalog.maxCrafts(List.of()));
    }

    @Test
    void resolveUseHandlesBothHandOrientationsAndWornArmorFallback() {
        // メイン道具 + オフ武器 -> オフ対象
        BossToolCatalog.Resolution mainTool =
                BossToolCatalog.resolveUse(
                                "boss_whetstone", GearKind.SWORD, null, GearKind.SWORD)
                        .orElseThrow();
        // mainGear は道具自身(OTHER扱い)ではなく武器として渡されるケースも許容する。
        assertEquals(BossToolCatalog.TargetHand.OFF_HAND, mainTool.targetHand());
        assertEquals("boss_whetstone", mainTool.tool().id());

        // オフ道具 + メイン武器 -> メイン対象
        BossToolCatalog.Resolution offTool =
                BossToolCatalog.resolveUse(null, GearKind.SWORD, "boss_whetstone", GearKind.OTHER)
                        .orElseThrow();
        assertEquals(BossToolCatalog.TargetHand.MAIN_HAND, offTool.targetHand());

        // 補強 + 反対手の防具
        assertEquals(
                BossToolCatalog.TargetHand.OFF_HAND,
                BossToolCatalog.resolveUse(
                                "boss_reinforce_kit", GearKind.OTHER, null, GearKind.CHESTPLATE)
                        .orElseThrow()
                        .targetHand());
        assertEquals(
                BossToolCatalog.TargetHand.MAIN_HAND,
                BossToolCatalog.resolveUse(null, GearKind.HELMET, "boss_reinforce_kit", GearKind.OTHER)
                        .orElseThrow()
                        .targetHand());

        // 補強 + 反対手が空 -> 装着中防具
        assertEquals(
                BossToolCatalog.TargetHand.WORN_ARMOR,
                BossToolCatalog.resolveUse(
                                "boss_reinforce_kit", GearKind.OTHER, null, GearKind.OTHER)
                        .orElseThrow()
                        .targetHand());
        assertEquals(
                BossToolCatalog.TargetHand.WORN_ARMOR,
                BossToolCatalog.resolveUse(null, GearKind.OTHER, "boss_reinforce_kit", GearKind.OTHER)
                        .orElseThrow()
                        .targetHand());

        // 砥石 + 反対手が空は対象なし、道具種別違い・ツール類は拒否。
        assertTrue(
                BossToolCatalog.resolveUse("boss_whetstone", GearKind.OTHER, null, GearKind.OTHER)
                        .isEmpty());
        assertTrue(
                BossToolCatalog.resolveUse("boss_whetstone", GearKind.OTHER, null, GearKind.CHESTPLATE)
                        .isEmpty());
        assertTrue(
                BossToolCatalog.resolveUse(null, GearKind.PICKAXE, "boss_whetstone", GearKind.OTHER)
                        .isEmpty());
        assertTrue(
                BossToolCatalog.resolveUse("boss_reinforce_kit", GearKind.OTHER, null, GearKind.SWORD)
                        .isEmpty());
        assertTrue(BossToolCatalog.resolveUse(null, GearKind.SWORD, null, GearKind.OTHER).isEmpty());
        assertTrue(
                BossToolCatalog.resolveUse(
                                "boss_whetstone", GearKind.SWORD, "boss_reinforce_kit", GearKind.OTHER)
                        .isEmpty());
    }

    @Test
    void prepExpiryActiveWindowIsStrictlyAfterNow() {
        long now = 100_000L;
        assertFalse(BossToolCatalog.isPrepActive(null, now));
        assertTrue(BossToolCatalog.canApplyPrep(null, now));
        assertTrue(BossToolCatalog.isPrepActive(now + 1, now));
        assertFalse(BossToolCatalog.isPrepActive(now, now));
        assertTrue(BossToolCatalog.canApplyPrep(now, now));
        assertFalse(BossToolCatalog.isPrepActive(now - 1, now));
        assertEquals(now + 1_200_000L, BossToolCatalog.expiryAt(now, BossToolCatalog.WHETSTONE));
        assertEquals(now + 1_200_000L, BossToolCatalog.expiryAt(now, BossToolCatalog.REINFORCE));
    }

    @Test
    void guideLinesMentionEffectRecipeAndTwoRefinedNames() {
        List<String> whetstone = BossToolCatalog.guideLines(BossToolCatalog.WHETSTONE);
        assertTrue(whetstone.get(0).contains("+5%"));
        assertTrue(whetstone.get(1).contains("精錬・鋸刃の残滓"));
        assertTrue(whetstone.get(1).contains("精錬・鉄心の残滓"));
        assertTrue(whetstone.get(1).contains("鉄インゴット"));

        List<String> reinforce = BossToolCatalog.guideLines(BossToolCatalog.REINFORCE);
        assertTrue(reinforce.get(0).contains("-50%"));
        assertTrue(reinforce.get(1).contains("精錬・炉心の残滓"));
        assertTrue(reinforce.get(1).contains("精錬・灰燼の残滓"));
        assertTrue(reinforce.get(1).contains("鉄インゴット"));

        assertNull(BossToolCatalog.normalizeRefinedId(" "));
        assertEquals("nikillum_refined", BossToolCatalog.normalizeRefinedId(" NIKILLUM_REFINED "));
    }
}
