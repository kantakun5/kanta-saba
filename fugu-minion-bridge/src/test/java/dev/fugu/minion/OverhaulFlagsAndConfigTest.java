package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OverhaulFlagsAndConfigTest {

    @Test
    void flagsDefaultToFalse() {
        OverhaulFlags flags = OverhaulFlags.read(key -> null);
        assertFalse(flags.upgradesEnabled());
        assertFalse(flags.milestoneRewardsEnabled());
        assertFalse(flags.lifeXpEnabled());
        assertFalse(flags.panelActionsEnabled());
    }

    @Test
    void flagsReadExplicitTrueOnly() {
        Map<String, Boolean> values =
                Map.of(
                        OverhaulFlags.KEY_UPGRADES, true,
                        OverhaulFlags.KEY_LIFE_XP, true);
        OverhaulFlags flags = OverhaulFlags.read(values::get);
        assertTrue(flags.upgradesEnabled());
        assertFalse(flags.milestoneRewardsEnabled());
        assertTrue(flags.lifeXpEnabled());
        assertFalse(flags.panelActionsEnabled());
    }

    @Test
    void readThrowsFailClosed() {
        OverhaulFlags flags =
                OverhaulFlags.read(
                        key -> {
                            throw new IllegalStateException("boom");
                        });
        assertEquals(OverhaulFlags.allDisabled(), flags);
    }

    @Test
    void bundledConfigDefaultsIntervalFiveAndFlagsOff() throws Exception {
        String config = readResource("/config.yml");
        assertTrue(config.contains("interval-minutes: 5"), config);
        assertTrue(config.contains("upgrades-enabled: false"), config);
        assertTrue(config.contains("milestone-rewards-enabled: false"), config);
        assertTrue(config.contains("life-xp-enabled: false"), config);
        assertTrue(config.contains("panel-actions-enabled: false"), config);
    }

    @Test
    void pluginYmlAndTextsUsageIncludeRun() throws Exception {
        String pluginYml = readResource("/plugin.yml");
        assertTrue(pluginYml.contains("/minionsell [on|off|status|run]"), pluginYml);
        assertEquals("使い方: /minionsell [on|off|status|run]", MinionTexts.usage());
    }

    private static String readResource(String path) throws Exception {
        try (InputStream in = OverhaulFlagsAndConfigTest.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new AssertionError("missing resource " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
