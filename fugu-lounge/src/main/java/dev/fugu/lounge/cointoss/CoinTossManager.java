package dev.fugu.lounge.cointoss;

import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.lounge.LoungeParticipationRegistry;
import dev.fugu.lounge.LoungeParticipationRegistry.GameKind;
import dev.fugu.lounge.LoungeParticipationRegistry.State;
import dev.fugu.lounge.LoungeTexts;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.economy.WagerEscrowCoordinator;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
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
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Coordinates 1v1 Coin Toss duels, invitations, quick setup GUI, P2P wager escrow,
 * 3D world-space animated coin flips, and solo practice tosses.
 */
public final class CoinTossManager implements Listener {
    public static final double FRONT_TARGET_MAX_DISTANCE = 8.0;
    public static final double CHALLENGE_MAX_DISTANCE = 16.0;
    public static final long INVITE_TTL_MS = 30_000L;
    public static final long MAX_STAKE_COINS = 50_000L;
    public static final List<Long> STAKE_PRESETS_COINS =
            List.of(0L, 100L, 500L, 1_000L, 5_000L, 10_000L, 50_000L);

    private static final int ROUND_REVEAL_TICKS = 30;
    private static final int FINAL_REVEAL_TICKS = 48;

    public record PendingInvite(
            UUID challengerId,
            String challengerName,
            UUID targetId,
            String targetName,
            long stakeCoins,
            CoinSide challengerSide,
            CoinTossFormat format,
            long expiresAtMs) {}

    private static final class ActiveDuel {
        final CoinTossMatchEngine engine;
        final String challengerName;
        final String opponentName;
        final CoinTossVisuals visuals;
        CoinTossMatchEngine.RoundOutcome currentRound;
        int phaseTick;
        boolean inReveal;
        boolean settled;

        ActiveDuel(
                CoinTossMatchEngine engine,
                String challengerName,
                String opponentName,
                CoinTossVisuals visuals) {
            this.engine = engine;
            this.challengerName = challengerName;
            this.opponentName = opponentName;
            this.visuals = visuals;
        }
    }

    private static final class ActiveSoloToss {
        final UUID playerId;
        final String playerName;
        final CoinSide pickedSide;
        final CoinSide landedSide;
        final CoinTossVisuals visuals;
        int phaseTick;
        boolean inReveal;

        ActiveSoloToss(
                UUID playerId,
                String playerName,
                CoinSide pickedSide,
                CoinSide landedSide,
                CoinTossVisuals visuals) {
            this.playerId = playerId;
            this.playerName = playerName;
            this.pickedSide = pickedSide;
            this.landedSide = landedSide;
            this.visuals = visuals;
        }
    }

    private static final class SetupGuiHolder implements InventoryHolder {
        final UUID challengerId;
        final UUID targetId;
        final String targetName;
        long stakeCoins;
        CoinSide side;
        CoinTossFormat format;
        Inventory inventory;

        SetupGuiHolder(UUID challengerId, UUID targetId, String targetName) {
            this.challengerId = challengerId;
            this.targetId = targetId;
            this.targetName = targetName;
            this.stakeCoins = 0L;
            this.side = CoinSide.HEADS;
            this.format = CoinTossFormat.BO1;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final JavaPlugin plugin;
    private volatile LoungeConfig config;
    private final LoungeDatabase db;
    private final WagerEscrowCoordinator escrow;
    private volatile Predicate<UUID> externalMatchCheck = id -> false;
    private volatile LoungeParticipationRegistry participationRegistry;
    private volatile BooleanSupplier randomOverride;
    private volatile boolean shuttingDown;

    private final Map<UUID, PendingInvite> outgoingInvites = new ConcurrentHashMap<>();
    private final Map<UUID, ActiveDuel> activeDuelsByMatchId = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> playerToMatchId = new ConcurrentHashMap<>();
    private final Map<UUID, ActiveSoloToss> activeSolosByPlayer = new ConcurrentHashMap<>();
    private final Set<UUID> lockingPlayers = ConcurrentHashMap.newKeySet();

    public CoinTossManager(
            JavaPlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            WagerEscrowCoordinator escrow) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.db = Objects.requireNonNull(db, "db");
        this.escrow = Objects.requireNonNull(escrow, "escrow");
    }

    /** Plugin-less constructor for plain-JVM unit tests (same package). Production uses the public constructor. */
    CoinTossManager(LoungeConfig config, LoungeDatabase db, WagerEscrowCoordinator escrow) {
        this.plugin = null;
        this.config = Objects.requireNonNull(config, "config");
        this.db = Objects.requireNonNull(db, "db");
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

    private void registryReserve(UUID pid, UUID matchId, State state) {
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry != null) {
            registry.tryReserve(pid, GameKind.COINTOSS, "", matchId, state, System.currentTimeMillis());
        }
    }

    private void registryMarkSettlement(UUID pid) {
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry != null && registry.reservationOf(pid).isPresent()) {
            registry.markSettlementPending(pid, System.currentTimeMillis());
        }
    }

