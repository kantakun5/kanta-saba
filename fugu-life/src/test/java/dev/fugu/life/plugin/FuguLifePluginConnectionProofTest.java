package dev.fugu.life.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.fugu.life.companion.LifeCompanionUiService;
import dev.fugu.life.core.LifeWireCodec;
import dev.fugu.life.ledger.LifeClock;

/**
 * Slice 1 registration contract for the FuguLife plugin entry point
 * (B-245b): the plugin really registers commands/channels/events, the
 * miner mining listener and the periodic payout retry, and may reference
 * the Core currency/control services plus {@code LifeRuneXpSpi} — while
 * Jobs/RPG linkage, bulk-mining, treasury/combat-mode SPIs and the
 * synchronous reward posting stay forbidden. Bukkit-server-free: sources,
 * resources, class bytes and the pure UI service are checked directly.
 */
class FuguLifePluginConnectionProofTest {

    @TempDir
    Path tempDir;

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000010");

    private static String pluginSources() throws Exception {
        Path dir = Path.of("src/main/java/dev/fugu/life/plugin");
        try (Stream<Path> files = Files.list(dir)) {
            List<Path> javaFiles = files.filter(p -> p.toString().endsWith(".java")).sorted().toList();
            assertFalse(javaFiles.isEmpty(), "plugin sources must exist");
            StringBuilder all = new StringBuilder();
            for (Path file : javaFiles) {
                all.append(Files.readString(file, StandardCharsets.UTF_8)).append('\n');
            }
            return all.toString();
        }
    }

    private static String classPool(String className) throws Exception {
        byte[] bytes;
        try (InputStream in = FuguLifePluginConnectionProofTest.class.getResourceAsStream(
                "/dev/fugu/life/plugin/" + className + ".class")) {
            assertTrue(in != null, className + ".class missing");
            bytes = in.readAllBytes();
        }
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }

    @Test
    void configDefaultsAreProductionOffAndDbStaysInDataFolder() {
        LifePluginSettings defaults = LifePluginSettings.defaults();
        assertEquals("life.db", defaults.databaseFile());
        assertFalse(defaults.verificationFixture());
        assertEquals("fugu_coin", defaults.currencyId());
        assertEquals(100L, defaults.payoutRetryTicks());
        assertEquals(tempDir.resolve("life.db"), defaults.resolveDatabaseFile(tempDir));
        assertEquals(tempDir.resolve("evil.db"),
                LifePluginSettings.of("../evil.db", true).resolveDatabaseFile(tempDir));
        assertEquals(tempDir.resolve("x.db"),
                LifePluginSettings.of("C:\\somewhere\\x.db", false).resolveDatabaseFile(tempDir));
        assertEquals("life.db", LifePluginSettings.of("  ", false).databaseFile());
        // Slice 1 payout settings: blank currency falls back, ticks < 1 clamp to 100.
        LifePluginSettings clamped = LifePluginSettings.of("life.db", false, "  ", 0L);
        assertEquals("fugu_coin", clamped.currencyId());
        assertEquals(100L, clamped.payoutRetryTicks());
        assertEquals(100L, LifePluginSettings.of("life.db", false, "fugu_coin", -5L)
                .payoutRetryTicks());
        LifePluginSettings custom = LifePluginSettings.of("life.db", false, "my_coin", 40L);
        assertEquals("my_coin", custom.currencyId());
        assertEquals(40L, custom.payoutRetryTicks());
        LifePluginSettings legacy = LifePluginSettings.of("life.db", false);
        assertEquals("fugu_coin", legacy.currencyId());
        assertEquals(100L, legacy.payoutRetryTicks());
    }

