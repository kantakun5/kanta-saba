package dev.fugu.rpg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.qol.ActionGuardDecision;
import dev.fugu.api.qol.ActionKind;
import dev.fugu.api.qol.OwnershipKind;
import dev.fugu.api.qol.RespawnContext;
import dev.fugu.api.qol.RespawnRightDecision;
import dev.fugu.api.qol.RetaliationExposure;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RpgQolBridgeAndStrictAttackTreeTest {

    private static AttackTreeService newTree(Path dir) {
        return new AttackTreeService(dir.resolve("attack-tree.yml"), Logger.getAnonymousLogger());
    }

    @Test
    void absentFileLoadsAsCanonicalEmpty(@TempDir Path dir) throws Exception {
        AttackTreeService tree = newTree(dir);
        assertFalse(tree.isLoadedSuccessfully(), "initial state before any load");
        assertEquals(0L, tree.loadGeneration());
        tree.load();
        assertTrue(tree.isLoadedSuccessfully());
        assertEquals(1L, tree.loadGeneration());
        tree.save();
        assertEquals("players: {}\n", Files.readString(dir.resolve("attack-tree.yml")));
    }

    @Test
    void blankDuplicateUnknownAndInvalidNodeAreRejected(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("attack-tree.yml");

        Files.writeString(file, "");
        AttackTreeService blank = newTree(dir);
        blank.load();
        assertFalse(blank.isLoadedSuccessfully());
        assertEquals(0L, blank.loadGeneration());

        Files.writeString(file, "players: {}\nplayers: {}\n");
        AttackTreeService dup = newTree(dir);
        dup.load();
        assertFalse(dup.isLoadedSuccessfully());

        Files.writeString(file, "players: {}\nother: 1\n");
        AttackTreeService unknown = newTree(dir);
        unknown.load();
        assertFalse(unknown.isLoadedSuccessfully());

        UUID id = UUID.randomUUID();
        Files.writeString(file, "players:\n  " + id + ":\n    - ATK99\n");
        AttackTreeService badNode = newTree(dir);
        badNode.load();
        assertFalse(badNode.isLoadedSuccessfully());

        Files.writeString(file, "{}\n");
        AttackTreeService rootEmpty = newTree(dir);
        rootEmpty.load();
        assertFalse(rootEmpty.isLoadedSuccessfully(), "root {} is not the canonical empty form");
    }

    @Test
    void caseInsensitiveDuplicateUuidKeysAreRejected(@TempDir Path dir) throws Exception {
        UUID id = UUID.randomUUID();
        String lower = id.toString();
        String upper = lower.toUpperCase(java.util.Locale.ROOT);
        Files.writeString(
                dir.resolve("attack-tree.yml"),
                "players:\n  " + lower + ":\n    - ATK01\n  " + upper + ":\n    - ATK02\n");
        AttackTreeService tree = newTree(dir);
        tree.load();
        assertFalse(tree.isLoadedSuccessfully());
        assertTrue(tree.unlocked(id).isEmpty());
    }

    @Test
    void saveFailureRollsBackUnlock(@TempDir Path dir) throws Exception {
        // Parent path exists as a regular file: load sees an absent file, save must fail.
        Path blocker = dir.resolve("blocker");
        Files.writeString(blocker, "x");
        Path file = blocker.resolve("attack-tree.yml");
        AttackTreeService tree =
                new AttackTreeService(file, Logger.getAnonymousLogger());
        LifetimeXpStore xp = new LifetimeXpStore(dir.resolve("xp.yml"), Logger.getGlobal());
        UUID id = UUID.randomUUID();
        xp.add(id, 100_000);
        SkillPointService sp = new SkillPointService(xp);

        String result = tree.tryUnlock(id, "ATK01", sp);
        assertFalse(result.startsWith("OK"), result);
        assertFalse(
                tree.unlocked(id).contains("ATK01"),
                "in-memory unlock must be rolled back when save fails");
    }

    @Test
    void failedLoadSuppressesSaveAndUnlock(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("attack-tree.yml");
        String corrupt = "players: [not-a-map]\n";
        Files.writeString(file, corrupt);
        AttackTreeService tree = newTree(dir);
        tree.load();
        assertFalse(tree.isLoadedSuccessfully());

        String refusal = tree.tryUnlock(UUID.randomUUID(), "ATK01", null);
        assertFalse(refusal.startsWith("OK"), refusal);
        tree.save();
        assertEquals(corrupt, Files.readString(file));
        assertFalse(Files.exists(dir.resolve("attack-tree.yml.tmp")));
    }

    @Test
    void validFileLoadsAndBridgeIsReady(@TempDir Path dir) throws Exception {
        UUID id = UUID.randomUUID();
        Files.writeString(
                dir.resolve("attack-tree.yml"),
                "players:\n  " + id + ":\n    - ATK01\n    - ATK06\n");
        AttackTreeService tree = newTree(dir);
        tree.load();
        assertTrue(tree.isLoadedSuccessfully());
        assertTrue(tree.unlocked(id).contains("ATK06"));
        assertTrue(tree.hasDirectionalReach(id));

        RpgQolQueryBridge bridge = new RpgQolQueryBridge(tree, null);
        assertEquals("FuguRpg", bridge.pluginName());
        assertTrue(bridge.isReady());
        assertEquals(
                ActionGuardDecision.DENIED,
                bridge.evaluateAction(id, ActionKind.ATTACK_THROUGH, UUID.randomUUID()));
        assertEquals(
                ActionGuardDecision.ALLOWED,
                bridge.evaluateAction(UUID.randomUUID(), ActionKind.GENERIC_QOL, UUID.randomUUID()));
        assertEquals(
                OwnershipKind.UNKNOWN,
                bridge.queryBlock(UUID.randomUUID(), 0, 64, 0).kind());
        assertEquals(
                RetaliationExposure.NONE,
                bridge.inspectDamageRetaliation(id));
        assertEquals(
                RespawnRightDecision.UNKNOWN,
                bridge.evaluateRespawnRight(id, null),
                "null context is fail-closed");
        assertEquals(
                RespawnRightDecision.UNKNOWN,
                bridge.evaluateRespawnRight(
                        id,
                        new RespawnContext(
                                UUID.randomUUID(), 0, 64, 0, UUID.randomUUID(), false, false)),
                "unresolved death world is fail-closed");
        assertEquals(
                RespawnRightDecision.NOT_OVERRIDDEN,
                bridge.evaluateRespawnRight(
                        id, new RespawnContext(null, 0, 64, 0, null, false, false)));
    }
}
