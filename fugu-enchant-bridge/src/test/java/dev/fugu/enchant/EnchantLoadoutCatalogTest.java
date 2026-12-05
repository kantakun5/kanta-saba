package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class EnchantLoadoutCatalogTest {
    @Test
    void protectionShowsSummedLevelAndClampedCut() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("protection-per-level", 0.5);
        yaml.set("protection-flat-cap", 10.0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        LinkedHashMap<String, Integer> levels = new LinkedHashMap<>();
        levels.put("protection", 120);
        List<String> lines = EnchantLoadoutCatalog.toLines(EnchantLoadoutCatalog.rowsFromLevels(levels, cfg));
        assertTrue(lines.stream().anyMatch(s -> s.contains("防護  合計Lv120  −10.00カット*")), lines.toString());
    }

    @Test
    void luckOfTheSeaShowsExtrasAndGachaPercent() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.luck_of_the_sea", 2048);
        yaml.set("luck-of-the-sea-extras-at-max", 32);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        LinkedHashMap<String, Integer> levels = new LinkedHashMap<>();
        levels.put("luck_of_the_sea", 1024);
        List<String> lines = EnchantLoadoutCatalog.toLines(EnchantLoadoutCatalog.rowsFromLevels(levels, cfg));
        assertTrue(lines.stream().anyMatch(s -> s.equals("宝釣り  合計Lv1024  +16個  ガチャ11%")), lines.toString());
    }

    @Test
    void groupsKeepOrder() {
        YamlConfiguration yaml = new YamlConfiguration();
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        LinkedHashMap<String, Integer> levels = new LinkedHashMap<>();
        levels.put("protection", 4);
        levels.put("sharpness", 5);
        levels.put("luck_of_the_sea", 1);
        List<String> lines = EnchantLoadoutCatalog.toLines(EnchantLoadoutCatalog.rowsFromLevels(levels, cfg));
        int def = indexContaining(lines, "— 防御 —");
        int atk = indexContaining(lines, "— 攻撃 —");
        int fish = indexContaining(lines, "— 釣り —");
        assertTrue(def >= 0 && atk > def && fish > atk, lines.toString());
    }

    @Test
    void midLuckTicketChanceIsElevenPercent() {
        assertEquals(0.11, LuckOfTheSeaBridge.gachaTicketChance(1024, 2048), 1e-9);
        assertEquals("11%", EnchantLoadoutCatalog.percent(0.11));
    }

    private static int indexContaining(List<String> lines, String needle) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(needle)) {
                return i;
            }
        }
        return -1;
    }
}
