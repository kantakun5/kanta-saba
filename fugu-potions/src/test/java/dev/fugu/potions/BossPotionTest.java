package dev.fugu.potions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.combat.BossPrepService;
import dev.fugu.potions.alchemy.AlchemyRecipeCatalog;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** B-251 レーン E: 王殺しの霊薬 4 種・精錬残滓 PDC 判定・解禁ゲート・BossPrep 呼出。 */
class BossPotionTest {
    private static final List<String> LEGACY_IDS = List.of(
            "amplify", "low_gravity", "high_gravity", "shrink", "grow", "dealt_up", "taken_up",
            "food_double", "food_half", "poop_smell", "poop_slip", "fov_wide", "fov_narrow",
            "magnet", "ore_sonar", "moon_leap", "dash_wind", "decoy_clone", "rainbow_aura",
            "titan_reach", "feather_step", "double_xp", "mystery_brew");

    @AfterEach
    void resetGate() {
        AlchemyRecipeCatalog.setBossPotionsEnabled(false);
    }

    @Test
    void addsFourBossKindsWithoutTouchingLegacy23() {
        assertEquals(27, PotionKind.values().length);
        assertEquals(23, PotionKind.legacyCount());
        Set<String> ids = new HashSet<>();
        for (PotionKind kind : PotionKind.values()) {
            assertTrue(ids.add(kind.id()), "duplicate id: " + kind.id());
        }
        // 従来 23 種の ID と順序は不変、先頭 23 件がそのまま並ぶ。
        for (int i = 0; i < LEGACY_IDS.size(); i++) {
            assertEquals(LEGACY_IDS.get(i), PotionKind.values()[i].id());
            assertFalse(PotionKind.values()[i].isBossPrep());
        }
        assertEquals(PotionKind.BOSS_SLAYER_GUARD, PotionKind.values()[23]);
        assertEquals(PotionKind.BOSS_SLAYER_FOCUS, PotionKind.values()[24]);
        assertEquals(PotionKind.BOSS_SLAYER_PURGE, PotionKind.values()[25]);
        assertEquals(PotionKind.ABYSS_ELIXIR, PotionKind.values()[26]);
        for (PotionKind boss : List.of(
                PotionKind.BOSS_SLAYER_GUARD, PotionKind.BOSS_SLAYER_FOCUS,
                PotionKind.BOSS_SLAYER_PURGE, PotionKind.ABYSS_ELIXIR)) {
            assertTrue(boss.isBossPrep(), boss.id());
            assertEquals(300, PotionLogic.defaultDurationSeconds(boss), boss.id());
            assertNull(PotionLogic.opposite(boss), boss.id());
            assertTrue(PotionLogic.modifiers(boss).isEmpty(), boss.id());
            assertFalse(PotionTexts.name(boss).isBlank(), boss.id());
        }
        assertEquals("王殺しの守り", PotionTexts.name(PotionKind.BOSS_SLAYER_GUARD));
        assertEquals("王殺しの集中", PotionTexts.name(PotionKind.BOSS_SLAYER_FOCUS));
        assertEquals("王殺しの浄化", PotionTexts.name(PotionKind.BOSS_SLAYER_PURGE));
        assertEquals("深淵の霊薬", PotionTexts.name(PotionKind.ABYSS_ELIXIR));
        assertTrue(PotionTexts.loreFirst(PotionKind.BOSS_SLAYER_GUARD).contains("-8%"));
        assertTrue(PotionTexts.loreFirst(PotionKind.BOSS_SLAYER_FOCUS).contains("+5%"));
        assertTrue(PotionTexts.loreFirst(PotionKind.BOSS_SLAYER_PURGE).contains("-30%"));
        assertTrue(PotionTexts.drank(PotionKind.ABYSS_ELIXIR).contains("300秒"));
    }

