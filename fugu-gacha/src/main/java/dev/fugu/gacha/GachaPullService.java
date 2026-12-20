package dev.fugu.gacha;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/** Coin / ticket pull: D-028 level + D-027 reel + D-031 prize. */
public final class GachaPullService implements GachaTicketShopService {
    public static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
    public static final long TICKET_SHOP_COST_MINOR = 10_000L;
    public static final int TICKET_SHOP_DAILY_CAP = 5;
    public static final int MAX_MULTI_OPEN = 10;
    public static final List<GachaTicketItems.Rarity> RARITY_LADDER =
            List.of(
                    GachaTicketItems.Rarity.DIRT,
                    GachaTicketItems.Rarity.POTETO,
                    GachaTicketItems.Rarity.COMMON,
                    GachaTicketItems.Rarity.UNCOMMON,
                    GachaTicketItems.Rarity.RARE,
                    GachaTicketItems.Rarity.EPIC,
                    GachaTicketItems.Rarity.ULTIMATE,
                    GachaTicketItems.Rarity.LEGENDARY,
                    GachaTicketItems.Rarity.GODLIKE,
                    GachaTicketItems.Rarity.MORIMORI,
                    GachaTicketItems.Rarity.GOKUJO);
    static final AccountId SINK_ACCOUNT = new AccountId("system:sink");
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    public record BatchPullResult(
            boolean success,
            String notice,
            GachaTicketItems.Rarity rarity,
            int requestedCount,
            int openedCount,
            String showcaseTier,
            boolean fakeoutUpgrade,
            boolean pityTriggered,
            boolean freeSpinTriggered,
            List<String> reelStripMaterials,
            List<GachaWireCodec.PullOutcome> outcomes) {
        public BatchPullResult {
            notice = notice == null ? "" : notice;
            showcaseTier = showcaseTier == null || showcaseTier.isBlank() ? "COMMON" : showcaseTier;
            reelStripMaterials =
                    reelStripMaterials == null ? List.of() : List.copyOf(reelStripMaterials);
            outcomes = outcomes == null ? List.of() : List.copyOf(outcomes);
        }

        public static BatchPullResult failure(GachaTicketItems.Rarity rarity, String notice) {
            return new BatchPullResult(
                    false,
                    notice == null ? "" : notice,
                    rarity,
                    0,
                    0,
                    "COMMON",
                    false,
                    false,
                    false,
                    List.of(),
                    List.of());
        }
    }

    private record GokujoResolution(
            boolean hit, String prizeLabel, String claimId, String prizeId) {}

    /** Durable companion request context: the PENDING ledger row is created in the business TX. */
    public record CompanionTxContext(
            String requestId, long connectionEpoch, long screenGen, String actionType,
            String requestFingerprint, boolean newClient) {}

    private record QueuedDelivery(String deliveryId, CompanionTxContext companion) {}

    private record PreparedSession(
            GachaSessionStore.Session session, RolledPrize rolled, int newStreak,
            String paymentAttemptId, String consumptionAttemptId) {}

    private record BatchRoll(
            java.util.List<RolledPrize> rolls,
            RolledPrize freeChild,
            java.util.Map<String, Integer> pityStreakByRarity) {}

