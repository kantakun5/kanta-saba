package dev.fugu.qol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QolConfigTest {

    @TempDir Path tempDir;

    @Test
    void defaultsCoverAll23Features() {
        QolConfig config = QolConfig.defaults();
        assertTrue(config.enabled());
        assertEquals(23, QolConfig.Feature.values().length);
        for (QolConfig.Feature feature : QolConfig.Feature.values()) {
            assertTrue(config.featureEnabled(feature), feature.id());
        }
        assertEquals(java.util.Set.of("fugu_raid", "fugu_lounge", "fugu_hunt_arena"), config.excludedWorlds());
        assertTrue(config.isWorldExcluded("fugu_raid"));
        assertFalse(config.isWorldExcluded("world"));
        assertEquals(500L, config.knockOnDoorCooldownMs());
        assertEquals(200, config.creeperDelayTicks());
        assertEquals(4, config.creeperRestoreTicksPerCell());
        assertEquals(1024, config.creeperMaxCellsPerWorld());
        assertEquals(128, config.creeperMaxCellsPerExplosion());
        assertEquals(30, config.bedCooldownSeconds());
        assertEquals(5, config.bedMaxBeds());
        assertEquals(15, config.announcementIntervalMinutes());
        assertEquals(2.0, config.lightningBoostMultiplier(), 0.0001);
        assertEquals(2, config.loaderMaxPerPlayer());
        assertEquals(1, config.loaderMaxPerChunk());
        assertEquals(24, config.loaderMaxTotal());
        assertEquals(259_200_000L, config.loaderMaxFuelMs());
        assertEquals(QolConfig.FUEL_COAL_MS, config.fuelMsFor("COAL"));
        assertEquals(QolConfig.FUEL_BLAZE_ROD_MS, config.fuelMsFor("blaze_rod"));
    }

    @Test
    void bundledConfigYmlMatchesDefaults() throws Exception {
        File file = new File("src/main/resources/config.yml");
        assertTrue(file.isFile(), "config.yml fixture must exist at " + file.getAbsolutePath());
        QolConfig config = QolConfig.loadStrict(file.toPath());
        QolConfig defaults = QolConfig.defaults();
        assertEquals(defaults.excludedWorlds(), config.excludedWorlds());
        assertEquals(defaults.knockOnDoorCooldownMs(), config.knockOnDoorCooldownMs());
        assertEquals(defaults.loaderMaxTotal(), config.loaderMaxTotal());
        assertEquals(defaults.loaderFuels(), config.loaderFuels());
        for (QolConfig.Feature feature : QolConfig.Feature.values()) {
            assertEquals(defaults.featureEnabled(feature), config.featureEnabled(feature), feature.configKey());
        }
    }

    @Test
    void strictParseRejectsUnknownAndMistypedValues() {
        YamlConfiguration unknown = new YamlConfiguration();
        unknown.set("features.not-a-feature", true);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(unknown));

        YamlConfiguration mistyped = new YamlConfiguration();
        mistyped.set("features.catnip", "yes-please");
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(mistyped));

        YamlConfiguration outOfRange = new YamlConfiguration();
        outOfRange.set("multiple-bed-spawn.max-beds", 0);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(outOfRange));

        YamlConfiguration badVersion = new YamlConfiguration();
        badVersion.set("config-version", 99);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(badVersion));
    }

    @Test
    void unknownTopLevelAndSectionKeysAreRejected() {
        YamlConfiguration top = new YamlConfiguration();
        top.set("feature", true); // typo of a top-level key must not be silently ignored
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(top));

        YamlConfiguration creeper = new YamlConfiguration();
        creeper.set("creeper-recover.max-cells", 10);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(creeper));

        YamlConfiguration beds = new YamlConfiguration();
        beds.set("multiple-bed-spawn.max-bed", 3);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(beds));

        YamlConfiguration announcements = new YamlConfiguration();
        announcements.set("periodic-announcements.interval-minute", 5);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(announcements));

        YamlConfiguration loader = new YamlConfiguration();
        loader.set("fuel-chunk-loader.max-tota", 24);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(loader));
    }

    @Test
    void structuralCapsAreEnforcedAtSpecValues() {
        YamlConfiguration total = new YamlConfiguration();
        total.set("fuel-chunk-loader.max-total", 25);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(total));

        YamlConfiguration perPlayer = new YamlConfiguration();
        perPlayer.set("fuel-chunk-loader.max-per-player", 25);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(perPlayer));

        YamlConfiguration maxFuel = new YamlConfiguration();
        maxFuel.set("fuel-chunk-loader.max-fuel-ms", 259_200_001L);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(maxFuel));

        YamlConfiguration creeperWorld = new YamlConfiguration();
        creeperWorld.set("creeper-recover.max-cells-per-world", 1025);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(creeperWorld));

        YamlConfiguration creeperExplosion = new YamlConfiguration();
        creeperExplosion.set("creeper-recover.max-cells-per-explosion", 129);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(creeperExplosion));

        YamlConfiguration beds = new YamlConfiguration();
        beds.set("multiple-bed-spawn.max-beds", 6);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(beds));
    }

    @Test
    void fuelAndCrossFieldConditionsAreEnforced() {
        YamlConfiguration zeroFuel = new YamlConfiguration();
        zeroFuel.set("fuel-chunk-loader.fuels.COAL", 0);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(zeroFuel));

        YamlConfiguration negativeFuel = new YamlConfiguration();
        negativeFuel.set("fuel-chunk-loader.fuels.COAL", -1);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(negativeFuel));

        YamlConfiguration fuelOverMax = new YamlConfiguration();
        fuelOverMax.set("fuel-chunk-loader.max-fuel-ms", 1000L);
        fuelOverMax.set("fuel-chunk-loader.fuels.COAL", 1001L);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(fuelOverMax));

        YamlConfiguration perPlayerOverTotal = new YamlConfiguration();
        perPlayerOverTotal.set("fuel-chunk-loader.max-total", 2);
        perPlayerOverTotal.set("fuel-chunk-loader.max-per-player", 3);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(perPlayerOverTotal));

        YamlConfiguration perChunkOverTotal = new YamlConfiguration();
        perChunkOverTotal.set("fuel-chunk-loader.max-total", 1);
        perChunkOverTotal.set("fuel-chunk-loader.max-per-chunk", 2);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(perChunkOverTotal));

        YamlConfiguration explosionOverWorld = new YamlConfiguration();
        explosionOverWorld.set("creeper-recover.max-cells-per-world", 100);
        explosionOverWorld.set("creeper-recover.max-cells-per-explosion", 101);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(explosionOverWorld));
    }

    @Test
    void exactSpecCapsAreAccepted() {
        YamlConfiguration exact = new YamlConfiguration();
        exact.set("fuel-chunk-loader.max-total", 24);
        exact.set("fuel-chunk-loader.max-per-player", 24);
        exact.set("fuel-chunk-loader.max-per-chunk", 1);
        exact.set("fuel-chunk-loader.max-fuel-ms", 259_200_000L);
        exact.set("fuel-chunk-loader.fuels.COAL", 259_200_000L);
        exact.set("creeper-recover.max-cells-per-world", 1024);
        exact.set("creeper-recover.max-cells-per-explosion", 128);
        exact.set("multiple-bed-spawn.max-beds", 5);
        QolConfig config = QolConfig.parse(exact);
        assertEquals(24, config.loaderMaxTotal());
        assertEquals(24, config.loaderMaxPerPlayer());
        assertEquals(259_200_000L, config.loaderMaxFuelMs());
        assertEquals(1024, config.creeperMaxCellsPerWorld());
        assertEquals(128, config.creeperMaxCellsPerExplosion());
        assertEquals(5, config.bedMaxBeds());
    }

    /** Strict load must throw, and the plugin-style shrink of that exception is allDisabled(). */
    private static void assertBrokenYamlFallsBackAllDisabled(String raw) {
        assertThrows(InvalidConfigurationException.class, () -> QolConfig.loadStrict(raw));
        QolConfig effective;
        try {
            effective = QolConfig.loadStrict(raw);
        } catch (Exception ex) {
            effective = QolConfig.allDisabled();
        }
        assertFalse(effective.enabled(), "broken YAML must shrink to disabled");
        for (QolConfig.Feature feature : QolConfig.Feature.values()) {
            assertFalse(effective.featureEnabled(feature), feature.id());
        }
    }

    @Test
    void brokenYamlSyntaxFailsStrictLoadAndFallsBackAllDisabled() {
        // Unclosed flow bracket.
        assertBrokenYamlFallsBackAllDisabled("enabled: [true\n");
        // Broken indentation (second key dedents inconsistently).
        assertBrokenYamlFallsBackAllDisabled("features:\n    catnip: true\n  totem-replacer: true\n");
        // Duplicate top-level key (SnakeYAML duplicate-key rejection).
        assertBrokenYamlFallsBackAllDisabled("enabled: true\nenabled: false\n");
        // Root is a sequence, not a mapping.
        assertBrokenYamlFallsBackAllDisabled("- just\n- a\n- list\n");
        // config-version present but null (must be caught before Bukkit drops the key).
        assertBrokenYamlFallsBackAllDisabled("config-version:\nenabled: true\n");
        // Empty document.
        assertBrokenYamlFallsBackAllDisabled("");
    }

    @Test
    void strictLoadFromPathRejectsBrokenFileAndMissingFile() throws Exception {
        Path broken = tempDir.resolve("config.yml");
        Files.writeString(broken, "enabled: [true\n", StandardCharsets.UTF_8);
        assertThrows(InvalidConfigurationException.class, () -> QolConfig.loadStrict(broken));
        assertThrows(IOException.class, () -> QolConfig.loadStrict(tempDir.resolve("does-not-exist.yml")));

        Path valid = tempDir.resolve("valid.yml");
        Files.writeString(valid, "enabled: false\n", StandardCharsets.UTF_8);
        QolConfig config = QolConfig.loadStrict(valid);
        assertFalse(config.enabled());
    }

    @Test
    void explicitEmptyFuelsIsAcceptedAsEmptyTable() throws Exception {
        QolConfig config = QolConfig.loadStrict("fuel-chunk-loader:\n  fuels: {}\n");
        assertTrue(config.loaderFuels().isEmpty(), "explicit fuels: {} means no fuel items, not defaults");
        assertEquals(null, config.fuelMsFor("COAL"));
    }

    @Test
    void duplicateNormalizedFuelKeysAreRejected() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("fuel-chunk-loader.fuels.COAL", 1000L);
        config.set("fuel-chunk-loader.fuels.coal", 2000L);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(config));
    }

    @Test
    void fuelKeysMustBeValidMaterialNames() {
        // Dash / space inside the name can never be a Material name.
        YamlConfiguration dash = new YamlConfiguration();
        dash.set("fuel-chunk-loader.fuels.COAL-BLOCK", 1000L);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(dash));

        YamlConfiguration space = new YamlConfiguration();
        space.set("fuel-chunk-loader.fuels.COAL BLOCK", 1000L);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(space));

        // Uppercase-looking but not a real Material (the Paper registry resolves COAL in this
        // JVM, so an unresolvable name is rejected here; in a registry-less JVM only the
        // pattern check above applies).
        YamlConfiguration unknown = new YamlConfiguration();
        unknown.set("fuel-chunk-loader.fuels.NOT_A_REAL_MATERIAL_XYZ", 1000L);
        assertThrows(QolConfig.QolConfigException.class, () -> QolConfig.parse(unknown));

        // Lowercase real material names are normalized to uppercase and accepted.
        YamlConfiguration lowercase = new YamlConfiguration();
        lowercase.set("fuel-chunk-loader.fuels.coal", 1000L);
        QolConfig config = QolConfig.parse(lowercase);
        assertEquals(1000L, config.fuelMsFor("COAL"));
        assertEquals(java.util.Set.of("COAL"), config.loaderFuels().keySet());
    }

    @Test
    void allDisabledTurnsEveryFeatureOff() {
        QolConfig config = QolConfig.allDisabled();
        assertFalse(config.enabled());
        for (QolConfig.Feature feature : QolConfig.Feature.values()) {
            assertFalse(config.featureEnabled(feature), feature.id());
            assertEquals(Boolean.FALSE, config.features().get(feature), feature.id());
        }
    }
}