    @Test
    void bossPrepValuesMatchConfirmedSpec() {
        assertEquals(
                Map.of(BossPrepService.Kind.POTION_DEFENSE, 0.08),
                BossPotionSpecs.prepValues(PotionKind.BOSS_SLAYER_GUARD));
        assertEquals(
                Map.of(BossPrepService.Kind.POTION_OFFENSE, 0.05),
                BossPotionSpecs.prepValues(PotionKind.BOSS_SLAYER_FOCUS));
        assertEquals(
                Map.of(BossPrepService.Kind.POTION_CLEANSE, 0.30),
                BossPotionSpecs.prepValues(PotionKind.BOSS_SLAYER_PURGE));
        assertEquals(
                Map.of(BossPrepService.Kind.POTION_DEFENSE, 0.06, BossPrepService.Kind.POTION_OFFENSE, 0.03),
                BossPotionSpecs.prepValues(PotionKind.ABYSS_ELIXIR));
        assertTrue(BossPotionSpecs.prepValues(PotionKind.MAGNET).isEmpty());
        assertEquals(300_000L, BossPotionSpecs.BOSS_DURATION_MILLIS);
        // 既存ベース素材はネザーウォートで固定。
        assertEquals("nether_wart", BossPotionSpecs.BASE_MATERIAL_KEY);
        assertEquals(
                List.of("chogath_refined", "iron_warden_refined"),
                BossPotionSpecs.specFor(PotionKind.BOSS_SLAYER_GUARD).refinedIds());
        assertEquals(
                List.of("ignis_rex_refined", "arch_lich_refined"),
                BossPotionSpecs.specFor(PotionKind.BOSS_SLAYER_FOCUS).refinedIds());
        assertEquals(
                List.of("glacies_mech_refined", "forge_titan_refined"),
                BossPotionSpecs.specFor(PotionKind.BOSS_SLAYER_PURGE).refinedIds());
        assertEquals(
                List.of("void_sovereign_refined", "ashvald_refined"),
                BossPotionSpecs.specFor(PotionKind.ABYSS_ELIXIR).refinedIds());
    }

    @Test
    void bossKindsAreCauldronOnlyWithNoBrewingStandRegistration() {
        // 醸造台向けAPIが存在しないこと（PredicateChoice登録の再導入防止）。
        for (java.lang.reflect.Method method : BossPotionSpecs.class.getDeclaredMethods()) {
            assertFalse(method.getName().equals("standSpecs"), method.getName());
            assertFalse(method.getName().equals("matchesStandIngredient"), method.getName());
        }
        for (var component : BossPotionSpecs.Spec.class.getRecordComponents()) {
            assertFalse(component.getName().equals("standBrewable"), component.getName());
        }
        // 王殺し系の醸造台素材（offer.ingredient）は空 = 醸造台レシピなし。
        for (PotionKind boss : List.of(
                PotionKind.BOSS_SLAYER_GUARD, PotionKind.BOSS_SLAYER_FOCUS,
                PotionKind.BOSS_SLAYER_PURGE, PotionKind.ABYSS_ELIXIR)) {
            String ingredient = null;
            for (PotionOffers.Offer offer : PotionOffers.defaults()) {
                if (offer.kindId().equals(boss.id())) {
                    ingredient = offer.ingredient();
                }
            }
            assertEquals("", ingredient, boss.id());
            // 釜レシピは 4 種とも存在する。
            assertTrue(
                    AlchemyRecipeCatalog.fuguRecipes().stream().anyMatch(r -> r.kind() == boss),
                    boss.id());
        }
        // 既存 23 種の醸造台レシピ（先頭13種の素材）は不変。
        assertEquals(
                List.of("amethyst_shard", "feather", "iron_ingot", "brown_mushroom", "red_mushroom",
                        "flint", "bone", "bread", "rotten_flesh", "cocoa_beans", "slime_ball",
                        "glass_pane", "spyglass"),
                PotionOffers.defaults().subList(0, 13).stream().map(PotionOffers.Offer::ingredient).toList());
    }

    @Test
    void snapshotDiscoveredCountAlignsNumeratorWithGate() {
        Map<String, Integer> discovered = new HashMap<>();
        for (String id : LEGACY_IDS) {
            discovered.put(id, 1);
        }
        discovered.put("boss_slayer_guard", 2);
        discovered.put("abyss_elixir", 1);

        // ゲートOFF相当: 王殺し系を数えず従来23種のみ（分母23と整合）。
        assertEquals(23, BossPotionSpecs.snapshotDiscoveredCount(
                discovered, kind -> !kind.isBossPrep()));
        // ゲートON相当: 発見済み王殺し系も加算される。
        assertEquals(25, BossPotionSpecs.snapshotDiscoveredCount(discovered, kind -> true));
        assertEquals(0, BossPotionSpecs.snapshotDiscoveredCount(null, kind -> true));
        assertEquals(0, BossPotionSpecs.snapshotDiscoveredCount(Map.of(), kind -> true));
    }

