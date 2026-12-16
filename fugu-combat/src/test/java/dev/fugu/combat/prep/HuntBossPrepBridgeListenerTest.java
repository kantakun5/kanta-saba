package dev.fugu.combat.prep;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.combat.BossPrepService.Kind;
import dev.fugu.rpg.hunt.HuntBossDefeatedEvent;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.junit.jupiter.api.Test;

/** {@link HuntBossPrepBridgeListener} の討伐時解除テスト（10秒窓の絞り込み）。 */
class HuntBossPrepBridgeListenerTest {

    private static final long DUR = 60_000L;

    @Test
    void 窓内貢献者と討伐者のみ解除し窓外と支援のみは残る() {
        AtomicLong now = new AtomicLong(1_000_000L);
        BossPrepServiceImpl prep = new BossPrepServiceImpl(now::get);
        HuntBossPrepBridgeListener listener = new HuntBossPrepBridgeListener(prep);
        UUID bossId = UUID.randomUUID();

        UUID contributor = UUID.randomUUID();
        UUID outsideWindow = UUID.randomUUID();
        UUID supportOnly = UUID.randomUUID();
        UUID killer = UUID.randomUUID();
        for (UUID playerId : List.of(contributor, outsideWindow, supportOnly, killer)) {
            assertTrue(prep.apply(playerId, Kind.WHETSTONE, 0.05, DUR));
            assertTrue(prep.apply(playerId, Kind.REINFORCE, 0.50, DUR));
        }
        assertTrue(prep.apply(contributor, Kind.DISH_OFFENSE, 0.03, DUR));
        // 窓内貢献者（与ダメ等あり）と、30秒前の窓外参加者
        prep.noteBossCombat(contributor, bossId);
        prep.noteBossCombat(outsideWindow, bossId, now.get() - 30_000L);
        // supportOnly は与ダメ0・記録なし（支援のみの参加者）

        LivingEntity boss = boss(
                Set.of(BossPrepTarget.HUNT_BOSS_TAG), bossId, player(killer));
        listener.onHuntBossDefeated(event(
                boss, List.of(contributor, outsideWindow, supportOnly, killer)));

        assertFalse(prep.isActive(contributor, Kind.WHETSTONE));
        assertFalse(prep.isActive(contributor, Kind.REINFORCE));
        assertTrue(prep.isActive(contributor, Kind.DISH_OFFENSE));
        assertFalse(prep.isActive(killer, Kind.WHETSTONE));
        assertFalse(prep.isActive(killer, Kind.REINFORCE));
        assertTrue(prep.isActive(outsideWindow, Kind.WHETSTONE));
        assertTrue(prep.isActive(outsideWindow, Kind.REINFORCE));
        assertTrue(prep.isActive(supportOnly, Kind.WHETSTONE));
        // 記録は破棄される
        assertEquals(0, prep.trackedBossCount());
    }

    @Test
    void 非ボス実体では解除せず記録のみ破棄() {
        BossPrepServiceImpl prep = new BossPrepServiceImpl();
        HuntBossPrepBridgeListener listener = new HuntBossPrepBridgeListener(prep);
        UUID bossId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        assertTrue(prep.apply(playerId, Kind.WHETSTONE, 0.05, DUR));
        prep.noteBossCombat(playerId, bossId);

        listener.onHuntBossDefeated(event(boss(Set.of(), bossId, null), List.of(playerId)));

        assertTrue(prep.isActive(playerId, Kind.WHETSTONE));
        assertEquals(0, prep.trackedBossCount());
    }

    @Test
    void ボス実体がなければ特定できないため解除しない() {
        BossPrepServiceImpl prep = new BossPrepServiceImpl();
        HuntBossPrepBridgeListener listener = new HuntBossPrepBridgeListener(prep);
        UUID playerId = UUID.randomUUID();
        assertTrue(prep.apply(playerId, Kind.WHETSTONE, 0.05, DUR));

        listener.onHuntBossDefeated(event(null, List.of(playerId)));
        assertTrue(prep.isActive(playerId, Kind.WHETSTONE));
    }

    private static HuntBossDefeatedEvent event(LivingEntity boss, List<UUID> eligible) {
        return new HuntBossDefeatedEvent(
                "encounter-1", UUID.randomUUID(), boss, null, true, eligible);
    }

    private static Player player(UUID id) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getScoreboardTags" -> Set.of();
                    case "getType" -> EntityType.PLAYER;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> null;
                });
    }

    private static LivingEntity boss(Set<String> tags, UUID id, Player killer) {
        return (LivingEntity) Proxy.newProxyInstance(
                Zombie.class.getClassLoader(),
                new Class<?>[] {Zombie.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getScoreboardTags" -> tags;
                    case "getUniqueId" -> id;
                    case "getKiller" -> killer;
                    case "getType" -> EntityType.ZOMBIE;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> null;
                });
    }
}
