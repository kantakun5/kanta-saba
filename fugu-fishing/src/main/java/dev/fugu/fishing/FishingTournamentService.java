package dev.fugu.fishing;

import java.io.IOException;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FireworkEffect;
import org.bukkit.NamespacedKey;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Hourly / voted 10-minute fishing tournament with 3 rotating modes, BossBar Top-3,
 * fireworks celebration, SQLite history persistence, and CurrencyService prize payouts.
 */
public final class FishingTournamentService implements Listener {
    public static final NamespacedKey KEY_TOURNEY_FIREWORK =
            new NamespacedKey(FishItems.NAMESPACE, "tourney_firework");
    public enum Mode {
        BIGGEST_SIZE("最大サイズ部門"),
        RARITY_POINTS("レアポイント部門"),
        TARGET_SPECIES("指定魚種ハント");

        private final String jaLabel;

        Mode(String jaLabel) {
            this.jaLabel = jaLabel;
        }

        public String jaLabel() {
            return jaLabel;
        }

        public Mode next() {
            Mode[] vals = values();
            return vals[(ordinal() + 1) % vals.length];
        }

        public static Optional<Mode> parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return Optional.empty();
            }
            String norm = raw.trim().toUpperCase(Locale.ROOT);
            return switch (norm) {
                case "BIGGEST_SIZE", "LARGEST", "SIZE", "BIGGEST" -> Optional.of(BIGGEST_SIZE);
                case "RARITY_POINTS", "POINTS", "RARITY" -> Optional.of(RARITY_POINTS);
                case "TARGET_SPECIES", "TARGET", "SPECIES" -> Optional.of(TARGET_SPECIES);
                default -> Optional.empty();
            };
        }
    }

    public record LeaderboardEntry(
            int rank, UUID playerId, String playerName, double score, int catches, String scoreText) {}

    public record TourneyStatus(
            boolean active,
            String modeId,
            String modeLabel,
            String targetFishId,
            String targetFishName,
            int remainingSec,
            int nextAutoSec,
            int voteCount,
            int voteNeeded,
            List<LeaderboardEntry> topEntries,
            double myScore,
            int myRank) {}

    public record VoteOutcome(boolean accepted, boolean startedNow, String message, int votes, int needed) {}

    public record ActiveTourneySnapshot(
            String modeId,
            String modeLabel,
            String targetFishId,
            String targetFishName,
            long startedAtMs,
            long endsAtMs,
            int participantCount,
            String topName,
            String topScoreText) {}

    static final class ParticipantScore {
        final UUID playerId;
        String playerName;
        double score;
        int catches;
        long bestUpdatedMs;

        ParticipantScore(UUID playerId, String playerName) {
            this.playerId = playerId;
            this.playerName = playerName;
        }
    }

    static final class PureSession {
        final Mode mode;
        final String targetFishId;
        final String targetFishName;
        final long startedAtMs;
        final long endsAtMs;
        final Map<UUID, ParticipantScore> scores = new HashMap<>();

        PureSession(Mode mode, String targetFishId, String targetFishName, long startedAtMs, int durationSec) {
            this.mode = Objects.requireNonNull(mode, "mode");
            this.targetFishId = targetFishId == null ? "" : targetFishId;
            this.targetFishName = targetFishName == null ? "" : targetFishName;
            this.startedAtMs = startedAtMs;
            this.endsAtMs = startedAtMs + Math.max(10, durationSec) * 1000L;
        }

        boolean recordCatch(UUID playerId, String playerName, StoredFish fish, FishSpecies species, long nowMs) {
            if (playerId == null || fish == null || species == null) {
                return false;
            }
            double delta;
            boolean replaceMax = false;
            switch (mode) {
                case BIGGEST_SIZE -> {
                    delta = fish.sizeCm();
                    replaceMax = true;
                }
                case RARITY_POINTS -> delta = species.rarity().points();
                case TARGET_SPECIES -> {
                    if (!species.id().equals(targetFishId)) {
                        return false;
                    }
                    delta = 1.0;
                }
                default -> delta = 0.0;
            }
            ParticipantScore entry = scores.computeIfAbsent(playerId, id -> new ParticipantScore(id, playerName));
            if (playerName != null && !playerName.isBlank()) {
                entry.playerName = playerName;
            }
            entry.catches++;
            if (replaceMax) {
                if (delta > entry.score) {
                    entry.score = delta;
                    entry.bestUpdatedMs = nowMs;
                }
            } else {
                entry.score += delta;
                entry.bestUpdatedMs = nowMs;
            }
            return true;
        }

        List<LeaderboardEntry> leaderboard() {
            List<ParticipantScore> sorted = new ArrayList<>(scores.values());
            sorted.removeIf(s -> s.catches <= 0 || s.score <= 0.0);
            sorted.sort(
                    Comparator.comparingDouble((ParticipantScore s) -> s.score)
                            .reversed()
                            .thenComparingLong(s -> s.bestUpdatedMs));
            List<LeaderboardEntry> out = new ArrayList<>(sorted.size());
            for (int i = 0; i < sorted.size(); i++) {
                ParticipantScore s = sorted.get(i);
                out.add(
                        new LeaderboardEntry(
                                i + 1,
                                s.playerId,
                                s.playerName,
                                s.score,
                                s.catches,
                                formatScore(mode, s.score)));
            }
            return out;
        }
    }

    private final JavaPlugin plugin;
    private final FishingConfig config;
    private final FishingDatabase database;
    private final FishingEconomy economy;
    private final Set<UUID> activeVotes = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> voteCooldownUntilMs = new ConcurrentHashMap<>();

    private volatile PureSession activeSession;
    private Mode nextMode = Mode.BIGGEST_SIZE;
    private String lastAutoHourKey = "";
    private BossBar bossBar;
    private BukkitTask tickTask;

    public FishingTournamentService(
            JavaPlugin plugin,
            FishingConfig config,
            FishingDatabase database,
            FishingEconomy economy) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.database = Objects.requireNonNull(database, "database");
        this.economy = Objects.requireNonNull(economy, "economy");
    }

    public void start() {
        if (tickTask == null && plugin.isEnabled()) {
            tickTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
        }
    }

    public void stop() {
        if (tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
        if (bossBar != null) {
            bossBar.removeAll();
            bossBar = null;
        }
        activeSession = null;
        activeVotes.clear();
    }

    public boolean isActive() {
        return activeSession != null;
    }

    public synchronized void startTournament(Mode requestedMode, Integer durationSecOverride, String reasonLabel) {
        if (activeSession != null) {
            endTournament(true);
        }
        Mode mode = requestedMode != null ? requestedMode : nextMode;
        nextMode = mode.next();
        int durationSec =
                durationSecOverride != null && durationSecOverride > 0
                        ? Math.max(10, Math.min(3600, durationSecOverride))
                        : config.tourneyDurationSec();
        String targetId = "";
        String targetName = "";
        if (mode == Mode.TARGET_SPECIES) {
            FishSpecies target = pickTargetSpecies();
            targetId = target.id();
            targetName = target.jaName();
        }
        long now = System.currentTimeMillis();
        activeSession = new PureSession(mode, targetId, targetName, now, durationSec);
        activeVotes.clear();
        setupBossBar();
        updateBossBar(now);

        String targetSuffix = mode == Mode.TARGET_SPECIES ? " §7[対象: §e" + targetName + "§7]" : "";
        Bukkit.broadcast(
                Component.text(
                        "§b§l[釣り大会] §f" + reasonLabel + "！ §e" + mode.jaLabel() + targetSuffix
                                + " §7(残り " + formatMmSs(durationSec) + ")"));
    }

    public synchronized void endTournament(boolean silentIfNone) {
        PureSession session = activeSession;
        if (session == null) {
            if (!silentIfNone) {
                plugin.getLogger().info("No active tournament to end.");
            }
            return;
        }
        activeSession = null;
        if (bossBar != null) {
            bossBar.removeAll();
            bossBar = null;
        }
        long endedAt = System.currentTimeMillis();
        List<LeaderboardEntry> board = session.leaderboard();
        LeaderboardEntry winner = board.isEmpty() ? null : board.get(0);

        try {
            database.insertTourneyHistory(
                    session.startedAtMs,
                    endedAt,
                    session.mode.name(),
                    session.targetFishId.isEmpty() ? null : session.targetFishId,
                    winner == null ? null : winner.playerId(),
                    winner == null ? null : winner.playerName(),
                    winner == null ? 0.0 : winner.score(),
                    board.size());
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to record tourney_history", ex);
        }

        if (board.isEmpty()) {
            Bukkit.broadcast(Component.text("§b§l[釣り大会] §7終了しました（今回は釣獲参加者なし）"));
            return;
        }

        StringBuilder summary = new StringBuilder("§b§l[釣り大会結果] §f").append(session.mode.jaLabel());
        for (int i = 0; i < Math.min(3, board.size()); i++) {
            LeaderboardEntry e = board.get(i);
            summary.append(" §7| §e").append(e.rank()).append("位 §f").append(e.playerName()).append("(").append(e.scoreText()).append(")");
        }
        Bukkit.broadcast(Component.text(summary.toString()));

        UUID opBase = UUID.randomUUID();
        for (int i = 0; i < board.size(); i++) {
            LeaderboardEntry e = board.get(i);
            long prizeCoins = prizeForRank(config, e.rank());
            if (prizeCoins > 0L) {
                long prizeMinor = config.coinsToMinor(prizeCoins);
                final int rank = e.rank();
                economy.creditSource(opBase, "tourney-" + rank + "-" + e.playerId(), e.playerId(), prizeMinor, "fishing-tourney")
                        .thenAccept(res -> {
                            if (!res.ok()) {
                                plugin.getLogger().warning(
                                        "Tournament prize payout failed: rank=" + rank
                                                + ", player=" + e.playerName() + " (" + e.playerId() + ")"
                                                + ", coins=" + prizeCoins
                                                + ", error=" + res.errorCode());
                            }
                            if (!plugin.isEnabled()) {
                                return;
                            }
                            Bukkit.getScheduler().runTask(plugin, () -> {
                                if (!plugin.isEnabled()) {
                                    return;
                                }
                                Player p = Bukkit.getPlayer(e.playerId());
                                if (p != null && p.isOnline()) {
                                    if (res.ok()) {
                                        p.sendMessage(Component.text(
                                                "§6[釣り大会賞金] §f" + rank + "位入賞おめでとう！ §a+" + FishingRodHelper.formatCoins(prizeCoins) + " コイン"));
                                    } else {
                                        p.sendMessage(Component.text("§c[釣り大会] 賞金付与に一時失敗しました: " + res.errorCode()));
                                    }
                                }
                            });
                        });
            }
            if (e.rank() <= 3) {
                Player p = Bukkit.getPlayer(e.playerId());
                if (p != null && p.isOnline()) {
                    spawnCelebrationFirework(p);
                }
            }
        }
    }

    public synchronized boolean recordCatch(Player player, StoredFish fish, FishSpecies species) {
        PureSession session = activeSession;
        if (session == null || player == null || fish == null || species == null) {
            return false;
        }
        boolean scored = session.recordCatch(player.getUniqueId(), player.getName(), fish, species, System.currentTimeMillis());
        if (scored) {
            updateBossBar(System.currentTimeMillis());
        }
        return scored;
    }

    public synchronized VoteOutcome voteToStart(Player player) {
        Objects.requireNonNull(player, "player");
        // B-257: checked before any vote/cooldown state changes; unknown fails closed.
        FishingBoundaryGuard.Verdict verdict = FishingBoundaryGuard.evaluate(player);
        if (!FishingBoundaryGuard.isAllowed(verdict)) {
            return new VoteOutcome(
                    false, false, FishingBoundaryGuard.messageFor(verdict), activeVotes.size(), voteNeeded(onlineCount()));
        }
        if (activeSession != null) {
            return new VoteOutcome(false, false, "現在すでに大会が開催中です", 0, 0);
        }
        UUID playerId = player.getUniqueId();
        long now = System.currentTimeMillis();
        long cdUntil = voteCooldownUntilMs.getOrDefault(playerId, 0L);
        if (now < cdUntil) {
            long remSec = (cdUntil - now + 999L) / 1000L;
            return new VoteOutcome(false, false, "投票クールダウン中（あと " + remSec + "秒）", activeVotes.size(), voteNeeded(onlineCount()));
        }
        if (!activeVotes.add(playerId)) {
            int needed = voteNeeded(onlineCount());
            return new VoteOutcome(false, false, "すでに今回の開始投票済みです (" + activeVotes.size() + "/" + needed + ")", activeVotes.size(), needed);
        }
        voteCooldownUntilMs.put(playerId, now + config.tourneyVoteCooldownSec() * 1000L);
        int needed = voteNeeded(onlineCount());
        int votes = activeVotes.size();
        if (votes >= needed) {
            startTournament(null, null, "投票により開始");
            return new VoteOutcome(true, true, "投票成立！釣り大会を開始しました", votes, needed);
        }
        Bukkit.broadcast(Component.text("§b[釣り大会] §f" + player.getName() + " が開催に投票しました (" + votes + "/" + needed + ")"));
        return new VoteOutcome(true, false, "釣り大会に投票しました (" + votes + "/" + needed + ")", votes, needed);
    }

    public synchronized TourneyStatus currentStatus() {
        return statusFor(null);
    }

    public synchronized Optional<ActiveTourneySnapshot> activeTourneySnapshot() {
        PureSession session = activeSession;
        if (session == null) {
            return Optional.empty();
        }
        List<LeaderboardEntry> board = session.leaderboard();
        LeaderboardEntry top = board.isEmpty() ? null : board.get(0);
        return Optional.of(
                new ActiveTourneySnapshot(
                        session.mode.name(),
                        session.mode.jaLabel(),
                        session.targetFishId,
                        session.targetFishName,
                        Math.max(0L, session.startedAtMs),
                        Math.max(0L, session.endsAtMs),
                        board.size(),
                        top == null || top.playerName() == null ? "" : top.playerName(),
                        top == null || top.scoreText() == null ? "" : top.scoreText()));
    }

    void setActiveSessionForTest(PureSession session) {
        this.activeSession = session;
    }

    public synchronized TourneyStatus statusFor(UUID playerId) {
        long now = System.currentTimeMillis();
        PureSession session = activeSession;
        int online = onlineCount();
        int needed = voteNeeded(online);
        int nextAutoSec = secondsUntilNextHour(Instant.ofEpochMilli(now));
        if (session == null) {
            return new TourneyStatus(
                    false,
                    "",
                    "開催待機中",
                    "",
                    "",
                    0,
                    nextAutoSec,
                    activeVotes.size(),
                    needed,
                    List.of(),
                    0.0,
                    0);
        }
        List<LeaderboardEntry> board = session.leaderboard();
        double myScore = 0.0;
        int myRank = 0;
        if (playerId != null) {
            for (LeaderboardEntry e : board) {
                if (playerId.equals(e.playerId())) {
                    myScore = e.score();
                    myRank = e.rank();
                    break;
                }
            }
        }
        int remSec = (int) Math.max(0L, (session.endsAtMs - now + 999L) / 1000L);
        return new TourneyStatus(
                true,
                session.mode.name(),
                session.mode.jaLabel(),
                session.targetFishId,
                session.targetFishName,
                remSec,
                nextAutoSec,
                activeVotes.size(),
                needed,
                board,
                myScore,
                myRank);
    }

    private void tick() {
        long now = System.currentTimeMillis();
        PureSession session = activeSession;
        if (session != null) {
            if (now >= session.endsAtMs) {
                endTournament(true);
            } else {
                updateBossBar(now);
            }
            return;
        }
        // Hourly auto-start at :00 JST
        ZonedDateTime zdt = Instant.ofEpochMilli(now).atZone(FishingDatabase.JST);
        if (zdt.getMinute() == 0 && zdt.getSecond() < 15) {
            String hourKey = zdt.toLocalDate() + "-" + zdt.getHour();
            if (!hourKey.equals(lastAutoHourKey)) {
                lastAutoHourKey = hourKey;
                if (onlineCount() >= config.tourneyMinPlayers()) {
                    startTournament(null, null, "定時開催");
                }
            }
        }
    }

    private void setupBossBar() {
        if (bossBar != null) {
            bossBar.removeAll();
        }
        bossBar = Bukkit.createBossBar("§e§l釣り大会", BarColor.BLUE, BarStyle.SEGMENTED_10);
        for (Player p : Bukkit.getOnlinePlayers()) {
            bossBar.addPlayer(p);
        }
    }

    private void updateBossBar(long now) {
        PureSession session = activeSession;
        BossBar bar = this.bossBar;
        if (session == null || bar == null) {
            return;
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!bar.getPlayers().contains(p)) {
                bar.addPlayer(p);
            }
        }
        long totalMs = Math.max(1L, session.endsAtMs - session.startedAtMs);
        long remMs = Math.max(0L, session.endsAtMs - now);
        bar.setProgress(Math.max(0.0, Math.min(1.0, (double) remMs / totalMs)));

        List<LeaderboardEntry> board = session.leaderboard();
        int remSec = (int) ((remMs + 999L) / 1000L);
        bar.setTitle(formatBossBarTitle(session.mode, session.targetFishName, remSec, board));
    }

    private int onlineCount() {
        return Bukkit.getServer() == null ? 0 : Bukkit.getOnlinePlayers().size();
    }

    static int voteNeeded(int onlinePlayers) {
        if (onlinePlayers <= 1) {
            return 1;
        }
        return 2;
    }

    static long prizeForRank(FishingConfig config, int rank) {
        return switch (rank) {
            case 1 -> config.tourneyPrizeFirstCoins();
            case 2 -> config.tourneyPrizeSecondCoins();
            case 3 -> config.tourneyPrizeThirdCoins();
            default -> rank > 3 ? config.tourneyPrizeParticipationCoins() : 0L;
        };
    }

    static String formatScore(Mode mode, double score) {
        return switch (mode) {
            case BIGGEST_SIZE -> String.format(Locale.US, "%.1f cm", score);
            case RARITY_POINTS -> Math.round(score) + " pt";
            case TARGET_SPECIES -> Math.round(score) + " 匹";
        };
    }

    static String formatBossBarTitle(
            Mode mode, String targetFishName, int remainingSec, List<LeaderboardEntry> board) {
        StringBuilder title = new StringBuilder();
        title.append("§e§l釣り大会 §f").append(mode.jaLabel());
        if (mode == Mode.TARGET_SPECIES && targetFishName != null && !targetFishName.isEmpty()) {
            title.append("(").append(targetFishName).append(")");
        }
        title.append(" §7[").append(formatMmSs(remainingSec)).append("]");
        if (board != null && !board.isEmpty()) {
            title.append(" §eTop:");
            for (int i = 0; i < Math.min(3, board.size()); i++) {
                LeaderboardEntry e = board.get(i);
                title.append(" ").append(e.rank()).append(".").append(e.playerName()).append("(").append(e.scoreText()).append(")");
            }
        }
        return title.toString();
    }

    static String formatMmSs(int totalSec) {
        int s = Math.max(0, totalSec);
        return String.format(Locale.US, "%02d:%02d", s / 60, s % 60);
    }

    static int secondsUntilNextHour(Instant now) {
        ZonedDateTime zdt = now.atZone(FishingDatabase.JST);
        return 3600 - (zdt.getMinute() * 60 + zdt.getSecond());
    }

    private static FishSpecies pickTargetSpecies() {
        List<FishSpecies> pool = new ArrayList<>();
        pool.addAll(FishCatalog.byRarity(FishRarity.COMMON));
        pool.addAll(FishCatalog.byRarity(FishRarity.UNCOMMON));
        pool.removeIf(s -> s.matchesHabitat(FishHabitat.NETHER_LAVA) || s.matchesHabitat(FishHabitat.END_WATER));
        if (pool.isEmpty()) {
            pool.addAll(FishCatalog.all());
        }
        return pool.get(ThreadLocalRandom.current().nextInt(pool.size()));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFireworkDamage(EntityDamageByEntityEvent event) {
        if (isTourneyFirework(event.getDamager())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        activeVotes.remove(player.getUniqueId());
        BossBar bar = this.bossBar;
        if (bar != null) {
            bar.removePlayer(player);
        }
    }

    static boolean isTourneyFirework(Entity entity) {
        if (!(entity instanceof Firework)) {
            return false;
        }
        Byte tag = entity.getPersistentDataContainer().get(KEY_TOURNEY_FIREWORK, PersistentDataType.BYTE);
        return tag != null && tag == (byte) 1;
    }

    private static void spawnCelebrationFirework(Player player) {
        if (player.getWorld() == null) {
            return;
        }
        try {
            Firework fw = player.getWorld().spawn(player.getLocation().add(0.0, 1.5, 0.0), Firework.class);
            fw.getPersistentDataContainer().set(KEY_TOURNEY_FIREWORK, PersistentDataType.BYTE, (byte) 1);
            FireworkMeta meta = fw.getFireworkMeta();
            meta.addEffect(
                    FireworkEffect.builder()
                            .with(FireworkEffect.Type.STAR)
                            .withColor(Color.AQUA, Color.YELLOW)
                            .withFade(Color.WHITE)
                            .trail(true)
                            .build());
            meta.setPower(1);
            fw.setFireworkMeta(meta);
        } catch (RuntimeException ignored) {
        }
    }
}
