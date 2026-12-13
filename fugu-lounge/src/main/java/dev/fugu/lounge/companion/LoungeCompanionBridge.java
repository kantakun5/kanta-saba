package dev.fugu.lounge.companion;

import dev.fugu.lounge.LoungeInstallationManager;
import dev.fugu.lounge.LoungeMenuGui;
import dev.fugu.lounge.LoungeParticipationRegistry;
import dev.fugu.lounge.LoungeTexts;
import dev.fugu.lounge.billiards.BilliardManager;
import dev.fugu.lounge.blackjack.BlackjackManager;
import dev.fugu.lounge.billiards.BilliardSession;
import dev.fugu.lounge.cards.CardGameManager;
import dev.fugu.lounge.cards.CardGameSession;
import dev.fugu.lounge.cards.CardGameSession.State;
import dev.fugu.lounge.cards.CardModels.BotDifficulty;
import dev.fugu.lounge.cards.CardModels.CardGameType;
import dev.fugu.lounge.cards.CardModels.PlayingCard;
import dev.fugu.lounge.cards.CardModels.SeatPlayer;
import dev.fugu.lounge.cards.CardModels.Suit;
import dev.fugu.lounge.cards.CardModels.UnoCard;
import dev.fugu.lounge.cards.CardModels.UnoColor;
import dev.fugu.lounge.cards.DaifugoEngine;
import dev.fugu.lounge.cards.DaifugoEngine.DaifugoRulesConfig;
import dev.fugu.lounge.cards.OldMaidEngine;
import dev.fugu.lounge.cards.SevensEngine;
import dev.fugu.lounge.cards.SpeedEngine;
import dev.fugu.lounge.cards.TexasHoldemEngine;
import dev.fugu.lounge.cards.TexasHoldemEngine.HoldemConfig;
import dev.fugu.lounge.cards.UnoEngine;
import dev.fugu.lounge.cards.UnoEngine.UnoRulesConfig;
import dev.fugu.lounge.companion.LoungeWireSnapshot.LauncherView;
import dev.fugu.lounge.companion.LoungeWireSnapshot.SeatView;
import dev.fugu.lounge.companion.LoungeWireSnapshot.StatRow;
import dev.fugu.lounge.companion.LoungeWireSnapshot.TableView;
import dev.fugu.lounge.core.BilliardRules;
import dev.fugu.lounge.core.DartRules;
import dev.fugu.lounge.core.FeltTheme;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.darts.DartManager;
import dev.fugu.lounge.darts.DartSession;
import dev.fugu.lounge.darts.DartboardVisuals;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.db.LoungeDatabase.StatsRecord;
import dev.fugu.lounge.economy.LoungeEconomy;
import dev.fugu.lounge.lifegame.LifeGameCompanionBridge;
import dev.fugu.lounge.lifegame.LifeGameManager;
import dev.fugu.lounge.lifegame.engine.LifeGameModels;
import dev.fugu.lounge.roulette.RouletteCompanionBridge;
import dev.fugu.lounge.roulette.RouletteManager;
import dev.fugu.lounge.roulette.RouletteManager.TableRuntime;
import dev.fugu.lounge.roulette.RouletteTableEngine.ActionResult;
import dev.fugu.lounge.roulette.RouletteTableEngine.PlayerSeat;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Server-side Companion bridge over {@code fugu:lounge_s2c} ({@code FLG1} v1) and
 * {@code fugu:lounge_c2s} ({@code FLA1} v1). Enforces strict private-hand anti-cheat isolation.
 */
public final class LoungeCompanionBridge implements PluginMessageListener, Listener {
    private static final long ACTION_COOLDOWN_MS = 35L;
    private static final double MAX_INTERACT_DISTANCE = 8.0;

    public static final class LauncherDraft {
        public String activeTab = "PLAY";
        public String selectedGame = "EIGHT_BALL";
        public int maxPlayers = 4;
        public boolean fillWithBots = false;
        public int botCount = 1;
        public String botDifficulty = "NORMAL";
        public boolean ruleToggle1 = true;
        public boolean ruleToggle2 = true;
        public boolean ruleToggle3 = false;
        public long stakeMinor = 0L;
        public long pokerSmallBlind = 10L;
        public long pokerBuyIn = 1_000L;
        public String openInstallId = "";
        public LoungeType lastFurnitureType = null;

        public void resetForFurniture(LoungeType type, String installId) {
            this.openInstallId = installId == null ? "" : installId;
            if (this.lastFurnitureType == type) {
                return;
            }
            this.lastFurnitureType = type;
            this.activeTab = "PLAY";
            this.fillWithBots = false;
            this.botCount = 1;
            this.botDifficulty = "NORMAL";
            this.stakeMinor = 0L;
            this.pokerSmallBlind = 10L;
            this.pokerBuyIn = 1_000L;
            switch (type) {
                case BILLIARDS -> {
                    this.selectedGame = "EIGHT_BALL";
                    this.maxPlayers = 2;
                    this.ruleToggle1 = false;
                    this.ruleToggle2 = false;
                    this.ruleToggle3 = false;
                }
                case DARTS -> {
                    this.selectedGame = "X01_501_DO";
                    this.maxPlayers = 2;
                    this.ruleToggle1 = true;
                    this.ruleToggle2 = false;
                    this.ruleToggle3 = false;
                }
                case CARD_TABLE -> {
                    this.selectedGame = "UNO";
                    this.maxPlayers = 4;
                    this.ruleToggle1 = true;
                    this.ruleToggle2 = true;
                    this.ruleToggle3 = false;
                }
                case POKER_TABLE -> {
                    this.selectedGame = "TEXAS_HOLDEM";
                    this.maxPlayers = 4;
                    this.ruleToggle1 = false;
                    this.ruleToggle2 = false;
                    this.ruleToggle3 = false;
                }
                case ROULETTE_TABLE -> {
                    this.selectedGame = "ROULETTE_REAL";
                    this.maxPlayers = 6;
                    this.ruleToggle1 = false;
                    this.ruleToggle2 = false;
                    this.ruleToggle3 = false;
                }
                case BLACKJACK_TABLE -> {
                    this.selectedGame = "BLACKJACK";
                    this.maxPlayers = 5;
                    this.ruleToggle1 = false;
                    this.ruleToggle2 = false;
                    this.ruleToggle3 = false;
                }
                case LIFE_GAME_TABLE -> {
                    this.selectedGame = "LIFE_GAME";
                    this.maxPlayers = 6;
                    this.ruleToggle1 = false;
                    this.ruleToggle2 = false;
                    this.ruleToggle3 = false;
                }
            }
        }
    }

    private final JavaPlugin plugin;
    private volatile LoungeConfig config;
    private final LoungeDatabase db;
    private final LoungeEconomy economy;
    private final LoungeInstallationManager installationManager;
    private final BilliardManager billiardManager;
    private final DartManager dartManager;
    private final CardGameManager cardGameManager;
    private final LoungeMenuGui menuGui;
    private volatile RouletteManager rouletteManager;
    private volatile RouletteCompanionBridge rouletteBridge;
    private volatile BlackjackManager blackjackManager;
    private volatile LifeGameManager lifeGameManager;
    private volatile LifeGameCompanionBridge lifeGameBridge;
    private volatile LoungeParticipationRegistry participationRegistry;

    private final Set<UUID> companionPlayers = ConcurrentHashMap.newKeySet();
    private final Set<UUID> classicModePlayers = ConcurrentHashMap.newKeySet();
    private final Map<UUID, LauncherDraft> draftsByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, String> openScreenKindByPlayer = new ConcurrentHashMap<>();
    /**
     * Screen-open baseline: the {@code statusBannerSeq} of the first snapshot of the current
     * screen generation (install + kind). Fixed at open/switch time and never overwritten by
     * same-screen snapshot re-pushes, so a CLOSE issued after seeing any seq {@code >=} the
     * baseline belongs to this screen, while a delayed CLOSE from the previous screen
     * ({@code <} baseline) is rejected. The banner seq itself keeps increasing per push.
     */
    record UiBase(String installId, String kind, long baseSeq) {}

    private final Map<UUID, UiBase> openUiBaseByPlayer = new ConcurrentHashMap<>();
    /** Participation-registry UI subscription generation per player (for closeUi). */
    private final Map<UUID, Long> uiSubscriptionGenerationByPlayer = new ConcurrentHashMap<>();
    /**
     * Table UI dismissed locally via ACT_CLOSE, keyed by install + match: while the entry
     * matches the playing session, turn updates must not re-push/re-subscribe the table UI
     * (seat and participation reservation are kept server-side). Entries are cleared only by
     * an explicit reopen of that same install/match, by that match ending, or unconditionally
     * on quit/shutdown — operating another table never clears this table's suppression.
     */
    record DismissedTableUi(String installId, UUID matchId) {}

    private final Map<UUID, DismissedTableUi> dismissedTableUiByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastActionAtMs = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicInteger> bannerSeqByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, List<StatRow>> cachedStatsByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Long> cachedBalanceByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, String> lastVanillaChatKeyByPlayer = new ConcurrentHashMap<>();

