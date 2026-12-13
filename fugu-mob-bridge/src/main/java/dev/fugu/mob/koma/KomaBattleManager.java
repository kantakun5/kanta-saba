package dev.fugu.mob.koma;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Manages active Koma Battle sessions (supporting concurrent battles per player) and implements {@link KomaBattleService}. */
public final class KomaBattleManager implements KomaBattleService {
    private final JavaPlugin plugin;
    private final KomaPendingStore pendingStore;
    private final KomaRewardDeliverer deliverer;
    private final KomaCompanionBridge companionBridge;
    private final Map<String, KomaBattleSession> sessionsByEncounter = new ConcurrentHashMap<>();
    private final Map<UUID, Deque<String>> activeEncountersByPlayer = new ConcurrentHashMap<>();

    public KomaBattleManager(
            JavaPlugin plugin, KomaPendingStore pendingStore, KomaRewardDeliverer deliverer) {
        this(plugin, pendingStore, deliverer, null);
    }

    public KomaBattleManager(
            JavaPlugin plugin,
            KomaPendingStore pendingStore,
            KomaRewardDeliverer deliverer,
            KomaCompanionBridge companionBridge) {
        this.plugin = plugin;
        this.pendingStore = pendingStore;
        this.deliverer = deliverer;
        this.companionBridge = companionBridge;
    }

    @Override
    public String startBattle(KomaBattleRequest request) {
        if (request == null
                || request.participants().isEmpty()
                || request.entries().isEmpty()) {
            return null;
        }
        String encounterId = request.encounterId();
        if (sessionsByEncounter.containsKey(encounterId)
                || pendingStore.isEncounterSettled(encounterId)) {
            return encounterId;
        }
        KomaBattleSession session =
                new KomaBattleSession(
                        plugin,
                        request,
                        deliverer,
                        pendingStore,
                        companionBridge,
                        pid -> !hasOtherActiveCompanionViewer(pid, encounterId),
                        () -> cleanupSession(encounterId, request.participants()));
        sessionsByEncounter.put(encounterId, session);
        for (KomaParticipant p : request.participants()) {
            enqueuePlayerEncounter(p.playerId(), encounterId);
        }
        session.start();
        return encounterId;
    }

    @Override
    public boolean openForPlayer(Player player) {
        return openForPlayer(player, false);
    }

    @Override
    public boolean openClassicForPlayer(Player player) {
        return openForPlayer(player, true);
    }

    private boolean openForPlayer(Player player, boolean forceClassic) {
        if (player == null) {
            return false;
        }
        KomaBattleSession session = findSessionForPlayer(player.getUniqueId());
        return session != null && session.openForPlayer(player, forceClassic);
    }

    public void handleCompanionAction(Player player, KomaWireCodec.Action action) {
        if (player == null || action == null || action.encounterId() == null) {
            return;
        }
        KomaBattleSession session = sessionsByEncounter.get(action.encounterId());
        if (session == null || !session.hasParticipant(player.getUniqueId())) {
            return;
        }
        session.handleCompanionAction(player, action);
    }

    @Override
    public boolean hasActiveSession(UUID playerId) {
        return findSessionForPlayer(playerId) != null;
    }

    @Override
    public String statusSummary(UUID playerId) {
        KomaBattleSession session = findSessionForPlayer(playerId);
        if (session == null) {
            return "§7現在参加中のコマバトルはありません。";
        }
        int count = activePlayerSessionCount(playerId);
        String base = session.statusSummary(playerId);
        return count > 1 ? base + " §7(他 §f" + (count - 1) + "件 §7参加中)" : base;
    }

    @Override
    public int activeSessionCount() {
        return sessionsByEncounter.size();
    }

    @Override
    public List<ActiveBattleSummary> activeBattleSummaries() {
        if (sessionsByEncounter.isEmpty()) {
            return List.of();
        }
        List<ActiveBattleSummary> out = new ArrayList<>();
        for (KomaBattleSession session : sessionsByEncounter.values()) {
            if (session != null && !session.isFinished()) {
                out.add(session.toSummary());
            }
        }
        out.sort(
                Comparator.comparingLong(ActiveBattleSummary::startedAtMs)
                        .thenComparing(ActiveBattleSummary::encounterId));
        return List.copyOf(out);
    }

