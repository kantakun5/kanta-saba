package dev.fugu.villager;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.contracts.state.OperationStatus;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.plugin.RegisteredServiceProvider;

public final class VillagerPurchaseService {
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");

    private final FuguVillagerBridgePlugin plugin;
    private final VillagerPricing pricing;
    private final VillagerBarter barter;
    private final CurrencyId currencyId;
    private final VillagerPurchaseJournal journal;
    private final boolean journalUnavailable;
    private final Map<UUID, Boolean> inFlight = new ConcurrentHashMap<>();
    // B-309 (refcounted): players with charge/refund wire calls awaiting their main-thread
    // callbacks. A charge callback that starts a refund RPC chains begin->end, so the count
    // keeps the player "wire active" across the chain instead of flickering off between the
    // charge callback end and the refund completion. Kept separate from the journal pending
    // block: only these players are "waiting on the wire" for /shop claim/reconciliation.
    private final ConcurrentHashMap<UUID, AtomicInteger> activeWireCallCounts =
            new ConcurrentHashMap<>();
    // B-309: CAS guard so at most one /shop claim runs per player at a time.
    private final Set<UUID> claimingPlayers = ConcurrentHashMap.newKeySet();
    // B-309: orders whose goods were already granted into the in-memory inventory (addItem
    // done) but whose COMPLETED record is not durable yet. Reconciliation must converge the
    // records for these, never refund them on top of the in-memory grant.
    private final Set<String> inMemoryDeliveredUnrecordedOrders = ConcurrentHashMap.newKeySet();
    // B-309: /shop claim orders already granted+saved in this JVM whose journal
    // confirmation is still
    // outstanding. A retry must re-attempt only the journal record, never re-grant.
    private final Set<String> inMemoryClaimedUnrecordedOrders = ConcurrentHashMap.newKeySet();
    // B-309: single-flight guard for reconcilePendingOrdersAsync.
    private final AtomicBoolean reconcileInFlight = new AtomicBoolean(false);
    // Test seam: main-thread scheduler override (null = production Bukkit scheduler).
    private volatile MainThreadScheduler mainThreadSchedulerOverride;

    /** Begins one wire call for {@code playerUuid} (refcount +1; null ignored). */
    void beginWireCall(UUID playerUuid) {
        if (playerUuid == null) {
            return;
        }
        activeWireCallCounts.compute(
                playerUuid,
                (key, count) -> {
                    if (count == null) {
                        return new AtomicInteger(1);
                    }
                    count.incrementAndGet();
                    return count;
                });
    }

    /** Ends one wire call for {@code playerUuid} (refcount -1; entry removed at/below zero). */
    void endWireCall(UUID playerUuid) {
        if (playerUuid == null) {
            return;
        }
        activeWireCallCounts.compute(
                playerUuid,
                (key, count) ->
                        count == null || count.decrementAndGet() <= 0 ? null : count);
    }

    /** True while at least one wire call for {@code playerUuid} is awaiting its callback. */
    boolean isWireCallActive(UUID playerUuid) {
        if (playerUuid == null) {
            return false;
        }
        AtomicInteger count = activeWireCallCounts.get(playerUuid);
        return count != null && count.get() > 0;
    }

    /** Test-only injection of the main-thread scheduler (production: the Bukkit scheduler). */
    void setMainThreadSchedulerForTest(MainThreadScheduler scheduler) {
        this.mainThreadSchedulerOverride = scheduler;
    }
    // B-309 purchase-acceptance gate (config purchases-enabled); evaluation fails closed.
    private final java.util.function.BooleanSupplier acceptanceStoppedSupplier;
    // B-309 durable-receipt hook: production is Player::saveData; tests inject a recorder.
    private volatile Consumer<Player> playerDataSaver = Player::saveData;
    // B-309 snapshot codec seam: production is the ItemStack.serializeAsBytes Base64/JSON codec;
    // harnessless tests inject a registry-free codec instead.
    private volatile Function<List<ItemStack>, String> snapshotEncoder =
            VillagerPurchaseService::encodeConsumedMaterials;
    private volatile Function<String, List<ItemStack>> snapshotDecoder =
            VillagerPurchaseService::decodeConsumedMaterials;
    // B-309 reconciliation seams (null = production Core lookup / refund posting paths).
    private volatile Function<
                    CurrencyService.ChargeLookupRequest,
                    CompletableFuture<CurrencyService.ChargeLookupResult>>
            chargeLookupFunction;
    private volatile RefundPostingFunction refundPostingFunction;
    // Non-terminal journal orders known to this service (in-flight + restored at startup),
    // keyed by order id. A player with any entry here stays blocked for re-acceptance.
    private final Object pendingLock = new Object();
    private final LinkedHashMap<String, VillagerPurchaseJournal.OrderRecord> pendingOrders =
            new LinkedHashMap<>();

    public VillagerPurchaseService(FuguVillagerBridgePlugin plugin) {
        this(plugin, createDefaultPurchaseJournal(plugin));
    }

    /**
     * Journal-injected constructor (production passes the plugin-built journal; tests can pass a
     * journal backed by a temp database or {@code null}). A {@code null} or unrestorable journal
     * makes every charge path fail closed before sending. Non-terminal orders are restored into
     * the pending set so their players stay blocked; nothing is re-charged, guessed-refunded, or
     * auto-granted here. Restored barter orders whose material return is still pending likewise
     * stay blocked with their consumed-material snapshot retained for reconciliation on the same
     * order — materials are never auto-returned or re-granted by guess on restart.
     */
    public VillagerPurchaseService(FuguVillagerBridgePlugin plugin, VillagerPurchaseJournal journal) {
        this.acceptanceStoppedSupplier =
                () -> plugin == null || !plugin.getConfig().getBoolean("purchases-enabled", true);
        this.plugin = plugin;
        this.pricing = new VillagerPricing(plugin);
        this.barter = new VillagerBarter(pricing);
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
        this.journal = journal;
        boolean unavailable = journal == null;
        if (journal != null) {
            try {
                restorePendingOrdersFromJournal();
            } catch (RuntimeException ex) {
                unavailable = true;
                try {
                    plugin.getLogger()
                            .log(
                                    Level.SEVERE,
                                    "purchase journal restore failed; purchases fail closed",
                                    ex);
                } catch (RuntimeException ignored) {
                    // The fail-closed flag below is the guarantee, not the log line.
                }
            }
        }
        this.journalUnavailable = unavailable;
    }

    /**
     * Test-only seam (no production caller): builds a service without a live plugin so the
     * always-closed purchase-acceptance gate and its fixed messages can be exercised in this
     * harnessless module. {@code plugin} stays {@code null}; gate paths never touch it (the GUI
     * refresh is skipped without a plugin). Pending orders restore exactly as in production
     * (registration only, no automatic processing).
     */
    VillagerPurchaseService(VillagerPurchaseJournal journal, boolean gateStoppedTestOnly) {
        this.acceptanceStoppedSupplier = () -> gateStoppedTestOnly;
        this.plugin = null;
        this.pricing = null;
        this.barter = null;
        this.currencyId = new CurrencyId("fugu_coin");
        this.journal = journal;
        boolean unavailable = journal == null;
        if (journal != null) {
            try {
                restorePendingOrdersFromJournal();
            } catch (RuntimeException ex) {
                unavailable = true;
            }
        }
        this.journalUnavailable = unavailable;
    }

    private static VillagerPurchaseJournal createDefaultPurchaseJournal(
            FuguVillagerBridgePlugin plugin) {
        if (plugin == null) {
            return null;
        }
        java.nio.file.Path dbPath =
                plugin.getDataFolder().toPath().resolve("purchase-orders.db");
        try {
            // Normal startup here is openExisting only, never creation: even when the DB,
            // marker, consumption ledger, and both WAL sidecars are all absent (indistinguishable
            // from an operated
            // folder whose files were all deleted, or an empty/switched save destination), this
            // constructor must not initialize an empty journal. First-run creation with an
            // operator approval file is exclusively the plugin startup path in
            // FuguVillagerBridgePlugin.createPurchaseJournal; every other state fails closed
            // with a null journal and purchases refuse pre-send.
            return VillagerPurchaseJournal.openExisting(dbPath);
        } catch (RuntimeException openEx) {
            logJournalUnavailable(plugin, openEx);
            return null;
        }
    }

    private static void logJournalUnavailable(
            FuguVillagerBridgePlugin plugin, RuntimeException ex) {
        try {
            plugin.getLogger()
                    .severe(
                            "purchase-orders.db unavailable; purchases fail closed: "
                                    + ex.getMessage());
        } catch (RuntimeException ignored) {
            // Fail-closed (null journal) stands regardless of logging.
        }
    }

    /** The durable purchase journal, or {@code null} when purchases fail closed. */
    public VillagerPurchaseJournal purchaseJournal() {
        return journal;
    }

    /** True when no usable journal exists: every charge path refuses before sending. */
    public boolean isJournalUnavailable() {
        return journalUnavailable;
    }

    /** Snapshot of this service's non-terminal journal orders (in-flight and restored). */
    public List<VillagerPurchaseJournal.OrderRecord> pendingPurchaseOrders() {
        synchronized (pendingLock) {
            return pendingOrders.values().stream()
                    .sorted(
                            java.util.Comparator.comparingLong(
                                            VillagerPurchaseJournal.OrderRecord::createdAtMs)
                                    .thenComparing(VillagerPurchaseJournal.OrderRecord::orderId))
                    .toList();
        }
    }

    public Optional<VillagerPurchaseJournal.OrderRecord> pendingPurchaseOrder(String orderId) {
        if (orderId == null) {
            return Optional.empty();
        }
        synchronized (pendingLock) {
            return Optional.ofNullable(pendingOrders.get(orderId));
        }
    }

    /** True while the player has a non-terminal journal order blocking re-acceptance. */
    public boolean hasPendingPurchase(UUID playerUuid) {
        synchronized (pendingLock) {
            return hasPendingOrderForPlayer(pendingOrders.values(), playerUuid);
        }
    }

    /**
     * Pure pending-player predicate behind {@link #hasPendingPurchase(UUID)}: restored
     * non-terminal orders (see startup restore, which registers every {@code listPending()}
     * row) block exactly their player. Null inputs never block.
     */
    static boolean hasPendingOrderForPlayer(
            Collection<VillagerPurchaseJournal.OrderRecord> pendingOrders, UUID playerUuid) {
        if (pendingOrders == null || playerUuid == null) {
            return false;
        }
        String playerId = playerUuid.toString();
        return pendingOrders.stream()
                .anyMatch(record -> record != null && playerId.equals(record.playerUuid()));
    }

    /** New purchases stay stopped while durable receipt cannot be authoritatively confirmed. */
    static final String PURCHASE_ACCEPTANCE_STOPPED_MESSAGE =
            "現在、購入受付を停止しています（受領確認の照合待ち）";

    static final String PURCHASE_ACCEPTANCE_ACQUISITION_UNKNOWN_MESSAGE =
            "現在、購入受付を停止しています。材料取得: 不明。材料の返却は照合待ちです";

    static final String PURCHASE_ACCEPTANCE_COIN_CONFIRMED_MESSAGE =
            "現在、購入受付を停止しています。コイン返金: 確定。材料の返却は照合待ちです";

    static final String PURCHASE_ACCEPTANCE_COIN_ZERO_MESSAGE =
            "現在、購入受付を停止しています。コイン決済はありません。材料の返却は照合待ちです";

    static final String PURCHASE_ACCEPTANCE_COIN_UNKNOWN_MESSAGE =
            "現在、購入受付を停止しています。コイン返金: 不明。材料の返却は照合待ちです";

    static final String PURCHASE_ACCEPTANCE_LEGACY_RETURN_MESSAGE =
            "現在、購入受付を停止しています。旧返却記録: 確定扱いせず。材料の返却は照合待ちです";

    static final String PURCHASE_ACCEPTANCE_OTHER_PENDING_MESSAGE =
            "現在、購入受付を停止しています。取引の照合待ちです";

    static final String PURCHASE_ACCEPTANCE_OTHER_PENDING_COIN_CONFIRMED_MESSAGE =
            "現在、購入受付を停止しています。取引の照合待ちです。コイン返金: 確定";

    /**
     * B-309: this service's purchase-acceptance gate. Production constructors bind it to {@code
     * purchases-enabled} in {@code FuguVillagerBridge/config.yml} (default {@code true} =
     * reopened); the test-only constructor binds the explicit stopped flag instead. A null
     * supplier or a throwing evaluation fails closed ({@code true}). {@code tryBuy} and {@code
     * tryCompanionBuy} consult this before any in-flight marker, stock reservation, material
     * removal, journal {@code PREPARED} record, charge dispatch, delivery, or terminal
     * transition, and the fixed B-271 stopped notices below remain byte-identical while stopped.
     */
    public boolean isAcceptanceStopped() {
        java.util.function.BooleanSupplier supplier = acceptanceStoppedSupplier;
        if (supplier == null) {
            return true;
        }
        try {
            return supplier.getAsBoolean();
        } catch (RuntimeException ex) {
            return true;
        }
    }

    /**
     * B-309: the static default gate is reopened ({@code false}). The B-271 permanent-close
     * hardcode is lifted; individual services still stop acceptance through {@link
     * #isAcceptanceStopped()} when their config/journal gate says so. Kept for callers that only
     * need the default verdict.
     */
    static boolean isPurchaseAcceptanceStopped() {
        return false;
    }

    /** Test-only injection of the durable-receipt hook (production default {@code Player::saveData}). */
    void setPlayerDataSaverForTest(Consumer<Player> saver) {
        this.playerDataSaver = saver == null ? Player::saveData : saver;
    }

    /** Test-only injection of the snapshot codec seam (production default is the serialize codec). */
    void setSnapshotCodecForTest(
            Function<List<ItemStack>, String> encoder, Function<String, List<ItemStack>> decoder) {
        if (encoder != null) {
            this.snapshotEncoder = encoder;
        }
        if (decoder != null) {
            this.snapshotDecoder = decoder;
        }
    }

    /** Test-only injection of the Core charge-lookup function used by reconciliation. */
    void setChargeLookupFunctionForTest(
            Function<
                            CurrencyService.ChargeLookupRequest,
                            CompletableFuture<CurrencyService.ChargeLookupResult>>
                    lookupFunction) {
        this.chargeLookupFunction = lookupFunction;
    }

    /** Test-only injection of the refund posting used by journaled refunds/reconciliation. */
    void setRefundPostingFunctionForTest(RefundPostingFunction postingFunction) {
        this.refundPostingFunction = postingFunction;
    }

    /** Snapshot encode through the codec seam (production: {@link #encodeConsumedMaterials}). */
    private String encodeMaterialsSnapshot(List<ItemStack> stacks) {
        Function<List<ItemStack>, String> encoder = snapshotEncoder;
        return encoder == null ? encodeConsumedMaterials(stacks) : encoder.apply(stacks);
    }

    /** Snapshot decode through the codec seam (production: {@link #decodeConsumedMaterials}). */
    private List<ItemStack> decodeMaterialsSnapshot(String encoded) {
        Function<String, List<ItemStack>> decoder = snapshotDecoder;
        return decoder == null ? decodeConsumedMaterials(encoded) : decoder.apply(encoded);
    }

    /**
     * B-309 refund-posting seam: posts one journaled refund under its fixed key and returns the
     * posting future. Production ({@code null}) posts through Core {@code postSourceRewardAsync}
     * exactly as before; harnessless tests inject a recording fake instead.
     */
    @FunctionalInterface
    interface RefundPostingFunction {
        CompletableFuture<CurrencyService.PostingResult> postRefund(
                UUID playerId, long amountMinor, String refundKey, String postingReason);
    }

    /**
     * Fixed re-acceptance notice for one player from the pending orders already filtered to that
     * player. The returned text never contains an order id, a player UUID, a database path, or
     * any other identifier: it only distinguishes, in fixed wording, no pending order, unresolved
     * material acquisition, a material-return obligation (with the coin refund confirmed / no
     * coin payment / coin refund unknown), a legacy {@code RETURN_CONFIRMED} row (never treated
     * as a durable receipt proof), and any other pending order. A stored coin-refund
     * confirmation is shown as confirmed only via the strict {@code isCoinRefundConfirmed()}
     * binding; anything else stays unknown.
     *
     * <p>Single-dimension states keep their existing fixed constants exactly. When several
     * dimensions are pending at once (for example a legacy row plus a coin-confirmed row, an
     * unresolved acquisition plus a coin-confirmed row, or coin confirmed and coin unknown
     * mixed), no dimension is returned early or hidden behind another: fixed non-identifying
     * fragments for every present dimension are combined, coin confirmed and coin unknown are
     * both shown when mixed, and any material-related pending order (legacy return, unresolved
     * acquisition, or material-return obligation) always carries the material-waiting fragment.
     * A {@code REFUND_PENDING} order with no material obligation and no confirmed coin refund
     * likewise surfaces as coin-unknown instead of a bare other-pending notice.
     */
    static String purchaseAcceptanceStoppedMessage(
            Collection<VillagerPurchaseJournal.OrderRecord> pendingForPlayer) {
        if (pendingForPlayer == null || pendingForPlayer.isEmpty()) {
            return PURCHASE_ACCEPTANCE_STOPPED_MESSAGE;
        }
        boolean anyLegacyReturn = false;
        boolean anyAcquisitionUnknown = false;
        boolean anyObligation = false;
        boolean anyCoinConfirmed = false;
        boolean anyCoinUnknown = false;
        boolean anyCoinZero = false;
        for (VillagerPurchaseJournal.OrderRecord record : pendingForPlayer) {
            if (record == null) {
                continue;
            }
            if (!record.isTerminal()
                    && record.materialReturnState()
                            == VillagerPurchaseJournal.MaterialReturnState.RETURN_CONFIRMED) {
                anyLegacyReturn = true;
            }
            if (record.hasUnresolvedMaterialAcquisition()) {
                anyAcquisitionUnknown = true;
            }
            boolean obligation = record.hasMaterialReturnObligation();
            if (obligation) {
                anyObligation = true;
            }
            boolean coinConfirmed = record.isCoinRefundConfirmed();
            if (coinConfirmed) {
                anyCoinConfirmed = true;
            }
            boolean coinZero =
                    !coinConfirmed
                            && record.priceMinor() <= 0L
                            && record.refundPriceMinorOrNull() == null;
            if (coinZero) {
                anyCoinZero = true;
            }
            boolean refundExpected =
                    record.refundPriceMinorOrNull() != null
                            ? record.refundPriceMinorOrNull() > 0L
                            : record.priceMinor() > 0L;
            // Coin-unknown comes from a material obligation with an expected-but-unconfirmed
            // refund, or from any REFUND_PENDING order with an expected-but-unconfirmed refund
            // (even without a material obligation). Legacy/acquisition rows keep their own
            // single-dimension fragments instead of also deriving a coin fragment from the
            // same row; a confirmed row elsewhere still contributes its confirmed fragment.
            boolean coinUnknown =
                    !coinConfirmed
                            && !coinZero
                            && refundExpected
                            && (obligation
                                    || (record.state()
                                                    == VillagerPurchaseJournal.State.REFUND_PENDING
                                            && !record.hasUnresolvedMaterialAcquisition()
                                            && record.materialReturnState()
                                                    != VillagerPurchaseJournal.MaterialReturnState
                                                            .RETURN_CONFIRMED));
            if (coinUnknown) {
                anyCoinUnknown = true;
            }
        }
        boolean anyMaterialRelated = anyLegacyReturn || anyAcquisitionUnknown || anyObligation;
        // Single-dimension states keep the existing fixed constants byte-for-byte.
        if (anyLegacyReturn
                && !anyAcquisitionUnknown
                && !anyObligation
                && !anyCoinConfirmed
                && !anyCoinUnknown) {
            return PURCHASE_ACCEPTANCE_LEGACY_RETURN_MESSAGE;
        }
        if (anyAcquisitionUnknown
                && !anyLegacyReturn
                && !anyObligation
                && !anyCoinConfirmed
                && !anyCoinUnknown) {
            return PURCHASE_ACCEPTANCE_ACQUISITION_UNKNOWN_MESSAGE;
        }
        if (anyObligation && !anyLegacyReturn && !anyAcquisitionUnknown) {
            if (anyCoinConfirmed && !anyCoinUnknown) {
                return PURCHASE_ACCEPTANCE_COIN_CONFIRMED_MESSAGE;
            }
            if (anyCoinUnknown && !anyCoinConfirmed) {
                return PURCHASE_ACCEPTANCE_COIN_UNKNOWN_MESSAGE;
            }
            if (!anyCoinConfirmed && !anyCoinUnknown && anyCoinZero) {
                return PURCHASE_ACCEPTANCE_COIN_ZERO_MESSAGE;
            }
        }
        if (!anyMaterialRelated) {
            if (anyCoinConfirmed && !anyCoinUnknown) {
                return PURCHASE_ACCEPTANCE_OTHER_PENDING_COIN_CONFIRMED_MESSAGE;
            }
            if (!anyCoinConfirmed && !anyCoinUnknown) {
                return PURCHASE_ACCEPTANCE_OTHER_PENDING_MESSAGE;
            }
        }
        // Mixed / multi-dimension states: combine one fixed fragment per present dimension so
        // nothing is hidden behind a single-dimension constant.
        List<String> fragments = new ArrayList<>();
        if (anyLegacyReturn) {
            fragments.add("旧返却記録: 確定扱いせず");
        }
        if (anyAcquisitionUnknown) {
            fragments.add("材料取得: 不明");
        }
        if (!anyMaterialRelated) {
            fragments.add("取引の照合待ちです");
        }
        if (anyCoinConfirmed && anyCoinUnknown) {
            fragments.add("コイン返金: 確定・不明が混在（コイン返金: 確定・コイン返金: 不明）");
        } else if (anyCoinConfirmed) {
            fragments.add("コイン返金: 確定");
        } else if (anyCoinUnknown) {
            fragments.add("コイン返金: 不明");
        } else if (anyCoinZero) {
            fragments.add("コイン決済はありません");
        }
        if (anyMaterialRelated) {
            fragments.add("材料の返却は照合待ちです");
        }
        return "現在、購入受付を停止しています。" + String.join("。", fragments);
    }

    /** Player-filtered form of {@link #purchaseAcceptanceStoppedMessage(Collection)}. */
    static String purchaseAcceptanceStoppedMessage(
            UUID playerUuid, Collection<VillagerPurchaseJournal.OrderRecord> pendingOrders) {
        if (playerUuid == null || pendingOrders == null || pendingOrders.isEmpty()) {
            return PURCHASE_ACCEPTANCE_STOPPED_MESSAGE;
        }
        String playerId = playerUuid.toString();
        List<VillagerPurchaseJournal.OrderRecord> mine = new ArrayList<>();
        for (VillagerPurchaseJournal.OrderRecord record : pendingOrders) {
            if (record != null && playerId.equals(record.playerUuid())) {
                mine.add(record);
            }
        }
        return purchaseAcceptanceStoppedMessage(mine);
    }

    /** Fixed gate notice for {@code playerUuid} from this service's restored/in-flight pending set. */
    String purchaseAcceptanceStoppedMessageForPlayer(UUID playerUuid) {
        Object lock = pendingLock;
        if (lock == null || pendingOrders == null) {
            return PURCHASE_ACCEPTANCE_STOPPED_MESSAGE;
        }
        List<VillagerPurchaseJournal.OrderRecord> snapshot;
        synchronized (lock) {
            snapshot = new ArrayList<>(pendingOrders.values());
        }
        return purchaseAcceptanceStoppedMessage(playerUuid, snapshot);
    }

    /**
     * Charge-send gate behind every journaled send: a {@code null}/unavailable journal (the
     * fail-closed construction state) refuses before anything is sent. Used by the
     * {@code PREPARED} recording, journal transitions, and held-order re-registration.
     */
    static boolean isChargeSendAllowed(VillagerPurchaseJournal journal, boolean journalUnavailable) {
        return journal != null && !journalUnavailable;
    }

    private void restorePendingOrdersFromJournal() {
        for (VillagerPurchaseJournal.OrderRecord record : journal.listPending()) {
            validateRestoredMaterialSnapshot(record);
            registerPendingOrder(record);
        }
    }

