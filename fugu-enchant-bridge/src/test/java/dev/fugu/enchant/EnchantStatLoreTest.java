package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class EnchantStatLoreTest {
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    @Test
    void protectionShowsPercentAndInvincibleAtCap() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.protection", 2048);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        List<String> max = plain("protection", 2048, cfg);
        assertTrue(max.stream().anyMatch(s -> s.contains("実効")), max.toString());
        assertTrue(max.stream().anyMatch(s -> s.contains("無敵")), max.toString());

        List<String> low = plain("protection", 40, cfg);
        assertTrue(low.stream().anyMatch(s -> s.contains("−1.95%")), low.toString());
        assertFalse(low.stream().anyMatch(s -> s.contains("無敵")), low.toString());
    }

    @Test
    void sharpnessShowsBonusAndCap() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.sharpness", 2048);
        yaml.set("bonus-damage-cap", 0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        List<String> lines = plain("sharpness", 2048, cfg);
        assertTrue(lines.stream().anyMatch(s -> s.contains("+1024.5ダメ")), lines.toString());
    }

    @Test
    void durabilityFormattedLine() {
        assertEquals("耐久 0/10", DurabilityDisplay.loreLine(new DurabilityDisplay.State(0, 10)));
        assertEquals("耐久 2049/2049", DurabilityDisplay.loreLine(new DurabilityDisplay.State(2049, 2049)));
    }

    @Test
    void infinityShowsRemainingUses() {
        assertEquals(
                "無限 残り99/100回",
                InfinityDisplay.loreLine(new InfinityDisplay.State(99, 100)));
    }

    @Test
    void fortuneShowsRolls() {
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(new YamlConfiguration());
        List<String> lines = plain("fortune", 8, cfg);
        assertTrue(lines.stream().anyMatch(s -> s.contains("幸運×8")), lines.toString());
    }

    @Test
    void lureShowsShorterWaitAsLevelRises() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.lure", 2048);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        List<String> low = plain("lure", 10, cfg);
        List<String> high = plain("lure", 500, cfg);
        List<String> max = plain("lure", 2048, cfg);
        assertTrue(low.stream().anyMatch(s -> s.contains("短縮")), low.toString());
        assertTrue(high.stream().anyMatch(s -> s.contains("短縮")), high.toString());
        assertTrue(max.stream().anyMatch(s -> s.contains("即釣り")), max.toString());
        int lowPct = percentOf(low);
        int highPct = percentOf(high);
        assertTrue(highPct > lowPct, "low=" + lowPct + " high=" + highPct);
    }

    @Test
    void luckOfTheSeaShowsExtrasAndGachaMultiplier() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.luck_of_the_sea", 2048);
        yaml.set("luck-of-the-sea-extras-at-max", 32);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        List<String> max = plain("luck_of_the_sea", 2048, cfg);
        List<String> mid = plain("luck_of_the_sea", 1024, cfg);
        assertTrue(max.stream().anyMatch(s -> s.contains("釣+32/ガチャ×10")), max.toString());
        assertTrue(mid.stream().anyMatch(s -> s.contains("釣+16/ガチャ×5.5")), mid.toString());
    }

    private static int percentOf(List<String> lines) {
        for (String line : lines) {
            int idx = line.indexOf("短縮");
            if (idx >= 0) {
                String tail = line.substring(idx + 2).replace("%", "").trim();
                return Integer.parseInt(tail);
            }
        }
        return -1;
    }

    private static List<String> plain(String key, int level, EnchantBridgeConfig cfg) {
        return EnchantStatLore.buildForKey(key, level, cfg).stream().map(PLAIN::serialize).toList();
    }
}