    @Test
    void refinedResiduePdcJudgementAcceptsOnlyMatchingRefinedIds() {
        // PDC 付きスタック相当のビューで判定する（実 ItemStack の meta 生成はサーバ環境依存のため、
        // 既存テストと同じ Proxy PDC ビュー方式で同一コードパスを検証する）。
        assertEquals("chogath_refined", BossPotionSpecs.refinedIdOfPdc(pdcView(Map.of("chogath_refined", "chogath_refined"))));
        assertEquals("void_sovereign_refined", BossPotionSpecs.refinedIdOfPdc(pdcView(Map.of("x", "void_sovereign_refined"))));
        // PDC なし・未知 ID・生残滓 ID は拒否。
        assertNull(BossPotionSpecs.refinedIdOfPdc(pdcView(Map.of())));
        assertNull(BossPotionSpecs.refinedIdOfPdc(pdcView(Map.of("x", "not_a_refined"))));
        assertNull(BossPotionSpecs.refinedIdOfPdc(pdcView(Map.of("x", "chogath_void_residue"))));
        assertNull(BossPotionSpecs.refinedIdOfPdc(null));

        // 霊薬ごとの許容/拒否（別ボス由来は拒否）。
        assertTrue(BossPotionSpecs.matchesRefined(PotionKind.BOSS_SLAYER_GUARD, "chogath_refined"));
        assertTrue(BossPotionSpecs.matchesRefined(PotionKind.BOSS_SLAYER_GUARD, "iron_warden_refined"));
        assertFalse(BossPotionSpecs.matchesRefined(PotionKind.BOSS_SLAYER_GUARD, "ignis_rex_refined"));
        assertFalse(BossPotionSpecs.matchesRefined(PotionKind.BOSS_SLAYER_GUARD, null));
        assertTrue(BossPotionSpecs.matchesRefined(PotionKind.BOSS_SLAYER_FOCUS, "arch_lich_refined"));
        assertFalse(BossPotionSpecs.matchesRefined(PotionKind.BOSS_SLAYER_FOCUS, "forge_titan_refined"));
        assertTrue(BossPotionSpecs.matchesRefined(PotionKind.BOSS_SLAYER_PURGE, "forge_titan_refined"));
        assertFalse(BossPotionSpecs.matchesRefined(PotionKind.BOSS_SLAYER_PURGE, "void_sovereign_refined"));
        assertTrue(BossPotionSpecs.matchesRefined(PotionKind.ABYSS_ELIXIR, "void_sovereign_refined"));
        assertTrue(BossPotionSpecs.matchesRefined(PotionKind.ABYSS_ELIXIR, "ashvald_refined"));
        assertFalse(BossPotionSpecs.matchesRefined(PotionKind.ABYSS_ELIXIR, "glacies_mech_refined"));
        assertFalse(BossPotionSpecs.matchesRefined(PotionKind.MAGNET, "chogath_refined"));

        // ItemStack 経路: null スタックは null（例外なし）。
        // 実 ItemStack 生成は RegistryAccess 無しの単体環境では不可のため、PDC ビューで同一経路を検証する。
        assertNull(BossPotionSpecs.refinedIdOf(null));

        // 疑似キー検証。
        assertEquals("chogath_refined", BossPotionSpecs.parseRefinedIngredientKey("refined:chogath_refined").orElseThrow());
        assertTrue(BossPotionSpecs.parseRefinedIngredientKey("refined:nope").isEmpty());
        assertTrue(BossPotionSpecs.parseRefinedIngredientKey("nether_wart").isEmpty());
        assertTrue(BossPotionSpecs.parseRefinedIngredientKey(null).isEmpty());
        assertEquals("精錬・虚無の残滓", AlchemyRecipeCatalog.materialNameJa("refined:chogath_refined"));
    }

