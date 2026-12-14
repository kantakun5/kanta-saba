package dev.fugu.lounge.cards;

import dev.fugu.lounge.cards.CardGameSession.State;
import dev.fugu.lounge.cards.CardModels.BotDifficulty;
import dev.fugu.lounge.cards.CardModels.CardGameType;
import dev.fugu.lounge.cards.CardModels.PlayingCard;
import dev.fugu.lounge.cards.CardModels.SeatPlayer;
import dev.fugu.lounge.cards.CardModels.Suit;
import dev.fugu.lounge.cards.CardModels.UnoCard;
import dev.fugu.lounge.cards.CardModels.UnoColor;
import dev.fugu.lounge.cards.DaifugoEngine.DaifugoRulesConfig;
import dev.fugu.lounge.cards.TexasHoldemEngine.HoldemConfig;
import dev.fugu.lounge.cards.UnoEngine.UnoRulesConfig;
import dev.fugu.lounge.LoungeParticipationRegistry;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.economy.WagerEscrowCoordinator;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Coordinates card table and poker table 3D visuals, lobbies, AI bots (always 0-coin stakes),
 * turn timers, multi-player P2P wager escrow, vanilla chat fallback, and Companion snapshot hooks.
 */
public final class CardGameManager {
    private final JavaPlugin plugin;
    private volatile LoungeConfig config;
    private final LoungeDatabase db;
    private final WagerEscrowCoordinator escrow;
    private final Random rng;

    private final Map<String, CardTableVisuals> cardVisualsByInstall = new HashMap<>();
    private final Map<String, PokerTableVisuals> pokerVisualsByInstall = new HashMap<>();
    private final Map<String, CardGameSession> sessionsByInstall = new HashMap<>();
    private final Map<UUID, String> playerToInstall = new HashMap<>();
    private final Set<UUID> lockingPlayers = ConcurrentHashMap.newKeySet();

    private volatile LoungeParticipationRegistry participationRegistry;
    private volatile Predicate<UUID> externalMatchCheck = uuid -> false;
    private volatile BiConsumer<UUID, String> snapshotListener = (uuid, installId) -> {};
    private volatile boolean hasSnapshotListener = false;
    private volatile boolean shuttingDown = false;

    public CardGameManager(
            JavaPlugin plugin, LoungeConfig config, LoungeDatabase db, WagerEscrowCoordinator escrow) {
        this(plugin, config, db, escrow, new Random());
    }

    public CardGameManager(
            JavaPlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            WagerEscrowCoordinator escrow,
            Random rng) {
        this.plugin = plugin;
        this.config = Objects.requireNonNull(config, "config");
        this.db = Objects.requireNonNull(db, "db");
        this.escrow = Objects.requireNonNull(escrow, "escrow");
        this.rng = Objects.requireNonNull(rng, "rng");
    }

    // ---- Visual Lifecycle ----

    public void spawnVisuals(InstallationRecord rec) {
        Objects.requireNonNull(rec, "rec");
        if (rec.type() == LoungeType.CARD_TABLE) {
            CardTableVisuals existing = cardVisualsByInstall.remove(rec.id());
            if (existing != null) {
                existing.despawn();
            }
            CardTableVisuals vis = new CardTableVisuals(rec);
            CardGameSession session = sessionsByInstall.get(rec.id());
            vis.spawnAll(session != null ? statusComponent(session) : idleStatusComponent(rec.type()));
            if (session != null) {
                syncTableProps(session);
            } else {
                vis.syncProps(CardGameType.DAIFUGO, true, null);
            }
            cardVisualsByInstall.put(rec.id(), vis);
        } else if (rec.type() == LoungeType.POKER_TABLE) {
            PokerTableVisuals existing = pokerVisualsByInstall.remove(rec.id());
            if (existing != null) {
                existing.despawn();
            }
            PokerTableVisuals vis = new PokerTableVisuals(rec);
            CardGameSession session = sessionsByInstall.get(rec.id());
            vis.spawnAll(session != null ? statusComponent(session) : idleStatusComponent(rec.type()));
            if (session != null) {
                syncTableProps(session);
            }
            pokerVisualsByInstall.put(rec.id(), vis);
        }
    }

    public void despawnVisuals(String installId) {
        if (installId == null) {
            return;
        }
        CardGameSession session = sessionsByInstall.remove(installId);
        if (session != null) {
            cleanupPlayerMappings(session);
            if (session.isWagerLocked() && session.stakeMinor() > 0L && session.markEscrowSettled()) {
                escrow.cancelAndReleaseGroup(session.matchId(), System.currentTimeMillis());
            }
            notifyHumans(session, "§e[カード] テーブルが撤去されたためゲームを終了しました。");
        }
        CardTableVisuals cardVis = cardVisualsByInstall.remove(installId);
        if (cardVis != null) {
            cardVis.despawn();
        }
        PokerTableVisuals pokerVis = pokerVisualsByInstall.remove(installId);
        if (pokerVis != null) {
            pokerVis.despawn();
        }
    }

    public void refreshVisuals(InstallationRecord rec) {
        Objects.requireNonNull(rec, "rec");
        CardGameSession session = sessionsByInstall.get(rec.id());
        if (session != null) {
            session.setInstallation(rec);
        }
        if (rec.type() == LoungeType.CARD_TABLE) {
            CardTableVisuals vis = cardVisualsByInstall.get(rec.id());
            if (vis == null) {
                spawnVisuals(rec);
                return;
            }
            vis.refresh(rec, session != null ? statusComponent(session) : idleStatusComponent(rec.type()));
            if (session != null) {
                syncTableProps(session);
            } else {
                vis.syncProps(CardGameType.DAIFUGO, true, null);
            }
        } else if (rec.type() == LoungeType.POKER_TABLE) {
            PokerTableVisuals vis = pokerVisualsByInstall.get(rec.id());
            if (vis == null) {
                spawnVisuals(rec);
                return;
            }
            vis.refresh(rec, session != null ? statusComponent(session) : idleStatusComponent(rec.type()));
            if (session != null) {
                syncTableProps(session);
            }
        }
    }

    public boolean hasActiveMatch(String installId) {
        return installId != null && sessionsByInstall.containsKey(installId);
    }

    // ---- Configuration & Cross-Game Isolation ----

    public void setConfig(LoungeConfig newConfig) {
        this.config = Objects.requireNonNull(newConfig, "newConfig");
    }

    public void setExternalMatchCheck(Predicate<UUID> check) {
        this.externalMatchCheck = check == null ? uuid -> false : check;
    }

    /** Wires the single participation registry (Lane 0A); null-safe when unset. */
    public void setParticipationRegistry(LoungeParticipationRegistry registry) {
        this.participationRegistry = registry;
    }

    public LoungeParticipationRegistry participationRegistry() {
        return participationRegistry;
    }

    private LoungeParticipationRegistry.GameKind registryKind(CardGameSession session) {
        return session != null && session.gameType().isPokerTable()
                ? LoungeParticipationRegistry.GameKind.POKER
                : LoungeParticipationRegistry.GameKind.CARDS;
    }

