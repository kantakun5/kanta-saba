package dev.fugu.mob.koma;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Stateful runtime controller for a single Koma Battle encounter. */
final class KomaBattleSession {
    private static final int TOTAL_BATTLE_FRAMES = 14;
    private static final long BATTLE_ANIM_TICK_INTERVAL = 6L;
    private static final int TOTAL_BATTLE_DURATION_MS =
            (int) (TOTAL_BATTLE_FRAMES * BATTLE_ANIM_TICK_INTERVAL * 50L);
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    private record ContestedBattle(
            KomaEntry entry, List<KomaParticipant> contenders, List<UUID> eliminationOrder) {}

    private final JavaPlugin plugin;
    private final KomaBattleRequest request;
    private final KomaRewardDeliverer deliverer;
    private final KomaPendingStore pendingStore;
    private final KomaCompanionBridge companionBridge;
    private final Predicate<UUID> canSendDelayedClose;
    private final Runnable onFinishCallback;

    private final Map<UUID, KomaParticipant> participantsById = new LinkedHashMap<>();
    private final Map<UUID, Integer> participantColorIndex = new LinkedHashMap<>();
    private final Map<String, KomaEntry> entriesById = new LinkedHashMap<>();
    private final Map<String, KomaParticipant> confirmedByEntryId = new LinkedHashMap<>();
    private final Map<UUID, String> confirmedEntryByPlayerId = new LinkedHashMap<>();
    private final Map<UUID, String> choicesByPlayerId = new LinkedHashMap<>();
    private final Set<UUID> lostAnyBattle = new HashSet<>();
    private final Map<UUID, Inventory> viewerInventories = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> viewerPages = new ConcurrentHashMap<>();
    private final Set<UUID> companionViewers = ConcurrentHashMap.newKeySet();
    private final Set<UUID> classicPreferredViewers = ConcurrentHashMap.newKeySet();
    private final Deque<ContestedBattle> pendingBattles = new ArrayDeque<>();

    private final long startedAtMs;
    private volatile KomaGuiHolder.ScreenMode mode = KomaGuiHolder.ScreenMode.SELECTING;
    private int totalPhaseSeconds;
    private volatile int remainingSeconds;
    private ContestedBattle currentBattle;
    private volatile int battleFrame;
    private int battleIndex;
    private int totalBattlesInRound;
    private long battleStartedMs;
    private long battleSeed;
    private volatile boolean finished;

    private BukkitTask secondTimerTask;
    private BukkitTask animTask;
    private BukkitTask autoOpenTask;
    private BukkitTask closeTask;
    private BukkitTask companionCloseTask;

    KomaBattleSession(
            JavaPlugin plugin,
            KomaBattleRequest request,
            KomaRewardDeliverer deliverer,
            KomaPendingStore pendingStore,
            Runnable onFinishCallback) {
        this(
                plugin,
                request,
                deliverer,
                pendingStore,
                null,
                pid -> true,
                onFinishCallback);
    }

    KomaBattleSession(
            JavaPlugin plugin,
            KomaBattleRequest request,
            KomaRewardDeliverer deliverer,
            KomaPendingStore pendingStore,
            KomaCompanionBridge companionBridge,
            Predicate<UUID> canSendDelayedClose,
            Runnable onFinishCallback) {
        this.plugin = plugin;
        this.request = request;
        this.deliverer = deliverer;
        this.pendingStore = pendingStore;
        this.companionBridge = companionBridge;
        this.canSendDelayedClose =
                canSendDelayedClose == null ? pid -> true : canSendDelayedClose;
        this.onFinishCallback = onFinishCallback;
        int colorIdx = 0;
        for (KomaParticipant p : request.participants()) {
            participantsById.put(p.playerId(), p);
            participantColorIndex.put(p.playerId(), colorIdx++);
        }
        for (KomaEntry e : request.entries()) {
            entriesById.put(e.id(), e);
        }
        this.startedAtMs = Math.max(0L, System.currentTimeMillis());
        this.totalPhaseSeconds = request.selectSeconds();
        this.remainingSeconds = request.selectSeconds();
    }

    void start() {
        if (Bukkit.getServer() == null || plugin == null) {
            return;
        }
        announceStart();
        secondTimerTask =
                Bukkit.getScheduler().runTaskTimer(plugin, this::tickOneSecond, 20L, 20L);
        if (request.autoOpenDelayTicks() > 0) {
            autoOpenTask =
                    Bukkit.getScheduler()
                            .runTaskLater(
                                    plugin,
                                    () -> {
                                        if (!finished) {
                                            for (UUID pid : participantsById.keySet()) {
                                                Player p = Bukkit.getPlayer(pid);
                                                if (p != null && p.isOnline()) {
                                                    openForPlayer(p);
                                                }
                                            }
                                        }
                                    },
                                    request.autoOpenDelayTicks());
        }
    }

    KomaBattleRequest request() {
        return request;
    }

    KomaGuiHolder.ScreenMode mode() {
        return mode;
    }

    boolean isFinished() {
        return finished;
    }