    @Test
    void cauldronMatcherBrewsBossPotionsOnlyWhenGateOn() {
        AlchemyRecipeCatalog.setBossPotionsEnabled(true);
        assertFugu(
                AlchemyRecipeCatalog.matchPot(
                        AlchemyRecipeCatalog.BaseSpec.WATER,
                        List.of("nether_wart", "refined:chogath_refined")),
                PotionKind.BOSS_SLAYER_GUARD);
        assertFugu(
                AlchemyRecipeCatalog.matchPot(
                        AlchemyRecipeCatalog.BaseSpec.WATER,
                        List.of("refined:iron_warden_refined", "nether_wart")),
                PotionKind.BOSS_SLAYER_GUARD);
        assertFugu(
                AlchemyRecipeCatalog.matchPot(
                        AlchemyRecipeCatalog.BaseSpec.AWKWARD,
                        List.of("refined:arch_lich_refined")),
                PotionKind.BOSS_SLAYER_FOCUS);
        assertFugu(
                AlchemyRecipeCatalog.matchPot(
                        AlchemyRecipeCatalog.BaseSpec.WATER,
                        List.of("nether_wart", "refined:forge_titan_refined")),
                PotionKind.BOSS_SLAYER_PURGE);
        assertFugu(
                AlchemyRecipeCatalog.matchPot(
                        AlchemyRecipeCatalog.BaseSpec.WATER,
                        List.of("refined:void_sovereign_refined", "refined:ashvald_refined")),
                PotionKind.ABYSS_ELIXIR);
        // 別ボス由来・素材不足は不一致。
        assertNotFugu(
                AlchemyRecipeCatalog.matchPot(
                        AlchemyRecipeCatalog.BaseSpec.WATER,
                        List.of("nether_wart", "refined:ignis_rex_refined")),
                PotionKind.BOSS_SLAYER_GUARD);
        assertNotFugu(
                AlchemyRecipeCatalog.matchPot(
                        AlchemyRecipeCatalog.BaseSpec.WATER, List.of("refined:void_sovereign_refined")),
                PotionKind.ABYSS_ELIXIR);
        // バニラ強化の混入は従来どおり拒否。
        assertEquals(
                AlchemyRecipeCatalog.MatchOutcome.BLOCKED_FUGU_MODIFIER,
                AlchemyRecipeCatalog.matchPot(
                                AlchemyRecipeCatalog.BaseSpec.WATER,
                                List.of("nether_wart", "refined:chogath_refined", "gunpowder"))
                        .outcome());

        // ゲート OFF では王殺しレシピは一切成立しない（従来種は不変）。
        AlchemyRecipeCatalog.setBossPotionsEnabled(false);
        assertNotFugu(
                AlchemyRecipeCatalog.matchPot(
                        AlchemyRecipeCatalog.BaseSpec.WATER,
                        List.of("nether_wart", "refined:chogath_refined")),
                PotionKind.BOSS_SLAYER_GUARD);
        assertFugu(
                AlchemyRecipeCatalog.matchPot(
                        AlchemyRecipeCatalog.BaseSpec.WATER, List.of("nether_wart", "amethyst_shard")),
                PotionKind.AMPLIFY);
    }

    @Test
    void catalogGateHidesBossKindsByDefaultAndExposesWhenEnabled() {
        PotionItems items = new PotionItems(null, PotionTuning.defaults());

        YamlConfiguration off = new YamlConfiguration();
        PotionCatalog catalogOff = PotionCatalog.load(off, items);
        assertFalse(catalogOff.bossPotionsEnabled());
        assertFalse(AlchemyRecipeCatalog.isBossPotionsEnabled());
        assertEquals(LEGACY_IDS, catalogOff.kinds());
        assertFalse(catalogOff.shopKinds().contains("boss_slayer_guard"));
        assertFalse(catalogOff.shopKinds().contains("abyss_elixir"));
        assertNull(catalogOff.create("boss_slayer_guard", 1));
        assertNull(catalogOff.create("abyss_elixir", 1));
        assertEquals(0L, catalogOff.price("boss_slayer_guard"));
        for (PotionOffers.Offer offer : catalogOff.offers()) {
            PotionKind kind = PotionKind.byId(offer.kindId());
            if (kind != null && kind.isBossPrep()) {
                assertFalse(offer.enabled(), offer.kindId());
            }
        }

        YamlConfiguration on = new YamlConfiguration();
        on.set("boss-potions.enabled", true);
        PotionCatalog catalogOn = PotionCatalog.load(on, items);
        assertTrue(catalogOn.bossPotionsEnabled());
        assertTrue(AlchemyRecipeCatalog.isBossPotionsEnabled());
        // kinds()/shopKinds() は従来 23 種のまま（王殺しは錬金炉専用・店売りなし）。
        assertEquals(LEGACY_IDS, catalogOn.kinds());
        assertFalse(catalogOn.shopKinds().contains("boss_slayer_purge"));
        assertEquals(0L, catalogOn.price("boss_slayer_purge"));
        for (PotionOffers.Offer offer : catalogOn.offers()) {
            PotionKind kind = PotionKind.byId(offer.kindId());
            if (kind != null && kind.isBossPrep()) {
                assertTrue(offer.enabled(), offer.kindId());
            }
        }
        assertNotNull(PotionKind.byId("boss_slayer_guard"));

        // ON 時は create のゲートを通過する（生成物は単体環境では RegistryAccess 不在で作れないため、
        // 非 null か、環境起因の初期化失敗のどちらかであることを確認し、ゲートで null にならないことを証明する）。
        assertNull(catalogOn.create("boss_slayer_guard", 0));
        boolean gatePassed;
        try {
            gatePassed = catalogOn.create("boss_slayer_guard", 1) != null;
        } catch (Throwable t) {
            gatePassed = mentionsRegistryAccess(t);
        }
        assertTrue(gatePassed, "ON時は boss_slayer_guard の create がゲートで止まらないこと");
    }

