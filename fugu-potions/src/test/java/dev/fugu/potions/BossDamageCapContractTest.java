package dev.fugu.potions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.Set;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.junit.jupiter.api.Test;

/**
 * B-257 (G5-M34-05/B222-D163) 回帰: 与ダメ増（DEALT_UP）のボス上限 1.2 は
 * ハントボスだけでなくレイドボス/ミニボス/柱・バニラ4大ボスにも効き、
 * 通常対象には通常倍率 1.4 が残ること。判定は同一モジュールの
 * {@link BossSignals#isAnyBoss} 契約（デコイ挑発除外と同一）に従う。
 */
class BossDamageCapContractTest {

    @Test
    void dealtUpBossCapAppliesToHuntRaidAndVanillaBossesButNotNormalMobs() {
        assertBossCapped(EntityType.ZOMBIE, Set.of(BossSignals.HUNT_BOSS_TAG));
        assertBossCapped(EntityType.ZOMBIE, Set.of(BossSignals.BOSS_TAG));
        assertBossCapped(EntityType.ZOMBIE, Set.of(BossSignals.RAID_BOSS_TAG));
        assertBossCapped(EntityType.SKELETON, Set.of(BossSignals.RAID_MINIBOSS_TAG));
        assertBossCapped(EntityType.ARMOR_STAND, Set.of(BossSignals.RAID_BOSS_PILLAR_TAG));
        assertBossCapped(EntityType.ENDER_DRAGON, Set.of());
        assertBossCapped(EntityType.WITHER, Set.of());
        assertBossCapped(EntityType.WARDEN, Set.of());
        assertBossCapped(EntityType.ELDER_GUARDIAN, Set.of());

        assertNormal(EntityType.ZOMBIE, Set.of());
        assertNormal(EntityType.SKELETON, Set.of());
        assertNormal(EntityType.COW, Set.of());
        assertFalse(PotionListener.isBossVictim(null));
    }

    @Test
    void bossFlagOnlyCapsDealtUpAndNeverChangesTakenUpOnlyDamage() {
        Entity raidBoss = stubEntity(EntityType.ZOMBIE, Set.of(BossSignals.RAID_BOSS_TAG));
        Entity warden = stubEntity(EntityType.WARDEN, Set.of());
        double boss = PotionListener.isBossVictim(raidBoss) ? 1 : 0;
        assertEquals(1, boss);
        // 与ダメ増なし・被ダメ増のみのときはボスでも通常倍率のまま（上限は与ダメ側のみ）。
        assertEquals(14.0, PotionLogic.scaleDamage(10, false, PotionListener.isBossVictim(warden), true), 1e-9);
        assertEquals(10.0, PotionLogic.scaleDamage(10, false, PotionListener.isBossVictim(raidBoss), false), 1e-9);
    }

    private static void assertBossCapped(EntityType type, Set<String> tags) {
        Entity victim = stubEntity(type, tags);
        assertTrue(PotionListener.isBossVictim(victim), type + " " + tags);
        assertEquals(12.0, PotionLogic.scaleDamage(10, true, PotionListener.isBossVictim(victim), false), 1e-9,
                type + " " + tags);
    }

    private static void assertNormal(EntityType type, Set<String> tags) {
        Entity victim = stubEntity(type, tags);
        assertFalse(PotionListener.isBossVictim(victim), type + " " + tags);
        assertEquals(14.0, PotionLogic.scaleDamage(10, true, PotionListener.isBossVictim(victim), false), 1e-9,
                type + " " + tags);
    }

    private static Entity stubEntity(EntityType type, Set<String> tags) {
        return (Entity) Proxy.newProxyInstance(
                Entity.class.getClassLoader(),
                new Class<?>[] {Entity.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getType" -> type;
                    case "getScoreboardTags" -> tags;
                    default -> null;
                });
    }
}