    KomaBattleService.ActiveBattleSummary toSummary() {
        long nowMs = Math.max(startedAtMs, System.currentTimeMillis());
        KomaGuiHolder.ScreenMode snapshotMode = mode;
        long remainingMs =
                switch (snapshotMode) {
                    case SELECTING, RESELECTING -> Math.max(0, remainingSeconds) * 1000L;
                    case ANIMATING_BATTLE ->
                            Math.max(
                                    0L,
                                    (long) (TOTAL_BATTLE_FRAMES - Math.min(battleFrame, TOTAL_BATTLE_FRAMES))
                                            * BATTLE_ANIM_TICK_INTERVAL
                                            * 50L);
                    case RESULT -> 0L;
                };
        long expiresAtMs = Math.max(startedAtMs, nowMs + remainingMs);
        return new KomaBattleService.ActiveBattleSummary(
                request.encounterId(),
                KomaWireCodec.stripSectionColors(request.title()),
                startedAtMs,
                expiresAtMs,
                List.copyOf(participantsById.keySet()));
    }

    boolean hasParticipant(UUID playerId) {
        return !finished && playerId != null && participantsById.containsKey(playerId);
    }

    boolean isConfirmedPlayer(UUID playerId) {
        return confirmedEntryByPlayerId.containsKey(playerId);
    }

    String choiceOf(UUID playerId) {
        return choicesByPlayerId.get(playerId);
    }

    KomaEntry findEntry(String entryId) {
        return entriesById.get(entryId);
    }

    KomaParticipant confirmedWinner(String entryId) {
        return confirmedByEntryId.get(entryId);
    }

    Set<String> confirmedEntryIds() {
        return confirmedByEntryId.keySet();
    }

    List<KomaParticipant> contendersFor(String entryId) {
        List<KomaParticipant> out = new ArrayList<>();
        for (Map.Entry<UUID, String> e : choicesByPlayerId.entrySet()) {
            if (entryId.equals(e.getValue())) {
                KomaParticipant p = participantsById.get(e.getKey());
                if (p != null) {
                    out.add(p);
                }
            }
        }
        return out;
    }

    String statusSummary(UUID playerId) {
        if (finished) {
            return "§7直近のコマバトルは終了しました。";
        }
        String phase =
                switch (mode) {
                    case SELECTING -> "お宝選択中 (残り " + remainingSeconds + "秒)";
                    case RESELECTING -> "再選択中 (残り " + remainingSeconds + "秒)";
                    case ANIMATING_BATTLE -> "コマバトル決戦中！";
                    case RESULT -> "結果集計中";
                };
        String own =
                isConfirmedPlayer(playerId)
                        ? "確定済み"
                        : choicesByPlayerId.containsKey(playerId) ? "選択済み" : "未選択";
        return "§e[コマバトル] §f" + request.title() + " §7| §b" + phase + " §7| あなた: §f" + own;
    }

    boolean openForPlayer(Player player) {
        return openForPlayer(player, false);
    }

    boolean openForPlayer(Player player, boolean forceClassic) {
        if (finished || player == null || !player.isOnline()) {
            return false;
        }
        UUID pid = player.getUniqueId();
        if (!participantsById.containsKey(pid)) {
            return false;
        }
        if (forceClassic) {
            classicPreferredViewers.add(pid);
            if (companionViewers.remove(pid) && companionBridge != null) {
                sendSnapshotTo(player, buildSnapshot(pid, false));
            }
            return openClassicInventory(player, pid);
        }
        if (!classicPreferredViewers.contains(pid)
                && companionBridge != null
                && companionBridge.hasCompanion(player)) {
            companionViewers.add(pid);
            closeViewerChestIfOpen(player);
            sendSnapshotTo(player, buildSnapshot(pid, true));
            return true;
        }
        return openClassicInventory(player, pid);
    }

    boolean isCompanionViewer(UUID playerId) {
        return !finished && playerId != null && companionViewers.contains(playerId);
    }

    private boolean openClassicInventory(Player player, UUID pid) {
        if (Bukkit.getServer() == null) {
            return false;
        }
        Inventory inv =
                viewerInventories.computeIfAbsent(
                        pid,
                        id ->
                                KomaBattleGui.createInventory(
                                        request.encounterId(), id, request.title(), mode));
        renderInto(inv, pid);
        player.openInventory(inv);
        return true;
    }

    private void closeViewerChestIfOpen(Player player) {
        InventoryView view = player.getOpenInventory();
        if (view != null
                && view.getTopInventory() != null
                && view.getTopInventory().getHolder() instanceof KomaGuiHolder h
                && request.encounterId().equals(h.encounterId())) {
            player.closeInventory();
        }
    }

    void selectForTest(UUID playerId, String entryId) {
        if (participantsById.containsKey(playerId)
                && entriesById.containsKey(entryId)
                && !confirmedByEntryId.containsKey(entryId)) {
            recordChoice(playerId, entryId);
        }
    }

    String choiceForTest(UUID playerId) {
        return choicesByPlayerId.get(playerId);
    }

