package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StatKey;
import dev.fugu.combat.core.StoredSkill;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class VirtualStorageTest {
    @Test
    void highestScoreSkillWinsAcrossMultipleCopies() {
        CombatPlayer player = new CombatPlayer(UUID.randomUUID());
        StoredSkill common =
                player.addSkill(new SkillItem(HunterSkills.RAPID, 1, Rarity.COMMON, 0, Map.of()));
        StoredSkill epic =
                player.addSkill(
                        new SkillItem(
                                HunterSkills.RAPID,
                                5,
                                Rarity.EPIC,
                                2,
                                Map.of(StatKey.DAMAGE, 6),
                                false));
        StoredSkill evolvedRare =
                player.addSkill(
                        new SkillItem(
                                HunterSkills.RAPID,
                                5,
                                Rarity.RARE,
                                1,
                                Map.of(StatKey.CRIT_CHANCE, 2),
                                true));

        assertEquals(evolvedRare.uid(), player.bestSkill(HunterSkills.RAPID).uid());
        assertTrue(StoredSkill.score(epic.item()) > StoredSkill.score(common.item()));
    }

    @Test
    void storeSavesAndReloadsVirtualStorageAndModes(@TempDir Path tempDir) {
        UUID playerId = UUID.randomUUID();
        PlayerCombatStore store = new PlayerCombatStore(tempDir.toFile(), Logger.getAnonymousLogger());
        CombatPlayer player = store.getOrCreate(playerId);
        player.job(CombatJob.HUNTER);
        player.mode(CombatMode.COMBAT);
        player.proofs(12);
        StoredSkill stored =
                player.addSkill(
                        new SkillItem(
                                HunterSkills.BLAST,
                                3,
                                Rarity.LEGENDARY,
                                3,
                                Map.of(StatKey.SOUL_DAMAGE, 30, StatKey.SKILL_RANGE, 3)));
        player.setSkillLocked(stored.uid(), true);
        player.setLoadoutBinding(0, HunterSkills.BLAST, stored.uid());
        store.save(player);
        store.flush();

        PlayerCombatStore reloaded = new PlayerCombatStore(tempDir.toFile(), Logger.getAnonymousLogger());
        reloaded.load();
        CombatPlayer loaded = reloaded.get(playerId);
        assertNotNull(loaded);
        assertEquals(CombatJob.HUNTER, loaded.job());
        assertEquals(CombatMode.COMBAT, loaded.mode());
        assertEquals(12, loaded.proofs());
        assertEquals(1, loaded.storage().size());
        StoredSkill loadedSkill = loaded.findSkill(stored.uid());
        assertNotNull(loadedSkill);
        assertTrue(loadedSkill.locked());
        assertEquals(30, loadedSkill.item().stats().get(StatKey.SOUL_DAMAGE));
        assertEquals(stored.uid(), loaded.loadoutUid(0));
    }

    @Test
    void loadsLegacyPlayersYamlWithoutNewFields(@TempDir Path tempDir) throws Exception {
        UUID playerId = UUID.randomUUID();
        String legacy = String.join(
                "\n",
                "players:",
                "  " + playerId + ":",
                "    job: hunter",
                "    souls: 35",
                "    passive-points: 2",
                "    proofs: 4",
                "    passives:",
                "      - hunter_crit",
                "    loadout:",
                "      - hunter_rapid",
                "      - ''",
                "      - ''",
                "      - ''",
                "      - ''",
                "      - ''",
                "    pity: 7",
                "    first-clear: true");
        Files.writeString(tempDir.resolve("players.yml"), legacy);

        PlayerCombatStore store = new PlayerCombatStore(tempDir.toFile(), Logger.getAnonymousLogger());
        store.load();
        CombatPlayer loaded = store.get(playerId);
        assertNotNull(loaded);
        assertEquals(CombatMode.LIFE, loaded.mode());
        assertEquals(35, loaded.souls());
        assertEquals("hunter_rapid", loaded.loadout().get(0));
        assertEquals("", loaded.loadoutUid(0));
        assertTrue(loaded.storage().isEmpty());
        assertNull(loaded.findSkill("missing"));
    }
}