    private static boolean mentionsRegistryAccess(Throwable t) {
        for (Throwable cur = t; cur != null; cur = cur.getCause()) {
            String text = cur.getClass().getName() + ": " + String.valueOf(cur.getMessage());
            if (text.contains("RegistryAccess") || text.contains("ExceptionInInitializerError")) {
                return true;
            }
        }
        return false;
    }

    @Test
    void clearingRemovalClearsOnlyPotionKindsOnSpi() {
        RecordingBossPrepService service = new RecordingBossPrepService();
        UUID player = UUID.randomUUID();
        List<BossPrepService.Kind> expected = List.of(
                BossPrepService.Kind.POTION_OFFENSE,
                BossPrepService.Kind.POTION_DEFENSE,
                BossPrepService.Kind.POTION_CLEANSE);

        // milk/discard 経路相当: 解除群に王殺しが含まれる場合、POTION 3 Kind のみ clearKind される。
        assertTrue(BossPotionSpecs.clearBossPrepIfRemoved(
                service, player, List.of(PotionKind.BOSS_SLAYER_GUARD, PotionKind.MAGNET)));
        assertEquals(expected, service.clearedKinds);
        assertEquals(0, service.fullClearCalls);

        // 既存 23 種のみの解除では SPI を呼ばない。
        service.clearedKinds.clear();
        assertFalse(BossPotionSpecs.clearBossPrepIfRemoved(
                service, player, List.of(PotionKind.MAGNET, PotionKind.LOW_GRAVITY)));
        assertTrue(service.clearedKinds.isEmpty());
        assertEquals(0, service.fullClearCalls);

        // finish（期限切れ）経路相当: 単一種でも 3 Kind まとめて解除される。
        assertTrue(BossPotionSpecs.clearBossPrepIfRemoved(
                service, player, List.of(PotionKind.ABYSS_ELIXIR)));
        assertEquals(expected, service.clearedKinds);

        // サービス未登録・不正引数でも例外なく false。
        assertFalse(BossPotionSpecs.clearBossPrep(null, player));
        assertFalse(BossPotionSpecs.clearBossPrep(service, null));
        assertFalse(BossPotionSpecs.clearBossPrepIfRemoved(service, player, null));
        assertFalse(BossPotionSpecs.clearBossPrepIfRemoved(service, player, List.of()));
    }

    @Test
    void concentratedBossPotionDurationIs390Seconds() {
        // 濃縮時は既存仕様（+30%）で 300 秒→390 秒となり、applyFamily へ 390,000ms が渡る計算経路を固定する。
        assertEquals(300, PotionTuning.defaults().durationSeconds(PotionKind.BOSS_SLAYER_GUARD));
        assertEquals(
                390,
                PotionLogic.concentratedDurationSeconds(
                        PotionLogic.defaultDurationSeconds(PotionKind.BOSS_SLAYER_GUARD)));
        RecordingBossPrepService service = new RecordingBossPrepService();
        assertTrue(BossPotionSpecs.applyBossPrep(
                service, UUID.randomUUID(), PotionKind.BOSS_SLAYER_GUARD, 390_000L));
        assertEquals(390_000L, service.lastDuration);
        assertEquals("濃縮：効果時間 +30%（390秒）", PotionTexts.concentratedLore(390));
    }

