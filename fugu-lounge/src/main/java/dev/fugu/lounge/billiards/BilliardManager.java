package dev.fugu.lounge.billiards;

import dev.fugu.lounge.billiards.BilliardSession.State;
import dev.fugu.lounge.core.BilliardPhysics;
import dev.fugu.lounge.core.BilliardPhysics.AimGuide;
import dev.fugu.lounge.core.BilliardPhysics.BallState;
import dev.fugu.lounge.core.BilliardPhysics.CollisionEvent;
import dev.fugu.lounge.core.BilliardPhysics.ShotTelemetry;
import dev.fugu.lounge.core.BilliardRules;
import dev.fugu.lounge.LoungeParticipationRegistry;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeGeometry.Vec2;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.economy.WagerEscrowCoordinator;
import dev.fugu.lounge.actionbar.LoungeActionBarCompat;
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
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/**
 * Coordinates 3D billiard table visuals, turn input, 160 Hz physics ticking, wager escrow,
 * disconnect grace, and match stats persistence.
 */
public final class BilliardManager {
    private static final double INTERACT_MAX_DISTANCE = 4.5;
    private static final double AIM_MAX_DISTANCE = 5.5;
    /** All throw/shot paths require the player within 8 m of the table centre ([G8-M43-02]). */
    public static final double TABLE_MAX_DISTANCE_METERS = 8.0;
    public static final String ADMIN_PERMISSION = "fugu.lounge.admin";
    private static final Particle.DustOptions GUIDE_WHITE_DUST =
            new Particle.DustOptions(Color.fromRGB(244, 244, 240), 0.32f);
    private static final Particle.DustOptions GUIDE_TARGET_DUST =
            new Particle.DustOptions(Color.fromRGB(245, 218, 138), 0.30f);
    private static final Particle.DustOptions BIH_VALID_DUST =
            new Particle.DustOptions(Color.fromRGB(74, 222, 128), 0.65f);
    private static final Particle.DustOptions BIH_INVALID_DUST =
            new Particle.DustOptions(Color.fromRGB(248, 113, 113), 0.65f);
    private static final Particle.DustOptions WIN_GOLD_DUST =
            new Particle.DustOptions(Color.fromRGB(244, 211, 94), 0.9f);

    private final JavaPlugin plugin;
    private volatile LoungeConfig config;
    private final LoungeDatabase db;
    private final WagerEscrowCoordinator escrow;
    private final Random rng = new Random();

    private final Map<String, BilliardTableVisuals> visualsByInstall = new HashMap<>();
    private final Map<String, BilliardSession> sessionsByInstall = new HashMap<>();
    private final Map<UUID, String> playerToInstall = new HashMap<>();
    private final Set<UUID> lockingChallengers = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> lastClickTick = new HashMap<>();
    private final List<BallState> idleRackBalls = BilliardPhysics.rackEightBall(new Random(182L)).balls();

    private volatile LoungeParticipationRegistry participationRegistry;
    private volatile Predicate<UUID> externalMatchCheck = uuid -> false;
    private volatile boolean shuttingDown = false;
    private long tickCounter = 0L;

    public BilliardManager(
            JavaPlugin plugin, LoungeConfig config, LoungeDatabase db, WagerEscrowCoordinator escrow) {
        this.plugin = plugin;
        this.config = Objects.requireNonNull(config, "config");
        this.db = Objects.requireNonNull(db, "db");
        this.escrow = Objects.requireNonNull(escrow, "escrow");
    }

    public void spawnVisuals(InstallationRecord rec) {
        Objects.requireNonNull(rec, "rec");
        BilliardTableVisuals existing = visualsByInstall.remove(rec.id());
        if (existing != null) {
            existing.despawn();
        }
        BilliardTableVisuals visuals = new BilliardTableVisuals(rec);
        BilliardSession session = sessionsByInstall.get(rec.id());
        List<BallState> balls = session != null ? session.physics().balls() : idleRackBalls;
        Component statusText = session != null ? statusComponent(session) : idleStatusComponent();
        visuals.spawnAll(balls, statusText);
        if (session != null) {
            visuals.syncBalls(balls, session.pocketOrder(), session.pocketDropTicks());
        }
        visualsByInstall.put(rec.id(), visuals);
    }

    public void despawnVisuals(String installId) {
        if (installId == null) {
            return;
        }
        BilliardTableVisuals visuals = visualsByInstall.remove(installId);
        if (visuals != null) {
            visuals.despawn();
        }
    }

    public void refreshVisuals(InstallationRecord rec) {
        Objects.requireNonNull(rec, "rec");
        BilliardSession session = sessionsByInstall.get(rec.id());
        if (session != null) {
            session.setInstallation(rec);
        }
        BilliardTableVisuals visuals = visualsByInstall.get(rec.id());
        if (visuals == null) {
            spawnVisuals(rec);
            return;
        }
        List<BallState> balls = session != null ? session.physics().balls() : idleRackBalls;
        Component statusText = session != null ? statusComponent(session) : idleStatusComponent();
        visuals.refresh(rec, balls, statusText);
        if (session != null) {
            visuals.syncBalls(balls, session.pocketOrder(), session.pocketDropTicks());
        }
    }

    public boolean hasActiveMatch(String installId) {
        return installId != null && sessionsByInstall.containsKey(installId);
    }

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

    /** Direct coordinate/power specification is admin + free-entry + solo only. */
    public static boolean canUseDirectSpecification(boolean hasAdminPermission, long stakeMinor, boolean soloSession) {
        return hasAdminPermission && stakeMinor == 0L && soloSession;
    }

    /** Same-world + within 8 m of the table centre (pure helper for tests). */
    public static boolean isWithinTableRange(boolean sameWorld, double dx, double dy, double dz) {
        if (!sameWorld) {
            return false;
        }
        double max = TABLE_MAX_DISTANCE_METERS;
        return dx * dx + dy * dy + dz * dz <= max * max;
    }