    private final JavaPlugin plugin;
    private final CurrencyId currencyId;
    private final GachaLevelBands bands;
    private final GachaPityStore pity;
    private final GachaPrizePool prizes;
    private final GachaPendingStore pending;
    private final GachaTicketShopStore shop;
    private final GachaSessionStore sessions;
    private final GachaRerollCosts rerollCosts;
    /** B-279 D-8 (EC397): config-validated free-spin chance; every call site reads this value. */
    private final double freeSpinChancePercentValidated;
    private final GokujoPrizePool gokujoPrizes;
    private final GokujoWinStore gokujoWins;
    private final PurchaseGuard ticketPurchases = new PurchaseGuard();
    private final GachaPlayerGate playerGate = new GachaPlayerGate();
    private volatile GachaLedgerDb ledgerDb;
    private volatile LoginEpochRegistry loginEpochs;
    private final NamespacedKey ledgerMarkerKey;
    private final Set<TrackedOp> inFlightOps = ConcurrentHashMap.newKeySet();
    private final DeliveryDispatchQueue<QueuedDelivery> deliveryDispatchQueue =
            new DeliveryDispatchQueue<>();
    private final ExecutorService shutdownMailExecutor =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "fugu-gacha-mail");
                        t.setDaemon(true);
                        return t;
                    });
    private GachaReelGui reelGui;

    public GachaPullService(JavaPlugin plugin) {
        this.plugin = plugin;
        this.ledgerMarkerKey = new NamespacedKey(plugin, "last_ledger_op_id");
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
        this.bands = GachaLevelBands.fromConfig(plugin.getConfig());
        this.pity =
                new GachaPityStore(
                        plugin.getDataFolder(),
                        plugin.getLogger(),
                        plugin.getConfig()
                                .getInt("pity-threshold", GachaLevelBands.DEFAULT_PITY_THRESHOLD));
        this.prizes = GachaPrizePool.createDefault();
        this.pending = new GachaPendingStore(plugin.getDataFolder(), plugin.getLogger());
        this.shop = new GachaTicketShopStore(plugin.getDataFolder(), plugin.getLogger());
        this.sessions = new GachaSessionStore(plugin.getDataFolder(), plugin.getLogger());
        this.rerollCosts = GachaRerollCosts.fromConfig(plugin.getConfig());
        this.freeSpinChancePercentValidated = validatedFreeSpinChancePercent(plugin);
        this.gokujoPrizes = GokujoPrizePool.fromConfig(plugin.getConfig());
        this.gokujoWins = new GokujoWinStore(plugin.getDataFolder(), plugin.getLogger());
        plugin.getLogger()
                .info(
                        "gacha prize pool items="
                                + prizes.itemCount()
                                + " enchants="
                                + prizes.enchantCount()
                                + " sessions="
                                + sessions.size()
                                + " gokujoWin%="
                                + gokujoPrizes.winChancePercent());
    }

    /**
     * B-279 D-8 (EC397): {@code free-spin-chance-percent} must be a finite number in [0,100].
     * Present-but-non-numeric or out-of-range values fail construction (S2 catches this in
     * onEnable and disables fail-closed).
     */
    private static double validatedFreeSpinChancePercent(JavaPlugin plugin) {
        return validateFreeSpinChancePercent(plugin.getConfig().get("free-spin-chance-percent"));
    }

    /**
     * B-279 Fix-1 (A-06): pure form of the EC397 boundary check (raw config value in, validated
     * percent out) so the 0/100/NaN/Infinity/out-of-range cases are unit-testable without a
     * plugin instance. Package-private for tests.
     */
    static double validateFreeSpinChancePercent(Object raw) {
        double value;
        if (raw == null) {
            value = 3.0;
        } else if (raw instanceof Number number) {
            value = number.doubleValue();
        } else {
            throw new IllegalArgumentException(
                    "free-spin-chance-percent must be numeric: " + raw);
        }
        if (!Double.isFinite(value) || value < 0.0 || value > 100.0) {
            throw new IllegalArgumentException(
                    "free-spin-chance-percent must be a finite value in [0,100]: " + value);
        }
        return value;
    }

    public List<String> itemIds() {
        return prizes.itemIds();
    }

    public void setReelGui(GachaReelGui reelGui) {
        this.reelGui = reelGui;
    }

    /** B-248: bind the authoritative ledger + common login-epoch registry (Wave 1 wiring). */
    public void bindLedger(GachaLedgerDb ledger, LoginEpochRegistry epochs) {
        this.ledgerDb = ledger;
        this.loginEpochs = epochs;
        if (ledger != null) {
            pity.bindLedger(ledger);
            shop.bindLedger(ledger);
            sessions.bindLedger(ledger);
            gokujoWins.bindLedger(ledger);
        }
    }

    public boolean ledgerBacked() {
        return ledgerDb != null && ledgerDb.isOpen() && !ledgerDb.isFailClosed();
    }

    public GachaLedgerDb ledgerDb() {
        return ledgerDb;
    }

    private boolean hasBlockingPayment(UUID playerId) {
        return ledgerBacked() && ledgerDb.hasNonTerminalPayment(playerId);
    }

    private boolean hasUnresolvedConsumption(UUID playerId) {
        return ledgerBacked() && ledgerDb.hasUnresolvedTicketConsumption(playerId);
    }

    /**
     * Write-Ahead payment reservation (design contract 3). Returns the attempt id, or {@code
     * null} when the ledger is not bound (legacy path). Zero-cost amounts are recorded directly as
     * {@code FULFILLED_ZERO_COST} and MUST NOT call Core (caller checks {@link
     * GachaPaymentPolicy#isZeroCost}). Throws when the write-ahead commit fails or the player has
     * a blocking non-terminal payment — callers must not call Core in that case.
     */
    private String beginPaymentLedger(
            UUID playerId,
            String actionKind,
            long amountMinor,
            String periodId,
            int ticketQty,
            int unitPriceMinor,
            String sessionId,
            long sessionVersion,
            String chargeIdemKey,
            ControlContext ctx) {
        return beginPaymentLedger(
                playerId, actionKind, amountMinor, periodId, ticketQty, unitPriceMinor, sessionId,
                sessionVersion, chargeIdemKey, ctx, null, chargeIdemKey);
    }

    /**
     * Write-Ahead payment reservation (design contract 3). With a companion context the {@code
     * companion_request_ledger} PENDING row is inserted in the SAME transaction. Throws when the
     * ledger is unavailable/fail-closed or the COMMIT fails — callers must not call Core then.
     */
    private String beginPaymentLedger(
            UUID playerId,
            String actionKind,
            long amountMinor,
            String periodId,
            int ticketQty,
            int unitPriceMinor,
            String sessionId,
            long sessionVersion,
            String chargeIdemKey,
            ControlContext ctx,
            CompanionTxContext companion,
            String companionTarget) {
        if (!ledgerBacked()) {
            throw new IllegalStateException("gacha ledger unavailable (fail-closed)");
        }
        if (hasBlockingPayment(playerId)) {
            throw new IllegalStateException("non-terminal payment exists for player " + playerId);
        }
        String attemptId = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        boolean zero = GachaPaymentPolicy.isZeroCost(amountMinor);
        GachaLedgerDb.PaymentAttemptRow row =
                buildPaymentAttemptRow(
                        attemptId, playerId, actionKind, amountMinor, periodId, ticketQty,
                        unitPriceMinor, sessionId, sessionVersion, chargeIdemKey, ctx, zero, now);
        GachaLedgerDb.CompanionRequestRow companionRow =
                buildCompanionPendingRow(playerId, companion, companionTarget, now);
        ledgerDb.inTransaction(
                conn -> {
                    GachaLedgerDb.insertPaymentLocked(conn, row);
                    if (companionRow != null) {
                        GachaLedgerDb.insertCompanionPendingLocked(conn, companionRow);
                    }
                    return null;
                });
        return attemptId;
    }

    private GachaLedgerDb.PaymentAttemptRow buildPaymentAttemptRow(
            String attemptId, UUID playerId, String actionKind, long amountMinor, String periodId,
            int ticketQty, int unitPriceMinor, String sessionId, long sessionVersion,
            String chargeIdemKey, ControlContext ctx, boolean zero, long now) {
        String reason = GachaPaymentPolicy.chargeReason(actionKind);
        String currency = currencyId.value();
        String fingerprint =
                GachaPaymentPolicy.businessFingerprint(
                        attemptId, playerId.toString(), actionKind, periodId, ticketQty,
                        unitPriceMinor, sessionId, sessionVersion);
        return new GachaLedgerDb.PaymentAttemptRow(
                attemptId, playerId.toString(), actionKind, currency, amountMinor,
                periodId, ticketQty, unitPriceMinor, sessionId,
                sessionId == null ? null : sessionVersion, fingerprint,
                chargeIdemKey, reason,
                zero ? "" : GachaPaymentPolicy.chargePayloadHash(
                        chargeIdemKey, playerId.toString(), currency, amountMinor, reason),
                zero ? 0L : ctx.controlEpoch(),
                zero ? "[]" : GachaPaymentPolicy.chargeExpectedLegsJson(playerId.toString(), amountMinor),
                null, null, null, null,
                null, null, null, null, null, null, null, null, null,
                zero ? GachaPaymentPolicy.STATE_FULFILLED_ZERO_COST
                        : GachaPaymentPolicy.STATE_PENDING_CHARGE,
                now, now);
    }

    private GachaLedgerDb.CompanionRequestRow buildCompanionPendingRow(
            UUID playerId, CompanionTxContext companion, String companionTarget, long now) {
        if (companion == null || companion.requestId() == null
                || !GachaWireCodec.isValidRequestId(companion.requestId())) {
            return null;
        }
        return new GachaLedgerDb.CompanionRequestRow(
                playerId.toString(), companion.requestId(),
                companion.connectionEpoch(), companion.screenGen(),
                companion.actionType(),
                companion.requestFingerprint() == null ? "" : companion.requestFingerprint(),
                companionTarget, "PENDING", "", now, now);
    }

    /** Prototype of a zero-cost payment (row + companion PENDING) not yet persisted. */
    private record ZeroCostPayment(
            GachaLedgerDb.PaymentAttemptRow payment,
            GachaLedgerDb.CompanionRequestRow companion) {
        String attemptId() {
            return payment.attemptId();
        }
    }

    /** Strategy for committing a prepared {@link GachaLedgerDb.PaymentFulfillment}. */
    @FunctionalInterface
    private interface PaymentFulfiller {
        boolean fulfill(GachaLedgerDb.PaymentFulfillment fulfillment);
    }

    /**
     * Prepares (but does not persist) a zero-cost payment prototype. The caller prepares its
     * business rows purely against {@link ZeroCostPayment#attemptId()} and then commits payment +
     * companion PENDING + business rows + ack OK in ONE SQLite TX via
     * {@link GachaLedgerDb#insertZeroCostPaymentTx} (design 3.1; no TX1/TX2 split).
     */
    private ZeroCostPayment prepareZeroCostPayment(
            UUID playerId,
            String actionKind,
            long amountMinor,
            String periodId,
            int ticketQty,
            int unitPriceMinor,
            String sessionId,
            long sessionVersion,
            String chargeIdemKey,
            ControlContext ctx,
            CompanionTxContext companion,
            String companionTarget) {
        if (!ledgerBacked()) {
            throw new IllegalStateException("gacha ledger unavailable (fail-closed)");
        }
        if (hasBlockingPayment(playerId)) {
            throw new IllegalStateException("non-terminal payment exists for player " + playerId);
        }
        String attemptId = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        GachaLedgerDb.PaymentAttemptRow row =
                buildPaymentAttemptRow(
                        attemptId, playerId, actionKind, amountMinor, periodId, ticketQty,
                        unitPriceMinor, sessionId, sessionVersion, chargeIdemKey, ctx, true, now);
        return new ZeroCostPayment(
                row, buildCompanionPendingRow(playerId, companion, companionTarget, now));
    }

    private boolean fulfillZeroCostPaymentLedger(
            ZeroCostPayment zeroCost, GachaLedgerDb.PaymentFulfillment fulfillment) {
        if (!ledgerBacked()) {
            return false;
        }
        try {
            return ledgerDb.insertZeroCostPaymentTx(
                    zeroCost.payment(), zeroCost.companion(), fulfillment);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "zero-cost fulfillment TX failed", ex);
            return false;
        }
    }

    /**
     * Classifies a Core charge result and records the transition plus projection columns in one
     * TX. Returns true only for a strictly confirmed charge.
     */
    private boolean confirmPaymentLedger(
            String attemptId, CurrencyService.PostingResult result, Throwable err) {
        if (attemptId == null) {
            return isSinkChargeOk(result, err);
        }
        String state =
                GachaPaymentPolicy.classifyCharge(
                        err != null,
                        result == null || result.errorCode() == null ? "" : result.errorCode().name(),
                        result != null && result.replay(),
                        result == null ? null : result.status().map(Enum::name).orElse(null),
                        result != null && result.operationId().isPresent());
        String opId =
                result == null
                        ? null
                        : result.operationId()
                                .map((dev.fugu.contracts.ids.OperationId op) -> op.value())
                                .orElse(null);
        String status = result == null ? null : result.status().map(Enum::name).orElse(null);
        String evidence =
                "{\"errorCode\":\""
                        + (result == null || result.errorCode() == null ? "" : result.errorCode().name())
                        + "\",\"exception\":"
                        + (err == null ? "null" : "\"" + err.getClass().getSimpleName() + "\"")
                        + "}";
        ledgerDb.recordChargeResult(
                attemptId, state, opId, status, result != null && result.operationId().isPresent()
                        ? result.replay()
                        : null,
                evidence);
        return GachaPaymentPolicy.STATE_CHARGE_CONFIRMED_PENDING_FULFILL.equals(state);
    }

    private boolean fulfillPaymentLedger(GachaLedgerDb.PaymentFulfillment fulfillment) {
        if (!ledgerBacked()) {
            return false;
        }
        try {
            return ledgerDb.fulfillPaymentAttemptTx(fulfillment);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "payment fulfillment TX failed", ex);
            return false;
        }
    }

    /** Automatic refund compensation after a confirmed charge whose business fulfillment failed. */
    private void refundCompensate(String attemptId, String reason) {
        if (attemptId == null || !ledgerBacked()) {
            return;
        }
        try {
            GachaLedgerDb.PaymentAttemptRow row =
                    ledgerDb.getPaymentAttempt(attemptId).orElse(null);
            if (row == null
                    || !GachaPaymentPolicy.STATE_CHARGE_CONFIRMED_PENDING_FULFILL.equals(row.state())) {
                return;
            }
            String refundIdem = "gacha-refund:" + UUID.randomUUID();
            String refundHash =
                    GachaPaymentPolicy.refundPayloadHash(
                            refundIdem, row.playerUuid(), row.currencyId(), row.amountMinor(),
                            GachaPaymentPolicy.REASON_REFUND);
            Long epoch = null;
            try {
                var controlRsp =
                        Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
                if (controlRsp != null
                        && controlRsp.getProvider().status().errorCode() == FuguErrorCode.OK
                        && controlRsp.getProvider().status().adoptedContext().isPresent()) {
                    epoch = controlRsp.getProvider().status().adoptedContext().get().controlEpoch();
                }
            } catch (RuntimeException ignored) {
                // epoch stays null; dispatch below will freeze unknown if Core is unreachable
            }
            long seq =
                    ledgerDb.reserveRefundTx(
                            attemptId, refundIdem, refundHash, epoch, ledgerDb.currentBootGeneration(),
                            "system", reason == null ? "fulfillment failed" : reason);
            if (seq < 0) {
                plugin.getLogger().severe("refund compensation reserve rejected attempt=" + attemptId);
                return;
            }
            dispatchRefundCore(attemptId, seq, refundIdem, row, ledgerDb.currentBootGeneration());
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "refund compensation failed attempt=" + attemptId, ex);
        }
    }

    private void dispatchRefundCore(
            String attemptId, long seq, String refundIdem, GachaLedgerDb.PaymentAttemptRow row,
            long bootGen) {
        String unknownState = GachaPaymentPolicy.STATE_REFUND_UNKNOWN_FROZEN;
        try {
            var currencyRsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            var controlRsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (currencyRsp == null || controlRsp == null) {
                ledgerDb.recordRefundResultTx(
                        attemptId, seq, unknownState, null, "CORE_UNAVAILABLE", false,
                        "{\"dispatch\":\"core-unavailable\"}", bootGen);
                return;
            }
            var status = controlRsp.getProvider().status();
            if (status.errorCode() != FuguErrorCode.OK || status.adoptedContext().isEmpty()) {
                ledgerDb.recordRefundResultTx(
                        attemptId, seq, unknownState, null, "CORE_UNAVAILABLE", false,
                        "{\"dispatch\":\"control-inactive\"}", bootGen);
                return;
            }
            var ctx = status.adoptedContext().get();
            var currency = new CurrencyId(row.currencyId());
            currencyRsp
                    .getProvider()
                    .postSourceRewardAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(refundIdem),
                                    new PlayerId(row.playerUuid()),
                                    new AccountId("system:source"),
                                    Money.ofMinor(currency, row.amountMinor()),
                                    ctx,
                                    GachaPaymentPolicy.REASON_REFUND))
                    .whenComplete(
                            (result, err) -> {
                                String classified =
                                        GachaPaymentPolicy.classifyRefund(
                                                err != null,
                                                result == null || result.errorCode() == null
                                                        ? ""
                                                        : result.errorCode().name(),
                                                result != null && result.replay(),
                                                result == null ? null
                                                        : result.status().map(Enum::name).orElse(null),
                                                result != null && result.operationId().isPresent());
                                ledgerDb.recordRefundResultTx(
                                        attemptId, seq, classified,
                                        result == null ? null
                                                : result.operationId()
                                                        .map(dev.fugu.contracts.ids.OperationId::value)
                                                        .orElse(null),
                                        result == null || result.errorCode() == null
                                                ? ""
                                                : result.errorCode().name(),
                                        result != null && result.replay(),
                                        "{\"source\":\"refund-compensation\"}", bootGen);
                            });
        } catch (RuntimeException ex) {
            try {
                ledgerDb.recordRefundResultTx(
                        attemptId, seq, unknownState, null, "DISPATCH_EXCEPTION", false,
                        "{\"exception\":\"" + ex.getClass().getSimpleName() + "\"}", bootGen);
            } catch (RuntimeException ignored) {
                // stays REFUND_PENDING for startup freezing; never auto-retried
            }
        }
    }

    /**
     * Physical-ticket consumption proof (design contract 1.2): RESERVED commit first, then
     * main-thread pre-mutation recheck (loginEpoch + beforeMem fingerprint), consume + marker +
     * {@code saveData()}, then off-thread {@code .dat} verification. Pre-mutation recheck failure
     * aborts without freezing ({@code NOT_CONSUMED_RECHECK_FAILED}); any post-mutation mismatch
     * freezes ({@code CONSUMPTION_UNKNOWN_FROZEN}) and {@code onVerified} never runs.
     */
    private void consumeTicketWithProof(
            Player player,
            int requestedCount,
            GachaTicketItems.Rarity rarity,
            String pullMode,
            String attemptId,
            CompanionTxContext companion,
            java.util.function.IntConsumer onVerified,
            Runnable onFailure) {
        UUID playerId = player.getUniqueId();
        String marker = attemptId + ":consume";
        long epoch = loginEpochs == null ? 0L : loginEpochs.currentEpoch(playerId);
        List<String> before =
                SlotFingerprintSpec.slotFingerprints(player.getInventory().getStorageContents());
        String beforeJson = String.join("\n", before);
        long now = System.currentTimeMillis();
        GachaLedgerDb.TicketConsumptionRow reserve =
                new GachaLedgerDb.TicketConsumptionRow(
                        attemptId, playerId.toString(), pullMode, rarity.name(), requestedCount, 0,
                        beforeJson, null, marker, null, null, 0L, "RESERVED", now, now);
        Runnable fail = () -> {
            if (onFailure != null) {
                onFailure.run();
            }
        };
        try {
            ledgerDb.inTransaction(
                    conn -> {
                        GachaLedgerDb.insertTicketConsumptionReservedLocked(conn, reserve);
                        if (companion != null && companion.requestId() != null
                                && GachaWireCodec.isValidRequestId(companion.requestId())) {
                            GachaLedgerDb.insertCompanionPendingLocked(
                                    conn,
                                    new GachaLedgerDb.CompanionRequestRow(
                                            playerId.toString(), companion.requestId(),
                                            companion.connectionEpoch(), companion.screenGen(),
                                            companion.actionType(),
                                            companion.requestFingerprint() == null
                                                    ? ""
                                                    : companion.requestFingerprint(),
                                            attemptId, "PENDING", "", now, now));
                        }
                        return null;
                    });
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "ticket consumption RESERVED failed", ex);
            runOnMain(
                    () -> {
                        Player pp = Bukkit.getPlayer(playerId);
                        if (pp != null && pp.isOnline()) {
                            pp.sendMessage("ガチャチケットの消費に失敗しました（台帳予約エラー）");
                        }
                        fail.run();
                    });
            return;
        }
        runOnMain(
                () -> {
                    Player pp = Bukkit.getPlayer(playerId);
                    boolean recheckOk = pp != null && pp.isOnline()
                            && epoch > 0L
                            && loginEpochs != null
                            && loginEpochs.matches(playerId, epoch)
                            && SlotFingerprintSpec.slotFingerprints(
                                            pp.getInventory().getStorageContents())
                                    .equals(before);
                    if (!recheckOk) {
                        ledgerDb.executor()
                                .submit(
                                        () ->
                                                ledgerDb.transitionTicketConsumption(
                                                        attemptId,
                                                        "RESERVED",
                                                        "NOT_CONSUMED_RECHECK_FAILED",
                                                        null, null, null, null));
                        if (pp != null && pp.isOnline()) {
                            pp.sendMessage("ガチャチケットの消費に失敗しました");
                        }
                        fail.run();
                        return;
                    }
                    int actual = consumeTicketsFromInventory(pp, rarity, requestedCount);
                    if (actual <= 0) {
                        ledgerDb.executor()
                                .submit(
                                        () ->
                                                ledgerDb.transitionTicketConsumption(
                                                        attemptId,
                                                        "RESERVED",
                                                        "NOT_CONSUMED",
                                                        0, null, null, null));
                        pp.sendMessage("ガチャチケットの消費に失敗しました");
                        fail.run();
                        return;
                    }
                    boolean saveOk = true;
                    try {
                        pp.getPersistentDataContainer()
                                .set(
                                        ledgerMarkerKey,
                                        org.bukkit.persistence.PersistentDataType.STRING,
                                        marker);
                        pp.saveData();
                    } catch (RuntimeException ex) {
                        saveOk = false;
                    }
                    final boolean saveOkF = saveOk;
                    final int actualF = actual;
                    ledgerDb.executor()
                            .submit(
                                    () -> {
                                        boolean verified = false;
                                        String afterJson = null;
                                        String pathStr = null;
                                        String sha = null;
                                        if (saveOkF) {
                                            try {
                                                GachaPlayerdataPaths.ResolvedPlayerPath resolved =
                                                        GachaPlayerdataPaths.resolveForPlayer(playerId);
                                                pathStr = resolved.path().toString();
                                                PlayerdataNbtVerifier.VerifiedPlayerdata v =
                                                        PlayerdataNbtVerifier.verifyConsumption(
                                                                resolved.path(), playerId, marker,
                                                                before, rarity.name(), actualF);
                                                verified = true;
                                                afterJson = String.join("\n", v.slotFingerprints());
                                                sha = v.playerdataSha256();
                                            } catch (RuntimeException ignored) {
                                                verified = false;
                                            }
                                        }
                                        if (!verified) {
                                            ledgerDb.transitionTicketConsumption(
                                                    attemptId, "RESERVED", "CONSUMPTION_UNKNOWN_FROZEN",
                                                    null, afterJson, pathStr, sha);
                                            runOnMain(
                                                    () -> {
                                                        Player p2 = Bukkit.getPlayer(playerId);
                                                        if (p2 != null && p2.isOnline()) {
                                                            p2.sendMessage(
                                                                    "§cチケット消費を確認できませんでした（運営確認中・自動返却なし）");
                                                        }
                                                        fail.run();
                                                    });
                                            return;
                                        }
                                        // RESERVED stays until the caller's business TX marks it
                                        // FULFILLED with the verified count (single-TX rule). Hand the
                                        // verified count back on the main thread.
                                        runOnMain(() -> onVerified.accept(actualF));
                                    });
                });
    }

    /** Marks a consumption RESERVED row FULFILLED with business rows in one TX; false on failure. */
    private boolean fulfillConsumption(GachaLedgerDb.ConsumptionFulfillment f) {
        try {
            return ledgerDb.fulfillConsumptionTx(f);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "consumption fulfillment TX failed", ex);
            return false;
        }
    }

    private void freezeConsumption(String attemptId) {
        try {
            ledgerDb.transitionTicketConsumption(
                    attemptId, "RESERVED", "CONSUMPTION_UNKNOWN_FROZEN", null, null, null, null);
        } catch (RuntimeException ignored) {
            // startup recovery will freeze the residue
        }
    }

    // ---- B-279 D-1 pull history (S1 recording side) ----
    // NOTE for S2: rows are inserted via GachaLedgerDb.insertPullHistory immediately after the
    // determining TX commits (the fulfillment TXs are ledger-owned, so insertPullHistoryLocked
    // cannot join them from here). The two inTransaction-based paths (finalizeSession /
    // confirmCompanionSession free children) insert with the Locked form inside their TX.
    // Folding the remaining rows into PaymentFulfillment/ConsumptionFulfillment is an S2 task;
    // the builders below are the single construction point to reuse.

    private GachaLedgerDb.PullHistoryRow pullHistoryRow(
            UUID playerId, String source, RolledPrize rolled, GachaTicketItems.Rarity rarity) {
        GachaWireCodec.PullOutcome outcome = rolled.outcome();
        String enchantKey = GachaPrizePool.normalizeEnchantKey(rolled.enchantKey());
        if (enchantKey == null) {
            enchantKey = rolled.enchantKey() == null ? "" : rolled.enchantKey();
        }
        return new GachaLedgerDb.PullHistoryRow(
                "",
                playerId.toString(),
                0L,
                source,
                rarity == null ? outcome.ticketRarity() : rarity.name(),
                rolled.materialName() == null ? "" : rolled.materialName(),
                outcome.itemNameJa(),
                enchantKey,
                outcome.enchantNameJa(),
                outcome.enchantLevel(),
                outcome.tier(),
                rolled.upside(),
                outcome.pity(),
                outcome.freeSpin(),
                false,
                "");
    }

    private GachaLedgerDb.PullHistoryRow gokujoHistoryRow(UUID playerId, GokujoPrep prep) {
        GokujoResolution res = prep.resolution();
        return new GachaLedgerDb.PullHistoryRow(
                "",
                playerId.toString(),
                0L,
                "GOKUJO",
                GachaTicketItems.Rarity.GOKUJO.name(),
                res.hit() ? Material.NETHER_STAR.name() : Material.PAPER.name(),
                res.hit() ? res.prizeLabel() : "ハズレ",
                "",
                "",
                null,
                res.hit() ? "GOKUJO" : "COMMON",
                false,
                false,
                false,
                res.hit(),
                res.hit() ? res.prizeLabel() : "");
    }

    private void recordPullHistory(GachaLedgerDb.PullHistoryRow row) {
        recordPullHistory(row, true);
    }

    private boolean recordPullHistory(GachaLedgerDb.PullHistoryRow row, boolean markGuideStep) {
        if (row == null || !ledgerBacked()) {
            return false;
        }
        boolean recorded = false;
        try {
            ledgerDb.insertPullHistory(row);
            recorded = true;
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "pull history insert failed player=" + row.playerUuid()
                                    + " source=" + row.source(),
                            ex);
        }
        if (recorded && markGuideStep) {
            try {
                AdventureGuideSignals.markStep(
                        UUID.fromString(row.playerUuid()), AdventureGuideSteps.CH6_GACHA);
            } catch (Throwable ignored) {
                // guide is optional; never affect the primary action
            }
        }
        return recorded;
    }

    /** Records every paid roll of a batch under {@code paidSource} plus the free child as FREE. */
    private void recordBatchHistory(
            UUID playerId, BatchRoll roll, String paidSource, GachaTicketItems.Rarity rarity) {
        if (roll == null) {
            return;
        }
        boolean recorded = false;
        for (RolledPrize rolled : roll.rolls()) {
            recorded |=
                    recordPullHistory(pullHistoryRow(playerId, paidSource, rolled, rarity), false);
        }
        if (roll.freeChild() != null) {
            recorded |=
                    recordPullHistory(pullHistoryRow(playerId, "FREE", roll.freeChild(), rarity), false);
        }
        if (recorded) {
            try {
                AdventureGuideSignals.markStep(playerId, AdventureGuideSteps.CH6_GACHA);
            } catch (Throwable ignored) {
                // guide is optional; never affect the primary action
            }
        }
    }

    // ---- B-248 delivery entitlements: CAS dispatch -> pre-mutation recheck -> saveData ->
    //      .dat correlation verification (design contract 2). Pre-mutation failure rolls the CAS
    //      back without freezing; post-mutation mismatch freezes unknown quantity (no redelivery).

    private GachaLedgerDb.DeliveryEntitlementRow deliveryRow(
            String deliveryId, UUID playerId, ItemStack stack, String idem, String attemptId,
            String paymentAttemptId, String parentKind, String parentId, boolean freeChild) {
        byte[] bytes = null;
        try {
            bytes = stack.serializeAsBytes();
        } catch (RuntimeException ignored) {
            bytes = null;
        }
        long now = System.currentTimeMillis();
        int qty = Math.max(0, stack.getAmount());
        return new GachaLedgerDb.DeliveryEntitlementRow(
                deliveryId, idem, attemptId, paymentAttemptId,
                playerId == null ? "" : playerId.toString(), parentKind, parentId, freeChild,
                qty, 0, qty, 0, 0, null, 0L, null, null, null, null, null, null, null,
                bytes, GachaDeliveryProof.STATE_PENDING, "", now, now);
    }

    private String createDeliveryEntitlement(
            UUID playerId, ItemStack stack, String idem, String attemptId, String paymentAttemptId,
            String parentKind, String parentId, boolean freeChild) {
        String deliveryId = UUID.randomUUID().toString();
        ledgerDb.insertDeliveryEntitlement(
                deliveryRow(
                        deliveryId, playerId, stack, idem, attemptId, paymentAttemptId, parentKind,
                        parentId, freeChild));
        return deliveryId;
    }

    /** Dispatches one already-created PENDING entitlement (post-commit delivery). */
    public void dispatchPendingDelivery(Player player, String deliveryId) {
        if (!ledgerBacked() || player == null || deliveryId == null || !player.isOnline()) {
            return;
        }
        dispatchDeliveryWithProof(player, deliveryId);
    }

    private void dispatchDeliveryWithProof(Player player, String deliveryId) {
        dispatchDeliveryWithProof(player, deliveryId, null);
    }

    private void dispatchDeliveryWithProof(
            Player player, String deliveryId, CompanionTxContext claimCompanion) {
        if (player == null || deliveryId == null) {
            return;
        }
        if (!Bukkit.isPrimaryThread()) {
            // Nothing is registered yet; queueing happens on the main thread below.
            runOnMain(() -> dispatchDeliveryWithProof(player, deliveryId, claimCompanion));
            return;
        }
        UUID pid = player.getUniqueId();
        QueuedDelivery queued = new QueuedDelivery(deliveryId, claimCompanion);
        if (!deliveryDispatchQueue.enqueue(pid, queued)) {
            // Another dispatch for this player is running; finishDispatch will hand this out
            // only after that dispatch completes, so the inventory fingerprint snapshot in
            // dispatchDeliveryWithProofNow reflects the previously delivered items.
            return;
        }
        try {
            dispatchDeliveryWithProofNow(player, queued);
        } catch (RuntimeException ex) {
            // Synchronous preamble failed before any finishDispatch call; release the
            // registration (and drain whatever queued behind) instead of leaking it.
            finishDispatch(pid, player);
        }
    }

    private void dispatchDeliveryWithProofNow(Player player, QueuedDelivery queued) {
        // Guards this dispatch so exactly one terminal path finishes/releases it, even when an
        // async stage throws after another terminal path was already scheduled.
        AtomicBoolean dispatchCompleted = new AtomicBoolean(false);
        if (player == null || queued == null) {
            if (player != null) {
                finishDispatchOnce(player.getUniqueId(), player, dispatchCompleted);
            }
            return;
        }
        String deliveryId = queued.deliveryId();
        CompanionTxContext claimCompanion = queued.companion();
        UUID pid = player.getUniqueId();
        GachaLedgerDb.DeliveryEntitlementRow row0 =
                ledgerDb.getDeliveryEntitlement(deliveryId).orElse(null);
        if (row0 == null) {
            finishDispatchOnce(pid, player, dispatchCompleted);
            return;
        }
        long epoch = loginEpochs == null ? 0L : loginEpochs.currentEpoch(pid);
        List<String> before =
                SlotFingerprintSpec.slotFingerprints(player.getInventory().getStorageContents());
        String beforeJson = String.join("\n", before);
        String deliveryAttemptId =
                claimCompanion != null
                                && claimCompanion.requestId() != null
                                && GachaWireCodec.isValidRequestId(claimCompanion.requestId())
                        ? GachaLedgerDb.derivedClaimAttemptId(
                                pid.toString(), claimCompanion.requestId())
                        : "deliver-" + UUID.randomUUID();
        String marker = deliveryAttemptId + ":deliver";
        ItemStack template;
        try {
            template = ItemStack.deserializeBytes(row0.itemBytes());
        } catch (RuntimeException ex) {
            try {
                ledgerDb.appendDeliveryEvidence(deliveryId, "item-bytes unreadable: " + ex.getMessage());
            } catch (RuntimeException evidenceEx) {
                plugin.getLogger().log(Level.WARNING, "gacha delivery evidence append failed delivery=" + deliveryId, evidenceEx);
            }
            finishDispatchOnce(pid, player, dispatchCompleted);
            return;
        }
        template.setAmount(Math.max(1, row0.confirmedUndeliveredQty()));
        try {
            ledgerDb.executor()
                    .submit(
                            () -> {
                          try {
                            GachaPlayerdataPaths.ResolvedPlayerPath resolved;
                            try {
                                resolved = GachaPlayerdataPaths.resolveForPlayer(pid);
                            } catch (RuntimeException ex) {
                                boolean scheduled =
                                        runOnMain(
                                                () -> {
                                                    Player p = Bukkit.getPlayer(pid);
                                                    if (p != null && p.isOnline()) {
                                                        p.sendMessage("§c受取先を特定できませんでした（運営確認中）");
                                                    }
                                                    finishDispatchOnce(pid, p, dispatchCompleted);
                                                });
                                if (!scheduled) {
                                    releaseDispatchOnce(pid, dispatchCompleted);
                                }
                                return;
                            }
                            boolean cas;
                            if (claimCompanion != null
                                    && claimCompanion.requestId() != null
                                    && GachaWireCodec.isValidRequestId(claimCompanion.requestId())) {
                                cas =
                                        ledgerDb.casDispatchWithCompanion(
                                                deliveryId, row0.deliveryGen(), deliveryAttemptId, marker,
                                                beforeJson, resolved.path().toString(), null,
                                                new GachaLedgerDb.CompanionRequestRow(
                                                        pid.toString(), claimCompanion.requestId(),
                                                        claimCompanion.connectionEpoch(),
                                                        claimCompanion.screenGen(), "CLAIM",
                                                        claimCompanion.requestFingerprint() == null
                                                                ? ""
                                                                : claimCompanion.requestFingerprint(),
                                                        deliveryId, "PENDING", "",
                                                        System.currentTimeMillis(),
                                                        System.currentTimeMillis()));
                            } else {
                                cas =
                                        ledgerDb.casDispatchDelivery(
                                                deliveryId, row0.deliveryGen(), deliveryAttemptId, marker,
                                                beforeJson, resolved.path().toString(), null);
                            }
                            if (!cas) {
                                boolean scheduled =
                                        runOnMain(
                                                () -> {
                                                    Player p = Bukkit.getPlayer(pid);
                                                    if (p != null && p.isOnline()) {
                                                        p.sendMessage("§e受取処理中です — 少し待ってからもう一度");
                                                    }
                                                    finishDispatchOnce(pid, p, dispatchCompleted);
                                                });
                                if (!scheduled) {
                                    releaseDispatchOnce(pid, dispatchCompleted);
                                }
                                return;
                            }
                            boolean recheckScheduled =
                                    runOnMain(
                                            () -> {
                                        try {
                                        Player p = Bukkit.getPlayer(pid);
                                        boolean recheckOk = p != null && p.isOnline()
                                                && epoch > 0L
                                                && loginEpochs != null
                                                && loginEpochs.matches(pid, epoch)
                                                && SlotFingerprintSpec.slotFingerprints(
                                                                p.getInventory().getStorageContents())
                                                        .equals(before);
                                        if (!recheckOk) {
                                            try {
                                                ledgerDb.executor()
                                                        .submit(
                                                                () ->
                                                                        ledgerDb.casRollBackDispatch(
                                                                                deliveryId, deliveryAttemptId));
                                            } catch (RuntimeException rollbackEx) {
                                                plugin.getLogger().log(Level.WARNING, "gacha delivery rollback submit failed player=" + pid + " delivery=" + deliveryId, rollbackEx);
                                            }
                                            try {
                                                if (p != null && p.isOnline()) {
                                                    p.sendMessage(
                                                            "§eインベントリ状態が変わりました — もう一度 /gacha claim");
                                                }
                                            } finally {
                                                finishDispatchOnce(pid, p, dispatchCompleted);
                                            }
                                            return;
                                        }
                                        Map<Integer, ItemStack> leftover =
                                                p.getInventory().addItem(template.clone());
                                        int leftoverQty = 0;
                                        for (ItemStack rest : leftover.values()) {
                                            leftoverQty += rest.getAmount();
                                        }
                                        int added = template.getAmount() - leftoverQty;
                                        if (added <= 0) {
                                            try {
                                                ledgerDb.executor()
                                                        .submit(
                                                                () ->
                                                                        ledgerDb.casRollBackDispatch(
                                                                                deliveryId, deliveryAttemptId));
                                            } catch (RuntimeException rollbackEx) {
                                                plugin.getLogger().log(Level.WARNING, "gacha delivery rollback submit failed player=" + pid + " delivery=" + deliveryId, rollbackEx);
                                            }
                                            try {
                                                p.sendMessage(
                                                        "§eインベントリ満杯§r — 未受取を保持しています /gacha claim");
                                            } finally {
                                                finishDispatchOnce(pid, p, dispatchCompleted);
                                            }
                                            return;
                                        }
                                        boolean saveOk = true;
                                        try {
                                            p.getPersistentDataContainer()
                                                    .set(ledgerMarkerKey, org.bukkit.persistence.PersistentDataType.STRING, marker);
                                            p.saveData();
                                        } catch (RuntimeException ex) {
                                            saveOk = false;
                                        }
                                        final int addedF = added;
                                        final int leftoverF = leftoverQty;
                                        final boolean saveOkF = saveOk;
                                        try {
                                            ledgerDb.executor().submit(
                                                            () -> {
                                                          try {
                                                            boolean verified = false;
                                                            int verifiedDelta = 0;
                                                            String afterJson = null;
                                                            String sha = null;
                                                            if (saveOkF) {
                                                                try {
                                                                    PlayerdataNbtVerifier.VerifiedPlayerdata v =
                                                                            PlayerdataNbtVerifier.verify(
                                                                                    resolved.path(), pid, marker);
                                                                    afterJson =
                                                                            String.join(
                                                                                    "\n", v.slotFingerprints());
                                                                    sha = v.playerdataSha256();
                                                                    verifiedDelta =
                                                                            computeDeliveryDelta(
                                                                                    before,
                                                                                    v.slotFingerprints(),
                                                                                    template);
                                                                    verified =
                                                                            verifiedDelta == addedF
                                                                                    && !anySlotDecrease(
                                                                                            before, v.slotFingerprints());
                                                                } catch (RuntimeException ignored) {
                                                                    verified = false;
                                                                }
                                                            }
                                                            GachaDeliveryProof.Partition beforeP =
                                                                    new GachaDeliveryProof.Partition(
                                                                            row0.expectedQty(),
                                                                            row0.confirmedDeliveredQty(),
                                                                            row0.confirmedUndeliveredQty(),
                                                                            row0.unknownQty());
                                                            GachaDeliveryProof.VerificationResult res;
                                                            try {
                                                                res =
                                                                        GachaDeliveryProof.applyVerification(
                                                                                beforeP, addedF, leftoverF,
                                                                                verifiedDelta, verified);
                                                            } catch (RuntimeException ex) {
                                                                res =
                                                                        new GachaDeliveryProof.VerificationResult(
                                                                                new GachaDeliveryProof.Partition(
                                                                                        beforeP.expected(),
                                                                                        beforeP.confirmedDelivered(),
                                                                                        leftoverF,
                                                                                        beforeP.unknown() + addedF),
                                                                                GachaDeliveryProof.STATE_UNKNOWN_FROZEN);
                                                            }
                                                            ledgerDb.applyDeliveryVerification(
                                                                    deliveryId, deliveryAttemptId, res.state(),
                                                                    res.partition().confirmedDelivered(),
                                                                    res.partition().confirmedUndelivered(),
                                                                    res.partition().unknown(), 0, afterJson, sha);
                                                            final boolean verifiedF = verified;
                                                            boolean verifiedScheduled =
                                                                    runOnMain(
                                                                            () -> {
                                                                                Player pp = Bukkit.getPlayer(pid);
                                                                                if (pp != null && pp.isOnline()) {
                                                                                    pp.sendMessage(
                                                                                            verifiedF
                                                                                                    ? "§a未受取を受け取りました"
                                                                                                    : "§c受取確認が取れませんでした（運営確認中・自動再配付なし）");
                                                                                }
                                                                                finishDispatchOnce(pid, pp, dispatchCompleted);
                                                                            });
                                                            if (!verifiedScheduled) {
                                                                releaseDispatchOnce(pid, dispatchCompleted);
                                                            }
                                                          } catch (RuntimeException ex) {
                                                            plugin.getLogger().log(Level.WARNING, "gacha delivery verification failed player=" + pid + " delivery=" + deliveryId, ex);
                                                            completeDispatchOnMain(pid, dispatchCompleted);
                                                          }
                                                        });
                                        } catch (RuntimeException ex) {
                                            plugin.getLogger().log(Level.WARNING, "gacha delivery verification submit failed player=" + pid + " delivery=" + deliveryId, ex);
                                            finishDispatchOnce(pid, p, dispatchCompleted);
                                        }
                                      } catch (RuntimeException ex) {
                                        plugin.getLogger().log(Level.WARNING, "gacha delivery main recheck failed player=" + pid + " delivery=" + deliveryId, ex);
                                        finishDispatchOnce(pid, Bukkit.getPlayer(pid), dispatchCompleted);
                                      }
                                    });
                            if (!recheckScheduled) {
                                releaseDispatchOnce(pid, dispatchCompleted);
                            }
                          } catch (RuntimeException ex) {
                            plugin.getLogger().log(Level.WARNING, "gacha delivery dispatch failed player=" + pid + " delivery=" + deliveryId, ex);
                            completeDispatchOnMain(pid, dispatchCompleted);
                          }
                        });
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "gacha delivery dispatch submit failed player=" + pid + " delivery=" + deliveryId, ex);
            finishDispatchOnce(pid, player, dispatchCompleted);
        }
    }

    /**
     * Ends the running dispatch for {@code pid} on the main thread and starts the next queued
     * delivery (if any), whose fingerprint snapshot then reflects the just-delivered items. When
     * the player is no longer online the remaining queued deliveries are dropped from the
     * in-memory queue only; their ledger rows stay PENDING_DELIVERY for a later claim.
     */
    private void finishDispatch(UUID pid, Player player) {
        if (pid == null) {
            return;
        }
        QueuedDelivery next = deliveryDispatchQueue.finish(pid);
        if (next == null) {
            return;
        }
        Player online = Bukkit.getPlayer(pid);
        Player target = online != null ? online : player;
        if (target == null || !target.isOnline()) {
            releaseDispatch(pid);
            return;
        }
        try {
            dispatchDeliveryWithProofNow(target, next);
        } catch (RuntimeException ex) {
            // The next dispatch failed before handing off to its async stages and therefore
            // never called finishDispatch itself; move on to the following queued delivery
            // instead of leaving the dispatching registration behind.
            finishDispatch(pid, target);
        }
    }

    /**
     * Clears the dispatching registration and queued deliveries for {@code pid} directly. Used
     * from non-main threads when {@code runOnMain} could not schedule the continuation, so no
     * registration or queue entry leaks; queued ledger rows stay PENDING_DELIVERY.
     */
    private void releaseDispatch(UUID pid) {
        if (pid == null) {
            return;
        }
        deliveryDispatchQueue.release(pid);
    }

    /**
     * Finishes this dispatch at most once: the first terminal path claims {@code completed} and
     * later terminal attempts (e.g. an outer catch after a scheduled main callback) are no-ops,
     * so a dispatch can never finish/release twice.
     */
    private void finishDispatchOnce(UUID pid, Player player, AtomicBoolean completed) {
        if (completed == null || completed.compareAndSet(false, true)) {
            finishDispatch(pid, player);
        }
    }

    private void releaseDispatchOnce(UUID pid, AtomicBoolean completed) {
        if (completed == null || completed.compareAndSet(false, true)) {
            releaseDispatch(pid);
        }
    }

    /**
     * Terminal completion from a non-main thread: finishes on the main thread when schedulable,
     * otherwise releases the registration directly so it never leaks.
     */
    private void completeDispatchOnMain(UUID pid, AtomicBoolean completed) {
        boolean scheduled =
                runOnMain(() -> finishDispatchOnce(pid, Bukkit.getPlayer(pid), completed));
        if (!scheduled) {
            releaseDispatchOnce(pid, completed);
        }
    }

    /**
     * Admin manual resume (design contract 2.3): CAS-checked dispatch of a pending entitlement
     * through the exact same proof protocol. Returns false when state/gen/quantity guards fail.
     */
    public boolean resumeDeliveryEntitlement(
            UUID playerId, String deliveryId, long expectedGen, String evidenceNote) {
        if (!ledgerBacked() || playerId == null || deliveryId == null) {
            return false;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline() || !Bukkit.isPrimaryThread()) {
            return false;
        }
        GachaLedgerDb.DeliveryEntitlementRow row =
                ledgerDb.getDeliveryEntitlement(deliveryId).orElse(null);
        if (row == null
                || row.deliveryGen() != expectedGen
                || row.unknownQty() != 0
                || row.confirmedUndeliveredQty() <= 0
                || !(GachaDeliveryProof.STATE_PENDING.equals(row.state())
                        || GachaDeliveryProof.STATE_PARTIAL.equals(row.state()))) {
            return false;
        }
        // Owner guard: the entitlement must belong to the resuming player (direct column first,
        // indirect parent linkage fallback for legacy rows). Unresolvable owner fails closed.
        Optional<UUID> owner = ledgerDb.resolveDeliveryOwnerUuid(deliveryId);
        if (owner.isEmpty() || !owner.get().equals(playerId)) {
            return false;
        }
        if (evidenceNote == null || evidenceNote.isBlank()) {
            return false;
        }
        ledgerDb.appendDeliveryEvidence(
                deliveryId, "admin-resume by=" + "console" + " note=" + evidenceNote.strip());
        dispatchDeliveryWithProof(player, deliveryId);
        return true;
    }

    static int computeDeliveryDelta(List<String> before, List<String> after, ItemStack template) {
        if (before == null || after == null || template == null) {
            return 0;
        }
        String itemId = template.getType().getKey().toString();
        String rarity =
                GachaTicketPdc.readRarityName(template).orElse("");
        int total = 0;
        for (int slot = 0; slot < SlotFingerprintSpec.STORAGE_SLOT_COUNT; slot++) {
            String b = slot < before.size() && before.get(slot) != null ? before.get(slot) : "";
            String a = slot < after.size() && after.get(slot) != null ? after.get(slot) : "";
            String[] bp = b.split("\\|", -1);
            String[] ap = a.split("\\|", -1);
            if (ap.length < 3) {
                continue;
            }
            int bc = parseCount(bp);
            int ac = parseCount(ap);
            boolean matches = itemId.equals(ap.length > 1 ? ap[1] : "")
                    && (rarity.isEmpty() || (ap.length > 3 && rarity.equalsIgnoreCase(ap[3])));
            if (matches && ac > bc) {
                total += ac - bc;
            }
        }
        return total;
    }

    static boolean anySlotDecrease(List<String> before, List<String> after) {
        if (before == null || after == null) {
            return false;
        }
        for (int slot = 0; slot < SlotFingerprintSpec.STORAGE_SLOT_COUNT; slot++) {
            String b = slot < before.size() && before.get(slot) != null ? before.get(slot) : "";
            String a = slot < after.size() && after.get(slot) != null ? after.get(slot) : "";
            if (parseCount(a.split("\\|", -1)) < parseCount(b.split("\\|", -1))) {
                return true;
            }
        }
        return false;
    }

    private static int parseCount(String[] parts) {
        if (parts.length < 3) {
            return 0;
        }
        try {
            return Integer.parseInt(parts[2]);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    public GachaLevelBands bands() {
        return bands;
    }

    public GachaPityStore pity() {
        return pity;
    }

    public GachaSessionStore sessions() {
        return sessions;
    }

    public GachaPendingStore pending() {
        return pending;
    }

    public GokujoWinStore gokujoWins() {
        return gokujoWins;
    }

    public GokujoPrizePool gokujoPrizes() {
        return gokujoPrizes;
    }

    public List<String> oddsLines() {
        List<String> lines = new java.util.ArrayList<>(bands.oddsLines(pity.threshold()));
        lines.add("§7抽選順: アイテム → エンチャ → レベル（相性不問・帯内均等）");
        lines.add(
                "§7プール: "
                        + prizes.itemCount()
                        + " アイテム × "
                        + prizes.enchantCount()
                        + " エンチャ");
        lines.add(
                "§7コモン店: "
                        + rerollCosts.formatCoin(TICKET_SHOP_COST_MINOR)
                        + " / 日次"
                        + TICKET_SHOP_DAILY_CAP
                        + "枚 — /gacha buy");
        lines.addAll(gokujoPrizes.oddsLines());
        lines.add(
                "§7再抽選: 土基準 アイテム"
                        + rerollCosts.formatCoin(
                                rerollCosts.cost(GachaTicketItems.Rarity.DIRT, GachaRerollMode.ITEM))
                        + " / エンチャ"
                        + rerollCosts.formatCoin(
                                rerollCosts.cost(GachaTicketItems.Rarity.DIRT, GachaRerollMode.ENCHANT))
                        + " / Lv"
                        + rerollCosts.formatCoin(
                                rerollCosts.cost(GachaTicketItems.Rarity.DIRT, GachaRerollMode.LEVEL))
                        + " ×レア倍率・開封1回 / 無料スピン "
                        + freeSpinChancePercent()
                        + "%");
        return lines;
    }

    public boolean isRerolling(UUID playerId) {
        return playerGate.isRerolling(playerId);
    }

    public boolean isBusy(UUID playerId) {
        return playerGate.isBusy(playerId) || ticketPurchases.active(playerId);
    }

    /**
     * B-279 A-1 (EC105): public busy query for the slot side — true while a pull/reroll/finalize
     * is in flight, a ticket purchase is running, a revealed-or-not session awaits the player, or
     * a corrupt (unrebuildable) session row freezes the player (A-5).
     */
    public boolean isBusyFor(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        return isBusy(playerId)
                || sessions.get(playerId) != null
                || sessions.isCorruptSession(playerId);
    }

    /**
     * B-279 A-5 (EC72): non-null when a new draw must be refused for this player — either a live
     * session exists or the ledger row is corrupt (要復旧). Used by every draw entry point.
     */
    private String sessionBlockNotice(UUID playerId) {
        if (sessions.isCorruptSession(playerId)) {
            return "未完了のガチャがあります（要復旧） — 運営に確認してください";
        }
        return sessions.get(playerId) != null ? "未完了のガチャがあります — /gacha resume" : null;
    }

    public int currencyScale() {
        return plugin.getConfig().getInt("currency-scale", 2);
    }

    public void deliverOrPending(Player player, ItemStack stack) {
        if (player == null || stack == null || stack.getType().isAir()) {
            return;
        }
        deliverItem(player, player.getUniqueId(), stack, resolveItemId(stack), "gacha-item");
    }

    /** Deliver ticket stack and play Epic+ acquire fanfare when applicable. */
    public void deliverTicket(Player player, GachaTicketItems.Rarity rarity, int amount) {
        deliverTicket(player, rarity, amount, true);
    }

    public void deliverTicket(
            Player player, GachaTicketItems.Rarity rarity, int amount, boolean fanfare) {
        if (player == null || rarity == null || amount < 1) {
            return;
        }
        deliverItem(
                player,
                player.getUniqueId(),
                GachaTicketItems.create(rarity, amount),
                rarity.itemId(),
                "gacha-ticket");
        LifeNotes.ticket(player.getUniqueId(), player.getName(), rarity);
        if (fanfare) {
            GachaFx.ticketAcquired(player, rarity, plugin);
        }
    }

    public void shutdown() {
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(3L);
        for (TrackedOp op : List.copyOf(inFlightOps)) {
            long remainMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
            try {
                CurrencyService.PostingResult result = op.future.get(remainMs, TimeUnit.MILLISECONDS);
                if (op.handled.compareAndSet(false, true) && isSinkChargeOk(result, null)) {
                    op.onShutdownMain.accept(result);
                }
            } catch (Exception ex) {
                plugin.getLogger().log(Level.WARNING, "gacha shutdown async await failed", ex);
            } finally {
                inFlightOps.remove(op);
            }
        }
        shutdownMailExecutor.shutdown();
        List<Runnable> unstartedTasks = List.of();
        try {
            if (!shutdownMailExecutor.awaitTermination(2L, TimeUnit.SECONDS)) {
                unstartedTasks = shutdownMailExecutor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            unstartedTasks = shutdownMailExecutor.shutdownNow();
        }
        // B-279 D-5 (EC70): unstarted settle tasks never ran, but their payment_attempts rows
        // were committed before the charge, so startup refulfillment recovers them. Log loudly.
        if (!unstartedTasks.isEmpty()) {
            plugin.getLogger()
                    .warning(
                            "gacha shutdown: "
                                    + unstartedTasks.size()
                                    + " unstarted settle task(s) dropped; charge-confirmed payment "
                                    + "attempts remain in the ledger for startup refulfillment (D-5)");
        }
        shop.save();
        pity.save();
    }

    /**
     * Deliver tickets when the player cannot receive live. Ledger mode: durable PENDING entitlement
     * (Core mail entries abolished); legacy mode: Core mailbox or pending store.
     */
    public void deliverTicketToMail(
            UUID playerId,
            String playerName,
            GachaTicketItems.Rarity rarity,
            int amount,
            String idem) {
        if (playerId == null || rarity == null || amount < 1) {
            return;
        }
        if (!ledgerBacked()) {
            plugin.getLogger().severe("delivery refused: gacha ledger unavailable (fail-closed)");
            return;
        }
        ItemStack stack = GachaTicketItems.create(rarity, amount);
        String did =
                createDeliveryEntitlement(
                        playerId, stack, idem == null ? "slot-ticket-" + UUID.randomUUID() : idem,
                        null, null, "PLAYER_DELIVERY", playerId.toString(), false);
        Player online = Bukkit.isPrimaryThread() ? Bukkit.getPlayer(playerId) : null;
        if (online != null && online.isOnline()) {
            dispatchDeliveryWithProof(online, did);
        }
        LifeNotes.ticket(playerId, playerName == null ? "" : playerName, rarity);
    }

    private void deliverItem(
            Player player, UUID playerId, ItemStack stack, String itemId, String idemPrefix) {
        if (stack == null || stack.getType().isAir() || playerId == null) {
            return;
        }
        if (!ledgerBacked()) {
            plugin.getLogger().severe("delivery refused: gacha ledger unavailable (fail-closed)");
            return;
        }
        String did =
                createDeliveryEntitlement(
                        playerId,
                        stack,
                        (idemPrefix == null ? "gacha-item" : idemPrefix) + "-" + UUID.randomUUID(),
                        null, null, "PLAYER_DELIVERY", playerId.toString(), false);
        if (player != null && player.isOnline() && Bukkit.isPrimaryThread()) {
            dispatchDeliveryWithProof(player, did);
        }
    }

    private void enqueueMailOrPending(
            Player player, UUID playerId, ItemStack stack, String itemId, String idem) {
        if (tryEnqueueCoreMail(playerId, stack, itemId, idem)) {
            if (player != null && player.isOnline()) {
                player.sendMessage("§eインベントリ満杯§r — 郵便（/fugu claim）に送りました");
            }
            return;
        }
        pending.enqueue(playerId, stack);
        if (player != null && player.isOnline()) {
            int n = pending.size(playerId);
            if (n > 0) {
                player.sendMessage("§eインベントリ満杯§r — 未受取 " + n + " 件 → /gacha claim");
            }
        }
    }

    private boolean tryEnqueueCoreMail(UUID playerId, ItemStack stack, String itemId, String idem) {
        if (ledgerBacked()) {
            // B-248: all Core-mail entries abolished in ledger mode (entitlements replace them).
            return false;
        }
        if (!Bukkit.isPrimaryThread()) {
            return false;
        }
        RegisteredServiceProvider<OperationService> opRsp =
                Bukkit.getServicesManager().getRegistration(OperationService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (opRsp == null || controlRsp == null) {
            return false;
        }
        Optional<ControlContext> ctxOpt = activeContext(controlRsp.getProvider());
        if (ctxOpt.isEmpty()) {
            return false;
        }
        String payload = buildItemMailPayload(itemId, stack.getAmount(), stack.serializeAsBytes());
        return tryEnqueuePreparedMail(
                opRsp.getProvider(),
                ctxOpt.get(),
                currencyId,
                playerId,
                payload,
                idem,
                plugin.getLogger());
    }

    static boolean tryEnqueuePreparedMail(
            OperationService opService,
            ControlContext ctx,
            CurrencyId currencyId,
            UUID playerId,
            String payload,
            String idem,
            Logger logger) {
        if (opService == null || ctx == null || payload == null) {
            return false;
        }
        try {
            OperationService.OperationResult result =
                    opService.executeReward(
                            new OperationService.RewardOperationRequest(
                                    new IdempotencyKey(idem),
                                    new PlayerId(playerId.toString()),
                                    Money.ofMinor(currencyId, 0L),
                                    "item",
                                    payload,
                                    ctx));
            return result != null && result.errorCode() == FuguErrorCode.OK;
        } catch (RuntimeException ex) {
            if (logger != null) {
                logger.log(
                        Level.WARNING,
                        "gacha core mailbox enqueue failed player=" + playerId,
                        ex);
            }
            return false;
        }
    }

    static String buildItemMailPayload(String itemId, int count, byte[] serializedBytes) {
        String safeId =
                itemId == null || itemId.isBlank()
                        ? "fugu:gacha_item"
                        : itemId.replace("\\", "").replace("\"", "");
        String encoded = Base64.getEncoder().encodeToString(serializedBytes);
        return "{\"id\":\""
                + safeId
                + "\",\"count\":"
                + Math.max(1, count)
                + ",\"item_b64\":\""
                + encoded
                + "\"}";
    }

    private static String resolveItemId(ItemStack stack) {
        Optional<GachaTicketItems.Rarity> rarity =
                GachaTicketPdc.readRarityName(stack).flatMap(GachaTicketItems.Rarity::parse);
        if (rarity.isPresent()) {
            return rarity.get().itemId();
        }
        return "fugu:" + stack.getType().name().toLowerCase(Locale.ROOT);
    }

    static boolean isSinkChargeOk(CurrencyService.PostingResult result, Throwable err) {
        return err == null && result != null && result.errorCode() == FuguErrorCode.OK;
    }

    public int claimPending(Player player) {
        return claimPending(player, null);
    }

    public int claimPending(Player player, CompanionTxContext companion) {
        if (player == null) {
            return 0;
        }
        if (!ledgerBacked()) {
            player.sendMessage("§c台帳が利用できません（運営確認中）");
            return 0;
        }
        List<GachaLedgerDb.DeliveryEntitlementRow> rows =
                ledgerDb.listPendingDeliveries(player.getUniqueId().toString());
        if (!rows.isEmpty()) {
            boolean first = true;
            for (GachaLedgerDb.DeliveryEntitlementRow row : rows) {
                dispatchDeliveryWithProof(player, row.deliveryId(), first ? companion : null);
                first = false;
            }
            player.sendMessage("§a未受取 " + rows.size() + " 件の受取処理を開始しました");
            return rows.size();
        }
        player.sendMessage("未受取はありません");
        return 0;
    }

    /** True when any blocking ledger state exists for the player (companion pre-gate). */
    public boolean hasBlockingLedgerState(UUID playerId) {
        if (playerId == null || !ledgerBacked()) {
            return true;
        }
        try {
            return hasBlockingPayment(playerId)
                    || hasUnresolvedConsumption(playerId)
                    || ledgerDb.hasVerifyingDelivery(playerId)
                    || ledgerDb.hasUnresolvedSlotSpin(playerId);
        } catch (RuntimeException ex) {
            return true;
        }
    }

    public GachaWireCodec.PullOutcome sessionOutcome(GachaSessionStore.Session session) {
        return rolledFromSession(session).outcome();
    }

    /** RESUME rebind (design 4.4): pin the ledger session row to the current screen generation. */
    public void rebindCompanionSessionScreenGen(UUID playerId, long screenGen) {
        if (playerId == null || !ledgerBacked()) {
            return;
        }
        GachaSessionStore.Session session = sessions.get(playerId);
        if (session == null) {
            return;
        }
        try {
            ledgerDb.inTransaction(
                    conn -> {
                        GachaLedgerDb.execUpdateParams(
                                conn,
                                "UPDATE gacha_sessions SET screen_gen=?, updated_ms=? "
                                        + "WHERE player_uuid=? AND session_id=?",
                                screenGen, System.currentTimeMillis(), playerId.toString(),
                                session.sessionId());
                        return null;
                    });
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "session screen_gen rebind failed", ex);
        }
    }

    /**
     * CONFIRM_SESSION fulfillment (COMPANION origin only): version-CAS delete of the session plus
     * parent/free-child entitlement creation in one TX. Returns null on success, else the notice.
     */
    public String confirmCompanionSession(
            Player player, String expectedSessionId, long expectedVersion,
            CompanionTxContext companion) {
        UUID playerId = player.getUniqueId();
        GachaSessionStore.Session session = sessions.get(playerId);
        if (session == null || !session.sessionId().equals(expectedSessionId)) {
            return "確定できるセッションがありません";
        }
        if (session.legacyLocked() || "LEGACY_CLASSIC".equals(session.origin())) {
            return "LEGACY_SESSION_LOCKED";
        }
        if (!"COMPANION".equals(session.origin())) {
            return "SESSION_ORIGIN_CLASSIC_ONLY";
        }
        if (session.version() != expectedVersion) {
            return "SESSION_VERSION_MISMATCH";
        }
        if (!ledgerBacked()) {
            return "台帳が利用できません（運営確認中）";
        }
        GachaTicketItems.Rarity rarity =
                GachaTicketItems.Rarity.parse(session.ticketRarity())
                        .orElse(GachaTicketItems.Rarity.COMMON);
        RolledPrize freeRoll = null;
        Integer freeStreak = null;
        double chance = freeSpinChancePercent();
        if (!session.freeSpin()
                && chance > 0.0
                && ThreadLocalRandom.current().nextDouble() * 100.0 < chance) {
            int streak = pity.get(playerId, rarity);
            boolean force = streak + 1 >= pity.threshold();
            GachaLevelBands.LevelRoll lr = bands.roll(rarity, force);
            freeRoll = rollPrizeOnly(playerId, player.getName(), rarity, true, lr, force);
            freeStreak = lr.upside() ? 0 : streak + 1;
        }
        String idemKey =
                companion != null
                                && companion.requestId() != null
                                && GachaWireCodec.isValidRequestId(companion.requestId())
                        ? GachaLedgerDb.derivedConfirmIdempotencyKey(
                                playerId.toString(), companion.requestId())
                        : "confirm:" + session.sessionId();
        ItemStack prize = session.prize();
        GachaSessionStore.ensureGachaPrizeTag(prize);
        List<GachaLedgerDb.DeliveryEntitlementRow> deliveries = new ArrayList<>();
        deliveries.add(
                deliveryRow(
                        UUID.randomUUID().toString(), playerId, prize, idemKey, null, null,
                        "SESSION", session.sessionId(), false));
        if (freeRoll != null) {
            deliveries.add(
                    deliveryRow(
                            UUID.randomUUID().toString(), playerId, freeRoll.stack(),
                            idemKey + ":free", null, null, "SESSION", session.sessionId(), true));
        }
        final Integer freeStreakF = freeStreak;
        // B-279 D-1: the parent draw was recorded at session creation; only the free child
        // determined here is new — recorded inside this TX via the Locked form.
        final GachaLedgerDb.PullHistoryRow freeHistoryRow =
                freeRoll == null ? null : pullHistoryRow(playerId, "FREE", freeRoll, rarity);
        boolean ok;
        try {
            ok =
                    ledgerDb.inTransaction(
                            conn -> {
                                int deleted =
                                        GachaLedgerDb.execUpdateParams(
                                                conn,
                                                "DELETE FROM gacha_sessions WHERE player_uuid=? "
                                                        + "AND session_id=? AND version=?",
                                                playerId.toString(), session.sessionId(), expectedVersion);
                                if (deleted != 1) {
                                    return false;
                                }
                                for (var d : deliveries) {
                                    GachaLedgerDb.insertDeliveryLocked(conn, d);
                                }
                                if (freeHistoryRow != null) {
                                    GachaLedgerDb.insertPullHistoryLocked(conn, freeHistoryRow);
                                }
                                if (freeStreakF != null) {
                                    GachaLedgerDb.setUpsideStreakLocked(
                                            conn, playerId, rarity.name(), freeStreakF, 0L);
                                }
                                if (companion != null
                                        && companion.requestId() != null
                                        && GachaWireCodec.isValidRequestId(companion.requestId())) {
                                    GachaLedgerDb.insertCompanionPendingLocked(
                                            conn,
                                            new GachaLedgerDb.CompanionRequestRow(
                                                    playerId.toString(), companion.requestId(),
                                                    companion.connectionEpoch(), companion.screenGen(),
                                                    "CONFIRM_SESSION",
                                                    companion.requestFingerprint() == null
                                                            ? ""
                                                            : companion.requestFingerprint(),
                                                    idemKey, "PENDING", "",
                                                    System.currentTimeMillis(),
                                                    System.currentTimeMillis()));
                                }
                                GachaLedgerDb.updateCompanionAckByTargetLocked(
                                        conn, idemKey, session.sessionId(), "OK");
                                return true;
                            });
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "confirm session TX failed", ex);
            return "確定に失敗しました（運営確認中）";
        }
        if (!ok) {
            return "SESSION_VERSION_MISMATCH";
        }
        sessions.removeMemory(playerId);
        if (LifeNotes.rareTicket(rarity, session.upside())) {
            LifeNotes.rarePull(playerId, player.getName());
        }
        for (var d : deliveries) {
            dispatchPendingDelivery(player, d.deliveryId());
        }
        return null;
    }

    public void buyCommonTicket(Player player, int amount) {
        buyCommonTicket(player, amount, null);
    }

    public void buyCommonTicket(Player player, int amount, Runnable after) {
        buyCommonTicket(player, amount, after, null);
    }

    public void buyCommonTicket(Player player, int amount, Runnable after, CompanionTxContext companion) {
        if (player == null) {
            if (after != null) {
                after.run();
            }
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!ledgerBacked()) {
            player.sendMessage("§c台帳が利用できません（運営確認中）");
            if (after != null) {
                after.run();
            }
            return;
        }
        if (!ticketPurchases.enter(playerId)) {
            player.sendMessage("§e購入処理中です§r — 少し待ってからもう一度");
            if (after != null) {
                after.run();
            }
            return;
        }
        boolean handedOff = false;
        try {
            if (amount < 1 || amount > TICKET_SHOP_DAILY_CAP) {
                player.sendMessage("枚数は 1.." + TICKET_SHOP_DAILY_CAP);
                return;
            }
            String period = currentPeriodId();
            int bought = shop.boughtToday(playerId, period);
            if (bought + amount > TICKET_SHOP_DAILY_CAP) {
                player.sendMessage(
                        "日次上限 "
                                + TICKET_SHOP_DAILY_CAP
                                + "（今日 "
                                + bought
                                + "/"
                                + TICKET_SHOP_DAILY_CAP
                                + "）");
                return;
            }
            RegisteredServiceProvider<CurrencyService> currencyRsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            RegisteredServiceProvider<ControlPlaneService> controlRsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (currencyRsp == null || controlRsp == null) {
                player.sendMessage("FuguCore が利用できません");
                return;
            }
            Optional<ControlContext> ctxOpt = activeContext(controlRsp.getProvider());
            if (ctxOpt.isEmpty()) {
                player.sendMessage("経済が有効ではありません");
                return;
            }
            ControlContext ctx = ctxOpt.get();
            long cost = TICKET_SHOP_COST_MINOR * amount;
            String idem =
                    companion != null && companion.requestId() != null
                            ? GachaLedgerDb.derivedChargeIdemKey(playerId.toString(), companion.requestId())
                            : "gacha-shop-" + playerId + "-" + period + "-" + UUID.randomUUID();
            ItemStack tickets = GachaTicketItems.create(GachaTicketItems.Rarity.COMMON, amount);
            if (GachaPaymentPolicy.isZeroCost(cost)) {
                // Design 3.1: zero-cost completes in ONE TX (payment + companion PENDING +
                // business rows + ack OK); nothing is persisted before that TX.
                ZeroCostPayment zeroCost =
                        prepareZeroCostPayment(
                                playerId, "TICKET_BUY", cost, period, amount,
                                (int) TICKET_SHOP_COST_MINOR, null, -1L, idem, ctx, companion, idem);
                boolean ok =
                        fulfillTicketPurchase(
                                playerId, period, amount, tickets, zeroCost.attemptId(),
                                fulfillment -> fulfillZeroCostPaymentLedger(zeroCost, fulfillment));
                if (ok && player.isOnline()) {
                    player.sendMessage(
                            "§a" + GachaJaNames.ticketRarity(GachaTicketItems.Rarity.COMMON)
                                    + "§rチケット×" + amount + " 購入（今日 "
                                    + shop.boughtToday(playerId, period) + "/" + TICKET_SHOP_DAILY_CAP + "）");
                }
                return;
            }
            final String paymentAttemptId =
                    beginPaymentLedger(
                            playerId, "TICKET_BUY", cost, period, amount,
                            (int) TICKET_SHOP_COST_MINOR, null, -1L, idem, ctx, companion, idem);
            CompletableFuture<CurrencyService.PostingResult> chargeFuture =
                    currencyRsp
                            .getProvider()
                            .postSinkChargeAsync(
                                    new CurrencyService.PostingRequest(
                                            new IdempotencyKey(idem),
                                            new PlayerId(playerId.toString()),
                                            SINK_ACCOUNT,
                                            Money.ofMinor(currencyId, cost),
                                            ctx,
                                            "gacha_ticket_shop"));
            TrackedOp op =
                    new TrackedOp(
                            chargeFuture,
                            res -> settleTicketPurchaseOffline(playerId, period, amount, tickets, paymentAttemptId));
            inFlightOps.add(op);
            chargeFuture.whenComplete(
                    (result, err) -> {
                        boolean scheduled =
                                runOnMain(
                                        () -> {
                                            inFlightOps.remove(op);
                                            if (!op.handled.compareAndSet(false, true)) {
                                                ticketPurchases.leave(playerId);
                                                return;
                                            }
                                            try {
                                                if (!confirmPaymentLedger(paymentAttemptId, result, err)) {
                                                    if (player.isOnline()) {
                                                        player.sendMessage("購入失敗（残高不足など）");
                                                    }
                                                    return;
                                                }
                                                boolean ok =
                                                        fulfillTicketPurchase(
                                                                playerId, period, amount, tickets,
                                                                paymentAttemptId);
                                                if (!ok) {
                                                    refundCompensate(paymentAttemptId, "ticket purchase fulfillment failed");
                                                    if (player.isOnline()) {
                                                        player.sendMessage("購入失敗（処理エラー）");
                                                    }
                                                    return;
                                                }
                                                if (player.isOnline()) {
                                                    player.sendMessage(
                                                            "§a"
                                                                    + GachaJaNames.ticketRarity(
                                                                            GachaTicketItems.Rarity.COMMON)
                                                                    + "§rチケット×"
                                                                    + amount
                                                                    + " 購入（今日 "
                                                                    + shop.boughtToday(playerId, period)
                                                                    + "/"
                                                                    + TICKET_SHOP_DAILY_CAP
                                                                    + "）");
                                                }
                                            } finally {
                                                ticketPurchases.leave(playerId);
                                                if (after != null) {
                                                    after.run();
                                                }
                                            }
                                        });
                        if (!scheduled) {
                            inFlightOps.remove(op);
                            ticketPurchases.leave(playerId);
                            if (op.handled.compareAndSet(false, true)
                                    && confirmPaymentLedger(paymentAttemptId, result, err)) {
                                dispatchOfflineShutdownTask(
                                        () -> settleTicketPurchaseOffline(
                                                playerId, period, amount, tickets, paymentAttemptId),
                                        () -> settleTicketPurchaseOffline(
                                                playerId, period, amount, tickets, paymentAttemptId));
                            }
                        }
                    });
            handedOff = true;
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .warning(
                            "gacha ticket purchase failed player="
                                    + playerId
                                    + " error="
                                    + ex.getClass().getSimpleName());
            if (player.isOnline()) {
                player.sendMessage("購入失敗（処理エラー）");
            }
        } finally {
            if (!handedOff) {
                ticketPurchases.leave(playerId);
                if (after != null) {
                    after.run();
                }
            }
        }
    }

    /** Single-TX ticket purchase fulfillment: daily counter + entitlement + FULFILLED. */
    private boolean fulfillTicketPurchase(
            UUID playerId, String period, int amount, ItemStack tickets, String paymentAttemptId) {
        return fulfillTicketPurchase(
                playerId, period, amount, tickets, paymentAttemptId, this::fulfillPaymentLedger);
    }

    /**
     * Ticket purchase fulfillment through the given committer. The daily counter is NOT computed
     * here: {@code amount} is passed as a TX-internal increment with the daily cap, and the ledger
     * adds it to the stored count (validating the cap) inside the fulfillment TX.
     */
    private boolean fulfillTicketPurchase(
            UUID playerId, String period, int amount, ItemStack tickets, String paymentAttemptId,
            PaymentFulfiller fulfiller) {
        var shopRow =
                new GachaLedgerDb.TicketShopDailyRow(
                        playerId.toString(), period, 0, paymentAttemptId,
                        System.currentTimeMillis());
        var delivery =
                deliveryRow(
                        UUID.randomUUID().toString(), playerId, tickets,
                        "ticket-buy:" + paymentAttemptId, null, paymentAttemptId, "TICKET_BUY",
                        paymentAttemptId, false);
        boolean ok =
                fulfiller.fulfill(
                        new GachaLedgerDb.PaymentFulfillment(
                                paymentAttemptId, null, null, null, null, null, null, null,
                                shopRow, List.of(delivery), amount, TICKET_SHOP_DAILY_CAP));
        if (ok) {
            Player online = Bukkit.getPlayer(playerId);
            // B-279 D-7 (EC390): exactly one LifeNotes.ticket per successful purchase TX.
            // (The entitlement dispatch below does not emit one, so no double record.)
            LifeNotes.ticket(
                    playerId,
                    online == null ? "" : online.getName(),
                    GachaTicketItems.Rarity.COMMON);
            if (online != null && online.isOnline() && Bukkit.isPrimaryThread()) {
                dispatchPendingDelivery(online, delivery.deliveryId());
            }
        }
        return ok;
    }

    @Override
    public void buyCommonTickets(Player player, int amount) {
        buyCommonTicket(player, amount);
    }

    @Override
    public void buyCommonTickets(Player player, int amount, Runnable after) {
        buyCommonTicket(player, amount, after);
    }

    @Override
    public int boughtToday(UUID playerId) {
        return shop.boughtToday(playerId, currentPeriodId());
    }

    public String currentShopPeriod() {
        return currentPeriodId();
    }

    public int boughtInPeriod(UUID playerId, String period) {
        return shop.boughtToday(playerId, period == null ? currentPeriodId() : period);
    }

    @Override
    public int dailyCap() {
        return TICKET_SHOP_DAILY_CAP;
    }

    @Override
    public long unitCostMinor() {
        return TICKET_SHOP_COST_MINOR;
    }

    @Override
    public String formatMinor(long minor) {
        return rerollCosts.formatCoin(minor).replace(" coin", "");
    }

    public long pullCostMinor() {
        return plugin.getConfig().getLong("common-pull-cost-minor", 10_000L);
    }

    public String formatCoin(long minor) {
        return rerollCosts.formatCoin(minor);
    }

    public void pullCommon(Player player) {
        if (player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!ledgerBacked()) {
            player.sendMessage("§c台帳が利用できません（運営確認中）");
            return;
        }
        if (!playerGate.tryBeginPull(playerId)) {
            player.sendMessage("§eガチャ処理中です§r — 少し待ってからもう一度");
            return;
        }
        boolean handedOff = false;
        try {
            long cost = plugin.getConfig().getLong("common-pull-cost-minor", 10_000L);
            RegisteredServiceProvider<CurrencyService> currencyRsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            RegisteredServiceProvider<ControlPlaneService> controlRsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (currencyRsp == null || controlRsp == null) {
                player.sendMessage("FuguCore が利用できません");
                return;
            }
            Optional<ControlContext> ctxOpt = activeContext(controlRsp.getProvider());
            if (ctxOpt.isEmpty()) {
                player.sendMessage("経済が有効ではありません");
                return;
            }
            String sessionBlock = sessionBlockNotice(playerId);
            if (sessionBlock != null) {
                player.sendMessage(sessionBlock);
                return;
            }
            if (!InventoryFit.hasEmptyStorageSlot(player.getInventory())) {
                player.sendMessage("§cインベントリに空きがありません（開封には空きスロットが必要）");
                return;
            }
            ControlContext ctx = ctxOpt.get();
            CurrencyService currency = currencyRsp.getProvider();
            String playerName = player.getName();
            String idem = "gacha-common-" + playerId + "-" + UUID.randomUUID();
            player.sendMessage("ガチャ抽選中…");
            if (GachaPaymentPolicy.isZeroCost(cost)) {
                // Design 3.1: single TX (FULFILLED_ZERO_COST + business rows + ack OK).
                ZeroCostPayment zeroCost =
                        prepareZeroCostPayment(
                                playerId, "COIN_CLASSIC", cost, currentPeriodId(), 1,
                                (int) cost, null, -1L, idem, ctx, null, idem);
                String zeroAttemptId = zeroCost.attemptId();
                PreparedSession prep =
                        prepareSession(playerId, playerName, GachaTicketItems.Rarity.COMMON, false,
                                "CLASSIC", zeroAttemptId, null);
                boolean ok =
                        fulfillCoinSession(
                                prep, zeroAttemptId,
                                fulfillment -> fulfillZeroCostPaymentLedger(zeroCost, fulfillment));
                if (ok) {
                    sessions.putMemory(prep.session());
                    openSessionGui(player, prep.session());
                }
                return;
            }
            final String paymentAttemptId =
                    beginPaymentLedger(
                            playerId, "COIN_CLASSIC", cost, currentPeriodId(), 1,
                            (int) cost, null, -1L, idem, ctx);
            CompletableFuture<CurrencyService.PostingResult> chargeFuture =
                    currency.postSinkChargeAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(idem),
                                    new PlayerId(playerId.toString()),
                                    SINK_ACCOUNT,
                                    Money.ofMinor(currencyId, cost),
                                    ctx,
                                    "gacha_common"));
            TrackedOp op =
                    new TrackedOp(
                            chargeFuture,
                            res -> settlePullOffline(playerId, playerName, paymentAttemptId, "CLASSIC", null));
            inFlightOps.add(op);
            chargeFuture.whenComplete(
                    (result, err) -> {
                        boolean scheduled =
                                runOnMain(
                                        () -> {
                                            inFlightOps.remove(op);
                                            if (!op.handled.compareAndSet(false, true)) {
                                                playerGate.endPull(playerId);
                                                return;
                                            }
                                            settleSinkPull(player, result, err, paymentAttemptId);
                                        });
                        if (!scheduled) {
                            inFlightOps.remove(op);
                            playerGate.endPull(playerId);
                            if (op.handled.compareAndSet(false, true)
                                    && confirmPaymentLedger(paymentAttemptId, result, err)) {
                                dispatchOfflineShutdownTask(
                                        () -> settlePullOffline(playerId, playerName, paymentAttemptId, "CLASSIC", null),
                                        () -> settlePullOffline(playerId, playerName, paymentAttemptId, "CLASSIC", null));
                            }
                        }
                    });
            handedOff = true;
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "gacha pull failed player=" + playerId, ex);
            player.sendMessage("ガチャ失敗（処理エラー）");
        } finally {
            if (!handedOff) {
                playerGate.endPull(playerId);
            }
        }
    }

    /** Single-TX coin-classic fulfillment: session row + pity streak + FULFILLED. */
    private boolean fulfillCoinSession(PreparedSession prep, String paymentAttemptId) {
        return fulfillCoinSession(prep, paymentAttemptId, this::fulfillPaymentLedger);
    }

    private boolean fulfillCoinSession(
            PreparedSession prep, String paymentAttemptId, PaymentFulfiller fulfiller) {
        var row = sessions.toRow(prep.session(), paymentAttemptId, prep.consumptionAttemptId());
        boolean ok =
                fulfiller.fulfill(
                        new GachaLedgerDb.PaymentFulfillment(
                                paymentAttemptId, row, null, null, null,
                                prep.session().playerId(), prep.session().ticketRarity(),
                                prep.newStreak(),
                                null, List.of()));
        if (ok) {
            // B-279 D-1: one history row per determined coin draw (classic + companion).
            String source =
                    "COMPANION".equals(prep.session().origin()) ? "COIN_COMPANION" : "COIN_CLASSIC";
            recordPullHistory(
                    pullHistoryRow(
                            prep.session().playerId(),
                            source,
                            prep.rolled(),
                            GachaTicketItems.Rarity.parse(prep.session().ticketRarity())
                                    .orElse(GachaTicketItems.Rarity.COMMON)));
        }
        return ok;
    }

    private void openSessionGui(Player player, GachaSessionStore.Session session) {
        playerGate.endPull(player.getUniqueId());
        if (!player.isOnline()) {
            return;
        }
        if (plugin.getConfig().getBoolean("reel-gui-enabled", true) && reelGui != null) {
            reelGui.open(player, session);
        } else {
            finalizeSession(player);
        }
    }

    public void pullWithTicket(Player player, EquipmentSlot hand, String ticketRarityName) {
        if (player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!playerGate.tryBeginPull(playerId)) {
            player.sendMessage("§eガチャ処理中です§r — 少し待ってからもう一度");
            return;
        }
        Runnable endPull = () -> playerGate.endPull(playerId);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (controlRsp == null) {
            player.sendMessage("FuguCore が利用できません");
            endPull.run();
            return;
        }
        if (activeContext(controlRsp.getProvider()).isEmpty()) {
            player.sendMessage("経済が有効ではありません");
            endPull.run();
            return;
        }
        String sessionBlock = sessionBlockNotice(playerId);
        if (sessionBlock != null) {
            player.sendMessage(sessionBlock);
            endPull.run();
            return;
        }
        Optional<GachaTicketItems.Rarity> ticketRarity =
                GachaTicketItems.Rarity.parse(ticketRarityName);
        if (ticketRarity.isEmpty()) {
            player.sendMessage("不明なチケットレア: " + ticketRarityName);
            endPull.run();
            return;
        }
        if (ticketRarity.get() == GachaTicketItems.Rarity.GOKUJO) {
            pullGokujoInternal(player, hand, true, endPull);
            return;
        }
        if (!InventoryFit.hasEmptyStorageSlot(player.getInventory())) {
            player.sendMessage("§cインベントリに空きがありません（開封には空きスロットが必要）");
            endPull.run();
            return;
        }
        ItemStack held = player.getInventory().getItem(hand);
        Optional<String> pdc = GachaTicketPdc.readRarityName(held);
        if (pdc.isEmpty() || !pdc.get().equalsIgnoreCase(ticketRarityName)) {
            player.sendMessage("ガチャチケットが見つかりません");
            endPull.run();
            return;
        }
        if (!ledgerBacked()) {
            player.sendMessage("§c台帳が利用できません（運営確認中）");
            endPull.run();
            return;
        }
        if (hasUnresolvedConsumption(playerId) || hasBlockingPayment(playerId)) {
            player.sendMessage("§c未確定の処理があります — 運営確認中です");
            endPull.run();
            return;
        }
        GachaTicketItems.Rarity rarity = ticketRarity.get();
        String attemptId = UUID.randomUUID().toString();
        consumeTicketWithProof(
                player, 1, rarity, "SINGLE_CLASSIC", attemptId, null,
                verified -> {
                    PreparedSession prep =
                            prepareSession(
                                    playerId, player.getName(), rarity, false, "CLASSIC", null,
                                    attemptId);
                    var row = sessions.toRow(prep.session(), null, attemptId);
                    ledgerDb.executor()
                            .submit(
                                    () -> {
                                        boolean ok =
                                                fulfillConsumption(
                                                        new GachaLedgerDb.ConsumptionFulfillment(
                                                                attemptId, verified, null, null, null,
                                                                java.util.Map.of(rarity.name(), prep.newStreak()),
                                                                row, List.of(), null));
                                        runOnMain(
                                                () -> {
                                                    if (!ok) {
                                                        freezeConsumption(attemptId);
                                                        player.sendMessage(
                                                                "§cチケット消費の確定に失敗しました（運営確認中）");
                                                        endPull.run();
                                                        return;
                                                    }
                                                    sessions.putMemory(prep.session());
                                                    recordPullHistory(
                                                            pullHistoryRow(
                                                                    playerId, "TICKET", prep.rolled(), rarity));
                                                    if (LifeNotes.rareTicket(rarity, prep.rolled().upside())) {
                                                        LifeNotes.rarePull(playerId, player.getName());
                                                    }
                                                    openSessionGui(player, prep.session());
                                                });
                                    });
                },
                endPull);
    }

    /** Real-world prize ticket: 0.0001% gate then prize roll; miss otherwise. */
    public void pullGokujo(Player player, EquipmentSlot hand) {
        pullGokujoInternal(player, hand, false, null);
    }

    private void pullGokujoInternal(
            Player player, EquipmentSlot hand, boolean alreadyGated, Runnable gatedCleanup) {
        UUID playerId = player == null ? null : player.getUniqueId();
        Runnable endPull =
                () -> {
                    if (alreadyGated) {
                        if (gatedCleanup != null) {
                            gatedCleanup.run();
                        }
                    } else if (playerId != null) {
                        playerGate.endPull(playerId);
                    }
                };
        if (player == null) {
            endPull.run();
            return;
        }
        if (!alreadyGated && !playerGate.tryBeginPull(playerId)) {
            player.sendMessage("§eガチャ処理中です§r — 少し待ってからもう一度");
            return;
        }
        ItemStack held = player.getInventory().getItem(hand);
        Optional<String> pdc = GachaTicketPdc.readRarityName(held);
        if (pdc.isEmpty() || !pdc.get().equalsIgnoreCase("GOKUJO")) {
            player.sendMessage("極上チケットが見つかりません");
            endPull.run();
            return;
        }
        if (!ledgerBacked()) {
            player.sendMessage("§c台帳が利用できません（運営確認中）");
            endPull.run();
            return;
        }
        // B-279 A-5 (EC72): live/corrupt session also blocks the gokujo path (previously ungated).
        String sessionBlock = sessionBlockNotice(playerId);
        if (sessionBlock != null) {
            player.sendMessage(sessionBlock);
            endPull.run();
            return;
        }
        if (hasUnresolvedConsumption(playerId)) {
            player.sendMessage("§c未確定の処理があります — 運営確認中です");
            endPull.run();
            return;
        }
        String attemptId = UUID.randomUUID().toString();
        consumeTicketWithProof(
                player, 1, GachaTicketItems.Rarity.GOKUJO, "GOKUJO", attemptId, null,
                verified -> {
                    GokujoPrep prep;
                    try {
                        prep = prepareGokujo(player, attemptId);
                    } catch (RuntimeException ex) {
                        plugin.getLogger()
                                .log(
                                        Level.WARNING,
                                        "gokujo prepare failed player=" + playerId
                                                + " attempt=" + attemptId,
                                        ex);
                        freezeConsumption(attemptId);
                        player.sendMessage("§c極上チケットの準備に失敗しました（運営確認中）");
                        endPull.run();
                        return;
                    }
                    // Fix-5 (A-7): the prepare outcome must be durably persisted and read back
                    // matching before any fulfillment TX / win announcement may proceed.
                    if (!persistGokujoPrepare(playerId, attemptId, prep)) {
                        freezeConsumption(attemptId);
                        player.sendMessage("§c極上チケットの準備保存に失敗しました（運営確認中）");
                        endPull.run();
                        return;
                    }
                    ledgerDb.executor()
                            .submit(
                                    () -> {
                                        boolean ok =
                                                fulfillConsumption(
                                                        new GachaLedgerDb.ConsumptionFulfillment(
                                                                attemptId, verified, null, null, null,
                                                                java.util.Map.of(), null, List.of(),
                                                                prep.row()));
                                        runOnMain(
                                                () -> {
                                                    if (!ok) {
                                                        freezeConsumption(attemptId);
                                                        player.sendMessage(
                                                                "§c極上チケット消費の確定に失敗しました（運営確認中）");
                                                    } else {
                                                        // TX committed: only now may the win/miss fire.
                                                        recordPullHistory(gokujoHistoryRow(playerId, prep));
                                                        if (prep.resolution() != null
                                                                && prep.resolution().hit()) {
                                                            announceGokujoWin(player, prep);
                                                        } else {
                                                            GachaFx.gokujoMiss(
                                                                    player,
                                                                    gokujoPrizes.winChanceLabel());
                                                            plugin.getLogger()
                                                                    .info(
                                                                            "gokujo MISS player="
                                                                                    + player.getName());
                                                        }
                                                    }
                                                    endPull.run();
                                                });
                                    });
                },
                endPull);
    }

    private record GokujoPrep(GokujoResolution resolution, GachaLedgerDb.GokujoWinRow row) {}

    private GokujoPrep prepareGokujo(Player player, String consumptionAttemptId) {
        player.sendMessage("§c極上ガチャ§7を開封中…");
        boolean hit =
                plugin.getConfig().getBoolean("gokujo.debug-always-hit", false)
                        || gokujoPrizes.rollHit();
        if (!hit) {
            // Fix-5 (A-7): no miss FX/log here — the outcome is only returned. The miss is shown
            // exactly once, after the prepare row is persisted and the fulfillment TX commits.
            return new GokujoPrep(new GokujoResolution(false, "", "", ""), null);
        }
        GokujoPrizePool.Prize prize = gokujoPrizes.rollPrize();
        String claimId = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        var row =
                new GachaLedgerDb.GokujoWinRow(
                        claimId, consumptionAttemptId, player.getUniqueId().toString(),
                        player.getName(), prize.id(), prize.label(), now, false, null, 0L, null, now);
        // No win messaging/broadcast/FX here: the win row is only rolled/prepared. Announcement
        // fires exclusively from announceGokujoWin after the fulfillment TX commits (design P2).
        return new GokujoPrep(
                new GokujoResolution(true, prize.label(), claimId, prize.id()), row);
    }

    /**
     * B-279 A-7 (EC78) / Fix-5: persists the prepare outcome (hit/miss, claim, prize) linked to
     * the consumption attempt BEFORE the fulfillment TX runs, then reads the row back and
     * verifies player/hit/claim/prize match. Returns {@code true} only when the ledger is
     * available, the upsert succeeded, and the read-back row matches exactly; callers must not
     * submit the fulfillment TX (or announce/history-record anything) when it returns {@code false}.
     */
    private boolean persistGokujoPrepare(UUID playerId, String consumptionAttemptId, GokujoPrep prep) {
        if (prep == null || prep.resolution() == null || playerId == null || !ledgerBacked()) {
            return false;
        }
        GokujoResolution res = prep.resolution();
        String expectedClaimId = res.claimId() == null ? "" : res.claimId();
        String expectedPrizeId = res.prizeId() == null ? "" : res.prizeId();
        String expectedPrizeLabel = res.prizeLabel() == null ? "" : res.prizeLabel();
        try {
            ledgerDb.upsertGokujoPrepareAttempt(
                    new GachaLedgerDb.GokujoPrepareRow(
                            consumptionAttemptId,
                            playerId.toString(),
                            res.hit(),
                            expectedClaimId,
                            expectedPrizeId,
                            expectedPrizeLabel,
                            0L,
                            0L));
            var readBack = ledgerDb.getGokujoPrepareAttempt(consumptionAttemptId);
            if (readBack.isEmpty()) {
                plugin.getLogger()
                        .warning(
                                "gokujo prepare read-back missing player=" + playerId
                                        + " attempt=" + consumptionAttemptId);
                return false;
            }
            GachaLedgerDb.GokujoPrepareRow stored = readBack.get();
            boolean matches =
                    Objects.equals(stored.playerUuid(), playerId.toString())
                            && stored.hit() == res.hit()
                            && Objects.equals(stored.claimId(), expectedClaimId)
                            && Objects.equals(stored.prizeId(), expectedPrizeId)
                            && Objects.equals(stored.prizeLabel(), expectedPrizeLabel);
            if (!matches) {
                plugin.getLogger()
                        .warning(
                                "gokujo prepare read-back mismatch player=" + playerId
                                        + " attempt=" + consumptionAttemptId);
            }
            return matches;
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "gokujo prepare persist failed player=" + playerId
                                    + " attempt=" + consumptionAttemptId,
                            ex);
            return false;
        }
    }

    /**
     * Fires the gokujo win FX/messages/broadcast. Call ONLY after the fulfillment TX containing
     * the win row has committed successfully, so a rolled-back TX never announces a phantom win.
     */
    private void announceGokujoWin(Player player, GokujoPrep prep) {
        if (player == null || prep == null || !prep.resolution().hit() || prep.row() == null) {
            return;
        }
        String prizeLabel = prep.resolution().prizeLabel();
        String claimId = prep.resolution().claimId();
        String prizeId = prep.row().prizeId();
        GachaFx.gokujoWin(player, prizeLabel, plugin);
        player.sendMessage(
                "§6✦ 極上当選§r: §e" + prizeLabel + "§r — 管理者が発送します（claim §f" + claimId + "§r）");
        player.sendMessage("§7Discord / 鯖主に連絡し、受取方法を確認してください。");
        Bukkit.broadcast(
                Component.text(
                        "✦ " + player.getName() + " が極上ガチャで「" + prizeLabel + "」を当てた！",
                        NamedTextColor.GOLD));
        plugin.getLogger()
                .warning(
                        "GOKUJO WIN claim="
                                + claimId
                                + " player="
                                + player.getName()
                                + " prize="
                                + prizeId
                                + " ("
                                + prizeLabel
                                + ")");
        for (Player op : Bukkit.getOnlinePlayers()) {
            if (op.isOp()) {
                op.sendMessage(
                        "§c[極上当選] §e"
                                + player.getName()
                                + " §7→ §f"
                                + prizeLabel
                                + " §8(claim "
                                + claimId
                                + ") §7/gacha gokujo fulfill "
                                + claimId);
            }
        }
    }

    /**
     * Authoritative ticket batch open (1..10) guarded by {@code playerGate}.
     * Consumes real PDC-verified tickets of {@code rarity}, uses the exact same bands/pity/prize
     * pool and {@code fugu:gacha_prize} stamping, and safely delivers via {@code deliverOrPending}.
     */
    public void openTicketBatch(
            Player player,
            GachaTicketItems.Rarity rarity,
            int maxCount,
            Consumer<BatchPullResult> callback) {
        openTicketBatch(player, rarity, maxCount, callback, null);
    }

    public void openTicketBatch(
            Player player,
            GachaTicketItems.Rarity rarity,
            int maxCount,
            Consumer<BatchPullResult> callback,
            CompanionTxContext companion) {
        if (player == null) {
            invokeBatchCallback(callback, BatchPullResult.failure(rarity, "プレイヤーが無効です"));
            return;
        }
        if (player.getGameMode() == GameMode.CREATIVE) {
            String msg = "クリエイティブではガチャチケットを使えません";
            if (callback == null) {
                player.sendMessage(msg);
            }
            invokeBatchCallback(callback, BatchPullResult.failure(rarity, msg));
            return;
        }
        if (rarity == null) {
            String msg = "不明なチケットレアです";
            if (callback == null) {
                player.sendMessage(msg);
            }
            invokeBatchCallback(callback, BatchPullResult.failure(null, msg));
            return;
        }
        if (!isMultiOpenAllowed(rarity, maxCount)) {
            String msg = "§c極上チケットはまとめて開封できません（1枚ずつ開封してください）";
            if (callback == null) {
                player.sendMessage(msg);
            }
            invokeBatchCallback(callback, BatchPullResult.failure(rarity, msg));
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!ledgerBacked()) {
            String msg = "§c台帳が利用できません（運営確認中）";
            if (callback == null) {
                player.sendMessage(msg);
            }
            invokeBatchCallback(callback, BatchPullResult.failure(rarity, msg));
            return;
        }
        if (!playerGate.tryBeginPull(playerId)) {
            String msg = "§eガチャ処理中です§r — 少し待ってからもう一度";
            if (callback == null) {
                player.sendMessage(msg);
            }
            invokeBatchCallback(callback, BatchPullResult.failure(rarity, msg));
            return;
        }
        Runnable endPull = () -> playerGate.endPull(playerId);
        String attemptId =
                companion != null
                                && companion.requestId() != null
                                && GachaWireCodec.isValidRequestId(companion.requestId())
                        ? GachaLedgerDb.derivedTicketAttemptId(
                                playerId.toString(), companion.requestId())
                        : UUID.randomUUID().toString();
        try {
            String sessionBlock = sessionBlockNotice(playerId);
            if (sessionBlock != null) {
                String msg = sessionBlock;
                if (callback == null) {
                    player.sendMessage(msg);
                }
                endPull.run();
                invokeBatchCallback(callback, BatchPullResult.failure(rarity, msg));
                return;
            }
            if (hasUnresolvedConsumption(playerId) || hasBlockingPayment(playerId)) {
                String msg = "§c未確定の処理があります — 運営確認中です";
                if (callback == null) {
                    player.sendMessage(msg);
                }
                endPull.run();
                invokeBatchCallback(callback, BatchPullResult.failure(rarity, msg));
                return;
            }
            if (rarity == GachaTicketItems.Rarity.GOKUJO) {
                consumeTicketWithProof(
                        player, 1, rarity, "GOKUJO", attemptId, companion,
                        verified -> {
                            GokujoPrep prep;
                            try {
                                prep = prepareGokujo(player, attemptId);
                            } catch (RuntimeException ex) {
                                plugin.getLogger()
                                        .log(
                                                Level.WARNING,
                                                "gokujo prepare failed player=" + playerId
                                                        + " attempt=" + attemptId,
                                                ex);
                                String msg = "極上チケットの準備に失敗しました（運営確認中）";
                                freezeConsumption(attemptId);
                                if (callback == null) {
                                    player.sendMessage("§c" + msg);
                                }
                                endPull.run();
                                invokeBatchCallback(
                                        callback, BatchPullResult.failure(rarity, msg));
                                return;
                            }
                            // Fix-5 (A-7): persist + read-back verify before the fulfillment TX;
                            // on failure freeze only — no TX submit, no success callback, no
                            // win announcement or history record.
                            if (!persistGokujoPrepare(playerId, attemptId, prep)) {
                                String msg = "極上チケットの準備保存に失敗しました（運営確認中）";
                                freezeConsumption(attemptId);
                                if (callback == null) {
                                    player.sendMessage("§c" + msg);
                                }
                                endPull.run();
                                invokeBatchCallback(
                                        callback, BatchPullResult.failure(rarity, msg));
                                return;
                            }
                            ledgerDb.executor()
                                    .submit(
                                            () -> {
                                                boolean ok =
                                                        fulfillConsumption(
                                                                new GachaLedgerDb.ConsumptionFulfillment(
                                                                        attemptId, verified, null, null, null,
                                                                        java.util.Map.of(), null, List.of(),
                                                                        prep.row()));
                                                runOnMain(
                                                        () -> {
                                                            if (!ok) {
                                                                // B-279 A-7 (EC78): TX failed — freeze and
                                                                // report failure only (never a win result).
                                                                freezeConsumption(attemptId);
                                                                endPull.run();
                                                                invokeBatchCallback(
                                                                        callback,
                                                                        BatchPullResult.failure(
                                                                                rarity,
                                                                                "極上チケットの消費確定に失敗しました（運営確認中）"));
                                                                return;
                                                            }
                                                            // TX committed: only now may the win/miss fire.
                                                            recordPullHistory(
                                                                    gokujoHistoryRow(playerId, prep));
                                                            GokujoResolution res = prep.resolution();
                                                            if (res != null && res.hit()) {
                                                                announceGokujoWin(player, prep);
                                                            } else {
                                                                GachaFx.gokujoMiss(
                                                                        player,
                                                                        gokujoPrizes.winChanceLabel());
                                                                plugin.getLogger()
                                                                        .info(
                                                                                "gokujo MISS player="
                                                                                        + player.getName());
                                                            }
                                                            endPull.run();
                                                            String tier =
                                                                    classifyOutcomeTier(
                                                                            rarity, 0, false, res.hit());
                                                            GachaWireCodec.PullOutcome outcome =
                                                                    new GachaWireCodec.PullOutcome(
                                                                            res.hit()
                                                                                    ? Material.NETHER_STAR.name()
                                                                                    : Material.PAPER.name(),
                                                                            res.hit()
                                                                                    ? res.prizeLabel()
                                                                                    : "ハズレ",
                                                                            "極上抽選", 0, tier,
                                                                            rarity.name(), false, false,
                                                                            res.hit(),
                                                                            res.hit() ? res.prizeLabel() : "");
                                                            String notice;
                                                            if (res.hit()) {
                                                                notice = "✦ 極上当選: " + res.prizeLabel();
                                                            } else {
                                                                notice =
                                                                        "極上ガチャ: ハズレ（"
                                                                                + gokujoPrizes.winChanceLabel()
                                                                                + "%の壁）";
                                                            }
                                                            invokeBatchCallback(
                                                                    callback,
                                                                    new BatchPullResult(
                                                                            true, notice, rarity, 1, 1, tier,
                                                                            res.hit(), false, false,
                                                                            buildReelStrip(List.of(outcome)),
                                                                            List.of(outcome)));
                                                        });
                                            });
                        },
                        () -> {
                            endPull.run();
                            invokeBatchCallback(
                                    callback,
                                    BatchPullResult.failure(rarity, "極上チケットが見つかりません"));
                        });
                return;
            }
            int limit = clampBatchCount(maxCount);
            if (!InventoryFit.hasEmptyStorageSlot(player.getInventory())) {
                String msg = "§cインベントリに空きがありません（開封には空きスロットが必要）";
                if (callback == null) {
                    player.sendMessage(msg);
                }
                endPull.run();
                invokeBatchCallback(callback, BatchPullResult.failure(rarity, msg));
                return;
            }
            boolean companionNewSingle =
                    companion != null && companion.newClient() && limit == 1;
            String pullMode =
                    companionNewSingle
                            ? "SINGLE_COMPANION_NEW"
                            : (companion != null && limit <= 1 ? "SINGLE_COMPANION_LEGACY" : "BATCH_MULTI");
            consumeTicketWithProof(
                    player, limit, rarity, pullMode, attemptId, companion,
                    verified -> {
                        if (companionNewSingle) {
                            PreparedSession prep =
                                    prepareSession(
                                            playerId, player.getName(), rarity, false, "COMPANION",
                                            null, attemptId);
                            var row = sessions.toRow(prep.session(), null, attemptId);
                            ledgerDb.executor()
                                    .submit(
                                            () -> {
                                                boolean ok =
                                                        fulfillConsumption(
                                                                new GachaLedgerDb.ConsumptionFulfillment(
                                                                        attemptId, verified, null, null, null,
                                                                        java.util.Map.of(
                                                                                rarity.name(), prep.newStreak()),
                                                                        row, List.of(), null));
                                                runOnMain(
                                                        () -> {
                                                            if (!ok) {
                                                                freezeConsumption(attemptId);
                                                                endPull.run();
                                                                invokeBatchCallback(
                                                                        callback,
                                                                        BatchPullResult.failure(
                                                                                rarity, "ガチャ失敗（処理エラー）"));
                                                                return;
                                                            }
                                                            sessions.putMemory(prep.session());
                                                            recordPullHistory(
                                                                    pullHistoryRow(
                                                                            playerId, "TICKET", prep.rolled(),
                                                                            rarity));
                                                            BatchRoll single =
                                                                    new BatchRoll(
                                                                            List.of(prep.rolled()), null,
                                                                            java.util.Map.of());
                                                            BatchPullResult result =
                                                                    buildBatchResult(
                                                                            player, rarity, 1, 1, single, false);
                                                            endPull.run();
                                                            invokeBatchCallback(callback, result);
                                                        });
                                            });
                            return;
                        }
                        BatchRoll roll = rollBatchPrizes(playerId, player.getName(), rarity, verified);
                        List<GachaLedgerDb.DeliveryEntitlementRow> deliveries =
                                batchDeliveries(playerId, roll, attemptId, null, pullMode);
                        ledgerDb.executor()
                                .submit(
                                        () -> {
                                            boolean ok =
                                                    fulfillConsumption(
                                                            new GachaLedgerDb.ConsumptionFulfillment(
                                                                    attemptId, verified, null, null, null,
                                                                    roll.pityStreakByRarity(), null,
                                                                    deliveries, null));
                                            runOnMain(
                                                    () -> {
                                                        if (!ok) {
                                                            freezeConsumption(attemptId);
                                                            endPull.run();
                                                            invokeBatchCallback(
                                                                    callback,
                                                                    BatchPullResult.failure(
                                                                            rarity, "ガチャ失敗（処理エラー）"));
                                                            return;
                                                        }
                                                        recordBatchHistory(playerId, roll, "MULTI", rarity);
                                                        for (var d : deliveries) {
                                                            dispatchPendingDelivery(player, d.deliveryId());
                                                        }
                                                        BatchPullResult result =
                                                                buildBatchResult(
                                                                        player, rarity, limit, verified, roll,
                                                                        callback == null);
                                                        endPull.run();
                                                        invokeBatchCallback(callback, result);
                                                    });
                                        });
                    },
                    () -> {
                        endPull.run();
                        invokeBatchCallback(
                                callback,
                                BatchPullResult.failure(
                                        rarity,
                                        "§c" + GachaJaNames.ticketRarity(rarity) + "§c チケットを持っていません"));
                    });
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "gacha batch open failed player=" + playerId, ex);
            endPull.run();
            invokeBatchCallback(callback, BatchPullResult.failure(rarity, "ガチャ失敗（処理エラー）"));
        }
    }

    /** Delivery rows for a consumed batch (parent per prize + optional free child). */
    private List<GachaLedgerDb.DeliveryEntitlementRow> batchDeliveries(
            UUID playerId, BatchRoll roll, String attemptId, String paymentAttemptId,
            String pullMode) {
        String parentKind =
                "SINGLE_COMPANION_LEGACY".equals(pullMode) || "LEGACY_PULL".equals(pullMode)
                        ? "LEGACY_PULL"
                        : "BATCH";
        List<GachaLedgerDb.DeliveryEntitlementRow> out = new ArrayList<>();
        int index = 0;
        for (RolledPrize rolled : roll.rolls()) {
            index++;
            out.add(
                    deliveryRow(
                            UUID.randomUUID().toString(), playerId, rolled.stack(),
                            attemptId + ":" + index, attemptId, paymentAttemptId, parentKind,
                            paymentAttemptId != null ? paymentAttemptId : attemptId, false));
        }
        if (roll.freeChild() != null) {
            out.add(
                    deliveryRow(
                            UUID.randomUUID().toString(), playerId, roll.freeChild().stack(),
                            attemptId + ":free", attemptId, paymentAttemptId, parentKind,
                            paymentAttemptId != null ? paymentAttemptId : attemptId, true));
        }
        return out;
    }

    /**
     * Companion-mode coin pull: identical atomic SINK charge ({@code postSinkChargeAsync}) +
     * authoritative {@code bands}/{@code pity}/{@code prizes} + {@code deliverOrPending}, pushing
     * the animated reveal directly to {@link GachaCompanionBridge} instead of vanilla chest GUI.
     */
    public void pullCommonForCompanion(Player player, Consumer<BatchPullResult> callback) {
        pullCommonForCompanion(player, callback, null);
    }

    public void pullCommonForCompanion(
            Player player, Consumer<BatchPullResult> callback, CompanionTxContext companion) {
        if (player == null) {
            invokeBatchCallback(
                    callback, BatchPullResult.failure(GachaTicketItems.Rarity.COMMON, "プレイヤーが無効です"));
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!ledgerBacked()) {
            invokeBatchCallback(
                    callback,
                    BatchPullResult.failure(
                            GachaTicketItems.Rarity.COMMON, "台帳が利用できません（運営確認中）"));
            return;
        }
        if (!playerGate.tryBeginPull(playerId)) {
            invokeBatchCallback(
                    callback,
                    BatchPullResult.failure(
                            GachaTicketItems.Rarity.COMMON, "ガチャ処理中です — 少し待ってからもう一度"));
            return;
        }
        boolean handedOff = false;
        BatchPullResult syncFailure = null;
        boolean newClient = companion != null && companion.newClient();
        String actionKind = newClient ? "COIN_COMPANION_NEW" : "COIN_COMPANION_LEGACY";
        try {
            long cost = pullCostMinor();
            RegisteredServiceProvider<CurrencyService> currencyRsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            RegisteredServiceProvider<ControlPlaneService> controlRsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (currencyRsp == null || controlRsp == null) {
                syncFailure =
                        BatchPullResult.failure(GachaTicketItems.Rarity.COMMON, "FuguCore が利用できません");
                return;
            }
            Optional<ControlContext> ctxOpt = activeContext(controlRsp.getProvider());
            if (ctxOpt.isEmpty()) {
                syncFailure =
                        BatchPullResult.failure(GachaTicketItems.Rarity.COMMON, "経済が有効ではありません");
                return;
            }
            String sessionBlock = sessionBlockNotice(playerId);
            if (sessionBlock != null) {
                syncFailure =
                        BatchPullResult.failure(GachaTicketItems.Rarity.COMMON, sessionBlock);
                return;
            }
            if (!InventoryFit.hasEmptyStorageSlot(player.getInventory())) {
                syncFailure =
                        BatchPullResult.failure(
                                GachaTicketItems.Rarity.COMMON, "インベントリに空きがありません（空きスロットが必要）");
                return;
            }
            ControlContext ctx = ctxOpt.get();
            CurrencyService currency = currencyRsp.getProvider();
            String playerName = player.getName();
            String idem =
                    companion != null
                                    && companion.requestId() != null
                                    && GachaWireCodec.isValidRequestId(companion.requestId())
                            ? GachaLedgerDb.derivedChargeIdemKey(
                                    playerId.toString(), companion.requestId())
                            : "gacha-common-" + playerId + "-" + UUID.randomUUID();
            if (GachaPaymentPolicy.isZeroCost(cost)) {
                // Design 3.1: single TX (FULFILLED_ZERO_COST + companion PENDING + business
                // rows + ack OK). Business rows are prepared purely against the prototype id.
                ZeroCostPayment zeroCost =
                        prepareZeroCostPayment(
                                playerId, actionKind, cost, currentPeriodId(), 1,
                                (int) cost, null, -1L, idem, ctx, companion, idem);
                BatchPullResult zeroResult =
                        fulfillCompanionCoin(
                                player, zeroCost.attemptId(), newClient, true,
                                fulfillment -> fulfillZeroCostPaymentLedger(zeroCost, fulfillment));
                if (zeroResult == null) {
                    zeroResult =
                            BatchPullResult.failure(
                                    GachaTicketItems.Rarity.COMMON, "ガチャ失敗（処理エラー）");
                }
                invokeBatchCallback(callback, zeroResult);
                return;
            }
            final String paymentAttemptId =
                    beginPaymentLedger(
                            playerId, actionKind, cost, currentPeriodId(), 1,
                            (int) cost, null, -1L, idem, ctx, companion, idem);
            CompletableFuture<CurrencyService.PostingResult> chargeFuture =
                    currency.postSinkChargeAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(idem),
                                    new PlayerId(playerId.toString()),
                                    SINK_ACCOUNT,
                                    Money.ofMinor(currencyId, cost),
                                    ctx,
                                    "gacha_common"));
            TrackedOp op =
                    new TrackedOp(
                            chargeFuture,
                            res -> settleCompanionCoinOffline(
                                    playerId, playerName, paymentAttemptId, newClient, companion));
            inFlightOps.add(op);
            chargeFuture.whenComplete(
                    (result, err) -> {
                        boolean scheduled =
                                runOnMain(
                                        () -> {
                                            inFlightOps.remove(op);
                                            if (!op.handled.compareAndSet(false, true)) {
                                                playerGate.endPull(playerId);
                                                return;
                                            }
                                            BatchPullResult batchResult = null;
                                            boolean confirmed = false;
                                            boolean settled = false;
                                            try {
                                                if (!confirmPaymentLedger(paymentAttemptId, result, err)) {
                                                    String detail =
                                                            err != null
                                                                    ? err.getMessage()
                                                                    : result == null
                                                                            ? "null"
                                                                            : result.errorCode().name();
                                                    batchResult =
                                                            BatchPullResult.failure(
                                                                    GachaTicketItems.Rarity.COMMON,
                                                                    "コインガチャ失敗: " + detail);
                                                } else {
                                                    confirmed = true;
                                                    if (!player.isOnline()) {
                                                        settleCompanionCoinOffline(
                                                                playerId, playerName, paymentAttemptId,
                                                                newClient, companion);
                                                        settled = true;
                                                    } else if (sessions.get(playerId) != null
                                                            || sessions.isCorruptSession(playerId)) {
                                                        plugin.getLogger()
                                                                .warning(
                                                                        "gacha companion pull skipped due to existing session player="
                                                                                + playerId);
                                                        batchResult =
                                                                BatchPullResult.failure(
                                                                        GachaTicketItems.Rarity.COMMON,
                                                                        "未完了のガチャがあります — /gacha resume");
                                                    } else {
                                                        batchResult =
                                                                fulfillCompanionCoin(
                                                                        player, paymentAttemptId, newClient,
                                                                        false);
                                                        settled = batchResult != null;
                                                    }
                                                }
                                            } catch (RuntimeException ex) {
                                                plugin.getLogger()
                                                        .log(
                                                                Level.WARNING,
                                                                "gacha companion pull failed player=" + playerId,
                                                                ex);
                                                batchResult =
                                                        BatchPullResult.failure(
                                                                GachaTicketItems.Rarity.COMMON,
                                                                "ガチャ失敗（処理エラー）");
                                            } finally {
                                                playerGate.endPull(playerId);
                                            }
                                            if (confirmed && !settled && batchResult != null) {
                                                // Business failure after confirmed charge: refund comp.
                                                refundCompensate(
                                                        paymentAttemptId,
                                                        "companion coin fulfillment failed");
                                            }
                                            if (batchResult != null && player.isOnline()) {
                                                invokeBatchCallback(callback, batchResult);
                                            }
                                        });
                        if (!scheduled) {
                            inFlightOps.remove(op);
                            playerGate.endPull(playerId);
                            if (op.handled.compareAndSet(false, true)
                                    && confirmPaymentLedger(paymentAttemptId, result, err)) {
                                dispatchOfflineShutdownTask(
                                        () -> settleCompanionCoinOffline(
                                                playerId, playerName, paymentAttemptId, newClient, companion),
                                        () -> settleCompanionCoinOffline(
                                                playerId, playerName, paymentAttemptId, newClient, companion));
                            }
                        }
                    });
            handedOff = true;
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.WARNING, "gacha companion pull failed player=" + playerId, ex);
            syncFailure =
                    BatchPullResult.failure(GachaTicketItems.Rarity.COMMON, "ガチャ失敗（処理エラー）");
        } finally {
            if (!handedOff) {
                playerGate.endPull(playerId);
            }
        }
        if (syncFailure != null) {
            invokeBatchCallback(callback, syncFailure);
        }
    }

    /**
     * Fulfills a confirmed companion coin charge. New client: COMPANION session + pity in the
     * payment TX. Legacy client: LEGACY_PULL entitlements (parent + free child) + pity in the TX.
     * Returns null on fulfillment failure (caller runs refund compensation).
     */
    private BatchPullResult fulfillCompanionCoin(
            Player player, String paymentAttemptId, boolean newClient, boolean zeroCost) {
        return fulfillCompanionCoin(
                player, paymentAttemptId, newClient, zeroCost, this::fulfillPaymentLedger);
    }

    private BatchPullResult fulfillCompanionCoin(
            Player player, String paymentAttemptId, boolean newClient, boolean zeroCost,
            PaymentFulfiller fulfiller) {
        UUID playerId = player.getUniqueId();
        if (newClient) {
            PreparedSession prep =
                    prepareSession(
                            playerId, player.getName(), GachaTicketItems.Rarity.COMMON, false,
                            "COMPANION", paymentAttemptId, null);
            if (!fulfillCoinSession(prep, paymentAttemptId, fulfiller)) {
                return null;
            }
            sessions.putMemory(prep.session());
            if (LifeNotes.rareTicket(
                    GachaTicketItems.Rarity.COMMON, prep.rolled().upside())) {
                LifeNotes.rarePull(playerId, player.getName());
            }
            BatchRoll single = new BatchRoll(List.of(prep.rolled()), null, java.util.Map.of());
            return buildBatchResult(player, GachaTicketItems.Rarity.COMMON, 1, 1, single, false);
        }
        BatchRoll roll =
                rollBatchPrizes(playerId, player.getName(), GachaTicketItems.Rarity.COMMON, 1);
        List<GachaLedgerDb.DeliveryEntitlementRow> deliveries =
                batchDeliveries(playerId, roll, paymentAttemptId, paymentAttemptId, "LEGACY_PULL");
        boolean ok =
                fulfiller.fulfill(
                        new GachaLedgerDb.PaymentFulfillment(
                                paymentAttemptId, null, null, null, null, playerId, "COMMON",
                                roll.pityStreakByRarity().get("COMMON"), null, deliveries));
        if (!ok) {
            return null;
        }
        recordBatchHistory(
                playerId, roll, "COIN_COMPANION", GachaTicketItems.Rarity.COMMON);
        for (var d : deliveries) {
            dispatchPendingDelivery(player, d.deliveryId());
        }
        return buildBatchResult(player, GachaTicketItems.Rarity.COMMON, 1, 1, roll, false);
    }

    private void settleCompanionCoinOffline(
            UUID playerId, String playerName, String paymentAttemptId, boolean newClient,
            CompanionTxContext companion) {
        if (paymentAttemptId == null) {
            return;
        }
        if (newClient) {
            settlePullOffline(playerId, playerName, paymentAttemptId, "COMPANION", companion);
            return;
        }
        // Legacy offline: entitlements only (no session), claimed on next join.
        BatchRoll roll =
                rollBatchPrizes(playerId, playerName, GachaTicketItems.Rarity.COMMON, 1);
        List<GachaLedgerDb.DeliveryEntitlementRow> deliveries =
                batchDeliveries(playerId, roll, paymentAttemptId, paymentAttemptId, "LEGACY_PULL");
        boolean ok =
                fulfillPaymentLedger(
                        new GachaLedgerDb.PaymentFulfillment(
                                paymentAttemptId, null, null, null, null, playerId, "COMMON",
                                roll.pityStreakByRarity().get("COMMON"), null, deliveries));
        if (!ok) {
            refundCompensate(paymentAttemptId, "legacy companion offline fulfillment failed");
        } else {
            recordBatchHistory(
                    playerId, roll, "COIN_COMPANION", GachaTicketItems.Rarity.COMMON);
        }
    }

    /** Pure prize roll: no pity write, no delivery (callers commit both in their TX). */
    private RolledPrize rollPrizeOnly(
            UUID playerId,
            String playerName,
            GachaTicketItems.Rarity rarity,
            boolean freeSpin,
            GachaLevelBands.LevelRoll levelRoll,
            boolean force) {
        Material material = prizes.rollItem();
        Enchantment enchant = prizes.rollEnchant();
        GachaPrizePool.Prize prize = prizes.buildPrize(material, enchant, levelRoll.level());
        ItemStack stack = prize.stack();
        GachaSessionStore.ensureGachaPrizeTag(stack);
        boolean pityHit = force && levelRoll.upside();
        String itemNameJa = PLAIN.serialize(GachaJaNames.material(material));
        String enchantNameJa = PLAIN.serialize(GachaJaNames.enchant(enchant));
        String tier = classifyOutcomeTier(rarity, levelRoll.level(), levelRoll.upside(), false);
        GachaWireCodec.PullOutcome outcome =
                new GachaWireCodec.PullOutcome(
                        prize.materialName(), itemNameJa, enchantNameJa, levelRoll.level(), tier,
                        rarity.name(), pityHit, freeSpin, false, "");
        return new RolledPrize(
                outcome, levelRoll.upside(), stack, prize.materialName(), prize.enchantLabel(),
                prize.enchantKey());
    }

    /** Prepares a session + its pity outcome without writing anything (TX decides durability). */
    private PreparedSession prepareSession(
            UUID playerId,
            String playerName,
            GachaTicketItems.Rarity rarity,
            boolean freeSpin,
            String origin,
            String paymentAttemptId,
            String consumptionAttemptId) {
        int streakBefore = pity.get(playerId, rarity);
        boolean force = streakBefore + 1 >= pity.threshold();
        GachaLevelBands.LevelRoll levelRoll = bands.roll(rarity, force);
        RolledPrize rolled = rollPrizeOnly(playerId, playerName, rarity, freeSpin, levelRoll, force);
        int newStreak = levelRoll.upside() ? 0 : streakBefore + 1;
        GachaSessionStore.Session session =
                new GachaSessionStore.Session(
                        playerId,
                        rarity.name(),
                        levelRoll.level(),
                        levelRoll.upside(),
                        force && levelRoll.upside(),
                        rolled.materialName(),
                        rolled.enchantLabel(),
                        rolled.enchantKey(),
                        rolled.stack(),
                        System.currentTimeMillis(),
                        "COMPANION".equals(origin),
                        false,
                        freeSpin,
                        UUID.randomUUID().toString(),
                        origin,
                        0L,
                        "LEGACY_CLASSIC".equals(origin));
        return new PreparedSession(session, rolled, newStreak, paymentAttemptId, consumptionAttemptId);
    }

    /** Rolls a same-rarity batch plus the configured free child, tracking the pity streak purely. */
    private BatchRoll rollBatchPrizes(
            UUID playerId, String playerName, GachaTicketItems.Rarity rarity, int openedCount) {
        int streak = pity.get(playerId, rarity);
        int threshold = pity.threshold();
        List<RolledPrize> rolls = new ArrayList<>(openedCount);
        for (int i = 0; i < openedCount; i++) {
            boolean force = streak + 1 >= threshold;
            GachaLevelBands.LevelRoll lr = bands.roll(rarity, force);
            rolls.add(rollPrizeOnly(playerId, playerName, rarity, false, lr, force));
            streak = lr.upside() ? 0 : streak + 1;
        }
        RolledPrize freeChild = null;
        double freeChance = freeSpinChancePercent();
        if (freeChance > 0.0
                && ThreadLocalRandom.current().nextDouble() * 100.0 < freeChance) {
            boolean force = streak + 1 >= threshold;
            GachaLevelBands.LevelRoll lr = bands.roll(rarity, force);
            freeChild = rollPrizeOnly(playerId, playerName, rarity, true, lr, force);
            streak = lr.upside() ? 0 : streak + 1;
        }
        return new BatchRoll(rolls, freeChild, java.util.Map.of(rarity.name(), streak));
    }

    private BatchPullResult buildBatchResult(
            Player player,
            GachaTicketItems.Rarity rarity,
            int requestedCount,
            int openedCount,
            BatchRoll roll,
            boolean sendChatSummary) {
        List<GachaWireCodec.PullOutcome> outcomes = new ArrayList<>();
        boolean pityTriggered = false;
        boolean anyUpside = false;
        int maxLevel = 0;
        for (RolledPrize r : roll.rolls()) {
            outcomes.add(r.outcome());
            if (r.outcome().pity()) pityTriggered = true;
            if (r.upside()) anyUpside = true;
            if (r.outcome().enchantLevel() > maxLevel) maxLevel = r.outcome().enchantLevel();
        }
        boolean freeSpinTriggered = roll.freeChild() != null;
        if (freeSpinTriggered) {
            outcomes.add(roll.freeChild().outcome());
            // B-279 B-11 (HNVS21): the free child's own pity must not mark the whole result as
            // pity-triggered (the "[天井]" label belongs to the opened rolls only).
            if (roll.freeChild().upside()) anyUpside = true;
            if (roll.freeChild().outcome().enchantLevel() > maxLevel) {
                maxLevel = roll.freeChild().outcome().enchantLevel();
            }
        }
        String showcaseTier = highestShowcaseTier(outcomes);
        boolean fakeoutUpgrade =
                rollFakeoutUpgrade(
                        showcaseTier, maxLevel, pityTriggered, false,
                        ThreadLocalRandom.current().nextDouble());
        List<String> reelStrip = buildReelStrip(outcomes);
        if (player != null && player.isOnline()) {
            GachaFx.reveal(player, anyUpside || pityTriggered || fakeoutUpgrade);
            if (freeSpinTriggered) {
                GachaFx.freeSpin(player);
            }
            if (sendChatSummary) {
                sendBatchSummaryChat(player, rarity, openedCount, outcomes, fakeoutUpgrade, freeSpinTriggered);
            }
        }
        GachaWireCodec.PullOutcome best = bestOutcome(outcomes);
        String notice =
                openedCount > 1
                        ? stripLegacyFormatting(rarity.rarityLabel())
                                + " ×" + openedCount + " 開封完了！最高: "
                                + best.itemNameJa()
                                + " (" + best.enchantNameJa() + " Lv" + best.enchantLevel() + ")"
                                + (freeSpinTriggered ? " + 無料スピン！" : "")
                        : best.itemNameJa()
                                + " · "
                                + best.enchantNameJa()
                                + " Lv" + best.enchantLevel()
                                // B-279 B-11 (HNVS21): label only when the displayed best outcome
                                // itself is a pity hit on an opened (non-free) roll.
                                + pityLabelSuffix(best)
                                + (freeSpinTriggered ? " + 無料スピン！" : "");
        return new BatchPullResult(
                true, notice, rarity, requestedCount, openedCount, showcaseTier, fakeoutUpgrade,
                pityTriggered, freeSpinTriggered, reelStrip, outcomes);
    }

    /**
     * B-279 Fix-1 (A-06): B-11 label rule extracted as a pure function — the {@code [天井]}
     * suffix appears only when the displayed best outcome is itself a pity hit on an opened
     * (non-free) roll, never for a free-spin child. Package-private for unit tests.
     */
    static String pityLabelSuffix(GachaWireCodec.PullOutcome best) {
        return best != null && best.pity() && !best.freeSpin() ? " [天井]" : "";
    }

    private BatchPullResult rollAndFinalizeBatch(
            Player player,
            GachaTicketItems.Rarity rarity,
            int requestedCount,
            int openedCount,
            boolean sendChatSummary) {
        BatchRoll roll = rollBatchPrizes(player.getUniqueId(), player.getName(), rarity, openedCount);
        List<RolledPrize> all = new ArrayList<>(roll.rolls());
        if (roll.freeChild() != null) {
            all.add(roll.freeChild());
        }
        for (RolledPrize rolled : all) {
            pity.afterRoll(player.getUniqueId(), rarity, rolled.upside());
            // B-279 D-7 (PL235): judge rarity on the effective (upside-inclusive) tier.
            if (LifeNotes.rareTicket(rarity, rolled.upside())) {
                LifeNotes.rarePull(player.getUniqueId(), player.getName());
            }
            deliverOrPending(player, rolled.stack());
        }
        return buildBatchResult(player, rarity, requestedCount, openedCount, roll, sendChatSummary);
    }

    private record RolledPrize(
            GachaWireCodec.PullOutcome outcome,
            boolean upside,
            ItemStack stack,
            String materialName,
            String enchantLabel,
            String enchantKey) {}

    private RolledPrize rollAndDeliverOne(
            Player player, GachaTicketItems.Rarity rarity, boolean freeSpin) {
        UUID playerId = player.getUniqueId();
        boolean force = pity.shouldForceUpside(playerId, rarity);
        GachaLevelBands.LevelRoll levelRoll = bands.roll(rarity, force);
        RolledPrize rolled = rollPrizeOnly(playerId, player.getName(), rarity, freeSpin, levelRoll, force);
        pity.afterRoll(playerId, rarity, levelRoll.upside());
        // B-279 D-7 (PL235): judge rarity on the effective (upside-inclusive) tier.
        if (LifeNotes.rareTicket(rarity, rolled.upside())) {
            LifeNotes.rarePull(playerId, player.getName());
        }
        deliverOrPending(player, rolled.stack());
        return rolled;
    }

    private void sendBatchSummaryChat(
            Player player,
            GachaTicketItems.Rarity rarity,
            int openedCount,
            List<GachaWireCodec.PullOutcome> outcomes,
            boolean fakeoutUpgrade,
            boolean freeSpinTriggered) {
        if (outcomes.isEmpty()) {
            return;
        }
        if (outcomes.size() == 1) {
            GachaWireCodec.PullOutcome o = outcomes.get(0);
            String tags = (o.pity() ? " §6[天井]" : "") + (o.freeSpin() ? " §e[無料]" : "");
            player.sendMessage(
                    "§d✦ ガチャ §r"
                            + GachaJaNames.ticketRarity(rarity)
                            + "§7 → §f"
                            + o.itemNameJa()
                            + " §7+ §b"
                            + o.enchantNameJa()
                            + " Lv"
                            + o.enchantLevel()
                            + tags);
            return;
        }
        String promo = fakeoutUpgrade ? " §6✦昇格演出!" : "";
        String free = freeSpinTriggered ? " §e+無料スピン!" : "";
        player.sendMessage(
                "§d✦ まとめ開封 §r"
                        + GachaJaNames.ticketRarity(rarity)
                        + "§f ×" + openedCount + "連"
                        + promo
                        + free);
        for (int i = 0; i < outcomes.size(); i++) {
            GachaWireCodec.PullOutcome o = outcomes.get(i);
            String tierColor =
                    switch (o.tier()) {
                        case "GOKUJO" -> "§c§l";
                        case "MYTHIC" -> "§d§l";
                        case "LEGENDARY" -> "§6";
                        case "EPIC" -> "§5";
                        case "RARE" -> "§b";
                        case "UNCOMMON" -> "§a";
                        default -> "§7";
                    };
            String tags = (o.pity() ? " §6[天井]" : "") + (o.freeSpin() ? " §e[無料]" : "");
            player.sendMessage(
                    "  §8#" + (i + 1) + " "
                            + tierColor + "[" + o.tier() + "] §f"
                            + o.itemNameJa()
                            + " §7· §b"
                            + o.enchantNameJa()
                            + " Lv" + o.enchantLevel()
                            + tags);
        }
    }

    private List<String> buildReelStrip(List<GachaWireCodec.PullOutcome> outcomes) {
        if (outcomes == null || outcomes.isEmpty()) {
            return List.of();
        }
        List<String> strip = new ArrayList<>(GachaWireCodec.MAX_REEL_STRIP);
        for (int i = 0; i < GachaWireCodec.MAX_REEL_STRIP; i++) {
            strip.add(prizes.rollItem().name());
        }
        GachaWireCodec.PullOutcome best = bestOutcome(outcomes);
        if (best != null && !best.material().isBlank()) {
            strip.set(12, best.material());
        }
        return List.copyOf(strip);
    }

    private static void invokeBatchCallback(
            Consumer<BatchPullResult> callback, BatchPullResult result) {
        if (callback != null && result != null) {
            callback.accept(result);
        }
    }

    public int countHeldTickets(Player player, GachaTicketItems.Rarity rarity) {
        if (player == null || rarity == null) {
            return 0;
        }
        return countAllHeldTickets(player).getOrDefault(rarity, 0);
    }

    public Map<GachaTicketItems.Rarity, Integer> countAllHeldTickets(Player player) {
        EnumMap<GachaTicketItems.Rarity, Integer> counts =
                new EnumMap<>(GachaTicketItems.Rarity.class);
        for (GachaTicketItems.Rarity r : GachaTicketItems.Rarity.values()) {
            counts.put(r, 0);
        }
        if (player == null) {
            return counts;
        }
        ItemStack[] contents = player.getInventory().getStorageContents();
        if (contents == null) {
            return counts;
        }
        for (ItemStack stack : contents) {
            if (stack == null || stack.getType().isAir() || stack.getAmount() < 1) {
                continue;
            }
            Optional<GachaTicketItems.Rarity> rarity =
                    GachaTicketPdc.readRarityName(stack).flatMap(GachaTicketItems.Rarity::parse);
            if (rarity.isPresent()) {
                counts.merge(rarity.get(), stack.getAmount(), Integer::sum);
            }
        }
        return counts;
    }

    /** Picks the highest-count non-GOKUJO held ticket rarity for {@code /gacha open10}. */
    public Optional<GachaTicketItems.Rarity> pickBestAutoOpenRarity(Player player) {
        return pickBestAutoOpenRarity(countAllHeldTickets(player));
    }

    static Optional<GachaTicketItems.Rarity> pickBestAutoOpenRarity(
            Map<GachaTicketItems.Rarity, Integer> counts) {
        if (counts == null || counts.isEmpty()) {
            return Optional.empty();
        }
        GachaTicketItems.Rarity best = null;
        int bestCount = 0;
        for (GachaTicketItems.Rarity rarity : RARITY_LADDER) {
            if (rarity == GachaTicketItems.Rarity.GOKUJO) {
                continue;
            }
            int c = counts.getOrDefault(rarity, 0);
            if (c > bestCount) {
                bestCount = c;
                best = rarity;
            }
        }
        return Optional.ofNullable(best);
    }

    private static int consumeTicketsFromInventory(
            Player player, GachaTicketItems.Rarity rarity, int maxToConsume) {
        if (player == null || rarity == null || maxToConsume < 1) {
            return 0;
        }
        var inv = player.getInventory();
        ItemStack[] contents = inv.getStorageContents();
        if (contents == null) {
            return 0;
        }
        int remaining = maxToConsume;
        int consumed = 0;
        for (int i = 0; i < contents.length && remaining > 0; i++) {
            ItemStack stack = contents[i];
            if (stack == null || stack.getType().isAir() || stack.getAmount() < 1) {
                continue;
            }
            Optional<GachaTicketItems.Rarity> found =
                    GachaTicketPdc.readRarityName(stack).flatMap(GachaTicketItems.Rarity::parse);
            if (found.isEmpty() || found.get() != rarity) {
                continue;
            }
            int take = Math.min(remaining, stack.getAmount());
            int left = stack.getAmount() - take;
            if (left <= 0) {
                inv.setItem(i, null);
            } else {
                stack.setAmount(left);
                inv.setItem(i, stack);
            }
            remaining -= take;
            consumed += take;
        }
        return consumed;
    }

    public static int clampBatchCount(int requested) {
        return Math.max(1, Math.min(MAX_MULTI_OPEN, requested));
    }

    public static boolean isMultiOpenAllowed(GachaTicketItems.Rarity rarity, int requestedCount) {
        if (rarity == null) {
            return false;
        }
        return rarity != GachaTicketItems.Rarity.GOKUJO || requestedCount <= 1;
    }

    public static Optional<GachaTicketItems.Rarity> parseRarity(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        if ("KANTAMORIMORI".equals(norm)
                || "KANTA_MORIMORI".equals(norm)
                || "かんたもりもり".equals(raw.trim())) {
            return Optional.of(GachaTicketItems.Rarity.MORIMORI);
        }
        if ("極上".equals(raw.trim())) {
            return Optional.of(GachaTicketItems.Rarity.GOKUJO);
        }
        return GachaTicketItems.Rarity.parse(norm);
    }

    public static String classifyOutcomeTier(
            GachaTicketItems.Rarity ticketRarity,
            int enchantLevel,
            boolean upside,
            boolean gokujoWin) {
        if (ticketRarity == GachaTicketItems.Rarity.GOKUJO) {
            return gokujoWin ? "GOKUJO" : "COMMON";
        }
        if (enchantLevel >= 1500
                || ticketRarity == GachaTicketItems.Rarity.MORIMORI) {
            return "MYTHIC";
        }
        if (enchantLevel >= 500
                || ticketRarity == GachaTicketItems.Rarity.LEGENDARY
                || ticketRarity == GachaTicketItems.Rarity.GODLIKE) {
            return "LEGENDARY";
        }
        if (ticketRarity == GachaTicketItems.Rarity.EPIC
                || ticketRarity == GachaTicketItems.Rarity.ULTIMATE) {
            return "EPIC";
        }
        if (ticketRarity == GachaTicketItems.Rarity.RARE) {
            return upside ? "EPIC" : "RARE";
        }
        if (ticketRarity == GachaTicketItems.Rarity.UNCOMMON) {
            return upside ? "RARE" : "UNCOMMON";
        }
        return upside ? "UNCOMMON" : "COMMON";
    }

    public static int tierRank(String tier) {
        if (tier == null) {
            return 0;
        }
        return switch (tier.trim().toUpperCase(Locale.ROOT)) {
            case "GOKUJO" -> 6;
            case "MYTHIC" -> 5;
            case "LEGENDARY" -> 4;
            case "EPIC" -> 3;
            case "RARE" -> 2;
            case "UNCOMMON" -> 1;
            default -> 0;
        };
    }

    public static String highestShowcaseTier(List<GachaWireCodec.PullOutcome> outcomes) {
        if (outcomes == null || outcomes.isEmpty()) {
            return "COMMON";
        }
        String best = "COMMON";
        int bestRank = -1;
        for (GachaWireCodec.PullOutcome o : outcomes) {
            int rank = tierRank(o.tier());
            if (rank > bestRank) {
                bestRank = rank;
                best = o.tier() == null || o.tier().isBlank() ? "COMMON" : o.tier();
            }
        }
        return best;
    }

    public static GachaWireCodec.PullOutcome bestOutcome(List<GachaWireCodec.PullOutcome> outcomes) {
        if (outcomes == null || outcomes.isEmpty()) {
            return null;
        }
        GachaWireCodec.PullOutcome best = outcomes.get(0);
        for (int i = 1; i < outcomes.size(); i++) {
            GachaWireCodec.PullOutcome cur = outcomes.get(i);
            int curRank = tierRank(cur.tier());
            int bestRank = tierRank(best.tier());
            if (curRank > bestRank
                    || (curRank == bestRank && cur.enchantLevel() > best.enchantLevel())) {
                best = cur;
            }
        }
        return best;
    }

    public static boolean isFakeoutEligible(
            String showcaseTier, int maxLevel, boolean pityTriggered, boolean gokujoWin) {
        if (gokujoWin || pityTriggered || maxLevel >= 500) {
            return true;
        }
        return tierRank(showcaseTier) >= tierRank("EPIC");
    }

    public static boolean rollFakeoutUpgrade(
            String showcaseTier,
            int maxLevel,
            boolean pityTriggered,
            boolean gokujoWin,
            double randomUnit01) {
        if (!isFakeoutEligible(showcaseTier, maxLevel, pityTriggered, gokujoWin)) {
            return false;
        }
        if (gokujoWin || pityTriggered || tierRank(showcaseTier) >= tierRank("MYTHIC")) {
            return true;
        }
        if (tierRank(showcaseTier) >= tierRank("LEGENDARY") || maxLevel >= 500) {
            return randomUnit01 < 0.65;
        }
        return randomUnit01 < 0.35;
    }

    static String stripLegacyFormatting(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '§' && i + 1 < raw.length()) {
                i++;
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }

    public List<String> gokujoListLines(boolean openOnly) {
        List<GokujoWinStore.Claim> claims =
                openOnly ? gokujoWins.listOpen() : gokujoWins.listAll();
        List<String> lines = new java.util.ArrayList<>();
        if (claims.isEmpty()) {
            lines.add(openOnly ? "§7未発送の極上当選はありません" : "§7極上当選記録はありません");
            return lines;
        }
        for (GokujoWinStore.Claim c : claims) {
            String status = c.fulfilled() ? "§a発送済" : "§c未発送";
            lines.add(
                    "§f"
                            + c.claimId()
                            + " §7"
                            + c.playerName()
                            + " §e"
                            + c.prizeLabel()
                            + " "
                            + status);
        }
        return lines;
    }

    public boolean fulfillGokujo(String claimId, String by, String note) {
        Optional<GokujoWinStore.Claim> before = gokujoWins.get(claimId);
        if (before.isEmpty()) {
            return false;
        }
        if (before.get().fulfilled()) {
            return true;
        }
        Optional<GokujoWinStore.Claim> fulfilled = gokujoWins.fulfill(claimId, by, note);
        if (fulfilled.isEmpty()) {
            plugin.getLogger().severe("gokujo FULFILL NOT RECORDED claim=" + claimId);
            return false;
        }
        Player online = Bukkit.getPlayer(before.get().playerId());
        if (online != null && online.isOnline()) {
            online.sendMessage(
                    "§a極上景品「§e"
                            + before.get().prizeLabel()
                            + "§a」の発送が完了として記録されました（claim "
                            + claimId
                            + "）");
        }
        plugin.getLogger()
                .info(
                        "gokujo FULFILL claim="
                                + claimId
                                + " by="
                                + by
                                + " prize="
                                + before.get().prizeId());
        return true;
    }

    public void resume(Player player) {
        if (player == null) {
            return;
        }
        if (playerGate.isBusy(player.getUniqueId())) {
            player.sendMessage("§eガチャ処理中です§r — 少し待ってからもう一度");
            return;
        }
        GachaSessionStore.Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            if (sessions.isCorruptSession(player.getUniqueId())) {
                player.sendMessage("未完了のガチャがあります（要復旧） — 運営に確認してください");
            } else {
                player.sendMessage("再開できるガチャはありません");
            }
            return;
        }
        if (plugin.getConfig().getBoolean("reel-gui-enabled", true) && reelGui != null) {
            reelGui.open(player, session);
        } else {
            finalizeSession(player);
        }
    }

    /** Remind online players about durable session / pending after join or reload. */
    public void remindIfNeeded(Player player) {
        if (sessions.get(player.getUniqueId()) != null) {
            player.sendMessage("§e未完了のガチャがあります — /gacha resume");
        }
        int pendingCount = pending.size(player.getUniqueId());
        if (pendingCount > 0) {
            player.sendMessage("§eガチャ未受取 " + pendingCount + " 件 — /gacha claim");
        }
    }

    public void finalizeSession(Player player) {
        if (player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!playerGate.tryBeginFinalize(playerId)) {
            return;
        }
        boolean handedOff = false;
        try {
            GachaSessionStore.Session session = sessions.get(playerId);
            if (session == null) {
                return;
            }
            if (!ledgerBacked()) {
                plugin.getLogger().severe("session finalize refused: gacha ledger unavailable (fail-closed)");
                return;
            }
            ItemStack prize = session.prize();
            GachaSessionStore.ensureGachaPrizeTag(prize);
            // Free child is decided with the parent in the same finalize TX (design 4.2).
            RolledPrize freeRoll = null;
            Integer freeStreak = null;
            GachaTicketItems.Rarity rarity =
                    GachaTicketItems.Rarity.parse(session.ticketRarity()).orElse(null);
            if (!session.freeSpin() && rarity != null) {
                double chance = freeSpinChancePercent();
                if (chance > 0.0 && ThreadLocalRandom.current().nextDouble() * 100.0 < chance) {
                    int streak = pity.get(playerId, rarity);
                    boolean force = streak + 1 >= pity.threshold();
                    GachaLevelBands.LevelRoll lr = bands.roll(rarity, force);
                    freeRoll = rollPrizeOnly(playerId, player.getName(), rarity, true, lr, force);
                    freeStreak = lr.upside() ? 0 : streak + 1;
                }
            }
            String existingPayment = null;
            try {
                existingPayment =
                        ledgerDb.getSessionByPlayer(playerId.toString())
                                .map(GachaLedgerDb.SessionRow::paymentAttemptId)
                                .orElse(null);
            } catch (RuntimeException ignored) {
                existingPayment = null;
            }
            List<GachaLedgerDb.DeliveryEntitlementRow> deliveries = new ArrayList<>();
            deliveries.add(
                    deliveryRow(
                            UUID.randomUUID().toString(), playerId, prize,
                            "session-finalize:" + session.sessionId(), null,
                            existingPayment, "SESSION", session.sessionId(), false));
            if (freeRoll != null) {
                deliveries.add(
                        deliveryRow(
                                UUID.randomUUID().toString(), playerId, freeRoll.stack(),
                                "session-finalize:" + session.sessionId() + ":free",
                                null, existingPayment, "SESSION",
                                session.sessionId(), true));
            }
            final Integer freeStreakF = freeStreak;
            final GachaTicketItems.Rarity rarityF = rarity;
            // B-279 D-1: parent draw was recorded at creation; record only the free child here,
            // inside the finalize TX (Locked form).
            final GachaLedgerDb.PullHistoryRow freeHistoryRowF =
                    freeRoll == null
                            ? null
                            : pullHistoryRow(playerId, "FREE", freeRoll, rarity);
            try {
                ledgerDb.executor()
                        .submit(
                                () -> {
                                    boolean ok = false;
                                    try {
                                        ok =
                                                ledgerDb.inTransaction(
                                                        conn -> {
                                                            int deleted =
                                                                    GachaLedgerDb.execUpdateParams(
                                                                            conn,
                                                                            "DELETE FROM gacha_sessions WHERE player_uuid=? "
                                                                                    + "AND session_id=? AND version=?",
                                                                            playerId.toString(),
                                                                            session.sessionId(),
                                                                            session.version());
                                                            if (deleted != 1) {
                                                                return false;
                                                            }
                                                            for (var d : deliveries) {
                                                                GachaLedgerDb.insertDeliveryLocked(conn, d);
                                                            }
                                                            if (freeHistoryRowF != null) {
                                                                GachaLedgerDb.insertPullHistoryLocked(
                                                                        conn, freeHistoryRowF);
                                                            }
                                                            if (freeStreakF != null && rarityF != null) {
                                                                GachaLedgerDb.setUpsideStreakLocked(
                                                                        conn,
                                                                        playerId,
                                                                        rarityF.name(),
                                                                        freeStreakF,
                                                                        0L);
                                                            }
                                                            return true;
                                                        });
                                    } catch (RuntimeException ex) {
                                        plugin.getLogger()
                                                .log(Level.WARNING, "session finalize TX failed", ex);
                                        ok = false;
                                    }
                                    final boolean okF = ok;
                                    boolean scheduled = false;
                                    try {
                                        scheduled =
                                                runOnMain(
                                                        () -> {
                                                            try {
                                                                if (!okF) {
                                                                    plugin.getLogger()
                                                                            .severe(
                                                                                    "session finalize TX failed player="
                                                                                            + playerId);
                                                                    if (player.isOnline()) {
                                                                        player.sendMessage(
                                                                                "§c確定に失敗しました（運営確認中）");
                                                                    }
                                                                    return;
                                                                }
                                                                sessions.removeMemory(playerId);
                                                                for (var d : deliveries) {
                                                                    dispatchPendingDelivery(
                                                                            player, d.deliveryId());
                                                                }
                                                                if (player.isOnline()) {
                                                                    announce(player, session);
                                                                    GachaFx.claim(player);
                                                                    if (rarityF != null
                                                                            && LifeNotes.rareTicket(
                                                                                    rarityF, session.upside())) {
                                                                        LifeNotes.rarePull(
                                                                                playerId, player.getName());
                                                                    }
                                                                }
                                                            } finally {
                                                                playerGate.endFinalize(playerId);
                                                            }
                                                        });
                                    } catch (RuntimeException ex) {
                                        plugin.getLogger()
                                                .log(
                                                        Level.WARNING,
                                                        "session finalize main dispatch failed player="
                                                                + playerId,
                                                        ex);
                                        scheduled = false;
                                    }
                                    if (!scheduled) {
                                        playerGate.endFinalize(playerId);
                                    }
                                });
            } catch (RejectedExecutionException ex) {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "session finalize submit rejected player=" + playerId,
                                ex);
                return;
            }
            handedOff = true;
        } finally {
            if (!handedOff) {
                playerGate.endFinalize(playerId);
            }
        }
    }

    public boolean rerollEnabled() {
        return plugin.getConfig().getBoolean("reroll-enabled", true);
    }

    public GachaRerollCosts rerollCosts() {
        return rerollCosts;
    }

    public long rerollCostMinor(GachaTicketItems.Rarity rarity, GachaRerollMode mode) {
        return rerollCosts.cost(rarity, mode);
    }

    public double freeSpinChancePercent() {
        // B-279 D-8 (EC397): single validated value for every call site (no per-call config read).
        return freeSpinChancePercentValidated;
    }

    /** Charge rarity-scaled coin once, then reroll full or one reel and replay the GUI. */
    public void requestReroll(Player player, GachaRerollMode mode) {
        requestReroll(player, mode, null, null);
    }

    public void requestReroll(
            Player player, GachaRerollMode mode, CompanionTxContext companion,
            Consumer<BatchPullResult> onDone) {
        Objects.requireNonNull(mode, "mode");
        if (player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!ledgerBacked()) {
            player.sendMessage("§c台帳が利用できません（運営確認中）");
            invokeBatchCallback(onDone, BatchPullResult.failure(null, "台帳が利用できません（運営確認中）"));
            return;
        }
        if (!rerollEnabled()) {
            player.sendMessage("再抽選は無効です");
            invokeBatchCallback(onDone, BatchPullResult.failure(null, "再抽選は無効です"));
            return;
        }
        if (!playerGate.tryBeginReroll(playerId)) {
            player.sendMessage("§e再抽選処理中です§r — 少し待ってからもう一度");
            invokeBatchCallback(onDone, BatchPullResult.failure(null, "再抽選処理中です"));
            return;
        }
        boolean handedOff = false;
        boolean rerollSettled = false;
        try {
            GachaSessionStore.Session session = sessions.get(playerId);
            if (session == null || !session.revealed()) {
                player.sendMessage("再抽選できる結果がありません");
                invokeBatchCallback(onDone, BatchPullResult.failure(null, "再抽選できる結果がありません"));
                return;
            }
            if (session.rerollUsed()) {
                player.sendMessage("この開封の再抽選は使用済みです");
                invokeBatchCallback(onDone, BatchPullResult.failure(null, "この開封の再抽選は使用済みです"));
                return;
            }
            String origin = session.origin() == null ? "CLASSIC" : session.origin();
            if (session.legacyLocked() || "LEGACY_CLASSIC".equals(origin)) {
                player.sendMessage("旧セッションは再抽選できません");
                invokeBatchCallback(onDone, BatchPullResult.failure(null, "LEGACY_SESSION_LOCKED"));
                return;
            }
            boolean companionOrigin = "COMPANION".equals(origin);
            if (companion != null && companion.newClient() && !companionOrigin) {
                player.sendMessage("クラシックセッションはこの画面から再抽選できません");
                invokeBatchCallback(
                        onDone, BatchPullResult.failure(null, "SESSION_ORIGIN_CLASSIC_ONLY"));
                return;
            }
            Optional<GachaTicketItems.Rarity> rarityOpt =
                    GachaTicketItems.Rarity.parse(session.ticketRarity());
            if (rarityOpt.isEmpty()) {
                player.sendMessage("不明なチケットレアです");
                invokeBatchCallback(onDone, BatchPullResult.failure(null, "不明なチケットレアです"));
                return;
            }
            GachaTicketItems.Rarity rarity = rarityOpt.get();
            RegisteredServiceProvider<CurrencyService> currencyRsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            RegisteredServiceProvider<ControlPlaneService> controlRsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (currencyRsp == null || controlRsp == null) {
                player.sendMessage("FuguCore が利用できません");
                invokeBatchCallback(onDone, BatchPullResult.failure(rarity, "FuguCore が利用できません"));
                return;
            }
            Optional<ControlContext> ctxOpt = activeContext(controlRsp.getProvider());
            if (ctxOpt.isEmpty()) {
                player.sendMessage("経済が有効ではありません");
                invokeBatchCallback(onDone, BatchPullResult.failure(rarity, "経済が有効ではありません"));
                return;
            }
            ControlContext ctx = ctxOpt.get();
            CurrencyService currency = currencyRsp.getProvider();
            long cost = rerollCostMinor(rarity, mode);
            String idem =
                    companion != null
                                    && companion.requestId() != null
                                    && GachaWireCodec.isValidRequestId(companion.requestId())
                            ? GachaLedgerDb.derivedChargeIdemKey(
                                    playerId.toString(), companion.requestId())
                            : "gacha-reroll-"
                                    + playerId
                                    + "-"
                                    + session.createdAtMs()
                                    + "-"
                                    + mode.name()
                                    + "-"
                                    + UUID.randomUUID();
            if (GachaPaymentPolicy.isZeroCost(cost)) {
                // Design 3.1: single TX (FULFILLED_ZERO_COST + companion PENDING + reroll
                // business rows + ack OK).
                ZeroCostPayment zeroCost =
                        prepareZeroCostPayment(
                                playerId, "REROLL_" + mode.name(), cost, currentPeriodId(), 1,
                                (int) cost, session.sessionId(), session.version(), idem, ctx,
                                companion, idem);
                // B-279 D-3 (EC92): zero-cost rerolls get the same progress treatment, marked free.
                player.sendMessage("§d再抽選中…（無料）");
                BatchRoll roll =
                        fulfillReroll(
                                player, mode, zeroCost.attemptId(), companionOrigin,
                                fulfillment -> fulfillZeroCostPaymentLedger(zeroCost, fulfillment));
                rerollSettled = roll != null;
                if (!rerollSettled) {
                    player.sendMessage("再抽選失敗（処理エラー）");
                }
                invokeBatchCallback(
                        onDone,
                        roll == null
                                ? BatchPullResult.failure(rarity, "再抽選失敗（処理エラー）")
                                : buildBatchResult(player, rarity, 1, 1, roll, false));
                return;
            }
            final String paymentAttemptId =
                    beginPaymentLedger(
                            playerId, "REROLL_" + mode.name(), cost, currentPeriodId(), 1,
                            (int) cost, session.sessionId(), session.version(), idem, ctx, companion,
                            idem);
            player.sendMessage(
                    "§d再抽選中…（"
                            + GachaJaNames.ticketRarity(rarity)
                            + " / "
                            + rerollCosts.formatCoin(cost)
                            + "）");
            CompletableFuture<CurrencyService.PostingResult> chargeFuture =
                    currency.postSinkChargeAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(idem),
                                    new PlayerId(playerId.toString()),
                                    SINK_ACCOUNT,
                                    Money.ofMinor(currencyId, cost),
                                    ctx,
                                    "gacha_reroll"));
            TrackedOp op =
                    new TrackedOp(
                            chargeFuture,
                            res -> applyRerollOffline(playerId, mode, paymentAttemptId, companionOrigin));
            inFlightOps.add(op);
            chargeFuture.whenComplete(
                    (result, err) -> {
                        boolean scheduled =
                                runOnMain(
                                        () -> {
                                            inFlightOps.remove(op);
                                            if (!op.handled.compareAndSet(false, true)) {
                                                playerGate.endReroll(playerId);
                                                return;
                                            }
                                            boolean settledLocal = false;
                                            try {
                                                if (!confirmPaymentLedger(paymentAttemptId, result, err)) {
                                                    if (player.isOnline()) {
                                                        player.sendMessage("再抽選失敗（残高不足など）");
                                                        if (reelGui != null && !companionOrigin) {
                                                            reelGui.backToReveal(player);
                                                        }
                                                    }
                                                    invokeBatchCallback(
                                                            onDone,
                                                            BatchPullResult.failure(
                                                                    rarity, "再抽選失敗（残高不足など）"));
                                                    return;
                                                }
                                                BatchRoll roll =
                                                        fulfillReroll(
                                                                player, mode, paymentAttemptId, companionOrigin);
                                                settledLocal = roll != null;
                                                if (!settledLocal) {
                                                    refundCompensate(
                                                            paymentAttemptId, "reroll fulfillment failed");
                                                    if (player.isOnline()) {
                                                        player.sendMessage("再抽選失敗（処理エラー）");
                                                        if (reelGui != null && !companionOrigin) {
                                                            reelGui.backToReveal(player);
                                                        }
                                                    }
                                                    invokeBatchCallback(
                                                            onDone,
                                                            BatchPullResult.failure(
                                                                    rarity, "再抽選失敗（処理エラー）"));
                                                    return;
                                                }
                                                invokeBatchCallback(
                                                        onDone,
                                                        buildBatchResult(player, rarity, 1, 1, roll, false));
                                            } finally {
                                                playerGate.endReroll(playerId);
                                            }
                                        });
                        if (!scheduled) {
                            inFlightOps.remove(op);
                            playerGate.endReroll(playerId);
                            if (op.handled.compareAndSet(false, true)
                                    && confirmPaymentLedger(paymentAttemptId, result, err)) {
                                dispatchOfflineShutdownTask(
                                        () -> applyRerollOffline(
                                                playerId, mode, paymentAttemptId, companionOrigin),
                                        () -> applyRerollOffline(
                                                playerId, mode, paymentAttemptId, companionOrigin));
                            }
                        }
                    });
            handedOff = true;
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "gacha reroll failed player=" + playerId, ex);
            if (player.isOnline()) {
                player.sendMessage("再抽選失敗（処理エラー）");
            }
            invokeBatchCallback(onDone, BatchPullResult.failure(null, "再抽選失敗（処理エラー）"));
        } finally {
            if (!handedOff) {
                playerGate.endReroll(playerId);
            }
        }
    }

    private RolledPrize rolledFromSession(GachaSessionStore.Session session) {
        GachaTicketItems.Rarity rarity =
                GachaTicketItems.Rarity.parse(session.ticketRarity())
                        .orElse(GachaTicketItems.Rarity.COMMON);
        String itemNameJa =
                PLAIN.serialize(GachaJaNames.materialFromName(session.materialName()));
        Enchantment ench = resolveSessionEnchant(session);
        String enchantNameJa =
                ench == null
                        ? (session.enchantLabel() == null ? "" : session.enchantLabel())
                        : PLAIN.serialize(GachaJaNames.enchant(ench));
        String tier = classifyOutcomeTier(rarity, session.level(), session.upside(), false);
        GachaWireCodec.PullOutcome outcome =
                new GachaWireCodec.PullOutcome(
                        session.materialName(), itemNameJa, enchantNameJa, session.level(), tier,
                        rarity.name(), false, false, false, "");
        return new RolledPrize(
                outcome, session.upside(), session.prize(), session.materialName(),
                session.enchantLabel(), session.enchantKey());
    }

    /**
     * Reroll fulfillment in one TX. CLASSIC: session version CAS update only. COMPANION: CAS
     * delete + parent/free-child entitlements in the same TX. Returns null on any failure
     * (caller runs refund compensation; nothing was mutated for CLASSIC).
     */
    private BatchRoll fulfillReroll(
            Player player, GachaRerollMode mode, String paymentAttemptId, boolean companionOrigin) {
        return fulfillReroll(
                player, mode, paymentAttemptId, companionOrigin, this::fulfillPaymentLedger);
    }

    private BatchRoll fulfillReroll(
            Player player, GachaRerollMode mode, String paymentAttemptId, boolean companionOrigin,
            PaymentFulfiller fulfiller) {
        UUID playerId = player.getUniqueId();
        GachaSessionStore.Session session = sessions.get(playerId);
        if (session == null || session.rerollUsed()) {
            return null;
        }
        Optional<GachaTicketItems.Rarity> rarityOpt =
                GachaTicketItems.Rarity.parse(session.ticketRarity());
        if (rarityOpt.isEmpty()) {
            return null;
        }
        GachaTicketItems.Rarity rarity = rarityOpt.get();
        GachaSessionStore.Session next;
        try {
            next = rerollSession(session, rarity, mode);
        } catch (IllegalStateException ex) {
            // B-279 D-3 (EC90): kept reel unresolvable — fail into the existing refund path.
            plugin.getLogger()
                    .log(Level.WARNING, "reroll session unresolvable player=" + playerId, ex);
            return null;
        }
        RolledPrize rolled = rolledFromSession(next);
        if (companionOrigin) {
            RolledPrize freeRoll = null;
            Integer freeStreak = null;
            double chance = freeSpinChancePercent();
            if (!session.freeSpin()
                    && chance > 0.0
                    && ThreadLocalRandom.current().nextDouble() * 100.0 < chance) {
                int streak = pity.get(playerId, rarity);
                boolean force = streak + 1 >= pity.threshold();
                GachaLevelBands.LevelRoll lr = bands.roll(rarity, force);
                freeRoll = rollPrizeOnly(playerId, player.getName(), rarity, true, lr, force);
                freeStreak = lr.upside() ? 0 : streak + 1;
            }
            List<GachaLedgerDb.DeliveryEntitlementRow> deliveries = new ArrayList<>();
            deliveries.add(
                    deliveryRow(
                            UUID.randomUUID().toString(), playerId, next.prize(),
                            "reroll-final:" + paymentAttemptId, null, paymentAttemptId, "SESSION",
                            session.sessionId(), false));
            if (freeRoll != null) {
                deliveries.add(
                        deliveryRow(
                                UUID.randomUUID().toString(), playerId, freeRoll.stack(),
                                "reroll-final:" + paymentAttemptId + ":free", null, paymentAttemptId,
                                "SESSION", session.sessionId(), true));
            }
            boolean ok =
                    fulfiller.fulfill(
                            new GachaLedgerDb.PaymentFulfillment(
                                    paymentAttemptId, null, null, playerId.toString(),
                                    session.sessionId(), freeStreak == null ? null : playerId,
                                    freeStreak == null ? null : rarity.name(), freeStreak, null,
                                    deliveries));
            if (!ok) {
                return null;
            }
            sessions.removeMemory(playerId);
            // B-279 D-1: the rerolled result is a new draw — record it (and any free child).
            recordPullHistory(pullHistoryRow(playerId, "REROLL", rolled, rarity));
            if (freeRoll != null) {
                recordPullHistory(pullHistoryRow(playerId, "FREE", freeRoll, rarity));
            }
            for (var d : deliveries) {
                dispatchPendingDelivery(player, d.deliveryId());
            }
            return new BatchRoll(List.of(rolled), freeRoll, java.util.Map.of());
        }
        GachaLedgerDb.SessionRow existing = null;
        String existingPayment = null;
        String existingConsumption = null;
        try {
            existing = ledgerDb.getSessionByPlayer(playerId.toString()).orElse(null);
            if (existing != null) {
                existingPayment = existing.paymentAttemptId();
                existingConsumption = existing.consumptionAttemptId();
            }
        } catch (RuntimeException ignored) {
            existing = null;
        }
        var casRow = sessions.toRow(next, existingPayment, existingConsumption, paymentAttemptId);
        boolean ok =
                fulfiller.fulfill(
                        new GachaLedgerDb.PaymentFulfillment(
                                paymentAttemptId, null, casRow, null, null, null, null, null, null,
                                List.of()));
        if (!ok) {
            return null;
        }
        sessions.putMemory(next);
        // B-279 D-1: the rerolled result is a new draw — record it.
        recordPullHistory(pullHistoryRow(playerId, "REROLL", rolled, rarity));
        if (player.isOnline()) {
            GachaFx.rerollStart(player);
            player.sendMessage(
                    "§d再抽選§r → "
                            + switch (mode) {
                                case FULL -> "全部";
                                case ITEM -> "アイテム";
                                case ENCHANT -> "エンチャ";
                                case LEVEL -> "レベル";
                            });
            if (plugin.getConfig().getBoolean("reel-gui-enabled", true) && reelGui != null) {
                reelGui.replayAfterReroll(player, next);
            }
        }
        return new BatchRoll(List.of(rolled), null, java.util.Map.of());
    }

    /** Exact session material resolution (no silent re-roll). Null when unresolvable/air. */
    static Material resolveSessionMaterial(GachaSessionStore.Session session) {
        // B-279 Fix-1 (A-09): delegate to the store's shared exact resolver so the reroll and
        // rebuild paths resolve material names identically (null/trim/case/air-safe).
        return GachaSessionStore.resolveMaterialName(
                session == null ? null : session.materialName());
    }

    /**
     * B-279 D-3 (EC90): reroll never silently re-rolls a reel the player did not pay to reroll.
     * When a kept reel cannot be resolved exactly, this throws {@link IllegalStateException};
     * callers turn that into the existing safe failure path (refund compensation for paid
     * rerolls, plain failure notice for zero-cost ones).
     */
    GachaSessionStore.Session rerollSession(
            GachaSessionStore.Session session,
            GachaTicketItems.Rarity rarity,
            GachaRerollMode mode) {
        Material material;
        Enchantment enchant;
        int level = session.level();
        boolean upside = session.upside();
        switch (mode) {
            case FULL -> {
                material = prizes.rollItem();
                enchant = prizes.rollEnchant();
                GachaLevelBands.LevelRoll lr = bands.roll(rarity, false);
                level = lr.level();
                upside = lr.upside();
            }
            case ITEM -> {
                material = prizes.rollItem();
                enchant = resolveSessionEnchant(session);
                if (enchant == null) {
                    throw new IllegalStateException(
                            "reroll kept enchant unresolvable: key=" + session.enchantKey());
                }
            }
            case ENCHANT -> {
                material = resolveSessionMaterial(session);
                if (material == null) {
                    throw new IllegalStateException(
                            "reroll kept item unresolvable: material=" + session.materialName());
                }
                enchant = prizes.rollEnchant();
            }
            case LEVEL -> {
                material = resolveSessionMaterial(session);
                if (material == null) {
                    throw new IllegalStateException(
                            "reroll kept item unresolvable: material=" + session.materialName());
                }
                enchant = resolveSessionEnchant(session);
                if (enchant == null) {
                    throw new IllegalStateException(
                            "reroll kept enchant unresolvable: key=" + session.enchantKey());
                }
                GachaLevelBands.LevelRoll lr = bands.roll(rarity, false);
                level = lr.level();
                upside = lr.upside();
            }
            default -> throw new IllegalStateException("mode=" + mode);
        }
        GachaPrizePool.Prize prize = prizes.buildPrize(material, enchant, level);
        return session.withResult(
                level,
                upside,
                prize.materialName(),
                prize.enchantLabel(),
                prize.enchantKey(),
                prize.stack(),
                true);
    }

    static Enchantment resolveSessionEnchant(GachaSessionStore.Session session) {
        if (session == null) {
            return null;
        }
        ItemStack prize = session.prize();
        if (prize != null && prize.hasItemMeta()) {
            Enchantment fromMeta = firstEnchant(prize.getItemMeta());
            if (fromMeta != null) {
                return fromMeta;
            }
        }
        // B-279 Fix-1 (A-04): label fallback only for blank stored keys (legacy rows); a
        // non-blank unresolvable key must not be reinterpreted as minecraft:<label>.
        return GachaSessionStore.resolveEnchantByKeyOrLabel(
                session.enchantKey(), session.enchantLabel(), GachaPullService::resolveEnchantByKey);
    }

    static Enchantment firstEnchant(ItemMeta meta) {
        if (meta == null) {
            return null;
        }
        Map<Enchantment, Integer> direct = meta.getEnchants();
        Map<Enchantment, Integer> stored =
                meta instanceof EnchantmentStorageMeta storage
                        ? storage.getStoredEnchants()
                        : Map.of();
        return firstKey(direct, stored);
    }

    static <T> T firstKey(
            Map<T, Integer> directEnchants, Map<T, Integer> storedEnchants) {
        if (directEnchants != null && !directEnchants.isEmpty()) {
            for (T key : directEnchants.keySet()) {
                if (key != null) {
                    return key;
                }
            }
        }
        if (storedEnchants != null && !storedEnchants.isEmpty()) {
            for (T key : storedEnchants.keySet()) {
                if (key != null) {
                    return key;
                }
            }
        }
        return null;
    }

    /**
     * B-279 D-4 (EC395): exact canonical-key lookup only. Bare legacy keys resolve solely as
     * {@code minecraft:<key>}; the old tail-match fallback across namespaces is removed.
     */
    static Enchantment resolveEnchantByKey(String raw) {
        String canonical = GachaPrizePool.normalizeEnchantKey(raw);
        if (canonical == null) {
            return null;
        }
        NamespacedKey key = NamespacedKey.fromString(canonical);
        return key == null ? null : Registry.ENCHANTMENT.get(key);
    }

    private void tryGrantFreeSpin(Player player, GachaSessionStore.Session finished) {
        if (finished.freeSpin()) {
            return; // no chain free-spins
        }
        double chance = freeSpinChancePercent();
        if (chance <= 0.0 || !player.isOnline()) {
            return;
        }
        if (ThreadLocalRandom.current().nextDouble() * 100.0 >= chance) {
            return;
        }
        Optional<GachaTicketItems.Rarity> rarity = GachaTicketItems.Rarity.parse(finished.ticketRarity());
        if (rarity.isEmpty()) {
            return;
        }
        if (!plugin.isEnabled()) {
            return;
        }
        try {
            Bukkit.getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                if (!player.isOnline() || playerGate.isBusy(player.getUniqueId())) {
                                    return;
                                }
                                if (sessions.get(player.getUniqueId()) != null) {
                                    return;
                                }
                                if (!InventoryFit.hasEmptyStorageSlot(player.getInventory())) {
                                    player.sendMessage("§6幸運の無料ガチャが発生したけど、空きスロットがないためスキップ");
                                    return;
                                }
                                GachaFx.freeSpin(player);
                                player.sendMessage("§6✦ 幸運！チケットなしでもう1回まわす！");
                                player.showTitle(
                                        Title.title(
                                                Component.text("無料スピン！", NamedTextColor.GOLD),
                                                Component.text("チケット消費なし", NamedTextColor.YELLOW)));
                                beginSession(player, rarity.get(), true);
                            });
        } catch (RuntimeException ignored) {
            // Plugin disabling between isEnabled() check and scheduler submission.
        }
    }

    private void beginSession(Player player, GachaTicketItems.Rarity ticketRarity) {
        beginSession(player, ticketRarity, false);
    }

    private void beginSession(Player player, GachaTicketItems.Rarity ticketRarity, boolean freeSpin) {
        UUID playerId = player.getUniqueId();
        PreparedSession prep =
                prepareSession(
                        playerId, player.getName(), ticketRarity, freeSpin, "CLASSIC", null, null);
        sessions.put(prep.session());
        pity.set(playerId, ticketRarity, prep.newStreak());
        // B-279 D-1/D-7: free-spin sessions are determined here (no payment/consumption TX).
        recordPullHistory(pullHistoryRow(playerId, "FREE", prep.rolled(), ticketRarity));
        if (LifeNotes.rareTicket(ticketRarity, prep.rolled().upside())) {
            LifeNotes.rarePull(playerId, player.getName());
        }
        openSessionGui(player, prep.session());
    }

    private void settleSinkPull(
            Player player, CurrencyService.PostingResult result, Throwable err, String paymentAttemptId) {
        UUID playerId = player.getUniqueId();
        try {
            if (!confirmPaymentLedger(paymentAttemptId, result, err)) {
                if (player.isOnline()) {
                    String detail =
                            err != null
                                    ? err.getMessage()
                                    : result == null ? "null" : result.errorCode().name();
                    player.sendMessage("ガチャ失敗: " + detail);
                }
                return;
            }
            if (sessions.get(playerId) != null || sessions.isCorruptSession(playerId)) {
                plugin.getLogger()
                        .warning("gacha sink pull skipped due to existing session player=" + playerId);
                refundCompensate(paymentAttemptId, "existing session at settle");
                return;
            }
            PreparedSession prep =
                    prepareSession(
                            playerId, player.getName(), GachaTicketItems.Rarity.COMMON, false,
                            "CLASSIC", paymentAttemptId, null);
            if (!fulfillCoinSession(prep, paymentAttemptId)) {
                refundCompensate(paymentAttemptId, "coin classic fulfillment failed");
                if (player.isOnline()) {
                    player.sendMessage("ガチャ失敗（処理エラー）");
                }
                return;
            }
            sessions.putMemory(prep.session());
            if (LifeNotes.rareTicket(
                    GachaTicketItems.Rarity.COMMON, prep.rolled().upside())) {
                LifeNotes.rarePull(playerId, player.getName());
            }
            openSessionGui(player, prep.session());
        } finally {
            playerGate.endPull(playerId);
        }
    }

    private void settleTicketPurchaseOffline(
            UUID playerId, String period, int amount, ItemStack tickets, String paymentAttemptId) {
        boolean ok = fulfillTicketPurchase(playerId, period, amount, tickets, paymentAttemptId);
        if (!ok) {
            refundCompensate(paymentAttemptId, "ticket purchase offline fulfillment failed");
        }
    }

    private void settlePullOffline(
            UUID playerId, String playerName, String paymentAttemptId, String origin,
            CompanionTxContext companion) {
        if (paymentAttemptId == null) {
            return;
        }
        if (sessions.get(playerId) != null || sessions.isCorruptSession(playerId)) {
            plugin.getLogger()
                    .warning("gacha sink pull skipped due to existing session player=" + playerId);
            refundCompensate(paymentAttemptId, "existing session at offline settle");
            return;
        }
        PreparedSession prep =
                prepareSession(
                        playerId, playerName, GachaTicketItems.Rarity.COMMON, false, origin,
                        paymentAttemptId, null);
        if (!fulfillCoinSession(prep, paymentAttemptId)) {
            refundCompensate(paymentAttemptId, "coin pull offline fulfillment failed");
            return;
        }
        sessions.putMemory(prep.session());
        plugin.getLogger()
                .info(
                        "gacha session stored offline player="
                                + playerId
                                + " rarity="
                                + prep.session().ticketRarity());
    }

    private void applyRerollOffline(
            UUID playerId, GachaRerollMode mode, String paymentAttemptId, boolean companionOrigin) {
        applyRerollOfflineInternal(playerId, mode, paymentAttemptId, companionOrigin, true);
    }

    /**
     * Offline reroll fulfillment shared by shutdown settlement and B-279 D-5 recovery
     * refulfillment. When {@code refundOnFailure} is false (recovery), a failed TX leaves the
     * charge-confirmed payment frozen for manual reconciliation instead of refunding.
     */
    private boolean applyRerollOfflineInternal(
            UUID playerId, GachaRerollMode mode, String paymentAttemptId, boolean companionOrigin,
            boolean refundOnFailure) {
        GachaSessionStore.Session session = sessions.get(playerId);
        if (session == null || session.rerollUsed() || paymentAttemptId == null) {
            return false;
        }
        Optional<GachaTicketItems.Rarity> rarity =
                GachaTicketItems.Rarity.parse(session.ticketRarity());
        if (rarity.isEmpty()) {
            return false;
        }
        GachaSessionStore.Session next;
        try {
            next = rerollSession(session, rarity.get(), mode);
        } catch (IllegalStateException ex) {
            // B-279 D-3 (EC90): kept reel unresolvable — safe failure path.
            plugin.getLogger()
                    .log(Level.WARNING, "offline reroll unresolvable player=" + playerId, ex);
            if (refundOnFailure) {
                refundCompensate(paymentAttemptId, "reroll session unresolvable");
            }
            return false;
        }
        if (companionOrigin) {
            var delivery =
                    deliveryRow(
                            UUID.randomUUID().toString(), playerId, next.prize(),
                            "reroll-final:" + paymentAttemptId, null, paymentAttemptId, "SESSION",
                            session.sessionId(), false);
            boolean ok =
                    fulfillPaymentLedger(
                            new GachaLedgerDb.PaymentFulfillment(
                                    paymentAttemptId, null, null, playerId.toString(),
                                    session.sessionId(), null, null, null, null, List.of(delivery)));
            if (!ok) {
                if (refundOnFailure) {
                    refundCompensate(paymentAttemptId, "reroll offline fulfillment failed");
                }
                return false;
            }
            sessions.removeMemory(playerId);
            recordPullHistory(
                    pullHistoryRow(playerId, "REROLL", rolledFromSession(next), rarity.get()));
            return true;
        }
        String existingPayment = null;
        String existingConsumption = null;
        try {
            var existing = ledgerDb.getSessionByPlayer(playerId.toString()).orElse(null);
            if (existing != null) {
                existingPayment = existing.paymentAttemptId();
                existingConsumption = existing.consumptionAttemptId();
            }
        } catch (RuntimeException ignored) {
            // fall through with nulls
        }
        var casRow = sessions.toRow(next, existingPayment, existingConsumption, paymentAttemptId);
        boolean ok =
                fulfillPaymentLedger(
                        new GachaLedgerDb.PaymentFulfillment(
                                paymentAttemptId, null, casRow, null, null, null, null, null, null,
                                List.of()));
        if (!ok) {
            if (refundOnFailure) {
                refundCompensate(paymentAttemptId, "reroll offline fulfillment failed");
            }
            return false;
        }
        sessions.putMemory(next);
        recordPullHistory(
                pullHistoryRow(playerId, "REROLL", rolledFromSession(next), rarity.get()));
        return true;
    }

    // ---- B-279 D-5 automatic resume (S1 entry points; invoked by S2) ----

    /**
     * Refulfills one charge-confirmed but unfulfilled payment attempt from startup recovery.
     * Double-fulfillment is prevented twice: a same-connection completion-existence check first,
     * then the fulfillment TX's own state CAS ({@code CHARGE_CONFIRMED_PENDING_FULFILL} →
     * {@code FULFILLED}). Prize outcomes that were never determined are drawn fresh here. On any
     * failure the attempt keeps its frozen state (no refund compensation in recovery): a row
     * promoted from {@code CHARGE_CONFIRMED_UNFULFILLED_FROZEN} for this call is demoted back
     * to that frozen state when fulfillment fails (B-279 Fix-1 A-01, design §3.3 D-5).
     *
     * @return true when the business rows were committed by this call
     */
    public boolean refulfillPaymentAttemptFromRecovery(String attemptId) {
        if (attemptId == null || attemptId.isBlank() || !ledgerBacked()) {
            return false;
        }
        GachaLedgerDb.PaymentAttemptRow row;
        try {
            row = ledgerDb.getPaymentAttempt(attemptId).orElse(null);
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.WARNING, "recovery refulfill: payment read failed attempt=" + attemptId, ex);
            return false;
        }
        if (row == null) {
            return false;
        }
        String state = row.state() == null ? "" : row.state().trim();
        boolean unfulfilledFrozen =
                GachaPaymentPolicy.STATE_CHARGE_CONFIRMED_UNFULFILLED_FROZEN.equals(state);
        // Fix-5 (D-5): auto-refulfill is limited to charge-confirmed-unfulfilled rows with a
        // recorded COMMITTED charge operation and an allow-listed action kind; anything else
        // keeps its frozen state (the Phase-2 caller applies the same gate before calling).
        if (!GachaLedgerDb.isRefulfillEvidenceSufficient(row)) {
            plugin.getLogger()
                    .warning(
                            "recovery refulfill skipped: insufficient evidence/state attempt="
                                    + attemptId
                                    + " state="
                                    + state
                                    + " kind="
                                    + row.actionKind());
            return false;
        }
        UUID playerId;
        try {
            playerId = UUID.fromString(row.playerUuid());
        } catch (RuntimeException ex) {
            return false;
        }
        Player online = Bukkit.getPlayer(playerId);
        String playerName = online == null ? "" : online.getName();
        // Completion-existence check inside a ledger TX before any new business row is written.
        try {
            boolean completed =
                    ledgerDb.inTransaction(
                            conn -> GachaLedgerDb.hasBusinessCompletionLocked(conn, row));
            if (completed) {
                plugin.getLogger()
                        .warning(
                                "recovery refulfill skipped: business completion already exists attempt="
                                        + attemptId
                                        + " kind="
                                        + row.actionKind());
                return false;
            }
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.WARNING, "recovery refulfill: completion check failed attempt=" + attemptId, ex);
            return false;
        }
        if (unfulfilledFrozen) {
            // fulfillPaymentAttemptTx only accepts CHARGE_CONFIRMED_PENDING_FULFILL; promote the
            // frozen row back under the same CAS discipline (single-row conditional update).
            boolean promoted;
            try {
                promoted =
                        ledgerDb.inTransaction(
                                conn ->
                                        GachaLedgerDb.execUpdateParams(
                                                        conn,
                                                        "UPDATE payment_attempts SET state=?, updated_ms=? "
                                                                + "WHERE attempt_id=? AND state=?",
                                                        GachaPaymentPolicy
                                                                .STATE_CHARGE_CONFIRMED_PENDING_FULFILL,
                                                        System.currentTimeMillis(),
                                                        attemptId,
                                                        GachaPaymentPolicy
                                                                .STATE_CHARGE_CONFIRMED_UNFULFILLED_FROZEN)
                                                == 1);
            } catch (RuntimeException ex) {
                plugin.getLogger()
                        .log(Level.WARNING, "recovery refulfill: promote failed attempt=" + attemptId, ex);
                return false;
            }
            if (!promoted) {
                return false;
            }
        }
        String kind =
                row.actionKind() == null ? "" : row.actionKind().trim().toUpperCase(Locale.ROOT);
        // B-279 Fix-1 (A-01): every branch records its outcome in `result` instead of returning
        // directly, so a row promoted above (UNFULFILLED_FROZEN -> PENDING_FULFILL) can be
        // demoted back to its frozen state when fulfillment fails (design §3.3 D-5).
        boolean result = false;
        try {
            switch (kind) {
                case "TICKET_BUY", "BUY_TICKET" -> {
                    int qty = Math.max(1, row.ticketQty());
                    ItemStack tickets = GachaTicketItems.create(GachaTicketItems.Rarity.COMMON, qty);
                    result = fulfillTicketPurchase(playerId, row.periodId(), qty, tickets, attemptId);
                }
                case "COIN_CLASSIC", "PULL_COIN" ->
                        result =
                                refulfillCoinSessionFromRecovery(
                                        playerId, playerName, attemptId, "CLASSIC");
                case "COIN_COMPANION_NEW" ->
                        result =
                                refulfillCoinSessionFromRecovery(
                                        playerId, playerName, attemptId, "COMPANION");
                case "COIN_COMPANION_LEGACY" -> {
                    BatchRoll roll =
                            rollBatchPrizes(playerId, playerName, GachaTicketItems.Rarity.COMMON, 1);
                    List<GachaLedgerDb.DeliveryEntitlementRow> deliveries =
                            batchDeliveries(playerId, roll, attemptId, attemptId, "LEGACY_PULL");
                    boolean ok =
                            fulfillPaymentLedger(
                                    new GachaLedgerDb.PaymentFulfillment(
                                            attemptId, null, null, null, null, playerId, "COMMON",
                                            roll.pityStreakByRarity().get("COMMON"), null,
                                            deliveries));
                    if (ok) {
                        recordBatchHistory(
                                playerId, roll, "COIN_COMPANION", GachaTicketItems.Rarity.COMMON);
                        if (online != null && online.isOnline()) {
                            for (var d : deliveries) {
                                dispatchPendingDelivery(online, d.deliveryId());
                            }
                        }
                        result = true;
                    }
                }
                default -> {
                    if (kind.startsWith("REROLL_")) {
                        GachaRerollMode mode = null;
                        try {
                            mode = GachaRerollMode.valueOf(kind.substring("REROLL_".length()));
                        } catch (IllegalArgumentException ex) {
                            mode = null;
                        }
                        if (mode != null) {
                            GachaSessionStore.Session session = sessions.get(playerId);
                            boolean companionOrigin =
                                    session != null && "COMPANION".equals(session.origin());
                            result =
                                    applyRerollOfflineInternal(
                                            playerId, mode, attemptId, companionOrigin, false);
                        }
                    } else {
                        // OPEN_TICKET / OPEN_MULTI / CONFIRM_SESSION never exist as payment attempts
                        // (ticket opens run on ticket_consumptions — see recoverTicketConsumptionOnJoin).
                        plugin.getLogger()
                                .warning(
                                        "recovery refulfill: unsupported action_kind=" + kind
                                                + " attempt=" + attemptId);
                    }
                }
            }
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.WARNING, "recovery refulfill failed attempt=" + attemptId, ex);
            result = false;
        }
        if (!result && unfulfilledFrozen) {
            // Restore the pre-promotion frozen state (design §3.3 D-5). Rows that were already
            // CHARGE_CONFIRMED_PENDING_FULFILL keep that state; next startup recovery re-freezes
            // them. The ledger CAS refuses to demote completed rows, so a late success cannot be
            // rewound here.
            try {
                boolean restored = ledgerDb.demoteConfirmedPendingFulfillToFrozen(attemptId);
                if (!restored) {
                    plugin.getLogger()
                            .warning(
                                    "recovery refulfill: demote to frozen not applied attempt="
                                            + attemptId);
                }
            } catch (RuntimeException ex) {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "recovery refulfill: demote to frozen failed attempt=" + attemptId,
                                ex);
            }
        }
        return result;
    }

    private boolean refulfillCoinSessionFromRecovery(
            UUID playerId, String playerName, String attemptId, String origin) {
        if (sessions.get(playerId) != null || sessions.isCorruptSession(playerId)) {
            plugin.getLogger()
                    .warning(
                            "recovery refulfill skipped: session already present player=" + playerId);
            return false;
        }
        PreparedSession prep =
                prepareSession(
                        playerId, playerName, GachaTicketItems.Rarity.COMMON, false, origin,
                        attemptId, null);
        if (!fulfillCoinSession(prep, attemptId)) {
            return false;
        }
        sessions.putMemory(prep.session());
        return true;
    }

    /**
     * Login-time ticket-consumption recovery: re-verifies each RESERVED /
     * CONSUMPTION_UNKNOWN_FROZEN row of the player against the on-disk {@code .dat}. Marker +
     * slot-diff proof of consumption re-runs the fulfillment TX (prize drawn fresh when the
     * original outcome was lost); proof of non-consumption settles as NOT_CONSUMED (tickets
     * remain). Anything ambiguous stays frozen.
     *
     * @return true when at least one row reached a resolved state in this call
     */
    public boolean recoverTicketConsumptionOnJoin(UUID playerId) {
        if (playerId == null || !ledgerBacked()) {
            return false;
        }
        List<GachaLedgerDb.TicketConsumptionRow> rows;
        try {
            rows =
                    ledgerDb.inTransaction(
                            conn -> {
                                List<GachaLedgerDb.TicketConsumptionRow> out = new ArrayList<>();
                                try (PreparedStatement ps =
                                                conn.prepareStatement(
                                                        "SELECT * FROM ticket_consumptions WHERE player_uuid=? "
                                                                + "AND state IN ('RESERVED','CONSUMPTION_UNKNOWN_FROZEN') "
                                                                + "ORDER BY created_ms ASC");
                                        ) {
                                    ps.setString(1, playerId.toString());
                                    try (ResultSet rs = ps.executeQuery()) {
                                        while (rs.next()) {
                                            out.add(
                                                    new GachaLedgerDb.TicketConsumptionRow(
                                                            rs.getString("attempt_id"),
                                                            rs.getString("player_uuid"),
                                                            rs.getString("pull_mode"),
                                                            rs.getString("rarity"),
                                                            rs.getInt("requested_count"),
                                                            rs.getInt("verified_consumed"),
                                                            rs.getString("before_slot_fingerprints_json"),
                                                            rs.getString("after_slot_fingerprints_json"),
                                                            rs.getString("expected_marker"),
                                                            rs.getString("playerdata_path"),
                                                            rs.getString("playerdata_sha256_after"),
                                                            rs.getLong("config_generation"),
                                                            rs.getString("state"),
                                                            rs.getLong("created_ms"),
                                                            rs.getLong("updated_ms")));
                                        }
                                    }
                                }
                                return out;
                            });
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.WARNING, "login consumption recovery: row list failed player=" + playerId, ex);
            return false;
        }
        boolean resolvedAny = false;
        for (GachaLedgerDb.TicketConsumptionRow row : rows) {
            try {
                if (recoverOneConsumptionOnJoin(playerId, row)) {
                    resolvedAny = true;
                }
            } catch (RuntimeException ex) {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "login consumption recovery failed attempt=" + row.attemptId(),
                                ex);
            }
        }
        return resolvedAny;
    }

    private boolean recoverOneConsumptionOnJoin(
            UUID playerId, GachaLedgerDb.TicketConsumptionRow row) {
        List<String> before = parseSlotFingerprints(row.beforeSlotFingerprintsJson());
        if (before == null) {
            plugin.getLogger()
                    .warning(
                            "login consumption recovery: before-fingerprints missing, stays frozen attempt="
                                    + row.attemptId());
            return false;
        }
        Path datPath;
        try {
            datPath =
                    row.playerdataPath() != null && !row.playerdataPath().isBlank()
                            ? Path.of(row.playerdataPath())
                            : GachaPlayerdataPaths.resolveForPlayer(playerId).path();
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "login consumption recovery: .dat path unresolvable attempt=" + row.attemptId(),
                            ex);
            return false;
        }
        PlayerdataNbtVerifier.VerifiedPlayerdata basic;
        try {
            basic = PlayerdataNbtVerifier.verify(datPath, playerId, null);
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "login consumption recovery: .dat unverifiable, stays frozen attempt="
                                    + row.attemptId(),
                            ex);
            return false;
        }
        String afterJson = String.join("\n", basic.slotFingerprints());
        boolean markerMatches =
                basic.marker() != null && basic.marker().equals(row.expectedMarker());
        PlayerdataNbtVerifier.SlotDiff diff =
                PlayerdataNbtVerifier.diff(before, basic.slotFingerprints(), row.rarity());
        boolean notConsumed =
                !markerMatches && diff.verifiedConsumed() == 0 && !diff.nonTargetDecreased();
        if (notConsumed) {
            return ledgerDb.transitionTicketConsumption(
                    row.attemptId(),
                    row.state(),
                    "NOT_CONSUMED",
                    0,
                    afterJson,
                    datPath.toString(),
                    basic.playerdataSha256());
        }
        boolean consumedVerified =
                markerMatches && diff.verifiedConsumed() > 0 && !diff.nonTargetDecreased();
        if (!consumedVerified || diff.verifiedConsumed() > row.requestedCount()) {
            // Ambiguous evidence (marker/diff disagreement or implausible count): keep frozen.
            return false;
        }
        int verifiedCount = diff.verifiedConsumed();
        // Fix-5 (D-5): consumption is proven, but a linked business row already exists — the
        // original fulfillment already landed (or partially did), so never fulfill twice.
        try {
            if (ledgerDb.hasConsumptionBusinessCompletion(row.attemptId())) {
                plugin.getLogger()
                        .warning(
                                "login consumption recovery: business completion already exists, stays frozen attempt="
                                        + row.attemptId());
                freezeConsumption(row.attemptId());
                return false;
            }
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "login consumption recovery: business-completion check failed, stays frozen attempt="
                                    + row.attemptId(),
                            ex);
            freezeConsumption(row.attemptId());
            return false;
        }
        String mode =
                row.pullMode() == null ? "" : row.pullMode().trim().toUpperCase(Locale.ROOT);
        GachaTicketItems.Rarity rarity =
                GachaTicketItems.Rarity.parse(row.rarity()).orElse(null);
        Player online = Bukkit.getPlayer(playerId);
        String playerName = online == null ? "" : online.getName();
        switch (mode) {
            case "SINGLE_CLASSIC", "SINGLE_COMPANION_NEW" -> {
                String origin = "SINGLE_COMPANION_NEW".equals(mode) ? "COMPANION" : "CLASSIC";
                return fulfillRecoveredSingleConsumption(
                        playerId, playerName, online, row, rarity, origin, verifiedCount,
                        afterJson, datPath, basic);
            }
            case "GOKUJO" -> {
                if (online == null) {
                    return false; // announced at join only; next join retries
                }
                return fulfillRecoveredGokujoConsumption(
                        playerId, online, row, verifiedCount, afterJson, datPath, basic);
            }
            case "BATCH_MULTI", "SINGLE_COMPANION_LEGACY" -> {
                return fulfillRecoveredBatchConsumption(
                        playerId, playerName, online, row, rarity, mode, verifiedCount,
                        afterJson, datPath, basic);
            }
            default -> {
                plugin.getLogger()
                        .warning(
                                "login consumption recovery: unknown pull_mode=" + mode
                                        + " attempt=" + row.attemptId());
                return false;
            }
        }
    }

    /** Promotes a frozen consumption back to RESERVED so the single fulfillment TX can run. */
    private boolean promoteConsumptionForRecovery(GachaLedgerDb.TicketConsumptionRow row) {
        if (!"CONSUMPTION_UNKNOWN_FROZEN".equals(row.state())) {
            return true;
        }
        return ledgerDb.transitionTicketConsumption(
                row.attemptId(), "CONSUMPTION_UNKNOWN_FROZEN", "RESERVED", null, null, null, null);
    }

    private void refreezeConsumptionAfterRecoveryFailure(GachaLedgerDb.TicketConsumptionRow row) {
        if ("CONSUMPTION_UNKNOWN_FROZEN".equals(row.state())) {
            try {
                ledgerDb.transitionTicketConsumption(
                        row.attemptId(), "RESERVED", "CONSUMPTION_UNKNOWN_FROZEN", null, null, null, null);
            } catch (RuntimeException ignored) {
                // stays RESERVED; startup recovery freezes the residue
            }
        }
    }

    private boolean fulfillRecoveredSingleConsumption(
            UUID playerId,
            String playerName,
            Player online,
            GachaLedgerDb.TicketConsumptionRow row,
            GachaTicketItems.Rarity rarity,
            String origin,
            int verifiedCount,
            String afterJson,
            Path datPath,
            PlayerdataNbtVerifier.VerifiedPlayerdata basic) {
        // B-279 Fix-1 (A-02): never fulfill over an existing live/corrupt session — the single
        // path upserts a session row, which must not overwrite A-5 corrupt rows. The consumption
        // row stays frozen (no promotion happens) for the next recovery attempt.
        if (sessions.get(playerId) != null || sessions.isCorruptSession(playerId)) {
            plugin.getLogger()
                    .warning(
                            "login consumption recovery skipped: session present/corrupt player="
                                    + playerId
                                    + " attempt="
                                    + row.attemptId());
            return false;
        }
        if (rarity == null) {
            return false;
        }
        if (!promoteConsumptionForRecovery(row)) {
            return false;
        }
        PreparedSession prep =
                prepareSession(playerId, playerName, rarity, false, origin, null, row.attemptId());
        var sessionRow = sessions.toRow(prep.session(), null, row.attemptId());
        boolean ok =
                fulfillConsumption(
                        new GachaLedgerDb.ConsumptionFulfillment(
                                row.attemptId(),
                                verifiedCount,
                                afterJson,
                                datPath.toString(),
                                basic.playerdataSha256(),
                                Map.of(rarity.name(), prep.newStreak()),
                                sessionRow,
                                List.of(),
                                null));
        if (!ok) {
            refreezeConsumptionAfterRecoveryFailure(row);
            return false;
        }
        sessions.putMemory(prep.session());
        recordPullHistory(pullHistoryRow(playerId, "TICKET", prep.rolled(), rarity));
        if (online != null && LifeNotes.rareTicket(rarity, prep.rolled().upside())) {
            LifeNotes.rarePull(playerId, playerName);
        }
        return true;
    }

    private boolean fulfillRecoveredBatchConsumption(
            UUID playerId,
            String playerName,
            Player online,
            GachaLedgerDb.TicketConsumptionRow row,
            GachaTicketItems.Rarity rarity,
            String mode,
            int verifiedCount,
            String afterJson,
            Path datPath,
            PlayerdataNbtVerifier.VerifiedPlayerdata basic) {
        // B-279 Fix-1 (A-02): same session/corrupt guard as the single path; stay frozen.
        if (sessions.get(playerId) != null || sessions.isCorruptSession(playerId)) {
            plugin.getLogger()
                    .warning(
                            "login consumption recovery skipped: session present/corrupt player="
                                    + playerId
                                    + " attempt="
                                    + row.attemptId());
            return false;
        }
        if (rarity == null) {
            return false;
        }
        if (!promoteConsumptionForRecovery(row)) {
            return false;
        }
        BatchRoll roll = rollBatchPrizes(playerId, playerName, rarity, verifiedCount);
        List<GachaLedgerDb.DeliveryEntitlementRow> deliveries =
                batchDeliveries(playerId, roll, row.attemptId(), null, mode);
        boolean ok =
                fulfillConsumption(
                        new GachaLedgerDb.ConsumptionFulfillment(
                                row.attemptId(),
                                verifiedCount,
                                afterJson,
                                datPath.toString(),
                                basic.playerdataSha256(),
                                roll.pityStreakByRarity(),
                                null,
                                deliveries,
                                null));
        if (!ok) {
            refreezeConsumptionAfterRecoveryFailure(row);
            return false;
        }
        recordBatchHistory(playerId, roll, "MULTI", rarity);
        if (online != null && online.isOnline()) {
            for (var d : deliveries) {
                dispatchPendingDelivery(online, d.deliveryId());
            }
        }
        return true;
    }

    private boolean fulfillRecoveredGokujoConsumption(
            UUID playerId,
            Player online,
            GachaLedgerDb.TicketConsumptionRow row,
            int verifiedCount,
            String afterJson,
            Path datPath,
            PlayerdataNbtVerifier.VerifiedPlayerdata basic) {
        // B-279 Fix-1 (A-02): same session/corrupt guard as the single/batch paths; stay frozen.
        if (sessions.get(playerId) != null || sessions.isCorruptSession(playerId)) {
            plugin.getLogger()
                    .warning(
                            "login consumption recovery skipped: session present/corrupt player="
                                    + playerId
                                    + " attempt="
                                    + row.attemptId());
            return false;
        }
        // Fix-5 (A-7): restore the outcome ONLY from the persisted prepare row — never draw a
        // fresh gokujo result here. A missing/mismatched row keeps the consumption frozen
        // (no promotion, no fulfillment, no announcement).
        GachaLedgerDb.GokujoPrepareRow prepared;
        try {
            prepared = ledgerDb.getGokujoPrepareAttempt(row.attemptId()).orElse(null);
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "login consumption recovery: gokujo prepare read failed, stays frozen attempt="
                                    + row.attemptId(),
                            ex);
            return false;
        }
        if (prepared == null || !playerId.toString().equals(prepared.playerUuid())) {
            plugin.getLogger()
                    .warning(
                            "login consumption recovery: gokujo prepare row missing/mismatched, stays frozen attempt="
                                    + row.attemptId()
                                    + " player="
                                    + playerId);
            return false;
        }
        GokujoPrep prep = restoreGokujoPrep(playerId, online, row.attemptId(), prepared);
        if (!promoteConsumptionForRecovery(row)) {
            return false;
        }
        boolean ok =
                fulfillConsumption(
                        new GachaLedgerDb.ConsumptionFulfillment(
                                row.attemptId(),
                                verifiedCount,
                                afterJson,
                                datPath.toString(),
                                basic.playerdataSha256(),
                                Map.of(),
                                null,
                                List.of(),
                                prep.row()));
        if (!ok) {
            refreezeConsumptionAfterRecoveryFailure(row);
            return false;
        }
        recordPullHistory(gokujoHistoryRow(playerId, prep));
        if (prep.resolution() != null && prep.resolution().hit()) {
            announceGokujoWin(online, prep);
        }
        return true;
    }

    /** Fix-5 (A-7): rebuilds the in-memory prep from a persisted prepare row (no fresh draw). */
    private GokujoPrep restoreGokujoPrep(
            UUID playerId, Player online, String attemptId, GachaLedgerDb.GokujoPrepareRow prepared) {
        GokujoResolution resolution =
                new GokujoResolution(
                        prepared.hit(), prepared.prizeLabel(), prepared.claimId(), prepared.prizeId());
        GachaLedgerDb.GokujoWinRow winRow = null;
        if (prepared.hit()) {
            winRow =
                    new GachaLedgerDb.GokujoWinRow(
                            prepared.claimId(),
                            attemptId,
                            prepared.playerUuid(),
                            online.getName(),
                            prepared.prizeId(),
                            prepared.prizeLabel(),
                            prepared.createdMs(),
                            false,
                            null,
                            0L,
                            null,
                            prepared.createdMs());
        }
        return new GokujoPrep(resolution, winRow);
    }

    private static List<String> parseSlotFingerprints(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        return new ArrayList<>(List.of(json.split("\n", -1)));
    }

    private void dispatchOfflineShutdownTask(Runnable asyncTask, Runnable rejectedFallback) {
        try {
            shutdownMailExecutor.execute(asyncTask);
        } catch (RejectedExecutionException ex) {
            rejectedFallback.run();
        }
    }

    static boolean shouldRunUiOnMain(boolean primaryThread, boolean pluginEnabled) {
        return primaryThread || pluginEnabled;
    }

    private boolean runOnMain(Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
            return true;
        }
        if (!plugin.isEnabled()) {
            return false;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static final class TrackedOp {
        final CompletableFuture<CurrencyService.PostingResult> future;
        final AtomicBoolean handled = new AtomicBoolean(false);
        final Consumer<CurrencyService.PostingResult> onShutdownMain;

        TrackedOp(
                CompletableFuture<CurrencyService.PostingResult> future,
                Consumer<CurrencyService.PostingResult> onShutdownMain) {
            this.future = future;
            this.onShutdownMain = onShutdownMain;
        }
    }

    private void announce(Player player, GachaSessionStore.Session session) {
        String pityTag = session.pityForced() ? "/天井" : "";
        String freeTag = session.freeSpin() ? "/無料" : "";
        String band = session.upside() ? "上振れ" : "主帯";
        Component mat = GachaJaNames.materialFromName(session.materialName());
        Component ench = enchantComponent(session);
        player.sendMessage(
                Component.text(
                                "チケット "
                                        + GachaJaNames.ticketRarity(session.ticketRarity())
                                        + " → Lv"
                                        + session.level()
                                        + "（"
                                        + band
                                        + "）"
                                        + pityTag
                                        + freeTag
                                        + " → ")
                        .append(mat)
                        .append(Component.text(" + "))
                        .append(ench)
                        .append(Component.text(" " + session.level())));
        // Title / actionbar: アイテム · エンチャント
        ActionBarOutbox.show("FuguGacha", player,
                mat.append(Component.text(" · ")).append(ench).append(Component.text(" " + session.level())));
        player.showTitle(
                Title.title(
                        Component.text("Lv" + session.level()),
                        mat.append(Component.text(" · ")).append(ench)));
    }

    static Component enchantComponent(GachaSessionStore.Session session) {
        if (session == null) {
            return Component.text("?");
        }
        ItemStack prize = session.prize();
        if (prize != null && prize.hasItemMeta()) {
            Enchantment fromMeta = firstEnchant(prize.getItemMeta());
            if (fromMeta != null) {
                return GachaJaNames.enchant(fromMeta);
            }
        }
        // B-279 Fix-1 (A-04): same rule as resolveSessionEnchant — no cross-namespace label
        // reinterpretation for non-blank keys; unresolved keys fall through to the text
        // fallback below (display only).
        Enchantment resolved =
                GachaSessionStore.resolveEnchantByKeyOrLabel(
                        session.enchantKey(),
                        session.enchantLabel(),
                        GachaPullService::resolveEnchantByKey);
        if (resolved != null) {
            return GachaJaNames.enchant(resolved);
        }
        return enchantFallbackComponent(nonBlankKey(session.enchantKey(), session.enchantLabel()));
    }

    static String nonBlankKey(String primary, String secondary) {
        if (primary != null && !primary.isBlank()) {
            return primary;
        }
        if (secondary != null && !secondary.isBlank()) {
            return secondary;
        }
        return null;
    }

    static Component enchantFallbackComponent(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            return Component.text("?");
        }
        String trimmed = rawKey.trim().toLowerCase(Locale.ROOT);
        int colon = trimmed.indexOf(':');
        String namespace = colon > 0 ? trimmed.substring(0, colon).trim() : "minecraft";
        String bare = (colon >= 0 ? trimmed.substring(colon + 1) : trimmed).trim();
        if (namespace.isEmpty()) {
            namespace = "minecraft";
        }
        if (bare.isEmpty()) {
            return Component.text("?");
        }
        String translationKey = "enchantment." + namespace + "." + bare.replace(' ', '_');
        return Component.text(JaLang.translateOr(translationKey, bare.replace('_', ' ')));
    }

    private static Optional<ControlContext> activeContext(ControlPlaneService control) {
        ControlPlaneService.StatusResult status = control.status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            return Optional.empty();
        }
        return status.adoptedContext();
    }

    private static boolean consumeOneTicket(Player player, EquipmentSlot hand) {
        ItemStack stack = player.getInventory().getItem(hand);
        if (GachaTicketPdc.readRarityName(stack).isEmpty()) {
            return false;
        }
        int amount = stack.getAmount();
        if (amount <= 1) {
            player.getInventory().setItem(hand, null);
        } else {
            stack.setAmount(amount - 1);
            player.getInventory().setItem(hand, stack);
        }
        return true;
    }

    static String currentPeriodId() {
        ZonedDateTime z = ZonedDateTime.now(TOKYO);
        LocalDate d = z.toLocalDate();
        if (z.toLocalTime().isBefore(LocalTime.of(2, 0))) {
            d = d.minusDays(1);
        }
        return d.toString();
    }

}
