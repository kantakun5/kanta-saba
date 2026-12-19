package dev.fugu.lounge.darts;

import dev.fugu.lounge.LoungeParticipationRegistry;
import dev.fugu.lounge.core.DartRules;
import dev.fugu.lounge.core.DartRules.Mode;
import dev.fugu.lounge.core.DartRules.ThrowOutcome;
import dev.fugu.lounge.core.DartboardScoring;
import dev.fugu.lounge.core.DartboardScoring.HitResult;
import dev.fugu.lounge.core.DartboardScoring.ParabolicFlight;
import dev.fugu.lounge.core.DartboardScoring.ParabolicFlight.FlightSample;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.Vec2;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.darts.DartSession.State;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.economy.WagerEscrowCoordinator;
import dev.fugu.lounge.actionbar.LoungeActionBarCompat;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/**
 * Coordinates all live dartboard visuals, lobbies, active matches, escrow locks, and stat persistence.
 */
public final class DartManager {
    private static final int TURN_PAUSE_TICKS = 30;
    private static final int POST_MATCH_RESET_TICKS = 100;
    /** All throw paths require the player within 8 m of the board centre ([G8-M43-02]). */
    public static final double TABLE_MAX_DISTANCE_METERS = 8.0;
    public static final String ADMIN_PERMISSION = "fugu.lounge.admin";

    private final JavaPlugin plugin;
    private volatile LoungeConfig config;
    private final LoungeDatabase db;
    private final WagerEscrowCoordinator escrow;

    private final Map<String, InstallationRecord> installations = new HashMap<>();
    private final Map<String, DartboardVisuals> visualsByInstall = new HashMap<>();
    private final Map<String, DartSession> sessionsByInstall = new HashMap<>();
    private final Map<UUID, String> installByPlayer = new HashMap<>();
    private final Map<UUID, Long> lastClickTick = new ConcurrentHashMap<>();
    private volatile LoungeParticipationRegistry participationRegistry;
    private volatile Predicate<UUID> externalMatchCheck = uuid -> false;
    private volatile boolean shuttingDown = false;
    private long tickCounter = 0L;

