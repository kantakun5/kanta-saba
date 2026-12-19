package dev.fugu.qol.command;

import dev.fugu.qol.PlayerDatVerifier;
import dev.fugu.qol.QolDatabase;
import dev.fugu.qol.feature.loader.FuelChunkLoaderListener;
import dev.fugu.qol.feature.loader.FuelChunkLoaderService;
import dev.fugu.qol.recovery.ApplyStartedRegistry;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;

/**
 * {@code /chunkloader} command layer (B-243a Wave 2b).
 *
 * <p>{@code list/status} reads the caller's own loaders and pending returns through async
 * {@link QolDatabase} writer queries (never main-thread SQL). {@code claim} is owner-only: the
 * inventory-full gate runs on the main thread before {@code reserveClaim}
 * ({@code PENDING_CLAIM -> CLAIMING}), the bare loader item (1 lodestone, no fuel) is granted, and
 * the service then walks {@code CLAIMING -> CLAIMED}. {@code resolve} is OP/console-only manual
 * recovery of {@code REVIEW_REQUIRED} rows via the service's audited resolution TX.
 */
public final class ChunkLoaderCommand implements CommandExecutor, TabCompleter {

    public enum ClaimVerdict {
        OK,
        NOT_OWNER,
        NOT_READY,
        INVENTORY_FULL
    }

    public record LoaderSummary(
            String loaderId, String status, long remainingMs, int blockX, int blockY, int blockZ,
            String worldUuid) {}

    public record ReturnSummary(String claimId, String loaderId, String status) {}

    private final FuelChunkLoaderService loaderService;
    private final QolDatabase database;
    private final Plugin plugin;
    /** Main-thread .dat capture/verify port for claim confirmation; null fails claim closed. */
    private final PlayerDatVerifier datVerifier;
    /** Shared whole-ledger apply-started registry (claim marks are recorded here before the grant). */
    private final ApplyStartedRegistry applyStartedRegistry;
    private final Logger logger = Logger.getLogger(ChunkLoaderCommand.class.getName());

    public ChunkLoaderCommand(FuelChunkLoaderService loaderService, QolDatabase database, Plugin plugin) {
        this(loaderService, database, plugin, null, null);
    }

    /** Full wiring: claim grants only confirm {@code CLAIMED} after same-tick .dat verification. */
    public ChunkLoaderCommand(
            FuelChunkLoaderService loaderService, QolDatabase database, Plugin plugin, PlayerDatVerifier datVerifier) {
        this(loaderService, database, plugin, datVerifier, null);
    }

    /**
     * Full+registry wiring: production injects the plugin-owned shared registry so a claim whose
     * physical grant started (item handed out) stays excluded from blind rollback until
     * {@code completeClaim} lands. {@code null} reuses the loader service's registry.
     */
    public ChunkLoaderCommand(
            FuelChunkLoaderService loaderService, QolDatabase database, Plugin plugin,
            PlayerDatVerifier datVerifier, ApplyStartedRegistry applyStartedRegistry) {
        this.loaderService = loaderService;
        this.database = database;
        this.plugin = plugin;
        this.datVerifier = datVerifier;
        this.applyStartedRegistry = applyStartedRegistry != null
                ? applyStartedRegistry
                : (loaderService != null ? loaderService.applyStartedRegistry() : null);
    }

    /** The shared apply-started registry used by claim grants (may be null only without a service). */
    public ApplyStartedRegistry applyStartedRegistry() {
        return applyStartedRegistry;
    }

    // ---- pure helpers (unit-tested) ----