    @Test
    void drinkAppliesBossPrepViaApplyFamilyWithOnePotionRule() {
        RecordingBossPrepService service = new RecordingBossPrepService();
        UUID player = UUID.randomUUID();

        assertTrue(BossPotionSpecs.applyBossPrep(
                service, player, PotionKind.BOSS_SLAYER_GUARD, BossPotionSpecs.BOSS_DURATION_MILLIS));
        assertEquals(1, service.familyCalls);
        assertEquals(0, service.singleCalls);
        assertEquals(BossPrepService.Family.POTION, service.lastFamily);
        assertEquals(Map.of(BossPrepService.Kind.POTION_DEFENSE, 0.08), service.lastValues);
        assertEquals(300_000L, service.lastDuration);

        // 2 本目（集中）で旧 POTION 効果は全解除され、集中のみが残る（1 本ルール）。
        assertTrue(BossPotionSpecs.applyBossPrep(
                service, player, PotionKind.BOSS_SLAYER_FOCUS, BossPotionSpecs.BOSS_DURATION_MILLIS));
        assertEquals(2, service.familyCalls);
        assertEquals(
                Map.of(BossPrepService.Kind.POTION_OFFENSE, 0.05),
                service.potionFamilyFor(player));

        // 深淵は複合効果を同一 Family で同時適用する。
        assertTrue(BossPotionSpecs.applyBossPrep(
                service, player, PotionKind.ABYSS_ELIXIR, BossPotionSpecs.BOSS_DURATION_MILLIS));
        assertEquals(
                Map.of(BossPrepService.Kind.POTION_DEFENSE, 0.06, BossPrepService.Kind.POTION_OFFENSE, 0.03),
                service.potionFamilyFor(player));

        // サービス未登録・対象外種別・不正引数でも NPE せず false。
        assertFalse(BossPotionSpecs.applyBossPrep(null, player, PotionKind.BOSS_SLAYER_GUARD, 300_000L));
        assertFalse(BossPotionSpecs.applyBossPrep(service, player, PotionKind.MAGNET, 300_000L));
        assertFalse(BossPotionSpecs.applyBossPrep(service, null, PotionKind.BOSS_SLAYER_GUARD, 300_000L));
        assertFalse(BossPotionSpecs.applyBossPrep(service, player, null, 300_000L));
    }

    @Test
    void mysteryBrewPoolExcludesBossKinds() {
        Random rng = new Random(1234L);
        List<PotionKind> all = List.of(PotionKind.values());
        for (int i = 0; i < 100; i++) {
            List<PotionKind> pair = PotionLogic.pickMysteryPair(all, rng);
            assertEquals(2, pair.size());
            for (PotionKind picked : pair) {
                assertFalse(picked.isBossPrep(), picked.id());
                assertNotEquals(PotionKind.MYSTERY_BREW, picked);
            }
        }
        assertTrue(PotionLogic.pickMysteryPair(
                        List.of(PotionKind.BOSS_SLAYER_GUARD, PotionKind.ABYSS_ELIXIR), rng)
                .isEmpty());
    }

    @Test
    void bossPrepMarkerIsStampedOnlyOnBossKinds() {
        // 生成経路（PotionItems.create）は stampBossPrepMarker を呼ぶ。記録用PDCで付与内容を検証する。
        List<Object[]> bossSets = new ArrayList<>();
        assertTrue(BossPotionSpecs.stampBossPrepMarker(
                PotionKind.BOSS_SLAYER_GUARD, recordingPdc(bossSets)));
        assertEquals(1, bossSets.size());
        assertEquals(
                NamespacedKey.fromString("fugu_bosslife:boss_prep_item"), bossSets.get(0)[0]);
        assertEquals(PersistentDataType.BYTE, bossSets.get(0)[1]);
        assertEquals((byte) 1, bossSets.get(0)[2]);

        for (PotionKind boss : List.of(
                PotionKind.BOSS_SLAYER_FOCUS, PotionKind.BOSS_SLAYER_PURGE, PotionKind.ABYSS_ELIXIR)) {
            List<Object[]> sets = new ArrayList<>();
            assertTrue(BossPotionSpecs.stampBossPrepMarker(boss, recordingPdc(sets)), boss.id());
            assertEquals(1, sets.size(), boss.id());
        }

        // 既存23種には付かない。
        List<Object[]> legacySets = new ArrayList<>();
        assertFalse(BossPotionSpecs.stampBossPrepMarker(PotionKind.MAGNET, recordingPdc(legacySets)));
        assertFalse(BossPotionSpecs.stampBossPrepMarker(PotionKind.MYSTERY_BREW, recordingPdc(legacySets)));
        assertTrue(legacySets.isEmpty());
        assertFalse(BossPotionSpecs.stampBossPrepMarker(null, recordingPdc(legacySets)));
        assertFalse(BossPotionSpecs.stampBossPrepMarker(PotionKind.ABYSS_ELIXIR, null));

        // 読み取り側: Byte 1 のみ真。
        assertTrue(BossPotionSpecs.isBossPrepItemPdc(
                bytePdcView(Map.of(BossPotionSpecs.BOSS_PREP_ITEM_KEY, (byte) 1))));
        assertFalse(BossPotionSpecs.isBossPrepItemPdc(bytePdcView(Map.of())));
        assertFalse(BossPotionSpecs.isBossPrepItemPdc(
                bytePdcView(Map.of(BossPotionSpecs.BOSS_PREP_ITEM_KEY, (byte) 0))));
        assertFalse(BossPotionSpecs.isBossPrepItemPdc(null));
    }