    private void registryReserveLobby(UUID playerId, String installId) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || playerId == null) {
            return;
        }
        if (reg.reservationOf(playerId).isEmpty()) {
            reg.tryReserveLobbySeat(playerId, LoungeParticipationRegistry.GameKind.BILLIARDS, installId,
                    System.currentTimeMillis());
        }
    }

    private void registryMarkLocking(UUID playerId, BilliardSession session) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || playerId == null || session == null) {
            return;
        }
        registryReserveLobby(playerId, session.installId());
        reg.markLockingHold(playerId, System.currentTimeMillis());
    }

    private void registryMarkActive(BilliardSession session) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || session == null) {
            return;
        }
        long now = System.currentTimeMillis();
        java.util.List<UUID> ids = new java.util.ArrayList<>();
        ids.add(session.hostUuid());
        if (session.opponentUuid() != null) {
            ids.add(session.opponentUuid());
        }
        for (UUID id : ids) {
            if (reg.reservationOf(id).isEmpty()) {
                reg.tryReserve(id, LoungeParticipationRegistry.GameKind.BILLIARDS, session.installId(),
                        session.matchId(), LoungeParticipationRegistry.State.ACTIVE_MATCH, now);
            } else {
                reg.markActiveMatch(id, session.matchId(), now);
            }
        }
    }

    private void registryMarkSettlement(BilliardSession session) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || session == null) {
            return;
        }
        long now = System.currentTimeMillis();
        reg.markSettlementPending(session.hostUuid(), now);
        if (session.opponentUuid() != null) {
            reg.markSettlementPending(session.opponentUuid(), now);
        }
    }

    private void registryReleaseAll(BilliardSession session) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || session == null) {
            return;
        }
        reg.release(session.hostUuid());
        if (session.opponentUuid() != null) {
            reg.release(session.opponentUuid());
        }
    }

    private void registryReleaseChallenger(UUID challengerId, String installId) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || challengerId == null || installId == null) {
            return;
        }
        reg.reservationOf(challengerId)
                .filter(res -> res.gameKind() == LoungeParticipationRegistry.GameKind.BILLIARDS
                        && installId.equals(res.installId()))
                .ifPresent(res -> reg.release(challengerId, res.generation()));
    }

    private void registryRestoreHostLobbySeat(UUID hostId, BilliardSession session) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || hostId == null || session == null) {
            return;
        }
        if (sessionsByInstall.get(session.installId()) != session || session.state() != State.LOBBY) {
            return;
        }
        reg.reservationOf(hostId)
                .filter(res -> res.gameKind() == LoungeParticipationRegistry.GameKind.BILLIARDS
                        && session.installId().equals(res.installId())
                        && res.state() == LoungeParticipationRegistry.State.LOCKING_HOLD)
                .ifPresent(res -> reg.transition(hostId, res.generation(),
                        LoungeParticipationRegistry.State.LOBBY_SEATED, System.currentTimeMillis()));
    }

    private void rollbackJoinLobbyReservations(BilliardSession session, UUID challengerId) {
        if (session != null) {
            registryRestoreHostLobbySeat(session.hostUuid(), session);
            registryReleaseChallenger(challengerId, session.installId());
        }
    }

    public boolean isPlayerInMatch(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        return playerToInstall.containsKey(playerId) || lockingChallengers.contains(playerId);
    }

    public String activeInstallIdForPlayer(UUID playerId) {
        return playerId == null ? null : playerToInstall.get(playerId);
    }

    public Optional<BilliardSession> sessionForInstall(String installId) {
        return Optional.ofNullable(installId == null ? null : sessionsByInstall.get(installId));
    }

    public Optional<BilliardSession> sessionForPlayer(UUID playerId) {
        String installId = activeInstallIdForPlayer(playerId);
        return installId == null ? Optional.empty() : sessionForInstall(installId);
    }

    public void startSoloGame(InstallationRecord rec, Player player, BilliardRules.Mode mode) {
        Objects.requireNonNull(rec, "rec");
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(mode, "mode");
        if (rejectIfAlreadyInMatch(player)) {
            return;
        }
        if (hasActiveMatch(rec.id())) {
            sendMsg(player, "§c[ビリヤード] この台は現在使用中です。");
            return;
        }

        BilliardSession session = BilliardSession.createSolo(
                rec, player.getUniqueId(), player.getName(), mode, rng);
        session.setAimAngleRad(BilliardSession.worldYawToTableAimRad(rec.facing(), player.getLocation().getYaw()));
        sessionsByInstall.put(rec.id(), session);
        playerToInstall.put(player.getUniqueId(), rec.id());
        registryReserveLobby(player.getUniqueId(), rec.id());
        registryMarkActive(session);

        BilliardTableVisuals visuals = ensureVisuals(rec);
        visuals.syncBalls(session.physics().balls(), List.of(), Map.of());
        visuals.setStatus(statusComponent(session));
        updateCueVisual(session, visuals, 0.0);

        sendMsg(player, "§a[ビリヤード] §f" + mode.displayName()
                + " を開始しました！視点で狙い、クリックでチャージ、もう一度クリックでショット (Shiftで精密狙い)。");
    }

    public void openLobby(InstallationRecord rec, Player host, BilliardRules.Mode mode, long stakeMinor) {
        Objects.requireNonNull(rec, "rec");
        Objects.requireNonNull(host, "host");
        Objects.requireNonNull(mode, "mode");
        if (mode == BilliardRules.Mode.PRACTICE) {
            startSoloGame(rec, host, mode);
            return;
        }
        if (stakeMinor < 0L || stakeMinor > config.maxWagerMinor()) {
            sendMsg(host, "§c[ビリヤード] 賭け金額が許可範囲外です。");
            return;
        }
        if (rejectIfAlreadyInMatch(host)) {
            return;
        }
        if (hasActiveMatch(rec.id())) {
            sendMsg(host, "§c[ビリヤード] この台は現在使用中です。");
            return;
        }

        BilliardSession session = BilliardSession.createLobby(
                rec, host.getUniqueId(), host.getName(), mode, stakeMinor, rng);
        sessionsByInstall.put(rec.id(), session);
        playerToInstall.put(host.getUniqueId(), rec.id());
        registryReserveLobby(host.getUniqueId(), rec.id());

        BilliardTableVisuals visuals = ensureVisuals(rec);
        visuals.hideCue();
        visuals.syncBalls(session.physics().balls(), List.of(), Map.of());
        visuals.setStatus(statusComponent(session));

        String stakeText = stakeMinor > 0L ? LoungeConfig.formatCoins(stakeMinor) + "コイン" : "無料 (0コイン)";
        sendMsg(host, "§e[ビリヤード] §f" + mode.displayName() + " 対戦ロビーを開きました (賭け: " + stakeText
                + ")。対戦相手が右クリックまたは /lounge accept で参加できます。");
    }

    public void joinLobby(String installId, Player challenger) {
        Objects.requireNonNull(challenger, "challenger");
        BilliardSession session = sessionsByInstall.get(installId);
        if (session == null || session.state() != State.LOBBY) {
            sendMsg(challenger, "§c[ビリヤード] 参加可能な対戦ロビーがありません。");
            return;
        }
        if (challenger.getUniqueId().equals(session.hostUuid())) {
            sendMsg(challenger, "§e[ビリヤード] 対戦相手の参加を待っています (/lounge leave でキャンセル)。");
            return;
        }
        if (rejectIfAlreadyInMatch(challenger)) {
            return;
        }
        if (session.isLockingInProgress()) {
            sendMsg(challenger, "§e[ビリヤード] ただいま賭け金を確認中です…");
            return;
        }
        registryReserveLobby(challenger.getUniqueId(), installId);

        long stake = session.stakeMinor();
        if (stake <= 0L) {
            startTwoPlayerMatch(session, challenger);
            return;
        }

        UUID hostId = session.hostUuid();
        UUID challengerId = challenger.getUniqueId();
        String challengerName = challenger.getName();
        lockingChallengers.add(challengerId);
        session.setLockingInProgress(true);
        registryMarkLocking(hostId, session);
        registryMarkLocking(challengerId, session);
        BilliardTableVisuals visuals = visualsByInstall.get(installId);
        if (visuals != null) {
            visuals.setStatus(Component.text("賭け金ロック中…", NamedTextColor.YELLOW));
        }

        java.util.concurrent.CompletableFuture<WagerEscrowCoordinator.LockResult> lockFuture;
        try {
            lockFuture = escrow.lockBoth(session.matchId(), hostId, challengerId, stake, System.currentTimeMillis());
        } catch (RuntimeException ex) {
            lockingChallengers.remove(challengerId);
            session.setLockingInProgress(false);
            rollbackJoinLobbyReservations(session, challengerId);
            sendMsg(Bukkit.getPlayer(hostId), "§c[ビリヤード] 対戦開始できませんでした: 賭け金の仮押さえに失敗しました");
            sendMsg(challenger, "§c[ビリヤード] 対戦開始できませんでした: 賭け金の仮押さえに失敗しました");
            if (visuals != null) {
                visuals.setStatus(statusComponent(session));
            }
            return;
        }
        lockFuture.whenComplete((result, err) -> {
                    if (shuttingDown || (plugin != null && !plugin.isEnabled())) {
                        lockingChallengers.remove(challengerId);
                        rollbackJoinLobbyReservations(session, challengerId);
                        if (result != null && result.ok()) {
                            escrow.cancelAndReleaseBoth(session.matchId(), System.currentTimeMillis());
                        }
                        return;
                    }
                    runOnMainThread(() -> {
                        lockingChallengers.remove(challengerId);
                        session.setLockingInProgress(false);
                        if (shuttingDown) {
                            rollbackJoinLobbyReservations(session, challengerId);
                            if (result != null && result.ok()) {
                                escrow.cancelAndReleaseBoth(session.matchId(), System.currentTimeMillis());
                            }
                            return;
                        }
                        boolean stillValid = sessionsByInstall.get(installId) == session
                                && session.state() == State.LOBBY;
                        if (!stillValid) {
                            rollbackJoinLobbyReservations(session, challengerId);
                            if (result != null && result.ok()) {
                                escrow.cancelAndReleaseBoth(session.matchId(), System.currentTimeMillis());
                            }
                            return;
                        }

                        if (err != null || result == null || !result.ok()) {
                            rollbackJoinLobbyReservations(session, challengerId);
                            String reason;
                            if (result != null && result.nsf()) {
                                String who = hostId.equals(result.failedPlayer())
                                        ? session.hostName()
                                        : challengerName;
                                reason = who + " の残高が不足しています";
                            } else {
                                reason = "賭け金の仮押さえに失敗しました";
                            }
                            Player hostPlayer = Bukkit.getPlayer(hostId);
                            sendMsg(hostPlayer, "§c[ビリヤード] 対戦開始できませんでした: " + reason);
                            sendMsg(challenger, "§c[ビリヤード] 対戦開始できませんでした: " + reason);
                            if (visuals != null) {
                                visuals.setStatus(statusComponent(session));
                            }
                            return;
                        }

                        Player hostOnline = Bukkit.getPlayer(hostId);
                        Player chalOnline = Bukkit.getPlayer(challengerId);
                        if (isPlayerInMatch(challengerId) || externalMatchCheck.test(challengerId)) {
                            rollbackJoinLobbyReservations(session, challengerId);
                            escrow.cancelAndReleaseBoth(session.matchId(), System.currentTimeMillis());
                            sendMsg(hostOnline, "§c[ビリヤード] 相手が他のゲームに参加中のため賭け金を返金しました。");
                            sendMsg(chalOnline, "§c[ビリヤード] 他のゲームに参加中のため開始できません（賭け金は返金されました）。");
                            if (visuals != null) {
                                visuals.setStatus(statusComponent(session));
                            }
                            return;
                        }
                        if (hostOnline == null || !hostOnline.isOnline() || chalOnline == null || !chalOnline.isOnline()) {
                            rollbackJoinLobbyReservations(session, challengerId);
                            escrow.cancelAndReleaseBoth(session.matchId(), System.currentTimeMillis());
                            sendMsg(hostOnline, "§c[ビリヤード] 相手がオフラインになったため賭け金を返金しました。");
                            sendMsg(chalOnline, "§c[ビリヤード] ホストがオフラインになったため賭け金を返金しました。");
                            if (visuals != null) {
                                visuals.setStatus(statusComponent(session));
                            }
                            return;
                        }

                        session.setWagerLocked(true);
                        startTwoPlayerMatch(session, chalOnline);
                    });
                });
    }

    public void leaveOrForfeit(Player player, boolean forfeit) {
        Objects.requireNonNull(player, "player");
        BilliardSession session = sessionForPlayer(player.getUniqueId()).orElse(null);
        if (session == null) {
            sendMsg(player, "§c[ビリヤード] 参加中のビリヤード対戦はありません。");
            return;
        }

        if (session.state() == State.LOBBY) {
            cleanupAndResetToIdle(session);
            sendMsg(player, "§e[ビリヤード] 対戦ロビーをキャンセルしました。");
            return;
        }

        if (session.state() == State.FINISHED) {
            cleanupAndResetToIdle(session);
            return;
        }

        if (session.opponentUuid() == null) {
            cleanupAndResetToIdle(session);
            sendMsg(player, "§e[ビリヤード] ソロプレイを終了しました。");
            return;
        }

        UUID other = session.otherPlayer(player.getUniqueId());
        if (forfeit || session.totalShotsTaken() >= 1) {
            finishMatch(session, other, player.getName() + " の降参により勝利", true);
            return;
        }

        if (session.isWagerLocked() && session.stakeMinor() > 0L) {
            escrow.cancelAndReleaseBoth(session.matchId(), System.currentTimeMillis());
        }
        Player otherPlayer = Bukkit.getPlayer(other);
        cleanupAndResetToIdle(session);
        sendMsg(player, "§e[ビリヤード] ショット前のため対戦を中止しました（賭け金は返金されました）。");
        sendMsg(otherPlayer, "§e[ビリヤード] " + player.getName() + " が退出したため対戦を中止しました（賭け金は返金されました）。");
    }

    public void rerack(Player player) {
        Objects.requireNonNull(player, "player");
        BilliardSession session = sessionForPlayer(player.getUniqueId()).orElse(null);
        if (session == null) {
            sendMsg(player, "§c[ビリヤード] ビリヤードをプレイ中ではありません。");
            return;
        }
        if (session.opponentUuid() != null || session.stakeMinor() > 0L) {
            sendMsg(player, "§c[ビリヤード] 対戦中はリラックできません (/lounge forfeit で降参可能)。");
            return;
        }
        if (session.state() == State.SIMULATING) {
            sendMsg(player, "§c[ビリヤード] 球が転がっている最中はリラックできません。");
            return;
        }
        session.resetSoloRack(rng);
        session.setAimAngleRad(BilliardSession.worldYawToTableAimRad(
                session.installation().facing(), player.getLocation().getYaw()));
        BilliardTableVisuals visuals = ensureVisuals(session.installation());
        visuals.syncBalls(session.physics().balls(), List.of(), Map.of());
        visuals.setStatus(statusComponent(session));
        updateCueVisual(session, visuals, 0.0);
        sendMsg(player, "§a[ビリヤード] §f球をリラックしました。");
    }

    public boolean shootFromCommand(Player player, int powerPercent, Double explicitYawDeg) {
        return shootFromCommand(player, Integer.valueOf(powerPercent), explicitYawDeg);
    }

    /**
     * Command shot entry point ([G8-M43-02]). Both arguments {@code null} means "confirm with
     * the live gauge": AIMING starts charging, CHARGING fires at the oscillating gauge value.
     * Any explicit power/yaw is a direct specification and is restricted to admin + free-entry
     * solo practice sessions, so general players can never bypass the gauge with
     * {@code /lounge shoot 100}.
     */
    public boolean shootFromCommand(Player player, Integer explicitPowerPercent, Double explicitYawDeg) {
        Objects.requireNonNull(player, "player");
        BilliardSession session = sessionForPlayer(player.getUniqueId()).orElse(null);
        if (session == null || !player.getUniqueId().equals(session.activePlayerUuid())) {
            return false;
        }
        if (session.state() != State.AIMING && session.state() != State.CHARGING) {
            return false;
        }
        if (session.disconnectedPlayerUuid() != null) {
            return false;
        }
        if (!isWithinDistance(player, session.installation(), TABLE_MAX_DISTANCE_METERS)) {
            sendMsg(player, "§c[ビリヤード] テーブルから8m以内でしかショットできません。");
            return false;
        }
        boolean directSpecification = explicitPowerPercent != null || explicitYawDeg != null;
        if (directSpecification
                && !canUseDirectSpecification(player.hasPermission(ADMIN_PERMISSION),
                        session.stakeMinor(), session.opponentUuid() == null)) {
            sendMsg(player, "§c[ビリヤード] 強さ・角度の直指定は管理者権限・非賭け・ソロ練習のみ利用できます。");
            return false;
        }
        if (!directSpecification) {
            // No explicit arguments: apply the current look yaw, then toggle the gauge.
            session.setAimAngleRad(BilliardSession.worldYawToTableAimRad(
                    session.installation().facing(), player.getLocation().getYaw()));
            if (session.state() == State.AIMING) {
                session.setState(State.CHARGING);
                session.setChargeTicks(0);
                player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_HAT, SoundCategory.PLAYERS, 0.45f, 1.25f);
                LoungeActionBarCompat.show("FuguLounge", player, Component.text(
                        "パワーゲージ開始！もう一度 /lounge shoot またはクリックでショット", NamedTextColor.GOLD));
                return true;
            }
            double gaugePower01 = BilliardSession.oscillatePower01(session.chargeTicks());
            return fireShot(session, player, gaugePower01);
        }
        // Authorized direct specification (admin + non-stake + solo practice only).
        if (explicitYawDeg != null) {
            if (!Double.isFinite(explicitYawDeg)) {
                sendMsg(player, "§c[ビリヤード] 角度は有限の数値で指定してください。");
                return false;
            }
            session.setAimAngleRad(BilliardSession.worldYawToTableAimRad(
                    session.installation().facing(), explicitYawDeg.floatValue()));
        }
        double power01;
        if (explicitPowerPercent != null) {
            int clampedPct = Math.max(1, Math.min(100, explicitPowerPercent.intValue()));
            power01 = Math.max(0.05, clampedPct / 100.0);
        } else {
            power01 = BilliardSession.oscillatePower01(session.chargeTicks());
        }
        return fireShot(session, player, power01);
    }

    public boolean placeCueBallFromCommand(Player player, double localX, double localZ) {
        Objects.requireNonNull(player, "player");
        BilliardSession session = sessionForPlayer(player.getUniqueId()).orElse(null);
        if (session == null || !player.getUniqueId().equals(session.activePlayerUuid())) {
            return false;
        }
        if (session.state() != State.BALL_IN_HAND) {
            return false;
        }
        if (!isWithinDistance(player, session.installation(), TABLE_MAX_DISTANCE_METERS)) {
            sendMsg(player, "§c[ビリヤード] テーブルから8m以内でしか配置できません。");
            return false;
        }
        if (!canUseDirectSpecification(player.hasPermission(ADMIN_PERMISSION),
                session.stakeMinor(), session.opponentUuid() == null)) {
            sendMsg(player, "§c[ビリヤード] 座標の直指定は管理者権限・非賭け・ソロ練習のみ利用できます。");
            return false;
        }
        return placeCueBall(session, player, localX, localZ);
    }

    public boolean handleInteractEntity(Player player, String installId, boolean leftClick) {
        if (player == null || installId == null) {
            return false;
        }
        BilliardSession session = sessionsByInstall.get(installId);
        if (session == null) {
            return false;
        }
        if (isDuplicateClickThisTick(player.getUniqueId())) {
            return true;
        }
        if (session.state() == State.LOBBY) {
            if (!leftClick && !player.getUniqueId().equals(session.hostUuid())) {
                markClickThisTick(player.getUniqueId());
                joinLobby(installId, player);
                return true;
            }
            return false;
        }
        if (!session.involvesPlayer(player.getUniqueId())) {
            return true;
        }
        if (!player.getUniqueId().equals(session.activePlayerUuid())) {
            LoungeActionBarCompat.show("FuguLounge", player, Component.text("相手プレイヤーの手番です", NamedTextColor.GRAY));
            return true;
        }
        if (!isWithinDistance(player, session.installation(), TABLE_MAX_DISTANCE_METERS)) {
            LoungeActionBarCompat.show("FuguLounge", player, Component.text("テーブルから8m以内で操作してください", NamedTextColor.RED));
            return true;
        }
        markClickThisTick(player.getUniqueId());
        processActiveTurnClick(session, player, leftClick);
        return true;
    }

    public boolean handlePlayerClick(Player player, boolean leftClick) {
        if (player == null) {
            return false;
        }
        BilliardSession session = sessionForPlayer(player.getUniqueId()).orElse(null);
        if (session == null) {
            return false;
        }
        if (isDuplicateClickThisTick(player.getUniqueId())) {
            return true;
        }
        if (!player.getUniqueId().equals(session.activePlayerUuid())) {
            return false;
        }
        State st = session.state();
        if (st != State.AIMING && st != State.CHARGING && st != State.BALL_IN_HAND) {
            return false;
        }
        if (!isWithinDistance(player, session.installation(), INTERACT_MAX_DISTANCE)) {
            return false;
        }
        markClickThisTick(player.getUniqueId());
        processActiveTurnClick(session, player, leftClick);
        return true;
    }

    public void handlePlayerQuit(UUID playerId) {
        if (playerId == null) {
            return;
        }
        if (participationRegistry != null) {
            participationRegistry.handlePlayerQuit(playerId);
        }
        lastClickTick.remove(playerId);
        BilliardSession session = sessionForPlayer(playerId).orElse(null);
        if (session == null) {
            return;
        }
        if (session.state() == State.LOBBY) {
            cleanupAndResetToIdle(session);
            return;
        }
        if (session.opponentUuid() == null || session.state() == State.FINISHED) {
            cleanupAndResetToIdle(session);
            return;
        }

        // Both players disconnected -> cancel and refund safely
        if (session.disconnectedPlayerUuid() != null && !playerId.equals(session.disconnectedPlayerUuid())) {
            if (session.isWagerLocked() && session.stakeMinor() > 0L) {
                escrow.cancelAndReleaseBoth(session.matchId(), System.currentTimeMillis());
            }
            cleanupAndResetToIdle(session);
            return;
        }

        long deadline = System.currentTimeMillis() + config.reconnectGraceSeconds() * 1000L;
        session.setDisconnectedPlayer(playerId, deadline);
        Player opponent = Bukkit.getPlayer(session.otherPlayer(playerId));
        sendMsg(opponent, "§e[ビリヤード] §f" + session.nameFor(playerId) + " が切断しました（復帰猶予 "
                + config.reconnectGraceSeconds() + "秒）。");
        BilliardTableVisuals visuals = visualsByInstall.get(session.installId());
        if (visuals != null) {
            visuals.setStatus(statusComponent(session));
        }
    }

    public void handlePlayerJoin(Player player) {
        if (player == null) {
            return;
        }
        BilliardSession session = sessionForPlayer(player.getUniqueId()).orElse(null);
        if (session == null) {
            return;
        }
        if (player.getUniqueId().equals(session.disconnectedPlayerUuid())) {
            session.clearDisconnectedPlayer();
            Player opponent = Bukkit.getPlayer(session.otherPlayer(player.getUniqueId()));
            sendMsg(player, "§a[ビリヤード] §f対戦に復帰しました！");
            sendMsg(opponent, "§a[ビリヤード] §f" + player.getName() + " が復帰しました。対戦を再開します！");
            BilliardTableVisuals visuals = visualsByInstall.get(session.installId());
            if (visuals != null) {
                visuals.setStatus(statusComponent(session));
            }
        }
    }

    public void tick() {
        tickCounter++;
        tick(System.currentTimeMillis());
    }

    /** Deterministic tick (tests drive shot timeouts with explicit clocks). */
    public void tick(long nowMs) {
        List<BilliardSession> snapshot = new ArrayList<>(sessionsByInstall.values());
        for (BilliardSession session : snapshot) {
            tickSession(session, nowMs);
        }
    }

    public void shutdown() {
        shuttingDown = true;
        // Safe shutdown: visuals/tasks only. Active/settled escrow is never
        // cancelled here; only lobby-seated reservations are released.
        if (participationRegistry != null) {
            for (BilliardSession session : new ArrayList<>(sessionsByInstall.values())) {
                if (session.state() != State.LOBBY) {
                    continue;
                }
                java.util.List<UUID> ids = new java.util.ArrayList<>();
                ids.add(session.hostUuid());
                if (session.opponentUuid() != null) {
                    ids.add(session.opponentUuid());
                }
                for (UUID id : ids) {
                    var res = participationRegistry.reservationOf(id);
                    if (res.isPresent() && res.get().state() == LoungeParticipationRegistry.State.LOBBY_SEATED) {
                        participationRegistry.release(id, res.get().generation());
                    }
                }
            }
        }
        for (BilliardSession session : new ArrayList<>(sessionsByInstall.values())) {
            cleanupSessionMappings(session);
        }
        sessionsByInstall.clear();
        playerToInstall.clear();
        lockingChallengers.clear();
        lastClickTick.clear();
        for (BilliardTableVisuals visuals : new ArrayList<>(visualsByInstall.values())) {
            visuals.despawn();
        }
        visualsByInstall.clear();
    }

    // ---- Internal tick & state machine ----

    private void tickSession(BilliardSession session, long nowMs) {
        int age = session.incrementAndGetTickAge();
        BilliardTableVisuals visuals = visualsByInstall.get(session.installId());

        if (session.disconnectedPlayerUuid() != null) {
            if (visuals != null && age % 20 == 0) {
                visuals.setStatus(statusComponent(session));
            }
            if (nowMs >= session.disconnectDeadlineMs()) {
                UUID dcUuid = session.disconnectedPlayerUuid();
                UUID other = session.otherPlayer(dcUuid);
                if (session.totalShotsTaken() == 0) {
                    if (session.isWagerLocked() && session.stakeMinor() > 0L) {
                        escrow.cancelAndReleaseBoth(session.matchId(), nowMs);
                    }
                    Player onlineOther = Bukkit.getPlayer(other);
                    cleanupAndResetToIdle(session);
                    sendMsg(onlineOther, "§e[ビリヤード] 相手が復帰しなかったため中止しました（賭け金は返金されました）。");
                } else {
                    finishMatch(session, other, session.nameFor(dcUuid) + " の切断タイムアウトにより勝利", true);
                }
            }
            return;
        }

        if (session.isTwoPlayer() && session.turnStartedMs() <= 0L) {
            session.resetTurnClock(nowMs);
        }
        if (session.isTurnTimedOut(nowMs)) {
            handleShotTimeout(session, visuals, nowMs);
            return;
        }

        switch (session.state()) {
            case LOBBY -> {
                if (visuals != null && age % 20 == 0) {
                    visuals.setStatus(statusComponent(session));
                }
            }
            case AIMING -> tickAiming(session, visuals, age);
            case CHARGING -> tickCharging(session, visuals, age);
            case BALL_IN_HAND -> tickBallInHand(session, visuals, age);
            case SIMULATING -> tickSimulating(session, visuals, nowMs);
            case FINISHED -> tickFinished(session, visuals, age);
        }
    }

    private void handleShotTimeout(BilliardSession session, BilliardTableVisuals visuals, long nowMs) {
        UUID active = session.activePlayerUuid();
        UUID other = session.otherPlayer(active);
        int count = session.registerTimeout(active);
        session.setChargeTicks(0);
        if (count >= BilliardSession.MAX_CONSECUTIVE_TIMEOUTS && other != null) {
            finishMatch(session, other,
                    session.nameFor(active) + " の2連続タイムアウトにより敗北", true);
            return;
        }
        // Foul: opponent gets ball-in-hand and the turn passes (empty telemetry
        // is a foul/no-hit shot in every mode).
        if (session.rules() != null) {
            session.rules().evaluateShot(ShotTelemetry.empty(), session.physics().balls());
        }
        if (session.rules() != null && session.rules().isFinished()) {
            finishMatch(session, session.rules().winner(), session.rules().endReason(), false);
            return;
        }
        boolean ballInHand = session.rules() != null && session.rules().isBallInHand();
        session.setState(ballInHand ? State.BALL_IN_HAND : State.AIMING);
        session.resetPlayerYawTracking();
        session.resetTurnClock(nowMs);
        if (visuals != null) {
            if (ballInHand) {
                visuals.hideCue();
            }
            visuals.setStatus(statusComponent(session));
        }
        broadcastToMatch(session, "§e[ビリヤード] §f" + session.nameFor(active)
                + " の45秒タイムアウト（ファウル）→ " + (ballInHand ? "フリーボール" : "手番交代"));
    }

    private void tickAiming(BilliardSession session, BilliardTableVisuals visuals, int age) {
        Player active = Bukkit.getPlayer(session.activePlayerUuid());
        if (active == null || !active.isOnline() || !isWithinDistance(active, session.installation(), AIM_MAX_DISTANCE)) {
            return;
        }
        session.updateAimFromPlayerLook(active.getLocation().getYaw(), active.isSneaking());
        if (visuals != null) {
            updateCueVisual(session, visuals, 0.0);
            if (age % 4 == 0) {
                renderAimGuide(session, visuals);
            }
        }
        if (age % 5 == 0) {
            String hint = active.isSneaking() ? "精密狙い中 (Shift)" : "クリックでチャージ | Shiftで精密狙い";
            LoungeActionBarCompat.show("FuguLounge", active, Component.text(hint, NamedTextColor.GOLD));
        }
    }

    private void tickCharging(BilliardSession session, BilliardTableVisuals visuals, int age) {
        Player active = Bukkit.getPlayer(session.activePlayerUuid());
        if (active == null || !active.isOnline()) {
            session.setState(State.AIMING);
            return;
        }
        int ct = session.incrementAndGetChargeTicks();
        double power01 = BilliardSession.oscillatePower01(ct);
        double pullback = BilliardSession.cuePullbackMeters(power01);
        if (visuals != null) {
            updateCueVisual(session, visuals, pullback);
            if (age % 4 == 0) {
                renderAimGuide(session, visuals);
            }
        }
        NamedTextColor barColor = power01 >= 0.85 ? NamedTextColor.RED
                : (power01 >= 0.50 ? NamedTextColor.GOLD : NamedTextColor.GREEN);
        LoungeActionBarCompat.show("FuguLounge", active, Component.text(BilliardSession.renderPowerBar(power01) + "  クリックでショット / Shift+右で中止", barColor));
    }

    private void tickBallInHand(BilliardSession session, BilliardTableVisuals visuals, int age) {
        Player active = Bukkit.getPlayer(session.activePlayerUuid());
        if (active == null || !active.isOnline()) {
            return;
        }
        boolean kitchenOnly = session.rules() != null && session.rules().isKitchenOnly();
        Location eye = active.getEyeLocation();
        Vector dir = eye.getDirection();
        Vec2 cursor = BilliardSession.raycastFeltLocal(
                eye.getX(), eye.getY(), eye.getZ(),
                dir.getX(), dir.getY(), dir.getZ(),
                session.installation().origin(), session.installation().facing(),
                kitchenOnly, session.previewCueX(), session.previewCueZ());
        boolean valid = session.physics().isCuePlacementValid(cursor.u(), cursor.v(), kitchenOnly);
        session.setPreviewCue(cursor.u(), cursor.v(), valid);

        if (visuals != null) {
            visuals.showCueBallPreview(cursor.u(), cursor.v(), valid);
            if (age % 2 == 0) {
                Location pt = visuals.localToWorldLocation(cursor.u(), BilliardPhysics.BALL_RADIUS + 0.08, cursor.v());
                if (pt != null && pt.getWorld() != null) {
                    pt.getWorld().spawnParticle(Particle.DUST, pt, 1, 0, 0, 0, 0,
                            valid ? BIH_VALID_DUST : BIH_INVALID_DUST);
                }
            }
        }
        if (age % 5 == 0) {
            String msg = valid
                    ? "フリーボール配置 | クリックで手球を置く" + (kitchenOnly ? " (キッチン内)" : "")
                    : "そこには置けません（他の球と重なっています）";
            LoungeActionBarCompat.show("FuguLounge", active, Component.text(msg, valid ? NamedTextColor.GREEN : NamedTextColor.RED));
        }
    }

    private void tickSimulating(BilliardSession session, BilliardTableVisuals visuals, long nowMs) {
        if (session.strokeTicksRemaining() > 0) {
            int rem = session.strokeTicksRemaining() - 1;
            session.setStrokeTicksRemaining(rem);
            if (visuals != null) {
                if (rem > 0) {
                    double pullback = BilliardSession.cuePullbackMeters(session.lockedPower01()) * (rem / 3.0);
                    updateCueVisual(session, visuals, pullback);
                } else {
                    visuals.hideCue();
                }
            }
        }

        BilliardPhysics phys = session.physics();
        phys.stepTick(BilliardPhysics.DEFAULT_TICK_SEC, BilliardPhysics.DEFAULT_SUBSTEPS);
        ShotTelemetry telemetry = phys.telemetry();

        List<CollisionEvent> events = telemetry.collisionEvents();
        int startIdx = Math.min(session.processedCollisionCount(), events.size());
        for (int i = startIdx; i < events.size(); i++) {
            CollisionEvent ev = events.get(i);
            if (ev.type() == BilliardPhysics.CollisionType.POCKET_DROP && ev.ballA() > 0) {
                session.markBallPocketed(ev.ballA());
            }
            emitCollisionAudio(visuals, ev);
        }
        session.setProcessedCollisionCount(events.size());
        session.tickPocketDrops();

        if (visuals != null) {
            visuals.syncBalls(phys.balls(), session.pocketOrder(), session.pocketDropTicks());
        }

        if (phys.isMoving()) {
            return;
        }

        // Balls settled -> evaluate turn via pure rules
        BilliardRules rules = session.rules();
        rules.evaluateShot(telemetry, phys.balls());

        for (int respotId : rules.ballsToRespot()) {
            phys.respotBall(respotId, BilliardPhysics.FOOT_SPOT_X, 0.0);
            session.unmarkBallPocketed(respotId);
        }
        if (visuals != null && !rules.ballsToRespot().isEmpty()) {
            visuals.syncBalls(phys.balls(), session.pocketOrder(), session.pocketDropTicks());
        }

        if (rules.isFinished()) {
            finishMatch(session, rules.winner(), rules.endReason(), false);
            return;
        }

        if (rules.isBallInHand()) {
            session.resetTurnClock(nowMs);
            session.setState(State.BALL_IN_HAND);
            session.setPreviewCue(BilliardPhysics.HEAD_SPOT_X, 0.0,
                    phys.isCuePlacementValid(BilliardPhysics.HEAD_SPOT_X, 0.0, rules.isKitchenOnly()));
            if (visuals != null) {
                visuals.hideCue();
                visuals.setStatus(statusComponent(session));
            }
            broadcastToMatch(session, "§e[ビリヤード] §f" + rules.lastTurnSummary()
                    + " → §a" + session.nameFor(rules.activePlayer()) + " §fがフリーボールを配置");
            return;
        }

        session.setState(State.AIMING);
        session.resetTurnClock(nowMs);
        session.resetPlayerYawTracking();
        Player nextPlayer = Bukkit.getPlayer(rules.activePlayer());
        if (nextPlayer != null && nextPlayer.isOnline()) {
            session.setAimAngleRad(BilliardSession.worldYawToTableAimRad(
                    session.installation().facing(), nextPlayer.getLocation().getYaw()));
        }
        if (visuals != null) {
            visuals.setStatus(statusComponent(session));
            updateCueVisual(session, visuals, 0.0);
        }
        broadcastToMatch(session, "§b[ビリヤード] §f" + rules.lastTurnSummary()
                + " (次: §e" + session.nameFor(rules.activePlayer()) + "§f)");
    }

    private void tickFinished(BilliardSession session, BilliardTableVisuals visuals, int age) {
        if (visuals != null && age % 10 == 0) {
            Location center = visuals.tableCenterLocation();
            if (center != null && center.getWorld() != null) {
                center.getWorld().spawnParticle(Particle.DUST,
                        center.clone().add(0.0, 0.35, 0.0), 4, 0.45, 0.15, 0.3, 0, WIN_GOLD_DUST);
            }
        }
        if (session.decrementAndGetFinishCountdownTicks() <= 0) {
            cleanupAndResetToIdle(session);
        }
    }

    private void startTwoPlayerMatch(BilliardSession session, Player challenger) {
        session.startTwoPlayer(challenger.getUniqueId(), challenger.getName(), rng);
        session.resetTurnClock(System.currentTimeMillis());
        registryMarkActive(session);
        playerToInstall.put(challenger.getUniqueId(), session.installId());

        Player host = Bukkit.getPlayer(session.hostUuid());
        if (host != null && host.isOnline()) {
            session.setAimAngleRad(BilliardSession.worldYawToTableAimRad(
                    session.installation().facing(), host.getLocation().getYaw()));
        }
        BilliardTableVisuals visuals = ensureVisuals(session.installation());
        visuals.syncBalls(session.physics().balls(), List.of(), Map.of());
        visuals.setStatus(statusComponent(session));
        updateCueVisual(session, visuals, 0.0);

        String stakeText = session.stakeMinor() > 0L
                ? " (賭け: " + LoungeConfig.formatCoins(session.stakeMinor()) + "コイン)"
                : "";
        broadcastToMatch(session, "§a[ビリヤード] §f" + session.mode().displayName() + " 対戦開始！ "
                + session.hostName() + " vs " + session.opponentName() + stakeText
                + " — 先手: §e" + session.hostName());
    }

    private void processActiveTurnClick(BilliardSession session, Player player, boolean leftClick) {
        switch (session.state()) {
            case BALL_IN_HAND -> {
                boolean kitchenOnly = session.rules() != null && session.rules().isKitchenOnly();
                Location eye = player.getEyeLocation();
                Vector dir = eye.getDirection();
                Vec2 cursor = BilliardSession.raycastFeltLocal(
                        eye.getX(), eye.getY(), eye.getZ(),
                        dir.getX(), dir.getY(), dir.getZ(),
                        session.installation().origin(), session.installation().facing(),
                        kitchenOnly, session.previewCueX(), session.previewCueZ());
                placeCueBall(session, player, cursor.u(), cursor.v());
            }
            case AIMING -> {
                session.setState(State.CHARGING);
                session.setChargeTicks(0);
                player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_HAT, SoundCategory.PLAYERS, 0.45f, 1.25f);
            }
            case CHARGING -> {
                if (!leftClick && player.isSneaking()) {
                    session.setState(State.AIMING);
                    session.setChargeTicks(0);
                    BilliardTableVisuals visuals = visualsByInstall.get(session.installId());
                    if (visuals != null) {
                        updateCueVisual(session, visuals, 0.0);
                    }
                    LoungeActionBarCompat.show("FuguLounge", player, Component.text("ショットをキャンセルしました", NamedTextColor.GRAY));
                    player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, SoundCategory.PLAYERS, 0.4f, 0.9f);
                    return;
                }
                double power01 = BilliardSession.oscillatePower01(session.chargeTicks());
                fireShot(session, player, power01);
            }
            default -> {
            }
        }
    }

    private boolean placeCueBall(BilliardSession session, Player player, double localX, double localZ) {
        boolean kitchenOnly = session.rules() != null && session.rules().isKitchenOnly();
        if (!session.physics().placeCueBall(localX, localZ, kitchenOnly)) {
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, SoundCategory.PLAYERS, 0.5f, 0.7f);
            LoungeActionBarCompat.show("FuguLounge", player, Component.text("そこには置けません（有効エリア外または球と重複）", NamedTextColor.RED));
            return false;
        }
        if (session.rules() != null) {
            session.rules().clearBallInHand();
        }
        session.setState(State.AIMING);
        session.resetTurnClock(System.currentTimeMillis());
        session.resetPlayerYawTracking();
        session.setAimAngleRad(BilliardSession.worldYawToTableAimRad(
                session.installation().facing(), player.getLocation().getYaw()));
        BilliardTableVisuals visuals = visualsByInstall.get(session.installId());
        if (visuals != null) {
            visuals.clearCueBallPreviewGlow();
            visuals.syncBalls(session.physics().balls(), session.pocketOrder(), session.pocketDropTicks());
            visuals.setStatus(statusComponent(session));
            updateCueVisual(session, visuals, 0.0);
        }
        player.playSound(player.getLocation(), Sound.BLOCK_BONE_BLOCK_PLACE, SoundCategory.PLAYERS, 0.45f, 1.35f);
        return true;
    }

    private boolean fireShot(BilliardSession session, Player shooter, double power01) {
        double clamped = Math.max(0.05, Math.min(1.0, power01));
        BallState cue = session.physics().ball(0);
        if (cue == null || cue.pocketed()) {
            return false;
        }
        boolean wasBreak = session.rules() != null && session.rules().isBreakShot();
        session.recordShotTaken(shooter.getUniqueId(), wasBreak);
        session.setLockedPower01(clamped);
        session.setStrokeTicksRemaining(3);
        session.setState(State.SIMULATING);
        session.physics().strikeCuePower(session.aimAngleRad(), clamped);

        BilliardTableVisuals visuals = visualsByInstall.get(session.installId());
        if (visuals != null) {
            Location cueWorld = visuals.localToWorldLocation(cue.x(), BilliardPhysics.BALL_RADIUS, cue.z());
            if (cueWorld != null && cueWorld.getWorld() != null) {
                cueWorld.getWorld().playSound(
                        cueWorld,
                        Sound.BLOCK_BONE_BLOCK_PLACE,
                        SoundCategory.PLAYERS,
                        (float) (0.35 + 0.55 * clamped),
                        (float) (1.05 + 0.35 * clamped));
            }
            visuals.setStatus(statusComponent(session));
        }
        return true;
    }

    private void finishMatch(BilliardSession session, UUID winnerUuid, String reason, boolean byForfeit) {
        if (session.state() == State.FINISHED) {
            return;
        }
        session.setState(State.FINISHED);
        session.setFinishCountdownTicks(BilliardSession.FINISH_RESET_TICKS);
        session.clearDisconnectedPlayer();
        registryMarkSettlement(session);
        cleanupPlayerMappingsOnly(session);

        BilliardTableVisuals visuals = visualsByInstall.get(session.installId());
        if (visuals != null) {
            visuals.hideCue();
        }

        long nowMs = System.currentTimeMillis();
        boolean twoPlayer = session.opponentUuid() != null;
        UUID loserUuid = twoPlayer && winnerUuid != null ? session.otherPlayer(winnerUuid) : null;

        if (twoPlayer && session.isWagerLocked() && session.stakeMinor() > 0L) {
            if (winnerUuid != null && loserUuid != null) {
                escrow.settleWinner(session.matchId(), winnerUuid, loserUuid, nowMs)
                        .whenComplete((sr, err) -> {
                            if (err != null || (sr != null && !sr.ok())) {
                                plugin.getLogger().warning("Billiards wager settle queued retry for match "
                                        + session.matchId());
                            }
                        });
            } else {
                escrow.cancelAndReleaseBoth(session.matchId(), nowMs);
            }
        }

        if (twoPlayer && winnerUuid != null && loserUuid != null) {
            boolean eightWin = session.mode() == BilliardRules.Mode.EIGHT_BALL;
            boolean nineWin = session.mode() == BilliardRules.Mode.NINE_BALL;
            boolean runout = !byForfeit && session.isRunoutWin(winnerUuid);
            long stake = session.isWagerLocked() ? session.stakeMinor() : 0L;
            String winnerName = session.nameFor(winnerUuid);
            String loserName = session.nameFor(loserUuid);
            db.runAsync(() -> {
                try {
                    db.recordBilliardsGame(winnerUuid, winnerName, true, eightWin, nineWin, runout, stake, nowMs);
                    db.recordBilliardsGame(loserUuid, loserName, false, false, false, false, -stake, nowMs);
                } catch (IOException ex) {
                    if (plugin != null && plugin.isEnabled()) {
                        plugin.getLogger().warning("Failed to record billiards stats: " + ex.getMessage());
                    }
                }
            });
        }

        String winnerLabel = winnerUuid != null ? session.nameFor(winnerUuid) : "完了";
        String summary = winnerUuid != null
                ? "勝者: " + winnerLabel + " (" + reason + ")"
                : reason;
        session.setFinalSummaryLine(summary);

        if (visuals != null) {
            visuals.setStatus(statusComponent(session));
            Location center = visuals.tableCenterLocation();
            if (center != null && center.getWorld() != null) {
                World w = center.getWorld();
                w.playSound(center, Sound.BLOCK_NOTE_BLOCK_CHIME, SoundCategory.PLAYERS, 0.95f, 1.5f);
                w.playSound(center, Sound.BLOCK_AMETHYST_BLOCK_CHIME, SoundCategory.PLAYERS, 0.8f, 1.3f);
                w.spawnParticle(Particle.DUST, center.clone().add(0.0, 0.35, 0.0), 14, 0.55, 0.2, 0.35, 0, WIN_GOLD_DUST);
            }
        }

        String stakeNote = twoPlayer && session.isWagerLocked() && session.stakeMinor() > 0L && winnerUuid != null
                ? " (獲得: +" + LoungeConfig.formatCoins(session.stakeMinor()) + "コイン)"
                : "";
        String announce = "§6[ビリヤード] §f" + summary + stakeNote;
        sendMsg(Bukkit.getPlayer(session.hostUuid()), announce);
        if (session.opponentUuid() != null) {
            sendMsg(Bukkit.getPlayer(session.opponentUuid()), announce);
        }
    }

    private void cleanupAndResetToIdle(BilliardSession session) {
        registryReleaseAll(session);
        cleanupSessionMappings(session);
        BilliardTableVisuals visuals = visualsByInstall.get(session.installId());
        if (visuals != null) {
            visuals.hideCue();
            visuals.clearCueBallPreviewGlow();
            visuals.syncBalls(idleRackBalls, List.of(), Map.of());
            visuals.setStatus(idleStatusComponent());
        }
    }

    private void cleanupSessionMappings(BilliardSession session) {
        sessionsByInstall.remove(session.installId(), session);
        cleanupPlayerMappingsOnly(session);
    }

    private void cleanupPlayerMappingsOnly(BilliardSession session) {
        playerToInstall.remove(session.hostUuid(), session.installId());
        if (session.opponentUuid() != null) {
            playerToInstall.remove(session.opponentUuid(), session.installId());
        }
    }

    private BilliardTableVisuals ensureVisuals(InstallationRecord rec) {
        BilliardTableVisuals visuals = visualsByInstall.get(rec.id());
        if (visuals == null) {
            spawnVisuals(rec);
            visuals = visualsByInstall.get(rec.id());
        }
        return visuals;
    }

    private void updateCueVisual(BilliardSession session, BilliardTableVisuals visuals, double pullbackMeters) {
        BallState cue = session.physics().ball(0);
        if (cue == null || cue.pocketed()) {
            visuals.hideCue();
            return;
        }
        visuals.updateCue(cue.x(), cue.z(), session.aimAngleRad(), pullbackMeters);
    }

    private void renderAimGuide(BilliardSession session, BilliardTableVisuals visuals) {
        BallState cue = session.physics().ball(0);
        if (cue == null || cue.pocketed()) {
            return;
        }
        AimGuide guide = session.physics().computeAimGuide(session.aimAngleRad());
        double dx = guide.impactX() - cue.x();
        double dz = guide.impactZ() - cue.z();
        double dist = Math.hypot(dx, dz);
        if (dist > 0.08) {
            int steps = Math.min(10, Math.max(2, (int) (dist / 0.18)));
            for (int i = 1; i <= steps; i++) {
                double t = i / (double) steps;
                double px = cue.x() + dx * t;
                double pz = cue.z() + dz * t;
                spawnDust(visuals, px, BilliardPhysics.BALL_RADIUS + 0.015, pz, GUIDE_WHITE_DUST);
            }
        }
        // Short 1-bounce / deflection hint
        spawnLineDust(visuals, guide.impactX(), guide.impactZ(),
                guide.deflectionEndX(), guide.deflectionEndZ(), 2, GUIDE_WHITE_DUST);
        if (guide.hitBallId() > 0) {
            BallState hitBall = session.physics().ball(guide.hitBallId());
            if (hitBall != null && !hitBall.pocketed()) {
                spawnLineDust(visuals, hitBall.x(), hitBall.z(),
                        guide.targetEndX(), guide.targetEndZ(), 2, GUIDE_TARGET_DUST);
            }
        }
    }

    private static void spawnLineDust(
            BilliardTableVisuals visuals,
            double x0,
            double z0,
            double x1,
            double z1,
            int points,
            Particle.DustOptions dust) {
        for (int i = 1; i <= points; i++) {
            double t = i / (double) points;
            spawnDust(visuals,
                    x0 + (x1 - x0) * t,
                    BilliardPhysics.BALL_RADIUS + 0.015,
                    z0 + (z1 - z0) * t,
                    dust);
        }
    }

    private static void spawnDust(
            BilliardTableVisuals visuals, double lx, double ly, double lz, Particle.DustOptions dust) {
        Location loc = visuals.localToWorldLocation(lx, ly, lz);
        if (loc != null && loc.getWorld() != null) {
            loc.getWorld().spawnParticle(Particle.DUST, loc, 1, 0, 0, 0, 0, dust);
        }
    }

    private static void emitCollisionAudio(BilliardTableVisuals visuals, CollisionEvent ev) {
        if (visuals == null) {
            return;
        }
        Location at = visuals.localToWorldLocation(ev.x(), BilliardPhysics.BALL_RADIUS, ev.z());
        if (at == null || at.getWorld() == null) {
            return;
        }
        World w = at.getWorld();
        switch (ev.type()) {
            case BALL_BALL -> {
                float vol = (float) Math.max(0.15, Math.min(0.95, ev.impulse() * 0.35));
                float pitch = (float) Math.min(1.75, 1.25 + ev.impulse() * 0.08);
                w.playSound(at, Sound.BLOCK_BONE_BLOCK_PLACE, SoundCategory.PLAYERS, vol, pitch);
            }
            case CUSHION -> {
                float vol = (float) Math.max(0.12, Math.min(0.70, ev.impulse() * 0.28));
                w.playSound(at, Sound.BLOCK_WOOL_HIT, SoundCategory.PLAYERS, vol, 0.85f);
            }
            case POCKET_DROP -> {
                w.playSound(at, Sound.BLOCK_WOODEN_TRAPDOOR_CLOSE, SoundCategory.PLAYERS, 0.65f, 1.25f);
                w.playSound(at, Sound.BLOCK_CHAIN_PLACE, SoundCategory.PLAYERS, 0.45f, 1.4f);
            }
        }
    }

    private static boolean isWithinDistance(Player player, InstallationRecord rec, double maxDist) {
        if (player == null || rec == null) {
            return false;
        }
        Location pl = player.getLocation();
        if (pl.getWorld() == null || !rec.world().equals(pl.getWorld().getName())) {
            return false;
        }
        Vec3 center = dev.fugu.lounge.core.LoungeGeometry.billiardTableCenter(rec.origin(), rec.facing());
        double dx = pl.getX() - center.x();
        double dy = pl.getY() - center.y();
        double dz = pl.getZ() - center.z();
        return (dx * dx + dy * dy + dz * dz) <= maxDist * maxDist;
    }

    private boolean isDuplicateClickThisTick(UUID uuid) {
        if (tickCounter <= 0L) {
            return false;
        }
        Long last = lastClickTick.get(uuid);
        return last != null && last == tickCounter;
    }

    private void markClickThisTick(UUID uuid) {
        lastClickTick.put(uuid, tickCounter);
    }

    private boolean rejectIfAlreadyInMatch(Player player) {
        UUID uuid = player.getUniqueId();
        if (playerToInstall.containsKey(uuid)) {
            sendMsg(player, "§c[ビリヤード] すでに別の台でプレイ中です (/lounge leave で退出)。");
            return true;
        }
        if (lockingChallengers.contains(uuid)) {
            sendMsg(player, "§e[ビリヤード] ただいま賭け金を確認中です…");
            return true;
        }
        if (externalMatchCheck.test(uuid)) {
            sendMsg(player, "§c[ビリヤード] 他のゲームに参加中のため開始できません。");
            return true;
        }
        return false;
    }

    private void runOnMainThread(Runnable task) {
        if (Bukkit.getServer() == null) {
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            if (!shuttingDown) {
                task.run();
            }
        } else if (!shuttingDown && plugin != null && plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    private static Component idleStatusComponent() {
        return Component.text("ビリヤード台", NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.newline())
                .append(Component.text("右クリックで対戦 / 練習", NamedTextColor.GRAY));
    }

    private static Component statusComponent(BilliardSession session) {
        return switch (session.state()) {
            case LOBBY -> Component.text(session.summaryLine(), NamedTextColor.YELLOW);
            case FINISHED -> Component.text(session.summaryLine(), NamedTextColor.GOLD, TextDecoration.BOLD);
            default -> Component.text(session.summaryLine(), NamedTextColor.WHITE);
        };
    }

    private static void broadcastToMatch(BilliardSession session, String msg) {
        sendMsg(Bukkit.getPlayer(session.hostUuid()), msg);
        if (session.opponentUuid() != null) {
            sendMsg(Bukkit.getPlayer(session.opponentUuid()), msg);
        }
    }

    private static void sendMsg(Player player, String msg) {
        if (player != null && player.isOnline() && msg != null) {
            player.sendMessage(msg);
        }
    }
}
