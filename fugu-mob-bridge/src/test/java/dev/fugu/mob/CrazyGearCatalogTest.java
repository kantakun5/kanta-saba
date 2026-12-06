package dev.fugu.mob;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.meta.ItemMeta;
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

    private static void assertNoCurses(CrazyGearCatalog.GearSpec spec) {
        for (CrazyGearCatalog.EnchantSpec e : spec.enchants()) {
            assertFalse(CrazyGearCatalog.isForbiddenCurse(e.bareKey()));
        }
    }
}
