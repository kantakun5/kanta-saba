package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.item.BossResidueCatalog;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** B-268 精錬カタログ・マトリクス判定の固定テスト（生残滓1 + 石炭1 → 精錬残滓1）。 */
class BossRefineCatalogTest {
    private static BossRefineCatalog.MatrixSlot raw(
            BossRefineCatalog.RefineDefinition definition, int amount) {
        return new BossRefineCatalog.MatrixSlot(
                definition.baseMaterialName(), definition.residueId(), null, amount);
    }

    private static BossRefineCatalog.MatrixSlot coal(int amount) {
        return new BossRefineCatalog.MatrixSlot("COAL", null, null, amount);
    }

    @Test
    void definitionsCoverAllNineBossesInCatalogOrderWithRawResidueMaterials() {
        List<BossRefineCatalog.RefineDefinition> all = BossRefineCatalog.all();
        assertEquals(9, all.size());
        assertEquals(BossResidueCatalog.all().size(), all.size());
        for (int i = 0; i < all.size(); i++) {
            assertEquals(
                    BossResidueCatalog.all().get(i).bossId(), all.get(i).bossId(), "index " + i);
            assertEquals(BossResidueCatalog.all().get(i).residueId(), all.get(i).residueId());
            assertEquals(BossResidueCatalog.all().get(i).refinedId(), all.get(i).refinedId());
        }
        // 生残滓の固定 Material と一致（HuntResidueItems / RaidResidueItems の対応）。
        assertEquals("IRON_INGOT", BossRefineCatalog.baseMaterialNameFor("nikillum"));
        assertEquals("AMETHYST_SHARD", BossRefineCatalog.baseMaterialNameFor("chogath"));
        assertEquals("BLAZE_POWDER", BossRefineCatalog.baseMaterialNameFor("ignis_rex"));
        assertEquals("BLUE_ICE", BossRefineCatalog.baseMaterialNameFor("glacies_mech"));
        assertEquals("NETHERITE_SCRAP", BossRefineCatalog.baseMaterialNameFor("ashvald"));
        assertEquals("NETHERITE_INGOT", BossRefineCatalog.baseMaterialNameFor("iron_warden"));
        assertEquals("BONE", BossRefineCatalog.baseMaterialNameFor("arch_lich"));
        assertEquals("MAGMA_CREAM", BossRefineCatalog.baseMaterialNameFor("forge_titan"));
        assertEquals("ENDER_EYE", BossRefineCatalog.baseMaterialNameFor("void_sovereign"));

        // BossToolCatalog の精錬ベース候補 9 種と集合一致。
        Set<String> bases = new HashSet<>();
        for (BossRefineCatalog.RefineDefinition definition : all) {
            assertTrue(bases.add(definition.baseMaterialName()), definition.baseMaterialName());
        }
        assertEquals(new HashSet<>(BossToolCatalog.REFINED_BASE_MATERIAL_NAMES), bases);
        assertEquals(9, BossToolCatalog.REFINED_BASE_MATERIAL_NAMES.size());
    }

    @Test
    void descriptorsAreNineUniqueCoalRecipes() {
        List<BossRefineCatalog.RecipeDescriptor> descriptors = BossRefineCatalog.descriptors();
        assertEquals(9, descriptors.size());
        assertEquals(descriptors, BossRefineRecipes.descriptors());
        Set<String> keys = new HashSet<>();
        Set<String> refinedIds = new HashSet<>();
        for (BossRefineCatalog.RecipeDescriptor descriptor : descriptors) {
            assertTrue(keys.add(descriptor.key()), descriptor.key());
            assertTrue(refinedIds.add(descriptor.refinedId()), descriptor.refinedId());
            assertEquals("COAL", descriptor.coalMaterialName());
            assertEquals(
                    "fugucrafting:boss_refine_" + descriptor.refinedId(), descriptor.key());
            BossRefineCatalog.RefineDefinition definition =
                    BossRefineCatalog.byRefinedId(descriptor.refinedId()).orElseThrow();
            assertEquals(definition.residueId(), descriptor.residueId());
            assertEquals(definition.baseMaterialName(), descriptor.baseMaterialName());
        }
        // レシピキー判定（レーン内で固定）。
        assertTrue(
                BossRefineRecipes.isRefineRecipeKey(
                        new org.bukkit.NamespacedKey("fugucrafting", "boss_refine_nikillum_refined")));
        assertEquals(
                "nikillum_refined",
                BossRefineRecipes.definitionForRecipeKey(
                                new org.bukkit.NamespacedKey(
                                        "fugucrafting", "boss_refine_nikillum_refined"))
                        .orElseThrow()
                        .refinedId());
        assertTrue(
                BossRefineRecipes.definitionForRecipeKey(
                                new org.bukkit.NamespacedKey("fugucrafting", "boss_whetstone"))
                        .isEmpty());
        assertTrue(
                BossRefineRecipes.definitionForRecipeKey(null).isEmpty());
        assertTrue(BossRefineCatalog.byRecipeKeyName("iron_sword").isEmpty());
        assertTrue(BossRefineCatalog.byRecipeKeyName(null).isEmpty());
    }

    @Test
    void matrixMatchingAcceptsRawResiduePlusCoalForEveryBoss() {
        for (BossRefineCatalog.RefineDefinition definition : BossRefineCatalog.all()) {
            assertEquals(
                    definition.refinedId(),
                    BossRefineCatalog.matchesMatrix(List.of(raw(definition, 1), coal(1)))
                            .orElseThrow()
                            .refinedId(),
                    definition.bossId());
            // 配置順・空スロット混在でも一致する。
            assertTrue(
                    BossRefineCatalog.matchesMatrix(
                                    List.of(
                                            coal(1),
                                            new BossRefineCatalog.MatrixSlot("", null, null, 0),
                                            raw(definition, 2)))
                            .isPresent(),
                    definition.bossId());
        }
    }