    void handleClick(Player player, int rawSlot) {
        if (finished || player == null || rawSlot < 0 || rawSlot >= 54) {
            return;
        }
        UUID pid = player.getUniqueId();
        int totalPages = KomaBattleGui.totalPages(request.entries().size());
        int closeSlot =
                (totalPages > 1 && mode != KomaGuiHolder.ScreenMode.ANIMATING_BATTLE)
                        ? KomaBattleGui.SLOT_CLOSE_PAGED
                        : KomaBattleGui.SLOT_CLOSE_SINGLE;
        if (rawSlot == closeSlot) {
            player.closeInventory();
            return;
        }
        if (totalPages > 1
                && (mode == KomaGuiHolder.ScreenMode.SELECTING
                        || mode == KomaGuiHolder.ScreenMode.RESELECTING)) {
            int currentPage =
                    KomaBattleGui.clampPage(
                            viewerPages.getOrDefault(pid, 0), request.entries().size());
            if (rawSlot == KomaBattleGui.SLOT_PREV_PAGE) {
                if (currentPage > 0) {
                    viewerPages.put(pid, currentPage - 1);
                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.0f);
                    renderViewer(pid);
                }
                return;
            }
            if (rawSlot == KomaBattleGui.SLOT_NEXT_PAGE) {
                if (currentPage < totalPages - 1) {
                    viewerPages.put(pid, currentPage + 1);
                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.1f);
                    renderViewer(pid);
                }
                return;
            }
        }

        if (mode != KomaGuiHolder.ScreenMode.SELECTING
                && mode != KomaGuiHolder.ScreenMode.RESELECTING) {
            return;
        }
        if (!participantsById.containsKey(pid) || isConfirmedPlayer(pid)) {
            return;
        }
        if (rawSlot == KomaBattleGui.SLOT_CANCEL) {
            if (choicesByPlayerId.remove(pid) != null) {
                playClickSound(player, 0.6f, 0.8f);
                renderAllOpenViewers();
                pushCompanionSnapshots();
            }
            return;
        }
        List<KomaEntry> ordered =
                KomaBattleGui.orderedEntriesForDisplay(
                        request.entries(), confirmedByEntryId.keySet());
        int page =
                KomaBattleGui.clampPage(
                        viewerPages.getOrDefault(pid, 0), ordered.size());
        List<KomaEntry> slice = KomaBattleGui.pageSlice(ordered, page);
        Map<Integer, String> slotToEntry = KomaBattleGui.selectionSlotMap(slice);
        String entryId = slotToEntry.get(rawSlot);
        if (entryId == null || confirmedByEntryId.containsKey(entryId)) {
            return;
        }
        if (recordChoice(pid, entryId)) {
            playClickSound(player, 0.7f, 1.2f);
            maybeShortenCountdown();
            renderAllOpenViewers();
            pushCompanionSnapshots();
        }
    }

    void handleCompanionAction(Player player, KomaWireCodec.Action action) {
        if (finished || player == null || action == null) {
            return;
        }
        UUID pid = player.getUniqueId();
        if (!participantsById.containsKey(pid)) {
            return;
        }
        String verb = action.verb().trim().toUpperCase(Locale.ROOT);
        switch (verb) {
            case "SELECT" -> {
                if (mode != KomaGuiHolder.ScreenMode.SELECTING
                        && mode != KomaGuiHolder.ScreenMode.RESELECTING) {
                    return;
                }
                if (isConfirmedPlayer(pid)) {
                    return;
                }
                String entryId = action.entryId();
                if (entryId == null
                        || !entriesById.containsKey(entryId)
                        || confirmedByEntryId.containsKey(entryId)) {
                    return;
                }
                if (recordChoice(pid, entryId)) {
                    playClickSound(player, 0.7f, 1.2f);
                    maybeShortenCountdown();
                    renderAllOpenViewers();
                    pushCompanionSnapshots();
                }
            }
            case "CANCEL" -> {
                if (mode != KomaGuiHolder.ScreenMode.SELECTING
                        && mode != KomaGuiHolder.ScreenMode.RESELECTING) {
                    return;
                }
                if (isConfirmedPlayer(pid)) {
                    return;
                }
                if (choicesByPlayerId.remove(pid) != null) {
                    playClickSound(player, 0.6f, 0.8f);
                    renderAllOpenViewers();
                    pushCompanionSnapshots();
                }
            }
            case "CLASSIC" -> openForPlayer(player, true);
            case "CLOSE" -> companionViewers.remove(pid);
            default -> {}
        }
    }

    private boolean recordChoice(UUID pid, String entryId) {
        String prev = choicesByPlayerId.put(pid, entryId);
        boolean changed = !entryId.equals(prev);
        if (request.sourceKind() == KomaSourceKind.DEMO
                && participantsById.containsKey(KomaBattleRules.DEMO_RIVAL_UUID)
                && !KomaBattleRules.DEMO_RIVAL_UUID.equals(pid)
                && !isConfirmedPlayer(KomaBattleRules.DEMO_RIVAL_UUID)) {
            String rivalPrev = choicesByPlayerId.get(KomaBattleRules.DEMO_RIVAL_UUID);
            if (!entryId.equals(rivalPrev)) {
                choicesByPlayerId.put(KomaBattleRules.DEMO_RIVAL_UUID, entryId);
                changed = true;
            }
        }
        return changed;
    }

    private void maybeShortenCountdown() {
        if (remainingSeconds <= 3) {
            return;
        }
        for (UUID pid : participantsById.keySet()) {
            if (!isConfirmedPlayer(pid) && !choicesByPlayerId.containsKey(pid)) {
                return;
            }
        }
        remainingSeconds = 3;
        broadcast("§a全員の希望が揃ったため、残り時間を §e3秒 §aに短縮しました！");
    }

    private void tickOneSecond() {
        if (finished) {
            return;
        }
        if (mode != KomaGuiHolder.ScreenMode.SELECTING
                && mode != KomaGuiHolder.ScreenMode.RESELECTING) {
            return;
        }
        remainingSeconds--;
        if (remainingSeconds > 0) {
            renderAllOpenViewers();
            pushCompanionSnapshots();
            return;
        }
        resolveSelectionPhase();
    }

    private void resolveSelectionPhase() {
        List<UUID> unconfirmed = unconfirmedPlayerIds();
        if (unconfirmed.isEmpty()) {
            finishSession();
            return;
        }
        Map<UUID, String> assigned =
                KomaBattleRules.assignUnselected(
                        unconfirmed,
                        choicesByPlayerId,
                        confirmedByEntryId.keySet(),
                        request.entries());
        choicesByPlayerId.clear();
        choicesByPlayerId.putAll(assigned);

        Map<String, List<UUID>> grouped = new LinkedHashMap<>();
        for (KomaEntry entry : request.entries()) {
            if (confirmedByEntryId.containsKey(entry.id())) {
                continue;
            }
            List<UUID> contenders = new ArrayList<>();
            for (UUID pid : unconfirmed) {
                if (entry.id().equals(choicesByPlayerId.get(pid))) {
                    contenders.add(pid);
                }
            }
            if (!contenders.isEmpty()) {
                grouped.put(entry.id(), contenders);
            }
        }

        for (Map.Entry<String, List<UUID>> group : grouped.entrySet()) {
            KomaEntry entry = entriesById.get(group.getKey());
            List<UUID> contenders = group.getValue();
            if (entry == null) {
                continue;
            }
            if (contenders.size() == 1) {
                confirmWinner(entry, participantsById.get(contenders.get(0)), null);
            } else {
                List<KomaParticipant> pList = new ArrayList<>(contenders.size());
                for (UUID pid : contenders) {
                    pList.add(participantsById.get(pid));
                }
                List<UUID> order =
                        KomaBattleRules.rollEliminationOrder(pList, ThreadLocalRandom.current());
                pendingBattles.add(new ContestedBattle(entry, pList, order));
            }
        }

        totalBattlesInRound = pendingBattles.size();
        battleIndex = 0;
        if (!pendingBattles.isEmpty()) {
            startNextBattle();
        } else {
            afterBattlesResolved();
        }
    }

    private void startNextBattle() {
        currentBattle = pendingBattles.poll();
        if (currentBattle == null) {
            afterBattlesResolved();
            return;
        }
        mode = KomaGuiHolder.ScreenMode.ANIMATING_BATTLE;
        battleFrame = 0;
        battleIndex++;
        battleStartedMs = System.currentTimeMillis();
        battleSeed =
                KomaWireCodec.computeBattleSeed(
                        request.encounterId(), currentBattle.entry().id(), battleIndex);
        broadcast(
                "§6§l⚔ コマバトル開戦！ §rお宝: "
                        + currentBattle.entry().displayName()
                        + " §7("
                        + currentBattle.contenders().size()
                        + "人)");
        renderAllOpenViewers();
        pushCompanionSnapshots();
        cancelAnimTask();
        animTask =
                Bukkit.getScheduler()
                        .runTaskTimer(
                                plugin,
                                this::tickAnimationFrame,
                                BATTLE_ANIM_TICK_INTERVAL,
                                BATTLE_ANIM_TICK_INTERVAL);
    }

    private void tickAnimationFrame() {
        if (finished || currentBattle == null) {
            cancelAnimTask();
            return;
        }
        renderAllOpenViewers();
        playAnimationFrameSound(battleFrame);
        battleFrame++;
        if (battleFrame >= TOTAL_BATTLE_FRAMES) {
            cancelAnimTask();
            List<UUID> order = currentBattle.eliminationOrder();
            UUID winnerId = order.get(order.size() - 1);
            KomaParticipant winner = participantsById.get(winnerId);
            confirmWinner(currentBattle.entry(), winner, null);
            for (int i = 0; i < order.size() - 1; i++) {
                lostAnyBattle.add(order.get(i));
            }
            broadcast(
                    "§e§l★ コマ決着！ §f"
                            + (winner == null ? "勝者" : winner.playerName())
                            + " §7が §r"
                            + currentBattle.entry().displayName()
                            + " §7を獲得！");
            currentBattle = null;
            if (!pendingBattles.isEmpty()) {
                startNextBattle();
            } else {
                afterBattlesResolved();
            }
        }
    }

    private void afterBattlesResolved() {
        List<UUID> remainingPlayers = unconfirmedPlayerIds();
        List<KomaEntry> remainingEntries = unconfirmedEntries();
        if (remainingPlayers.isEmpty() || remainingEntries.isEmpty()) {
            finishSession();
            return;
        }
        if (request.soloDraft() || remainingPlayers.size() == 1) {
            if (!request.soloDraft()) {
                confirmWinner(
                        remainingEntries.get(0),
                        participantsById.get(remainingPlayers.get(0)),
                        null);
            }
            finishSession();
            return;
        }
        choicesByPlayerId.clear();
        viewerPages.clear();
        mode = KomaGuiHolder.ScreenMode.RESELECTING;
        totalPhaseSeconds = request.reselectSeconds();
        remainingSeconds = request.reselectSeconds();
        if (Bukkit.getServer() != null) {
            for (UUID pid : remainingPlayers) {
                Player p = Bukkit.getPlayer(pid);
                if (p != null && p.isOnline()) {
                    p.sendMessage(
                            "§e残ったお宝から再選択してください！（残り "
                                    + remainingSeconds
                                    + "秒・/loot で開く）");
                }
            }
        }
        renderAllOpenViewers();
        pushCompanionSnapshots();
    }

    private void finishSession() {
        if (finished) {
            return;
        }
        finished = true;
        mode = KomaGuiHolder.ScreenMode.RESULT;
        cancelTasksExceptClose();
        for (UUID loserId : lostAnyBattle) {
            KomaParticipant loser = participantsById.get(loserId);
            deliverer.deliverConsolation(
                    request.encounterId(),
                    loser,
                    request.consolationCoins(),
                    request.consolationProofs(),
                    null);
        }
        pendingStore.markEncounterSettled(request.encounterId());
        pendingStore.flushNow();
        broadcast("§a§l✔ コマバトル完了！ §7未受取アイテムがあれば §f/loot claim §7で受け取れます。");
        pushCompanionSnapshots();
        if (plugin != null && plugin.isEnabled() && Bukkit.getServer() != null) {
            closeTask =
                    Bukkit.getScheduler()
                            .runTaskLater(plugin, this::closeViewerInventories, 30L);
            companionCloseTask =
                    Bukkit.getScheduler()
                            .runTaskLater(plugin, this::closeCompanionViewersDelayed, 60L);
        } else {
            closeViewerInventories();
            closeCompanionViewersImmediate();
        }
        onFinishCallback.run();
    }

    void forceSettleOnShutdown() {
        if (finished) {
            return;
        }
        cancelTasksExceptClose();
        List<KomaRewardDeliverer.PendingCoinCall> shutdownCoins = new ArrayList<>();

        if (currentBattle != null) {
            List<UUID> order = currentBattle.eliminationOrder();
            UUID winnerId = order.get(order.size() - 1);
            confirmWinner(currentBattle.entry(), participantsById.get(winnerId), shutdownCoins);
            for (int i = 0; i < order.size() - 1; i++) {
                lostAnyBattle.add(order.get(i));
            }
            currentBattle = null;
        }
        while (!pendingBattles.isEmpty()) {
            ContestedBattle b = pendingBattles.poll();
            List<UUID> order = b.eliminationOrder();
            UUID winnerId = order.get(order.size() - 1);
            confirmWinner(b.entry(), participantsById.get(winnerId), shutdownCoins);
            for (int i = 0; i < order.size() - 1; i++) {
                lostAnyBattle.add(order.get(i));
            }
        }
        List<UUID> remaining = unconfirmedPlayerIds();
        if (!remaining.isEmpty() && !request.soloDraft()) {
            Map<UUID, String> assigned =
                    KomaBattleRules.assignUnselected(
                            remaining,
                            choicesByPlayerId,
                            confirmedByEntryId.keySet(),
                            request.entries());
            for (KomaEntry entry : unconfirmedEntries()) {
                List<UUID> pickers = new ArrayList<>();
                for (UUID pid : remaining) {
                    if (entry.id().equals(assigned.get(pid))) {
                        pickers.add(pid);
                    }
                }
                if (pickers.isEmpty()) {
                    continue;
                }
                if (pickers.size() == 1) {
                    confirmWinner(entry, participantsById.get(pickers.get(0)), shutdownCoins);
                } else {
                    List<KomaParticipant> pList = new ArrayList<>(pickers.size());
                    for (UUID pid : pickers) {
                        pList.add(participantsById.get(pid));
                    }
                    List<UUID> order =
                            KomaBattleRules.rollEliminationOrder(pList, ThreadLocalRandom.current());
                    UUID winnerId = order.get(order.size() - 1);
                    confirmWinner(entry, participantsById.get(winnerId), shutdownCoins);
                    for (int i = 0; i < order.size() - 1; i++) {
                        lostAnyBattle.add(order.get(i));
                    }
                }
            }
            List<UUID> stillLeft = unconfirmedPlayerIds();
            List<KomaEntry> freeEntries = unconfirmedEntries();
            int n = Math.min(stillLeft.size(), freeEntries.size());
            for (int i = 0; i < n; i++) {
                confirmWinner(
                        freeEntries.get(i), participantsById.get(stillLeft.get(i)), shutdownCoins);
            }
        } else if (!remaining.isEmpty() && request.soloDraft()) {
            UUID soloId = remaining.get(0);
            String chosenId = choicesByPlayerId.get(soloId);
            KomaEntry picked = chosenId == null ? null : entriesById.get(chosenId);
            if (picked == null || confirmedByEntryId.containsKey(picked.id())) {
                List<KomaEntry> free = unconfirmedEntries();
                picked = free.isEmpty() ? null : free.get(0);
            }
            if (picked != null) {
                confirmWinner(picked, participantsById.get(soloId), shutdownCoins);
            }
        }
        finished = true;
        mode = KomaGuiHolder.ScreenMode.RESULT;
        for (UUID loserId : lostAnyBattle) {
            deliverer.deliverConsolation(
                    request.encounterId(),
                    participantsById.get(loserId),
                    request.consolationCoins(),
                    request.consolationProofs(),
                    shutdownCoins);
        }
        deliverer.awaitOrPersistCoins(shutdownCoins, 2000L);
        pendingStore.markEncounterSettled(request.encounterId());
        pendingStore.flushNow();
        closeViewerInventories();
        closeCompanionViewersImmediate();
        onFinishCallback.run();
    }

    private void confirmWinner(
            KomaEntry entry,
            KomaParticipant winner,
            List<KomaRewardDeliverer.PendingCoinCall> coinCallsOut) {
        if (entry == null || winner == null) {
            return;
        }
        if (confirmedByEntryId.containsKey(entry.id())
                || confirmedEntryByPlayerId.containsKey(winner.playerId())) {
            return;
        }
        confirmedByEntryId.put(entry.id(), winner);
        confirmedEntryByPlayerId.put(winner.playerId(), entry.id());
        deliverer.deliverEntry(request.encounterId(), winner, entry, coinCallsOut);
    }

    private List<UUID> unconfirmedPlayerIds() {
        List<UUID> out = new ArrayList<>();
        for (UUID pid : participantsById.keySet()) {
            if (!confirmedEntryByPlayerId.containsKey(pid)) {
                out.add(pid);
            }
        }
        return out;
    }

    private List<KomaEntry> unconfirmedEntries() {
        List<KomaEntry> out = new ArrayList<>();
        for (KomaEntry e : request.entries()) {
            if (!confirmedByEntryId.containsKey(e.id())) {
                out.add(e);
            }
        }
        return out;
    }

    private void renderViewer(UUID viewerId) {
        if (Bukkit.getServer() == null) {
            return;
        }
        Inventory inv = viewerInventories.get(viewerId);
        if (inv == null) {
            return;
        }
        Player p = Bukkit.getPlayer(viewerId);
        if (p != null
                && p.isOnline()
                && p.getOpenInventory().getTopInventory().getHolder() instanceof KomaGuiHolder h
                && request.encounterId().equals(h.encounterId())) {
            renderInto(inv, viewerId);
        }
    }

    private void renderAllOpenViewers() {
        for (UUID viewerId : viewerInventories.keySet()) {
            renderViewer(viewerId);
        }
    }

    private void renderInto(Inventory inv, UUID viewerId) {
        if (inv.getHolder() instanceof KomaGuiHolder holder) {
            holder.setMode(mode);
        }
        if (mode == KomaGuiHolder.ScreenMode.ANIMATING_BATTLE && currentBattle != null) {
            KomaBattleGui.renderBattleFrame(
                    inv,
                    currentBattle.entry(),
                    currentBattle.contenders(),
                    currentBattle.eliminationOrder(),
                    battleFrame,
                    TOTAL_BATTLE_FRAMES);
        } else {
            int page = viewerPages.getOrDefault(viewerId, 0);
            KomaBattleGui.renderSelection(
                    inv,
                    viewerId,
                    this,
                    page,
                    Math.max(0, remainingSeconds),
                    totalPhaseSeconds);
        }
    }

    private void playAnimationFrameSound(int frame) {
        Sound sound;
        float volume;
        float pitch;
        if (frame >= TOTAL_BATTLE_FRAMES - 2) {
            sound = Sound.UI_TOAST_CHALLENGE_COMPLETE;
            volume = 0.7f;
            pitch = 1.15f;
        } else if (frame >= 5) {
            sound = Sound.BLOCK_ANVIL_LAND;
            volume = 0.35f;
            pitch = 1.3f;
        } else {
            sound = Sound.ENTITY_EXPERIENCE_ORB_PICKUP;
            volume = 0.5f;
            pitch = 0.9f + frame * 0.1f;
        }
        for (UUID pid : participantsById.keySet()) {
            Player p = Bukkit.getPlayer(pid);
            if (p != null
                    && p.isOnline()
                    && p.getOpenInventory().getTopInventory().getHolder() instanceof KomaGuiHolder h
                    && request.encounterId().equals(h.encounterId())) {
                p.playSound(p.getLocation(), sound, volume, pitch);
            }
        }
    }

    private void announceStart() {
        Component click =
                Component.text("✦ コマバトル発生！ ", NamedTextColor.GOLD, TextDecoration.BOLD)
                        .append(Component.text(request.title() + " ", NamedTextColor.YELLOW))
                        .append(
                                Component.text("[ここをクリック /loot で開く]", NamedTextColor.GREEN, TextDecoration.BOLD)
                                        .clickEvent(ClickEvent.runCommand("/loot"))
                                        .hoverEvent(
                                                HoverEvent.showText(
                                                        Component.text("/loot を実行してコマバトルに参加"))));
        for (UUID pid : participantsById.keySet()) {
            Player p = Bukkit.getPlayer(pid);
            if (p != null && p.isOnline()) {
                p.sendMessage(click);
                p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.25f);
            }
        }
    }

    private void broadcast(String legacyMessage) {
        if (Bukkit.getServer() == null) {
            return;
        }
        for (UUID pid : participantsById.keySet()) {
            Player p = Bukkit.getPlayer(pid);
            if (p != null && p.isOnline()) {
                p.sendMessage(legacyMessage);
            }
        }
    }

    private void closeViewerInventories() {
        if (Bukkit.getServer() == null) {
            viewerInventories.clear();
            return;
        }
        for (UUID pid : viewerInventories.keySet()) {
            Player p = Bukkit.getPlayer(pid);
            if (p != null
                    && p.isOnline()
                    && p.getOpenInventory().getTopInventory().getHolder() instanceof KomaGuiHolder h
                    && request.encounterId().equals(h.encounterId())) {
                p.closeInventory();
            }
        }
        viewerInventories.clear();
    }

    private void cancelAnimTask() {
        if (animTask != null) {
            animTask.cancel();
            animTask = null;
        }
    }

    private void cancelTasksExceptClose() {
        if (secondTimerTask != null) {
            secondTimerTask.cancel();
            secondTimerTask = null;
        }
        cancelAnimTask();
        if (autoOpenTask != null) {
            autoOpenTask.cancel();
            autoOpenTask = null;
        }
        if (closeTask != null) {
            closeTask.cancel();
            closeTask = null;
        }
        if (companionCloseTask != null) {
            companionCloseTask.cancel();
            companionCloseTask = null;
        }
    }

    KomaWireCodec.KomaSnapshot buildSnapshot(UUID viewerId, boolean open) {
        List<KomaWireCodec.ParticipantView> participantViews =
                new ArrayList<>(participantsById.size());
        for (KomaParticipant p : participantsById.values()) {
            UUID pid = p.playerId();
            participantViews.add(
                    new KomaWireCodec.ParticipantView(
                            pid,
                            KomaWireCodec.stripSectionColors(p.playerName()),
                            (float) p.weight(),
                            KomaWireCodec.stripSectionColors(p.mvpLabel()),
                            participantColorIndex.getOrDefault(pid, 0),
                            isConfirmedPlayer(pid),
                            choicesByPlayerId.getOrDefault(pid, "")));
        }

        List<KomaWireCodec.EntryView> entryViews = new ArrayList<>(request.entries().size());
        for (KomaEntry entry : request.entries()) {
            KomaParticipant winner = confirmedByEntryId.get(entry.id());
            entryViews.add(
                    new KomaWireCodec.EntryView(
                            entry.id(),
                            entry.tier().name(),
                            KomaWireCodec.stripSectionColors(entry.displayName()),
                            resolveIconMaterialKey(entry),
                            hasEnchantedGlint(entry),
                            entry.coins(),
                            entry.proofs(),
                            entry.gachaTicketRarity() == null ? "" : entry.gachaTicketRarity(),
                            entry.gachaTicketCount(),
                            entry.combatSkillRollTier(),
                            extractPlainLoreLines(entry),
                            winner != null,
                            winner == null ? null : winner.playerId(),
                            winner == null
                                    ? ""
                                    : KomaWireCodec.stripSectionColors(winner.playerName())));
        }

        KomaWireCodec.ActiveBattleView activeBattleView = null;
        if (mode == KomaGuiHolder.ScreenMode.ANIMATING_BATTLE && currentBattle != null) {
            List<UUID> contenders = new ArrayList<>(currentBattle.contenders().size());
            for (KomaParticipant p : currentBattle.contenders()) {
                contenders.add(p.playerId());
            }
            int elapsedMs =
                    (int)
                            Math.max(
                                    0L,
                                    Math.min(
                                            TOTAL_BATTLE_DURATION_MS,
                                            System.currentTimeMillis() - battleStartedMs));
            activeBattleView =
                    new KomaWireCodec.ActiveBattleView(
                            battleSeed,
                            currentBattle.entry().id(),
                            battleIndex,
                            totalBattlesInRound,
                            TOTAL_BATTLE_DURATION_MS,
                            elapsedMs,
                            contenders,
                            currentBattle.eliminationOrder());
        }

        KomaWireCodec.ResultView resultView = null;
        if (mode == KomaGuiHolder.ScreenMode.RESULT) {
            boolean viewerLost = viewerId != null && lostAnyBattle.contains(viewerId);
            int coinsGranted = viewerLost ? request.consolationCoins() : 0;
            int proofsGranted = viewerLost ? request.consolationProofs() : 0;
            String wonEntryId = viewerId == null ? null : confirmedEntryByPlayerId.get(viewerId);
            KomaEntry wonEntry = wonEntryId == null ? null : entriesById.get(wonEntryId);
            String headline;
            if (wonEntry != null) {
                headline =
                        "獲得確定: " + KomaWireCodec.stripSectionColors(wonEntry.displayName());
            } else if (viewerLost) {
                headline = "コマバトル決着！（慰労報酬付与）";
            } else {
                headline = "コマバトル完了！";
            }
            List<KomaWireCodec.ResultOutcomeView> outcomes = new ArrayList<>();
            for (KomaEntry entry : request.entries()) {
                KomaParticipant winner = confirmedByEntryId.get(entry.id());
                if (winner != null) {
                    outcomes.add(
                            new KomaWireCodec.ResultOutcomeView(
                                    entry.id(),
                                    KomaWireCodec.stripSectionColors(entry.displayName()),
                                    entry.tier().name(),
                                    resolveIconMaterialKey(entry),
                                    winner.playerId(),
                                    KomaWireCodec.stripSectionColors(winner.playerName())));
                }
            }
            resultView =
                    new KomaWireCodec.ResultView(
                            headline, viewerLost, coinsGranted, proofsGranted, outcomes);
        }

        return new KomaWireCodec.KomaSnapshot(
                open,
                request.encounterId(),
                KomaWireCodec.stripSectionColors(request.title()),
                request.sourceKind().name(),
                mode.name(),
                request.soloDraft(),
                Math.max(0, remainingSeconds),
                totalPhaseSeconds,
                request.consolationCoins(),
                request.consolationProofs(),
                viewerId,
                viewerId == null ? "" : choicesByPlayerId.getOrDefault(viewerId, ""),
                viewerId != null && isConfirmedPlayer(viewerId),
                participantViews,
                entryViews,
                activeBattleView,
                resultView);
    }

    private void pushCompanionSnapshots() {
        if (companionBridge == null || companionViewers.isEmpty()) {
            return;
        }
        for (UUID pid : companionViewers) {
            Player p = companionBridge.resolvePlayer(pid);
            if (p != null && p.isOnline()) {
                sendSnapshotTo(p, buildSnapshot(pid, true));
            } else {
                companionViewers.remove(pid);
            }
        }
    }

    private void sendSnapshotTo(Player player, KomaWireCodec.KomaSnapshot snapshot) {
        if (companionBridge == null || player == null || !player.isOnline()) {
            return;
        }
        byte[] payload = KomaWireCodec.encodeSnapshotS2C(snapshot);
        companionBridge.sendSnapshot(player, payload);
    }

    private void closeCompanionViewersDelayed() {
        closeCompanionViewers(true);
    }

    private void closeCompanionViewersImmediate() {
        closeCompanionViewers(false);
    }

    private void closeCompanionViewers(boolean checkNewerSession) {
        if (companionBridge == null || companionViewers.isEmpty()) {
            companionViewers.clear();
            return;
        }
        for (UUID pid : companionViewers) {
            if (checkNewerSession && canSendDelayedClose != null && !canSendDelayedClose.test(pid)) {
                continue;
            }
            Player p = companionBridge.resolvePlayer(pid);
            if (p != null && p.isOnline()) {
                sendSnapshotTo(p, buildSnapshot(pid, false));
            }
        }
        companionViewers.clear();
    }

    private static void playClickSound(Player player, float volume, float pitch) {
        if (Bukkit.getServer() == null || player == null || !player.isOnline()) {
            return;
        }
        Location loc = player.getLocation();
        if (loc != null) {
            player.playSound(loc, Sound.UI_BUTTON_CLICK, volume, pitch);
        }
    }

    private static ItemStack primaryIconStack(KomaEntry entry) {
        if (entry.displayIcon() != null && !entry.displayIcon().getType().isAir()) {
            return entry.displayIcon();
        }
        if (entry.itemReward() != null && !entry.itemReward().getType().isAir()) {
            return entry.itemReward();
        }
        return null;
    }

    private static String resolveIconMaterialKey(KomaEntry entry) {
        ItemStack icon = primaryIconStack(entry);
        if (icon == null) {
            return "minecraft:chest";
        }
        try {
            return icon.getType().getKey().toString();
        } catch (RuntimeException ex) {
            return "minecraft:chest";
        }
    }

    private static boolean hasEnchantedGlint(KomaEntry entry) {
        if (entry.tier() == KomaTier.GRAND) {
            return true;
        }
        return hasEnchants(entry.displayIcon()) || hasEnchants(entry.itemReward());
    }

    private static boolean hasEnchants(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return false;
        }
        try {
            if (!item.getEnchantments().isEmpty()) {
                return true;
            }
            if (Bukkit.getServer() != null && item.hasItemMeta()) {
                ItemMeta meta = item.getItemMeta();
                return meta != null
                        && (meta.hasEnchants() || Boolean.TRUE.equals(meta.getEnchantmentGlintOverride()));
            }
        } catch (RuntimeException ignored) {
            // unit test without Bukkit ItemFactory
        }
        return false;
    }

    private static List<String> extractPlainLoreLines(KomaEntry entry) {
        List<String> lines = new ArrayList<>();
        ItemStack icon = primaryIconStack(entry);
        if (Bukkit.getServer() != null && icon != null && icon.hasItemMeta()) {
            try {
                ItemMeta meta = icon.getItemMeta();
                if (meta != null && meta.lore() != null) {
                    for (Component comp : meta.lore()) {
                        if (lines.size() >= KomaWireCodec.MAX_LORE_LINES_EXPORT) {
                            break;
                        }
                        String plain = PLAIN.serialize(comp);
                        lines.add(KomaWireCodec.stripSectionColors(plain));
                    }
                }
            } catch (RuntimeException ignored) {
                // unit test without Bukkit ItemFactory
            }
        }
        for (String line : entry.loreLines()) {
            if (lines.size() >= KomaWireCodec.MAX_LORE_LINES_EXPORT) {
                break;
            }
            lines.add(KomaWireCodec.stripSectionColors(line));
        }
        return lines;
    }
}