    @Test
    void oldBossExpiryDoesNotClearNewerBossEffect() {
        // 判定ヘルパーの単体確認。
        assertFalse(BossPotionSpecs.shouldClearBossPrepOnExpiry(
                PotionKind.BOSS_SLAYER_GUARD, Set.of(PotionKind.BOSS_SLAYER_FOCUS)));
        assertTrue(BossPotionSpecs.shouldClearBossPrepOnExpiry(
                PotionKind.BOSS_SLAYER_GUARD, Set.of(PotionKind.BOSS_SLAYER_GUARD)));
        assertTrue(BossPotionSpecs.shouldClearBossPrepOnExpiry(
                PotionKind.BOSS_SLAYER_GUARD, Set.of(PotionKind.MAGNET)));
        assertTrue(BossPotionSpecs.shouldClearBossPrepOnExpiry(PotionKind.BOSS_SLAYER_GUARD, Set.of()));
        assertTrue(BossPotionSpecs.shouldClearBossPrepOnExpiry(PotionKind.BOSS_SLAYER_GUARD, null));
        assertFalse(BossPotionSpecs.shouldClearBossPrepOnExpiry(
                PotionKind.MAGNET, Set.of(PotionKind.BOSS_SLAYER_GUARD)));
        assertFalse(BossPotionSpecs.shouldClearBossPrepOnExpiry(null, Set.of()));

        // PotionLogic 実経路: 守り(0秒飲用) → 集中(10秒後飲用)。守りの期限切れ時も集中は有効で解除しない。
        PotionLogic logic = new PotionLogic();
        UUID player = UUID.randomUUID();
        logic.drink(player, PotionKind.BOSS_SLAYER_GUARD, 0L);
        logic.drink(player, PotionKind.BOSS_SLAYER_FOCUS, 10_000L);
        assertTrue(logic.has(player, PotionKind.BOSS_SLAYER_GUARD, 20_000L));
        assertTrue(logic.has(player, PotionKind.BOSS_SLAYER_FOCUS, 20_000L));

        List<PotionLogic.Expired> first = logic.expire(300_000L);
        assertEquals(
                List.of(PotionKind.BOSS_SLAYER_GUARD),
                first.stream().map(PotionLogic.Expired::kind).toList());
        Map<PotionKind, Long> activeAfterFirst =
                logic.activeRemainingMillis(player, 300_000L);
        assertTrue(activeAfterFirst.containsKey(PotionKind.BOSS_SLAYER_FOCUS));
        assertFalse(BossPotionSpecs.shouldClearBossPrepOnExpiry(
                PotionKind.BOSS_SLAYER_GUARD, activeAfterFirst.keySet()));

        // 集中の期限切れ時は有効な王殺しが無くなるため解除する。
        List<PotionLogic.Expired> second = logic.expire(310_000L);
        assertEquals(
                List.of(PotionKind.BOSS_SLAYER_FOCUS),
                second.stream().map(PotionLogic.Expired::kind).toList());
        assertTrue(BossPotionSpecs.shouldClearBossPrepOnExpiry(
                PotionKind.BOSS_SLAYER_FOCUS,
                logic.activeRemainingMillis(player, 310_000L).keySet()));

        // 既存23種の期限切れ挙動は不変（MAGNET は従来どおり期限で切れる）。
        UUID legacyPlayer = UUID.randomUUID();
        logic.drink(legacyPlayer, PotionKind.MAGNET, 0L);
        assertEquals(1, logic.expire(60_000L).stream()
                .filter(e -> e.playerId().equals(legacyPlayer))
                .count());
        assertFalse(logic.has(legacyPlayer, PotionKind.MAGNET, 60_000L));
    }

