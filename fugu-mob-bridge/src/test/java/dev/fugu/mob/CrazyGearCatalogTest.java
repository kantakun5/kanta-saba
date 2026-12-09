package dev.fugu.mob;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

class CrazyGearCatalogTest {
    @Test
    void singleTierLevelsCurioRateAndZeroCurses() {
        SplittableRandom rng = new SplittableRandom(12345L);
        int curios = 0;
        int surges = 0;
        int total = 1000;
        for (int i = 0; i < total; i++) {
            CrazyGearCatalog.GearSpec spec =
                    CrazyGearCatalog.rollSpec(CrazyGearCatalog.Tier.SINGLE, null, rng);
            int primaryLv = spec.enchants().get(0).level();
            boolean inNormal = primaryLv >= 30 && primaryLv <= 180;
            boolean inSurge = primaryLv >= 200 && primaryLv <= 450;
            assertTrue(inNormal || inSurge, "Unexpected SINGLE lv=" + primaryLv);
            if (inSurge) {
                surges++;
            }
            if (spec.curio()) {
                curios++;
            }
            assertNoCurses(spec);
        }
        assertTrue(curios > 150 && curios < 250, "Curio rate should be ~20%, got " + curios);
        assertTrue(surges > 20 && surges < 90, "Surge rate should be ~5%, got " + surges);
    }

    @Test
    void packBossTierBoundsAndMultiEnchants() {
        SplittableRandom rng = new SplittableRandom(77L);
        for (int i = 0; i < 300; i++) {
            CrazyGearCatalog.GearSpec spec =
                    CrazyGearCatalog.rollSpec(CrazyGearCatalog.Tier.PACK_BOSS, null, rng);
            int primaryLv = spec.enchants().get(0).level();
            assertTrue(
                    (primaryLv >= 150 && primaryLv <= 500)
                            || (primaryLv >= 600 && primaryLv <= 900),
                    "Unexpected PACK_BOSS lv=" + primaryLv);
            assertTrue(spec.enchants().size() >= 2 && spec.enchants().size() <= 3);
            assertTrue(spec.legacyName().contains("頭目"));
            assertNoCurses(spec);
        }
    }

    @Test
    void huntBossThemesAndLevelBounds() {
        SplittableRandom rng = new SplittableRandom(99L);
        for (int i = 0; i < 200; i++) {
            CrazyGearCatalog.GearSpec chogath =
                    CrazyGearCatalog.rollSpec(CrazyGearCatalog.Tier.HUNT_BOSS, "chogath", rng);
            int lv1 = chogath.enchants().get(0).level();
            assertTrue((lv1 >= 350 && lv1 <= 1000) || (lv1 >= 1100 && lv1 <= 1500));
            assertTrue(chogath.legacyName().contains("チョガス"));
            assertTrue(chogath.enchants().size() >= 2 && chogath.enchants().size() <= 3);
            assertNoCurses(chogath);

            CrazyGearCatalog.GearSpec nikillum =
                    CrazyGearCatalog.rollSpec(CrazyGearCatalog.Tier.HUNT_BOSS, "nikillum", rng);
            int lv2 = nikillum.enchants().get(0).level();
            assertTrue((lv2 >= 350 && lv2 <= 1000) || (lv2 >= 1100 && lv2 <= 1500));
            assertTrue(nikillum.legacyName().contains("ニッキルム"));
            assertNoCurses(nikillum);
        }
    }

    @Test
    void rgbMythicReachesUpTo2048AndNeverCurses() {
        SplittableRandom rng = new SplittableRandom(2048L);
        Set<String> seenNames = new HashSet<>();
        for (int i = 0; i < 300; i++) {
            CrazyGearCatalog.GearSpec spec =
                    CrazyGearCatalog.rollSpec(CrazyGearCatalog.Tier.RGB_MYTHIC, null, rng);
            int primaryLv = spec.enchants().get(0).level();
            assertTrue(primaryLv >= 1200 && primaryLv <= 2048, "Unexpected RGB lv=" + primaryLv);
            assertTrue(spec.enchants().size() >= 2 && spec.enchants().size() <= 3);
            assertTrue(
                    spec.legacyName().startsWith("§c§lR§a§lG§b§lB "),
                    "RGB_MYTHIC must use Red-Green-Blue prefix, got: " + spec.legacyName());
            seenNames.add(spec.legacyName());
            assertNoCurses(spec);
        }
        assertEquals(5, seenNames.size(), "Expected all 5 RGB_MYTHIC variants to be rolled");
    }

