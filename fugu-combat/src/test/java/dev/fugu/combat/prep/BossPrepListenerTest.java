package dev.fugu.combat.prep;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.combat.BossPrepService.Kind;
import dev.fugu.api.combat.BossPrepService.Snapshot;
import dev.fugu.combat.SkillService;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.Test;

/** {@link BossPrepListener} の被ダメ・耐久・退出クリアのテスト（プロキシスタブ）。 */
class BossPrepListenerTest {

    private static final double EPS = 1.0e-9;
    private static final long DUR = 60_000L;

    @Test
    void ボスからの被ダメに防御と炎軽減を適用し戦闘を記録() {
        BossPrepServiceImpl prep = new BossPrepServiceImpl();
        BossPrepListener listener = new BossPrepListener(prep, skills());
        UUID playerId = UUID.randomUUID();
        Player victim = player(playerId);
        Entity boss = bossEntity(Set.of(BossPrepTarget.RAID_BOSS_TAG));
        assertTrue(prep.apply(playerId, Kind.DISH_DEFENSE, 0.08, DUR));
        assertTrue(prep.apply(playerId, Kind.POTION_OFFENSE, 0.05, DUR));

        EntityDamageByEntityEvent event = damageEvent(boss, victim, DamageCause.FIRE, 100.0);
        listener.onDamageByEntity(event);
        assertEquals(100.0 * 0.92, event.getDamage(), EPS);
        assertTrue(prep.isBossCombatRecent(playerId));
    }

    @Test
    void 非ボスの攻撃と通常MOBへの与ダメでは無変化() {
        BossPrepServiceImpl prep = new BossPrepServiceImpl();
        BossPrepListener listener = new BossPrepListener(prep, skills());
        UUID playerId = UUID.randomUUID();
        Player victim = player(playerId);
        assertTrue(prep.apply(playerId, Kind.DISH_DEFENSE, 0.08, DUR));

        EntityDamageByEntityEvent melee =
                damageEvent(bossEntity(Set.of()), victim, DamageCause.ENTITY_ATTACK, 100.0);
        listener.onDamageByEntity(melee);
        assertEquals(100.0, melee.getDamage(), EPS);
        assertFalse(prep.isBossCombatRecent(playerId));

        // 通常攻撃は CombatDamageListener が適用するため、ここでは二重適用しない。
        EntityDamageByEntityEvent outgoing =
                damageEvent(
                        victim, bossEntity(Set.of(BossPrepTarget.HUNT_BOSS_TAG)),
                        DamageCause.ENTITY_ATTACK, 100.0);
        listener.onDamageByEntity(outgoing);
        assertEquals(100.0, outgoing.getDamage(), EPS);
    }

    @Test
    void スキル深度内でのみ与ダメを1回だけ適用() throws Exception {
        BossPrepServiceImpl prep = new BossPrepServiceImpl();
        SkillService skills = skills();
        BossPrepListener listener = new BossPrepListener(prep, skills);
        UUID playerId = UUID.randomUUID();
        Player player = player(playerId);
        assertTrue(prep.apply(playerId, Kind.DISH_OFFENSE, 0.03, DUR));
        assertTrue(prep.apply(playerId, Kind.POTION_OFFENSE, 0.05, DUR));
        assertTrue(prep.apply(playerId, Kind.WHETSTONE, 0.05, DUR));
        Entity boss = bossEntity(Set.of(BossPrepTarget.HUNT_BOSS_TAG));

        // 通常攻撃（深度0）: 本リスナーは変更せず、CombatDamageListener 側で1回適用される
        assertFalse(skills.isSkillDamage());
        EntityDamageByEntityEvent normal =
                damageEvent(player, boss, DamageCause.ENTITY_ATTACK, 100.0);
        listener.onDamageByEntity(normal);
        assertEquals(100.0, normal.getDamage(), EPS);

        ThreadLocal<Integer> depth = skillDamageDepth(skills);
        depth.set(1);
        try {
            assertTrue(skills.isSkillDamage());
            EntityDamageByEntityEvent skill =
                    damageEvent(player, boss, DamageCause.ENTITY_ATTACK, 100.0);
            listener.onDamageByEntity(skill);
            // 1.13 倍を1回だけ（1.13 の二乗ではない）
            assertEquals(113.0, skill.getDamage(), EPS);

            // 非ボス対象へのスキルダメージは深度内でも無変化
            EntityDamageByEntityEvent nonBoss =
                    damageEvent(player, bossEntity(Set.of()), DamageCause.ENTITY_ATTACK, 100.0);
            listener.onDamageByEntity(nonBoss);
            assertEquals(100.0, nonBoss.getDamage(), EPS);
        } finally {
            depth.remove();
        }
        assertFalse(skills.isSkillDamage());
    }