    /** Parses a claim id argument as a UUID (claim ids are random UUIDs, §4.3). */
    public static Optional<UUID> parseClaimId(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(raw.trim()));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    /**
     * Claim gate mirroring the service contract: executor must be the recorded owner, the return
     * must be {@code PENDING_CLAIM} (ready-for-claim), and the inventory must have room. OP proxy
     * claims are impossible by construction (owner equality is the only pass).
     */
    public static ClaimVerdict evaluateClaim(
            UUID ownerUuid, UUID executorUuid, String status, boolean inventoryFull) {
        if (ownerUuid == null || executorUuid == null || !executorUuid.equals(ownerUuid)) {
            return ClaimVerdict.NOT_OWNER;
        }
        if (!FuelChunkLoaderService.ReturnStatus.PENDING_CLAIM.name().equals(status)) {
            return ClaimVerdict.NOT_READY;
        }
        if (inventoryFull) {
            return ClaimVerdict.INVENTORY_FULL;
        }
        return ClaimVerdict.OK;
    }

    /**
     * {@code resolve approve} physical gate (P2-2): approve mints a claimable return, so the
     * lodestone must have been actually observed {@em absent} in a loaded chunk. An unchecked
     * chunk ({@code physicallyChecked == false}) is never recorded as {@code physicalPresent=false}.
     */
    public static boolean evaluateResolveApprovePhysical(boolean physicallyChecked, boolean physicallyPresent) {
        return physicallyChecked && !physicallyPresent;
    }

    /** Main-thread inventory peek (no SQL): {@code firstEmpty() == -1} means full. */
    public static boolean inventoryFull(Player player) {
        if (player == null) {
            return true;
        }
        try {
            PlayerInventory inventory = player.getInventory();
            return inventory == null || inventory.firstEmpty() == -1;
        } catch (RuntimeException | LinkageError ignored) {
            return true;
        }
    }

    /**
     * Loader body granted on claim / given by {@code give}: exactly one lodestone carrying the
     * common {@code fuguqol:chunk_loader_item = (byte) 1} PDC (no fuel), so it can be placed
     * again through the normal loader place entry.
     */
    static ItemStack bareLoaderItem() {
        return FuelChunkLoaderListener.createLoaderItem(1);
    }

    /** Parses {@code give} amount: default 1, valid range 1..64 (stack size), else empty. */
    public static Optional<Integer> parseGiveAmount(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.of(1);
        }
        try {
            int amount = Integer.parseInt(raw.trim());
            return amount >= 1 && amount <= 64 ? Optional.of(amount) : Optional.empty();
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }

    /** {@code give} gate: OP / console / {@code fugu.qol.admin} only (never a normal player). */
    public static boolean evaluateGiveAllowed(boolean adminAllowed) {
        return adminAllowed;
    }