    @Test
    void loreUsesNaturalEconomyLabelWithoutLeakingPdcKey() {
        SplittableRandom rng = new SplittableRandom(31415L);
        for (CrazyGearCatalog.Tier tier : CrazyGearCatalog.Tier.values()) {
            for (int i = 0; i < 20; i++) {
                CrazyGearCatalog.GearSpec spec = CrazyGearCatalog.rollSpec(tier, "chogath", rng);
                List<String> lore = CrazyGearCatalog.buildLoreLegacyLines(spec);
                assertEquals("§8[経済保護・査定対象外]", lore.get(lore.size() - 1));
                for (String line : lore) {
                    assertFalse(line.contains("gacha_prize"), "Internal PDC key leaked in lore: " + line);
                    assertFalse(line.contains("非売タグ"), "Raw tag wording leaked in lore: " + line);
                }
                boolean hasHighEnchant = spec.enchants().stream().anyMatch(e -> e.level() > 255);
                if (hasHighEnchant) {
                    assertTrue(
                            lore.stream().anyMatch(line -> line.contains("§6(2048LV)")),
                            "Expected 2048LV indicator in lore for >255 enchant");
                }
            }
        }
    }

    @Test
    void applyItemFlagsHidesVanillaEnchants() {
        List<ItemFlag> captured = new ArrayList<>();
        ItemMeta proxyMeta =
                (ItemMeta)
                        Proxy.newProxyInstance(
                                ItemMeta.class.getClassLoader(),
                                new Class<?>[] {ItemMeta.class},
                                (proxy, method, args) -> {
                                    if ("addItemFlags".equals(method.getName()) && args != null && args.length == 1) {
                                        ItemFlag[] flags = (ItemFlag[]) args[0];
                                        captured.addAll(Arrays.asList(flags));
                                    }
                                    return null;
                                });
        CrazyGearCatalog.applyItemFlags(proxyMeta);
        assertTrue(
                captured.contains(ItemFlag.HIDE_ENCHANTS),
                "CrazyGearCatalog must apply HIDE_ENCHANTS so >10 levels do not render raw keys");
    }

    @Test
    void pdcKeyAndCurseFilterHelpers() {
        assertEquals(
                "fugu:enchant_true_sharpness",
                CrazyGearCatalog.trueEnchantPdcKeyName("minecraft:sharpness"));
        assertEquals(
                "fugu:enchant_true_power",
                CrazyGearCatalog.trueEnchantPdcKeyName("power"));
        assertTrue(CrazyGearCatalog.isForbiddenCurse("binding_curse"));
        assertTrue(CrazyGearCatalog.isForbiddenCurse("minecraft:vanishing_curse"));
        assertFalse(CrazyGearCatalog.isForbiddenCurse("sharpness"));
        assertEquals("fugu:crazy_drop_gear", CrazyGearCatalog.CRAZY_GEAR_PDC_KEY);
        assertEquals("fugu:gacha_prize", CrazyGearCatalog.GACHA_PRIZE_PDC_KEY);
    }

    @Test
    void singleTicketRarityDistributionMatchesWeights() {
        SplittableRandom rng = new SplittableRandom(555L);
        int dirt = 0;
        int poteto = 0;
        int common = 0;
        int uncommon = 0;
        int rare = 0;
        int trials = 10_000;
        for (int i = 0; i < trials; i++) {
            String r = CrazyMobDropListener.rollSingleTicketRarity(rng);
            switch (r) {
                case "DIRT" -> dirt++;
                case "POTETO" -> poteto++;
                case "COMMON" -> common++;
                case "UNCOMMON" -> uncommon++;
                case "RARE" -> rare++;
                default -> throw new AssertionError("Unexpected rarity: " + r);
            }
        }
        assertTrue(dirt > 4200 && dirt < 4800);
        assertTrue(poteto > 2700 && poteto < 3300);
        assertTrue(common > 1200 && common < 1800);
        assertTrue(uncommon > 600 && uncommon < 1000);
        assertTrue(rare > 100 && rare < 350);
    }

