package dev.fugu.potions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PotionTuningTest {
    @Test
    void emptyConfigKeepsTheCodeDefaults() {
        PotionTuning tuning = PotionTuning.load(new FlatNumbers(Map.of()));
        assertDefaults(tuning);
        assertTrue(tuning.rejected().isEmpty());
        assertEquals(900, tuning.fovHoldTicks(PotionKind.FOV_WIDE));
        assertEquals(10, tuning.fovFadeTicks());
        assertEquals(2, tuning.amplifyCap("minecraft:resistance"));
        assertEquals(14, tuning.amplifyCaps().size());
    }

    @Test
    void shippedConfigMatchesTheDefaults() throws Exception {
        String yml;
        try (InputStream in = PotionTuningTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            assertTrue(in != null);
            yml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertFalse(yml.contains("ender_eye"));
        assertTrue(yml.contains("brew-ingredient: glass_pane"));
        assertTrue(yml.contains("shop-price: 600"));
        assertTrue(yml.contains("shop-price: 500"));
        assertTrue(yml.contains("shop-price: 300"));
        assertTrue(yml.contains("shop-price: 450"));
        assertTrue(yml.contains("double-xp-extra-cap: 50"));
        PotionTuning tuning = PotionTuning.load(FlatNumbers.parse(yml));
        assertDefaults(tuning);
        assertTrue(tuning.rejected().isEmpty(), tuning.rejected().toString());
    }

    @Test
    void invalidValuesFallBackAndValidOnesApply() {
        FlatNumbers numbers = new FlatNumbers(Map.of());
        numbers.put("kinds.amplify.duration-seconds", 0);
        numbers.put("kinds.low_gravity.duration-seconds", -5);
        numbers.put("kinds.fov_wide.duration-seconds", 45.5);
        numbers.put("kinds.dealt_up.duration-seconds", 12);
        numbers.put("tuning.high-gravity-fall-multiplier", 0.4);
        numbers.put("tuning.dealt-multiplier", "nope");
        numbers.put("tuning.dealt-boss-multiplier", Double.NaN);
        numbers.put("tuning.low-gravity-safe-fall", -1);
        numbers.put("tuning.fov-wide-multiplier", 2.0);
        numbers.put("tuning.fov-narrow-multiplier", 0.7);
        numbers.put("tuning.amplify-caps.resistance", -1);
        numbers.put("tuning.amplify-caps.speed", 3);
        numbers.put("tuning.amplify-caps.wither", 1);
        numbers.put("tuning.shrink-scale", -0.25);
        numbers.put("tuning.food-double-extra-cap", 4);
        numbers.put("tuning.double-xp-extra-cap", -10);
        numbers.put("kinds.magnet.duration-seconds", 75);

        PotionTuning tuning = PotionTuning.load(numbers);
        assertEquals(60, tuning.durationSeconds(PotionKind.AMPLIFY));
        assertEquals(60, tuning.durationSeconds(PotionKind.LOW_GRAVITY));
        assertEquals(45, tuning.durationSeconds(PotionKind.FOV_WIDE));
        assertEquals(12, tuning.durationSeconds(PotionKind.DEALT_UP));
        assertEquals(1.8, tuning.highGravityFallMultiplier(), 0.0);
        assertEquals(1.4, tuning.dealtMultiplier(), 0.0);
        assertEquals(1.2, tuning.dealtBossMultiplier(), 0.0);
        assertEquals(6.0, tuning.lowGravitySafeFall(), 0.0);
        assertEquals(1.4, tuning.fovMultiplier(PotionKind.FOV_WIDE), 0.0);
        assertEquals(0.7, tuning.fovMultiplier(PotionKind.FOV_NARROW), 0.0);
        assertEquals(2, tuning.amplifyCap("minecraft:resistance"));
        assertEquals(3, tuning.amplifyCap("minecraft:speed"));
        assertEquals(-0.25, tuning.shrinkScale(), 0.0);
        assertEquals(4, tuning.foodDoubleExtraCap());
        assertEquals(50, tuning.doubleXpExtraCap());
        assertEquals(75, tuning.durationSeconds(PotionKind.MAGNET));
        assertTrue(tuning.rejected().contains("tuning.double-xp-extra-cap"));
        assertTrue(tuning.rejected().contains("kinds.amplify.duration-seconds"));
        assertTrue(tuning.rejected().contains("tuning.high-gravity-fall-multiplier"));
        assertTrue(tuning.rejected().contains("tuning.amplify-caps.resistance"));
        assertTrue(tuning.rejected().contains("tuning.amplify-caps.wither"));
        assertFalse(tuning.rejected().contains("tuning.amplify-caps.speed"));

        PotionLogic logic = new PotionLogic(tuning);
        UUID player = UUID.randomUUID();
        logic.drink(player, PotionKind.DEALT_UP, 1_000L);
        assertTrue(logic.has(player, PotionKind.DEALT_UP, 12_999L));
        assertFalse(logic.has(player, PotionKind.DEALT_UP, 13_000L));
        assertEquals(18.0, PotionLogic.scaleFallDamage(10, true, tuning), 1e-9);
        assertEquals("効果2倍：時間が延びた（60秒）", PotionTexts.refreshed(PotionKind.AMPLIFY, tuning.durationSeconds(PotionKind.AMPLIFY)));
        assertEquals("与ダメ増になった（12秒）", PotionTexts.drank(PotionKind.DEALT_UP, tuning.durationSeconds(PotionKind.DEALT_UP)));
    }

    @Test
    void customFallMultiplierAndLowGravityStaySeparate() {
        FlatNumbers numbers = new FlatNumbers(Map.of());
        numbers.put("tuning.high-gravity-fall-multiplier", 2.0);
        numbers.put("tuning.low-gravity-safe-fall", 6);
        PotionTuning tuning = PotionTuning.load(numbers);
        assertEquals(20.0, PotionLogic.scaleFallDamage(10, true, tuning), 1e-9);
        assertEquals(10.0, PotionLogic.scaleFallDamage(10, false, tuning), 1e-9);
        assertEquals(6.0, tuning.modifiers(PotionKind.LOW_GRAVITY).get(1).amount(), 0.0);
        assertEquals(1, tuning.modifiers(PotionKind.HIGH_GRAVITY).size());
        assertEquals(1.4, PotionLogic.scaleDamage(1, true, false, false, tuning), 1e-9);
        assertEquals(1.0, PotionLogic.scaleFallDamage(1, true, PotionTuning.load(new FlatNumbers(Map.of("tuning.high-gravity-fall-multiplier", 1.0)))), 1e-9);
    }

    private static void assertDefaults(PotionTuning tuning) {
        for (PotionKind kind : PotionKind.values()) {
            assertEquals(PotionLogic.defaultDurationSeconds(kind), tuning.durationSeconds(kind), kind.id());
            assertEquals(PotionLogic.defaultDurationSeconds(kind) * 1_000L, tuning.durationMillis(kind), kind.id());
        }
        assertEquals(PotionLogic.DEALT_MULTIPLIER, tuning.dealtMultiplier(), 0.0);
        assertEquals(PotionLogic.DEALT_BOSS_MULTIPLIER, tuning.dealtBossMultiplier(), 0.0);
        assertEquals(PotionLogic.TAKEN_MULTIPLIER, tuning.takenMultiplier(), 0.0);
        assertEquals(PotionLogic.LOW_GRAVITY_SCALAR, tuning.lowGravityScalar(), 0.0);
        assertEquals(PotionLogic.HIGH_GRAVITY_SCALAR, tuning.highGravityScalar(), 0.0);
        assertEquals(PotionLogic.LOW_GRAVITY_SAFE_FALL, tuning.lowGravitySafeFall(), 0.0);
        assertEquals(PotionLogic.HIGH_GRAVITY_FALL_MULTIPLIER, tuning.highGravityFallMultiplier(), 0.0);
        assertEquals(PotionLogic.SHRINK_SCALE, tuning.shrinkScale(), 0.0);
        assertEquals(PotionLogic.GROW_SCALE, tuning.growScale(), 0.0);
        assertEquals(PotionLogic.FOV_WIDE_MULTIPLIER, tuning.fovMultiplier(PotionKind.FOV_WIDE), 0.0);
        assertEquals(PotionLogic.FOV_NARROW_MULTIPLIER, tuning.fovMultiplier(PotionKind.FOV_NARROW), 0.0);
        assertEquals(PotionLogic.SLIP_ADD, tuning.slipAdd(), 0.0);
        assertEquals(PotionLogic.SLIP_CAP, tuning.slipCap(), 0.0);
        assertEquals(PotionLogic.FOOD_DOUBLE_EXTRA_CAP, tuning.foodDoubleExtraCap());
        assertEquals(PotionLogic.FOOD_DOUBLE_SATURATION, tuning.foodDoubleSaturationMultiplier(), 0.0);
        assertEquals(PotionLogic.FOOD_HALF_DIVISOR, tuning.foodHalfDivisor());
        assertEquals(PotionLogic.DOUBLE_XP_EXTRA_CAP, tuning.doubleXpExtraCap());
        assertEquals(PotionLogic.GROWN_WIDTH, tuning.grownWidth(), 0.0);
        assertEquals(PotionLogic.GROWN_HEIGHT, tuning.grownHeight(), 0.0);
        assertEquals(PotionLogic.AMPLIFY_CAPS, tuning.amplifyCaps());
        assertEquals(-0.5, tuning.modifiers(PotionKind.LOW_GRAVITY).get(0).amount(), 0.0);
        assertEquals(6.0, tuning.modifiers(PotionKind.LOW_GRAVITY).get(1).amount(), 0.0);
        assertEquals(0.8, tuning.modifiers(PotionKind.HIGH_GRAVITY).get(0).amount(), 0.0);
    }

    private static final class FlatNumbers implements PotionTuning.ConfigNumbers {
        private final Map<String, Object> values;

        private FlatNumbers(Map<String, Object> values) {
            this.values = new LinkedHashMap<>(values);
        }

        void put(String path, Object value) {
            values.put(path, value);
        }

        @Override
        public boolean contains(String path) {
            if (values.containsKey(path)) {
                return true;
            }
            String prefix = path + ".";
            for (String key : values.keySet()) {
                if (key.startsWith(prefix)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public Double number(String path) {
            Object raw = values.get(path);
            if (!(raw instanceof Number number)) {
                return null;
            }
            double value = number.doubleValue();
            if (!Double.isFinite(value)) {
                return null;
            }
            return value;
        }

        @Override
        public Map<String, Double> section(String path) {
            String prefix = path + ".";
            LinkedHashMap<String, Double> out = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : values.entrySet()) {
                if (!entry.getKey().startsWith(prefix)) {
                    continue;
                }
                String child = entry.getKey().substring(prefix.length());
                if (child.isEmpty() || child.indexOf('.') >= 0) {
                    continue;
                }
                Object raw = entry.getValue();
                if (raw instanceof Number number && Double.isFinite(number.doubleValue())) {
                    out.put(child, number.doubleValue());
                } else {
                    out.put(child, Double.NaN);
                }
            }
            return out;
        }

        static FlatNumbers parse(String yml) {
            FlatNumbers out = new FlatNumbers(Map.of());
            List<String> stack = new ArrayList<>();
            List<Integer> indents = new ArrayList<>();
            for (String line : yml.split("\\R")) {
                if (line.isBlank() || line.trim().startsWith("#")) {
                    continue;
                }
                int indent = 0;
                while (indent < line.length() && line.charAt(indent) == ' ') {
                    indent++;
                }
                String trimmed = line.substring(indent).trim();
                int hash = trimmed.indexOf(" #");
                if (hash >= 0) {
                    trimmed = trimmed.substring(0, hash).trim();
                }
                int colon = trimmed.indexOf(':');
                if (colon <= 0) {
                    continue;
                }
                String key = trimmed.substring(0, colon).trim();
                String rest = trimmed.substring(colon + 1).trim();
                while (!indents.isEmpty() && indent <= indents.get(indents.size() - 1)) {
                    indents.remove(indents.size() - 1);
                    stack.remove(stack.size() - 1);
                }
                if (rest.isEmpty()) {
                    stack.add(key);
                    indents.add(indent);
                    continue;
                }
                String path = path(stack, key);
                if (rest.matches("-?\\d+(?:\\.\\d+)?")) {
                    out.put(path, Double.valueOf(rest));
                } else {
                    out.put(path, rest);
                }
            }
            return out;
        }

        private static String path(List<String> stack, String key) {
            if (stack.isEmpty()) {
                return key;
            }
            return String.join(".", stack) + "." + key;
        }
    }
}
