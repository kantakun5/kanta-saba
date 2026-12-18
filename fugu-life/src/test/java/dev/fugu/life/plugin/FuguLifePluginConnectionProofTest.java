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
 * Wave 3 registration contract for the FuguLife plugin entry point (rewritten
 * from the B-245a sandbox disconnection proof): the plugin now really
 * registers commands/channels/events, while every real economic or skill
 * effect stays OFF ({@code featureFlagsMask=0x00000000}, no external-plugin
 * linkage classes). Bukkit-server-free: sources, resources, class bytes and
 * the pure UI service are checked directly.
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

    @Test
    void configDefaultsAreProductionOffAndDbStaysInDataFolder() {
        LifePluginSettings defaults = LifePluginSettings.defaults();
        assertEquals("life.db", defaults.databaseFile());
        assertFalse(defaults.verificationFixture());
        assertEquals(tempDir.resolve("life.db"), defaults.resolveDatabaseFile(tempDir));
        assertEquals(tempDir.resolve("evil.db"),
                LifePluginSettings.of("../evil.db", true).resolveDatabaseFile(tempDir));
        assertEquals(tempDir.resolve("x.db"),
                LifePluginSettings.of("C:\\somewhere\\x.db", false).resolveDatabaseFile(tempDir));
        assertEquals("life.db", LifePluginSettings.of("  ", false).databaseFile());
    }

    @Test
    void configYmlShipsVerificationFixtureOff() throws Exception {
        Path config = Path.of("src/main/resources/config.yml");
        assertTrue(Files.exists(config), "config.yml must exist at " + config.toAbsolutePath());
        String text = Files.readString(config, StandardCharsets.UTF_8);
        assertTrue(text.contains("database-file: life.db"), text);
        assertTrue(text.contains("verification-fixture: false"), text);
        try (InputStream in = getClass().getResourceAsStream("/config.yml")) {
            assertTrue(in != null, "config.yml must be on the classpath");
            String shipped = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(shipped.contains("verification-fixture: false"), shipped);
        }
    }

    @Test
    void pluginYmlDeclaresWave3CommandsPermissionsAndUsages() throws Exception {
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
        assertTrue(yaml.contains("実スキル効果は OFF"), "description must state real effects are OFF");
        int lifeUse = yaml.indexOf("fugu.life.use:");
        assertTrue(yaml.substring(lifeUse).contains("default: true"),
                "fugu.life.use must default true (HubCatalog contract)");
    }

    @Test
    void pluginSourcesRegisterWave3WithoutForbiddenLinkageRefs() throws Exception {
        String sources = pluginSources();
        for (String required : List.of(
                "saveDefaultConfig",
                "new LifeCompanionUiService(",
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
                "fugu:life_c2s", "fugu:life_s2c", "fugu:life_hud_s2c", "fugu:life_vfx_s2c")) {
            assertTrue(sources.contains(required), "plugin sources missing registration: " + required);
        }
        for (String forbidden : List.of(
                "dev.fugu.api.", "dev/fugu/api/",
                "LifeSkillService", "BulkMiningGuard", "TreasuryBoostSpi",
                "CombatModeQuerySpi", "LifeRuneXpSpi",
                "dev.fugu.jobs.", "dev.fugu.rpg.", "FuguJobsBridge",
                "getServicesManager")) {
            assertFalse(sources.contains(forbidden), "plugin sources must not reference: " + forbidden);
        }
    }

    @Test
    void productionClassBytesContainRegistrationButNoForbiddenLinkage() throws Exception {
        for (String className : List.of("FuguLifePlugin", "LifeCompanionBridge", "LifeCommandExecutor",
                "BukkitLifePluginRuntime", "DirectLifePluginRuntime", "LifePluginRuntime")) {
            byte[] bytes;
            try (InputStream in = getClass().getResourceAsStream(
                    "/dev/fugu/life/plugin/" + className + ".class")) {
                assertTrue(in != null, className + ".class missing");
                bytes = in.readAllBytes();
            }
            String pool = new String(bytes, StandardCharsets.ISO_8859_1);
            for (String forbidden : List.of(
                    "dev/fugu/api/", "LifeSkillService", "BulkMiningGuard",
                    "TreasuryBoostSpi", "CombatModeQuerySpi", "LifeRuneXpSpi",
                    "dev/fugu/jobs/", "dev/fugu/rpg/")) {
                assertFalse(pool.contains(forbidden),
                        className + ".class must not reference " + forbidden);
            }
        }
        try (InputStream in = getClass().getResourceAsStream("/dev/fugu/life/plugin/FuguLifePlugin.class")) {
            String pool = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
            assertTrue(pool.contains("LifeCompanionUiService"), "plugin must build the UI service");
            assertTrue(pool.contains("BukkitLifePluginRuntime"), "plugin must build the bounded DB runtime");
            assertTrue(pool.contains("system"), "plugin must use the live system clock");
            assertTrue(pool.contains("registerEvents"), "plugin class must register bridge events");
            assertTrue(pool.contains("getCommand"), "plugin class must register commands");
        }
    }

    @Test
    void uiServiceKeepsFeatureFlagsZeroInWave3() throws Exception {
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
