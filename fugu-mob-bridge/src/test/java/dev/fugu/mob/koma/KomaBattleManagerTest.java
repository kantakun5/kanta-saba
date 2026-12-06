package dev.fugu.mob.koma;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KomaBattleManagerTest {
    @Test
    void concurrentSessionsDoNotOverwriteExistingPlayerMappingAndShutdownSettlesAll(
            @TempDir Path dir) {
        Logger logger = Logger.getLogger("test");
        KomaPendingStore store = new KomaPendingStore(dir.toFile(), logger);
        KomaRewardDeliverer deliverer = new KomaRewardDeliverer(store, logger);
        KomaBattleManager manager = new KomaBattleManager(null, store, deliverer);

        UUID p1 = UUID.randomUUID();
        KomaParticipant participant = new KomaParticipant(p1, "Alice", 1.0, null);
        KomaEntry e1 =
                new KomaEntry(
                        "e1", KomaTier.GRAND, "SkillReward", null, null, 100, 1, null, 0, 2, true, null);
        KomaEntry e2 =
                new KomaEntry(
                        "e2", KomaTier.MEDIUM, "CoinReward", null, null, 200, 2, null, 0, 0, false, null);

        manager.startBattle(
                new KomaBattleRequest(
                        "enc-a", "Battle A", KomaSourceKind.HUNT_BOSS, List.of(participant), List.of(e1), 0, 20, 10, 50, 1, false));
        manager.startBattle(
                new KomaBattleRequest(
                        "enc-b", "Battle B", KomaSourceKind.CRAZY_PACK, List.of(participant), List.of(e2), 0, 20, 10, 50, 1, false));

        assertEquals(2, manager.activeSessionCount());
        assertEquals(2, manager.activePlayerSessionCount(p1));
        assertTrue(manager.hasActiveSession(p1));
        assertTrue(manager.statusSummary(p1).contains("他"));

        // Shutdown settles both encounters and queues offline/unavailable coins, proofs, and skill roll!
        manager.shutdown();
        assertEquals(0, manager.activeSessionCount());
        assertFalse(manager.hasActiveSession(p1));
        assertTrue(store.isEncounterSettled("enc-a"));
        assertTrue(store.isEncounterSettled("enc-b"));
        // enc-a: skill + coins + proofs (3), enc-b: coins + proofs (2) -> 5 pending rewards queued safely
        assertEquals(5, store.pendingCount(p1));
    }

    @Test
    void soloDraftShutdownPreservesSelectedChoice(@TempDir Path dir) {
        Logger logger = Logger.getLogger("test");
        KomaPendingStore store = new KomaPendingStore(dir.toFile(), logger);
        KomaRewardDeliverer deliverer = new KomaRewardDeliverer(store, logger);
        KomaBattleManager manager = new KomaBattleManager(null, store, deliverer);

        UUID p1 = UUID.randomUUID();
        KomaParticipant participant = new KomaParticipant(p1, "Alice", 1.0, null);
        KomaEntry first =
                new KomaEntry(
                        "first", KomaTier.GRAND, "First", null, null, 100, 0, null, 0, 0, false, null);
        KomaEntry chosen =
                new KomaEntry(
                        "chosen", KomaTier.MEDIUM, "Chosen", null, null, 777, 0, null, 0, 0, false, null);

        manager.startBattle(
                new KomaBattleRequest(
                        "enc-solo",
                        "Solo",
                        KomaSourceKind.CRAZY_PACK,
                        List.of(participant),
                        List.of(first, chosen),
                        0,
                        20,
                        10,
                        50,
                        1,
                        true));
        manager.selectForTest(p1, "enc-solo", "chosen");
        manager.shutdown();

        assertTrue(store.isRewardDelivered("koma:enc-solo:" + p1 + ":entry:chosen"));
        assertFalse(store.isRewardDelivered("koma:enc-solo:" + p1 + ":entry:first"));
    }

    @Test
    void demoRivalMirrorsSelectionAndNeverReceivesRewardsOrPendingEntries(@TempDir Path dir) {
        Logger logger = Logger.getLogger("test");
        KomaPendingStore store = new KomaPendingStore(dir.toFile(), logger);
        KomaRewardDeliverer deliverer = new KomaRewardDeliverer(store, logger);
        KomaBattleManager manager = new KomaBattleManager(null, store, deliverer);

        UUID player = UUID.randomUUID();
        UUID rival = KomaBattleRules.DEMO_RIVAL_UUID;
        List<KomaParticipant> participants =
                List.of(
                        new KomaParticipant(player, "fugubot1", 1.25, "MVP"),
                        new KomaParticipant(rival, "ライバルコマ", 1.0, "支援MVP"));
        KomaEntry grand =
                new KomaEntry(
                        "grand", KomaTier.GRAND, "Grand", null, null, 350, 2, null, 0, 2, true, null);
        KomaEntry small =
                new KomaEntry(
                        "small", KomaTier.SMALL, "Small", null, null, 100, 1, null, 0, 0, false, null);

        manager.startBattle(
                new KomaBattleRequest(
                        "demo:hunt:rival1",
                        "[DEMO] Rival",
                        KomaSourceKind.DEMO,
                        participants,
                        List.of(grand, small),
                        0,
                        5,
                        4,
                        50,
                        1,
                        false));

        manager.selectForTest(player, "demo:hunt:rival1", "grand");
        assertEquals("grand", manager.choiceForTest(player, "demo:hunt:rival1"));
        assertEquals("grand", manager.choiceForTest(rival, "demo:hunt:rival1"));

        manager.shutdown();
        assertEquals(0, store.pendingCount(rival));
        assertFalse(store.isRewardDelivered("koma:demo:hunt:rival1:" + rival + ":entry:grand"));
        assertFalse(store.isRewardDelivered("koma:demo:hunt:rival1:" + rival + ":entry:small"));
        assertFalse(store.isRewardDelivered("koma:demo:hunt:rival1:" + rival + ":consolation"));
        assertTrue(store.pendingCount(player) > 0);
    }
}