    @Test
    void matrixMatchingRejectsPlainMaterialsWrongBossAndInvalidPdc() {
        BossRefineCatalog.RefineDefinition nikillum =
                BossRefineCatalog.byBossId("nikillum").orElseThrow();
        BossRefineCatalog.RefineDefinition chogath =
                BossRefineCatalog.byBossId("chogath").orElseThrow();

        // 通常素材だけ（PDC なし鉄インゴット + 石炭）は拒否。
        assertTrue(
                BossRefineCatalog.matchesMatrix(
                                List.of(
                                        new BossRefineCatalog.MatrixSlot(
                                                "IRON_INGOT", null, null, 1),
                                        coal(1)))
                        .isEmpty());
        // 別ボスの生残滓（Material と residue_id の不一致）は拒否。
        assertTrue(
                BossRefineCatalog.matchesMatrix(
                                List.of(
                                        new BossRefineCatalog.MatrixSlot(
                                                "AMETHYST_SHARD", "nikillum_blade_residue", null, 1),
                                        coal(1)))
                        .isEmpty());
        assertTrue(
                BossRefineCatalog.matchesMatrix(
                                List.of(
                                        new BossRefineCatalog.MatrixSlot(
                                                "IRON_INGOT", "chogath_void_residue", null, 1),
                                        coal(1)))
                        .isEmpty());
        // 精錬残滓の入力（refined_id 付き）は拒否。
        assertTrue(
                BossRefineCatalog.matchesMatrix(
                                List.of(
                                        new BossRefineCatalog.MatrixSlot(
                                                "IRON_INGOT", null, "nikillum_refined", 1),
                                        coal(1)))
                        .isEmpty());
        // 生残滓＋精錬残滓の組み合わせも拒否。
        assertTrue(
                BossRefineCatalog.matchesMatrix(
                                List.of(
                                        raw(nikillum, 1),
                                        new BossRefineCatalog.MatrixSlot(
                                                "IRON_INGOT", null, "nikillum_refined", 1)))
                        .isEmpty());
        // 余分な素材があれば拒否。
        assertTrue(
                BossRefineCatalog.matchesMatrix(
                                List.of(raw(nikillum, 1), coal(1), coal(1)))
                        .isEmpty());
        assertTrue(
                BossRefineCatalog.matchesMatrix(
                                List.of(
                                        raw(nikillum, 1),
                                        coal(1),
                                        new BossRefineCatalog.MatrixSlot(
                                                "STRING", null, null, 1)))
                        .isEmpty());
        // 石炭が bosslife PDC を持つ（不正 PDC）は拒否。
        assertTrue(
                BossRefineCatalog.matchesMatrix(
                                List.of(
                                        raw(nikillum, 1),
                                        new BossRefineCatalog.MatrixSlot(
                                                "COAL", null, null, 1, true)))
                        .isEmpty());
        // 石炭でない共通素材・生残滓 2 個（石炭なし）は拒否。
        assertTrue(
                BossRefineCatalog.matchesMatrix(
                                List.of(
                                        raw(nikillum, 1),
                                        new BossRefineCatalog.MatrixSlot(
                                                "CHARCOAL", null, null, 1)))
                        .isEmpty());
        assertTrue(
                BossRefineCatalog.matchesMatrix(List.of(raw(nikillum, 1), raw(chogath, 1)))
                        .isEmpty());
        // 単独・空・null は拒否。
        assertTrue(BossRefineCatalog.matchesMatrix(List.of(raw(nikillum, 1))).isEmpty());
        assertTrue(BossRefineCatalog.matchesMatrix(List.of(coal(1))).isEmpty());
        assertTrue(BossRefineCatalog.matchesMatrix(List.of()).isEmpty());
        assertTrue(BossRefineCatalog.matchesMatrix(null).isEmpty());
        // 個数 0 のスロットは空として扱う。
        assertTrue(
                BossRefineCatalog.matchesMatrix(List.of(raw(nikillum, 0), coal(1))).isEmpty());
    }

    @Test
    void matrixMatchingNormalizesCaseAndWhitespaceOfIds() {
        assertEquals(
                "ignis_rex_refined",
                BossRefineCatalog.matchesMatrix(
                                List.of(
                                        new BossRefineCatalog.MatrixSlot(
                                                "blaze_powder", " IGNIS_FLAME_RESIDUE ", null, 1),
                                        coal(1)))
                        .orElseThrow()
                        .refinedId());
        assertEquals(
                "ignis_rex_refined",
                BossRefineCatalog.byBossId(" IGNIS_REX ").orElseThrow().refinedId());
    }

    @Test
    void maxCraftsIsMinOfRawResidueAndCoalAmounts() {
        BossRefineCatalog.RefineDefinition ashvald =
                BossRefineCatalog.byBossId("ashvald").orElseThrow();
        assertEquals(
                1, BossRefineCatalog.maxCrafts(List.of(raw(ashvald, 1), coal(1))));
        assertEquals(
                2, BossRefineCatalog.maxCrafts(List.of(raw(ashvald, 3), coal(2))));
        assertEquals(
                5, BossRefineCatalog.maxCrafts(List.of(coal(9), raw(ashvald, 5))));
        assertEquals(
                0,
                BossRefineCatalog.maxCrafts(
                        List.of(
                                new BossRefineCatalog.MatrixSlot(
                                        "NETHERITE_SCRAP", null, null, 4),
                                coal(4))));
        assertEquals(0, BossRefineCatalog.maxCrafts(List.of()));
        assertEquals(0, BossRefineCatalog.maxCrafts(null));
    }
}
