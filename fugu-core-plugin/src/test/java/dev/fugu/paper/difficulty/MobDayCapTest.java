package dev.fugu.paper.difficulty;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class MobDayCapTest {
    @Test
    void defaultsCapHpAndDropsOnDay26() {
        MobDayCap cap = MobDayCap.defaults();
        assertEquals(1.0, cap.hpMultiplier(1), 1e-9);
        assertEquals(1.0, cap.dropMultiplier(1), 1e-9);
        assertEquals(1.08, cap.hpMultiplier(2), 1e-9);
        assertEquals(1.04, cap.dropMultiplier(2), 1e-9);
        assertEquals(1.8, cap.hpMultiplier(11), 1e-9);
        assertEquals(1.4, cap.dropMultiplier(11), 1e-9);
        assertEquals(3.0, cap.hpMultiplier(26), 1e-9);
        assertEquals(2.0, cap.dropMultiplier(26), 1e-9);
        assertEquals(3.0, cap.hpMultiplier(40), 1e-9);
        assertEquals(2.0, cap.dropMultiplier(40), 1e-9);
        assertEquals(cap.hpMultiplier(26), cap.hpMultiplier(100), 1e-9);
        assertEquals(cap.dropMultiplier(26), cap.dropMultiplier(100), 1e-9);

        assertEquals(
                "稼働日 Day 11 ｜ 体力・攻撃 x1.8（+8%/日） ｜ ドロップ・経験値 x1.4（+4%/日）",
                cap.statusLine(11));
        assertEquals(
                "稼働日 Day 25 ｜ 体力・攻撃 x2.92（+8%/日） ｜ ドロップ・経験値 x1.96（+4%/日）",
                cap.statusLine(25));
        assertFalse(cap.statusLine(25).contains("上限"));
        assertEquals(
                "稼働日 Day 26 ｜ 体力・攻撃 上限 3.0倍 ｜ ドロップ・経験値 x2.0",
                cap.statusLine(26));
        assertEquals(
                "稼働日 Day 40 ｜ 体力・攻撃 上限 3.0倍 ｜ ドロップ・経験値 x2.0",
                cap.statusLine(40));
        assertEquals("上限 3.0倍", cap.capLabel());
    }

    @Test
    void readsCapAndRatesFromConfig() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("server-day-cap", 10);
        yaml.set("server-day-hp-percent-per-day", 10);
        yaml.set("server-day-drop-percent-per-day", 5);
        MobDayCap cap = MobDayCap.fromConfig(yaml);

        assertEquals(10, cap.capDay());
        assertEquals(10, cap.hpPercentPerDay());
        assertEquals(5, cap.dropPercentPerDay());
        assertEquals(1.8, cap.hpMultiplier(9), 1e-9);
        assertEquals(1.4, cap.dropMultiplier(9), 1e-9);
        assertFalse(cap.statusLine(9).contains("上限"));
        assertEquals(1.9, cap.hpMultiplier(10), 1e-9);
        assertEquals(1.45, cap.dropMultiplier(11), 1e-9);
        assertEquals(
                "稼働日 Day 11 ｜ 体力・攻撃 上限 1.9倍 ｜ ドロップ・経験値 x1.45",
                cap.statusLine(11));
        assertTrue(cap.statusLine(10).contains("上限 1.9倍"));
    }

    @Test
    void missingConfigUsesDefaultsAndInvalidValuesClamp() {
        MobDayCap missing = MobDayCap.fromConfig(new YamlConfiguration());
        assertEquals(MobDayCap.defaults(), missing);
        assertEquals(MobDayCap.defaults(), MobDayCap.fromConfig(null));

        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("server-day-cap", 0);
        yaml.set("server-day-hp-percent-per-day", -3);
        yaml.set("server-day-drop-percent-per-day", -1);
        MobDayCap clamped = MobDayCap.fromConfig(yaml);
        assertEquals(1, clamped.capDay());
        assertEquals(0, clamped.hpPercentPerDay());
        assertEquals(0, clamped.dropPercentPerDay());
        assertEquals(1.0, clamped.hpMultiplier(50), 1e-9);
        assertEquals(1.0, clamped.dropMultiplier(50), 1e-9);
        assertTrue(clamped.statusLine(50).contains("上限 1.0倍"));
    }
}
