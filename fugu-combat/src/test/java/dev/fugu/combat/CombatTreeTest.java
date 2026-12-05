package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.CombatPassiveTree;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatXpCurve;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class CombatTreeTest {
    @TempDir Path tmp;

    @Test
    void treeHasTwentyNineValidNodesAcrossFourBranches() {
        List<CombatPassiveTree.Node> all = CombatPassiveTree.all();
        assertEquals(29, all.size());
        assertEquals(11, CombatPassiveTree.byBranch(CombatPassiveTree.Branch.MASTERY).size());
        assertEquals(6, CombatPassiveTree.byBranch(CombatPassiveTree.Branch.HUNT).size());
        assertEquals(6, CombatPassiveTree.byBranch(CombatPassiveTree.Branch.WILD).size());
        assertEquals(6, CombatPassiveTree.byBranch(CombatPassiveTree.Branch.TRACK).size());

        Set<String> ids = new HashSet<>();
        for (CombatPassiveTree.Node node : all) {
            assertTrue(ids.add(node.id()), "duplicate id: " + node.id());
            assertFalse(node.name().isBlank());
            assertFalse(node.summary().isBlank());
            assertTrue(node.costSp() > 0);
            for (String req : node.requiresAny()) {
                assertTrue(CombatPassiveTree.byId(req).isPresent(), "missing req: " + req);
            }
            if (node.keystone()) {
                assertEquals(2, node.requiresAny().size());
            }
        }

        for (String legacy :
                List.of(
                        "hunter_quick",
                        "hunter_ranged",
                        "hunter_crit",
                        "hunter_combo",
                        "hunter_mark",
                        "ATK01",
                        "ATK02",
                        "ATK03",
                        "ATK04",
                        "ATK05",
                        "ATK06",
                        "ATK07",
                        "ATK08",
                        "ATK09",
                        "ATK10",
                        "ATK11")) {
            assertTrue(CombatPassiveTree.byId(legacy).isPresent(), "missing id: " + legacy);
        }
    }

    @Test
    void enforcesPrerequisitesExclusiveChoicesOrKeystonesAndSp() {
        Set<String> unlocked = new LinkedHashSet<>();

        var missingReq = CombatPassiveTree.canUnlock(unlocked, "ATK02", 10);
        assertFalse(missingReq.ok());
        assertEquals(CombatPassiveTree.UnlockStatus.MISSING_PREREQUISITE, missingReq.status());

        var lowSp = CombatPassiveTree.canUnlock(unlocked, "ATK01", 0);
        assertFalse(lowSp.ok());
        assertEquals(CombatPassiveTree.UnlockStatus.INSUFFICIENT_SP, lowSp.status());

        assertTrue(CombatPassiveTree.canUnlock(unlocked, "ATK01", 5).ok());
        unlocked.add("ATK01");
        var already = CombatPassiveTree.canUnlock(unlocked, "ATK01", 5);
        assertFalse(already.ok());
        assertEquals(CombatPassiveTree.UnlockStatus.ALREADY_UNLOCKED, already.status());

        unlocked.addAll(List.of("hunter_quick", "hunter_ranged", "hunter_crit"));
        assertTrue(CombatPassiveTree.canUnlock(unlocked, "hunter_sniper", 5).ok());
        unlocked.add("hunter_sniper");

        var conflict = CombatPassiveTree.canUnlock(unlocked, "hunter_barrage", 5);
        assertFalse(conflict.ok());
        assertEquals(CombatPassiveTree.UnlockStatus.EXCLUSIVE_CONFLICT, conflict.status());

        // Keystone accepts either exclusive choice via OR prerequisite.
        assertTrue(CombatPassiveTree.canUnlock(unlocked, "hunter_ks_deadeye", 3).ok());

        // Alternative branch path also satisfies keystone.
        Set<String> alt = Set.of("hunter_quick", "hunter_ranged", "hunter_crit", "hunter_barrage");
        assertTrue(CombatPassiveTree.canUnlock(alt, "hunter_ks_deadeye", 3).ok());

        assertEquals(
                1.12d * 1.15d * 1.12d * 1.10d * 1.10d * 1.12d,
                CombatPassiveTree.masteryDamageMultiplier(
                        Set.of("ATK01", "ATK02", "ATK08", "ATK09", "ATK10", "ATK11"),
                        true,
                        true,
                        true,
                        true),
                1e-9);
        assertEquals(0.50d, CombatPassiveTree.reachBaseBonus(Set.of("ATK03", "ATK04")), 1e-9);
        assertEquals(
                0.25d,
                CombatPassiveTree.reachSwordBonus(Set.of("ATK03", "ATK04", "ATK05"), true),
                1e-9);
        assertEquals(
                0.0d,
                CombatPassiveTree.reachSwordBonus(Set.of("ATK03", "ATK04", "ATK05"), false),
                1e-9);
    }

    @Test
    void xpCurveCombinesBaseLifetimeAndCombatSpWithCap() {
        assertEquals(0, CombatXpCurve.lifetimeSp(0L));
        assertEquals(1, CombatXpCurve.lifetimeSp(500L));
        assertEquals(13, CombatXpCurve.lifetimeSp(100_000L));
        assertEquals(17, CombatXpCurve.lifetimeSp(200_000L));

        assertEquals(0, CombatXpCurve.combatSp(0L));
        assertEquals(1, CombatXpCurve.combatSp(200L));
        assertEquals(10, CombatXpCurve.combatSp(20_000L));
        assertEquals(11, CombatXpCurve.combatSp(25_000L));
        assertEquals(40, CombatXpCurve.combatSp(1_000_000L));

        assertEquals(5 + 13 + 10, CombatXpCurve.totalSp(5, 100_000L, 20_000L));
    }

    @Test
    void losslessRpgMigrationNeverGoesNegativeAndSupportsOutOfCombatRespec() {
        UUID id = UUID.randomUUID();
        UUID heavyUser = UUID.randomUUID();
        PlayerCombatStore store =
                new PlayerCombatStore(tmp.toFile(), Logger.getAnonymousLogger());
        RpgTreeBridge bridge =
                new RpgTreeBridge(
                        uuid -> 100_000L,
                        uuid ->
                                uuid.equals(heavyUser)
                                        ? Set.of(
                                                "ATK01", "ATK02", "ATK03", "ATK04", "ATK05",
                                                "ATK06", "ATK07", "ATK08", "ATK09", "ATK10",
                                                "ATK11")
                                        : Set.of(
                                                "ATK01", "ATK02", "ATK03", "ATK04", "ATK05",
                                                "ATK06", "ATK07"));
        CombatTreeService service = new CombatTreeService(store, null, bridge);

        service.syncAndMigrate(id);
        CombatPlayer data = store.get(id);
        assertNotNull(data);
        assertTrue(data.rpgMigrated());
        assertEquals(100_000L, data.migratedLifetimeXp());
        assertEquals(7, data.passives().size());
        assertEquals(18, service.totalSp(id));
        assertEquals(14, service.spentSp(id));
        assertEquals(4, service.availableSp(id));
        assertEquals(4, data.passivePoints());

        // Heavy legacy user (spent 24 > total 18): available SP stays 0, never negative.
        service.syncAndMigrate(heavyUser);
        assertEquals(24, service.spentSp(heavyUser));
        assertEquals(0, service.availableSp(heavyUser));

        // Grant combat XP -> increases SP.
        int gained = service.grantCombatXp(id, 600L);
        assertEquals(2, gained);
        assertEquals(6, service.availableSp(id));

        // In-combat respec rejected.
        var blocked = service.respec(id, true);
        assertFalse(blocked.ok());
        assertEquals(7, data.passives().size());

        // Out-of-combat respec refunds all SP and does not re-import legacy unlocks.
        var respec = service.respec(id, false);
        assertTrue(respec.ok());
        assertTrue(data.passives().isEmpty());
        assertEquals(20, service.availableSp(id));
        service.syncAndMigrate(id);
        assertTrue(data.passives().isEmpty());

        var unlock = service.unlock(id, "ATK01");
        assertTrue(unlock.ok());
        assertEquals(19, service.availableSp(id));
    }

    @Test
    void syncAndMigrateDoesNotStampMigratedWhenBridgeUnavailable(@TempDir Path storeDir) {
        UUID id = UUID.randomUUID();
        PlayerCombatStore store =
                new PlayerCombatStore(storeDir.toFile(), Logger.getAnonymousLogger());

        CombatTreeService nullBridgeService = new CombatTreeService(store, null, null);
        nullBridgeService.syncAndMigrate(id);
        assertFalse(store.getOrCreate(id).rpgMigrated());

        CombatTreeService disconnectedService =
                new CombatTreeService(store, null, new RpgTreeBridge());
        disconnectedService.syncAndMigrate(id);
        assertFalse(store.getOrCreate(id).rpgMigrated());

        RpgTreeBridge connectedBridge =
                new RpgTreeBridge(uuid -> 10_000L, uuid -> Set.of("ATK01", "ATK02"));
        CombatTreeService connectedService =
                new CombatTreeService(store, null, connectedBridge);
        connectedService.syncAndMigrate(id);
        assertTrue(store.getOrCreate(id).rpgMigrated());
        assertTrue(store.getOrCreate(id).passives().containsAll(Set.of("ATK01", "ATK02")));
    }

    @Test
    void combatPlayerAndStoreRoundTripNewFields(@TempDir Path storeDir) throws Exception {
        UUID id = UUID.randomUUID();
        PlayerCombatStore store =
                new PlayerCombatStore(storeDir.toFile(), Logger.getAnonymousLogger());
        CombatPlayer player = store.getOrCreate(id);
        assertEquals(List.of(2, 0, 1), player.effectiveMacro());
        assertTrue(player.macro().isEmpty());

        player.combatXp(4_200L);
        player.rpgMigrated(true);
        player.migratedLifetimeXp(85_000L);
        player.macro(List.of(0, 99, 3, -1, 4, 1, 2, 5)); // sanitized: max 5 elements in 0..5
        assertEquals(List.of(0, 3, 4, 1, 2), player.macro());
        assertEquals(List.of(0, 3, 4, 1, 2), player.effectiveMacro());
        store.save(player);
        store.flush();

        PlayerCombatStore reloaded =
                new PlayerCombatStore(storeDir.toFile(), Logger.getAnonymousLogger());
        reloaded.load();
        CombatPlayer loaded = reloaded.get(id);
        assertNotNull(loaded);
        assertEquals(4_200L, loaded.combatXp());
        assertTrue(loaded.rpgMigrated());
        assertEquals(85_000L, loaded.migratedLifetimeXp());
        assertEquals(List.of(0, 3, 4, 1, 2), loaded.macro());

        // Legacy players.yml without new fields still loads cleanly with defaults.
        UUID legacyId = UUID.randomUUID();
        Files.writeString(
                storeDir.resolve("players.yml"),
                String.join(
                        "\n",
                        "players:",
                        "  " + legacyId + ":",
                        "    job: hunter",
                        "    souls: 10"));
        reloaded.load();
        CombatPlayer legacy = reloaded.get(legacyId);
        assertNotNull(legacy);
        assertEquals(0L, legacy.combatXp());
        assertFalse(legacy.rpgMigrated());
        assertEquals(0L, legacy.migratedLifetimeXp());
        assertTrue(legacy.macro().isEmpty());
        assertEquals(List.of(2, 0, 1), legacy.effectiveMacro());
    }
}
