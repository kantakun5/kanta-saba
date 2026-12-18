package dev.fugu.combat;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.entitlement.MailboxItemPayloadVerifier;
import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentProvider;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.api.trader.TrainingDummyLedgerService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.CoreLocalState;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * B-238 trader-equipment catalog for the training dummy (trader {@code weapons}) plus the shared
 * two-step quote/commit orchestration used by {@code /combat dummy}, the chest GUI and the
 * Companion bridge. The provider itself is the catalog SPI registered in {@code ServicesManager};
 * purchases never call the villager bridge directly.
 *
 * <p>Ownership (案 A) is pre-checked asynchronously before a quote is requested: placed ledger
 * origins (this plugin's {@link TrainingDummyPlacementStore}) + live inventory origins + Core
 * {@code AVAILABLE} mail origins + non-terminal order origins must union to at most {@link
 * #MAX_DUMMIES_PER_PLAYER} distinct {@code originKey}s, with the backfill gate complete and no
 * pending transition. The coordinator re-checks the same union at Phase A/C; any unavailable
 * source fails closed here as well.
 */
public final class CombatEquipmentProvider implements TraderEquipmentProvider {
    public static final String PROVIDER_ID = "fugu-combat";
    public static final String TRADER_ID = "weapons";
    public static final String STABLE_KEY = "EQ:fugu-combat:training_dummy";
    public static final int MAX_DUMMIES_PER_PLAYER = TrainingDummyPlacementStore.MAX_DUMMIES_PER_PLAYER;

    /** Cached durable-quote snapshot used to bind the command/GUI confirm step. */
    public record DummyQuoteInfo(
            String quoteId,
            String playerUuid,
            long priceMinor,
            long catalogGeneration,
            long providerRegEpoch,
            long viewEpoch,
            long connectionEpoch,
            long expiresAtMs) {
        public boolean isExpiredAt(long nowMs) {
            return expiresAtMs > 0L && nowMs >= expiresAtMs;
        }
    }

    private final JavaPlugin plugin;
    private final CombatConfig config;
    private final TrainingDummyService dummyService;
    private final TrainingDummyPlacementStore placementStore;
    private final Map<String, DummyQuoteInfo> quotesById = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicLong> commandViewEpochs = new ConcurrentHashMap<>();
    /** Per-player in-flight guard for the admin free grant: at most one grant per player at a time. */
    private final Set<UUID> adminDummyGrantInFlight = ConcurrentHashMap.newKeySet();

    private volatile Function<Player, CompletableFuture<Boolean>> adminDummyOwnershipCheckOverride;
    private volatile BiFunction<CommandSender, Player, Boolean> adminDummyGiveOverride;

    public CombatEquipmentProvider(
            JavaPlugin plugin,
            CombatConfig config,
            TrainingDummyService dummyService,
            TrainingDummyPlacementStore placementStore) {
        this.plugin = plugin;
        this.config = config;
        this.dummyService = dummyService;
        this.placementStore = placementStore;
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public String traderId() {
        return TRADER_ID;
    }

    @Override
    public List<EquipmentOffer> catalogOffers() {
        if (config == null) {
            return List.of();
        }
        return catalogOffersFor(config.dummyPurchaseEnabled(), config.dummyPriceMinor());
    }

    /** Pure catalog builder for unit tests. */
    public static List<EquipmentOffer> catalogOffersFor(boolean purchaseEnabled, long priceMinor) {
        if (!purchaseEnabled
                || priceMinor < 1L
                || priceMinor > TraderEquipmentService.MAX_EQUIPMENT_PRICE_MINOR) {
            return List.of();
        }
        return List.of(
                new EquipmentOffer(
                        STABLE_KEY,
                        TRADER_ID,
                        PROVIDER_ID,
                        priceMinor,
                        1,
                        1,
                        "minecraft:armor_stand",
                        null,
                        false));
    }

    /**
     * Synchronous eligibility only (config gate). Ledger/backfill/ownership-union checks are
     * asynchronous and are performed by the coordinator (Phase A/C) and by {@link
     * #requestDummyQuote} before a quote is issued.
     */
    @Override
    public EligibilityResult checkEligibility(EligibilityRequest request) {
        if (request == null || !STABLE_KEY.equals(request.stableKey())) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.CONTRACT_VERSION_MISMATCH, "unknown dummy stableKey");
        }
        if (!request.optionArg().isEmpty()) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.OPTION_ARG_MISMATCH, "dummy optionArg must be empty");
        }
        if (config == null || !config.dummyPurchaseEnabled()) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.PURCHASES_DISABLED, "dummy sales are disabled");
        }
        return EligibilityResult.ok();
    }

    @Override
    public byte[] buildUnitItemBytes(BuildUnitItemRequest request) {
        if (request == null || !STABLE_KEY.equals(request.stableKey())) {
            throw new IllegalArgumentException("unknown dummy stableKey");
        }
        if (!request.optionArg().isEmpty()) {
            throw new IllegalArgumentException("dummy optionArg must be empty");
        }
        if (request.originIdOrEmpty() == null || request.originIdOrEmpty().isBlank()) {
            throw new IllegalArgumentException("dummy originId must not be blank");
        }
        if (dummyService == null) {
            throw new IllegalStateException("training dummy service is not available");
        }
        return dummyService.createEquipmentDummyItem(request.originIdOrEmpty()).serializeAsBytes();
    }

    public DummyQuoteInfo cachedQuote(String quoteId) {
        if (quoteId == null || quoteId.isBlank()) {
            return null;
        }
        DummyQuoteInfo info = quotesById.get(quoteId);
        if (info == null || info.isExpiredAt(System.currentTimeMillis())) {
            if (info != null) {
                quotesById.remove(quoteId, info);
            }
            return null;
        }
        return info;
    }

    /** Latest unexpired cached quote for the player (Companion snapshot supply). */
    public DummyQuoteInfo cachedQuoteForPlayer(UUID playerId) {
        if (playerId == null) {
            return null;
        }
        long now = System.currentTimeMillis();
        DummyQuoteInfo best = null;
        for (DummyQuoteInfo info : quotesById.values()) {
            if (info.isExpiredAt(now)) {
                continue;
            }
            if (!playerId.toString().equals(info.playerUuid())) {
                continue;
            }
            if (best == null || info.expiresAtMs() > best.expiresAtMs()) {
                best = info;
            }
        }
        return best;
    }

    /**
     * Core {@code AVAILABLE}-mail dummy origins (ownership union source 3). Completes exceptionally
     * when the verifier/control context is unavailable or the mail payload failed to decode, so
     * callers fail closed instead of treating the source as empty.
     */
    public CompletableFuture<Set<String>> fetchAvailableMailDummyOriginsAsync(UUID playerId) {
        if (playerId == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("playerId missing"));
        }
        MailboxItemPayloadVerifier verifier = mailboxVerifier();
        Optional<ControlContext> ctx = activeControlContext();
        if (verifier == null || ctx.isEmpty()) {
            return CompletableFuture.failedFuture(new IllegalStateException("mail verifier unavailable"));
        }
        CompletableFuture<MailboxItemPayloadVerifier.AvailableDummyOriginsResult> future;
        try {
            future =
                    verifier.inspectAvailableDummyOriginsAsync(
                            new PlayerId(playerId.toString()), ctx.get());
        } catch (RuntimeException ex) {
            return CompletableFuture.failedFuture(ex);
        }
        if (future == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("mail verifier returned no future"));
        }
        return future.thenApply(
                mail -> {
                    if (mail == null || mail.decodeFailed()) {
                        throw new IllegalStateException("mail origins unavailable");
                    }
                    return mail.activeOriginKeys() == null ? Set.of() : Set.copyOf(mail.activeOriginKeys());
                });
    }

    /** Non-terminal equipment-order dummy origins (ownership union source 4); fails closed when absent. */
    public CompletableFuture<Set<String>> fetchInFlightDummyOriginsAsync(UUID playerId) {
        if (playerId == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("playerId missing"));
        }
        TraderEquipmentService service = equipmentService();
        if (service == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("equipment service unavailable"));
        }
        CompletableFuture<Set<String>> future;
        try {
            future = service.listInFlightDummyOrderOriginKeysAsync(playerId);
        } catch (RuntimeException ex) {
            return CompletableFuture.failedFuture(ex);
        }
        if (future == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("equipment service returned no future"));
        }
        return future.thenApply(inFlight -> inFlight == null ? Set.of() : Set.copyOf(inFlight));
    }

    /**
     * 案A ownership-union capacity check for the admin free grant ({@code /combat admin dummy}):
     * placement-ledger origins + live inventory origins + Core {@code AVAILABLE} mail origins +
     * non-terminal order origins must union to at most {@link #MAX_DUMMIES_PER_PLAYER} including the
     * granted dummy. The backfill gate must be complete with no pending transition, and every source
     * must answer successfully; any unavailable source resolves to {@code false} (fail-closed).
     */
    public CompletableFuture<Boolean> isWithinDummyOwnershipLimitAsync(Player player) {
        if (player == null || placementStore == null) {
            return CompletableFuture.completedFuture(false);
        }
        UUID playerId = player.getUniqueId();
        Set<String> inventoryOrigins =
                dummyService == null ? Set.of() : dummyService.scanInventoryDummyOrigins(player);
        return placementStore
                .inspectPlacedDummyOriginsAsync(playerId)
                .thenCompose(
                        placed -> {
                            if (placed == null
                                    || !placed.backfillComplete()
                                    || placed.hasPendingTransition()) {
                                return CompletableFuture.completedFuture(false);
                            }
                            Set<String> union = new LinkedHashSet<>(placed.activeOriginKeys());
                            union.addAll(inventoryOrigins);
                            if (union.size() + 1 > MAX_DUMMIES_PER_PLAYER) {
                                return CompletableFuture.completedFuture(false);
                            }
                            return fetchAvailableMailDummyOriginsAsync(playerId)
                                    .thenCompose(
                                            mail -> {
                                                union.addAll(mail);
                                                if (union.size() + 1 > MAX_DUMMIES_PER_PLAYER) {
                                                    return CompletableFuture.completedFuture(false);
                                                }
                                                return fetchInFlightDummyOriginsAsync(playerId)
                                                        .thenApply(
                                                                inFlight -> {
                                                                    union.addAll(inFlight);
                                                                    return union.size() + 1
                                                                            <= MAX_DUMMIES_PER_PLAYER;
                                                                });
                                            });
                        })
                .exceptionally(err -> false);
    }

    /**
     * Admin free-grant gate ({@code /combat admin dummy}): the 案A union check runs first and the
     * grant only happens on the main thread when capacity remains; refusal never drops an item. A
     * per-player in-flight guard rejects concurrent duplicate grants for the same player until the
     * first grant's ownership check and main-thread delivery have fully completed.
     */
    public void grantAdminDummyIfWithinLimit(org.bukkit.command.CommandSender sender, Player target) {
        if (target == null || !target.isOnline()) {
            if (sender != null) {
                sender.sendMessage("§c配布先プレイヤーがオンラインではありません");
            }
            return;
        }
        if (target.getInventory().firstEmpty() == -1) {
            if (sender != null) {
                sender.sendMessage("§c" + target.getName() + " のインベントリに空きがないため配布できません");
            }
            return;
        }
        if (dummyService == null) {
            if (sender != null) {
                sender.sendMessage("§c訓練かかしサービスが利用できないため配布できません");
            }
            return;
        }
        UUID playerId = target.getUniqueId();
        if (!adminDummyGrantInFlight.add(playerId)) {
            if (sender != null) {
                sender.sendMessage("§e訓練かかしの配布処理が進行中です。完了をお待ちください");
            }
            return;
        }
        CompletableFuture<Boolean> withinLimit;
        try {
            withinLimit = checkAdminDummyOwnershipLimit(target);
        } catch (RuntimeException ex) {
            adminDummyGrantInFlight.remove(playerId);
            if (sender != null) {
                sender.sendMessage("§c所有上限（2体）に達しているか確認できないため配布できません");
            }
            return;
        }
        if (withinLimit == null) {
            adminDummyGrantInFlight.remove(playerId);
            if (sender != null) {
                sender.sendMessage("§c所有上限（2体）に達しているか確認できないため配布できません");
            }
            return;
        }
        withinLimit.whenComplete(
                (within, err) -> {
                    try {
                        runOnMain(
                                () -> {
                                    try {
                                        if (err != null || !Boolean.TRUE.equals(within)) {
                                            if (sender != null) {
                                                sender.sendMessage(
                                                        "§c所有上限（2体）に達しているか確認できないため配布できません");
                                            }
                                            return;
                                        }
                                        if (!target.isOnline()) {
                                            if (sender != null) {
                                                sender.sendMessage(
                                                        "§c配布先プレイヤーがオンラインではありません");
                                            }
                                            return;
                                        }
                                        if (target.getInventory().firstEmpty() == -1) {
                                            if (sender != null) {
                                                sender.sendMessage(
                                                        "§c"
                                                                + target.getName()
                                                                + " のインベントリに空きがないため配布できません");
                                            }
                                            return;
                                        }
                                        giveAdminDummy(sender, target);
                                    } finally {
                                        adminDummyGrantInFlight.remove(playerId);
                                    }
                                });
                    } catch (RuntimeException ex) {
                        adminDummyGrantInFlight.remove(playerId);
                        logWarning(
                                "admin dummy grant main-thread dispatch failed: " + ex.getMessage());
                    }
                });
    }

    /** Ownership-union check for the admin free grant; the test-seam override wins when set. */
    private CompletableFuture<Boolean> checkAdminDummyOwnershipLimit(Player target) {
        Function<Player, CompletableFuture<Boolean>> override = adminDummyOwnershipCheckOverride;
        return override != null ? override.apply(target) : isWithinDummyOwnershipLimitAsync(target);
    }

    private void giveAdminDummy(CommandSender sender, Player target) {
        BiFunction<CommandSender, Player, Boolean> override = adminDummyGiveOverride;
        if (override != null) {
            override.apply(sender, target);
            return;
        }
        dummyService.giveAdminDummyItem(sender, target);
    }

    /** Test seam: substitutes the async ownership-union check on the admin free-grant path. */
    void setAdminDummyOwnershipCheckForTest(
            Function<Player, CompletableFuture<Boolean>> check) {
        this.adminDummyOwnershipCheckOverride = check;
    }

    /** Test seam: substitutes the {@code giveAdminDummyItem} call on the admin free-grant path. */
    void setAdminDummyGiveForTest(BiFunction<CommandSender, Player, Boolean> give) {
        this.adminDummyGiveOverride = give;
    }

    /** Step 1 (command surface): issues a quote with a fresh per-player command view epoch. */
    public void requestDummyQuoteFromCommand(Player player) {
        if (player == null) {
            return;
        }
        long viewEpoch =
                commandViewEpochs.computeIfAbsent(player.getUniqueId(), k -> new AtomicLong(0L))
                        .incrementAndGet();
        requestDummyQuote(
                player,
                "command",
                viewEpoch,
                info ->
                        player.sendMessage(
                                "訓練かかしの見積を発行しました: "
                                        + (info.priceMinor() / 100L)
                                        + " C（見積ID: "
                                        + info.quoteId()
                                        + "）\n購入を確定するには /combat dummy confirm "
                                        + info.quoteId()
                                        + " を実行してください（60秒有効）。決済確定後は /fugu claim で受け取ります。"),
                error -> player.sendMessage(error));
    }

    /** Step 2 (command surface): commits the cached quote identified by {@code quoteId}. */
    public void confirmDummyQuoteFromCommand(Player player, String quoteId) {
        if (player == null) {
            return;
        }
        DummyQuoteInfo info = cachedQuote(quoteId);
        if (info == null) {
            player.sendMessage(
                    "見積が見つかりません（期限切れの可能性があります）。再度 /combat dummy で見積を取得してください");
            return;
        }
        if (!player.getUniqueId().toString().equals(info.playerUuid())) {
            player.sendMessage("この見積はあなたのものではありません");
            return;
        }
        confirmDummyPurchase(
                player,
                info.quoteId(),
                info.quoteId(),
                "command",
                info.priceMinor(),
                info.catalogGeneration(),
                info.viewEpoch(),
                result -> player.sendMessage(purchaseResultMessage(result)));
    }

    /**
     * Step 1: ownership-union pre-check (async, fail-closed) followed by durable quote issuance.
     * Callbacks are delivered on the main thread.
     */
    public void requestDummyQuote(
            Player player,
            String surfaceId,
            long viewEpoch,
            Consumer<DummyQuoteInfo> onQuote,
            Consumer<String> onError) {
        Objects.requireNonNull(onQuote, "onQuote");
        Objects.requireNonNull(onError, "onError");
        if (player == null) {
            onError.accept("SERVER_CONTRACT_UNSUPPORTED: プレイヤーが指定されていません");
            return;
        }
        if (!player.hasPermission("fugu.combat.use") || !player.hasPermission("fugu.villager.buy")) {
            onError.accept("PURCHASES_DISABLED: 購入権限がありません (fugu.combat.use / fugu.villager.buy)");
            return;
        }
        if (config == null || !config.dummyPurchaseEnabled()) {
            onError.accept("PURCHASES_DISABLED: 訓練かかしは現在販売されていません");
            return;
        }
        if (player.getInventory().firstEmpty() == -1) {
            onError.accept("インベントリに空きがありません（1枠以上空けてから購入してください）");
            return;
        }
        TraderEquipmentService service = equipmentService();
        if (service == null) {
            onError.accept("SERVER_CONTRACT_UNSUPPORTED: 共通購入サービスが利用できません");
            return;
        }
        Optional<ControlContext> ctx = activeControlContext();
        if (ctx.isEmpty()) {
            onError.accept("PURCHASES_DISABLED: Core制御情報が取得できません");
            return;
        }
        OptionalLong epoch = currentConnectionEpoch(player.getUniqueId());
        if (epoch.isEmpty()) {
            onError.accept("PRICE_OR_GENERATION_MISMATCH: 接続情報が取得できません");
            return;
        }
        if (placementStore == null) {
            onError.accept("INELIGIBLE_OWNERSHIP_LIMIT: 設置台帳が利用できません");
            return;
        }
        UUID playerId = player.getUniqueId();
        Set<String> inventoryOrigins =
                dummyService == null ? Set.of() : dummyService.scanInventoryDummyOrigins(player);
        String surface = surfaceId == null || surfaceId.isBlank() ? "combat" : surfaceId;
        long requestViewEpoch = viewEpoch;
        long connectionEpoch = epoch.getAsLong();
        ControlContext controlContext = ctx.get();

        CompletableFuture<TraderEquipmentService.EquipmentQuoteResult> chain =
                placementStore
                        .inspectPlacedDummyOriginsAsync(playerId)
                        .thenCompose(
                                placed -> {
                                    if (placed == null
                                            || !placed.backfillComplete()
                                            || placed.hasPendingTransition()) {
                                        return CompletableFuture.failedFuture(
                                                new IllegalStateException("ledger unavailable"));
                                    }
                                    Set<String> union = new LinkedHashSet<>(placed.activeOriginKeys());
                                    union.addAll(inventoryOrigins);
                                    if (union.size() + 1 > MAX_DUMMIES_PER_PLAYER) {
                                        return CompletableFuture.failedFuture(
                                                new IllegalStateException("ownership limit"));
                                    }
                                    MailboxItemPayloadVerifier verifier = mailboxVerifier();
                                    if (verifier == null) {
                                        return CompletableFuture.failedFuture(
                                                new IllegalStateException("mail verifier unavailable"));
                                    }
                                    return verifier
                                            .inspectAvailableDummyOriginsAsync(
                                                    new PlayerId(playerId.toString()), controlContext)
                                            .thenCompose(
                                                    mail -> {
                                                        if (mail == null || mail.decodeFailed()) {
                                                            return CompletableFuture.failedFuture(
                                                                    new IllegalStateException(
                                                                            "mail origins unavailable"));
                                                        }
                                                        union.addAll(mail.activeOriginKeys());
                                                        if (union.size() + 1 > MAX_DUMMIES_PER_PLAYER) {
                                                            return CompletableFuture.failedFuture(
                                                                    new IllegalStateException(
                                                                            "ownership limit"));
                                                        }
                                                        return service
                                                                .listInFlightDummyOrderOriginKeysAsync(playerId)
                                                                .thenApply(
                                                                        inFlight -> {
                                                                            if (inFlight != null) {
                                                                                union.addAll(inFlight);
                                                                            }
                                                                            if (union.size() + 1
                                                                                    > MAX_DUMMIES_PER_PLAYER) {
                                                                                throw new IllegalStateException(
                                                                                        "ownership limit");
                                                                            }
                                                                            return null;
                                                                        });
                                                    });
                                })
                        .thenCompose(
                                ignored -> {
                                    // Recompute the union bound with in-flight origins folded in by
                                    // re-reading the ledger snapshot is unnecessary: the coordinator
                                    // performs the authoritative Phase A union check. Here we only
                                    // require every async source to have answered successfully.
                                    try {
                                        return service.createEquipmentQuoteAsync(
                                                new TraderEquipmentService.EquipmentQuoteRequest(
                                                        playerId,
                                                        PROVIDER_ID,
                                                        STABLE_KEY,
                                                        "",
                                                        surface,
                                                        connectionEpoch,
                                                        requestViewEpoch,
                                                        controlContext));
                                    } catch (RuntimeException ex) {
                                        return CompletableFuture.failedFuture(ex);
                                    }
                                });
        chain.whenComplete(
                (result, err) ->
                        runOnMain(
                                () -> {
                                    if (err != null || result == null) {
                                        String message = ownershipErrorMessage(err);
                                        logWarning("dummy quote failed: " + rootMessage(err));
                                        onError.accept(message);
                                        return;
                                    }
                                    if (!result.ok()) {
                                        onError.accept(quoteRejectMessage(result.rejectReasonOrNull()));
                                        return;
                                    }
                                    if (result.quoteIdOrNull() == null
                                            || result.quoteIdOrNull().isBlank()) {
                                        onError.accept("SERVER_CONTRACT_UNSUPPORTED: 見積発行に失敗しました");
                                        return;
                                    }
                                    DummyQuoteInfo info =
                                            new DummyQuoteInfo(
                                                    result.quoteIdOrNull(),
                                                    playerId.toString(),
                                                    result.priceMinor(),
                                                    result.catalogGeneration(),
                                                    result.providerRegEpoch(),
                                                    result.viewEpoch(),
                                                    connectionEpoch,
                                                    parseExpiresAtMs(result.expiresAtUtcOrNull()));
                                    quotesById.put(info.quoteId(), info);
                                    Player online = Bukkit.getPlayer(playerId);
                                    if (online != null && online.isOnline()) {
                                        onQuote.accept(info);
                                    }
                                }));
    }

    /** Step 2: commits a previously issued quote through the common equipment order service. */
    public void confirmDummyPurchase(
            Player player,
            String quoteId,
            String orderOpId,
            String surfaceId,
            long expectedPriceMinor,
            long catalogGeneration,
            long viewEpoch,
            Consumer<TraderEquipmentService.EquipmentPurchaseResult> onDone) {
        Objects.requireNonNull(onDone, "onDone");
        if (quoteId == null || quoteId.isBlank()) {
            onDone.accept(
                    TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            EquipmentRejectReason.QUOTE_REQUIRED_OR_EXPIRED,
                            "QUOTE_REQUIRED_OR_EXPIRED"));
            return;
        }
        if (player == null
                || !player.hasPermission("fugu.combat.use")
                || !player.hasPermission("fugu.villager.buy")) {
            onDone.accept(
                    TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            EquipmentRejectReason.PURCHASES_DISABLED, "PURCHASES_DISABLED"));
            return;
        }
        if (player.getInventory().firstEmpty() == -1) {
            onDone.accept(
                    TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            EquipmentRejectReason.INELIGIBLE_OWNERSHIP_LIMIT, "NO_INVENTORY_SPACE"));
            return;
        }
        TraderEquipmentService service = equipmentService();
        if (service == null) {
            onDone.accept(
                    TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED,
                            "SERVER_CONTRACT_UNSUPPORTED"));
            return;
        }
        Optional<ControlContext> ctx = activeControlContext();
        if (ctx.isEmpty()) {
            onDone.accept(
                    TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            EquipmentRejectReason.PURCHASES_DISABLED, "PURCHASES_DISABLED"));
            return;
        }
        OptionalLong epoch = currentConnectionEpoch(player.getUniqueId());
        if (epoch.isEmpty()) {
            onDone.accept(
                    TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH,
                            "PRICE_OR_GENERATION_MISMATCH"));
            return;
        }
        String stableOrderOpId =
                orderOpId == null || orderOpId.isBlank() ? quoteId.trim() : orderOpId.trim();
        CompletableFuture<TraderEquipmentService.EquipmentPurchaseResult> future;
        try {
            future =
                    service.commitEquipmentPurchaseAsync(
                            new TraderEquipmentService.EquipmentPurchaseRequest(
                                    player.getUniqueId(),
                                    quoteId.trim(),
                                    stableOrderOpId,
                                    "",
                                    surfaceId == null || surfaceId.isBlank() ? "combat" : surfaceId,
                                    expectedPriceMinor,
                                    catalogGeneration,
                                    viewEpoch,
                                    epoch.getAsLong(),
                                    ctx.get()));
        } catch (RuntimeException ex) {
            logWarning("dummy purchase commit failed: " + ex.getMessage());
            onDone.accept(
                    TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "RECONCILING"));
            return;
        }
        if (future == null) {
            onDone.accept(
                    TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "RECONCILING"));
            return;
        }
        future.whenComplete(
                (result, err) ->
                        runOnMain(
                                () -> {
                                    if (err != null || result == null) {
                                        logWarning(
                                                "dummy purchase outcome unknown: "
                                                        + (err == null ? "null result" : err.getMessage()));
                                        onDone.accept(
                                                TraderEquipmentService.EquipmentPurchaseResult.rejected(
                                                        EquipmentRejectReason.EXISTING_ORDER_CONFLICT,
                                                        "RECONCILING"));
                                        return;
                                    }
                                    onDone.accept(result);
                                }));
    }

    static String quoteRejectMessage(EquipmentRejectReason reason) {
        if (reason == null) {
            return "SERVER_CONTRACT_UNSUPPORTED: 見積を発行できませんでした";
        }
        String detail =
                switch (reason) {
                    case TRADER_LOCKED -> "武器屋ガルドが未解放です（対面で解放してください）";
                    case PURCHASES_DISABLED -> "現在購入できません";
                    case OPTION_ARG_MISMATCH -> "指定が不正です";
                    case INELIGIBLE_OWNERSHIP_LIMIT -> "所有上限（2体）に達しています";
                    case INSUFFICIENT_FUNDS -> "残高が不足しています";
                    case QUOTE_REQUIRED_OR_EXPIRED -> "見積が期限切れです。再度見積を取得してください";
                    case PRICE_OR_GENERATION_MISMATCH -> "価格・世代情報が一致しません。再度見積を取得してください";
                    case EXISTING_ORDER_CONFLICT -> "既存の注文と競合しています";
                    default -> "購入できません";
                };
        return reason.name() + ": " + detail;
    }

    static String purchaseResultMessage(TraderEquipmentService.EquipmentPurchaseResult result) {
        if (result == null) {
            return "SERVER_CONTRACT_UNSUPPORTED: 購入結果を確認できませんでした";
        }
        if (result.ok()) {
            return "訓練かかしの決済が確定しました（注文ID: "
                    + result.orderIdOrNull()
                    + " / 郵便ID: "
                    + result.entitlementIdOrNull()
                    + "）。/fugu claim で受け取ってください";
        }
        return quoteRejectMessage(result.rejectReasonOrNull())
                + (result.outcomeCode() == null ? "" : " [" + result.outcomeCode() + "]");
    }

    private static String ownershipErrorMessage(Throwable err) {
        String root = rootMessage(err);
        if (root != null && root.contains("ownership limit")) {
            return "INELIGIBLE_OWNERSHIP_LIMIT: 所有上限（2体）に達しています";
        }
        if (root != null && root.contains("ledger unavailable")) {
            return "INELIGIBLE_OWNERSHIP_LIMIT: 設置台帳の確認が完了していません（バックフィル未完了または保留中）";
        }
        return "SERVER_CONTRACT_UNSUPPORTED: 所有数の確認に失敗しました";
    }

    private static String rootMessage(Throwable err) {
        Throwable current = err;
        while (current != null && current.getCause() != null) {
            current = current.getCause();
        }
        return current == null ? null : current.getMessage();
    }

    private TraderEquipmentService equipmentService() {
        return loadService(TraderEquipmentService.class);
    }

    private MailboxItemPayloadVerifier mailboxVerifier() {
        return loadService(MailboxItemPayloadVerifier.class);
    }

    private <T> T loadService(Class<T> type) {
        try {
            RegisteredServiceProvider<T> rsp = Bukkit.getServicesManager().getRegistration(type);
            return rsp == null ? null : rsp.getProvider();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private Optional<ControlContext> activeControlContext() {
        ControlPlaneService control = loadService(ControlPlaneService.class);
        if (control == null) {
            return Optional.empty();
        }
        try {
            ControlPlaneService.StatusResult status = control.status();
            if (status == null
                    || status.errorCode() != FuguErrorCode.OK
                    || status.localState() != CoreLocalState.ACTIVE
                    || status.adoptedContext() == null
                    || status.adoptedContext().isEmpty()) {
                return Optional.empty();
            }
            return status.adoptedContext();
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    private OptionalLong currentConnectionEpoch(UUID playerId) {
        OperationAuthorizationService auth = loadService(OperationAuthorizationService.class);
        if (auth == null || playerId == null) {
            return OptionalLong.empty();
        }
        try {
            OptionalLong epoch = auth.currentConnectionEpoch(playerId);
            return epoch == null ? OptionalLong.empty() : epoch;
        } catch (RuntimeException ex) {
            return OptionalLong.empty();
        }
    }

    private void runOnMain(Runnable task) {
        try {
            if (plugin != null && Bukkit.isPrimaryThread()) {
                task.run();
                return;
            }
            if (plugin != null && plugin.isEnabled()) {
                plugin.getServer().getScheduler().runTask(plugin, task);
                return;
            }
        } catch (RuntimeException ignored) {
            // Fall through to a direct run below (unit-test / shutdown contexts).
        }
        task.run();
    }

    private void logWarning(String message) {
        if (plugin != null) {
            plugin.getLogger().warning(message);
        }
    }

    private static long parseExpiresAtMs(String expiresAtUtcOrNull) {
        if (expiresAtUtcOrNull == null || expiresAtUtcOrNull.isBlank()) {
            return System.currentTimeMillis() + 60_000L;
        }
        try {
            return Instant.parse(expiresAtUtcOrNull).toEpochMilli();
        } catch (RuntimeException ex) {
            return System.currentTimeMillis() + 60_000L;
        }
    }
}