    // ---- command execution ----

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            showList(sender);
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "list", "status", "info" -> showList(sender);
            case "claim" -> handleClaim(sender, args);
            case "give" -> handleGive(sender, args);
            case "resolve" -> handleResolve(sender, args);
            default -> {
                sender.sendMessage("§c不明なサブコマンドです: " + args[0]);
                sender.sendMessage("§e/chunkloader §7- list | status | claim [claim_id] | give <player> [amount] | resolve <claim_id> <approve|void>");
            }
        }
        return true;
    }

    private void showList(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§cローダーの一覧はプレイヤーのみ表示できます。");
            return;
        }
        if (database == null) {
            sender.sendMessage("§cローダーストアが利用できません (DB 未初期化)。");
            return;
        }
        UUID owner = player.getUniqueId();
        listLoaders(owner)
                .thenCombine(listReturns(owner, List.of("PENDING_CLAIM", "CLAIMING", "LOCKED_PENDING_WORLD_SAVE", "REVIEW_REQUIRED")),
                        (loaders, returns) -> new Object[] {loaders, returns})
                .whenComplete(
                        (pair, ex) ->
                                CommandSupport.runOnMain(
                                        plugin,
                                        () -> {
                                            if (ex != null || pair == null) {
                                                player.sendMessage("§cローダー情報の読込に失敗しました。");
                                                return;
                                            }
                                            @SuppressWarnings("unchecked")
                                            List<LoaderSummary> loaders = (List<LoaderSummary>) pair[0];
                                            @SuppressWarnings("unchecked")
                                            List<ReturnSummary> returns = (List<ReturnSummary>) pair[1];
                                            player.sendMessage("§e[チャンクローダー] §7設置中: " + loaders.size() + " 基");
                                            for (LoaderSummary loader : loaders) {
                                                player.sendMessage(
                                                        "§f"
                                                                + loader.loaderId()
                                                                + " §7status="
                                                                + loader.status()
                                                                + " 残り時間="
                                                                + formatRemaining(loader.remainingMs())
                                                                + " 座標="
                                                                + loader.blockX()
                                                                + ","
                                                                + loader.blockY()
                                                                + ","
                                                                + loader.blockZ());
                                            }
                                            player.sendMessage("§e[受取待ち] §7返却: " + returns.size() + " 件");
                                            for (ReturnSummary ret : returns) {
                                                player.sendMessage(
                                                        "§f" + ret.claimId() + " §7status=" + ret.status()
                                                                + " (claim: /chunkloader claim " + ret.claimId() + ")");
                                            }
                                        }));
    }

    private static String formatRemaining(long remainingMs) {
        if (remainingMs <= 0L) {
            return "0分";
        }
        long minutes = remainingMs / 60_000L;
        return minutes >= 60L ? (minutes / 60L) + "時間" + (minutes % 60L) + "分" : minutes + "分";
    }

    /**
     * {@code /chunkloader give <player> [amount]}: OP/console/admin only. Grants the common
     * PDC-tagged loader item (same factory as claim) on the main thread (command execution).
     */
    private void handleGive(CommandSender sender, String[] args) {
        if (!evaluateGiveAllowed(CommandSupport.isAdminAllowed(sender))) {
            sender.sendMessage("§c/chunkloader give は OP またはコンソールのみ使用できます。");
            return;
        }
        if (args.length < 2) {
            sender.sendMessage("§c使い方: /chunkloader give <player> [amount]");
            return;
        }
        Optional<Integer> amount = parseGiveAmount(args.length >= 3 ? args[2] : null);
        if (amount.isEmpty()) {
            sender.sendMessage("§c個数は 1〜64 の整数で指定してください。");
            return;
        }
        Player target;
        try {
            target = Bukkit.getPlayerExact(args[1]);
        } catch (Throwable ex) {
            target = null;
        }
        if (target == null || !target.isOnline()) {
            sender.sendMessage("§cプレイヤーが見つかりません（オンラインのみ）: " + args[1]);
            return;
        }
        if (inventoryFull(target)) {
            sender.sendMessage("§c" + target.getName() + " のインベントリが満杯のため付与できません。");
            return;
        }
        ItemStack item = FuelChunkLoaderListener.createLoaderItem(amount.get());
        if (item == null) {
            sender.sendMessage("§cチャンクローダーの付与に失敗しました。");
            return;
        }
        java.util.Map<Integer, ItemStack> leftover;
        try {
            leftover = target.getInventory().addItem(item);
        } catch (Throwable ex) {
            leftover = java.util.Map.of(0, item);
        }
        if (leftover != null && !leftover.isEmpty()) {
            try {
                target.getWorld().dropItemNaturally(target.getLocation(), item);
            } catch (Throwable ignored) {
                // Inventory add partially succeeded; the message below still reports the grant.
            }
        }
        sender.sendMessage("§a" + target.getName() + " にチャンクローダー ×" + amount.get() + " を付与しました。");
        if (!target.equals(sender)) {
            target.sendMessage("§aチャンクローダー ×" + amount.get() + " を受け取りました。");
        }
    }

    private void handleClaim(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§c受取はプレイヤーのみ実行できます。");
            return;
        }
        // Full-inventory gate first: no DB state is touched when the item could not be held.
        if (inventoryFull(player)) {
            sender.sendMessage("§cインベントリが満杯のため受け取れません。空きを作って再試行してください。");
            return;
        }
        if (args.length >= 2) {
            Optional<UUID> claimId = parseClaimId(args[1]);
            if (claimId.isEmpty()) {
                sender.sendMessage("§c正しい claim_id (UUID) を指定してください: /chunkloader claim <claim_id>");
                return;
            }
            proceedClaim(player, claimId.get().toString());
            return;
        }
        // No id: resolve the caller's own ready returns asynchronously.
        if (database == null) {
            sender.sendMessage("§cローダーストアが利用できません (DB 未初期化)。");
            return;
        }
        listReturns(player.getUniqueId(), List.of(FuelChunkLoaderService.ReturnStatus.PENDING_CLAIM.name()))
                .whenComplete(
                        (returns, ex) ->
                                CommandSupport.runOnMain(
                                        plugin,
                                        () -> {
                                            if (ex != null || returns == null) {
                                                player.sendMessage("§c受取情報の読込に失敗しました。");
                                                return;
                                            }
                                            if (returns.isEmpty()) {
                                                player.sendMessage("§7受け取り可能なチャンクローダーはありません。");
                                                return;
                                            }
                                            if (returns.size() > 1) {
                                                player.sendMessage("§e受け取り可能な返却が複数あります。claim_id を指定してください:");
                                                for (ReturnSummary ret : returns) {
                                                    player.sendMessage("§f" + ret.claimId());
                                                }
                                                return;
                                            }
                                            proceedClaim(player, returns.getFirst().claimId());
                                        }));
    }

    private void proceedClaim(Player player, String claimId) {
        if (loaderService == null) {
            player.sendMessage("§cチャンクローダーサービスが利用できません。");
            return;
        }
        long nowMs = System.currentTimeMillis();
        loaderService
                .reserveClaim(claimId, player.getUniqueId(), nowMs)
                .whenComplete(
                        (reservation, ex) ->
                                CommandSupport.runOnMain(
                                        plugin,
                                        () -> {
                                            if (ex != null || reservation == null || !reservation.reserved()) {
                                                String reason = reservation == null ? "ERROR" : reservation.reason();
                                                player.sendMessage(claimFailureMessage(reason));
                                                return;
                                            }
                                            grantClaimedItem(player, claimId, reservation);
                                        }));
    }

    /** Stamps the QoL operation mark on the player PDC (main thread). False when unavailable. */
    static boolean stampClaimOp(Player player, String opId) {
        if (player == null || opId == null) {
            return false;
        }
        try {
            var pdc = player.getPersistentDataContainer();
            if (pdc == null) {
                return false;
            }
            pdc.set(FuelChunkLoaderListener.QOL_OP_ID_KEY, org.bukkit.persistence.PersistentDataType.STRING, opId);
            pdc.set(FuelChunkLoaderListener.QOL_OP_GEN_KEY, org.bukkit.persistence.PersistentDataType.LONG,
                    FuelChunkLoaderListener.LOADER_OP_GEN);
            return true;
        } catch (Throwable ex) {
            return false;
        }
    }

    /** Same-tick .dat capture + op-stamp verification (main thread only; saveData included). */
    boolean verifyClaimDat(Player player, String opId) {
        if (datVerifier == null || player == null) {
            return false;
        }
        try {
            byte[] snapshot = datVerifier.saveAndReadSnapshot(player);
            PlayerDatVerifier.Verification verification = datVerifier.verify(snapshot);
            return verification != null && verification.ok()
                    && datVerifier.verifyQolOpStamp(verification, opId, FuelChunkLoaderListener.LOADER_OP_GEN);
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "受取時の .dat 照合に失敗しました", ex);
            return false;
        }
    }

    private static void removeGrantedItem(Player player, ItemStack granted) {
        try {
            player.getInventory().removeItem(granted);
        } catch (Throwable ignored) {
            // Best-effort inventory rollback; the DB reservation rollback still proceeds.
        }
    }

    private void grantClaimedItem(Player player, String claimId, FuelChunkLoaderService.ClaimReservation reservation) {
        if (inventoryFull(player)) {
            rollbackClaim(player, reservation, "§cインベントリが満杯のため受け取れませんでした。空きを作って再試行してください。");
            return;
        }
        // Main-thread sequence, single tick: stamp op mark -> grant PDC loader item -> capture
        // .dat (saveData) and verify the stamp. CLAIMED confirms ONLY on verification success;
        // on failure the granted item is removed and the reservation rolls back before grant.
        if (!stampClaimOp(player, reservation.opId())) {
            rollbackClaim(player, reservation, "§c受取の操作刻印に失敗しました。しばらく待って再試行してください。");
            return;
        }
        // Physical grant starts now: mark apply-started BEFORE handing out the item. The mark is
        // cleared only when completeClaim lands durably (below); every failure path keeps it so
        // shutdown convergence / Stage A never blindly roll back a possibly-granted claim.
        if (applyStartedRegistry != null) {
            applyStartedRegistry.markApplyStarted(reservation.opId());
        }
        ItemStack granted = bareLoaderItem();
        if (granted == null) {
            // Item factory unavailable (only possible without a running server): fail closed.
            rollbackClaim(player, reservation, "§c受取の検証に失敗しました（付与を取り消しました）。しばらく待って再試行してください。");
            return;
        }
        java.util.Map<Integer, ItemStack> leftover;
        try {
            leftover = player.getInventory().addItem(granted);
        } catch (Throwable ignored) {
            leftover = java.util.Map.of(0, granted);
        }
        if (leftover != null && !leftover.isEmpty()) {
            rollbackClaim(player, reservation, "§cインベントリが満杯のため受け取れませんでした。空きを作って再試行してください。");
            return;
        }
        if (!verifyClaimDat(player, reservation.opId())) {
            removeGrantedItem(player, granted);
            rollbackClaim(player, reservation, "§c受取の検証に失敗しました（付与を取り消しました）。しばらく待って再試行してください。");
            return;
        }
        long nowMs = System.currentTimeMillis();
        loaderService
                .markClaimLiveApplied(claimId, reservation.opId(), nowMs)
                .thenCompose(
                        applied ->
                                applied
                                        ? loaderService.completeClaim(
                                                claimId, reservation.opId(), reservation.claimGenBefore(),
                                                player.getUniqueId(), System.currentTimeMillis())
                                        : java.util.concurrent.CompletableFuture.completedFuture(false))
                .whenComplete(
                        (completed, ex) ->
                                CommandSupport.runOnMain(
                                        plugin,
                                        () -> {
                                            if (ex == null && Boolean.TRUE.equals(completed)) {
                                                if (applyStartedRegistry != null) {
                                                    applyStartedRegistry.clearApplyStarted(reservation.opId());
                                                }
                                                player.sendMessage("§aチャンクローダー本体 (無燃料) を受け取りました。");
                                            } else {
                                                // Failure/exception: deliberately do NOT clear the mark.
                                                player.sendMessage("§c受取の確定に失敗しました。/chunkloader list で状態を確認してください。");
                                            }
                                        }));
    }

    private void rollbackClaim(
            Player player, FuelChunkLoaderService.ClaimReservation reservation, String message) {
        loaderService
                .rollbackClaimBeforeGrant(
                        reservation.claimId(),
                        reservation.opId(),
                        reservation.claimGenBefore(),
                        System.currentTimeMillis())
                .whenComplete(
                        (rolledBack, ex) ->
                                CommandSupport.runOnMain(plugin, () -> player.sendMessage(message)));
    }

    private static String claimFailureMessage(String reason) {
        return switch (reason == null ? "" : reason) {
            case "OWNER_ONLY" -> "§cこの返却は他のプレイヤーのものです。受取できません。";
            case "NOT_FOUND" -> "§c指定された claim_id が見つかりません。";
            case "NOT_PENDING_CLAIM" -> "§cこの返却は現在受け取り可能な状態ではありません。";
            case "LOADER_NOT_REMOVED" -> "§cローダーの撤去確定前は受け取れません。";
            default -> "§c受け取りに失敗しました (" + reason + ")。";
        };
    }

    private void handleResolve(CommandSender sender, String[] args) {
        if (!CommandSupport.isAdminAllowed(sender)) {
            sender.sendMessage("§c/chunkloader resolve は OP またはコンソールのみ使用できます。");
            return;
        }
        if (args.length < 3) {
            sender.sendMessage("§c使い方: /chunkloader resolve <claim_id> <approve|void>");
            return;
        }
        Optional<UUID> claimId = parseClaimId(args[1]);
        if (claimId.isEmpty()) {
            sender.sendMessage("§c正しい claim_id (UUID) を指定してください。");
            return;
        }
        String decision = args[2].toLowerCase(Locale.ROOT);
        boolean approve;
        if ("approve".equals(decision)) {
            approve = true;
        } else if ("void".equals(decision)) {
            approve = false;
        } else {
            sender.sendMessage("§c解決方法は approve または void を指定してください。");
            return;
        }
        if (loaderService == null) {
            sender.sendMessage("§cチャンクローダーサービスが利用できません。");
            return;
        }
        String resolverUuid =
                sender instanceof Player player ? player.getUniqueId().toString() : "CONSOLE";
        String claimIdText = claimId.get().toString();
        loaderService
                .getReturn(claimIdText)
                .thenCompose(
                        ret -> ret == null
                                ? java.util.concurrent.CompletableFuture.completedFuture(null)
                                : loaderService.getLoader(ret.loaderId()))
                .whenComplete(
                        (loader, ex) -> CommandSupport.runOnMain(
                                plugin,
                                () -> {
                                    if (ex != null || loader == null) {
                                        sender.sendMessage("§c解決に失敗しました (返却/ローダーが見つかりません)。");
                                        return;
                                    }
                                    // Approve mints a claimable return: refuse it while the physical
                                    // lodestone is observably still present (loaded chunk, main thread),
                                    // and refuse it when the chunk could not be checked at all — an
                                    // unchecked chunk is UNKNOWN, never recorded as absent (P2-2).
                                    // Otherwise the operator's explicit approve run is recorded as the
                                    // manual entity-absence confirmation in the service audit note.
                                    boolean physicallyPresent = false;
                                    boolean physicallyChecked = false;
                                    if (approve) {
                                        try {
                                            World worldRef = Bukkit.getWorld(loader.worldUuid());
                                            if (worldRef != null && worldRef.isChunkLoaded(loader.chunkX(), loader.chunkZ())) {
                                                physicallyChecked = true;
                                                physicallyPresent = worldRef.getBlockAt(
                                                                loader.blockX(), loader.blockY(), loader.blockZ())
                                                        .getType() == Material.LODESTONE;
                                            }
                                        } catch (Throwable ignored) {
                                            physicallyChecked = false;
                                            physicallyPresent = false;
                                        }
                                        if (!evaluateResolveApprovePhysical(physicallyChecked, physicallyPresent)) {
                                            if (physicallyPresent) {
                                                sender.sendMessage("§cローダーの実体がまだ存在するため approve できません。先に実体を撤去確認するか void を使ってください。");
                                            } else {
                                                sender.sendMessage("§cチャンク未ロードのためローダーの不存在を確認できません。approve はできません（チャンクを読み込んでから再試行するか void を使ってください）。");
                                            }
                                            return;
                                        }
                                    }
                                    String note = "manual resolve via /chunkloader resolve (" + decision + ")"
                                            + (approve
                                                    ? "; explicit-entity-absence-confirmed-by-operator"
                                                            + "; physicalChecked=" + physicallyChecked
                                                            + "; physicalPresent=false"
                                                    : "");
                                    loaderService
                                            .resolveLoaderAfterReview(
                                                    loader.loaderId(),
                                                    claimIdText,
                                                    approve ? "REMOVED" : "OUT_OF_FUEL",
                                                    approve ? "PENDING_CLAIM" : "VOIDED_MANUAL",
                                                    loader.runtimeGen(),
                                                    loader.checkpointSeq(),
                                                    resolverUuid,
                                                    note,
                                                    null,
                                                    approve,
                                                    System.currentTimeMillis())
                                            .whenComplete(
                                                    (resolved, resolveEx) -> CommandSupport.runOnMain(
                                                            plugin,
                                                            () -> {
                                                                if (resolveEx == null && Boolean.TRUE.equals(resolved)) {
                                                                    sender.sendMessage(
                                                                            approve
                                                                                    ? "§a隔離を解決しました (受取可能状態に戻しました)。"
                                                                                    : "§a隔離を解決しました (返却を無効化しローダーを再利用可能にしました)。");
                                                                } else {
                                                                    sender.sendMessage(
                                                                            "§c解決に失敗しました (REVIEW_REQUIRED 状態または approve 前提条件を満たしていません)。");
                                                                }
                                                            }));
                                }));
    }

    // ---- async store queries (writer thread via QolDatabase.call; never sync main-thread SQL) ----

    private java.util.concurrent.CompletableFuture<List<LoaderSummary>> listLoaders(UUID ownerUuid) {
        String owner = ownerUuid.toString();
        return database.call(
                conn -> {
                    List<LoaderSummary> rows = new ArrayList<>();
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "SELECT loader_id, status, remaining_ms, block_x, block_y, block_z, world_uuid"
                                            + " FROM chunk_loaders WHERE owner_uuid = ? AND status != 'REMOVED'"
                                            + " ORDER BY created_ms ASC")) {
                        ps.setString(1, owner);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                rows.add(
                                        new LoaderSummary(
                                                rs.getString(1), rs.getString(2), rs.getLong(3),
                                                rs.getInt(4), rs.getInt(5), rs.getInt(6), rs.getString(7)));
                            }
                        }
                    }
                    return List.copyOf(rows);
                });
    }

    private java.util.concurrent.CompletableFuture<List<ReturnSummary>> listReturns(
            UUID ownerUuid, List<String> statuses) {
        String owner = ownerUuid.toString();
        List<String> wanted = List.copyOf(Objects.requireNonNull(statuses, "statuses"));
        return database.call(
                conn -> {
                    List<ReturnSummary> rows = new ArrayList<>();
                    String placeholders = String.join(",", java.util.Collections.nCopies(wanted.size(), "?"));
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "SELECT claim_id, loader_id, status FROM pending_loader_returns"
                                            + " WHERE owner_uuid = ? AND status IN (" + placeholders + ")"
                                            + " ORDER BY created_ms ASC")) {
                        ps.setString(1, owner);
                        for (int i = 0; i < wanted.size(); i++) {
                            ps.setString(i + 2, wanted.get(i));
                        }
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                rows.add(new ReturnSummary(rs.getString(1), rs.getString(2), rs.getString(3)));
                            }
                        }
                    }
                    return List.copyOf(rows);
                });
    }

    // ---- tab completion ----

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> candidates = new ArrayList<>(List.of("list", "status", "claim"));
            if (CommandSupport.isAdminAllowed(sender)) {
                candidates.add("give");
                candidates.add("resolve");
            }
            return CommandSupport.filterCandidates(candidates, args[0]);
        }
        if (args.length == 2 && "give".equalsIgnoreCase(args[0])) {
            if (!CommandSupport.isAdminAllowed(sender)) {
                return List.of();
            }
            List<String> names = new ArrayList<>();
            try {
                for (Player online : Bukkit.getOnlinePlayers()) {
                    names.add(online.getName());
                }
            } catch (Throwable ignored) {
                // No server (unit tests): no synchronous player candidates.
            }
            return CommandSupport.filterCandidates(names, args[1]);
        }
        if (args.length == 3 && "give".equalsIgnoreCase(args[0])) {
            if (!CommandSupport.isAdminAllowed(sender)) {
                return List.of();
            }
            return CommandSupport.filterCandidates(List.of("1", "4", "16", "64"), args[2]);
        }
        if (args.length == 3 && "resolve".equalsIgnoreCase(args[0])) {
            if (!CommandSupport.isAdminAllowed(sender)) {
                return List.of();
            }
            return CommandSupport.filterCandidates(List.of("approve", "void"), args[2]);
        }
        // claim_id / loader ids need an async query; no synchronous candidates are offered.
        return List.of();
    }
}
