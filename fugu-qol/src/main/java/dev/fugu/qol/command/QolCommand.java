package dev.fugu.qol.command;

import dev.fugu.qol.ChunkActivationGuard;
import dev.fugu.qol.PlayerDatVerifier;
import dev.fugu.qol.QolConfig;
import dev.fugu.qol.QolDatabase;
import dev.fugu.qol.feature.creeper.CreeperMetrics;
import dev.fugu.qol.feature.dragon.DragonCorePort;
import dev.fugu.qol.feature.dragon.DragonRewardsService;
import dev.fugu.qol.feature.light.InspectStickBridgeFeature;
import dev.fugu.qol.store.PlayerPrefsStore;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * {@code /qol} command layer (B-243a Wave 2b): personal toggles via {@link PlayerPrefsStore}
 * strict CAS, inspect-stick issuance via {@link InspectStickBridgeFeature}, config reload via an
 * injected callback, and the read-only {@code diag identity/metrics} JSON endpoints (§4.1).
 *
 * <p>Every SQL-touching path goes through the {@link QolDatabase} writer thread asynchronously;
 * the main thread only renders messages and reads the prefs cache. All dependencies are nullable:
 * a missing store/service renders guidance instead of failing open.
 */
public final class QolCommand implements CommandExecutor, TabCompleter {

    private static final Logger LOGGER = Logger.getLogger(QolCommand.class.getName());

    /**
     * Bounded wait for non-player (console/RCON) {@code /qol dragon status} callers: the RCON
     * response packet is flushed when {@code onCommand} returns, so the JSON must be sent
     * synchronously before then instead of via the async {@code runOnMain} hop used for players.
     */
    private static final long DRAGON_STATUS_SYNC_TIMEOUT_SECONDS = 2L;

    /**
     * Features an individual player may switch on/off via {@code /qol toggle}. Server-wide or
     * economy/world-mutating features (anvil repair, concrete mixer, creeper recover, invisible
     * frames, axolotl cap, dragon damage, bed spawn, announcements, lightning boost, fuel chunk
     * loader, inspect stick bridge) stay admin-config-only and are rejected here.
     */
    public static final Set<QolConfig.Feature> PERSONAL_TOGGLE_FEATURES =
            Set.copyOf(
                    EnumSet.of(
                            QolConfig.Feature.Q01_DURABILITY_ALERT,
                            QolConfig.Feature.Q02_TOTEM_REPLACER,
                            QolConfig.Feature.Q04_AUTO_TOOL,
                            QolConfig.Feature.Q05_ATTACK_THROUGH,
                            QolConfig.Feature.Q07_DOUBLE_DOORS,
                            QolConfig.Feature.Q08_KNOCK_ON_DOOR,
                            QolConfig.Feature.Q09_ATTOLLO_ELEVATOR,
                            QolConfig.Feature.Q13_CATNIP,
                            QolConfig.Feature.Q15_SNOWBALL_FIGHT,
                            QolConfig.Feature.Q20_STOP_DROP_N_ROLL,
                            QolConfig.Feature.Q21_NO_ENDERMAN_GRIEF));

    public enum ToggleVerdict {
        OK,
        UNKNOWN_KEY,
        NOT_TOGGLEABLE
    }

    /** Identity snapshot backing {@code /qol diag identity} JSON (§4.1 schema). */
    public record IdentitySnapshot(
            String bootId,
            long bootGen,
            long pid,
            long processStartMs,
            String serverDirHash,
            String sqliteCodeSource,
            String dbHealth,
            boolean standaloneSafe,
            int currentTick,
            String spiMatrixJson) {}

    /** Metrics snapshot backing {@code /qol diag metrics} JSON (§4.1 keys, complete set). */
    public record MetricsSnapshot(
            long queueDepth,
            long txCount,
            double txP95Ms,
            double txMaxMs,
            double datSaveWriteP95Ms,
            double datSaveWriteMaxMs,
            double datSnapshotReadP95Ms,
            double datSnapshotReadMaxMs,
            int activeLoaderTickets,
            int activatingTicketedCount,
            int activatingPendingAsyncCount,
            int actualPluginTickets,
            int peakActiveLoaderTickets,
            int peakActualPluginTickets,
            long creeperNewChunkLoadCount,
            long creeperPopulateEventCount,
            long creeperNonMainThreadEventCount,
            long creeperSealedChunkCount,
            String dbHealth) {}

