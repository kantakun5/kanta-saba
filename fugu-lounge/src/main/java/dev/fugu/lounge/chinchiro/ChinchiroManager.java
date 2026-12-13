package dev.fugu.lounge.chinchiro;

import dev.fugu.lounge.FuguLoungePlugin;
import dev.fugu.lounge.LoungeParticipationRegistry;
import dev.fugu.lounge.LoungeParticipationRegistry.GameKind;
import dev.fugu.lounge.LoungeParticipationRegistry.State;
import dev.fugu.lounge.LoungeTexts;
import dev.fugu.lounge.chinchiro.ChinchiroMatchEngine.DuelOutcome;
import dev.fugu.lounge.chinchiro.ChinchiroMatchEngine.TurnResult;
import dev.fugu.lounge.cointoss.CoinTossTargetFinder;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.economy.WagerEscrowCoordinator;
import dev.fugu.lounge.economy.WagerEscrowCoordinator.LockResult;
import dev.fugu.lounge.economy.WagerEscrowCoordinator.SettleResult;
import java.io.IOException;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.util.Vector;

/**
 * Manages B-218 3D Chinchirorin 1v1 duels (multiplier-aware 5-unit escrow) and solo practice rolls.
 */
public final class ChinchiroManager implements Listener {
    public static final long MIN_STAKE_COINS = 0L;
    public static final long MAX_STAKE_COINS = 50_000L;
    public static final long[] STAKE_PRESETS = new long[] {0L, 100L, 500L, 1_000L, 5_000L, 10_000L, 50_000L};
    public static final double AUTO_TARGET_RANGE = 8.0;
    public static final double NAMED_TARGET_RANGE = 16.0;
    public static final long CHALLENGE_TTL_MS = 30_000L;
    public static final long SOLO_COOLDOWN_MS = 3_000L;

    private static final int BETWEEN_ROLL_PAUSE_TICKS = 22;
    private static final int BETWEEN_TURN_PAUSE_TICKS = 30;
    private static final int FINAL_REVEAL_TICKS = 64;
    private static final int SOLO_REVEAL_TICKS = 56;

    private static final Component PREFIX = Component.text("[Lounge] ", NamedTextColor.GOLD, TextDecoration.BOLD);

    private record PendingChallenge(
            UUID challengeId,
            UUID challengerUuid,
            String challengerName,
            UUID opponentUuid,
            String opponentName,
            long stakeCoins,
            long createdAtMs,
            long expiresAtMs) {}

    private enum DuelPhase {
        CHALLENGER_ROLLING,
        CHALLENGER_PAUSE,
        OPPONENT_ROLLING,
        OPPONENT_PAUSE,
        FINAL_REVEAL
    }

    private static final class ActiveDuel {
        final UUID matchId;
        final UUID challengerUuid;
        final String challengerName;
        final UUID opponentUuid;
        final String opponentName;
        final long baseStakeCoins;
        final long baseStakeMinor;
        final Map<UUID, Long> payoutsMinor;
        final TurnResult challengerTurn;
        final TurnResult opponentTurn;
        final DuelOutcome outcome;
        final ChinchiroVisuals visuals;
        CompletableFuture<SettleResult> settlementFuture;

        DuelPhase phase = DuelPhase.CHALLENGER_ROLLING;
        int rollIndex = 0;
        int phaseTick = 0;
        boolean settled;
        boolean statsRecorded;

        ActiveDuel(
                UUID matchId,
                UUID challengerUuid,
                String challengerName,
                UUID opponentUuid,
                String opponentName,
                long baseStakeCoins,
                long baseStakeMinor,
                Map<UUID, Long> payoutsMinor,
                TurnResult challengerTurn,
                TurnResult opponentTurn,
                DuelOutcome outcome,
                ChinchiroVisuals visuals) {
            this.matchId = matchId;
            this.challengerUuid = challengerUuid;
            this.challengerName = challengerName;
            this.opponentUuid = opponentUuid;
            this.opponentName = opponentName;
            this.baseStakeCoins = baseStakeCoins;
            this.baseStakeMinor = baseStakeMinor;
            this.payoutsMinor = Map.copyOf(Objects.requireNonNull(payoutsMinor, "payoutsMinor"));
            this.challengerTurn = challengerTurn;
            this.opponentTurn = opponentTurn;
            this.outcome = outcome;
            this.visuals = visuals;
        }
    }

    private static final class ActiveSolo {
        final UUID playerUuid;
        final String playerName;
        final TurnResult turn;
        final ChinchiroVisuals visuals;
        int rollIndex = 0;
        int phaseTick = 0;
        boolean pausing = false;
        boolean revealing = false;

        ActiveSolo(UUID playerUuid, String playerName, TurnResult turn, ChinchiroVisuals visuals) {
            this.playerUuid = playerUuid;
            this.playerName = playerName;
            this.turn = turn;
            this.visuals = visuals;
        }
    }

    private static final class ChinchiroSetupHolder implements InventoryHolder {
        final UUID challengerUuid;
        final UUID targetUuid;
        final String targetName;
        long stakeCoins;
        Inventory inventory;

        ChinchiroSetupHolder(UUID challengerUuid, UUID targetUuid, String targetName, long stakeCoins) {
            this.challengerUuid = challengerUuid;
            this.targetUuid = targetUuid;
            this.targetName = targetName;
            this.stakeCoins = stakeCoins;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final FuguLoungePlugin plugin;
    private volatile LoungeConfig config;
    private final LoungeDatabase database;
    private final WagerEscrowCoordinator escrow;
    private volatile Predicate<UUID> externalMatchCheck = id -> false;

    private final Map<UUID, PendingChallenge> pendingByChallenger = new ConcurrentHashMap<>();
    private final Map<UUID, ActiveDuel> activeDuelsById = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> activeDuelByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, ActiveSolo> activeSoloByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Long> soloCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> lockingPlayers = new ConcurrentHashMap<>();
    private volatile LoungeParticipationRegistry participationRegistry;

    public ChinchiroManager(
            FuguLoungePlugin plugin,
            LoungeConfig config,
            LoungeDatabase database,
            WagerEscrowCoordinator escrow) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.database = Objects.requireNonNull(database, "database");
        this.escrow = Objects.requireNonNull(escrow, "escrow");
    }

    public void setConfig(LoungeConfig config) {
        this.config = Objects.requireNonNull(config, "config");
    }

    public void setExternalMatchCheck(Predicate<UUID> externalMatchCheck) {
        this.externalMatchCheck = externalMatchCheck == null ? id -> false : externalMatchCheck;
    }

