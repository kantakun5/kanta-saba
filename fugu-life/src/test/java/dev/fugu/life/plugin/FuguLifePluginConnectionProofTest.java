package dev.fugu.life.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.fugu.life.companion.LifeCompanionUiService;
import dev.fugu.life.core.LifeWireCodec;
import dev.fugu.life.ledger.LifeClock;

/**
 * Slice 4 registration contract for the FuguLife plugin entry point
 * (B-245b; Slice 3 items retained): the plugin really registers
 * commands/channels/events, the {@code LifeSkillService} provider with
 * the Bukkit {@code ServicesManager} (FuguFishing SPI connection,
 * unregistered on disable), the
 * miner mining listener with placed-block origin tracking, the furnace/
 * brewing lot listeners wired to the reward-recording service
 * (smelting/brewing activity on real manual claims, {@code brew_rewarded}
 * stamps), the five other jobs' vanilla reward listeners (harvest,
 * angler, blacksmith, architect, explorer) with the fail-closed explorer
 * world allow-list, startup payout recovery and the periodic payout
 * retry, plus the {@code CLAIMED} immediate-reflection push
 * ({@code pushStateToPlayer}) fired after a committed quest settle, and
 * may reference the Core currency/control services plus
 * {@code LifeRuneXpSpi} and the Slice 4 {@code LifeSkillService}, while
 * the lot listeners themselves stay
 * service-only (no direct currency/quest/rune references) — Jobs/RPG
 * linkage, bulk-mining, treasury-boost/combat-mode SPIs and the
 * synchronous reward posting stay forbidden.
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

    /** Class-byte pool for an arbitrary classpath resource (Slice 4 companion/activity classes). */
    private static String resourcePool(String resource) throws Exception {
        byte[] bytes;
        try (InputStream in = FuguLifePluginConnectionProofTest.class.getResourceAsStream(resource)) {
            assertTrue(in != null, resource + " missing");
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
        // Payout settings: blank currency falls back, ticks < 1 clamp to 100.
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
        // Slice 3 explorer allow-list: empty by default (fail-closed), the
        // 5-arg factory / canonical constructor keeps the configured set,
        // and null collapses to empty; legacy factories stay empty.
        assertTrue(defaults.explorerAllowedWorlds().isEmpty());
        assertTrue(clamped.explorerAllowedWorlds().isEmpty());
        assertTrue(legacy.explorerAllowedWorlds().isEmpty());
        LifePluginSettings explorer = LifePluginSettings.of("life.db", false, "fugu_coin", 100L,
                Set.of(WORLD));
        assertEquals(Set.of(WORLD), explorer.explorerAllowedWorlds());
        LifePluginSettings canonical = new LifePluginSettings("life.db", false, "fugu_coin",
                100L, Set.of(WORLD));
        assertEquals(Set.of(WORLD), canonical.explorerAllowedWorlds());
        assertTrue(LifePluginSettings.of("life.db", false, "fugu_coin", 100L, null)
                .explorerAllowedWorlds().isEmpty());
        Set<UUID> mutable = new HashSet<>(Set.of(WORLD));
        LifePluginSettings copied = LifePluginSettings.of("life.db", false, "fugu_coin", 100L,
                mutable);
        mutable.clear();
        assertEquals(Set.of(WORLD), copied.explorerAllowedWorlds());
        assertThrows(UnsupportedOperationException.class,
                () -> copied.explorerAllowedWorlds().add(PLAYER));
        // Null elements are dropped instead of failing Set.copyOf with an NPE.
        Set<UUID> withNull = new HashSet<>();
        withNull.add(WORLD);
        withNull.add(null);
        assertEquals(Set.of(WORLD), LifePluginSettings.of("life.db", false, "fugu_coin", 100L,
                withNull).explorerAllowedWorlds());
    }

    @Test
    void configYmlShipsVerificationFixtureOffAndSlice4PayoutSettings() throws Exception {
        Path config = Path.of("src/main/resources/config.yml");
        assertTrue(Files.exists(config), "config.yml must exist at " + config.toAbsolutePath());
        String text = Files.readString(config, StandardCharsets.UTF_8);
        assertTrue(text.contains("Wave 2 Slice 4"), text);
        assertTrue(text.contains("採掘師の採掘・精錬"), text);
        assertTrue(text.contains("農林料理師"), text);
        assertTrue(text.contains("漁師"), text);
        assertTrue(text.contains("鍛冶職人"), text);
        assertTrue(text.contains("建築士"), text);
        assertTrue(text.contains("探検家"), text);
        assertTrue(text.contains("コイン/国庫支給"), text);
        assertTrue(text.contains("設置/炉/醸造ロット追跡"), text);
        assertTrue(text.contains("CLAIMED 即時反映"), text);
        assertTrue(text.contains("FuguFishing 67 種カスタム釣果報酬"), text);
        assertTrue(text.contains("専用優先"), text);
        assertTrue(text.contains("売却ボーナス連携"), text);
        assertTrue(text.contains("LifeSkillService 登録"), text);
        assertTrue(text.contains("他 SPI・実スキル効果等は OFF"), text);
        assertTrue(text.contains("database-file: life.db"), text);
        assertTrue(text.contains("verification-fixture: false"), text);
        assertTrue(text.contains("currency-id: fugu_coin"), text);
        assertTrue(text.contains("payout-retry-ticks: 100"), text);
        assertTrue(text.contains("explorer-allowed-worlds: []"), text);
        try (InputStream in = getClass().getResourceAsStream("/config.yml")) {
            assertTrue(in != null, "config.yml must be on the classpath");
            String shipped = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(shipped.contains("verification-fixture: false"), shipped);
            assertTrue(shipped.contains("currency-id: fugu_coin"), shipped);
            assertTrue(shipped.contains("payout-retry-ticks: 100"), shipped);
            assertTrue(shipped.contains("explorer-allowed-worlds: []"), shipped);
        }
    }

    @Test
    void pluginYmlDeclaresSlice4CommandsPermissionsAndDescription() throws Exception {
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
        assertTrue(yaml.contains("Wave 2 Slice 4"), "description must state Slice 4");
        assertTrue(yaml.contains("採掘師の採掘・精錬"), "description must state miner mining/smelting is connected");
        assertTrue(yaml.contains("錬金術師のバニラ醸造"), "description must state alchemist vanilla brewing is connected");
        assertTrue(yaml.contains("農林料理師"), "description must state harvester/chef is connected");
        assertTrue(yaml.contains("漁師"), "description must state angler is connected");
        assertTrue(yaml.contains("鍛冶職人"), "description must state blacksmith is connected");
        assertTrue(yaml.contains("建築士"), "description must state architect is connected");
        assertTrue(yaml.contains("探検家"), "description must state explorer is connected");
        assertTrue(yaml.contains("依頼受取"), "description must state quest claim is connected");
        assertTrue(yaml.contains("コイン/国庫支給"), "description must state coin/treasury payout is connected");
        assertTrue(yaml.contains("生活ルーンXP還元"), "description must state life-rune XP return is connected");
        assertTrue(yaml.contains("設置/炉/醸造ロット追跡"), "description must state lot tracking is connected");
        assertTrue(yaml.contains("CLAIMED 即時反映"), "description must state CLAIMED immediate reflection is connected");
        assertTrue(yaml.contains("FuguFishing 67 種カスタム釣果報酬"), "description must state FuguFishing custom catches are connected");
        assertTrue(yaml.contains("専用優先"), "description must state dedicated-priority skipping is connected");
        assertTrue(yaml.contains("売却ボーナス連携"), "description must state the sell-bonus bridge is connected");
        assertTrue(yaml.contains("LifeSkillService 登録"), "description must state LifeSkillService registration is connected");
        assertTrue(yaml.contains("実スキル効果等は OFF"), "description must state other effects are OFF");
        int lifeUse = yaml.indexOf("fugu.life.use:");
        assertTrue(yaml.substring(lifeUse).contains("default: true"),
                "fugu.life.use must default true (HubCatalog contract)");
    }

    @Test
    void pluginSourcesRegisterSlice4WithoutForbiddenLinkageRefs() throws Exception {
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
                "FuguLife Wave 2 Slice 4 を有効化しました",
                "FuguFishing SPI 接続・LifeSkillService 登録",
                "import dev.fugu.api.skill.LifeSkillService;",
                "import org.bukkit.plugin.ServicePriority;",
                "lifeSkillServiceProvider",
                "service.externalSkillService()",
                "getServer().getServicesManager().register(LifeSkillService.class, lifeSkillServiceProvider, this, ServicePriority.Normal)",
                "getServer().getServicesManager().unregister(LifeSkillService.class, lifeSkillServiceProvider)",
                "new LifeHarvestGuard(System::currentTimeMillis)",
                "new LifeAnglerGuard()",
                "new LifeArchitectGuard(System::currentTimeMillis)",
                "new LifeHarvestListener(service, runtime, placedBlocks, harvestGuard, getLogger())",
                "new LifeAnglerListener(service, runtime, anglerGuard, getLogger())",
                "new LifeBlacksmithListener(this, service, runtime, getLogger())",
                "new LifeArchitectListener(service, runtime, architectGuard, getLogger())",
                "new LifeExplorerListener(this, service, runtime, placedBlocks, settings.explorerAllowedWorlds(), getLogger())",
                "LifeHarvestListener", "LifeAnglerListener", "LifeBlacksmithListener",
                "LifeArchitectListener", "LifeExplorerListener",
                "LifeExplorerRules.parseAllowedWorlds",
                "explorer-allowed-worlds",
                "explorerAllowedWorlds",
                "explorerListener",
                "explorerListener.shutdown()",
                "explorer-allowed-worlds に不正な UUID が ",
                " 件あり無視します",
                "runTaskLater",
                "ignoreCancelled = false",
                "event.canBuild()",
                "entity instanceof Player opener",
                "isAdult()",
                "freeCapacityItems",
                "countResultInStorage",
                "recordCropHarvestActivity",
                "recordLogBreakActivity",
                "recordBambooBreakActivity",
                "recordLivestockActivity",
                "recordVanillaFishingActivity",
                "recordCraftingActivity",
                "recordArchitectPlacementActivity",
                "recordFirstDiscoveryActivity",
                "recordLootChestActivity",
                "recordBrushActivity",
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
                "DynamicLifeRuneXpSpi", "LifeHarvestListener", "LifeAnglerListener",
                "LifeBlacksmithListener", "LifeArchitectListener", "LifeExplorerListener")) {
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
                "pushStateToPlayer", "LifeHarvestListener", "LifeAnglerListener",
                "LifeBlacksmithListener", "LifeArchitectListener", "LifeExplorerListener",
                "LifeHarvestGuard", "LifeAnglerGuard", "LifeArchitectGuard",
                "LifeExplorerRules", "parseAllowedWorlds", "explorerAllowedWorlds",
                "explorerListener", "shutdown",
                "explorer-allowed-worlds",
                "dev/fugu/api/skill/LifeSkillService", "ServicePriority",
                "getServicesManager", "externalSkillService",
                "lifeSkillServiceProvider", "unregister")) {
            assertTrue(pluginPool.contains(required), "FuguLifePlugin.class missing: " + required);
        }
        String blacksmithPool = classPool("LifeBlacksmithListener");
        for (String required : List.of("runTaskLater", "shiftCraftCount",
                "countResultInStorage", "freeCapacityItems", "recordCraftingActivity")) {
            assertTrue(blacksmithPool.contains(required),
                    "LifeBlacksmithListener.class missing: " + required);
        }
        String explorerPool = classPool("LifeExplorerListener");
        for (String required : List.of("getEntity", "originOf", "recordLootChestActivity",
                "recordBrushActivity")) {
            assertTrue(explorerPool.contains(required),
                    "LifeExplorerListener.class missing: " + required);
        }
        // Slice 4: the angler listener carries the dedicated-priority skip
        // (caught-item material + permission + FuguFishing enablement).
        String anglerPool = classPool("LifeAnglerListener");
        for (String required : List.of("getCaught", "isPluginEnabled", "hasPermission",
                "TROPICAL_FISH", "PUFFERFISH", "SALMON", "COD",
                "fugu.fishing.use", "FuguFishing")) {
            assertTrue(anglerPool.contains(required),
                    "LifeAnglerListener.class missing: " + required);
        }
        String settingsPool = classPool("LifePluginSettings");
        assertTrue(settingsPool.contains("explorerAllowedWorlds"),
                "LifePluginSettings.class missing: explorerAllowedWorlds");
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
        // Slice 3: both lot listeners record real manual-claim activity via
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
    void companionUiServiceRegistersSlice4FishingPricingAndExternalSpi() throws Exception {
        String companion = Files.readString(Path.of(
                "src/main/java/dev/fugu/life/companion/LifeCompanionUiService.java"),
                StandardCharsets.UTF_8);
        for (String required : List.of(
                "LifeFishingPricing.registerInto(this.productionPricing);",
                "registry.register(\"fugu_fishing\",",
                "new RegisteredSourceRegistry.AllowedParentSpec(\"fishing\", \"cast\", 1)",
                "registry.register(\"fugu_life\",",
                "new LifeSkillService.CanonicalParentId(\"fishing\", \"cast\"",
                "List.of(castId)",
                "public LifeSkillService externalSkillService()",
                "public LifeSkillService.ActivityRecordResult recordExternalActivity(",
                "public LifeSkillService.ActivityRecordResult backfillExternalBranches(",
                "activityService.recordActivity(event)",
                "activityService.backfillReservedBranches(request)",
                "\"life_\" + event.actionKey()",
                "grantReservedRuneXp(event.playerId(), event.parentId().canonicalString(),")) {
            assertTrue(companion.contains(required),
                    "LifeCompanionUiService missing Slice 4 SPI wiring: " + required);
        }
        assertTrue(companion.indexOf("LifeOtherJobsPricing.registerInto(this.productionPricing)")
                        < companion.indexOf("LifeFishingPricing.registerInto(this.productionPricing);"),
                "fishing pricing must register after the other-jobs pricing");
        assertFalse(companion.contains("AllowedParentSpec(\"fugu_life\", \"fish_catch\", 2)"),
                "the old fugu_life/fish_catch parent spec must be removed");
        assertFalse(companion.contains("\"fugu_life\", \"fish_catch\""),
                "the old fish_catch parent shape must be removed");

        String pricing = Files.readString(Path.of(
                "src/main/java/dev/fugu/life/activity/LifeFishingPricing.java"),
                StandardCharsets.UTF_8);
        for (String actionKey : List.of(
                "fish_species_common", "fish_species_uncommon", "fish_species_rare",
                "fish_species_epic", "fish_species_legendary")) {
            assertTrue(pricing.contains("\"" + actionKey + "\""),
                    "LifeFishingPricing missing action key: " + actionKey);
        }
        assertFalse(pricing.contains("RewardBranch.RUNE_XP"),
                "custom fishing catches must not carry the RUNE_XP branch");

        String companionPool = resourcePool("/dev/fugu/life/companion/LifeCompanionUiService.class");
        for (String required : List.of(
                "LifeFishingPricing", "LifeOtherJobsPricing",
                "externalSkillService", "recordExternalActivity", "backfillExternalBranches",
                "dev/fugu/api/skill/LifeSkillService")) {
            assertTrue(companionPool.contains(required),
                    "LifeCompanionUiService.class missing: " + required);
        }
        String fishingPricingPool =
                resourcePool("/dev/fugu/life/activity/LifeFishingPricing.class");
        for (String required : List.of(
                "fish_species_common", "fish_species_uncommon", "fish_species_rare",
                "fish_species_epic", "fish_species_legendary")) {
            assertTrue(fishingPricingPool.contains(required),
                    "LifeFishingPricing.class missing: " + required);
        }
        String providerPool = resourcePool(
                "/dev/fugu/life/companion/LifeCompanionUiService$ExternalSkillServiceProvider.class");
        for (String required : List.of(
                "getJobLevel", "isMainJob", "getMainJobs", "getProfile",
                "recordExternalActivity", "backfillExternalBranches")) {
            assertTrue(providerPool.contains(required),
                    "external provider class missing: " + required);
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
