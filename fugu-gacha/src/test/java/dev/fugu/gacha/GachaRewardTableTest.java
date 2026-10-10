package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class GachaRewardTableTest {
    @Test
    void defaultsProduceKnownRaritiesAndRewards() {
        GachaRewardTable table = new GachaRewardTable(new YamlConfiguration());
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            seen.add(table.rollRarity());
        }
        assertTrue(seen.contains("Common"));
        assertEquals("COAL", table.rewardFor("Common").materialName());
        assertEquals("DIAMOND", table.rewardFor("Epic").materialName());
    }

    @Test
    void configWeightsAndMaterialsParse() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("rarity-weights.Common", 1);
        yaml.set("rarity-weights.Epic", 0);
        yaml.set("rewards.Common.material", "COAL");
        yaml.set("rewards.Common.display-name", "test");
        yaml.set("rewards.Common.amount", 2);
        GachaRewardTable table = new GachaRewardTable(yaml);
        assertEquals("Common", table.rollRarity());
        assertEquals(2, table.rewardFor("Common").amount());
        assertEquals("COAL", table.rewardFor("Common").materialName());
    }
}