    int activePlayerSessionCount(UUID playerId) {
        if (playerId == null) {
            return 0;
        }
        Deque<String> queue = activeEncountersByPlayer.get(playerId);
        if (queue == null) {
            return 0;
        }
        synchronized (queue) {
            pruneStale(queue, playerId);
            return queue.size();
        }
    }

    void handleClick(Player player, String encounterId, int rawSlot) {
        KomaBattleSession session = sessionsByEncounter.get(encounterId);
        if (session != null) {
            session.handleClick(player, rawSlot);
        }
    }

    void selectForTest(UUID playerId, String encounterId, String entryId) {
        KomaBattleSession session = sessionsByEncounter.get(encounterId);
        if (session != null) {
            session.selectForTest(playerId, entryId);
        }
    }

    String choiceForTest(UUID playerId, String encounterId) {
        KomaBattleSession session = sessionsByEncounter.get(encounterId);
        return session == null ? null : session.choiceForTest(playerId);
    }

    boolean isCompanionViewerForTest(UUID playerId, String encounterId) {
        KomaBattleSession session = sessionsByEncounter.get(encounterId);
        return session != null && session.isCompanionViewer(playerId);
    }

    KomaWireCodec.KomaSnapshot snapshotForTest(UUID playerId, String encounterId) {
        KomaBattleSession session = sessionsByEncounter.get(encounterId);
        return session == null ? null : session.buildSnapshot(playerId, true);
    }

    private boolean hasOtherActiveCompanionViewer(UUID playerId, String excludedEncounterId) {
        if (playerId == null) {
            return false;
        }
        for (KomaBattleSession s : sessionsByEncounter.values()) {
            if (!s.request().encounterId().equals(excludedEncounterId)
                    && s.isCompanionViewer(playerId)) {
                return true;
            }
        }
        return false;
    }

    public void shutdown() {
        for (KomaBattleSession session : List.copyOf(sessionsByEncounter.values())) {
            session.forceSettleOnShutdown();
        }
        sessionsByEncounter.clear();
        activeEncountersByPlayer.clear();
        pendingStore.flushNow();
    }

    private void enqueuePlayerEncounter(UUID playerId, String encounterId) {
        Deque<String> queue =
                activeEncountersByPlayer.computeIfAbsent(playerId, k -> new ArrayDeque<>());
        synchronized (queue) {
            if (!queue.contains(encounterId)) {
                queue.addLast(encounterId);
            }
        }
    }

    private KomaBattleSession findSessionForPlayer(UUID playerId) {
        if (playerId == null) {
            return null;
        }
        Deque<String> queue = activeEncountersByPlayer.get(playerId);
        if (queue == null) {
            return null;
        }
        synchronized (queue) {
            pruneStale(queue, playerId);
            if (queue.isEmpty()) {
                activeEncountersByPlayer.remove(playerId, queue);
                return null;
            }
            String head = queue.peekFirst();
            return head == null ? null : sessionsByEncounter.get(head);
        }
    }

    private void pruneStale(Deque<String> queue, UUID playerId) {
        Iterator<String> it = queue.iterator();
        while (it.hasNext()) {
            String id = it.next();
            KomaBattleSession s = sessionsByEncounter.get(id);
            if (s == null || !s.hasParticipant(playerId)) {
                it.remove();
            }
        }
    }

    private void cleanupSession(String encounterId, List<KomaParticipant> participants) {
        sessionsByEncounter.remove(encounterId);
        for (KomaParticipant p : participants) {
            UUID pid = p.playerId();
            Deque<String> queue = activeEncountersByPlayer.get(pid);
            if (queue == null) {
                continue;
            }
            boolean hasMore;
            synchronized (queue) {
                queue.remove(encounterId);
                pruneStale(queue, pid);
                hasMore = !queue.isEmpty();
                if (!hasMore) {
                    activeEncountersByPlayer.remove(pid, queue);
                }
            }
            if (hasMore && Bukkit.getServer() != null) {
                Player online = Bukkit.getPlayer(pid);
                if (online != null && online.isOnline()) {
                    online.sendMessage("§e待機中の別コマバトルがあります → §f/loot §eで開けます");
                }
            }
        }
    }
}
