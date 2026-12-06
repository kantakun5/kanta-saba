package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillItem;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.GameMode;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class B176CombatWave2Test {
    private static Player stubPlayer(UUID id) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "getGameMode" -> GameMode.SURVIVAL;
                                    case "isOnline" -> false;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> id.hashCode();
                                    case "toString" -> "StubPlayer[" + id + "]";
                                    default -> null;
                                });
    }

    private static LivingEntity stubMob(UUID id, Set<String> tags) {
        return (LivingEntity)
                Proxy.newProxyInstance(
                        LivingEntity.class.getClassLoader(),
                        new Class<?>[] {LivingEntity.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "getScoreboardTags" -> tags;
                                    case "getHealth" -> 100.0;
                                    case "getAbsorptionAmount" -> 0.0;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> id.hashCode();
                                    case "toString" -> "StubMob[" + id + "]";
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

    private static void killMob(
            CombatParticipationService participation, Player attacker, LivingEntity mob, double damage) {
        participation.onDamage(
                new EntityDamageByEntityEvent(
                        attacker,
                        mob,
                        EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                        stubDamageSource(),
                        damage));
        participation.onDeath(new EntityDeathEvent(mob, stubDamageSource(), List.of()));
    }

    @Test
    void defaultConfigValuesAndResourceYamlMatchWave2() throws Exception {
        CombatConfig defaults = new CombatConfig(new YamlConfiguration());
        assertEquals(30, defaults.coinMin());
        assertEquals(60, defaults.coinMax());
        assertEquals(0.18, defaults.dropChance());
        assertEquals(12, defaults.pity());
        assertEquals(1, defaults.crazyBonusProofs());
        assertTrue(defaults.huntGuaranteedBossSkill());

        try (InputStream in = getClass().getResourceAsStream("/config.yml")) {
            assertNotNull(in, "config.yml resource should exist");
            YamlConfiguration yaml =
                    YamlConfiguration.loadConfiguration(
                            new InputStreamReader(in, StandardCharsets.UTF_8));
            CombatConfig resourceConfig = new CombatConfig(yaml);
            assertEquals(30, resourceConfig.coinMin());
            assertEquals(60, resourceConfig.coinMax());
            assertEquals(0.18, resourceConfig.dropChance());
            assertEquals(12, resourceConfig.pity());
            assertEquals(1, resourceConfig.crazyBonusProofs());
            assertTrue(resourceConfig.huntGuaranteedBossSkill());
        }

        YamlConfiguration overridden = new YamlConfiguration();
        overridden.set("crazy.bonus-proofs", -3);
        overridden.set("hunt.guaranteed-boss-skill", false);
        CombatConfig clamped = new CombatConfig(overridden);
        assertEquals(0, clamped.crazyBonusProofs());
        assertFalse(clamped.huntGuaranteedBossSkill());
    }

    @Test
    void guaranteedHuntBossSkillDropsAndPreservesRegularPity(@TempDir Path dir) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("crazy.drop-chance", 0.0);
        yaml.set("crazy.pity", 12);
        yaml.set("hunt.guaranteed-boss-skill", true);
        CombatConfig config = new CombatConfig(yaml);

        PlayerCombatStore store = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        CombatParticipationService participation =
                new CombatParticipationService(null, config, store, null);
        CombatTreeService treeService = new CombatTreeService(store, null, null);
        participation.setTreeService(treeService);

        // Case 1: onHuntBossDefeated with pity=7 -> 100% drop, pity stays 7
        UUID p1 = UUID.randomUUID();
        CombatPlayer d1 = store.getOrCreate(p1);
        d1.pity(7);
        UUID boss1Id = UUID.randomUUID();
        participation.onHuntBossDefeated(
                boss1Id, stubMob(boss1Id, Set.of("fugu_hunt_boss")), List.of(p1));
        assertEquals(1, d1.storage().size());
        assertEquals(7, d1.pity());
        assertEquals(3, d1.proofs());
        assertEquals(600L, d1.combatXp());

        // Case 2: onDeath for fugu_hunt_boss with pity=5 -> 100% drop, pity stays 5
        UUID p2 = UUID.randomUUID();
        CombatPlayer d2 = store.getOrCreate(p2);
        d2.pity(5);
        killMob(
                participation,
                stubPlayer(p2),
                stubMob(UUID.randomUUID(), Set.of("fugu_hunt_boss")),
                20.0);
        assertEquals(1, d2.storage().size());
        assertEquals(5, d2.pity());
        assertEquals(3, d2.proofs());
        assertEquals(600L, d2.combatXp());

        // Case 3: guaranteed Hunt Boss with pity already at threshold (12) still preserves pity=12
        UUID p3 = UUID.randomUUID();
        CombatPlayer d3 = store.getOrCreate(p3);
        d3.pity(12);
        UUID boss3Id = UUID.randomUUID();
        participation.onHuntBossDefeated(
                boss3Id, stubMob(boss3Id, Set.of("fugu_hunt_boss")), List.of(p3));
        assertEquals(1, d3.storage().size());
        assertEquals(12, d3.pity());

        // Case 4: grantDroppedSkill with preservePityOnGuaranteed=true keeps pity intact on both
        // fallback and FAILED
        SkillItem item = new SkillItem(HunterSkills.RAPID, 2, Rarity.RARE, 1, Map.of());
        CombatPlayer fullFallbackOk = new CombatPlayer(UUID.randomUUID());
        fullFallbackOk.addSkill(item);
        fullFallbackOk.pity(7);
        assertEquals(
                CombatParticipationService.DropPlacement.FALLBACK_MAIL_OR_INVENTORY,
                CombatParticipationService.grantDroppedSkill(
                        fullFallbackOk, item, 1, ignored -> true, true));
        assertEquals(7, fullFallbackOk.pity());

        CombatPlayer fullFallbackFail = new CombatPlayer(UUID.randomUUID());
        fullFallbackFail.addSkill(item);
        fullFallbackFail.pity(12);
        assertEquals(
                CombatParticipationService.DropPlacement.FAILED,
                CombatParticipationService.grantDroppedSkill(
                        fullFallbackFail, item, 1, ignored -> false, true));
        assertEquals(12, fullFallbackFail.pity());

        // Case 5: hunt.guaranteed-boss-skill=false does not force drop below pity, and forced pity
        // drops & resets to 0 when pity=12
        YamlConfiguration disabledYaml = new YamlConfiguration();
        disabledYaml.set("crazy.drop-chance", 0.0);
        disabledYaml.set("crazy.pity", 12);
        disabledYaml.set("hunt.guaranteed-boss-skill", false);
        CombatParticipationService noGuarantee =
                new CombatParticipationService(null, new CombatConfig(disabledYaml), store, null);
        UUID p4 = UUID.randomUUID();
        CombatPlayer d4 = store.getOrCreate(p4);
        d4.pity(5);
        UUID boss4Id = UUID.randomUUID();
        noGuarantee.onHuntBossDefeated(
                boss4Id, stubMob(boss4Id, Set.of("fugu_hunt_boss")), List.of(p4));
        assertEquals(0, d4.storage().size());
        assertEquals(6, d4.pity());

        UUID p5 = UUID.randomUUID();
        CombatPlayer d5 = store.getOrCreate(p5);
        d5.pity(12);
        UUID boss5Id = UUID.randomUUID();
        noGuarantee.onHuntBossDefeated(
                boss5Id, stubMob(boss5Id, Set.of("fugu_hunt_boss")), List.of(p5));
        assertEquals(1, d5.storage().size());
        assertEquals(0, d5.pity());
        assertNotEquals(Rarity.COMMON, d5.storage().get(0).item().rarity());

        // Case 6: symmetric double-payout prevention (both onDeath->onHuntBossDefeated and reverse)
        UUID p6 = UUID.randomUUID();
        CombatPlayer d6 = store.getOrCreate(p6);
        d6.pity(4);
        UUID boss6Id = UUID.randomUUID();
        LivingEntity boss6 = stubMob(boss6Id, Set.of("fugu_hunt_boss"));
        killMob(participation, stubPlayer(p6), boss6, 20.0);
        participation.onHuntBossDefeated(boss6Id, boss6, List.of(p6));
        assertEquals(1, d6.storage().size());
        assertEquals(3, d6.proofs());
        assertEquals(600L, d6.combatXp());
        assertEquals(4, d6.pity());

        UUID p7 = UUID.randomUUID();
        CombatPlayer d7 = store.getOrCreate(p7);
        d7.pity(4);
        UUID boss7Id = UUID.randomUUID();
        LivingEntity boss7 = stubMob(boss7Id, Set.of("fugu_hunt_boss"));
        participation.onHuntBossDefeated(boss7Id, boss7, List.of(p7));
        killMob(participation, stubPlayer(p7), boss7, 20.0);
        assertEquals(1, d7.storage().size());
        assertEquals(3, d7.proofs());
        assertEquals(600L, d7.combatXp());
        assertEquals(4, d7.pity());
    }

    @Test
    void crazyMobAwardsConfiguredBonusProofsAndAppearsInRewardParts(@TempDir Path dir) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("crazy.drop-chance", 0.0);
        yaml.set("crazy.pity", 12);
        CombatConfig defaultProofConfig = new CombatConfig(yaml);

        PlayerCombatStore store = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        CombatParticipationService participation =
                new CombatParticipationService(null, defaultProofConfig, store, null);
        CombatTreeService treeService = new CombatTreeService(store, null, null);
        participation.setTreeService(treeService);

        UUID playerId = UUID.randomUUID();
        Player attacker = stubPlayer(playerId);
        killMob(
                participation,
                attacker,
                stubMob(UUID.randomUUID(), Set.of(CrazyEliteService.TAG_BUFFED)),
                20.0);

        CombatPlayer data = store.getOrCreate(playerId);
        assertEquals(1, data.proofs());
        assertEquals(80L, data.combatXp());
        assertEquals(1, data.pity());

        YamlConfiguration customYaml = new YamlConfiguration();
        customYaml.set("crazy.drop-chance", 0.0);
        customYaml.set("crazy.bonus-proofs", 2);
        CombatParticipationService customParticipation =
                new CombatParticipationService(null, new CombatConfig(customYaml), store, null);
        customParticipation.setTreeService(treeService);
        killMob(
                customParticipation,
                attacker,
                stubMob(UUID.randomUUID(), Set.of(CrazyEliteService.TAG_BUFFED)),
                20.0);
        assertEquals(3, data.proofs());
        assertEquals(160L, data.combatXp());

        List<String> parts =
                CombatParticipationService.buildRewardParts(
                        45, true, 80L, 0, 0, 1, null, null, null);
        assertTrue(parts.contains("コイン 45"));
        assertTrue(parts.contains("戦闘XP +80"));
        assertTrue(parts.contains("狩人の証 +1"));
    }
}