    private void registryReserveLobby(UUID playerId, CardGameSession session) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || playerId == null || session == null) {
            return;
        }
        if (reg.reservationOf(playerId).isEmpty()) {
            reg.tryReserveLobbySeat(playerId, registryKind(session), session.installId(),
                    System.currentTimeMillis());
        }
    }

    /**
     * True when the player's current reservation belongs to this session's
     * table (installId match, and matchId match whenever the reservation
     * carries one). All registry transitions/releases are gated on this so a
     * player who already moved to another table is never polluted or deleted.
     */
    private boolean registryMatches(UUID playerId, CardGameSession session) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || playerId == null || session == null) {
            return false;
        }
        var res = reg.reservationOf(playerId);
        if (res.isEmpty()) {
            return false;
        }
        var r = res.get();
        if (!session.installId().equals(r.installId())) {
            return false;
        }
        return r.matchId() == null || r.matchId().equals(session.matchId());
    }

    private void registryMarkLocking(UUID playerId, CardGameSession session) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || playerId == null) {
            return;
        }
        registryReserveLobby(playerId, session);
        if (registryMatches(playerId, session)) {
            reg.markLockingHold(playerId, System.currentTimeMillis());
        }
    }

    private void registryMarkActive(CardGameSession session) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || session == null) {
            return;
        }
        long now = System.currentTimeMillis();
        for (UUID id : session.humanPlayerIds()) {
            if (reg.reservationOf(id).isEmpty()) {
                reg.tryReserve(id, registryKind(session), session.installId(), session.matchId(),
                        LoungeParticipationRegistry.State.ACTIVE_MATCH, now);
            } else if (registryMatches(id, session)) {
                reg.markActiveMatch(id, session.matchId(), now);
            }
        }
    }

    private void registryMarkSettlement(CardGameSession session) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || session == null) {
            return;
        }
        long now = System.currentTimeMillis();
        for (UUID id : session.humanPlayerIds()) {
            int seat = session.seatIndexOf(id);
            if (seat >= 0 && session.isForfeited(seat)) {
                continue; // departed seats are settled out; never touch their (possibly new) reservation
            }
            if (registryMatches(id, session)) {
                reg.markSettlementPending(id, now);
            }
        }
    }

    private void registryReleaseHuman(UUID playerId, CardGameSession session) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || playerId == null || session == null) {
            return;
        }
        var res = reg.reservationOf(playerId);
        if (res.isPresent() && registryMatches(playerId, session)) {
            reg.release(playerId, res.get().generation());
        }
    }

    private void registryReleaseAll(CardGameSession session) {
        if (session == null) {
            return;
        }
        for (UUID id : session.humanPlayerIds()) {
            registryReleaseHuman(id, session);
        }
    }

    /** Returns LOCKING_HOLD reservations of this session's lobby members to LOBBY_SEATED. */
    private void registryRestoreLobbySeated(CardGameSession session) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || session == null) {
            return;
        }
        long now = System.currentTimeMillis();
        for (UUID id : session.humanPlayerIds()) {
            var res = reg.reservationOf(id);
            if (res.isPresent() && registryMatches(id, session)
                    && res.get().state() == LoungeParticipationRegistry.State.LOCKING_HOLD) {
                reg.transition(id, LoungeParticipationRegistry.State.LOBBY_SEATED, now);
            }
        }
    }

    /** Reconnect within the grace period: restore this table's reservation state. */
    private void registryRestoreOnRejoin(UUID playerId, CardGameSession session) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || playerId == null || session == null || !registryMatches(playerId, session)) {
            return;
        }
        long now = System.currentTimeMillis();
        if (session.state() == State.PLAYING) {
            reg.markActiveMatch(playerId, session.matchId(), now);
        } else if (session.isLockingInProgress()) {
            reg.markLockingHold(playerId, now);
        } else {
            reg.transition(playerId, LoungeParticipationRegistry.State.LOBBY_SEATED, now);
        }
    }

    /**
     * Sets a listener notified with {@code (humanPlayerUuid, installId)} whenever table state changes,
     * enabling immediate Companion FLG1 snapshot delivery.
     */
    public void setSnapshotListener(BiConsumer<UUID, String> listener) {
        this.hasSnapshotListener = listener != null;
        this.snapshotListener = listener == null ? (uuid, id) -> {} : listener;
    }

    /** Strictly inspects CardGameManager's own state only (never delegates to externalMatchCheck). */
    public boolean isPlayerInMatch(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        return playerToInstall.containsKey(playerId) || lockingPlayers.contains(playerId);
    }

    public String activeInstallIdForPlayer(UUID playerId) {
        return playerId == null ? null : playerToInstall.get(playerId);
    }

    public Optional<CardGameSession> sessionForInstall(String installId) {
        return installId == null ? Optional.empty() : Optional.ofNullable(sessionsByInstall.get(installId));
    }

    public Optional<CardGameSession> sessionForPlayer(UUID playerId) {
        String installId = activeInstallIdForPlayer(playerId);
        return installId == null ? Optional.empty() : sessionForInstall(installId);
    }

    // ---- Lobby & Start API ----

    public boolean openLobby(
            InstallationRecord rec, Player host, CardGameType gameType, int maxPlayers, long stakeMinor) {
        return openLobby(rec, host, gameType, maxPlayers, stakeMinor, false, BotDifficulty.NORMAL);
    }

    public boolean openLobby(
            InstallationRecord rec,
            Player host,
            CardGameType gameType,
            int maxPlayers,
            long stakeMinor,
            boolean fillWithBots,
            BotDifficulty botDifficulty) {
        return openLobby(
                rec, host, gameType, maxPlayers, stakeMinor, fillWithBots, botDifficulty, null, null, null);
    }

    public boolean openLobby(
            InstallationRecord rec,
            Player host,
            CardGameType gameType,
            int maxPlayers,
            long stakeMinor,
            boolean fillWithBots,
            BotDifficulty botDifficulty,
            UnoRulesConfig unoRules,
            DaifugoRulesConfig daifugoRules,
            HoldemConfig holdemConfig) {
        Objects.requireNonNull(host, "host");
        return openLobby(
                rec,
                host.getUniqueId(),
                host.getName(),
                gameType,
                maxPlayers,
                stakeMinor,
                fillWithBots,
                botDifficulty,
                unoRules,
                daifugoRules,
                holdemConfig);
    }

    public boolean openLobby(
            InstallationRecord rec,
            UUID hostId,
            String hostName,
            CardGameType gameType,
            int maxPlayers,
            long stakeMinor,
            boolean fillWithBots,
            BotDifficulty botDifficulty) {
        return openLobby(
                rec, hostId, hostName, gameType, maxPlayers, stakeMinor, fillWithBots, botDifficulty, null, null, null);
    }

    public boolean openLobby(
            InstallationRecord rec,
            UUID hostId,
            String hostName,
            CardGameType gameType,
            int maxPlayers,
            long stakeMinor,
            boolean fillWithBots,
            BotDifficulty botDifficulty,
            UnoRulesConfig unoRules,
            DaifugoRulesConfig daifugoRules,
            HoldemConfig holdemConfig) {
        Objects.requireNonNull(rec, "rec");
        Objects.requireNonNull(hostId, "hostId");
        Objects.requireNonNull(gameType, "gameType");
        if (shuttingDown || !isTableCompatible(rec.type(), gameType)) {
            sendMsg(onlinePlayer(hostId), "§c[カード] このテーブルでは " + gameType.displayNameJp() + " をプレイできません。");
            return false;
        }
        if (isPlayerInMatch(hostId) || externalMatchCheck.test(hostId)) {
            sendMsg(onlinePlayer(hostId), "§c[カード] すでに別のゲームに参加中です。先に離脱してください。");
            return false;
        }
        if (hasActiveMatch(rec.id())) {
            sendMsg(onlinePlayer(hostId), "§c[カード] このテーブルは現在使用中です。");
            return false;
        }
        long effectiveStake = fillWithBots ? 0L : Math.max(0L, stakeMinor);
        if (effectiveStake > config.maxWagerMinor()) {
            sendMsg(onlinePlayer(hostId), "§c[カード] 賭け金額が許可上限を超えています。");
            return false;
        }

        CardGameSession session = new CardGameSession(
                UUID.randomUUID(),
                rec,
                gameType,
                State.LOBBY,
                hostId,
                hostName,
                maxPlayers,
                effectiveStake,
                fillWithBots,
                botDifficulty);
        session.setUnoRules(unoRules);
        session.setDaifugoRules(daifugoRules);
        session.setHoldemConfig(holdemConfig);
        sessionsByInstall.put(rec.id(), session);
        playerToInstall.put(hostId, rec.id());
        registryReserveLobby(hostId, session);
        ensureVisualsSpawned(rec);
        updateVisualsAndSnapshots(session);

        String stakeText = effectiveStake > 0L ? LoungeConfig.formatCoins(effectiveStake) + "コイン" : "無料 (0コイン)";
        String botNote = fillWithBots ? " / AI補充ON" : "";
        sendMsg(onlinePlayer(hostId),
                "§e[カード] §f" + gameType.displayNameJp() + " ロビーを開きました (最大" + session.maxSeats()
                        + "人 / 賭け: " + stakeText + botNote + ")。/lounge start で開始できます。");
        return true;
    }

    public boolean joinLobby(String installId, Player player) {
        Objects.requireNonNull(player, "player");
        return joinLobby(installId, player.getUniqueId(), player.getName());
    }

    public boolean joinLobby(String installId, UUID playerId, String playerName) {
        if (shuttingDown || installId == null || playerId == null) {
            return false;
        }
        CardGameSession session = sessionsByInstall.get(installId);
        if (session == null || session.state() != State.LOBBY) {
            sendMsg(onlinePlayer(playerId), "§c[カード] 参加可能なロビーがありません。");
            return false;
        }
        if (session.involvesHuman(playerId)) {
            sendMsg(onlinePlayer(playerId), "§e[カード] すでにロビーに参加しています (" + session.seatCount() + "/" + session.maxSeats() + "人)。");
            return false;
        }
        if (isPlayerInMatch(playerId) || externalMatchCheck.test(playerId)) {
            sendMsg(onlinePlayer(playerId), "§c[カード] すでに別のゲームに参加中です。");
            return false;
        }
        if (session.isLockingInProgress() || session.seatCount() >= session.maxSeats()) {
            sendMsg(onlinePlayer(playerId), "§c[カード] このロビーは満員または開始処理中です。");
            return false;
        }
        if (!session.addHumanSeat(playerId, playerName)) {
            return false;
        }
        playerToInstall.put(playerId, installId);
        registryReserveLobby(playerId, session);
        notifyHumans(session, "§b[カード] §f" + (playerName == null ? "Player" : playerName) + " が参加しました ("
                + session.seatCount() + "/" + session.maxSeats() + "人)。");
        updateVisualsAndSnapshots(session);

        if (!session.fillWithBots() && session.seatCount() >= session.maxSeats()) {
            beginLobbyMatch(session);
        }
        return true;
    }

    public boolean startLobbyNow(String installId, Player host) {
        Objects.requireNonNull(host, "host");
        return startLobbyNow(installId, host.getUniqueId());
    }

    public boolean startLobbyNow(String installId, UUID hostId) {
        if (shuttingDown || installId == null || hostId == null) {
            return false;
        }
        CardGameSession session = sessionsByInstall.get(installId);
        if (session == null || session.state() != State.LOBBY) {
            sendMsg(onlinePlayer(hostId), "§c[カード] 開始可能なロビーがありません。");
            return false;
        }
        if (!hostId.equals(session.hostUuid())) {
            sendMsg(onlinePlayer(hostId), "§c[カード] ホストのみ開始できます。");
            return false;
        }
        if (session.isLockingInProgress()) {
            sendMsg(onlinePlayer(hostId), "§e[カード] 賭け金を確認中です…");
            return false;
        }
        if (session.fillWithBots()) {
            session.fillMissingSeatsWithBots(session.maxSeats());
        }
        if (session.seatCount() < session.gameType().minPlayers()) {
            sendMsg(onlinePlayer(hostId), "§c[カード] 最低 " + session.gameType().minPlayers() + " 人必要です。");
            return false;
        }
        beginLobbyMatch(session);
        return true;
    }

    public boolean startSoloWithBots(
            InstallationRecord rec, Player player, CardGameType gameType, int botCount, BotDifficulty difficulty) {
        return startSoloWithBots(rec, player, gameType, botCount, difficulty, null, null, null);
    }

    public boolean startSoloWithBots(
            InstallationRecord rec,
            Player player,
            CardGameType gameType,
            int botCount,
            BotDifficulty difficulty,
            UnoRulesConfig unoRules,
            DaifugoRulesConfig daifugoRules,
            HoldemConfig holdemConfig) {
        Objects.requireNonNull(player, "player");
        return startSoloWithBots(
                rec,
                player.getUniqueId(),
                player.getName(),
                gameType,
                botCount,
                difficulty,
                unoRules,
                daifugoRules,
                holdemConfig);
    }

    public boolean startSoloWithBots(
            InstallationRecord rec,
            UUID playerId,
            String playerName,
            CardGameType gameType,
            int botCount,
            BotDifficulty difficulty) {
        return startSoloWithBots(rec, playerId, playerName, gameType, botCount, difficulty, null, null, null);
    }

    public boolean startSoloWithBots(
            InstallationRecord rec,
            UUID playerId,
            String playerName,
            CardGameType gameType,
            int botCount,
            BotDifficulty difficulty,
            UnoRulesConfig unoRules,
            DaifugoRulesConfig daifugoRules,
            HoldemConfig holdemConfig) {
        Objects.requireNonNull(rec, "rec");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(gameType, "gameType");
        if (shuttingDown || !isTableCompatible(rec.type(), gameType)) {
            sendMsg(onlinePlayer(playerId), "§c[カード] このテーブルでは " + gameType.displayNameJp() + " をプレイできません。");
            return false;
        }
        if (isPlayerInMatch(playerId) || externalMatchCheck.test(playerId)) {
            sendMsg(onlinePlayer(playerId), "§c[カード] すでに別のゲームに参加中です。");
            return false;
        }
        if (hasActiveMatch(rec.id())) {
            sendMsg(onlinePlayer(playerId), "§c[カード] このテーブルは現在使用中です。");
            return false;
        }
        int desiredTotal = Math.max(gameType.minPlayers(), Math.min(gameType.maxPlayers(), 1 + Math.max(1, botCount)));
        // Critical economy invariant: AI bot matches NEVER accept real-coin wagers.
        CardGameSession session = new CardGameSession(
                UUID.randomUUID(),
                rec,
                gameType,
                State.LOBBY,
                playerId,
                playerName,
                desiredTotal,
                0L,
                true,
                difficulty);
        session.setUnoRules(unoRules);
        session.setDaifugoRules(daifugoRules);
        session.setHoldemConfig(holdemConfig);
        session.fillMissingSeatsWithBots(desiredTotal);
        sessionsByInstall.put(rec.id(), session);
        playerToInstall.put(playerId, rec.id());
        registryReserveLobby(playerId, session);
        ensureVisualsSpawned(rec);
        startSessionMatchNow(session);
        return true;
    }

    public void leaveOrForfeit(Player player, boolean forfeit) {
        if (player != null) {
            leaveOrForfeit(player.getUniqueId(), forfeit);
        }
    }

    public void leaveOrForfeit(UUID playerId, boolean forfeit) {
        if (playerId == null) {
            return;
        }
        CardGameSession session = sessionForPlayer(playerId).orElse(null);
        if (session == null) {
            sendMsg(onlinePlayer(playerId), "§7[カード] 参加中のカードゲームはありません。");
            return;
        }
        if (session.state() == State.LOBBY) {
            if (session.isLockingInProgress()) {
                sendMsg(onlinePlayer(playerId), "§e[カード] 賭け金処理中のためお待ちください。");
                return;
            }
            if (playerId.equals(session.hostUuid()) || session.humanPlayerIds().size() <= 1) {
                notifyHumans(session, "§e[カード] ホストが離脱したためロビーを解散しました。");
                cleanupAndResetToIdle(session);
            } else {
                session.removeHumanSeat(playerId);
                playerToInstall.remove(playerId, session.installId());
                registryReleaseHuman(playerId, session);
                sendMsg(onlinePlayer(playerId), "§e[カード] ロビーから退出しました。");
                notifySnapshot(playerId, session.installId());
                updateVisualsAndSnapshots(session);
            }
            return;
        }
        if (session.state() == State.FINISHED) {
            playerToInstall.remove(playerId, session.installId());
            notifySnapshot(playerId, session.installId());
            return;
        }

        int seat = session.seatIndexOf(playerId);
        if (seat < 0) {
            return;
        }
        if (session.isBotGame() && session.humanPlayerIds().size() <= 1) {
            sendMsg(onlinePlayer(playerId), "§e[カード] ボット対戦を終了しました。");
            cleanupAndResetToIdle(session);
            return;
        }
        handleSeatDeparture(session, seat, forfeit ? "降参" : "退出");
    }

    // ---- Game Actions ----

    public boolean playCards(Player player, List<Integer> indices) {
        return player != null && playCards(player.getUniqueId(), indices);
    }

    public boolean playCards(UUID playerId, List<Integer> indices) {
        CardGameSession session = activePlayingSession(playerId);
        if (session == null || indices == null || indices.isEmpty()) {
            return false;
        }
        int seat = session.seatIndexOf(playerId);
        long nowMs = System.currentTimeMillis();
        try {
            switch (session.gameType()) {
                case UNO -> {
                    if (indices.size() != 1) {
                        return false;
                    }
                    session.unoEngine().playCard(seat, indices.get(0));
                }
                case DAIFUGO -> session.daifugoEngine().play(seat, indices);
                case SEVENS -> {
                    if (indices.size() != 1) {
                        return false;
                    }
                    session.sevensEngine().playCard(seat, indices.get(0));
                }
                default -> {
                    return false;
                }
            }
        } catch (RuntimeException ex) {
            sendMsg(onlinePlayer(playerId), "§c[カード] " + ex.getMessage());
            return false;
        }
        afterGameAction(session, nowMs);
        return true;
    }

    public boolean drawCard(Player player) {
        return player != null && drawCard(player.getUniqueId());
    }

    public boolean drawCard(UUID playerId) {
        CardGameSession session = activePlayingSession(playerId);
        if (session == null || session.gameType() != CardGameType.UNO) {
            return false;
        }
        int seat = session.seatIndexOf(playerId);
        try {
            session.unoEngine().drawCard(seat);
        } catch (RuntimeException ex) {
            sendMsg(onlinePlayer(playerId), "§c[UNO] " + ex.getMessage());
            return false;
        }
        afterGameAction(session, System.currentTimeMillis());
        return true;
    }

    public boolean passTurn(Player player) {
        return player != null && passTurn(player.getUniqueId());
    }

    public boolean passTurn(UUID playerId) {
        CardGameSession session = activePlayingSession(playerId);
        if (session == null) {
            return false;
        }
        int seat = session.seatIndexOf(playerId);
        try {
            switch (session.gameType()) {
                case DAIFUGO -> session.daifugoEngine().pass(seat);
                case SEVENS -> session.sevensEngine().pass(seat);
                default -> {
                    return false;
                }
            }
        } catch (RuntimeException ex) {
            sendMsg(onlinePlayer(playerId), "§c[カード] " + ex.getMessage());
            return false;
        }
        afterGameAction(session, System.currentTimeMillis());
        return true;
    }

    public boolean callUno(Player player) {
        return player != null && callUno(player.getUniqueId());
    }

    public boolean callUno(UUID playerId) {
        CardGameSession session = activePlayingSession(playerId);
        if (session == null || session.gameType() != CardGameType.UNO) {
            return false;
        }
        int seat = session.seatIndexOf(playerId);
        boolean ok = session.unoEngine().callUno(seat);
        if (!ok) {
            sendMsg(onlinePlayer(playerId), "§c[UNO] 今はUNO宣言できません。");
            return false;
        }
        updateVisualsAndSnapshots(session);
        return true;
    }

    public boolean catchUno(Player player, int targetSeat) {
        return player != null && catchUno(player.getUniqueId(), targetSeat);
    }

    public boolean catchUno(UUID playerId, int targetSeat) {
        CardGameSession session = activePlayingSession(playerId);
        if (session == null || session.gameType() != CardGameType.UNO) {
            return false;
        }
        int seat = session.seatIndexOf(playerId);
        boolean ok = session.unoEngine().catchUno(seat, targetSeat);
        if (!ok) {
            sendMsg(onlinePlayer(playerId), "§c[UNO] 指摘できるプレイヤーがいません。");
            return false;
        }
        updateVisualsAndSnapshots(session);
        return true;
    }

    public boolean pickUnoColor(Player player, UnoColor color) {
        return player != null && pickUnoColor(player.getUniqueId(), color);
    }

    public boolean pickUnoColor(UUID playerId, UnoColor color) {
        CardGameSession session = activePlayingSession(playerId);
        if (session == null || session.gameType() != CardGameType.UNO || color == null) {
            return false;
        }
        int seat = session.seatIndexOf(playerId);
        try {
            session.unoEngine().pickWildColor(seat, color);
        } catch (RuntimeException ex) {
            sendMsg(onlinePlayer(playerId), "§c[UNO] " + ex.getMessage());
            return false;
        }
        afterGameAction(session, System.currentTimeMillis());
        return true;
    }

    public boolean pickSwapSeat(Player player, int targetSeat) {
        return player != null && pickSwapSeat(player.getUniqueId(), targetSeat);
    }

    public boolean pickSwapSeat(UUID playerId, int targetSeat) {
        CardGameSession session = activePlayingSession(playerId);
        if (session == null || session.gameType() != CardGameType.UNO) {
            return false;
        }
        int seat = session.seatIndexOf(playerId);
        try {
            session.unoEngine().pickSwapTarget(seat, targetSeat);
        } catch (RuntimeException ex) {
            sendMsg(onlinePlayer(playerId), "§c[UNO] " + ex.getMessage());
            return false;
        }
        afterGameAction(session, System.currentTimeMillis());
        return true;
    }

    public boolean pickOldMaidCard(Player player, int targetIndex) {
        return player != null && pickOldMaidCard(player.getUniqueId(), targetIndex);
    }

    public boolean pickOldMaidCard(UUID playerId, int targetIndex) {
        CardGameSession session = activePlayingSession(playerId);
        if (session == null || session.gameType() != CardGameType.OLD_MAID) {
            return false;
        }
        int seat = session.seatIndexOf(playerId);
        try {
            session.oldMaidEngine().pickCard(seat, targetIndex);
        } catch (RuntimeException ex) {
            sendMsg(onlinePlayer(playerId), "§c[ババ抜き] " + ex.getMessage());
            return false;
        }
        afterGameAction(session, System.currentTimeMillis());
        return true;
    }

    public boolean shuffleHand(Player player) {
        return player != null && shuffleHand(player.getUniqueId());
    }

    public boolean shuffleHand(UUID playerId) {
        CardGameSession session = activePlayingSession(playerId);
        if (session == null || session.gameType() != CardGameType.OLD_MAID) {
            return false;
        }
        int seat = session.seatIndexOf(playerId);
        session.oldMaidEngine().shuffleHand(seat, rng);
        updateVisualsAndSnapshots(session);
        return true;
    }

    public boolean speedPlay(Player player, int handSlot, int centerPile) {
        return player != null && speedPlay(player.getUniqueId(), handSlot, centerPile);
    }

    public boolean speedPlay(UUID playerId, int handSlot, int centerPile) {
        CardGameSession session = activePlayingSession(playerId);
        if (session == null || session.gameType() != CardGameType.SPEED) {
            return false;
        }
        int seat = session.seatIndexOf(playerId);
        boolean ok;
        try {
            ok = session.speedEngine().playCard(seat, handSlot, centerPile);
        } catch (RuntimeException ex) {
            return false;
        }
        if (!ok) {
            return false;
        }
        afterGameAction(session, System.currentTimeMillis());
        return true;
    }

    public boolean speedFlip(Player player) {
        return player != null && speedFlip(player.getUniqueId());
    }

    public boolean speedFlip(UUID playerId) {
        CardGameSession session = activePlayingSession(playerId);
        if (session == null || session.gameType() != CardGameType.SPEED) {
            return false;
        }
        int seat = session.seatIndexOf(playerId);
        session.speedEngine().requestFlip(seat);
        updateVisualsAndSnapshots(session);
        return true;
    }

    public boolean pokerFold(Player player) {
        return player != null && pokerFold(player.getUniqueId());
    }

    public boolean pokerFold(UUID playerId) {
        return runPokerBetAction(playerId, (eng, seat) -> eng.fold(seat));
    }

    public boolean pokerCheck(Player player) {
        return player != null && pokerCheck(player.getUniqueId());
    }

    public boolean pokerCheck(UUID playerId) {
        return runPokerBetAction(playerId, (eng, seat) -> eng.check(seat));
    }

    public boolean pokerCall(Player player) {
        return player != null && pokerCall(player.getUniqueId());
    }

    public boolean pokerCall(UUID playerId) {
        return runPokerBetAction(playerId, (eng, seat) -> eng.call(seat));
    }

    public boolean pokerRaise(Player player, long raiseToAmount) {
        return player != null && pokerRaise(player.getUniqueId(), raiseToAmount);
    }

    public boolean pokerRaise(UUID playerId, long raiseToAmount) {
        return runPokerBetAction(playerId, (eng, seat) -> eng.raiseTo(seat, raiseToAmount));
    }

    public boolean pokerAllIn(Player player) {
        return player != null && pokerAllIn(player.getUniqueId());
    }

    public boolean pokerAllIn(UUID playerId) {
        return runPokerBetAction(playerId, (eng, seat) -> eng.allIn(seat));
    }

    public boolean pokerNextHand(Player player) {
        return player != null && pokerNextHand(player.getUniqueId());
    }

    public boolean pokerNextHand(UUID playerId) {
        CardGameSession session = activePlayingSession(playerId);
        if (session == null || session.gameType() != CardGameType.TEXAS_HOLDEM) {
            return false;
        }
        TexasHoldemEngine eng = session.holdemEngine();
        if (eng == null || eng.phase() != TexasHoldemEngine.Phase.HAND_OVER) {
            return false;
        }
        eng.startNextHand(rng);
        session.resetPokerHandOverTicks();
        session.resetTurnClock(System.currentTimeMillis());
        afterGameAction(session, System.currentTimeMillis());
        return true;
    }

    public boolean cashOutPokerSeat(Player player) {
        return player != null && cashOutPokerSeat(player.getUniqueId());
    }

    /**
     * Personal poker cash-out during HAND_OVER ([G8-M43-06]). The seat's
     * proportional share of the remaining pool is fixed forever; the seat
     * leaves the table (no blinds/dealing/pots) and receives no snapshots.
     */
    public boolean cashOutPokerSeat(UUID playerId) {
        CardGameSession session = activePlayingSession(playerId);
        if (session == null || session.gameType() != CardGameType.TEXAS_HOLDEM) {
            return false;
        }
        TexasHoldemEngine eng = session.holdemEngine();
        if (eng == null || eng.phase() != TexasHoldemEngine.Phase.HAND_OVER) {
            sendMsg(onlinePlayer(playerId), "§c[ポーカー] キャッシュアウトはハンド終了時（HAND_OVER）のみ可能です。");
            return false;
        }
        int seat = session.seatIndexOf(playerId);
        if (seat < 0 || session.isForfeited(seat)) {
            return false;
        }
        long share;
        try {
            share = session.cashOutPokerSeat(seat);
        } catch (RuntimeException ex) {
            sendMsg(onlinePlayer(playerId), "§c[ポーカー] " + ex.getMessage());
            return false;
        }
        session.recordPokerHandOutcomeIfNeeded();
        // The cashed-out seat is already marked forfeited, so notifyHumans
        // (active seats only) would never reach this player - notify directly.
        sendMsg(onlinePlayer(playerId), "§a[ポーカー] キャッシュアウトしました（確定 " + share + " minor）。");
        playerToInstall.remove(playerId, session.installId());
        registryReleaseHuman(playerId, session);
        notifySnapshot(playerId, session.installId());
        if (eng.isMatchFinished()) {
            finishMatch(session, -1, eng.lastEvent());
        } else if (session.activeNonForfeitedHumans().isEmpty()) {
            // Last human left (e.g. solo vs AI bots): finish now instead of
            // letting bot-only play soft-lock the table in PLAYING forever.
            finishMatch(session, -1, "全員のキャッシュアウトにより終了");
        } else {
            notifyHumans(session, "§e[ポーカー] " + session.seats().get(seat).name()
                    + " がキャッシュアウトしました（確定 " + share + " minor）。");
            updateVisualsAndSnapshots(session);
        }
        return true;
    }

    // ---- Interaction, Quit, Join, Tick & Shutdown ----

    public boolean handleInteractEntity(Player player, String installId, boolean leftClick) {
        if (shuttingDown || player == null || installId == null) {
            return false;
        }
        CardGameSession session = sessionsByInstall.get(installId);
        if (session == null) {
            return false;
        }
        if (session.state() == State.LOBBY) {
            if (session.involvesHuman(player.getUniqueId())) {
                sendMsg(player, "§e[カード] " + session.gameType().displayNameJp() + " ロビー待機中 ("
                        + session.seatCount() + "/" + session.maxSeats() + "人) /lounge start で開始");
                return true;
            }
            if (!leftClick) {
                joinLobby(installId, player);
                return true;
            }
            return false;
        }
        int interactSeat = session.seatIndexOf(player.getUniqueId());
        if (interactSeat >= 0 && !session.isForfeited(interactSeat)) {
            notifySnapshot(player.getUniqueId(), installId);
            sendVanillaHandChat(player, session);
            return true;
        }
        sendMsg(player, "§7[観戦] " + session.gameType().displayNameJp() + " — " + session.lastEvent());
        return true;
    }

    public void handlePlayerQuit(UUID playerId) {
        if (playerId == null) {
            return;
        }
        if (participationRegistry != null) {
            participationRegistry.handlePlayerQuit(playerId);
        }
        CardGameSession session = sessionForPlayer(playerId).orElse(null);
        if (session == null) {
            return;
        }
        if (session.state() == State.LOBBY) {
            if (session.isLockingInProgress()) {
                session.markDisconnected(playerId, System.currentTimeMillis() + config.reconnectGraceSeconds() * 1000L);
                return;
            }
            if (playerId.equals(session.hostUuid()) || session.humanPlayerIds().size() <= 1) {
                notifyHumans(session, "§e[カード] ホストが切断したためロビーを解散しました。");
                cleanupAndResetToIdle(session);
            } else {
                session.removeHumanSeat(playerId);
                playerToInstall.remove(playerId, session.installId());
                updateVisualsAndSnapshots(session);
            }
            return;
        }
        if (session.state() == State.FINISHED) {
            playerToInstall.remove(playerId, session.installId());
            return;
        }
        if (session.isBotGame() && session.humanPlayerIds().size() <= 1) {
            cleanupAndResetToIdle(session);
            return;
        }
        long deadlineMs = System.currentTimeMillis() + config.reconnectGraceSeconds() * 1000L;
        session.markDisconnected(playerId, deadlineMs);
        if (session.allHumansDisconnected()) {
            if (session.hasPokerCashOuts()) {
                // Fixed personal cash-outs survive: settle the remaining pool
                // instead of refunding every stake uniformly.
                finishMatch(session, -1, "全員の切断により終了（キャッシュアウト確定分を保全）");
                return;
            }
            if (session.isWagerLocked() && session.stakeMinor() > 0L && session.markEscrowSettled()) {
                escrow.cancelAndReleaseGroup(session.matchId(), System.currentTimeMillis());
            }
            cleanupAndResetToIdle(session);
            return;
        }
        int seat = session.seatIndexOf(playerId);
        String name = seat >= 0 ? session.seats().get(seat).name() : "Player";
        notifyHumans(session, "§e[カード] " + name + " が切断しました（" + config.reconnectGraceSeconds() + "秒以内なら復帰可能）。");
        updateVisualsAndSnapshots(session);
    }

    public void handlePlayerJoin(Player player) {
        if (player != null) {
            handlePlayerJoin(player.getUniqueId());
        }
    }

    public void handlePlayerJoin(UUID playerId) {
        if (playerId == null) {
            return;
        }
        CardGameSession session = sessionForPlayer(playerId).orElse(null);
        if (session == null) {
            return;
        }
        if (session.isDisconnected(playerId)) {
            session.clearDisconnected(playerId);
            registryRestoreOnRejoin(playerId, session);
            int seat = session.seatIndexOf(playerId);
            String name = seat >= 0 ? session.seats().get(seat).name() : "Player";
            notifyHumans(session, "§a[カード] " + name + " が復帰しました！");
            updateVisualsAndSnapshots(session);
        } else {
            notifySnapshot(playerId, session.installId());
        }
    }

    public void tick() {
        tick(System.currentTimeMillis());
    }

    public void tick(long nowMs) {
        if (shuttingDown) {
            return;
        }
        List<CardGameSession> snapshot = new ArrayList<>(sessionsByInstall.values());
        for (CardGameSession session : snapshot) {
            if (sessionsByInstall.get(session.installId()) != session) {
                continue;
            }
            if (session.state() == State.FINISHED) {
                if (session.decrementAndGetFinishCountdownTicks() <= 0) {
                    cleanupAndResetToIdle(session);
                }
                continue;
            }
            if (session.state() != State.PLAYING) {
                continue;
            }

            if (processDisconnectExpirations(session, nowMs)) {
                continue;
            }

            if (session.gameType() == CardGameType.SPEED && session.speedEngine() != null) {
                String beforeEv = session.speedEngine().lastEvent();
                session.speedEngine().tickTimers(nowMs);
                session.speedEngine().tickBot(rng, nowMs);
                if (session.isEngineFinished()) {
                    finishMatch(session, -1, session.speedEngine().lastEvent());
                } else if (!Objects.equals(beforeEv, session.speedEngine().lastEvent())) {
                    updateVisualsAndSnapshots(session);
                }
                continue;
            }

            if (session.gameType() == CardGameType.TEXAS_HOLDEM && session.holdemEngine() != null) {
                TexasHoldemEngine eng = session.holdemEngine();
                if (eng.phase() == TexasHoldemEngine.Phase.HAND_OVER) {
                    if (session.decrementAndGetPokerHandOverTicks() <= 0) {
                        eng.startNextHand(rng);
                        session.resetPokerHandOverTicks();
                        session.resetTurnClock(nowMs);
                        afterGameAction(session, nowMs);
                    }
                    continue;
                }
            }

            int currentSeat = session.currentTurnSeat();
            if (currentSeat < 0 || currentSeat >= session.seatCount()) {
                continue;
            }
            SeatPlayer actor = session.seats().get(currentSeat);
            if (actor.bot()) {
                if (session.decrementAndGetBotCooldownTicks() <= 0) {
                    stepBotTurn(session, currentSeat);
                    session.resetBotCooldownTicks();
                    afterGameAction(session, nowMs);
                }
            } else if (session.isForfeited(currentSeat)
                    || (nowMs - session.turnStartedMs() >= CardGameSession.TURN_TIMEOUT_MS)) {
                autoActTimeoutSeat(session, currentSeat);
                afterGameAction(session, nowMs);
            }
        }
    }

    public void shutdown() {
        shuttingDown = true;
        // Safe shutdown: visuals/tasks only. Settled or in-flight escrow is
        // never cancelled/refunded here; only lobby-seated reservations are
        // released (unsettled lobby cleanup).
        if (participationRegistry != null) {
            long nowMs = System.currentTimeMillis();
            for (CardGameSession session : new ArrayList<>(sessionsByInstall.values())) {
                if (session.state() != State.LOBBY) {
                    continue;
                }
                for (UUID id : session.humanPlayerIds()) {
                    var res = participationRegistry.reservationOf(id);
                    if (res.isPresent() && registryMatches(id, session)
                            && res.get().state() == LoungeParticipationRegistry.State.LOBBY_SEATED) {
                        participationRegistry.release(id, res.get().generation());
                    }
                }
            }
        }
        sessionsByInstall.clear();
        playerToInstall.clear();
        lockingPlayers.clear();
        for (CardTableVisuals vis : cardVisualsByInstall.values()) {
            vis.despawn();
        }
        cardVisualsByInstall.clear();
        for (PokerTableVisuals vis : pokerVisualsByInstall.values()) {
            vis.despawn();
        }
        pokerVisualsByInstall.clear();
    }

    // ---- Vanilla Fallback Chat Buttons ----

    public void sendVanillaHandChat(Player player, CardGameSession session) {
        if (player == null || !player.isOnline() || session == null) {
            return;
        }
        int seat = session.seatIndexOf(player.getUniqueId());
        if (seat < 0) {
            return;
        }
        if (session.state() == State.LOBBY) {
            TextComponent.Builder msg = Component.text()
                    .append(Component.text("[カード] " + session.gameType().displayNameJp() + " ロビー ("
                            + session.seatCount() + "/" + session.maxSeats() + "人) ", NamedTextColor.GOLD));
            if (player.getUniqueId().equals(session.hostUuid())) {
                msg.append(clickableButton("[開始]", "/lounge start", "クリックで試合を開始", NamedTextColor.GREEN));
                msg.append(Component.space());
            }
            msg.append(clickableButton("[退出]", "/lounge leave", "ロビーから退出", NamedTextColor.RED));
            player.sendMessage(msg.build());
            return;
        }
        if (session.state() != State.PLAYING) {
            return;
        }
        switch (session.gameType()) {
            case UNO -> sendUnoVanillaChat(player, session, seat);
            case DAIFUGO -> sendDaifugoVanillaChat(player, session, seat);
            case OLD_MAID -> sendOldMaidVanillaChat(player, session, seat);
            case SEVENS -> sendSevensVanillaChat(player, session, seat);
            case SPEED -> sendSpeedVanillaChat(player, session, seat);
            case TEXAS_HOLDEM -> sendPokerVanillaChat(player, session, seat);
        }
    }

    private void sendUnoVanillaChat(Player player, CardGameSession session, int seat) {
        UnoEngine uno = session.unoEngine();
        if (uno == null) {
            return;
        }
        boolean myTurn = uno.currentSeat() == seat;
        TextComponent.Builder b = Component.text()
                .append(Component.text("§6[UNO] §f場札: §e" + uno.topDiscard().code()
                        + " §7(色: " + uno.activeColor().displayNameJp() + ") "));
        if (uno.pendingDrawCount() > 0) {
            b.append(Component.text("§c[累積+" + uno.pendingDrawCount() + "] "));
        }
        if (myTurn && uno.phase() == UnoEngine.Phase.PICK_WILD_COLOR) {
            b.append(Component.newline()).append(Component.text("色を選択: ", NamedTextColor.YELLOW));
            for (UnoColor c : UnoColor.standardColors()) {
                b.append(clickableButton("[" + c.displayNameJp() + "]", "/lounge card color " + c.name(),
                        c.displayNameJp() + " を選択", NamedTextColor.AQUA)).append(Component.space());
            }
            player.sendMessage(b.build());
            return;
        }
        if (myTurn && uno.phase() == UnoEngine.Phase.PICK_SWAP_TARGET) {
            b.append(Component.newline()).append(Component.text("交換相手を選択: ", NamedTextColor.YELLOW));
            for (int i = 0; i < uno.players().size(); i++) {
                if (i != seat) {
                    b.append(clickableButton("[" + uno.players().get(i).name() + "(" + uno.handSize(i) + ")]",
                            "/lounge card swap " + i, "手札交換", NamedTextColor.AQUA)).append(Component.space());
                }
            }
            player.sendMessage(b.build());
            return;
        }
        List<UnoCard> hand = uno.hand(seat);
        List<Integer> legal = uno.legalCardIndices(seat);
        b.append(Component.newline()).append(Component.text("手札: ", NamedTextColor.GRAY));
        for (int i = 0; i < hand.size(); i++) {
            UnoCard card = hand.get(i);
            boolean playable = legal.contains(i);
            if (playable) {
                b.append(clickableButton("[" + card.code() + "]", "/lounge card play " + i,
                        "クリックで出す", NamedTextColor.GREEN)).append(Component.space());
            } else {
                b.append(Component.text("[" + card.code() + "] ", NamedTextColor.DARK_GRAY));
            }
        }
        if (myTurn) {
            b.append(Component.newline());
            b.append(clickableButton("[山札を引く]", "/lounge card draw", "カードを1枚引く", NamedTextColor.YELLOW))
                    .append(Component.space());
            if (hand.size() <= 2) {
                b.append(clickableButton("[UNO宣言!]", "/lounge card uno", "UNOを宣言", NamedTextColor.GOLD))
                        .append(Component.space());
            }
        }
        for (int i = 0; i < uno.players().size(); i++) {
            if (i != seat && uno.isUnoVulnerable(i)) {
                b.append(clickableButton("[UNO指摘: " + uno.players().get(i).name() + "]",
                        "/lounge card catch " + i, "UNO忘れを指摘", NamedTextColor.RED)).append(Component.space());
            }
        }
        player.sendMessage(b.build());
    }

    private void sendDaifugoVanillaChat(Player player, CardGameSession session, int seat) {
        DaifugoEngine eng = session.daifugoEngine();
        if (eng == null) {
            return;
        }
        boolean myTurn = eng.currentSeat() == seat;
        StringBuilder fieldStr = new StringBuilder();
        for (PlayingCard c : eng.fieldCards()) {
            if (fieldStr.length() > 0) fieldStr.append(" ");
            fieldStr.append(c.displayName());
        }
        TextComponent.Builder b = Component.text()
                .append(Component.text("§6[大富豪] §f場: §e"
                        + (fieldStr.length() == 0 ? "(親/なし)" : fieldStr.toString())));
        if (eng.isRevolutionActive()) {
            b.append(Component.text(" §c[革命中]"));
        }
        if (eng.isShibariActive()) {
            b.append(Component.text(" §b[縛り]"));
        }
        b.append(Component.newline()).append(Component.text("手札: ", NamedTextColor.GRAY));
        List<PlayingCard> hand = eng.hand(seat);
        Set<Integer> starter = eng.legalSingleOrComboStarterIndices(seat);
        for (int i = 0; i < hand.size(); i++) {
            PlayingCard card = hand.get(i);
            if (myTurn && starter.contains(i)) {
                b.append(clickableButton("[" + i + ":" + card.displayName() + "]", "/lounge card play " + i,
                        "単体出し (複数は /lounge card play i1 i2)", NamedTextColor.GREEN)).append(Component.space());
            } else {
                b.append(Component.text("[" + i + ":" + card.displayName() + "] ", NamedTextColor.DARK_GRAY));
            }
        }
        if (myTurn && eng.fieldComboType() != null) {
            b.append(Component.newline());
            b.append(clickableButton("[パス]", "/lounge card pass", "パスする", NamedTextColor.YELLOW));
        }
        player.sendMessage(b.build());
    }

    private void sendOldMaidVanillaChat(Player player, CardGameSession session, int seat) {
        OldMaidEngine eng = session.oldMaidEngine();
        if (eng == null) {
            return;
        }
        TextComponent.Builder b = Component.text()
                .append(Component.text("§6[ババ抜き] §f" + eng.lastEvent(), NamedTextColor.WHITE));
        b.append(Component.newline()).append(Component.text("自分の手札: ", NamedTextColor.GRAY));
        for (PlayingCard c : eng.hand(seat)) {
            b.append(Component.text("[" + c.displayName() + "] ", NamedTextColor.AQUA));
        }
        if (eng.currentSeat() == seat && !eng.isFinished()) {
            int target = eng.targetSeat();
            int targetSize = eng.handSize(target);
            b.append(Component.newline()).append(Component.text(eng.players().get(target).name() + " から引く: ", NamedTextColor.YELLOW));
            for (int i = 0; i < targetSize; i++) {
                b.append(clickableButton("[" + (i + 1) + "]", "/lounge card pick " + i,
                        "左から" + (i + 1) + "枚目を引く", NamedTextColor.GREEN)).append(Component.space());
            }
        } else {
            b.append(Component.newline());
            b.append(clickableButton("[手札シャッフル]", "/lounge card shuffle", "手札をシャッフル", NamedTextColor.AQUA));
        }
        player.sendMessage(b.build());
    }

    private void sendSevensVanillaChat(Player player, CardGameSession session, int seat) {
        SevensEngine eng = session.sevensEngine();
        if (eng == null) {
            return;
        }
        boolean myTurn = eng.currentSeat() == seat;
        TextComponent.Builder b = Component.text().append(Component.text("§6[7並べ] §f場: "));
        for (Suit suit : Suit.values()) {
            b.append(Component.text(suit.symbol() + eng.minRank(suit) + ".." + eng.maxRank(suit) + " ", NamedTextColor.AQUA));
        }
        b.append(Component.text("§7(残りパス:" + eng.passesRemaining(seat) + ")"));
        b.append(Component.newline()).append(Component.text("手札: ", NamedTextColor.GRAY));
        List<PlayingCard> hand = eng.hand(seat);
        List<Integer> legal = eng.legalCardIndices(seat);
        for (int i = 0; i < hand.size(); i++) {
            PlayingCard card = hand.get(i);
            if (myTurn && legal.contains(i)) {
                b.append(clickableButton("[" + card.displayName() + "]", "/lounge card play " + i,
                        "場に出す", NamedTextColor.GREEN)).append(Component.space());
            } else {
                b.append(Component.text("[" + card.displayName() + "] ", NamedTextColor.DARK_GRAY));
            }
        }
        if (myTurn) {
            b.append(Component.newline());
            b.append(clickableButton("[パス]", "/lounge card pass", "パスする (4回目でドボン)", NamedTextColor.YELLOW));
        }
        player.sendMessage(b.build());
    }

    private void sendSpeedVanillaChat(Player player, CardGameSession session, int seat) {
        SpeedEngine eng = session.speedEngine();
        if (eng == null) {
            return;
        }
        TextComponent.Builder b = Component.text()
                .append(Component.text("§6[スピード] §f台札: §e[0:" + eng.centerTop(0).displayName()
                        + "] §f/ §e[1:" + eng.centerTop(1).displayName() + "] §7(山:" + eng.personalDeckSize(seat) + ")"));
        b.append(Component.newline()).append(Component.text("手札: ", NamedTextColor.GRAY));
        List<PlayingCard> slots = eng.handSlots(seat);
        for (int s = 0; s < slots.size(); s++) {
            PlayingCard card = slots.get(s);
            if (card == null) {
                continue;
            }
            boolean p0 = eng.canPlay(seat, s, 0);
            boolean p1 = eng.canPlay(seat, s, 1);
            if (p0 || p1) {
                int pile = p0 ? 0 : 1;
                b.append(clickableButton("[" + card.displayName() + "->場" + (pile + 1) + "]",
                        "/lounge card speed " + s + " " + pile, "場" + (pile + 1) + "に出す", NamedTextColor.GREEN))
                        .append(Component.space());
            } else {
                b.append(Component.text("[" + card.displayName() + "] ", NamedTextColor.DARK_GRAY));
            }
        }
        b.append(Component.newline());
        b.append(clickableButton("[せーの! めくる]", "/lounge card flip", "台札をめくる", NamedTextColor.AQUA));
        player.sendMessage(b.build());
    }

    private void sendPokerVanillaChat(Player player, CardGameSession session, int seat) {
        TexasHoldemEngine eng = session.holdemEngine();
        if (eng == null) {
            return;
        }
        StringBuilder board = new StringBuilder();
        for (PlayingCard c : eng.communityCards()) {
            if (board.length() > 0) board.append(" ");
            board.append(c.displayName());
        }
        StringBuilder hole = new StringBuilder();
        for (PlayingCard c : eng.holeCards(seat)) {
            if (hole.length() > 0) hole.append(" ");
            hole.append(c.displayName());
        }
        TextComponent.Builder b = Component.text()
                .append(Component.text("§6[ポーカー] §f" + eng.street().name()
                        + " | ボード: §e" + (board.length() == 0 ? "(プリフロップ)" : board.toString())
                        + " §f| ポット: §6" + eng.totalPot()
                        + " §f| 自分: §b" + hole + " §7(残:" + eng.chips(seat) + ")"));
        if (eng.phase() == TexasHoldemEngine.Phase.HAND_OVER) {
            b.append(Component.newline());
            b.append(clickableButton("[次のハンド]", "/lounge poker next", "次のハンドを開始", NamedTextColor.GREEN));
        } else if (eng.phase() == TexasHoldemEngine.Phase.BETTING && eng.currentSeat() == seat) {
            b.append(Component.newline());
            b.append(clickableButton("[フォールド]", "/lounge poker fold", "降りる", NamedTextColor.RED)).append(Component.space());
            if (eng.canCheck(seat)) {
                b.append(clickableButton("[チェック]", "/lounge poker check", "チェック", NamedTextColor.AQUA)).append(Component.space());
            } else if (eng.canCall(seat)) {
                b.append(clickableButton("[コール (" + eng.toCall(seat) + ")]", "/lounge poker call", "コール", NamedTextColor.GREEN))
                        .append(Component.space());
            }
            if (eng.canRaise(seat)) {
                long minR = eng.minRaiseTo(seat);
                b.append(clickableButton("[レイズ " + minR + "]", "/lounge poker raise " + minR, "最小レイズ", NamedTextColor.GOLD))
                        .append(Component.space());
            }
            b.append(clickableButton("[オールイン]", "/lounge poker allin", "全額勝負", NamedTextColor.LIGHT_PURPLE));
        }
        player.sendMessage(b.build());
    }

    private static Component clickableButton(String label, String command, String hover, NamedTextColor color) {
        return Component.text(label, color, TextDecoration.BOLD)
                .clickEvent(ClickEvent.runCommand(command))
                .hoverEvent(HoverEvent.showText(Component.text(hover, NamedTextColor.WHITE)));
    }

    // ---- Internal Match Orchestration ----

    @FunctionalInterface
    private interface PokerBetAction {
        void apply(TexasHoldemEngine eng, int seat);
    }

    private boolean runPokerBetAction(UUID playerId, PokerBetAction action) {
        CardGameSession session = activePlayingSession(playerId);
        if (session == null || session.gameType() != CardGameType.TEXAS_HOLDEM) {
            return false;
        }
        TexasHoldemEngine eng = session.holdemEngine();
        if (eng == null) {
            return false;
        }
        int seat = session.seatIndexOf(playerId);
        try {
            action.apply(eng, seat);
        } catch (RuntimeException ex) {
            sendMsg(onlinePlayer(playerId), "§c[ポーカー] " + ex.getMessage());
            return false;
        }
        afterGameAction(session, System.currentTimeMillis());
        return true;
    }

    private CardGameSession activePlayingSession(UUID playerId) {
        if (shuttingDown || playerId == null) {
            return null;
        }
        CardGameSession session = sessionForPlayer(playerId).orElse(null);
        if (session == null || session.state() != State.PLAYING) {
            return null;
        }
        return session;
    }

    private void beginLobbyMatch(CardGameSession session) {
        long stake = session.stakeMinor();
        if (session.isBotGame() || stake <= 0L) {
            startSessionMatchNow(session);
            return;
        }
        List<UUID> humans = session.humanPlayerIds();
        if (humans.size() < 2) {
            return;
        }
        session.setLockingInProgress(true);
        lockingPlayers.addAll(humans);
        for (UUID id : humans) {
            registryMarkLocking(id, session);
        }
        setVisualStatus(session.installId(), session.gameType().isPokerTable(),
                Component.text("賭け金ロック中…", NamedTextColor.YELLOW));

        escrow.lockGroup(session.matchId(), humans, stake, System.currentTimeMillis())
                .whenComplete((result, err) -> {
                    if (shuttingDown || (plugin != null && !plugin.isEnabled())) {
                        lockingPlayers.removeAll(humans);
                        if (result != null && result.ok()) {
                            escrow.cancelAndReleaseGroup(session.matchId(), System.currentTimeMillis());
                        }
                        return;
                    }
                    runOnMainThread(() -> {
                        lockingPlayers.removeAll(humans);
                        session.setLockingInProgress(false);
                        boolean stillValid = sessionsByInstall.get(session.installId()) == session
                                && session.state() == State.LOBBY;
                        if (!stillValid || shuttingDown) {
                            if (result != null && result.ok()) {
                                escrow.cancelAndReleaseGroup(session.matchId(), System.currentTimeMillis());
                            }
                            return;
                        }
                        if (err != null || result == null || !result.ok()) {
                            String failName = "プレイヤー";
                            if (result != null && result.failedPlayer() != null) {
                                int fs = session.seatIndexOf(result.failedPlayer());
                                if (fs >= 0) {
                                    failName = session.seats().get(fs).name();
                                }
                            }
                            String reason = (result != null && result.nsf()) ? failName + " の残高不足" : "賭け金の仮押さえ失敗";
                            notifyHumans(session, "§c[カード] 開始できませんでした: " + reason);
                            cleanupDisconnectedDuringLock(session, humans);
                            return;
                        }
                        boolean anyStateChanged = false;
                        for (UUID id : humans) {
                            if (externalMatchCheck.test(id)
                                    || session.isDisconnected(id)
                                    || (Bukkit.getServer() != null && onlinePlayer(id) == null)) {
                                anyStateChanged = true;
                                break;
                            }
                        }
                        if (anyStateChanged) {
                            escrow.cancelAndReleaseGroup(session.matchId(), System.currentTimeMillis());
                            if (!cleanupDisconnectedDuringLock(session, humans)) {
                                notifyHumans(session, "§c[カード] 参加者の状態変更により賭け金を返金しました。");
                                updateVisualsAndSnapshots(session);
                            }
                            return;
                        }
                        session.setWagerLocked(true);
                        startSessionMatchNow(session);
                    });
                });
    }

    private boolean cleanupDisconnectedDuringLock(CardGameSession session, List<UUID> humans) {
        boolean hostDisconnected = false;
        boolean removedAny = false;
        for (UUID id : humans) {
            boolean disconnected = session.isDisconnected(id)
                    || (Bukkit.getServer() != null && onlinePlayer(id) == null);
            if (disconnected) {
                if (id.equals(session.hostUuid())) {
                    hostDisconnected = true;
                }
                session.clearDisconnected(id);
                session.removeHumanSeat(id);
                playerToInstall.remove(id, session.installId());
                registryReleaseHuman(id, session);
                removedAny = true;
            }
        }
        if (hostDisconnected || session.humanPlayerIds().isEmpty()) {
            notifyHumans(session, "§c[カード] 参加者の切断によりロビーを解散しました。");
            cleanupAndResetToIdle(session);
            return true;
        }
        if (removedAny) {
            notifyHumans(session, "§c[カード] 切断した参加者をロビーから除外し、賭け金を返金しました。");
        }
        // Lobby continues: remaining members return from LOCKING_HOLD to LOBBY_SEATED.
        registryRestoreLobbySeated(session);
        updateVisualsAndSnapshots(session);
        return removedAny;
    }

    private void startSessionMatchNow(CardGameSession session) {
        long nowMs = System.currentTimeMillis();
        session.startEngines(rng, nowMs);
        registryMarkActive(session);
        updateVisualsAndSnapshots(session);
        notifyHumans(session, "§a[カード] §f" + session.gameType().displayNameJp() + " を開始しました！");
        if (!hasSnapshotListener) {
            for (UUID id : session.activeNonForfeitedHumans()) {
                Player p = onlinePlayer(id);
                if (p != null) {
                    sendVanillaHandChat(p, session);
                }
            }
        }
    }

    private void afterGameAction(CardGameSession session, long nowMs) {
        session.resetTurnClock(nowMs);
        if (session.gameType() == CardGameType.TEXAS_HOLDEM) {
            session.recordPokerHandOutcomeIfNeeded();
        }
        if (session.isEngineFinished()) {
            finishMatch(session, -1, session.lastEvent());
            return;
        }
        updateVisualsAndSnapshots(session);
    }

    private boolean processDisconnectExpirations(CardGameSession session, long nowMs) {
        for (Map.Entry<UUID, Long> entry : new ArrayList<>(session.disconnectedDeadlinesView().entrySet())) {
            if (entry.getValue() <= nowMs) {
                UUID id = entry.getKey();
                session.clearDisconnected(id);
                int seat = session.seatIndexOf(id);
                if (seat >= 0) {
                    handleSeatDeparture(session, seat, "切断タイムアウト");
                    return session.state() != State.PLAYING;
                }
            }
        }
        return false;
    }

    private void handleSeatDeparture(CardGameSession session, int seat, String reasonLabel) {
        UUID departedId = session.seats().get(seat).id();
        session.markForfeited(seat);
        registryReleaseHuman(departedId, session);
        playerToInstall.remove(departedId, session.installId());
        notifySnapshot(departedId, session.installId());

        if (session.gameType() == CardGameType.TEXAS_HOLDEM && session.holdemEngine() != null) {
            TexasHoldemEngine eng = session.holdemEngine();
            eng.forceFoldSeat(seat);
            session.recordPokerHandOutcomeIfNeeded();
            if (session.activeNonForfeitedHumans().size() <= 1 && !session.hasBots()) {
                if (eng.phase() == TexasHoldemEngine.Phase.BETTING) {
                    for (int i = 0; i < session.seatCount(); i++) {
                        if (session.isForfeited(i) && eng.phase() == TexasHoldemEngine.Phase.BETTING) {
                            eng.forceFoldSeat(i);
                        }
                    }
                    session.recordPokerHandOutcomeIfNeeded();
                }
                if (eng.phase() != TexasHoldemEngine.Phase.BETTING && !eng.isMatchFinished()) {
                    eng.cashOut();
                }
                List<UUID> remaining = session.activeNonForfeitedHumans();
                int forcedWinner = remaining.size() == 1 ? session.seatIndexOf(remaining.get(0)) : -1;
                finishMatch(session, forcedWinner, session.seats().get(seat).name() + " の" + reasonLabel + "により終了");
                return;
            }
            if (eng.isMatchFinished()) {
                finishMatch(session, -1, session.lastEvent());
                return;
            }
            notifyHumans(session, "§e[カード] " + session.seats().get(seat).name() + " が" + reasonLabel + "しました。");
            updateVisualsAndSnapshots(session);
            return;
        }

        // [G8-M43-07] In 3+ seat matches, truly eliminate the seat inside the
        // engine (no ghost seat in turn order, swaps, or rankings).
        if (session.seatCount() >= 3) {
            boolean eliminated = switch (session.gameType()) {
                case UNO -> session.unoEngine() != null && session.unoEngine().eliminateOrForfeitSeat(seat);
                case OLD_MAID -> session.oldMaidEngine() != null && session.oldMaidEngine().eliminateOrForfeitSeat(seat);
                case DAIFUGO -> session.daifugoEngine() != null && session.daifugoEngine().eliminateOrForfeitSeat(seat);
                case SEVENS -> session.sevensEngine() != null && session.sevensEngine().eliminateOrForfeitSeat(seat);
                default -> false;
            };
            if (eliminated && session.isEngineFinished()) {
                finishMatch(session, -1, session.lastEvent());
                return;
            }
        }

        List<UUID> remainingHumans = session.activeNonForfeitedHumans();
        if (!session.hasBots() && remainingHumans.size() == 1) {
            int survivorSeat = session.seatIndexOf(remainingHumans.get(0));
            finishMatch(session, survivorSeat, session.seats().get(seat).name() + " の" + reasonLabel + "により勝利");
            return;
        }
        if (remainingHumans.isEmpty()) {
            if (session.hasPokerCashOuts()) {
                finishMatch(session, -1, "全員の退出により終了（キャッシュアウト確定分を保全）");
                return;
            }
            if (session.isWagerLocked() && session.stakeMinor() > 0L && session.markEscrowSettled()) {
                escrow.cancelAndReleaseGroup(session.matchId(), System.currentTimeMillis());
            }
            cleanupAndResetToIdle(session);
            return;
        }
        notifyHumans(session, "§e[カード] " + session.seats().get(seat).name() + " が" + reasonLabel + "しました。");
        updateVisualsAndSnapshots(session);
    }

    private void stepBotTurn(CardGameSession session, int seat) {
        switch (session.gameType()) {
            case UNO -> session.unoEngine().stepBot(seat, rng);
            case DAIFUGO -> session.daifugoEngine().stepBot(seat, rng);
            case OLD_MAID -> session.oldMaidEngine().stepBot(seat, rng);
            case SEVENS -> session.sevensEngine().stepBot(seat, rng);
            case TEXAS_HOLDEM -> session.holdemEngine().stepBot(seat, rng);
            default -> {
            }
        }
    }

    /** First non-forfeited seat other than {@code seat}, or -1 when none exists. */
    static int pickTimeoutSwapTarget(UnoEngine uno, int seat) {
        int size = uno.players().size();
        for (int step = 1; step < size; step++) {
            int candidate = (seat + step) % size;
            if (!uno.isSeatForfeited(candidate)) {
                return candidate;
            }
        }
        return -1;
    }

    private void autoActTimeoutSeat(CardGameSession session, int seat) {
        switch (session.gameType()) {
            case UNO -> {
                UnoEngine uno = session.unoEngine();
                if (uno.phase() == UnoEngine.Phase.PICK_WILD_COLOR) {
                    uno.pickWildColor(seat, UnoColor.RED);
                } else if (uno.phase() == UnoEngine.Phase.PICK_SWAP_TARGET) {
                    int target = pickTimeoutSwapTarget(uno, seat);
                    if (target >= 0) {
                        uno.pickSwapTarget(seat, target);
                    }
                } else {
                    uno.drawCard(seat);
                }
            }
            case DAIFUGO -> {
                DaifugoEngine d = session.daifugoEngine();
                if (d.fieldComboType() != null) {
                    d.pass(seat);
                } else {
                    List<List<Integer>> plays = d.suggestLegalPlays(seat);
                    if (!plays.isEmpty()) {
                        d.play(seat, plays.get(0));
                    }
                }
            }
            case OLD_MAID -> session.oldMaidEngine().pickCard(seat, 0);
            case SEVENS -> session.sevensEngine().pass(seat);
            case TEXAS_HOLDEM -> {
                TexasHoldemEngine eng = session.holdemEngine();
                if (session.isForfeited(seat)) {
                    eng.forceFoldSeat(seat);
                } else if (eng.canCheck(seat)) {
                    eng.check(seat);
                } else {
                    eng.fold(seat);
                }
            }
            default -> {
            }
        }
    }

    private void finishMatch(CardGameSession session, int forcedWinnerSeat, String reason) {
        if (session.state() == State.FINISHED) {
            return;
        }
        session.setState(State.FINISHED);
        session.resetFinishCountdownTicks();

        long nowMs = System.currentTimeMillis();
        Map<UUID, Long> payouts = session.computeFinalPayoutsMinor(forcedWinnerSeat);
        long stake = session.stakeMinor();

        int winnerSeat = (forcedWinnerSeat >= 0 && !session.isForfeited(forcedWinnerSeat))
                ? forcedWinnerSeat
                : session.determineWinnerSeat();
        String winnerLabel = winnerSeat >= 0 && winnerSeat < session.seatCount()
                ? session.seats().get(winnerSeat).name()
                : "完了";
        String summary = winnerSeat >= 0 ? "勝者: " + winnerLabel : (reason == null ? "ゲーム終了" : reason);
        session.setFinalSummaryLine(summary);
        registryMarkSettlement(session);
        cleanupPlayerMappings(session, false);

        if (session.isWagerLocked() && stake > 0L && session.markEscrowSettled()) {
            escrow.settleMultiPlayerPayouts(session.matchId(), payouts, nowMs)
                    .whenComplete((sr, err) -> {
                        if (err != null || (sr != null && !sr.ok())) {
                            if (plugin != null) {
                                plugin.getLogger().warning(
                                        "Card wager settle queued retry for match " + session.matchId());
                            }
                        }
                    });
        }

        if (session.markStatsRecorded()) {
            recordFinalStats(session, winnerSeat, payouts, stake, nowMs);
        }

        updateVisualsAndSnapshots(session);
        playWinFeedback(session);
        notifyHumans(session, "§6[カード] §f" + session.gameType().displayNameJp() + " 決着！ " + summary);
    }

    private void recordFinalStats(
            CardGameSession session, int winnerSeat, Map<UUID, Long> payouts, long stake, long nowMs) {
        List<SeatPlayer> seats = session.seats();
        boolean isPoker = session.gameType() == CardGameType.TEXAS_HOLDEM;
        record StatRow(UUID id, String name, boolean won, int handsWon, long delta) {}
        List<StatRow> rows = new ArrayList<>(seats.size());
        for (int i = 0; i < seats.size(); i++) {
            SeatPlayer sp = seats.get(i);
            if (sp.bot()) {
                continue;
            }
            boolean won = (i == winnerSeat);
            long delta = (session.isWagerLocked() && stake > 0L) ? payouts.getOrDefault(sp.id(), stake) - stake : 0L;
            int hands = isPoker ? session.pokerHandsWon(i) : 0;
            rows.add(new StatRow(sp.id(), sp.name(), won, hands, delta));
        }
        Runnable writeTask = () -> {
            for (StatRow row : rows) {
                try {
                    db.recordCardGame(
                            row.id(), row.name(), session.gameType(), row.won(), row.handsWon(), row.delta(), nowMs);
                } catch (IOException ex) {
                    if (plugin != null) {
                        plugin.getLogger().warning("Failed to record card stats: " + ex.getMessage());
                    }
                }
            }
        };
        if (plugin != null && plugin.isEnabled() && !shuttingDown && Bukkit.getServer() != null) {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, writeTask);
        } else {
            writeTask.run();
        }
    }

    private void cleanupAndResetToIdle(CardGameSession session) {
        sessionsByInstall.remove(session.installId(), session);
        registryReleaseAll(session);
        cleanupPlayerMappings(session);
        if (session.gameType().isPokerTable()) {
            PokerTableVisuals vis = pokerVisualsByInstall.get(session.installId());
            if (vis != null) {
                vis.setStatus(idleStatusComponent(LoungeType.POKER_TABLE));
                vis.syncProps(false, 0, 0L, 1L, 0, 0);
            }
        } else {
            CardTableVisuals vis = cardVisualsByInstall.get(session.installId());
            if (vis != null) {
                vis.setStatus(idleStatusComponent(LoungeType.CARD_TABLE));
                vis.syncProps(CardGameType.DAIFUGO, true, null);
            }
        }
    }

    private void cleanupPlayerMappings(CardGameSession session) {
        cleanupPlayerMappings(session, true);
    }

    private void cleanupPlayerMappings(CardGameSession session, boolean notify) {
        for (UUID id : session.humanPlayerIds()) {
            playerToInstall.remove(id, session.installId());
            if (notify) {
                int seat = session.seatIndexOf(id);
                if (seat < 0 || !session.isForfeited(seat)) {
                    notifySnapshot(id, session.installId());
                }
            }
        }
    }

    private void updateVisualsAndSnapshots(CardGameSession session) {
        setVisualStatus(session.installId(), session.gameType().isPokerTable(), statusComponent(session));
        syncTableProps(session);
        for (UUID id : session.activeNonForfeitedHumans()) {
            notifySnapshot(id, session.installId());
        }
    }

    private void syncTableProps(CardGameSession session) {
        if (session.gameType().isPokerTable()) {
            PokerTableVisuals vis = pokerVisualsByInstall.get(session.installId());
            TexasHoldemEngine eng = session.holdemEngine();
            if (vis == null) {
                return;
            }
            if (session.state() == State.PLAYING && eng != null) {
                vis.syncProps(
                        true,
                        eng.communityCards().size(),
                        eng.totalPot(),
                        eng.initialTotalChips(),
                        eng.dealerSeat(),
                        session.seatCount());
            } else {
                vis.syncProps(false, 0, 0L, 1L, 0, 0);
            }
            return;
        }
        CardTableVisuals vis = cardVisualsByInstall.get(session.installId());
        if (vis == null) {
            return;
        }
        if (session.state() == State.LOBBY) {
            vis.syncProps(session.gameType(), true, null);
            return;
        }
        String discardModel = switch (session.gameType()) {
            case UNO -> session.unoEngine() != null
                    ? CardTableVisuals.unoDiscardModelId(session.unoEngine().activeColor())
                    : "card_discard_uno_wild";
            case DAIFUGO -> session.daifugoEngine() != null && !session.daifugoEngine().fieldCards().isEmpty()
                    ? "card_discard_trump"
                    : null;
            case OLD_MAID -> session.oldMaidEngine() != null && !session.oldMaidEngine().lastDroppedPair().isEmpty()
                    ? "card_discard_trump"
                    : null;
            case SEVENS, SPEED -> "card_discard_trump";
            case TEXAS_HOLDEM -> null;
        };
        vis.syncProps(session.gameType(), true, discardModel);
    }

    private void setVisualStatus(String installId, boolean poker, Component text) {
        if (poker) {
            PokerTableVisuals vis = pokerVisualsByInstall.get(installId);
            if (vis != null) {
                vis.setStatus(text);
            }
        } else {
            CardTableVisuals vis = cardVisualsByInstall.get(installId);
            if (vis != null) {
                vis.setStatus(text);
            }
        }
    }

    private void ensureVisualsSpawned(InstallationRecord rec) {
        if (Bukkit.getServer() == null) {
            return;
        }
        if (rec.type() == LoungeType.CARD_TABLE && !cardVisualsByInstall.containsKey(rec.id())) {
            spawnVisuals(rec);
        } else if (rec.type() == LoungeType.POKER_TABLE && !pokerVisualsByInstall.containsKey(rec.id())) {
            spawnVisuals(rec);
        }
    }

    private void playWinFeedback(CardGameSession session) {
        if (Bukkit.getServer() == null) {
            return;
        }
        Location center = session.gameType().isPokerTable()
                ? Optional.ofNullable(pokerVisualsByInstall.get(session.installId()))
                        .map(PokerTableVisuals::tableCenterLocation).orElse(null)
                : Optional.ofNullable(cardVisualsByInstall.get(session.installId()))
                        .map(CardTableVisuals::tableCenterLocation).orElse(null);
        if (center != null && center.getWorld() != null) {
            World w = center.getWorld();
            w.playSound(center, Sound.BLOCK_NOTE_BLOCK_CHIME, SoundCategory.PLAYERS, 0.9f, 1.45f);
            w.spawnParticle(Particle.HAPPY_VILLAGER, center.clone().add(0.0, 0.3, 0.0), 12, 0.45, 0.15, 0.45, 0.0);
        }
    }

    private static Component idleStatusComponent(LoungeType type) {
        String label = type == LoungeType.POKER_TABLE ? "♠ ポーカーテーブル ♠" : "♣ カードテーブル ♥";
        return Component.text(label, NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.newline())
                .append(Component.text("右クリックでゲーム開始", NamedTextColor.GRAY));
    }

    private static Component statusComponent(CardGameSession session) {
        Component header = Component.text(session.gameType().displayNameJp(), NamedTextColor.GOLD, TextDecoration.BOLD);
        if (session.state() == State.LOBBY) {
            String stake = session.stakeMinor() > 0L
                    ? " | 賭け " + LoungeConfig.formatCoins(session.stakeMinor()) + "C"
                    : "";
            return header.append(Component.newline())
                    .append(Component.text("ロビー " + session.seatCount() + "/" + session.maxSeats() + "人" + stake,
                            NamedTextColor.AQUA));
        }
        if (session.state() == State.FINISHED) {
            return header.append(Component.newline())
                    .append(Component.text(session.finalSummaryLine(), NamedTextColor.GREEN));
        }
        int turnSeat = session.currentTurnSeat();
        String turnText = turnSeat >= 0 && turnSeat < session.seatCount()
                ? "手番: " + session.seats().get(turnSeat).name()
                : session.lastEvent();
        return header.append(Component.newline())
                .append(Component.text(turnText, NamedTextColor.WHITE));
    }

    private static boolean isTableCompatible(LoungeType tableType, CardGameType gameType) {
        if (gameType.isPokerTable()) {
            return tableType == LoungeType.POKER_TABLE;
        }
        return tableType == LoungeType.CARD_TABLE;
    }

    private void notifySnapshot(UUID playerId, String installId) {
        if (playerId != null && installId != null) {
            snapshotListener.accept(playerId, installId);
        }
    }

    private void notifyHumans(CardGameSession session, String legacyMessage) {
        for (UUID id : session.activeNonForfeitedHumans()) {
            sendMsg(onlinePlayer(id), legacyMessage);
        }
    }

    private static Player onlinePlayer(UUID playerId) {
        if (playerId == null || Bukkit.getServer() == null) {
            return null;
        }
        return Bukkit.getPlayer(playerId);
    }

    private static void sendMsg(Player player, String msg) {
        if (player != null && player.isOnline() && msg != null) {
            player.sendMessage(msg);
        }
    }

    private void runOnMainThread(Runnable task) {
        if (Bukkit.getServer() == null || Bukkit.isPrimaryThread()) {
            task.run();
        } else if (!shuttingDown && plugin != null && plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }
}
