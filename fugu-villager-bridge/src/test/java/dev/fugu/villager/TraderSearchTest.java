package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TraderSearchTest {
    private static final List<String> POTION_KINDS =
            List.of(
                    "amplify",
                    "low_gravity",
                    "high_gravity",
                    "shrink",
                    "grow",
                    "dealt_up",
                    "taken_up",
                    "food_double",
                    "food_half",
                    "poop_smell",
                    "poop_slip",
                    "fov_wide",
                    "fov_narrow");

    @TempDir Path temp;

    @Test
    void searchesByJapaneseAliasAcrossAllTraders() throws Exception {
        List<TraderDefinition> traders = loadTraders();

        List<TraderSearch.Result> diamond =
                TraderSearch.search(traders, POTION_KINDS, FunctionIdentity(), "ダイヤ");
        assertTrue(
                diamond.stream()
                        .anyMatch(
                                r ->
                                        r.item() != null
                                                && r.item().material() == Material.DIAMOND));

        List<TraderSearch.Result> wheat =
                TraderSearch.search(traders, POTION_KINDS, FunctionIdentity(), "小麦");
        assertTrue(
                wheat.stream()
                        .anyMatch(
                                r ->
                                        "food".equals(r.trader().id())
                                                && r.item() != null
                                                && r.item().material() == Material.WHEAT));

        List<TraderSearch.Result> bag =
                TraderSearch.search(traders, POTION_KINDS, FunctionIdentity(), "バックパック");
        assertTrue(
                bag.stream()
                        .anyMatch(
                                r ->
                                        "general".equals(r.trader().id())
                                                && r.item() != null
                                                && r.item().isBag()));

        List<TraderSearch.Result> potion =
                TraderSearch.search(traders, POTION_KINDS, FunctionIdentity(), "効果2倍");
        assertTrue(
                potion.stream()
                        .anyMatch(
                                r ->
                                        "potion".equals(r.trader().id())
                                                && "amplify".equals(r.potionKindId())));

        List<TraderSearch.Result> mending =
                TraderSearch.search(traders, POTION_KINDS, FunctionIdentity(), "修繕");
        assertTrue(
                mending.stream()
                        .anyMatch(
                                r ->
                                        "magic".equals(r.trader().id())
                                                && r.item() != null
                                                && "mending".equals(r.item().enchantment())));
    }

    @Test
    void searchesByMaterialNameAndTraderNameOrGenre() throws Exception {
        List<TraderDefinition> traders = loadTraders();

        List<TraderSearch.Result> shulker =
                TraderSearch.search(traders, POTION_KINDS, FunctionIdentity(), "shulker_shell");
        assertTrue(
                shulker.stream()
                        .anyMatch(
                                r ->
                                        "general".equals(r.trader().id())
                                                && r.item() != null
                                                && r.item().material() == Material.SHULKER_SHELL));

        List<TraderSearch.Result> traveler =
                TraderSearch.search(traders, POTION_KINDS, FunctionIdentity(), "旅商人");
        assertFalse(traveler.isEmpty());
        assertTrue(traveler.stream().allMatch(r -> "general".equals(r.trader().id())));

        List<TraderSearch.Result> pokke =
                TraderSearch.search(traders, POTION_KINDS, FunctionIdentity(), "ポッケ");
        assertFalse(pokke.isEmpty());
        assertTrue(pokke.stream().allMatch(r -> "general".equals(r.trader().id())));

        List<TraderSearch.Result> potionShop =
                TraderSearch.search(traders, POTION_KINDS, FunctionIdentity(), "薬屋");
        assertTrue(potionShop.stream().anyMatch(TraderSearch.Result::isPotion));
    }

    @Test
    void coversAllTwentyFiveMigratedShopMaterials() throws Exception {
        List<TraderDefinition> traders = loadTraders();
        Set<Material> migrated =
                Set.of(
                        Material.REDSTONE_BLOCK,
                        Material.WHEAT,
                        Material.POTATO,
                        Material.SUGAR_CANE,
                        Material.PUMPKIN,
                        Material.BEEF,
                        Material.PORKCHOP,
                        Material.CHICKEN,
                        Material.COBBLESTONE,
                        Material.OAK_PLANKS,
                        Material.NETHERRACK,
                        Material.END_STONE,
                        Material.STRING,
                        Material.LEATHER,
                        Material.BONE,
                        Material.ROTTEN_FLESH,
                        Material.FEATHER,
                        Material.SPIDER_EYE,
                        Material.SLIME_BALL,
                        Material.GLOWSTONE,
                        Material.NETHER_BRICK,
                        Material.NETHER_WART,
                        Material.SOUL_SAND,
                        Material.POPPED_CHORUS_FRUIT,
                        Material.SHULKER_SHELL);
        Set<Material> allItems =
                traders.stream()
                        .flatMap(def -> def.items().stream())
                        .map(TraderItem::material)
                        .collect(Collectors.toSet());
        assertTrue(allItems.containsAll(migrated));
        for (Material m : migrated) {
            List<TraderSearch.Result> hits =
                    TraderSearch.search(traders, POTION_KINDS, FunctionIdentity(), m.name());
            assertTrue(
                    hits.stream().anyMatch(r -> r.item() != null && r.item().material() == m),
                    () -> "Missing search hit for " + m);
        }
    }

    @Test
    void unknownOrBlankQueryIsEmpty() throws Exception {
        List<TraderDefinition> traders = loadTraders();
        assertTrue(TraderSearch.search(traders, POTION_KINDS, FunctionIdentity(), "").isEmpty());
        assertTrue(TraderSearch.search(traders, POTION_KINDS, FunctionIdentity(), "   ").isEmpty());
        assertTrue(
                TraderSearch.search(traders, POTION_KINDS, FunctionIdentity(), "存在しない商品")
                        .isEmpty());
    }

    private static java.util.function.Function<String, String> FunctionIdentity() {
        return s -> s;
    }

    private List<TraderDefinition> loadTraders() throws Exception {
        Path file = temp.resolve("traders.yml");
        try (InputStream in = getClass().getResourceAsStream("/traders.yml")) {
            assertNotNull(in, "traders.yml resource");
            Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file.toFile());
        ConfigurationSection root = yaml.getConfigurationSection("traders");
        assertNotNull(root);
        return TraderCatalog.parse(
                root,
                TraderProgression.parse(yaml.getConfigurationSection("progression")),
                null,
                Logger.getLogger("TraderSearchTest"));
    }
}
