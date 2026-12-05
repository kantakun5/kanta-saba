package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatPlayer;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class SoulListenerRaidTest {
    private static Player stubKiller(UUID id) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "isOnline" -> true;
                                    case "sendMessage", "sendActionBar" -> null;
                                    case "getInventory" -> null;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> id.hashCode();
                                    case "toString" -> "StubKiller[" + id + "]";
                                    default -> null;
                                });
    }

    private static LivingEntity stubVictim(UUID id, Player killer, Set<String> tags) {
        return (LivingEntity)
                Proxy.newProxyInstance(
                        LivingEntity.class.getClassLoader(),
                        new Class<?>[] {LivingEntity.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "getKiller" -> killer;
                                    case "getScoreboardTags" -> tags;
                                    case "getHealth" -> 100.0;
                                    case "getAbsorptionAmount" -> 0.0;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> id.hashCode();
                                    case "toString" -> "StubVictim[" + id + "]";
                                    default -> null;
                                });
    }

    private static DamageSource stubDamageSource() {
        return (DamageSource)
                Proxy.newProxyInstance(
                        DamageSource.class.getClassLoader(),
                        new Class<?>[] {DamageSource.class},
                        (proxy, method, args) -> null);
    }

    private static SoulListener createListener(Path dir, PlayerCombatStore store, CombatTreeService treeService) {
        CombatConfig config = new CombatConfig(new YamlConfiguration());
        CombatStatsService stats = new CombatStatsService(store, null);
        SoulService souls = new SoulService(config, store, stats);
        souls.setTreeService(treeService);
        SoulListener listener = new SoulListener(config, store, souls, null, null, null);
        listener.setTreeService(treeService);
        return listener;
    }

    @Test
    void raidBossAndRaidEliteGrantEliteSoulsAndDedicatedXp(@TempDir Path dir) {
        PlayerCombatStore store = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        CombatTreeService treeService = new CombatTreeService(store, null, null);
        SoulListener listener = createListener(dir, store, treeService);

        UUID killerId = UUID.randomUUID();
        Player killer = stubKiller(killerId);
        CombatPlayer data = store.getOrCreate(killerId);
        data.job(CombatJob.HUNTER);

        // Raid boss: +50 souls, +500 XP
        listener.onKill(
                new EntityDeathEvent(
                        stubVictim(UUID.randomUUID(), killer, Set.of("fugu_raid_boss")),
                        stubDamageSource(),
                        List.of()));
        assertEquals(50, data.souls());
        assertEquals(500L, data.combatXp());
        assertEquals(500L, data.jobXp(CombatJob.HUNTER));

        // Raid elite: +50 souls (capped at 100), +150 XP
        listener.onKill(
                new EntityDeathEvent(
                        stubVictim(UUID.randomUUID(), killer, Set.of("fugu_raid_elite")),
                        stubDamageSource(),
                        List.of()));
        assertEquals(100, data.souls());
        assertEquals(650L, data.combatXp());
        assertEquals(650L, data.jobXp(CombatJob.HUNTER));
    }

    @Test
    void existingEliteHuntBossAndNormalMobBehaviorsAreUnchanged(@TempDir Path dir) {
        PlayerCombatStore store = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        CombatTreeService treeService = new CombatTreeService(store, null, null);
        SoulListener listener = createListener(dir, store, treeService);

        UUID killerId = UUID.randomUUID();
        Player killer = stubKiller(killerId);
        CombatPlayer data = store.getOrCreate(killerId);
        data.job(CombatJob.WARRIOR);

        // Normal mob: +10 souls, +25 XP
        listener.onKill(
                new EntityDeathEvent(
                        stubVictim(UUID.randomUUID(), killer, Set.of()),
                        stubDamageSource(),
                        List.of()));
        assertEquals(10, data.souls());
        assertEquals(25L, data.combatXp());
        assertEquals(25L, data.jobXp(CombatJob.WARRIOR));

        // Standard fugu_elite: +50 souls, +120 XP
        listener.onKill(
                new EntityDeathEvent(
                        stubVictim(UUID.randomUUID(), killer, Set.of("fugu_elite")),
                        stubDamageSource(),
                        List.of()));
        assertEquals(60, data.souls());
        assertEquals(145L, data.combatXp());
        assertEquals(145L, data.jobXp(CombatJob.WARRIOR));

        // Hunt boss: +50 souls (capped at 100), no direct SoulListener XP (handled by participation)
        data.souls(0);
        listener.onKill(
                new EntityDeathEvent(
                        stubVictim(UUID.randomUUID(), killer, Set.of("fugu_hunt_boss")),
                        stubDamageSource(),
                        List.of()));
        assertEquals(50, data.souls());
        assertEquals(145L, data.combatXp());
        assertEquals(145L, data.jobXp(CombatJob.WARRIOR));
    }

    @Test
    void combatParticipationDoesNotRewardRaidBoss(@TempDir Path dir) {
        CombatConfig config = new CombatConfig(new YamlConfiguration());
        PlayerCombatStore store = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        CombatParticipationService participation =
                new CombatParticipationService(null, config, store, null);
        CombatTreeService treeService = new CombatTreeService(store, null, null);
        participation.setTreeService(treeService);

        UUID playerId = UUID.randomUUID();
        Player killer = stubKiller(playerId);
        LivingEntity raidBoss = stubVictim(UUID.randomUUID(), killer, Set.of("fugu_raid_boss"));

        EntityDamageByEntityEvent dmg =
                new EntityDamageByEntityEvent(
                        killer,
                        raidBoss,
                        org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                        stubDamageSource(),
                        20.0);
        participation.onDamage(dmg);
        participation.onDeath(new EntityDeathEvent(raidBoss, stubDamageSource(), List.of()));

        CombatPlayer data = store.getOrCreate(playerId);
        assertEquals(0L, data.combatXp());
        assertEquals(0, data.storage().size());
        assertEquals(0, data.proofs());
    }
}