    @Test
    void ignisRexAndGlaciesMechHuntBossSignatureGear() {
        SplittableRandom rng = new SplittableRandom(190L);
        Set<String> ignisNames = new HashSet<>();
        Set<String> glaciesNames = new HashSet<>();
        int ignisNormalBounds = 0;
        int glaciesNormalBounds = 0;

        for (int i = 0; i < 200; i++) {
            String ignisHint = (i % 2 == 0) ? "ignis_rex" : "IGNIS";
            CrazyGearCatalog.GearSpec ignis =
                    CrazyGearCatalog.rollSpec(CrazyGearCatalog.Tier.HUNT_BOSS, ignisHint, rng);
            assertHuntBossInvariants(ignis);
            int lv1 = ignis.enchants().get(0).level();
            if (lv1 >= 350 && lv1 <= 1000) {
                ignisNormalBounds++;
            }
            ignisNames.add(ignis.legacyName());
            if (ignis.legacyName().equals("§c§l紅蓮竜帝の灼熱大剣")) {
                assertEquals(Material.NETHERITE_SWORD, ignis.material());
                assertEquals(
                        Set.of("sharpness", "fire_aspect", "looting", "unbreaking"),
                        enchantKeys(ignis));
            } else {
                assertEquals("§c§l紅蓮竜帝の炎殻胸当て", ignis.legacyName());
                assertEquals(Material.NETHERITE_CHESTPLATE, ignis.material());
                assertEquals(
                        Set.of("fire_protection", "protection", "unbreaking"),
                        enchantKeys(ignis));
            }

            String glaciesHint = (i % 2 == 0) ? "glacies_mech" : "GLACIES";
            CrazyGearCatalog.GearSpec glacies =
                    CrazyGearCatalog.rollSpec(CrazyGearCatalog.Tier.HUNT_BOSS, glaciesHint, rng);
            assertHuntBossInvariants(glacies);
            int lv2 = glacies.enchants().get(0).level();
            if (lv2 >= 350 && lv2 <= 1000) {
                glaciesNormalBounds++;
            }
            glaciesNames.add(glacies.legacyName());
            if (glacies.legacyName().equals("§b§l氷結機神の零度大斧")) {
                assertEquals(Material.NETHERITE_AXE, glacies.material());
                assertEquals(
                        Set.of("sharpness", "efficiency", "unbreaking"),
                        enchantKeys(glacies));
            } else {
                assertEquals("§b§l氷結機神の凍晶弓", glacies.legacyName());
                assertEquals(Material.BOW, glacies.material());
                assertEquals(
                        Set.of("power", "punch", "infinity", "unbreaking"),
                        enchantKeys(glacies));
            }
        }

        assertEquals(Set.of("§c§l紅蓮竜帝の灼熱大剣", "§c§l紅蓮竜帝の炎殻胸当て"), ignisNames);
        assertEquals(Set.of("§b§l氷結機神の零度大斧", "§b§l氷結機神の凍晶弓"), glaciesNames);
        assertTrue(ignisNormalBounds > 140, "Expected ~88% Lv350-1000 rolls, got " + ignisNormalBounds);
        assertTrue(glaciesNormalBounds > 140, "Expected ~88% Lv350-1000 rolls, got " + glaciesNormalBounds);
        assertEquals("火炎耐性", CrazyGearCatalog.enchantJa("fire_protection"));
        assertEquals("無限", CrazyGearCatalog.enchantJa("infinity"));
    }

    @Test
    void huntBossNullThemeRollsAllFourBosses() {
        SplittableRandom rng = new SplittableRandom(1904L);
        boolean sawChogath = false;
        boolean sawNikillum = false;
        boolean sawIgnis = false;
        boolean sawGlacies = false;
        for (int i = 0; i < 200; i++) {
            CrazyGearCatalog.GearSpec spec =
                    CrazyGearCatalog.rollSpec(CrazyGearCatalog.Tier.HUNT_BOSS, null, rng);
            assertHuntBossInvariants(spec);
            if (spec.legacyName().contains("チョガス")) sawChogath = true;
            if (spec.legacyName().contains("ニッキルム")) sawNikillum = true;
            if (spec.legacyName().contains("紅蓮竜帝")) sawIgnis = true;
            if (spec.legacyName().contains("氷結機神")) sawGlacies = true;
        }
        assertTrue(sawChogath && sawNikillum && sawIgnis && sawGlacies);
    }

