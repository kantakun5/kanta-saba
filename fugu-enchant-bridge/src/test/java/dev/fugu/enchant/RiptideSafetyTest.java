package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/**
 * B-131 Riptide: user chose the loose 12.0 b/t / 5 tick option. Main hand only; the off-hand level
 * is deliberately ignored (vanilla behaviour).
 */
final class RiptideSafetyTest {
    @Test
    void defaultsAreTwelveAndFive() {
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(new YamlConfiguration());
        assertEquals(12.0, cfg.riptideStrengthCap(), 1e-9);
        assertEquals(5, cfg.riptideCooldownTicks());
        assertEquals(12.0, cfg.riptideStrength(2048), 1e-9);
        assertEquals(12.0, cfg.riptideStrength(4_194_304), 1e-9);
        assertEquals(0.0, cfg.riptideStrength(0), 1e-9);
        assertEquals(1.8, cfg.riptideStrength(1), 1e-9);
        assertEquals(2.4, cfg.riptideStrength(2), 1e-9);
        assertEquals(3.0, cfg.riptideStrength(3), 1e-9);
    }

    @Test
    void invalidZeroAndNegativeFallBackToTwelveAndFive() {
        EnchantBridgeConfig cfg =
                new EnchantBridgeConfig(
                        yaml(
                                "riptide-strength-cap", 0.0,
                                "riptide-cooldown-ticks", 0));
        assertEquals(12.0, cfg.riptideStrengthCap(), 1e-9);
        assertEquals(5, cfg.riptideCooldownTicks());

        EnchantBridgeConfig negative =
                new EnchantBridgeConfig(
                        yaml(
                                "riptide-strength-cap", -1.0,
                                "riptide-cooldown-ticks", -1));
        assertEquals(12.0, negative.riptideStrengthCap(), 1e-9);
        assertEquals(5, negative.riptideCooldownTicks());

        EnchantBridgeConfig nan =
                new EnchantBridgeConfig(yaml("riptide-strength-cap", Double.NaN));
        assertEquals(12.0, nan.riptideStrengthCap(), 1e-9);

        EnchantBridgeConfig infinity =
                new EnchantBridgeConfig(yaml("riptide-strength-cap", Double.POSITIVE_INFINITY));
        assertEquals(12.0, infinity.riptideStrengthCap(), 1e-9);
        EnchantBridgeConfig negativeInfinity =
                new EnchantBridgeConfig(yaml("riptide-strength-cap", Double.NEGATIVE_INFINITY));
        assertEquals(12.0, negativeInfinity.riptideStrengthCap(), 1e-9);
    }

    @Test
    void explicitLowerCapAndLongerCooldownAreHonoured() {
        EnchantBridgeConfig cfg =
                new EnchantBridgeConfig(
                        yaml(
                                "riptide-strength-cap", 3.0,
                                "riptide-cooldown-ticks", 10));
        assertEquals(3.0, cfg.riptideStrength(2048), 1e-9);
        assertEquals(10, cfg.riptideCooldownTicks());

        // A cooldown shorter than the user-selected floor is not allowed to bypass 5 ticks.
        EnchantBridgeConfig tooShort =
                new EnchantBridgeConfig(yaml("riptide-cooldown-ticks", 1));
        assertEquals(5, tooShort.riptideCooldownTicks());

        // A strength above the user cap is clamped, never raised.
        EnchantBridgeConfig tooStrong =
                new EnchantBridgeConfig(yaml("riptide-strength-cap", 999.0));
        assertEquals(12.0, tooStrong.riptideStrength(2048), 1e-9);
    }

    @Test
    void onlyTheMainHandContributes() {
        // High off-hand level must not change the main-hand result.
        assertEquals(1, TridentEnchantBridgeListener.riptideSoftLevel(1, 2048, 2048));
        assertEquals(2048, TridentEnchantBridgeListener.riptideSoftLevel(2048, 0, 2048));
        assertEquals(0, TridentEnchantBridgeListener.riptideSoftLevel(0, 2048, 2048));
        // Cap is applied after the main-hand soft level.
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(new YamlConfiguration());
        int mainOnly = TridentEnchantBridgeListener.riptideSoftLevel(2048, 2048, 2048);
        assertEquals(12.0, cfg.riptideStrength(mainOnly), 1e-9);
    }

    @Test
    void cooldownGateBlocksSpamAndFailedConditions() {
        // First use is allowed.
        assertTrue(TridentEnchantBridgeListener.canStartRiptide(false, true, 1));
        // Second use while the 5-tick cooldown is active is refused.
        assertFalse(TridentEnchantBridgeListener.canStartRiptide(true, true, 1));
        // Wrong environment (not water/rain) does not launch or consume a cooldown.
        assertFalse(TridentEnchantBridgeListener.canStartRiptide(false, false, 1));
        // No main-hand Riptide.
        assertFalse(TridentEnchantBridgeListener.canStartRiptide(false, true, 0));
    }

    @Test
    void vanillaPreCancelIsHandledButLaterPluginCancelIsRespected() {
        // Paper pre-cancels RIGHT_CLICK_AIR because vanilla itself does nothing there. That
        // cancellation is ours to handle (the item use result is checked separately).
        assertTrue(TridentEnchantBridgeListener.shouldHandleInteract(true, true));
        // Not cancelled at all: normal path.
        assertTrue(TridentEnchantBridgeListener.shouldHandleInteract(false, false));
        // A plugin/protection cancelled after LOWEST: never bypass it.
        assertFalse(TridentEnchantBridgeListener.shouldHandleInteract(false, true));
    }

    private static YamlConfiguration yaml(Object... pairs) {
        YamlConfiguration yaml = new YamlConfiguration();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            yaml.set((String) pairs[i], pairs[i + 1]);
        }
        return yaml;
    }
}