    private final PlayerPrefsStore prefsStore;
    private final Supplier<QolConfig> configSupplier;
    private final Supplier<QolDatabase> databaseSupplier;
    private final Supplier<PlayerDatVerifier> datVerifierSupplier;
    private final Supplier<ChunkActivationGuard> chunkGuardSupplier;
    private final Supplier<CreeperMetrics> creeperMetricsSupplier;
    private final InspectStickBridgeFeature inspectStickFeature;
    private final BooleanSupplier reloadAction;
    private final Supplier<String> serverDirHashSupplier;
    private final BooleanSupplier standaloneSafeSupplier;
    private final Supplier<String> spiMatrixJsonSupplier;
    private final Supplier<DragonRewardsService> dragonServiceSupplier;
    private final Supplier<String> mendingFragmentSupplier;
    private final Plugin plugin;

    public QolCommand(
            PlayerPrefsStore prefsStore,
            Supplier<QolConfig> configSupplier,
            Supplier<QolDatabase> databaseSupplier,
            Supplier<PlayerDatVerifier> datVerifierSupplier,
            Supplier<ChunkActivationGuard> chunkGuardSupplier,
            Supplier<CreeperMetrics> creeperMetricsSupplier,
            InspectStickBridgeFeature inspectStickFeature,
            BooleanSupplier reloadAction,
            Supplier<String> serverDirHashSupplier,
            BooleanSupplier standaloneSafeSupplier,
            Supplier<String> spiMatrixJsonSupplier,
            Plugin plugin) {
        this(prefsStore, configSupplier, databaseSupplier, datVerifierSupplier, chunkGuardSupplier,
                creeperMetricsSupplier, inspectStickFeature, reloadAction, serverDirHashSupplier,
                standaloneSafeSupplier, spiMatrixJsonSupplier, null, plugin);
    }

    /** Full wiring including {@code /qol ops resolve} → {@link DragonRewardsService#resolvePayout}. */
    public QolCommand(
            PlayerPrefsStore prefsStore,
            Supplier<QolConfig> configSupplier,
            Supplier<QolDatabase> databaseSupplier,
            Supplier<PlayerDatVerifier> datVerifierSupplier,
            Supplier<ChunkActivationGuard> chunkGuardSupplier,
            Supplier<CreeperMetrics> creeperMetricsSupplier,
            InspectStickBridgeFeature inspectStickFeature,
            BooleanSupplier reloadAction,
            Supplier<String> serverDirHashSupplier,
            BooleanSupplier standaloneSafeSupplier,
            Supplier<String> spiMatrixJsonSupplier,
            Supplier<DragonRewardsService> dragonServiceSupplier,
            Plugin plugin) {
        this(
                prefsStore,
                configSupplier,
                databaseSupplier,
                datVerifierSupplier,
                chunkGuardSupplier,
                creeperMetricsSupplier,
                inspectStickFeature,
                reloadAction,
                serverDirHashSupplier,
                standaloneSafeSupplier,
                spiMatrixJsonSupplier,
                dragonServiceSupplier,
                plugin,
                null);
    }

    /** Full wiring including the {@code mending-ops.db} fragment for {@code diag metrics} (nullable). */
    public QolCommand(
            PlayerPrefsStore prefsStore,
            Supplier<QolConfig> configSupplier,
            Supplier<QolDatabase> databaseSupplier,
            Supplier<PlayerDatVerifier> datVerifierSupplier,
            Supplier<ChunkActivationGuard> chunkGuardSupplier,
            Supplier<CreeperMetrics> creeperMetricsSupplier,
            InspectStickBridgeFeature inspectStickFeature,
            BooleanSupplier reloadAction,
            Supplier<String> serverDirHashSupplier,
            BooleanSupplier standaloneSafeSupplier,
            Supplier<String> spiMatrixJsonSupplier,
            Supplier<DragonRewardsService> dragonServiceSupplier,
            Plugin plugin,
            Supplier<String> mendingFragmentSupplier) {
        this.prefsStore = prefsStore;
        this.configSupplier = configSupplier;
        this.databaseSupplier = databaseSupplier;
        this.datVerifierSupplier = datVerifierSupplier;
        this.chunkGuardSupplier = chunkGuardSupplier;
        this.creeperMetricsSupplier = creeperMetricsSupplier;
        this.inspectStickFeature = inspectStickFeature;
        this.reloadAction = reloadAction;
        this.serverDirHashSupplier = serverDirHashSupplier;
        this.standaloneSafeSupplier = standaloneSafeSupplier;
        this.spiMatrixJsonSupplier = spiMatrixJsonSupplier;
        this.dragonServiceSupplier = dragonServiceSupplier;
        this.mendingFragmentSupplier = mendingFragmentSupplier;
        this.plugin = plugin;
    }

    /** Convenience wiring without diag suppliers (identity/metrics degrade to zeroed JSON). */
    public QolCommand(
            PlayerPrefsStore prefsStore,
            Supplier<QolConfig> configSupplier,
            InspectStickBridgeFeature inspectStickFeature,
            BooleanSupplier reloadAction,
            Plugin plugin) {
        this(
                prefsStore,
                configSupplier,
                null,
                null,
                null,
                null,
                inspectStickFeature,
                reloadAction,
                null,
                null,
                null,
                plugin);
    }

