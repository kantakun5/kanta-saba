package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.qol.ActionGuardDecision;
import dev.fugu.api.qol.ActionKind;
import dev.fugu.api.qol.OwnershipKind;
import dev.fugu.api.qol.RespawnRightDecision;
import dev.fugu.api.qol.RetaliationExposure;
import dev.fugu.combat.core.CombatPlayer;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CombatQolBridgeAndStrictStoreTest {

    private static PlayerCombatStore newStore(Path dir) {
        return new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
    }

    @Test
    void absentFileLoadsAsCanonicalEmpty(@TempDir Path dir) {
        PlayerCombatStore store = newStore(dir);
        assertFalse(store.isLoadedSuccessfully(), "initial state before any load");
        assertEquals(0L, store.loadGeneration());
        store.load();
        assertTrue(store.isLoadedSuccessfully());
        assertEquals(1L, store.loadGeneration());
        assertNull(store.get(UUID.randomUUID()));
    }

    @Test
    void blankAndZeroByteFilesAreRejected(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("players.yml"), "");
        PlayerCombatStore store = newStore(dir);
        store.load();
        assertFalse(store.isLoadedSuccessfully());
        assertEquals(0L, store.loadGeneration());

        Files.writeString(dir.resolve("players.yml"), "   \n\n");
        PlayerCombatStore store2 = newStore(dir);
        store2.load();
        assertFalse(store2.isLoadedSuccessfully());
    }

    @Test
    void duplicateKeysAndUnknownTopLevelAreRejected(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("players.yml"), "players: {}\nplayers: {}\n");
        PlayerCombatStore dup = newStore(dir);
        dup.load();
        assertFalse(dup.isLoadedSuccessfully());

        Files.writeString(dir.resolve("players.yml"), "players: {}\nother: 1\n");
        PlayerCombatStore unknown = newStore(dir);
        unknown.load();
        assertFalse(unknown.isLoadedSuccessfully());

        Files.writeString(dir.resolve("players.yml"), "{}\n");
        PlayerCombatStore rootEmpty = newStore(dir);
        rootEmpty.load();
        assertFalse(rootEmpty.isLoadedSuccessfully(), "root {} is not the canonical empty form");
    }

    @Test
    void caseInsensitiveDuplicateUuidKeysAreRejected(@TempDir Path dir) throws Exception {
        UUID id = UUID.randomUUID();
        String lower = id.toString();
        String upper = lower.toUpperCase(java.util.Locale.ROOT);
        String yaml =
                "players:\n  " + lower + ":\n    souls: 1\n  " + upper + ":\n    souls: 2\n";
        Files.writeString(dir.resolve("players.yml"), yaml);
        PlayerCombatStore store = newStore(dir);
        store.load();
        assertFalse(store.isLoadedSuccessfully());
        assertNull(store.get(id));
    }

    @Test
    void oversizedLoadoutAndInvalidStatKeyAreRejected(@TempDir Path dir) throws Exception {
        UUID id = UUID.randomUUID();
        String longLoadout =
                "players:\n  " + id + ":\n    loadout: [a, b, c, d, e, f, g]\n";
        Files.writeString(dir.resolve("players.yml"), longLoadout);
        PlayerCombatStore store = newStore(dir);
        store.load();
        assertFalse(store.isLoadedSuccessfully());
        assertNull(store.get(id));

        String badStat =
                "players:\n  " + id + ":\n    skills:\n      u1:\n        skill-id: blast\n"
                        + "        stats:\n          nope_stat: 3\n";
        Files.writeString(dir.resolve("players.yml"), badStat);
        PlayerCombatStore store2 = newStore(dir);
        store2.load();
        assertFalse(store2.isLoadedSuccessfully());
    }

    @Test
    void failedLoadSuppressesWritesAndCreation(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("players.yml"), "players: [not-a-map]\n");
        PlayerCombatStore store = newStore(dir);
        store.load();
        assertFalse(store.isLoadedSuccessfully());

        UUID id = UUID.randomUUID();
        CombatPlayer transientPlayer = store.getOrCreate(id);
        assertNotNull(transientPlayer);
        assertNull(store.get(id), "getOrCreate must not insert while degraded");
        store.save(transientPlayer);
        assertNull(store.get(id));
        store.saveAll();
        assertEquals("players: [not-a-map]\n", Files.readString(dir.resolve("players.yml")));
        File tmp = dir.resolve("players.yml.tmp").toFile();
        assertFalse(tmp.exists());
    }

    @Test
    void bridgeReadyAfterLoadAndDisabledBridgeFailsClosed(@TempDir Path dir) {
        PlayerCombatStore store = newStore(dir);
        CombatQolQueryBridge bridge =
                new CombatQolQueryBridge(store, null, null, null, null, null);
        assertFalse(bridge.isReady(), "generation 0 before load");
        store.load();
        assertTrue(bridge.isReady());
        assertEquals(1L, bridge.loadGeneration());
        assertEquals("FuguCombat", bridge.pluginName());
        assertFalse(bridge.isExplicitlyDisabled());
        assertEquals(
                OwnershipKind.UNKNOWN,
                bridge.queryBlock(UUID.randomUUID(), 0, 64, 0).kind());
        assertEquals(
                ActionGuardDecision.ALLOWED,
                bridge.evaluateAction(UUID.randomUUID(), ActionKind.GENERIC_QOL, UUID.randomUUID()));
        assertEquals(
                RetaliationExposure.NONE,
                bridge.inspectDamageRetaliation(UUID.randomUUID()));

        CombatQolQueryBridge disabled = CombatQolQueryBridge.explicitlyDisabled();
        assertTrue(disabled.isExplicitlyDisabled());
        assertFalse(disabled.isReady());
        assertEquals(0L, disabled.loadGeneration());
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                disabled.queryBlock(UUID.randomUUID(), 0, 64, 0).kind());
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                disabled.queryEntity(UUID.randomUUID(), UUID.randomUUID()).kind());
        assertEquals(
                ActionGuardDecision.ALLOWED,
                disabled.evaluateAction(UUID.randomUUID(), ActionKind.GENERIC_QOL, null));
        assertEquals(
                RespawnRightDecision.NOT_OVERRIDDEN,
                disabled.evaluateRespawnRight(UUID.randomUUID(), null));
        assertEquals(
                RetaliationExposure.NONE,
                disabled.inspectDamageRetaliation(UUID.randomUUID()));
    }
}