    public LoungeCompanionBridge(
            JavaPlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            LoungeEconomy economy,
            LoungeInstallationManager installationManager,
            BilliardManager billiardManager,
            DartManager dartManager,
            CardGameManager cardGameManager,
            LoungeMenuGui menuGui) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.db = Objects.requireNonNull(db, "db");
        this.economy = Objects.requireNonNull(economy, "economy");
        this.installationManager = Objects.requireNonNull(installationManager, "installationManager");
        this.billiardManager = Objects.requireNonNull(billiardManager, "billiardManager");
        this.dartManager = Objects.requireNonNull(dartManager, "dartManager");
        this.cardGameManager = Objects.requireNonNull(cardGameManager, "cardGameManager");
        this.menuGui = Objects.requireNonNull(menuGui, "menuGui");
    }

    /** Test-only constructor (same package): unused dependencies stay null. */
    LoungeCompanionBridge(CardGameManager cardGameManager) {
        this.plugin = null;
        this.db = null;
        this.economy = null;
        this.installationManager = null;
        this.billiardManager = null;
        this.dartManager = null;
        this.cardGameManager = cardGameManager;
        this.menuGui = null;
    }

    public void setRouletteIntegration(RouletteManager rouletteManager, RouletteCompanionBridge rouletteBridge) {
        this.rouletteManager = rouletteManager;
        this.rouletteBridge = rouletteBridge;
    }

    public void setParticipationRegistry(LoungeParticipationRegistry participationRegistry) {
        this.participationRegistry = participationRegistry;
    }

    public void setBlackjackManager(BlackjackManager blackjackManager) {
        this.blackjackManager = blackjackManager;
    }

    public void setLifeGameIntegration(LifeGameManager lifeGameManager, LifeGameCompanionBridge lifeGameBridge) {
        this.lifeGameManager = lifeGameManager;
        this.lifeGameBridge = lifeGameBridge;
    }

    /**
     * Pure CLOSE-generation decision ([G2-M11-04] / P4 [P1-2]): a CLOSE applies when it was
     * issued by the current screen generation, i.e. its generation is at or after the baseline
     * seq fixed when this screen opened ({@code actionGeneration >= openBaseGeneration}). This
     * tolerates the 1-RTT race where the server already pushed a newer snapshot of the same
     * screen than the client's last seen seq, while a delayed CLOSE from the previous screen
     * ({@code actionGeneration < openBaseGeneration}) is rejected and must never end the newer
     * screen's subscription. With no screen ever opened the baseline is 0, so a generation-0
     * (pre-generation legacy) CLOSE applies only while the baseline is still 0.
     */
    public static boolean shouldApplyCloseGeneration(long actionGeneration, long openBaseGeneration) {
        return actionGeneration >= openBaseGeneration;
    }

    /**
     * Pure playing-table push decision: a seated, non-forfeited viewer receives updates unless
     * they locally dismissed this exact match (screen closed, seat kept); a viewer who still
     * has the table open always receives updates.
     */
    /** Pure world-match decision for table pushes (null-safe). */
    static boolean isSameWorld(String playerWorldName, String recWorldName) {
        return playerWorldName != null && playerWorldName.equals(recWorldName);
    }

    private static String playerWorldName(Player player) {
        return player == null || player.getWorld() == null ? null : player.getWorld().getName();
    }

    static boolean shouldPushPlayingTableSnapshot(
            int viewerSeat,
            boolean forfeitedViewer,
            boolean hasThisOpen,
            String openKind,
            boolean uiDismissedForMatch) {
        return (!uiDismissedForMatch && viewerSeat >= 0 && !forfeitedViewer)
                || (hasThisOpen && "TABLE".equals(openKind));
    }

    /**
     * Pure dismissal-clear decision: an entry is cleared only when the target install or match
     * is the dismissed one, so reopening/ending another table never lifts this table's
     * suppression.
     */
    static boolean shouldClearDismissedTableUi(
            DismissedTableUi dismissed, String targetInstallId, UUID targetMatchId) {
        if (dismissed == null) {
            return false;
        }
        boolean installMatches = targetInstallId != null
                && !targetInstallId.isEmpty()
                && targetInstallId.equals(dismissed.installId());
        boolean matchMatches = targetMatchId != null && targetMatchId.equals(dismissed.matchId());
        return installMatches || matchMatches;
    }

    /**
     * Pure dismissal-record decision: only a seated, non-forfeited human in a
     * PLAYING match may record a dismissal (a spectating close of someone
     * else's table must never overwrite another table's suppression record).
     */
    static boolean shouldRecordDismissal(CardGameSession session, UUID playerId) {
        if (session == null || playerId == null || session.state() != State.PLAYING
                || session.matchId() == null || !session.involvesHuman(playerId)) {
            return false;
        }
        int seat = session.seatIndexOf(playerId);
        return seat >= 0 && !session.isForfeited(seat);
    }

    private void clearDismissedTableUiIfMatches(UUID playerId, String targetInstallId, UUID targetMatchId) {
        if (playerId == null) {
            return;
        }
        dismissedTableUiByPlayer.computeIfPresent(
                playerId,
                (ignored, dismissed) ->
                        shouldClearDismissedTableUi(dismissed, targetInstallId, targetMatchId)
                                ? null
                                : dismissed);
    }

    private static LoungeParticipationRegistry.GameKind uiGameKind(LoungeType type) {
        if (type == null) {
            return LoungeParticipationRegistry.GameKind.CARDS;
        }
        return switch (type) {
            case BILLIARDS -> LoungeParticipationRegistry.GameKind.BILLIARDS;
            case DARTS -> LoungeParticipationRegistry.GameKind.DARTS;
            case CARD_TABLE -> LoungeParticipationRegistry.GameKind.CARDS;
            case POKER_TABLE -> LoungeParticipationRegistry.GameKind.POKER;
            case ROULETTE_TABLE -> LoungeParticipationRegistry.GameKind.ROULETTE;
            case BLACKJACK_TABLE -> LoungeParticipationRegistry.GameKind.BLACKJACK;
            case LIFE_GAME_TABLE -> LoungeParticipationRegistry.GameKind.LIFE_GAME;
        };
    }

    private void subscribeUiGeneration(UUID playerId, LoungeType type, String installId) {
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry == null || playerId == null) {
            return;
        }
        var subscription = registry.subscribeUi(playerId, uiGameKind(type), installId);
        uiSubscriptionGenerationByPlayer.put(playerId, subscription.generation());
    }

    /** Pure: only the explicit {@code "OPEN"} event marks a (re)open of a screen. */
    static boolean isUiScreenOpenEvent(String eventKind) {
        return "OPEN".equals(eventKind);
    }

    /** Pure: a push starts a new screen generation when no baseline exists or install/kind changed. */
    static boolean isNewUiScreen(UiBase currentBase, String installId, String kind) {
        return currentBase == null
                || !currentBase.installId().equals(installId)
                || !currentBase.kind().equals(kind);
    }

    /**
     * Pure: the snapshot seq must advance for new-screen opens, kind/install switches, explicit
     * reopens, and whenever the caller asked to bump — so the first snapshot of every screen
     * carries seq {@code >= 1} and a reopened screen never reuses the previous screen's seq.
     */
    static boolean requiresUiGenerationBump(boolean bumpSeq, boolean screenOpened, boolean newScreen) {
        return bumpSeq || screenOpened || newScreen;
    }

    /**
     * Pure: the baseline advances on a new screen or an explicit reopen (even of the same
     * install/kind, so delayed CLOSEs from before the reopen are rejected); plain same-screen
     * re-pushes keep the baseline fixed.
     */
    static boolean shouldAdvanceUiBase(boolean sameScreen, boolean screenOpened) {
        return !sameScreen || screenOpened;
    }

    /**
     * Records the screen-open baseline on new screens and explicit reopens, and (re)subscribes
     * the UI in the participation registry only for a genuinely new screen. Same-screen
     * re-pushes — including an explicit reopen of the already-subscribed screen — never
     * re-register the subscription.
     */
    private void noteUiScreenPush(
            UUID playerId, LoungeType type, String installId, String kind, int seq, boolean screenOpened) {
        UiBase current = openUiBaseByPlayer.get(playerId);
        boolean sameScreen = !isNewUiScreen(current, installId, kind);
        if (!shouldAdvanceUiBase(sameScreen, screenOpened)) {
            return;
        }
        openUiBaseByPlayer.put(playerId, new UiBase(installId, kind, seq));
        if (!sameScreen) {
            subscribeUiGeneration(playerId, type, installId);
        }
    }

    /** Ends only this player's UI subscription generation; never touches seats or settlements. */
    private void closeUiSubscription(UUID playerId) {
        openUiBaseByPlayer.remove(playerId);
        Long generation = uiSubscriptionGenerationByPlayer.remove(playerId);
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry != null && generation != null) {
            registry.closeUi(playerId, generation);
        }
    }

    public void setConfig(LoungeConfig config) {
        this.config = Objects.requireNonNull(config, "config");
    }

    public void register() {
        cardGameManager.setSnapshotListener(this::pushTableSnapshotIfOpenOrSeated);
        if (Bukkit.getServer() == null) {
            return;
        }
        Bukkit.getMessenger().registerOutgoingPluginChannel(plugin, LoungeWireCodec.S2C_CHANNEL);
        Bukkit.getMessenger().registerIncomingPluginChannel(plugin, LoungeWireCodec.C2S_CHANNEL, this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    public void unregister() {
        cardGameManager.setSnapshotListener(null);
        companionPlayers.clear();
        classicModePlayers.clear();
        draftsByPlayer.clear();
        for (UUID pid : Set.copyOf(uiSubscriptionGenerationByPlayer.keySet())) {
            closeUiSubscription(pid);
        }
        openUiBaseByPlayer.clear();
        dismissedTableUiByPlayer.clear();
        openScreenKindByPlayer.clear();
        lastActionAtMs.clear();
        bannerSeqByPlayer.clear();
        cachedStatsByPlayer.clear();
        cachedBalanceByPlayer.clear();
        lastVanillaChatKeyByPlayer.clear();
        if (Bukkit.getServer() == null) {
            return;
        }
        try {
            Bukkit.getMessenger().unregisterOutgoingPluginChannel(plugin, LoungeWireCodec.S2C_CHANNEL);
            Bukkit.getMessenger().unregisterIncomingPluginChannel(plugin, LoungeWireCodec.C2S_CHANNEL, this);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "lounge companion channel unregister skipped", ex);
        }
        HandlerList.unregisterAll(this);
    }

    public boolean hasCompanion(Player player) {
        if (player == null) {
            return false;
        }
        UUID id = player.getUniqueId();
        return companionPlayers.contains(id)
                || player.getListeningPluginChannels().contains(LoungeWireCodec.S2C_CHANNEL);
    }

    public boolean shouldUseCompanionUi(Player player) {
        return player != null
                && hasCompanion(player)
                && !classicModePlayers.contains(player.getUniqueId());
    }

    public boolean isClassicMode(UUID playerId) {
        return playerId != null && classicModePlayers.contains(playerId);
    }

    public boolean toggleClassicMode(Player player) {
        if (player == null) {
            return false;
        }
        UUID id = player.getUniqueId();
        if (classicModePlayers.remove(id)) {
            return false;
        }
        classicModePlayers.add(id);
        LauncherDraft draft = draftsByPlayer.get(id);
        String openId = draft != null ? draft.openInstallId : "";
        if (!openId.isEmpty() && openScreenKindByPlayer.containsKey(id)) {
            sendCloseSnapshot(player, openId);
        }
        return true;
    }

    public boolean openForPlayer(Player player, InstallationRecord rec) {
        if (player == null || !player.isOnline() || rec == null) {
            return false;
        }
        if (!shouldUseCompanionUi(player)) {
            return false;
        }
        UUID playerId = player.getUniqueId();
        clearDismissedTableUiIfMatches(playerId, rec.id(), null);
        LauncherDraft draft = draftsByPlayer.computeIfAbsent(playerId, k -> new LauncherDraft());
        draft.resetForFurniture(rec.type(), rec.id());

        if (rec.type() == LoungeType.CARD_TABLE || rec.type() == LoungeType.POKER_TABLE) {
            CardGameSession session = cardGameManager.sessionForInstall(rec.id()).orElse(null);
            if (session != null && session.state() == State.PLAYING && session.involvesHuman(playerId)) {
                int seat = session.seatIndexOf(playerId);
                if (!session.isForfeited(seat)) {
                    openScreenKindByPlayer.put(playerId, "TABLE");
                    // Baseline + UI subscription are established by the push below.
                    pushTableSnapshot(player, rec, session, "OPEN");
                    return true;
                }
            }
        }

        if (rec.type() == LoungeType.ROULETTE_TABLE && rouletteManager != null && rouletteBridge != null) {
            if (rouletteManager.activeInstallIdForPlayer(playerId) != null
                    && rec.id().equals(rouletteManager.activeInstallIdForPlayer(playerId))) {
                return rouletteBridge.openForPlayer(player, rec);
            }
        }
        if (rec.type() == LoungeType.LIFE_GAME_TABLE && lifeGameBridge != null) {
            if (lifeGameBridge.openForPlayer(player, rec)) {
                return true;
            }
        }

        openScreenKindByPlayer.put(playerId, "LAUNCHER");
        // Baseline + UI subscription are established by the push below.
        pushLauncherSnapshot(player, rec, draft, "", "OPEN", false);
        refreshBalanceAndStatsAsync(player, rec.id());
        return true;
    }

    public boolean openLauncherOnlyForPlayer(Player player, InstallationRecord rec) {
        if (player == null || !player.isOnline() || rec == null || !shouldUseCompanionUi(player)) {
            return false;
        }
        UUID playerId = player.getUniqueId();
        clearDismissedTableUiIfMatches(playerId, rec.id(), null);
        LauncherDraft draft = draftsByPlayer.computeIfAbsent(playerId, k -> new LauncherDraft());
        draft.resetForFurniture(rec.type(), rec.id());
        openScreenKindByPlayer.put(playerId, "LAUNCHER");
        pushLauncherSnapshot(player, rec, draft, "", "OPEN", false);
        refreshBalanceAndStatsAsync(player, rec.id());
        return true;
    }

    public void pushTableSnapshotIfOpenOrSeated(UUID playerId, String installId) {
        if (playerId == null || installId == null || Bukkit.getServer() == null) {
            return;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            return;
        }
        pushTableSnapshotIfOpenOrSeated(player, installId);
    }

    void pushTableSnapshotIfOpenOrSeated(Player player, String installId) {
        if (player == null || !player.isOnline() || installId == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        CardGameSession session = cardGameManager.sessionForInstall(installId).orElse(null);
        InstallationRecord rec = installationManager == null ? null : installationManager.get(installId).orElse(null);
        if (rec == null && session != null) {
            rec = session.installation();
        }
        int viewerSeat = session == null ? -1 : session.seatIndexOf(playerId);
        boolean forfeitedViewer = viewerSeat >= 0 && session.isForfeited(viewerSeat);
        LauncherDraft draft = draftsByPlayer.get(playerId);
        String openId = draft == null ? "" : draft.openInstallId;
        String openKind = openScreenKindByPlayer.get(playerId);
        boolean hasThisOpen = installId.equals(openId) && openKind != null;
        if (rec != null && !isSameWorld(playerWorldName(player), rec.world())) {
            // Player is in another dimension: never push an open snapshot that
            // would resurrect the screen there; close the subscription instead.
            if (hasThisOpen) {
                sendCloseSnapshot(player, installId);
            }
            return;
        }
        if (!shouldUseCompanionUi(player)) {
            if (session != null && session.state() == State.PLAYING && viewerSeat >= 0 && !forfeitedViewer) {
                String chatKey = installId + "|" + session.currentTurnSeat() + "|" + session.lastEvent();
                String prevKey = lastVanillaChatKeyByPlayer.put(playerId, chatKey);
                if (!Objects.equals(prevKey, chatKey)) {
                    cardGameManager.sendVanillaHandChat(player, session);
                }
            }
            return;
        }

        if (session == null || rec == null) {
            clearDismissedTableUiIfMatches(playerId, installId, null);
            if (hasThisOpen && "TABLE".equals(openKind)) {
                sendCloseSnapshot(player, installId);
            } else if (hasThisOpen && rec != null) {
                pushLauncherSnapshot(player, rec, draft, "", "LOBBY_UPDATE", false);
            } else if (hasThisOpen) {
                sendCloseSnapshot(player, installId);
            }
            return;
        }

        if (session.state() == State.LOBBY) {
            clearDismissedTableUiIfMatches(playerId, installId, session.matchId());
            if (hasThisOpen) {
                openScreenKindByPlayer.put(playerId, "LAUNCHER");
                pushLauncherSnapshot(player, rec, draft, "", "LOBBY_UPDATE", false);
            }
            return;
        }

        if (session.state() == State.PLAYING) {
            if (forfeitedViewer) {
                if (hasThisOpen && "TABLE".equals(openKind)) {
                    sendCloseSnapshot(player, installId);
                }
                return;
            }
            DismissedTableUi dismissedUi = dismissedTableUiByPlayer.get(playerId);
            boolean uiDismissedForMatch = !hasThisOpen
                    && dismissedUi != null
                    && session.matchId() != null
                    && session.matchId().equals(dismissedUi.matchId())
                    && installId.equals(dismissedUi.installId());
            if (shouldPushPlayingTableSnapshot(viewerSeat, forfeitedViewer, hasThisOpen, openKind, uiDismissedForMatch)) {
                LauncherDraft d = draftsByPlayer.computeIfAbsent(playerId, k -> new LauncherDraft());
                d.openInstallId = installId;
                openScreenKindByPlayer.put(playerId, "TABLE");
                // A push that (re)opens the table screen is an explicit OPEN generation;
                // updates to an already-displayed table keep their inferred event kind.
                String eventKind = (!hasThisOpen || !"TABLE".equals(openKind))
                        ? "OPEN"
                        : inferEventKind(session);
                pushTableSnapshot(player, rec, session, eventKind);
            } else if (hasThisOpen) {
                pushLauncherSnapshot(player, rec, draft, "", "LOBBY_UPDATE", false);
            }
            return;
        }

        if (session.state() == State.FINISHED) {
            clearDismissedTableUiIfMatches(playerId, installId, session.matchId());
            if (forfeitedViewer) {
                if (hasThisOpen && "TABLE".equals(openKind)) {
                    sendCloseSnapshot(player, installId);
                }
                return;
            }
            if (hasThisOpen && "TABLE".equals(openKind)) {
                pushTableSnapshot(player, rec, session, "WIN");
            } else if (hasThisOpen) {
                pushLauncherSnapshot(player, rec, draft, session.finalSummaryLine(), "WIN", true);
            }
        }
    }

    public void sendCloseSnapshot(Player player, String installId) {
        if (player == null || !player.isOnline()) {
            return;
        }
        UUID id = player.getUniqueId();
        openScreenKindByPlayer.remove(id);
        closeUiSubscription(id);
        LauncherDraft draft = draftsByPlayer.get(id);
        if (draft != null && (installId == null || installId.isEmpty() || installId.equals(draft.openInstallId))) {
            draft.openInstallId = "";
        }
        LoungeWireSnapshot closeSnap = new LoungeWireSnapshot(
                false,
                "",
                installId == null ? "" : installId,
                "",
                "",
                "GREEN",
                true,
                false,
                0L,
                0L,
                "PLAY",
                "",
                0,
                "CLOSE",
                null,
                null);
        sendSnapshot(player, closeSnap);
    }

    public void handlePlayerJoin(Player player) {
        if (player != null) {
            refreshBalanceAndStatsAsync(player, null);
        }
    }

    public void handlePlayerQuit(UUID playerId) {
        if (playerId == null) {
            return;
        }
        companionPlayers.remove(playerId);
        classicModePlayers.remove(playerId);
        draftsByPlayer.remove(playerId);
        dismissedTableUiByPlayer.remove(playerId);
        closeUiSubscription(playerId);
        openScreenKindByPlayer.remove(playerId);
        lastActionAtMs.remove(playerId);
        bannerSeqByPlayer.remove(playerId);
        cachedStatsByPlayer.remove(playerId);
        cachedBalanceByPlayer.remove(playerId);
        lastVanillaChatKeyByPlayer.remove(playerId);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChannelRegister(PlayerRegisterChannelEvent event) {
        if (event == null) {
            return;
        }
        String ch = event.getChannel();
        if (LoungeWireCodec.S2C_CHANNEL.equals(ch) || LoungeWireCodec.C2S_CHANNEL.equals(ch)) {
            companionPlayers.add(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
        if (event != null) {
            handlePlayerChangedWorld(event.getPlayer());
        }
    }

    void handlePlayerChangedWorld(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        LauncherDraft draft = draftsByPlayer.get(playerId);
        String openId = draft == null ? "" : draft.openInstallId;
        // Seated in a still-playing match on a table in another world: record
        // a dismissal so turn updates cannot re-pop the table UI while the
        // player is in another dimension (seat/reservation stay server-side).
        if (cardGameManager != null) {
            String activeInstallId = cardGameManager.activeInstallIdForPlayer(playerId);
            if (activeInstallId != null && !activeInstallId.isEmpty()) {
                CardGameSession session = cardGameManager.sessionForInstall(activeInstallId).orElse(null);
                InstallationRecord rec = session == null ? null : session.installation();
                if (session != null && rec != null && session.state() == State.PLAYING
                        && session.matchId() != null
                        && !isSameWorld(playerWorldName(player), rec.world())) {
                    int seat = session.seatIndexOf(playerId);
                    if (seat >= 0 && !session.isForfeited(seat)) {
                        dismissedTableUiByPlayer.put(playerId,
                                new DismissedTableUi(session.installId(), session.matchId()));
                    }
                }
            }
        }
        if (!openId.isEmpty()) {
            sendCloseSnapshot(player, openId);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event != null) {
            handlePlayerQuit(event.getPlayer().getUniqueId());
        }
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!LoungeWireCodec.C2S_CHANNEL.equals(channel) || player == null || !player.isOnline()) {
            return;
        }
        final LoungeWireAction action;
        try {
            action = LoungeWireCodec.decodeActionC2S(message);
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().log(Level.FINE, "bad lounge_c2s from " + player.getName(), ex);
            return;
        }
        if (!action.isValid()) {
            return;
        }
        UUID pid = player.getUniqueId();
        companionPlayers.add(pid);

        long now = System.currentTimeMillis();
        Long prev = lastActionAtMs.get(pid);
        if (prev != null && (now - prev) < ACTION_COOLDOWN_MS && !LoungeWireAction.ACT_CLOSE.equals(action.actionType())) {
            return;
        }
        lastActionAtMs.put(pid, now);

        if (Bukkit.getServer() == null || Bukkit.isPrimaryThread()) {
            dispatchAction(player, action);
        } else if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, () -> dispatchAction(player, action));
        }
    }

    private void dispatchAction(Player player, LoungeWireAction action) {
        if (!player.isOnline()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        String type = action.actionType();

        if (LoungeWireAction.ACT_CLOSE.equals(type)) {
            // Generation-gated unsubscribe ([P1-2]): accept CLOSEs issued by the current screen
            // (generation >= the baseline fixed at screen open, install matching), tolerate the
            // same-screen 1-RTT race, and ignore delayed CLOSEs of the previous screen. An
            // applied CLOSE only ends the UI subscription — never a seat, forfeit, or refund.
            UiBase base = openUiBaseByPlayer.get(playerId);
            long openBaseGeneration = base == null ? 0L : base.baseSeq();
            LauncherDraft draft = draftsByPlayer.get(playerId);
            String currentInstallId = base != null
                    ? base.installId()
                    : (draft == null ? "" : draft.openInstallId);
            boolean installMatches = action.installId().isEmpty()
                    || action.installId().equals(currentInstallId);
            if (installMatches && shouldApplyCloseGeneration(action.longArg(), openBaseGeneration)) {
                openScreenKindByPlayer.remove(playerId);
                if (draft != null && (action.installId().isEmpty() || action.installId().equals(draft.openInstallId))) {
                    draft.openInstallId = "";
                }
                closeUiSubscription(playerId);
                // Remember a locally dismissed playing match so later turn updates do not
                // re-push/re-subscribe its table UI (seat + reservation stay server-side).
                CardGameSession dismissedSession = currentInstallId.isEmpty()
                        ? null
                        : cardGameManager.sessionForInstall(currentInstallId).orElse(null);
                if (shouldRecordDismissal(dismissedSession, playerId)) {
                    dismissedTableUiByPlayer.put(
                            playerId,
                            new DismissedTableUi(dismissedSession.installId(), dismissedSession.matchId()));
                }
                // Non-playing closes leave any existing dismissal record untouched: operating
                // another table must never lift this table's suppression.
            }
            return;
        }

        InstallationRecord rec = installationManager.get(action.installId()).orElse(null);
        if (rec == null) {
            sendCloseSnapshot(player, action.installId());
            return;
        }

        boolean seatedHere = isSeatedAt(playerId, rec.id());
        if (!seatedHere && !isWithinDistance(player, rec, MAX_INTERACT_DISTANCE)) {
            LoungeTexts.sendWarn(player, "テーブルから離れすぎています (8m 以内で操作してください)。");
            sendCloseSnapshot(player, rec.id());
            return;
        }

        LauncherDraft draft = draftsByPlayer.computeIfAbsent(playerId, k -> new LauncherDraft());
        draft.resetForFurniture(rec.type(), rec.id());

        switch (type) {
            case LoungeWireAction.ACT_OPEN_TAB -> {
                draft.activeTab = normalizeTab(action.strArg());
                openScreenKindByPlayer.put(playerId, "LAUNCHER");
                pushLauncherSnapshot(player, rec, draft, "", "", false);
                if ("STATS".equals(draft.activeTab)) {
                    refreshBalanceAndStatsAsync(player, rec.id());
                }
            }
            case LoungeWireAction.ACT_SELECT_GAME -> {
                applySelectedGame(draft, rec.type(), action.strArg());
                pushLauncherSnapshot(player, rec, draft, "", "", false);
            }
            case LoungeWireAction.ACT_SET_STAKE -> {
                long max = config.maxWagerMinor();
                draft.stakeMinor = Math.max(0L, Math.min(max, action.longArg()));
                pushLauncherSnapshot(player, rec, draft, "", "", false);
            }
            case LoungeWireAction.ACT_SET_MAX_PLAYERS -> {
                int maxCap = maxPlayersCap(rec.type(), draft.selectedGame);
                draft.maxPlayers = Math.max(2, Math.min(maxCap, action.intArg()));
                draft.botCount = Math.max(1, Math.min(draft.maxPlayers - 1, draft.botCount));
                pushLauncherSnapshot(player, rec, draft, "", "", false);
            }
            case LoungeWireAction.ACT_TOGGLE_BOTS -> {
                boolean enable = action.intArg() != 0;
                draft.fillWithBots = enable;
                if (action.intArg2() > 0) {
                    draft.botCount = Math.max(1, Math.min(5, action.intArg2()));
                }
                if (enable) {
                    draft.stakeMinor = 0L;
                }
                pushLauncherSnapshot(player, rec, draft, "", "", false);
            }
            case LoungeWireAction.ACT_SET_BOT_DIFF -> {
                draft.botDifficulty = normalizeBotDiff(action.strArg());
                pushLauncherSnapshot(player, rec, draft, "", "", false);
            }
            case LoungeWireAction.ACT_TOGGLE_RULE -> {
                switch (action.intArg()) {
                    case 1 -> {
                        draft.ruleToggle1 = !draft.ruleToggle1;
                        if (rec.type() == LoungeType.DARTS) {
                            if ("X01_501_DO".equals(draft.selectedGame) && !draft.ruleToggle1) {
                                draft.selectedGame = "X01_501";
                            } else if ("X01_501".equals(draft.selectedGame) && draft.ruleToggle1) {
                                draft.selectedGame = "X01_501_DO";
                            }
                        }
                    }
                    case 2 -> draft.ruleToggle2 = !draft.ruleToggle2;
                    case 3 -> draft.ruleToggle3 = !draft.ruleToggle3;
                    default -> {}
                }
                pushLauncherSnapshot(player, rec, draft, "", "", false);
            }
            case LoungeWireAction.ACT_SET_POKER_BLINDS -> {
                long sb = action.intArg() > 0
                        ? sanitizePokerSmallBlind(action.intArg())
                        : sanitizePokerSmallBlind(draft.pokerSmallBlind);
                long buy = action.longArg() > 0L
                        ? sanitizePokerBuyIn(action.longArg(), sb)
                        : sanitizePokerBuyIn(draft.pokerBuyIn, sb);
                draft.pokerSmallBlind = sb;
                draft.pokerBuyIn = buy;
                pushLauncherSnapshot(player, rec, draft, "", "", false);
            }
            case LoungeWireAction.ACT_START_OR_OPEN -> {
                clearDismissedTableUiIfMatches(playerId, rec.id(), null);
                handleStartOrOpen(player, rec, draft);
            }
            case LoungeWireAction.ACT_JOIN_LOBBY -> handleJoinLobby(player, rec, draft);
            case LoungeWireAction.ACT_START_LOBBY_NOW -> handleStartLobbyNow(player, rec, draft);
            case LoungeWireAction.ACT_LEAVE_MATCH -> handleLeaveMatch(player, rec, draft, false);
            case LoungeWireAction.ACT_FORFEIT -> handleLeaveMatch(player, rec, draft, true);
            case LoungeWireAction.ACT_RERACK -> {
                billiardManager.rerack(player);
                if (billiardManager.isPlayerInMatch(playerId)) {
                    sendCloseSnapshot(player, rec.id());
                }
            }
            case LoungeWireAction.ACT_SET_THEME -> {
                FeltTheme theme = FeltTheme.parse(action.strArg());
                if (installationManager.updateTheme(player, rec.id(), theme)) {
                    InstallationRecord updated = installationManager.get(rec.id()).orElse(rec);
                    pushLauncherSnapshot(player, updated, draft, "ラシャ色を変更: " + theme.displayName(), "", true);
                } else {
                    pushLauncherSnapshot(player, rec, draft, "ラシャ色を変更できませんでした", "", true);
                }
            }
            case LoungeWireAction.ACT_TOGGLE_LAMP -> {
                if (installationManager.toggleLamp(player, rec.id())) {
                    InstallationRecord updated = installationManager.get(rec.id()).orElse(rec);
                    pushLauncherSnapshot(player, updated, draft,
                            "頭上ランプ: " + (updated.lampEnabled() ? "ON" : "OFF"), "", true);
                } else {
                    pushLauncherSnapshot(player, rec, draft, "ランプ設定を変更できませんでした", "", true);
                }
            }
            case LoungeWireAction.ACT_PICKUP_FURNITURE -> {
                boolean admin = player.hasPermission("fugu.lounge.admin");
                if (installationManager.pickup(player, rec.id(), admin)) {
                    sendCloseSnapshot(player, rec.id());
                } else {
                    pushLauncherSnapshot(player, rec, draft, "回収できません（所有者確認または試合終了が必要）", "", true);
                }
            }
            case LoungeWireAction.ACT_OPEN_CLASSIC -> {
                sendCloseSnapshot(player, rec.id());
                menuGui.openForInstallation(player, rec);
            }
            // Card table actions
            case LoungeWireAction.ACT_PLAY_CARDS -> cardGameManager.playCards(player, action.intListArg());
            case LoungeWireAction.ACT_DRAW_CARD -> cardGameManager.drawCard(player);
            case LoungeWireAction.ACT_PASS_TURN -> cardGameManager.passTurn(player);
            case LoungeWireAction.ACT_CALL_UNO -> cardGameManager.callUno(player);
            case LoungeWireAction.ACT_CATCH_UNO -> cardGameManager.catchUno(player, action.intArg());
            case LoungeWireAction.ACT_PICK_UNO_COLOR -> {
                UnoColor color = parseUnoColor(action.strArg());
                if (color != null) {
                    cardGameManager.pickUnoColor(player, color);
                }
            }
            case LoungeWireAction.ACT_PICK_SWAP_SEAT -> cardGameManager.pickSwapSeat(player, action.intArg());
            case LoungeWireAction.ACT_PICK_OLD_MAID_CARD -> cardGameManager.pickOldMaidCard(player, action.intArg());
            case LoungeWireAction.ACT_SHUFFLE_HAND -> cardGameManager.shuffleHand(player);
            case LoungeWireAction.ACT_SPEED_PLAY -> cardGameManager.speedPlay(player, action.intArg(), action.intArg2());
            case LoungeWireAction.ACT_SPEED_FLIP -> cardGameManager.speedFlip(player);
            // Poker table actions
            case LoungeWireAction.ACT_POKER_FOLD -> cardGameManager.pokerFold(player);
            case LoungeWireAction.ACT_POKER_CHECK -> cardGameManager.pokerCheck(player);
            case LoungeWireAction.ACT_POKER_CALL -> cardGameManager.pokerCall(player);
            case LoungeWireAction.ACT_POKER_RAISE -> cardGameManager.pokerRaise(player, action.longArg());
            case LoungeWireAction.ACT_POKER_ALL_IN -> cardGameManager.pokerAllIn(player);
            case LoungeWireAction.ACT_POKER_NEXT_HAND -> cardGameManager.pokerNextHand(player);
            case LoungeWireAction.ACT_POKER_LEAVE -> {
                // During HAND_OVER, ACT_POKER_LEAVE is the personal cash-out ([G8-M43-06]) and
                // must never fall through to leave/forfeit when the cash-out is refused
                // (mirrors /lounge poker cashout). At any other time it is the ordinary leave.
                CardGameSession pokerSession = cardGameManager.sessionForInstall(rec.id()).orElse(null);
                TexasHoldemEngine th = pokerSession == null ? null : pokerSession.holdemEngine();
                boolean handOver = pokerSession != null
                        && pokerSession.gameType() == CardGameType.TEXAS_HOLDEM
                        && th != null
                        && th.phase() == TexasHoldemEngine.Phase.HAND_OVER;
                if (handOver) {
                    if (cardGameManager.cashOutPokerSeat(player)) {
                        sendCloseSnapshot(player, rec.id());
                    }
                } else {
                    cardGameManager.leaveOrForfeit(player, false);
                    sendCloseSnapshot(player, rec.id());
                }
            }
            default -> {}
        }
    }

    private void handleStartOrOpen(Player player, InstallationRecord rec, LauncherDraft draft) {
        UUID playerId = player.getUniqueId();
        switch (rec.type()) {
            case BILLIARDS -> {
                BilliardRules.Mode mode = parseBilliardMode(draft.selectedGame);
                if (mode == BilliardRules.Mode.PRACTICE || draft.fillWithBots) {
                    billiardManager.startSoloGame(rec, player, mode);
                    if (billiardManager.isPlayerInMatch(playerId)) {
                        sendCloseSnapshot(player, rec.id());
                    } else {
                        pushLauncherSnapshot(player, rec, draft, "ゲームを開始できませんでした", "", true);
                    }
                } else {
                    long stake = Math.max(0L, Math.min(config.maxWagerMinor(), draft.stakeMinor));
                    billiardManager.openLobby(rec, player, mode, stake);
                    pushLauncherSnapshot(player, rec, draft, "", "LOBBY_UPDATE", true);
                }
            }
            case DARTS -> {
                DartRules.Mode mode = parseDartMode(draft.selectedGame);
                boolean doubleOut = draft.ruleToggle1;
                if (draft.fillWithBots) {
                    dartManager.startSoloGame(rec, player, mode, doubleOut);
                    if (dartManager.isPlayerInMatch(playerId)) {
                        sendCloseSnapshot(player, rec.id());
                    } else {
                        pushLauncherSnapshot(player, rec, draft, "ゲームを開始できませんでした", "", true);
                    }
                } else {
                    int maxP = Math.max(2, Math.min(4, draft.maxPlayers));
                    long stake = maxP == 2 ? Math.max(0L, Math.min(config.maxWagerMinor(), draft.stakeMinor)) : 0L;
                    dartManager.openOrJoinLobby(rec, player, mode, doubleOut, maxP, stake);
                    pushLauncherSnapshot(player, rec, draft, "", "LOBBY_UPDATE", true);
                }
            }
            case CARD_TABLE, POKER_TABLE -> {
                CardGameSession existing = cardGameManager.sessionForInstall(rec.id()).orElse(null);
                if (existing != null && existing.state() == State.PLAYING) {
                    int seat = existing.seatIndexOf(playerId);
                    if (seat >= 0 && !existing.isForfeited(seat)) {
                        openScreenKindByPlayer.put(playerId, "TABLE");
                        pushTableSnapshot(player, rec, existing, "OPEN");
                        return;
                    }
                }
                CardGameType gameType = rec.type() == LoungeType.POKER_TABLE
                        ? CardGameType.TEXAS_HOLDEM
                        : parseCardGameType(draft.selectedGame);
                BotDifficulty diff = parseBotDifficulty(draft.botDifficulty);
                UnoRulesConfig unoRules = new UnoRulesConfig(draft.ruleToggle1, draft.ruleToggle2, draft.ruleToggle3);
                DaifugoRulesConfig daifugoRules = new DaifugoRulesConfig(
                        draft.ruleToggle1, draft.ruleToggle2, draft.ruleToggle3, draft.ruleToggle3, true, true);
                HoldemConfig holdemConfig = buildHoldemConfig(draft.pokerSmallBlind, draft.pokerBuyIn);
                if (draft.fillWithBots) {
                    int bots = Math.max(1, Math.min(gameType.maxPlayers() - 1, draft.maxPlayers - 1));
                    // Do not pre-mark TABLE here: the first snapshot push after
                    // startSoloWithBots must go out as an explicit OPEN generation.
                    if (!cardGameManager.startSoloWithBots(
                            rec, player, gameType, bots, diff, unoRules, daifugoRules, holdemConfig)) {
                        openScreenKindByPlayer.put(playerId, "LAUNCHER");
                        pushLauncherSnapshot(player, rec, draft, "ゲームを開始できませんでした", "", true);
                    }
                } else {
                    long stake = Math.max(0L, Math.min(config.maxWagerMinor(), draft.stakeMinor));
                    int maxP = Math.max(gameType.minPlayers(), Math.min(gameType.maxPlayers(), draft.maxPlayers));
                    cardGameManager.openLobby(
                            rec, player, gameType, maxP, stake, false, diff, unoRules, daifugoRules, holdemConfig);
                    pushLauncherSnapshot(player, rec, draft, "", "LOBBY_UPDATE", true);
                }
            }
            case ROULETTE_TABLE -> {
                if (rouletteManager == null || rouletteBridge == null) {
                    pushLauncherSnapshot(player, rec, draft, "ルーレット機能が利用できません", "", true);
                    return;
                }
                boolean practice = "ROULETTE_PRACTICE".equalsIgnoreCase(draft.selectedGame) || draft.ruleToggle1;
                ActionResult res = rouletteManager.seatOrOpen(player, rec, practice);
                if (!res.ok()) {
                    pushLauncherSnapshot(player, rec, draft, res.messageJp(), res.eventKind(), true);
                    return;
                }
                sendCloseSnapshot(player, rec.id());
                rouletteBridge.openForPlayer(player, rec);
            }
            case BLACKJACK_TABLE -> {
                sendCloseSnapshot(player, rec.id());
                LoungeTexts.sendInfo(player, "ブラックジャックは3Dテーブル上の席・シュー・チップトレイを直接クリックしてプレイしてください。");
            }
            case LIFE_GAME_TABLE -> {
                if (lifeGameManager == null || lifeGameBridge == null) {
                    pushLauncherSnapshot(player, rec, draft, "フグ人生ゲーム機能が利用できません", "", true);
                    return;
                }
                sendCloseSnapshot(player, rec.id());
                if (!lifeGameBridge.openForPlayer(player, rec)) {
                    LoungeTexts.sendWarn(player, "テーブルの近く(12m以内・同じワールド)から開いてください。");
                }
            }
        }
    }

    private void handleJoinLobby(Player player, InstallationRecord rec, LauncherDraft draft) {
        switch (rec.type()) {
            case BILLIARDS -> {
                billiardManager.joinLobby(rec.id(), player);
                BilliardSession s = billiardManager.sessionForInstall(rec.id()).orElse(null);
                if (s != null && s.state() != BilliardSession.State.LOBBY) {
                    closeIfOpen(s.hostUuid(), rec.id());
                    closeIfOpen(player.getUniqueId(), rec.id());
                } else {
                    pushLauncherSnapshot(player, rec, draft, "", "LOBBY_UPDATE", true);
                }
            }
            case DARTS -> {
                DartSession s = dartManager.sessionForInstall(rec.id()).orElse(null);
                if (s != null && s.state() == DartSession.State.LOBBY) {
                    dartManager.openOrJoinLobby(
                            rec, player, s.mode(), s.doubleOut(), s.maxPlayers(), s.stakeMinor());
                    DartSession after = dartManager.sessionForInstall(rec.id()).orElse(null);
                    if (after != null && after.state() != DartSession.State.LOBBY) {
                        for (UUID uid : after.playerUuids()) {
                            closeIfOpen(uid, rec.id());
                        }
                    } else {
                        pushLauncherSnapshot(player, rec, draft, "", "LOBBY_UPDATE", true);
                    }
                } else {
                    pushLauncherSnapshot(player, rec, draft, "参加可能なロビーがありません", "", true);
                }
            }
            case CARD_TABLE, POKER_TABLE -> {
                cardGameManager.joinLobby(rec.id(), player);
                CardGameSession after = cardGameManager.sessionForInstall(rec.id()).orElse(null);
                if (after == null || after.state() == State.LOBBY) {
                    pushLauncherSnapshot(player, rec, draft, "", "LOBBY_UPDATE", true);
                }
            }
            case ROULETTE_TABLE -> handleStartOrOpen(player, rec, draft);
            case BLACKJACK_TABLE -> handleStartOrOpen(player, rec, draft);
            case LIFE_GAME_TABLE -> handleStartOrOpen(player, rec, draft);
        }
    }

    private void handleStartLobbyNow(Player player, InstallationRecord rec, LauncherDraft draft) {
        switch (rec.type()) {
            case BILLIARDS -> {
                BilliardSession s = billiardManager.sessionForInstall(rec.id()).orElse(null);
                if (s != null && s.state() == BilliardSession.State.LOBBY && player.getUniqueId().equals(s.hostUuid())) {
                    if (s.stakeMinor() == 0L) {
                        BilliardRules.Mode mode = s.mode();
                        billiardManager.leaveOrForfeit(player, false);
                        billiardManager.startSoloGame(rec, player, mode);
                        sendCloseSnapshot(player, rec.id());
                    } else {
                        pushLauncherSnapshot(player, rec, draft, "賭け対戦は相手参加後に開始されます", "", true);
                    }
                }
            }
            case DARTS -> {
                dartManager.startLobbyNow(rec.id(), player);
                DartSession after = dartManager.sessionForInstall(rec.id()).orElse(null);
                if (after != null && after.state() != DartSession.State.LOBBY) {
                    for (UUID uid : after.playerUuids()) {
                        closeIfOpen(uid, rec.id());
                    }
                } else {
                    pushLauncherSnapshot(player, rec, draft, "", "LOBBY_UPDATE", true);
                }
            }
            case CARD_TABLE, POKER_TABLE -> {
                if (!cardGameManager.startLobbyNow(rec.id(), player)) {
                    pushLauncherSnapshot(player, rec, draft, "開始できませんでした（最低2人必要）", "", true);
                }
            }
            case ROULETTE_TABLE -> handleStartOrOpen(player, rec, draft);
            case BLACKJACK_TABLE -> handleStartOrOpen(player, rec, draft);
            case LIFE_GAME_TABLE -> handleStartOrOpen(player, rec, draft);
        }
    }

    private void handleLeaveMatch(Player player, InstallationRecord rec, LauncherDraft draft, boolean forfeit) {
        UUID pid = player.getUniqueId();
        String wasScreen = openScreenKindByPlayer.get(pid);
        if (billiardManager.isPlayerInMatch(pid)) {
            billiardManager.leaveOrForfeit(player, forfeit);
        } else if (dartManager.isPlayerInMatch(pid)) {
            dartManager.leaveOrForfeit(player, forfeit);
        } else if (cardGameManager.isPlayerInMatch(pid)) {
            cardGameManager.leaveOrForfeit(player, forfeit);
        } else if (rouletteManager != null && rouletteManager.isPlayerInMatch(pid)) {
            rouletteManager.unseatPlayer(player, rec.id());
        } else if (lifeGameManager != null && lifeGameManager.isPlayerInMatch(pid)) {
            if (forfeit) {
                lifeGameManager.forfeitMatch(pid, rec.id(), System.currentTimeMillis());
            } else {
                lifeGameManager.leaveSeat(player, rec.id());
            }
        }
        if ("TABLE".equals(wasScreen)) {
            sendCloseSnapshot(player, rec.id());
        } else {
            pushLauncherSnapshot(player, rec, draft, "", "LOBBY_UPDATE", true);
        }
    }

    private void closeIfOpen(UUID playerId, String installId) {
        if (playerId == null || Bukkit.getServer() == null) {
            return;
        }
        LauncherDraft d = draftsByPlayer.get(playerId);
        if (d != null && installId.equals(d.openInstallId) && openScreenKindByPlayer.containsKey(playerId)) {
            Player p = Bukkit.getPlayer(playerId);
            if (p != null && p.isOnline()) {
                sendCloseSnapshot(p, installId);
            }
        }
    }

    // ---- Snapshot Builders ----

    private void pushLauncherSnapshot(
            Player player,
            InstallationRecord rec,
            LauncherDraft draft,
            String bannerOverride,
            String eventKind,
            boolean bumpSeq) {
        UUID playerId = player.getUniqueId();
        long balance = cachedBalanceByPlayer.getOrDefault(playerId, 0L);
        List<StatRow> stats = cachedStatsByPlayer.getOrDefault(playerId, defaultEmptyStats());
        LauncherView lv = buildLauncherView(playerId, rec, draft, stats);

        boolean isOwner = playerId.equals(rec.owner()) || player.hasPermission("fugu.lounge.admin");
        String banner = (bannerOverride != null && !bannerOverride.isBlank()) ? bannerOverride : lv.lobbySummary();
        boolean screenOpened = isUiScreenOpenEvent(eventKind);
        boolean newScreen = isNewUiScreen(openUiBaseByPlayer.get(playerId), rec.id(), "LAUNCHER");
        int seq = nextOrCurrentSeq(playerId, requiresUiGenerationBump(bumpSeq, screenOpened, newScreen));
        noteUiScreenPush(playerId, rec.type(), rec.id(), "LAUNCHER", seq, screenOpened);

        LoungeWireSnapshot snap = new LoungeWireSnapshot(
                true,
                "LAUNCHER",
                rec.id(),
                rec.type().name(),
                rec.type().displayName(),
                rec.feltTheme().name(),
                rec.lampEnabled(),
                isOwner,
                balance,
                draft.fillWithBots ? 0L : draft.stakeMinor,
                draft.activeTab,
                banner,
                seq,
                eventKind == null ? "" : eventKind,
                lv,
                null);
        sendSnapshot(player, snap);
    }

    private void pushTableSnapshot(Player player, InstallationRecord rec, CardGameSession session, String eventKind) {
        UUID playerId = player.getUniqueId();
        long balance = cachedBalanceByPlayer.getOrDefault(playerId, 0L);
        boolean isOwner = playerId.equals(rec.owner()) || player.hasPermission("fugu.lounge.admin");
        String screenKind = rec.type() == LoungeType.POKER_TABLE ? "POKER_TABLE" : "CARD_TABLE";
        TableView tv = buildTableViewForViewer(session, playerId, System.currentTimeMillis());
        String banner = session.lastEvent();
        boolean screenOpened = isUiScreenOpenEvent(eventKind);
        boolean newScreen = isNewUiScreen(openUiBaseByPlayer.get(playerId), rec.id(), screenKind);
        int seq = nextOrCurrentSeq(playerId, requiresUiGenerationBump(true, screenOpened, newScreen));
        noteUiScreenPush(playerId, rec.type(), rec.id(), screenKind, seq, screenOpened);

        LoungeWireSnapshot snap = new LoungeWireSnapshot(
                true,
                screenKind,
                rec.id(),
                rec.type().name(),
                rec.type().displayName() + " — " + session.gameType().displayNameJp(),
                rec.feltTheme().name(),
                rec.lampEnabled(),
                isOwner,
                balance,
                session.stakeMinor(),
                "PLAY",
                banner,
                seq,
                eventKind == null ? "" : eventKind,
                null,
                tv);
        sendSnapshot(player, snap);
    }

    private LauncherView buildLauncherView(
            UUID playerId, InstallationRecord rec, LauncherDraft draft, List<StatRow> stats) {
        String lobbyState = "IDLE";
        String lobbySummary = rec.type().displayName() + " — 開始できます";
        boolean viewerInMatch = false;
        boolean viewerIsHost = false;
        List<String> lobbyPlayers = new ArrayList<>();

        switch (rec.type()) {
            case BILLIARDS -> {
                BilliardSession bs = billiardManager.sessionForInstall(rec.id()).orElse(null);
                if (bs != null) {
                    lobbyState = bs.state() == BilliardSession.State.LOBBY ? "WAITING" : "PLAYING";
                    lobbySummary = bs.summaryLine();
                    viewerInMatch = bs.involvesPlayer(playerId);
                    viewerIsHost = playerId.equals(bs.hostUuid());
                    lobbyPlayers.add(bs.hostName());
                    if (bs.opponentUuid() != null) {
                        lobbyPlayers.add(bs.nameFor(bs.opponentUuid()));
                    }
                }
            }
            case DARTS -> {
                DartSession ds = dartManager.sessionForInstall(rec.id()).orElse(null);
                if (ds != null) {
                    lobbyState = ds.state() == DartSession.State.LOBBY ? "WAITING" : "PLAYING";
                    lobbySummary = ds.summaryLine();
                    viewerInMatch = ds.playerUuids().contains(playerId);
                    viewerIsHost = playerId.equals(ds.hostUuid());
                    for (UUID uid : ds.playerUuids()) {
                        lobbyPlayers.add(ds.playerName(uid));
                    }
                }
            }
            case CARD_TABLE, POKER_TABLE -> {
                CardGameSession cs = cardGameManager.sessionForInstall(rec.id()).orElse(null);
                if (cs != null) {
                    lobbyState = switch (cs.state()) {
                        case LOBBY -> "WAITING";
                        case PLAYING -> "PLAYING";
                        case FINISHED -> "IDLE";
                    };
                    lobbySummary = cs.gameType().displayNameJp() + " | " + cs.lastEvent();
                    int seatIdx = cs.seatIndexOf(playerId);
                    viewerInMatch = cs.state() != State.FINISHED && seatIdx >= 0 && !cs.isForfeited(seatIdx);
                    viewerIsHost = playerId.equals(cs.hostUuid());
                    for (SeatPlayer sp : cs.seats()) {
                        lobbyPlayers.add(sp.bot() ? "[AI]" + sp.name() : sp.name());
                    }
                }
            }
            case ROULETTE_TABLE -> {
                TableRuntime rt = rouletteManager == null
                        ? null
                        : rouletteManager.runtimeForInstall(rec.id()).orElse(null);
                if (rt != null && rt.engine().seatCount() > 0) {
                    lobbyState = rt.engine().phase() == dev.fugu.lounge.roulette.RouletteTableEngine.Phase.SPINNING
                            ? "PLAYING"
                            : "WAITING";
                    lobbySummary = "着席: " + rt.engine().seatCount() + "/6名 | ヨーロピアンルーレット (0-36)";
                    viewerInMatch = rt.engine().isSeated(playerId);
                    for (PlayerSeat seat : rt.engine().seats()) {
                        lobbyPlayers.add(seat.name() + (seat.practiceMode() ? " [練習]" : " [本番]"));
                    }
                } else {
                    lobbySummary = "ルーレットテーブル — 本番コイン / 練習モードで即開始";
                }
            }
            case BLACKJACK_TABLE -> {
                lobbySummary = "ブラックジャックテーブル — 3Dテーブル上を直接クリックしてプレイ";
            }
            case LIFE_GAME_TABLE -> {
                LifeGameManager.TableRuntime lrt = lifeGameManager == null
                        ? null
                        : lifeGameManager.runtimeForInstall(rec.id()).orElse(null);
                if (lrt != null && lrt.engine().getOccupiedCount() > 0) {
                    lobbyState = lrt.state() == LifeGameManager.RuntimeState.PLAYING
                            || lrt.state() == LifeGameManager.RuntimeState.LOCKING
                            || lrt.state() == LifeGameManager.RuntimeState.SETTLEMENT_PENDING
                            ? "PLAYING"
                            : (lrt.state() == LifeGameManager.RuntimeState.SETTLED ? "IDLE" : "WAITING");
                    lobbySummary = "着席: " + lrt.engine().getOccupiedCount() + "/6席 | "
                            + lrt.engine().getCourse().displayName() + " | "
                            + lrt.engine().getRateTier().displayName();
                    viewerInMatch = lifeGameManager.isPlayerInMatch(playerId)
                            && rec.id().equals(lifeGameManager.activeInstallIdForPlayer(playerId));
                    for (LifeGameModels.SeatState seat : lrt.engine().getOccupiedSeats()) {
                        lobbyPlayers.add(seat.bot() ? "[AI]" + seat.displayName() : seat.displayName());
                    }
                } else {
                    lobbySummary = "3D フグ人生ゲーム卓 — 右クリックで 2〜6人ロビーを開く";
                }
            }
        }

        return new LauncherView(
                draft.selectedGame,
                draft.maxPlayers,
                draft.fillWithBots,
                draft.botCount,
                draft.botDifficulty,
                draft.ruleToggle1,
                draft.ruleToggle2,
                draft.ruleToggle3,
                draft.pokerSmallBlind,
                draft.pokerBuyIn,
                lobbyState,
                lobbySummary,
                viewerInMatch,
                viewerIsHost,
                lobbyPlayers,
                stats);
    }

    /**
     * Pure-Java anti-cheat projection of a {@link CardGameSession} for a single viewer.
     * Guarantees zero opponent private card leakage in {@code viewerHand}, {@code revealedCards},
     * {@code centerCards}, and {@code recentLog}.
     */
    public static TableView buildTableViewForViewer(CardGameSession session, UUID viewerUuid) {
        return buildTableViewForViewer(session, viewerUuid, System.currentTimeMillis());
    }

    public static TableView buildTableViewForViewer(CardGameSession session, UUID viewerUuid, long nowMs) {
        Objects.requireNonNull(session, "session");
        int rawSeat = viewerUuid == null ? -1 : session.seatIndexOf(viewerUuid);
        int viewerSeat = (rawSeat >= 0 && session.isForfeited(rawSeat)) ? -1 : rawSeat;
        int turnSeat = session.currentTurnSeat();
        int turnSec = session.turnRemainingSeconds(nowMs);
        String winnerSummary = session.state() == State.FINISHED ? session.finalSummaryLine() : "";
        List<String> log = session.lastEvent().isBlank() ? List.of() : List.of(session.lastEvent());
        List<SeatPlayer> players = session.seats();

        switch (session.gameType()) {
            case UNO -> {
                UnoEngine uno = session.unoEngine();
                if (uno == null) {
                    return emptyTableView("UNO", "LOBBY", viewerSeat, players, log, winnerSummary);
                }
                String phase = switch (uno.phase()) {
                    case PICK_WILD_COLOR -> "PICK_WILD_COLOR";
                    case PICK_SWAP_TARGET -> "PICK_SWAP_TARGET";
                    case FINISHED -> "FINISHED";
                    case PLAYING -> "PLAYING";
                };
                if (session.state() == State.FINISHED) {
                    phase = "FINISHED";
                }
                List<String> viewerHand = viewerSeat >= 0
                        ? uno.hand(viewerSeat).stream().map(UnoCard::code).toList()
                        : List.of();
                List<Integer> playable = (viewerSeat >= 0 && uno.phase() == UnoEngine.Phase.PLAYING)
                        ? uno.legalCardIndices(viewerSeat)
                        : List.of();
                boolean canDraw = viewerSeat >= 0
                        && uno.phase() == UnoEngine.Phase.PLAYING
                        && uno.currentSeat() == viewerSeat;
                boolean canCallUno = false;
                if (viewerSeat >= 0 && uno.phase() != UnoEngine.Phase.FINISHED) {
                    int sz = uno.handSize(viewerSeat);
                    boolean pre = sz == 2 && uno.currentSeat() == viewerSeat && !uno.isUnoDeclared(viewerSeat);
                    boolean post = sz == 1 && !uno.isUnoDeclared(viewerSeat);
                    canCallUno = pre || post;
                }
                int catchSeat = -1;
                if (viewerSeat >= 0 && uno.phase() != UnoEngine.Phase.FINISHED) {
                    for (int i = 0; i < players.size(); i++) {
                        if (i != viewerSeat && uno.isUnoVulnerable(i)) {
                            catchSeat = i;
                            break;
                        }
                    }
                }
                List<SeatView> seatViews = new ArrayList<>(players.size());
                for (int i = 0; i < players.size(); i++) {
                    SeatPlayer sp = players.get(i);
                    boolean fin = uno.isFinished() && uno.winnerSeat() == i;
                    seatViews.add(new SeatView(
                            i,
                            sp.name(),
                            sp.bot(),
                            i == viewerSeat,
                            uno.handSize(i),
                            0L,
                            0L,
                            session.isForfeited(i),
                            false,
                            fin,
                            fin ? 1 : 0,
                            fin ? "1位" : "",
                            0,
                            uno.isUnoDeclared(i),
                            !sp.bot() && session.isDisconnected(sp.id()),
                            uno.isUnoVulnerable(i) ? "UNO忘れ!" : "",
                            List.of()));
                }
                return new TableView(
                        "UNO", phase, 1, uno.direction(), turnSeat, viewerSeat, turnSec,
                        uno.activeColor().name(), uno.pendingDrawCount(), false, false, "",
                        uno.drawPileSize(), List.of(uno.topDiscard().code()), List.of(),
                        viewerHand, playable, false, canDraw, canCallUno, catchSeat,
                        false, -1, 0, 0L, 0L, 0L, 0L, 0, "",
                        false, false, false, false, false, false,
                        seatViews, log, winnerSummary);
            }
            case DAIFUGO -> {
                DaifugoEngine df = session.daifugoEngine();
                if (df == null) {
                    return emptyTableView("DAIFUGO", "LOBBY", viewerSeat, players, log, winnerSummary);
                }
                String phase = (df.isFinished() || session.state() == State.FINISHED) ? "FINISHED" : "PLAYING";
                List<String> viewerHand = viewerSeat >= 0
                        ? df.hand(viewerSeat).stream().map(PlayingCard::code).toList()
                        : List.of();
                List<Integer> playable = (viewerSeat >= 0 && !df.isFinished() && df.currentSeat() == viewerSeat)
                        ? List.copyOf(df.legalSingleOrComboStarterIndices(viewerSeat))
                        : List.of();
                boolean canPass = viewerSeat >= 0 && !df.isFinished() && df.currentSeat() == viewerSeat
                        && df.fieldComboType() != null;
                StringBuilder shibariStr = new StringBuilder();
                for (Suit s : df.lockedSuits()) {
                    shibariStr.append(s.code());
                }
                List<String> center = df.fieldCards().stream().map(PlayingCard::code).toList();
                List<Integer> rankings = df.rankings();
                List<SeatView> seatViews = new ArrayList<>(players.size());
                for (int i = 0; i < players.size(); i++) {
                    SeatPlayer sp = players.get(i);
                    boolean fin = df.isSeatFinished(i);
                    int rank = fin ? (rankings.indexOf(i) + 1) : 0;
                    String badge = (fin || df.isFinished()) ? df.rankTitle(i) : "";
                    seatViews.add(new SeatView(
                            i, sp.name(), sp.bot(), i == viewerSeat, df.handSize(i),
                            0L, 0L, session.isForfeited(i), false, fin, rank, badge,
                            0, false, !sp.bot() && session.isDisconnected(sp.id()), "", List.of()));
                }
                return new TableView(
                        "DAIFUGO", phase, 1, 1, turnSeat, viewerSeat, turnSec,
                        "", 0, df.isRevolutionActive(), df.isShibariActive(), shibariStr.toString(),
                        0, center, List.of(), viewerHand, playable, canPass, false, false, -1,
                        false, -1, 0, 0L, 0L, 0L, 0L, 0, "",
                        false, false, false, false, false, false,
                        seatViews, log, winnerSummary);
            }
            case OLD_MAID -> {
                OldMaidEngine om = session.oldMaidEngine();
                if (om == null) {
                    return emptyTableView("OLD_MAID", "LOBBY", viewerSeat, players, log, winnerSummary);
                }
                String phase = (om.isFinished() || session.state() == State.FINISHED) ? "FINISHED" : "PLAYING";
                List<String> viewerHand = viewerSeat >= 0
                        ? om.hand(viewerSeat).stream().map(PlayingCard::code).toList()
                        : List.of();
                int pickTarget = (viewerSeat >= 0 && !om.isFinished() && om.currentSeat() == viewerSeat)
                        ? om.targetSeat()
                        : -1;
                int pickCount = pickTarget >= 0 ? om.handSize(pickTarget) : 0;
                List<String> center = om.lastDroppedPair().stream().map(PlayingCard::code).toList();
                List<Integer> finishOrder = om.finishOrder();
                List<SeatView> seatViews = new ArrayList<>(players.size());
                for (int i = 0; i < players.size(); i++) {
                    SeatPlayer sp = players.get(i);
                    boolean fin = om.isSeatFinished(i);
                    int idx = finishOrder.indexOf(i);
                    int rank = idx >= 0 ? idx + 1 : 0;
                    String badge = fin ? om.rankLabel(i) : "";
                    seatViews.add(new SeatView(
                            i, sp.name(), sp.bot(), i == viewerSeat, om.handSize(i),
                            0L, 0L, session.isForfeited(i), false, fin, rank, badge,
                            0, false, !sp.bot() && session.isDisconnected(sp.id()), "", List.of()));
                }
                return new TableView(
                        "OLD_MAID", phase, 1, 1, turnSeat, viewerSeat, turnSec,
                        "", 0, false, false, "", 0, center, List.of(), viewerHand, List.of(),
                        false, false, false, -1, false, pickTarget, pickCount,
                        0L, 0L, 0L, 0L, 0, "",
                        false, false, false, false, false, false,
                        seatViews, log, winnerSummary);
            }
            case SEVENS -> {
                SevensEngine sv = session.sevensEngine();
                if (sv == null) {
                    return emptyTableView("SEVENS", "LOBBY", viewerSeat, players, log, winnerSummary);
                }
                String phase = (sv.isFinished() || session.state() == State.FINISHED) ? "FINISHED" : "PLAYING";
                List<String> board = new ArrayList<>(52);
                for (Suit s : Suit.values()) {
                    for (int v = 1; v <= 13; v++) {
                        if (sv.isOnBoard(s, v)) {
                            board.add("" + s.code() + sevensRankCode(v));
                        }
                    }
                }
                List<String> viewerHand = viewerSeat >= 0
                        ? sv.hand(viewerSeat).stream().map(PlayingCard::code).toList()
                        : List.of();
                List<Integer> playable = (viewerSeat >= 0 && !sv.isFinished() && sv.currentSeat() == viewerSeat)
                        ? sv.legalCardIndices(viewerSeat)
                        : List.of();
                boolean canPass = viewerSeat >= 0 && !sv.isFinished() && sv.currentSeat() == viewerSeat;
                List<Integer> rankings = sv.rankings();
                List<SeatView> seatViews = new ArrayList<>(players.size());
                for (int i = 0; i < players.size(); i++) {
                    SeatPlayer sp = players.get(i);
                    boolean fin = sv.isSeatFinished(i);
                    int idx = rankings.indexOf(i);
                    int rank = idx >= 0 ? idx + 1 : 0;
                    String badge = sv.isBursted(i) ? "ドボン" : (fin && rank > 0 ? rank + "位" : "");
                    seatViews.add(new SeatView(
                            i, sp.name(), sp.bot(), i == viewerSeat, sv.handSize(i),
                            0L, 0L, session.isForfeited(i) || sv.isBursted(i), false, fin, rank, badge,
                            sv.passesUsed(i), false, !sp.bot() && session.isDisconnected(sp.id()), "", List.of()));
                }
                return new TableView(
                        "SEVENS", phase, 1, 1, turnSeat, viewerSeat, turnSec,
                        "", 0, false, false, "", 0, List.of(), board, viewerHand, playable,
                        canPass, false, false, -1, false, -1, 0,
                        0L, 0L, 0L, 0L, 0, "",
                        false, false, false, false, false, false,
                        seatViews, log, winnerSummary);
            }
            case SPEED -> {
                SpeedEngine sp = session.speedEngine();
                if (sp == null) {
                    return emptyTableView("SPEED", "LOBBY", viewerSeat, players, log, winnerSummary);
                }
                String phase = (sp.isFinished() || session.state() == State.FINISHED) ? "FINISHED" : "PLAYING";
                List<String> viewerHand = new ArrayList<>(SpeedEngine.HAND_SLOTS);
                List<Integer> playable = new ArrayList<>();
                if (viewerSeat >= 0) {
                    List<PlayingCard> slots = sp.handSlots(viewerSeat);
                    for (int idx = 0; idx < slots.size(); idx++) {
                        PlayingCard c = slots.get(idx);
                        viewerHand.add(c == null ? "BACK" : c.code());
                        if (!sp.isFinished() && (sp.canPlay(viewerSeat, idx, 0) || sp.canPlay(viewerSeat, idx, 1))) {
                            playable.add(idx);
                        }
                    }
                }
                List<String> center = List.of(sp.centerTop(0).code(), sp.centerTop(1).code());
                boolean canFlip = viewerSeat >= 0 && !sp.isFinished() && !sp.isFlipReady(viewerSeat);
                List<SeatView> seatViews = new ArrayList<>(players.size());
                for (int i = 0; i < players.size(); i++) {
                    SeatPlayer spl = players.get(i);
                    boolean fin = sp.isFinished() && sp.winnerSeat() == i;
                    seatViews.add(new SeatView(
                            i, spl.name(), spl.bot(), i == viewerSeat, sp.remainingCards(i),
                            0L, 0L, session.isForfeited(i), false, fin, fin ? 1 : 0, fin ? "勝利" : "",
                            0, false, !spl.bot() && session.isDisconnected(spl.id()),
                            sp.isFlipReady(i) ? "せーの!待機" : "", List.of()));
                }
                return new TableView(
                        "SPEED", phase, 1, 1, -1, viewerSeat, 0,
                        "", 0, false, false, "", viewerSeat >= 0 ? sp.personalDeckSize(viewerSeat) : 0,
                        center, List.of(), viewerHand, playable, false, false, false, -1,
                        canFlip, -1, 0, 0L, 0L, 0L, 0L, 0, "",
                        false, false, false, false, false, false,
                        seatViews, log, winnerSummary);
            }
            case TEXAS_HOLDEM -> {
                TexasHoldemEngine th = session.holdemEngine();
                if (th == null) {
                    return emptyTableView("POKER", "LOBBY", viewerSeat, players, log, winnerSummary);
                }
                boolean isShowdown = th.street() == TexasHoldemEngine.Street.SHOWDOWN;
                boolean handOver = th.phase() == TexasHoldemEngine.Phase.HAND_OVER;
                String phase;
                if (th.phase() == TexasHoldemEngine.Phase.MATCH_OVER || session.state() == State.FINISHED) {
                    phase = "FINISHED";
                } else if (handOver) {
                    // HAND_OVER is where a seated player may personally cash out
                    // (「精算して離席」); the client requires this exact phase string.
                    phase = "HAND_OVER";
                } else if (isShowdown) {
                    phase = "SHOWDOWN";
                } else {
                    phase = th.street().name();
                }
                List<String> center = th.communityCards().stream().map(PlayingCard::code).toList();
                List<String> viewerHand = (viewerSeat >= 0 && !th.isEliminated(viewerSeat))
                        ? th.holeCards(viewerSeat).stream().map(PlayingCard::code).toList()
                        : List.of();

                String viewerRankJp = "";
                if (viewerSeat >= 0 && !th.isEliminated(viewerSeat) && !th.isFolded(viewerSeat)) {
                    TexasHoldemEngine.EvaluatedHand shown = th.showdownHands().get(viewerSeat);
                    if (shown != null) {
                        viewerRankJp = shown.jpName();
                    } else if (th.holeCards(viewerSeat).size() == 2 && th.communityCards().size() >= 3) {
                        List<PlayingCard> cards = new ArrayList<>(7);
                        cards.addAll(th.holeCards(viewerSeat));
                        cards.addAll(th.communityCards());
                        viewerRankJp = TexasHoldemEngine.HandEvaluator.evaluate(cards).jpName();
                    }
                }

                long potChips = th.phase() == TexasHoldemEngine.Phase.BETTING
                        ? th.totalPot()
                        : th.lastPotResults().stream().mapToLong(TexasHoldemEngine.PotPayout::amount).sum();

                boolean canCheck = viewerSeat >= 0 && th.canCheck(viewerSeat);
                boolean canCall = viewerSeat >= 0 && th.canCall(viewerSeat);
                boolean canRaise = viewerSeat >= 0 && th.canRaise(viewerSeat);
                boolean canFold = viewerSeat >= 0
                        && th.phase() == TexasHoldemEngine.Phase.BETTING
                        && th.currentSeat() == viewerSeat;
                boolean canAllIn = canFold && th.chips(viewerSeat) > 0L;
                boolean canNextHand = viewerSeat >= 0
                        && th.phase() == TexasHoldemEngine.Phase.HAND_OVER
                        && session.state() == State.PLAYING;

                List<SeatView> seatViews = new ArrayList<>(players.size());
                for (int i = 0; i < players.size(); i++) {
                    SeatPlayer sp = players.get(i);
                    boolean folded = th.isFolded(i);
                    boolean elim = th.isEliminated(i);
                    boolean showdownReveal = (isShowdown || handOver) && !folded && !elim
                            && th.showdownHands().containsKey(i);
                    List<String> revealed = showdownReveal
                            ? th.holeCards(i).stream().map(PlayingCard::code).toList()
                            : List.of();
                    String badge = showdownReveal ? th.showdownHands().get(i).jpName() : "";
                    boolean handWin = isHandWinnerSeat(th, i);
                    String actionTxt = elim ? "脱落" : (folded ? "FOLD" : (th.isAllIn(i) ? "ALL-IN" : ""));
                    seatViews.add(new SeatView(
                            i,
                            sp.name(),
                            sp.bot(),
                            i == viewerSeat,
                            (folded || elim) ? 0 : th.holeCards(i).size(),
                            th.chips(i),
                            th.streetBet(i),
                            folded,
                            th.isAllIn(i),
                            handWin,
                            handWin ? 1 : 0,
                            badge,
                            0,
                            false,
                            !sp.bot() && session.isDisconnected(sp.id()),
                            actionTxt,
                            revealed));
                }
                return new TableView(
                        "POKER", phase, th.handNumber(), 1, turnSeat, viewerSeat, turnSec,
                        "", 0, false, false, "", 0, center, List.of(), viewerHand, List.of(),
                        false, false, false, -1, false, -1, 0,
                        potChips,
                        th.currentHighestBet(),
                        viewerSeat >= 0 ? th.minRaiseTo(viewerSeat) : th.config().bigBlind(),
                        viewerSeat >= 0 ? th.toCall(viewerSeat) : 0L,
                        th.dealerSeat(),
                        viewerRankJp,
                        canCheck, canCall, canRaise, canFold, canAllIn, canNextHand,
                        seatViews, log, winnerSummary);
            }
        }
        return emptyTableView("UNKNOWN", "LOBBY", viewerSeat, players, log, winnerSummary);
    }

    private static TableView emptyTableView(
            String gameType,
            String phase,
            int viewerSeat,
            List<SeatPlayer> players,
            List<String> log,
            String winnerSummary) {
        List<SeatView> seats = new ArrayList<>(players.size());
        for (int i = 0; i < players.size(); i++) {
            SeatPlayer sp = players.get(i);
            seats.add(new SeatView(
                    i, sp.name(), sp.bot(), i == viewerSeat, 0, 0L, 0L, false, false, false,
                    0, "", 0, false, false, "", List.of()));
        }
        return new TableView(
                gameType, phase, 0, 1, -1, viewerSeat, 0, "", 0, false, false, "", 0,
                List.of(), List.of(), List.of(), List.of(), false, false, false, -1, false,
                -1, 0, 0L, 0L, 0L, 0L, 0, "", false, false, false, false, false, false,
                seats, log, winnerSummary);
    }

    private static boolean isHandWinnerSeat(TexasHoldemEngine th, int seat) {
        for (TexasHoldemEngine.PotPayout p : th.lastPotResults()) {
            if (p.winnerSeats().contains(seat)) {
                return true;
            }
        }
        return false;
    }

    private static String sevensRankCode(int v) {
        return switch (v) {
            case 1 -> "A";
            case 10 -> "T";
            case 11 -> "J";
            case 12 -> "Q";
            case 13 -> "K";
            default -> Integer.toString(v);
        };
    }

    private void refreshBalanceAndStatsAsync(Player player, String pushInstallId) {
        UUID playerId = player.getUniqueId();
        record BalanceStats(long balance, List<StatRow> stats) {}
        db.callAsync(() -> {
                    long balance = economy.getBalanceMinor(playerId);
                    List<StatRow> stats = defaultEmptyStats();
                    try {
                        StatsRecord rec = db.getStats(playerId).orElse(null);
                        if (rec != null) {
                            stats = buildStatRows(rec);
                        }
                    } catch (IOException ignored) {
                    }
                    return new BalanceStats(balance, stats);
                })
                .whenComplete((result, ex) -> {
                    if (!plugin.isEnabled() || result == null) {
                        return;
                    }
                    cachedBalanceByPlayer.put(playerId, result.balance());
                    cachedStatsByPlayer.put(playerId, result.stats());
                    if (pushInstallId != null && Bukkit.getServer() != null) {
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            if (!plugin.isEnabled()) {
                                return;
                            }
                            Player online = Bukkit.getPlayer(playerId);
                            if (online == null || !online.isOnline()
                                    || !"LAUNCHER".equals(openScreenKindByPlayer.get(playerId))) {
                                return;
                            }
                            LauncherDraft draft = draftsByPlayer.get(playerId);
                            if (draft == null || !pushInstallId.equals(draft.openInstallId)) {
                                return;
                            }
                            if (installationManager == null) {
                                return;
                            }
                            InstallationRecord inst = installationManager.get(pushInstallId).orElse(null);
                            if (inst == null || !isSameWorld(playerWorldName(online), inst.world())) {
                                return;
                            }
                            pushLauncherSnapshot(online, inst, draft, "", "", false);
                        });
                    }
                });
    }

    public static List<StatRow> buildStatRows(StatsRecord s) {
        if (s == null) {
            return defaultEmptyStats();
        }
        return List.of(
                new StatRow("ビリヤード勝/戦", s.billiardsWins() + "勝 / " + s.billiardsGames() + "戦"),
                new StatRow("8B / 9B / ランアウト", s.billiards8BallWins() + " / " + s.billiards9BallWins() + " / " + s.billiardsRunouts()),
                new StatRow("ダーツ勝/戦", s.dartsWins() + "勝 / " + s.dartsGames() + "戦"),
                new StatRow("ダーツ最高CU / 180", s.dartsBestCountup() + "点 / " + s.darts180Count() + "回"),
                new StatRow("ダーツBull回数", s.dartsBullsCount() + "回"),
                new StatRow("総賭け収支", formatSignedCoins(s.wagerNetMinor())),
                new StatRow("カード総プレイ数", s.cardGamesPlayed() + "戦"),
                new StatRow("UNO 勝利", s.unoWins() + "勝"),
                new StatRow("大富豪 勝利", s.daifugoWins() + "勝"),
                new StatRow("ババ抜き / 7並べ", s.oldMaidWins() + "勝 / " + s.sevensWins() + "勝"),
                new StatRow("スピード 勝利", s.speedWins() + "勝"),
                new StatRow("ポーカー優勝 (ハンド勝)", s.pokerWins() + "勝 (" + s.pokerHandsWon() + ")"),
                new StatRow("ルーレット勝/回転", s.rouletteWins() + "勝 / " + s.rouletteSpins() + "回"),
                new StatRow("ルーレット最高配当 / 収支", LoungeTexts.formatCoins(s.rouletteBestPayoutMinor()) + " / " + formatSignedCoins(s.rouletteNetMinor())),
                new StatRow("ブラックジャック勝/ハンド", s.blackjackWins() + "勝 / " + s.blackjackHands() + "ハンド (BJ:" + s.blackjackNaturals() + "回)"),
                new StatRow("コイントス勝/戦", s.cointossWins() + "勝 / " + s.cointossGames() + "戦"),
                new StatRow("チンチロ勝/戦", s.chinchiroWins() + "勝 / " + s.chinchiroGames() + "戦"),
                new StatRow("フグ人生ゲーム勝/戦", s.lifegameWins() + "勝 / " + s.lifegameGames() + "戦"),
                new StatRow("人生ゲーム最高資産 / 収支",
                        "$" + String.format(Locale.US, "%,d", s.lifegameBestAsset())
                                + " / " + formatSignedCoins(s.lifegameNetMinor())));
    }

    private static List<StatRow> defaultEmptyStats() {
        return List.of(
                new StatRow("ビリヤード勝/戦", "0勝 / 0戦"),
                new StatRow("ダーツ勝/戦", "0勝 / 0戦"),
                new StatRow("カード総プレイ数", "0戦"),
                new StatRow("ポーカー優勝", "0勝"),
                new StatRow("ルーレット勝/回転", "0勝 / 0回"),
                new StatRow("ブラックジャック勝/ハンド", "0勝 / 0ハンド (BJ:0回)"),
                new StatRow("コイントス勝/戦", "0勝 / 0戦"),
                new StatRow("チンチロ勝/戦", "0勝 / 0戦"),
                new StatRow("フグ人生ゲーム勝/戦", "0勝 / 0戦"));
    }

    private static String formatSignedCoins(long minor) {
        return (minor > 0L ? "+" : "") + LoungeTexts.formatCoins(minor);
    }

    private void sendSnapshot(Player player, LoungeWireSnapshot snapshot) {
        if (player == null || !player.isOnline()) {
            return;
        }
        try {
            byte[] payload = LoungeWireCodec.encodeSnapshotS2C(snapshot);
            player.sendPluginMessage(plugin, LoungeWireCodec.S2C_CHANNEL, payload);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "lounge_s2c send skipped for " + player.getName(), ex);
        }
    }

    private int nextOrCurrentSeq(UUID playerId, boolean bump) {
        AtomicInteger counter = bannerSeqByPlayer.computeIfAbsent(playerId, k -> new AtomicInteger(0));
        return bump ? counter.incrementAndGet() : counter.get();
    }

    private boolean isSeatedAt(UUID playerId, String installId) {
        if (installId.equals(billiardManager.activeInstallIdForPlayer(playerId))) {
            return true;
        }
        if (installId.equals(dartManager.activeInstallIdForPlayer(playerId))) {
            return true;
        }
        if (installId.equals(cardGameManager.activeInstallIdForPlayer(playerId))) {
            return true;
        }
        if (rouletteManager != null && installId.equals(rouletteManager.activeInstallIdForPlayer(playerId))) {
            return true;
        }
        if (blackjackManager != null
                && installId.equals(blackjackManager.activeInstallIdForPlayer(playerId))) {
            return true;
        }
        return lifeGameManager != null
                && installId.equals(lifeGameManager.activeInstallIdForPlayer(playerId));
    }

    private static boolean isWithinDistance(Player player, InstallationRecord rec, double maxDist) {
        Location loc = player.getLocation();
        if (loc.getWorld() == null || !loc.getWorld().getName().equals(rec.world())) {
            return false;
        }
        Vec3 center = LoungeInstallationManager.centerFor(rec);
        double dx = loc.getX() - center.x();
        double dy = loc.getY() - center.y();
        double dz = loc.getZ() - center.z();
        return dx * dx + dy * dy + dz * dz <= maxDist * maxDist;
    }

    private static String inferEventKind(CardGameSession session) {
        if (session.state() == State.FINISHED) {
            return "WIN";
        }
        String ev = session.lastEvent();
        if (session.gameType() == CardGameType.TEXAS_HOLDEM) {
            TexasHoldemEngine th = session.holdemEngine();
            if (th != null && th.isHandOver()) {
                return "HAND_WIN";
            }
            if (ev.contains("オールイン")) return "POKER_ALL_IN";
            if (ev.contains("レイズ") || ev.contains("ベット")) return "POKER_RAISE";
            if (ev.contains("コール")) return "POKER_CALL";
            return "DEAL";
        }
        if (ev.contains("UNO!")) return "UNO_CALL";
        if (ev.contains("革命")) return "REVOLUTION";
        if (ev.contains("8切り")) return "EIGHT_CLEAR";
        if (ev.contains("引きました")) return "DRAW_CARD";
        return "PLAY_CARD";
    }

    private static String normalizeTab(String raw) {
        if (raw == null) return "PLAY";
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "CUSTOM", "STATS" -> raw.trim().toUpperCase(Locale.ROOT);
            default -> "PLAY";
        };
    }

    private static String normalizeBotDiff(String raw) {
        if (raw == null) return "NORMAL";
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "EASY", "HARD" -> raw.trim().toUpperCase(Locale.ROOT);
            default -> "NORMAL";
        };
    }

    private static BotDifficulty parseBotDifficulty(String raw) {
        return switch (normalizeBotDiff(raw)) {
            case "EASY" -> BotDifficulty.EASY;
            case "HARD" -> BotDifficulty.HARD;
            default -> BotDifficulty.NORMAL;
        };
    }

    private static void applySelectedGame(LauncherDraft draft, LoungeType ftype, String rawGame) {
        String g = rawGame == null ? "" : rawGame.trim().toUpperCase(Locale.ROOT);
        switch (ftype) {
            case BILLIARDS -> draft.selectedGame = switch (g) {
                case "NINE_BALL", "9BALL", "9" -> "NINE_BALL";
                case "PRACTICE", "FREE" -> "PRACTICE";
                default -> "EIGHT_BALL";
            };
            case DARTS -> {
                switch (g) {
                    case "X01_501_DO", "501_DO" -> {
                        draft.selectedGame = "X01_501_DO";
                        draft.ruleToggle1 = true;
                    }
                    case "X01_501", "501" -> {
                        draft.selectedGame = "X01_501";
                        draft.ruleToggle1 = false;
                    }
                    case "X01_301", "301" -> draft.selectedGame = "X01_301";
                    case "COUNT_UP", "COUNTUP", "CU" -> draft.selectedGame = "COUNT_UP";
                    case "CRICKET" -> draft.selectedGame = "CRICKET";
                    default -> draft.selectedGame = "X01_501_DO";
                }
            }
            case POKER_TABLE -> draft.selectedGame = "TEXAS_HOLDEM";
            case CARD_TABLE -> {
                draft.selectedGame = switch (g) {
                    case "DAIFUGO" -> "DAIFUGO";
                    case "OLD_MAID" -> "OLD_MAID";
                    case "SEVENS" -> "SEVENS";
                    case "SPEED" -> "SPEED";
                    default -> "UNO";
                };
                if ("SPEED".equals(draft.selectedGame)) {
                    draft.maxPlayers = 2;
                    draft.botCount = 1;
                }
            }
            case ROULETTE_TABLE -> {
                if ("ROULETTE_PRACTICE".equals(g) || "PRACTICE".equals(g)) {
                    draft.selectedGame = "ROULETTE_PRACTICE";
                    draft.ruleToggle1 = true;
                } else {
                    draft.selectedGame = "ROULETTE_REAL";
                    draft.ruleToggle1 = false;
                }
            }
            case BLACKJACK_TABLE -> {
                draft.selectedGame = "BLACKJACK";
                draft.maxPlayers = 5;
            }
            case LIFE_GAME_TABLE -> {
                draft.selectedGame = "LIFE_GAME";
                draft.maxPlayers = 6;
            }
        }
    }

    static int maxPlayersCap(LoungeType ftype, String selectedGame) {
        if ("SPEED".equalsIgnoreCase(selectedGame) || ftype == LoungeType.BILLIARDS) {
            return 2;
        }
        return ftype == LoungeType.DARTS ? 4 : 6;
    }

    static long sanitizePokerSmallBlind(long raw) {
        return (raw == 10L || raw == 50L || raw == 250L) ? raw : 10L;
    }

    static long sanitizePokerBuyIn(long rawBuyIn, long smallBlind) {
        long sb = sanitizePokerSmallBlind(smallBlind);
        long bb = sb * 2L;
        long base = (rawBuyIn == 1_000L || rawBuyIn == 5_000L || rawBuyIn == 10_000L)
                ? rawBuyIn
                : (rawBuyIn >= 10_000L ? 10_000L : (rawBuyIn >= 5_000L ? 5_000L : 1_000L));
        return Math.max(base, bb * 10L);
    }

    static HoldemConfig buildHoldemConfig(long smallBlind, long buyIn) {
        long sb = sanitizePokerSmallBlind(smallBlind);
        long bb = sb * 2L;
        long stack = sanitizePokerBuyIn(buyIn, sb);
        return new HoldemConfig(sb, bb, stack);
    }

    private static BilliardRules.Mode parseBilliardMode(String selectedGame) {
        return switch (selectedGame == null ? "" : selectedGame.toUpperCase(Locale.ROOT)) {
            case "NINE_BALL" -> BilliardRules.Mode.NINE_BALL;
            case "PRACTICE" -> BilliardRules.Mode.PRACTICE;
            default -> BilliardRules.Mode.EIGHT_BALL;
        };
    }

    private static DartRules.Mode parseDartMode(String selectedGame) {
        return switch (selectedGame == null ? "" : selectedGame.toUpperCase(Locale.ROOT)) {
            case "X01_301", "301" -> DartRules.Mode.X01_301;
            case "COUNT_UP" -> DartRules.Mode.COUNT_UP;
            case "CRICKET" -> DartRules.Mode.CRICKET;
            default -> DartRules.Mode.X01_501;
        };
    }

    private static CardGameType parseCardGameType(String selectedGame) {
        return switch (selectedGame == null ? "" : selectedGame.toUpperCase(Locale.ROOT)) {
            case "DAIFUGO" -> CardGameType.DAIFUGO;
            case "OLD_MAID" -> CardGameType.OLD_MAID;
            case "SEVENS" -> CardGameType.SEVENS;
            case "SPEED" -> CardGameType.SPEED;
            default -> CardGameType.UNO;
        };
    }

    private static UnoColor parseUnoColor(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "R", "RED" -> UnoColor.RED;
            case "B", "BLUE" -> UnoColor.BLUE;
            case "G", "GREEN" -> UnoColor.GREEN;
            case "Y", "YELLOW" -> UnoColor.YELLOW;
            default -> null;
        };
    }
}
