package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillItem;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class RaidCombatRewardServiceTest {
    private static Player stubPlayer(UUID id) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "isOnline" -> false;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> id.hashCode();
                                    case "toString" -> "StubPlayer[" + id + "]";
                                    default -> null;
                                });
    }

    @Test
    void openSealedSkillTomeStoresInVirtualStorageAndFallsBackOrFailsClosed(@TempDir Path dir) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("crazy.virtual-storage-cap", 1);
        CombatConfig config = new CombatConfig(yaml);
        PlayerCombatStore store = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        CombatTreeService treeService = new CombatTreeService(store, null, null);
        RaidCombatRewardServiceImpl service =
                new RaidCombatRewardServiceImpl(config, store, treeService, null, null);

        // Null player fails safely
        RaidCombatRewardService.SkillRollResult nullResult =
                service.openSealedSkillTome(null, 2, true, "k0");
        assertFalse(nullResult.ok());
        assertEquals("FAILED", nullResult.placement());

        UUID playerId = UUID.randomUUID();
        Player player = stubPlayer(playerId);
        CombatPlayer data = store.getOrCreate(playerId);
        data.job(CombatJob.MAGE);
        data.pity(17);

        // 1st tome -> VIRTUAL_STORAGE (cap is 1)
        RaidCombatRewardService.SkillRollResult first =
                service.openSealedSkillTome(
                        player, 3, true, "k1", new Random(1L), ignored -> false);
        assertTrue(first.ok());
        assertEquals("VIRTUAL_STORAGE", first.placement());
        assertEquals("mage", CombatSkills.jobOf(first.skillId()).orElseThrow().id());
        assertTrue(first.level() >= 2 && first.level() <= 4);
        assertEquals(1, data.storage().size());
        assertEquals(17, data.pity());

        // Reload from disk to verify persistence
        PlayerCombatStore reloaded = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        reloaded.load();
        assertEquals(1, reloaded.getOrCreate(playerId).storage().size());

        // 2nd tome when storage full and fallback fails -> fail-closed (ok=false, nothing added/changed)
        RaidCombatRewardService.SkillRollResult failed =
                service.openSealedSkillTome(
                        player, 2, false, "k2", new Random(2L), ignored -> false);
        assertFalse(failed.ok());
        assertEquals("FAILED", failed.placement());
        assertEquals(1, data.storage().size());
        assertEquals(17, data.pity());

        // 3rd tome when storage full and fallback succeeds -> FALLBACK_MAIL_OR_INVENTORY
        RaidCombatRewardService.SkillRollResult fallback =
                service.openSealedSkillTome(
                        player, 1, false, "k3", new Random(3L), ignored -> true);
        assertTrue(fallback.ok());
        assertEquals("FALLBACK_MAIL_OR_INVENTORY", fallback.placement());
        assertEquals(1, data.storage().size());
        assertEquals(17, data.pity());
    }

    @Test
    void openSealedSkillTomeDefaultsToHunterWhenJobUnset(@TempDir Path dir) {
        CombatConfig config = new CombatConfig(new YamlConfiguration());
        PlayerCombatStore store = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        RaidCombatRewardServiceImpl service =
                new RaidCombatRewardServiceImpl(config, store, null, null, null);
        UUID playerId = UUID.randomUUID();
        Player player = stubPlayer(playerId);

        RaidCombatRewardService.SkillRollResult result =
                service.openSealedSkillTome(
                        player, 1, false, "" , new Random(7L), ignored -> false);
        assertTrue(result.ok());
        assertEquals("VIRTUAL_STORAGE", result.placement());
        assertEquals(CombatJob.HUNTER, CombatSkills.jobOf(result.skillId()).orElseThrow());
        assertTrue(result.level() >= 1 && result.level() <= 2);
    }

    @Test
    void grantRaidExtractionBonusGrantsXpAndProofsAndPersists(@TempDir Path dir) {
        CombatConfig config = new CombatConfig(new YamlConfiguration());
        PlayerCombatStore store = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        CombatTreeService treeService = new CombatTreeService(store, null, null);
        RaidCombatRewardServiceImpl service =
                new RaidCombatRewardServiceImpl(config, store, treeService, null, null);

        assertFalse(service.grantRaidExtractionBonus(null, 100L, 1));
        UUID playerId = UUID.randomUUID();
        assertFalse(service.grantRaidExtractionBonus(playerId, 0L, 0));
        assertFalse(service.grantRaidExtractionBonus(playerId, -10L, 1));
        assertFalse(service.grantRaidExtractionBonus(playerId, 100L, -1));

        CombatPlayer data = store.getOrCreate(playerId);
        data.job(CombatJob.WARRIOR);
        data.addSkill(new SkillItem(HunterSkills.RAPID, 1, Rarity.COMMON, 0, Map.of()));

        assertTrue(service.grantRaidExtractionBonus(playerId, 350L, 4));
        assertEquals(350L, data.combatXp());
        assertEquals(350L, data.jobXp(CombatJob.WARRIOR));
        assertEquals(4, data.proofs());

        PlayerCombatStore reloaded = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        reloaded.load();
        CombatPlayer persisted = reloaded.getOrCreate(playerId);
        assertEquals(350L, persisted.combatXp());
        assertEquals(350L, persisted.jobXp(CombatJob.WARRIOR));
        assertEquals(4, persisted.proofs());
    }
}