    private static PersistentDataContainer recordingPdc(List<Object[]> sets) {
        return (PersistentDataContainer) Proxy.newProxyInstance(
                PersistentDataContainer.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "set" -> {
                        sets.add(new Object[] {args[0], args[1], args[2]});
                        yield null;
                    }
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "RecordingPdc";
                    default -> null;
                });
    }

    private static PersistentDataContainerView bytePdcView(Map<NamespacedKey, Object> entries) {
        Map<NamespacedKey, Object> copy = new HashMap<>(entries);
        return (PersistentDataContainerView) Proxy.newProxyInstance(
                PersistentDataContainerView.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainerView.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "get" -> {
                        PersistentDataType<?, ?> type = (PersistentDataType<?, ?>) args[1];
                        Object v = copy.get(args[0]);
                        yield v != null && type.getComplexType().isInstance(v) ? v : null;
                    }
                    case "has" -> copy.containsKey(args[0]);
                    case "isEmpty" -> copy.isEmpty();
                    case "getKeys" -> copy.keySet();
                    default -> null;
                });
    }

    private static void assertFugu(AlchemyRecipeCatalog.PotMatch match, PotionKind expected) {
        assertEquals(AlchemyRecipeCatalog.MatchOutcome.FUGU, match.outcome(), expected.id());
        assertEquals(expected, match.fuguKind());
        assertFalse(match.mysteryFallback(), expected.id());
    }

    private static void assertNotFugu(AlchemyRecipeCatalog.PotMatch match, PotionKind unwanted) {
        assertFalse(
                match.outcome() == AlchemyRecipeCatalog.MatchOutcome.FUGU && match.fuguKind() == unwanted,
                "unexpected boss match: " + match);
    }

    private static PersistentDataContainerView pdcView(Map<String, String> refinedValues) {
        NamespacedKey refinedKey = BossPotionSpecs.REFINED_PDC_KEY;
        Map<NamespacedKey, Object> entries = new HashMap<>();
        for (String value : refinedValues.values()) {
            entries.put(refinedKey, value);
        }
        return (PersistentDataContainerView) Proxy.newProxyInstance(
                PersistentDataContainerView.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainerView.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "get" -> {
                        PersistentDataType<?, ?> type = (PersistentDataType<?, ?>) args[1];
                        Object v = entries.get(args[0]);
                        yield v != null && type.getComplexType().isInstance(v) ? v : null;
                    }
                    case "has" -> entries.containsKey(args[0]);
                    case "isEmpty" -> entries.isEmpty();
                    case "getKeys" -> entries.keySet();
                    default -> null;
                });
    }

    /** applyFamily の Family 全解除仕様を模した記録用フェイク（呼出側が applyFamily を使うことの検証用）。 */
    private static final class RecordingBossPrepService implements BossPrepService {
        int familyCalls;
        int singleCalls;
        int fullClearCalls;
        final List<BossPrepService.Kind> clearedKinds = new ArrayList<>();
        BossPrepService.Family lastFamily;
        Map<BossPrepService.Kind, Double> lastValues;
        long lastDuration;
        private final Map<UUID, EnumMap<BossPrepService.Kind, Double>> potionFamily = new HashMap<>();

        Map<BossPrepService.Kind, Double> potionFamilyFor(UUID playerId) {
            EnumMap<BossPrepService.Kind, Double> current = potionFamily.get(playerId);
            return current == null ? Map.of() : Map.copyOf(current);
        }

        @Override
        public boolean apply(UUID playerId, Kind kind, double value, long durationMillis) {
            singleCalls++;
            return false;
        }

        @Override
        public boolean applyFamily(UUID playerId, Family family, Map<Kind, Double> values, long durationMillis) {
            familyCalls++;
            lastFamily = family;
            lastValues = values;
            lastDuration = durationMillis;
            if (family == Family.POTION) {
                EnumMap<BossPrepService.Kind, Double> next = new EnumMap<>(Kind.class);
                next.putAll(values);
                potionFamily.put(playerId, next);
            }
            return true;
        }

        @Override
        public Snapshot snapshot(UUID playerId) {
            return Snapshot.NEUTRAL;
        }

        @Override
        public boolean isActive(UUID playerId, Kind kind) {
            return potionFamilyFor(playerId).containsKey(kind);
        }

        @Override
        public void clear(UUID playerId) {
            fullClearCalls++;
            potionFamily.remove(playerId);
        }

        @Override
        public void clearKind(UUID playerId, Kind kind) {
            clearedKinds.add(kind);
            EnumMap<BossPrepService.Kind, Double> current = potionFamily.get(playerId);
            if (current != null) {
                current.remove(kind);
            }
        }
    }
}