    private static ThreadLocal<Integer> skillDamageDepth(SkillService skills) throws Exception {
        Field field = SkillService.class.getDeclaredField("skillDamageDepth");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        ThreadLocal<Integer> depth = (ThreadLocal<Integer>) field.get(skills);
        return depth;
    }

    @Test
    void 炎と氷の原因で属性軽減を適用() {
        BossPrepServiceImpl prep = new BossPrepServiceImpl();
        BossPrepListener listener = new BossPrepListener(prep, skills());
        UUID playerId = UUID.randomUUID();
        Player victim = player(playerId);
        Entity boss = bossEntity(Set.of(BossPrepTarget.HUNT_BOSS_TAG));
        assertTrue(prep.apply(playerId, Kind.DISH_ELEMENT_FIRE, 0.10, DUR));

        EntityDamageByEntityEvent fire = damageEvent(boss, victim, DamageCause.FIRE, 100.0);
        listener.onDamageByEntity(fire);
        assertEquals(90.0, fire.getDamage(), EPS);

        EntityDamageByEntityEvent freeze = damageEvent(boss, victim, DamageCause.FREEZE, 100.0);
        listener.onDamageByEntity(freeze);
        assertEquals(100.0, freeze.getDamage(), EPS);
    }

    @Test
    void ボス戦闘中の耐久消費を補強で半減() {
        BossPrepServiceImpl prep = new BossPrepServiceImpl();
        BossPrepListener listener = new BossPrepListener(prep, skills());
        UUID playerId = UUID.randomUUID();
        Player victim = player(playerId);
        assertTrue(prep.apply(playerId, Kind.REINFORCE, 0.50, DUR));

        PlayerItemDamageEvent calm = itemDamageEvent(victim, 10);
        listener.onItemDamage(calm);
        assertEquals(10, calm.getDamage());
        assertFalse(calm.isCancelled());

        prep.noteBossCombat(playerId);
        PlayerItemDamageEvent inBoss = itemDamageEvent(victim, 10);
        listener.onItemDamage(inBoss);
        assertEquals(5, inBoss.getDamage());

        PlayerItemDamageEvent tiny = itemDamageEvent(victim, 1);
        listener.onItemDamage(tiny);
        assertTrue(tiny.isCancelled());
    }

    @Test
    void 退出で効果と戦闘ウィンドウを消去() {
        BossPrepServiceImpl prep = new BossPrepServiceImpl();
        BossPrepListener listener = new BossPrepListener(prep, skills());
        UUID playerId = UUID.randomUUID();
        Player victim = player(playerId);
        assertTrue(prep.apply(playerId, Kind.DISH_OFFENSE, 0.03, DUR));
        prep.noteBossCombat(playerId);

        listener.onQuit(new PlayerQuitEvent(victim, "quit"));
        assertEquals(Snapshot.NEUTRAL, prep.snapshot(playerId));
        assertFalse(prep.isBossCombatRecent(playerId));
    }

    @Test
    void ボス討伐で貢献者の砥石と補強のみ解除() {
        BossPrepServiceImpl prep = new BossPrepServiceImpl();
        BossPrepListener listener = new BossPrepListener(prep, skills());
        UUID bossId = UUID.randomUUID();
        LivingEntity boss = bossEntity(Set.of(BossPrepTarget.RAID_BOSS_TAG), bossId, null);

        UUID contributorId = UUID.randomUUID();
        assertTrue(prep.apply(contributorId, Kind.WHETSTONE, 0.05, DUR));
        assertTrue(prep.apply(contributorId, Kind.REINFORCE, 0.50, DUR));
        assertTrue(prep.apply(contributorId, Kind.DISH_OFFENSE, 0.03, DUR));
        assertTrue(prep.apply(contributorId, Kind.POTION_OFFENSE, 0.05, DUR));
        // 与ダメイベント経由で貢献者として記録される
        listener.onDamageByEntity(damageEvent(
                player(contributorId), boss, DamageCause.ENTITY_ATTACK, 100.0));

        UUID bystanderId = UUID.randomUUID();
        assertTrue(prep.apply(bystanderId, Kind.WHETSTONE, 0.05, DUR));
        UUID otherBossContributorId = UUID.randomUUID();
        assertTrue(prep.apply(otherBossContributorId, Kind.WHETSTONE, 0.05, DUR));
        prep.noteBossCombat(otherBossContributorId, UUID.randomUUID());

        listener.onBossDeath(deathEvent(boss));

        assertFalse(prep.isActive(contributorId, Kind.WHETSTONE));
        assertFalse(prep.isActive(contributorId, Kind.REINFORCE));
        assertTrue(prep.isActive(contributorId, Kind.DISH_OFFENSE));
        assertTrue(prep.isActive(contributorId, Kind.POTION_OFFENSE));
        assertTrue(prep.isActive(bystanderId, Kind.WHETSTONE));
        assertTrue(prep.isActive(otherBossContributorId, Kind.WHETSTONE));
    }

