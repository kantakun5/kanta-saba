package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.HunterEvolutions;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StatKey;
import dev.fugu.combat.core.StoredSkill;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class SkillForgeExpansionTest {
    private static Player stubPlayer(UUID id) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "isOnline" -> false;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    case "toString" -> "StubPlayer[" + id + "]";
                    default -> null;
                });
    }

    @Test
    void bulkDismantleProtectsEquippedLockedAndHigherRarities(@TempDir Path tempDir) {
        PlayerCombatStore store = new PlayerCombatStore(tempDir.toFile(), Logger.getAnonymousLogger());
        SkillForgeService forge = new SkillForgeService(null, store, null, null, null);
        UUID id = UUID.randomUUID();
        Player player = stubPlayer(id);
        CombatPlayer data = store.getOrCreate(id);

        StoredSkill equippedPinned =
                data.addSkill(new SkillItem(HunterSkills.RAPID, 1, Rarity.COMMON, 0, Map.of()));
        StoredSkill equippedBestBySkillId =
                data.addSkill(new SkillItem(HunterSkills.TRAP, 1, Rarity.RARE, 1, Map.of(StatKey.DAMAGE, 3)));
        StoredSkill lockedCommon =
                data.addSkill(new SkillItem(HunterSkills.MARK, 1, Rarity.COMMON, 0, Map.of()));
        data.setSkillLocked(lockedCommon.uid(), true);
        StoredSkill extraCommon =
                data.addSkill(new SkillItem(HunterSkills.RAPID, 1, Rarity.COMMON, 0, Map.of()));
        StoredSkill extraRare =
                data.addSkill(new SkillItem(HunterSkills.NET, 1, Rarity.RARE, 1, Map.of(StatKey.CRIT_CHANCE, 2)));
        StoredSkill epicCopy =
                data.addSkill(new SkillItem(HunterSkills.BLAST, 1, Rarity.EPIC, 2, Map.of(StatKey.DAMAGE, 6, StatKey.CRIT_CHANCE, 4)));

        data.setLoadoutBinding(0, HunterSkills.RAPID, equippedPinned.uid());
        // Slot 1 points only by skillId without explicit uid; bestSkill must still be protected.
        data.setLoadoutBinding(1, HunterSkills.TRAP, "");

        SkillForgeService.BulkDismantleResult result = forge.bulkDismantle(player, Rarity.RARE);
        assertTrue(result.ok());
        assertEquals(2, result.count());
        assertEquals(3, result.proofsGained()); // 1 (COMMON) + 2 (RARE)
        assertEquals(3, data.proofs());

        assertNotNull(data.findSkill(equippedPinned.uid()));
        assertNotNull(data.findSkill(equippedBestBySkillId.uid()));
        assertNotNull(data.findSkill(lockedCommon.uid()));
        assertNotNull(data.findSkill(epicCopy.uid()));
        assertNull(data.findSkill(extraCommon.uid()));
        assertNull(data.findSkill(extraRare.uid()));
    }

    @Test
    void rerollStatReplacesSingleSlotWithoutDuplicatingOtherStats(@TempDir Path tempDir) {
        PlayerCombatStore store = new PlayerCombatStore(tempDir.toFile(), Logger.getAnonymousLogger());
        SkillForgeService forge = new SkillForgeService(null, store, null, null, null);
        UUID id = UUID.randomUUID();
        Player player = stubPlayer(id);
        CombatPlayer data = store.getOrCreate(id);

        Map<StatKey, Integer> initialStats = new LinkedHashMap<>();
        initialStats.put(StatKey.DAMAGE, 6);
        initialStats.put(StatKey.CRIT_CHANCE, 4);
        StoredSkill stored =
                data.addSkill(
                        new SkillItem(
                                HunterSkills.BLAST,
                                3,
                                Rarity.EPIC,
                                2,
                                initialStats));

        data.proofs(1);
        assertFalse(forge.rerollStatByUid(player, stored.uid(), 0, new Random(42L)).ok());

        data.proofs(2);
        SkillForgeService.Result res = forge.rerollStatByUid(player, stored.uid(), 0, new Random(42L));
        assertTrue(res.ok());
        assertEquals(0, data.proofs());

        SkillItem updated = data.findSkill(stored.uid()).item();
        assertEquals(2, updated.stats().size());
        List<Map.Entry<StatKey, Integer>> entries = new ArrayList<>(updated.stats().entrySet());
        assertNotEquals(StatKey.DAMAGE, entries.get(0).getKey());
        assertEquals(StatKey.CRIT_CHANCE, entries.get(1).getKey());
        assertEquals(4, entries.get(1).getValue());
    }

    @Test
    void promoteRarityPreservesExistingStatsAndAddsMissingLines(@TempDir Path tempDir) {
        PlayerCombatStore store = new PlayerCombatStore(tempDir.toFile(), Logger.getAnonymousLogger());
        SkillForgeService forge = new SkillForgeService(null, store, null, null, null);
        UUID id = UUID.randomUUID();
        Player player = stubPlayer(id);
        CombatPlayer data = store.getOrCreate(id);

        StoredSkill stored =
                data.addSkill(new SkillItem(HunterSkills.NET, 4, Rarity.COMMON, 0, Map.of()));
        data.proofs(6 + 12 + 24);

        // COMMON -> RARE (6 proofs)
        assertTrue(forge.promoteRarityByUid(player, stored.uid(), new Random(1L)).ok());
        SkillItem rare = data.findSkill(stored.uid()).item();
        assertEquals(Rarity.RARE, rare.rarity());
        assertEquals(1, rare.uniqueTier());
        assertEquals(1, rare.stats().size());
        Map.Entry<StatKey, Integer> rareStat = rare.stats().entrySet().iterator().next();

        // RARE -> EPIC (12 proofs): keeps existing stat intact, adds 1 new stat
        assertTrue(forge.promoteRarityByUid(player, stored.uid(), new Random(2L)).ok());
        SkillItem epic = data.findSkill(stored.uid()).item();
        assertEquals(Rarity.EPIC, epic.rarity());
        assertEquals(2, epic.uniqueTier());
        assertEquals(2, epic.stats().size());
        assertEquals(rareStat.getValue(), epic.stats().get(rareStat.getKey()));

        // EPIC -> LEGENDARY (24 proofs): keeps existing 2 stats intact, adds 2 new stats
        assertTrue(forge.promoteRarityByUid(player, stored.uid(), new Random(3L)).ok());
        SkillItem legendary = data.findSkill(stored.uid()).item();
        assertEquals(Rarity.LEGENDARY, legendary.rarity());
        assertEquals(3, legendary.uniqueTier());
        assertEquals(4, legendary.stats().size());
        for (Map.Entry<StatKey, Integer> prev : epic.stats().entrySet()) {
            assertEquals(prev.getValue(), legendary.stats().get(prev.getKey()));
        }
        assertEquals(0, data.proofs());

        // LEGENDARY cannot be promoted further
        data.proofs(100);
        assertFalse(forge.promoteRarityByUid(player, stored.uid(), new Random(4L)).ok());
    }

    @Test
    void craftEpicUltCostsFifteenProofsAndAddsEpicUltToStorage(@TempDir Path tempDir) {
        PlayerCombatStore store = new PlayerCombatStore(tempDir.toFile(), Logger.getAnonymousLogger());
        SkillForgeService forge = new SkillForgeService(null, store, null, null, null);
        UUID id = UUID.randomUUID();
        Player player = stubPlayer(id);
        CombatPlayer data = store.getOrCreate(id);

        data.proofs(14);
        assertFalse(forge.craftEpicUlt(player, new Random(7L)).ok());
        assertTrue(data.storage().isEmpty());

        data.proofs(15);
        SkillForgeService.Result res = forge.craftEpicUlt(player, new Random(7L));
        assertTrue(res.ok());
        assertEquals(0, data.proofs());
        assertEquals(1, data.storage().size());

        SkillItem crafted = data.storage().get(0).item();
        assertEquals(HunterSkills.ULT, crafted.skillId());
        assertEquals(1, crafted.level());
        assertEquals(Rarity.EPIC, crafted.rarity());
        assertEquals(2, crafted.uniqueTier());
        assertFalse(crafted.evolved());
        assertFalse(crafted.stats().isEmpty());
    }

    @Test
    void promoteRarityNeverExceedsSingleLineCapAcrossRepeatedTrials(@TempDir Path tempDir) {
        PlayerCombatStore store = new PlayerCombatStore(tempDir.toFile(), Logger.getAnonymousLogger());
        SkillForgeService forge = new SkillForgeService(null, store, null, null, null);
        UUID id = UUID.randomUUID();
        Player player = stubPlayer(id);
        CombatPlayer data = store.getOrCreate(id);

        for (int trial = 0; trial < 30; trial++) {
            StoredSkill stored =
                    data.addSkill(new SkillItem(HunterSkills.BLAST, 1, Rarity.COMMON, 0, Map.of()));
            data.proofs(6 + 12 + 24);
            assertTrue(forge.promoteRarityByUid(player, stored.uid(), new Random(100L + trial)).ok());
            assertTrue(forge.promoteRarityByUid(player, stored.uid(), new Random(200L + trial)).ok());
            assertTrue(forge.promoteRarityByUid(player, stored.uid(), new Random(300L + trial)).ok());

            SkillItem promoted = data.findSkill(stored.uid()).item();
            assertEquals(Rarity.LEGENDARY, promoted.rarity());
            assertEquals(Rarity.LEGENDARY.statLines(), promoted.stats().size());
            for (Map.Entry<StatKey, Integer> entry : promoted.stats().entrySet()) {
                assertTrue(
                        entry.getValue() <= entry.getKey().value(Rarity.LEGENDARY),
                        "stat exceeded single-line cap: " + entry);
            }
        }
    }

    @Test
    void allEightSkillsHaveEvolutionsIncludingNetAndBlast() {
        assertEquals(8, HunterEvolutions.all().size());
        assertEquals("縛雷網", HunterEvolutions.name(HunterSkills.NET));
        assertEquals("連環爆矢", HunterEvolutions.name(HunterSkills.BLAST));
    }
}