    public void setParticipationRegistry(LoungeParticipationRegistry registry) {
        this.participationRegistry = registry;
    }

    /** Config-derived base-stake cap in coins (the legacy constant remains for compatibility). */
    public long maxStakeCoins() {
        return maxStakeCoins(config);
    }

    public static long maxStakeCoins(LoungeConfig cfg) {
        return cfg == null ? MAX_STAKE_COINS
                : Math.max(0L, cfg.maxWagerMinor() / LoungeConfig.MINOR_PER_COIN);
    }

    public static boolean isStakeWithinLimit(LoungeConfig cfg, long stakeCoins) {
        return stakeCoins >= MIN_STAKE_COINS && stakeCoins <= maxStakeCoins(cfg);
    }

    public static boolean isWorldAllowed(LoungeConfig cfg, String worldName) {
        return cfg != null && !cfg.isDisallowedWorld(worldName);
    }

    /**
     * Group-lock payout map for a 5x lock: each player escrows 5x the base stake; the winner
     * receives their 5x back plus the multiplier slice, the loser keeps the remaining slice.
     */
    public static Map<UUID, Long> groupPayoutsMinor(
            DuelOutcome outcome, UUID challenger, UUID opponent, long baseStakeMinor) {
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(challenger, "challenger");
        Objects.requireNonNull(opponent, "opponent");
        if (baseStakeMinor < 0L) {
            throw new IllegalArgumentException("baseStakeMinor must be >= 0");
        }
        long lockedPerPlayer = Math.multiplyExact(baseStakeMinor, (long) ChinchiroMatchEngine.MAX_MULTIPLIER);
        Map<UUID, Long> payouts = new LinkedHashMap<>();
        if (outcome.tie()) {
            payouts.put(challenger, lockedPerPlayer);
            payouts.put(opponent, lockedPerPlayer);
            return Collections.unmodifiableMap(payouts);
        }
        int mult = outcome.multiplier();
        if (mult < 0 || mult > ChinchiroMatchEngine.MAX_MULTIPLIER) {
            throw new IllegalArgumentException("multiplier out of range: " + mult);
        }
        long winnerPayout = Math.addExact(
                lockedPerPlayer, Math.multiplyExact(baseStakeMinor, (long) mult));
        long loserPayout = Math.multiplyExact(
                baseStakeMinor, (long) (ChinchiroMatchEngine.MAX_MULTIPLIER - mult));
        payouts.put(challenger, challenger.equals(outcome.winner()) ? winnerPayout : loserPayout);
        payouts.put(opponent, opponent.equals(outcome.winner()) ? winnerPayout : loserPayout);
        return Collections.unmodifiableMap(payouts);
    }

    private void registryReserve(UUID pid, UUID matchId, State state) {
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry != null) {
            registry.tryReserve(pid, GameKind.CHINCHIRO, "", matchId, state, System.currentTimeMillis());
        }
    }