    // ---- pure helpers (unit-tested) ----

    /** Resolves a toggle argument (config key, {@code Q-xx} id, or enum name) to a feature. */
    public static QolConfig.Feature resolveToggleFeature(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String candidate = raw.trim();
        QolConfig.Feature byKey = QolConfig.Feature.byConfigKey(candidate.toLowerCase(Locale.ROOT));
        if (byKey != null) {
            return byKey;
        }
        QolConfig.Feature byId = QolConfig.Feature.byId(candidate);
        if (byId != null) {
            return byId;
        }
        try {
            return QolConfig.Feature.valueOf(candidate.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /** Toggle gate: unknown keys and known-but-non-personal features are both rejected. */
    public static ToggleVerdict evaluateToggle(String raw) {
        QolConfig.Feature feature = resolveToggleFeature(raw);
        if (feature == null) {
            return ToggleVerdict.UNKNOWN_KEY;
        }
        return PERSONAL_TOGGLE_FEATURES.contains(feature) ? ToggleVerdict.OK : ToggleVerdict.NOT_TOGGLEABLE;
    }

    /**
     * Parses {@code /qol ops resolve <op_id> <decision>} (null when invalid). Accepts both the
     * legacy {@code paid}/{@code void} spellings and the §4.4 spellings
     * {@code CONFIRMED_PAID}/{@code CONFIRMED_UNPAID_VOID}, case-insensitively.
     */
    public static DragonRewardsService.ResolveDecision parseOpsResolveDecision(String raw) {
        if (raw == null) {
            return null;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "paid", "confirmed_paid" -> DragonRewardsService.ResolveDecision.CONFIRMED_PAID;
            case "void", "confirmed_unpaid_void" -> DragonRewardsService.ResolveDecision.CONFIRMED_UNPAID_VOID;
            default -> null;
        };
    }

    /** One-line {@code /qol dragon status} JSON (Wave 3B); a null snapshot degrades to NONE/0/[]. */
    public static String buildDragonStatusJson(DragonRewardsService.DragonStatusSnapshot snapshot) {
        String latestOpId = snapshot == null ? null : snapshot.latestOpId();
        String status =
                snapshot == null || snapshot.status() == null || snapshot.status().isBlank()
                        ? "NONE"
                        : snapshot.status();
        int unknownCount = snapshot == null ? 0 : snapshot.unknownNeedsReviewCount();
        StringBuilder out = new StringBuilder(128);
        out.append("{\"latest_op_id\":");
        if (latestOpId == null) {
            out.append("null");
        } else {
            out.append('"').append(CommandSupport.escapeJson(latestOpId)).append('"');
        }
        out.append(",\"status\":\"").append(CommandSupport.escapeJson(status)).append('"');
        out.append(",\"unknown_needs_review_count\":").append(unknownCount);
        out.append(",\"pending_ops\":[");
        List<DragonRewardsService.PendingPayoutOp> pending =
                snapshot == null || snapshot.pendingOps() == null ? List.of() : snapshot.pendingOps();
        for (int i = 0; i < pending.size(); i++) {
            DragonRewardsService.PendingPayoutOp op = pending.get(i);
            if (i > 0) {
                out.append(',');
            }
            out.append("{\"op_id\":\"")
                    .append(CommandSupport.escapeJson(op.opId()))
                    .append("\",\"status\":\"")
                    .append(CommandSupport.escapeJson(op.status()))
                    .append("\",\"player_uuid\":\"")
                    .append(CommandSupport.escapeJson(op.playerUuid()))
                    .append("\"}");
        }
        out.append("]}");
        return out.toString();
    }

    /** Toggleable feature config keys in enum order (list display + tab completion). */
    public static List<String> toggleableKeys() {
        return PERSONAL_TOGGLE_FEATURES.stream()
                .sorted()
                .map(QolConfig.Feature::configKey)
                .toList();
    }

    public static String buildIdentityJson(IdentitySnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        String spiMatrix =
                snapshot.spiMatrixJson() == null || snapshot.spiMatrixJson().isBlank()
                        ? "[]"
                        : snapshot.spiMatrixJson();
        return "{"
                + "\"plugin\":\"FuguQoL\""
                + ",\"boot_id\":\"" + CommandSupport.escapeJson(snapshot.bootId()) + "\""
                + ",\"boot_gen\":" + snapshot.bootGen()
                + ",\"jvm_pid\":" + snapshot.pid()
                + ",\"pid\":" + snapshot.pid()
                + ",\"process_start_ms\":" + snapshot.processStartMs()
                + ",\"server_dir_hash\":\"" + CommandSupport.escapeJson(snapshot.serverDirHash()) + "\""
                + ",\"sqlite_code_source\":\"" + CommandSupport.escapeJson(snapshot.sqliteCodeSource()) + "\""
                + ",\"db_health\":\"" + CommandSupport.escapeJson(snapshot.dbHealth()) + "\""
                + ",\"standalone_safe\":" + snapshot.standaloneSafe()
                + ",\"current_tick\":" + snapshot.currentTick()
                + ",\"spi_matrix\":" + spiMatrix
                + "}";
    }

    public static IdentitySnapshot snapshotIdentity(
            QolDatabase database,
            String serverDirHash,
            boolean standaloneSafe,
            String spiMatrixJson) {
        int currentTick;
        try {
            currentTick = Bukkit.getServer().getCurrentTick();
        } catch (RuntimeException | LinkageError ex) {
            currentTick = -1;
        }
        if (database == null) {
            return new IdentitySnapshot("", 0L, 0L, 0L, serverDirHash, "unknown", "unknown",
                    standaloneSafe, currentTick, spiMatrixJson);
        }
        return new IdentitySnapshot(
                database.bootId() == null ? "" : database.bootId(),
                database.bootGen(),
                database.jvmPid(),
                database.jvmStartMs(),
                serverDirHash,
                database.sqliteCodeSource(),
                database.dbHealth() == null ? "unknown" : database.dbHealth().name().toLowerCase(Locale.ROOT),
                standaloneSafe,
                currentTick,
                spiMatrixJson);
    }

    public static String buildMetricsJson(MetricsSnapshot m) {
        Objects.requireNonNull(m, "snapshot");
        return "{"
                + "\"queue_depth\":" + m.queueDepth()
                + ",\"tx_count\":" + m.txCount()
                + ",\"tx_p95_ms\":" + CommandSupport.formatMs(m.txP95Ms())
                + ",\"tx_max_ms\":" + CommandSupport.formatMs(m.txMaxMs())
                + ",\"dat_save_write_p95_ms\":" + CommandSupport.formatMs(m.datSaveWriteP95Ms())
                + ",\"dat_save_write_max_ms\":" + CommandSupport.formatMs(m.datSaveWriteMaxMs())
                + ",\"dat_snapshot_read_p95_ms\":" + CommandSupport.formatMs(m.datSnapshotReadP95Ms())
                + ",\"dat_snapshot_read_max_ms\":" + CommandSupport.formatMs(m.datSnapshotReadMaxMs())
                + ",\"active_loader_tickets\":" + m.activeLoaderTickets()
                + ",\"activating_ticketed_count\":" + m.activatingTicketedCount()
                + ",\"activating_pending_async_count\":" + m.activatingPendingAsyncCount()
                + ",\"actual_plugin_tickets\":" + m.actualPluginTickets()
                + ",\"peak_active_loader_tickets\":" + m.peakActiveLoaderTickets()
                + ",\"peak_actual_plugin_tickets\":" + m.peakActualPluginTickets()
                + ",\"creeper_new_chunk_load_count\":" + m.creeperNewChunkLoadCount()
                + ",\"creeper_populate_event_count\":" + m.creeperPopulateEventCount()
                + ",\"creeper_non_main_thread_event_count\":" + m.creeperNonMainThreadEventCount()
                + ",\"creeper_sealed_chunk_count\":" + m.creeperSealedChunkCount()
                + ",\"db_health\":\"" + CommandSupport.escapeJson(m.dbHealth()) + "\""
                + "}";
    }

    /**
     * Appends a {@code ,"mending_...":...} fragment (from {@code EnchantDurabilityQuerySpi.mendingMetrics()}
     * via the SPI bridge) before the closing brace of a metrics JSON object. A null/blank fragment
     * or a non-object JSON returns the input unchanged.
     */
    public static String withMendingFragment(String metricsJson, String fragment) {
        if (metricsJson == null || fragment == null || fragment.isBlank()) {
            return metricsJson;
        }
        String trimmed = metricsJson.strip();
        if (!trimmed.endsWith("}")) {
            return metricsJson;
        }
        String cleanFragment = fragment.strip();
        if (!cleanFragment.startsWith(",")) {
            cleanFragment = "," + cleanFragment;
        }
        return trimmed.substring(0, trimmed.length() - 1) + cleanFragment + "}";
    }

    /** Zero-safe snapshot: every missing source contributes 0 / {@code unknown}. */
    public static MetricsSnapshot snapshotMetrics(
            QolDatabase database,
            PlayerDatVerifier datVerifier,
            ChunkActivationGuard chunkGuard,
            CreeperMetrics creeperMetrics) {
        QolDatabase.Metrics dbMetrics = database == null ? null : database.metrics();
        PlayerDatVerifier.Metrics datMetrics = datVerifier == null ? null : datVerifier.metrics();
        CreeperMetrics.Snapshot creeper = creeperMetrics == null ? null : creeperMetrics.snapshot();
        return new MetricsSnapshot(
                dbMetrics == null ? 0L : dbMetrics.queueDepth(),
                dbMetrics == null ? 0L : dbMetrics.txCount(),
                dbMetrics == null ? 0.0 : dbMetrics.txP95Ms(),
                dbMetrics == null ? 0.0 : dbMetrics.txMaxMs(),
                datMetrics == null ? 0.0 : datMetrics.datSaveWriteP95Ms(),
                datMetrics == null ? 0.0 : datMetrics.datSaveWriteMaxMs(),
                datMetrics == null ? 0.0 : datMetrics.datSnapshotReadP95Ms(),
                datMetrics == null ? 0.0 : datMetrics.datSnapshotReadMaxMs(),
                chunkGuard == null ? 0 : chunkGuard.activeLoaderTickets(),
                chunkGuard == null ? 0 : chunkGuard.activatingTicketedCount(),
                chunkGuard == null ? 0 : chunkGuard.activatingPendingAsyncCount(),
                chunkGuard == null ? 0 : chunkGuard.actualPluginTickets(),
                chunkGuard == null ? 0 : chunkGuard.peakActiveLoaderTickets(),
                chunkGuard == null ? 0 : chunkGuard.peakActualPluginTickets(),
                creeper == null ? 0L : creeper.creeperNewChunkLoadCount(),
                creeper == null ? 0L : creeper.creeperPopulateEventCount(),
                creeper == null ? 0L : creeper.creeperNonMainThreadEventCount(),
                creeper == null ? 0L : creeper.creeperSealedChunkCount(),
                dbMetrics == null
                        ? "unknown"
                        : dbMetrics.dbHealth().name().toLowerCase(Locale.ROOT));
    }

    // ---- command execution ----

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            showToggleList(sender);
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "list" -> showToggleList(sender);
            case "toggle" -> handleToggle(sender, args);
            case "inspectstick" -> handleInspectStick(sender);
            case "ops" -> handleOps(sender, args);
            case "dragon" -> handleDragon(sender, args);
            case "reload" -> handleReload(sender);
            case "diag" -> handleDiag(sender, args);
            case "help" -> sendUsage(sender);
            default -> {
                sender.sendMessage("§c不明なサブコマンドです: " + args[0]);
                sendUsage(sender);
            }
        }
        return true;
    }

    private void sendUsage(CommandSender sender) {
        sender.sendMessage(
                "§e/qol §7- list | toggle <feature> | inspectstick | diag metrics|identity | ops resolve <op_id> <paid|void|CONFIRMED_PAID|CONFIRMED_UNPAID_VOID> [coreEvidenceHash] [note...] | dragon status | reload");
    }

    private void showToggleList(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§c個人設定の一覧はプレイヤーのみ表示できます。");
            return;
        }
        if (prefsStore == null) {
            sender.sendMessage("§c個人設定ストアが利用できません (DB 未初期化)。");
            return;
        }
        // Async refresh on the writer thread; rendering reads only the in-memory cache afterwards.
        prefsStore
                .loadAndCache(player.getUniqueId())
                .whenComplete(
                        (rows, ex) ->
                                CommandSupport.runOnMain(
                                        plugin,
                                        () -> {
                                            if (ex != null) {
                                                player.sendMessage("§c個人設定の読込に失敗しました。しばらく待って再試行してください。");
                                                return;
                                            }
                                            player.sendMessage("§e[QoL 個人設定] §7切替は /qol toggle <feature>");
                                            for (QolConfig.Feature feature : QolConfig.Feature.values()) {
                                                if (!PERSONAL_TOGGLE_FEATURES.contains(feature)) {
                                                    continue;
                                                }
                                                boolean enabled = prefsStore.isEnabled(player.getUniqueId(), feature);
                                                player.sendMessage(
                                                        (enabled ? "§aON " : "§7OFF")
                                                                + " §f"
                                                                + feature.configKey()
                                                                + " §7("
                                                                + feature.id()
                                                                + ")");
                                            }
                                        }));
    }

