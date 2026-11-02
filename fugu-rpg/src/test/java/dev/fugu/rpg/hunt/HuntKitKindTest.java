package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class HuntKitKindTest {
    @Test
    void usesBuiltInScalesWhenConfigIsEmpty() {
        YamlConfiguration config = new YamlConfiguration();
        assertEquals(5.0d, HuntKitKind.NIKILLUM.bossScale(config), 1.0e-9d);
        assertEquals(2.2d, HuntKitKind.CHOGATH.bossScale(config), 1.0e-9d);
    }

    @Test
    void readsPerKitScales() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("hunt.boss-scale", 3.5d);
        config.set("hunt.chogath-scale", 1.8d);
        assertEquals(3.5d, HuntKitKind.NIKILLUM.bossScale(config), 1.0e-9d);
        assertEquals(1.8d, HuntKitKind.CHOGATH.bossScale(config), 1.0e-9d);
    }

    @Test
    void rejectsNonPositiveScale() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("hunt.boss-scale", 0.0d);
        config.set("hunt.chogath-scale", -1.0d);
        assertEquals(5.0d, HuntKitKind.NIKILLUM.bossScale(config), 1.0e-9d);
        assertEquals(2.2d, HuntKitKind.CHOGATH.bossScale(config), 1.0e-9d);
    }

    @Test
    void hintsFollowTheKit() {
        assertTrue(HuntKitKind.NIKILLUM.hint().contains("nikillum"));
        assertTrue(HuntKitKind.CHOGATH.hint().contains("chogath"));
    }
}