    private void registryRelease(UUID pid) {
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry != null) {
            registry.reservationOf(pid).ifPresent(res -> registry.release(pid, res.generation()));
        }
    }

    private void registryReleaseForMatch(UUID pid, UUID matchId) {
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry != null) {
            registry.reservationOf(pid)
                    .filter(res -> res.gameKind() == GameKind.COINTOSS && matchId != null
                            && matchId.equals(res.matchId()))
                    .ifPresent(res -> registry.release(pid, res.generation()));
        }
    }

    private void registryReleaseNonSettlement(UUID pid) {
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry != null) {
            registry.reservationOf(pid)
                    .filter(res -> res.gameKind() == GameKind.COINTOSS
                            && res.state() != State.SETTLEMENT_PENDING)
                    .ifPresent(res -> registry.release(pid, res.generation()));
        }
    }

    private void registryMarkActive(UUID pid, UUID matchId) {
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry == null) {
            return;
        }
        var existing = registry.reservationOf(pid);
        if (existing.isPresent() && existing.get().gameKind() == GameKind.COINTOSS) {
            registry.markActiveMatch(pid, matchId, System.currentTimeMillis());
        } else if (existing.isEmpty()) {
            registryReserve(pid, matchId, State.ACTIVE_MATCH);
        }
    }

    /** Package-private test hook for deterministic coin outcomes. */
    void setRandomOverride(BooleanSupplier randomOverride) {
        this.randomOverride = randomOverride;
    }

    public boolean isPlayerInMatch(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        return playerToMatchId.containsKey(playerId)
                || lockingPlayers.contains(playerId)
                || activeSolosByPlayer.containsKey(playerId);
    }

    public int activeDuelCount() {
        return activeDuelsByMatchId.size();
    }

    public int pendingInviteCount() {
        return outgoingInvites.size();
    }

    public long maxAllowedStakeCoins() {
        long configMax = config.maxWagerMinor() / LoungeConfig.MINOR_PER_COIN;
        return Math.min(MAX_STAKE_COINS, Math.max(0L, configMax));
    }

    public boolean isBusyAnywhere(UUID playerId) {
        return isPlayerInMatch(playerId)
                || externalMatchCheck.test(playerId)
                || escrow.isSettling(playerId);
    }

    public Optional<PendingInvite> getOutgoingInvite(UUID challengerId) {
        if (challengerId == null) {
            return Optional.empty();
        }
        PendingInvite inv = outgoingInvites.get(challengerId);
        if (inv != null && inv.expiresAtMs() <= System.currentTimeMillis()) {
            outgoingInvites.remove(challengerId, inv);
            return Optional.empty();
        }
        return Optional.ofNullable(inv);
    }

    public List<PendingInvite> getIncomingInvites(UUID targetId) {
        if (targetId == null) {
            return List.of();
        }
        long now = System.currentTimeMillis();
        List<PendingInvite> list = new ArrayList<>();
        for (PendingInvite inv : outgoingInvites.values()) {
            if (inv.expiresAtMs() <= now) {
                outgoingInvites.remove(inv.challengerId(), inv);
                continue;
            }
            if (inv.targetId().equals(targetId)) {
                list.add(inv);
            }
        }
        return list;
    }

    // ---- Quick Setup GUI ----

    public boolean openSetupGui(Player challenger, Player target) {
        if (!validateChallengePreconditions(challenger, target, 0L)) {
            return false;
        }
        SetupGuiHolder holder = new SetupGuiHolder(challenger.getUniqueId(), target.getUniqueId(), target.getName());
        Inventory inv = Bukkit.createInventory(holder, 27, LoungeTexts.guiTitle("コイントス対戦設定"));
        holder.inventory = inv;
        renderSetupGui(holder);
        challenger.openInventory(inv);
        return true;
    }

    private void renderSetupGui(SetupGuiHolder holder) {
        Inventory inv = holder.inventory;
        inv.clear();

        ItemStack filler = namedItem(Material.GRAY_STAINED_GLASS_PANE, " ", NamedTextColor.DARK_GRAY, List.of());
        for (int i = 0; i < 27; i++) {
            inv.setItem(i, filler);
        }

        // Slot 4: Summary / Target
        String stakeText = holder.stakeCoins <= 0L
                ? "無料 (0 コイン)"
                : LoungeTexts.formatCoins(holder.stakeCoins * LoungeConfig.MINOR_PER_COIN);
        inv.setItem(4, namedItem(
                Material.PLAYER_HEAD,
                "対戦相手: " + holder.targetName,
                NamedTextColor.GOLD,
                List.of(
                        LoungeTexts.lore("賭け金: " + stakeText + " (手数料 0%)", NamedTextColor.YELLOW),
                        LoungeTexts.lore("あなたの選択: " + holder.side.labelJa(), NamedTextColor.AQUA),
                        LoungeTexts.lore("勝負形式: " + holder.format.labelJa(), NamedTextColor.GREEN))));

        // Slots 10..16: Stake presets
        long maxStake = maxAllowedStakeCoins();
        for (int i = 0; i < STAKE_PRESETS_COINS.size(); i++) {
            long coins = STAKE_PRESETS_COINS.get(i);
            if (coins > maxStake) {
                continue;
            }
            boolean selected = (holder.stakeCoins == coins);
            Material mat = selected
                    ? Material.GOLD_BLOCK
                    : (coins == 0L ? Material.IRON_NUGGET : Material.GOLD_NUGGET);
            String label = coins == 0L
                    ? (selected ? "★ 無料 (0 コイン)" : "無料 (0 コイン)")
                    : (selected ? "★ " : "") + LoungeTexts.formatCoins(coins * LoungeConfig.MINOR_PER_COIN);
            inv.setItem(10 + i, namedItem(
                    mat,
                    label,
                    selected ? NamedTextColor.GOLD : NamedTextColor.WHITE,
                    List.of(LoungeTexts.lore(selected ? "選択中" : "クリックで賭け金を変更", NamedTextColor.GRAY))));
        }

        // Slot 20: Side toggle (custom 3D coin icon)
        ItemStack sideItem = CoinTossVisuals.buildCoinItem(
                holder.side == CoinSide.HEADS ? CoinTossVisuals.MODEL_HEADS : CoinTossVisuals.MODEL_TAILS);
        ItemMeta sideMeta = sideItem.getItemMeta();
        if (sideMeta != null) {
            sideMeta.displayName(LoungeTexts.itemNameBold("あなたの面: " + holder.side.labelJa(), NamedTextColor.GOLD));
            sideMeta.lore(List.of(
                    LoungeTexts.lore("相手の面: " + holder.side.opposite().labelJa(), NamedTextColor.GRAY),
                    LoungeTexts.lore("クリックで表 / 裏を切替", NamedTextColor.YELLOW)));
            sideItem.setItemMeta(sideMeta);
        }
        inv.setItem(20, sideItem);

        // Slot 22: Format toggle
        inv.setItem(22, namedItem(
                holder.format == CoinTossFormat.BO1 ? Material.CLOCK : Material.NETHER_STAR,
                "形式: " + holder.format.labelJa(),
                NamedTextColor.AQUA,
                List.of(
                        LoungeTexts.lore(holder.format == CoinTossFormat.BO1
                                ? "1回トスで即決着！"
                                : "最大3回トス・先に2勝で勝利！", NamedTextColor.GRAY),
                        LoungeTexts.lore("クリックで 1本勝負 / 2勝先取(BO3) 切替", NamedTextColor.YELLOW))));

        // Slot 24: Send challenge
        inv.setItem(24, namedItem(
                Material.LIME_CONCRETE,
                "挑戦状を送る！",
                NamedTextColor.GREEN,
                List.of(
                        LoungeTexts.lore(holder.targetName + " にコイントスを仕掛ける", NamedTextColor.WHITE),
                        LoungeTexts.lore("相手が30秒以内に受諾すると即スタート", NamedTextColor.GRAY))));

        // Slot 26: Close
        inv.setItem(26, namedItem(Material.BARRIER, "閉じる", NamedTextColor.RED, List.of()));
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof SetupGuiHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!player.getUniqueId().equals(holder.challengerId)) {
            player.closeInventory();
            return;
        }
        if (event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        int slot = event.getRawSlot();
        if (slot >= 10 && slot < 10 + STAKE_PRESETS_COINS.size()) {
            long coins = STAKE_PRESETS_COINS.get(slot - 10);
            if (coins <= maxAllowedStakeCoins()) {
                holder.stakeCoins = coins;
                renderSetupGui(holder);
            }
            return;
        }
        if (slot == 20) {
            holder.side = holder.side.opposite();
            renderSetupGui(holder);
            return;
        }
        if (slot == 22) {
            holder.format = holder.format.next();
            renderSetupGui(holder);
            return;
        }
        if (slot == 24) {
            player.closeInventory();
            Player target = Bukkit.getPlayer(holder.targetId);
            if (target == null || !target.isOnline()) {
                LoungeTexts.sendWarn(player, holder.targetName + " はオフラインになりました。");
                return;
            }
            sendChallenge(player, target, holder.stakeCoins, holder.side, holder.format);
            return;
        }
        if (slot == 26) {
            player.closeInventory();
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof SetupGuiHolder) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventoryClose(InventoryCloseEvent event) {
        // Nothing persistent to clean up; holder is GC'd with inventory.
    }

    // ---- Challenge Flow ----

    public boolean sendChallenge(
            Player challenger,
            Player target,
            long stakeCoins,
            CoinSide side,
            CoinTossFormat format) {
        Objects.requireNonNull(challenger, "challenger");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(format, "format");
        if (!validateChallengePreconditions(challenger, target, stakeCoins)) {
            return false;
        }

        long expiresAt = System.currentTimeMillis() + INVITE_TTL_MS;
        PendingInvite invite = new PendingInvite(
                challenger.getUniqueId(),
                challenger.getName(),
                target.getUniqueId(),
                target.getName(),
                stakeCoins,
                side,
                format,
                expiresAt);
        outgoingInvites.put(challenger.getUniqueId(), invite);

        String stakeLabel = stakeCoins <= 0L
                ? "無料"
                : LoungeTexts.formatCoins(stakeCoins * LoungeConfig.MINOR_PER_COIN);
        LoungeTexts.sendSuccess(
                challenger,
                target.getName() + " にコイントス挑戦状を送信しました ("
                        + format.labelJa() + " / " + stakeLabel + " / あなた: " + side.shortJa() + "・30秒有効)");

        Component acceptBtn = Component.text("[✔ 受ける]", NamedTextColor.GREEN, TextDecoration.BOLD)
                .clickEvent(ClickEvent.runCommand("/cointoss accept " + challenger.getName()))
                .hoverEvent(HoverEvent.showText(Component.text("クリックしてコイントス対戦を開始", NamedTextColor.GREEN)));
        Component declineBtn = Component.text("[✖ 断る]", NamedTextColor.RED, TextDecoration.BOLD)
                .clickEvent(ClickEvent.runCommand("/cointoss decline " + challenger.getName()))
                .hoverEvent(HoverEvent.showText(Component.text("クリックして挑戦を断る", NamedTextColor.RED)));

        Component inviteMsg = LoungeTexts.PREFIX
                .append(Component.text(challenger.getName() + " からコイントス対戦の挑戦！ ", NamedTextColor.YELLOW))
                .append(Component.text(
                        "(" + format.labelJa() + " / 賭け: " + stakeLabel + " / 相手:" + side.shortJa()
                                + " あなた:" + side.opposite().shortJa() + ") ",
                        NamedTextColor.WHITE))
                .append(acceptBtn)
                .append(Component.text(" "))
                .append(declineBtn);
        target.sendMessage(inviteMsg);
        return true;
    }

    public boolean acceptChallenge(Player target, String challengerNameOpt) {
        Objects.requireNonNull(target, "target");
        if (shuttingDown) {
            LoungeTexts.sendWarn(target, "サーバー停止中のため開始できません。");
            return false;
        }
        Optional<PendingInvite> found = resolveIncomingInvite(target.getUniqueId(), challengerNameOpt);
        if (found.isEmpty()) {
            LoungeTexts.sendWarn(target, "有効なコイントス挑戦状が見つかりません。");
            return false;
        }
        PendingInvite invite = found.get();
        // Atomic removal prevents double-accept race
        if (!outgoingInvites.remove(invite.challengerId(), invite)) {
            LoungeTexts.sendWarn(target, "その挑戦状はすでに処理されました。");
            return false;
        }
        if (invite.expiresAtMs() <= System.currentTimeMillis()) {
            LoungeTexts.sendWarn(target, "その挑戦状は期限切れです。");
            return false;
        }

        Player challenger = Bukkit.getPlayer(invite.challengerId());
        if (challenger == null || !challenger.isOnline()) {
            LoungeTexts.sendWarn(target, invite.challengerName() + " はオフラインになりました。");
            return false;
        }
        if (!validateChallengePreconditions(challenger, target, invite.stakeCoins())) {
            return false;
        }

        // Reserve both players synchronously before async escrow lock
        if (!lockingPlayers.add(challenger.getUniqueId())) {
            LoungeTexts.sendWarn(target, challenger.getName() + " は別の決済処理中です。");
            return false;
        }
        if (!lockingPlayers.add(target.getUniqueId())) {
            lockingPlayers.remove(challenger.getUniqueId());
            LoungeTexts.sendWarn(target, "現在別の決済処理中です。");
            return false;
        }

        UUID matchId = UUID.randomUUID();
        long stakeMinor = invite.stakeCoins() * LoungeConfig.MINOR_PER_COIN;
        long nowMs = System.currentTimeMillis();
        Location anchor = computeMidpointAnchor(challenger, target);
        float yaw = computeFacingYaw(challenger, target);

        // Reserve LOCKING_HOLD for both players before the async escrow lock so no other
        // game can grab either player through the participation registry in the meantime.
        registryReserve(challenger.getUniqueId(), matchId, State.LOCKING_HOLD);
        registryReserve(target.getUniqueId(), matchId, State.LOCKING_HOLD);

        escrow.lockBoth(matchId, challenger.getUniqueId(), target.getUniqueId(), stakeMinor, nowMs)
                .whenComplete((lockResult, err) -> runOnMain(() -> {
                    if (err != null || lockResult == null || !lockResult.ok() || shuttingDown) {
                        lockingPlayers.remove(challenger.getUniqueId());
                        lockingPlayers.remove(target.getUniqueId());
                        registryReleaseForMatch(challenger.getUniqueId(), matchId);
                        registryReleaseForMatch(target.getUniqueId(), matchId);
                        if (lockResult != null && lockResult.ok() && shuttingDown) {
                            escrow.cancelAndReleaseBoth(matchId, System.currentTimeMillis());
                        }
                        if (err != null) {
                            if (plugin != null) {
                                plugin.getLogger().log(Level.WARNING, "CoinToss escrow lock failed", err);
                            }
                            LoungeTexts.sendError(challenger, "賭け金のロックに失敗しました。");
                            LoungeTexts.sendError(target, "賭け金のロックに失敗しました。");
                        } else if (lockResult != null && lockResult.nsf()) {
                            String poorName = challenger.getUniqueId().equals(lockResult.failedPlayer())
                                    ? challenger.getName()
                                    : target.getName();
                            LoungeTexts.sendWarn(challenger, poorName + " の所持コインが不足しているため中止しました。");
                            LoungeTexts.sendWarn(target, poorName + " の所持コインが不足しているため中止しました。");
                        } else if (!shuttingDown) {
                            LoungeTexts.sendWarn(challenger, "賭け金のロックを完了できなかったため中止しました。");
                            LoungeTexts.sendWarn(target, "賭け金のロックを完了できなかったため中止しました。");
                        }
                        return;
                    }

                    // Escrow locked cleanly -> start match!
                    BooleanSupplier supplier = randomOverride;
                    CoinTossMatchEngine engine = supplier == null
                            ? new CoinTossMatchEngine(
                                    matchId,
                                    invite.challengerId(),
                                    invite.targetId(),
                                    invite.challengerSide(),
                                    invite.format(),
                                    stakeMinor)
                            : new CoinTossMatchEngine(
                                    matchId,
                                    invite.challengerId(),
                                    invite.targetId(),
                                    invite.challengerSide(),
                                    invite.format(),
                                    stakeMinor,
                                    supplier);

                    CoinTossVisuals visuals = new CoinTossVisuals(anchor, yaw);
                    ActiveDuel duel = new ActiveDuel(engine, invite.challengerName(), invite.targetName(), visuals);
                    activeDuelsByMatchId.put(matchId, duel);
                    playerToMatchId.put(invite.challengerId(), matchId);
                    playerToMatchId.put(invite.targetId(), matchId);
                    registryMarkActive(invite.challengerId(), matchId);
                    registryMarkActive(invite.targetId(), matchId);
                    lockingPlayers.remove(challenger.getUniqueId());
                    lockingPlayers.remove(target.getUniqueId());

                    String stakeText = stakeMinor <= 0L ? "無料" : LoungeTexts.formatCoins(stakeMinor);
                    String startMsg = "コイントス開始！ " + invite.challengerName() + "(" + invite.challengerSide().shortJa()
                            + ") vs " + invite.targetName() + "(" + invite.challengerSide().opposite().shortJa()
                            + ") [" + invite.format().labelJa() + " / " + stakeText + "]";
                    notifyParticipant(invite.challengerId(), startMsg, NamedTextColor.GOLD);
                    notifyParticipant(invite.targetId(), startMsg, NamedTextColor.GOLD);

                    beginNextRound(duel);
                }));
        return true;
    }

    public boolean declineChallenge(Player target, String challengerNameOpt) {
        Objects.requireNonNull(target, "target");
        Optional<PendingInvite> found = resolveIncomingInvite(target.getUniqueId(), challengerNameOpt);
        if (found.isEmpty()) {
            LoungeTexts.sendWarn(target, "断る対象のコイントス挑戦状が見つかりません。");
            return false;
        }
        PendingInvite inv = found.get();
        if (outgoingInvites.remove(inv.challengerId(), inv)) {
            LoungeTexts.sendInfo(target, inv.challengerName() + " からのコイントス挑戦を断りました。");
            notifyParticipant(inv.challengerId(), target.getName() + " にコイントス挑戦を断られました。", NamedTextColor.YELLOW);
            return true;
        }
        return false;
    }

    public boolean cancelOutgoingChallenge(Player challenger) {
        Objects.requireNonNull(challenger, "challenger");
        PendingInvite removed = outgoingInvites.remove(challenger.getUniqueId());
        if (removed == null) {
            LoungeTexts.sendWarn(challenger, "送信中のコイントス挑戦状はありません。");
            return false;
        }
        LoungeTexts.sendInfo(challenger, removed.targetName() + " へのコイントス挑戦を取り消しました。");
        notifyParticipant(removed.targetId(), challenger.getName() + " がコイントス挑戦を取り消しました。", NamedTextColor.GRAY);
        return true;
    }

    /**
     * Cancels any pending invite involving the player (outgoing or incoming) without touching
     * active duels. Intended for {@code /lounge leave} wiring.
     */
    public boolean cancelPendingChallenge(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        boolean removedAny = false;
        PendingInvite outgoing = outgoingInvites.remove(playerId);
        if (outgoing != null) {
            removedAny = true;
            notifyParticipant(outgoing.targetId(),
                    outgoing.challengerName() + " からのコイントス挑戦が取り消されました。", NamedTextColor.GRAY);
        }
        for (PendingInvite incoming : List.copyOf(outgoingInvites.values())) {
            if (incoming.targetId().equals(playerId)
                    && outgoingInvites.remove(incoming.challengerId(), incoming)) {
                removedAny = true;
                notifyParticipant(incoming.challengerId(),
                        incoming.targetName() + " がコイントス挑戦を取り消しました。", NamedTextColor.GRAY);
            }
        }
        return removedAny;
    }

    public boolean startSoloToss(Player player, CoinSide pickedSide) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(pickedSide, "pickedSide");
        if (shuttingDown) {
            return false;
        }
        if (config.isDisallowedWorld(player.getWorld().getName())) {
            LoungeTexts.sendWarn(player, "このワールドではコイントスを使用できません。");
            return false;
        }
        if (isBusyAnywhere(player.getUniqueId())) {
            LoungeTexts.sendWarn(player, "現在ほかのゲームまたはトス実行中です。");
            return false;
        }
        Location loc = player.getEyeLocation();
        org.bukkit.util.Vector flatDir = loc.getDirection().setY(0);
        if (flatDir.lengthSquared() < 1e-6) {
            double yawRad = Math.toRadians(player.getLocation().getYaw());
            flatDir = new org.bukkit.util.Vector(-Math.sin(yawRad), 0.0, Math.cos(yawRad));
        } else {
            flatDir.normalize();
        }
        Location anchor = loc.clone().add(flatDir.multiply(2.0));
        anchor.setY(player.getLocation().getY() + 1.15);
        CoinSide landed = randomOverride != null
                ? (randomOverride.getAsBoolean() ? CoinSide.HEADS : CoinSide.TAILS)
                : CoinTossMatchEngine.flipSingle();
        CoinTossVisuals visuals = new CoinTossVisuals(anchor, player.getLocation().getYaw());
        ActiveSoloToss solo = new ActiveSoloToss(player.getUniqueId(), player.getName(), pickedSide, landed, visuals);
        activeSolosByPlayer.put(player.getUniqueId(), solo);

        Component label = Component.text("🪙 ソロコイントス\n", NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.text(player.getName() + " の予想: " + pickedSide.labelJa(), NamedTextColor.WHITE));
        visuals.spawn(label);
        visuals.renderFlightTick(0, landed);
        LoungeTexts.sendInfo(player, "コインを弾き上げた！ (予想: " + pickedSide.labelJa() + ")");
        return true;
    }

    // ---- Tick Loop ----

    public void tick() {
        long now = System.currentTimeMillis();
        // 1. Expire stale invites
        Iterator<Map.Entry<UUID, PendingInvite>> invIt = outgoingInvites.entrySet().iterator();
        while (invIt.hasNext()) {
            PendingInvite inv = invIt.next().getValue();
            if (inv.expiresAtMs() <= now) {
                invIt.remove();
                notifyParticipant(inv.challengerId(), inv.targetName() + " へのコイントス挑戦状が期限切れになりました。", NamedTextColor.GRAY);
            }
        }

        // 2. Advance active duels
        List<UUID> finishedMatches = new ArrayList<>();
        for (ActiveDuel duel : activeDuelsByMatchId.values()) {
            if (!duel.inReveal) {
                duel.phaseTick++;
                duel.visuals.renderFlightTick(duel.phaseTick, duel.currentRound.landedSide());
                if (duel.phaseTick >= CoinTossVisuals.FLIGHT_TICKS) {
                    duel.inReveal = true;
                    duel.phaseTick = 0;
                    onRoundLanded(duel);
                }
            } else {
                duel.phaseTick++;
                duel.visuals.renderRevealTick(duel.phaseTick, duel.currentRound.landedSide());
                int revealLimit = duel.currentRound.matchFinished() ? FINAL_REVEAL_TICKS : ROUND_REVEAL_TICKS;
                if (duel.phaseTick >= revealLimit) {
                    if (duel.currentRound.matchFinished()) {
                        duel.visuals.despawn();
                        finishedMatches.add(duel.engine.matchId());
                    } else {
                        beginNextRound(duel);
                    }
                }
            }
        }
        for (UUID matchId : finishedMatches) {
            ActiveDuel removed = activeDuelsByMatchId.remove(matchId);
            if (removed != null) {
                playerToMatchId.remove(removed.engine.challenger(), matchId);
                playerToMatchId.remove(removed.engine.opponent(), matchId);
                registryRelease(removed.engine.challenger());
                registryRelease(removed.engine.opponent());
            }
        }

        // 3. Advance solo tosses
        List<UUID> finishedSolos = new ArrayList<>();
        for (ActiveSoloToss solo : activeSolosByPlayer.values()) {
            if (!solo.inReveal) {
                solo.phaseTick++;
                solo.visuals.renderFlightTick(solo.phaseTick, solo.landedSide);
                if (solo.phaseTick >= CoinTossVisuals.FLIGHT_TICKS) {
                    solo.inReveal = true;
                    solo.phaseTick = 0;
                    boolean hit = solo.landedSide == solo.pickedSide;
                    solo.visuals.playLandEffects(solo.landedSide, hit);
                    Component resLabel = Component.text("🪙 結果: " + solo.landedSide.labelJa() + "\n", NamedTextColor.GOLD, TextDecoration.BOLD)
                            .append(Component.text(hit ? "★ 的中！" : "ハズレ…", hit ? NamedTextColor.GREEN : NamedTextColor.GRAY));
                    solo.visuals.updateLabel(resLabel);
                    notifyParticipant(
                            solo.playerId,
                            "コイントス結果: " + solo.landedSide.labelJa() + (hit ? " — ★ 的中！" : " — ハズレ…"),
                            hit ? NamedTextColor.GREEN : NamedTextColor.YELLOW);
                    try {
                        AdventureGuideSignals.markStep(solo.playerId, AdventureGuideSteps.CH6_LOUNGE);
                    } catch (Throwable ignored) {
                        // guide is optional; never affect the primary action
                    }
                }
            } else {
                solo.phaseTick++;
                solo.visuals.renderRevealTick(solo.phaseTick, solo.landedSide);
                if (solo.phaseTick >= FINAL_REVEAL_TICKS) {
                    solo.visuals.despawn();
                    finishedSolos.add(solo.playerId);
                }
            }
        }
        for (UUID pid : finishedSolos) {
            activeSolosByPlayer.remove(pid);
        }
    }

    private void beginNextRound(ActiveDuel duel) {
        duel.currentRound = duel.engine.flipNextRound();
        duel.inReveal = false;
        duel.phaseTick = 0;

        Component header = buildMatchHeader(duel, false);
        duel.visuals.spawn(header);
        duel.visuals.renderFlightTick(0, duel.currentRound.landedSide());
    }

    /** Records both players' coin-toss stats on the single DB lane; skips when the plugin is disabled. */
    static CompletableFuture<Void> recordMatchStatsAsync(
            LoungeDatabase db, JavaPlugin plugin, UUID winnerId, String winnerName,
            UUID loserId, String loserName, long stakeMinor, long nowMs) {
        return db.runAsync(() -> {
            if (plugin != null && !plugin.isEnabled()) {
                return;
            }
            db.recordCoinTossResult(winnerId, winnerName, true, stakeMinor, nowMs);
            db.recordCoinTossResult(loserId, loserName, false, -stakeMinor, nowMs);
        });
    }

    private void onRoundLanded(ActiveDuel duel) {
        CoinTossMatchEngine.RoundOutcome out = duel.currentRound;
        duel.visuals.playLandEffects(out.landedSide(), out.matchFinished());
        duel.visuals.updateLabel(buildMatchHeader(duel, true));

        String roundWinnerName = out.roundWinner().equals(duel.engine.challenger())
                ? duel.challengerName
                : duel.opponentName;

        if (!out.matchFinished()) {
            String msg = "【第" + out.roundNumber() + "投】" + out.landedSide().labelJa()
                    + "！ " + roundWinnerName + " が1勝 ("
                    + duel.challengerName + " " + out.challengerWins() + " - " + out.opponentWins() + " " + duel.opponentName + ")";
            notifyParticipant(duel.engine.challenger(), msg, NamedTextColor.AQUA);
            notifyParticipant(duel.engine.opponent(), msg, NamedTextColor.AQUA);
            return;
        }

        // Match finished -> settle immediately
        if (duel.settled) {
            return;
        }
        duel.settled = true;
        registryMarkSettlement(duel.engine.challenger());
        registryMarkSettlement(duel.engine.opponent());
        UUID winnerId = duel.engine.winner();
        UUID loserId = duel.engine.loser();
        String winnerName = winnerId.equals(duel.engine.challenger()) ? duel.challengerName : duel.opponentName;
        String loserName = loserId.equals(duel.engine.challenger()) ? duel.challengerName : duel.opponentName;
        long stakeMinor = duel.engine.stakeMinor();
        long nowMs = System.currentTimeMillis();

        escrow.settleWinner(duel.engine.matchId(), winnerId, loserId, nowMs)
                .whenComplete((res, err) -> {
                    if (err != null) {
                        plugin.getLogger().log(Level.WARNING, "CoinToss settleWinner failed", err);
                    }
                });

        // Persist stats asynchronously on the DB lane (never synchronous fsync on main thread).
        recordMatchStatsAsync(db, plugin, winnerId, winnerName, loserId, loserName, stakeMinor, nowMs)
                .whenComplete((ignored, err) -> {
                    if (err != null && plugin != null && plugin.isEnabled()) {
                        plugin.getLogger().log(Level.WARNING, "Failed to record CoinToss stats", err);
                    }
                });

        String payoutSuffix = stakeMinor > 0L
                ? " (+" + LoungeTexts.formatCoins(stakeMinor) + " 獲得！)"
                : " (無料対戦)";
        String winMsg = "★ 決着！出目: " + out.landedSide().labelJa() + " → 勝者: " + winnerName + payoutSuffix;
        notifyParticipant(winnerId, winMsg, NamedTextColor.GREEN);
        notifyParticipant(loserId, "決着！出目: " + out.landedSide().labelJa() + " → " + winnerName + " の勝利"
                + (stakeMinor > 0L ? " (-" + LoungeTexts.formatCoins(stakeMinor) + ")" : ""), NamedTextColor.YELLOW);
        try {
            AdventureGuideSignals.markStep(winnerId, AdventureGuideSteps.CH6_LOUNGE);
        } catch (Throwable ignored) {
            // guide is optional; never affect the primary action
        }
        try {
            AdventureGuideSignals.markStep(loserId, AdventureGuideSteps.CH6_LOUNGE);
        } catch (Throwable ignored) {
            // guide is optional; never affect the primary action
        }
    }

    private Component buildMatchHeader(ActiveDuel duel, boolean showLanded) {
        CoinTossMatchEngine e = duel.engine;
        String roundTag = e.format() == CoinTossFormat.BO3
                ? " [第" + duel.currentRound.roundNumber() + "投 | "
                        + duel.challengerName + " " + duel.currentRound.challengerWins()
                        + " - " + duel.currentRound.opponentWins() + " " + duel.opponentName + "]"
                : "";
        Component top = Component.text("🪙 コイントス対戦" + roundTag + "\n", NamedTextColor.GOLD, TextDecoration.BOLD);
        Component versus = Component.text(
                duel.challengerName + "(" + e.challengerSide().shortJa() + ") vs "
                        + duel.opponentName + "(" + e.opponentSide().shortJa() + ")",
                NamedTextColor.WHITE);
        if (!showLanded) {
            return top.append(versus).append(Component.text("\n回転中...", NamedTextColor.YELLOW));
        }
        CoinTossMatchEngine.RoundOutcome out = duel.currentRound;
        String winnerName = out.roundWinner().equals(e.challenger()) ? duel.challengerName : duel.opponentName;
        if (out.matchFinished()) {
            String prize = e.stakeMinor() > 0L ? " +" + LoungeTexts.formatCoins(e.stakeMinor()) : "";
            return top.append(versus)
                    .append(Component.text("\n★ " + out.landedSide().labelJa() + " → 勝者: " + winnerName + prize,
                            NamedTextColor.GREEN, TextDecoration.BOLD));
        }
        return top.append(versus)
                .append(Component.text("\n出目: " + out.landedSide().labelJa() + " (" + winnerName + " 1勝)",
                        NamedTextColor.AQUA));
    }

    // ---- Lifecycle & Validation ----

    public void handlePlayerQuit(UUID playerId) {
        if (playerId == null) {
            return;
        }
        outgoingInvites.remove(playerId);
        outgoingInvites.values().removeIf(inv -> inv.targetId().equals(playerId));
        ActiveSoloToss solo = activeSolosByPlayer.remove(playerId);
        if (solo != null) {
            solo.visuals.despawn();
        }
        // Note: active duels intentionally finish server-side and settle fairly even if a player disconnects mid-flip.
    }

    public void shutdown() {
        shuttingDown = true;
        outgoingInvites.clear();
        for (ActiveSoloToss solo : activeSolosByPlayer.values()) {
            solo.visuals.despawn();
        }
        activeSolosByPlayer.clear();

        // Never blanket-refund on shutdown: durable escrow recovery/settlement is owned by
        // WagerEscrowCoordinator. Only despawn visuals, drop in-memory state, and release
        // participation reservations that are not already in settlement.
        for (ActiveDuel duel : List.copyOf(activeDuelsByMatchId.values())) {
            if (duel.visuals != null) {
                duel.visuals.despawn();
            }
            if (!duel.settled) {
                registryReleaseNonSettlement(duel.engine.challenger());
                registryReleaseNonSettlement(duel.engine.opponent());
            }
        }
        for (UUID pid : List.copyOf(lockingPlayers)) {
            registryReleaseNonSettlement(pid);
        }
        activeDuelsByMatchId.clear();
        playerToMatchId.clear();
        lockingPlayers.clear();
    }

    private boolean validateChallengePreconditions(Player challenger, Player target, long stakeCoins) {
        if (target == null || !target.isOnline()) {
            LoungeTexts.sendWarn(challenger, "対戦相手が見つかりません。");
            return false;
        }
        if (challenger.getUniqueId().equals(target.getUniqueId())) {
            LoungeTexts.sendWarn(challenger, "自分自身には対戦を仕掛けられません (1人試し投げは /cointoss solo)。");
            return false;
        }
        if (stakeCoins < 0L || stakeCoins > maxAllowedStakeCoins()) {
            LoungeTexts.sendWarn(challenger, "賭け金は 0〜" + maxAllowedStakeCoins() + " コインの範囲で指定してください。");
            return false;
        }
        World cw = challenger.getWorld();
        World tw = target.getWorld();
        if (cw == null || tw == null || !cw.equals(tw)) {
            LoungeTexts.sendWarn(challenger, target.getName() + " は別のワールドにいます。");
            return false;
        }
        if (config.isDisallowedWorld(cw.getName())) {
            LoungeTexts.sendWarn(challenger, "このワールドではコイントス対戦を行えません。");
            return false;
        }
        if (challenger.getLocation().distanceSquared(target.getLocation())
                > CHALLENGE_MAX_DISTANCE * CHALLENGE_MAX_DISTANCE) {
            LoungeTexts.sendWarn(challenger, target.getName() + " に近づいてから仕掛けてください (16m以内)。");
            return false;
        }
        if (isBusyAnywhere(challenger.getUniqueId())) {
            LoungeTexts.sendWarn(challenger, "現在ほかのラウンジゲームまたは決済処理中です。");
            return false;
        }
        if (isBusyAnywhere(target.getUniqueId())) {
            LoungeTexts.sendWarn(challenger, target.getName() + " は現在ほかのゲーム中です。");
            return false;
        }
        return true;
    }

    private Optional<PendingInvite> resolveIncomingInvite(UUID targetId, String challengerNameOpt) {
        List<PendingInvite> incoming = getIncomingInvites(targetId);
        if (incoming.isEmpty()) {
            return Optional.empty();
        }
        if (challengerNameOpt != null && !challengerNameOpt.isBlank()) {
            String wanted = challengerNameOpt.trim().toLowerCase(Locale.ROOT);
            return incoming.stream()
                    .filter(inv -> inv.challengerName().toLowerCase(Locale.ROOT).equals(wanted))
                    .findFirst();
        }
        // Most recently created (latest expiresAtMs)
        PendingInvite latest = incoming.get(0);
        for (PendingInvite inv : incoming) {
            if (inv.expiresAtMs() > latest.expiresAtMs()) {
                latest = inv;
            }
        }
        return Optional.of(latest);
    }

    private static Location computeMidpointAnchor(Player a, Player b) {
        Location la = a.getLocation();
        Location lb = b.getLocation();
        double mx = (la.getX() + lb.getX()) * 0.5;
        double my = Math.max(la.getY(), lb.getY()) + 1.15;
        double mz = (la.getZ() + lb.getZ()) * 0.5;
        return new Location(la.getWorld(), mx, my, mz);
    }

    private static float computeFacingYaw(Player a, Player b) {
        double dx = b.getLocation().getX() - a.getLocation().getX();
        double dz = b.getLocation().getZ() - a.getLocation().getZ();
        if (dx * dx + dz * dz < 1e-6) {
            return a.getLocation().getYaw();
        }
        return (float) Math.toDegrees(Math.atan2(-dx, dz));
    }

    private void notifyParticipant(UUID playerId, String text, NamedTextColor color) {
        if (Bukkit.getServer() == null) {
            return;
        }
        Player p = Bukkit.getPlayer(playerId);
        if (p != null && p.isOnline()) {
            LoungeTexts.send(p, text, color);
        }
    }

    private void runOnMain(Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, task);
        } else {
            task.run();
        }
    }

    private static ItemStack namedItem(Material mat, String name, NamedTextColor color, List<Component> lore) {
        ItemStack stack = new ItemStack(mat);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(LoungeTexts.itemNameBold(name, color));
            if (lore != null && !lore.isEmpty()) {
                meta.lore(lore);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }
}