    private void handleToggle(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§c個人設定の切替はプレイヤーのみ実行できます。");
            return;
        }
        if (args.length < 2) {
            sender.sendMessage("§c使い方: /qol toggle <feature> (候補は /qol list で確認)");
            return;
        }
        ToggleVerdict verdict = evaluateToggle(args[1]);
        QolConfig.Feature feature = resolveToggleFeature(args[1]);
        if (verdict == ToggleVerdict.UNKNOWN_KEY || feature == null) {
            sender.sendMessage("§c不明な機能キーです: " + args[1] + " (候補は /qol list で確認)");
            return;
        }
        if (verdict == ToggleVerdict.NOT_TOGGLEABLE) {
            sender.sendMessage("§cこの機能は個人切替の対象ではありません: " + feature.configKey());
            return;
        }
        if (prefsStore == null) {
            sender.sendMessage("§c個人設定ストアが利用できません (DB 未初期化)。");
            return;
        }
        String key = feature.configKey();
        java.util.concurrent.atomic.AtomicBoolean targetEnabled = new java.util.concurrent.atomic.AtomicBoolean(true);
        // Fresh read on the writer thread, then the strict CAS with the observed generation.
        prefsStore
                .find(player.getUniqueId(), feature)
                .<Boolean>thenCompose(
                        row -> {
                            boolean current = row.map(PlayerPrefsStore.PrefRow::enabled).orElse(true);
                            long expectedGen = row.map(PlayerPrefsStore.PrefRow::prefGen).orElse(0L);
                            targetEnabled.set(!current);
                            return prefsStore.setEnabledCas(player.getUniqueId(), feature, !current, expectedGen);
                        })
                .whenComplete(
                        (result, ex) ->
                                CommandSupport.runOnMain(
                                        plugin,
                                        () -> {
                                            if (ex != null || !Boolean.TRUE.equals(result)) {
                                                player.sendMessage(
                                                        "§c設定の切替に失敗しました (競合の可能性があります)。/qol list で再確認してください。");
                                                return;
                                            }
                                            player.sendMessage(
                                                    "§a"
                                                            + key
                                                            + " を "
                                                            + (targetEnabled.get() ? "ON" : "OFF")
                                                            + " に切替えました。");
                                        }));
    }

    private void handleInspectStick(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§c調査棒の発行はプレイヤーのみ実行できます。");
            return;
        }
        if (inspectStickFeature == null) {
            // Not wired / CoreProtect bridge unavailable: guidance only, nothing is issued.
            sender.sendMessage("§c調査棒ブリッジが利用できません。CoreProtect の導入状況を確認してください。");
            return;
        }
        // Permission + availability + SPI gates live inside the feature (fail-closed).
        inspectStickFeature.issueStick(player);
    }

    /**
     * {@code /qol dragon status} (console/RCON/OP only, Wave 3B): one-line JSON snapshot of the
     * latest {@code dragon_payouts} row plus {@code UNKNOWN_NEEDS_REVIEW} / pending counts. The
     * read runs on the QoL writer thread via {@link DragonRewardsService#getDragonStatus()} and
     * is rendered back on the main thread; a missing/unavailable source degrades to the NONE JSON.
     *
     * <p>Non-player senders (console / RCON, {@code !(sender instanceof Player)}) are answered
     * synchronously: the RCON response packet is flushed when {@code onCommand} returns, so an
     * async {@code runOnMain} hop would send after the packet was already returned empty. For
     * those callers this waits a bounded time ({@value #DRAGON_STATUS_SYNC_TIMEOUT_SECONDS}s) for
     * the snapshot and sends the JSON before {@code onCommand} returns {@code true}; a timeout or
     * failure degrades to the NONE JSON with a warning log. Player callers keep the async path.
     */
    private void handleDragon(CommandSender sender, String[] args) {
        if (args.length < 2 || !"status".equalsIgnoreCase(args[1])) {
            sender.sendMessage("§c使い方: /qol dragon status");
            return;
        }
        if (!CommandSupport.isAdminAllowed(sender)) {
            sender.sendMessage("§c/qol dragon status は OP またはコンソールのみ使用できます。");
            return;
        }
        DragonRewardsService dragonService = supplyOrNull(dragonServiceSupplier);
        if (dragonService == null) {
            // Read-only fallback when the service is not wired but the DB is: this query uses
            // only the DB, so a fail-closed port (never dispatching) cannot mutate payouts.
            QolDatabase database = supplyOrNull(databaseSupplier);
            if (database != null) {
                dragonService = new DragonRewardsService(database, DragonCorePort.failClosed(), null, Runnable::run);
            }
        }
        if (dragonService == null) {
            sender.sendMessage(buildDragonStatusJson(null));
            return;
        }
        CompletableFuture<DragonRewardsService.DragonStatusSnapshot> statusFuture;
        try {
            statusFuture = dragonService.getDragonStatus();
        } catch (RuntimeException ex) {
            LOGGER.log(Level.WARNING, "/qol dragon status の取得開始に失敗したため NONE JSON を返します", ex);
            sender.sendMessage(buildDragonStatusJson(null));
            return;
        }
        if (statusFuture == null) {
            LOGGER.warning("/qol dragon status の取得が null のため NONE JSON を返します");
            sender.sendMessage(buildDragonStatusJson(null));
            return;
        }
        if (sender instanceof Player) {
            // Player callers keep the conventional async path (message after onCommand returns).
            statusFuture.whenComplete(
                    (snapshot, ex) ->
                            CommandSupport.runOnMain(
                                    plugin,
                                    () ->
                                            sender.sendMessage(
                                                    buildDragonStatusJson(ex == null ? snapshot : null))));
            return;
        }
        // Console/RCON callers: wait (bounded) and send before onCommand returns true, otherwise
        // the RCON packet flushed at return time would be empty.
        DragonRewardsService.DragonStatusSnapshot snapshot = null;
        try {
            snapshot = statusFuture.get(DRAGON_STATUS_SYNC_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            LOGGER.log(
                    Level.WARNING,
                    "/qol dragon status の同期待機が割り込みされました (timeout="
                            + DRAGON_STATUS_SYNC_TIMEOUT_SECONDS
                            + "s) — NONE JSON を返します",
                    ex);
        } catch (ExecutionException | TimeoutException | RuntimeException ex) {
            LOGGER.log(
                    Level.WARNING,
                    "/qol dragon status の同期取得に失敗しました (timeout="
                            + DRAGON_STATUS_SYNC_TIMEOUT_SECONDS
                            + "s) — NONE JSON を返します",
                    ex);
        }
        sender.sendMessage(buildDragonStatusJson(snapshot));
    }

    /**
     * {@code /qol ops resolve <op_id> <paid|void>} and the §4.4 form
     * {@code /qol ops resolve <op_id> CONFIRMED_PAID|CONFIRMED_UNPAID_VOID [coreEvidenceHash] [note...]}
     * (OP/console only): looks the payout child up by parent op id, then delegates to
     * {@link DragonRewardsService#resolvePayout}, which re-verifies Core proof before writing
     * anything. An operator-supplied evidence hash is never trusted as proof — it is carried in
     * the audit note only, while resolution still requires the service-side Core re-verification.
     * Unknown op ids and bad decisions answer with an explicit handler-level validation error
     * (never a bare {@code Unknown command}), so RCON/console callers can tell the handler ran.
     */
    private void handleOps(CommandSender sender, String[] args) {
        if (args.length < 2 || !"resolve".equalsIgnoreCase(args[1])) {
            sender.sendMessage(
                    "§c使い方: /qol ops resolve <op_id> <paid|void|CONFIRMED_PAID|CONFIRMED_UNPAID_VOID> [coreEvidenceHash] [note...]");
            return;
        }
        if (!CommandSupport.isAdminAllowed(sender)) {
            sender.sendMessage("§c/qol ops resolve は OP またはコンソールのみ使用できます。");
            return;
        }
        if (args.length < 4) {
            sender.sendMessage(
                    "§c使い方: /qol ops resolve <op_id> <paid|void|CONFIRMED_PAID|CONFIRMED_UNPAID_VOID> [coreEvidenceHash] [note...]");
            return;
        }
        String opId = args[2].trim();
        DragonRewardsService.ResolveDecision decision = parseOpsResolveDecision(args[3]);
        if (decision == null) {
            sender.sendMessage(
                    "§c/qol ops resolve: 解決方法が不正です ("
                            + args[3]
                            + ")。paid | void | CONFIRMED_PAID | CONFIRMED_UNPAID_VOID のいずれかを指定してください。");
            return;
        }
        DragonRewardsService dragonService = supplyOrNull(dragonServiceSupplier);
        if (dragonService == null) {
            sender.sendMessage("§cドラゴン報酬サービスが利用できません。");
            return;
        }
        String resolverUuid = sender instanceof Player player ? player.getUniqueId().toString() : "CONSOLE";
        StringBuilder note =
                new StringBuilder("manual resolve via /qol ops resolve (" + decision.name());
        if (args.length > 4 && !args[4].isBlank()) {
            note.append(", core_evidence_hash=").append(args[4].trim());
        }
        if (args.length > 5) {
            note.append(", note=").append(String.join(" ", java.util.Arrays.copyOfRange(args, 5, args.length)));
        }
        note.append(')');
        dragonService
                .getPayoutByOpId(opId)
                .thenCompose(
                        payout -> payout == null
                                ? java.util.concurrent.CompletableFuture.completedFuture(
                                        new DragonRewardsService.ResolveResult(
                                                false, "payout not found for op_id=" + opId + " (存在しない op_id です)", ""))
                                : dragonService.resolvePayout(
                                        opId, payout.payoutId(), payout.dispatchAttemptId(),
                                        decision, resolverUuid, note.toString(), System.currentTimeMillis()))
                .whenComplete(
                        (result, ex) -> CommandSupport.runOnMain(
                                plugin,
                                () -> {
                                    if (ex == null && result != null && result.resolved()) {
                                        sender.sendMessage("§a報酬を解決しました (" + decision.name() + ")。");
                                    } else {
                                        String reason = result == null ? "exception" : result.reason();
                                        sender.sendMessage("§c報酬解決に失敗しました: " + reason);
                                    }
                                }));
    }

    private void handleReload(CommandSender sender) {
        if (!CommandSupport.isReloadAllowed(sender)) {
            sender.sendMessage("§c/qol reload は OP または管理権限が必要です。");
            return;
        }
        if (reloadAction == null) {
            sender.sendMessage("§cリロード処理が未接続です。");
            return;
        }
        boolean ok;
        try {
            ok = reloadAction.getAsBoolean();
        } catch (RuntimeException ex) {
            ok = false;
        }
        sender.sendMessage(
                ok ? "§aFuguQoL の設定を再読込しました。" : "§c設定の再読込に失敗しました (全機能 OFF 休止へ縮退しました)。");
    }

    private void handleDiag(CommandSender sender, String[] args) {
        if (!CommandSupport.isDiagAllowed(sender)) {
            sender.sendMessage("§c/qol diag はコンソールまたは OP のみ使用できます。");
            return;
        }
        if (args.length < 2) {
            sender.sendMessage("§c使い方: /qol diag metrics | /qol diag identity");
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "metrics" -> sender.sendMessage(
                    withMendingFragment(buildMetricsJson(currentMetrics()), supplyOrNull(mendingFragmentSupplier)));
            case "identity" -> sender.sendMessage(buildIdentityJson(currentIdentity()));
            default -> sender.sendMessage("§c/qol diag metrics または /qol diag identity を指定してください。");
        }
    }

    private MetricsSnapshot currentMetrics() {
        return snapshotMetrics(
                supplyOrNull(databaseSupplier),
                supplyOrNull(datVerifierSupplier),
                supplyOrNull(chunkGuardSupplier),
                supplyOrNull(creeperMetricsSupplier));
    }

    private IdentitySnapshot currentIdentity() {
        String serverDirHash = supplyOrNull(serverDirHashSupplier);
        boolean standalone = standaloneSafeSupplier != null && standaloneSafeSupplier.getAsBoolean();
        String spiMatrix = supplyOrNull(spiMatrixJsonSupplier);
        return snapshotIdentity(
                supplyOrNull(databaseSupplier),
                serverDirHash == null ? "" : serverDirHash,
                standalone,
                spiMatrix);
    }

    private static <T> T supplyOrNull(Supplier<T> supplier) {
        if (supplier == null) {
            return null;
        }
        try {
            return supplier.get();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    // ---- tab completion ----

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> candidates = new java.util.ArrayList<>(List.of("list", "toggle"));
            if (sender != null
                    && (CommandSupport.isConsole(sender)
                            || sender.isOp()
                            || sender.hasPermission(InspectStickBridgeFeature.PERMISSION))) {
                candidates.add("inspectstick");
            }
            candidates.add("help");
            if (CommandSupport.isAdminAllowed(sender)) {
                candidates.add("ops");
                candidates.add("dragon");
            }
            if (CommandSupport.isDiagAllowed(sender)) {
                candidates.add("diag");
            }
            if (CommandSupport.isReloadAllowed(sender)) {
                candidates.add("reload");
            }
            return CommandSupport.filterCandidates(candidates, args[0]);
        }
        if (args.length == 2 && "toggle".equalsIgnoreCase(args[0])) {
            return CommandSupport.filterCandidates(toggleableKeys(), args[1]);
        }
        if (args.length == 2 && "diag".equalsIgnoreCase(args[0])) {
            if (!CommandSupport.isDiagAllowed(sender)) {
                return List.of();
            }
            return CommandSupport.filterCandidates(List.of("metrics", "identity"), args[1]);
        }
        if (args.length == 2 && "ops".equalsIgnoreCase(args[0])) {
            if (!CommandSupport.isAdminAllowed(sender)) {
                return List.of();
            }
            return CommandSupport.filterCandidates(List.of("resolve"), args[1]);
        }
        if (args.length == 2 && "dragon".equalsIgnoreCase(args[0])) {
            if (!CommandSupport.isAdminAllowed(sender)) {
                return List.of();
            }
            return CommandSupport.filterCandidates(List.of("status"), args[1]);
        }
        if (args.length == 4 && "ops".equalsIgnoreCase(args[0]) && "resolve".equalsIgnoreCase(args[1])) {
            if (!CommandSupport.isAdminAllowed(sender)) {
                return List.of();
            }
            return CommandSupport.filterCandidates(
                    List.of("paid", "void", "CONFIRMED_PAID", "CONFIRMED_UNPAID_VOID"), args[3]);
        }
        return List.of();
    }
}