    @Test
    void newHuntBossItemsCarryGachaPrizePdc2048LvAndHideEnchants() {
        SplittableRandom rng = new SplittableRandom(2026L);
        Map<String, CrazyGearCatalog.GearSpec> samples = new HashMap<>();
        for (int i = 0; i < 100 && samples.size() < 4; i++) {
            CrazyGearCatalog.GearSpec ignis =
                    CrazyGearCatalog.rollSpec(CrazyGearCatalog.Tier.HUNT_BOSS, "ignis_rex", rng);
            samples.putIfAbsent(ignis.legacyName(), ignis);
            CrazyGearCatalog.GearSpec glacies =
                    CrazyGearCatalog.rollSpec(CrazyGearCatalog.Tier.HUNT_BOSS, "glacies_mech", rng);
            samples.putIfAbsent(glacies.legacyName(), glacies);
        }
        assertEquals(4, samples.size(), "Expected all 4 new HUNT_BOSS signature items");

        for (CrazyGearCatalog.GearSpec spec : samples.values()) {
            Map<String, Object> pdcValues = new HashMap<>();
            List<ItemFlag> flags = new ArrayList<>();
            Map<String, Integer> clampedEnchants = new HashMap<>();
            PersistentDataContainer pdcProxy =
                    (PersistentDataContainer)
                            Proxy.newProxyInstance(
                                    PersistentDataContainer.class.getClassLoader(),
                                    new Class<?>[] {PersistentDataContainer.class},
                                    (proxy, method, args) -> {
                                        if ("set".equals(method.getName()) && args != null && args.length == 3) {
                                            pdcValues.put(((NamespacedKey) args[0]).toString(), args[2]);
                                        }
                                        return null;
                                    });
            ItemMeta metaProxy =
                    (ItemMeta)
                            Proxy.newProxyInstance(
                                    ItemMeta.class.getClassLoader(),
                                    new Class<?>[] {ItemMeta.class},
                                    (proxy, method, args) -> {
                                        if ("getPersistentDataContainer".equals(method.getName())) {
                                            return pdcProxy;
                                        }
                                        if ("addItemFlags".equals(method.getName()) && args != null && args.length == 1) {
                                            flags.addAll(Arrays.asList((ItemFlag[]) args[0]));
                                        }
                                        return null;
                                    });

            CrazyGearCatalog.applyGearMeta(
                    metaProxy,
                    spec,
                    (meta, bareKey, clamped) -> {
                        assertTrue(CrazyGearCatalog.isSupportedEnchantKey(bareKey));
                        clampedEnchants.put(bareKey, clamped);
                        return "minecraft:" + bareKey;
                    });

            assertEquals((byte) 1, pdcValues.get(CrazyGearCatalog.GACHA_PRIZE_PDC_KEY));
            assertEquals("hunt_boss", pdcValues.get(CrazyGearCatalog.CRAZY_GEAR_PDC_KEY));
            CrazyGearCatalog.EnchantSpec primary = spec.enchants().get(0);
            assertEquals(primary.level(), pdcValues.get("fugu:enchant_true_level"));
            assertEquals("minecraft:" + primary.bareKey(), pdcValues.get("fugu:enchant_true_key"));
            assertEquals(
                    primary.level(),
                    pdcValues.get(CrazyGearCatalog.trueEnchantPdcKeyName(primary.bareKey())));
            assertEquals(spec.enchants().size(), clampedEnchants.size());
            for (int clamped : clampedEnchants.values()) {
                assertTrue(clamped >= 1 && clamped <= 255);
            }
            assertTrue(flags.contains(ItemFlag.HIDE_ENCHANTS));
            assertNoCurses(spec);
        }
    }

