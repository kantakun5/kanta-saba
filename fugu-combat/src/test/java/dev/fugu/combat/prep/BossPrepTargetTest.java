package dev.fugu.combat.prep;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.Set;
import java.util.UUID;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.entity.Ravager;
import org.bukkit.entity.Villager;
import org.bukkit.entity.Warden;
import org.bukkit.entity.Wither;
import org.bukkit.entity.Wolf;
import org.bukkit.entity.Zombie;
import org.junit.jupiter.api.Test;

/** {@link BossPrepTarget} の厳格判定テスト（タグ 2 種のみ true）。 */
class BossPrepTargetTest {

    @Test
    void タグ定数はfugu_rpgとfugu_raidの正本値と一致() {
        assertEquals("fugu_hunt_boss", BossPrepTarget.HUNT_BOSS_TAG);
        assertEquals("fugu_raid_boss", BossPrepTarget.RAID_BOSS_TAG);
        // fugu-rpg HuntSpawner.BOSS_TAG との一致を固定する（コンパイル時定数で参照）
        assertEquals(dev.fugu.rpg.hunt.HuntSpawner.BOSS_TAG, BossPrepTarget.HUNT_BOSS_TAG);
    }

    @Test
    void ハントとレイドのボスタグのみtrue() {
        assertTrue(BossPrepTarget.isBossEntity(entity(Zombie.class, EntityType.ZOMBIE,
                Set.of(BossPrepTarget.HUNT_BOSS_TAG))));
        assertTrue(BossPrepTarget.isBossEntity(entity(Zombie.class, EntityType.ZOMBIE,
                Set.of(BossPrepTarget.RAID_BOSS_TAG))));
        assertTrue(BossPrepTarget.isBossEntity(entity(Zombie.class, EntityType.ZOMBIE,
                Set.of(BossPrepTarget.HUNT_BOSS_TAG, BossPrepTarget.RAID_BOSS_TAG, "other"))));
    }

    @Test
    void バニラボスとEliteとミニボスと柱はfalse() {
        assertFalse(BossPrepTarget.isBossEntity(entity(Wither.class, EntityType.WITHER, Set.of())));
        assertFalse(BossPrepTarget.isBossEntity(entity(Zombie.class, EntityType.ZOMBIE,
                Set.of("boss"))));
        assertFalse(BossPrepTarget.isBossEntity(entity(Zombie.class, EntityType.ZOMBIE,
                Set.of("fugu_elite"))));
        assertFalse(BossPrepTarget.isBossEntity(entity(Zombie.class, EntityType.ZOMBIE,
                Set.of("fugu_elite_leader"))));
        assertFalse(BossPrepTarget.isBossEntity(entity(Zombie.class, EntityType.ZOMBIE,
                Set.of("fugu_raid_miniboss"))));
        assertFalse(BossPrepTarget.isBossEntity(entity(Zombie.class, EntityType.ZOMBIE,
                Set.of("fugu_raid_boss_pillar"))));
        assertFalse(BossPrepTarget.isBossEntity(entity(Zombie.class, EntityType.ZOMBIE, Set.of())));
    }

    @Test
    void WardenとRavagerとカスタム名付きモブはfalse() {
        assertFalse(BossPrepTarget.isBossEntity(entity(Warden.class, EntityType.WARDEN, Set.of())));
        assertFalse(BossPrepTarget.isBossEntity(entity(Ravager.class, EntityType.RAVAGER, Set.of())));
        // カスタム名があってもボスタグがなければfalse（名前は判定に使わない）
        assertFalse(BossPrepTarget.isBossEntity(entity(Zombie.class, EntityType.ZOMBIE, Set.of())));
    }

    @Test
    void 防具立てはボスタグがあってもfalse() {
        assertFalse(BossPrepTarget.isBossEntity(entity(ArmorStand.class, EntityType.ARMOR_STAND,
                Set.of(BossPrepTarget.HUNT_BOSS_TAG))));
        assertFalse(BossPrepTarget.isBossEntity(entity(ArmorStand.class, EntityType.ARMOR_STAND,
                Set.of(BossPrepTarget.RAID_BOSS_TAG))));
    }

    @Test
    void 村人ペットプレイヤーとnullはfalse() {
        assertFalse(BossPrepTarget.isBossEntity(entity(Villager.class, EntityType.VILLAGER, Set.of())));
        assertFalse(BossPrepTarget.isBossEntity(entity(Wolf.class, EntityType.WOLF, Set.of())));
        assertFalse(BossPrepTarget.isBossEntity(entity(Player.class, EntityType.PLAYER,
                Set.of(BossPrepTarget.HUNT_BOSS_TAG))));
        assertFalse(BossPrepTarget.isBossEntity(null));
    }

    private static Entity entity(Class<?> type, EntityType entityType, Set<String> tags) {
        UUID id = UUID.randomUUID();
        return (Entity) Proxy.newProxyInstance(
                type.getClassLoader(),
                new Class<?>[] {type},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getScoreboardTags" -> tags;
                    case "isCustomNameVisible" -> true;
                    case "getType" -> entityType;
                    case "getUniqueId" -> id;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> null;
                });
    }
}
