package dev.fugu.mob;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ServerDayAccessTest {
    @Test
    void enchantScalesEightPercentPerDay() {
        assertEquals(10, ServerDayAccess.scaleEnchant(10, 1, 8));
        assertEquals(11, ServerDayAccess.scaleEnchant(10, 2, 8)); // +8%
        assertEquals(18, ServerDayAccess.scaleEnchant(10, 11, 8)); // +80%
        assertEquals(5, ServerDayAccess.scaleEnchant(5, 1, 8));
        // 5 * 1.24 = 6.2 → ceil 7
        assertEquals(7, ServerDayAccess.scaleEnchant(5, 4, 8));
    }

    @Test
    void scaleEnchantDoesNotOverflowOnLargeOperatingDays() {
        assertEquals(400_000_005, ServerDayAccess.scaleEnchant(5, 1_000_000_000, 8));
        // 10 * (100 + 2_147_483_646 * 8) / 100 = 1_717_986_926.8 -> ceil 1_717_986_927
        assertEquals(1_717_986_927, ServerDayAccess.scaleEnchant(10, Integer.MAX_VALUE, 8));
        assertEquals(Integer.MAX_VALUE, ServerDayAccess.scaleEnchant(20, Integer.MAX_VALUE, 8));
        assertEquals(
                Integer.MAX_VALUE,
                ServerDayAccess.scaleEnchant(10, Integer.MAX_VALUE, Integer.MAX_VALUE));
        assertEquals(0, ServerDayAccess.scaleEnchant(0, 100, 8));
    }

    @Test
    void crazyArmorEnchantsRespectMobDayCapAndVanillaLimit() {
        assertEquals(1, ServerDayAccess.capMobDay(0));
        assertEquals(26, ServerDayAccess.capMobDay(26));
        assertEquals(26, ServerDayAccess.capMobDay(10_000));

        assertEquals(5, CrazyMobSpawnListener.helmetUnbreakingLevel(1, 8));
        assertEquals(15, CrazyMobSpawnListener.helmetUnbreakingLevel(26, 8));
        assertEquals(15, CrazyMobSpawnListener.helmetUnbreakingLevel(10_000, 8));
        assertEquals(15, CrazyMobSpawnListener.helmetProtectionLevel(10_000, 8));
        assertEquals(12, CrazyMobSpawnListener.leatherProtectionLevel(10_000, 8));

        int extremeHelmUnbreaking = CrazyMobSpawnListener.helmetUnbreakingLevel(Integer.MAX_VALUE, 100_000);
        int extremeHelmProt = CrazyMobSpawnListener.helmetProtectionLevel(Integer.MAX_VALUE, 100_000);
        int extremeLeatherProt = CrazyMobSpawnListener.leatherProtectionLevel(Integer.MAX_VALUE, 100_000);
        assertTrue(extremeHelmUnbreaking <= CrazyMobSpawnListener.VANILLA_ENCHANT_CAP);
        assertTrue(extremeHelmProt <= CrazyMobSpawnListener.VANILLA_ENCHANT_CAP);
        assertTrue(extremeLeatherProt <= CrazyMobSpawnListener.VANILLA_ENCHANT_CAP);
        assertEquals(CrazyMobSpawnListener.MAX_HELMET_UNBREAKING, extremeHelmUnbreaking);
        assertEquals(CrazyMobSpawnListener.MAX_ARMOR_PROTECTION, extremeHelmProt);
        assertEquals(CrazyMobSpawnListener.MAX_ARMOR_PROTECTION, extremeLeatherProt);
    }
}
