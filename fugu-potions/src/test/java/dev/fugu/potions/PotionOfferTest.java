package dev.fugu.potions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PotionOfferTest {
    @Test
    void defaultPricesMatchThePlan() {
        assertOffer(PotionKind.AMPLIFY, 600, "amethyst_shard");
        assertOffer(PotionKind.DEALT_UP, 500, "flint");
        assertOffer(PotionKind.LOW_GRAVITY, 150, "feather");
        assertOffer(PotionKind.GROW, 150, "red_mushroom");
        assertOffer(PotionKind.SHRINK, 150, "brown_mushroom");
        assertOffer(PotionKind.FOOD_DOUBLE, 150, "bread");
        assertOffer(PotionKind.FOV_WIDE, 120, "glass_pane");
        assertOffer(PotionKind.FOV_NARROW, 80, "spyglass");
        assertOffer(PotionKind.HIGH_GRAVITY, 80, "iron_ingot");
        assertOffer(PotionKind.TAKEN_UP, 60, "bone");
        assertOffer(PotionKind.FOOD_HALF, 60, "rotten_flesh");
        assertOffer(PotionKind.POOP_SMELL, 50, "cocoa_beans");
        assertOffer(PotionKind.POOP_SLIP, 50, "slime_ball");
        assertOffer(PotionKind.MAGNET, 300, "");
        assertOffer(PotionKind.ORE_SONAR, 450, "");
        assertOffer(PotionKind.MOON_LEAP, 250, "");
        assertOffer(PotionKind.DASH_WIND, 400, "");
        assertOffer(PotionKind.DECOY_CLONE, 500, "");
        assertOffer(PotionKind.RAINBOW_AURA, 200, "");
        assertOffer(PotionKind.TITAN_REACH, 350, "");
        assertOffer(PotionKind.FEATHER_STEP, 350, "");
        assertOffer(PotionKind.DOUBLE_XP, 500, "");
        assertOffer(PotionKind.MYSTERY_BREW, 600, "");
    }

    @Test
    void defaultsCoverEveryKindOnceInEnumOrder() {
        List<PotionOffers.Offer> offers = PotionOffers.defaults();
        PotionKind[] kinds = PotionKind.values();
        assertEquals(23, kinds.length);
        assertEquals(kinds.length, offers.size());
        Set<String> ingredients = new HashSet<>();
        for (int i = 0; i < kinds.length; i++) {
            PotionOffers.Offer offer = offers.get(i);
            assertEquals(kinds[i].id(), offer.kindId());
            assertTrue(offer.enabled());
            assertTrue(offer.shopPrice() > 0L);
            if (i < 13) {
                assertFalse(offer.ingredient().isEmpty(), offer.kindId());
                assertTrue(ingredients.add(offer.ingredient()), offer.ingredient());
            } else {
                assertTrue(offer.ingredient().isEmpty(), offer.kindId());
            }
        }
    }

    @Test
    void ingredientKeysNormalize() {
        assertEquals("amethyst_shard", PotionOffers.ingredientKey("AMETHYST_SHARD"));
        assertEquals("amethyst_shard", PotionOffers.ingredientKey("minecraft:amethyst_shard"));
        assertEquals("amethyst_shard", PotionOffers.ingredientKey(" amethyst_shard "));
        assertNull(PotionOffers.ingredientKey("not a material"));
        assertNull(PotionOffers.ingredientKey(""));
        assertNull(PotionOffers.ingredientKey(null));
    }

    @Test
    void configResourceMatchesDefaults() throws Exception {
        String yml;
        try (InputStream in = PotionOfferTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            assertTrue(in != null);
            yml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        for (PotionOffers.Offer offer : PotionOffers.defaults()) {
            String section = section(yml, offer.kindId());
            assertTrue(section.contains("enabled: true"), offer.kindId());
            assertTrue(section.contains("shop-price: " + offer.shopPrice()), offer.kindId());
            assertTrue(section.contains("brew-ingredient: " + offer.ingredient()), offer.kindId());
        }
    }

    @Test
    void vanillaModifiersAreRejectedOnlyOnFuguPotions() {
        for (String modifier :
                List.of(
                        "GUNPOWDER",
                        "gunpowder",
                        "minecraft:gunpowder",
                        "DRAGON_BREATH",
                        "minecraft:dragon_breath",
                        "REDSTONE",
                        "redstone",
                        "GLOWSTONE_DUST",
                        "glowstone_dust",
                        "FERMENTED_SPIDER_EYE",
                        "fermented_spider_eye")) {
            assertTrue(PotionBrewRules.blocksVanillaModifier(true, modifier), modifier);
            assertFalse(PotionBrewRules.blocksVanillaModifier(false, modifier), modifier);
        }
        for (String allowed :
                List.of(
                        "amethyst_shard",
                        "feather",
                        "iron_ingot",
                        "brown_mushroom",
                        "red_mushroom",
                        "flint",
                        "bone",
                        "bread",
                        "rotten_flesh",
                        "cocoa_beans",
                        "slime_ball",
                        "glass_pane",
                        "spyglass",
                        "blaze_powder",
                        "nether_wart",
                        "glowstone",
                        "spider_eye",
                        "")) {
            assertFalse(PotionBrewRules.blocksVanillaModifier(true, allowed), allowed);
        }
        assertFalse(PotionBrewRules.blocksVanillaModifier(true, null));
    }

    @Test
    void recipeIngredientsAreNotVanillaModifiers() {
        for (PotionOffers.Offer offer : PotionOffers.defaults()) {
            assertFalse(
                    PotionBrewRules.blocksVanillaModifier(true, offer.ingredient()), offer.kindId());
        }
    }

    private static void assertOffer(PotionKind kind, long price, String ingredient) {
        PotionOffers.Offer offer = null;
        for (PotionOffers.Offer candidate : PotionOffers.defaults()) {
            if (candidate.kindId().equals(kind.id())) {
                offer = candidate;
                break;
            }
        }
        assertTrue(offer != null, kind.id());
        assertEquals(price, offer.shopPrice(), kind.id());
        assertEquals(ingredient, offer.ingredient(), kind.id());
        assertTrue(offer.enabled(), kind.id());
    }

    private static String section(String yml, String id) {
        String header = "\n  " + id + ":";
        int start = yml.indexOf(header);
        assertTrue(start >= 0, id);
        int end = yml.length();
        int cursor = start + header.length();
        while (cursor < yml.length()) {
            int nl = yml.indexOf('\n', cursor);
            if (nl < 0 || nl + 3 >= yml.length()) {
                break;
            }
            if (yml.charAt(nl + 1) == ' ' && yml.charAt(nl + 2) == ' ' && yml.charAt(nl + 3) != ' ') {
                end = nl;
                break;
            }
            cursor = nl + 1;
        }
        return yml.substring(start, end);
    }
}