    @Test
    void configYmlShipsVerificationFixtureOffAndSlice1PayoutSettings() throws Exception {
        Path config = Path.of("src/main/resources/config.yml");
        assertTrue(Files.exists(config), "config.yml must exist at " + config.toAbsolutePath());
        String text = Files.readString(config, StandardCharsets.UTF_8);
        assertTrue(text.contains("database-file: life.db"), text);
        assertTrue(text.contains("verification-fixture: false"), text);
        assertTrue(text.contains("currency-id: fugu_coin"), text);
        assertTrue(text.contains("payout-retry-ticks: 100"), text);
        try (InputStream in = getClass().getResourceAsStream("/config.yml")) {
            assertTrue(in != null, "config.yml must be on the classpath");
            String shipped = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(shipped.contains("verification-fixture: false"), shipped);
            assertTrue(shipped.contains("currency-id: fugu_coin"), shipped);
            assertTrue(shipped.contains("payout-retry-ticks: 100"), shipped);
        }
    }

    @Test
    void pluginYmlDeclaresSlice1CommandsPermissionsAndDescription() throws Exception {
        String yaml = Files.readString(Path.of("src/main/resources/plugin.yml"), StandardCharsets.UTF_8);
        for (String required : List.of(
                "main: dev.fugu.life.plugin.FuguLifePlugin",
                "life:", "life1:", "life2:",
                "usage: /life [vfx]",
                "usage: /life1 [<targetPlayerName>]",
                "usage: /life2 [<targetPlayerName>]",
                "fugulife.use:", "fugu.life.use:")) {
            assertTrue(yaml.contains(required), "plugin.yml missing: " + required);
        }
        assertTrue(yaml.contains("Wave 2 Slice 1"), "description must state Slice 1");
        assertTrue(yaml.contains("採掘師の活動記録"), "description must state miner recording is connected");
        assertTrue(yaml.contains("実スキル効果等は OFF"), "description must state other effects are OFF");
        int lifeUse = yaml.indexOf("fugu.life.use:");
        assertTrue(yaml.substring(lifeUse).contains("default: true"),
                "fugu.life.use must default true (HubCatalog contract)");
    }

    @Test
    void pluginSourcesRegisterSlice1WithoutForbiddenLinkageRefs() throws Exception {
        String sources = pluginSources();
        for (String required : List.of(
                "saveDefaultConfig",
                "new LifeCompanionUiService(",
                "new DynamicLifeRuneXpSpi(this)",
                "setExecutor",
                "registerIncomingPluginChannel",
                "registerOutgoingPluginChannel",
                "unregisterIncomingPluginChannel",
                "unregisterOutgoingPluginChannel",
                "registerEvents",
                "PlayerJoinEvent",
                "PlayerChangedWorldEvent",
                "PlayerQuitEvent",
                "LifeClock.system()",
                "BukkitLifePluginRuntime",
                "submitDbTask",
                "runOnMain",
                "deliverOutbound",
                "openUi",
                "fugu:life_c2s", "fugu:life_s2c", "fugu:life_hud_s2c", "fugu:life_vfx_s2c",
                "new LifeMiningListener(",
                "LifePlacedBlockStore",
                "new BukkitLifeCurrencyGateway(",
                "LifePayoutDispatcher",
                "runTaskTimer",
                "BlockBreakEvent",
                "BlockPlaceEvent",
                "GameMode.SURVIVAL",
                "isRewardable",
                "consumeIfPlaced",
                "recordMiningActivity",
                "placed_mining_blocks",
                "getRegistration(CurrencyService.class)",
                "getRegistration(ControlPlaneService.class)",
                "getRegistration(LifeRuneXpSpi.class)",
                "postSourceRewardAsync",
                "CurrencyService",
                "ControlPlaneService",
                "LifeRuneXpSpi")) {
            assertTrue(sources.contains(required), "plugin sources missing registration: " + required);
        }
        for (String forbidden : List.of(
                "dev.fugu.jobs.", "dev.fugu.rpg.", "FuguJobsBridge",
                "net.milkbowl.vault", "BulkMiningGuard", "TreasuryBoostSpi",
                "CombatModeQuerySpi", "postSourceReward(")) {
            assertFalse(sources.contains(forbidden), "plugin sources must not reference: " + forbidden);
        }
    }

