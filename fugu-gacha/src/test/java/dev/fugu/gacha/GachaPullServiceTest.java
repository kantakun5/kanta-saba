package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class GachaPullServiceTest {
    @Test
    void legacyTableStillRollsKnownRarity() {
        Set<String> ok = Set.of("Common", "Uncommon", "Rare", "Epic");
        GachaRewardTable table = new GachaRewardTable(new YamlConfiguration());
        for (int i = 0; i < 50; i++) {
            assertTrue(ok.contains(table.rollRarity()));
        }
    }
}