    private void registryMarkActive(UUID pid, UUID matchId) {
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry != null && matchId != null) {
            registry.reservationOf(pid)
                    .filter(res -> res.gameKind() == GameKind.CHINCHIRO)
                    .ifPresent(res -> registry.markActiveMatch(pid, matchId, System.currentTimeMillis()));
        }
    }

    private void registryMarkSettlement(UUID pid) {
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry != null) {
            registry.reservationOf(pid)
                    .filter(res -> res.gameKind() == GameKind.CHINCHIRO)
                    .ifPresent(res -> registry.markSettlementPending(pid, System.currentTimeMillis()));
        }
    }

    private void registryRelease(UUID pid) {
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry != null) {
            registry.reservationOf(pid)
                    .filter(res -> res.gameKind() == GameKind.CHINCHIRO)
                    .ifPresent(res -> registry.release(pid, res.generation()));
        }
    }

    public boolean isPlayerInMatch(UUID playerUuid) {
        if (playerUuid == null) {
            return false;
        }
        return activeDuelByPlayer.containsKey(playerUuid) || lockingPlayers.containsKey(playerUuid);
    }

    public void openQuickSetupAuto(Player challenger) {
        if (challenger == null) {
            return;
        }
        if (isBusyForChallenge(challenger.getUniqueId())) {
            sendError(challenger, "現在ほかのゲームに対戦中、または精算処理中です。");
            return;
        }
        if (!isWorldAllowed(config, challenger.getWorld().getName())) {
            sendError(challenger, "このワールドではチンチロ対戦を行えません。");
            return;
        }
        Optional<Player> found = CoinTossTargetFinder.findPlayerInFront(challenger, AUTO_TARGET_RANGE);
        if (found.isEmpty()) {
            sendError(challenger, "目の前（8m以内）に対戦相手が見つかりません。相手の方を向くか /chinchiro <プレイヤー名> で指定してください。");
            return;
        }
        openQuickSetupForTarget(challenger, found.get());
    }

    public void openQuickSetupForTarget(Player challenger, Player target) {
        if (challenger == null || target == null) {
            return;
        }
        if (!validateTargetBasic(challenger, target, NAMED_TARGET_RANGE)) {
            return;
        }
        ChinchiroSetupHolder holder = new ChinchiroSetupHolder(
                challenger.getUniqueId(), target.getUniqueId(), target.getName(), 0L);
        Inventory inv = Bukkit.createInventory(
                holder,
                27,
                LoungeTexts.guiTitle("チンチロ対戦設定 vs " + target.getName()));
        holder.inventory = inv;
        renderSetupInventory(holder);
        challenger.openInventory(inv);
        challenger.playSound(challenger.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.15f);
    }

    public void sendChallenge(Player challenger, Player target, long stakeCoins) {
        if (challenger == null || target == null) {
            return;
        }
        if (!isStakeWithinLimit(config, stakeCoins)) {
            sendError(challenger, "掛け金は 0 〜 " + formatCoins(maxStakeCoins()) + " コインの範囲で指定してください。");
            return;
        }
        if (!validateTargetBasic(challenger, target, NAMED_TARGET_RANGE)) {
            return;
        }
        long now = System.currentTimeMillis();
        PendingChallenge previous = pendingByChallenger.remove(challenger.getUniqueId());
        if (previous != null) {
            Player prevTarget = Bukkit.getPlayer(previous.opponentUuid());
            if (prevTarget != null && prevTarget.isOnline() && !previous.opponentUuid().equals(target.getUniqueId())) {
                sendInfo(prevTarget, challenger.getName() + " からのチンチロ挑戦は取り消されました。");
            }
        }
        PendingChallenge challenge = new PendingChallenge(
                UUID.randomUUID(),
                challenger.getUniqueId(),
                challenger.getName(),
                target.getUniqueId(),
                target.getName(),
                stakeCoins,
                now,
                now + CHALLENGE_TTL_MS);
        pendingByChallenger.put(challenger.getUniqueId(), challenge);

        String stakeDesc = stakeCoins == 0L
                ? "無料対戦"
                : (formatCoins(stakeCoins) + " コイン（最大5倍＝" + formatCoins(stakeCoins * 5L) + " コインロック・手数料0%）");
        sendInfo(challenger, target.getName() + " にチンチロ対戦を申し込みました！（" + stakeDesc + " / 30秒有効）");
        challenger.playSound(challenger.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.2f);

        Component acceptBtn = Component.text("[✔ 受ける]", NamedTextColor.GREEN, TextDecoration.BOLD)
                .clickEvent(ClickEvent.runCommand("/chinchiro accept " + challenger.getName()))
                .hoverEvent(HoverEvent.showText(Component.text("クリックしてチンチロ対戦を承諾", NamedTextColor.GREEN)));
        Component declineBtn = Component.text("[✖ 断る]", NamedTextColor.RED, TextDecoration.BOLD)
                .clickEvent(ClickEvent.runCommand("/chinchiro decline " + challenger.getName()))
                .hoverEvent(HoverEvent.showText(Component.text("クリックして挑戦を辞退", NamedTextColor.RED)));

        target.sendMessage(PREFIX
                .append(Component.text(challenger.getName(), NamedTextColor.YELLOW, TextDecoration.BOLD))
                .append(Component.text(" からチンチロ対戦の挑戦状！ ", NamedTextColor.WHITE))
                .append(Component.text("(" + stakeDesc + ")", NamedTextColor.AQUA)));
        target.sendMessage(Component.text("  ", NamedTextColor.GRAY)
                .append(acceptBtn)
                .append(Component.text("   "))
                .append(declineBtn)
                .append(Component.text("  (30秒で期限切れ)", NamedTextColor.GRAY)));
        target.playSound(target.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.9f, 1.3f);
    }

    public void acceptChallenge(Player opponent, String optionalChallengerName) {
        if (opponent == null) {
            return;
        }
        long now = System.currentTimeMillis();
        PendingChallenge challenge = findIncomingChallenge(opponent.getUniqueId(), optionalChallengerName, now);
        if (challenge == null) {
            sendError(opponent, "有効なチンチロ対戦の挑戦状が見つかりません。");
            return;
        }
        Player challenger = Bukkit.getPlayer(challenge.challengerUuid());
        if (challenger == null || !challenger.isOnline()) {
            pendingByChallenger.remove(challenge.challengerUuid());
            sendError(opponent, challenge.challengerName() + " はオフラインになりました。");
            return;
        }
        if (!validateTargetBasic(challenger, opponent, NAMED_TARGET_RANGE)) {
            return;
        }
        if (!isStakeWithinLimit(config, challenge.stakeCoins())) {
            pendingByChallenger.remove(challenge.challengerUuid(), challenge);
            sendError(opponent, "掛け金が現在の上限を超えているため対戦を開始できません。");
            return;
        }
        if (!pendingByChallenger.remove(challenge.challengerUuid(), challenge)) {
            sendError(opponent, "この挑戦状はすでに処理されています。");
            return;
        }

        UUID matchId = UUID.randomUUID();
        long stakeMinor = toMinor(challenge.stakeCoins());
        if (lockingPlayers.putIfAbsent(challenger.getUniqueId(), matchId) != null) {
            sendError(opponent, challenger.getName() + " は現在別の対戦を開始中です。");
            return;
        }
        if (lockingPlayers.putIfAbsent(opponent.getUniqueId(), matchId) != null) {
            lockingPlayers.remove(challenger.getUniqueId(), matchId);
            sendError(opponent, "現在別の対戦を開始中です。");
            return;
        }

        // Single group lock of 5x the base stake per player into escrow; partial payouts
        // (1x/2x/3x losses etc.) are expressed exactly via recordDecisionAndSettle slices.
        long lockStakeMinor = Math.multiplyExact(stakeMinor, (long) ChinchiroMatchEngine.MAX_MULTIPLIER);
        registryReserve(challenger.getUniqueId(), matchId, State.LOCKING_HOLD);
        registryReserve(opponent.getUniqueId(), matchId, State.LOCKING_HOLD);

        escrow.lockGroup(matchId, List.of(challenger.getUniqueId(), opponent.getUniqueId()), lockStakeMinor, now)
                .whenComplete((result, err) -> runOnMain(() -> {
                    if (err != null || result == null || !result.ok()) {
                        lockingPlayers.remove(challenger.getUniqueId(), matchId);
                        lockingPlayers.remove(opponent.getUniqueId(), matchId);
                        registryRelease(challenger.getUniqueId());
                        registryRelease(opponent.getUniqueId());
                        String reason = (result != null && result.nsf())
                                ? ("最大5倍ロック額（" + formatCoins(challenge.stakeCoins() * 5L) + " コイン）の残高が不足しています。")
                                : "掛け金ロックに失敗しました。少し待ってから再試行してください。";
                        Player cOnline = Bukkit.getPlayer(challenge.challengerUuid());
                        Player oOnline = Bukkit.getPlayer(challenge.opponentUuid());
                        if (cOnline != null) {
                            sendError(cOnline, "チンチロ対戦を開始できませんでした: " + reason);
                        }
                        if (oOnline != null) {
                            sendError(oOnline, "チンチロ対戦を開始できませんでした: " + reason);
                        }
                        return;
                    }
                    startLockedDuel(matchId, challenge, stakeMinor);
                }));
    }

    public void declineChallenge(Player opponent, String optionalChallengerName) {
        if (opponent == null) {
            return;
        }
        long now = System.currentTimeMillis();
        PendingChallenge challenge = findIncomingChallenge(opponent.getUniqueId(), optionalChallengerName, now);
        if (challenge == null) {
            sendError(opponent, "辞退できる挑戦状がありません。");
            return;
        }
        if (pendingByChallenger.remove(challenge.challengerUuid(), challenge)) {
            sendInfo(opponent, challenge.challengerName() + " からのチンチロ挑戦を辞退しました。");
            Player challenger = Bukkit.getPlayer(challenge.challengerUuid());
            if (challenger != null && challenger.isOnline()) {
                sendInfo(challenger, opponent.getName() + " にチンチロ対戦を辞退されました。");
            }
        }
    }

    public void cancelChallenge(Player challenger) {
        if (challenger == null) {
            return;
        }
        PendingChallenge removed = pendingByChallenger.remove(challenger.getUniqueId());
        if (removed == null) {
            sendError(challenger, "取り消せる送信済みの挑戦状がありません。");
            return;
        }
        sendInfo(challenger, removed.opponentName() + " へのチンチロ挑戦を取り消しました。");
        Player opp = Bukkit.getPlayer(removed.opponentUuid());
        if (opp != null && opp.isOnline()) {
            sendInfo(opp, challenger.getName() + " からのチンチロ挑戦が取り消されました。");
        }
    }

    /**
     * Cancels any pending challenge involving the player (sent or received) without touching
     * active duels. Intended for {@code /lounge leave} wiring.
     */
    public boolean cancelPendingChallenge(UUID playerUuid) {
        if (playerUuid == null) {
            return false;
        }
        boolean removedAny = false;
        PendingChallenge sent = pendingByChallenger.remove(playerUuid);
        if (sent != null) {
            removedAny = true;
            if (Bukkit.getServer() != null) {
                Player opp = Bukkit.getPlayer(sent.opponentUuid());
                if (opp != null && opp.isOnline()) {
                    sendInfo(opp, sent.challengerName() + " からのチンチロ挑戦が取り消されました。");
                }
            }
        }
        for (Iterator<Map.Entry<UUID, PendingChallenge>> it = pendingByChallenger.entrySet().iterator();
                it.hasNext(); ) {
            PendingChallenge incoming = it.next().getValue();
            if (incoming.opponentUuid().equals(playerUuid)) {
                it.remove();
                removedAny = true;
                if (Bukkit.getServer() != null) {
                    Player ch = Bukkit.getPlayer(incoming.challengerUuid());
                    if (ch != null && ch.isOnline()) {
                        sendInfo(ch, incoming.opponentName() + " がチンチロ挑戦を取り消しました。");
                    }
                }
            }
        }
        return removedAny;
    }

    public void startSoloRoll(Player player) {
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        if (isBusyForChallenge(uuid)) {
            sendError(player, "対戦中はソロチンチロを実行できません。");
            return;
        }
        if (activeSoloByPlayer.containsKey(uuid)) {
            sendError(player, "すでにソロチンチロを振っています。");
            return;
        }
        if (!isWorldAllowed(config, player.getWorld().getName())) {
            sendError(player, "このワールドではチンチロを行えません。");
            return;
        }
        long now = System.currentTimeMillis();
        long until = soloCooldownUntil.getOrDefault(uuid, 0L);
        if (now < until) {
            sendError(player, "少し待ってからもう一度振ってください。");
            return;
        }
        soloCooldownUntil.put(uuid, now + SOLO_COOLDOWN_MS);

        Vector dir = player.getLocation().getDirection().setY(0.0);
        if (dir.lengthSquared() < 1.0e-4) {
            double yawRad = Math.toRadians(player.getLocation().getYaw());
            dir = new Vector(-Math.sin(yawRad), 0.0, Math.cos(yawRad));
        } else {
            dir.normalize();
        }
        Location anchor = player.getLocation().clone().add(dir.multiply(1.9)).add(0.0, 0.72, 0.0);
        float baseYawDeg = player.getLocation().getYaw();

        TurnResult turn = ChinchiroMatchEngine.rollTurn();
        ChinchiroVisuals visuals = new ChinchiroVisuals(anchor, baseYawDeg);
        visuals.spawn(buildSoloLabel(player.getName(), 1, null));

        ActiveSolo solo = new ActiveSolo(uuid, player.getName(), turn, visuals);
        activeSoloByPlayer.put(uuid, solo);
        sendInfo(player, "どんぶりにサイコロを投げ込んだ！（1投目）");
    }

    public void tick() {
        long now = System.currentTimeMillis();
        expirePendingChallenges(now);
        tickActiveDuels(now);
        tickActiveSolos();
    }

    public void onPlayerQuit(UUID playerUuid) {
        if (playerUuid == null) {
            return;
        }
        soloCooldownUntil.remove(playerUuid);
        PendingChallenge sent = pendingByChallenger.remove(playerUuid);
        if (sent != null) {
            Player opp = Bukkit.getPlayer(sent.opponentUuid());
            if (opp != null && opp.isOnline()) {
                sendInfo(opp, sent.challengerName() + " が退出したため挑戦状がキャンセルされました。");
            }
        }
        for (Iterator<Map.Entry<UUID, PendingChallenge>> it = pendingByChallenger.entrySet().iterator(); it.hasNext(); ) {
            PendingChallenge c = it.next().getValue();
            if (c.opponentUuid().equals(playerUuid)) {
                it.remove();
                Player ch = Bukkit.getPlayer(c.challengerUuid());
                if (ch != null && ch.isOnline()) {
                    sendInfo(ch, c.opponentName() + " が退出したため挑戦状がキャンセルされました。");
                }
            }
        }
        ActiveSolo solo = activeSoloByPlayer.remove(playerUuid);
        if (solo != null) {
            solo.visuals.despawn();
        }
        UUID matchId = activeDuelByPlayer.get(playerUuid);
        if (matchId != null) {
            ActiveDuel duel = activeDuelsById.remove(matchId);
            if (duel != null) {
                // The outcome was durably recorded at duel start: never refund on disconnect.
                // Only the animation ends here; the recorded settlement completes server-side.
                duel.settled = true;
                if (duel.visuals != null) {
                    duel.visuals.despawn();
                }
                activeDuelByPlayer.remove(duel.challengerUuid, duel.matchId);
                activeDuelByPlayer.remove(duel.opponentUuid, duel.matchId);
                notifyBoth(duel, "プレイヤーが退出しましたが、確定結果で精算を完了します。");
                recordDuelStatsOnce(duel, System.currentTimeMillis());
                if (duel.settlementFuture != null) {
                    duel.settlementFuture.whenComplete((result, err) -> {
                        registryRelease(duel.challengerUuid);
                        registryRelease(duel.opponentUuid);
                    });
                }
            }
        }
    }

    public void shutdown() {
        pendingByChallenger.clear();
        for (ActiveSolo solo : activeSoloByPlayer.values()) {
            solo.visuals.despawn();
        }
        activeSoloByPlayer.clear();
        soloCooldownUntil.clear();
        // Recorded duel outcomes are already durable in the escrow coordinator: never blanket-refund.
        for (ActiveDuel duel : new ArrayList<>(activeDuelsById.values())) {
            duel.settled = true;
            if (duel.visuals != null) {
                duel.visuals.despawn();
            }
        }
        activeDuelsById.clear();
        activeDuelByPlayer.clear();
        lockingPlayers.clear();
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof ChinchiroSetupHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!player.getUniqueId().equals(holder.challengerUuid)) {
            return;
        }
        int raw = event.getRawSlot();
        if (raw < 0 || raw >= 27) {
            return;
        }
        if (raw >= 1 && raw <= 7) {
            long preset = STAKE_PRESETS[raw - 1];
            if (preset > maxStakeCoins()) {
                return;
            }
            holder.stakeCoins = preset;
            renderSetupInventory(holder);
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.25f);
            return;
        }
        if (raw == 19) {
            player.closeInventory();
            return;
        }
        if (raw == 25) {
            player.closeInventory();
            Player target = Bukkit.getPlayer(holder.targetUuid);
            if (target == null || !target.isOnline()) {
                sendError(player, holder.targetName + " はすでにオフラインです。");
                return;
            }
            sendChallenge(player, target, holder.stakeCoins);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof ChinchiroSetupHolder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onInventoryClose(InventoryCloseEvent event) {
        // Stateless holder; nothing to clean up
    }

    private void startLockedDuel(
            UUID matchId, PendingChallenge challenge, long stakeMinor) {
        Player challenger = Bukkit.getPlayer(challenge.challengerUuid());
        Player opponent = Bukkit.getPlayer(challenge.opponentUuid());
        if (challenger == null || !challenger.isOnline() || opponent == null || !opponent.isOnline()
                || !challenger.getWorld().equals(opponent.getWorld())) {
            // Outcome not yet recorded: releasing the undecided group lock is the correct abort.
            escrow.cancelAndReleaseGroup(matchId, System.currentTimeMillis());
            lockingPlayers.remove(challenge.challengerUuid(), matchId);
            lockingPlayers.remove(challenge.opponentUuid(), matchId);
            registryRelease(challenge.challengerUuid());
            registryRelease(challenge.opponentUuid());
            return;
        }

        Location cLoc = challenger.getLocation();
        Location oLoc = opponent.getLocation();
        Location midpoint = new Location(
                cLoc.getWorld(),
                (cLoc.getX() + oLoc.getX()) * 0.5,
                Math.min(cLoc.getY(), oLoc.getY()) + 0.72,
                (cLoc.getZ() + oLoc.getZ()) * 0.5);
        double dx = oLoc.getX() - cLoc.getX();
        double dz = oLoc.getZ() - cLoc.getZ();
        float baseYawDeg = (dx * dx + dz * dz) < 1.0e-4
                ? cLoc.getYaw()
                : (float) Math.toDegrees(Math.atan2(-dx, dz));

        TurnResult cTurn = ChinchiroMatchEngine.rollTurn();
        TurnResult oTurn = ChinchiroMatchEngine.rollTurn();
        DuelOutcome outcome = ChinchiroMatchEngine.resolveDuel(
                challenge.challengerUuid(),
                cTurn.finalHand(),
                challenge.opponentUuid(),
                oTurn.finalHand(),
                stakeMinor);

        Map<UUID, Long> payoutsMinor = groupPayoutsMinor(
                outcome, challenge.challengerUuid(), challenge.opponentUuid(), stakeMinor);

        // Write-Ahead: durably record the decided outcome (and kick off its settlement)
        // BEFORE any animation/reveal. A disconnect mid-animation can then never refund
        // or re-roll the result; the recorded plan resumes idempotently to completion.
        CompletableFuture<SettleResult> settlementFuture = escrow.recordDecisionAndSettle(
                matchId, payoutsMinor,
                "mult=" + outcome.multiplier() + "|tie=" + outcome.tie(),
                System.currentTimeMillis());

        ChinchiroVisuals visuals = new ChinchiroVisuals(midpoint, baseYawDeg);
        visuals.spawn(buildDuelHeader(challenge.challengerName(), challenge.opponentName(), challenge.stakeCoins(),
                challenge.challengerName() + " のターン (1投目)", null));

        ActiveDuel duel = new ActiveDuel(
                matchId,
                challenge.challengerUuid(),
                challenge.challengerName(),
                challenge.opponentUuid(),
                challenge.opponentName(),
                challenge.stakeCoins(),
                stakeMinor,
                payoutsMinor,
                cTurn,
                oTurn,
                outcome,
                visuals);

        activeDuelsById.put(matchId, duel);
        activeDuelByPlayer.put(challenge.challengerUuid(), matchId);
        activeDuelByPlayer.put(challenge.opponentUuid(), matchId);
        lockingPlayers.remove(challenge.challengerUuid(), matchId);
        lockingPlayers.remove(challenge.opponentUuid(), matchId);
        registryMarkActive(challenge.challengerUuid(), matchId);
        registryMarkActive(challenge.opponentUuid(), matchId);

        duel.settlementFuture = settlementFuture;
        duel.settlementFuture.whenComplete((result, err) -> {
            if (!activeDuelsById.containsKey(matchId)) {
                registryRelease(duel.challengerUuid);
                registryRelease(duel.opponentUuid);
            }
        });

        String stakeText = challenge.stakeCoins() == 0L
                ? "無料対戦"
                : ("掛け金 " + formatCoins(challenge.stakeCoins()) + " コイン (最大5倍)");
        notifyBoth(duel, "チンチロ対戦開始！ " + challenge.challengerName() + " vs " + challenge.opponentName() + " (" + stakeText + ")");
    }

    private void tickActiveDuels(long nowMs) {
        for (Iterator<Map.Entry<UUID, ActiveDuel>> it = activeDuelsById.entrySet().iterator(); it.hasNext(); ) {
            ActiveDuel duel = it.next().getValue();
            switch (duel.phase) {
                case CHALLENGER_ROLLING -> {
                    ChinchiroHand hand = duel.challengerTurn.rolls().get(duel.rollIndex);
                    duel.visuals.renderRollTick(duel.phaseTick, hand);
                    if (duel.phaseTick >= ChinchiroVisuals.ROLL_TICKS) {
                        duel.visuals.playHandEffect(hand);
                        duel.visuals.updateLabel(buildDuelHeader(
                                duel.challengerName, duel.opponentName, duel.baseStakeCoins,
                                duel.challengerName + " (" + (duel.rollIndex + 1) + "投目): " + hand.diceText() + " " + hand.displayLabel(),
                                null));
                        notifyBoth(duel, duel.challengerName + " の" + (duel.rollIndex + 1) + "投目: "
                                + hand.diceText() + " → " + hand.displayLabel());
                        duel.phase = DuelPhase.CHALLENGER_PAUSE;
                        duel.phaseTick = 0;
                    } else {
                        duel.phaseTick++;
                    }
                }
                case CHALLENGER_PAUSE -> {
                    duel.phaseTick++;
                    boolean hasNextRoll = duel.rollIndex + 1 < duel.challengerTurn.rolls().size();
                    int wait = hasNextRoll ? BETWEEN_ROLL_PAUSE_TICKS : BETWEEN_TURN_PAUSE_TICKS;
                    if (duel.phaseTick >= wait) {
                        if (hasNextRoll) {
                            duel.rollIndex++;
                            duel.phase = DuelPhase.CHALLENGER_ROLLING;
                            duel.phaseTick = 0;
                            duel.visuals.updateLabel(buildDuelHeader(
                                    duel.challengerName, duel.opponentName, duel.baseStakeCoins,
                                    duel.challengerName + " 振り直し！ (" + (duel.rollIndex + 1) + "投目)",
                                    null));
                        } else {
                            duel.rollIndex = 0;
                            duel.phase = DuelPhase.OPPONENT_ROLLING;
                            duel.phaseTick = 0;
                            duel.visuals.updateLabel(buildDuelHeader(
                                    duel.challengerName, duel.opponentName, duel.baseStakeCoins,
                                    duel.opponentName + " のターン (1投目)",
                                    duel.challengerName + ": " + duel.challengerTurn.finalHand().displayLabel()));
                        }
                    }
                }
                case OPPONENT_ROLLING -> {
                    ChinchiroHand hand = duel.opponentTurn.rolls().get(duel.rollIndex);
                    duel.visuals.renderRollTick(duel.phaseTick, hand);
                    if (duel.phaseTick >= ChinchiroVisuals.ROLL_TICKS) {
                        duel.visuals.playHandEffect(hand);
                        duel.visuals.updateLabel(buildDuelHeader(
                                duel.challengerName, duel.opponentName, duel.baseStakeCoins,
                                duel.opponentName + " (" + (duel.rollIndex + 1) + "投目): " + hand.diceText() + " " + hand.displayLabel(),
                                duel.challengerName + ": " + duel.challengerTurn.finalHand().displayLabel()));
                        notifyBoth(duel, duel.opponentName + " の" + (duel.rollIndex + 1) + "投目: "
                                + hand.diceText() + " → " + hand.displayLabel());
                        duel.phase = DuelPhase.OPPONENT_PAUSE;
                        duel.phaseTick = 0;
                    } else {
                        duel.phaseTick++;
                    }
                }
                case OPPONENT_PAUSE -> {
                    duel.phaseTick++;
                    boolean hasNextRoll = duel.rollIndex + 1 < duel.opponentTurn.rolls().size();
                    int wait = hasNextRoll ? BETWEEN_ROLL_PAUSE_TICKS : BETWEEN_TURN_PAUSE_TICKS;
                    if (duel.phaseTick >= wait) {
                        if (hasNextRoll) {
                            duel.rollIndex++;
                            duel.phase = DuelPhase.OPPONENT_ROLLING;
                            duel.phaseTick = 0;
                            duel.visuals.updateLabel(buildDuelHeader(
                                    duel.challengerName, duel.opponentName, duel.baseStakeCoins,
                                    duel.opponentName + " 振り直し！ (" + (duel.rollIndex + 1) + "投目)",
                                    duel.challengerName + ": " + duel.challengerTurn.finalHand().displayLabel()));
                        } else {
                            settleCompletedDuel(duel, nowMs);
                            duel.phase = DuelPhase.FINAL_REVEAL;
                            duel.phaseTick = 0;
                        }
                    }
                }
                case FINAL_REVEAL -> {
                    duel.phaseTick++;
                    if (duel.phaseTick >= FINAL_REVEAL_TICKS) {
                        duel.visuals.despawn();
                        activeDuelByPlayer.remove(duel.challengerUuid, duel.matchId);
                        activeDuelByPlayer.remove(duel.opponentUuid, duel.matchId);
                        registryRelease(duel.challengerUuid);
                        registryRelease(duel.opponentUuid);
                        it.remove();
                    }
                }
            }
        }
    }

    private void tickActiveSolos() {
        for (Iterator<Map.Entry<UUID, ActiveSolo>> it = activeSoloByPlayer.entrySet().iterator(); it.hasNext(); ) {
            ActiveSolo solo = it.next().getValue();
            if (solo.revealing) {
                solo.phaseTick++;
                if (solo.phaseTick >= SOLO_REVEAL_TICKS) {
                    solo.visuals.despawn();
                    it.remove();
                }
                continue;
            }
            if (solo.pausing) {
                solo.phaseTick++;
                if (solo.phaseTick >= BETWEEN_ROLL_PAUSE_TICKS) {
                    solo.rollIndex++;
                    solo.pausing = false;
                    solo.phaseTick = 0;
                    solo.visuals.updateLabel(buildSoloLabel(solo.playerName, solo.rollIndex + 1, null));
                    Player p = Bukkit.getPlayer(solo.playerUuid);
                    if (p != null && p.isOnline()) {
                        sendInfo(p, "目なし！ 振り直し（" + (solo.rollIndex + 1) + "投目）");
                    }
                }
                continue;
            }
            ChinchiroHand hand = solo.turn.rolls().get(solo.rollIndex);
            solo.visuals.renderRollTick(solo.phaseTick, hand);
            if (solo.phaseTick >= ChinchiroVisuals.ROLL_TICKS) {
                solo.visuals.playHandEffect(hand);
                solo.visuals.updateLabel(buildSoloLabel(solo.playerName, solo.rollIndex + 1, hand));
                boolean hasNext = solo.rollIndex + 1 < solo.turn.rolls().size();
                if (hasNext) {
                    solo.pausing = true;
                    solo.phaseTick = 0;
                } else {
                    solo.revealing = true;
                    solo.phaseTick = 0;
                    Player p = Bukkit.getPlayer(solo.playerUuid);
                    if (p != null && p.isOnline()) {
                        p.sendMessage(PREFIX
                                .append(Component.text("ソロチンチロ結果: ", NamedTextColor.WHITE))
                                .append(Component.text(hand.diceText() + " " + hand.displayLabel(),
                                        hand.isHighRank() ? NamedTextColor.GOLD
                                                : (hand.isBustRank() ? NamedTextColor.RED : NamedTextColor.AQUA),
                                        TextDecoration.BOLD)));
                    }
                }
            } else {
                solo.phaseTick++;
            }
        }
    }

    private void settleCompletedDuel(ActiveDuel duel, long nowMs) {
        if (duel.settled) {
            return;
        }
        duel.settled = true;
        DuelOutcome out = duel.outcome;
        registryMarkSettlement(duel.challengerUuid);
        registryMarkSettlement(duel.opponentUuid);
        // The decided payouts were recorded at duel start; resume drives the same plan to
        // completion idempotently (a no-op when it already finished during the animation).
        escrow.resumeRecordedSettlement(duel.matchId, nowMs);

        if (out.tie()) {
            duel.visuals.updateLabel(Component.text("◎ 引き分け！", NamedTextColor.YELLOW, TextDecoration.BOLD)
                    .append(Component.newline())
                    .append(Component.text(
                            duel.challengerName + " " + out.challengerHand().displayLabel()
                                    + " = " + duel.opponentName + " " + out.opponentHand().displayLabel(),
                            NamedTextColor.WHITE)));
            notifyBoth(duel, "引き分け！ 掛け金は全額返還されました。");
            recordDuelStatsOnce(duel, nowMs);
            return;
        }

        UUID winnerUuid = out.winner();
        UUID loserUuid = out.loser();
        String winnerName = winnerUuid.equals(duel.challengerUuid) ? duel.challengerName : duel.opponentName;
        String loserName = loserUuid.equals(duel.challengerUuid) ? duel.challengerName : duel.opponentName;
        int mult = out.multiplier();
        long payoutCoins = duel.baseStakeCoins * (long) mult;

        String payoutSuffix = payoutCoins > 0L
                ? (" (+" + formatCoins(payoutCoins) + " コイン / " + mult + "倍！)")
                : (" (" + mult + "倍勝ち！)");
        duel.visuals.updateLabel(Component.text("★ 勝者: " + winnerName + " ★", NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.newline())
                .append(Component.text(
                        duel.challengerName + " " + out.challengerHand().displayLabel()
                                + " vs " + duel.opponentName + " " + out.opponentHand().displayLabel(),
                        NamedTextColor.WHITE))
                .append(payoutCoins > 0L
                        ? Component.newline().append(Component.text(payoutSuffix.trim(), NamedTextColor.GREEN, TextDecoration.BOLD))
                        : Component.empty()));

        notifyBoth(duel, "決着！ " + winnerName + " の勝利！" + payoutSuffix + " （敗者: " + loserName + "）");
        recordDuelStatsOnce(duel, nowMs);
    }

    private void recordDuelStatsOnce(ActiveDuel duel, long nowMs) {
        if (duel.statsRecorded) {
            return;
        }
        duel.statsRecorded = true;
        DuelOutcome out = duel.outcome;
        if (out.tie()) {
            recordStatsAsync(duel.challengerUuid, duel.challengerName, false, 0L, nowMs);
            recordStatsAsync(duel.opponentUuid, duel.opponentName, false, 0L, nowMs);
            return;
        }
        UUID winnerUuid = out.winner();
        UUID loserUuid = out.loser();
        String winnerName = winnerUuid.equals(duel.challengerUuid) ? duel.challengerName : duel.opponentName;
        String loserName = loserUuid.equals(duel.challengerUuid) ? duel.challengerName : duel.opponentName;
        recordStatsAsync(winnerUuid, winnerName, true, out.payoutMinor(), nowMs);
        recordStatsAsync(loserUuid, loserName, false, -out.payoutMinor(), nowMs);
    }

    private void recordStatsAsync(UUID playerUuid, String playerName, boolean won, long netMinor, long nowMs) {
        if (!plugin.isEnabled()) {
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                database.recordChinchiroResult(playerUuid, playerName, won, netMinor, nowMs);
            } catch (IOException ex) {
                plugin.getLogger().log(Level.WARNING, "Failed to record chinchiro stats for " + playerUuid, ex);
            }
        });
    }

    private void expirePendingChallenges(long nowMs) {
        for (Iterator<Map.Entry<UUID, PendingChallenge>> it = pendingByChallenger.entrySet().iterator(); it.hasNext(); ) {
            PendingChallenge c = it.next().getValue();
            if (nowMs >= c.expiresAtMs()) {
                it.remove();
                Player ch = Bukkit.getPlayer(c.challengerUuid());
                if (ch != null && ch.isOnline()) {
                    sendInfo(ch, c.opponentName() + " へのチンチロ挑戦は時間切れになりました。");
                }
            }
        }
    }

    private PendingChallenge findIncomingChallenge(UUID opponentUuid, String optionalChallengerName, long nowMs) {
        return pendingByChallenger.values().stream()
                .filter(c -> c.opponentUuid().equals(opponentUuid))
                .filter(c -> nowMs < c.expiresAtMs())
                .filter(c -> optionalChallengerName == null || optionalChallengerName.isBlank()
                        || c.challengerName().equalsIgnoreCase(optionalChallengerName))
                .max(Comparator.comparingLong(PendingChallenge::createdAtMs))
                .orElse(null);
    }

    private boolean validateTargetBasic(Player challenger, Player target, double maxRange) {
        if (challenger.getUniqueId().equals(target.getUniqueId())) {
            sendError(challenger, "自分自身には対戦を申し込めません（1人練習は /chinchiro solo）。");
            return false;
        }
        if (!challenger.getWorld().equals(target.getWorld())) {
            sendError(challenger, target.getName() + " は別ワールドにいます。");
            return false;
        }
        if (!isWorldAllowed(config, challenger.getWorld().getName())) {
            sendError(challenger, "このワールドではチンチロ対戦を行えません。");
            return false;
        }
        if (challenger.getLocation().distanceSquared(target.getLocation()) > maxRange * maxRange) {
            sendError(challenger, target.getName() + " が遠すぎます（" + (int) maxRange + "m以内に近づいてください）。");
            return false;
        }
        if (isBusyForChallenge(challenger.getUniqueId())) {
            sendError(challenger, "現在ほかのゲームに対戦中、または精算処理中です。");
            return false;
        }
        if (isBusyForChallenge(target.getUniqueId())) {
            sendError(challenger, target.getName() + " は現在ほかのゲームに対戦中です。");
            return false;
        }
        return true;
    }

    private boolean isBusyForChallenge(UUID uuid) {
        return isPlayerInMatch(uuid) || escrow.isSettling(uuid) || externalMatchCheck.test(uuid);
    }

    private void renderSetupInventory(ChinchiroSetupHolder holder) {
        Inventory inv = holder.inventory;
        ItemStack filler = createItem(Material.GRAY_STAINED_GLASS_PANE, Component.text(" "), List.of());
        for (int i = 0; i < 27; i++) {
            inv.setItem(i, filler);
        }

        for (int i = 0; i < STAKE_PRESETS.length; i++) {
            long coins = STAKE_PRESETS[i];
            if (coins > maxStakeCoins()) {
                continue;
            }
            boolean selected = (coins == holder.stakeCoins);
            Material mat = selected ? Material.GOLD_BLOCK : (coins == 0L ? Material.WHITE_WOOL : Material.GOLD_INGOT);
            String title = coins == 0L ? "無料対戦 (0 コイン)" : (formatCoins(coins) + " コイン");
            List<Component> lore = new ArrayList<>();
            if (coins > 0L) {
                lore.add(Component.text("最大5倍ロック額: " + formatCoins(coins * 5L) + " コイン", NamedTextColor.YELLOW));
                lore.add(Component.text("手数料: 0% / 余剰ロックは自動返還", NamedTextColor.GRAY));
            } else {
                lore.add(Component.text("コイン移動なしのカジュアル対戦", NamedTextColor.GRAY));
            }
            lore.add(selected
                    ? Component.text("▶ 選択中", NamedTextColor.GREEN, TextDecoration.BOLD)
                    : Component.text("クリックして選択", NamedTextColor.AQUA));
            inv.setItem(1 + i, createItem(mat, Component.text(title, selected ? NamedTextColor.GOLD : NamedTextColor.WHITE, TextDecoration.BOLD), lore));
        }

        ItemStack bowlIcon = ChinchiroVisuals.buildModelItem(ChinchiroVisuals.MODEL_BOWL);
        ItemMeta bowlMeta = bowlIcon.getItemMeta();
        if (bowlMeta != null) {
            bowlMeta.displayName(Component.text("3Dチンチロリン 1v1タイマン", NamedTextColor.GOLD, TextDecoration.BOLD));
            bowlMeta.lore(List.of(
                    Component.text("相手: " + holder.targetName, NamedTextColor.WHITE),
                    Component.text("基本掛け金: " + (holder.stakeCoins == 0L ? "無料" : formatCoins(holder.stakeCoins) + " コイン"), NamedTextColor.YELLOW),
                    Component.text("ピンゾロ5倍 / アラシ3倍 / シゴロ2倍", NamedTextColor.AQUA),
                    Component.text("ヒフミ2倍払い / ションベン即負け", NamedTextColor.RED)));
            bowlIcon.setItemMeta(bowlMeta);
        }
        inv.setItem(13, bowlIcon);

        inv.setItem(19, createItem(
                Material.RED_CONCRETE,
                Component.text("キャンセル", NamedTextColor.RED, TextDecoration.BOLD),
                List.of(Component.text("設定画面を閉じる", NamedTextColor.GRAY))));
        inv.setItem(25, createItem(
                Material.EMERALD_BLOCK,
                Component.text("挑戦状を送る！", NamedTextColor.GREEN, TextDecoration.BOLD),
                List.of(
                        Component.text(holder.targetName + " へ3Dチンチロを申し込む", NamedTextColor.WHITE),
                        Component.text("掛け金: " + (holder.stakeCoins == 0L ? "無料" : formatCoins(holder.stakeCoins) + " コイン"), NamedTextColor.YELLOW))));
    }

    private static Component buildDuelHeader(
            String challengerName, String opponentName, long stakeCoins, String statusLine, String subLine) {
        Component header = Component.text("◎ 3Dチンチロ対戦 ◎", NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.newline())
                .append(Component.text(challengerName + " vs " + opponentName, NamedTextColor.WHITE))
                .append(stakeCoins > 0L
                        ? Component.text(" (" + formatCoins(stakeCoins) + "C)", NamedTextColor.YELLOW)
                        : Component.text(" (無料)", NamedTextColor.AQUA))
                .append(Component.newline())
                .append(Component.text(statusLine, NamedTextColor.GREEN, TextDecoration.BOLD));
        if (subLine != null && !subLine.isBlank()) {
            header = header.append(Component.newline()).append(Component.text(subLine, NamedTextColor.GRAY));
        }
        return header;
    }

    private static Component buildSoloLabel(String playerName, int rollNumber, ChinchiroHand hand) {
        if (hand == null) {
            return Component.text("◎ ソロチンチロ (" + rollNumber + "投目) ◎", NamedTextColor.GOLD, TextDecoration.BOLD)
                    .append(Component.newline())
                    .append(Component.text(playerName + " がサイコロを振っています…", NamedTextColor.WHITE));
        }
        NamedTextColor color = hand.isHighRank()
                ? NamedTextColor.GOLD
                : (hand.isBustRank() ? NamedTextColor.RED : NamedTextColor.GREEN);
        return Component.text("◎ " + hand.diceText() + " " + hand.displayLabel() + " ◎", color, TextDecoration.BOLD)
                .append(Component.newline())
                .append(Component.text(playerName + " (" + rollNumber + "投目)", NamedTextColor.WHITE));
    }

    private static ItemStack createItem(Material mat, Component name, List<Component> lore) {
        ItemStack stack = new ItemStack(mat);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(name);
            meta.lore(lore);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private void notifyBoth(ActiveDuel duel, String msg) {
        Player c = Bukkit.getPlayer(duel.challengerUuid);
        Player o = Bukkit.getPlayer(duel.opponentUuid);
        if (c != null && c.isOnline()) {
            sendInfo(c, msg);
        }
        if (o != null && o.isOnline()) {
            sendInfo(o, msg);
        }
    }

    private void sendInfo(Player player, String msg) {
        player.sendMessage(PREFIX.append(Component.text(msg, NamedTextColor.WHITE)));
    }

    private void sendError(Player player, String msg) {
        player.sendMessage(PREFIX.append(Component.text(msg, NamedTextColor.RED)));
    }

    private void runOnMain(Runnable action) {
        if (!plugin.isEnabled()) {
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            action.run();
        } else {
            Bukkit.getScheduler().runTask(plugin, action);
        }
    }

    private long toMinor(long coins) {
        return Math.multiplyExact(coins, 100L);
    }

    private static String formatCoins(long coins) {
        return NumberFormat.getIntegerInstance(Locale.US).format(coins);
    }
}