    @Test
    void 非ボス討伐では解除しない() {
        BossPrepServiceImpl prep = new BossPrepServiceImpl();
        BossPrepListener listener = new BossPrepListener(prep, skills());
        UUID bossId = UUID.randomUUID();
        LivingEntity mob = bossEntity(Set.of("fugu_elite"), bossId, null);
        UUID playerId = UUID.randomUUID();
        assertTrue(prep.apply(playerId, Kind.WHETSTONE, 0.05, DUR));
        prep.noteBossCombat(playerId, bossId);

        listener.onBossDeath(deathEvent(mob));
        assertTrue(prep.isActive(playerId, Kind.WHETSTONE));
    }

    @Test
    void 討伐者本人は窓外でも解除される() {
        BossPrepServiceImpl prep = new BossPrepServiceImpl();
        BossPrepListener listener = new BossPrepListener(prep, skills());
        UUID killerId = UUID.randomUUID();
        assertTrue(prep.apply(killerId, Kind.WHETSTONE, 0.05, DUR));
        assertTrue(prep.apply(killerId, Kind.REINFORCE, 0.50, DUR));
        LivingEntity boss = bossEntity(
                Set.of(BossPrepTarget.HUNT_BOSS_TAG), UUID.randomUUID(), player(killerId));

        listener.onBossDeath(deathEvent(boss));
        assertFalse(prep.isActive(killerId, Kind.WHETSTONE));
        assertFalse(prep.isActive(killerId, Kind.REINFORCE));
    }

    @Test
    void 窓切れした貢献者は討伐しても解除されない() {
        AtomicLong now = new AtomicLong(1_000_000L);
        BossPrepServiceImpl prep = new BossPrepServiceImpl(now::get);
        BossPrepListener listener = new BossPrepListener(prep, skills());
        UUID bossId = UUID.randomUUID();
        LivingEntity boss = bossEntity(Set.of(BossPrepTarget.HUNT_BOSS_TAG), bossId, null);
        UUID playerId = UUID.randomUUID();
        assertTrue(prep.apply(playerId, Kind.WHETSTONE, 0.05, DUR));
        prep.noteBossCombat(playerId, bossId);
        now.addAndGet(10_001L);

        listener.onBossDeath(deathEvent(boss));
        assertTrue(prep.isActive(playerId, Kind.WHETSTONE));
    }

    private static EntityDeathEvent deathEvent(LivingEntity entity) {
        return new EntityDeathEvent(entity, stubDamageSource(), List.of());
    }

    private static EntityDamageByEntityEvent damageEvent(
            Entity damager, Entity victim, DamageCause cause, double damage) {
        return new EntityDamageByEntityEvent(
                damager, victim, cause, stubDamageSource(), damage);
    }

    private static DamageSource stubDamageSource() {
        return (DamageSource) Proxy.newProxyInstance(
                DamageSource.class.getClassLoader(),
                new Class<?>[] {DamageSource.class},
                (proxy, method, args) -> null);
    }

    private static PlayerItemDamageEvent itemDamageEvent(Player player, int damage) {
        // ItemStack はレジストリ初期化を要するため、ハンドラが参照しないダミーとして null を渡す。
        return new PlayerItemDamageEvent(player, null, damage);
    }

    private static SkillService skills() {
        return new SkillService(null, null, null, null, null, null, null, null);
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

    private static LivingEntity bossEntity(Set<String> tags) {
        return bossEntity(tags, UUID.randomUUID(), null);
    }

    private static LivingEntity bossEntity(Set<String> tags, UUID id, Player killer) {
        return (LivingEntity) Proxy.newProxyInstance(
                Zombie.class.getClassLoader(),
                new Class<?>[] {Zombie.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getScoreboardTags" -> tags;
                    case "getUniqueId" -> id;
                    case "getKiller" -> killer;
                    case "getType" -> EntityType.ZOMBIE;
                    case "isDead" -> false;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> null;
                });
    }
}
