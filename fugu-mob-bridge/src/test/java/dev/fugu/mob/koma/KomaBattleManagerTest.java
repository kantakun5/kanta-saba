package dev.fugu.mob.koma;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.mob.LootCommand;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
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
        assertEquals(2, manager.activeBattleSummaries().size());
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

    @Test
    void companionActionsSelectCancelClassicAndCloseUpdateSessionAndPushSnapshots(
            @TempDir Path dir) throws Exception {
        Logger logger = Logger.getLogger("test");
        KomaPendingStore store = new KomaPendingStore(dir.toFile(), logger);
        KomaRewardDeliverer deliverer = new KomaRewardDeliverer(store, logger);

        UUID p1 = UUID.randomUUID();
        Player playerProxy = mockOnlineCompanionPlayer(p1, "CompanionAlice", true);
        List<KomaWireCodec.KomaSnapshot> sentSnapshots = new ArrayList<>();
        KomaCompanionBridge bridge =
                new KomaCompanionBridge(null) {
                    @Override
                    public void sendSnapshot(Player player, byte[] payload) {
                        sentSnapshots.add(KomaWireCodec.decodeSnapshotS2C(payload));
                    }

                    @Override
                    Player resolvePlayer(UUID playerId) {
                        return p1.equals(playerId) ? playerProxy : null;
                    }
                };

        KomaBattleManager manager = new KomaBattleManager(null, store, deliverer, bridge);
        bridge.setActionHandler(manager::handleCompanionAction);

        KomaParticipant participant = new KomaParticipant(p1, "CompanionAlice", 1.0, null);
        KomaEntry e1 =
                new KomaEntry(
                        "e1", KomaTier.GRAND, "§6Prize 1", null, null, 100, 1, null, 0, 0, false, null);
        KomaEntry e2 =
                new KomaEntry(
                        "e2", KomaTier.SMALL, "Prize 2", null, null, 50, 0, null, 0, 0, false, null);

        manager.startBattle(
                new KomaBattleRequest(
                        "enc-comp",
                        "§eCompanion Battle",
                        KomaSourceKind.HUNT_BOSS,
                        List.of(participant),
                        List.of(e1, e2),
                        0,
                        20,
                        10,
                        50,
                        1,
                        false));

        assertTrue(manager.openForPlayer(playerProxy));
        assertTrue(manager.isCompanionViewerForTest(p1, "enc-comp"));
        assertEquals(1, sentSnapshots.size());
        assertTrue(sentSnapshots.get(0).open());
        assertEquals("", sentSnapshots.get(0).viewerChoiceEntryId());

        // C2S SELECT via onPluginMessageReceived
        bridge.onPluginMessageReceived(
                KomaWireCodec.C2S_CHANNEL,
                playerProxy,
                KomaWireCodec.encodeActionC2S(
                        new KomaWireCodec.Action("enc-comp", "SELECT", "e1")));
        assertEquals("e1", manager.choiceForTest(p1, "enc-comp"));
        assertEquals(2, sentSnapshots.size());
        assertEquals("e1", sentSnapshots.get(1).viewerChoiceEntryId());
        assertEquals(3, sentSnapshots.get(1).remainingSeconds()); // all participants selected

        // Rate limit (<40ms) drops immediate spam
        bridge.onPluginMessageReceived(
                KomaWireCodec.C2S_CHANNEL,
                playerProxy,
                KomaWireCodec.encodeActionC2S(
                        new KomaWireCodec.Action("enc-comp", "CANCEL", "")));
        assertEquals("e1", manager.choiceForTest(p1, "enc-comp"));

        // After cooldown, CANCEL clears selection and broadcasts
        Thread.sleep(50L);
        bridge.onPluginMessageReceived(
                KomaWireCodec.C2S_CHANNEL,
                playerProxy,
                KomaWireCodec.encodeActionC2S(
                        new KomaWireCodec.Action("enc-comp", "CANCEL", "")));
        assertEquals(null, manager.choiceForTest(p1, "enc-comp"));
        assertEquals(3, sentSnapshots.size());
        assertEquals("", sentSnapshots.get(2).viewerChoiceEntryId());

        // C2S CLOSE removes from companionViewers without cancelling battle
        Thread.sleep(50L);
        bridge.onPluginMessageReceived(
                KomaWireCodec.C2S_CHANNEL,
                playerProxy,
                KomaWireCodec.encodeActionC2S(
                        new KomaWireCodec.Action("enc-comp", "CLOSE", "")));
        assertFalse(manager.isCompanionViewerForTest(p1, "enc-comp"));
        assertTrue(manager.hasActiveSession(p1));

        // Reopen, then CLASSIC switches out of Companion UI (sends open=false)
        assertTrue(manager.openForPlayer(playerProxy));
        assertTrue(manager.isCompanionViewerForTest(p1, "enc-comp"));
        Thread.sleep(50L);
        bridge.onPluginMessageReceived(
                KomaWireCodec.C2S_CHANNEL,
                playerProxy,
                KomaWireCodec.encodeActionC2S(
                        new KomaWireCodec.Action("enc-comp", "CLASSIC", "")));
        assertFalse(manager.isCompanionViewerForTest(p1, "enc-comp"));
        assertFalse(sentSnapshots.get(sentSnapshots.size() - 1).open());

        // Subsequent openForPlayer honors classic preference and does not reopen Companion
        int beforeReopen = sentSnapshots.size();
        manager.openForPlayer(playerProxy);
        assertFalse(manager.isCompanionViewerForTest(p1, "enc-comp"));
        assertEquals(beforeReopen, sentSnapshots.size());

        // Shutdown cleanly settles
        manager.shutdown();
        assertEquals(0, manager.activeSessionCount());
    }

    @Test
    void lootClassicCommandInvokesOpenClassicForPlayerAndTabCompletes(@TempDir Path dir) {
        Logger logger = Logger.getLogger("test");
        KomaPendingStore store = new KomaPendingStore(dir.toFile(), logger);
        KomaRewardDeliverer deliverer = new KomaRewardDeliverer(store, logger);

        AtomicBoolean classicCalled = new AtomicBoolean(false);
        AtomicBoolean defaultCalled = new AtomicBoolean(false);
        KomaBattleService stubService =
                new KomaBattleService() {
                    @Override
                    public String startBattle(KomaBattleRequest request) {
                        return null;
                    }

                    @Override
                    public boolean openForPlayer(Player player) {
                        defaultCalled.set(true);
                        return false;
                    }

                    @Override
                    public boolean openClassicForPlayer(Player player) {
                        classicCalled.set(true);
                        return true;
                    }

                    @Override
                    public boolean hasActiveSession(UUID playerId) {
                        return true;
                    }

                    @Override
                    public String statusSummary(UUID playerId) {
                        return "status";
                    }

                    @Override
                    public int activeSessionCount() {
                        return 1;
                    }
                };
        LootCommand cmd = new LootCommand(null, stubService, store, deliverer, null);
        Player player = mockOnlineCompanionPlayer(UUID.randomUUID(), "ClassicUser", true);
        Command dummyCmd =
                new Command("loot") {
                    @Override
                    public boolean execute(
                            CommandSender sender, String commandLabel, String[] args) {
                        return true;
                    }
                };

        assertTrue(cmd.onCommand(player, dummyCmd, "loot", new String[] {"classic"}));
        assertTrue(classicCalled.get());
        assertFalse(defaultCalled.get());

        List<String> tab = cmd.onTabComplete(player, dummyCmd, "loot", new String[] {"c"});
        assertTrue(tab.contains("classic"));
        assertTrue(tab.contains("claim"));
    }

    private static Player mockOnlineCompanionPlayer(UUID id, String name, boolean hasCompanion) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            return switch (method.getName()) {
                                case "getUniqueId" -> id;
                                case "getName" -> name;
                                case "isOnline" -> true;
                                case "getListeningPluginChannels" ->
                                        hasCompanion ? Set.of(KomaWireCodec.S2C_CHANNEL) : Set.of();
                                case "hasPermission" -> false;
                                default -> {
                                    Class<?> ret = method.getReturnType();
                                    if (ret == boolean.class) yield false;
                                    if (ret == int.class) yield 0;
                                    if (ret == long.class) yield 0L;
                                    if (ret == float.class) yield 0f;
                                    if (ret == double.class) yield 0d;
                                    yield null;
                                }
                            };
                        });
    }
}