    /**
     * Restored barter snapshots are only checked for reconcilability here: an unreadable snapshot
     * is logged and the order still registers (blocked) for reconciliation on the same order. No
     * materials are returned, re-granted, or otherwise guessed at restore time.
     */
    private void validateRestoredMaterialSnapshot(VillagerPurchaseJournal.OrderRecord record) {
        if (record == null
                || record.consumedMaterialsSnapshot() == null
                || record.consumedMaterialsSnapshot().isBlank()) {
            return;
        }
        try {
            decodeMaterialsSnapshot(record.consumedMaterialsSnapshot());
        } catch (RuntimeException ex) {
            try {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "restored barter material snapshot unreadable; order held for"
                                        + " reconciliation cause="
                                        + ex.getClass().getSimpleName());
            } catch (RuntimeException ignored) {
                // The pending registration (block) stands regardless of logging.
            }
        }
    }

    private void registerPendingOrder(VillagerPurchaseJournal.OrderRecord record) {
        if (record == null || record.orderId() == null) {
            return;
        }
        synchronized (pendingLock) {
            pendingOrders.put(record.orderId(), record);
        }
        try {
            UUID playerUuid = UUID.fromString(record.playerUuid());
            inFlight.putIfAbsent(playerUuid, Boolean.TRUE);
        } catch (RuntimeException ignored) {
            // The pending record stays listed/blocking by player id even if unparseable.
        }
    }

    /**
     * Releases the in-flight slot only when the player has no pending journal order left.
     * Terminal journal recording (success) unregisters the order first; any failed recording,
     * UNKNOWN outcome, or refund callback without a terminal record keeps the order pending here,
     * so this helper keeps the slot set.
     */
    private void releaseInFlight(UUID playerUuid) {
        if (playerUuid == null) {
            return;
        }
        if (!shouldReleaseInFlight(hasPendingPurchase(playerUuid))) {
            inFlight.putIfAbsent(playerUuid, Boolean.TRUE);
            return;
        }
        inFlight.remove(playerUuid);
    }

    /** B-309: held-goods notice when a charged delivery could not be stored in the inventory. */
    static final String DELIVERY_HELD_FOR_CLAIM_MESSAGE =
            "インベントリに空きがないため商品を保管しました。空き枠を作って /shop claim で受け取れます";

    /** B-309: new-purchase guidance while the player still has a claimable held order. */
    static final String CLAIMABLE_PENDING_MESSAGE =
            "保留中の受取品・返却材料があります。空き枠を作って /shop claim を実行してください";

    /** B-309: new-purchase guidance while the player's held order is still reconciling. */
    static final String RECONCILING_PENDING_MESSAGE =
            "前回の取引を照合中です。しばらく待つかスタッフへお知らせください";

    /** B-309 {@code /shop claim} outcome: claimed counts plus what still remains held. */
    public record ClaimSummary(
            int claimedOrders,
            int claimedStacks,
            int remainingClaimable,
            int remainingReconciling,
            String message) {}

    /** B-309 reconciliation outcome counts plus per-order detail lines for the OP command. */
    public record ReconcileSummary(
            int inspected,
            int resolved,
            int awaitingClaim,
            int manualReview,
            int errors,
            List<String> details) {
        public ReconcileSummary {
            details = details == null ? List.of() : List.copyOf(details);
        }
    }

    /** True for a held order the owner may receive right now through {@code /shop claim}. */
    static boolean isClaimable(VillagerPurchaseJournal.OrderRecord record) {
        return record != null
                && (record.hasDeliveryClaimPending() || isMaterialClaimable(record));
    }

    /**
     * True for acquired barter materials the owner may claim: a {@code REFUND_PENDING} order
     * (coin refund separated on its own record), or a {@code PREPARED} order whose fixed
     * unconfirmed-hold reason proves the charge side already settled. A still-unreconciled
     * {@code PREPARED} order (acquired reason) is deliberately not claimable here.
     */
    static boolean isMaterialClaimable(VillagerPurchaseJournal.OrderRecord record) {
        return record != null
                && record.hasMaterialReturnObligation()
                && (record.state() == VillagerPurchaseJournal.State.REFUND_PENDING
                        || (record.state() == VillagerPurchaseJournal.State.PREPARED
                                && MATERIAL_RETURN_UNCONFIRMED_REASON.equals(record.reason())));
    }

    /** Fixed guidance for the next purchase attempt while any order for the player is pending. */
    String pendingPurchaseGuidanceForPlayer(UUID playerUuid) {
        String playerId = playerUuid == null ? null : playerUuid.toString();
        synchronized (pendingLock) {
            for (VillagerPurchaseJournal.OrderRecord record : pendingOrders.values()) {
                if (record != null
                        && playerId != null
                        && playerId.equals(record.playerUuid())
                        && isClaimable(record)) {
                    return CLAIMABLE_PENDING_MESSAGE;
                }
            }
        }
        return RECONCILING_PENDING_MESSAGE;
    }

    /** Rebuilds the in-memory pending set from the durable journal (claim/reconcile entry). */
    private boolean refreshPendingOrdersFromJournal() {
        if (!isChargeSendAllowed(journal, journalUnavailable)) {
            return false;
        }
        try {
            List<VillagerPurchaseJournal.OrderRecord> fresh = journal.listPending();
            synchronized (pendingLock) {
                pendingOrders.clear();
            }
            for (VillagerPurchaseJournal.OrderRecord record : fresh) {
                validateRestoredMaterialSnapshot(record);
                registerPendingOrder(record);
            }
            return true;
        } catch (RuntimeException ex) {
            try {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "purchase journal pending refresh failed; claim held",
                                ex);
            } catch (RuntimeException ignored) {
                // The refusal/hold below stands regardless of logging.
            }
            return false;
        }
    }

    private VillagerPurchaseJournal.OrderRecord freshJournalRecord(String orderId) {
        if (!isChargeSendAllowed(journal, journalUnavailable) || orderId == null) {
            return null;
        }
        try {
            return journal.findById(orderId).orElse(null);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** Outcome of adding every stack to a live inventory (full-fit check + save hook). */
    enum InventoryAddOutcome {
        ADDED_SAVED,
        NOT_FIT,
        SAVER_FAILED
    }

    /** Backs up storage contents (per-slot clones; null slots stay null). */
    private static ItemStack[] cloneStorageContents(ItemStack[] storage) {
        if (storage == null) {
            return new ItemStack[0];
        }
        ItemStack[] copy = new ItemStack[storage.length];
        for (int i = 0; i < storage.length; i++) {
            copy[i] = storage[i] == null ? null : storage[i].clone();
        }
        return copy;
    }

    private void rollbackStorageContents(Player player, ItemStack[] backup) {
        try {
            player.getInventory().setStorageContents(cloneStorageContents(backup));
        } catch (RuntimeException ignored) {
            // Best-effort memory rollback; the journal order stays held either way.
        }
    }

    /**
     * B-309 immediate-delivery core shared by the non-barter paths and {@code /shop claim}:
     * only a complete fit is attempted — storage is backed up first, every stack is added
     * (any leftover or exception rolls the backup back), then {@code playerDataSaver} runs.
     * A saver failure keeps the in-memory grant untouched unless {@code
     * rollbackOnSaverFailure} asks for the backup restore (claim path, where the durable
     * snapshot already exists and a retry must grant exactly once).
     */
    private InventoryAddOutcome tryAddAllSaved(
            Player player, List<ItemStack> stacks, boolean rollbackOnSaverFailure) {
        if (player == null || stacks == null || stacks.isEmpty()) {
            return InventoryAddOutcome.NOT_FIT;
        }
        boolean online;
        try {
            online = player.isOnline();
        } catch (RuntimeException ignored) {
            online = false;
        }
        if (!online) {
            return InventoryAddOutcome.NOT_FIT;
        }
        ItemStack[] storage;
        try {
            storage = player.getInventory().getStorageContents();
        } catch (RuntimeException ignored) {
            return InventoryAddOutcome.NOT_FIT;
        }
        List<ItemStack> storageList = storage == null ? List.of() : Arrays.asList(storage);
        if (!canFitAllMaterials(storageList, stacks)) {
            return InventoryAddOutcome.NOT_FIT;
        }
        ItemStack[] backup = cloneStorageContents(storage);
        try {
            for (ItemStack stack : stacks) {
                Map<Integer, ItemStack> leftover = player.getInventory().addItem(stack.clone());
                if (leftover != null && !leftover.isEmpty()) {
                    rollbackStorageContents(player, backup);
                    return InventoryAddOutcome.NOT_FIT;
                }
            }
        } catch (RuntimeException ex) {
            rollbackStorageContents(player, backup);
            return InventoryAddOutcome.NOT_FIT;
        }
        try {
            Consumer<Player> saver = playerDataSaver;
            if (saver != null) {
                saver.accept(player);
            }
        } catch (RuntimeException ex) {
            if (rollbackOnSaverFailure) {
                rollbackStorageContents(player, backup);
            }
            return InventoryAddOutcome.SAVER_FAILED;
        }
        return InventoryAddOutcome.ADDED_SAVED;
    }

    /** Outcome of {@link #attemptImmediateDeliveryOrHold} for the non-barter charge paths. */
    enum ImmediateDeliveryOutcome {
        DELIVERED_SAVED,
        DELIVERED_PENDING,
        HELD_FOR_CLAIM,
        HOLD_FAILED
    }

    /**
     * B-309 non-barter delivery: an online full fit is granted and saved ({@code
     * DELIVERED_SAVED}; the caller then runs the delivered-completion sequence). A saver
     * failure after the in-memory grant keeps the items where they are and only records
     * delivered-pending ({@code DELIVERED_PENDING}, no re-grant/refund). Offline or no-fit
     * orders are never dropped on the ground: the goods snapshot is journaled for {@code
     * /shop claim} ({@code HELD_FOR_CLAIM}) instead.
     */
    ImmediateDeliveryOutcome attemptImmediateDeliveryOrHold(
            Player player, String orderId, List<ItemStack> stacks) {
        if (orderId == null || stacks == null || stacks.isEmpty()) {
            return ImmediateDeliveryOutcome.HOLD_FAILED;
        }
        InventoryAddOutcome added = tryAddAllSaved(player, stacks, false);
        if (added == InventoryAddOutcome.ADDED_SAVED
                || added == InventoryAddOutcome.SAVER_FAILED) {
            // Goods are in the in-memory inventory now: keep the order marked until the
            // COMPLETED record is durable, so reconciliation converges records instead of
            // refunding on top of the grant.
            inMemoryDeliveredUnrecordedOrders.add(orderId);
        }
        if (added == InventoryAddOutcome.ADDED_SAVED) {
            return ImmediateDeliveryOutcome.DELIVERED_SAVED;
        }
        if (added == InventoryAddOutcome.SAVER_FAILED) {
            try {
                markPurchaseDeliveredPending(orderId);
            } catch (RuntimeException ignored) {
                // Delivered-pending recording is best-effort here; the order stays held.
            }
            return ImmediateDeliveryOutcome.DELIVERED_PENDING;
        }
        String snapshot;
        try {
            snapshot = encodeMaterialsSnapshot(stacks);
        } catch (RuntimeException ex) {
            return ImmediateDeliveryOutcome.HOLD_FAILED;
        }
        if (snapshot == null || snapshot.isBlank()) {
            return ImmediateDeliveryOutcome.HOLD_FAILED;
        }
        return holdPurchaseDeliveryForClaim(orderId, snapshot)
                ? ImmediateDeliveryOutcome.HELD_FOR_CLAIM
                : ImmediateDeliveryOutcome.HOLD_FAILED;
    }

    /** Durably holds a charged delivery for {@code /shop claim} and refreshes the pending set. */
    private boolean holdPurchaseDeliveryForClaim(String orderId, String snapshot) {
        if (!isChargeSendAllowed(journal, journalUnavailable)
                || orderId == null
                || snapshot == null
                || snapshot.isBlank()) {
            return false;
        }
        try {
            boolean recorded =
                    journal.holdDeliveryForClaim(
                            orderId,
                            snapshot,
                            VillagerPurchaseJournal.DELIVERY_HELD_FOR_CLAIM_REASON,
                            System.currentTimeMillis());
            if (!recorded) {
                return false;
            }
            journal.findById(orderId).ifPresent(this::registerPendingOrder);
            return true;
        } catch (RuntimeException ex) {
            try {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "purchase journal delivery hold failed order="
                                        + orderId
                                        + "; order stays pending",
                                ex);
            } catch (RuntimeException ignored) {
                // The hold (false) stands regardless of logging.
            }
            return false;
        }
    }

    /** Durably clears a claimed material obligation after a saved grant; snapshot is retained. */
    private boolean markPurchaseMaterialReturnClaimedSaved(String orderId, UUID playerUuid) {
        if (!isChargeSendAllowed(journal, journalUnavailable)
                || orderId == null
                || playerUuid == null) {
            return false;
        }
        try {
            boolean recorded =
                    journal.markMaterialReturnClaimedSaved(
                            orderId,
                            playerUuid.toString(),
                            VillagerPurchaseJournal.MATERIAL_RETURN_CLAIMED_SAVED_REASON,
                            System.currentTimeMillis());
            if (!recorded) {
                return false;
            }
            journal.findById(orderId).ifPresent(this::registerPendingOrder);
            return true;
        } catch (RuntimeException ex) {
            try {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "purchase journal material claimed-saved record failed order="
                                        + orderId
                                        + "; order stays pending",
                                ex);
            } catch (RuntimeException ignored) {
                // The hold (false) stands regardless of logging.
            }
            return false;
        }
    }

    /**
     * B-309 owner claim behind {@code /shop claim} (main thread only): grants every claimable
     * held order of this player — held goods and settled barter materials — after a complete
     * fit check, full inventory add, and {@code playerDataSaver}, then durably confirms each
     * order (delivered-pending + COMPLETED for goods; claimed-saved + the terminal record for
     * materials) so re-acceptance unblocks. Wire-waiting players and concurrent claims are
     * refused without side effects; a no-fit order stays claimable for a later retry.
     */
    public ClaimSummary claimPendingForPlayer(Player player) {
        UUID playerUuid = null;
        boolean online = false;
        if (player != null) {
            try {
                playerUuid = player.getUniqueId();
                online = player.isOnline();
            } catch (RuntimeException ignored) {
                playerUuid = null;
                online = false;
            }
        }
        if (player == null || !online || playerUuid == null) {
            return new ClaimSummary(0, 0, 0, 0, "オンラインのプレイヤーのみ実行できます");
        }
        if (!isChargeSendAllowed(journal, journalUnavailable)) {
            return new ClaimSummary(
                    0, 0, 0, 0, "現在購入台帳が利用できないため受け取れません");
        }
        if (!refreshPendingOrdersFromJournal()) {
            // DB read failed: never continue on the stale in-memory cache (it could grant
            // against orders already settled elsewhere in this JVM's view).
            return new ClaimSummary(
                    0, 0, 0, 0, "現在購入台帳を読み取れないため受け取れません");
        }
        if (isWireCallActive(playerUuid) || !claimingPlayers.add(playerUuid)) {
            int[] remaining = remainingClaimCounts(playerUuid);
            return new ClaimSummary(
                    0,
                    0,
                    remaining[0],
                    remaining[1],
                    "決済処理の応答待ちです。数秒後にもう一度 /shop claim をお試しください");
        }
        try {
            int claimedOrders = 0;
            int claimedStacks = 0;
            String playerId = playerUuid.toString();
            for (VillagerPurchaseJournal.OrderRecord record : pendingPurchaseOrders()) {
                if (record == null || !playerId.equals(record.playerUuid())) {
                    continue;
                }
                boolean claimedRetry =
                        inMemoryClaimedUnrecordedOrders.contains(record.orderId());
                boolean delivery =
                        record.hasDeliveryClaimPending()
                                || (claimedRetry
                                        && record.state()
                                                == VillagerPurchaseJournal.State.CHARGE_CONFIRMED
                                        && record.deliveredAtMsOrNull() != null
                                        && !"barter".equals(record.kind())
                                        && record.materialReturnState()
                                                == VillagerPurchaseJournal.MaterialReturnState.NONE);
                boolean material = !delivery && isMaterialClaimable(record);
                if (!delivery && !material) {
                    continue;
                }
                List<ItemStack> stacks;
                try {
                    stacks = decodeMaterialsSnapshot(record.consumedMaterialsSnapshot());
                } catch (RuntimeException ex) {
                    continue;
                }
                if (stacks == null || stacks.isEmpty()) {
                    continue;
                }
                if (!claimedRetry) {
                    if (tryAddAllSaved(player, stacks, true) != InventoryAddOutcome.ADDED_SAVED) {
                        continue;
                    }
                    // Granted+saved in memory: from here a journal-record failure must only
                    // retry the record on the next claim, never grant a second copy.
                    inMemoryClaimedUnrecordedOrders.add(record.orderId());
                }
                if (delivery) {
                    if (!markPurchaseDeliveredPending(record.orderId())) {
                        continue;
                    }
                    if (!markPurchaseCompleted(record.orderId())) {
                        continue;
                    }
                    inMemoryClaimedUnrecordedOrders.remove(record.orderId());
                    claimedOrders++;
                    claimedStacks += stacks.size();
                } else {
                    if (!markPurchaseMaterialReturnClaimedSaved(record.orderId(), playerUuid)) {
                        continue;
                    }
                    inMemoryClaimedUnrecordedOrders.remove(record.orderId());
                    claimedOrders++;
                    claimedStacks += stacks.size();
                    if (record.state() == VillagerPurchaseJournal.State.PREPARED) {
                        transitionPurchaseOrder(
                                record.orderId(),
                                VillagerPurchaseJournal.State.REJECTED,
                                null,
                                null,
                                "rejected_uncharged_materials_claimed_saved");
                    } else if (record.state() == VillagerPurchaseJournal.State.REFUND_PENDING
                            && (record.isCoinRefundConfirmed()
                                    || Long.valueOf(0L).equals(
                                            record.refundPriceMinorOrNull()))) {
                        transitionPurchaseOrder(
                                record.orderId(),
                                VillagerPurchaseJournal.State.REFUNDED,
                                null,
                                null,
                                "refund_and_materials_claimed_saved");
                    }
                    // Coin-unconfirmed REFUND_PENDING orders keep reconciling the coin side
                    // only; refresh their pending snapshot. Terminal records stay removed
                    // from the pending set (transitionPurchaseOrder already unregistered).
                    VillagerPurchaseJournal.OrderRecord refreshed =
                            freshJournalRecord(record.orderId());
                    if (refreshed != null && !refreshed.isTerminal()) {
                        registerPendingOrder(refreshed);
                    } else if (refreshed != null) {
                        synchronized (pendingLock) {
                            pendingOrders.remove(record.orderId());
                        }
                    }
                }
            }
            releaseInFlight(playerUuid);
            int[] remaining = remainingClaimCounts(playerUuid);
            String message;
            if (claimedOrders > 0) {
                message =
                        "受け取りが完了しました（"
                                + claimedOrders
                                + "件・"
                                + claimedStacks
                                + "スタック）";
                if (remaining[0] > 0) {
                    message +=
                            "。まだ受け取れない保留品があります。空き枠を作って /shop claim を"
                                    + "実行してください";
                } else if (remaining[1] > 0) {
                    message += "。照合中の取引が残っています";
                }
            } else if (remaining[0] > 0) {
                message =
                        "インベントリに空きがないため受け取れません。空き枠を作って /shop claim"
                                + " を実行してください";
            } else if (remaining[1] > 0) {
                message = "照合中のため受け取れません。しばらく待つかスタッフへお知らせください";
            } else {
                message = "受け取る保留品はありません";
            }
            return new ClaimSummary(
                    claimedOrders, claimedStacks, remaining[0], remaining[1], message);
        } finally {
            claimingPlayers.remove(playerUuid);
        }
    }

    /** [claimable, reconciling] pending counts for one player from the in-memory pending set. */
    private int[] remainingClaimCounts(UUID playerUuid) {
        int claimable = 0;
        int reconciling = 0;
        if (playerUuid == null) {
            return new int[] {0, 0};
        }
        String playerId = playerUuid.toString();
        synchronized (pendingLock) {
            for (VillagerPurchaseJournal.OrderRecord record : pendingOrders.values()) {
                if (record == null || !playerId.equals(record.playerUuid())) {
                    continue;
                }
                if (isClaimable(record)) {
                    claimable++;
                } else {
                    reconciling++;
                }
            }
        }
        return new int[] {claimable, reconciling};
    }

    /** Fixed Core charge reason per journal kind (reconciliation lookup payload). */
    static String chargeReasonForKind(String kind) {
        if ("vanilla".equals(kind)) {
            return "villager_oracle_buy";
        }
        if ("barter".equals(kind)) {
            return "villager_barter";
        }
        return "trader_buy";
    }

    /** Fixed Core refund reason per journal kind (reconciliation/idempotent resend payload). */
    static String refundReasonForKind(String kind) {
        if ("vanilla".equals(kind)) {
            return "villager_oracle_buy_refund";
        }
        if ("barter".equals(kind)) {
            return "villager_barter_refund";
        }
        return "trader_buy_refund";
    }

    /** True when the record matches the reconcile filter exactly (order id or player UUID). */
    static boolean matchesReconcileFilter(
            VillagerPurchaseJournal.OrderRecord record, String filterOrderIdOrPlayerUuidOrNull) {
        if (record == null
                || filterOrderIdOrPlayerUuidOrNull == null
                || filterOrderIdOrPlayerUuidOrNull.isBlank()) {
            return true;
        }
        String filter = filterOrderIdOrPlayerUuidOrNull.trim();
        if (filter.equalsIgnoreCase(record.orderId())
                || filter.equalsIgnoreCase(record.playerUuid())) {
            return true;
        }
        try {
            return UUID.fromString(filter).equals(UUID.fromString(record.playerUuid()));
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /** Per-order reconciliation tally. */
    enum ReconcileOutcome {
        RESOLVED,
        AWAITING_CLAIM,
        MANUAL_REVIEW,
        ERROR,
        SKIPPED
    }

    /**
     * B-309 Core reconciliation shared by startup and the OP command: every pending order (or
     * only the exact order/player filter) is settled against the durable journal and, for
     * {@code PREPARED} rows, the Core sink-charge ledger read ({@code lookupSinkChargeAsync}).
     * Uncharged rows terminate or become owner-claimable, charged-but-undelivered rows refund
     * under their fixed derived key, delivered-pending rows complete, and unconfirmed refunds
     * resend idempotently. Ambiguous evidence (payload mismatch, unresolved acquisition,
     * legacy material rows) is never guessed: it is counted for manual review and held.
     */
    public CompletableFuture<ReconcileSummary> reconcilePendingOrdersAsync(
            String filterOrderIdOrPlayerUuidOrNull) {
        if (!isChargeSendAllowed(journal, journalUnavailable)) {
            return CompletableFuture.completedFuture(
                    new ReconcileSummary(0, 0, 0, 0, 1, List.of("purchase journal unavailable")));
        }
        if (!reconcileInFlight.compareAndSet(false, true)) {
            return CompletableFuture.completedFuture(
                    new ReconcileSummary(
                            0, 0, 0, 0, 1, List.of("reconciliation already in progress")));
        }
        List<VillagerPurchaseJournal.OrderRecord> candidates;
        try {
            candidates = new ArrayList<>();
            for (VillagerPurchaseJournal.OrderRecord record : journal.listPending()) {
                if (matchesReconcileFilter(record, filterOrderIdOrPlayerUuidOrNull)) {
                    candidates.add(record);
                }
            }
        } catch (RuntimeException ex) {
            reconcileInFlight.set(false);
            return CompletableFuture.completedFuture(
                    new ReconcileSummary(0, 0, 0, 0, 1, List.of("pending list failed")));
        }
        java.util.concurrent.atomic.AtomicInteger resolved =
                new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger awaitingClaim =
                new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger manualReview =
                new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger errors =
                new java.util.concurrent.atomic.AtomicInteger();
        List<String> details = java.util.Collections.synchronizedList(new ArrayList<>());
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
        for (VillagerPurchaseJournal.OrderRecord candidate : candidates) {
            String orderId = candidate.orderId();
            chain =
                    chain.thenCompose(
                            ignored ->
                                    reconcileOneOrder(orderId)
                                            .handle(
                                                    (outcome, error) -> {
                                                        ReconcileOutcome result =
                                                                error != null || outcome == null
                                                                        ? ReconcileOutcome.ERROR
                                                                        : outcome;
                                                        switch (result) {
                                                            case RESOLVED -> resolved.incrementAndGet();
                                                            case AWAITING_CLAIM ->
                                                                    awaitingClaim.incrementAndGet();
                                                            case MANUAL_REVIEW ->
                                                                    manualReview.incrementAndGet();
                                                            case ERROR -> errors.incrementAndGet();
                                                            case SKIPPED -> {}
                                                        }
                                                        details.add(
                                                                orderId
                                                                        + " "
                                                                        + result.name());
                                                        return null;
                                                    }));
        }
        int inspected = candidates.size();
        return chain
                .thenApply(
                        ignored ->
                                new ReconcileSummary(
                                        inspected,
                                        resolved.get(),
                                        awaitingClaim.get(),
                                        manualReview.get(),
                                        errors.get(),
                                        details))
                .whenComplete(
                        (summary, error) -> {
                            // Always release the single-flight guard, success or failure.
                            reconcileInFlight.set(false);
                        });
    }

    /** Reconciles one order from its freshest journal row; never guesses ambiguous evidence. */
    private CompletableFuture<ReconcileOutcome> reconcileOneOrder(String orderId) {
        VillagerPurchaseJournal.OrderRecord record = freshJournalRecord(orderId);
        if (record == null || record.isTerminal()) {
            return CompletableFuture.completedFuture(ReconcileOutcome.SKIPPED);
        }
        UUID playerUuid;
        try {
            playerUuid = UUID.fromString(record.playerUuid());
        } catch (RuntimeException ignored) {
            return CompletableFuture.completedFuture(ReconcileOutcome.MANUAL_REVIEW);
        }
        if (isWireCallActive(playerUuid)) {
            return CompletableFuture.completedFuture(ReconcileOutcome.SKIPPED);
        }
        if (inMemoryDeliveredUnrecordedOrders.contains(orderId)) {
            // Goods are already in the owner's in-memory inventory: never refund/return on
            // top of that grant. Converge only the durable records, else hold for review.
            if (record.isTerminal()) {
                inMemoryDeliveredUnrecordedOrders.remove(orderId);
                return CompletableFuture.completedFuture(ReconcileOutcome.SKIPPED);
            }
            if (record.state() != VillagerPurchaseJournal.State.CHARGE_CONFIRMED) {
                return CompletableFuture.completedFuture(ReconcileOutcome.MANUAL_REVIEW);
            }
            if ("barter".equals(record.kind()) && record.hasMaterialReturnObligation()) {
                if (!markPurchaseMaterialsDelivered(orderId)) {
                    return CompletableFuture.completedFuture(ReconcileOutcome.MANUAL_REVIEW);
                }
            }
            if (!markPurchaseDeliveredPending(orderId)) {
                return CompletableFuture.completedFuture(ReconcileOutcome.MANUAL_REVIEW);
            }
            boolean completed = markPurchaseCompleted(orderId);
            return CompletableFuture.completedFuture(
                    completed ? ReconcileOutcome.RESOLVED : ReconcileOutcome.MANUAL_REVIEW);
        }
        try {
            return switch (record.state()) {
                case PREPARED -> reconcilePrepared(record);
                case CHARGE_CONFIRMED -> reconcileChargeConfirmed(record);
                case REFUND_PENDING -> reconcileRefundPending(record);
                case COMPLETED, REFUNDED, REJECTED ->
                        CompletableFuture.completedFuture(ReconcileOutcome.SKIPPED);
            };
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(ReconcileOutcome.ERROR);
        }
    }

    private CompletableFuture<ReconcileOutcome> reconcilePrepared(
            VillagerPurchaseJournal.OrderRecord record) {
        if (record.isMaterialNotAcquired()) {
            boolean recorded =
                    transitionPurchaseOrder(
                            record.orderId(),
                            VillagerPurchaseJournal.State.REJECTED,
                            null,
                            null,
                            "reconciled_not_acquired");
            return CompletableFuture.completedFuture(
                    recorded ? ReconcileOutcome.RESOLVED : ReconcileOutcome.ERROR);
        }
        if (record.hasUnresolvedMaterialAcquisition()) {
            return CompletableFuture.completedFuture(ReconcileOutcome.MANUAL_REVIEW);
        }
        if (record.hasMaterialReturnObligation()
                && MATERIAL_RETURN_UNCONFIRMED_REASON.equals(record.reason())) {
            return CompletableFuture.completedFuture(ReconcileOutcome.AWAITING_CLAIM);
        }
        if (record.priceMinor() <= 0L) {
            return CompletableFuture.completedFuture(ReconcileOutcome.MANUAL_REVIEW);
        }
        return reconcilePreparedLookup(record);
    }

    private CompletableFuture<ReconcileOutcome> reconcilePreparedLookup(
            VillagerPurchaseJournal.OrderRecord record) {
        CurrencyService.ChargeLookupRequest request;
        try {
            request =
                    new CurrencyService.ChargeLookupRequest(
                            new IdempotencyKey(record.chargeKey()),
                            new PlayerId(record.playerUuid()),
                            currencyId.value(),
                            UNUSED_SINK.value(),
                            record.priceMinor(),
                            chargeReasonForKind(record.kind()));
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(ReconcileOutcome.ERROR);
        }
        CompletableFuture<CurrencyService.ChargeLookupResult> lookup;
        try {
            lookup = lookupSinkChargeForReconcile(request);
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(ReconcileOutcome.ERROR);
        }
        if (lookup == null) {
            return CompletableFuture.completedFuture(ReconcileOutcome.ERROR);
        }
        CompletableFuture<ReconcileOutcome> done = new CompletableFuture<>();
        try {
            lookup.whenComplete(
                    (result, error) -> {
                        try {
                            if (error != null || result == null || result.status() == null) {
                                done.complete(ReconcileOutcome.ERROR);
                                return;
                            }
                            // Re-read before any transition: the row may have moved while the
                            // lookup was in flight (claim/operator/another reconcile step).
                            VillagerPurchaseJournal.OrderRecord fresh =
                                    freshJournalRecord(record.orderId());
                            if (fresh == null
                                    || fresh.state() != VillagerPurchaseJournal.State.PREPARED) {
                                done.complete(ReconcileOutcome.MANUAL_REVIEW);
                                return;
                            }
                            switch (result.status()) {
                                case NOT_FOUND -> {
                                    if (fresh.hasMaterialReturnObligation()) {
                                        boolean held =
                                                beginPurchaseMaterialReturn(fresh.orderId());
                                        done.complete(
                                                held
                                                        ? ReconcileOutcome.AWAITING_CLAIM
                                                        : ReconcileOutcome.ERROR);
                                    } else {
                                        boolean recorded =
                                                transitionPurchaseOrder(
                                                        fresh.orderId(),
                                                        VillagerPurchaseJournal.State.REJECTED,
                                                        null,
                                                        null,
                                                        "reconciled_uncharged_not_found");
                                        done.complete(
                                                recorded
                                                        ? ReconcileOutcome.RESOLVED
                                                        : ReconcileOutcome.ERROR);
                                    }
                                }
                                case FOUND -> {
                                    boolean committed =
                                            result.operationStatus().isPresent()
                                                    && result.operationStatus().get()
                                                            == OperationStatus.COMMITTED;
                                    if (!committed) {
                                        done.complete(ReconcileOutcome.MANUAL_REVIEW);
                                        return;
                                    }
                                    if (!markPurchaseChargeConfirmed(fresh.orderId())) {
                                        done.complete(ReconcileOutcome.ERROR);
                                        return;
                                    }
                                    reconcileRefundFlow(
                                                    fresh,
                                                    fresh.priceMinor(),
                                                    refundReasonForKind(fresh.kind()),
                                                    fresh.hasMaterialReturnObligation())
                                            .whenComplete(
                                                    (outcome, flowError) ->
                                                            done.complete(
                                                                    flowError != null
                                                                            || outcome == null
                                                                            ? ReconcileOutcome.ERROR
                                                                            : outcome));
                                }
                                case PAYLOAD_MISMATCH -> done.complete(
                                        ReconcileOutcome.MANUAL_REVIEW);
                                case UNSUPPORTED, ERROR -> done.complete(ReconcileOutcome.ERROR);
                            }
                        } catch (RuntimeException ex) {
                            done.complete(ReconcileOutcome.ERROR);
                        }
                    });
        } catch (RuntimeException ex) {
            done.complete(ReconcileOutcome.ERROR);
        }
        return done;
    }

    /** Core lookup used by reconciliation: injected function first, production Core otherwise. */
    private CompletableFuture<CurrencyService.ChargeLookupResult> lookupSinkChargeForReconcile(
            CurrencyService.ChargeLookupRequest request) {
        Function<
                        CurrencyService.ChargeLookupRequest,
                        CompletableFuture<CurrencyService.ChargeLookupResult>>
                lookupFunction = chargeLookupFunction;
        if (lookupFunction != null) {
            return lookupFunction.apply(request);
        }
        try {
            Optional<ActiveEco> eco = economy();
            if (eco.isEmpty()) {
                return CompletableFuture.completedFuture(
                        CurrencyService.ChargeLookupResult.unsupported());
            }
            CompletableFuture<CurrencyService.ChargeLookupResult> future =
                    eco.get().currency().lookupSinkChargeAsync(request);
            return future == null
                    ? CompletableFuture.completedFuture(CurrencyService.ChargeLookupResult.error())
                    : future;
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(CurrencyService.ChargeLookupResult.error());
        }
    }

    private CompletableFuture<ReconcileOutcome> reconcileChargeConfirmed(
            VillagerPurchaseJournal.OrderRecord record) {
        if (record.isDeliveredPending() && !record.blocksTerminalTransition()) {
            boolean recorded =
                    transitionPurchaseOrder(
                            record.orderId(),
                            VillagerPurchaseJournal.State.COMPLETED,
                            null,
                            null,
                            "reconciled_delivered_pending");
            return CompletableFuture.completedFuture(
                    recorded ? ReconcileOutcome.RESOLVED : ReconcileOutcome.ERROR);
        }
        if (record.hasDeliveryClaimPending()) {
            return CompletableFuture.completedFuture(ReconcileOutcome.AWAITING_CLAIM);
        }
        if (record.deliveredAtMsOrNull() != null) {
            // Delivered but terminal-blocked (e.g. legacy material row): never guess.
            return CompletableFuture.completedFuture(ReconcileOutcome.MANUAL_REVIEW);
        }
        return reconcileRefundFlow(
                record,
                record.priceMinor(),
                refundReasonForKind(record.kind()),
                record.hasMaterialReturnObligation());
    }

    private CompletableFuture<ReconcileOutcome> reconcileRefundPending(
            VillagerPurchaseJournal.OrderRecord record) {
        if (record.isCoinRefundConfirmed()) {
            if (!record.blocksTerminalTransition()) {
                boolean recorded =
                        transitionPurchaseOrder(
                                record.orderId(),
                                VillagerPurchaseJournal.State.REFUNDED,
                                null,
                                null,
                                "reconciled_refund_confirmed");
                return CompletableFuture.completedFuture(
                        recorded ? ReconcileOutcome.RESOLVED : ReconcileOutcome.ERROR);
            }
            if (record.hasMaterialReturnObligation()) {
                return CompletableFuture.completedFuture(ReconcileOutcome.AWAITING_CLAIM);
            }
            return CompletableFuture.completedFuture(ReconcileOutcome.MANUAL_REVIEW);
        }
        long refundMinor =
                record.refundPriceMinorOrNull() != null
                        ? record.refundPriceMinorOrNull()
                        : record.priceMinor();
        return reconcileRefundFlow(
                record,
                refundMinor,
                refundReasonForKind(record.kind()),
                record.hasMaterialReturnObligation());
    }

    /**
     * Idempotent fixed-key refund resend shared by the charged/undelivered reconciliation
     * branches: the journaled sequence re-binds the same derived refund key/amount, posts
     * once, records the coin confirmation, and only then tallies resolved vs awaiting-claim
     * from the freshest row (material obligations stay owner-claimable, never auto-granted).
     */
    private CompletableFuture<ReconcileOutcome> reconcileRefundFlow(
            VillagerPurchaseJournal.OrderRecord record,
            long refundMinor,
            String refundReason,
            boolean holdMaterial) {
        UUID playerUuid;
        try {
            playerUuid = UUID.fromString(record.playerUuid());
        } catch (RuntimeException ignored) {
            return CompletableFuture.completedFuture(ReconcileOutcome.ERROR);
        }
        CompletableFuture<ReconcileOutcome> done = new CompletableFuture<>();
        try {
            refundWithConfirmationJournaled(
                    playerUuid,
                    record.orderId(),
                    refundMinor,
                    refundReason,
                    record.refundKey(),
                    holdMaterial
                            ? () -> holdMaterialReturnUnconfirmedOrThrow(record.orderId())
                            : null,
                    outcome -> {
                        try {
                            if (outcome != RefundOutcome.CONFIRMED) {
                                done.complete(ReconcileOutcome.ERROR);
                                return;
                            }
                            VillagerPurchaseJournal.OrderRecord fresh =
                                    freshJournalRecord(record.orderId());
                            if (fresh == null || fresh.isTerminal()) {
                                done.complete(ReconcileOutcome.RESOLVED);
                                return;
                            }
                            if (fresh.hasMaterialReturnObligation()
                                    || fresh.hasDeliveryClaimPending()) {
                                done.complete(ReconcileOutcome.AWAITING_CLAIM);
                                return;
                            }
                            if (fresh.state() == VillagerPurchaseJournal.State.REFUND_PENDING
                                    && !fresh.blocksTerminalTransition()) {
                                boolean recorded =
                                        transitionPurchaseOrder(
                                                record.orderId(),
                                                VillagerPurchaseJournal.State.REFUNDED,
                                                null,
                                                null,
                                                "reconciled_refund_confirmed");
                                done.complete(
                                        recorded
                                                ? ReconcileOutcome.RESOLVED
                                                : ReconcileOutcome.ERROR);
                                return;
                            }
                            done.complete(ReconcileOutcome.MANUAL_REVIEW);
                        } catch (RuntimeException ex) {
                            done.complete(ReconcileOutcome.ERROR);
                        }
                    },
                    // Completion-only callback: safe to complete the reconcile future with
                    // UNKNOWN even when the main-thread hop cannot be scheduled.
                    true);
        } catch (RuntimeException ex) {
            done.complete(ReconcileOutcome.ERROR);
        }
        return done;
    }

    /** B-309 operator actions for ambiguous held orders (strict OP command only). */
    public enum OperatorResolveAction {
        COMPLETE_DELIVERED,
        REJECT_NO_LOSS,
        ENABLE_MATERIAL_CLAIM,
        MARK_MATERIAL_RETURNED
    }

    /** B-309 operator resolution verdict shown back to the operating moderator. */
    public record OperatorResolveResult(boolean ok, String message) {}

    private static String operatorReasonOrDefault(String reason, String fallback) {
        return reason == null || reason.isBlank() ? fallback : reason.trim();
    }

    /**
     * B-309 operator-only manual resolution on one held order. Each action is guard-checked
     * against the freshest journal row and only then journaled on that same order: completing
     * a delivered-pending record, loss-free rejection after a not-acquired proof, enabling
     * the owner material claim, or clearing a material obligation by explicit operator
     * confirmation. Nothing here guesses charge/refund state beyond the operator's action.
     */
    public OperatorResolveResult resolveOrderByOperator(
            String orderId,
            OperatorResolveAction action,
            String operatorName,
            String reason) {
        if (orderId == null || orderId.isBlank() || action == null) {
            return new OperatorResolveResult(false, "注文IDと操作を指定してください");
        }
        if (reconcileInFlight.get()) {
            return new OperatorResolveResult(false, "照合処理中のため解決できません");
        }
        if (!isChargeSendAllowed(journal, journalUnavailable)) {
            return new OperatorResolveResult(
                    false, "現在購入台帳が利用できないため解決できません");
        }
        VillagerPurchaseJournal.OrderRecord record = freshJournalRecord(orderId.trim());
        if (record == null) {
            return new OperatorResolveResult(false, "対象の注文が見つかりません");
        }
        UUID ownerUuid = null;
        try {
            ownerUuid = UUID.fromString(record.playerUuid());
        } catch (RuntimeException ignored) {
            ownerUuid = null;
        }
        if (ownerUuid != null
                && (isWireCallActive(ownerUuid) || claimingPlayers.contains(ownerUuid))) {
            return new OperatorResolveResult(false, "通信中/受取中のため解決できません");
        }
        String targetOrderId = record.orderId();
        long now = System.currentTimeMillis();
        try {
            switch (action) {
                case COMPLETE_DELIVERED -> {
                    if (record.state() != VillagerPurchaseJournal.State.CHARGE_CONFIRMED
                            || record.deliveredAtMsOrNull() == null
                            || record.blocksTerminalTransition()) {
                        return new OperatorResolveResult(
                                false, "配送済み記録のない注文は完了できません");
                    }
                    boolean recorded =
                            transitionPurchaseOrder(
                                    targetOrderId,
                                    VillagerPurchaseJournal.State.COMPLETED,
                                    null,
                                    null,
                                    operatorReasonOrDefault(
                                            reason, "operator_complete_delivered"));
                    if (!recorded) {
                        return new OperatorResolveResult(
                                false, "完了記録に失敗しました。注文は保留中のままです");
                    }
                    releaseInFlightQuietly(record);
                    return new OperatorResolveResult(true, "配送済みとして完了しました");
                }
                case REJECT_NO_LOSS -> {
                    if (record.state() != VillagerPurchaseJournal.State.PREPARED) {
                        return new OperatorResolveResult(
                                false, "PREPARED の注文のみ無損失終了できます");
                    }
                    // Unreconciled-charge protection: a priced PREPARED row whose material
                    // state is NONE/ACQUIRED may already have sent its charge, so only
                    // reconcile (Core lookup) may settle it first.
                    boolean chargeNotSentProven =
                            record.hasUnresolvedMaterialAcquisition()
                                    || record.isMaterialNotAcquired()
                                    || record.priceMinor() <= 0L;
                    if (!chargeNotSentProven) {
                        return new OperatorResolveResult(
                                false,
                                "課金送出済みの可能性があるため先に /fuguvillager orders reconcile "
                                        + targetOrderId
                                        + " を実行してください");
                    }
                    if (record.hasMaterialReturnObligation()
                            || record.hasDeliveryClaimPending()) {
                        return new OperatorResolveResult(
                                false, "受取待ちのある注文は無損失終了できません");
                    }
                    if (record.hasUnresolvedMaterialAcquisition()) {
                        boolean recorded;
                        try {
                            recorded =
                                    journal.resolveOperatorNotAcquired(
                                            targetOrderId,
                                            operatorReasonOrDefault(
                                                    reason, "operator_not_acquired"),
                                            now);
                        } catch (RuntimeException ex) {
                            recorded = false;
                        }
                        if (!recorded) {
                            refreshPendingQuietly(targetOrderId);
                            return new OperatorResolveResult(
                                    false, "材料取得状態を確定できません");
                        }
                        refreshPendingQuietly(targetOrderId);
                    }
                    boolean recorded =
                            transitionPurchaseOrder(
                                    targetOrderId,
                                    VillagerPurchaseJournal.State.REJECTED,
                                    null,
                                    null,
                                    operatorReasonOrDefault(
                                            reason, "operator_rejected_no_loss"));
                    if (!recorded) {
                        return new OperatorResolveResult(
                                false, "終了記録に失敗しました。注文は保留中のままです");
                    }
                    releaseInFlightQuietly(record);
                    return new OperatorResolveResult(
                            true, "材料なし（未取得）として終了しました");
                }
                case ENABLE_MATERIAL_CLAIM -> {
                    boolean recorded;
                    try {
                        recorded =
                                journal.resolveOperatorEnableMaterialClaim(
                                        targetOrderId,
                                        MATERIAL_RETURN_UNCONFIRMED_REASON,
                                        now);
                    } catch (RuntimeException ex) {
                        recorded = false;
                    }
                    if (!recorded) {
                        return new OperatorResolveResult(
                                false, "材料受取を有効化できません（注文状態を確認してください）");
                    }
                    refreshPendingQuietly(targetOrderId);
                    return new OperatorResolveResult(
                            true, "材料の受取を有効化しました（/shop claim で受け取れます）");
                }
                case MARK_MATERIAL_RETURNED -> {
                    boolean recorded;
                    try {
                        recorded =
                                journal.resolveOperatorMaterialReturned(
                                        targetOrderId,
                                        operatorReasonOrDefault(
                                                reason, "operator_material_returned"),
                                        now);
                    } catch (RuntimeException ex) {
                        recorded = false;
                    }
                    if (!recorded) {
                        refreshPendingQuietly(targetOrderId);
                        return new OperatorResolveResult(
                                false, "材料返却済みとして記録できません（注文状態を確認してください）");
                    }
                    refreshPendingQuietly(targetOrderId);
                    VillagerPurchaseJournal.OrderRecord fresh = freshJournalRecord(targetOrderId);
                    if (fresh != null
                            && fresh.state() == VillagerPurchaseJournal.State.REFUND_PENDING
                            && fresh.isCoinRefundConfirmed()
                            && !fresh.blocksTerminalTransition()) {
                        transitionPurchaseOrder(
                                targetOrderId,
                                VillagerPurchaseJournal.State.REFUNDED,
                                null,
                                null,
                                "operator_material_returned_refunded");
                    }
                    releaseInFlightQuietly(record);
                    return new OperatorResolveResult(true, "材料返却済みとして記録しました");
                }
            }
        } catch (RuntimeException ex) {
            refreshPendingQuietly(targetOrderId);
            return new OperatorResolveResult(
                    false, "台帳エラーで解決できません。注文は保留中のままです");
        }
        return new OperatorResolveResult(false, "注文IDと操作を指定してください");
    }

    private void refreshPendingQuietly(String orderId) {
        VillagerPurchaseJournal.OrderRecord fresh = freshJournalRecord(orderId);
        if (fresh != null && !fresh.isTerminal()) {
            registerPendingOrder(fresh);
        }
    }

    private void releaseInFlightQuietly(VillagerPurchaseJournal.OrderRecord record) {
        if (record == null) {
            return;
        }
        try {
            releaseInFlight(UUID.fromString(record.playerUuid()));
        } catch (RuntimeException ignored) {
            // Terminal recording above is the guarantee; the in-flight slot is cosmetic here.
        }
    }

    public VillagerPricing pricing() {
        return pricing;
    }

    public VillagerBarter barter() {
        return barter;
    }

    public void tryBuy(Player player, TraderGuiHolder holder, VillagerTradeGui.OfferMeta offer) {
        if (player == null) {
            return;
        }
        // Purchase acceptance is stopped before any dispatch: every kind (fixed, potion,
        // cooking, equipment, barter, vanilla) is refused with the fixed gate notice before
        // in-flight marking, reservation, material removal, PREPARED recording, charge
        // dispatch, delivery, or any terminal transition. Existing pending orders stay held.
        if (isAcceptanceStopped()) {
            String gateMessage;
            try {
                gateMessage = purchaseAcceptanceStoppedMessageForPlayer(player.getUniqueId());
            } catch (RuntimeException ex) {
                gateMessage = PURCHASE_ACCEPTANCE_STOPPED_MESSAGE;
            }
            try {
                player.sendMessage(gateMessage);
            } catch (RuntimeException ignored) {
                // The refusal stands regardless of whether the notice could be delivered.
            }
            if (holder != null && plugin != null) {
                try {
                    plugin.tradeGui().refresh(player, holder);
                } catch (RuntimeException ignored) {
                    // GUI refresh is cosmetic only; no purchase state changed.
                }
            }
            return;
        }
        // B-309: while acceptance is open, a held order keeps blocking new purchases, but the
        // notice separates a claimable hold (/shop claim) from an order still awaiting wire/Core
        // reconciliation. A player with a wire call in flight falls through to the in-flight
        // guard of the concrete offer paths instead.
        {
            UUID pendingPlayerUuid = null;
            try {
                pendingPlayerUuid = player.getUniqueId();
            } catch (RuntimeException ignored) {
                pendingPlayerUuid = null;
            }
            if (pendingPlayerUuid != null
                    && !isWireCallActive(pendingPlayerUuid)
                    && hasPendingPurchase(pendingPlayerUuid)) {
                try {
                    player.sendMessage(pendingPurchaseGuidanceForPlayer(pendingPlayerUuid));
                } catch (RuntimeException ignored) {
                    // The refusal stands regardless of whether the notice could be delivered.
                }
                if (holder != null && plugin != null) {
                    try {
                        plugin.tradeGui().refresh(player, holder);
                    } catch (RuntimeException ignored) {
                        // GUI refresh is cosmetic only; no purchase state changed.
                    }
                }
                return;
            }
        }
        if (VillagerTradeGui.KIND_FIXED.equals(offer.kind())) {
            tryFixedOffer(player, holder, offer);
        } else if (VillagerTradeGui.KIND_FUGU_POTION.equals(offer.kind())) {
            tryFuguPotionOffer(player, holder, offer);
        } else if (VillagerTradeGui.KIND_FUGU_COOKING.equals(offer.kind())) {
            tryFuguCookingOffer(player, holder, offer);
        } else if (VillagerTradeGui.KIND_EQUIPMENT.equals(offer.kind())) {
            tryEquipmentOffer(player, holder, offer);
        } else if (VillagerTradeGui.KIND_BARTER.equals(offer.kind())) {
            tryBarter(player, holder, offer);
        } else {
            tryVanillaEmeraldBuy(player, holder, offer);
        }
    }

    private void tryFixedOffer(
            Player player, TraderGuiHolder holder, VillagerTradeGui.OfferMeta offer) {
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            player.sendMessage("購入処理中です…");
            return;
        }
        boolean async = false;
        boolean dispatchReached = false;
        String journalOrderId = null;
        String period = TraderRestockService.dayKey(Instant.now());
        String reservedTraderId = null;
        String reservedItemKey = null;
        boolean globalReserved = false;
        boolean playerReserved = false;
        try {
            TraderDefinition def = plugin.traders().get(offer.traderId()).orElse(null);
            if (def == null
                    || offer.recipeIndex() < 0
                    || offer.recipeIndex() >= def.items().size()) {
                player.sendMessage("トレーダー商品が無効です");
                return;
            }
            TraderItem item = def.items().get(offer.recipeIndex());
            if (!item.key().equals(offer.itemKey())) {
                player.sendMessage("商品構成が更新されました");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            if (item.isBag() && !BagSoftDep.available()) {
                player.sendMessage("バックパック機能が有効ではありません");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            // B-271 §8.2: refuse bag purchases before quote/reservation/charge while the bag
            // ledger is not writable (unregistered, legacy, blocked, or unknown all fail closed).
            if (item.isBag() && !BagSoftDep.isLedgerWritable()) {
                player.sendMessage("バックパック台帳が書込不可のため購入できません");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            Optional<TraderCatalog.TraderQuote> quoted =
                    plugin.traders().quoteFixed(player, def, item);
            if (quoted.isEmpty()) {
                player.sendMessage("この商品は現在購入できません（未解放または価格未設定）");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            TraderCatalog.TraderQuote live = quoted.get();
            if (!plugin.traders()
                    .matchesFixed(
                            live, offer.priceMinor(), offer.oracleVersion(), offer.source())) {
                player.sendMessage("価格が更新されました");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            ItemStack fitProbe =
                    item.isBag() ? new ItemStack(Material.BUNDLE, 1) : item.createStack();
            if (!InventoryFit.canFit(player.getInventory(), fitProbe)) {
                player.sendMessage("インベントリに空きがありません");
                return;
            }
            Optional<ActiveEco> eco = economy();
            if (eco.isEmpty()) {
                player.sendMessage("経済が ACTIVE ではありません");
                return;
            }
            int maxStock = Math.max(1, item.stock());
            int playerLimit = plugin.traders().purchaseLimit(live.tier(), item.basic());
            if (!plugin.traders()
                    .tryReserveGlobalStock(def.id(), item.key(), period, maxStock)) {
                player.sendMessage("売り切れ — restock 待ち（在庫 0/" + maxStock + "）");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            globalReserved = true;
            reservedTraderId = def.id();
            reservedItemKey = item.key();
            if (!plugin.traders()
                    .tryRecordPurchase(player, def.id(), item.key(), period, playerLimit)) {
                plugin.traders().releaseGlobalStock(def.id(), item.key(), period);
                globalReserved = false;
                int bought = plugin.traders().purchased(player, def.id(), item.key(), period);
                player.sendMessage("本日の購入上限に達しました（" + bought + "/" + playerLimit + "）");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            playerReserved = true;

            long price = live.amountMinor();
            String idem =
                    "trader-buy-"
                            + def.id()
                            + "-"
                            + player.getUniqueId()
                            + "-"
                            + offer.recipeIndex()
                            + "-"
                            + System.currentTimeMillis()
                            + "-"
                            + UUID.randomUUID();
            player.sendMessage(
                    "購入中… "
                            + (item.isBag()
                                    ? "バックパック[" + item.normalizedBagRarity() + "]"
                                    : item.material().name())
                            + " @"
                            + pricing.formatMajor(price));
            CurrencyService.PostingRequest chargeRequest =
                    new CurrencyService.PostingRequest(
                            new IdempotencyKey(idem),
                            new PlayerId(player.getUniqueId().toString()),
                            UNUSED_SINK,
                            Money.ofMinor(currencyId, price),
                            eco.get().ctx(),
                            "trader_buy");
            // Request fully built: failures above are provably pre-send. The PREPARED journal
            // record (order id + charge key + derived refund key) must commit before sending;
            // if it cannot, nothing was sent and the reservations release safely below.
            journalOrderId =
                    preparePurchaseOrder(
                            player.getUniqueId(),
                            "fixed",
                            def.id() + ":" + item.key(),
                            price,
                            idem);
            if (journalOrderId == null) {
                plugin.traders().releasePurchase(player, def.id(), item.key(), period);
                plugin.traders().releaseGlobalStock(def.id(), item.key(), period);
                playerReserved = false;
                globalReserved = false;
                player.sendMessage("購入処理に失敗しました");
                return;
            }
            final String fixedOrderId = journalOrderId;
            // From here the postSinkChargeAsync call is reached, so any dispatch failure is
            // UNKNOWN-held on the durable PREPARED order: no reservation release, refund, or
            // grant (see chargeDispatchDecision).
            dispatchReached = true;
            async = true;
            // Shared dispatch skeleton: a sync throw / null future / unschedulable or
            // unregistrable callback is UNKNOWN-held (afterFixedBuy never runs, nothing
            // is released); see dispatchChargeAsync.
            dispatchChargeTracked(
                    player.getUniqueId(),
                    () -> eco.get().currency().postSinkChargeAsync(chargeRequest),
                    mainThreadScheduler(),
                    (result, error) ->
                            afterFixedBuy(
                                    player,
                                    holder,
                                    def,
                                    item,
                                    period,
                                    price,
                                    idem,
                                    fixedOrderId,
                                    result,
                                    error),
                    dispatchEx ->
                            holdChargeDispatchUnknown(
                                    player,
                                    dispatchEx,
                                    "fixed trader purchase dispatch",
                                    fixedOrderId));
        } catch (RuntimeException ex) {
            if (chargeDispatchDecision(dispatchReached || isJournalCommitUnknown(ex), true)
                    == ChargeDispatchDecision.HOLD_UNKNOWN) {
                // Dispatch was reached: hold reservations and in-flight (async stays true).
                holdChargeDispatchUnknown(
                        player, ex, "fixed trader purchase dispatch", journalOrderId);
            } else {
                // Provably pre-send: safe to release reservations and the in-flight guard.
                async = false;
                if (playerReserved) {
                    plugin.traders().releasePurchase(player, reservedTraderId, reservedItemKey, period);
                }
                if (globalReserved) {
                    plugin.traders().releaseGlobalStock(reservedTraderId, reservedItemKey, period);
                }
                plugin.getLogger().log(Level.WARNING, "fixed trader purchase failed", ex);
                player.sendMessage("購入処理に失敗しました");
            }
        } finally {
            if (!async) {
                releaseInFlight(player.getUniqueId());
            }
        }
    }

    private void afterFixedBuy(
            Player player,
            TraderGuiHolder holder,
            TraderDefinition def,
            TraderItem item,
            String period,
            long priceMinor,
            String chargeIdempotencyKey,
            String journalOrderId,
            CurrencyService.PostingResult result,
            Throwable error) {
        boolean refundPending = false;
        boolean chargeUnknownHeld = false;
        try {
            ChargeOutcome charge = chargeOutcome(result, error);
            if (charge == ChargeOutcome.UNKNOWN) {
                // Held on the durable PREPARED order: no reservation release, no refund, no
                // re-charge; the pending order keeps inFlight set in the finally below.
                logChargeOutcomeUnknown(journalOrderId, error);
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
                }
                return;
            }
            if (charge == ChargeOutcome.REJECTED_UNCHARGED) {
                // Reservations release only after the REJECTED terminal record commits; a
                // failed record keeps the order (and the player) pending instead.
                if (!markPurchaseRejected(journalOrderId, result.errorCode())) {
                    chargeUnknownHeld = true;
                    if (player.isOnline()) {
                        player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
                    }
                    return;
                }
                plugin.traders().releasePurchase(player, def.id(), item.key(), period);
                plugin.traders().releaseGlobalStock(def.id(), item.key(), period);
                if (player.isOnline()) {
                    FuguErrorCode code = result.errorCode();
                    player.sendMessage(
                            code == FuguErrorCode.VALIDATION_FAILED
                                    ? "残高が足りません"
                                    : "購入できません: " + code.name());
                    plugin.tradeGui().refresh(player, holder);
                }
                return;
            }
            // CHARGED is durable before any delivery/refund decision below.
            if (!markPurchaseChargeConfirmed(journalOrderId)) {
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
                }
                return;
            }
            // B-309: an offline player is no longer refunded here; the generated goods are
            // journaled by attemptImmediateDeliveryOrHold for /shop claim instead.
            ItemStack give =
                    item.isBag()
                            ? BagSoftDep.createEmptyBag(item.normalizedBagRarity())
                            : item.createStack();
            if (give == null) {
                // B-271 §8.2: a null generation result alone never proves a refund. Show
                // "refunded" only after the refund posting confirms; otherwise show pending.
                // Reservations release only after REFUND_PENDING commits (see above).
                refundPending = true;
                refundWithConfirmationJournaled(
                        player.getUniqueId(),
                        journalOrderId,
                        priceMinor,
                        "trader_buy_refund",
                        refundIdempotencyKey(chargeIdempotencyKey, 0),
                        () -> {
                            plugin.traders().releasePurchase(player, def.id(), item.key(), period);
                            plugin.traders().releaseGlobalStock(def.id(), item.key(), period);
                        },
                        outcome -> {
                            try {
                                if (player.isOnline()) {
                                    player.sendMessage(generationFailureMessage(outcome));
                                    plugin.tradeGui().refresh(player, holder);
                                }
                            } finally {
                                releaseInFlight(player.getUniqueId());
                            }
                        });
                return;
            }
            if (!item.isBag() && item.enchantment() != null) {
                give = TraderEnchantments.stampTraderBought(give);
            }
            ImmediateDeliveryOutcome deliveryOutcome =
                    attemptImmediateDeliveryOrHold(player, journalOrderId, List.of(give));
            if (deliveryOutcome == ImmediateDeliveryOutcome.HELD_FOR_CLAIM) {
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(DELIVERY_HELD_FOR_CLAIM_MESSAGE);
                }
                return;
            }
            if (deliveryOutcome != ImmediateDeliveryOutcome.DELIVERED_SAVED) {
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(
                            deliveryOutcome == ImmediateDeliveryOutcome.DELIVERED_PENDING
                                    ? DELIVERED_PENDING_MESSAGE
                                    : CHARGE_UNKNOWN_MESSAGE);
                }
                return;
            }
            final ItemStack fixedGive = give;
            // Delivered-pending commits first, then COMPLETED; only on both durable records do
            // the trade log / reputation / daily progress / success notice run (see
            // runDeliveredCompletionSequence). A failed record keeps the order pending and the
            // guard set, with only the delivered-pending notice shown — no re-delivery/refund.
            boolean completedRecorded =
                    runDeliveredCompletionSequence(
                            () -> markPurchaseDeliveredPending(journalOrderId),
                            () -> markPurchaseCompleted(journalOrderId),
                            () -> {
                                if (shouldRecordBuyTradeLog(item)) {
                                    VillagerTradeLogDecision.afterCapture(
                                                    true,
                                                    VillagerPricing.targetId(fixedGive),
                                                    fixedGive.getAmount(),
                                                    priceMinor)
                                            .ifPresent(row -> ItemTradeLogHook.record(plugin, row));
                                }
                                plugin.traders().addReputation(player, def.id(), 1);
                                recordDailyProgress(player, priceMinor);
                                if (item.isBag()) {
                                    player.sendMessage(
                                            Component.text("購入完了 ")
                                                    .append(
                                                            BagSoftDep.displayName(
                                                                    item.normalizedBagRarity()))
                                                    .append(
                                                            Component.text(
                                                                    " ×1  -"
                                                                            + pricing.formatMajor(
                                                                                    priceMinor))));
                                } else {
                                    player.sendMessage(
                                            "購入完了 "
                                                    + fixedGive.getType().name()
                                                    + " ×"
                                                    + fixedGive.getAmount()
                                                    + "  -"
                                                    + pricing.formatMajor(priceMinor)
                                                    + " ふぐコイン");
                                }
                                player.playSound(
                                        player.getLocation(),
                                        Sound.ENTITY_EXPERIENCE_ORB_PICKUP,
                                        0.6f,
                                        1.2f);
                                try {
                                    AdventureGuideSignals.markStep(
                                            player, AdventureGuideSteps.CH5_SHOP);
                                } catch (Throwable ignored) {
                                    // guide is optional; never affect the primary action
                                }
                                plugin.tradeGui().refresh(player, holder);
                            });
            if (!completedRecorded) {
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(DELIVERED_PENDING_MESSAGE);
                }
                return;
            }
        } finally {
            if (!refundPending && !chargeUnknownHeld) {
                // releaseInFlight itself decides: a still-pending journal order keeps the guard.
                releaseInFlight(player.getUniqueId());
            }
        }
    }

    private void tryFuguPotionOffer(
            Player player, TraderGuiHolder holder, VillagerTradeGui.OfferMeta offer) {
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            player.sendMessage("購入処理中です…");
            return;
        }
        boolean async = false;
        boolean dispatchReached = false;
        String journalOrderId = null;
        String period = TraderRestockService.dayKey(Instant.now());
        String traderId = offer.traderId();
        String kindId = offer.potionKind();
        String itemKey = TraderPotionRules.itemKey(kindId);
        boolean globalReserved = false;
        boolean playerReserved = false;
        try {
            TraderDefinition def = plugin.traders().get(traderId).orElse(null);
            if (def == null || !def.includeFuguPotions() || !PotionSoftDep.available()) {
                player.sendMessage("このポーションは現在購入できません");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            int tier = plugin.traders().tier(player, def.id());
            long currentBuyMinor = plugin.traders().quoteFuguPotionMinor(player, def, kindId);
            if (!TraderPotionRules.priceMatches(offer.priceMinor(), currentBuyMinor)) {
                player.sendMessage("価格が更新されました");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            ItemStack probe = PotionSoftDep.create(kindId, 1);
            if (probe == null) {
                player.sendMessage("このポーションは購入できません");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            if (!InventoryFit.canFit(player.getInventory(), probe)) {
                player.sendMessage("インベントリに空きがありません");
                return;
            }
            if (PotionSoftDep.isAlchemyCauldronKind(kindId)) {
                // B-238: alchemy furnace is equipment — coordinator quote/commit + Core mail only.
                async =
                        buyEquipmentClassic(
                                player,
                                holder,
                                def,
                                "fugu-potions",
                                "EQ:fugu-potions:alchemy_cauldron",
                                PotionSoftDep.displayName(kindId),
                                "");
                return;
            }
            Optional<ActiveEco> eco = economy();
            if (eco.isEmpty()) {
                player.sendMessage("経済が ACTIVE ではありません");
                return;
            }
            int maxStock = TraderPotionRules.DEFAULT_STOCK;
            int playerLimit =
                    plugin.traders().purchaseLimit(tier, TraderPotionRules.DEFAULT_BASIC);
            if (!plugin.traders().tryReserveGlobalStock(def.id(), itemKey, period, maxStock)) {
                player.sendMessage("売り切れ — restock 待ち（在庫 0/" + maxStock + "）");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            globalReserved = true;
            if (!plugin.traders()
                    .tryRecordPurchase(player, def.id(), itemKey, period, playerLimit)) {
                plugin.traders().releaseGlobalStock(def.id(), itemKey, period);
                globalReserved = false;
                int bought = plugin.traders().purchased(player, def.id(), itemKey, period);
                player.sendMessage("本日の購入上限に達しました（" + bought + "/" + playerLimit + "）");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            playerReserved = true;

            String idem =
                    "trader-potion-buy-"
                            + def.id()
                            + "-"
                            + kindId
                            + "-"
                            + player.getUniqueId()
                            + "-"
                            + System.currentTimeMillis()
                            + "-"
                            + UUID.randomUUID();
            player.sendMessage(
                    "購入中… "
                            + PotionSoftDep.displayName(kindId)
                            + " @"
                            + pricing.formatMajor(currentBuyMinor));
            CurrencyService.PostingRequest chargeRequest =
                    new CurrencyService.PostingRequest(
                            new IdempotencyKey(idem),
                            new PlayerId(player.getUniqueId().toString()),
                            UNUSED_SINK,
                            Money.ofMinor(currencyId, currentBuyMinor),
                            eco.get().ctx(),
                            "trader_buy");
            // Request fully built: failures above are provably pre-send. From here the
            // postSinkChargeAsync call is reached, so any dispatch failure is UNKNOWN-held:
            // no reservation release, refund, or grant (see chargeDispatchDecision).
            // PREPARED must commit before sending; on failure nothing was sent, so the
            // reservations release safely (the charge below is never reached).
            journalOrderId =
                    preparePurchaseOrder(
                            player.getUniqueId(),
                            "potion",
                            def.id() + ":" + itemKey,
                            currentBuyMinor,
                            idem);
            if (journalOrderId == null) {
                plugin.traders().releasePurchase(player, def.id(), itemKey, period);
                plugin.traders().releaseGlobalStock(def.id(), itemKey, period);
                playerReserved = false;
                globalReserved = false;
                player.sendMessage("購入処理に失敗しました");
                return;
            }
            final String potionOrderId = journalOrderId;
            dispatchReached = true;
            async = true;
            // Shared dispatch skeleton: any post-send failure is UNKNOWN-held; see
            // dispatchChargeAsync.
            dispatchChargeTracked(
                    player.getUniqueId(),
                    () -> eco.get().currency().postSinkChargeAsync(chargeRequest),
                    mainThreadScheduler(),
                    (result, error) ->
                            afterFuguPotionBuy(
                                    player,
                                    holder,
                                    def,
                                    kindId,
                                    itemKey,
                                    period,
                                    currentBuyMinor,
                                    idem,
                                    potionOrderId,
                                    result,
                                    error),
                    dispatchEx ->
                            holdChargeDispatchUnknown(
                                    player, dispatchEx, "potion purchase dispatch", potionOrderId));
        } catch (RuntimeException ex) {
            if (chargeDispatchDecision(dispatchReached || isJournalCommitUnknown(ex), true)
                    == ChargeDispatchDecision.HOLD_UNKNOWN) {
                holdChargeDispatchUnknown(
                        player, ex, "potion purchase dispatch", journalOrderId);
            } else {
                async = false;
                if (playerReserved) {
                    plugin.traders().releasePurchase(player, traderId, itemKey, period);
                }
                if (globalReserved) {
                    plugin.traders().releaseGlobalStock(traderId, itemKey, period);
                }
                plugin.getLogger().log(Level.WARNING, "potion purchase failed", ex);
                player.sendMessage("購入処理に失敗しました");
            }
        } finally {
            if (!async) {
                releaseInFlight(player.getUniqueId());
            }
        }
    }

    private void afterFuguPotionBuy(
            Player player,
            TraderGuiHolder holder,
            TraderDefinition def,
            String kindId,
            String itemKey,
            String period,
            long priceMinor,
            String chargeIdempotencyKey,
            String journalOrderId,
            CurrencyService.PostingResult result,
            Throwable error) {
        boolean refundPending = false;
        boolean chargeUnknownHeld = false;
        try {
            ChargeOutcome charge = chargeOutcome(result, error);
            if (charge == ChargeOutcome.UNKNOWN) {
                logChargeOutcomeUnknown(journalOrderId, error);
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
                }
                return;
            }
            if (charge == ChargeOutcome.REJECTED_UNCHARGED) {
                if (!markPurchaseRejected(journalOrderId, result.errorCode())) {
                    chargeUnknownHeld = true;
                    if (player.isOnline()) {
                        player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
                    }
                    return;
                }
                plugin.traders().releasePurchase(player, def.id(), itemKey, period);
                plugin.traders().releaseGlobalStock(def.id(), itemKey, period);
                if (player.isOnline()) {
                    FuguErrorCode code = result.errorCode();
                    player.sendMessage(
                            code == FuguErrorCode.VALIDATION_FAILED
                                    ? "残高が足りません"
                                    : "購入できません: " + code.name());
                    plugin.tradeGui().refresh(player, holder);
                }
                return;
            }
            if (!markPurchaseChargeConfirmed(journalOrderId)) {
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
                }
                return;
            }
            // B-309: offline goods are held for /shop claim by the delivery helper below.
            ItemStack give = PotionSoftDep.create(kindId, 1);
            if (give == null) {
                refundPending = true;
                refundWithConfirmationJournaled(
                        player.getUniqueId(),
                        journalOrderId,
                        priceMinor,
                        "trader_buy_refund",
                        refundIdempotencyKey(chargeIdempotencyKey, 0),
                        () -> {
                            plugin.traders().releasePurchase(player, def.id(), itemKey, period);
                            plugin.traders().releaseGlobalStock(def.id(), itemKey, period);
                        },
                        outcome -> {
                            try {
                                if (player.isOnline()) {
                                    player.sendMessage(potionGenerationFailureMessage(outcome));
                                    plugin.tradeGui().refresh(player, holder);
                                }
                            } finally {
                                releaseInFlight(player.getUniqueId());
                            }
                        });
                return;
            }
            ImmediateDeliveryOutcome deliveryOutcome =
                    attemptImmediateDeliveryOrHold(player, journalOrderId, List.of(give));
            if (deliveryOutcome == ImmediateDeliveryOutcome.HELD_FOR_CLAIM) {
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(DELIVERY_HELD_FOR_CLAIM_MESSAGE);
                }
                return;
            }
            if (deliveryOutcome != ImmediateDeliveryOutcome.DELIVERED_SAVED) {
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(
                            deliveryOutcome == ImmediateDeliveryOutcome.DELIVERED_PENDING
                                    ? DELIVERED_PENDING_MESSAGE
                                    : CHARGE_UNKNOWN_MESSAGE);
                }
                return;
            }
            // Delivered-pending -> COMPLETED -> success side effects only (see
            // runDeliveredCompletionSequence); any failed record holds only the pending notice.
            boolean completedRecorded =
                    runDeliveredCompletionSequence(
                            () -> markPurchaseDeliveredPending(journalOrderId),
                            () -> markPurchaseCompleted(journalOrderId),
                            () -> {
                                plugin.traders().addReputation(player, def.id(), 1);
                                recordDailyProgress(player, priceMinor);
                                player.sendMessage(
                                        "購入完了 "
                                                + PotionSoftDep.displayName(kindId)
                                                + " ×1  -"
                                                + pricing.formatMajor(priceMinor)
                                                + " ふぐコイン");
                                player.playSound(
                                        player.getLocation(),
                                        Sound.ENTITY_EXPERIENCE_ORB_PICKUP,
                                        0.6f,
                                        1.2f);
                                try {
                                    AdventureGuideSignals.markStep(
                                            player, AdventureGuideSteps.CH5_SHOP);
                                } catch (Throwable ignored) {
                                    // guide is optional; never affect the primary action
                                }
                                plugin.tradeGui().refresh(player, holder);
                            });
            if (!completedRecorded) {
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(DELIVERED_PENDING_MESSAGE);
                }
                return;
            }
        } finally {
            if (!refundPending && !chargeUnknownHeld) {
                // releaseInFlight itself decides: a still-pending journal order keeps the guard.
                releaseInFlight(player.getUniqueId());
            }
        }
    }

    private void tryFuguCookingOffer(
            Player player, TraderGuiHolder holder, VillagerTradeGui.OfferMeta offer) {
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            player.sendMessage("購入処理中です…");
            return;
        }
        boolean async = false;
        boolean dispatchReached = false;
        String journalOrderId = null;
        String period = TraderRestockService.dayKey(Instant.now());
        String traderId = offer.traderId();
        String utensilId = offer.cookingUtensil();
        String itemKey = TraderCookingRules.itemKey(utensilId);
        boolean globalReserved = false;
        boolean playerReserved = false;
        try {
            TraderDefinition def = plugin.traders().get(traderId).orElse(null);
            if (def == null || !def.includeFuguCooking() || !CookingSoftDep.available()) {
                player.sendMessage("この調理器具は現在購入できません");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            int tier = plugin.traders().tier(player, def.id());
            // Fixed list price only: no tier discount, no AI haggle discount (0% by design).
            long currentBuyMinor = plugin.traders().quoteFuguCookingMinor(player, def, utensilId);
            if (!TraderCookingRules.priceMatches(offer.priceMinor(), currentBuyMinor)) {
                player.sendMessage("価格が更新されました");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            ItemStack probe = CookingSoftDep.createUtensil(utensilId);
            if (probe == null) {
                player.sendMessage("この調理器具は購入できません");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            if (!InventoryFit.canFit(player.getInventory(), probe)) {
                player.sendMessage("インベントリに空きがありません");
                return;
            }
            if (CookingSoftDep.isEquipmentUtensil(utensilId)) {
                // B-238: utensils are equipment — coordinator quote/commit + Core mail only
                // (no direct charge, no direct delivery, fail-closed without a provider).
                async =
                        buyEquipmentClassic(
                                player,
                                holder,
                                def,
                                "fugu-cooking",
                                CookingSoftDep.equipmentStableKey(utensilId),
                                CookingSoftDep.displayName(utensilId),
                                "");
                return;
            }
            Optional<ActiveEco> eco = economy();
            if (eco.isEmpty()) {
                player.sendMessage("経済が ACTIVE ではありません");
                return;
            }
            int maxStock = TraderCookingRules.DEFAULT_STOCK;
            int playerLimit =
                    plugin.traders().purchaseLimit(tier, TraderCookingRules.DEFAULT_BASIC);
            if (!plugin.traders().tryReserveGlobalStock(def.id(), itemKey, period, maxStock)) {
                player.sendMessage("売り切れ — restock 待ち（在庫 0/" + maxStock + "）");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            globalReserved = true;
            if (!plugin.traders()
                    .tryRecordPurchase(player, def.id(), itemKey, period, playerLimit)) {
                plugin.traders().releaseGlobalStock(def.id(), itemKey, period);
                globalReserved = false;
                int bought = plugin.traders().purchased(player, def.id(), itemKey, period);
                player.sendMessage("本日の購入上限に達しました（" + bought + "/" + playerLimit + "）");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            playerReserved = true;

            String idem =
                    "trader-cooking-buy-"
                            + def.id()
                            + "-"
                            + utensilId
                            + "-"
                            + player.getUniqueId()
                            + "-"
                            + System.currentTimeMillis()
                            + "-"
                            + UUID.randomUUID();
            player.sendMessage(
                    "購入中… "
                            + CookingSoftDep.displayName(utensilId)
                            + " @"
                            + pricing.formatMajor(currentBuyMinor));
            CurrencyService.PostingRequest chargeRequest =
                    new CurrencyService.PostingRequest(
                            new IdempotencyKey(idem),
                            new PlayerId(player.getUniqueId().toString()),
                            UNUSED_SINK,
                            Money.ofMinor(currencyId, currentBuyMinor),
                            eco.get().ctx(),
                            "trader_buy");
            // Request fully built: failures above are provably pre-send. From here the
            // postSinkChargeAsync call is reached, so any dispatch failure is UNKNOWN-held:
            // no reservation release, refund, or grant (see chargeDispatchDecision).
            journalOrderId =
                    preparePurchaseOrder(
                            player.getUniqueId(),
                            "cooking",
                            def.id() + ":" + itemKey,
                            currentBuyMinor,
                            idem);
            if (journalOrderId == null) {
                plugin.traders().releasePurchase(player, def.id(), itemKey, period);
                plugin.traders().releaseGlobalStock(def.id(), itemKey, period);
                playerReserved = false;
                globalReserved = false;
                player.sendMessage("購入処理に失敗しました");
                return;
            }
            final String cookingOrderId = journalOrderId;
            dispatchReached = true;
            async = true;
            // Shared dispatch skeleton: any post-send failure is UNKNOWN-held; see
            // dispatchChargeAsync.
            dispatchChargeTracked(
                    player.getUniqueId(),
                    () -> eco.get().currency().postSinkChargeAsync(chargeRequest),
                    mainThreadScheduler(),
                    (result, error) ->
                            afterFuguCookingBuy(
                                    player,
                                    holder,
                                    def,
                                    utensilId,
                                    itemKey,
                                    period,
                                    currentBuyMinor,
                                    idem,
                                    cookingOrderId,
                                    result,
                                    error),
                    dispatchEx ->
                            holdChargeDispatchUnknown(
                                    player,
                                    dispatchEx,
                                    "cooking utensil purchase dispatch",
                                    cookingOrderId));
        } catch (RuntimeException ex) {
            if (chargeDispatchDecision(dispatchReached || isJournalCommitUnknown(ex), true)
                    == ChargeDispatchDecision.HOLD_UNKNOWN) {
                holdChargeDispatchUnknown(
                        player, ex, "cooking utensil purchase dispatch", journalOrderId);
            } else {
                async = false;
                if (playerReserved) {
                    plugin.traders().releasePurchase(player, traderId, itemKey, period);
                }
                if (globalReserved) {
                    plugin.traders().releaseGlobalStock(traderId, itemKey, period);
                }
                plugin.getLogger().log(Level.WARNING, "cooking utensil purchase failed", ex);
                player.sendMessage("購入処理に失敗しました");
            }
        } finally {
            if (!async) {
                releaseInFlight(player.getUniqueId());
            }
        }
    }

    private void afterFuguCookingBuy(
            Player player,
            TraderGuiHolder holder,
            TraderDefinition def,
            String utensilId,
            String itemKey,
            String period,
            long priceMinor,
            String chargeIdempotencyKey,
            String journalOrderId,
            CurrencyService.PostingResult result,
            Throwable error) {
        boolean refundPending = false;
        boolean chargeUnknownHeld = false;
        try {
            ChargeOutcome charge = chargeOutcome(result, error);
            if (charge == ChargeOutcome.UNKNOWN) {
                logChargeOutcomeUnknown(journalOrderId, error);
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
                }
                return;
            }
            if (charge == ChargeOutcome.REJECTED_UNCHARGED) {
                if (!markPurchaseRejected(journalOrderId, result.errorCode())) {
                    chargeUnknownHeld = true;
                    if (player.isOnline()) {
                        player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
                    }
                    return;
                }
                plugin.traders().releasePurchase(player, def.id(), itemKey, period);
                plugin.traders().releaseGlobalStock(def.id(), itemKey, period);
                if (player.isOnline()) {
                    FuguErrorCode code = result.errorCode();
                    player.sendMessage(
                            code == FuguErrorCode.VALIDATION_FAILED
                                    ? "残高が足りません"
                                    : "購入できません: " + code.name());
                    plugin.tradeGui().refresh(player, holder);
                }
                return;
            }
            if (!markPurchaseChargeConfirmed(journalOrderId)) {
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
                }
                return;
            }
            // B-309: offline goods are held for /shop claim by the delivery helper below.
            ItemStack give = CookingSoftDep.createUtensil(utensilId);
            if (give == null) {
                refundPending = true;
                refundWithConfirmationJournaled(
                        player.getUniqueId(),
                        journalOrderId,
                        priceMinor,
                        "trader_buy_refund",
                        refundIdempotencyKey(chargeIdempotencyKey, 0),
                        () -> {
                            plugin.traders().releasePurchase(player, def.id(), itemKey, period);
                            plugin.traders().releaseGlobalStock(def.id(), itemKey, period);
                        },
                        outcome -> {
                            try {
                                if (player.isOnline()) {
                                    player.sendMessage(cookingGenerationFailureMessage(outcome));
                                    plugin.tradeGui().refresh(player, holder);
                                }
                            } finally {
                                releaseInFlight(player.getUniqueId());
                            }
                        });
                return;
            }
            // No Oracle trade log for fixed-price SINK utensils (mirrors extreme potions).
            ImmediateDeliveryOutcome deliveryOutcome =
                    attemptImmediateDeliveryOrHold(player, journalOrderId, List.of(give));
            if (deliveryOutcome == ImmediateDeliveryOutcome.HELD_FOR_CLAIM) {
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(DELIVERY_HELD_FOR_CLAIM_MESSAGE);
                }
                return;
            }
            if (deliveryOutcome != ImmediateDeliveryOutcome.DELIVERED_SAVED) {
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(
                            deliveryOutcome == ImmediateDeliveryOutcome.DELIVERED_PENDING
                                    ? DELIVERED_PENDING_MESSAGE
                                    : CHARGE_UNKNOWN_MESSAGE);
                }
                return;
            }
            // Delivered-pending -> COMPLETED -> success side effects only (see
            // runDeliveredCompletionSequence); any failed record holds only the pending notice.
            boolean completedRecorded =
                    runDeliveredCompletionSequence(
                            () -> markPurchaseDeliveredPending(journalOrderId),
                            () -> markPurchaseCompleted(journalOrderId),
                            () -> {
                                plugin.traders().addReputation(player, def.id(), 1);
                                recordDailyProgress(player, priceMinor);
                                player.sendMessage(
                                        "購入完了 "
                                                + CookingSoftDep.displayName(utensilId)
                                                + " ×1  -"
                                                + pricing.formatMajor(priceMinor)
                                                + " ふぐコイン");
                                player.playSound(
                                        player.getLocation(),
                                        Sound.ENTITY_EXPERIENCE_ORB_PICKUP,
                                        0.6f,
                                        1.2f);
                                try {
                                    AdventureGuideSignals.markStep(
                                            player, AdventureGuideSteps.CH5_SHOP);
                                } catch (Throwable ignored) {
                                    // guide is optional; never affect the primary action
                                }
                                plugin.tradeGui().refresh(player, holder);
                            });
            if (!completedRecorded) {
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(DELIVERED_PENDING_MESSAGE);
                }
                return;
            }
        } finally {
            if (!refundPending && !chargeUnknownHeld) {
                // releaseInFlight itself decides: a still-pending journal order keeps the guard.
                releaseInFlight(player.getUniqueId());
            }
        }
    }

    private void tryVanillaEmeraldBuy(
            Player player, TraderGuiHolder holder, VillagerTradeGui.OfferMeta offer) {
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            player.sendMessage("購入処理中です…");
            return;
        }
        boolean async = false;
        boolean dispatchReached = false;
        String journalOrderId = null;
        try {
            Entity entity =
                    offer.villagerId() == null ? null : Bukkit.getEntity(offer.villagerId());
            if (!(entity instanceof AbstractVillager villager) || !villager.isValid()) {
                player.sendMessage("村人が見つかりません");
                player.closeInventory();
                return;
            }
            if (plugin.traders().definition(villager).isPresent()) {
                player.sendMessage("固定トレーダーの取引形式が更新されました");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            if (offer.recipeIndex() < 0 || offer.recipeIndex() >= villager.getRecipeCount()) {
                player.sendMessage("取引枠が無効です");
                return;
            }
            MerchantRecipe recipe = villager.getRecipes().get(offer.recipeIndex());
            if (!VillagerPricing.isEmeraldBuy(recipe)) {
                player.sendMessage("この枠はコイン購入対象外です");
                return;
            }
            VillagerPricing.Quote live = pricing.priceOf(villager, player, recipe);
            if (live.soldOut()) {
                player.sendMessage(
                        "売り切れ — バニラ restock 待ち（uses "
                                + live.uses()
                                + "/"
                                + live.maxUses()
                                + "）");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            if (!pricing.matches(
                    villager,
                    player,
                    recipe,
                    offer.priceMinor(),
                    offer.oracleVersion(),
                    offer.source())) {
                player.sendMessage("価格が更新されました");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            ItemStack result = recipe.getResult().clone();
            if (!InventoryFit.canFit(player.getInventory(), result)) {
                player.sendMessage("インベントリに空きがありません");
                return;
            }
            Optional<ActiveEco> eco = economy();
            if (eco.isEmpty()) {
                player.sendMessage("経済が ACTIVE ではありません");
                return;
            }
            String idem =
                    "villager-"
                            + offer.villagerId()
                            + "-"
                            + offer.recipeIndex()
                            + "-"
                            + player.getUniqueId()
                            + "-"
                            + System.currentTimeMillis()
                            + "-"
                            + UUID.randomUUID();
            player.sendMessage(
                    "購入中… "
                            + result.getType().name()
                            + " @"
                            + pricing.formatMajor(offer.priceMinor())
                            + " ("
                            + offer.source()
                            + ")");
            CurrencyService.PostingRequest chargeRequest =
                    new CurrencyService.PostingRequest(
                            new IdempotencyKey(idem),
                            new PlayerId(player.getUniqueId().toString()),
                            UNUSED_SINK,
                            Money.ofMinor(currencyId, offer.priceMinor()),
                            eco.get().ctx(),
                            "villager_oracle_buy");
            // Request fully built: failures above are provably pre-send. From here the
            // postSinkChargeAsync call is reached, so any dispatch failure is UNKNOWN-held:
            // no refund or grant, and the in-flight guard stays set (see chargeDispatchDecision).
            journalOrderId =
                    preparePurchaseOrder(
                            player.getUniqueId(),
                            "vanilla",
                            "villager:" + offer.villagerId() + ":" + offer.recipeIndex(),
                            offer.priceMinor(),
                            idem);
            if (journalOrderId == null) {
                // Nothing was sent and nothing is held: safe pre-send release.
                player.sendMessage("購入処理に失敗しました");
                return;
            }
            final String vanillaOrderId = journalOrderId;
            dispatchReached = true;
            async = true;
            // Shared dispatch skeleton: any post-send failure is UNKNOWN-held; see
            // dispatchChargeAsync.
            dispatchChargeTracked(
                    player.getUniqueId(),
                    () -> eco.get().currency().postSinkChargeAsync(chargeRequest),
                    mainThreadScheduler(),
                    (posting, error) ->
                            afterVanillaEmeraldBuy(
                                    player,
                                    holder,
                                    offer,
                                    result,
                                    idem,
                                    vanillaOrderId,
                                    posting,
                                    error),
                    dispatchEx ->
                            holdChargeDispatchUnknown(
                                    player,
                                    dispatchEx,
                                    "vanilla villager purchase dispatch",
                                    vanillaOrderId));
        } catch (RuntimeException ex) {
            if (chargeDispatchDecision(dispatchReached || isJournalCommitUnknown(ex), true)
                    == ChargeDispatchDecision.HOLD_UNKNOWN) {
                holdChargeDispatchUnknown(
                        player, ex, "vanilla villager purchase dispatch", journalOrderId);
            } else {
                async = false;
                plugin.getLogger().log(Level.WARNING, "vanilla villager buy failed", ex);
                player.sendMessage("購入処理に失敗しました");
            }
        } finally {
            if (!async) {
                releaseInFlight(player.getUniqueId());
            }
        }
    }

    private void afterVanillaEmeraldBuy(
            Player player,
            TraderGuiHolder holder,
            VillagerTradeGui.OfferMeta offer,
            ItemStack result,
            String chargeIdempotencyKey,
            String journalOrderId,
            CurrencyService.PostingResult posting,
            Throwable error) {
        boolean refundPending = false;
        boolean chargeUnknownHeld = false;
        try {
            ChargeOutcome charge = chargeOutcome(posting, error);
            if (charge == ChargeOutcome.UNKNOWN) {
                logChargeOutcomeUnknown(journalOrderId, error);
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
                }
                return;
            }
            if (charge == ChargeOutcome.REJECTED_UNCHARGED) {
                if (!markPurchaseRejected(journalOrderId, posting.errorCode())) {
                    chargeUnknownHeld = true;
                    if (player.isOnline()) {
                        player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
                    }
                    return;
                }
                if (player.isOnline()) {
                    FuguErrorCode code = posting.errorCode();
                    player.sendMessage(
                            code == FuguErrorCode.VALIDATION_FAILED
                                    ? "残高が足りません"
                                    : "失敗: " + code.name());
                }
                return;
            }
            if (!markPurchaseChargeConfirmed(journalOrderId)) {
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
                }
                return;
            }
            // B-309: offline goods are held for /shop claim by the delivery helper below;
            // a gone/changed villager still refunds exactly as before.
            Entity entity =
                    offer.villagerId() == null ? null : Bukkit.getEntity(offer.villagerId());
            if (!(entity instanceof AbstractVillager villager) || !villager.isValid()) {
                refundPending = true;
                refundWithConfirmationJournaled(
                        player.getUniqueId(),
                        journalOrderId,
                        offer.priceMinor(),
                        "villager_oracle_buy_refund",
                        refundIdempotencyKey(chargeIdempotencyKey, 0),
                        outcome -> {
                            try {
                                if (player.isOnline()) {
                                    player.sendMessage(vanillaVillagerGoneMessage(outcome));
                                }
                            } finally {
                                releaseInFlight(player.getUniqueId());
                            }
                        });
                return;
            }
            if (offer.recipeIndex() < 0 || offer.recipeIndex() >= villager.getRecipeCount()) {
                refundPending = true;
                refundWithConfirmationJournaled(
                        player.getUniqueId(),
                        journalOrderId,
                        offer.priceMinor(),
                        "villager_oracle_buy_refund",
                        refundIdempotencyKey(chargeIdempotencyKey, 0),
                        outcome -> {
                            try {
                                if (player.isOnline()) {
                                    player.sendMessage(vanillaRecipeChangedMessage(outcome));
                                }
                            } finally {
                                releaseInFlight(player.getUniqueId());
                            }
                        });
                return;
            }
            ItemStack delivered = TraderEnchantments.stampTraderBought(result);
            ImmediateDeliveryOutcome deliveryOutcome =
                    attemptImmediateDeliveryOrHold(player, journalOrderId, List.of(delivered));
            if (deliveryOutcome == ImmediateDeliveryOutcome.HELD_FOR_CLAIM) {
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(DELIVERY_HELD_FOR_CLAIM_MESSAGE);
                }
                return;
            }
            if (deliveryOutcome != ImmediateDeliveryOutcome.DELIVERED_SAVED) {
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(
                            deliveryOutcome == ImmediateDeliveryOutcome.DELIVERED_PENDING
                                    ? DELIVERED_PENDING_MESSAGE
                                    : CHARGE_UNKNOWN_MESSAGE);
                }
                return;
            }
            // Delivered-pending -> COMPLETED -> trade log / uses adjustment / success notice
            // only (see runDeliveredCompletionSequence). The trade log moved here from before
            // delivery so a failed COMPLETED record records nothing; any failed record holds
            // only the delivered-pending notice.
            boolean completedRecorded =
                    runDeliveredCompletionSequence(
                            () -> markPurchaseDeliveredPending(journalOrderId),
                            () -> markPurchaseCompleted(journalOrderId),
                            () -> {
                                if (shouldRecordBuyTradeLog(pricing, result)) {
                                    VillagerTradeLogDecision.afterCapture(
                                                    true,
                                                    VillagerPricing.targetId(result),
                                                    result.getAmount(),
                                                    offer.priceMinor())
                                            .ifPresent(row -> ItemTradeLogHook.record(plugin, row));
                                }
                                MerchantRecipe r = villager.getRecipes().get(offer.recipeIndex());
                                VillagerVanillaAdjust.afterSuccessfulTrade(
                                        villager, player, offer.recipeIndex(), r);
                                player.sendMessage(
                                        "購入完了 "
                                                + result.getType().name()
                                                + " ×"
                                                + result.getAmount()
                                                + " uses "
                                                + r.getUses()
                                                + "/"
                                                + r.getMaxUses());
                                try {
                                    AdventureGuideSignals.markStep(
                                            player, AdventureGuideSteps.CH5_SHOP);
                                } catch (Throwable ignored) {
                                    // guide is optional; never affect the primary action
                                }
                                plugin.tradeGui().refresh(player, holder);
                            });
            if (!completedRecorded) {
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(DELIVERED_PENDING_MESSAGE);
                }
                return;
            }
        } finally {
            if (!refundPending && !chargeUnknownHeld) {
                // releaseInFlight itself decides: a still-pending journal order keeps the guard.
                releaseInFlight(player.getUniqueId());
            }
        }
    }

    private void tryBarter(
            Player player, TraderGuiHolder holder, VillagerTradeGui.OfferMeta offer) {
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            player.sendMessage("交換処理中です…");
            return;
        }
        boolean async = false;
        boolean dispatchReached = false;
        String journalOrderId = null;
        List<ItemStack> consumed = List.of();
        Location dropAt = player.getLocation().clone();
        try {
            Entity entity =
                    offer.villagerId() == null ? null : Bukkit.getEntity(offer.villagerId());
            if (!(entity instanceof AbstractVillager villager) || !villager.isValid()) {
                player.sendMessage("村人が見つかりません");
                player.closeInventory();
                return;
            }
            if (offer.recipeIndex() < 0 || offer.recipeIndex() >= villager.getRecipeCount()) {
                player.sendMessage("取引枠が無効です");
                return;
            }
            MerchantRecipe recipe = villager.getRecipes().get(offer.recipeIndex());
            if (!VillagerBarter.isBarter(recipe)) {
                player.sendMessage("この枠はぶつぶつ対象外です");
                return;
            }
            VillagerBarter.Quote live = barter.priceOf(villager, player, recipe);
            if (live.soldOut()) {
                player.sendMessage("売り切れ — バニラ restock 待ち");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            if (!barter.matches(live, offer.priceMinor(), offer.oracleVersion(), offer.source())) {
                player.sendMessage("条件が更新されました");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            List<ItemStack> give = live.give();
            if (!VillagerBarter.hasItems(player.getInventory(), give)) {
                player.sendMessage("材料不足: " + VillagerBarter.formatGive(give));
                return;
            }
            ItemStack result = recipe.getResult().clone();
            if (!InventoryFit.canFit(player.getInventory(), result)) {
                player.sendMessage("インベントリに空きがありません");
                return;
            }
            long coin = live.coinMinor();
            if (coin <= 0) {
                settleItemOnly(player, holder, villager, offer.recipeIndex(), give, result);
                return;
            }
            Optional<ActiveEco> eco = economy();
            if (eco.isEmpty()) {
                player.sendMessage("経済が ACTIVE ではありません");
                return;
            }
            // 受付9c895062 P1-1: durable order BEFORE any inventory removal. The planned give
            // snapshot (ItemStack.serializeAsBytes -> Base64 JSON) with ACQUISITION_PENDING
            // commits first; only that proven record may proceed to removal, and only the proven
            // actual-consumed record afterwards may proceed to billing. Record/encoding failure,
            // a removal exception, or a COMMIT-unknown outcome holds this same order: nothing
            // is sent, nothing is auto-returned by guess, and no re-charge happens. A plain
            // PREPARED failure (null below, provably nothing recorded) aborts before removal.
            String plannedSnapshot = encodeMaterialsSnapshot(give);
            String idem =
                    "villager-barter-"
                            + offer.villagerId()
                            + "-"
                            + offer.recipeIndex()
                            + "-"
                            + player.getUniqueId()
                            + "-"
                            + System.currentTimeMillis()
                            + "-"
                            + UUID.randomUUID();
            CurrencyService.PostingRequest chargeRequest =
                    new CurrencyService.PostingRequest(
                            new IdempotencyKey(idem),
                            new PlayerId(player.getUniqueId().toString()),
                            UNUSED_SINK,
                            Money.ofMinor(currencyId, coin),
                            eco.get().ctx(),
                            "villager_barter");
            journalOrderId =
                    prepareBarterPurchaseOrder(
                            player.getUniqueId(),
                            "villager:" + offer.villagerId() + ":" + offer.recipeIndex(),
                            coin,
                            idem,
                            plannedSnapshot);
            if (journalOrderId == null) {
                // Provably nothing recorded and nothing sent; nothing was removed either.
                player.sendMessage("交換処理に失敗しました");
                return;
            }
            final String barterOrderId = journalOrderId;
            List<ItemStack> removed;
            try {
                removed = VillagerBarter.removeItems(player.getInventory(), give);
            } catch (RuntimeException removeEx) {
                // Removal may have partially consumed before throwing: acquisition unknown.
                // Hold on this order for reconciliation; never bill, never auto-return by guess.
                holdBarterAcquisitionUnknown(
                        player, journalOrderId, "inventory removal failed", removeEx);
                return;
            }
            if (removed.isEmpty()) {
                // Explicitly proven empty: removeItems returns empty only without mutating
                // (counts pre-checked, backup restored on any shortfall). Confirm NOT_ACQUIRED
                // and terminate; if either record cannot be confirmed, hold instead of ending
                // (a proven NOT_ACQUIRED row is retained as-is, never unknownized).
                if (!markPurchaseNotAcquired(journalOrderId)
                        || !markPurchaseNotAcquiredTerminal(journalOrderId)) {
                    holdBarterAcquisitionUnknown(
                            player,
                            journalOrderId,
                            "not-acquired confirmation unconfirmed",
                            null);
                    return;
                }
                player.sendMessage("材料不足: " + VillagerBarter.formatGive(give));
                return;
            }
            consumed = removed;
            boolean acquiredRecorded = false;
            RuntimeException acquiredFailure = null;
            try {
                String actualSnapshot = encodeMaterialsSnapshot(consumed);
                acquiredRecorded =
                        markPurchaseAcquiredPendingReturn(journalOrderId, actualSnapshot);
            } catch (RuntimeException encodeEx) {
                acquiredFailure = encodeEx;
            }
            if (!acquiredRecorded) {
                // Actual consumed stacks are known locally but not durably proven: hold as
                // acquisition-unknown (or already-acquired if the record actually landed),
                // send no charge, and return nothing by guess.
                holdBarterAcquisitionUnknown(
                        player, journalOrderId, "actual-consumed record unconfirmed", acquiredFailure);
                return;
            }
            player.sendMessage(
                    "交換中… 渡す "
                            + VillagerBarter.formatGive(give)
                            + " +コイン "
                            + pricing.formatMajor(coin));
            List<ItemStack> consumedCopy = consumed;
            // Request fully built and acquired record durable: from the dispatch below, any
            // failure is UNKNOWN-held (consumed materials NOT returned, nothing refunded or
            // granted; see chargeDispatchDecision).
            dispatchReached = true;
            async = true;
            // Shared dispatch skeleton: any post-send failure is UNKNOWN-held (consumed
            // materials NOT returned); see dispatchChargeAsync.
            dispatchChargeTracked(
                    player.getUniqueId(),
                    () -> eco.get().currency().postSinkChargeAsync(chargeRequest),
                    mainThreadScheduler(),
                    (posting, error) ->
                            afterBarter(
                                    player,
                                    holder,
                                    offer,
                                    result,
                                    consumedCopy,
                                    coin,
                                    dropAt,
                                    idem,
                                    barterOrderId,
                                    posting,
                                    error),
                    dispatchEx ->
                            holdChargeDispatchUnknown(
                                    player, dispatchEx, "barter dispatch", barterOrderId));
        } catch (RuntimeException ex) {
            if (chargeDispatchDecision(dispatchReached || isJournalCommitUnknown(ex), true)
                    == ChargeDispatchDecision.HOLD_UNKNOWN) {
                // Dispatch was reached: consumed materials stay held, never returned here.
                holdChargeDispatchUnknown(player, ex, "barter dispatch", journalOrderId);
            } else {
                async = false;
                // Never return materials from this catch by guess: anything already removed is
                // held by the durable order (planned snapshot + acquisition state) for
                // reconciliation on the same order. Pre-removal failures removed nothing.
                if (!consumed.isEmpty()) {
                    plugin.getLogger()
                            .log(
                                    Level.SEVERE,
                                    "barter failure after material removal; materials held for"
                                            + " reconciliation on order="
                                            + journalOrderId
                                            + " (no automatic return)",
                                    ex);
                    player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
                    return;
                }
                plugin.getLogger().log(Level.WARNING, "barter failed", ex);
                player.sendMessage("交換処理に失敗しました");
            }
        } finally {
            if (!async) {
                releaseInFlight(player.getUniqueId());
            }
        }
    }

    /**
     * Coin-0 barter settlement, durable-first like the charged barter path: the planned give
     * snapshot is journaled (price 0, unique charge/refund keys, {@code ACQUISITION_PENDING})
     * before any inventory removal, and an unrecordable order or an unresolved COMMIT outcome
     * moves no items at all. An explicitly empty removal confirms {@code NOT_ACQUIRED} and
     * terminates safely; a removal exception may have partially consumed and holds as {@code
     * ACQUISITION_UNKNOWN}. After a proven removal the actual consumed snapshot ({@code
     * ACQUIRED_PENDING_RETURN}) and the no-charge {@code CHARGE_CONFIRMED} record commit before
     * delivery; a delivery/record failure keeps the material obligation non-terminal and
     * blocking on the same order — no automatic return, refund, or re-delivery. No coin
     * posting is ever sent for coin-0 orders. Trade log / uses adjustment / success notice run
     * only after the {@code COMPLETED} terminal record (see {@link
     * #runDeliveredCompletionSequence}), exactly as on the charged paths.
     */
    private void settleItemOnly(
            Player player,
            TraderGuiHolder holder,
            AbstractVillager villager,
            int recipeIndex,
            List<ItemStack> give,
            ItemStack result) {
        String plannedSnapshot;
        try {
            plannedSnapshot = encodeMaterialsSnapshot(give);
        } catch (RuntimeException encodeEx) {
            // Nothing recorded and nothing removed: safe pre-removal abort.
            try {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "item-only barter planned snapshot encode failed; nothing removed",
                                encodeEx);
            } catch (RuntimeException ignored) {
                // The refusal below is the guarantee, not the log line.
            }
            player.sendMessage("交換処理に失敗しました");
            return;
        }
        if (plannedSnapshot == null || plannedSnapshot.isBlank()) {
            player.sendMessage("交換失敗: 材料不足");
            return;
        }
        String idem =
                "villager-barter-"
                        + villager.getUniqueId()
                        + "-"
                        + recipeIndex
                        + "-"
                        + player.getUniqueId()
                        + "-"
                        + System.currentTimeMillis()
                        + "-"
                        + UUID.randomUUID();
        String journalOrderId;
        try {
            journalOrderId =
                    prepareBarterPurchaseOrder(
                            player.getUniqueId(),
                            "villager:" + villager.getUniqueId() + ":" + recipeIndex,
                            0L,
                            idem,
                            plannedSnapshot);
        } catch (VillagerPurchaseJournal.JournalCommitUnknownException ex) {
            // COMMIT outcome unresolved: the PREPARED row may or may not be durable, but
            // inventory is untouched. preparePurchaseOrderInternal already registered the
            // local record pending (a landed row restores as ACQUISITION_PENDING on restart),
            // so re-acceptance stays blocked either way; never remove items on this guess.
            try {
                plugin.getLogger()
                        .log(
                                Level.SEVERE,
                                "item-only barter PREPARED commit outcome unknown; nothing"
                                        + " removed, order held for reconciliation",
                                ex);
            } catch (RuntimeException ignored) {
                // The hold (moved nothing) stands regardless of logging.
            }
            if (player.isOnline()) {
                player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
            }
            return;
        }
        if (journalOrderId == null) {
            // Provably nothing recorded and nothing removed.
            player.sendMessage("交換処理に失敗しました");
            return;
        }
        final String orderId = journalOrderId;
        List<ItemStack> removed;
        try {
            removed = VillagerBarter.removeItems(player.getInventory(), give);
        } catch (RuntimeException removeEx) {
            // Removal may have partially consumed before throwing: acquisition unknown.
            // Hold on this order for reconciliation; never auto-return by guess.
            holdBarterAcquisitionUnknown(
                    player, orderId, "inventory removal failed (item-only)", removeEx);
            return;
        }
        if (removed.isEmpty()) {
            // Explicitly proven empty (removeItems returns empty only without mutating). A
            // proven NOT_ACQUIRED row is retained as-is by the hold, never unknownized.
            if (!markPurchaseNotAcquired(orderId) || !markPurchaseNotAcquiredTerminal(orderId)) {
                holdBarterAcquisitionUnknown(
                        player, orderId, "not-acquired confirmation unconfirmed (item-only)", null);
                return;
            }
            player.sendMessage("交換失敗: 材料不足");
            return;
        }
        boolean acquiredRecorded = false;
        RuntimeException acquiredFailure = null;
        try {
            String actualSnapshot = encodeMaterialsSnapshot(removed);
            acquiredRecorded = markPurchaseAcquiredPendingReturn(orderId, actualSnapshot);
        } catch (RuntimeException encodeEx) {
            acquiredFailure = encodeEx;
        }
        if (!acquiredRecorded) {
            // Actual consumed stacks are known locally but not durably proven: hold as
            // acquisition-unknown (or already-acquired if the record actually landed) and
            // deliver nothing.
            holdBarterAcquisitionUnknown(
                    player,
                    orderId,
                    "actual-consumed record unconfirmed (item-only)",
                    acquiredFailure);
            return;
        }
        if (!markPurchaseNoChargeConfirmed(orderId)) {
            // The actual consumed snapshot + return obligation are durable
            // (ACQUIRED_PENDING_RETURN); delivery must not proceed on an unconfirmed
            // no-charge record, and the materials are not returned by guess.
            try {
                plugin.getLogger()
                        .log(
                                Level.SEVERE,
                                "item-only barter no-charge record unconfirmed; materials held"
                                        + " for reconciliation (no delivery, no automatic return)"
                                        + " order="
                                        + orderId);
            } catch (RuntimeException ignored) {
                // The hold stands regardless of logging.
            }
            if (player.isOnline()) {
                player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
            }
            return;
        }
        ItemStack delivered;
        InventoryAddOutcome addOutcome;
        try {
            delivered = TraderEnchantments.stampTraderBought(result);
            addOutcome = tryAddAllSaved(player, List.of(delivered), false);
        } catch (RuntimeException deliverEx) {
            // Delivery outcome unproven (may have partially landed): the material obligation
            // stays ACQUIRED_PENDING_RETURN on the non-terminal order. No return, refund, or
            // re-delivery by guess, and no success side effect.
            try {
                plugin.getLogger()
                        .log(
                                Level.SEVERE,
                                "item-only barter delivery outcome unknown; materials held for"
                                        + " reconciliation (no automatic return) order="
                                        + orderId,
                                deliverEx);
            } catch (RuntimeException ignored) {
                // The hold stands regardless of logging.
            }
            if (player.isOnline()) {
                player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
            }
            return;
        }
        if (addOutcome == InventoryAddOutcome.SAVER_FAILED) {
            // Items are in memory but the durable save failed: converge the records now
            // (materials delivered + delivered-pending) instead of leaving an apparently
            // undelivered order that reconciliation could refund/return on top of the grant.
            recordBarterDeliveredPendingAfterSaverFailure(orderId);
            if (player.isOnline()) {
                player.sendMessage(DELIVERED_PENDING_MESSAGE);
            }
            return;
        }
        if (addOutcome == InventoryAddOutcome.NOT_FIT) {
            // B-309: never drop on the ground. Coin-0 has nothing to post back, so the order
            // moves to REFUND_PENDING at the fixed zero amount, the zero coin refund is
            // confirmed, and the consumed materials become owner-claimable via /shop claim.
            VillagerPurchaseJournal.OrderRecord fresh = freshJournalRecord(orderId);
            String refundKey = fresh == null ? null : fresh.refundKey();
            if (refundKey == null
                    || !transitionPurchaseOrder(
                            orderId,
                            VillagerPurchaseJournal.State.REFUND_PENDING,
                            refundKey,
                            0L,
                            "item_only_barter_inventory_full")) {
                if (player.isOnline()) {
                    player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
                }
                return;
            }
            markPurchaseCoinRefundConfirmed(player.getUniqueId(), orderId, refundKey, 0L);
            boolean claimable = beginPurchaseMaterialReturn(orderId);
            if (player.isOnline()) {
                player.sendMessage(
                        claimable
                                ? "インベントリに空きがないため材料を保管しました。空き枠を作って"
                                        + " /shop claim で受け取れます"
                                : CHARGE_UNKNOWN_MESSAGE);
            }
            return;
        }
        // Granted+saved in memory: hold the in-memory marker until COMPLETED is durable.
        inMemoryDeliveredUnrecordedOrders.add(orderId);
        // Delivered as payment: durably extinguish the return obligation before the completion
        // sequence, otherwise the guarded COMPLETED terminal record is refused.
        if (!markPurchaseMaterialsDelivered(orderId)) {
            if (player.isOnline()) {
                player.sendMessage(DELIVERED_PENDING_MESSAGE);
            }
            return;
        }
        boolean completedRecorded;
        try {
            completedRecorded =
                    runDeliveredCompletionSequence(
                            () -> markPurchaseDeliveredPending(orderId),
                            () -> markPurchaseCompleted(orderId),
                            () -> {
                                VillagerTradeLogDecision.afterItemOnly(
                                                true,
                                                VillagerPricing.targetId(result),
                                                result.getAmount())
                                        .ifPresent(row -> ItemTradeLogHook.record(plugin, row));
                                MerchantRecipe r = villager.getRecipes().get(recipeIndex);
                                VillagerVanillaAdjust.afterSuccessfulTrade(
                                        villager, player, recipeIndex, r);
                                player.sendMessage(
                                        "交換完了 "
                                                + result.getType().name()
                                                + " ×"
                                                + result.getAmount()
                                                + "（コインなし） uses "
                                                + r.getUses()
                                                + "/"
                                                + r.getMaxUses());
                                try {
                                    AdventureGuideSignals.markStep(
                                            player, AdventureGuideSteps.CH5_SHOP);
                                } catch (Throwable ignored) {
                                    // guide is optional; never affect the primary action
                                }
                                plugin.tradeGui().refresh(player, holder);
                            });
        } catch (RuntimeException sideEffectEx) {
            // A success side effect threw: if the COMPLETED terminal record is durable the
            // exchange succeeded — never report failure, never retry side effects here.
            boolean terminalCompleted = false;
            if (isChargeSendAllowed(journal, journalUnavailable)) {
                try {
                    terminalCompleted =
                            journal.findById(orderId)
                                    .map(VillagerPurchaseJournal.OrderRecord::isTerminal)
                                    .orElse(false);
                } catch (RuntimeException ignored) {
                    terminalCompleted = false;
                }
            }
            if (terminalCompleted) {
                try {
                    plugin.getLogger()
                            .log(
                                    Level.WARNING,
                                    "item-only barter success side effect failed after COMPLETED"
                                            + " record; exchange stands order="
                                            + orderId,
                                    sideEffectEx);
                } catch (RuntimeException ignored) {
                    // The completed exchange stands regardless of logging.
                }
                return;
            }
            if (player.isOnline()) {
                player.sendMessage(DELIVERED_PENDING_MESSAGE);
            }
            return;
        }
        if (!completedRecorded) {
            if (player.isOnline()) {
                player.sendMessage(DELIVERED_PENDING_MESSAGE);
            }
        }
    }

    private void afterBarter(
            Player player,
            TraderGuiHolder holder,
            VillagerTradeGui.OfferMeta offer,
            ItemStack result,
            List<ItemStack> consumed,
            long coinMinor,
            Location dropAt,
            String chargeIdempotencyKey,
            String journalOrderId,
            CurrencyService.PostingResult posting,
            Throwable error) {
        boolean refundPending = false;
        boolean chargeUnknownHeld = false;
        try {
            ChargeOutcome charge = chargeOutcome(posting, error);
            if (charge == ChargeOutcome.UNKNOWN) {
                // Held: consumed materials are NOT returned and the pending order keeps
                // blocking re-acceptance below.
                logChargeOutcomeUnknown(journalOrderId, error);
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
                }
                return;
            }
            if (charge == ChargeOutcome.REJECTED_UNCHARGED) {
                // 受付318939f2 conditional P1 (safe-side hold): an inventory addItem success is
                // NOT durable owner receipt (the player's inventory may revert to its pre-return
                // state before any save/read-back), so production never auto-returns materials
                // and never commits RETURN_CONFIRMED here. The full actual-consumed snapshot
                // stays on this same non-terminal order as ACQUIRED_PENDING_RETURN with the
                // fixed material_return_unconfirmed reason — an owner-only unreceived claim held
                // for authoritative reconciliation, never claimed as received. No REJECTED
                // terminal record commits while that obligation is unconfirmed (the journal
                // guard refuses it anyway): re-acceptance stays blocked, including after a
                // restart, with no automatic re-grant or double return.
                if (!beginPurchaseMaterialReturn(journalOrderId)) {
                    chargeUnknownHeld = true;
                    if (player.isOnline()) {
                        player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
                    }
                    return;
                }
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(barterRejectedUnchargedMessage(posting.errorCode()));
                }
                return;
            }
            if (!markPurchaseChargeConfirmed(journalOrderId)) {
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
                }
                return;
            }
            if (!player.isOnline()) {
                // Coin refund and material obligation stay separate: after REFUND_PENDING
                // commits, the full material snapshot is held unconfirmed (no inventory
                // addItem, no ground drop, no RETURN_CONFIRMED, no partial-remainder narrowing)
                // and only then is the coin posting sent under the existing
                // REFUND_PENDING -> posting -> CONFIRMED sequence. The REFUNDED terminal record
                // still cannot commit while the material obligation is unconfirmed, so the
                // order stays non-terminal/pending for reconciliation and the in-flight guard
                // is kept; a restart restores that hold and never re-sends the refund.
                refundPending = true;
                refundWithConfirmationJournaled(
                        player.getUniqueId(),
                        journalOrderId,
                        coinMinor,
                        "villager_barter_refund",
                        refundIdempotencyKey(chargeIdempotencyKey, 0),
                        () -> holdMaterialReturnUnconfirmedOrThrow(journalOrderId),
                        outcome -> releaseInFlight(player.getUniqueId()));
                return;
            }
            Entity entity =
                    offer.villagerId() == null ? null : Bukkit.getEntity(offer.villagerId());
            if (!(entity instanceof AbstractVillager villager) || !villager.isValid()) {
                // Materials are never auto-returned or confirmed received here: after
                // REFUND_PENDING commits the full snapshot is held unconfirmed for
                // reconciliation (see the offline branch), then the coin posting runs.
                // The notice therefore never claims the materials came back, whatever the
                // coin-refund outcome is.
                refundPending = true;
                refundWithConfirmationJournaled(
                        player.getUniqueId(),
                        journalOrderId,
                        coinMinor,
                        "villager_barter_refund",
                        refundIdempotencyKey(chargeIdempotencyKey, 0),
                        () -> holdMaterialReturnUnconfirmedOrThrow(journalOrderId),
                        outcome -> {
                            try {
                                if (player.isOnline()) {
                                    player.sendMessage(barterVillagerGoneMessage(outcome));
                                }
                            } finally {
                                releaseInFlight(player.getUniqueId());
                            }
                        });
                return;
            }
            if (offer.recipeIndex() < 0 || offer.recipeIndex() >= villager.getRecipeCount()) {
                refundPending = true;
                refundWithConfirmationJournaled(
                        player.getUniqueId(),
                        journalOrderId,
                        coinMinor,
                        "villager_barter_refund",
                        refundIdempotencyKey(chargeIdempotencyKey, 0),
                        () -> holdMaterialReturnUnconfirmedOrThrow(journalOrderId),
                        outcome -> {
                            try {
                                if (player.isOnline()) {
                                    player.sendMessage(barterRecipeChangedMessage(outcome));
                                }
                            } finally {
                                releaseInFlight(player.getUniqueId());
                            }
                        });
                return;
            }
            ItemStack delivered = TraderEnchantments.stampTraderBought(result);
            InventoryAddOutcome addOutcome = tryAddAllSaved(player, List.of(delivered), false);
            if (addOutcome == InventoryAddOutcome.SAVER_FAILED) {
                // Saved-grant failed after the in-memory add: converge the records now
                // (materials delivered + delivered-pending) so reconciliation can never
                // refund/return on top of the in-memory grant.
                recordBarterDeliveredPendingAfterSaverFailure(journalOrderId);
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(DELIVERED_PENDING_MESSAGE);
                }
                return;
            }
            if (addOutcome == InventoryAddOutcome.NOT_FIT) {
                // B-309: never drop on the ground. Same safe branch as a gone villager: the
                // fixed-key coin refund posts after REFUND_PENDING commits, and the consumed
                // materials stay held claimable through /shop claim.
                refundPending = true;
                refundWithConfirmationJournaled(
                        player.getUniqueId(),
                        journalOrderId,
                        coinMinor,
                        "villager_barter_refund",
                        refundIdempotencyKey(chargeIdempotencyKey, 0),
                        () -> holdMaterialReturnUnconfirmedOrThrow(journalOrderId),
                        outcome -> {
                            try {
                                if (player.isOnline()) {
                                    player.sendMessage(
                                            confirmedOrPendingRefundMessage(
                                                    outcome,
                                                    "失敗: インベントリに空きがないためコインは返金"
                                                            + "しました。材料は /shop claim で"
                                                            + "受け取れます",
                                                    "失敗: インベントリに空きがないためコイン返金"
                                                            + "は保留中です。材料は /shop claim で"
                                                            + "受け取れます"));
                                }
                            } finally {
                                releaseInFlight(player.getUniqueId());
                            }
                        });
                return;
            }
            // Granted+saved in memory: hold the in-memory marker until COMPLETED is durable.
            inMemoryDeliveredUnrecordedOrders.add(journalOrderId);
            // The consumed materials are now delivered as payment: durably extinguish the return
            // obligation (ACQUIRED_PENDING_RETURN -> CONSUMED_DELIVERED) before the completion sequence,
            // otherwise the guarded COMPLETED terminal record is refused. A failed record holds
            // the order pending with only the delivered-pending notice (no re-delivery/refund).
            if (!markPurchaseMaterialsDelivered(journalOrderId)) {
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(DELIVERED_PENDING_MESSAGE);
                }
                return;
            }
            // Delivered-pending -> COMPLETED -> trade log / uses adjustment / success notice
            // only (see runDeliveredCompletionSequence). The trade log moved here from before
            // delivery so a failed COMPLETED record records nothing; any failed record holds
            // only the delivered-pending notice (consumed materials stay consumed: delivered).
            boolean completedRecorded =
                    runDeliveredCompletionSequence(
                            () -> markPurchaseDeliveredPending(journalOrderId),
                            () -> markPurchaseCompleted(journalOrderId),
                            () -> {
                                if (shouldRecordBuyTradeLog(pricing, result)) {
                                    VillagerTradeLogDecision.afterCapture(
                                                    true,
                                                    VillagerPricing.targetId(result),
                                                    result.getAmount(),
                                                    coinMinor)
                                            .ifPresent(row -> ItemTradeLogHook.record(plugin, row));
                                }
                                MerchantRecipe r = villager.getRecipes().get(offer.recipeIndex());
                                VillagerVanillaAdjust.afterSuccessfulTrade(
                                        villager, player, offer.recipeIndex(), r);
                                player.sendMessage(
                                        "交換完了 "
                                                + result.getType().name()
                                                + " ×"
                                                + result.getAmount()
                                                + " uses "
                                                + r.getUses()
                                                + "/"
                                                + r.getMaxUses());
                                try {
                                    AdventureGuideSignals.markStep(
                                            player, AdventureGuideSteps.CH5_SHOP);
                                } catch (Throwable ignored) {
                                    // guide is optional; never affect the primary action
                                }
                                plugin.tradeGui().refresh(player, holder);
                            });
            if (!completedRecorded) {
                chargeUnknownHeld = true;
                if (player.isOnline()) {
                    player.sendMessage(DELIVERED_PENDING_MESSAGE);
                }
                return;
            }
        } finally {
            if (!refundPending && !chargeUnknownHeld) {
                // releaseInFlight itself decides: a still-pending journal order keeps the guard.
                releaseInFlight(player.getUniqueId());
            }
        }
    }

    // B-309: there is deliberately no ground-drop delivery helper any more. Every delivery
    // either fits + saves, holds for /shop claim, or (barter) refunds with materials held.

    /**
     * Pure complete-fit simulation (retained only as a simulation helper): sequentially place
     * every stack into a clone of {@code storageContents} (similar-stack room first, then empty
     * slots, each capped at the stack's max size). {@code true} only when all stacks fit with
     * nothing left over; cumulative across stacks, unlike a per-stack {@code canFit} check.
     * Null/air/amount-less items never fit. This simulation is <em>not</em> a durable-receipt
     * proof and no production return path calls it to confirm a material return
     * (受付318939f2): a fit/addItem success says nothing about the owner's inventory surviving
     * a crash or reverting to its pre-return state.
     */
    static boolean canFitAllMaterials(List<ItemStack> storageContents, List<ItemStack> items) {
        if (items == null) {
            return false;
        }
        if (items.isEmpty()) {
            return true;
        }
        List<ItemStack> slots = new ArrayList<>();
        if (storageContents != null) {
            for (ItemStack slot : storageContents) {
                slots.add(slot == null ? null : slot.clone());
            }
        }
        for (ItemStack stack : items) {
            if (stack == null
                    || InventoryFit.isAir(stack.getType())
                    || stack.getAmount() <= 0) {
                return false;
            }
            int remaining = stack.getAmount();
            int max = Math.max(1, stack.getMaxStackSize());
            for (ItemStack slot : slots) {
                if (remaining <= 0) {
                    break;
                }
                if (slot != null && !InventoryFit.isAir(slot.getType()) && slot.isSimilar(stack)) {
                    int take = Math.min(Math.max(0, max - slot.getAmount()), remaining);
                    if (take > 0) {
                        slot.setAmount(slot.getAmount() + take);
                        remaining -= take;
                    }
                }
            }
            for (int i = 0; i < slots.size() && remaining > 0; i++) {
                ItemStack slot = slots.get(i);
                if (slot == null || InventoryFit.isAir(slot.getType())) {
                    int take = Math.min(max, remaining);
                    ItemStack placed = stack.clone();
                    placed.setAmount(take);
                    slots.set(i, placed);
                    remaining -= take;
                }
            }
            if (remaining > 0) {
                return false;
            }
        }
        return true;
    }

    private void recordDailyProgress(Player player, long amountMinor) {
        var daily = plugin.dailyProgress();
        if (daily == null) {
            return;
        }
        PlayerId playerId = new PlayerId(player.getUniqueId().toString());
        daily.onObjective(playerId, "trader_buy", 1);
        long divisor = TraderBuybackMath.pow10(plugin.traders().scale());
        int coins = (int) Math.min(Integer.MAX_VALUE, amountMinor / Math.max(1L, divisor));
        if (coins > 0) {
            daily.onObjective(playerId, "trader_spend", coins);
        }
    }

    /**
     * B-271追加 (P0/P1): classification of a {@code postSinkChargeAsync} completion. {@code
     * CONFIRMED} requires {@code OK} <b>and</b> a present {@code COMMITTED} operation status —
     * an {@code OK} code alone (empty status, {@code HELD}, {@code RELEASED}, any other status,
     * or an exceptional completion) is {@code UNKNOWN}. Only the explicit pre-commit rejection
     * codes below prove the charge never happened ({@code REJECTED_UNCHARGED}); an exception, a
     * null result/code, {@code INTERNAL}, {@code COMMIT_UNKNOWN}, or any other code is {@code
     * UNKNOWN}: the charge may already have committed, so reservations/materials/in-flight must
     * be held — never released, returned, refunded, or re-charged on that evidence.
     * Authoritative reconciliation under the original idempotency key decides a held charge.
     */
    enum ChargeOutcome {
        CONFIRMED,
        REJECTED_UNCHARGED,
        UNKNOWN
    }

    /** Fixed notice for an unknown charge outcome; never claims charged, refunded, or failed. */
    static final String CHARGE_UNKNOWN_MESSAGE = "決済結果を確認中です。しばらくお待ちください";

    /**
     * Fixed journal reason recording that a barter material return is held unconfirmed
     * (受付318939f2): the order stays {@code ACQUIRED_PENDING_RETURN} with its full
     * actual-consumed snapshot as an owner-only unreceived claim. This is <em>not</em> a
     * received/returned confirmation — production never grants the materials automatically,
     * never narrows the snapshot to a remainder, and never commits {@code RETURN_CONFIRMED}
     * from an inventory {@code addItem} outcome.
     */
    static final String MATERIAL_RETURN_UNCONFIRMED_REASON = "material_return_unconfirmed";

    /**
     * Fixed notice while a barter material return awaits reconciliation: it states the
     * materials are awaiting confirmation and never claims they were returned or received.
     */
    static final String MATERIAL_RETURN_UNCONFIRMED_MESSAGE =
            "材料の返却は照合待ちです。受領が確認できるまで再受付できません";

    /**
     * Fixed notice when delivery already happened but the durable {@code COMPLETED} record could
     * not be committed (or the delivered-pending record itself failed): the items are with the
     * player, yet no success side effect ran and the order stays pending for record
     * reconciliation. Never claims purchase completion, and never triggers re-delivery/refund.
     */
    static final String DELIVERED_PENDING_MESSAGE = "配布済み・記録照合待ちです。しばらくお待ちください";

    /**
     * Post-delivery completion sequence shared by all six charge paths: durably record
     * delivered-pending first, then the {@code COMPLETED} terminal record, and only when both
     * committed run {@code afterCompleted} (trade log, reputation/daily progress, vanilla uses
     * adjustment, success message/sound/refresh, companion success response) exactly once. A
     * failed or throwing record step runs no success side effect at all and returns {@code
     * false} (the caller keeps in-flight, shows only {@link #DELIVERED_PENDING_MESSAGE}, and
     * neither re-delivers nor refunds; the delivered-pending row — when it committed — keeps
     * blocking re-acceptance across restarts). No automatic replay: dependent records happen
     * only on this {@code COMPLETED} success, at most once.
     */
    static boolean runDeliveredCompletionSequence(
            Supplier<Boolean> markDeliveredPending,
            Supplier<Boolean> markCompleted,
            Runnable afterCompleted) {
        boolean deliveredRecorded;
        try {
            deliveredRecorded =
                    markDeliveredPending != null
                            && Boolean.TRUE.equals(markDeliveredPending.get());
        } catch (RuntimeException ex) {
            deliveredRecorded = false;
        }
        if (!deliveredRecorded) {
            return false;
        }
        boolean completedRecorded;
        try {
            completedRecorded =
                    markCompleted != null && Boolean.TRUE.equals(markCompleted.get());
        } catch (RuntimeException ex) {
            completedRecorded = false;
        }
        if (!completedRecorded) {
            return false;
        }
        if (afterCompleted != null) {
            afterCompleted.run();
        }
        return true;
    }

    /** True only for an {@code OK} posting whose operation status is present and {@code COMMITTED}. */
    static boolean isCommittedOk(CurrencyService.PostingResult result) {
        if (result == null || result.errorCode() != FuguErrorCode.OK) {
            return false;
        }
        Optional<OperationStatus> status = result.status();
        return status != null && status.isPresent() && status.get() == OperationStatus.COMMITTED;
    }

    static ChargeOutcome chargeOutcome(CurrencyService.PostingResult result, Throwable error) {
        if (error != null || result == null || result.errorCode() == null) {
            return ChargeOutcome.UNKNOWN;
        }
        if (result.errorCode() == FuguErrorCode.OK) {
            // OK alone is not a settled charge: postings also report OK while HELD/RELEASED, and
            // an OK with no status proves nothing. Only OK + COMMITTED confirms.
            return isCommittedOk(result) ? ChargeOutcome.CONFIRMED : ChargeOutcome.UNKNOWN;
        }
        return switch (result.errorCode()) {
            // Codes CurrencyCore returns before committing anything (argument/validation,
            // idempotency, admission queue, stale epoch): provably uncharged, safe to roll back.
            case VALIDATION_FAILED,
                    INVALID_ARGUMENT,
                    IDEMPOTENCY_CONFLICT,
                    QUEUE_FULL,
                    STALE_CONTROL_EPOCH -> ChargeOutcome.REJECTED_UNCHARGED;
            default -> ChargeOutcome.UNKNOWN;
        };
    }

    /**
     * B-271 (P0/P1): what a failed charge dispatch attempt may do to the reservations, consumed
     * materials, and in-flight guard taken before sending. The {@code PostingRequest} is fully
     * built before evaluation reaches the {@code postSinkChargeAsync} invocation, so a dispatch
     * failure with {@code dispatchReached == false} provably sent nothing and may release
     * everything. Any failure once the call is reached (synchronous exception, null future, or
     * {@code whenComplete} registration failure — and, by construction in the callbacks, a
     * main-thread callback that could not be scheduled) is {@code HOLD_UNKNOWN}: release
     * nothing, return no materials, refund and grant nothing, and keep the in-flight guard
     * until the original idempotency key is authoritatively reconciled. A clean dispatch is
     * {@code AWAITING_CALLBACK}: the callback owns the decision and the guard stays set meanwhile.
     */
    enum ChargeDispatchDecision {
        RELEASE_BEFORE_SEND,
        HOLD_UNKNOWN,
        AWAITING_CALLBACK
    }

    static ChargeDispatchDecision chargeDispatchDecision(
            boolean dispatchReached, boolean dispatchFailed) {
        if (dispatchFailed) {
            return dispatchReached
                    ? ChargeDispatchDecision.HOLD_UNKNOWN
                    : ChargeDispatchDecision.RELEASE_BEFORE_SEND;
        }
        return ChargeDispatchDecision.AWAITING_CALLBACK;
    }

    /** Schedules a task on the server main thread (production: the Bukkit scheduler). */
    interface MainThreadScheduler {
        void runTask(Runnable task);
    }

    private MainThreadScheduler mainThreadScheduler() {
        MainThreadScheduler override = mainThreadSchedulerOverride;
        if (override != null) {
            return override;
        }
        return task -> Bukkit.getScheduler().runTask(plugin, task);
    }

    private static void acceptHeldQuietly(Consumer<? super Throwable> consumer, Throwable error) {
        if (consumer == null) {
            return;
        }
        try {
            consumer.accept(error);
        } catch (RuntimeException ignored) {
            // A failed held/pending notice must never turn a held purchase into a released one.
        }
    }

    /**
     * Runs {@code deliver} via {@code scheduler} (production: {@code Bukkit.getScheduler()
     * .runTask}, which queues for a later tick and never runs the task inline). If scheduling
     * fails, {@code deliver} is <b>not</b> run on the calling (completion) thread: only
     * {@code onSchedulingFailed} runs, so callers fall back to a log/pending notice instead of
     * executing possibly Bukkit-touching callbacks off the main thread.
     */
    static boolean deliverOnMainOrPending(
            MainThreadScheduler scheduler,
            Runnable deliver,
            Consumer<? super Throwable> onSchedulingFailed) {
        try {
            scheduler.runTask(deliver);
            return true;
        } catch (RuntimeException scheduleEx) {
            acceptHeldQuietly(onSchedulingFailed, scheduleEx);
            return false;
        }
    }

    /**
     * B-271 P2: exactly-once, exception-safe notification wrapper (companion buy callback). The
     * first delivery wins — later deliveries (e.g. a second held notice from an outer catch,
     * which would otherwise overwrite the price with 0) are dropped; a throwing delegate is
     * swallowed so a notification failure can neither double-notify nor propagate into the
     * dispatch/catch handling that must keep the purchase held.
     */
    static final class OnceNotifier<T> {
        private final Consumer<? super T> delegate;
        private final AtomicBoolean delivered = new AtomicBoolean(false);

        OnceNotifier(Consumer<? super T> delegate) {
            this.delegate = delegate;
        }

        boolean deliver(T value) {
            if (!delivered.compareAndSet(false, true)) {
                return false;
            }
            if (delegate != null) {
                try {
                    delegate.accept(value);
                } catch (RuntimeException ignored) {
                    // Marked delivered first: swallow so nothing releases or re-notifies.
                }
            }
            return true;
        }

        /** Forwards to {@link #deliver}; safe where a {@link Consumer} callback is expected. */
        void accept(T value) {
            deliver(value);
        }

        boolean isDelivered() {
            return delivered.get();
        }
    }

    /**
     * Common charge-dispatch skeleton shared by all six charge paths (fixed / potion / cooking
     * / vanilla / barter / companion quantity). Invokes {@code send} (the fully built request's
     * {@code postSinkChargeAsync} call): a synchronous exception or a null future fires
     * {@code onHeldUnknown} once and returns {@code false}. Otherwise the completion is
     * registered and reaches {@code onCompleteOnMain} only on the main thread via {@code
     * scheduler}; a scheduling or registration failure fires {@code onHeldUnknown} once instead
     * and returns {@code false}. Returns {@code true} once scheduled ({@code AWAITING_CALLBACK}
     * per {@link #chargeDispatchDecision}): the caller keeps reservations, materials, and the
     * in-flight guard until the callback decides. The held notification never throws out of
     * here, and {@code scheduler} must queue like {@code Bukkit.getScheduler().runTask} (never
     * run the task inline), so a handler failure cannot be mistaken for a scheduling failure.
     */
    /**
     * B-309 tracked charge dispatch: refcount-registers the player from just
     * before the send until the main-thread completion callback (or the synchronous held
     * outcome) finishes, so {@code /shop claim} and reconciliation never race an in-flight
     * charge for the same player. The dispatch skeleton itself is unchanged.
     */
    <R> boolean dispatchChargeTracked(
            UUID playerUuid,
            Supplier<CompletableFuture<R>> send,
            MainThreadScheduler scheduler,
            BiConsumer<? super R, ? super Throwable> onCompleteOnMain,
            Consumer<? super Throwable> onHeldUnknown) {
        if (playerUuid == null) {
            return dispatchChargeAsync(send, scheduler, onCompleteOnMain, onHeldUnknown);
        }
        beginWireCall(playerUuid);
        try {
            return dispatchChargeAsync(
                    send,
                    scheduler,
                    (result, error) -> {
                        try {
                            onCompleteOnMain.accept(result, error);
                        } finally {
                            endWireCall(playerUuid);
                        }
                    },
                    dispatchEx -> {
                        try {
                            onHeldUnknown.accept(dispatchEx);
                        } finally {
                            endWireCall(playerUuid);
                        }
                    });
        } catch (RuntimeException ex) {
            endWireCall(playerUuid);
            throw ex;
        }
    }

    static <R> boolean dispatchChargeAsync(
            Supplier<CompletableFuture<R>> send,
            MainThreadScheduler scheduler,
            BiConsumer<? super R, ? super Throwable> onCompleteOnMain,
            Consumer<? super Throwable> onHeldUnknown) {
        CompletableFuture<R> future;
        try {
            future = send.get();
        } catch (RuntimeException dispatchEx) {
            acceptHeldQuietly(onHeldUnknown, dispatchEx);
            return false;
        }
        if (future == null) {
            acceptHeldQuietly(onHeldUnknown, null);
            return false;
        }
        AtomicBoolean heldFired = new AtomicBoolean(false);
        try {
            future.whenComplete(
                    (result, error) ->
                            deliverOnMainOrPending(
                                    scheduler,
                                    () -> onCompleteOnMain.accept(result, error),
                                    scheduleEx -> {
                                        if (heldFired.compareAndSet(false, true)) {
                                            acceptHeldQuietly(onHeldUnknown, scheduleEx);
                                        }
                                    }));
        } catch (RuntimeException registrationEx) {
            if (heldFired.compareAndSet(false, true)) {
                acceptHeldQuietly(onHeldUnknown, registrationEx);
            }
            return false;
        }
        return true;
    }

    /**
     * Durably records a charge about to be sent as {@code PREPARED} (unique order id, original
     * charge/idempotency key, and the refund key derived from it) and registers the order as
     * pending. Returns the stored order id, or {@code null} when nothing was durably recorded —
     * callers then release reservations/materials as a provably pre-send failure and never send.
     * An unavailable journal fails closed the same way. Creation goes through {@link
     * VillagerPurchaseJournal#ensurePrepared(VillagerPurchaseJournal.OrderRecord)}, which
     * resolves an ambiguous COMMIT outcome against this same record (read-back by order
     * id/charge key, then an idempotent re-insert of the identical record) and only succeeds
     * once the row is durably present — so a COMMIT that actually rolled back does not lose the
     * order (and any barter planned snapshot/{@code ACQUISITION_PENDING} state) on restart. Only a
     * still-unconfirmed outcome surfaces as {@link
     * VillagerPurchaseJournal.JournalCommitUnknownException}: it is <em>not</em> collapsed to
     * {@code null} — the local record is registered pending (player blocked, nothing sent) and
     * the exception propagates so callers hold reservations/materials for reconciliation instead
     * of releasing or returning them by guess.
     */
    private String preparePurchaseOrder(
            UUID playerUuid, String kind, String targetInfo, long priceMinor, String chargeKey) {
        return preparePurchaseOrderInternal(
                playerUuid,
                kind,
                targetInfo,
                priceMinor,
                chargeKey,
                "",
                VillagerPurchaseJournal.MaterialReturnState.NONE);
    }

    /**
     * Barter variant of {@link #preparePurchaseOrder}: the {@code PREPARED} record durably
     * stores the <em>planned</em> give-material snapshot with {@code ACQUISITION_PENDING},
     * before any inventory removal, so an interruption during/after removal can be reconciled
     * on this same order after restart. The actual consumed snapshot replaces the planned one
     * ({@code ACQUIRED_PENDING_RETURN}) only after a proven removal.
     */
    private String prepareBarterPurchaseOrder(
            UUID playerUuid,
            String targetInfo,
            long priceMinor,
            String chargeKey,
            String plannedSnapshot) {
        return preparePurchaseOrderInternal(
                playerUuid,
                "barter",
                targetInfo,
                priceMinor,
                chargeKey,
                plannedSnapshot == null ? "" : plannedSnapshot,
                VillagerPurchaseJournal.MaterialReturnState.ACQUISITION_PENDING);
    }

    private String preparePurchaseOrderInternal(
            UUID playerUuid,
            String kind,
            String targetInfo,
            long priceMinor,
            String chargeKey,
            String consumedSnapshot,
            VillagerPurchaseJournal.MaterialReturnState materialReturnState) {
        if (!isChargeSendAllowed(journal, journalUnavailable)) {
            try {
                plugin.getLogger()
                        .warning(
                                "purchase journal unavailable; charge not sent kind=" + kind);
            } catch (RuntimeException ignored) {
                // The refusal below is the guarantee, not the log line.
            }
            return null;
        }
        long now = System.currentTimeMillis();
        VillagerPurchaseJournal.OrderRecord record =
                new VillagerPurchaseJournal.OrderRecord(
                        UUID.randomUUID().toString(),
                        playerUuid.toString(),
                        kind,
                        targetInfo == null ? "" : targetInfo,
                        priceMinor,
                        chargeKey,
                        refundIdempotencyKey(chargeKey, 0),
                        null,
                        VillagerPurchaseJournal.State.PREPARED,
                        "",
                        now,
                        now,
                        null,
                        consumedSnapshot == null ? "" : consumedSnapshot,
                        materialReturnState);
        try {
            VillagerPurchaseJournal.OrderRecord stored = journal.ensurePrepared(record);
            registerPendingOrder(stored);
            return stored.orderId();
        } catch (VillagerPurchaseJournal.JournalCommitUnknownException ex) {
            // COMMIT outcome still unconfirmed after ensurePrepared's bounded read-back/
            // idempotent re-insert of this same record: the PREPARED row (with any barter
            // planned snapshot + ACQUISITION_PENDING state) may or may not be durable. For
            // barter this is thrown before any removal, so holding here moved nothing.
            // Register the local record so re-acceptance stays blocked either way, send
            // nothing, and let the caller hold — never release reservations/materials or
            // re-send by guess as if provably pre-send.
            registerPendingOrder(record);
            try {
                plugin.getLogger()
                        .log(
                                Level.SEVERE,
                                "purchase journal PREPARED commit outcome unknown; charge not"
                                        + " sent, order held for reconciliation kind="
                                        + kind,
                                ex);
            } catch (RuntimeException ignored) {
                // The propagated hold below is the guarantee, not the log line.
            }
            throw ex;
        } catch (RuntimeException ex) {
            try {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "purchase journal PREPARED record failed; charge not sent kind="
                                        + kind,
                                ex);
            } catch (RuntimeException ignored) {
                // Safe pre-send release stands regardless of logging.
            }
            return null;
        }
    }

    /**
     * True only for a journal failure that happened at/after COMMIT ({@link
     * VillagerPurchaseJournal.JournalCommitUnknownException} with {@code committed=true}): the
     * change may already stand, so callers must hold (never release/return/re-send by guess).
     * Plain pre-commit/rolled-back failures are {@code false} and keep their unchanged-originals
     * meaning.
     */
    static boolean isJournalCommitUnknown(RuntimeException ex) {
        return ex instanceof VillagerPurchaseJournal.JournalCommitUnknownException committed
                && committed.isCommitted();
    }

    /**
     * Encodes already-consumed barter materials for the durable journal snapshot, following the
     * module's existing {@code TraderSellService.removedItemsBase64Json} convention: a JSON array
     * of Base64 {@code ItemStack.serializeAsBytes()} values (empty list -&gt; {@code ""}).
     */
    static String encodeConsumedMaterials(List<ItemStack> stacks) {
        if (stacks == null || stacks.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (ItemStack stack : stacks) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('"')
                    .append(Base64.getEncoder().encodeToString(stack.serializeAsBytes()))
                    .append('"');
        }
        return sb.append(']').toString();
    }

    /**
     * Inverse of {@link #encodeConsumedMaterials}; blank input decodes to an empty list. Malformed
     * snapshots throw {@link IllegalStateException} (fail closed — the order stays held for
     * reconciliation, nothing is re-granted by guess).
     */
    static List<ItemStack> decodeConsumedMaterials(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            return List.of();
        }
        String body = encoded.trim();
        if (!body.startsWith("[") || !body.endsWith("]")) {
            throw new IllegalStateException("consumed-material snapshot format mismatch");
        }
        body = body.substring(1, body.length() - 1).trim();
        if (body.isBlank()) {
            return List.of();
        }
        List<ItemStack> out = new ArrayList<>();
        for (String token : body.split(",")) {
            String b64 = token.trim().replace("\"", "");
            if (b64.isEmpty()) {
                throw new IllegalStateException("consumed-material snapshot entry mismatch");
            }
            try {
                out.add(ItemStack.deserializeBytes(Base64.getDecoder().decode(b64)));
            } catch (RuntimeException ex) {
                throw new IllegalStateException("consumed-material snapshot unreadable", ex);
            }
        }
        return out;
    }

    private boolean transitionPurchaseOrder(
            String orderId,
            VillagerPurchaseJournal.State target,
            String refundKeyOrNull,
            Long refundPriceMinorOrNull,
            String reason) {
        if (!isChargeSendAllowed(journal, journalUnavailable) || orderId == null) {
            return false;
        }
        try {
            boolean recorded;
            if (target == VillagerPurchaseJournal.State.REFUND_PENDING) {
                recorded =
                        journal.transitionToRefundPending(
                                orderId,
                                refundKeyOrNull,
                                refundPriceMinorOrNull == null ? 0L : refundPriceMinorOrNull,
                                reason,
                                System.currentTimeMillis());
            } else {
                recorded =
                        journal.transition(
                                orderId, target, reason, System.currentTimeMillis());
            }
            if (!recorded) {
                return false;
            }
            if (target.isTerminal()) {
                synchronized (pendingLock) {
                    pendingOrders.remove(orderId);
                }
                if (target == VillagerPurchaseJournal.State.COMPLETED) {
                    // The durable COMPLETED record now stands: the in-memory-delivered
                    // marker can finally retire.
                    inMemoryDeliveredUnrecordedOrders.remove(orderId);
                }
            } else {
                journal.findById(orderId).ifPresent(this::registerPendingOrder);
            }
            return true;
        } catch (VillagerPurchaseJournal.JournalCommitUnknownException ex) {
            // COMMIT may already stand (e.g. the terminal record committed but the post-commit
            // marker check failed): never treat this as "unchanged", never re-send/re-refund/
            // re-grant by guess — hold the order for reconciliation on the same order id.
            try {
                plugin.getLogger()
                        .log(
                                Level.SEVERE,
                                "purchase journal transition commit outcome unknown order="
                                        + orderId
                                        + " target="
                                        + target.name()
                                        + "; held for reconciliation (change may be committed)",
                                ex);
            } catch (RuntimeException ignored) {
                // The hold (false) stands regardless of logging.
            }
            return false;
        } catch (RuntimeException ex) {
            try {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "purchase journal transition failed order="
                                        + orderId
                                        + " target="
                                        + target.name()
                                        + "; order stays pending",
                                ex);
            } catch (RuntimeException ignored) {
                // The hold (false) stands regardless of logging.
            }
            return false;
        }
    }

    private boolean markPurchaseChargeConfirmed(String orderId) {
        return transitionPurchaseOrder(
                orderId, VillagerPurchaseJournal.State.CHARGE_CONFIRMED, null, null,
                "charge_confirmed");
    }

    /**
     * Coin-0 barter counterpart of {@link #markPurchaseChargeConfirmed}: durably records the
     * no-charge confirmation as {@code CHARGE_CONFIRMED} (explicit reason) on the price-0
     * order, before any delivery. No charge or refund posting exists for coin-0 orders; this
     * step is the only existing state-machine route into the guarded {@code COMPLETED}
     * terminal record, and the row's {@code price_minor=0} plus this reason are the audit
     * trail that no coin moved.
     */
    private boolean markPurchaseNoChargeConfirmed(String orderId) {
        return transitionPurchaseOrder(
                orderId, VillagerPurchaseJournal.State.CHARGE_CONFIRMED, null, null,
                "item_only_no_charge_confirmed");
    }

    private boolean markPurchaseCompleted(String orderId) {
        return transitionPurchaseOrder(
                orderId, VillagerPurchaseJournal.State.COMPLETED, null, null, "delivered");
    }

    /**
     * Durably stamps an order delivered-pending (delivery happened, terminal record pending).
     * The state stays non-terminal, so the refreshed pending record keeps blocking
     * re-acceptance; any failure returns {@code false} with the order held as-is.
     */
    private boolean markPurchaseDeliveredPending(String orderId) {
        if (!isChargeSendAllowed(journal, journalUnavailable) || orderId == null) {
            return false;
        }
        try {
            boolean recorded =
                    journal.markDeliveredPending(
                            orderId, "delivered_pending", System.currentTimeMillis());
            if (!recorded) {
                return false;
            }
            journal.findById(orderId).ifPresent(this::registerPendingOrder);
            return true;
        } catch (RuntimeException ex) {
            try {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "purchase journal DELIVERED_PENDING record failed order="
                                        + orderId
                                        + "; order stays pending (delivered, awaiting reconciliation)",
                                ex);
            } catch (RuntimeException ignored) {
                // The hold (false) stands regardless of logging.
            }
            return false;
        }
    }

    private boolean markPurchaseRejected(String orderId, FuguErrorCode errorCode) {
        return transitionPurchaseOrder(
                orderId,
                VillagerPurchaseJournal.State.REJECTED,
                null,
                null,
                errorCode == null ? "rejected_uncharged" : "rejected_uncharged:" + errorCode.name());
    }

    /**
     * Durably records the actual consumed snapshot ({@code ACQUIRED_PENDING_RETURN}). Only a
     * {@code true} result may proceed to billing; any failure holds the order with nothing sent.
     */
    private boolean markPurchaseAcquiredPendingReturn(String orderId, String actualSnapshot) {
        if (!isChargeSendAllowed(journal, journalUnavailable) || orderId == null) {
            return false;
        }
        try {
            boolean recorded =
                    journal.markAcquiredPendingReturn(
                            orderId,
                            actualSnapshot,
                            "materials_acquired_pending_return",
                            System.currentTimeMillis());
            if (!recorded) {
                return false;
            }
            journal.findById(orderId).ifPresent(this::registerPendingOrder);
            return true;
        } catch (RuntimeException ex) {
            logMaterialReturnRecordFailure(orderId, "acquired", ex);
            return false;
        }
    }

    /** Best-effort durable {@code ACQUISITION_UNKNOWN} for an unproven removal outcome. */
    private boolean markPurchaseAcquisitionUnknown(String orderId) {
        if (!isChargeSendAllowed(journal, journalUnavailable) || orderId == null) {
            return false;
        }
        try {
            boolean recorded =
                    journal.markAcquisitionUnknown(
                            orderId, "acquisition_unknown", System.currentTimeMillis());
            if (!recorded) {
                return false;
            }
            journal.findById(orderId).ifPresent(this::registerPendingOrder);
            return true;
        } catch (RuntimeException ex) {
            logMaterialReturnRecordFailure(orderId, "acquisition-unknown", ex);
            return false;
        }
    }

    /**
     * Durably confirms an explicitly empty removal ({@code NOT_ACQUIRED}). Called only when
     * inventory removal returned empty without mutating in this same invocation.
     */
    private boolean markPurchaseNotAcquired(String orderId) {
        if (!isChargeSendAllowed(journal, journalUnavailable) || orderId == null) {
            return false;
        }
        try {
            boolean recorded =
                    journal.confirmNotAcquired(
                            orderId, "materials_not_acquired", System.currentTimeMillis());
            if (!recorded) {
                return false;
            }
            journal.findById(orderId).ifPresent(this::registerPendingOrder);
            return true;
        } catch (RuntimeException ex) {
            logMaterialReturnRecordFailure(orderId, "not-acquired", ex);
            return false;
        }
    }

    /** Terminal {@code REJECTED} for an explicitly not-acquired barter order (guard permits). */
    private boolean markPurchaseNotAcquiredTerminal(String orderId) {
        return transitionPurchaseOrder(
                orderId, VillagerPurchaseJournal.State.REJECTED, null, null, "materials_not_acquired");
    }

    /**
     * Pure hold decision behind {@link #holdBarterAcquisitionUnknown}: only an explicitly proven
     * empty removal ({@code NOT_ACQUIRED}) is retained as-is instead of being marked {@code
     * ACQUISITION_UNKNOWN} — the durable not-acquired proof must survive a failed terminal
     * {@code REJECTED} record (retry/reconciliation pending), never be overwritten by unknown.
     * Every other current state (including no readable row) keeps the existing unknown marking.
     */
    static boolean shouldRetainNotAcquiredProof(VillagerPurchaseJournal.OrderRecord current) {
        return current != null && current.isMaterialNotAcquired();
    }

    /**
     * Holds a barter order whose material acquisition outcome is unproven: best-effort durable
     * {@code ACQUISITION_UNKNOWN}, held notice, no billing, no return by guess. The pending
     * registration keeps the player blocked (including after restart via journal restore).
     * Exception: a row already proven {@code NOT_ACQUIRED} (explicitly empty removal) is kept
     * unchanged — never downgraded to {@code ACQUISITION_UNKNOWN} — so the not-acquired proof
     * survives for the pending {@code REJECTED} record retry/reconciliation.
     */
    private void holdBarterAcquisitionUnknown(
            Player player, String journalOrderId, String context, RuntimeException cause) {
        VillagerPurchaseJournal.OrderRecord current = null;
        if (journalOrderId != null && isChargeSendAllowed(journal, journalUnavailable)) {
            try {
                current = journal.findById(journalOrderId).orElse(null);
            } catch (RuntimeException ignored) {
                // Fall back to the locally pending record below; the hold stands either way.
                current = null;
            }
        }
        if (current == null) {
            current = pendingPurchaseOrder(journalOrderId).orElse(null);
        }
        boolean retainNotAcquired = shouldRetainNotAcquiredProof(current);
        if (!retainNotAcquired) {
            markPurchaseAcquisitionUnknown(journalOrderId);
        }
        try {
            plugin.getLogger()
                    .log(
                            Level.SEVERE,
                            "barter material acquisition held for reconciliation (no charge sent,"
                                    + " no automatic return) order="
                                    + journalOrderId
                                    + " context="
                                    + context
                                    + (retainNotAcquired
                                            ? " NOT_ACQUIRED retained (REJECTED record retry/"
                                                    + "reconciliation pending; not downgraded to"
                                                    + " acquisition-unknown)"
                                            : ""),
                            cause);
        } catch (RuntimeException ignored) {
            // The hold stands regardless of logging.
        }
        if (player != null && player.isOnline()) {
            try {
                player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
            } catch (RuntimeException ignored) {
                // The hold stands regardless of the notice.
            }
        }
    }

    /**
     * Durably (re-)asserts a barter order's {@code ACQUIRED_PENDING_RETURN} material obligation
     * (actual snapshot stored at acquisition) under the fixed {@link
     * #MATERIAL_RETURN_UNCONFIRMED_REASON}: the full snapshot is retained unchanged as an
     * owner-only unreceived claim held for reconciliation. This never returns materials into
     * any inventory, never drops them, never narrows the snapshot, and never confirms receipt.
     * Failure leaves the non-terminal order — snapshot included — held as-is: the caller must
     * not return materials or commit a terminal state.
     */
    private boolean beginPurchaseMaterialReturn(String orderId) {
        if (!isChargeSendAllowed(journal, journalUnavailable) || orderId == null) {
            return false;
        }
        try {
            boolean recorded =
                    journal.beginMaterialReturn(
                            orderId,
                            MATERIAL_RETURN_UNCONFIRMED_REASON,
                            System.currentTimeMillis());
            if (!recorded) {
                return false;
            }
            journal.findById(orderId).ifPresent(this::registerPendingOrder);
            return true;
        } catch (RuntimeException ex) {
            logMaterialReturnRecordFailure(orderId, "begin", ex);
            return false;
        }
    }

    /**
     * Durably records that a barter order's consumed materials were delivered as payment, so the
     * guarded {@code COMPLETED} terminal transition may commit. Failure holds the order pending
     * (delivered-pending notice only; no re-delivery or refund).
     */
    private boolean markPurchaseMaterialsDelivered(String orderId) {
        if (!isChargeSendAllowed(journal, journalUnavailable) || orderId == null) {
            return false;
        }
        try {
            boolean recorded =
                    journal.markMaterialsDelivered(
                            orderId, "materials_consumed_delivered", System.currentTimeMillis());
            if (!recorded) {
                return false;
            }
            journal.findById(orderId).ifPresent(this::registerPendingOrder);
            return true;
        } catch (RuntimeException ex) {
            logMaterialReturnRecordFailure(orderId, "delivered", ex);
            return false;
        }
    }

    /**
     * Barter saver-failure convergence (Patrol A P1-1): the goods were addItem-ed into the
     * in-memory inventory but {@code saveData} failed. Mark the order in-memory-delivered,
     * extinguish the material-return obligation as delivered-as-payment, and stamp
     * delivered-pending immediately — otherwise reconciliation would see an undelivered
     * charged order and refund/return on top of the in-memory grant. The COMPLETED record
     * (and removal from the in-memory set) still belongs to the completion sequence.
     */
    boolean recordBarterDeliveredPendingAfterSaverFailure(String orderId) {
        if (orderId == null) {
            return false;
        }
        inMemoryDeliveredUnrecordedOrders.add(orderId);
        boolean materialsRecorded = markPurchaseMaterialsDelivered(orderId);
        boolean pendingRecorded = markPurchaseDeliveredPending(orderId);
        return materialsRecorded && pendingRecorded;
    }

    private void logMaterialReturnRecordFailure(String orderId, String step, RuntimeException ex) {
        try {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "purchase journal material-return "
                                    + step
                                    + " record failed order="
                                    + orderId
                                    + (isJournalCommitUnknown(ex)
                                            ? " (commit unknown; held for reconciliation)"
                                            : "; order stays pending"),
                            ex);
        } catch (RuntimeException ignored) {
            // The hold (false) stands regardless of logging.
        }
    }

    /**
     * Holds a barter material return unconfirmed for reconciliation on the same order
     * (受付318939f2 safe-side contract): durably re-asserts {@code ACQUIRED_PENDING_RETURN}
     * with the fixed {@link #MATERIAL_RETURN_UNCONFIRMED_REASON} and retains the <em>full</em>
     * actual-consumed snapshot. No inventory {@code addItem} and no ground drop run, no
     * partial remainder narrowing excludes any unconfirmed range, and no {@code
     * RETURN_CONFIRMED} record commits — an {@code addItem} success alone never proved the
     * owner's inventory would durably keep the stacks (it may revert to the pre-return state),
     * so production must not treat it as receipt. A failed hold-assert throws: callers keep
     * the order non-terminal/pending (no terminal record, no re-acceptance, no automatic
     * re-grant/double return, no restart auto-return) for authoritative reconciliation that
     * proves either durable owner receipt or a loss-less owner-only claim on this order.
     */
    private void holdMaterialReturnUnconfirmedOrThrow(String orderId) {
        if (!beginPurchaseMaterialReturn(orderId)) {
            throw new IllegalStateException(
                    "barter material return unconfirmed order="
                            + orderId
                            + "; full snapshot retained and held for reconciliation (no"
                            + " automatic return, no receipt confirmation)");
        }
    }

    /**
     * A refund completes a purchase only when the posting itself confirmed <b>and</b> the {@code
     * REFUNDED} terminal record committed. A callback/notification alone (including a {@code
     * CONFIRMED} posting whose journal record failed) never completes or releases.
     */
    static boolean isRefundTerminalSuccess(RefundOutcome outcome, boolean terminalRecorded) {
        return outcome == RefundOutcome.CONFIRMED && terminalRecorded;
    }

    /**
     * Effective refund outcome once the coin posting itself confirmed, separating the coin
     * confirmation from the order terminal state: the durable coin-refund confirmation must be
     * recorded first (otherwise {@code UNKNOWN} — never re-sent by guess). With it recorded, a
     * committed {@code REFUNDED} terminal is {@code CONFIRMED}; a terminal refused only because
     * the material obligation / unresolved acquisition still blocks it ({@code
     * blocksTerminalTransition()}) is likewise {@code CONFIRMED} for the coin side — the order
     * itself stays non-terminal and held for material reconciliation, and callers must say
     * "coin refunded, materials awaiting confirmation", never "all returned". Any other
     * terminal failure stays {@code UNKNOWN} exactly as before.
     */
    static RefundOutcome effectiveRefundOutcomeAfterCoinConfirmation(
            boolean coinConfirmedRecorded, boolean terminalRecorded, boolean terminalBlockedByMaterial) {
        if (!coinConfirmedRecorded) {
            return RefundOutcome.UNKNOWN;
        }
        if (terminalRecorded || terminalBlockedByMaterial) {
            return RefundOutcome.CONFIRMED;
        }
        return RefundOutcome.UNKNOWN;
    }

    /**
     * Durably records the separate coin-refund confirmation for a {@code REFUND_PENDING} order
     * (owning player + fixed refund key + amount, same-transaction read-back in the journal)
     * and refreshes the local pending snapshot so re-acceptance notices show the confirmed coin
     * state while the material hold stays pending. The calling refund callback's {@code
     * playerId} is bound in SQL, so the confirmation records only when it is the order's owner.
     * Any failure — including a COMMIT outcome that cannot be proven — returns {@code false}
     * and keeps the existing pending order held; nothing is re-posted automatically. The log
     * carries only the fixed reason and the exception type.
     */
    private boolean markPurchaseCoinRefundConfirmed(
            UUID playerId, String orderId, String refundKey, long refundMinor) {
        if (!isChargeSendAllowed(journal, journalUnavailable)
                || playerId == null
                || orderId == null
                || refundKey == null
                || refundKey.isBlank()) {
            return false;
        }
        try {
            boolean recorded =
                    journal.markCoinRefundConfirmed(
                            orderId,
                            playerId.toString(),
                            refundKey,
                            refundMinor,
                            System.currentTimeMillis());
            if (!recorded) {
                return false;
            }
            journal.findById(orderId).ifPresent(this::registerPendingOrder);
            return true;
        } catch (RuntimeException ex) {
            try {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "coin refund confirmation record failed; held pending cause="
                                        + ex.getClass().getSimpleName());
            } catch (RuntimeException ignored) {
                // The hold (false) stands regardless of logging.
            }
            return false;
        }
    }

    /**
     * In-flight releases only when no pending journal order remains for the player. Pending
     * entries are unregistered exclusively by committed terminal records, so a still-pending
     * order (including a restored unknown one) keeps the slot set.
     */
    static boolean shouldReleaseInFlight(boolean hasPendingForPlayer) {
        return !hasPendingForPlayer;
    }

    /** Fixed-reason log for a held unknown charge: reason text plus exception type name only. */
    private void logChargeOutcomeUnknown(String journalOrderId, Throwable error) {
        try {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "purchase charge outcome unknown; reservation and in-flight held (orderId="
                                    + journalOrderId
                                    + ", errorType="
                                    + (error == null ? "none" : error.getClass().getSimpleName())
                                    + ")");
        } catch (RuntimeException ignored) {
            // Logging must never turn a held purchase into a released one.
        }
    }

    /**
     * Holds a purchase whose {@code postSinkChargeAsync} dispatch reached the call but whose
     * outcome cannot be proven (synchronous exception, null future, {@code whenComplete}
     * registration failure, or a main-thread callback that could not be scheduled). Nothing is
     * released, returned, refunded, or granted, and the caller's {@code async} flag stays set
     * so the {@code finally} block keeps the in-flight guard. The player sees only the fixed
     * held-until-reconciled notice.
     */
    private void holdChargeDispatchUnknown(
            Player player, Throwable error, String context, String journalOrderId) {
        // The PREPARED record committed before dispatch; make sure this service's pending set
        // reflects it even if registration raced, so re-acceptance stays blocked.
        if (journalOrderId != null && isChargeSendAllowed(journal, journalUnavailable)) {
            try {
                journal.findById(journalOrderId).ifPresent(this::registerPendingOrder);
            } catch (RuntimeException ignored) {
                // The durable PREPARED row still blocks via startup restore; hold stands.
            }
        }
        try {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "purchase charge dispatch outcome unknown; reservation, materials,"
                                    + " and in-flight held (context="
                                    + context
                                    + ", orderId="
                                    + journalOrderId
                                    + ", errorType="
                                    + (error == null ? "none" : error.getClass().getSimpleName())
                                    + ")");
        } catch (RuntimeException ignored) {
            // Logging must never turn a held purchase into a released one.
        }
        if (player != null) {
            try {
                if (player.isOnline()) {
                    player.sendMessage(CHARGE_UNKNOWN_MESSAGE);
                }
            } catch (RuntimeException ignored) {
                // The hold stands regardless of whether the notice could be delivered.
            }
        }
    }

    /**
     * Companion-quantity counterpart of {@link #holdChargeDispatchUnknown}: fixed held notice.
     * Delivery goes through the exactly-once {@code notifier}, so a throwing or repeated call
     * (sync dispatch catch, scheduling catch, outer catch) can neither double-notify with a
     * zeroed price nor propagate into the caller's catch handling.
     */
    private void holdCompanionChargeDispatchUnknown(
            OnceNotifier<CompanionBuyResult> notifier,
            String itemName,
            long totalPrice,
            Throwable error,
            String journalOrderId) {
        if (journalOrderId != null && isChargeSendAllowed(journal, journalUnavailable)) {
            try {
                journal.findById(journalOrderId).ifPresent(this::registerPendingOrder);
            } catch (RuntimeException ignored) {
                // The durable PREPARED row still blocks via startup restore; hold stands.
            }
        }
        try {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "companion purchase charge dispatch outcome unknown; reservations"
                                    + " and in-flight held (orderId="
                                    + journalOrderId
                                    + ", errorType="
                                    + (error == null ? "none" : error.getClass().getSimpleName())
                                    + ")");
        } catch (RuntimeException ignored) {
            // Logging must never turn a held purchase into a released one.
        }
        if (notifier != null) {
            notifier.deliver(
                    new CompanionBuyResult(false, CHARGE_UNKNOWN_MESSAGE, itemName, totalPrice));
        }
    }

    enum RefundOutcome {
        CONFIRMED,
        REJECTED,
        UNKNOWN
    }

    /**
     * B-271 (P0/P1): classification of a compensation refund completion. {@code CONFIRMED}
     * requires {@code OK} <b>and</b> a present {@code COMMITTED} status; an {@code OK} with an
     * empty/non-{@code COMMITTED} status, {@code COMMIT_UNKNOWN}, {@code INTERNAL}, any other
     * non-pre-commit code, an exception, or a null result/code is {@code UNKNOWN}. Only the
     * explicit pre-commit codes (returned before anything commits) are {@code REJECTED}.
     * Callers display a refund-complete message only on {@code CONFIRMED}.
     */
    static RefundOutcome refundOutcome(CurrencyService.PostingResult result, Throwable error) {
        if (error != null || result == null || result.errorCode() == null) {
            return RefundOutcome.UNKNOWN;
        }
        if (result.errorCode() == FuguErrorCode.OK) {
            return isCommittedOk(result) ? RefundOutcome.CONFIRMED : RefundOutcome.UNKNOWN;
        }
        return switch (result.errorCode()) {
            case VALIDATION_FAILED,
                    INVALID_ARGUMENT,
                    IDEMPOTENCY_CONFLICT,
                    QUEUE_FULL,
                    STALE_CONTROL_EPOCH -> RefundOutcome.REJECTED;
            default -> RefundOutcome.UNKNOWN;
        };
    }

    static String confirmedOrPendingRefundMessage(
            RefundOutcome outcome, String confirmedMessage, String pendingMessage) {
        return outcome == RefundOutcome.CONFIRMED ? confirmedMessage : pendingMessage;
    }

    static String generationFailureMessage(RefundOutcome outcome) {
        return confirmedOrPendingRefundMessage(
                outcome,
                "商品を生成できなかったため返金しました",
                "商品を生成できませんでした。返金は保留中です（結果確認後に案内します）");
    }

    static String potionGenerationFailureMessage(RefundOutcome outcome) {
        return confirmedOrPendingRefundMessage(
                outcome,
                "ポーションを生成できなかったため返金しました",
                "ポーションを生成できませんでした。返金は保留中です（結果確認後に案内します）");
    }

    static String cookingGenerationFailureMessage(RefundOutcome outcome) {
        return confirmedOrPendingRefundMessage(
                outcome,
                "調理器具を生成できなかったため返金しました",
                "調理器具を生成できませんでした。返金は保留中です（結果確認後に案内します）");
    }

    static String vanillaVillagerGoneMessage(RefundOutcome outcome) {
        return confirmedOrPendingRefundMessage(
                outcome, "失敗: 村人消失（返金しました）", "失敗: 村人消失（返金は保留中です）");
    }

    static String vanillaRecipeChangedMessage(RefundOutcome outcome) {
        return confirmedOrPendingRefundMessage(
                outcome,
                "失敗: 取引枠が変更されたため返金しました",
                "失敗: 取引枠が変更されたため返金は保留中です");
    }

    /**
     * Barter uncharged-rejection notice: the coin was provably never charged, but the consumed
     * materials are <em>not</em> claimed returned — they stay held unconfirmed for
     * reconciliation (受付318939f2), so the notice states only the 照合待ち hold.
     */
    static String barterRejectedUnchargedMessage(FuguErrorCode code) {
        if (code == FuguErrorCode.VALIDATION_FAILED) {
            return "失敗: 残高不足（材料の返却は照合待ちです）";
        }
        return "失敗: 決済失敗（材料の返却は照合待ちです）"
                + (code == null ? "" : " " + code.name());
    }

    /**
     * Barter villager-gone notice: the coin-refund outcome gates only the coin clause; the
     * material clause always states the unconfirmed 照合待ち hold and never claims the
     * materials were returned/received (受付318939f2: coin outcome and material obligation
     * are separate records, and the order cannot terminate while materials are unconfirmed).
     */
    static String barterVillagerGoneMessage(RefundOutcome outcome) {
        return confirmedOrPendingRefundMessage(
                outcome,
                "失敗: 村人消失（コインは返金しました。材料の返却は照合待ちです）",
                "失敗: 村人消失（コイン返金は保留中です。材料の返却は照合待ちです）");
    }

    /** Recipe-changed counterpart of {@link #barterVillagerGoneMessage}: same separation. */
    static String barterRecipeChangedMessage(RefundOutcome outcome) {
        return confirmedOrPendingRefundMessage(
                outcome,
                "失敗: 取引枠が変更されたためコインは返金しました。材料の返却は照合待ちです",
                "失敗: 取引枠が変更されたためコイン返金は保留中です。材料の返却は照合待ちです");
    }

    static String refundIdempotencyKey(String chargeIdempotencyKey, int remainingFromIndex) {
        if (chargeIdempotencyKey == null || chargeIdempotencyKey.isBlank()) {
            return "villager-refund-" + UUID.randomUUID();
        }
        return chargeIdempotencyKey + "-refund-" + remainingFromIndex;
    }

    /**
     * Companion quantity-buy partial refund amount: the undelivered remainder
     * ({@code qty - deliveredCount} units) at the unit price. Its journal/posting key is always
     * the {@code PREPARED} fixed derived key {@code refundIdempotencyKey(chargeKey, 0)} — never a
     * per-index rebind — so the {@code REFUND_PENDING} row, the posting, and any later
     * reconciliation of this single refund obligation share one key/amount pair.
     */
    static long companionRemainingRefundMinor(long unitPriceMinor, int qty, int deliveredCount) {
        return unitPriceMinor * (long) (qty - deliveredCount);
    }

    /**
     * Journaled-refund sequencing core behind {@code refundWithConfirmationJournaled}: the
     * {@code REFUND_PENDING} durable record ({@code recordRefundPending}) commits first; only on
     * success do {@code afterRecorded} (reservation release / consumed-material hold) and then
     * {@code postRefund} (the refund posting) run, in that order. A failed or throwing record
     * step runs neither — nothing is released, returned, or posted, and the order stays held
     * ({@code false} for the caller to deliver {@code UNKNOWN}). A throwing {@code afterRecorded}
     * propagates with the pending record already committed and the posting not sent.
     */
    static boolean runRefundPendingSequence(
            Supplier<Boolean> recordRefundPending, Runnable afterRecorded, Runnable postRefund) {
        if (recordRefundPending == null || postRefund == null) {
            return false;
        }
        boolean recorded;
        try {
            recorded = Boolean.TRUE.equals(recordRefundPending.get());
        } catch (RuntimeException ex) {
            recorded = false;
        }
        if (!recorded) {
            return false;
        }
        if (afterRecorded != null) {
            afterRecorded.run();
        }
        postRefund.run();
        return true;
    }

    /**
     * Journaled compensation: the order transitions to {@code REFUND_PENDING} — bound to the
     * original charge key via its fixed derived refund key and the refund amount — and that
     * record commits <b>before</b> anything else happens, in the unified sequence
     * {@code REFUND_PENDING} record → {@code afterRefundPendingRecorded} (reservation release /
     * consumed-material hold) → refund posting (see {@link #runRefundPendingSequence}). The
     * caller callback receives {@code CONFIRMED} only when the posting confirmed, the separate
     * durable coin-refund confirmation recorded, <b>and</b> either the {@code REFUNDED} terminal
     * record committed (which unregisters the pending order) or that terminal was refused solely
     * by the still-held material obligation (the coin side is then confirmed while the order
     * itself stays a non-terminal hold — see {@link
     * #effectiveRefundOutcomeAfterCoinConfirmation});
     * {@code REJECTED}/{@code UNKNOWN} postings, a failed {@code REFUND_PENDING} record
     * (nothing is released, returned, or posted then), a failed coin-confirmation record, or any
     * other failed terminal record deliver a non-confirmed outcome and keep the order pending,
     * so no caller can treat a callback or held notice alone as completion. No automatic retry:
     * a later reconciliation must reuse the same derived refund key. For a barter order whose
     * materials are held unconfirmed, the {@code REFUNDED} terminal record is refused by the
     * journal material guard, so the coin confirmation is reported as confirmed without
     * discharging the material hold — the restored pending order after a restart is never
     * re-posted automatically (startup restore only registers it as blocking).
     */
    private void refundWithConfirmationJournaled(
            UUID playerId,
            String journalOrderId,
            long refundMinor,
            String postingReason,
            String refundKey,
            Consumer<RefundOutcome> onDone) {
        refundWithConfirmationJournaled(
                playerId,
                journalOrderId,
                refundMinor,
                postingReason,
                refundKey,
                null,
                onDone,
                false);
    }

    private void refundWithConfirmationJournaled(
            UUID playerId,
            String journalOrderId,
            long refundMinor,
            String postingReason,
            String refundKey,
            Runnable afterRefundPendingRecorded,
            Consumer<RefundOutcome> onDone) {
        refundWithConfirmationJournaled(
                playerId,
                journalOrderId,
                refundMinor,
                postingReason,
                refundKey,
                afterRefundPendingRecorded,
                onDone,
                false);
    }

    /**
     * Journaled refund with completion-safety separation (Patrol B P1-1): when {@code
     * offMainCompletionSafe} is false (every player-facing path), a main-thread scheduling
     * failure still never runs the Bukkit-touching callback off-main. Reconciliation passes
     * true because its callback only completes a future / reads the journal, so a scheduling
     * failure delivers {@code UNKNOWN} off-main and the reconcile future always completes.
     */
    private void refundWithConfirmationJournaled(
            UUID playerId,
            String journalOrderId,
            long refundMinor,
            String postingReason,
            String refundKey,
            Runnable afterRefundPendingRecorded,
            Consumer<RefundOutcome> onDone,
            boolean offMainCompletionSafe) {
        Consumer<RefundOutcome> callback = onDone == null ? outcome -> {} : onDone;
        if (journalOrderId == null || refundKey == null || refundKey.isBlank()) {
            deliverRefundOutcome(callback, RefundOutcome.UNKNOWN);
            return;
        }
        boolean proceeded;
        try {
            proceeded =
                    runRefundPendingSequence(
                            () ->
                                    transitionPurchaseOrder(
                                            journalOrderId,
                                            VillagerPurchaseJournal.State.REFUND_PENDING,
                                            refundKey,
                                            refundMinor,
                                            postingReason),
                            afterRefundPendingRecorded,
                            () ->
                                    refundWithConfirmationInternal(
                                            playerId,
                                            refundMinor,
                                            postingReason,
                                            refundKey,
                                            outcome -> {
                                                RefundOutcome effective = outcome;
                                                if (outcome == RefundOutcome.CONFIRMED) {
                                                    // Separate durable states: record the coin
                                                    // confirmation first (owner + fixed key/amount). Only
                                                    // then try the REFUNDED terminal. A coin
                                                    // confirmation that cannot be recorded (failure,
                                                    // COMMIT unknown, key/amount mismatch) stays
                                                    // UNKNOWN with the pending order held.
                                                    boolean coinRecorded =
                                                            markPurchaseCoinRefundConfirmed(
                                                                    playerId,
                                                                    journalOrderId,
                                                                    refundKey,
                                                                    refundMinor);
                                                    if (!coinRecorded) {
                                                        effective = RefundOutcome.UNKNOWN;
                                                        try {
                                                            plugin.getLogger()
                                                                    .warning(
                                                                            "coin refund confirmation record failed"
                                                                                    + " outcome=UNKNOWN; held pending");
                                                        } catch (RuntimeException ignored) {
                                                            // The hold stands regardless of logging.
                                                        }
                                                    } else {
                                                        boolean terminalRecorded =
                                                                transitionPurchaseOrder(
                                                                        journalOrderId,
                                                                        VillagerPurchaseJournal.State.REFUNDED,
                                                                        null,
                                                                        null,
                                                                        "refund_confirmed");
                                                        VillagerPurchaseJournal.OrderRecord current =
                                                                null;
                                                        boolean blockedByMaterial = false;
                                                        if (!terminalRecorded) {
                                                            if (isChargeSendAllowed(
                                                                    journal, journalUnavailable)) {
                                                                try {
                                                                    current =
                                                                            journal.findById(
                                                                                            journalOrderId)
                                                                                    .orElse(null);
                                                                } catch (RuntimeException ignored) {
                                                                    current = null;
                                                                }
                                                            }
                                                            if (current == null) {
                                                                current =
                                                                        pendingPurchaseOrder(
                                                                                        journalOrderId)
                                                                                .orElse(null);
                                                            }
                                                            blockedByMaterial =
                                                                    current != null
                                                                            && current.blocksTerminalTransition();
                                                        }
                                                        effective =
                                                                effectiveRefundOutcomeAfterCoinConfirmation(
                                                                        true,
                                                                        terminalRecorded,
                                                                        blockedByMaterial);
                                                        if (effective == RefundOutcome.UNKNOWN) {
                                                            try {
                                                                plugin.getLogger()
                                                                        .warning(
                                                                                "refund confirmed but REFUNDED journal record"
                                                                                        + " failed reason="
                                                                                        + postingReason
                                                                                        + " outcome=UNKNOWN; held pending");
                                                            } catch (RuntimeException ignored) {
                                                                // The hold stands regardless of logging.
                                                            }
                                                        }
                                                    }
                                                }
                                                deliverRefundOutcome(callback, effective);
                                            },
                                            offMainCompletionSafe));
        } catch (RuntimeException ex) {
            // The release/hold step (or the posting dispatch) failed after REFUND_PENDING
            // committed: post nothing further and keep the durable pending order held.
            try {
                plugin.getLogger()
                        .warning(
                                "refund pending recorded but follow-up failed reason="
                                        + postingReason
                                        + " outcome=UNKNOWN; refund not posted; held pending");
            } catch (RuntimeException ignored) {
                // The hold stands regardless of logging.
            }
            deliverRefundOutcome(callback, RefundOutcome.UNKNOWN);
            return;
        }
        if (!proceeded) {
            try {
                plugin.getLogger()
                        .warning(
                                "refund pending journal record failed reason="
                                        + postingReason
                                        + " outcome=UNKNOWN; refund not posted; reservations"
                                        + " and materials held");
            } catch (RuntimeException ignored) {
                // The hold stands regardless of logging.
            }
            deliverRefundOutcome(callback, RefundOutcome.UNKNOWN);
        }
    }

    /**
     * B-271 §8.2 compensation with confirmation: posts the refund once under a key derived from
     * the charge key and reports {@code CONFIRMED} only when the posting returns {@code OK}
     * with a {@code COMMITTED} status.
     * Economy unavailable, a rejected posting, a null/exceptional future, or a thrown post all
     * report {@code UNKNOWN}/{@code REJECTED} instead — callers show a pending notice then, never
     * "refunded", and never retry automatically (a retry must reuse the same derived key).
     */
    private void refundWithConfirmation(
            UUID playerId,
            long totalMinor,
            String reason,
            String idempotencyKey,
            Consumer<RefundOutcome> onDone) {
        refundWithConfirmationInternal(
                playerId, totalMinor, reason, idempotencyKey, onDone, false);
    }

    private void refundWithConfirmationInternal(
            UUID playerId,
            long totalMinor,
            String reason,
            String idempotencyKey,
            Consumer<RefundOutcome> onDone,
            boolean offMainCompletionSafe) {
        Consumer<RefundOutcome> callback = onDone == null ? outcome -> {} : onDone;
        if (totalMinor <= 0L) {
            deliverRefundOutcome(callback, RefundOutcome.CONFIRMED);
            return;
        }
        // B-309 test seam: an injected refund posting replaces the Core post entirely
        // (production leaves this null). Wire tracking still spans send-to-callback.
        RefundPostingFunction injectedPoster = refundPostingFunction;
        if (injectedPoster != null) {
            if (playerId != null) {
                beginWireCall(playerId);
            }
            CompletableFuture<CurrencyService.PostingResult> injectedFuture;
            try {
                injectedFuture =
                        injectedPoster.postRefund(playerId, totalMinor, idempotencyKey, reason);
            } catch (RuntimeException ex) {
                if (playerId != null) {
                    endWireCall(playerId);
                }
                deliverRefundOutcome(callback, RefundOutcome.UNKNOWN);
                return;
            }
            if (injectedFuture == null) {
                if (playerId != null) {
                    endWireCall(playerId);
                }
                deliverRefundOutcome(callback, RefundOutcome.UNKNOWN);
                return;
            }
            try {
                injectedFuture.whenComplete(
                        (res, err) -> {
                            RefundOutcome outcome = refundOutcome(res, err);
                            AtomicBoolean wireEnded = new AtomicBoolean(false);
                            Runnable endWireOnce =
                                    () -> {
                                        if (playerId != null
                                                && wireEnded.compareAndSet(false, true)) {
                                            endWireCall(playerId);
                                        }
                                    };
                            Runnable deliver =
                                    () -> {
                                        try {
                                            deliverRefundOutcome(callback, outcome);
                                        } finally {
                                            endWireOnce.run();
                                        }
                                    };
                            boolean scheduled =
                                    deliverOnMainOrPending(
                                            mainThreadScheduler(),
                                            deliver,
                                            scheduleEx -> {
                                                endWireOnce.run();
                                                try {
                                                    plugin.getLogger()
                                                            .log(
                                                                    Level.WARNING,
                                                                    "refund callback delivery"
                                                                            + " pending reason="
                                                                            + reason
                                                                            + " outcome="
                                                                            + outcome.name()
                                                                            + " cause="
                                                                            + scheduleEx
                                                                                    .getClass()
                                                                                    .getSimpleName());
                                                } catch (RuntimeException ignored) {
                                                    // Logging is best-effort only.
                                                }
                                            });
                            if (!scheduled && offMainCompletionSafe) {
                                // Completion-only callers (reconciliation) must never hang:
                                // complete with UNKNOWN off-main. Player-facing callbacks are
                                // not invoked on this thread (flag separation above).
                                deliverRefundOutcome(callback, RefundOutcome.UNKNOWN);
                            }
                        });
            } catch (RuntimeException registrationEx) {
                if (playerId != null) {
                    endWireCall(playerId);
                }
                deliverRefundOutcome(callback, RefundOutcome.UNKNOWN);
            }
            return;
        }
        if (playerId != null) {
            beginWireCall(playerId);
        }
        Optional<ActiveEco> eco = economy();
        if (eco.isEmpty()) {
            plugin.getLogger()
                    .warning("refund not confirmed reason=" + reason + " outcome=UNKNOWN");
            if (playerId != null) {
                endWireCall(playerId);
            }
            deliverRefundOutcome(callback, RefundOutcome.UNKNOWN);
            return;
        }
        CompletableFuture<CurrencyService.PostingResult> future;
        try {
            future =
                    eco.get()
                            .currency()
                            .postSourceRewardAsync(
                                    new CurrencyService.PostingRequest(
                                            new IdempotencyKey(idempotencyKey),
                                            new PlayerId(playerId.toString()),
                                            UNUSED_SINK,
                                            Money.ofMinor(currencyId, totalMinor),
                                            eco.get().ctx(),
                                            reason));
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "refund not confirmed reason="
                                    + reason
                                    + " outcome=UNKNOWN cause="
                                    + ex.getClass().getSimpleName());
            if (playerId != null) {
                endWireCall(playerId);
            }
            deliverRefundOutcome(callback, RefundOutcome.UNKNOWN);
            return;
        }
        if (future == null) {
            plugin.getLogger()
                    .warning("refund not confirmed reason=" + reason + " outcome=UNKNOWN");
            if (playerId != null) {
                endWireCall(playerId);
            }
            deliverRefundOutcome(callback, RefundOutcome.UNKNOWN);
            return;
        }
        try {
            future.whenComplete(
                    (res, err) -> {
                        RefundOutcome outcome = refundOutcome(res, err);
                        String outcomeCode =
                                res == null || res.errorCode() == null
                                        ? "null"
                                        : res.errorCode().name();
                        AtomicBoolean wireEnded = new AtomicBoolean(false);
                        Runnable endWireOnce =
                                () -> {
                                    if (playerId != null
                                            && wireEnded.compareAndSet(false, true)) {
                                        endWireCall(playerId);
                                    }
                                };
                        Runnable deliver =
                                () -> {
                                    try {
                                        if (outcome != RefundOutcome.CONFIRMED) {
                                            plugin.getLogger()
                                                    .warning(
                                                            "refund not confirmed reason="
                                                                    + reason
                                                                    + " outcome="
                                                                    + outcome.name()
                                                                    + " code="
                                                                    + outcomeCode);
                                        }
                                        deliverRefundOutcome(callback, outcome);
                                    } finally {
                                        endWireOnce.run();
                                    }
                                };
                        // B-271 P2 + Patrol B P1-1: never run deliver (and with it the
                        // caller callback, which touches Bukkit/player state) on this
                        // completion thread. If the main-thread hop cannot be scheduled,
                        // the fallback ends the wire count and logs; completion-only
                        // callers (reconciliation, offMainCompletionSafe) then receive an
                        // off-main-safe UNKNOWN so their future always completes, while
                        // player-facing callbacks still run only via the scheduled deliver.
                        boolean scheduled =
                                deliverOnMainOrPending(
                                        mainThreadScheduler(),
                                        deliver,
                                        scheduleEx -> {
                                            endWireOnce.run();
                                            plugin.getLogger()
                                                    .log(
                                                            Level.WARNING,
                                                            "refund callback delivery pending reason="
                                                                    + reason
                                                                    + " outcome="
                                                                    + outcome.name()
                                                                    + " code="
                                                            + outcomeCode
                                                            + " cause="
                                                            + scheduleEx.getClass()
                                                                    .getSimpleName());
                                        });
                        if (!scheduled && offMainCompletionSafe) {
                            deliverRefundOutcome(callback, RefundOutcome.UNKNOWN);
                        }
                    });
        } catch (RuntimeException registrationEx) {
            plugin.getLogger()
                    .warning(
                            "refund not confirmed reason="
                                    + reason
                                    + " outcome=UNKNOWN cause="
                                    + registrationEx.getClass().getSimpleName());
            if (playerId != null) {
                endWireCall(playerId);
            }
            deliverRefundOutcome(callback, RefundOutcome.UNKNOWN);
        }
    }

    /**
     * Delivers a refund outcome to the caller callback without letting a throwing callback
     * propagate into purchase handling (whose {@code finally} blocks own the in-flight guard).
     * The pending-refund notice is best-effort; the refund state itself is unchanged.
     */
    private void deliverRefundOutcome(Consumer<RefundOutcome> callback, RefundOutcome outcome) {
        try {
            callback.accept(outcome);
        } catch (RuntimeException ex) {
            try {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "refund callback failed outcome=" + outcome.name(),
                                ex);
            } catch (RuntimeException ignored) {
                // Logging is best-effort only.
            }
        }
    }

    public record CompanionBuyResult(boolean ok, String message, String itemName, long priceMinor) {}

    public long playerBalanceMinor(Player player) {
        if (player == null) {
            return 0L;
        }
        Optional<ActiveEco> eco = economy();
        if (eco.isEmpty()) {
            return 0L;
        }
        try {
            CurrencyService.BalanceResult res =
                    eco.get()
                            .currency()
                            .getBalance(
                                    new CurrencyService.BalanceRequest(
                                            new PlayerId(player.getUniqueId().toString()),
                                            currencyId,
                                            eco.get().ctx()));
            if (res != null && res.errorCode() == FuguErrorCode.OK && res.balance().isPresent()) {
                return res.balance().get().amountMinor();
            }
        } catch (RuntimeException ignored) {
            // fall through
        }
        return 0L;
    }

    public void tryCompanionBuy(
            Player player,
            TraderDefinition def,
            int index,
            int quantity,
            Consumer<CompanionBuyResult> onDone) {
        // B-271 P2: every notification from this method goes through the exactly-once,
        // exception-swallowing notifier, so a throwing onDone can neither double-notify
        // (e.g. held notice, then an outer catch re-notifying at price 0) nor propagate
        // into dispatch/catch handling that must keep the purchase held.
        OnceNotifier<CompanionBuyResult> buyNotifier = new OnceNotifier<>(onDone);
        Consumer<CompanionBuyResult> notifyOnDone = buyNotifier::accept;
        // Purchase acceptance is stopped before in-flight marking, product resolution, or any
        // reservation/charge/delivery: the fixed gate notice goes out through the exactly-once
        // notifier (no exception ever leaks), even for a null/invalid trader definition.
        if (isAcceptanceStopped()) {
            String gateMessage = PURCHASE_ACCEPTANCE_STOPPED_MESSAGE;
            if (player != null) {
                try {
                    gateMessage = purchaseAcceptanceStoppedMessageForPlayer(player.getUniqueId());
                } catch (RuntimeException ignored) {
                    gateMessage = PURCHASE_ACCEPTANCE_STOPPED_MESSAGE;
                }
            }
            buyNotifier.deliver(new CompanionBuyResult(false, gateMessage, "", 0L));
            return;
        }
        // B-309: while acceptance is open, a held order blocks new purchases with the
        // claim/reconcile guidance (no in-flight slot, no resolution, no reservation).
        if (player != null) {
            UUID pendingPlayerUuid = null;
            try {
                pendingPlayerUuid = player.getUniqueId();
            } catch (RuntimeException ignored) {
                pendingPlayerUuid = null;
            }
            if (pendingPlayerUuid != null
                    && !isWireCallActive(pendingPlayerUuid)
                    && hasPendingPurchase(pendingPlayerUuid)) {
                buyNotifier.deliver(
                        new CompanionBuyResult(
                                false,
                                pendingPurchaseGuidanceForPlayer(pendingPlayerUuid),
                                "",
                                0L));
                return;
            }
        }
        if (player == null || def == null) {
            buyNotifier.deliver(new CompanionBuyResult(false, "トレーダーが無効です", "", 0L));
            return;
        }
        int qty = Math.max(1, Math.min(16, quantity));
        List<TraderItem> items = def.items();
        List<String> potions =
                def.includeFuguPotions() && PotionSoftDep.available()
                        ? PotionSoftDep.pricedKinds()
                        : List.of();
        // Dedup: utensils supplied by the registry are represented once as equipment entries
        // (handled by itemKey in ShopCompanionBridge), never in this legacy cooking section.
        TraderEquipmentRegistry registry = plugin.equipmentRegistry();
        List<String> cooking =
                TraderEquipmentRegistry.displayedCookingUtensils(
                        def.includeFuguCooking(),
                        CookingSoftDep.available(),
                        CookingSoftDep.available() ? CookingSoftDep.utensilIds() : List.of(),
                        registry == null ? List.of() : registry.offersForTrader(def.id()));
        if (index < 0 || index >= items.size() + potions.size() + cooking.size()) {
            if (onDone != null) {
                notifyOnDone.accept(new CompanionBuyResult(false, "商品が見つかりません", "", 0L));
            }
            return;
        }
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            if (onDone != null) {
                notifyOnDone.accept(new CompanionBuyResult(false, "購入処理中です…", "", 0L));
            }
            return;
        }
        boolean async = false;
        boolean dispatchReached = false;
        String journalOrderId = null;
        String period = TraderRestockService.dayKey(Instant.now());
        boolean isPotion = index >= items.size() && index < items.size() + potions.size();
        boolean isCooking = index >= items.size() + potions.size();
        TraderItem fixedItem = (isPotion || isCooking) ? null : items.get(index);
        String potionKindId = isPotion ? potions.get(index - items.size()) : null;
        String cookingUtensilId =
                isCooking ? cooking.get(index - items.size() - potions.size()) : null;
        String itemKey =
                isPotion
                        ? TraderPotionRules.itemKey(potionKindId)
                        : isCooking
                                ? TraderCookingRules.itemKey(cookingUtensilId)
                                : fixedItem.key();
        String itemName =
                isPotion
                        ? PotionSoftDep.displayName(potionKindId)
                        : isCooking
                                ? CookingSoftDep.displayName(cookingUtensilId)
                                : (fixedItem.isBag()
                                        ? "バックパック[" + fixedItem.normalizedBagRarity() + "]"
                                        : fixedItem.material().name());
        int reservedGlobal = 0;
        int reservedPlayer = 0;
        // Hoisted so the outer catch's held notice can keep the computed total price
        // instead of overwriting it with 0 (dispatch is only reached after this is set).
        long companionTotalPrice = 0L;
        try {
            long unitPrice;
            int tier = plugin.traders().tier(player, def.id());
            boolean basic;
            int maxStock;
            ItemStack fitProbe;
            if (isPotion) {
                unitPrice = plugin.traders().quoteFuguPotionMinor(player, def, potionKindId);
                if (unitPrice < 1L) {
                    finishBuy(notifyOnDone, false, "このポーションは現在購入できません", itemName, 0L);
                    return;
                }
                basic = TraderPotionRules.DEFAULT_BASIC;
                maxStock = TraderPotionRules.DEFAULT_STOCK;
                fitProbe = PotionSoftDep.create(potionKindId, 1);
                if (fitProbe == null) {
                    finishBuy(notifyOnDone, false, "このポーションは購入できません", itemName, 0L);
                    return;
                }
            } else if (isCooking) {
                // Fixed list price only: no tier discount, no AI haggle discount (0% by design).
                unitPrice = plugin.traders().quoteFuguCookingMinor(player, def, cookingUtensilId);
                if (unitPrice < 1L) {
                    finishBuy(notifyOnDone, false, "この調理器具は現在購入できません", itemName, 0L);
                    return;
                }
                basic = TraderCookingRules.DEFAULT_BASIC;
                maxStock = TraderCookingRules.DEFAULT_STOCK;
                fitProbe = CookingSoftDep.createUtensil(cookingUtensilId);
                if (fitProbe == null) {
                    finishBuy(notifyOnDone, false, "この調理器具は購入できません", itemName, 0L);
                    return;
                }
            } else {
                if (fixedItem.isBag() && !BagSoftDep.available()) {
                    finishBuy(notifyOnDone, false, "バックパック機能が有効ではありません", itemName, 0L);
                    return;
                }
                // B-271 §8.2: same preflight for the quantity/companion path, before any
                // stock/purchase reservation or charge below.
                if (fixedItem.isBag() && !BagSoftDep.isLedgerWritable()) {
                    finishBuy(
                            notifyOnDone,
                            false,
                            "バックパック台帳が書込不可のため購入できません",
                            itemName,
                            0L);
                    return;
                }
                Optional<TraderCatalog.TraderQuote> quoted =
                        plugin.traders().quoteFixed(player, def, fixedItem);
                if (quoted.isEmpty()) {
                    finishBuy(notifyOnDone, false, "この商品は現在購入できません（未解放または価格未設定）", itemName, 0L);
                    return;
                }
                unitPrice = quoted.get().amountMinor();
                basic = fixedItem.basic();
                maxStock = Math.max(1, fixedItem.stock());
                fitProbe = fixedItem.isBag() ? new ItemStack(Material.BUNDLE, 1) : fixedItem.createStack();
            }
            if (!InventoryFit.canFit(player.getInventory(), fitProbe, qty)) {
                finishBuy(notifyOnDone, false, "インベントリに空きがありません", itemName, 0L);
                return;
            }
            if (isCooking && CookingSoftDep.isEquipmentUtensil(cookingUtensilId)) {
                if (qty != 1) {
                    finishBuy(notifyOnDone, false, "設備は1個ずつ購入してください", itemName, 0L);
                    return;
                }
                async =
                        buyEquipmentCompanion(
                                player,
                                def,
                                "fugu-cooking",
                                CookingSoftDep.equipmentStableKey(cookingUtensilId),
                                itemName,
                                notifyOnDone);
                return;
            }
            Optional<ActiveEco> eco = economy();
            if (eco.isEmpty()) {
                finishBuy(notifyOnDone, false, "経済が ACTIVE ではありません", itemName, 0L);
                return;
            }
            int playerLimit = plugin.traders().purchaseLimit(tier, basic);
            for (int i = 0; i < qty; i++) {
                if (!plugin.traders().tryReserveGlobalStock(def.id(), itemKey, period, maxStock)) {
                    rollbackReservations(player, def.id(), itemKey, period, reservedGlobal, reservedPlayer);
                    finishBuy(
                            notifyOnDone,
                            false,
                            reservedGlobal == 0
                                    ? "売り切れ — restock 待ち（在庫 0/" + maxStock + "）"
                                    : "全体在庫が足りません",
                            itemName,
                            0L);
                    return;
                }
                reservedGlobal++;
                if (!plugin.traders().tryRecordPurchase(player, def.id(), itemKey, period, playerLimit)) {
                    rollbackReservations(player, def.id(), itemKey, period, reservedGlobal, reservedPlayer);
                    int bought = plugin.traders().purchased(player, def.id(), itemKey, period);
                    finishBuy(
                            notifyOnDone,
                            false,
                            "本日の購入上限に達しました（" + bought + "/" + playerLimit + "）",
                            itemName,
                            0L);
                    return;
                }
                reservedPlayer++;
            }
            long totalPrice;
            try {
                totalPrice = Math.multiplyExact(unitPrice, (long) qty);
                companionTotalPrice = totalPrice;
            } catch (ArithmeticException ex) {
                rollbackReservations(player, def.id(), itemKey, period, reservedGlobal, reservedPlayer);
                finishBuy(notifyOnDone, false, "価格計算が上限を超えました", itemName, 0L);
                return;
            }
            String idem =
                    "trader-companion-buy-"
                            + def.id()
                            + "-"
                            + player.getUniqueId()
                            + "-"
                            + index
                            + "-"
                            + System.currentTimeMillis()
                            + "-"
                            + UUID.randomUUID();
            int finalReservedGlobal = reservedGlobal;
            int finalReservedPlayer = reservedPlayer;
            boolean[] refundPendingHolder = {false};
            boolean[] chargeUnknownHolder = {false};
            CurrencyService.PostingRequest chargeRequest =
                    new CurrencyService.PostingRequest(
                            new IdempotencyKey(idem),
                            new PlayerId(player.getUniqueId().toString()),
                            UNUSED_SINK,
                            Money.ofMinor(currencyId, totalPrice),
                            eco.get().ctx(),
                            "trader_buy");
            // Request fully built: failures above are provably pre-send. PREPARED commits
            // before sending; on failure nothing was sent and reservations roll back safely.
            journalOrderId =
                    preparePurchaseOrder(
                            player.getUniqueId(),
                            "companion",
                            def.id() + ":" + itemKey + ":qty=" + qty,
                            totalPrice,
                            idem);
            if (journalOrderId == null) {
                rollbackReservations(
                        player, def.id(), itemKey, period, reservedGlobal, reservedPlayer);
                finishBuy(notifyOnDone, false, "購入処理に失敗しました", itemName, 0L);
                return;
            }
            final String companionOrderId = journalOrderId;
            // From here the postSinkChargeAsync call is reached, so any dispatch failure is
            // UNKNOWN-held on the durable PREPARED order: reservations are NOT rolled back
            // and nothing is refunded or granted (see chargeDispatchDecision).
            dispatchReached = true;
            async = true;
            // Shared dispatch skeleton: any failure once postSinkChargeAsync is reached is
            // UNKNOWN-held via buyNotifier (exactly once, never throws, price kept);
            // see dispatchChargeAsync.
            dispatchChargeTracked(
                    player.getUniqueId(),
                    () -> eco.get().currency().postSinkChargeAsync(chargeRequest),
                    mainThreadScheduler(),
                    (result, error) -> {
                        try {
                            ChargeOutcome charge =
                                    chargeOutcome(result, error);
                            if (charge == ChargeOutcome.UNKNOWN) {
                                // Held: reservations stay counted
                                // and inFlight stays set below, so
                                // no re-buy (and no re-charge) can
                                // start on unknown evidence.
                                logChargeOutcomeUnknown(companionOrderId, error);
                                chargeUnknownHolder[0] = true;
                                finishBuy(
                                        notifyOnDone,
                                        false,
                                        CHARGE_UNKNOWN_MESSAGE,
                                        itemName,
                                        totalPrice);
                                return;
                            }
                            if (
                                    charge
                                            == ChargeOutcome
                                                    .REJECTED_UNCHARGED) {
                                if (!markPurchaseRejected(
                                        companionOrderId, result.errorCode())) {
                                    chargeUnknownHolder[0] = true;
                                    finishBuy(
                                            notifyOnDone,
                                            false,
                                            CHARGE_UNKNOWN_MESSAGE,
                                            itemName,
                                            totalPrice);
                                    return;
                                }
                                rollbackReservations(
                                        player,
                                        def.id(),
                                        itemKey,
                                        period,
                                        finalReservedGlobal,
                                        finalReservedPlayer);
                                FuguErrorCode code = result.errorCode();
                                String msg =
                                        code == FuguErrorCode.VALIDATION_FAILED
                                                ? "残高が足りません"
                                                : "購入できません: " + code.name();
                                finishBuy(notifyOnDone, false, msg, itemName, totalPrice);
                                return;
                            }
                            if (!markPurchaseChargeConfirmed(companionOrderId)) {
                                chargeUnknownHolder[0] = true;
                                finishBuy(
                                        notifyOnDone,
                                        false,
                                        CHARGE_UNKNOWN_MESSAGE,
                                        itemName,
                                        totalPrice);
                                return;
                            }
                            // B-309: offline goods are held for /shop claim by
                            // attemptImmediateDeliveryOrHold below (never a ground drop).
                            // B-309: generate every stack before touching the inventory, so a
                            // mid-loop generation failure refunds in full with nothing granted
                            // (no partial delivery). Trade-log rows are only recorded after the
                            // COMPLETED record commits (see below).
                            java.util.List<ItemStack> generated = new ArrayList<>();
                            for (int i = 0; i < qty; i++) {
                                ItemStack give =
                                        isPotion
                                                ? PotionSoftDep.create(potionKindId, 1)
                                                : isCooking
                                                        ? CookingSoftDep.createUtensil(cookingUtensilId)
                                                        : (fixedItem.isBag()
                                                        ? BagSoftDep.createEmptyBag(
                                                                fixedItem.normalizedBagRarity())
                                                        : fixedItem.createStack());
                                if (give == null) {
                                    // Nothing has been granted yet (every stack is generated
                                    // before any delivery), so the full total refunds under
                                    // the PREPARED fixed derived key (index 0) and every
                                    // reservation rolls back. Never rebind to a per-index key.
                                    refundPendingHolder[0] = true;
                                    refundWithConfirmationJournaled(
                                            player.getUniqueId(),
                                            companionOrderId,
                                            totalPrice,
                                            "trader_buy_refund",
                                            refundIdempotencyKey(idem, 0),
                                            () ->
                                                    rollbackReservations(
                                                            player,
                                                            def.id(),
                                                            itemKey,
                                                            period,
                                                            finalReservedGlobal,
                                                            finalReservedPlayer),
                                            outcome -> {
                                                try {
                                                    finishBuy(
                                                            notifyOnDone,
                                                            false,
                                                            generationFailureMessage(outcome),
                                                            itemName,
                                                            totalPrice);
                                                } finally {
                                                    releaseInFlight(player.getUniqueId());
                                                }
                                            });
                                    return;
                                }
                                if (!isPotion
                                        && !isCooking
                                        && !fixedItem.isBag()
                                        && fixedItem.enchantment() != null) {
                                    give = TraderEnchantments.stampTraderBought(give);
                                }
                                generated.add(give);
                            }
                            java.util.List<ItemStack> deliveredForTradeLog = new ArrayList<>();
                            if (!isPotion && !isCooking && shouldRecordBuyTradeLog(fixedItem)) {
                                deliveredForTradeLog.addAll(generated);
                            }
                            ImmediateDeliveryOutcome deliveryOutcome =
                                    attemptImmediateDeliveryOrHold(
                                            player, companionOrderId, generated);
                            if (deliveryOutcome == ImmediateDeliveryOutcome.HELD_FOR_CLAIM) {
                                chargeUnknownHolder[0] = true;
                                finishBuy(
                                        notifyOnDone,
                                        false,
                                        DELIVERY_HELD_FOR_CLAIM_MESSAGE,
                                        itemName,
                                        totalPrice);
                                return;
                            }
                            if (deliveryOutcome != ImmediateDeliveryOutcome.DELIVERED_SAVED) {
                                chargeUnknownHolder[0] = true;
                                finishBuy(
                                        notifyOnDone,
                                        false,
                                        deliveryOutcome
                                                        == ImmediateDeliveryOutcome
                                                                .DELIVERED_PENDING
                                                ? DELIVERED_PENDING_MESSAGE
                                                : CHARGE_UNKNOWN_MESSAGE,
                                        itemName,
                                        totalPrice);
                                return;
                            }
                            // Delivered-pending -> COMPLETED -> success side effects only (see
                            // runDeliveredCompletionSequence): on any failed record no trade
                            // log, reputation, daily progress, sound, or success response runs,
                            // finishBuy reports failure with only the delivered-pending notice,
                            // and the holder keeps in-flight set (no re-delivery/refund).
                            boolean completedRecorded =
                                    runDeliveredCompletionSequence(
                                            () -> markPurchaseDeliveredPending(companionOrderId),
                                            () -> markPurchaseCompleted(companionOrderId),
                                            () -> {
                                                for (ItemStack delivered : deliveredForTradeLog) {
                                                    VillagerTradeLogDecision.afterCapture(
                                                                    true,
                                                                    VillagerPricing.targetId(
                                                                            delivered),
                                                                    delivered.getAmount(),
                                                                    unitPrice)
                                                            .ifPresent(
                                                                    row ->
                                                                            ItemTradeLogHook.record(
                                                                                    plugin, row));
                                                }
                                                plugin.traders().addReputation(player, def.id(), qty);
                                                recordDailyProgress(player, totalPrice);
                                                player.playSound(
                                                        player.getLocation(),
                                                        Sound.ENTITY_EXPERIENCE_ORB_PICKUP,
                                                        0.6f,
                                                        1.2f);
                                                String okMsg =
                                                        "購入完了 "
                                                                + itemName
                                                                + (qty > 1 ? " ×" + qty : "")
                                                                + " -"
                                                                + pricing.formatMajor(totalPrice)
                                                                + " ふぐコイン";
                                                try {
                                                    AdventureGuideSignals.markStep(
                                                            player, AdventureGuideSteps.CH5_SHOP);
                                                } catch (Throwable ignored) {
                                                    // guide is optional; never affect the primary action
                                                }
                                                finishBuy(notifyOnDone, true, okMsg, itemName, totalPrice);
                                            });
                            if (!completedRecorded) {
                                chargeUnknownHolder[0] = true;
                                finishBuy(
                                        notifyOnDone,
                                        false,
                                        DELIVERED_PENDING_MESSAGE,
                                        itemName,
                                        totalPrice);
                            }
                        } finally {
                            if (!refundPendingHolder[0] && !chargeUnknownHolder[0]) {
                                // A still-pending journal order keeps the guard set.
                                releaseInFlight(player.getUniqueId());
                            }
                        }
                    },
                    dispatchEx ->
                            holdCompanionChargeDispatchUnknown(
                                    buyNotifier,
                                    itemName,
                                    totalPrice,
                                    dispatchEx,
                                    companionOrderId));
        } catch (RuntimeException ex) {
            if (chargeDispatchDecision(dispatchReached || isJournalCommitUnknown(ex), true)
                    == ChargeDispatchDecision.HOLD_UNKNOWN) {
                // buyNotifier drops this if a held notice already fired, and the hoisted
                // total price avoids overwriting it with 0; it never throws either.
                holdCompanionChargeDispatchUnknown(
                        buyNotifier, itemName, companionTotalPrice, ex, journalOrderId);
            } else {
                async = false;
                rollbackReservations(player, def.id(), itemKey, period, reservedGlobal, reservedPlayer);
                plugin.getLogger().log(Level.WARNING, "companion buy failed", ex);
                finishBuy(notifyOnDone, false, "購入処理に失敗しました", itemName, 0L);
            }
        } finally {
            if (!async) {
                releaseInFlight(player.getUniqueId());
            }
        }
    }

    private void rollbackReservations(
            Player player, String traderId, String itemKey, String period, int globalCount, int playerCount) {
        for (int i = 0; i < playerCount; i++) {
            plugin.traders().releasePurchase(player, traderId, itemKey, period);
        }
        for (int i = 0; i < globalCount; i++) {
            plugin.traders().releaseGlobalStock(traderId, itemKey, period);
        }
    }

    static boolean shouldRecordBuyTradeLog(TraderItem item) {
        return item != null && !item.isBag() && item.enchantment() == null;
    }

    static boolean shouldRecordBuyTradeLog(VillagerPricing pricing, ItemStack result) {
        if (result == null || InventoryFit.isAir(result.getType())) {
            return false;
        }
        long bonus = pricing == null ? 0L : pricing.enchantBonusMinor(result, result.getAmount());
        return bonus <= 0L && TraderEnchantments.effectiveEnchants(result).isEmpty();
    }

    private static void finishBuy(
            Consumer<CompanionBuyResult> onDone, boolean ok, String msg, String itemName, long priceMinor) {
        if (onDone != null) {
            onDone.accept(new CompanionBuyResult(ok, msg, itemName, priceMinor));
        }
    }

    /**
     * Classic-GUI equipment purchase (B-238 aggregation): re-resolves the registry offer,
     * pre-checks price/inventory fit, then runs the coordinator two-step quote→commit→mail
     * flow at the fixed list price with quantity 1.
     */
    private void tryEquipmentOffer(
            Player player, TraderGuiHolder holder, VillagerTradeGui.OfferMeta offer) {
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            player.sendMessage("購入処理中です…");
            return;
        }
        boolean async = false;
        try {
            TraderDefinition def = plugin.traders().get(offer.traderId()).orElse(null);
            String stableKey = offer.itemKey();
            String providerId = offer.equipmentProviderId();
            TraderEquipmentRegistry registry = plugin.equipmentRegistry();
            var registryOffer =
                    def == null || registry == null || providerId == null
                            ? null
                            : registry.findOffer(providerId, stableKey).orElse(null);
            if (def == null
                    || stableKey == null
                    || !stableKey.startsWith("EQ:")
                    || providerId == null
                    || !providerId.equals(offer.source())
                    || registryOffer == null) {
                player.sendMessage("この設備は現在購入できません");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            if (offer.priceMinor() > 0L && offer.priceMinor() != registryOffer.priceMinor()) {
                player.sendMessage("価格が更新されました");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            Material probeMaterial = null;
            try {
                String rawMaterial = registryOffer.materialKey();
                int colon = rawMaterial == null ? -1 : rawMaterial.indexOf(':');
                String enumName =
                        (colon >= 0 ? rawMaterial.substring(colon + 1) : rawMaterial)
                                .toUpperCase(java.util.Locale.ROOT);
                probeMaterial = Material.matchMaterial(enumName);
            } catch (RuntimeException ignored) {
                probeMaterial = null;
            }
            ItemStack probe =
                    probeMaterial == null || probeMaterial.isAir()
                            ? null
                            : new ItemStack(probeMaterial);
            if (probe == null) {
                player.sendMessage("この設備は現在購入できません");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            if (!InventoryFit.canFit(player.getInventory(), probe)) {
                player.sendMessage("インベントリに空きがありません");
                return;
            }
            async =
                    buyEquipmentClassic(
                            player,
                            holder,
                            def,
                            providerId,
                            stableKey,
                            TraderEquipmentRegistry.equipmentDisplayName(stableKey),
                            offer.equipmentOptionArg() == null ? "" : offer.equipmentOptionArg());
        } catch (RuntimeException ex) {
            async = false;
            plugin.getLogger().log(Level.WARNING, "equipment purchase failed", ex);
            player.sendMessage("購入処理に失敗しました");
        } finally {
            if (!async) {
                releaseInFlight(player.getUniqueId());
            }
        }
    }

    /**
     * B-238 two-step equipment purchase for the classic GUI: durable quote, then commit with the
     * quote id as the stable client request id. Returns {@code true} when the async chain owns
     * the in-flight slot (the finish handler releases it on the main thread).
     */
    private boolean buyEquipmentClassic(
            Player player,
            TraderGuiHolder holder,
            TraderDefinition def,
            String providerId,
            String stableKey,
            String displayName,
            String optionArg) {
        // Defense in depth: this private coordinator route is only reached behind the
        // tryBuy gate, but it re-checks the stopped gate before any quote/commit. Returning
        // false lets the caller's finally release the in-flight slot.
        if (isAcceptanceStopped()) {
            String gateMessage = PURCHASE_ACCEPTANCE_STOPPED_MESSAGE;
            if (player != null) {
                try {
                    gateMessage = purchaseAcceptanceStoppedMessageForPlayer(player.getUniqueId());
                } catch (RuntimeException ignored) {
                    gateMessage = PURCHASE_ACCEPTANCE_STOPPED_MESSAGE;
                }
                try {
                    player.sendMessage(gateMessage);
                } catch (RuntimeException ignored) {
                    // The refusal stands regardless of notice delivery.
                }
            }
            if (holder != null && plugin != null) {
                try {
                    plugin.tradeGui().refresh(player, holder);
                } catch (RuntimeException ignored) {
                    // GUI refresh is cosmetic only; no purchase state changed.
                }
            }
            return false;
        }
        EquipmentOrderCoordinator coordinator = plugin.equipmentCoordinator();
        var ctxOpt = plugin.activeControlContext();
        var epochOpt = plugin.currentConnectionEpoch(player.getUniqueId());
        if (coordinator == null || ctxOpt.isEmpty() || epochOpt.isEmpty()) {
            player.sendMessage("この設備は現在購入できません");
            if (holder != null) {
                plugin.tradeGui().refresh(player, holder);
            }
            return false;
        }
        ControlContext ctx = ctxOpt.get();
        long connectionEpoch = epochOpt.getAsLong();
        UUID playerUuid = player.getUniqueId();
        java.util.concurrent.atomic.AtomicLong quotedPrice = new java.util.concurrent.atomic.AtomicLong();
        coordinator
                .createEquipmentQuoteAsync(
                        new TraderEquipmentService.EquipmentQuoteRequest(
                                playerUuid,
                                providerId,
                                stableKey,
                                optionArg == null ? "" : optionArg,
                                "classic",
                                connectionEpoch,
                                0L,
                                ctx))
                .thenCompose(
                        quote -> {
                            if (quote == null || !quote.ok()) {
                                return java.util.concurrent.CompletableFuture.completedFuture(
                                        TraderEquipmentService.EquipmentPurchaseResult.rejected(
                                                quote != null && quote.rejectReasonOrNull() != null
                                                        ? quote.rejectReasonOrNull()
                                                        : dev.fugu.api.trader.EquipmentRejectReason
                                                                .QUOTE_REQUIRED_OR_EXPIRED,
                                                "QUOTE_REJECTED"));
                            }
                            quotedPrice.set(quote.priceMinor());
                            return coordinator.commitEquipmentPurchaseAsync(
                                    new TraderEquipmentService.EquipmentPurchaseRequest(
                                            playerUuid,
                                            quote.quoteIdOrNull(),
                                            quote.quoteIdOrNull(),
                                            optionArg == null ? "" : optionArg,
                                            "classic",
                                            quote.priceMinor(),
                                            quote.catalogGeneration(),
                                            quote.viewEpoch(),
                                            connectionEpoch,
                                            ctx));
                        })
                .whenComplete(
                        (result, error) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    try {
                                                        if (error == null
                                                                && result != null
                                                                && result.ok()) {
                                                            if (player.isOnline()) {
                                                                plugin.traders()
                                                                        .addReputation(player, def.id(), 1);
                                                                recordDailyProgress(
                                                                        player, quotedPrice.get());
                                                                player.sendMessage(
                                                                        "購入完了 "
                                                                                + displayName
                                                                                + " は郵便で届きます（/fugu claim）");
                                                                player.playSound(
                                                                        player.getLocation(),
                                                                        Sound.ENTITY_EXPERIENCE_ORB_PICKUP,
                                                                        0.6f,
                                                                        1.2f);
                                                            }
                                                            try {
                                                                AdventureGuideSignals.markStep(
                                                                        playerUuid, AdventureGuideSteps.CH5_SHOP);
                                                            } catch (Throwable ignored) {
                                                                // guide is optional; never affect the primary action
                                                            }
                                                        } else if (player.isOnline()) {
                                                            String code =
                                                                    error != null || result == null
                                                                            ? "RECONCILING"
                                                                            : result.rejectReasonOrNull()
                                                                                    + " / "
                                                                                    + result.outcomeCode();
                                                            player.sendMessage(
                                                                    "購入できませんでした (" + code + ")");
                                                        }
                                                        if (player.isOnline() && holder != null) {
                                                            plugin.tradeGui().refresh(player, holder);
                                                        }
                                                    } finally {
                                                        releaseInFlight(playerUuid);
                                                    }
                                                }));
        return true;
    }

    /** Companion twin of {@link #buyEquipmentClassic} reporting through the buy callback. */
    private boolean buyEquipmentCompanion(
            Player player,
            TraderDefinition def,
            String providerId,
            String stableKey,
            String itemName,
            Consumer<CompanionBuyResult> onDone) {
        // Defense in depth: this private coordinator route is only reached behind the
        // tryCompanionBuy gate, but it re-checks the stopped gate before any quote/commit.
        // Returning false lets the caller's finally release the in-flight slot.
        if (isAcceptanceStopped()) {
            String gateMessage = PURCHASE_ACCEPTANCE_STOPPED_MESSAGE;
            if (player != null) {
                try {
                    gateMessage = purchaseAcceptanceStoppedMessageForPlayer(player.getUniqueId());
                } catch (RuntimeException ignored) {
                    gateMessage = PURCHASE_ACCEPTANCE_STOPPED_MESSAGE;
                }
            }
            finishBuy(onDone, false, gateMessage, itemName, 0L);
            return false;
        }
        EquipmentOrderCoordinator coordinator = plugin.equipmentCoordinator();
        var ctxOpt = plugin.activeControlContext();
        var epochOpt = plugin.currentConnectionEpoch(player.getUniqueId());
        if (coordinator == null || ctxOpt.isEmpty() || epochOpt.isEmpty()) {
            finishBuy(onDone, false, "この設備は現在購入できません", itemName, 0L);
            return false;
        }
        ControlContext ctx = ctxOpt.get();
        long connectionEpoch = epochOpt.getAsLong();
        UUID playerUuid = player.getUniqueId();
        java.util.concurrent.atomic.AtomicLong quotedPrice = new java.util.concurrent.atomic.AtomicLong();
        coordinator
                .createEquipmentQuoteAsync(
                        new TraderEquipmentService.EquipmentQuoteRequest(
                                playerUuid, providerId, stableKey, "", "shop", connectionEpoch, 0L, ctx))
                .thenCompose(
                        quote -> {
                            if (quote == null || !quote.ok()) {
                                return java.util.concurrent.CompletableFuture.completedFuture(
                                        TraderEquipmentService.EquipmentPurchaseResult.rejected(
                                                quote != null && quote.rejectReasonOrNull() != null
                                                        ? quote.rejectReasonOrNull()
                                                        : dev.fugu.api.trader.EquipmentRejectReason
                                                                .QUOTE_REQUIRED_OR_EXPIRED,
                                                "QUOTE_REJECTED"));
                            }
                            quotedPrice.set(quote.priceMinor());
                            return coordinator.commitEquipmentPurchaseAsync(
                                    new TraderEquipmentService.EquipmentPurchaseRequest(
                                            playerUuid,
                                            quote.quoteIdOrNull(),
                                            quote.quoteIdOrNull(),
                                            "",
                                            "shop",
                                            quote.priceMinor(),
                                            quote.catalogGeneration(),
                                            quote.viewEpoch(),
                                            connectionEpoch,
                                            ctx));
                        })
                .whenComplete(
                        (result, error) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    try {
                                                        if (error == null
                                                                && result != null
                                                                && result.ok()) {
                                                            if (player.isOnline()) {
                                                                plugin.traders()
                                                                        .addReputation(player, def.id(), 1);
                                                                recordDailyProgress(
                                                                        player, quotedPrice.get());
                                                            }
                                                            try {
                                                                AdventureGuideSignals.markStep(
                                                                        player, AdventureGuideSteps.CH5_SHOP);
                                                            } catch (Throwable ignored) {
                                                                // guide is optional; never affect the primary action
                                                            }
                                                            finishBuy(
                                                                    onDone,
                                                                    true,
                                                                    "購入完了 "
                                                                            + itemName
                                                                            + " は郵便で届きます（/fugu claim）",
                                                                    itemName,
                                                                    quotedPrice.get());
                                                        } else {
                                                            String code =
                                                                    error != null || result == null
                                                                            ? "RECONCILING"
                                                                            : result.rejectReasonOrNull()
                                                                                    + " / "
                                                                                    + result.outcomeCode();
                                                            finishBuy(
                                                                    onDone,
                                                                    false,
                                                                    "購入できませんでした (" + code + ")",
                                                                    itemName,
                                                                    0L);
                                                        }
                                                    } finally {
                                                        releaseInFlight(playerUuid);
                                                    }
                                                }));
        return true;
    }

    private Optional<ActiveEco> economy() {
        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null || controlRsp == null) {
            return Optional.empty();
        }
        ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new ActiveEco(currencyRsp.getProvider(), status.adoptedContext().get()));
    }

    private record ActiveEco(CurrencyService currency, ControlContext ctx) {}
}
