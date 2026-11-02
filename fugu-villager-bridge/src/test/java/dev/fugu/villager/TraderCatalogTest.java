package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TraderCatalogTest {
    @TempDir Path temp;

    @Test
    void parsesAllEightTraders() throws Exception {
        List<TraderDefinition> traders = load();
        assertEquals(8, traders.size());
        Map<String, TraderDefinition> byId =
                traders.stream()
                        .collect(Collectors.toMap(TraderDefinition::id, Function.identity()));
        assertTrue(byId.keySet().containsAll(List.of(
                "weapons", "armor", "food", "potion", "ores", "magic", "blocks", "blackmarket")));
        assertEquals(17, byId.get("weapons").items().size());
        assertEquals(20, byId.get("armor").items().size());
        assertEquals(20, byId.get("food").items().size());
        assertEquals(23, byId.get("potion").items().size());
        assertEquals(20, byId.get("ores").items().size());
        assertEquals(23, byId.get("magic").items().size());
        assertEquals(24, byId.get("blocks").items().size());
        assertEquals(18, byId.get("blackmarket").items().size());
        for (TraderDefinition def : traders) {
            long base =
                    def.items().stream().filter(item -> item.minTier() == 0).count();
            assertTrue(base >= 8, () -> def.id() + " base items=" + base);
            if (!def.buybackAll()) {
                assertTrue(
                        def.buyback().size() >= 4,
                        () -> def.id() + " buyback=" + def.buyback().size());
            }
        }
        assertTrue(byId.get("blackmarket").buybackAll());
        assertEquals(0, byId.get("blackmarket").buyback().size());
        for (String id : List.of("weapons", "armor", "food", "potion", "ores", "magic", "blocks")) {
            assertTrue(!byId.get(id).buybackAll(), id + " must keep a curated buyback");
        }
        assertEquals(6, byId.get("weapons").buyback().size());
        assertEquals(4, byId.get("armor").buyback().size());
        assertEquals(10, byId.get("food").buyback().size());
        assertEquals(9, byId.get("potion").buyback().size());
        assertEquals(10, byId.get("ores").buyback().size());
        assertEquals(8, byId.get("magic").buyback().size());
        assertEquals(9, byId.get("blocks").buyback().size());
        assertEquals(
                org.bukkit.Material.WHEAT,
                byId.get("food").buyback().get(0).material());
        assertEquals("武器屋 ガルド", byId.get("weapons").displayName());
        assertEquals(1.25, byId.get("weapons").priceMultiplier(), 1e-9);
        assertEquals(1, byId.get("weapons").deliveries().size());
        assertEquals("iron_for_blades", byId.get("weapons").deliveries().get(0).key());
        assertEquals(2, byId.get("weapons").deliveries().get(0).bonuses().size());
        assertEquals(
                4,
                byId.get("weapons").items().stream()
                        .filter(item -> item.material() == org.bukkit.Material.NETHERITE_SWORD)
                        .findFirst()
                        .orElseThrow()
                        .minTier());
    }

    @Test
    void parsesPotionAndEnchantedBookFields() throws Exception {
        Map<String, TraderDefinition> byId =
                load().stream()
                        .collect(Collectors.toMap(TraderDefinition::id, Function.identity()));
        TraderItem healing =
                byId.get("potion").items().stream()
                        .filter(item -> "HEALING".equals(item.potionType()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(150_000L, healing.priceMinor());
        TraderItem sharpness =
                byId.get("magic").items().stream()
                        .filter(item -> "sharpness".equals(item.enchantment()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(3, sharpness.enchantmentLevel());
        assertEquals(1_200_000L, sharpness.priceMinor());
        TraderItem elytra =
                byId.get("blackmarket").items().stream()
                        .filter(item -> item.material() == org.bukkit.Material.ELYTRA)
                        .findFirst()
                        .orElseThrow();
        assertEquals(5_000_000L, elytra.priceMinor());
        assertEquals(1, elytra.stock());
    }

    @Test
    void priceUsesCeilAndExplicitOverride() {
        assertEquals(1250L, TraderCatalog.priceMinor(1000L, 1.25, null));
        assertEquals(127L, TraderCatalog.priceMinor(101L, 1.25, null));
        assertEquals(500L, TraderCatalog.priceMinor(1000L, 1.25, 500L));
        assertEquals(1L, TraderCatalog.priceMinor(0L, 1.25, null));
        assertEquals(1200L, TraderCatalog.priceMinor(1000L, 1.25, null, 400));
        assertEquals(480L, TraderCatalog.priceMinor(1000L, 1.25, 500L, 400));
    }

    @Test
    void progressionDefaultsMatchApprovedNumbers() {
        TraderProgression progression = TraderProgression.defaults();
        assertEquals(0, progression.tier(0));
        assertEquals(1, progression.tier(20));
        assertEquals(2, progression.tier(60));
        assertEquals(3, progression.tier(140));
        assertEquals(4, progression.tier(300));
        assertEquals(0, progression.discountBps(0));
        assertEquals(800, progression.discountBps(4));
        assertEquals(1, progression.purchaseLimit(0));
        assertEquals(5, progression.purchaseLimit(4));
        assertEquals(8_000, progression.sellRateBps());
        assertEquals(1, progression.sellRepPerSale());
        assertEquals(5, progression.sellRepDailyCap());
    }

    @Test
    void sellPriceUsesConfiguredSpread() {
        assertEquals(1_000L, TraderCatalog.sellMinor(1_250L, 8_000));
        assertEquals(0L, TraderCatalog.sellMinor(1L, 8_000));
        assertEquals(0L, TraderCatalog.sellMinor(0L, 8_000));
        assertEquals(1_250L, TraderCatalog.sellMinor(1_250L, 10_000));
        assertEquals(1_250L, TraderCatalog.sellMinor(1_250L, 20_000));
    }

    private List<TraderDefinition> load() throws Exception {
        Path file = temp.resolve("traders.yml");
        try (InputStream in = getClass().getResourceAsStream("/traders.yml")) {
            assertNotNull(in, "traders.yml resource");
            Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file.toFile());
        ConfigurationSection root = yaml.getConfigurationSection("traders");
        assertNotNull(root, "traders section");
        return TraderCatalog.parse(
                root,
                TraderProgression.defaults(),
                null,
                Logger.getLogger("TraderCatalogTest"));
    }
}
