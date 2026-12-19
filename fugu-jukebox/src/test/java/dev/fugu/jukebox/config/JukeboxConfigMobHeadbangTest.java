package dev.fugu.jukebox.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JukeboxConfigMobHeadbangTest {
    private static final Set<String> GROUP_KEYS = Set.of(
            "quad", "humanoid", "arthropod", "small", "slime", "floating", "heavy", "default"
    );

    private static YamlConfiguration baseYaml() {
        return new YamlConfiguration();
    }

    private static JukeboxConfig fromBukkit(YamlConfiguration yml, Path dir) {
        yml.set("media.gateway-base-url", "https://media.example.com");
        yml.set("media.gateway-shared-secret", "test-secret-0123456789");
        return JukeboxConfig.fromBukkit(yml, dir);
    }

    private static JukeboxConfig masterConfig(
            Path dir, boolean allowTamed, boolean allowNamed, double threshold, int spread,
            Map<String, Boolean> groups) {
        return new JukeboxConfig(
                "yt-dlp", "ffmpeg", "ffprobe",
                "opus", 192, false,
                1800, 50, 2, 16, 3,
                180, 600, 300,
                10_000_000L, 50_000_000L, 100_000_000L, Set.of("youtube.com"),
                JukeboxConfig.MediaMode.GATEWAY, "https://media.example.com", "http://127.0.0.1:8787",
                "test-secret-0123456789", false, true, false,
                "deploy-test", dir.resolve("media"), "127.0.0.1", 28765, "",
                900L, 600L,
                48.0, true, 24.0, 32, 64, true,
                allowTamed, allowNamed, threshold, spread, groups
        );
    }

    private static void assertAllGroups(JukeboxConfig cfg, boolean expected) {
        assertEquals(GROUP_KEYS, cfg.mobHeadbangGroups().keySet());
        for (String key : GROUP_KEYS) {
            assertEquals(expected, cfg.mobHeadbangGroups().get(key), "group " + key);
        }
    }

    @Test
    void missingNewKeysUseSection43Defaults(@TempDir Path dir) {
        JukeboxConfig cfg = fromBukkit(baseYaml(), dir);
        assertTrue(cfg.mobHeadbangAllowTamedPets());
        assertTrue(cfg.mobHeadbangAllowNamedVillagers());
        assertEquals(0.62, cfg.mobHeadbangHypeThreshold(), 0.0);
        assertEquals(90, cfg.mobHeadbangPhaseSpreadMs());
        assertAllGroups(cfg, true);
        // Existing four playback keys remain untouched by the new keys.
        assertTrue(cfg.mobHeadbangDefault());
        assertEquals(24.0, cfg.mobHeadbangRadius(), 0.0);
        assertEquals(32, cfg.mobHeadbangMaxPerSession());
        assertEquals(64, cfg.mobHeadbangGlobalTickCap());
    }

    @Test
    void explicitNewKeysAreRead(@TempDir Path dir) {
        YamlConfiguration yml = baseYaml();
        yml.set("playback.mob-headbang-allow-tamed-pets", false);
        yml.set("playback.mob-headbang-allow-named-villagers", true);
        yml.set("playback.mob-headbang-hype-threshold", 0.4);
        yml.set("playback.mob-headbang-phase-spread-ms", 120);
        yml.set("playback.mob-headbang-groups.quad", false);
        yml.set("playback.mob-headbang-groups.heavy", false);
        JukeboxConfig cfg = fromBukkit(yml, dir);
        assertFalse(cfg.mobHeadbangAllowTamedPets());
        assertTrue(cfg.mobHeadbangAllowNamedVillagers());
        assertEquals(0.4, cfg.mobHeadbangHypeThreshold(), 0.0);
        assertEquals(120, cfg.mobHeadbangPhaseSpreadMs());
        assertEquals(GROUP_KEYS, cfg.mobHeadbangGroups().keySet());
        assertFalse(cfg.mobHeadbangGroups().get("quad"));
        assertFalse(cfg.mobHeadbangGroups().get("heavy"));
        assertTrue(cfg.mobHeadbangGroups().get("humanoid"));
        assertTrue(cfg.mobHeadbangGroups().get("default"));
    }

    @Test
    void allowKeysWithWrongTypeFallBackToFalseNotDefault(@TempDir Path dir) {
        YamlConfiguration yml = baseYaml();
        yml.set("playback.mob-headbang-allow-tamed-pets", "yes");
        yml.set("playback.mob-headbang-allow-named-villagers", 1);
        JukeboxConfig cfg = fromBukkit(yml, dir);
        assertFalse(cfg.mobHeadbangAllowTamedPets());
        assertFalse(cfg.mobHeadbangAllowNamedVillagers());
    }

    @Test
    void hypeThresholdClampsFiniteOutOfRangeValues(@TempDir Path dir) {
        YamlConfiguration low = baseYaml();
        low.set("playback.mob-headbang-hype-threshold", -0.5);
        assertEquals(0.0, fromBukkit(low, dir).mobHeadbangHypeThreshold(), 0.0);

        YamlConfiguration high = baseYaml();
        high.set("playback.mob-headbang-hype-threshold", 1.7);
        assertEquals(1.0, fromBukkit(high, dir).mobHeadbangHypeThreshold(), 0.0);

        YamlConfiguration integer = baseYaml();
        integer.set("playback.mob-headbang-hype-threshold", 1);
        assertEquals(1.0, fromBukkit(integer, dir).mobHeadbangHypeThreshold(), 0.0);
    }

    @Test
    void hypeThresholdStringNaNAndInfinityFallBackToDefault(@TempDir Path dir) {
        YamlConfiguration string = baseYaml();
        string.set("playback.mob-headbang-hype-threshold", "0.5");
        assertEquals(0.62, fromBukkit(string, dir).mobHeadbangHypeThreshold(), 0.0);

        YamlConfiguration nan = baseYaml();
        nan.set("playback.mob-headbang-hype-threshold", Double.NaN);
        double nanValue = fromBukkit(nan, dir).mobHeadbangHypeThreshold();
        assertEquals(0.62, nanValue, 0.0);
        assertFalse(nanValue == 0.0, "NaN must never degrade to 0.0 (always-hype)");

        YamlConfiguration inf = baseYaml();
        inf.set("playback.mob-headbang-hype-threshold", Double.POSITIVE_INFINITY);
        assertEquals(0.62, fromBukkit(inf, dir).mobHeadbangHypeThreshold(), 0.0);
    }

    @Test
    void phaseSpreadAcceptsOnlyIntsAndClamps(@TempDir Path dir) {
        assertSpread(dir, 200, 200);
        assertSpread(dir, 300, 250);
        assertSpread(dir, -5, 0);
        // Double 120.0 is a type error for this key even though it is integral.
        assertSpread(dir, 120.0, 90);
        assertSpread(dir, 45.7, 90);
        assertSpread(dir, "120", 90);
        assertSpread(dir, 120L, 90);
    }

    private static void assertSpread(Path dir, Object raw, int expected) {
        YamlConfiguration yml = baseYaml();
        yml.set("playback.mob-headbang-phase-spread-ms", raw);
        assertEquals(expected, fromBukkit(yml, dir).mobHeadbangPhaseSpreadMs(),
                "raw=" + raw + " (" + raw.getClass().getSimpleName() + ")");
    }

    @Test
    void groupChildWithWrongTypeFallsToFalseOnlyForThatGroup(@TempDir Path dir) {
        YamlConfiguration yml = baseYaml();
        yml.set("playback.mob-headbang-groups.quad", "true");
        yml.set("playback.mob-headbang-groups.slime", false);
        JukeboxConfig cfg = fromBukkit(yml, dir);
        assertFalse(cfg.mobHeadbangGroups().get("quad"));
        assertFalse(cfg.mobHeadbangGroups().get("slime"));
        assertTrue(cfg.mobHeadbangGroups().get("humanoid"));
        assertTrue(cfg.mobHeadbangGroups().get("default"));
    }

    @Test
    void groupsParentPresentButNotASectionDisablesAllGroups(@TempDir Path dir) {
        YamlConfiguration boolParent = baseYaml();
        boolParent.set("playback.mob-headbang-groups", true);
        assertAllGroups(fromBukkit(boolParent, dir), false);

        YamlConfiguration stringParent = baseYaml();
        stringParent.set("playback.mob-headbang-groups", "on");
        assertAllGroups(fromBukkit(stringParent, dir), false);
    }

    @Test
    void constructorNormalizesNewValues(@TempDir Path dir) {
        assertEquals(0.62, masterConfig(dir, true, true, Double.NaN, 90, null)
                .mobHeadbangHypeThreshold(), 0.0);
        assertEquals(0.62, masterConfig(dir, true, true, Double.POSITIVE_INFINITY, 90, null)
                .mobHeadbangHypeThreshold(), 0.0);
        assertEquals(1.0, masterConfig(dir, true, true, 2.0, 90, null)
                .mobHeadbangHypeThreshold(), 0.0);
        assertEquals(0.0, masterConfig(dir, true, true, -1.0, 90, null)
                .mobHeadbangHypeThreshold(), 0.0);
        assertEquals(250, masterConfig(dir, true, true, 0.62, 999, null).mobHeadbangPhaseSpreadMs());
        assertEquals(0, masterConfig(dir, true, true, 0.62, -3, null).mobHeadbangPhaseSpreadMs());

        // null map => all true; null value => missing (true); unknown keys are discarded.
        Map<String, Boolean> groups = new HashMap<>();
        groups.put("quad", null);
        groups.put("slime", false);
        groups.put("bogus", false);
        JukeboxConfig cfg = masterConfig(dir, false, true, 0.62, 90, groups);
        assertFalse(cfg.mobHeadbangAllowTamedPets());
        assertTrue(cfg.mobHeadbangAllowNamedVillagers());
        assertEquals(GROUP_KEYS, cfg.mobHeadbangGroups().keySet());
        assertTrue(cfg.mobHeadbangGroups().get("quad"));
        assertFalse(cfg.mobHeadbangGroups().get("slime"));
        assertThrows(UnsupportedOperationException.class,
                () -> cfg.mobHeadbangGroups().put("quad", false));
    }

    @Test
    void legacyConstructorsDelegateWithSection43Defaults(@TempDir Path dir) {
        JukeboxConfig shortForm = new JukeboxConfig(
                "yt-dlp", "ffmpeg", "ffprobe",
                "opus", 192, false,
                1800, 50, 2, 16, 3,
                180, 600, 300,
                10_000_000L, 50_000_000L, 100_000_000L, Set.of("youtube.com"),
                JukeboxConfig.MediaMode.GATEWAY, "https://media.example.com", "http://127.0.0.1:8787",
                "test-secret-0123456789", false, true,
                "deploy-test", dir.resolve("media"), "127.0.0.1", 28765, "",
                900L, 600L,
                48.0, true, 24.0, 32, 64, true
        );
        assertSection43Defaults(shortForm);

        JukeboxConfig longForm = new JukeboxConfig(
                "yt-dlp", "ffmpeg", "ffprobe",
                "opus", 192, false,
                1800, 50, 2, 16, 3,
                180, 600, 300,
                10_000_000L, 50_000_000L, 100_000_000L, Set.of("youtube.com"),
                JukeboxConfig.MediaMode.GATEWAY, "https://media.example.com", "http://127.0.0.1:8787",
                "test-secret-0123456789", false, true, false,
                "deploy-test", dir.resolve("media"), "127.0.0.1", 28765, "",
                900L, 600L,
                48.0, true, 24.0, 32, 64, true
        );
        assertSection43Defaults(longForm);
    }

    private static void assertSection43Defaults(JukeboxConfig cfg) {
        assertTrue(cfg.mobHeadbangAllowTamedPets());
        assertTrue(cfg.mobHeadbangAllowNamedVillagers());
        assertEquals(0.62, cfg.mobHeadbangHypeThreshold(), 0.0);
        assertEquals(90, cfg.mobHeadbangPhaseSpreadMs());
        assertAllGroups(cfg, true);
    }
}