    @Test
    void productionClassBytesContainRegistrationButNoForbiddenLinkage() throws Exception {
        List<String> forbidden = List.of(
                "dev/fugu/jobs/", "dev/fugu/rpg/", "FuguJobsBridge", "BulkMiningGuard",
                "TreasuryBoostSpi", "CombatModeQuerySpi", "postSourceReward(");
        for (String className : List.of("FuguLifePlugin", "LifeCompanionBridge", "LifeCommandExecutor",
                "BukkitLifePluginRuntime", "DirectLifePluginRuntime", "LifePluginRuntime",
                "LifeMiningListener", "LifePlacedBlockStore", "BukkitLifeCurrencyGateway",
                "DynamicLifeRuneXpSpi")) {
            String pool = classPool(className);
            for (String banned : forbidden) {
                assertFalse(pool.contains(banned),
                        className + ".class must not reference " + banned);
            }
        }
        String pluginPool = classPool("FuguLifePlugin");
        for (String required : List.of("LifeCompanionUiService", "BukkitLifePluginRuntime",
                "system", "registerEvents", "getCommand", "LifeMiningListener",
                "BukkitLifeCurrencyGateway", "LifePayoutDispatcher", "DynamicLifeRuneXpSpi",
                "runTaskTimer")) {
            assertTrue(pluginPool.contains(required), "FuguLifePlugin.class missing: " + required);
        }
        String gatewayPool = classPool("BukkitLifeCurrencyGateway");
        for (String required : List.of("dev/fugu/api/currency/CurrencyService",
                "postSourceRewardAsync", "dev/fugu/contracts/")) {
            assertTrue(gatewayPool.contains(required),
                    "BukkitLifeCurrencyGateway.class missing: " + required);
        }
        // The ServicesManager lookup lives in the anonymous LedgerGateway ($1).
        String gatewayLookupPool = classPool("BukkitLifeCurrencyGateway$1");
        for (String required : List.of("dev/fugu/api/currency/CurrencyService",
                "dev/fugu/api/control/ControlPlaneService", "getRegistration")) {
            assertTrue(gatewayLookupPool.contains(required),
                    "BukkitLifeCurrencyGateway$1.class missing: " + required);
        }
        String runePool = classPool("DynamicLifeRuneXpSpi");
        assertTrue(runePool.contains("dev/fugu/api/combat/LifeRuneXpSpi"),
                "DynamicLifeRuneXpSpi.class must reference LifeRuneXpSpi");
        assertTrue(runePool.contains("getRegistration"),
                "DynamicLifeRuneXpSpi.class must resolve the provider per call");
        String listenerPool = classPool("LifeMiningListener");
        for (String required : List.of("recordMiningActivity", "consumeIfPlaced", "isRewardable")) {
            assertTrue(listenerPool.contains(required),
                    "LifeMiningListener.class missing: " + required);
        }
        String placedPool = classPool("LifePlacedBlockStore");
        assertTrue(placedPool.contains("placed_mining_blocks"),
                "LifePlacedBlockStore.class must use the placed-blocks PDC key");
    }

    @Test
    void uiServiceKeepsFeatureFlagsZeroInSlice1() throws Exception {
        try (LifeCompanionUiService service = new LifeCompanionUiService(
                tempDir.resolve("life.db"),
                new LifeClock(Instant.parse("2026-12-13T10:00:00+09:00")), true)) {
            service.onPlayerSession(PLAYER, WORLD);
            assertTrue(service.openUi(PLAYER).success());
            LifeWireCodec.StatePage page =
                    (LifeWireCodec.StatePage) LifeWireCodec.decode(service.encodeStatePages(PLAYER).get(0));
            LifeWireCodec.SettingsAndFlags settings = page.entries().stream()
                    .filter(e -> e.sectionKind() == 6)
                    .map(e -> (LifeWireCodec.SettingsAndFlags) e.payload())
                    .findFirst().orElseThrow();
            assertEquals(0L, settings.featureFlagsMask());
        }
    }
}