    @Test
    void ashvaldHuntBossSignatureGearConformsToPdcAndNoCurses() {
        SplittableRandom rng = new SplittableRandom(209L);
        Set<String> names = new HashSet<>();
        Map<String, CrazyGearCatalog.GearSpec> samples = new HashMap<>();
        String[] hints = {"ashvald", "ASH", "アシュヴァルド", "灰燼"};

        for (int i = 0; i < 120; i++) {
            CrazyGearCatalog.GearSpec spec =
                    CrazyGearCatalog.rollSpec(CrazyGearCatalog.Tier.HUNT_BOSS, hints[i % hints.length], rng);
            assertHuntBossInvariants(spec);
            names.add(spec.legacyName());
            samples.putIfAbsent(spec.legacyName(), spec);
            if (spec.legacyName().equals("§4§l灰燼の大剣《アシュヴァルド》")) {
                assertEquals(Material.NETHERITE_SWORD, spec.material());
                assertEquals(
                        Set.of("sharpness", "sweeping_edge", "fire_aspect", "unbreaking"),
                        enchantKeys(spec));
            } else {
                assertEquals("§4§l黒鉄覇王の戦兜", spec.legacyName());
                assertEquals(Material.NETHERITE_HELMET, spec.material());
                assertEquals(
                        Set.of("protection", "fire_protection", "unbreaking"),
                        enchantKeys(spec));
            }
        }
        assertEquals(Set.of("§4§l灰燼の大剣《アシュヴァルド》", "§4§l黒鉄覇王の戦兜"), names);

        for (CrazyGearCatalog.GearSpec spec : samples.values()) {
            Map<String, Object> pdcValues = new HashMap<>();
            List<ItemFlag> flags = new ArrayList<>();
            PersistentDataContainer pdcProxy =
                    (PersistentDataContainer)
                            Proxy.newProxyInstance(
                                    PersistentDataContainer.class.getClassLoader(),
                                    new Class<?>[] {PersistentDataContainer.class},
                                    (proxy, method, args) -> {
                                        if ("set".equals(method.getName()) && args != null && args.length == 3) {
                                            pdcValues.put(((NamespacedKey) args[0]).toString(), args[2]);
                                        }
                                        return null;
                                    });
            ItemMeta metaProxy =
                    (ItemMeta)
                            Proxy.newProxyInstance(
                                    ItemMeta.class.getClassLoader(),
                                    new Class<?>[] {ItemMeta.class},
                                    (proxy, method, args) -> {
                                        if ("getPersistentDataContainer".equals(method.getName())) {
                                            return pdcProxy;
                                        }
                                        if ("addItemFlags".equals(method.getName()) && args != null && args.length == 1) {
                                            flags.addAll(Arrays.asList((ItemFlag[]) args[0]));
                                        }
                                        return null;
                                    });
            CrazyGearCatalog.applyGearMeta(
                    metaProxy,
                    spec,
                    (meta, bareKey, clamped) -> {
                        assertTrue(CrazyGearCatalog.isSupportedEnchantKey(bareKey));
                        return "minecraft:" + bareKey;
                    });
            assertEquals((byte) 1, pdcValues.get(CrazyGearCatalog.GACHA_PRIZE_PDC_KEY));
            assertEquals("hunt_boss", pdcValues.get(CrazyGearCatalog.CRAZY_GEAR_PDC_KEY));
            assertTrue(flags.contains(ItemFlag.HIDE_ENCHANTS));
            assertNoCurses(spec);
        }
    }

    private static void assertHuntBossInvariants(CrazyGearCatalog.GearSpec spec) {
        assertEquals(CrazyGearCatalog.Tier.HUNT_BOSS, spec.tier());
        assertFalse(spec.curio());
        int primaryLv = spec.enchants().get(0).level();
        assertTrue(
                (primaryLv >= 350 && primaryLv <= 1000)
                        || (primaryLv >= 1100 && primaryLv <= 1500),
                "Unexpected HUNT_BOSS lv=" + primaryLv);
        for (CrazyGearCatalog.EnchantSpec e : spec.enchants()) {
            assertTrue(CrazyGearCatalog.isSupportedEnchantKey(e.bareKey()), "Unsupported: " + e.bareKey());
            assertTrue(e.level() >= 1 && e.level() <= 2048);
        }
        assertNoCurses(spec);
        List<String> lore = CrazyGearCatalog.buildLoreLegacyLines(spec);
        assertEquals("§6§l[ハントボス専用装備]", lore.get(0));
        assertEquals("§8[経済保護・査定対象外]", lore.get(lore.size() - 1));
        assertTrue(lore.stream().anyMatch(line -> line.contains("§6(2048LV)")));
    }

    private static Set<String> enchantKeys(CrazyGearCatalog.GearSpec spec) {
        Set<String> keys = new HashSet<>();
        for (CrazyGearCatalog.EnchantSpec e : spec.enchants()) {
            keys.add(e.bareKey());
        }
        return keys;
    }

    private static void assertNoCurses(CrazyGearCatalog.GearSpec spec) {
        for (CrazyGearCatalog.EnchantSpec e : spec.enchants()) {
            assertFalse(CrazyGearCatalog.isForbiddenCurse(e.bareKey()));
        }
    }
}
