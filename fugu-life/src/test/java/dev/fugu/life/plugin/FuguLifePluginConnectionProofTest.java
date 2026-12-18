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
 * Slice 2B registration contract for the FuguLife plugin entry point
 * (B-245b): the plugin really registers commands/channels/events, the
 * miner mining listener with placed-block origin tracking, the furnace/
 * brewing lot listeners now wired to the reward-recording service
 * (smelting/brewing activity on real manual claims, {@code brew_rewarded}
 * stamps), startup payout recovery and the periodic payout retry, plus
 * the {@code CLAIMED} immediate-reflection push ({@code pushStateToPlayer})
 * fired after a committed quest settle, and may reference the Core
 * currency/control services plus {@code LifeRuneXpSpi} while the lot
 * listeners themselves stay service-only (no direct currency/quest/rune
 * references) — Jobs/RPG linkage, bulk-mining, treasury-boost/combat-mode
 * SPIs and the synchronous reward posting stay forbidden.
 * Bukkit-server-free: sources, resources, class bytes and the pure UI
 * service are checked directly.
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
        // Slice 2B payout settings: blank currency falls back, ticks < 1 clamp to 100.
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
    void configYmlShipsVerificationFixtureOffAndSlice2bPayoutSettings() throws Exception {
        Path config = Path.of("src/main/resources/config.yml");
        assertTrue(Files.exists(config), "config.yml must exist at " + config.toAbsolutePath());
        String text = Files.readString(config, StandardCharsets.UTF_8);
        assertTrue(text.contains("Wave 2 Slice 2B"), text);
        assertTrue(text.contains("採掘師の採掘・精錬"), text);
        assertTrue(text.contains("コイン/国庫支給"), text);
        assertTrue(text.contains("設置/炉/醸造ロット追跡"), text);
        assertTrue(text.contains("CLAIMED 即時反映"), text);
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
    void pluginYmlDeclaresSlice2bCommandsPermissionsAndDescription() throws Exception {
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
        assertTrue(yaml.contains("Wave 2 Slice 2B"), "description must state Slice 2B");
        assertTrue(yaml.contains("採掘師の採掘・精錬"), "description must state miner mining/smelting is connected");
        assertTrue(yaml.contains("錬金術師のバニラ醸造"), "description must state alchemist vanilla brewing is connected");
        assertTrue(yaml.contains("依頼受取"), "description must state quest claim is connected");
        assertTrue(yaml.contains("コイン/国庫支給"), "description must state coin/treasury payout is connected");
        assertTrue(yaml.contains("生活ルーンXP還元"), "description must state life-rune XP return is connected");
        assertTrue(yaml.contains("設置/炉/醸造ロット追跡"), "description must state lot tracking is connected");
        assertTrue(yaml.contains("CLAIMED 即時反映"), "description must state CLAIMED immediate reflection is connected");
        assertTrue(yaml.contains("実スキル効果等は OFF"), "description must state other effects are OFF");
        int lifeUse = yaml.indexOf("fugu.life.use:");
        assertTrue(yaml.substring(lifeUse).contains("default: true"),
                "fugu.life.use must default true (HubCatalog contract)");
    }

    @Test
    void pluginSourcesRegisterSlice2bWithoutForbiddenLinkageRefs() throws Exception {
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
                "LifePlacedBlockListener",
                "originOf",
                "NATURAL",
                "placed_high_value_blocks",
                "placed_general_blocks",
                "new LifeFurnaceLotListener(this, service, runtime, getLogger())",
                "new LifeBrewingLotListener(this, service, runtime, getLogger())",
                "recordSmeltingActivity",
                "recordBrewingActivity",
                "LifeCompanionUiService",
                "brew_rewarded",
                "pushStateToPlayer",
                "FuguLife Wave 2 Slice 2B を有効化しました",
                "new BukkitLifeCurrencyGateway(",
                "LifePayoutDispatcher",
                "recoverInFlight",
                "inFlightRecoveryDone",
                "compareAndSet(false, true)",
                "runTaskTimer",
                "BlockBreakEvent",
                "BlockPlaceEvent",
                "GameMode.SURVIVAL",
                "isRewardable",
                "recordMiningActivity",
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
                "CombatModeQuerySpi", "postSourceReward(", "FurnaceExtractEvent",
                "consumeIfPlaced", "placed_mining_blocks")) {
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
                "LifeMiningListener", "LifePlacedBlockStore", "LifePlacedBlockListener",
                "LifeFurnaceLotListener", "LifeBrewingLotListener", "BukkitLifeCurrencyGateway",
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
                "LifePlacedBlockListener", "LifeFurnaceLotListener", "LifeBrewingLotListener",
                "BukkitLifeCurrencyGateway", "LifePayoutDispatcher", "recoverInFlight",
                "inFlightRecoveryDone", "DynamicLifeRuneXpSpi", "runTaskTimer",
                "pushStateToPlayer")) {
            assertTrue(pluginPool.contains(required), "FuguLifePlugin.class missing: " + required);
        }
        String bridgePool = classPool("LifeCompanionBridge");
        assertTrue(bridgePool.contains("pushStateToPlayer"),
                "LifeCompanionBridge.class missing: pushStateToPlayer");
        String gatewayPool = classPool("BukkitLifeCurrencyGateway");
        for (String required : List.of("dev/fugu/api/currency/CurrencyService",
                "postSourceRewardAsync", "dev/fugu/contracts/",
                "fugu_life_tax_treasury", "00000000-0000-0000-0000-000000000001")) {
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
        for (String required : List.of("isPrimaryThread", "runTask")) {
            assertTrue(runePool.contains(required),
                    "DynamicLifeRuneXpSpi.class missing main-thread hop: " + required);
        }
        String listenerPool = classPool("LifeMiningListener");
        for (String required : List.of("recordMiningActivity", "originOf", "isRewardable")) {
            assertTrue(listenerPool.contains(required),
                    "LifeMiningListener.class missing: " + required);
        }
        assertFalse(listenerPool.contains("consumeIfPlaced"),
                "LifeMiningListener.class must not use the removed placement API");
        String placedPool = classPool("LifePlacedBlockStore");
        for (String required : List.of("placed_high_value_blocks", "placed_general_blocks")) {
            assertTrue(placedPool.contains(required),
                    "LifePlacedBlockStore.class missing bucket PDC key: " + required);
        }
        assertFalse(placedPool.contains("placed_mining_blocks"),
                "LifePlacedBlockStore.class must not use the removed Slice 1 PDC key");
        String furnacePool = classPool("LifeFurnaceLotListener");
        assertTrue(furnacePool.contains("FurnaceSmeltEvent"),
                "LifeFurnaceLotListener.class must handle smelt completion");
        String brewingPool = classPool("LifeBrewingLotListener");
        assertTrue(brewingPool.contains("BrewEvent"),
                "LifeBrewingLotListener.class must handle brew completion");
        // Slice 2B: both lot listeners record real manual-claim activity via
        // the UI service only; currency/quest/rune-XP services stay behind
        // that service and must not be referenced directly by the listeners.
        for (String required : List.of("recordSmeltingActivity",
                "dev/fugu/life/companion/LifeCompanionUiService")) {
            assertTrue(furnacePool.contains(required),
                    "LifeFurnaceLotListener.class missing: " + required);
        }
        for (String required : List.of("recordBrewingActivity", "brew_rewarded",
                "dev/fugu/life/companion/LifeCompanionUiService")) {
            assertTrue(brewingPool.contains(required),
                    "LifeBrewingLotListener.class missing: " + required);
        }
        for (String pool : List.of(furnacePool, brewingPool)) {
            for (String direct : List.of("CurrencyService", "QuestClaimService",
                    "LifeRuneXpSpi")) {
                assertFalse(pool.contains(direct),
                        "lot listener must not reference directly: " + direct);
            }
        }
    }

    @Test
    void uiServiceKeepsFeatureFlagsZeroInSlice2b() throws Exception {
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