    public DartManager(
            JavaPlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            WagerEscrowCoordinator escrow) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.db = Objects.requireNonNull(db, "db");
        this.escrow = Objects.requireNonNull(escrow, "escrow");
    }

    public void setConfig(LoungeConfig newConfig) {
        this.config = Objects.requireNonNull(newConfig, "newConfig");
    }

    public void setExternalMatchCheck(Predicate<UUID> check) {
        this.externalMatchCheck = check != null ? check : uuid -> false;
    }

    /** Wires the single participation registry (Lane 0A); null-safe when unset. */
    public void setParticipationRegistry(LoungeParticipationRegistry registry) {
        this.participationRegistry = registry;
    }

    public LoungeParticipationRegistry participationRegistry() {
        return participationRegistry;
    }

    /** Direct coordinate specification is admin + free-entry + solo only. */
    public static boolean canUseDirectSpecification(boolean hasAdminPermission, long stakeMinor, boolean soloSession) {
        return hasAdminPermission && stakeMinor == 0L && soloSession;
    }

    /** Same-world + within 8 m of the board centre (pure helper for tests). */
    public static boolean isWithinTableRange(boolean sameWorld, double dx, double dy, double dz) {
        if (!sameWorld) {
            return false;
        }
        double max = TABLE_MAX_DISTANCE_METERS;
        return dx * dx + dy * dy + dz * dz <= max * max;
    }

    private boolean isPlayerWithinRange(Player player, DartSession session) {
        if (player == null || session == null || !player.isOnline()) {
            return false;
        }
        InstallationRecord rec = session.installation();
        if (player.getWorld() == null || !rec.world().equals(player.getWorld().getName())) {
            return false;
        }
        LoungeGeometry.Vec3 center = LoungeGeometry.dartBoardFaceCenter(rec.origin(), rec.facing());
        Location pl = player.getLocation();
        return isWithinTableRange(true, pl.getX() - center.x(), pl.getY() - center.y(), pl.getZ() - center.z());
    }

    private void registryReserveLobby(UUID playerId, DartSession session) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || playerId == null || session == null) {
            return;
        }
        if (reg.reservationOf(playerId).isEmpty()) {
            reg.tryReserveLobbySeat(playerId, LoungeParticipationRegistry.GameKind.DARTS, session.installId(),
                    System.currentTimeMillis());
        }
    }

    private void registryMarkLocking(DartSession session) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || session == null) {
            return;
        }
        long now = System.currentTimeMillis();
        for (UUID id : session.playerUuids()) {
            registryReserveLobby(id, session);
            reg.markLockingHold(id, now);
        }
    }

    private void registryMarkActive(DartSession session) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || session == null) {
            return;
        }
        long now = System.currentTimeMillis();
        for (UUID id : session.playerUuids()) {
            if (reg.reservationOf(id).isEmpty()) {
                reg.tryReserve(id, LoungeParticipationRegistry.GameKind.DARTS, session.installId(),
                        session.matchId(), LoungeParticipationRegistry.State.ACTIVE_MATCH, now);
            } else {
                reg.markActiveMatch(id, session.matchId(), now);
            }
        }
    }

    private void registryMarkSettlement(DartSession session) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || session == null) {
            return;
        }
        long now = System.currentTimeMillis();
        for (UUID id : session.playerUuids()) {
            reg.markSettlementPending(id, now);
        }
    }

    private void registryReleaseAll(DartSession session) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || session == null) {
            return;
        }
        for (UUID id : session.playerUuids()) {
            reg.reservationOf(id)
                    .filter(res -> res.gameKind() == LoungeParticipationRegistry.GameKind.DARTS
                            && session.installId().equals(res.installId()))
                    .ifPresent(res -> reg.release(id, res.generation()));
        }
    }

    private void registryReleasePlayer(UUID playerId, String installId) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || playerId == null || installId == null) {
            return;
        }
        reg.reservationOf(playerId)
                .filter(res -> res.gameKind() == LoungeParticipationRegistry.GameKind.DARTS
                        && installId.equals(res.installId()))
                .ifPresent(res -> reg.release(playerId, res.generation()));
    }

    public void spawnVisuals(InstallationRecord rec) {
        if (rec == null || rec.type() != LoungeType.DARTS) {
            return;
        }
        installations.put(rec.id(), rec);
        DartboardVisuals vis = visualsByInstall.computeIfAbsent(rec.id(), k -> new DartboardVisuals(rec));
        vis.spawn(rec);
        DartSession session = sessionsByInstall.get(rec.id());
        if (session != null) {
            session.setInstallation(rec);
            updateSessionChalkboards(session, vis);
        } else {
            vis.setIdleChalkboards();
        }
    }

    public void despawnVisuals(String installId) {
        if (installId == null) {
            return;
        }
        DartSession session = sessionsByInstall.remove(installId);
        if (session != null) {
            registryReleaseAll(session);
            cleanupPlayerMappings(session);
            if (session.stakeMinor() > 0L && !session.isEscrowSettled() && escrow.hasActiveEscrow(session.matchId())) {
                session.markEscrowSettled();
                escrow.cancelAndReleaseBoth(session.matchId(), System.currentTimeMillis());
            }
            notifyPlayers(session, "ダーツボードが撤去されたためゲームを終了しました。", NamedTextColor.YELLOW);
        }
        DartboardVisuals vis = visualsByInstall.remove(installId);
        if (vis != null) {
            vis.despawn();
        }
        installations.remove(installId);
    }

    public void refreshVisuals(InstallationRecord rec) {
        if (rec == null || rec.type() != LoungeType.DARTS) {
            return;
        }
        installations.put(rec.id(), rec);
        DartboardVisuals vis = visualsByInstall.get(rec.id());
        if (vis == null || !vis.isSpawned()) {
            spawnVisuals(rec);
            return;
        }
        DartSession session = sessionsByInstall.get(rec.id());
        if (session != null) {
            session.setInstallation(rec);
            updateSessionChalkboards(session, vis);
        } else {
            vis.setIdleChalkboards();
        }
    }

    public boolean hasActiveMatch(String installId) {
        return installId != null && sessionsByInstall.containsKey(installId);
    }

    public boolean isPlayerInMatch(UUID playerId) {
        return playerId != null && installByPlayer.containsKey(playerId);
    }

    public String activeInstallIdForPlayer(UUID playerId) {
        return playerId == null ? null : installByPlayer.get(playerId);
    }

    public Optional<DartSession> sessionForInstall(String installId) {
        return installId == null ? Optional.empty() : Optional.ofNullable(sessionsByInstall.get(installId));
    }

    public Optional<DartSession> sessionForPlayer(UUID playerId) {
        String installId = activeInstallIdForPlayer(playerId);
        return installId == null ? Optional.empty() : sessionForInstall(installId);
    }

    public void startSoloGame(InstallationRecord rec, Player player, Mode mode, boolean doubleOut) {
        if (shuttingDown || rec == null || player == null || mode == null || rec.type() != LoungeType.DARTS) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (isPlayerInMatch(playerId) || externalMatchCheck.test(playerId)) {
            sendMsg(player, "すでに別のゲームに参加中です。先に離脱してください。", NamedTextColor.RED);
            return;
        }
        if (hasActiveMatch(rec.id())) {
            sendMsg(player, "このダーツボードは現在使用中です。", NamedTextColor.RED);
            return;
        }
        ensureVisualsSpawned(rec);
        DartSession session = new DartSession(
                UUID.randomUUID(), rec, mode, doubleOut, 1, 0L, playerId, player.getName(), State.AIMING);
        session.initRules();
        sessionsByInstall.put(rec.id(), session);
        installByPlayer.put(playerId, rec.id());
        registryReserveLobby(playerId, session);
        registryMarkActive(session);

        DartboardVisuals vis = visualsByInstall.get(rec.id());
        if (vis != null) {
            updateSessionChalkboards(session, vis);
        }
        sendMsg(player, "ソロダーツ開始: " + DartboardVisuals.formatModeTitle(mode, doubleOut)
                + " (クリックでタイミング開始、2回目で投擲)", NamedTextColor.GREEN);
    }

    public void openOrJoinLobby(
            InstallationRecord rec, Player player, Mode mode, boolean doubleOut, int maxPlayers, long stakeMinor) {
        if (shuttingDown || rec == null || player == null || rec.type() != LoungeType.DARTS) {
            return;
        }
        UUID playerId = player.getUniqueId();
        DartSession existing = sessionsByInstall.get(rec.id());
        if (existing != null) {
            if (existing.state() != State.LOBBY) {
                sendMsg(player, "このダーツボードは現在対戦中です。", NamedTextColor.RED);
                return;
            }
            if (existing.playerUuids().contains(playerId)) {
                sendMsg(player, "すでにロビーに参加しています (" + existing.summaryLine() + ")。", NamedTextColor.YELLOW);
                return;
            }
            if (isPlayerInMatch(playerId) || externalMatchCheck.test(playerId)) {
                sendMsg(player, "すでに別のゲームに参加中です。先に離脱してください。", NamedTextColor.RED);
                return;
            }
            if (existing.isLockingEscrow() || existing.playerUuids().size() >= existing.maxPlayers()) {
                sendMsg(player, "このロビーは満員です。", NamedTextColor.RED);
                return;
            }
            existing.addLobbyPlayer(playerId, player.getName());
            installByPlayer.put(playerId, rec.id());
            registryReserveLobby(playerId, existing);
            DartboardVisuals vis = visualsByInstall.get(rec.id());
            if (vis != null) {
                updateSessionChalkboards(existing, vis);
            }
            notifyPlayers(existing, player.getName() + " が参加しました ("
                    + existing.playerUuids().size() + "/" + existing.maxPlayers() + "人)", NamedTextColor.AQUA);
            if (existing.playerUuids().size() >= existing.maxPlayers()) {
                if (existing.stakeMinor() > 0L) {
                    beginWagerLockAndStart(existing);
                } else {
                    beginMatch(existing);
                }
            }
            return;
        }

        if (isPlayerInMatch(playerId) || externalMatchCheck.test(playerId)) {
            sendMsg(player, "すでに別のゲームに参加中です。先に離脱してください。", NamedTextColor.RED);
            return;
        }
        int clampedMax = Math.max(2, Math.min(4, maxPlayers));
        long safeStake = Math.max(0L, stakeMinor);
        if (safeStake > 0L && clampedMax != 2) {
            sendMsg(player, "コイン賭けは 1対1 (2人) 対戦のみ利用できます。", NamedTextColor.RED);
            return;
        }
        if (safeStake > config.maxWagerMinor()) {
            sendMsg(player, "賭け金が上限を超えています。", NamedTextColor.RED);
            return;
        }
        Mode safeMode = mode == null ? Mode.X01_501 : mode;
        ensureVisualsSpawned(rec);
        DartSession lobby = new DartSession(
                UUID.randomUUID(), rec, safeMode, doubleOut, clampedMax, safeStake, playerId, player.getName(), State.LOBBY);
        sessionsByInstall.put(rec.id(), lobby);
        installByPlayer.put(playerId, rec.id());
        registryReserveLobby(playerId, lobby);
        DartboardVisuals vis = visualsByInstall.get(rec.id());
        if (vis != null) {
            updateSessionChalkboards(lobby, vis);
        }
        String stakeText = safeStake > 0L ? " / 賭け " + LoungeConfig.formatCoins(safeStake) + "C" : "";
        sendMsg(player, "ダーツロビーを作成: " + DartboardVisuals.formatModeTitle(safeMode, doubleOut)
                + " (最大" + clampedMax + "人" + stakeText + ")。相手の参加を待っています...", NamedTextColor.GREEN);
    }

    public void startLobbyNow(String installId, Player host) {
        if (shuttingDown || installId == null || host == null) {
            return;
        }
        DartSession session = sessionsByInstall.get(installId);
        if (session == null || session.state() != State.LOBBY) {
            sendMsg(host, "開始できる待機中ロビーがありません。", NamedTextColor.RED);
            return;
        }
        if (!session.hostUuid().equals(host.getUniqueId())) {
            sendMsg(host, "ホストのみ試合を開始できます。", NamedTextColor.RED);
            return;
        }
        if (session.isLockingEscrow()) {
            sendMsg(host, "賭け金ロック処理中です...", NamedTextColor.YELLOW);
            return;
        }
        if (session.stakeMinor() > 0L && session.playerUuids().size() < 2) {
            sendMsg(host, "賭け対戦は 2人揃ってから開始してください。", NamedTextColor.RED);
            return;
        }
        if (session.stakeMinor() > 0L) {
            beginWagerLockAndStart(session);
        } else {
            beginMatch(session);
        }
    }

    public void leaveOrForfeit(Player player, boolean forfeit) {
        if (player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        DartSession session = sessionForPlayer(playerId).orElse(null);
        if (session == null) {
            sendMsg(player, "現在ダーツの試合に参加していません。", NamedTextColor.GRAY);
            return;
        }
        if (session.state() == State.LOBBY) {
            if (session.isLockingEscrow()) {
                sendMsg(player, "賭け金確認中のため少しお待ちください。", NamedTextColor.YELLOW);
                return;
            }
            if (session.hostUuid().equals(playerId) || session.playerUuids().size() <= 1) {
                notifyPlayers(session, "ホストが離脱したためロビーを解散しました。", NamedTextColor.YELLOW);
                endSessionAndResetIdle(session);
            } else {
                session.removeLobbyPlayer(playerId);
                installByPlayer.remove(playerId);
                registryReleasePlayer(playerId, session.installId());
                DartboardVisuals vis = visualsByInstall.get(session.installId());
                if (vis != null) {
                    updateSessionChalkboards(session, vis);
                }
                sendMsg(player, "ロビーから退出しました。", NamedTextColor.YELLOW);
            }
            return;
        }
        if (session.state() == State.FINISHED) {
            installByPlayer.remove(playerId);
            sendMsg(player, "試合はすでに終了しています。", NamedTextColor.GRAY);
            return;
        }
        if (session.playerUuids().size() <= 1) {
            sendMsg(player, "ソロゲームを終了しました。", NamedTextColor.YELLOW);
            endSessionAndResetIdle(session);
            return;
        }
        if (canCancelWithoutForfeit(forfeit, session.state(), totalDartsThrown(session))) {
            notifyPlayers(session, player.getName() + " が投擲前に退出したため対戦をキャンセルしました。", NamedTextColor.YELLOW);
            endSessionAndResetIdle(session);
            return;
        }
        handleForfeitOrElimination(session, playerId, forfeit ? "棄権" : "退出");
    }

    public boolean throwFromCommand(Player player, Double explicitU, Double explicitV) {
        if (shuttingDown || player == null) {
            return false;
        }
        DartSession session = sessionForPlayer(player.getUniqueId()).orElse(null);
        if (session == null || session.rules() == null) {
            sendMsg(player, "現在ダーツの試合に参加していません。", NamedTextColor.RED);
            return false;
        }
        if (session.state() != State.AIMING && session.state() != State.TIMING) {
            sendMsg(player, "今は投げられません (状態: " + session.state().name() + ")。", NamedTextColor.YELLOW);
            return false;
        }
        if (!player.getUniqueId().equals(session.activePlayerUuid())) {
            sendMsg(player, "今はあなたの番ではありません。", NamedTextColor.RED);
            return false;
        }
        if (!isPlayerWithinRange(player, session)) {
            sendMsg(player, "ダーツボードから8m以内でしか投げられません。", NamedTextColor.RED);
            return false;
        }
        boolean hasExplicitU = explicitU != null;
        boolean hasExplicitV = explicitV != null;
        if (hasExplicitU != hasExplicitV) {
            sendMsg(player, "座標はUとVの両方を指定してください。", NamedTextColor.RED);
            return false;
        }
        if (hasExplicitU
                && !canUseDirectSpecification(player.hasPermission(ADMIN_PERMISSION),
                        session.stakeMinor(), session.playerUuids().size() <= 1)) {
            sendMsg(player, "座標の直指定は管理者権限・非賭け・ソロ練習のみ利用できます。", NamedTextColor.RED);
            return false;
        }
        if (hasExplicitU) {
            if (!Double.isFinite(explicitU) || !Double.isFinite(explicitV)) {
                return false;
            }
            Vec2 clamped = DartboardVisuals.clampAim(explicitU, explicitV);
            launchDartFlight(session, player, clamped.u(), clamped.v());
            return true;
        }
        // No-argument general path: identical timing flow to a normal click, so the
        // timing bar and scatter can never be bypassed via /lounge throw.
        if (session.state() == State.AIMING) {
            session.lockAimForTiming();
            DartboardVisuals vis = visualsByInstall.get(session.installId());
            if (vis != null) {
                vis.updateReticle(session.lockedAimU(), session.lockedAimV(), true);
            }
            return true;
        }
        double angle = ThreadLocalRandom.current().nextDouble(Math.PI * 2.0);
        double rFrac = Math.sqrt(ThreadLocalRandom.current().nextDouble());
        Vec2 impact = timingImpact(session, angle, rFrac);
        launchDartFlight(session, player, impact.u(), impact.v());
        return true;
    }

    public boolean handleInteractEntity(Player player, String installId, boolean leftClick) {
        if (shuttingDown || player == null || installId == null) {
            return false;
        }
        DartSession session = sessionsByInstall.get(installId);
        if (session == null) {
            return false;
        }
        if (session.state() == State.LOBBY) {
            if (session.playerUuids().contains(player.getUniqueId())) {
                sendMsg(player, session.summaryLine() + " (/lounge start で開始)", NamedTextColor.AQUA);
            } else {
                openOrJoinLobby(
                        session.installation(),
                        player,
                        session.mode(),
                        session.doubleOut(),
                        session.maxPlayers(),
                        session.stakeMinor());
            }
            return true;
        }
        if (player.getUniqueId().equals(session.activePlayerUuid())
                && (session.state() == State.AIMING || session.state() == State.TIMING)) {
            return handlePlayerClick(player, leftClick);
        }
        sendMsg(player, "観戦中: " + session.summaryLine(), NamedTextColor.GRAY);
        return true;
    }

    public boolean handlePlayerClick(Player player, boolean leftClick) {
        if (shuttingDown || player == null) {
            return false;
        }
        DartSession session = sessionForPlayer(player.getUniqueId()).orElse(null);
        if (session == null || session.rules() == null) {
            return false;
        }
        UUID playerId = player.getUniqueId();
        if (!playerId.equals(session.activePlayerUuid())) {
            return false;
        }
        if (!isPlayerWithinRange(player, session)) {
            LoungeActionBarCompat.show("FuguLounge", player, Component.text("ダーツボードから8m以内で操作してください", NamedTextColor.RED));
            return false;
        }
        Long prevTick = lastClickTick.get(playerId);
        if (isClickDebounced(tickCounter, prevTick)) {
            return true;
        }
        lastClickTick.put(playerId, tickCounter);
        if (session.state() == State.AIMING) {
            session.lockAimForTiming();
            DartboardVisuals vis = visualsByInstall.get(session.installId());
            if (vis != null) {
                vis.updateReticle(session.lockedAimU(), session.lockedAimV(), true);
            }
            return true;
        }
        if (session.state() == State.TIMING) {
            if (!leftClick && player.isSneaking()) {
                session.setState(State.AIMING);
                LoungeActionBarCompat.show("FuguLounge", player, Component.text("タイミングをキャンセルしました", NamedTextColor.YELLOW));
                return true;
            }
            double angle = ThreadLocalRandom.current().nextDouble(Math.PI * 2.0);
            double rFrac = Math.sqrt(ThreadLocalRandom.current().nextDouble());
            Vec2 impact = timingImpact(session, angle, rFrac);
            launchDartFlight(session, player, impact.u(), impact.v());
            return true;
        }
        return session.state() == State.FLIGHT || session.state() == State.TURN_PAUSE;
    }

    public void handlePlayerQuit(UUID playerId) {
        if (playerId == null) {
            return;
        }
        if (participationRegistry != null) {
            participationRegistry.handlePlayerQuit(playerId);
        }
        lastClickTick.remove(playerId);
        DartSession session = sessionForPlayer(playerId).orElse(null);
        if (session == null) {
            return;
        }
        if (session.state() == State.LOBBY) {
            if (session.isLockingEscrow()) {
                session.markDisconnected(playerId, System.currentTimeMillis());
                if (allActivePlayersDisconnected(session)) {
                    endSessionAndResetIdle(session);
                }
                return;
            }
            if (session.hostUuid().equals(playerId) || session.playerUuids().size() <= 1) {
                notifyPlayers(session, "ホストが切断したためロビーを終了しました。", NamedTextColor.YELLOW);
                endSessionAndResetIdle(session);
            } else {
                session.removeLobbyPlayer(playerId);
                installByPlayer.remove(playerId);
                DartboardVisuals vis = visualsByInstall.get(session.installId());
                if (vis != null) {
                    updateSessionChalkboards(session, vis);
                }
            }
            return;
        }
        if (session.state() == State.FINISHED) {
            installByPlayer.remove(playerId);
            return;
        }
        if (session.playerUuids().size() <= 1) {
            endSessionAndResetIdle(session);
            return;
        }
        long deadlineMs = System.currentTimeMillis() + config.reconnectGraceSeconds() * 1000L;
        session.markDisconnected(playerId, deadlineMs);
        if (allActivePlayersDisconnected(session)) {
            endSessionAndResetIdle(session);
            return;
        }
        notifyPlayers(
                session,
                session.playerName(playerId) + " が切断しました。復帰猶予 "
                        + config.reconnectGraceSeconds() + " 秒...",
                NamedTextColor.YELLOW);
        DartboardVisuals vis = visualsByInstall.get(session.installId());
        if (vis != null) {
            vis.updateReticle(0, 0, false);
            updateSessionChalkboards(session, vis);
        }
    }

    public void handlePlayerJoin(Player player) {
        if (player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        DartSession session = sessionForPlayer(playerId).orElse(null);
        if (session == null) {
            return;
        }
        session.setPlayerName(playerId, player.getName());
        if (session.isDisconnected(playerId)) {
            session.markReconnected(playerId);
            notifyPlayers(session, player.getName() + " が試合に復帰しました！", NamedTextColor.GREEN);
            DartboardVisuals vis = visualsByInstall.get(session.installId());
            if (vis != null) {
                updateSessionChalkboards(session, vis);
            }
        }
    }

    public void tick() {
        tickCounter++;
        tick(System.currentTimeMillis());
    }

    /** Deterministic tick (tests drive throw timeouts with explicit clocks). */
    public void tick(long nowMs) {
        if (shuttingDown || sessionsByInstall.isEmpty()) {
            return;
        }
        for (DartSession session : List.copyOf(sessionsByInstall.values())) {
            tickSession(session, nowMs);
        }
    }

    public void shutdown() {
        shuttingDown = true;
        // Safe shutdown: visuals/tasks only. Active/settled escrow is never
        // cancelled here; only lobby-seated reservations are released.
        if (participationRegistry != null) {
            for (DartSession session : List.copyOf(sessionsByInstall.values())) {
                if (session.state() != State.LOBBY) {
                    continue;
                }
                for (UUID id : session.playerUuids()) {
                    var res = participationRegistry.reservationOf(id);
                    if (res.isPresent() && res.get().state() == LoungeParticipationRegistry.State.LOBBY_SEATED) {
                        participationRegistry.release(id, res.get().generation());
                    }
                }
            }
        }
        sessionsByInstall.clear();
        installByPlayer.clear();
        lastClickTick.clear();
        for (DartboardVisuals vis : List.copyOf(visualsByInstall.values())) {
            vis.despawn();
        }
        visualsByInstall.clear();
        installations.clear();
    }

    // ---- Internal Helpers ----

    private void tickSession(DartSession session, long nowMs) {
        DartboardVisuals vis = visualsByInstall.get(session.installId());
        if (vis == null) {
            return;
        }
        tickWobbles(session, vis);

        if (session.state() != State.LOBBY && session.state() != State.FINISHED) {
            if (checkDisconnectTimeouts(session, nowMs)) {
                return;
            }
        }

        if (session.playerUuids().size() >= 2 && session.turnStartedMs() <= 0L
                && (session.state() == State.AIMING || session.state() == State.TIMING)) {
            session.resetTurnClock(nowMs);
        }
        if (session.isTurnTimedOut(nowMs)) {
            handleThrowTimeout(session, vis, nowMs);
            return;
        }

        switch (session.state()) {
            case LOBBY -> {
                // Waiting for players or escrow lock.
            }
            case AIMING -> tickAiming(session, vis);
            case TIMING -> tickTiming(session, vis);
            case FLIGHT -> tickFlight(session, vis);
            case TURN_PAUSE -> tickTurnPause(session, vis, nowMs);
            case FINISHED -> tickFinished(session);
        }
    }

    private void tickWobbles(DartSession session, DartboardVisuals vis) {
        int[] wobbles = session.wobbleTicks();
        for (int slot = 0; slot < wobbles.length; slot++) {
            int w = wobbles[slot];
            if (w >= 0) {
                w++;
                if (w <= 3) {
                    vis.updateWobbleDart(slot, DartboardVisuals.wobbleDegreesAtTick(w));
                    wobbles[slot] = w;
                } else {
                    wobbles[slot] = -1;
                }
            }
        }
    }

    private boolean checkDisconnectTimeouts(DartSession session, long nowMs) {
        for (Map.Entry<UUID, Long> entry : List.copyOf(session.disconnectedDeadlinesMs().entrySet())) {
            if (nowMs >= entry.getValue()) {
                handleForfeitOrElimination(session, entry.getKey(), "切断タイムアウト");
                return true;
            }
        }
        return false;
    }

    private void tickAiming(DartSession session, DartboardVisuals vis) {
        UUID activeId = session.activePlayerUuid();
        if (activeId == null || session.isDisconnected(activeId)) {
            vis.updateReticle(0, 0, false);
            return;
        }
        long t = session.incrementAimTicks();
        InstallationRecord rec = session.installation();
        Player active = Bukkit.getPlayer(activeId);
        if (active != null && active.isOnline() && active.getWorld().getName().equals(rec.world())) {
            Location eye = active.getEyeLocation();
            Vector dir = eye.getDirection();
            Vec3 rayOrigin = new Vec3(eye.getX(), eye.getY(), eye.getZ());
            Vec3 rayDir = new Vec3(dir.getX(), dir.getY(), dir.getZ());
            Optional<Vec2> hit = DartboardVisuals.raycastBoardPlane(
                    rec.origin(), rec.facing(), rayOrigin, rayDir, DartboardVisuals.MAX_AIM_DISTANCE);
            if (hit.isPresent()) {
                Vec2 clamped = DartboardVisuals.clampAim(hit.get().u(), hit.get().v());
                session.setBaseAim(clamped.u(), clamped.v());
            }
        }
        boolean sneaking = active != null && active.isSneaking();
        Vec2 swayed = DartboardVisuals.applyBreathingSway(session.baseAimU(), session.baseAimV(), t, sneaking);
        session.setAim(swayed.u(), swayed.v());
        vis.updateReticle(swayed.u(), swayed.v(), true);
        if (t % 10L == 0L) {
            vis.spawnOcheParticles();
        }
    }

    private void tickTiming(DartSession session, DartboardVisuals vis) {
        UUID activeId = session.activePlayerUuid();
        if (activeId == null || session.isDisconnected(activeId)) {
            session.setState(State.AIMING);
            vis.updateReticle(0, 0, false);
            return;
        }
        int tt = session.incrementTimingTicks();
        double cursor = DartboardVisuals.timingCursorAtTick(tt);
        vis.updateReticle(session.lockedAimU(), session.lockedAimV(), true);
        Player active = Bukkit.getPlayer(activeId);
        if (active != null && active.isOnline() && session.rules() != null) {
            int score = session.rules().score(session.rules().activePlayerIndex());
            LoungeActionBarCompat.show("FuguLounge", active,
                    DartboardVisuals.renderTimingBarComponent(cursor, session.rules().dartInTurn() + 1, score));
        }
        if (tt % 10 == 0) {
            vis.spawnOcheParticles();
        }
    }

    private void tickFlight(DartSession session, DartboardVisuals vis) {
        int ft = session.flightTicks();
        List<FlightSample> samples = session.flightSamples();
        if (ft < samples.size()) {
            FlightSample s = samples.get(ft);
            vis.updateFlightDart(session.flightDartSlot(), s.position(), s.yawDegrees(), s.pitchDegrees());
            session.setFlightTicks(ft + 1);
            return;
        }
        onDartImpact(session, vis);
    }

    private void handleThrowTimeout(DartSession session, DartboardVisuals vis, long nowMs) {
        UUID activeId = session.activePlayerUuid();
        if (activeId == null || session.rules() == null) {
            return;
        }
        int count = session.registerTimeout(activeId);
        // Record a MISS throw for the timed-out dart.
        ThrowOutcome outcome = session.rules().recordThrow(DartboardScoring.score(2.0, 0.0));

        if (count >= DartSession.MAX_CONSECUTIVE_TIMEOUTS) {
            List<UUID> remaining = session.remainingActivePlayers();
            if (remaining.size() <= 2) {
                UUID winner = remaining.stream().filter(id -> !id.equals(activeId)).findFirst().orElse(null);
                notifyPlayers(session, session.playerName(activeId) + " の2連続タイムアウトにより敗北", NamedTextColor.YELLOW);
                if (winner != null) {
                    finalizeMatch(session, vis, winner, activeId);
                } else {
                    endSessionAndResetIdle(session);
                }
                return;
            }
            session.markEliminated(activeId);
            while (!session.rules().isFinished() && session.isEliminated(session.rules().activePlayer())) {
                session.rules().recordThrow(DartboardScoring.score(2.0, 0.0));
            }
            if (session.rules().isFinished()) {
                finalizeMatch(session, vis, null, null);
                return;
            }
        }

        if (session.rules().isFinished() || outcome.won() || outcome.draw()) {
            finalizeMatch(session, vis, null, null);
            return;
        }
        session.resetTurnClock(nowMs);
        if (outcome.turnEnded()) {
            session.resetTurnPauseTicks();
            session.setState(State.TURN_PAUSE);
        } else {
            session.setState(State.AIMING);
        }
        if (vis != null) {
            vis.updateReticle(0, 0, false);
            updateSessionChalkboards(session, vis);
        }
        notifyPlayers(session, session.playerName(activeId) + " の30秒タイムアウト（MISS記録）", NamedTextColor.YELLOW);
    }

    private void tickTurnPause(DartSession session, DartboardVisuals vis, long nowMs) {
        if (session.incrementTurnPauseTicks() < TURN_PAUSE_TICKS) {
            return;
        }
        vis.clearDarts();
        session.resetWobbles();
        session.resetTurnPauseTicks();
        session.setLastHit(null);
        session.setLastCalloutOverride("");
        session.setState(State.AIMING);
        session.resetTurnClock(nowMs);
        updateSessionChalkboards(session, vis);
        UUID nextId = session.activePlayerUuid();
        if (nextId != null) {
            notifyPlayers(session, "▶ " + session.playerName(nextId) + " の番です！", NamedTextColor.AQUA);
        }
    }

    private void tickFinished(DartSession session) {
        if (session.incrementPostMatchTicks() >= POST_MATCH_RESET_TICKS) {
            endSessionAndResetIdle(session);
        }
    }

    private void launchDartFlight(DartSession session, Player shooter, double impactU, double impactV) {
        InstallationRecord rec = session.installation();
        DartboardVisuals vis = visualsByInstall.get(session.installId());
        if (vis == null) {
            ensureVisualsSpawned(rec);
            vis = visualsByInstall.get(session.installId());
        }
        Vec3 start;
        if (shooter != null && shooter.isOnline() && shooter.getWorld().getName().equals(rec.world())) {
            Location eye = shooter.getEyeLocation();
            start = new Vec3(
                    eye.getX() + 0.14 * rec.facing().rightX(),
                    eye.getY() - 0.10,
                    eye.getZ() + 0.14 * rec.facing().rightZ());
        } else {
            Vec3 wallFront = LoungeGeometry.dartWallFaceCenter(rec.origin(), rec.facing());
            start = new Vec3(
                    wallFront.x() + DartboardVisuals.OCHE_DISTANCE * rec.facing().modX(),
                    wallFront.y() + 0.25,
                    wallFront.z() + DartboardVisuals.OCHE_DISTANCE * rec.facing().modZ());
        }
        Vec3 end = LoungeGeometry.dartLocalToWorld(rec.origin(), rec.facing(), impactU, impactV);
        List<FlightSample> samples = ParabolicFlight.computeDefault(start, end);
        int dartSlot = session.rules().dartInTurn();
        int playerIdx = session.rules().activePlayerIndex();
        if (vis != null) {
            vis.updateReticle(0, 0, false);
            FlightSample first = samples.get(0);
            vis.spawnFlightDart(dartSlot, playerIdx, start, first.yawDegrees(), first.pitchDegrees());
        }
        session.startFlight(dartSlot, playerIdx, impactU, impactV, samples);
    }

    private void onDartImpact(DartSession session, DartboardVisuals vis) {
        vis.pinImpactDart(session.flightDartSlot(), session.flightImpactU(), session.flightImpactV());
        session.startWobble(session.flightDartSlot());

        HitResult hit = DartboardScoring.score(session.flightImpactU(), session.flightImpactV());
        session.setLastHit(hit);
        ThrowOutcome outcome = session.rules().recordThrow(hit);
        // A normal throw resets that player's consecutive-timeout count.
        session.resetConsecutiveTimeouts(outcome.player());
        session.setLastCalloutOverride(outcome.callout());
        vis.playImpactFx(session.flightImpactU(), session.flightImpactV(), hit, outcome);

        String shooterName = session.playerName(outcome.player());
        String callout = DartboardVisuals.formatCallout(outcome.callout(), hit);
        String suffix = callout.isEmpty() ? "" : " — " + callout;
        notifyPlayers(session, "🎯 " + shooterName + ": " + hit.displayJp() + suffix, NamedTextColor.GOLD);

        while (!session.rules().isFinished() && session.isEliminated(session.rules().activePlayer())) {
            session.rules().recordThrow(DartboardScoring.score(2.0, 0.0));
        }

        if (session.rules().isFinished() || outcome.won() || outcome.draw()) {
            finalizeMatch(session, vis, null, null);
        } else if (outcome.turnEnded()) {
            session.resetTurnPauseTicks();
            session.setState(State.TURN_PAUSE);
            updateSessionChalkboards(session, vis);
        } else {
            session.setState(State.AIMING);
            session.resetTurnClock(System.currentTimeMillis());
            updateSessionChalkboards(session, vis);
        }
    }

    private void beginWagerLockAndStart(DartSession session) {
        List<UUID> ps = session.playerUuids();
        if (ps.size() != 2 || session.isLockingEscrow()) {
            return;
        }
        session.setLockingEscrow(true);
        registryMarkLocking(session);
        notifyPlayers(session, "賭け金 (" + LoungeConfig.formatCoins(session.stakeMinor()) + "C) を確認中...", NamedTextColor.YELLOW);
        long nowMs = System.currentTimeMillis();
        escrow.lockBoth(session.matchId(), ps.get(0), ps.get(1), session.stakeMinor(), nowMs)
                .whenComplete((result, err) -> {
                    if (shuttingDown || !plugin.isEnabled()) {
                        if (result != null && result.ok()) {
                            escrow.cancelAndReleaseBoth(session.matchId(), System.currentTimeMillis());
                        }
                        return;
                    }
                    runOnMain(() -> {
                        DartSession current = sessionsByInstall.get(session.installId());
                        if (shuttingDown || !plugin.isEnabled() || current != session) {
                            if (result != null && result.ok()) {
                                escrow.cancelAndReleaseBoth(session.matchId(), System.currentTimeMillis());
                            }
                            return;
                        }
                        session.setLockingEscrow(false);
                        if (err != null || result == null || !result.ok()) {
                            String failName = result != null && result.failedPlayer() != null
                                    ? session.playerName(result.failedPlayer())
                                    : "プレイヤー";
                            String reason = (result != null && result.nsf()) ? "残高不足" : "エスクローエラー";
                            notifyPlayers(session, failName + " の" + reason + "のため賭け対戦をキャンセルしました。", NamedTextColor.RED);
                            endSessionAndResetIdle(session);
                            return;
                        }
                        for (UUID id : session.playerUuids()) {
                            Player online = Bukkit.getPlayer(id);
                            if (online == null || !online.isOnline() || session.isDisconnected(id) || externalMatchCheck.test(id)) {
                                session.markEscrowSettled();
                                escrow.cancelAndReleaseBoth(session.matchId(), System.currentTimeMillis());
                                notifyPlayers(
                                        session,
                                        "参加者がオフラインまたは別ゲーム中のため賭け対戦をキャンセルしました。",
                                        NamedTextColor.YELLOW);
                                endSessionAndResetIdle(session);
                                return;
                            }
                        }
                        notifyPlayers(session, "賭け金ロック完了！ゲームを開始します！", NamedTextColor.GREEN);
                        beginMatch(session);
                    });
                });
    }

    private void beginMatch(DartSession session) {
        session.initRules();
        session.resetTurnClock(System.currentTimeMillis());
        registryMarkActive(session);
        DartboardVisuals vis = visualsByInstall.get(session.installId());
        if (vis != null) {
            vis.clearDarts();
            updateSessionChalkboards(session, vis);
        }
        UUID first = session.activePlayerUuid();
        notifyPlayers(
                session,
                "ダーツ開始: " + DartboardVisuals.formatModeTitle(session.mode(), session.doubleOut())
                        + " | 先攻: " + session.playerName(first),
                NamedTextColor.GREEN);
    }

    private void handleForfeitOrElimination(DartSession session, UUID quitterId, String reasonLabel) {
        session.markEliminated(quitterId);
        installByPlayer.remove(quitterId);
        List<UUID> remaining = session.remainingActivePlayers();
        DartboardVisuals vis = visualsByInstall.get(session.installId());
        if (remaining.size() <= 1) {
            UUID survivor = remaining.isEmpty() ? null : remaining.get(0);
            notifyPlayers(session, session.playerName(quitterId) + " が" + reasonLabel + "したため試合終了！", NamedTextColor.YELLOW);
            if (survivor != null) {
                finalizeMatch(session, vis, survivor, quitterId);
            } else {
                endSessionAndResetIdle(session);
            }
            return;
        }
        notifyPlayers(session, session.playerName(quitterId) + " が" + reasonLabel + "しました。", NamedTextColor.YELLOW);
        if (quitterId.equals(session.activePlayerUuid()) && session.rules() != null) {
            if (vis != null) {
                vis.clearDarts();
                vis.updateReticle(0, 0, false);
            }
            session.resetWobbles();
            while (!session.rules().isFinished() && session.isEliminated(session.rules().activePlayer())) {
                session.rules().recordThrow(DartboardScoring.score(2.0, 0.0));
            }
            if (session.rules().isFinished()) {
                finalizeMatch(session, vis, null, null);
                return;
            }
            session.setState(State.AIMING);
            session.resetTurnClock(System.currentTimeMillis());
        }
        if (vis != null) {
            updateSessionChalkboards(session, vis);
        }
    }

    private void finalizeMatch(
            DartSession session, DartboardVisuals vis, UUID forcedWinner, UUID forcedLoser) {
        DartRules rules = session.rules();
        boolean draw = forcedWinner == null && rules != null && rules.isDraw();
        UUID winner = forcedWinner != null ? forcedWinner : (rules != null ? rules.winner() : null);

        long nowMs = System.currentTimeMillis();
        if (session.stakeMinor() > 0L && !session.isEscrowSettled()) {
            session.markEscrowSettled();
            if (draw || winner == null) {
                escrow.cancelAndReleaseBoth(session.matchId(), nowMs);
            } else {
                UUID loser = forcedLoser;
                if (loser == null) {
                    for (UUID id : session.playerUuids()) {
                        if (!id.equals(winner)) {
                            loser = id;
                            break;
                        }
                    }
                }
                if (loser != null) {
                    escrow.settleWinner(session.matchId(), winner, loser, nowMs);
                } else {
                    escrow.cancelAndReleaseBoth(session.matchId(), nowMs);
                }
            }
        }

        if (!session.isStatsRecorded()) {
            session.markStatsRecorded();
            persistMatchStats(session, winner, draw, nowMs);
        }

        session.setState(State.FINISHED);
        registryMarkSettlement(session);
        session.resetPostMatchTicks();
        if (vis != null) {
            vis.updateReticle(0, 0, false);
            updateSessionChalkboards(session, vis, winner, draw);
        }

        if (draw) {
            notifyPlayers(session, "🤝 引き分け！", NamedTextColor.YELLOW);
        } else if (winner != null) {
            String wagerNote = session.stakeMinor() > 0L
                    ? " (+" + LoungeConfig.formatCoins(session.stakeMinor()) + "C)"
                    : "";
            notifyPlayers(session, "🏆 勝者: " + session.playerName(winner) + wagerNote, NamedTextColor.GOLD);
        }
    }

    private void persistMatchStats(DartSession session, UUID winner, boolean draw, long nowMs) {
        List<UUID> participants = session.playerUuids();
        DartRules rules = session.rules();
        Mode mode = session.mode();
        long stake = session.stakeMinor();

        record StatsSnapshot(UUID id, String name, boolean win, int countUp, int c180, int bulls, long wagerDelta) {}
        List<StatsSnapshot> rows = new java.util.ArrayList<>(participants.size());
        for (int i = 0; i < participants.size(); i++) {
            UUID id = participants.get(i);
            boolean win = !draw && winner != null && winner.equals(id);
            int countUp = (mode == Mode.COUNT_UP && rules != null) ? rules.score(i) : 0;
            int c180 = rules != null ? rules.oneEighties(i) : 0;
            int bulls = rules != null ? rules.bullsHit(i) : 0;
            long wagerDelta = (stake > 0L && !draw && winner != null) ? (win ? stake : -stake) : 0L;
            rows.add(new StatsSnapshot(id, session.playerName(id), win, countUp, c180, bulls, wagerDelta));
        }

        Runnable writeTask = () -> {
            for (StatsSnapshot row : rows) {
                try {
                    db.recordDartsGame(
                            row.id(), row.name(), row.win(), row.countUp(), row.c180(), row.bulls(), row.wagerDelta(), nowMs);
                } catch (IOException ignored) {
                }
            }
        };
        if (plugin.isEnabled() && !shuttingDown) {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, writeTask);
        } else {
            writeTask.run();
        }
    }

    private void endSessionAndResetIdle(DartSession session) {
        sessionsByInstall.remove(session.installId(), session);
        registryReleaseAll(session);
        cleanupPlayerMappings(session);
        if (session.stakeMinor() > 0L && !session.isEscrowSettled() && escrow.hasActiveEscrow(session.matchId())) {
            session.markEscrowSettled();
            escrow.cancelAndReleaseBoth(session.matchId(), System.currentTimeMillis());
        }
        DartboardVisuals vis = visualsByInstall.get(session.installId());
        if (vis != null) {
            vis.clearDarts();
            vis.updateReticle(0, 0, false);
            vis.setIdleChalkboards();
        }
    }

    private void cleanupPlayerMappings(DartSession session) {
        for (UUID id : session.playerUuids()) {
            installByPlayer.remove(id, session.installId());
            lastClickTick.remove(id);
        }
    }

    static boolean isClickDebounced(long currentTick, Long previousClickTick) {
        return previousClickTick != null && previousClickTick == currentTick;
    }

    /** Timing-bar impact for the locked aim; shared by clicks and the no-argument command path. */
    static Vec2 timingImpact(DartSession session, double angleRad, double radiusFrac) {
        double cursor = DartboardVisuals.timingCursorAtTick(session.timingTicks());
        return DartboardVisuals.applyTimingScatter(
                session.lockedAimU(), session.lockedAimV(), cursor, angleRad, radiusFrac);
    }

    static boolean canCancelWithoutForfeit(boolean forfeit, State state, int totalDartsThrown) {
        return !forfeit
                && state != State.LOBBY
                && state != State.FINISHED
                && state != State.FLIGHT
                && totalDartsThrown == 0;
    }

    private static int totalDartsThrown(DartSession session) {
        DartRules rules = session.rules();
        if (rules == null) {
            return 0;
        }
        int sum = 0;
        int count = rules.players().size();
        for (int i = 0; i < count; i++) {
            sum += rules.totalDartsThrown(i);
        }
        return sum;
    }

    private static boolean allActivePlayersDisconnected(DartSession session) {
        List<UUID> remaining = session.remainingActivePlayers();
        if (remaining.isEmpty()) {
            return true;
        }
        for (UUID id : remaining) {
            if (!session.isDisconnected(id)) {
                return false;
            }
        }
        return true;
    }

    private void ensureVisualsSpawned(InstallationRecord rec) {
        installations.put(rec.id(), rec);
        DartboardVisuals vis = visualsByInstall.get(rec.id());
        if (vis == null || !vis.isSpawned()) {
            spawnVisuals(rec);
        }
    }

    private void updateSessionChalkboards(DartSession session, DartboardVisuals vis) {
        DartRules rules = session.rules();
        boolean draw = rules != null && rules.isDraw();
        UUID winner = rules != null ? rules.winner() : null;
        updateSessionChalkboards(session, vis, winner, draw);
    }

    private void updateSessionChalkboards(
            DartSession session, DartboardVisuals vis, UUID winner, boolean draw) {
        List<UUID> ps = session.playerUuids();
        DartRules rules = session.rules();
        int[] scores = new int[ps.size()];
        int activeIndex = 0;
        Integer winnerIndex = null;
        if (rules != null) {
            activeIndex = rules.activePlayerIndex();
            for (int i = 0; i < ps.size(); i++) {
                scores[i] = rules.score(i);
                if (winner != null && winner.equals(ps.get(i))) {
                    winnerIndex = i;
                }
            }
        } else if (winner != null) {
            for (int i = 0; i < ps.size(); i++) {
                if (winner.equals(ps.get(i))) {
                    winnerIndex = i;
                }
            }
        }
        String leftText = DartboardVisuals.formatLeftChalkboard(
                session.mode(),
                session.doubleOut(),
                session.stakeMinor(),
                session.orderedPlayerNames(),
                scores,
                activeIndex,
                session.state() == State.LOBBY,
                session.maxPlayers(),
                session.state() == State.FINISHED,
                draw,
                winnerIndex,
                session.disconnectedIndices());

        String rightText;
        if (session.state() == State.LOBBY || rules == null) {
            rightText = "ロビー待機中\n" + ps.size() + " / " + session.maxPlayers() + " 人\n\nホスト: "
                    + session.playerName(session.hostUuid())
                    + (session.stakeMinor() > 0L ? "\n賭け: " + LoungeConfig.formatCoins(session.stakeMinor()) + "C" : "");
        } else {
            rightText = DartboardVisuals.formatRightChalkboard(rules, session.lastHit(), session.lastCalloutOverride());
        }
        vis.updateChalkboards(
                Component.text(leftText, NamedTextColor.WHITE),
                Component.text(rightText, NamedTextColor.WHITE));
    }

    private void notifyPlayers(DartSession session, String msg, NamedTextColor color) {
        Component comp = Component.text("[Darts] " + msg, color);
        for (UUID id : session.playerUuids()) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && p.isOnline()) {
                p.sendMessage(comp);
            }
        }
    }

    private static void sendMsg(Player player, String msg, NamedTextColor color) {
        if (player != null && player.isOnline()) {
            player.sendMessage(Component.text("[Darts] " + msg, color));
        }
    }

    private void runOnMain(Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else if (!shuttingDown && plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }
}
