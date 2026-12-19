package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.ids.PlayerId;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TraderCatalogTest {
    @TempDir Path temp;

    @Test
    void parsesAllNineTraders() throws Exception {
        LoadedCatalog loaded = loadCatalog();
        List<TraderDefinition> traders = loaded.traders();
        assertEquals(9, traders.size());
        Map<String, TraderDefinition> byId =
                traders.stream()
                        .collect(Collectors.toMap(TraderDefinition::id, Function.identity()));
        assertTrue(
                byId.keySet()
                        .containsAll(
                                List.of(
                                        "weapons",
                                        "armor",
                                        "food",
                                        "potion",
                                        "ores",
                                        "magic",
                                        "blocks",
                                        "blackmarket",
                                        "general")));
        assertEquals(17, byId.get("weapons").items().size());
        assertEquals(20, byId.get("armor").items().size());
        assertEquals(27, byId.get("food").items().size());
        assertEquals(24, byId.get("potion").items().size());
        assertEquals(21, byId.get("ores").items().size());
        assertEquals(23, byId.get("magic").items().size());
        assertEquals(31, byId.get("blocks").items().size());
        assertEquals(18, byId.get("blackmarket").items().size());
        assertEquals(15, byId.get("general").items().size());

        for (TraderDefinition def : traders) {
            long base = def.items().stream().filter(item -> item.minTier() == 0).count();
            assertTrue(base >= 8, () -> def.id() + " base items=" + base);
            if (!def.buybackAll()) {
                assertTrue(
                        def.buyback().size() >= 4,
                        () -> def.id() + " buyback=" + def.buyback().size());
            }
        }
        assertTrue(byId.get("blackmarket").buybackAll());
        assertEquals(0, byId.get("blackmarket").buyback().size());
        for (String id :
                List.of("weapons", "armor", "food", "potion", "ores", "magic", "blocks", "general")) {
            assertFalse(byId.get(id).buybackAll(), id + " must keep a curated buyback");
        }
        assertEquals(6, byId.get("weapons").buyback().size());
        assertEquals(4, byId.get("armor").buyback().size());
        assertEquals(10, byId.get("food").buyback().size());
        assertEquals(9, byId.get("potion").buyback().size());
        assertEquals(10, byId.get("ores").buyback().size());
        assertEquals(8, byId.get("magic").buyback().size());
        assertEquals(9, byId.get("blocks").buyback().size());
        assertEquals(9, byId.get("general").buyback().size());

        assertTrue(byId.get("potion").includeFuguPotions());
        assertFalse(byId.get("general").includeFuguPotions());
        assertTrue(byId.get("food").includeFuguCooking());
        assertFalse(byId.get("potion").includeFuguCooking());
        assertFalse(byId.get("general").includeFuguCooking());

        assertEquals("旅商人 ポッケ", byId.get("general").displayName());
        assertEquals(1.20, byId.get("general").priceMultiplier(), 1e-9);
        assertTrue(byId.get("general").hasBags());
        assertEquals(1, byId.get("general").deliveries().size());

        List<TraderItem> bags =
                byId.get("general").items().stream().filter(TraderItem::isBag).toList();
        assertEquals(5, bags.size());
        Set<String> bagKeys = bags.stream().map(TraderItem::key).collect(Collectors.toSet());
        assertEquals(5, bagKeys.size());

        assertEquals(Material.WHEAT, byId.get("food").buyback().get(0).material());
        assertEquals("武器屋 ガルド", byId.get("weapons").displayName());
        assertEquals(1.25, byId.get("weapons").priceMultiplier(), 1e-9);
        assertEquals(1, byId.get("weapons").deliveries().size());
        assertEquals("iron_for_blades", byId.get("weapons").deliveries().get(0).key());
        assertEquals(2, byId.get("weapons").deliveries().get(0).bonuses().size());
        assertEquals(
                4,
                byId.get("weapons").items().stream()
                        .filter(item -> item.material() == Material.NETHERITE_SWORD)
                        .findFirst()
                        .orElseThrow()
                        .minTier());
    }

    @Test
    void unlockedFallbackRunsOffCallingThreadAndFailsClosed() throws Exception {
        // Gate-3 P2 (design §5.3): a state implementation without the async API must run its
        // synchronous read off the calling (main) thread, like unlockedTradersAsync, and any
        // failure fails closed to false.
        AtomicReference<String> syncThread = new AtomicReference<>();
        TraderStateService legacyState =
                new TraderStateService() {
                    @Override
                    public TraderStateService.State get(PlayerId playerId, String traderId) {
                        return new TraderStateService.State(0, null, null, null);
                    }

                    @Override
                    public int addReputation(
                            PlayerId playerId, String traderId, int delta, Instant nowUtc) {
                        return 0;
                    }

                    @Override
                    public boolean completeDelivery(
                            PlayerId playerId,
                            String traderId,
                            String periodId,
                            String orderKey,
                            Instant nowUtc) {
                        return false;
                    }

                    @Override
                    public int purchased(
                            PlayerId playerId, String traderId, String itemKey, String periodId) {
                        return 0;
                    }

                    @Override
                    public boolean tryRecordPurchase(
                            PlayerId playerId,
                            String traderId,
                            String itemKey,
                            String periodId,
                            int limit,
                            Instant nowUtc) {
                        return false;
                    }

                    @Override
                    public void reset(PlayerId playerId, String traderId) {}

                    @Override
                    public boolean isUnlocked(PlayerId playerId, String traderId) {
                        syncThread.set(Thread.currentThread().getName());
                        return true;
                    }
                    // isUnlockedAsync intentionally inherits the default
                    // UnsupportedOperationException, exercising the fallback path.
                };

        String callerThread = Thread.currentThread().getName();
        Boolean unlocked =
                TraderCatalog.isUnlockedSyncFallbackAsync(
                                legacyState,
                                new PlayerId(UUID.randomUUID().toString()),
                                "general")
                        .get(10, TimeUnit.SECONDS);
        assertTrue(unlocked);
        assertNotNull(syncThread.get());
        assertFalse(
                callerThread.equals(syncThread.get()),
                "sync fallback must not run on calling thread " + callerThread);

        TraderStateService failingState =
                new TraderStateService() {
                    @Override
                    public TraderStateService.State get(PlayerId playerId, String traderId) {
                        return new TraderStateService.State(0, null, null, null);
                    }

                    @Override
                    public int addReputation(
                            PlayerId playerId, String traderId, int delta, Instant nowUtc) {
                        return 0;
                    }

                    @Override
                    public boolean completeDelivery(
                            PlayerId playerId,
                            String traderId,
                            String periodId,
                            String orderKey,
                            Instant nowUtc) {
                        return false;
                    }

                    @Override
                    public int purchased(
                            PlayerId playerId, String traderId, String itemKey, String periodId) {
                        return 0;
                    }

                    @Override
                    public boolean tryRecordPurchase(
                            PlayerId playerId,
                            String traderId,
                            String itemKey,
                            String periodId,
                            int limit,
                            Instant nowUtc) {
                        return false;
                    }

                    @Override
                    public void reset(PlayerId playerId, String traderId) {}

                    @Override
                    public boolean isUnlocked(PlayerId playerId, String traderId) {
                        throw new IllegalStateException("core read failed");
                    }
                };
        assertFalse(
                TraderCatalog.isUnlockedSyncFallbackAsync(
                                failingState,
                                new PlayerId(UUID.randomUUID().toString()),
                                "general")
                        .get(10, TimeUnit.SECONDS));
    }

    @Test
    void parsesPotionAndEnchantedBookFields() throws Exception {
        Map<String, TraderDefinition> byId =
                loadCatalog().traders().stream()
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
                        .filter(item -> item.material() == Material.ELYTRA)
                        .findFirst()
                        .orElseThrow();
        assertEquals(5_000_000L, elytra.priceMinor());
        assertEquals(1, elytra.stock());
    }

    @Test
    void enchantedBookRoutesToStoredEnchantmentAndMatchesStoredMap() {
        AtomicBoolean usedStored = new AtomicBoolean(false);
        AtomicBoolean usedDirect = new AtomicBoolean(false);
        TraderItem.routeEnchantment(
                true,
                "mending",
                1,
                (e, lv) -> usedStored.set(true),
                (e, lv) -> usedDirect.set(true));
        assertTrue(usedStored.get());
        assertFalse(usedDirect.get());

        usedStored.set(false);
        usedDirect.set(false);
        TraderItem.routeEnchantment(
                false,
                "sharpness",
                3,
                (e, lv) -> usedStored.set(true),
                (e, lv) -> usedDirect.set(true));
        assertFalse(usedStored.get());
        assertTrue(usedDirect.get());

        assertTrue(
                TraderItem.matchesEnchantNameMap(
                        true, Map.of(), Map.of("mending", 1), "mending", 1));
        assertFalse(
                TraderItem.matchesEnchantNameMap(
                        true, Map.of("mending", 1), Map.of(), "mending", 1));
        assertFalse(
                TraderItem.matchesEnchantNameMap(
                        true, Map.of(), Map.of("mending", 1), null, 1));
        assertTrue(TraderItem.matchesEnchantNameMap(false, Map.of(), Map.of(), null, 1));
    }

    @Test
    void fixedTraderQuoteFailsClosedWhenOracleMissing() throws Exception {
        LoadedCatalog loaded = loadCatalog();
        TraderDefinition blocks =
                loaded.traders().stream()
                        .filter(d -> "blocks".equals(d.id()))
                        .findFirst()
                        .orElseThrow();
        TraderItem oakLog =
                blocks.items().stream()
                        .filter(i -> i.material() == Material.OAK_LOG)
                        .findFirst()
                        .orElseThrow();
        assertTrue(
                TraderCatalog.quoteFixedPure(loaded.progression(), blocks, oakLog, 0, null)
                        .isEmpty());
        assertTrue(
                TraderCatalog.quoteFixedPure(loaded.progression(), blocks, oakLog, 0, 0L)
                        .isEmpty());
        assertTrue(
                TraderCatalog.quoteFixedPure(loaded.progression(), blocks, oakLog, 0, 400L)
                        .isPresent());

        TraderDefinition general =
                loaded.traders().stream()
                        .filter(d -> "general".equals(d.id()))
                        .findFirst()
                        .orElseThrow();
        TraderItem rareBag =
                general.items().stream()
                        .filter(i -> i.isBag() && "RARE".equals(i.normalizedBagRarity()))
                        .findFirst()
                        .orElseThrow();
        assertTrue(
                TraderCatalog.quoteFixedPure(loaded.progression(), general, rareBag, 0, null)
                        .isEmpty());
        assertEquals(
                24_500_000L,
                TraderCatalog.quoteFixedPure(loaded.progression(), general, rareBag, 1, null)
                        .orElseThrow());
    }

    @Test
    void noRoundTripArbitrageAcrossAllNineTradersWithBaseOracle() throws Exception {
        LoadedCatalog loaded = loadCatalog();
        Map<Material, Long> oracle = loadOracleBaseMinor();
        assertFalse(oracle.isEmpty());

        List<TraderCatalog.ArbitrageViolation> violations =
                TraderCatalog.validateNoArbitrage(
                        loaded.traders(),
                        loaded.progression(),
                        oracle::get,
                        45,
                        2000,
                        2,
                        Logger.getLogger("TraderCatalogTest"));
        assertEquals(List.of(), violations, () -> "Arbitrage violations: " + violations);

        // Verify the guard catches a deliberate inversion when sell-rate exceeds the buy floor.
        TraderProgression highSellProgression =
                new TraderProgression(
                        loaded.progression().tiers(),
                        loaded.progression().discountBps(),
                        loaded.progression().purchaseLimitBase(),
                        loaded.progression().purchaseLimitPerTier(),
                        loaded.progression().basicPurchaseLimitBase(),
                        loaded.progression().basicPurchaseLimitPerTier(),
                        loaded.progression().deliverySecret(),
                        9_500,
                        loaded.progression().sellRepPerSale(),
                        loaded.progression().sellRepDailyCap());
        TraderDefinition bad =
                new TraderDefinition(
                        "bad",
                        "bad",
                        "bad",
                        "NITWIT",
                        "PLAINS",
                        "",
                        1.0,
                        false,
                        false,
                        List.of(new TraderItem(Material.DIAMOND, 1, 1, 5_000L, null, null, 1, 0)),
                        List.of(),
                        List.of());
        List<TraderCatalog.ArbitrageViolation> caught =
                TraderCatalog.validateNoArbitrage(
                        List.of(bad),
                        highSellProgression,
                        oracle::get,
                        45,
                        2000,
                        2,
                        null);
        assertEquals(1, caught.size());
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
    void progressionDefaultsAndBasicProfileMatchApprovedNumbers() throws Exception {
        TraderProgression progression = loadCatalog().progression();
        assertEquals(0, progression.tier(0));
        assertEquals(1, progression.tier(20));
        assertEquals(2, progression.tier(60));
        assertEquals(3, progression.tier(140));
        assertEquals(4, progression.tier(300));
        assertEquals(0, progression.discountBps(0));
        assertEquals(800, progression.discountBps(4));
        assertEquals(1, progression.purchaseLimit(0));
        assertEquals(5, progression.purchaseLimit(4));
        assertEquals(5, progression.purchaseLimit(0, true));
        assertEquals(8, progression.purchaseLimit(1, true));
        assertEquals(11, progression.purchaseLimit(2, true));
        assertEquals(14, progression.purchaseLimit(3, true));
        assertEquals(17, progression.purchaseLimit(4, true));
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

    @Test
    void rejectsZeroOrNegativeExplicitPriceMinor() {
        YamlConfiguration yaml = new YamlConfiguration();
        ConfigurationSection root = yaml.createSection("traders");
        ConfigurationSection trader = root.createSection("test_trader");
        trader.set("name", "テスト");
        trader.set("genre", "試験");
        trader.set("price-multiplier", 1.2);
        trader.set(
                "items",
                List.of(
                        Map.of("material", "DIAMOND", "price-minor", 0),
                        Map.of("material", "EMERALD", "price-minor", -50),
                        Map.of("material", "IRON_INGOT", "price-minor", 500)));
        List<TraderDefinition> parsed =
                TraderCatalog.parse(
                        root,
                        TraderProgression.defaults(),
                        null,
                        Logger.getLogger("TraderCatalogTest"));
        assertEquals(1, parsed.size());
        assertEquals(1, parsed.get(0).items().size());
        assertEquals(Material.IRON_INGOT, parsed.get(0).items().get(0).material());
    }

    private record LoadedCatalog(TraderProgression progression, List<TraderDefinition> traders) {}

    private LoadedCatalog loadCatalog() throws Exception {
        Path file = temp.resolve("traders.yml");
        try (InputStream in = getClass().getResourceAsStream("/traders.yml")) {
            assertNotNull(in, "traders.yml resource");
            Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file.toFile());
        TraderProgression progression =
                TraderProgression.parse(yaml.getConfigurationSection("progression"));
        ConfigurationSection root = yaml.getConfigurationSection("traders");
        assertNotNull(root, "traders section");
        List<TraderDefinition> traders =
                TraderCatalog.parse(
                        root, progression, null, Logger.getLogger("TraderCatalogTest"));
        return new LoadedCatalog(progression, traders);
    }

    private static Map<Material, Long> loadOracleBaseMinor() throws Exception {
        Path csv = findOracleBaseCsv();
        Map<Material, Long> map = new HashMap<>();
        List<String> lines = Files.readAllLines(csv);
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] cols = line.split(",");
            if (cols.length < 2) {
                continue;
            }
            String id = cols[0].trim();
            String key = id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
            Material mat = Material.matchMaterial(key);
            if (mat == null || mat == Material.AIR) {
                continue;
            }
            double major = Double.parseDouble(cols[1].trim());
            map.put(mat, Math.max(1L, Math.round(major * 100.0)));
        }
        return map;
    }

    private static Path findOracleBaseCsv() {
        List<Path> candidates =
                List.of(
                        Path.of("../fugu-core-paper/src/main/resources/prices/oracle-base.csv"),
                        Path.of("fugu-core-paper/src/main/resources/prices/oracle-base.csv"),
                        Path.of("../../fugu-core-paper/src/main/resources/prices/oracle-base.csv"));
        for (Path p : candidates) {
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        throw new AssertionError(
                "oracle-base.csv not found from " + Path.of("").toAbsolutePath());
    }

    static Set<Material> allBuyableMaterials(List<TraderDefinition> traders) {
        Set<Material> out = new HashSet<>();
        for (TraderDefinition def : traders) {
            for (TraderItem item : def.items()) {
                out.add(item.material());
            }
        }
        return out;
    }
}
