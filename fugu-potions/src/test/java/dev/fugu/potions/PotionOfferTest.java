package dev.fugu.potions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import dev.fugu.potions.alchemy.AlchemyRecipeCatalog;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class PotionOfferTest {
    @AfterEach
    void resetBossGate() {
        // PotionCatalog.load の静的ゲート副作用をクラス間で残留させない（P2-4）。
        AlchemyRecipeCatalog.setBossPotionsEnabled(false);
    }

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
        assertEquals(27, kinds.length);
        assertEquals(kinds.length, offers.size());
        Set<String> ingredients = new HashSet<>();
        for (int i = 0; i < kinds.length; i++) {
            PotionOffers.Offer offer = offers.get(i);
            assertEquals(kinds[i].id(), offer.kindId());
            assertTrue(offer.enabled());
            if (kinds[i].isBossPrep()) {
                assertEquals(0L, offer.shopPrice(), offer.kindId());
            } else {
                assertTrue(offer.shopPrice() > 0L);
            }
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

    @Test
    void catalogExposes23PotionKindsAnd5000CoinAlchemyFurnaceAsEquipmentOnly() {
        YamlConfiguration cfg = new YamlConfiguration();
        PotionItems items = new PotionItems(null, PotionTuning.defaults());
        PotionCatalog catalog = PotionCatalog.load(cfg, items);

        assertEquals(23, catalog.kinds().size());
        assertFalse(catalog.kinds().contains(PotionCatalog.ALCHEMY_FURNACE_ID));

        // B-238: the furnace was separated from the legacy shop shelf — shopKinds() is
        // potion-only and create() never mints it; price() remains the provider's canonical
        // price source and the equipment path sells it instead (duplication 0).
        List<String> shopKinds = catalog.shopKinds();
        assertEquals(23, shopKinds.size());
        assertFalse(shopKinds.contains(PotionCatalog.ALCHEMY_FURNACE_ID));
        assertEquals(5000L, catalog.price(PotionCatalog.ALCHEMY_FURNACE_ID));
        assertEquals("禁断の錬金炉", catalog.displayName(PotionCatalog.ALCHEMY_FURNACE_ID));
        assertEquals("低重力ポーション", catalog.displayName(PotionKind.LOW_GRAVITY.id()));
        assertNull(catalog.create(PotionCatalog.ALCHEMY_FURNACE_ID, 0));
        assertNull(catalog.create(PotionCatalog.ALCHEMY_FURNACE_ID, 1));
        assertNull(catalog.create(PotionCatalog.ALCHEMY_FURNACE_ID, 100));

        // Custom price and disabled (<=0) behavior
        cfg.set("alchemy.furnace-shop-price", 7777L);
        PotionCatalog customPrice = PotionCatalog.load(cfg, items);
        assertEquals(7777L, customPrice.price(PotionCatalog.ALCHEMY_FURNACE_ID));
        assertEquals(23, customPrice.shopKinds().size());
        assertFalse(customPrice.shopKinds().contains(PotionCatalog.ALCHEMY_FURNACE_ID));

        cfg.set("alchemy.furnace-shop-price", 0L);
        PotionCatalog disabled = PotionCatalog.load(cfg, items);
        assertEquals(0L, disabled.price(PotionCatalog.ALCHEMY_FURNACE_ID));
        assertEquals(23, disabled.shopKinds().size());
        assertFalse(disabled.shopKinds().contains(PotionCatalog.ALCHEMY_FURNACE_ID));
        assertEquals(23, disabled.kinds().size());
        assertNull(disabled.create(PotionCatalog.ALCHEMY_FURNACE_ID, 1));

        cfg.set("alchemy.furnace-shop-price", -100L);
        PotionCatalog negativePrice = PotionCatalog.load(cfg, items);
        assertEquals(0L, negativePrice.price(PotionCatalog.ALCHEMY_FURNACE_ID));
        assertNull(negativePrice.create(PotionCatalog.ALCHEMY_FURNACE_ID, 1));

        // Sell rejection (isFuguItem / isCauldronPdc) catches custom furnace item and rejects plain cauldron
        PersistentDataContainerView furnacePdc = mockPdc(Map.of(PotionItems.ALCHEMY_CAULDRON_KEY, (byte) 1));
        PersistentDataContainerView emptyPdc = mockPdc(Map.of());
        assertTrue(items.isCauldronPdc(furnacePdc));
        assertTrue(items.isFuguItem(Material.CAULDRON, furnacePdc));
        assertFalse(items.isCauldronPdc(emptyPdc));
        assertFalse(items.isFuguItem(Material.CAULDRON, emptyPdc));
        assertFalse(catalog.isFuguPotion(null));
    }

    private static PersistentDataContainerView mockPdc(Map<NamespacedKey, Object> entries) {
        Map<NamespacedKey, Object> copy = new HashMap<>(entries);
        return (PersistentDataContainerView) Proxy.newProxyInstance(
                PersistentDataContainerView.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainerView.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "get" -> {
                        NamespacedKey key = (NamespacedKey) args[0];
                        PersistentDataType<?, ?> type = (PersistentDataType<?, ?>) args[1];
                        Object v = copy.get(key);
                        yield v != null && type.getComplexType().isInstance(v) ? v : null;
                    }
                    case "has" -> copy.containsKey((NamespacedKey) args[0]);
                    case "isEmpty" -> copy.isEmpty();
                    case "getKeys" -> copy.keySet();
                    default -> null;
                });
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
