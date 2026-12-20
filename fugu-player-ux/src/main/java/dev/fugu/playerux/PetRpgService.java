package dev.fugu.playerux;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.Block;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Allay;
import org.bukkit.entity.Axolotl;
import org.bukkit.entity.Cat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Fox;
import org.bukkit.entity.Ghast;
import org.bukkit.entity.Hoglin;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Parrot;
import org.bukkit.entity.Phantom;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Shulker;
import org.bukkit.entity.Sittable;
import org.bukkit.entity.Slime;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.TropicalFish;
import org.bukkit.entity.Wolf;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.EntityTameEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.projectiles.ProjectileSource;

/**
 * Core B-169/B-183 runtime RPG service: contract taming, Bond Lv1-20, 7-species passives, behavior AI,
 * B-160 combat affixes, Soul Sanctuary & shard revive, remote call, treat feeding, and TP follow.
 */
public final class PetRpgService implements Listener {
    public record ActionResult(boolean success, String message) {}

    /**
     * Minimal economy port covering exactly the pet billing dispatch points (balance read,
     * charge, refund, stop state). {@link EconomyClient} is the production implementation;
     * tests inject a recording fake through the package-private constructor because
     * {@code EconomyClient} is final and cannot be subclassed (Dot audit 4482520f).
     */
    interface EconomyPort {
        Optional<Long> balanceMinor(UUID playerId);

        void chargeSinkAsync(
                UUID payer, long minor, String reason, String idemSuffix, Consumer<Boolean> onMainThread);

        CompletableFuture<Boolean> refundSinkAsync(
                UUID playerId, long minor, String reason, String idemSuffix);

        /**
         * Gated charge entry point (Dot audits 5cbcc32f + 6856449a): the production
         * {@code EconomyClient} evaluates {@code dispatchGate} (null allows) inside the shared
         * static {@code DISPATCH_BOUNDARY}, in the same boundary that starts the irreversible
         * sink post (and that serializes generation loss / service stop), and reports a rejection as an
         * undelivered {@code false} callback with zero posts. The default keeps legacy ports
         * source-compatible and fail-closed: a rejected gate never delegates.
         */
        default void chargeSinkAsync(
                UUID payer,
                long minor,
                String reason,
                String idemSuffix,
                Consumer<Boolean> onMainThread,
                BooleanSupplier dispatchGate) {
            if (!supportsSerializedHandoff()) {
                // Fail-closed (Dot audit P1): an adapter that cannot prove its irreversible
                // handoff starts synchronously inside the shared dispatch boundary never
                // delegates to the legacy ungated entry — zero posts, undelivered=false.
                if (onMainThread != null) {
                    onMainThread.accept(false);
                }
                return;
            }
            if (dispatchGate != null && !dispatchGateAllows(dispatchGate)) {
                if (onMainThread != null) {
                    onMainThread.accept(false);
                }
                return;
            }
            chargeSinkAsync(payer, minor, reason, idemSuffix, onMainThread);
        }

        /**
         * Three-valued strict handoff charge (B-271 P1): the production {@code EconomyClient}
         * overrides this with its same-generation + serialized-handoff verified entry —
         * unproven/replaced/stopped/gate-rejected dispatches report {@code EXPLICIT_REJECTED}
         * with zero posts, a proven charge reports {@code CHARGED}, and any post-start
         * exception/null/unknown reports {@code UNKNOWN} (never a shutdown refund). The
         * default keeps legacy adapters source-compatible and fail-closed: it falls back to
         * the old gated boolean entry and maps {@code true} to {@code CHARGED} and everything
         * else (including an unproven adapter's undelivered {@code false}) to {@code UNKNOWN},
         * so an unproven fake can never pose as an explicit rejection.
         */
        default void chargeSinkHandoffOutcomeAsync(
                UUID payer,
                long minor,
                String reason,
                String idemSuffix,
                Consumer<EconomyClient.ChargeOutcome> onOutcome,
                BooleanSupplier dispatchGate) {
            chargeSinkAsync(
                    payer,
                    minor,
                    reason,
                    idemSuffix,
                    charged -> {
                        if (onOutcome != null) {
                            onOutcome.accept(
                                    Boolean.TRUE.equals(charged)
                                            ? EconomyClient.ChargeOutcome.CHARGED
                                            : EconomyClient.ChargeOutcome.UNKNOWN);
                        }
                    },
                    dispatchGate);
        }

        /**
         * Detailed strict handoff charge (Dot audit f9492460 P2): the production {@code
         * EconomyClient} overrides this with its rejection-reason entry so Pet can show an
         * insufficient-funds message only when the Core proved a shortage. This default
         * keeps legacy adapters source-compatible and fail-closed: it delegates to the
         * three-valued outcome entry and maps through {@link
         * EconomyClient.ChargeResult#fromOutcome}, so an explicit rejection from an adapter
         * that cannot prove its detail arrives with reason {@code UNKNOWN} — never as a
         * confirmed shortage — and boolean {@code false} still maps to {@code UNKNOWN}.
         */
        default void chargeSinkHandoffResultAsync(
                UUID payer,
                long minor,
                String reason,
                String idemSuffix,
                Consumer<EconomyClient.ChargeResult> onResult,
                BooleanSupplier dispatchGate) {
            chargeSinkHandoffOutcomeAsync(
                    payer,
                    minor,
                    reason,
                    idemSuffix,
                    outcome -> {
                        if (onResult != null) {
                            onResult.accept(EconomyClient.ChargeResult.fromOutcome(outcome));
                        }
                    },
                    dispatchGate);
        }

        /** Gated refund entry point; see the gated charge entry point above for the contract. */
        default CompletableFuture<Boolean> refundSinkAsync(
                UUID playerId, long minor, String reason, String idemSuffix, BooleanSupplier dispatchGate) {
            if (!supportsSerializedHandoff()) {
                return CompletableFuture.completedFuture(false);
            }
            if (dispatchGate != null && !dispatchGateAllows(dispatchGate)) {
                return CompletableFuture.completedFuture(false);
            }
            return refundSinkAsync(playerId, minor, reason, idemSuffix);
        }

        /**
         * Serialized-handoff capability (Dot audit P1, receipt 28c98678 hold record; follow-up
         * e0986325): {@code true} only when the adapter is proven to complete its irreversible
         * handoff synchronously inside the shared {@code EconomyClient.DISPATCH_BOUNDARY},
         * ordered against stop and generation loss. The default is {@code false}
         * (fail-closed) for unproven fakes/seams. The production {@code EconomyClient(JavaPlugin)}
         * asserts {@code true} ({@code PRODUCTION_SERIALIZED_HANDOFF_PROVEN}), based on the real
         * Core adapter proof in {@code CurrencyCoreAsyncPostingTest} (synchronous writer enqueue
         * before return; cancelling the returned future cannot retract the queued task), so paid
         * pet operations execute in production and refuse at their entry only while an adapter
         * reports {@code false}.
         */
        default boolean supportsSerializedHandoff() {
            return false;
        }

        boolean isStopped();
    }

    /** Fail-closed gate check shared by the {@link EconomyPort} defaults (throwing gate = rejected). */
    private static boolean dispatchGateAllows(BooleanSupplier dispatchGate) {
        try {
            return dispatchGate.getAsBoolean();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * Dispatch gate for pet charge/refund posts (Dot audits 5cbcc32f + 6856449a): evaluated by
     * the economy inside the shared {@code EconomyClient.DISPATCH_BOUNDARY} at the exact moment
     * the irreversible post would start, so a stop, generation loss or op invalidation landing
     * after the caller's pre-dispatch rechecks still yields zero posts. Generation loss itself
     * ({@code PetRegistryStore.load()}) and {@link #shutdown()}'s {@code stopped} flag take that
     * same boundary, so the generation/op state read here ({@code petOpReadyForHandoff}) is
     * serialized with the post start: either the change completed first (this gate rejects) or
     * the post already started before it (its completion is then held UNKNOWN). The economy
     * stop state is read as a plain volatile, never through the boundary lock, so evaluating
     * this gate under that lock cannot deadlock. Lock order: boundary outermost, then the
     * store/journal synchronized reads performed by {@code petOpReadyForHandoff}.
     */
    private BooleanSupplier petDispatchGate(
            PetOperationJournal.OpHandle parent, PetOperationJournal.OpHandle child) {
        EconomyPort econ = economy;
        return () ->
                !isStopped()
                        && econ != null
                        && !econ.isStopped()
                        // Dot audit P1: a capability lost between the entry check and this
                        // boundary evaluation rejects the dispatch here as well (zero posts).
                        && econ.supportsSerializedHandoff()
                        && (plugin == null || plugin.isEnabled())
                        && petOpReadyForHandoff(parent, child);
    }

    private static final NamespacedKey GACHA_PRIZE_KEY = NamespacedKey.fromString("fugu:gacha_prize");

    /**
     * PDC receipt ticket: stores the confirmed operation id on the recipient only AFTER the
     * effective grant was verified and the ledger save succeeded (§8.5 — never a pre-ticket).
     */
    private static final NamespacedKey PET_OP_RECEIPT_KEY = NamespacedKey.fromString("fugu:pet_op_receipt");

    private final JavaPlugin plugin;
    private final PetGearSettings gearSettings;
    private final PetRpgSettings settings;
    private final PetGearKeys keys;
    private final PetGearStore gearStore;
    private final PetRegistryStore registryStore;
    private final PetVisualService visualService;
    private final EconomyPort economy;

    /**
     * Set as the first shutdown step (Dot audit 4482520f): once true, every public operation
     * refuses before side effects, charge/refund handoffs hold their ops UNKNOWN without
     * dispatching, and async callbacks arriving after stop neither consume, grant, refund
     * nor notify success.
     */
    private volatile boolean stopped;

    private final Map<UUID, Long> callCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> reviveCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> catAlertCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> axolotlRegenCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> parrotLastHealAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> allayLastAbsorbAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> tropicalFishLastHealAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> supportPulseLastAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> supportSanctuaryLastAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> happyRegenLastAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> starAuraLastAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> undyingCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> pettingSitSuppressUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastPettingFxAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> animalPetCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> vanillaPetTapLastAt = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> vanillaPetTapLastPet = new ConcurrentHashMap<>();
    private final Set<UUID> economyTxInFlight = ConcurrentHashMap.newKeySet();
    private final Map<UUID, UUID> lastPetDamager = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastPetDamagedAt = new ConcurrentHashMap<>();
    private final Set<UUID> activeBleedTick = ConcurrentHashMap.newKeySet();
    private final Map<UUID, UUID> lastRevivedPetByOwner = new ConcurrentHashMap<>();
    private Consumer<UUID> ownerUpdateListener;
    private QuickPetEmoteListener quickPetEmoteListener;
    private PetGearGui petGearGui;

    private int rpgTaskId = -1;
    private int visualTaskId = -1;

    @FunctionalInterface
    interface QuickPetEmoteListener {
        void onQuickPet(Player owner, LivingEntity pet, boolean washiwashi, boolean happy);
    }

    public PetRpgService(
            JavaPlugin plugin,
            PetGearSettings gearSettings,
            PetRpgSettings settings,
            PetGearKeys keys,
            PetGearStore gearStore,
            PetRegistryStore registryStore,
            PetVisualService visualService) {
        this(plugin, gearSettings, settings, keys, gearStore, registryStore, visualService, (EconomyPort) null);
    }

    public PetRpgService(
            JavaPlugin plugin,
            PetGearSettings gearSettings,
            PetRpgSettings settings,
            PetGearKeys keys,
            PetGearStore gearStore,
            PetRegistryStore registryStore,
            PetVisualService visualService,
            EconomyClient economy) {
        this(plugin, gearSettings, settings, keys, gearStore, registryStore, visualService, (EconomyPort) economy);
    }

    /** Package-private test seam accepting a recording {@link EconomyPort} fake. */
    PetRpgService(
            JavaPlugin plugin,
            PetGearSettings gearSettings,
            PetRpgSettings settings,
            PetGearKeys keys,
            PetGearStore gearStore,
            PetRegistryStore registryStore,
            PetVisualService visualService,
            EconomyPort economy) {
        this.plugin = plugin;
        this.gearSettings = gearSettings;
        this.settings = settings;
        this.keys = keys;
        this.gearStore = gearStore;
        this.registryStore = registryStore;
        this.visualService = visualService;
        this.economy = economy;
    }

    public boolean isStopped() {
        return stopped;
    }

    public PetRpgSettings settings() {
        return settings;
    }

    public PetRegistryStore registry() {
        return registryStore;
    }

    static final String LEDGER_BLOCKED_MESSAGE =
            "ペット台帳の読込に問題があるため変更できません（原本は保全されています。管理者にお知らせください）";

    /** Shown when an operation's external side effect already happened but its outcome is unresolved. */
    static final String LEDGER_HELD_MESSAGE =
            "ペット台帳への確定保存に失敗したため結果が保留されています（再実行されません。管理者にお知らせください）";

    /** Shown when the service has stopped (shutdown): no operation may start or dispatch. */
    static final String SERVICE_STOPPED_MESSAGE = "サーバー停止中のため処理できません";

    /**
     * Shown when the economy adapter cannot prove the serialized-handoff ordering (Dot audit
     * P1): paid pet operations refuse at their entry — before any journal op, charge, consume,
     * grant or notification. Fixed text only; never carries ids, keys or exception material.
     */
    static final String PAID_DISABLED_MESSAGE = "安全な決済順序を確認できないため、有料のペット強化は現在無効です";

    /**
     * Shown for a proven no-charge rejection whose reason is NOT a Core-confirmed shortage
     * (queue full, stale epoch, idempotency conflict, invalid argument, pre-dispatch/gate
     * rejection, or an unproven legacy detail — Dot audit f9492460 P2): fixed text only,
     * never asserting insufficient funds for a rejection that did not prove one.
     */
    static final String CHARGE_REJECTED_MESSAGE = "受付に失敗しました。しばらく待って再度お試しください";

    /**
     * Message for an {@code EXPLICIT_REJECTED} pet charge: the caller's insufficient-funds
     * text only when the result confirmed a shortage ({@link
     * EconomyClient.ChargeResult#isConfirmedInsufficientFunds()}), otherwise the fixed
     * generic rejection text. State transitions (child+parent DENIED) are the caller's and
     * do not depend on this choice.
     */
    static String chargeRejectedMessage(EconomyClient.ChargeResult result, String insufficientMessage) {
        return result != null && result.isConfirmedInsufficientFunds()
                ? insufficientMessage
                : CHARGE_REJECTED_MESSAGE;
    }

    /** Package-private test hook: invoked with the operation name on every ledger rejection. */
    volatile Consumer<String> ledgerRejectHookForTest;

    /**
     * True only when ledger-dependent mutations may proceed: the registry is connected,
     * its initial load completed cleanly, the operation journal is not degraded and no
     * unresolved UNKNOWN/save-failure hold is active. An absent registry is treated as
     * uninitialized/unconnected (fail-closed); read-only queries stay available.
     */
    public boolean isLedgerWritable() {
        return registryStore != null && registryStore.isLedgerWritable();
    }

    boolean isLedgerBlocked() {
        // A stopped service is blocked for every operation entry point even when the registry
        // itself is still writable (its final shutdown save runs via the store directly).
        return stopped || !isLedgerWritable();
    }

    private boolean rejectIfLedgerBlocked(String operation) {
        if (!isLedgerBlocked()) {
            return false;
        }
        Consumer<String> hook = ledgerRejectHookForTest;
        if (hook != null) {
            hook.accept(operation);
        }
        return true;
    }

    private ActionResult ledgerBlockedResult(String operation) {
        rejectIfLedgerBlocked(operation);
        return new ActionResult(false, stopped ? SERVICE_STOPPED_MESSAGE : LEDGER_BLOCKED_MESSAGE);
    }

    private ActionResult ledgerHeldResult(String operation, PetOperationJournal.OpHandle handle) {
        markPetOpUnknown(handle, operation);
        return new ActionResult(false, LEDGER_HELD_MESSAGE);
    }

    // ---------- B-271 §8.5 operation lifecycle helpers ----------

    private PetOperationJournal opsJournal() {
        return registryStore == null ? null : registryStore.operationJournal();
    }

    private static String petOpHash(String... parts) {
        return PetOperationJournal.contentHash(parts);
    }

    /**
     * Persists ACCEPTED (fsync) for a new ledger-dependent operation, or returns null when the
     * ledger/journal is not writable — in which case no external side effect may be started.
     */
    PetOperationJournal.OpHandle beginPetOp(
            String kind, UUID petId, UUID ownerId, String contentHash, String chargeKey, String refundKey) {
        if (rejectIfLedgerBlocked(kind)) {
            return null;
        }
        PetOperationJournal journal = opsJournal();
        if (journal == null) {
            rejectIfLedgerBlocked(kind);
            return null;
        }
        PetOperationJournal.OpHandle handle =
                journal.newHandle(
                        kind, registryStore.currentGeneration(), petId, ownerId, contentHash, chargeKey, refundKey);
        if (!journal.begin(handle)) {
            registryStore.holdWrites("operation journal append failed");
            rejectIfLedgerBlocked(kind);
            return null;
        }
        return handle;
    }

    /**
     * Persists the non-public PREPARED row (§8.5 soul paths) after re-validating
     * generation/writability/state. A prepared row is durable intent only: it must never be
     * recovered, re-granted or used to clear the existing soul/holding record, and a leftover
     * PREPARED after restart is held as UNKNOWN.
     */
    boolean preparedPetOp(PetOperationJournal.OpHandle handle) {
        if (handle == null) {
            return false;
        }
        PetOperationJournal journal = opsJournal();
        PetOperationJournal.State state = journal == null ? null : journal.stateOf(handle.opId());
        boolean generationOk =
                registryStore != null && handle.generation() == registryStore.currentGeneration();
        if (journal != null
                && state == PetOperationJournal.State.ACCEPTED
                && (!generationOk || !isLedgerWritable())) {
            // P3: PREPARED precedes PROCESSING and every soul/ledger side effect, so a durable
            // ACCEPTED-only op has provably had no effect yet — DENIED, not UNKNOWN. If the DENIED
            // append itself fails (degraded journal), the durable ACCEPTED row remains the
            // restart hold basis (normalized UNKNOWN only in memory after a restart).
            denyPetOp(handle, "PREPARED_GATE");
            return false;
        }
        if (journal == null || !isLedgerWritable() || stopped || !generationOk
                || state != PetOperationJournal.State.ACCEPTED) {
            markPetOpUnknown(handle, "PREPARED_GATE");
            return false;
        }
        if (!journal.prepared(handle)) {
            registryStore.holdWrites("operation journal append failed");
            return false;
        }
        return true;
    }

    /**
     * Begins a stage child op under {@code parent} (§8.1/§8.5: charge, item-consume and
     * ledger-confirm are separate child ops with their own fixed keys under one parent).
     * Generation mismatch refuses the child and holds the parent UNKNOWN — later stages never
     * proceed on a stale generation.
     */
    PetOperationJournal.OpHandle beginChildPetOp(
            PetOperationJournal.OpHandle parent,
            String stage,
            String kind,
            String contentHash,
            String chargeKey,
            String refundKey) {
        if (parent == null || rejectIfLedgerBlocked(kind)) {
            return null;
        }
        PetOperationJournal journal = opsJournal();
        if (journal == null) {
            rejectIfLedgerBlocked(kind);
            return null;
        }
        if (parent.generation() != registryStore.currentGeneration()) {
            markPetOpUnknown(parent, "CHILD_GENERATION_CHANGED");
            return null;
        }
        PetOperationJournal.OpHandle child =
                journal.newChildHandle(
                        parent, stage, kind, registryStore.currentGeneration(),
                        parent.petId(), parent.ownerId(), contentHash, chargeKey, refundKey);
        if (!journal.begin(child)) {
            registryStore.holdWrites("operation journal append failed");
            markPetOpUnknown(parent, "CHILD_BEGIN_FAILED");
            return null;
        }
        return child;
    }

    /** Re-validates generation/writability/state and persists PROCESSING before any side effect. */
    boolean processingPetOp(PetOperationJournal.OpHandle handle) {
        if (handle == null) {
            return false;
        }
        PetOperationJournal journal = opsJournal();
        PetOperationJournal.State state = journal == null ? null : journal.stateOf(handle.opId());
        boolean generationOk =
                registryStore != null && handle.generation() == registryStore.currentGeneration();
        boolean preEffectState = state == PetOperationJournal.State.ACCEPTED
                || state == PetOperationJournal.State.PREPARED;
        if (stopped && preEffectState) {
            // Stop arrived before any dispatch was authorized: never record PROCESSING, and
            // hold UNKNOWN (not DENIED) so an in-flight charge op can never be re-dispatched.
            markPetOpUnknown(handle, "STOPPED_BEFORE_PROCESSING");
            return false;
        }
        if (journal != null && preEffectState && (!generationOk || !isLedgerWritable())) {
            // P3: callers dispatch the gated side effect only after this returns true, and the
            // durable row is still ACCEPTED/PREPARED (PROCESSING never succeeded for this handle),
            // so no dispatch was ever authorized — proven no-effect is DENIED, not UNKNOWN. If the
            // DENIED append fails (degraded journal), the durable ACCEPTED/PREPARED row remains
            // the restart hold basis. A PROCESSING/terminal/missing handle keeps UNKNOWN below,
            // because a prior dispatch can no longer be excluded from the journal alone.
            denyPetOp(handle, "PROCESSING_GATE");
            return false;
        }
        if (journal == null
                || !isLedgerWritable()
                || !generationOk
                || !preEffectState) {
            markPetOpUnknown(handle, "PROCESSING_GATE");
            return false;
        }
        if (!journal.processing(handle)) {
            registryStore.holdWrites("operation journal append failed");
            return false;
        }
        return true;
    }

    /** True when an async callback may continue this op: still PROCESSING, same generation, writable. */
    boolean petOpStillValid(PetOperationJournal.OpHandle handle) {
        if (handle == null || registryStore == null) {
            return false;
        }
        PetOperationJournal journal = opsJournal();
        return journal != null
                && !stopped
                && journal.stateOf(handle.opId()) == PetOperationJournal.State.PROCESSING
                && handle.generation() == registryStore.currentGeneration()
                && isLedgerWritable();
    }

    /**
     * §8.1 serial-boundary adjudication immediately before a real (non-blocking, one-shot)
     * handoff: the parent and every named stage child must still be durably {@code PROCESSING}
     * (persisted and read back by the journal append), in the same generation, linked to the
     * parent, with the ledger writable. A dispatch reservation alone is never sufficient —
     * callers invoke this at the actual handoff point (charge/refund dispatch, item consume,
     * spawn, PDC write, ...) and, on {@code false}, hold the op UNKNOWN without sending.
     */
    boolean petOpReadyForHandoff(
            PetOperationJournal.OpHandle parent, PetOperationJournal.OpHandle... stageChildren) {
        if (parent == null || !petOpStillValid(parent)) {
            return false;
        }
        if (stageChildren == null) {
            return true;
        }
        for (PetOperationJournal.OpHandle child : stageChildren) {
            if (child == null
                    || !parent.opId().equals(child.parentOpId())
                    || child.generation() != parent.generation()
                    || !petOpStillValid(child)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Persists CONFIRMED after the domain ledger save succeeded. On any doubt the op is marked
     * UNKNOWN and the store held; success notifications may only follow a {@code true} return.
     */
    boolean confirmPetOp(PetOperationJournal.OpHandle handle) {
        if (handle == null) {
            return false;
        }
        PetOperationJournal journal = opsJournal();
        if (journal == null
                || stopped
                || handle.generation() != registryStore.currentGeneration()
                || journal.stateOf(handle.opId()) != PetOperationJournal.State.PROCESSING) {
            markPetOpUnknown(handle, stopped ? "STOPPED_BEFORE_CONFIRM" : "CONFIRM_GATE");
            return false;
        }
        if (!journal.confirm(handle)) {
            registryStore.holdWrites("operation journal append failed");
            return false;
        }
        return true;
    }

    /** Persists DENIED for a failure confirmed to have produced no external side effect. */
    boolean denyPetOp(PetOperationJournal.OpHandle handle, String reason) {
        if (handle == null) {
            return false;
        }
        PetOperationJournal journal = opsJournal();
        if (journal == null) {
            return false;
        }
        if (!journal.deny(handle, reason)) {
            registryStore.holdWrites("operation journal append failed");
            return false;
        }
        return true;
    }

    /**
     * Resolves an UNKNOWN op only from authoritative evidence (§8.1: UNKNOWN is not terminal, but
     * generic confirm/deny can never move it). {@code evidenceHash} is the SHA-256 of the
     * reconciled authority record; anything weaker refuses and the op stays held.
     */
    boolean resolvePetOpUnknown(
            PetOperationJournal.OpHandle handle, PetOperationJournal.State target, String evidenceHash) {
        if (handle == null) {
            return false;
        }
        PetOperationJournal journal = opsJournal();
        if (journal == null || journal.stateOf(handle.opId()) != PetOperationJournal.State.UNKNOWN) {
            return false;
        }
        return journal.resolveUnknown(handle, target, evidenceHash);
    }

    /** Post-restart reconciliation variant of {@link #resolvePetOpUnknown} addressing the op by id. */
    boolean resolvePetOpUnknownById(String opId, PetOperationJournal.State target, String evidenceHash) {
        if (opId == null) {
            return false;
        }
        PetOperationJournal journal = opsJournal();
        if (journal == null || journal.stateOf(opId) != PetOperationJournal.State.UNKNOWN) {
            return false;
        }
        return journal.resolveUnknownById(opId, target, evidenceHash);
    }

    /** Marks the op UNKNOWN (best-effort fsync) and holds the store; never auto-retried. */
    void markPetOpUnknown(PetOperationJournal.OpHandle handle, String reason) {
        if (handle == null) {
            return;
        }
        PetOperationJournal journal = opsJournal();
        if (journal != null) {
            journal.unknown(handle, reason);
        }
        if (registryStore != null) {
            registryStore.holdWrites("operation unknown");
        }
    }

    /**
     * Once-only completion notifier for a paid-pet charge callback (Savant P2): every branch of
     * a callback records its op outcome (DENIED / UNKNOWN / CONFIRMED+save) before notifying, so
     * a consumer throwing from {@code accept} must never trigger a second notification from the
     * callback-exception catch. The flag is set before delegating for exactly that reason. The
     * notifier is also handed to compensation, whose refund completion may report after the
     * charge callback itself has returned.
     */
    private static final class OnceNotifier implements Consumer<ActionResult> {
        private final Consumer<ActionResult> delegate;
        private boolean notified;

        OnceNotifier(Consumer<ActionResult> delegate) {
            this.delegate = delegate;
        }

        @Override
        public void accept(ActionResult result) {
            if (notified) {
                return;
            }
            notified = true;
            delegate.accept(result);
        }

        boolean notified() {
            return notified;
        }
    }

    /**
     * Callback-exception hold (Savant P2, cf. {@code DeathKeepService.handlePostCharge}): an
     * unexpected {@link RuntimeException} in a charge callback body must not leave the charge
     * child / parent in {@code PROCESSING} with the store unheld and the in-flight slot freed
     * for a fresh charge. Non-terminal ops are recorded {@code UNKNOWN} under the fixed reason
     * {@code CALLBACK_EXCEPTION} (store held via {@link #markPetOpUnknown}); an already-recorded
     * terminal fact (a CONFIRMED charge child, a DENIED rejection) is never rewritten.
     */
    private void markPetOpUnknownOnCallbackException(PetOperationJournal.OpHandle handle) {
        if (handle == null) {
            return;
        }
        PetOperationJournal journal = opsJournal();
        PetOperationJournal.State state = journal == null ? null : journal.stateOf(handle.opId());
        if (journal == null
                || state == PetOperationJournal.State.ACCEPTED
                || state == PetOperationJournal.State.PREPARED
                || state == PetOperationJournal.State.PROCESSING) {
            markPetOpUnknown(handle, "CALLBACK_EXCEPTION");
        }
    }

    /** Save+confirm tail shared by synchronous ops; returns false (already UNKNOWN) on any failure. */
    boolean saveAndConfirmPetOp(PetOperationJournal.OpHandle handle) {
        if (handle == null || handle.generation() != registryStore.currentGeneration()) {
            markPetOpUnknown(handle, "GENERATION_CHANGED");
            return false;
        }
        if (stopped) {
            // No ledger save or confirm after stop: the op stays UNKNOWN-held for reconciliation.
            markPetOpUnknown(handle, "STOPPED_BEFORE_SAVE");
            return false;
        }
        if (!registryStore.saveSyncWithResult()) {
            markPetOpUnknown(handle, "SAVE_FAILED");
            return false;
        }
        if (handle.generation() != registryStore.currentGeneration()) {
            markPetOpUnknown(handle, "GENERATION_CHANGED");
            return false;
        }
        return confirmPetOp(handle);
    }

    /**
     * Begins the {@code PAY_CHARGE} billing child of a paid pet op (P1-2 recheck): the currency
     * charge is its own child op with the parent's fixed charge key, durable {@code PROCESSING}
     * before exactly one dispatch, and a {@code CONFIRMED}/{@code DENIED}/{@code UNKNOWN} result —
     * never sent under the parent op's key alone.
     */
    PetOperationJournal.OpHandle beginChargeChildPetOp(PetOperationJournal.OpHandle parent, long minor) {
        if (parent == null) {
            return null;
        }
        return beginChildPetOp(
                parent,
                "PAY_CHARGE",
                parent.kind(),
                petOpHash(parent.opId(), "PAY_CHARGE", parent.chargeKey(), String.valueOf(minor)),
                parent.chargeKey(),
                "-");
    }

    /** True only when every named stage child is durably CONFIRMED under {@code parent} in-generation. */
    boolean petOpChildrenConfirmed(PetOperationJournal.OpHandle parent, PetOperationJournal.OpHandle... children) {
        if (parent == null || children == null || children.length == 0) {
            return false;
        }
        PetOperationJournal journal = opsJournal();
        if (journal == null
                || registryStore == null
                || parent.generation() != registryStore.currentGeneration()) {
            return false;
        }
        for (PetOperationJournal.OpHandle child : children) {
            if (child == null
                    || !parent.opId().equals(child.parentOpId())
                    || child.generation() != parent.generation()
                    || journal.stateOf(child.opId()) != PetOperationJournal.State.CONFIRMED) {
                return false;
            }
            PetOperationJournal.OpRecord record = journal.recordOf(child.opId());
            if (record == null || !parent.opId().equals(record.parentOpId())) {
                return false;
            }
        }
        return true;
    }

    /**
     * Ledger save + parent confirm gated on every stage child being CONFIRMED (P1-2): the parent
     * reaches CONFIRMED only after billing (and item-consume, where applicable) and the domain
     * ledger are all confirmed. Any unconfirmed child holds the parent UNKNOWN with no save, no
     * re-dispatch and no guessed refund.
     */
    boolean saveAndConfirmPetOpAfterChildren(
            PetOperationJournal.OpHandle parent, PetOperationJournal.OpHandle... children) {
        if (!petOpChildrenConfirmed(parent, children)) {
            PetOperationJournal journal = opsJournal();
            if (journal != null && children != null) {
                for (PetOperationJournal.OpHandle child : children) {
                    if (child != null) {
                        PetOperationJournal.State childState = journal.stateOf(child.opId());
                        if (childState == PetOperationJournal.State.ACCEPTED
                                || childState == PetOperationJournal.State.PREPARED
                                || childState == PetOperationJournal.State.PROCESSING) {
                            markPetOpUnknown(child, "CHILD_NOT_CONFIRMED");
                        }
                    }
                }
            }
            markPetOpUnknown(parent, "CHILD_NOT_CONFIRMED");
            return false;
        }
        return saveAndConfirmPetOp(parent);
    }

    /**
     * §8.5 L419 (revised) revive settlement: after a stage failure, the {@code REVIVE} parent may
     * be recorded {@code DENIED} only when every effect up to and including the failing stage is
     * proven absent — each prior stage child {@code DENIED} (or never begun) and the failing
     * stage itself durably {@code DENIED}. Any prior stage that {@code CONFIRMED} (shard consumed,
     * entity spawned, PDC/gear/soul mutation applied) or whose outcome is unresolved
     * ({@code UNKNOWN}/{@code PROCESSING}/{@code ACCEPTED}/{@code PREPARED}) holds the parent
     * {@code UNKNOWN} for reconciliation: never re-spawn, never auto-restore the old soul record,
     * never notify success before confirmation. Callers must record the failing stage's own
     * result (confirm/deny/unknown) before invoking this.
     *
     * @return {@code true} only when the parent was durably recorded {@code DENIED}
     */
    boolean settleReviveFailure(
            PetOperationJournal.OpHandle parent,
            PetOperationJournal.OpHandle failingChild,
            PetOperationJournal.OpHandle... priorChildren) {
        if (parent == null) {
            return false;
        }
        PetOperationJournal journal = opsJournal();
        boolean provenAbsent = journal != null
                && failingChild != null
                && journal.stateOf(failingChild.opId()) == PetOperationJournal.State.DENIED;
        if (provenAbsent && priorChildren != null) {
            for (PetOperationJournal.OpHandle prior : priorChildren) {
                if (prior == null) {
                    continue;
                }
                // Only a durably DENIED prior stage proves its effect absent; CONFIRMED means
                // the effect happened, and any other state leaves it unresolved.
                if (journal.stateOf(prior.opId()) != PetOperationJournal.State.DENIED) {
                    provenAbsent = false;
                    break;
                }
            }
        }
        if (provenAbsent) {
            return denyPetOp(parent, "REVIVE_NO_EFFECT_PROVEN");
        }
        markPetOpUnknown(parent, "REVIVE_STAGE_UNKNOWN");
        return false;
    }

    public PetVisualService visuals() {
        return visualService;
    }

    JavaPlugin plugin() {
        return plugin;
    }

    PetGearStore gearStore() {
        return gearStore;
    }

    void setOwnerUpdateListener(Consumer<UUID> listener) {
        this.ownerUpdateListener = listener;
    }

    void setQuickPetEmoteListener(QuickPetEmoteListener listener) {
        this.quickPetEmoteListener = listener;
    }

    void setPetGearGui(PetGearGui petGearGui) {
        this.petGearGui = petGearGui;
    }

    public int currencyScale() {
        return plugin == null ? 2 : Math.max(0, Math.min(6, plugin.getConfig().getInt("currency-scale", 2)));
    }

    public long balanceCoins(UUID playerId) {
        if (economy == null || playerId == null) {
            return -1L;
        }
        Optional<Long> minorOpt = economy.balanceMinor(playerId);
        if (minorOpt.isEmpty()) {
            return -1L;
        }
        long factor = PetBuildCatalog.coinsToMinor(1L, currencyScale());
        return factor <= 0L ? minorOpt.get() : (minorOpt.get() / factor);
    }

    public void markPettingSitSuppress(UUID playerId, long durationMs) {
        if (playerId != null && durationMs > 0L) {
            pettingSitSuppressUntil.put(playerId, System.currentTimeMillis() + Math.min(5_000L, durationMs));
        }
    }

    public void clearPettingSitSuppress(UUID playerId) {
        if (playerId != null) {
            pettingSitSuppressUntil.remove(playerId);
        }
    }

    public boolean isPettingSitSuppressed(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        Long until = pettingSitSuppressUntil.get(playerId);
        return until != null && until > System.currentTimeMillis();
    }

    /** True ONLY for the 7 contracted pet species owned by {@code playerId} (excludes tamed horses/nautilus). */
    public boolean isOwnedContractPet(Entity entity, UUID playerId) {
        return entity instanceof LivingEntity living
                && PetSpecies.isSupportedPet(living.getType())
                && isOwnedBy(living, playerId);
    }

    boolean isBleedTick(UUID victimId) {
        return victimId != null && activeBleedTick.contains(victimId);
    }

    UUID lastRevivedPetId(UUID ownerId) {
        return ownerId == null ? null : lastRevivedPetByOwner.get(ownerId);
    }

    /**
     * B-287 ガイドフック（ch7/pet）。ガイド不在・無効・例外時はペット処理に影響させない。
     * 呼び出しは「実際に成功した」分岐からのみ行う: {@link #performPetting} ではクールダウン外で
     * 絆XPを付与したときのみ（クールダウン中の ActionResult(true)＝ご機嫌更新のみでは記録しない）、
     * {@link #feedTreat} ではおやつクールダウン／所持チェックを通過し効果を適用したときのみ。
     */
    private void markGuidePetStep(Player owner) {
        try {
            AdventureGuideSignals.markStep(owner, AdventureGuideSteps.CH7_PET);
        } catch (Throwable ignored) {
        }
    }

    private void notifyOwnerUpdated(UUID ownerId) {
        var listener = ownerUpdateListener;
        if (listener != null && ownerId != null) {
            listener.accept(ownerId);
        }
    }

    public void start() {
        visualService.setBackpackDismountListener(ownerId -> {
            if (stopped || !isLedgerWritable()) {
                return;
            }
            if (registryStore.saveSyncWithResult()) {
                notifyOwnerUpdated(ownerId);
            }
        });
        syncLoadedPets();
        if (rpgTaskId < 0 && plugin.isEnabled()) {
            rpgTaskId = Bukkit.getScheduler().runTaskTimer(plugin, this::tickRpg, 10L, 10L).getTaskId();
        }
        if (visualTaskId < 0 && plugin.isEnabled()) {
            visualTaskId =
                    Bukkit.getScheduler().runTaskTimer(plugin, visualService::tickVisuals, 2L, 2L).getTaskId();
        }
    }

    public void shutdown() {
        // First step: close every operation/dispatch gate before visual/task teardown so no
        // callback can still consume, grant, charge or refund after this point. The flag is
        // set inside the shared dispatch boundary (Dot audit 6856449a): the same static lock
        // that adjudicates petDispatchGate + post start in EconomyClient and the generation
        // change in PetRegistryStore.load(). Lock order: DISPATCH_BOUNDARY outermost, then
        // store/journal locks — never acquire it while holding either (see EconomyClient).
        synchronized (EconomyClient.DISPATCH_BOUNDARY) {
            stopped = true;
        }
        if (visualService != null) {
            visualService.setBackpackDismountListener(null);
        }
        if (rpgTaskId >= 0) {
            Bukkit.getScheduler().cancelTask(rpgTaskId);
            rpgTaskId = -1;
        }
        if (visualTaskId >= 0) {
            Bukkit.getScheduler().cancelTask(visualTaskId);
            visualTaskId = -1;
        }
        if (visualService != null) {
            visualService.clearAll();
        }
        // Never force a save on shutdown while blocked/held/degraded (the store also refuses).
        if (registryStore != null && registryStore.isLedgerWritable()) {
            registryStore.saveSyncWithResult();
        }
    }

    public void syncLoadedPets() {
        if (rejectIfLedgerBlocked("syncLoadedPets")) {
            return;
        }
        for (World world : Bukkit.getWorlds()) {
            visualService.sweepOrphanedDisplays(world);
            for (LivingEntity living : world.getLivingEntities()) {
                if (!PetSpecies.isSupportedPet(living.getType())) {
                    continue;
                }
                UUID ownerId = resolveOwner(living);
                if (ownerId == null) {
                    continue;
                }
                visualService.recoverOrphanedBackpack(living);
                PetRecord record = ensureRegistered(living, ownerId);
                if (record != null) {
                    syncEntityAttributes(living, record, safeReadGear(living));
                }
                if (living instanceof Wolf wolf) {
                    visualService.syncWolfFromStore(wolf);
                }
            }
        }
    }

    public boolean isPet(Entity entity) {
        if (entity == null || !PetSpecies.isSupportedPet(entity.getType())) {
            return false;
        }
        return resolveOwner(entity) != null;
    }

    public UUID resolveOwner(Entity entity) {
        return PetOwnership.resolveOwner(entity, keys.petOwner);
    }

    public boolean isOwnedBy(Entity entity, UUID actorId) {
        return PetOwnership.isOwnedBy(entity, actorId, keys.petOwner);
    }

    public PetRecord ensureRegistered(Entity entity, UUID ownerId) {
        if (!(entity instanceof LivingEntity living) || ownerId == null || !PetSpecies.isSupportedPet(entity.getType())) {
            return null;
        }
        PetRecord existing = registryStore.getPet(entity.getUniqueId());
        if (existing != null) {
            if (isLedgerWritable()) {
                updateLiveSnapshot(living, existing);
            }
            return existing;
        }
        if (rejectIfLedgerBlocked("ensureRegistered")) {
            return null;
        }
        PetOperationJournal.OpHandle handle =
                beginPetOp(
                        "REGISTER",
                        living.getUniqueId(),
                        ownerId,
                        petOpHash("REGISTER", living.getUniqueId().toString(), ownerId.toString(), living.getType().name()),
                        "-",
                        "-");
        if (handle == null || !processingPetOp(handle)) {
            return null;
        }
        PetRecord created = registerNewInternal(living, ownerId);
        if (created == null) {
            denyPetOp(handle, "CAP_OR_REBIND_FAILED");
            return null;
        }
        if (!saveAndConfirmPetOp(handle)) {
            // PDC/memory now diverge from pets.yml; the op is UNKNOWN-held, never auto-retried.
            return null;
        }
        return created;
    }

    /**
     * Registration body executed inside an already-begun operation: rebind or create the record
     * and write the petId PDC. The caller owns the confirmed save and CONFIRMED transition.
     * Returns null only when no record may be created (registration cap reached).
     */
    PetRecord registerNewInternal(LivingEntity living, UUID ownerId) {
        String petIdPdc = living.getPersistentDataContainer().get(keys.petId, PersistentDataType.STRING);
        UUID storedId = parseUuid(petIdPdc);
        if (storedId != null && !storedId.equals(living.getUniqueId())) {
            PetRecord rebound = registryStore.replacePetId(storedId, living.getUniqueId());
            if (rebound != null) {
                living.getPersistentDataContainer().set(keys.petId, PersistentDataType.STRING, living.getUniqueId().toString());
                updateLiveSnapshot(living, rebound);
                return rebound;
            }
        }
        if (registryStore.activeRegisteredCount(ownerId) >= settings.maxPetsPerPlayer()) {
            return null;
        }
        Location loc = living.getLocation();
        double maxHp = maxHealthOf(living);
        PetRecord created =
                PetRecord.createNew(
                        living.getUniqueId(),
                        ownerId,
                        living.getType(),
                        displayNameOf(living),
                        loc.getWorld() != null ? loc.getWorld().getName() : "world",
                        loc.getX(),
                        loc.getY(),
                        loc.getZ(),
                        living.getHealth(),
                        maxHp,
                        PetRecord.captureAppearance(living));
        created.setSitting(living instanceof Sittable s && s.isSitting());
        living.getPersistentDataContainer().set(keys.petId, PersistentDataType.STRING, living.getUniqueId().toString());
        registryStore.putPet(created);
        return created;
    }

    public void syncEntityAttributes(LivingEntity pet, PetRecord record, ItemStack[] gear) {
        if (rejectIfLedgerBlocked("syncEntityAttributes")) {
            return;
        }
        if (pet == null || !pet.isValid() || pet.isDead()) {
            return;
        }
        int bondLevel = record == null ? 1 : record.bondLevel();
        int baseBondLv = Math.min(settings.bondMaxLevel(), bondLevel);
        double hpMult = settings.enabled()
                ? PetRpgMath.bondHpMultiplier(baseBondLv, settings.bondMaxLevel(), settings.bondMaxHpBonus())
                : 0.0d;
        double speedMult = settings.enabled()
                ? PetRpgMath.bondSpeedMultiplier(baseBondLv, settings.bondMaxLevel(), settings.bondMaxSpeedBonus())
                : 0.0d;
        PetBuildCatalog.EffectiveBonuses bonuses =
                (settings.enabled() && record != null)
                        ? record.effectiveBonuses(System.currentTimeMillis())
                        : null;
        ItemStack head = piece(gear, PetGearSlot.HEAD);
        ItemStack chest = piece(gear, PetGearSlot.CHEST);
        ItemStack legs = piece(gear, PetGearSlot.LEGS);
        boolean applyAffix = settings.enabled() && gearSettings.enabled();
        int affixHpPct = applyAffix
                ? PetAffixBody.totalHealthPercent(
                        PetGearItems.affixBody(head),
                        PetGearItems.affixBody(chest),
                        PetGearItems.affixBody(legs))
                : 0;
        int affixKbPct = applyAffix
                ? PetAffixBody.totalKnockbackPercent(
                        PetGearItems.affixBody(head),
                        PetGearItems.affixBody(chest),
                        PetGearItems.affixBody(legs))
                : 0;

        double oldMax = maxHealthOf(pet);
        double oldHp = pet.getHealth();
        boolean wasFull = oldHp >= oldMax - 0.01d;

        setModifier(pet, Attribute.MAX_HEALTH, keys.bondHealthMod, hpMult, AttributeModifier.Operation.ADD_SCALAR);
        setModifier(
                pet,
                Attribute.MAX_HEALTH,
                keys.affixHealthMod,
                affixHpPct / 100.0d,
                AttributeModifier.Operation.ADD_SCALAR);
        setModifier(
                pet,
                Attribute.MAX_HEALTH,
                keys.buildHealthMod,
                bonuses == null ? 0.0d : (bonuses.hpPct() / 100.0d),
                AttributeModifier.Operation.ADD_SCALAR);
        setModifier(
                pet,
                Attribute.MOVEMENT_SPEED,
                keys.bondSpeedMod,
                speedMult,
                AttributeModifier.Operation.ADD_SCALAR);
        setModifier(
                pet,
                Attribute.MOVEMENT_SPEED,
                keys.buildSpeedMod,
                bonuses == null ? 0.0d : (bonuses.speedPct() / 100.0d),
                AttributeModifier.Operation.ADD_SCALAR);
        setModifier(
                pet,
                Attribute.KNOCKBACK_RESISTANCE,
                keys.affixKbMod,
                Math.min(1.0d, affixKbPct / 100.0d),
                AttributeModifier.Operation.ADD_NUMBER);
        setModifier(
                pet,
                Attribute.KNOCKBACK_RESISTANCE,
                keys.buildKbMod,
                bonuses == null ? 0.0d : Math.min(1.0d, bonuses.knockbackPct() / 100.0d),
                AttributeModifier.Operation.ADD_NUMBER);

        double newMax = maxHealthOf(pet);
        if (wasFull && newMax > oldMax) {
            pet.setHealth(newMax);
        } else if (pet.getHealth() > newMax) {
            pet.setHealth(newMax);
        }
        if (record != null) {
            record.setLastMaxHp(newMax);
            record.setLastHp(pet.getHealth());
        }
    }

    public int remainingCallCooldownSec(UUID ownerId) {
        return remainingSeconds(callCooldownUntil.get(ownerId));
    }

    public int remainingReviveCooldownSec(UUID ownerId) {
        return remainingSeconds(reviveCooldownUntil.get(ownerId));
    }

    public int remainingTreatCooldownSec(PetRecord record) {
        if (record == null || record.lastTreatAtMs() <= 0L) {
            return 0;
        }
        long until = record.lastTreatAtMs() + settings.treatCooldownSeconds() * 1000L;
        return remainingSeconds(until);
    }

    public int remainingPetCooldownSec(PetRecord record) {
        return remainingPetCooldownSec(record, System.currentTimeMillis());
    }

    public int remainingPetCooldownSec(PetRecord record, long nowMs) {
        if (record == null || record.lastPettedAtMs() <= 0L) {
            return 0;
        }
        PetBuildCatalog.EffectiveBonuses b = record.effectiveBonuses(nowMs);
        int cdSec = Math.max(15, PetBuildCatalog.PETTING_COOLDOWN_SEC - b.pettingCooldownReductionSec());
        long until = record.lastPettedAtMs() + cdSec * 1000L;
        if (until <= nowMs) {
            return 0;
        }
        return (int) Math.ceil((until - nowMs) / 1000.0d);
    }

    public ActionResult archivePet(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        if (isLedgerBlocked()) {
            return ledgerBlockedResult("archivePet");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null) {
            return new ActionResult(false, "対象のペットが見つかりません");
        }
        if (record.archived()) {
            return new ActionResult(false, record.name() + " はすでに非表示リストに入っています");
        }
        if (record.inSoul()) {
            return new ActionResult(false, "魂の控えにいるペットは非表示にできません");
        }
        Entity live = Bukkit.getEntity(petId);
        if (record.backpack()
                || petId.equals(visualService.backpackPetOf(owner.getUniqueId()))
                || (live != null && (visualService.isInBackpack(live) || owner.getPassengers().contains(live)))) {
            return new ActionResult(false, "抱っこ・リュック中のペットは非表示にできません（Shift+Fで下ろしてください）");
        }
        if (registryStore.archivedCount(owner.getUniqueId()) >= PetBuildCatalog.MAX_ARCHIVED_PETS) {
            return new ActionResult(false, "非表示リストの上限（" + PetBuildCatalog.MAX_ARCHIVED_PETS + "匹）に達しています");
        }
        PetOperationJournal.OpHandle handle =
                beginPetOp("ARCHIVE", petId, owner.getUniqueId(), petOpHash("ARCHIVE", petId.toString()), "-", "-");
        if (handle == null) {
            return ledgerBlockedResult("archivePet");
        }
        if (!processingPetOp(handle)) {
            return ledgerHeldResult("archivePet", handle);
        }
        record.setArchived(true);
        if (!saveAndConfirmPetOp(handle)) {
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        notifyOwnerUpdated(owner.getUniqueId());
        return new ActionResult(
                true,
                record.name() + " を一覧から非表示にしました（実体・装備・成長データはそのまま保持されます）");
    }

    public ActionResult unarchivePet(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        if (isLedgerBlocked()) {
            return ledgerBlockedResult("unarchivePet");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null) {
            return new ActionResult(false, "対象のペットが見つかりません");
        }
        if (!record.archived()) {
            return new ActionResult(false, record.name() + " はすでに一覧に表示されています");
        }
        if (registryStore.activeRegisteredCount(owner.getUniqueId()) >= settings.maxPetsPerPlayer()) {
            return new ActionResult(
                    false,
                    "活動一覧の上限（" + settings.maxPetsPerPlayer() + "匹）に達しているため再表示できません");
        }
        PetOperationJournal.OpHandle handle =
                beginPetOp("UNARCHIVE", petId, owner.getUniqueId(), petOpHash("UNARCHIVE", petId.toString()), "-", "-");
        if (handle == null) {
            return ledgerBlockedResult("unarchivePet");
        }
        if (!processingPetOp(handle)) {
            return ledgerHeldResult("unarchivePet", handle);
        }
        record.setArchived(false);
        if (!saveAndConfirmPetOp(handle)) {
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        notifyOwnerUpdated(owner.getUniqueId());
        return new ActionResult(true, record.name() + " を一覧に再表示しました");
    }

    public ActionResult performPetting(Player owner, UUID petId, boolean washiwashi, boolean emitEmote) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        if (isLedgerBlocked()) {
            return ledgerBlockedResult("performPetting");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || record.inSoul()) {
            return new ActionResult(false, "なでられるペットが見つかりません");
        }
        Entity entity = Bukkit.getEntity(petId);
        if (!(entity instanceof LivingEntity living) || !living.isValid() || living.isDead() || !isNear(owner, living)) {
            return new ActionResult(false, "ペットが近くにいません（24m以内／呼び寄せ後に実行してください）");
        }
        long now = System.currentTimeMillis();
        PetBuildCatalog.EffectiveBonuses bonuses = record.effectiveBonuses(now);
        long happyDurationMs = (PetBuildCatalog.HAPPY_BASE_DURATION_SEC + bonuses.happyDurationBonusSec()) * 1000L;
        int cdRem = remainingPetCooldownSec(record, now);
        PetOperationJournal.OpHandle handle =
                beginPetOp(
                        "PETTING",
                        petId,
                        owner.getUniqueId(),
                        petOpHash("PETTING", petId.toString(), String.valueOf(washiwashi), String.valueOf(now)),
                        "-",
                        "-");
        if (handle == null) {
            return ledgerBlockedResult("performPetting");
        }
        if (!processingPetOp(handle)) {
            return ledgerHeldResult("performPetting", handle);
        }
        int gainedXp = 0;
        boolean fxAllowed = (now - lastPettingFxAt.getOrDefault(petId, 0L)) >= 2_500L;
        boolean mutated = false;
        if (cdRem <= 0) {
            record.setHappyUntilMs(Math.max(record.happyUntilMs(), now + happyDurationMs));
            record.setLastPettedAtMs(now);
            int baseXp = washiwashi ? PetBuildCatalog.WASHI_PET_XP : PetBuildCatalog.SOFT_PET_XP;
            gainedXp = grantBondXpInternal(owner.getUniqueId(), living, record, baseXp, false);
            mutated = true;
            lastPettingFxAt.put(petId, now);
        } else if (fxAllowed) {
            record.setHappyUntilMs(Math.max(record.happyUntilMs(), now + happyDurationMs));
            lastPettingFxAt.put(petId, now);
            mutated = true;
        }
        if (mutated && !saveAndConfirmPetOp(handle)) {
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!mutated) {
            denyPetOp(handle, "NO_MUTATION");
        }
        if (cdRem <= 0 || fxAllowed) {
            spawnPettingCelebration(living, washiwashi);
        }
        if (cdRem <= 0) {
            // B-287: クールダウン外で実際に絆XP付与＋耐久保存成功が確定したときのみ記録する。
            markGuidePetStep(owner);
        }
        syncEntityAttributes(living, record, safeReadGear(living));
        if (mutated) {
            notifyOwnerUpdated(owner.getUniqueId());
        }
        if (emitEmote && quickPetEmoteListener != null) {
            quickPetEmoteListener.onQuickPet(owner, living, washiwashi, true);
        }
        int happyMin = Math.max(1, (int) Math.round((record.happyUntilMs() - now) / 60_000.0d));
        String verb = washiwashi ? "を両手でわしゃわしゃした！" : "を優しくなでた！";
        if (gainedXp > 0) {
            return new ActionResult(
                    true,
                    record.name() + verb + "（絆XP +" + gainedXp + " / ご機嫌 " + happyMin + "分）");
        }
        return new ActionResult(
                true,
                record.name() + verb + "（ご機嫌 " + happyMin + "分更新 / 次XPまであと " + cdRem + "秒）");
    }

    public boolean canPetWildOrMount(LivingEntity living, UUID playerId) {
        if (living == null || playerId == null || !living.isValid() || living.isDead()) {
            return false;
        }
        if (living.isInvisible() || living.isInvulnerable() || living.hasMetadata("NPC")) {
            return false;
        }
        if (!living.getPassengers().isEmpty()) {
            return false;
        }
        EntityType type = living.getType();
        if (!PettableAnimals.isSupportedAnimal(type)) {
            return false;
        }
        if (PettableAnimals.hasProtectedNpcTag(living.getScoreboardTags())) {
            return false;
        }
        if (living instanceof Mob mob && mob.getTarget() != null) {
            return false;
        }
        if (living instanceof Wolf wolf && wolf.isAngry()) {
            return false;
        }
        if (living instanceof org.bukkit.entity.Rabbit rabbit
                && rabbit.getRabbitType() == org.bukkit.entity.Rabbit.Type.THE_KILLER_BUNNY) {
            return false;
        }
        if (living instanceof org.bukkit.entity.Bee bee && bee.getAnger() > 0) {
            return false;
        }
        if (PetSpecies.isSupportedPet(type)
                && PetOwnership.isOwnedByAnyone(living, keys.petOwner)
                && !isOwnedBy(living, playerId)) {
            return false;
        }
        return true;
    }

    public ActionResult performWildOrMountPetting(
            Player player, LivingEntity living, boolean washiwashi, boolean emitEmote) {
        if (player == null || living == null || player.isInsideVehicle()) {
            return new ActionResult(false, "なでられるどうぶつが見つかりません");
        }
        if (!canPetWildOrMount(living, player.getUniqueId())) {
            return new ActionResult(false, "いまはこのどうぶつをなでられません");
        }
        if (!living.getWorld().equals(player.getWorld())) {
            return new ActionResult(false, "どうぶつが近くにいません");
        }
        double maxDistSq = PettableAnimals.maxPetDistanceSquared(living.getWidth(), living.getHeight());
        if (living.getLocation().distanceSquared(player.getLocation()) > maxDistSq) {
            return new ActionResult(false, "もう少し近づいてなでてみてください");
        }
        long now = System.currentTimeMillis();
        UUID entityId = living.getUniqueId();
        long cdUntil = animalPetCooldownUntil.getOrDefault(entityId, 0L);
        boolean cdReady = now >= cdUntil;
        boolean fxAllowed = (now - lastPettingFxAt.getOrDefault(entityId, 0L)) >= 2_500L;
        boolean isMount = PettableAnimals.isRideableMount(living.getType());
        boolean grantedMountBuff = false;
        if (lastPettingFxAt.size() > 512) {
            long fxCutoff = now - 60_000L;
            lastPettingFxAt.entrySet().removeIf(e -> e.getValue() < fxCutoff);
        }
        if (cdReady) {
            if (animalPetCooldownUntil.size() > 512) {
                animalPetCooldownUntil.entrySet().removeIf(e -> e.getValue() <= now);
            }
            animalPetCooldownUntil.put(entityId, now + PettableAnimals.ANIMAL_PET_COOLDOWN_MS);
            lastPettingFxAt.put(entityId, now);
            AttributeInstance maxHpAttr = living.getAttribute(Attribute.MAX_HEALTH);
            double maxHp = maxHpAttr != null ? maxHpAttr.getValue() : 20.0d;
            double healAmt = isMount ? PettableAnimals.MOUNT_HEAL_HP : PettableAnimals.ANIMAL_HEAL_HP;
            living.setHealth(Math.min(maxHp, living.getHealth() + healAmt));
            if (isMount && washiwashi) {
                living.addPotionEffect(
                        new PotionEffect(
                                PotionEffectType.SPEED,
                                PettableAnimals.MOUNT_HAPPY_SPEED_TICKS,
                                0,
                                false,
                                false,
                                true));
                grantedMountBuff = true;
            }
            spawnPettingCelebration(living, washiwashi);
        } else if (fxAllowed) {
            lastPettingFxAt.put(entityId, now);
            spawnPettingCelebration(living, washiwashi);
        }
        if (emitEmote && quickPetEmoteListener != null) {
            quickPetEmoteListener.onQuickPet(player, living, washiwashi, true);
        }
        Component custom = living.customName();
        String label =
                custom != null
                        ? PlainTextComponentSerializer.plainText().serialize(custom).trim()
                        : "";
        if (label.isEmpty()) {
            label = PettableAnimals.displayName(living.getType());
        }
        String verb = washiwashi ? "を両手でわしゃわしゃした！" : "を優しくなでた！";
        if (grantedMountBuff) {
            return new ActionResult(true, label + verb + "（ご機嫌ダッシュ 3分 / HP回復）");
        }
        return new ActionResult(true, label + verb + " ♥");
    }

    public void awakenPetAsync(Player owner, UUID petId, Consumer<ActionResult> onComplete) {
        if (owner == null || !owner.isOnline() || petId == null) {
            onComplete.accept(new ActionResult(false, "ペットが見つかりません"));
            return;
        }
        if (isLedgerBlocked()) {
            onComplete.accept(ledgerBlockedResult("awakenPetAsync"));
            return;
        }
        UUID ownerId = owner.getUniqueId();
        PetRecord record = ownedRecord(ownerId, petId);
        if (record == null || record.inSoul()) {
            onComplete.accept(new ActionResult(false, "対象のペットが見つかりません"));
            return;
        }
        if (record.archived()) {
            onComplete.accept(new ActionResult(false, "非表示中のペットは覚醒できません（一覧に戻してから実行してください）"));
            return;
        }
        int currentStars = record.awakeningStars();
        if (currentStars >= PetBuildCatalog.MAX_AWAKENING_STARS) {
            onComplete.accept(new ActionResult(false, record.name() + " はすでに最大覚醒（★5）です"));
            return;
        }
        int reqLv = PetBuildCatalog.maxLevelForStars(currentStars);
        if (record.bondLevel() < reqLv) {
            onComplete.accept(new ActionResult(false, "覚醒には絆 Lv." + reqLv + " 到達が必要です（現在 Lv." + record.bondLevel() + "）"));
            return;
        }
        int nextStars = currentStars + 1;
        int costShards = PetBuildCatalog.awakenCostShards(nextStars);
        long costCoins = PetBuildCatalog.awakenCostCoins(nextStars);
        // Entry economy gates before any inventory touch or journal begin (Dot audit P1 for
        // the capability term): an unproven serialized-handoff adapter refuses paid awaken
        // with zero ops, zero charge and no shard count/consume.
        if (economy == null || economy.isStopped()) {
            onComplete.accept(new ActionResult(false, "経済システムに接続できません"));
            return;
        }
        if (plugin != null && !plugin.isEnabled()) {
            onComplete.accept(new ActionResult(false, SERVICE_STOPPED_MESSAGE));
            return;
        }
        if (!economy.supportsSerializedHandoff()) {
            onComplete.accept(new ActionResult(false, PAID_DISABLED_MESSAGE));
            return;
        }
        int ownedShards = PetReviveShard.countInInventory(owner.getInventory(), keys.reviveShard);
        if (ownedShards < costShards) {
            onComplete.accept(new ActionResult(false, "「魂の結晶」が不足しています（必要: " + costShards + "個 / 所持: " + ownedShards + "個）"));
            return;
        }
        if (!economyTxInFlight.add(ownerId)) {
            onComplete.accept(new ActionResult(false, "別の強化処理を実行中です。少しお待ちください"));
            return;
        }
        boolean handed = false;
        PetOperationJournal.OpHandle awakenHandle = null;
        PetOperationJournal.OpHandle awakenChargeHandle = null;
        try {
            long minor = PetBuildCatalog.coinsToMinor(costCoins, currencyScale());
            String idem = petId + "-s" + nextStars + "-" + UUID.randomUUID().toString().substring(0, 8);
            awakenHandle =
                    beginPetOp(
                            "AWAKEN",
                            petId,
                            ownerId,
                            petOpHash("AWAKEN", petId.toString(), String.valueOf(nextStars), String.valueOf(minor)),
                            idem,
                            idem + "-refund");
            if (awakenHandle == null) {
                onComplete.accept(ledgerBlockedResult("awakenPetAsync"));
                return;
            }
            if (!processingPetOp(awakenHandle)) {
                onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                return;
            }
            final PetOperationJournal.OpHandle handle = awakenHandle;
            // P1-2: billing is a PAY_CHARGE child op (fixed key = the charge idempotency key,
            // durable PROCESSING before the single dispatch), never the parent key alone.
            awakenChargeHandle = beginChargeChildPetOp(handle, minor);
            if (awakenChargeHandle == null) {
                markPetOpUnknown(handle, "CHARGE_BEGIN_FAILED");
                onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                return;
            }
            if (!processingPetOp(awakenChargeHandle)) {
                if (opsJournal() != null
                        && opsJournal().stateOf(awakenChargeHandle.opId())
                                == PetOperationJournal.State.DENIED) {
                    denyPetOp(handle, "CHARGE_PRE_EFFECT_DENIED");
                } else {
                    markPetOpUnknown(handle, "CHARGE_PROCESSING_FAILED");
                }
                onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                return;
            }
            final PetOperationJournal.OpHandle chargeHandle = awakenChargeHandle;
            // §8.1 serial boundary: re-adjudicate parent+stage at the real handoff point.
            if (!petOpReadyForHandoff(handle, chargeHandle)) {
                markPetOpUnknown(chargeHandle, "CHARGE_HANDOFF_GATE");
                markPetOpUnknown(handle, "CHARGE_HANDOFF_GATE");
                onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                return;
            }
            // Stop recheck at the real dispatch point (after the journal handoff gate): a stop
            // landing here must send no charge and hold child+parent UNKNOWN. This is only the
            // same-thread fast path — the authoritative adjudication is petDispatchGate evaluated
            // inside the shared economy dispatch boundary at post start (Dot audit 5cbcc32f).
            if (isStopped()
                    || economy.isStopped()
                    || !economy.supportsSerializedHandoff()
                    || (plugin != null && !plugin.isEnabled())) {
                markPetOpUnknown(chargeHandle, "STOPPED_BEFORE_CHARGE_DISPATCH");
                markPetOpUnknown(handle, "STOPPED_BEFORE_CHARGE_DISPATCH");
                onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                return;
            }
            economy.chargeSinkHandoffResultAsync(ownerId, minor, "pet_awaken_s" + nextStars, chargeHandle.chargeKey(), chargeResult -> {
                EconomyClient.ChargeOutcome outcome = chargeResult == null ? null : chargeResult.outcome();
                OnceNotifier notifyOnce = new OnceNotifier(onComplete);
                PetOperationJournal.OpHandle consumeChild = null;
                try {
                    if (holdChargedOpAfterStop(handle, chargeHandle, outcome, notifyOnce)) {
                        return;
                    }
                    if (outcome == EconomyClient.ChargeOutcome.EXPLICIT_REJECTED) {
                        // Proven no-charge rejection only: child+parent DENIED, never held.
                        // The shortage wording is used only for a Core-confirmed shortage;
                        // every other explicit reason gets the fixed generic text (f9492460 P2).
                        denyPetOp(chargeHandle, "INSUFFICIENT_OR_REJECTED");
                        denyPetOp(handle, "INSUFFICIENT_OR_REJECTED");
                        notifyOnce.accept(new ActionResult(
                                false,
                                chargeRejectedMessage(
                                        chargeResult,
                                        "コインが不足しています（必要: " + formatCoins(costCoins) + " C）")));
                        return;
                    }
                    if (outcome != EconomyClient.ChargeOutcome.CHARGED) {
                        // UNKNOWN (or a misbehaving null): never inferred from a balance
                        // read — child+parent UNKNOWN for same-key reconciliation only.
                        markPetOpUnknown(chargeHandle, "CHARGE_UNKNOWN");
                        markPetOpUnknown(handle, "CHARGE_UNKNOWN");
                        notifyOnce.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                        return;
                    }
                    // Durable-confirm the billing child before any further effect; a generation
                    // mismatch here keeps the child UNKNOWN as the reconciliation evidence.
                    if (!petOpStillValid(chargeHandle)
                            || chargeHandle.generation() != handle.generation()
                            || !confirmPetOp(chargeHandle)) {
                        markPetOpUnknown(chargeHandle, "CHARGE_CONFIRM_FAILED");
                        markPetOpUnknown(handle, "CHARGE_CONFIRM_FAILED");
                        notifyOnce.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                        return;
                    }
                    Player online = Bukkit.getPlayer(ownerId);
                    PetRecord fresh = ownedRecord(ownerId, petId);
                    // §8.5: a generation/state/journal mismatch after a confirmed charge holds the
                    // op UNKNOWN — it never auto-refunds on charge evidence alone. Compensation
                    // (separate child op) runs only when non-delivery is proven in-generation.
                    if (!petOpStillValid(handle)) {
                        markPetOpUnknown(handle, "STATE_CHANGED_AFTER_CHARGE");
                        notifyOnce.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                        return;
                    }
                    boolean validState =
                            online != null
                                    && online.isOnline()
                                    && !online.isDead()
                                    && fresh != null
                                    && !fresh.inSoul()
                                    && !fresh.archived()
                                    && fresh.awakeningStars() == currentStars
                                    && fresh.bondLevel() >= reqLv;
                    if (!validState) {
                        compensateChargedPetOp(
                                handle, chargeHandle, ownerId, minor, "pet_awaken_refund",
                                "覚醒条件を満たさなくなったためコインを返金しました", notifyOnce);
                        return;
                    }
                    // P1-2: soul-shard consumption is a CONSUME child op (fixed stage/key,
                    // durable PROCESSING before the consume, before/after count verification).
                    // consumeMultiple is all-or-nothing, so a false call with an unchanged count
                    // proves no shard was consumed (DENIED-eligible); anything else is UNKNOWN.
                    consumeChild =
                            beginChildPetOp(
                                    handle,
                                    "CONSUME",
                                    handle.kind(),
                                    petOpHash(
                                            handle.opId(),
                                            "CONSUME",
                                            keys == null ? "-" : keys.reviveShard.toString(),
                                            String.valueOf(costShards)),
                                    handle.chargeKey() + "-consume",
                                    "-");
                    if (consumeChild == null) {
                        markPetOpUnknown(handle, "CONSUME_BEGIN_FAILED");
                        notifyOnce.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                        return;
                    }
                    if (!processingPetOp(consumeChild)) {
                        markPetOpUnknown(handle, "CONSUME_PROCESSING_FAILED");
                        notifyOnce.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                        return;
                    }
                    if (!petOpReadyForHandoff(handle, consumeChild)) {
                        markPetOpUnknown(consumeChild, "CONSUME_HANDOFF_GATE");
                        markPetOpUnknown(handle, "CONSUME_HANDOFF_GATE");
                        notifyOnce.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                        return;
                    }
                    int shardsBefore = -1;
                    int shardsAfter = -1;
                    boolean consumeCallOk = false;
                    boolean shardCountsOk = true;
                    try {
                        shardsBefore =
                                PetReviveShard.countInInventory(online.getInventory(), keys.reviveShard);
                        consumeCallOk =
                                PetReviveShard.consumeMultiple(online.getInventory(), keys.reviveShard, costShards);
                        shardsAfter =
                                PetReviveShard.countInInventory(online.getInventory(), keys.reviveShard);
                    } catch (RuntimeException ex) {
                        shardCountsOk = false;
                    }
                    ShardConsumeVerdict consumeVerdict =
                            judgeShardConsumeVerified(
                                    shardCountsOk, consumeCallOk, shardsBefore, shardsAfter, costShards);
                    if (consumeVerdict == ShardConsumeVerdict.PROVEN_NOT_CONSUMED) {
                        denyPetOp(consumeChild, "SHARD_NOT_CONSUMED");
                        compensateChargedPetOp(
                                handle, chargeHandle, ownerId, minor, "pet_awaken_refund",
                                "覚醒条件を満たさなくなったためコインを返金しました", notifyOnce);
                        return;
                    }
                    if (consumeVerdict != ShardConsumeVerdict.CONSUMED_VERIFIED
                            || !confirmPetOp(consumeChild)) {
                        markPetOpUnknown(consumeChild, "CONSUME_UNKNOWN");
                        markPetOpUnknown(handle, "CONSUME_UNKNOWN");
                        notifyOnce.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                        return;
                    }
                    fresh.setAwakeningStars(nextStars);
                    Entity live = Bukkit.getEntity(petId);
                    if (live instanceof LivingEntity living && living.isValid() && !living.isDead()) {
                        syncEntityAttributes(living, fresh, safeReadGear(living));
                    }
                    if (!saveAndConfirmPetOpAfterChildren(handle, chargeHandle, consumeChild)) {
                        notifyOnce.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                        return;
                    }
                    // §8.5 common order: success FX only after the parent OP_CONFIRMED above.
                    Entity fxLive = Bukkit.getEntity(petId);
                    if (fxLive instanceof LivingEntity fxLiving && fxLiving.isValid() && !fxLiving.isDead()) {
                        fxLiving.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, fxLiving.getLocation().add(0, 0.9, 0), 24, 0.4, 0.4, 0.4, 0.12);
                        fxLiving.getWorld().playSound(fxLiving.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.7f, 1.25f);
                    }
                    notifyOwnerUpdated(ownerId);
                    String extra = nextStars == 3 ? " / アクセ枠2＆Tier4解放！" : (nextStars == 5 ? " / ★5星オーラ解放！" : "");
                    notifyOnce.accept(new ActionResult(
                            true,
                            fresh.name() + " が ★" + nextStars + " に覚醒！（上限 Lv." + PetBuildCatalog.maxLevelForStars(nextStars) + extra + "）"));
                } catch (RuntimeException ex) {
                    // Savant P2: an unexpected callback exception holds child+parent UNKNOWN
                    // (never left PROCESSING with the in-flight slot freed); an already-notified
                    // branch is neither re-notified nor rewritten.
                    if (!notifyOnce.notified()) {
                        markPetOpUnknownOnCallbackException(consumeChild);
                        markPetOpUnknownOnCallbackException(chargeHandle);
                        markPetOpUnknownOnCallbackException(handle);
                        notifyOnce.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                    }
                } finally {
                    economyTxInFlight.remove(ownerId);
                }
            }, petDispatchGate(handle, chargeHandle));
            handed = true;
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Pet awaken charge dispatch failed (" + ex.getClass().getSimpleName() + ")");
            if (awakenHandle != null) {
                if (awakenChargeHandle != null) {
                    markPetOpUnknown(awakenChargeHandle, "CHARGE_DISPATCH_FAILED");
                }
                markPetOpUnknown(awakenHandle, "CHARGE_DISPATCH_FAILED");
                onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
            } else {
                onComplete.accept(new ActionResult(false, "経済処理の開始に失敗しました。少し待ってから再試行してください"));
            }
        } finally {
            if (!handed) {
                economyTxInFlight.remove(ownerId);
            }
        }
    }

    public void setBuildPathAsync(
            Player owner, UUID petId, PetBuildCatalog.BuildPath targetPath, Consumer<ActionResult> onComplete) {
        if (owner == null || !owner.isOnline() || petId == null || targetPath == null || targetPath == PetBuildCatalog.BuildPath.NONE) {
            onComplete.accept(new ActionResult(false, "有効なビルド系統を指定してください"));
            return;
        }
        if (isLedgerBlocked()) {
            onComplete.accept(ledgerBlockedResult("setBuildPathAsync"));
            return;
        }
        UUID ownerId = owner.getUniqueId();
        PetRecord record = ownedRecord(ownerId, petId);
        if (record == null || record.inSoul()) {
            onComplete.accept(new ActionResult(false, "対象のペットが見つかりません"));
            return;
        }
        if (record.archived()) {
            onComplete.accept(new ActionResult(false, "非表示中のペットはビルド変更できません（一覧に戻してから実行してください）"));
            return;
        }
        if (record.buildPath() == targetPath) {
            onComplete.accept(new ActionResult(false, "すでに「" + targetPath.japaneseLabel() + "」系統です"));
            return;
        }
        if (record.buildPath() == PetBuildCatalog.BuildPath.NONE) {
            PetOperationJournal.OpHandle freeHandle =
                    beginPetOp(
                            "SET_BUILD_PATH",
                            petId,
                            ownerId,
                            petOpHash("SET_BUILD_PATH", petId.toString(), targetPath.name(), "FREE"),
                            "-",
                            "-");
            if (freeHandle == null) {
                onComplete.accept(ledgerBlockedResult("setBuildPathAsync"));
                return;
            }
            if (!processingPetOp(freeHandle)) {
                onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                return;
            }
            record.setBuildPath(targetPath);
            syncLiveById(petId, record);
            if (!saveAndConfirmPetOp(freeHandle)) {
                onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                return;
            }
            notifyOwnerUpdated(ownerId);
            onComplete.accept(new ActionResult(true, record.name() + " のビルド系統を「" + targetPath.japaneseLabel() + "」に設定しました（初回無料）"));
            return;
        }
        if (economy == null || economy.isStopped() || (plugin != null && !plugin.isEnabled())) {
            onComplete.accept(new ActionResult(false, "経済システムに接続できません"));
            return;
        }
        // Paid branch only (Dot audit P1): the free first-time path above never reaches here.
        // An unproven serialized-handoff adapter refuses before journal begin, charge, grant
        // or notification — zero dispatch, no op created.
        if (!economy.supportsSerializedHandoff()) {
            onComplete.accept(new ActionResult(false, PAID_DISABLED_MESSAGE));
            return;
        }
        if (!economyTxInFlight.add(ownerId)) {
            onComplete.accept(new ActionResult(false, "別の強化処理を実行中です。少しお待ちください"));
            return;
        }
        PetBuildCatalog.BuildPath prevPath = record.buildPath();
        long costCoins = PetBuildCatalog.PATH_SWITCH_COST_COINS;
        boolean handed = false;
        PetOperationJournal.OpHandle pathHandle = null;
        PetOperationJournal.OpHandle pathChargeHandle = null;
        try {
            long minor = PetBuildCatalog.coinsToMinor(costCoins, currencyScale());
            String idem = petId + "-path-" + targetPath.name() + "-" + UUID.randomUUID().toString().substring(0, 8);
            pathHandle =
                    beginPetOp(
                            "SET_BUILD_PATH",
                            petId,
                            ownerId,
                            petOpHash("SET_BUILD_PATH", petId.toString(), targetPath.name(), String.valueOf(minor)),
                            idem,
                            idem + "-refund");
            if (pathHandle == null) {
                onComplete.accept(ledgerBlockedResult("setBuildPathAsync"));
                return;
            }
            if (!processingPetOp(pathHandle)) {
                onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                return;
            }
            final PetOperationJournal.OpHandle handle = pathHandle;
            // P1-2: billing is a PAY_CHARGE child op (fixed key, durable PROCESSING before the
            // single dispatch), never the parent key alone.
            pathChargeHandle = beginChargeChildPetOp(handle, minor);
            if (pathChargeHandle == null) {
                markPetOpUnknown(handle, "CHARGE_BEGIN_FAILED");
                onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                return;
            }
            if (!processingPetOp(pathChargeHandle)) {
                if (opsJournal() != null
                        && opsJournal().stateOf(pathChargeHandle.opId())
                                == PetOperationJournal.State.DENIED) {
                    denyPetOp(handle, "CHARGE_PRE_EFFECT_DENIED");
                } else {
                    markPetOpUnknown(handle, "CHARGE_PROCESSING_FAILED");
                }
                onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                return;
            }
            final PetOperationJournal.OpHandle chargeHandle = pathChargeHandle;
            if (!petOpReadyForHandoff(handle, chargeHandle)) {
                markPetOpUnknown(chargeHandle, "CHARGE_HANDOFF_GATE");
                markPetOpUnknown(handle, "CHARGE_HANDOFF_GATE");
                onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                return;
            }
            // Stop recheck at the real dispatch point (see awaken): fast path only; the
            // authoritative gate is petDispatchGate inside the shared economy dispatch boundary.
            if (isStopped()
                    || economy.isStopped()
                    || !economy.supportsSerializedHandoff()
                    || (plugin != null && !plugin.isEnabled())) {
                markPetOpUnknown(chargeHandle, "STOPPED_BEFORE_CHARGE_DISPATCH");
                markPetOpUnknown(handle, "STOPPED_BEFORE_CHARGE_DISPATCH");
                onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                return;
            }
            economy.chargeSinkHandoffResultAsync(ownerId, minor, "pet_build_switch", chargeHandle.chargeKey(), chargeResult -> {
                EconomyClient.ChargeOutcome outcome = chargeResult == null ? null : chargeResult.outcome();
                OnceNotifier notifyOnce = new OnceNotifier(onComplete);
                try {
                    if (holdChargedOpAfterStop(handle, chargeHandle, outcome, notifyOnce)) {
                        return;
                    }
                    if (outcome == EconomyClient.ChargeOutcome.EXPLICIT_REJECTED) {
                        denyPetOp(chargeHandle, "INSUFFICIENT_OR_REJECTED");
                        denyPetOp(handle, "INSUFFICIENT_OR_REJECTED");
                        notifyOnce.accept(new ActionResult(
                                false,
                                chargeRejectedMessage(
                                        chargeResult,
                                        "コインが不足しています（系統切替: " + formatCoins(costCoins) + " C）")));
                        return;
                    }
                    if (outcome != EconomyClient.ChargeOutcome.CHARGED) {
                        markPetOpUnknown(chargeHandle, "CHARGE_UNKNOWN");
                        markPetOpUnknown(handle, "CHARGE_UNKNOWN");
                        notifyOnce.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                        return;
                    }
                    if (!petOpStillValid(chargeHandle)
                            || chargeHandle.generation() != handle.generation()
                            || !confirmPetOp(chargeHandle)) {
                        markPetOpUnknown(chargeHandle, "CHARGE_CONFIRM_FAILED");
                        markPetOpUnknown(handle, "CHARGE_CONFIRM_FAILED");
                        notifyOnce.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                        return;
                    }
                    Player online = Bukkit.getPlayer(ownerId);
                    PetRecord fresh = ownedRecord(ownerId, petId);
                    // §8.5: generation/journal mismatch after charge -> UNKNOWN hold, no auto-refund.
                    if (!petOpStillValid(handle)) {
                        markPetOpUnknown(handle, "STATE_CHANGED_AFTER_CHARGE");
                        notifyOnce.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                        return;
                    }
                    if (online == null
                            || !online.isOnline()
                            || online.isDead()
                            || fresh == null
                            || fresh.inSoul()
                            || fresh.archived()
                            || fresh.buildPath() != prevPath) {
                        compensateChargedPetOp(
                                handle, chargeHandle, ownerId, minor, "pet_build_switch_refund",
                                "状態が変わったため切替コインを返金しました", notifyOnce);
                        return;
                    }
                    fresh.setBuildPath(targetPath);
                    syncLiveById(petId, fresh);
                    if (!saveAndConfirmPetOpAfterChildren(handle, chargeHandle)) {
                        notifyOnce.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                        return;
                    }
                    notifyOwnerUpdated(ownerId);
                    notifyOnce.accept(new ActionResult(
                            true,
                            fresh.name() + " のビルド系統を「" + targetPath.japaneseLabel() + "」へ切り替えました（" + formatCoins(costCoins) + " C）"));
                } catch (RuntimeException ex) {
                    // Savant P2: an unexpected callback exception holds child+parent UNKNOWN
                    // (never left PROCESSING with the in-flight slot freed); an already-notified
                    // branch is neither re-notified nor rewritten.
                    if (!notifyOnce.notified()) {
                        markPetOpUnknownOnCallbackException(chargeHandle);
                        markPetOpUnknownOnCallbackException(handle);
                        notifyOnce.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                    }
                } finally {
                    economyTxInFlight.remove(ownerId);
                }
            }, petDispatchGate(handle, chargeHandle));
            handed = true;
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Pet build switch charge dispatch failed (" + ex.getClass().getSimpleName() + ")");
            if (pathHandle != null) {
                if (pathChargeHandle != null) {
                    markPetOpUnknown(pathChargeHandle, "CHARGE_DISPATCH_FAILED");
                }
                markPetOpUnknown(pathHandle, "CHARGE_DISPATCH_FAILED");
                onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
            } else {
                onComplete.accept(new ActionResult(false, "経済処理の開始に失敗しました。少し待ってから再試行してください"));
            }
        } finally {
            if (!handed) {
                economyTxInFlight.remove(ownerId);
            }
        }
    }

    public ActionResult selectBuildNode(Player owner, UUID petId, PetBuildCatalog.BuildNode node) {
        if (owner == null || petId == null || node == null) {
            return new ActionResult(false, "有効なビルドノードを指定してください");
        }
        if (isLedgerBlocked()) {
            return ledgerBlockedResult("selectBuildNode");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || record.inSoul()) {
            return new ActionResult(false, "対象のペットが見つかりません");
        }
        if (record.archived()) {
            return new ActionResult(false, "非表示中のペットはノード変更できません（一覧に戻してから実行してください）");
        }
        if (record.buildPath() != node.path()) {
            return new ActionResult(false, "現在のビルド系統（" + record.buildPath().japaneseLabel() + "）と一致しないノードです");
        }
        if (!PetBuildCatalog.isTierUnlocked(node.tierIndex(), record.bondLevel(), record.awakeningStars())) {
            return new ActionResult(false, "解放条件（" + PetBuildCatalog.tierUnlockLabel(node.tierIndex()) + "）を満たしていません");
        }
        PetOperationJournal.OpHandle handle =
                beginPetOp(
                        "SELECT_BUILD_NODE",
                        petId,
                        owner.getUniqueId(),
                        petOpHash("SELECT_BUILD_NODE", petId.toString(), node.name()),
                        "-",
                        "-");
        if (handle == null) {
            return ledgerBlockedResult("selectBuildNode");
        }
        if (!processingPetOp(handle)) {
            return ledgerHeldResult("selectBuildNode", handle);
        }
        record.selectBuildNode(node);
        syncLiveById(petId, record);
        if (!saveAndConfirmPetOp(handle)) {
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        notifyOwnerUpdated(owner.getUniqueId());
        return new ActionResult(true, "ノード「" + node.japaneseLabel() + "」をセットしました（" + node.summary() + "）");
    }

    public void buyAccessoryAsync(
            Player owner, UUID petId, PetBuildCatalog.Accessory accessory, Consumer<ActionResult> onComplete) {
        if (owner == null || !owner.isOnline() || petId == null || accessory == null) {
            onComplete.accept(new ActionResult(false, "有効なアクセサリを指定してください"));
            return;
        }
        if (isLedgerBlocked()) {
            onComplete.accept(ledgerBlockedResult("buyAccessoryAsync"));
            return;
        }
        UUID ownerId = owner.getUniqueId();
        PetRecord record = ownedRecord(ownerId, petId);
        if (record == null || record.inSoul()) {
            onComplete.accept(new ActionResult(false, "対象のペットが見つかりません"));
            return;
        }
        if (record.archived()) {
            onComplete.accept(new ActionResult(false, "非表示中のペットはアクセサリを購入できません（一覧に戻してから実行してください）"));
            return;
        }
        if (record.ownsAccessory(accessory)) {
            onComplete.accept(new ActionResult(false, "「" + accessory.japaneseLabel() + "」はすでに所持しています"));
            return;
        }
        if (economy == null || economy.isStopped() || (plugin != null && !plugin.isEnabled())) {
            onComplete.accept(new ActionResult(false, "経済システムに接続できません"));
            return;
        }
        // Dot audit P1: an unproven serialized-handoff adapter refuses before journal begin,
        // charge, grant or notification — zero dispatch, no op created.
        if (!economy.supportsSerializedHandoff()) {
            onComplete.accept(new ActionResult(false, PAID_DISABLED_MESSAGE));
            return;
        }
        if (!economyTxInFlight.add(ownerId)) {
            onComplete.accept(new ActionResult(false, "別の強化処理を実行中です。少しお待ちください"));
            return;
        }
        long costCoins = accessory.costCoins();
        boolean handed = false;
        PetOperationJournal.OpHandle accHandle = null;
        PetOperationJournal.OpHandle accChargeHandle = null;
        try {
            long minor = PetBuildCatalog.coinsToMinor(costCoins, currencyScale());
            String idem = petId + "-acc-" + accessory.name() + "-" + UUID.randomUUID().toString().substring(0, 8);
            accHandle =
                    beginPetOp(
                            "BUY_ACCESSORY",
                            petId,
                            ownerId,
                            petOpHash("BUY_ACCESSORY", petId.toString(), accessory.name(), String.valueOf(minor)),
                            idem,
                            idem + "-refund");
            if (accHandle == null) {
                onComplete.accept(ledgerBlockedResult("buyAccessoryAsync"));
                return;
            }
            if (!processingPetOp(accHandle)) {
                onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                return;
            }
            final PetOperationJournal.OpHandle handle = accHandle;
            // P1-2: billing is a PAY_CHARGE child op (fixed key, durable PROCESSING before the
            // single dispatch), never the parent key alone.
            accChargeHandle = beginChargeChildPetOp(handle, minor);
            if (accChargeHandle == null) {
                markPetOpUnknown(handle, "CHARGE_BEGIN_FAILED");
                onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                return;
            }
            if (!processingPetOp(accChargeHandle)) {
                if (opsJournal() != null
                        && opsJournal().stateOf(accChargeHandle.opId())
                                == PetOperationJournal.State.DENIED) {
                    denyPetOp(handle, "CHARGE_PRE_EFFECT_DENIED");
                } else {
                    markPetOpUnknown(handle, "CHARGE_PROCESSING_FAILED");
                }
                onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                return;
            }
            final PetOperationJournal.OpHandle chargeHandle = accChargeHandle;
            if (!petOpReadyForHandoff(handle, chargeHandle)) {
                markPetOpUnknown(chargeHandle, "CHARGE_HANDOFF_GATE");
                markPetOpUnknown(handle, "CHARGE_HANDOFF_GATE");
                onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                return;
            }
            // Stop recheck at the real dispatch point (see awaken): fast path only; the
            // authoritative gate is petDispatchGate inside the shared economy dispatch boundary.
            if (isStopped()
                    || economy.isStopped()
                    || !economy.supportsSerializedHandoff()
                    || (plugin != null && !plugin.isEnabled())) {
                markPetOpUnknown(chargeHandle, "STOPPED_BEFORE_CHARGE_DISPATCH");
                markPetOpUnknown(handle, "STOPPED_BEFORE_CHARGE_DISPATCH");
                onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                return;
            }
            economy.chargeSinkHandoffResultAsync(ownerId, minor, "pet_acc_" + accessory.name().toLowerCase(Locale.ROOT), chargeHandle.chargeKey(), chargeResult -> {
                EconomyClient.ChargeOutcome outcome = chargeResult == null ? null : chargeResult.outcome();
                OnceNotifier notifyOnce = new OnceNotifier(onComplete);
                try {
                    if (holdChargedOpAfterStop(handle, chargeHandle, outcome, notifyOnce)) {
                        return;
                    }
                    if (outcome == EconomyClient.ChargeOutcome.EXPLICIT_REJECTED) {
                        denyPetOp(chargeHandle, "INSUFFICIENT_OR_REJECTED");
                        denyPetOp(handle, "INSUFFICIENT_OR_REJECTED");
                        notifyOnce.accept(new ActionResult(
                                false,
                                chargeRejectedMessage(
                                        chargeResult,
                                        "コインが不足しています（必要: " + formatCoins(costCoins) + " C）")));
                        return;
                    }
                    if (outcome != EconomyClient.ChargeOutcome.CHARGED) {
                        markPetOpUnknown(chargeHandle, "CHARGE_UNKNOWN");
                        markPetOpUnknown(handle, "CHARGE_UNKNOWN");
                        notifyOnce.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                        return;
                    }
                    if (!petOpStillValid(chargeHandle)
                            || chargeHandle.generation() != handle.generation()
                            || !confirmPetOp(chargeHandle)) {
                        markPetOpUnknown(chargeHandle, "CHARGE_CONFIRM_FAILED");
                        markPetOpUnknown(handle, "CHARGE_CONFIRM_FAILED");
                        notifyOnce.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                        return;
                    }
                    Player online = Bukkit.getPlayer(ownerId);
                    PetRecord fresh = ownedRecord(ownerId, petId);
                    // §8.5: generation/journal mismatch after charge -> UNKNOWN hold, no auto-refund.
                    if (!petOpStillValid(handle)) {
                        markPetOpUnknown(handle, "STATE_CHANGED_AFTER_CHARGE");
                        notifyOnce.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                        return;
                    }
                    if (online == null
                            || !online.isOnline()
                            || online.isDead()
                            || fresh == null
                            || fresh.inSoul()
                            || fresh.archived()
                            || fresh.ownsAccessory(accessory)) {
                        compensateChargedPetOp(
                                handle, chargeHandle, ownerId, minor, "pet_acc_refund",
                                "購入条件を満たさなくなったためコインを返金しました", notifyOnce);
                        return;
                    }
                    fresh.addOwnedAccessory(accessory);
                    boolean autoEquipped = fresh.equipAccessory(accessory);
                    syncLiveById(petId, fresh);
                    if (!saveAndConfirmPetOpAfterChildren(handle, chargeHandle)) {
                        notifyOnce.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                        return;
                    }
                    notifyOwnerUpdated(ownerId);
                    String suffix = autoEquipped ? "＆自動装着しました！" : "（空き枠に装着してください）";
                    notifyOnce.accept(new ActionResult(true, "「" + accessory.japaneseLabel() + "」を購入" + suffix));
                } catch (RuntimeException ex) {
                    // Savant P2: an unexpected callback exception holds child+parent UNKNOWN
                    // (never left PROCESSING with the in-flight slot freed); an already-notified
                    // branch is neither re-notified nor rewritten.
                    if (!notifyOnce.notified()) {
                        markPetOpUnknownOnCallbackException(chargeHandle);
                        markPetOpUnknownOnCallbackException(handle);
                        notifyOnce.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                    }
                } finally {
                    economyTxInFlight.remove(ownerId);
                }
            }, petDispatchGate(handle, chargeHandle));
            handed = true;
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Pet accessory charge dispatch failed (" + ex.getClass().getSimpleName() + ")");
            if (accHandle != null) {
                if (accChargeHandle != null) {
                    markPetOpUnknown(accChargeHandle, "CHARGE_DISPATCH_FAILED");
                }
                markPetOpUnknown(accHandle, "CHARGE_DISPATCH_FAILED");
                onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
            } else {
                onComplete.accept(new ActionResult(false, "経済処理の開始に失敗しました。少し待ってから再試行してください"));
            }
        } finally {
            if (!handed) {
                economyTxInFlight.remove(ownerId);
            }
        }
    }

    /**
     * Charge-callback stop/gate hold (Dot audits 4482520f + 5cbcc32f, P1 capability loss): when the service or
     * economy has stopped, the serialized-handoff capability was lost, the plugin is disabled, or the op is no longer ready for handoff by
     * the time a charge callback arrives, the proven charge fact is preserved (charge child
     * CONFIRMED when the outcome is {@code CHARGED}) but nothing further happens — no item consume, no
     * grant, no refund dispatch and no success notification; parent (and, when the charge fact
     * could not be recorded, the child too) stays UNKNOWN-held for reconciliation. In this
     * stopped/gate-lost context even an {@code EXPLICIT_REJECTED} outcome is held UNKNOWN and
     * must never fall through to the DENIED branch at the callers, because
     * the boundary that was supposed to prove the rejection is exactly what was lost.
     *
     * @return true when the callback was fully handled here and the caller must return
     */
    private boolean holdChargedOpAfterStop(
            PetOperationJournal.OpHandle parent,
            PetOperationJournal.OpHandle chargeChild,
            EconomyClient.ChargeOutcome outcome,
            Consumer<ActionResult> onComplete) {
        boolean stoppedSource =
                stopped
                        || (economy != null && economy.isStopped())
                        || (plugin != null && !plugin.isEnabled());
        // Dot audit P1: a serialized-handoff capability lost after dispatch but before this
        // callback is a boundary rejection, never an insufficient-funds denial — hold UNKNOWN.
        boolean capabilityLost = economy != null && !economy.supportsSerializedHandoff();
        boolean opNoLongerReady = !petOpReadyForHandoff(parent, chargeChild);
        if (!stoppedSource && !capabilityLost && !opNoLongerReady) {
            return false;
        }
        if (outcome == EconomyClient.ChargeOutcome.CHARGED) {
            if (!recordChargeFactAfterStop(parent, chargeChild)) {
                markPetOpUnknown(chargeChild, "STOPPED_CHARGE_FACT_UNRECORDED");
            }
        } else {
            // EXPLICIT_REJECTED / UNKNOWN / null under stop or gate loss: UNKNOWN hold.
            markPetOpUnknown(
                    chargeChild, stoppedSource ? "STOPPED_BEFORE_CHARGE_RESULT" : "CHARGE_GATE_REJECTED");
        }
        markPetOpUnknown(
                parent, stoppedSource ? "STOPPED_AFTER_CHARGE_DISPATCH" : "CHARGE_GATE_REJECTED");
        onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
        return true;
    }

    /**
     * Journal-only record of a proven charge after stop. This deliberately bypasses
     * {@link #confirmPetOp} (which refuses after stop): confirming the child dispatches nothing
     * externally, it only preserves the confirmed-charge evidence for reconciliation.
     */
    private boolean recordChargeFactAfterStop(
            PetOperationJournal.OpHandle parent, PetOperationJournal.OpHandle chargeChild) {
        PetOperationJournal journal = opsJournal();
        return journal != null
                && registryStore != null
                && parent != null
                && chargeChild != null
                && parent.opId().equals(chargeChild.parentOpId())
                && chargeChild.generation() == parent.generation()
                && chargeChild.generation() == registryStore.currentGeneration()
                && journal.stateOf(chargeChild.opId()) == PetOperationJournal.State.PROCESSING
                && journal.confirm(chargeChild);
    }

    /**
     * Compensates a confirmed charge that provably delivered nothing (§8.1/§8.5): the refund runs
     * as a separate compensation child op under the parent, with the parent's fixed refund key,
     * a durable {@code PROCESSING} row before exactly one dispatch, and completion reported only
     * after the child is {@code CONFIRMED} and the parent recorded {@code COMPENSATED} (the
     * parent's original charge effect is preserved, never rewritten to DENIED). Any doubt —
     * generation change, dispatch failure, unknown refund result — holds both ops UNKNOWN with
     * no 「返金済み」 claim and no re-dispatch. Callers must only invoke this when non-delivery
     * was proven in-generation; a confirmed charge alone is never sufficient. Dot audit P1: while
     * the serialized-handoff capability is unproven, this dispatches nothing at all — an
     * outcome-unknown charge is never re-executed or speculatively compensated.
     */
    void compensateChargedPetOp(
            PetOperationJournal.OpHandle parent,
            PetOperationJournal.OpHandle chargeChild,
            UUID ownerId,
            long minor,
            String reason,
            String refundedMessage,
            Consumer<ActionResult> onComplete) {
        if (economy == null || parent == null) {
            markPetOpUnknown(parent, "COMPENSATION_UNAVAILABLE");
            onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
            return;
        }
        if (!petOpStillValid(parent)) {
            markPetOpUnknown(parent, "COMPENSATION_GATE");
            onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
            return;
        }
        // P1-2: compensation is dispatched only on a durably CONFIRMED PAY_CHARGE child plus
        // caller-proven non-delivery. An unconfirmed/mislinked charge child holds UNKNOWN —
        // never a guessed refund.
        PetOperationJournal journal = opsJournal();
        if (chargeChild == null
                || journal == null
                || !parent.opId().equals(chargeChild.parentOpId())
                || chargeChild.generation() != parent.generation()
                || journal.stateOf(chargeChild.opId()) != PetOperationJournal.State.CONFIRMED) {
            markPetOpUnknown(parent, "COMPENSATION_CHARGE_UNCONFIRMED");
            onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
            return;
        }
        PetOperationJournal.OpHandle child =
                beginChildPetOp(
                        parent,
                        "REFUND",
                        parent.kind() + "_COMPENSATE",
                        petOpHash(parent.opId(), "REFUND", parent.refundKey(), String.valueOf(minor)),
                        "-",
                        parent.refundKey());
        if (child == null) {
            markPetOpUnknown(parent, "COMPENSATION_BEGIN_FAILED");
            onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
            return;
        }
        if (!processingPetOp(child)) {
            markPetOpUnknown(parent, "COMPENSATION_PROCESSING_FAILED");
            onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
            return;
        }
        if (!petOpReadyForHandoff(parent, child)) {
            markPetOpUnknown(child, "REFUND_HANDOFF_GATE");
            markPetOpUnknown(parent, "REFUND_HANDOFF_GATE");
            onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
            return;
        }
        // Dot audit P1: with an unproven (or newly lost) serialized-handoff capability no
        // compensation refund is dispatched at all — child+parent stay UNKNOWN-held for
        // reconciliation, with no automatic re-execution, no guessed compensation and no
        // refunded notification. The confirmed charge fact above is preserved as-is.
        if (!economy.supportsSerializedHandoff()) {
            markPetOpUnknown(child, "PAID_HANDOFF_UNPROVEN");
            markPetOpUnknown(parent, "PAID_HANDOFF_UNPROVEN");
            onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
            return;
        }
        // Stop recheck at the real refund dispatch point: after stop no refund is sent and
        // child+parent stay UNKNOWN-held (never a guessed or late compensation). Fast path only;
        // the authoritative adjudication is petDispatchGate inside the shared economy dispatch boundary,
        // and a gate rejection resolves false below, which also holds child+parent UNKNOWN.
        if (isStopped() || economy.isStopped() || (plugin != null && !plugin.isEnabled())) {
            markPetOpUnknown(child, "STOPPED_BEFORE_REFUND_DISPATCH");
            markPetOpUnknown(parent, "STOPPED_BEFORE_REFUND_DISPATCH");
            onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
            return;
        }
        CompletableFuture<Boolean> refundFuture;
        try {
            refundFuture =
                    economy.refundSinkAsync(
                            ownerId, minor, reason, child.refundKey(), petDispatchGate(parent, child));
        } catch (RuntimeException ex) {
            markPetOpUnknown(child, "REFUND_DISPATCH_FAILED");
            markPetOpUnknown(parent, "REFUND_DISPATCH_FAILED");
            onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
            return;
        }
        if (refundFuture == null) {
            markPetOpUnknown(child, "REFUND_UNKNOWN");
            markPetOpUnknown(parent, "REFUND_UNKNOWN");
            onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
            return;
        }
        refundFuture.whenComplete((ok, err) -> {
            Runnable complete =
                    () -> {
                        boolean refunded = err == null && Boolean.TRUE.equals(ok);
                        // A refund completing after stop produces no new side effect: no
                        // confirm, no COMPENSATED aggregate, no owner/success notification.
                        if (refunded
                                && !isStopped()
                                && !economy.isStopped()
                                && petOpStillValid(child)
                                && child.generation() == parent.generation()
                                && confirmPetOp(child)) {
                            if (journal.compensated(parent, child)) {
                                notifyOwnerUpdated(ownerId);
                                onComplete.accept(new ActionResult(false, refundedMessage));
                                return;
                            }
                        }
                        markPetOpUnknown(child, "REFUND_UNKNOWN");
                        markPetOpUnknown(parent, "REFUND_UNKNOWN");
                        onComplete.accept(new ActionResult(false, LEDGER_HELD_MESSAGE));
                    };
            if (plugin != null && plugin.isEnabled()) {
                PluginTasks.runSync(plugin, complete);
            } else {
                complete.run();
            }
        });
    }

    public ActionResult equipAccessory(Player owner, UUID petId, PetBuildCatalog.Accessory accessory) {
        if (owner == null || petId == null || accessory == null) {
            return new ActionResult(false, "アクセサリが見つかりません");
        }
        if (isLedgerBlocked()) {
            return ledgerBlockedResult("equipAccessory");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || record.inSoul()) {
            return new ActionResult(false, "対象のペットが見つかりません");
        }
        if (record.archived()) {
            return new ActionResult(false, "非表示中のペットはアクセサリを変更できません（一覧に戻してから実行してください）");
        }
        if (!record.ownsAccessory(accessory)) {
            return new ActionResult(false, "未所持のアクセサリです（先に購入してください）");
        }
        if (record.isAccessoryEquipped(accessory)) {
            return new ActionResult(false, "すでに装着中です");
        }
        int maxSlots = PetBuildCatalog.accessorySlotsUnlocked(record.awakeningStars());
        if (record.equippedAccessories().size() >= maxSlots) {
            String hint = maxSlots < 2 ? "（★3覚醒で2枠目が解放されます）" : "（別のアクセを外してから装着してください）";
            return new ActionResult(false, "アクセサリ枠がいっぱいです " + hint);
        }
        PetOperationJournal.OpHandle handle =
                beginPetOp(
                        "EQUIP_ACCESSORY",
                        petId,
                        owner.getUniqueId(),
                        petOpHash("EQUIP_ACCESSORY", petId.toString(), accessory.name()),
                        "-",
                        "-");
        if (handle == null) {
            return ledgerBlockedResult("equipAccessory");
        }
        if (!processingPetOp(handle)) {
            return ledgerHeldResult("equipAccessory", handle);
        }
        if (!record.equipAccessory(accessory)) {
            denyPetOp(handle, "PRECONDITION_CHANGED");
            return new ActionResult(false, "装着できませんでした（状態が変わりました）");
        }
        syncLiveById(petId, record);
        if (!saveAndConfirmPetOp(handle)) {
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        notifyOwnerUpdated(owner.getUniqueId());
        return new ActionResult(true, "「" + accessory.japaneseLabel() + "」を装着しました");
    }

    public ActionResult unequipAccessory(Player owner, UUID petId, PetBuildCatalog.Accessory accessory) {
        if (owner == null || petId == null || accessory == null) {
            return new ActionResult(false, "アクセサリが見つかりません");
        }
        if (isLedgerBlocked()) {
            return ledgerBlockedResult("unequipAccessory");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || record.inSoul()) {
            return new ActionResult(false, "対象のペットが見つかりません");
        }
        if (record.archived()) {
            return new ActionResult(false, "非表示中のペットはアクセサリを変更できません（一覧に戻してから実行してください）");
        }
        if (!record.isAccessoryEquipped(accessory)) {
            return new ActionResult(false, "装着されていません");
        }
        PetOperationJournal.OpHandle handle =
                beginPetOp(
                        "UNEQUIP_ACCESSORY",
                        petId,
                        owner.getUniqueId(),
                        petOpHash("UNEQUIP_ACCESSORY", petId.toString(), accessory.name()),
                        "-",
                        "-");
        if (handle == null) {
            return ledgerBlockedResult("unequipAccessory");
        }
        if (!processingPetOp(handle)) {
            return ledgerHeldResult("unequipAccessory", handle);
        }
        if (!record.unequipAccessory(accessory)) {
            denyPetOp(handle, "PRECONDITION_CHANGED");
            return new ActionResult(false, "装着されていません");
        }
        syncLiveById(petId, record);
        if (!saveAndConfirmPetOp(handle)) {
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        notifyOwnerUpdated(owner.getUniqueId());
        return new ActionResult(true, "「" + accessory.japaneseLabel() + "」を外しました");
    }

    private void syncLiveById(UUID petId, PetRecord record) {
        Entity live = Bukkit.getEntity(petId);
        if (live instanceof LivingEntity living && living.isValid() && !living.isDead()) {
            syncEntityAttributes(living, record, safeReadGear(living));
        }
    }

    private void spawnPettingCelebration(LivingEntity pet, boolean washiwashi) {
        double baseH = Math.max(0.55d, Math.min(2.40d, pet.getHeight() * 0.85d));
        Location loc = pet.getLocation().add(0, baseH, 0);
        World world = pet.getWorld();
        int hearts = washiwashi ? 10 : 5;
        double spread = Math.max(0.35d, Math.min(1.10d, pet.getWidth() * 0.55d));
        world.spawnParticle(Particle.HEART, loc, hearts, spread, 0.30, spread, 0.04);
        if (washiwashi) {
            world.spawnParticle(Particle.HAPPY_VILLAGER, loc, 8, spread + 0.08d, 0.35, spread + 0.08d, 0.05);
        }
        switch (pet.getType()) {
            case WOLF -> {
                world.playSound(loc, Sound.ENTITY_WOLF_AMBIENT, 0.7f, washiwashi ? 1.45f : 1.25f);
                if (washiwashi) {
                    world.playSound(loc, Sound.ENTITY_WOLF_PANT, 0.6f, 1.3f);
                }
            }
            case CAT, OCELOT -> {
                world.playSound(loc, Sound.ENTITY_CAT_PURR, 0.9f, washiwashi ? 1.15f : 1.0f);
                world.playSound(loc, Sound.ENTITY_CAT_PURREOW, 0.55f, 1.2f);
            }
            case FOX -> world.playSound(loc, Sound.ENTITY_FOX_AMBIENT, 0.75f, washiwashi ? 1.4f : 1.2f);
            case PARROT -> {
                world.spawnParticle(Particle.NOTE, loc.clone().add(0, 0.3, 0), washiwashi ? 8 : 4, 0.35, 0.25, 0.35, 0.2);
                world.playSound(loc, Sound.ENTITY_PARROT_AMBIENT, 0.8f, washiwashi ? 1.35f : 1.15f);
            }
            case ALLAY -> {
                world.spawnParticle(Particle.END_ROD, loc, washiwashi ? 10 : 5, 0.35, 0.35, 0.35, 0.04);
                world.playSound(loc, Sound.ENTITY_ALLAY_AMBIENT_WITHOUT_ITEM, 0.8f, washiwashi ? 1.3f : 1.15f);
            }
            case AXOLOTL -> {
                world.spawnParticle(Particle.SPLASH, loc, washiwashi ? 14 : 6, 0.35, 0.25, 0.35, 0.08);
                world.playSound(loc, Sound.ENTITY_AXOLOTL_IDLE_AIR, 0.85f, washiwashi ? 1.3f : 1.1f);
            }
            case TROPICAL_FISH -> {
                world.spawnParticle(Particle.BUBBLE_POP, loc, washiwashi ? 12 : 6, 0.3, 0.25, 0.3, 0.05);
                world.playSound(loc, Sound.ENTITY_TROPICAL_FISH_FLOP, 0.6f, 1.35f);
            }
            case HORSE -> world.playSound(loc, Sound.ENTITY_HORSE_AMBIENT, 0.85f, washiwashi ? 1.22f : 1.05f);
            case DONKEY -> world.playSound(loc, Sound.ENTITY_DONKEY_AMBIENT, 0.8f, washiwashi ? 1.18f : 1.05f);
            case MULE -> world.playSound(loc, Sound.ENTITY_MULE_AMBIENT, 0.8f, washiwashi ? 1.18f : 1.05f);
            case SKELETON_HORSE -> world.playSound(loc, Sound.ENTITY_SKELETON_HORSE_AMBIENT, 0.8f, washiwashi ? 1.2f : 1.05f);
            case ZOMBIE_HORSE -> world.playSound(loc, Sound.ENTITY_ZOMBIE_HORSE_AMBIENT, 0.8f, washiwashi ? 1.2f : 1.05f);
            case CAMEL -> world.playSound(loc, Sound.ENTITY_CAMEL_AMBIENT, 0.85f, washiwashi ? 1.2f : 1.05f);
            case LLAMA, TRADER_LLAMA -> world.playSound(loc, Sound.ENTITY_LLAMA_AMBIENT, 0.8f, washiwashi ? 1.22f : 1.05f);
            case STRIDER -> world.playSound(loc, Sound.ENTITY_STRIDER_HAPPY, 0.85f, washiwashi ? 1.25f : 1.05f);
            case HAPPY_GHAST -> {
                world.spawnParticle(Particle.CLOUD, loc, washiwashi ? 12 : 6, spread, 0.4, spread, 0.03);
                world.playSound(loc, Sound.ENTITY_HAPPY_GHAST_AMBIENT, 0.9f, washiwashi ? 1.2f : 1.05f);
            }
            case PANDA -> world.playSound(
                    loc,
                    washiwashi ? Sound.ENTITY_PANDA_SNEEZE : Sound.ENTITY_PANDA_AMBIENT,
                    0.85f,
                    washiwashi ? 1.15f : 1.05f);
            case RABBIT -> world.playSound(loc, Sound.ENTITY_RABBIT_AMBIENT, 0.85f, washiwashi ? 1.3f : 1.1f);
            case BEE -> {
                world.spawnParticle(Particle.FALLING_NECTAR, loc, washiwashi ? 12 : 6, 0.35, 0.25, 0.35, 0.02);
                world.playSound(loc, Sound.ENTITY_BEE_LOOP, 0.65f, washiwashi ? 1.35f : 1.15f);
            }
            case DOLPHIN -> {
                world.spawnParticle(Particle.SPLASH, loc, washiwashi ? 16 : 8, 0.45, 0.3, 0.45, 0.08);
                world.playSound(loc, Sound.ENTITY_DOLPHIN_PLAY, 0.85f, washiwashi ? 1.25f : 1.08f);
            }
            case ARMADILLO -> world.playSound(loc, Sound.ENTITY_ARMADILLO_AMBIENT, 0.85f, washiwashi ? 1.25f : 1.1f);
            case GOAT -> world.playSound(loc, Sound.ENTITY_GOAT_AMBIENT, 0.8f, washiwashi ? 1.22f : 1.05f);
            case FROG -> {
                world.spawnParticle(Particle.SPLASH, loc, washiwashi ? 10 : 5, 0.3, 0.2, 0.3, 0.05);
                world.playSound(loc, Sound.ENTITY_FROG_AMBIENT, 0.85f, washiwashi ? 1.25f : 1.1f);
            }
            case SNIFFER -> world.playSound(loc, Sound.ENTITY_SNIFFER_HAPPY, 0.9f, washiwashi ? 1.18f : 1.05f);
            case TURTLE -> {
                world.spawnParticle(Particle.SPLASH, loc, washiwashi ? 10 : 5, 0.35, 0.2, 0.35, 0.04);
                world.playSound(loc, Sound.ENTITY_TURTLE_AMBIENT_LAND, 0.8f, washiwashi ? 1.25f : 1.08f);
            }
            case POLAR_BEAR -> world.playSound(loc, Sound.ENTITY_POLAR_BEAR_AMBIENT, 0.8f, washiwashi ? 1.18f : 1.05f);
            case NAUTILUS -> {
                world.spawnParticle(Particle.BUBBLE_POP, loc, washiwashi ? 12 : 6, 0.35, 0.25, 0.35, 0.05);
                world.playSound(loc, Sound.ENTITY_NAUTILUS_AMBIENT, 0.8f, washiwashi ? 1.25f : 1.1f);
            }
            case SHEEP -> world.playSound(loc, Sound.ENTITY_SHEEP_AMBIENT, 0.8f, washiwashi ? 1.22f : 1.05f);
            case COW, MOOSHROOM -> world.playSound(loc, Sound.ENTITY_COW_AMBIENT, 0.8f, washiwashi ? 1.18f : 1.02f);
            case PIG -> world.playSound(loc, Sound.ENTITY_PIG_AMBIENT, 0.8f, washiwashi ? 1.25f : 1.08f);
            case CHICKEN -> world.playSound(loc, Sound.ENTITY_CHICKEN_AMBIENT, 0.8f, washiwashi ? 1.3f : 1.12f);
            default -> world.playSound(loc, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.5f, 1.4f);
        }
    }

    private static String formatCoins(long coins) {
        return String.format(java.util.Locale.US, "%,d", coins);
    }

    public ActionResult setBehavior(Player owner, UUID petId, PetBehaviorMode mode) {
        if (owner == null || petId == null || mode == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        if (isLedgerBlocked()) {
            return ledgerBlockedResult("setBehavior");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null) {
            return new ActionResult(false, "対象のペットが見つかりません");
        }
        PetOperationJournal.OpHandle handle =
                beginPetOp(
                        "SET_BEHAVIOR",
                        petId,
                        owner.getUniqueId(),
                        petOpHash("SET_BEHAVIOR", petId.toString(), mode.name()),
                        "-",
                        "-");
        if (handle == null) {
            return ledgerBlockedResult("setBehavior");
        }
        if (!processingPetOp(handle)) {
            return ledgerHeldResult("setBehavior", handle);
        }
        record.setBehavior(mode);
        if (!record.inSoul()) {
            Entity entity = Bukkit.getEntity(petId);
            if (entity instanceof Sittable sittable) {
                if (mode == PetBehaviorMode.STAY) {
                    sittable.setSitting(true);
                    record.setSitting(true);
                } else if (sittable.isSitting() && !record.backpack()) {
                    sittable.setSitting(false);
                    record.setSitting(false);
                }
            }
            if ((mode == PetBehaviorMode.PASSIVE || mode == PetBehaviorMode.STAY) && entity instanceof Mob mob) {
                mob.setTarget(null);
                if (mob instanceof Wolf wolf) {
                    wolf.setAngry(false);
                }
            }
        }
        if (!saveAndConfirmPetOp(handle)) {
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        return new ActionResult(true, record.name() + " の行動を「" + mode.japaneseLabel() + "」に変更しました");
    }

    public ActionResult toggleSit(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        if (isLedgerBlocked()) {
            return ledgerBlockedResult("toggleSit");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || record.inSoul()) {
            return new ActionResult(false, "魂の控え中のペットはおすわり切替できません");
        }
        Entity entity = Bukkit.getEntity(petId);
        if (!(entity instanceof Sittable sittable) || !entity.isValid() || entity.isDead() || !isNear(owner, entity)) {
            return new ActionResult(false, "このペットはおすわり切替に対応していないか近くにいません（24m以内）");
        }
        PetOperationJournal.OpHandle handle =
                beginPetOp(
                        "TOGGLE_SIT",
                        petId,
                        owner.getUniqueId(),
                        petOpHash("TOGGLE_SIT", petId.toString(), String.valueOf(sittable.isSitting())),
                        "-",
                        "-");
        if (handle == null) {
            return ledgerBlockedResult("toggleSit");
        }
        if (!processingPetOp(handle)) {
            return ledgerHeldResult("toggleSit", handle);
        }
        if (visualService.isInBackpack(entity)) {
            visualService.stopBackpackByPet(petId);
        }
        boolean next = !sittable.isSitting();
        sittable.setSitting(next);
        record.setSitting(next);
        if (next && entity instanceof Mob mob) {
            mob.setTarget(null);
        }
        if (!saveAndConfirmPetOp(handle)) {
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        return new ActionResult(true, record.name() + (next ? " を待機（おすわり）させました" : " を立ち上がらせました"));
    }

    public ActionResult callPet(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        if (isLedgerBlocked()) {
            return ledgerBlockedResult("callPet");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null) {
            return new ActionResult(false, "対象のペットが見つかりません");
        }
        if (record.inSoul()) {
            return new ActionResult(false, "魂の控えにいるため呼び寄せできません（蘇生してください）");
        }
        int rem = remainingCallCooldownSec(owner.getUniqueId());
        if (rem > 0) {
            return new ActionResult(false, "呼び寄せクールダウン中です（あと " + rem + " 秒）");
        }
        Entity entity = findOrLoadLivePet(record);
        if (!(entity instanceof LivingEntity living) || living.isDead() || !living.isValid()) {
            return new ActionResult(false, "ペットの現在地から個体を見つけられませんでした");
        }
        PetOperationJournal.OpHandle handle =
                beginPetOp(
                        "CALL",
                        petId,
                        owner.getUniqueId(),
                        petOpHash("CALL", petId.toString()),
                        "-",
                        "-");
        if (handle == null) {
            return ledgerBlockedResult("callPet");
        }
        if (!processingPetOp(handle)) {
            return ledgerHeldResult("callPet", handle);
        }
        if (visualService.isInBackpack(living)) {
            visualService.stopBackpackByPet(petId);
        }
        if (living.getVehicle() != null) {
            living.leaveVehicle();
        }
        if (living instanceof Sittable sittable) {
            sittable.setSitting(false);
            record.setSitting(false);
        }
        if (record.behavior() == PetBehaviorMode.STAY) {
            record.setBehavior(PetBehaviorMode.DEFENSIVE);
        }
        Location safeDest = safeLocationNear(owner.getLocation());
        living.teleport(safeDest);
        living.setFallDistance(0.0f);
        updateLiveSnapshot(living, record);
        syncEntityAttributes(living, record, safeReadGear(living));
        if (living instanceof Wolf wolf) {
            visualService.syncWolfFromStore(wolf);
        }
        callCooldownUntil.put(owner.getUniqueId(), System.currentTimeMillis() + settings.callCooldownSeconds() * 1000L);
        if (!saveAndConfirmPetOp(handle)) {
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        return new ActionResult(true, record.name() + " を呼び寄せました");
    }

    public ActionResult carryPet(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        if (isLedgerBlocked()) {
            return ledgerBlockedResult("carryPet");
        }
        if (!owner.isOnline() || owner.isDead() || owner.getGameMode() == org.bukkit.GameMode.SPECTATOR) {
            return new ActionResult(false, "現在は抱っこできません");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || record.inSoul()) {
            return new ActionResult(false, "抱っこできるペットが見つかりません");
        }
        if (record.archived()) {
            return new ActionResult(false, "非表示中のペットは抱っこできません（一覧に戻してから実行してください）");
        }
        Entity pet = Bukkit.getEntity(petId);
        if (pet == null || !pet.isValid() || pet.isDead() || !isNear(owner, pet)) {
            return new ActionResult(false, "ペットが近くにいません（24m以内／呼び寄せ後に実行してください）");
        }
        boolean carryingTarget = owner.getPassengers().contains(pet);
        if (!carryingTarget) {
            // Preconditions that need no side effect are validated before beginning the operation.
            boolean otherPassenger = owner.getPassengers().stream().anyMatch(p -> !petId.equals(p.getUniqueId()));
            if (otherPassenger) {
                return new ActionResult(false, "すでに別のペットを抱っこしています（Shift+F で下ろせます）");
            }
            if (!owner.getWorld().equals(pet.getWorld())) {
                return new ActionResult(false, "抱っこできませんでした");
            }
            if (pet.getVehicle() != null && pet.getVehicle() != owner && !visualService.isInBackpack(pet)) {
                return new ActionResult(false, "抱っこできませんでした");
            }
        }
        PetOperationJournal.OpHandle handle =
                beginPetOp(
                        "CARRY",
                        petId,
                        owner.getUniqueId(),
                        petOpHash("CARRY", petId.toString(), String.valueOf(carryingTarget)),
                        "-",
                        "-");
        if (handle == null) {
            return ledgerBlockedResult("carryPet");
        }
        if (!processingPetOp(handle)) {
            return ledgerHeldResult("carryPet", handle);
        }
        if (carryingTarget) {
            owner.removePassenger(pet);
            if (pet instanceof Wolf wolf) {
                visualService.syncWolfFromStore(wolf);
            }
            visualService.notifyBackAccessoryChanged(owner.getWorld());
            if (!saveAndConfirmPetOp(handle)) {
                return new ActionResult(false, LEDGER_HELD_MESSAGE);
            }
            return new ActionResult(true, record.name() + " を下ろしました");
        }
        if (visualService.isInBackpack(pet) || visualService.backpackPetOf(owner.getUniqueId()) != null) {
            visualService.stopBackpack(owner);
            if (visualService.isInBackpack(pet)) {
                visualService.stopBackpackByPet(petId, pet);
            }
        }
        if (!owner.getPassengers().isEmpty()) {
            markPetOpUnknown(handle, "PRECONDITION_CHANGED");
            return new ActionResult(false, "すでに別のペットを抱っこしています（Shift+F で下ろせます）");
        }
        if (!owner.getWorld().equals(pet.getWorld()) || (pet.getVehicle() != null && pet.getVehicle() != owner)) {
            markPetOpUnknown(handle, "PRECONDITION_CHANGED");
            return new ActionResult(false, "抱っこできませんでした");
        }
        if (pet instanceof Sittable sittable && sittable.isSitting()) {
            sittable.setSitting(false);
            record.setSitting(false);
        }
        if (!owner.addPassenger(pet)) {
            return ledgerHeldResult("carryPet", handle);
        }
        if (pet instanceof Wolf wolf) {
            visualService.removeWolfDisplay(wolf.getUniqueId());
        } else if (pet instanceof Axolotl axolotl) {
            axolotl.setPlayingDead(false);
            axolotl.setRemainingAir(axolotl.getMaximumAir());
        } else if (pet instanceof LivingEntity living && living.getType() == EntityType.TROPICAL_FISH) {
            living.setRemainingAir(living.getMaximumAir());
        }
        if (pet.getFireTicks() > 0) {
            pet.setFireTicks(0);
        }
        if (!saveAndConfirmPetOp(handle)) {
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        playCarryCuddleFx(owner, pet.getType());
        visualService.notifyBackAccessoryChanged(owner.getWorld());
        return new ActionResult(true, record.name() + " を抱っこしました（Shift+F で下ろす）");
    }

    public ActionResult backpackPet(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        if (isLedgerBlocked()) {
            return ledgerBlockedResult("backpackPet");
        }
        if (!settings.backpackEnabled()) {
            return new ActionResult(false, "ペットリュック機能は現在無効です");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || record.inSoul()) {
            return new ActionResult(false, "リュックに載せられるペットが見つかりません");
        }
        if (record.archived()) {
            return new ActionResult(false, "非表示中のペットはリュックに載せられません（一覧に戻してから実行してください）");
        }
        if (!PetSpecies.isBackpackEligible(record.species())) {
            return new ActionResult(false, "このペットはリュックに対応していません");
        }
        Entity pet = Bukkit.getEntity(petId);
        if (pet == null || !pet.isValid() || pet.isDead() || !isNear(owner, pet)) {
            return new ActionResult(false, "ペットが近くにいません（24m以内／呼び寄せ後に実行してください）");
        }
        boolean dismounting = visualService.isInBackpack(pet)
                && owner.getUniqueId().equals(visualService.backpackOwnerOf(petId));
        PetOperationJournal.OpHandle handle =
                beginPetOp(
                        "BACKPACK",
                        petId,
                        owner.getUniqueId(),
                        petOpHash("BACKPACK", petId.toString(), String.valueOf(dismounting)),
                        "-",
                        "-");
        if (handle == null) {
            return ledgerBlockedResult("backpackPet");
        }
        if (!processingPetOp(handle)) {
            return ledgerHeldResult("backpackPet", handle);
        }
        if (dismounting) {
            visualService.stopBackpack(owner);
            if (!saveAndConfirmPetOp(handle)) {
                return new ActionResult(false, LEDGER_HELD_MESSAGE);
            }
            return new ActionResult(true, record.name() + " をリュックから下ろしました");
        }
        if (!visualService.startBackpack(owner, pet)) {
            denyPetOp(handle, "START_REJECTED");
            return new ActionResult(false, "リュックへの装着に失敗しました");
        }
        if (!saveAndConfirmPetOp(handle)) {
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        return new ActionResult(true, record.name() + " を背中リュックに装着しました（Shift+F で下ろす）");
    }

    public ActionResult dismountAll(Player owner) {
        if (owner == null) {
            return new ActionResult(false, "");
        }
        if (isLedgerBlocked()) {
            return ledgerBlockedResult("dismountAll");
        }
        boolean any = !owner.getPassengers().isEmpty()
                || visualService.backpackPetOf(owner.getUniqueId()) != null;
        if (!any) {
            return new ActionResult(false, "抱っこ・リュック中のペットはいません");
        }
        PetOperationJournal.OpHandle handle =
                beginPetOp(
                        "DISMOUNT_ALL",
                        null,
                        owner.getUniqueId(),
                        petOpHash("DISMOUNT_ALL", owner.getUniqueId().toString()),
                        "-",
                        "-");
        if (handle == null) {
            return ledgerBlockedResult("dismountAll");
        }
        if (!processingPetOp(handle)) {
            return ledgerHeldResult("dismountAll", handle);
        }
        boolean removedPassenger = false;
        for (Entity passenger : List.copyOf(owner.getPassengers())) {
            owner.removePassenger(passenger);
            if (passenger instanceof Wolf wolf) {
                visualService.syncWolfFromStore(wolf);
            }
            removedPassenger = true;
        }
        visualService.stopBackpack(owner);
        if (!saveAndConfirmPetOp(handle)) {
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (removedPassenger) {
            visualService.notifyBackAccessoryChanged(owner.getWorld());
        }
        return new ActionResult(true, "ペットを下ろしました");
    }

    public ActionResult feedTreat(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        if (isLedgerBlocked()) {
            return ledgerBlockedResult("feedTreat");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || record.inSoul()) {
            return new ActionResult(false, "おやつをあげられるペットが見つかりません");
        }
        Entity entity = Bukkit.getEntity(petId);
        if (!(entity instanceof LivingEntity living) || !living.isValid() || living.isDead() || !isNear(owner, living)) {
            return new ActionResult(false, "ペットが近くにいません（24m以内／呼び寄せ後に実行してください）");
        }
        int rem = remainingTreatCooldownSec(record);
        if (rem > 0) {
            return new ActionResult(false, "おやつクールダウン中です（あと " + rem + " 秒）");
        }
        PetOperationJournal.OpHandle handle =
                beginPetOp(
                        "FEED_TREAT",
                        petId,
                        owner.getUniqueId(),
                        petOpHash("FEED_TREAT", petId.toString(), record.species().name()),
                        "-",
                        "-");
        if (handle == null) {
            return ledgerBlockedResult("feedTreat");
        }
        if (!processingPetOp(handle)) {
            return ledgerHeldResult("feedTreat", handle);
        }
        if (!consumeMatchingTreat(owner, record.species())) {
            denyPetOp(handle, "NO_TREAT");
            return new ActionResult(false, "好物のおやつ（" + PetSpecies.treatHint(record.species()) + "）が所持品にありません");
        }
        int gainedXp = applyTreatEffectInternal(owner, living, record);
        if (!saveAndConfirmPetOp(handle)) {
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        notifyOwnerUpdated(owner.getUniqueId());
        markGuidePetStep(owner);
        return new ActionResult(
                true,
                record.name() + " におやつを与えた！（絆XP +" + gainedXp + " / 現在 Lv." + record.bondLevel() + "）");
    }

    public ActionResult revivePet(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        if (isLedgerBlocked()) {
            return ledgerBlockedResult("revivePet");
        }
        if (!settings.soulSanctuaryEnabled()) {
            return new ActionResult(false, "魂の控え蘇生は現在無効です");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || !record.inSoul()) {
            return new ActionResult(false, "魂の控えに該当ペットが見つかりません");
        }
        int rem = remainingReviveCooldownSec(owner.getUniqueId());
        if (rem > 0) {
            return new ActionResult(false, "蘇生クールダウン中です（あと " + rem + " 秒）");
        }
        Location spawnLoc = safeLocationNear(owner.getLocation());
        World world = spawnLoc != null ? spawnLoc.getWorld() : null;
        if (world == null) {
            return new ActionResult(false, "ワールドの取得に失敗しました");
        }
        if (PetReviveShard.countInInventory(owner.getInventory(), keys.reviveShard) < 1) {
            return new ActionResult(false, "「魂の結晶」が 1 個必要です");
        }
        PetOperationJournal.OpHandle handle =
                beginPetOp(
                        "REVIVE",
                        petId,
                        owner.getUniqueId(),
                        petOpHash("REVIVE", petId.toString(), record.species().name()),
                        "-",
                        "-");
        if (handle == null) {
            return ledgerBlockedResult("revivePet");
        }
        if (!processingPetOp(handle)) {
            return ledgerHeldResult("revivePet", handle);
        }
        // §8.5 L419 (revised): spawn / PDC / gear / soul switch are separate stage children, and
        // the shard consumption preceding them is recorded as its own stage first. Each stage
        // records its own CONFIRMED/DENIED/UNKNOWN before the parent is settled: the parent may
        // be DENIED only when every effect up to the failure (consume/mutation included) is
        // proven absent — otherwise settleReviveFailure holds it UNKNOWN with no re-spawn, no
        // automatic restore of the old soul record and no pre-confirmation notification.
        // Stage 1 (REVIVE_CONSUME): shard consumption, verified by inventory read-back.
        PetOperationJournal.OpHandle consumeChild =
                beginChildPetOp(
                        handle,
                        "REVIVE_CONSUME",
                        handle.kind(),
                        petOpHash(handle.opId(), "REVIVE_CONSUME", petId.toString()),
                        "-",
                        "-");
        if (consumeChild == null) {
            markPetOpUnknown(handle, "REVIVE_STAGE_BEGIN_FAILED");
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!processingPetOp(consumeChild)) {
            boolean denied = settleReviveFailure(handle, consumeChild);
            return new ActionResult(false, denied ? LEDGER_BLOCKED_MESSAGE : LEDGER_HELD_MESSAGE);
        }
        if (!petOpReadyForHandoff(handle, consumeChild)) {
            markPetOpUnknown(consumeChild, "CONSUME_HANDOFF_GATE");
            settleReviveFailure(handle, consumeChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        int shardsBefore = PetReviveShard.countInInventory(owner.getInventory(), keys.reviveShard);
        boolean consumed;
        try {
            consumed = PetReviveShard.consumeOne(owner.getInventory(), keys.reviveShard);
        } catch (RuntimeException ex) {
            markPetOpUnknown(consumeChild, "CONSUME_UNKNOWN");
            settleReviveFailure(handle, consumeChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!consumed) {
            // consumeMultiple is all-or-nothing and refuses before any mutation: proven absent.
            denyPetOp(consumeChild, "SHARD_NOT_CONSUMED_PROVEN");
            boolean denied = settleReviveFailure(handle, consumeChild);
            return new ActionResult(false, denied ? "「魂の結晶」が 1 個必要です" : LEDGER_HELD_MESSAGE);
        }
        int shardsAfter = PetReviveShard.countInInventory(owner.getInventory(), keys.reviveShard);
        if (shardsBefore < 1 || shardsAfter != shardsBefore - 1) {
            markPetOpUnknown(consumeChild, "CONSUME_UNVERIFIED");
            settleReviveFailure(handle, consumeChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!confirmPetOp(consumeChild)) {
            settleReviveFailure(handle, consumeChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        // Stage 2 (REVIVE_SPAWN): exactly one spawn attempt, never retried within this op.
        PetOperationJournal.OpHandle spawnChild =
                beginChildPetOp(
                        handle,
                        "REVIVE_SPAWN",
                        handle.kind(),
                        petOpHash(handle.opId(), "REVIVE_SPAWN", petId.toString(), record.species().name()),
                        "-",
                        "-");
        if (spawnChild == null) {
            markPetOpUnknown(handle, "REVIVE_STAGE_BEGIN_FAILED");
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!processingPetOp(spawnChild)) {
            settleReviveFailure(handle, spawnChild, consumeChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!petOpReadyForHandoff(handle, spawnChild)) {
            markPetOpUnknown(spawnChild, "SPAWN_HANDOFF_GATE");
            settleReviveFailure(handle, spawnChild, consumeChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        Entity spawned = null;
        boolean spawnThrew = false;
        try {
            spawned = world.spawnEntity(spawnLoc, record.species());
        } catch (RuntimeException ex) {
            spawnThrew = true;
        }
        if (spawnThrew) {
            // Whether an entity was added before the throw cannot be proven: UNKNOWN, no retry.
            markPetOpUnknown(spawnChild, "SPAWN_UNKNOWN");
            settleReviveFailure(handle, spawnChild, consumeChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!(spawned instanceof LivingEntity living) || !living.isValid() || living.isDead()) {
            if (spawned == null) {
                // No entity materialized, so this stage alone is proven absent — but the shard
                // consume already CONFIRMED, so settleReviveFailure holds the parent UNKNOWN.
                denyPetOp(spawnChild, "SPAWN_NO_ENTITY_PROVEN");
            } else {
                // An entity materialized but is unusable: the spawn effect occurred with unknown
                // outcome. Remove only this just-spawned stray; never re-spawn or restore.
                if (spawned.isValid()) {
                    spawned.remove();
                }
                markPetOpUnknown(spawnChild, "SPAWN_UNUSABLE_UNKNOWN");
            }
            settleReviveFailure(handle, spawnChild, consumeChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!confirmPetOp(spawnChild)) {
            settleReviveFailure(handle, spawnChild, consumeChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        // Stage 3 (REVIVE_PDC): tame/owner/appearance writes, verified by PDC read-back.
        PetOperationJournal.OpHandle pdcChild =
                beginChildPetOp(
                        handle,
                        "REVIVE_PDC",
                        handle.kind(),
                        petOpHash(handle.opId(), "REVIVE_PDC", petId.toString()),
                        "-",
                        "-");
        if (pdcChild == null) {
            markPetOpUnknown(handle, "REVIVE_STAGE_BEGIN_FAILED");
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!processingPetOp(pdcChild)) {
            settleReviveFailure(handle, pdcChild, consumeChild, spawnChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!petOpReadyForHandoff(handle, pdcChild)) {
            markPetOpUnknown(pdcChild, "PDC_HANDOFF_GATE");
            settleReviveFailure(handle, pdcChild, consumeChild, spawnChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        boolean pdcVerified;
        try {
            if (living instanceof Tameable tameable) {
                tameable.setTamed(true);
                tameable.setOwner(owner);
            }
            if (living instanceof Fox fox) {
                fox.setFirstTrustedPlayer(owner);
            }
            if (PetSpecies.isContractPet(record.species())) {
                living.getPersistentDataContainer().set(keys.petOwner, PersistentDataType.STRING, owner.getUniqueId().toString());
            }
            if (living instanceof Allay allay) {
                allay.setCanDuplicate(false);
            }
            if (living instanceof Mob mob) {
                mob.setRemoveWhenFarAway(false);
            }
            living.getPersistentDataContainer().set(keys.petId, PersistentDataType.STRING, living.getUniqueId().toString());
            PetRecord.applyAppearance(living, record.appearance());
            if (record.name() != null
                    && !record.name().isBlank()
                    && !record.name().equals(PetSpecies.speciesDisplayName(record.species()))) {
                living.customName(Component.text(record.name()));
            }
            pdcVerified = living.getUniqueId().toString().equals(
                    living.getPersistentDataContainer().get(keys.petId, PersistentDataType.STRING));
        } catch (RuntimeException ex) {
            markPetOpUnknown(pdcChild, "PDC_UNKNOWN");
            settleReviveFailure(handle, pdcChild, consumeChild, spawnChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!pdcVerified) {
            markPetOpUnknown(pdcChild, "PDC_UNVERIFIED");
            settleReviveFailure(handle, pdcChild, consumeChild, spawnChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!confirmPetOp(pdcChild)) {
            settleReviveFailure(handle, pdcChild, consumeChild, spawnChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        // Stage 4 (REVIVE_GEAR): soul gear written onto the entity, verified by read-back.
        PetOperationJournal.OpHandle gearChild =
                beginChildPetOp(
                        handle,
                        "REVIVE_GEAR",
                        handle.kind(),
                        petOpHash(handle.opId(), "REVIVE_GEAR", petId.toString()),
                        "-",
                        "-");
        if (gearChild == null) {
            markPetOpUnknown(handle, "REVIVE_STAGE_BEGIN_FAILED");
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!processingPetOp(gearChild)) {
            settleReviveFailure(handle, gearChild, consumeChild, spawnChild, pdcChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!petOpReadyForHandoff(handle, gearChild)) {
            markPetOpUnknown(gearChild, "GEAR_HANDOFF_GATE");
            settleReviveFailure(handle, gearChild, consumeChild, spawnChild, pdcChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        ItemStack[] gear = null;
        boolean gearVerified;
        try {
            gear = record.decodeSoulGearItems();
            boolean anyGear = hasAnyGear(gear);
            if (anyGear) {
                gearStore.write(living, gear);
                gearVerified = gearSignature(gear).equals(gearSignature(gearStore.read(living)));
            } else {
                gearVerified = true;
            }
        } catch (RuntimeException ex) {
            markPetOpUnknown(gearChild, "GEAR_UNKNOWN");
            settleReviveFailure(handle, gearChild, consumeChild, spawnChild, pdcChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!gearVerified) {
            markPetOpUnknown(gearChild, "GEAR_UNVERIFIED");
            settleReviveFailure(handle, gearChild, consumeChild, spawnChild, pdcChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!confirmPetOp(gearChild)) {
            settleReviveFailure(handle, gearChild, consumeChild, spawnChild, pdcChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        // Stage 5 (REVIVE_SOUL): soul switch — record mutations, id replacement, attributes,
        // snapshot and visual sync. On failure the in-memory record is NOT auto-restored to the
        // old soul record; the op is held UNKNOWN for manual reconciliation instead.
        PetOperationJournal.OpHandle soulChild =
                beginChildPetOp(
                        handle,
                        "REVIVE_SOUL",
                        handle.kind(),
                        petOpHash(handle.opId(), "REVIVE_SOUL", petId.toString()),
                        "-",
                        "-");
        if (soulChild == null) {
            markPetOpUnknown(handle, "REVIVE_STAGE_BEGIN_FAILED");
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!processingPetOp(soulChild)) {
            settleReviveFailure(handle, soulChild, consumeChild, spawnChild, pdcChild, gearChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!petOpReadyForHandoff(handle, soulChild)) {
            markPetOpUnknown(soulChild, "SOUL_HANDOFF_GATE");
            settleReviveFailure(handle, soulChild, consumeChild, spawnChild, pdcChild, gearChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        boolean soulVerified;
        try {
            record.clearSoulGear();
            record.setInSoul(false);
            record.setArchived(false);
            record.setSitting(false);
            record.setBackpack(false);
            record.setDiedAtMs(0L);
            registryStore.replacePetId(petId, living.getUniqueId());
            syncEntityAttributes(living, record, gear);
            living.setHealth(maxHealthOf(living));
            updateLiveSnapshot(living, record);
            if (living instanceof Wolf wolf) {
                visualService.syncWolfFromStore(wolf);
            } else if (living instanceof Fox fox) {
                PetGearFox.sync(fox, piece(gear, PetGearSlot.WEAPON), keys.visual, false);
            }
            soulVerified = !record.inSoul()
                    && registryStore.getPet(living.getUniqueId()) != null;
        } catch (RuntimeException ex) {
            markPetOpUnknown(soulChild, "SOUL_UNKNOWN");
            settleReviveFailure(handle, soulChild, consumeChild, spawnChild, pdcChild, gearChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!soulVerified) {
            markPetOpUnknown(soulChild, "SOUL_UNVERIFIED");
            settleReviveFailure(handle, soulChild, consumeChild, spawnChild, pdcChild, gearChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!confirmPetOp(soulChild)) {
            settleReviveFailure(handle, soulChild, consumeChild, spawnChild, pdcChild, gearChild);
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!saveAndConfirmPetOpAfterChildren(handle, consumeChild, spawnChild, pdcChild, gearChild, soulChild)) {
            // Stage children stay CONFIRMED as reconciliation evidence and the parent is
            // UNKNOWN-held (§8.1: confirmed stages are never overwritten): never auto-respawn,
            // never auto-restore the old soul record, no success notification.
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        reviveCooldownUntil.put(owner.getUniqueId(), System.currentTimeMillis() + settings.reviveCooldownSeconds() * 1000L);
        lastRevivedPetByOwner.put(owner.getUniqueId(), living.getUniqueId());
        world.spawnParticle(Particle.TOTEM_OF_UNDYING, spawnLoc.clone().add(0, 0.8, 0), 20, 0.4, 0.4, 0.4, 0.1);
        world.playSound(spawnLoc, Sound.ITEM_TOTEM_USE, 0.6f, 1.3f);
        return new ActionResult(true, record.name() + " が「魂の結晶」で完全蘇生しました！");
    }

    public ActionResult reclaimSoulGear(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        if (isLedgerBlocked()) {
            return ledgerBlockedResult("reclaimSoulGear");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || !record.inSoul()) {
            return new ActionResult(false, "魂の控えに該当ペットが見つかりません");
        }
        if (!record.hasSoulGear()) {
            return new ActionResult(false, "回収できる装備が預けられていません");
        }
        ItemStack[] gear = record.decodeSoulGearItems();
        // §8.5 PREPARED principle: the PREPARED row is non-public preparation only. The existing
        // soul record is closed/cleared ONLY after the effective grant is verified against the
        // recipient (inventory read-back / verified drops) and the ledger save is confirmed.
        // Partial or unknown grants hold the op UNKNOWN with the soul record untouched — never
        // auto-re-granted, never auto-cleared.
        PetOperationJournal.OpHandle handle =
                beginPetOp(
                        "RECLAIM_SOUL_GEAR",
                        petId,
                        owner.getUniqueId(),
                        petOpHash("RECLAIM_SOUL_GEAR", petId.toString(), gearSignature(gear)),
                        "-",
                        "-");
        if (handle == null) {
            return ledgerBlockedResult("reclaimSoulGear");
        }
        if (!preparedPetOp(handle)) {
            return ledgerHeldResult("reclaimSoulGear", handle);
        }
        if (!processingPetOp(handle)) {
            return ledgerHeldResult("reclaimSoulGear", handle);
        }
        GrantReceipt receipt;
        try {
            receipt = giveOrDropGearVerified(owner, gear);
        } catch (RuntimeException ex) {
            markPetOpUnknown(handle, "GRANT_UNKNOWN");
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!receipt.fullyVerified()) {
            markPetOpUnknown(handle, "GRANT_PARTIAL_OR_UNKNOWN");
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        record.clearSoulGear();
        if (!registryStore.saveSyncWithResult()) {
            // Grant already happened but the ledger clear is unconfirmed: held for reconciliation,
            // the durable soul record is not auto-cleared or re-granted.
            markPetOpUnknown(handle, "SAVE_FAILED");
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!writeVerifiedReceiptTicket(owner, handle)) {
            markPetOpUnknown(handle, "RECEIPT_TICKET_FAILED");
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!confirmPetOp(handle)) {
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        return new ActionResult(true, record.name() + " の保管装備 " + receipt.verifiedStacks() + " 個を無料で回収しました");
    }

    public ActionResult releasePet(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        if (isLedgerBlocked()) {
            return ledgerBlockedResult("releasePet");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null) {
            return new ActionResult(false, "対象のペットが見つかりません");
        }
        if (record.inSoul()) {
            ItemStack[] gear = record.decodeSoulGearItems();
            // §8.5 PREPARED principle (soul release): grant first and verify receipt; only then
            // clear/remove the soul record and confirmed-save. Partial/unknown grants hold the
            // op UNKNOWN with the soul record intact — no auto re-grant, no auto-removal.
            PetOperationJournal.OpHandle handle =
                    beginPetOp(
                            "RELEASE",
                            petId,
                            owner.getUniqueId(),
                            petOpHash("RELEASE", petId.toString(), "SOUL", gearSignature(gear)),
                            "-",
                            "-");
            if (handle == null) {
                return ledgerBlockedResult("releasePet");
            }
            if (!preparedPetOp(handle)) {
                return ledgerHeldResult("releasePet", handle);
            }
            if (!processingPetOp(handle)) {
                return ledgerHeldResult("releasePet", handle);
            }
            GrantReceipt receipt;
            try {
                receipt = giveOrDropGearVerified(owner, gear);
            } catch (RuntimeException ex) {
                markPetOpUnknown(handle, "GRANT_UNKNOWN");
                return new ActionResult(false, LEDGER_HELD_MESSAGE);
            }
            if (!receipt.fullyVerified()) {
                markPetOpUnknown(handle, "GRANT_PARTIAL_OR_UNKNOWN");
                return new ActionResult(false, LEDGER_HELD_MESSAGE);
            }
            record.clearSoulGear();
            clearPetRuntimeTimers(petId);
            if (registryStore.removePet(petId) == null) {
                markPetOpUnknown(handle, "RECORD_REMOVAL_FAILED");
                return new ActionResult(false, LEDGER_HELD_MESSAGE);
            }
            if (!registryStore.saveSyncWithResult()) {
                markPetOpUnknown(handle, "SAVE_FAILED");
                return new ActionResult(false, LEDGER_HELD_MESSAGE);
            }
            if (!writeVerifiedReceiptTicket(owner, handle)) {
                markPetOpUnknown(handle, "RECEIPT_TICKET_FAILED");
                return new ActionResult(false, LEDGER_HELD_MESSAGE);
            }
            if (!confirmPetOp(handle)) {
                return new ActionResult(false, LEDGER_HELD_MESSAGE);
            }
            String extra = receipt.verifiedStacks() > 0 ? "（保管装備 " + receipt.verifiedStacks() + " 個を返却）" : "";
            return new ActionResult(true, record.name() + " の魂を手放しました" + extra);
        }
        Entity entity = findOrLoadLivePet(record);
        if (!(entity instanceof LivingEntity living) || entity.isDead() || !entity.isValid()) {
            return new ActionResult(false, "ペットの現在地から個体を見つけられなかったため手放せませんでした");
        }
        PetOperationJournal.OpHandle handle =
                beginPetOp(
                        "RELEASE",
                        petId,
                        owner.getUniqueId(),
                        petOpHash("RELEASE", petId.toString(), "ALIVE", gearSignature(gearStore.read(living))),
                        "-",
                        "-");
        if (handle == null) {
            return ledgerBlockedResult("releasePet");
        }
        if (!preparedPetOp(handle)) {
            return ledgerHeldResult("releasePet", handle);
        }
        if (!processingPetOp(handle)) {
            return ledgerHeldResult("releasePet", handle);
        }
        if (petGearGui != null) {
            PetGearGui.Holder holder = petGearGui.session(petId);
            if (holder != null) {
                holder.suppressSave = true;
                if (holder.inventory() != null) {
                    petGearGui.clearGear(holder.inventory());
                }
                Player viewer = Bukkit.getPlayer(holder.playerId());
                if (viewer != null && viewer.getOpenInventory().getTopInventory().getHolder() == holder) {
                    viewer.closeInventory();
                }
                petGearGui.endSession(petId);
            }
        }
        if (visualService.isInBackpack(living)) {
            visualService.stopBackpackByPet(petId);
        }
        if (owner.getPassengers().contains(living)) {
            owner.removePassenger(living);
        }
        if (living instanceof Wolf) {
            visualService.removeWolfDisplay(petId);
        }
        if (living instanceof Fox fox) {
            PetGearFox.sync(fox, null, keys.visual, false);
        }
        // §8.5 PREPARED principle (alive release): snapshot the entity gear read-only, grant it
        // and verify receipt FIRST; only then clear the gear PDC, remove the record, and
        // confirmed-save. Partial/unknown grants hold UNKNOWN with record + gear PDC intact.
        ItemStack[] gearSnapshot = gearStore.read(living);
        GrantReceipt receipt;
        try {
            receipt = giveOrDropGearVerified(owner, gearSnapshot);
        } catch (RuntimeException ex) {
            markPetOpUnknown(handle, "GRANT_UNKNOWN");
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!receipt.fullyVerified()) {
            markPetOpUnknown(handle, "GRANT_PARTIAL_OR_UNKNOWN");
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        gearStore.takeAll(living);
        if (gearStore.hasAny(living)) {
            markPetOpUnknown(handle, "GEAR_PDC_CLEAR_FAILED");
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        clearPetRuntimeTimers(petId);
        if (registryStore.removePet(petId) == null) {
            markPetOpUnknown(handle, "RECORD_REMOVAL_FAILED");
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!registryStore.saveSyncWithResult()) {
            markPetOpUnknown(handle, "SAVE_FAILED");
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        living.getPersistentDataContainer().remove(keys.petOwner);
        living.getPersistentDataContainer().remove(keys.petId);
        if (living instanceof Tameable tameable) {
            tameable.setTamed(false);
            tameable.setOwner(null);
        }
        if (living instanceof Fox fox) {
            fox.setFirstTrustedPlayer(null);
            fox.setSecondTrustedPlayer(null);
        }
        clearB169Modifiers(living);
        boolean pdcCleared =
                living.getPersistentDataContainer().get(keys.petOwner, PersistentDataType.STRING) == null
                        && living.getPersistentDataContainer().get(keys.petId, PersistentDataType.STRING) == null;
        if (!pdcCleared) {
            markPetOpUnknown(handle, "PDC_REMOVE_FAILED");
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!writeVerifiedReceiptTicket(owner, handle)) {
            markPetOpUnknown(handle, "RECEIPT_TICKET_FAILED");
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        if (!confirmPetOp(handle)) {
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        return new ActionResult(true, record.name() + " を手放しました");
    }

    public List<LivingEntity> detachCarriedPetsForTeleport(Player player) {
        if (player == null) {
            return List.of();
        }
        List<LivingEntity> detached = new ArrayList<>();
        for (Entity passenger : List.copyOf(player.getPassengers())) {
            if (passenger instanceof LivingEntity living && isOwnedBy(living, player.getUniqueId())) {
                player.removePassenger(living);
                detached.add(living);
            }
        }
        return detached;
    }

    public void remountCarriedPets(Player player, List<LivingEntity> carried) {
        if (player == null || !player.isOnline() || carried == null || carried.isEmpty()) {
            return;
        }
        boolean remounted = false;
        for (LivingEntity pet : carried) {
            if (pet != null && pet.isValid() && !pet.isDead() && player.getWorld().equals(pet.getWorld())) {
                if (player.addPassenger(pet)) {
                    remounted = true;
                }
            }
        }
        if (remounted) {
            visualService.notifyBackAccessoryChanged(player.getWorld());
        }
    }

    public void bringPetsOnTeleport(Player player, Location from, Location to) {
        bringPetsOnTeleport(player, from, to, List.of());
    }

    public void bringPetsOnTeleport(
            Player player, Location from, Location to, List<LivingEntity> detachedCarried) {
        if (player == null || !player.isOnline() || to == null || to.getWorld() == null) {
            return;
        }
        Set<UUID> moved = new HashSet<>();
        if (detachedCarried != null) {
            for (LivingEntity pet : detachedCarried) {
                if (pet == null || !pet.isValid() || pet.isDead()) {
                    continue;
                }
                Location dest = safeLocationNear(to);
                pet.teleport(dest);
                pet.setFallDistance(0.0f);
                player.addPassenger(pet);
                PetRecord rec = ensureRegistered(pet, player.getUniqueId());
                if (rec != null) {
                    updateLiveSnapshot(pet, rec);
                }
                if (pet instanceof Wolf wolf) {
                    visualService.syncWolfFromStore(wolf);
                }
                moved.add(pet.getUniqueId());
            }
        }
        // 1. Backpack pet follows player immediately
        UUID backpackId = visualService.backpackPetOf(player.getUniqueId());
        if (backpackId != null) {
            visualService.teleportBackpackOnPlayerMove(player, to);
            moved.add(backpackId);
        }
        // 2. Carried passengers (if still mounted or ejected near origin)
        for (Entity passenger : List.copyOf(player.getPassengers())) {
            if (moved.contains(passenger.getUniqueId())) {
                continue;
            }
            if (isOwnedBy(passenger, player.getUniqueId())) {
                player.removePassenger(passenger);
                Location dest = safeLocationNear(to);
                passenger.teleport(dest);
                passenger.setFallDistance(0.0f);
                player.addPassenger(passenger);
                moved.add(passenger.getUniqueId());
            }
        }
        if (!moved.isEmpty()) {
            if (from != null && from.getWorld() != null && !from.getWorld().equals(to.getWorld())) {
                visualService.notifyBackAccessoryChanged(from.getWorld());
            }
            visualService.notifyBackAccessoryChanged(to.getWorld());
        }
        if (from == null || from.getWorld() == null) {
            return;
        }
        double radius = settings.tpFollowRadius();
        double radiusSq = radius * radius;
        for (PetRecord record : registryStore.petsOf(player.getUniqueId())) {
            if (record.inSoul() || record.behavior() == PetBehaviorMode.STAY || moved.contains(record.petId())) {
                continue;
            }
            Entity entity = Bukkit.getEntity(record.petId());
            if (!(entity instanceof LivingEntity living) || !living.isValid() || living.isDead()) {
                continue;
            }
            if (living instanceof Sittable sittable && sittable.isSitting()) {
                continue;
            }
            if (!from.getWorld().equals(living.getWorld())) {
                continue;
            }
            if (living.getLocation().distanceSquared(from) > radiusSq) {
                continue;
            }
            Location dest = safeLocationNear(to);
            living.teleport(dest);
            living.setFallDistance(0.0f);
            updateLiveSnapshot(living, record);
            if (living instanceof Wolf wolf) {
                visualService.syncWolfFromStore(wolf);
            }
            moved.add(living.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        Entity clicked = event.getRightClicked();
        ItemStack hand = player.getInventory().getItemInMainHand();

        // Contract taming: Shift + RightClick on untamed Allay or Axolotl
        if (player.isSneaking() && PetSpecies.isContractPet(clicked.getType()) && !PetOwnership.isOwnedByAnyone(clicked, keys.petOwner)) {
            if (tryContractTame(player, clicked, hand)) {
                event.setCancelled(true);
            }
            return;
        }

        if (clicked instanceof LivingEntity clickedLiving
                && !player.isSneaking()
                && (hand == null || hand.isEmpty())
                && PettableAnimals.isSupportedAnimal(clickedLiving.getType())) {
            if (isPettingSitSuppressed(player.getUniqueId())) {
                event.setCancelled(true);
                return;
            }
            if (!isOwnedContractPet(clickedLiving, player.getUniqueId())) {
                // Non-Companion vanilla fallback: gentle double-tap on non-rideable animals only (never breaks vanilla mounting)
                boolean hasEmoteChannel =
                        player.getListeningPluginChannels().contains(PetEmoteWireCodec.EMOTE_S2C_CHANNEL);
                if (!hasEmoteChannel
                        && !PettableAnimals.isRideableMount(clickedLiving.getType())
                        && canPetWildOrMount(clickedLiving, player.getUniqueId())) {
                    long now = System.currentTimeMillis();
                    UUID lastPet = vanillaPetTapLastPet.get(player.getUniqueId());
                    long lastAt = vanillaPetTapLastAt.getOrDefault(player.getUniqueId(), 0L);
                    if (clickedLiving.getUniqueId().equals(lastPet) && (now - lastAt) <= 850L) {
                        vanillaPetTapLastAt.remove(player.getUniqueId());
                        vanillaPetTapLastPet.remove(player.getUniqueId());
                        ActionResult res = performWildOrMountPetting(player, clickedLiving, false, true);
                        if (res.success()) {
                            ActionBarOutbox.show("FuguPlayerUx", player, PetGearTexts.plain(res.message(), NamedTextColor.LIGHT_PURPLE));
                        }
                    } else {
                        vanillaPetTapLastAt.put(player.getUniqueId(), now);
                        vanillaPetTapLastPet.put(player.getUniqueId(), clickedLiving.getUniqueId());
                    }
                }
                return;
            }
        }
        if (!isOwnedBy(clicked, player.getUniqueId()) || !(clicked instanceof LivingEntity living)) {
            return;
        }
        PetRecord record = ensureRegistered(living, player.getUniqueId());
        if (record == null) {
            return;
        }
        // Bare-hand non-sneak interaction: suppress sit during Companion hold-petting, or vanilla rapid double-tap fallback
        if (!player.isSneaking() && (hand == null || hand.isEmpty())) {
            if (isPettingSitSuppressed(player.getUniqueId())) {
                event.setCancelled(true);
                return;
            }
            boolean hasEmoteChannel = player.getListeningPluginChannels().contains(PetEmoteWireCodec.EMOTE_S2C_CHANNEL);
            if (!hasEmoteChannel && player.hasPermission("fugu.pet.use")) {
                long now = System.currentTimeMillis();
                UUID lastPet = vanillaPetTapLastPet.get(player.getUniqueId());
                long lastAt = vanillaPetTapLastAt.getOrDefault(player.getUniqueId(), 0L);
                if (living.getUniqueId().equals(lastPet) && (now - lastAt) <= 850L) {
                    vanillaPetTapLastAt.remove(player.getUniqueId());
                    vanillaPetTapLastPet.remove(player.getUniqueId());
                    // Let the 2nd click naturally restore vanilla sit state while triggering petting reward
                    ActionResult res = performPetting(player, living.getUniqueId(), false, true);
                    player.sendMessage(PetGearTexts.plain(res.message(), NamedTextColor.LIGHT_PURPLE));
                } else {
                    vanillaPetTapLastAt.put(player.getUniqueId(), now);
                    vanillaPetTapLastPet.put(player.getUniqueId(), living.getUniqueId());
                }
            }
            return;
        }
        // Treat feeding: non-sneak right click holding matching treat material
        if (!player.isSneaking() && hand != null && !hand.isEmpty()
                && PetSpecies.isTreatMaterial(clicked.getType(), hand.getType())) {
            event.setCancelled(true);
            int rem = remainingTreatCooldownSec(record);
            if (isLedgerBlocked()) {
                rejectIfLedgerBlocked("interactTreat");
                player.sendMessage(PetGearTexts.plain(LEDGER_BLOCKED_MESSAGE, NamedTextColor.YELLOW));
            } else if (rem <= 0) {
                PetOperationJournal.OpHandle handle =
                        beginPetOp(
                                "FEED_TREAT",
                                living.getUniqueId(),
                                player.getUniqueId(),
                                petOpHash("FEED_TREAT", living.getUniqueId().toString(), "HAND"),
                                "-",
                                "-");
                if (handle == null) {
                    player.sendMessage(PetGearTexts.plain(LEDGER_BLOCKED_MESSAGE, NamedTextColor.YELLOW));
                } else if (!processingPetOp(handle)) {
                    player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.YELLOW));
                } else {
                    consumeTreatInHand(player, hand);
                    int gainedXp = applyTreatEffectInternal(player, living, record);
                    if (!saveAndConfirmPetOp(handle)) {
                        player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.YELLOW));
                    } else {
                        notifyOwnerUpdated(player.getUniqueId());
                        player.sendMessage(PetGearTexts.plain(
                                record.name() + " におやつをあげた！（絆XP +" + gainedXp + " / Lv." + record.bondLevel() + "）",
                                NamedTextColor.GREEN));
                    }
                }
            } else {
                player.sendMessage(PetGearTexts.plain(
                        "おやつクールダウン中です（あと " + rem + " 秒）",
                        NamedTextColor.YELLOW));
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityTame(EntityTameEvent event) {
        if (event.getOwner() == null || !PetSpecies.isSupportedPet(event.getEntity().getType())) {
            return;
        }
        UUID ownerId = event.getOwner().getUniqueId();
        PluginTasks.runSync(plugin, () -> {
            LivingEntity entity = event.getEntity();
            if (!entity.isValid() || entity.isDead()) {
                return;
            }
            PetRecord record = ensureRegistered(entity, ownerId);
            if (record != null) {
                syncEntityAttributes(entity, record, safeReadGear(entity));
            }
        });
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityTarget(EntityTargetLivingEntityEvent event) {
        Entity entity = event.getEntity();
        if (!isPet(entity)) {
            return;
        }
        UUID ownerId = resolveOwner(entity);
        PetRecord record = ownerId != null ? ensureRegistered(entity, ownerId) : null;
        if (visualService.isInBackpack(entity) || entity.getVehicle() instanceof Player) {
            event.setCancelled(true);
            return;
        }
        if (record != null && (record.behavior() == PetBehaviorMode.PASSIVE || record.behavior() == PetBehaviorMode.STAY)) {
            event.setCancelled(true);
            return;
        }
        LivingEntity target = event.getTarget();
        if (target == null) {
            return;
        }
        if (settings.friendlyFireProtect() && isAlliedEntity(ownerId, target)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onFriendlyFireOrRestrainedAttack(EntityDamageByEntityEvent event) {
        if (!settings.enabled()) {
            return;
        }
        Entity victim = event.getEntity();
        Entity rawDamager = event.getDamager();
        Player playerAttacker = resolvePlayerDamager(rawDamager);
        if (settings.friendlyFireProtect() && playerAttacker != null && isOwnedBy(victim, playerAttacker.getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        if (isPet(rawDamager)) {
            if (visualService.isInBackpack(rawDamager) || rawDamager.getVehicle() instanceof Player) {
                event.setCancelled(true);
                return;
            }
            UUID petOwner = resolveOwner(rawDamager);
            if (settings.friendlyFireProtect() && isAlliedEntity(petOwner, victim)) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPetAttackRpg(EntityDamageByEntityEvent event) {
        if (!settings.enabled() || event.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) {
            return;
        }
        if (!(event.getDamager() instanceof LivingEntity pet) || !isPet(pet)) {
            return;
        }
        UUID ownerId = resolveOwner(pet);
        PetRecord record = ensureRegistered(pet, ownerId);
        if (record == null) {
            return;
        }
        if (activeBleedTick.contains(event.getEntity().getUniqueId())) {
            return;
        }
        long now = System.currentTimeMillis();
        double dmg = event.getDamage();
        int bondLevel = record.bondLevel();
        int baseBondLv = Math.min(settings.bondMaxLevel(), bondLevel);
        int rank = PetRpgMath.passiveRank(bondLevel);
        PetBuildCatalog.EffectiveBonuses bonuses = record.effectiveBonuses(now);
        // 1. Bond + Awakening/Personality/Build/Accessory/Happy ATK multiplier
        double bondAtk = PetRpgMath.bondAtkMultiplier(baseBondLv, settings.bondMaxLevel(), settings.bondMaxAtkBonus());
        double totalAtkMult = bondAtk + (bonuses.atkPct() / 100.0d);
        if (totalAtkMult > 0.0d) {
            dmg *= (1.0d + totalAtkMult);
        }
        // Execute bonus (STR_T3_A) when victim is <= 50% HP
        if (bonuses.executePct() > 0 && event.getEntity() instanceof LivingEntity victimLiving) {
            double victimMax = maxHealthOf(victimLiving);
            if (victimLiving.getHealth() <= victimMax * 0.50d) {
                dmg *= (1.0d + bonuses.executePct() / 100.0d);
            }
        }
        // 2. Species offensive passives (scaled by passiveScaleMult from Happy / Build / Accessory)
        double pScale = bonuses.passiveScaleMult();
        if (pet.getType() == EntityType.WOLF && rank >= 1) {
            int allies = countNearbyAlliedWolves(pet, ownerId, 10.0d);
            double pack = PetRpgMath.wolfPackMultiplier(rank, allies) * pScale;
            if (pack > 0.0d) {
                dmg *= (1.0d + pack);
            }
            double bleedChance = Math.min(0.95d, PetRpgMath.wolfBleedChance(rank) * pScale);
            if (event.getEntity() instanceof LivingEntity victim
                    && ThreadLocalRandom.current().nextDouble() < bleedChance) {
                scheduleBleed(
                        pet,
                        victim,
                        PetRpgMath.wolfBleedDamagePerSec(rank) * pScale,
                        PetRpgMath.wolfBleedDurationSeconds());
            }
        } else if (pet.getType() == EntityType.FOX && rank >= 1) {
            if (ThreadLocalRandom.current().nextDouble() < Math.min(0.95d, PetRpgMath.foxCritChance(rank) * pScale)) {
                dmg *= (PetRpgMath.foxCritMultiplier() + bonuses.critMultiplierBonus());
                pet.getWorld().spawnParticle(Particle.CRIT, event.getEntity().getLocation().add(0, 0.8, 0), 8, 0.25, 0.25, 0.25, 0.05);
            }
        } else if (pet.getType() == EntityType.AXOLOTL && rank >= 1 && isInWaterOrRain(pet)) {
            dmg *= (1.0d + PetRpgMath.axolotlWaterAtkBonus(rank) * pScale);
        }
        // 3. Combined weapon affix + build/personality/accessory crit
        int weaponCritPct = 0;
        if (gearSettings.enabled() && PetSpecies.canHoldWeapon(pet.getType())) {
            ItemStack weapon = gearStore.readWeapon(pet);
            weaponCritPct = PetAffixBody.critPercent(PetGearItems.affixBody(weapon));
        }
        int combinedCritPct = Math.min(90, weaponCritPct + bonuses.critChancePct());
        if (combinedCritPct > 0 && PetGearCombat.affixCritProcs(combinedCritPct, ThreadLocalRandom.current().nextDouble())) {
            dmg = PetGearCombat.applyAffixCrit(dmg, PetGearCombat.AFFIX_CRIT_MULTIPLIER + bonuses.critMultiplierBonus());
            pet.getWorld().spawnParticle(Particle.ENCHANTED_HIT, event.getEntity().getLocation().add(0, 0.9, 0), 10, 0.25, 0.25, 0.25, 0.1);
        }
        event.setDamage(dmg);
        // 4. Lifesteal (STR_T2_A)
        if (bonuses.lifestealPct() > 0 && dmg > 0.0d) {
            healEntity(pet, dmg * (bonuses.lifestealPct() / 100.0d) * bonuses.healScaleMult());
        }
        lastPetDamager.put(event.getEntity().getUniqueId(), pet.getUniqueId());
        lastPetDamagedAt.put(event.getEntity().getUniqueId(), now);
        grantBondXp(ownerId, pet, record, 10);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBackpackPetDamage(EntityDamageEvent event) {
        Entity victim = event.getEntity();
        if (visualService.isInBackpack(victim)) {
            event.setCancelled(true);
            return;
        }
        if (victim instanceof LivingEntity living
                && living.getVehicle() instanceof Player owner
                && isOwnedContractPet(living, owner.getUniqueId())) {
            EntityDamageEvent.DamageCause cause = event.getCause();
            if (cause != EntityDamageEvent.DamageCause.VOID
                    && cause != EntityDamageEvent.DamageCause.KILL
                    && cause != EntityDamageEvent.DamageCause.SUICIDE) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityDamaged(EntityDamageEvent event) {
        if (!settings.enabled()) {
            return;
        }
        Entity victim = event.getEntity();
        // Owner hurt -> Cat alert aura, Axolotl combat regen, and Guardian/Support owner damage reduction
        if (victim instanceof Player player) {
            triggerOwnerHurtPassives(player, event);
            return;
        }
        if (!(victim instanceof LivingEntity pet) || !isPet(pet)) {
            return;
        }
        UUID ownerId = resolveOwner(pet);
        PetRecord record = ensureRegistered(pet, ownerId);
        if (record == null) {
            return;
        }
        long now = System.currentTimeMillis();
        int rank = PetRpgMath.passiveRank(record.bondLevel());
        PetBuildCatalog.EffectiveBonuses bonuses = record.effectiveBonuses(now);
        boolean fatalBypass =
                event.getCause() == EntityDamageEvent.DamageCause.VOID
                        || event.getCause() == EntityDamageEvent.DamageCause.KILL
                        || event.getCause() == EntityDamageEvent.DamageCause.SUICIDE;
        if (!fatalBypass) {
            double dodgeChance = bonuses.dodgeChancePct() / 100.0d;
            if (pet.getType() == EntityType.FOX && rank > 0) {
                dodgeChance = Math.min(0.65d, dodgeChance + PetRpgMath.foxDodgeChance(rank) * bonuses.passiveScaleMult());
            }
            if (dodgeChance > 0.0d && ThreadLocalRandom.current().nextDouble() < dodgeChance) {
                event.setCancelled(true);
                pet.getWorld().spawnParticle(Particle.CLOUD, pet.getLocation().add(0, 0.5, 0), 6, 0.2, 0.2, 0.2, 0.02);
                return;
            }
        }
        if (!PetGearCombat.affixDefenseExcluded(event.getCause())) {
            double totalDr = bonuses.damageReductionPct() / 100.0d;
            if (bonuses.lowHpDamageReductionPct() > 0 && pet.getHealth() <= maxHealthOf(pet) * 0.30d) {
                totalDr += bonuses.lowHpDamageReductionPct() / 100.0d;
            }
            if (pet.getType() == EntityType.AXOLOTL && rank > 0 && isInWaterOrRain(pet)) {
                totalDr += PetRpgMath.axolotlWaterDamageReduction(rank) * bonuses.passiveScaleMult();
            }
            if (totalDr > 0.0d) {
                double capped = Math.min(0.65d, totalDr);
                event.setDamage(Math.max(0.0d, event.getDamage() * (1.0d - capped)));
            }
        }
        // Guardian Thorns reflect (GRD_T2_B)
        if (bonuses.thornsPct() > 0
                && event instanceof EntityDamageByEntityEvent byEntity
                && byEntity.getDamager() instanceof LivingEntity attacker
                && !attacker.getUniqueId().equals(pet.getUniqueId())
                && !isAlliedEntity(ownerId, attacker)
                && !activeBleedTick.contains(pet.getUniqueId())
                && !activeBleedTick.contains(attacker.getUniqueId())) {
            double reflect = Math.min(12.0d, event.getDamage() * (bonuses.thornsPct() / 100.0d));
            if (reflect >= 0.5d) {
                UUID attId = attacker.getUniqueId();
                activeBleedTick.add(attId);
                try {
                    attacker.damage(reflect, pet);
                } finally {
                    activeBleedTick.remove(attId);
                }
            }
        }
        // Guardian Undying fatal save (GRD_T4_B, 120s CD)
        if (!fatalBypass && bonuses.hasUndying() && event.getFinalDamage() >= pet.getHealth()) {
            long cdUntil = undyingCooldownUntil.getOrDefault(pet.getUniqueId(), 0L);
            if (now >= cdUntil) {
                undyingCooldownUntil.put(pet.getUniqueId(), now + PetBuildCatalog.UNDYING_COOLDOWN_MS);
                event.setCancelled(true);
                double savedHp = Math.max(2.0d, maxHealthOf(pet) * 0.25d);
                pet.setHealth(Math.min(maxHealthOf(pet), savedHp));
                pet.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, pet.getLocation().add(0, 0.7, 0), 16, 0.35, 0.35, 0.35, 0.08);
                pet.getWorld().playSound(pet.getLocation(), Sound.ITEM_TOTEM_USE, 0.55f, 1.4f);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityDeath(EntityDeathEvent event) {
        LivingEntity victim = event.getEntity();
        if (isPet(victim)) {
            handlePetDeath(event);
            return;
        }
        handleMobDeathRewards(event);
    }

    /**
     * Captures pet state and non-vanishing gear into Soul Sanctuary on death and strips world drops.
     * Safe to invoke from both {@link PetRpgService} and {@link PetGearListener}: idempotency is
     * judged from the persisted soul record (already {@code inSoul}), not a memory-only flag, so a
     * restart never re-processes a captured death. Capture is PREPARED durably first, then the
     * ledger transition is confirmed-saved BEFORE drops are stripped or gear PDC is cleared, and
     * the strip is verified by read-back before confirmation; on any pre-save failure the
     * original death handling (drops and gear PDC) is left completely unchanged, the failed record
     * is never auto-deleted, and no success notification is sent.
     */
    public boolean handlePetDeath(EntityDeathEvent event) {
        if (event == null || !settings.soulSanctuaryEnabled()) {
            return false;
        }
        LivingEntity pet = event.getEntity();
        if (!isPet(pet)) {
            return false;
        }
        if (rejectIfLedgerBlocked("handlePetDeath")) {
            return false;
        }
        UUID petId = pet.getUniqueId();
        UUID ownerId = resolveOwner(pet);
        if (ownerId == null) {
            return false;
        }
        PetRecord record = ensureRegistered(pet, ownerId);
        if (record == null) {
            // Even if player exceeded cap, still avoid losing gear if registered
            return false;
        }
        if (record.inSoul()) {
            // Persisted-record idempotency: this death was already captured (possibly before a restart).
            return true;
        }
        ItemStack[] rawGear = safeReadGear(pet);
        ItemStack[] preserved = new ItemStack[PetRecord.GEAR_SLOTS];
        List<ItemStack> rawList = new ArrayList<>();
        for (int i = 0; i < PetRecord.GEAR_SLOTS; i++) {
            ItemStack piece = rawGear[i];
            if (piece == null || piece.isEmpty()) {
                continue;
            }
            rawList.add(piece);
            if (!PetGearListener.hasVanishingCurse(piece)) {
                preserved[i] = piece.clone();
            }
        }
        // §8.5 PREPARED principle (death protection): capture is prepared durably first. The
        // authoritative record only becomes the soul record after a confirmed save; drops and
        // gear PDC stay untouched until that save, so any pre-save refusal/failure returns the
        // original death handling unchanged and never auto-deletes the failed record. A leftover
        // PREPARED after restart is UNKNOWN-held: it can never be recovered/granted/cleared.
        PetOperationJournal.OpHandle handle =
                beginPetOp(
                        "PET_DEATH",
                        petId,
                        ownerId,
                        petOpHash("PET_DEATH", petId.toString(), gearSignature(preserved)),
                        "-",
                        "-");
        if (handle == null) {
            return false;
        }
        if (!preparedPetOp(handle)) {
            return false;
        }
        if (!processingPetOp(handle)) {
            return false;
        }
        Location loc = pet.getLocation();
        record.setInSoul(true);
        record.setArchived(false);
        record.setSitting(false);
        record.setBackpack(false);
        record.setDiedAtMs(System.currentTimeMillis());
        clearPetRuntimeTimers(petId);
        record.setLastHp(0.0d);
        record.setLastMaxHp(maxHealthOf(pet));
        record.setLastLocation(
                loc.getWorld() != null ? loc.getWorld().getName() : record.lastWorld(),
                loc.getX(),
                loc.getY(),
                loc.getZ());
        record.setName(displayNameOf(pet));
        boolean wasDemo = "true".equalsIgnoreCase(record.appearance().get("demo"));
        Map<String, String> capturedAppearance = PetRecord.captureAppearance(pet);
        if (wasDemo) {
            capturedAppearance.put("demo", "true");
        }
        record.replaceAppearance(capturedAppearance);
        record.setSoulGearItems(preserved);
        if (!registryStore.saveSyncWithResult()) {
            // Drops and gear PDC are still untouched: the caller falls back to normal death drops.
            // The failed record is never auto-deleted; the op stays UNKNOWN-held for reconciliation.
            markPetOpUnknown(handle, "SAVE_FAILED");
            return false;
        }
        // Effective boundary reached only now (confirmed soul capture): detach visuals, strip
        // world drops and clear gear PDC, then verify both effects by read-back before confirming.
        if (visualService.isInBackpack(pet)) {
            visualService.stopBackpackByPet(petId);
        }
        if (visualService.isCarriedByPlayer(pet)) {
            World carryWorld = pet.getWorld();
            pet.leaveVehicle();
            visualService.notifyBackAccessoryChanged(carryWorld);
        }
        if (pet instanceof Wolf) {
            visualService.removeWolfDisplay(petId);
        }
        boolean effectiveVerified;
        try {
            if (pet instanceof Fox fox) {
                PetGearFox.removeReleasedCopies(event.getDrops(), rawList, keys.visual);
                PetGearFox.sync(fox, null, keys.visual, false);
            } else {
                PetGearFox.removeReleasedCopies(event.getDrops(), rawList, keys.visual);
            }
            gearStore.clear(pet);
            effectiveVerified = !gearStore.hasAny(pet) && preservedCopiesStripped(event.getDrops(), preserved);
        } catch (RuntimeException ex) {
            effectiveVerified = false;
        }
        if (!effectiveVerified) {
            // Capture is durably saved (returning false would duplicate via caller fallback drops),
            // but the effective strip is unproven: held UNKNOWN, no success notification.
            markPetOpUnknown(handle, "EFFECTIVE_STRIP_UNVERIFIED");
            return true;
        }
        if (!confirmPetOp(handle)) {
            // Ledger capture is already saved; only the journal confirmation failed (held).
            return true;
        }

        Player owner = Bukkit.getPlayer(ownerId);
        if (owner != null && owner.isOnline()) {
            owner.sendMessage(PetGearTexts.plain(
                    record.name() + " が倒れた。魂の控えに保護されました（/pet の「魂の控え」から蘇生・装備回収可能）",
                    NamedTextColor.YELLOW));
        }
        notifyOwnerUpdated(ownerId);
        return true;
    }

    @EventHandler
    public void onEntityRemove(EntityRemoveEvent event) {
        Entity entity = event.getEntity();
        UUID id = entity.getUniqueId();
        lastPettingFxAt.remove(id);
        animalPetCooldownUntil.remove(id);
        if (visualService.isTeleportingBackpackPet(id)) {
            return;
        }
        if (entity instanceof Wolf) {
            visualService.removeWolfDisplay(id);
        }
        if (visualService.isInBackpack(entity)) {
            visualService.stopBackpackByPet(id, entity);
        }
        if (visualService.isCarriedByPlayer(entity)) {
            World carryWorld = entity.getWorld();
            entity.leaveVehicle();
            visualService.notifyBackAccessoryChanged(carryWorld);
        }
    }

    @EventHandler
    public void onEntityAdd(EntityAddToWorldEvent event) {
        Entity entity = event.getEntity();
        if (visualService.isWeaponDisplay(entity) || visualService.isBackpackDisplay(entity)) {
            if (visualService.isBackpackDisplay(entity)) {
                String rawPetId = entity.getPersistentDataContainer().get(keys.petId, PersistentDataType.STRING);
                UUID petId = parseUuid(rawPetId);
                if (visualService.isSpawningBackpackPet(petId)) {
                    return;
                }
            }
            visualService.sweepOrphanedDisplays(entity.getWorld());
            return;
        }
        if (!(entity instanceof LivingEntity living) || !isPet(living)) {
            return;
        }
        UUID ownerId = resolveOwner(living);
        visualService.recoverOrphanedBackpack(living);
        PetRecord record = ensureRegistered(living, ownerId);
        if (record != null) {
            syncEntityAttributes(living, record, safeReadGear(living));
        }
        if (living instanceof Wolf wolf) {
            visualService.syncWolfFromStore(wolf);
        }
    }

    @EventHandler
    public void onChunkUnload(ChunkUnloadEvent event) {
        for (Entity entity : event.getChunk().getEntities()) {
            if (entity instanceof Wolf) {
                visualService.removeWolfDisplay(entity.getUniqueId());
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        Location to = event.getTo();
        if (to != null && to.getWorld() != null && visualService.backpackPetOf(player.getUniqueId()) != null) {
            visualService.teleportBackpackOnPlayerMove(player, to);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityDismount(EntityDismountEvent event) {
        if (!(event.getDismounted() instanceof Player player)) {
            return;
        }
        Entity passenger = event.getEntity();
        if (!PetSpecies.isSupportedPet(passenger.getType())) {
            return;
        }
        World world = player.getWorld();
        World passengerWorld = passenger.getWorld();
        UUID passengerId = passenger.getUniqueId();
        PluginTasks.runLater(plugin, () -> {
            Entity live = Bukkit.getEntity(passengerId);
            if (live instanceof Wolf wolf && wolf.isValid() && !wolf.isDead()) {
                visualService.syncWolfFromStore(wolf);
            }
            visualService.notifyBackAccessoryChanged(world);
            if (passengerWorld != null && !passengerWorld.equals(world)) {
                visualService.notifyBackAccessoryChanged(passengerWorld);
            }
        }, 1L);
    }

    private void playCarryCuddleFx(Player owner, EntityType species) {
        if (owner == null || !owner.isOnline() || owner.getWorld() == null) {
            return;
        }
        World world = owner.getWorld();
        Location chest = owner.getLocation().add(0.0, 1.18, 0.0);
        Location halo = owner.getLocation().add(0.0, 2.28, 0.0);
        Sound sound = switch (species) {
            case WOLF -> Sound.ENTITY_WOLF_AMBIENT;
            case CAT -> Sound.ENTITY_CAT_PURR;
            case FOX -> Sound.ENTITY_FOX_AMBIENT;
            case PARROT -> Sound.ENTITY_PARROT_AMBIENT;
            case ALLAY -> Sound.ENTITY_ALLAY_AMBIENT_WITHOUT_ITEM;
            case AXOLOTL -> Sound.ENTITY_AXOLOTL_IDLE_WATER;
            case TROPICAL_FISH -> Sound.ENTITY_FISH_SWIM;
            default -> Sound.ENTITY_EXPERIENCE_ORB_PICKUP;
        };
        world.playSound(chest, sound, 0.55f, 1.20f);
        world.spawnParticle(Particle.HEART, halo, 3, 0.24, 0.08, 0.16, 0.01);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        boolean changed = visualService.stopBackpack(player);
        if (!player.getPassengers().isEmpty()) {
            for (Entity passenger : List.copyOf(player.getPassengers())) {
                if (PetSpecies.isSupportedPet(passenger.getType())) {
                    player.removePassenger(passenger);
                    changed = true;
                }
            }
            visualService.notifyBackAccessoryChanged(player.getWorld());
        }
        if (changed && isLedgerWritable() && registryStore.saveSyncWithResult()) {
            notifyOwnerUpdated(player.getUniqueId());
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        UUID pid = player.getUniqueId();
        pettingSitSuppressUntil.remove(pid);
        vanillaPetTapLastAt.remove(pid);
        vanillaPetTapLastPet.remove(pid);
        boolean changed = visualService.stopBackpack(player);
        if (!player.getPassengers().isEmpty()) {
            for (Entity passenger : List.copyOf(player.getPassengers())) {
                if (PetSpecies.isSupportedPet(passenger.getType())) {
                    player.removePassenger(passenger);
                }
            }
            visualService.notifyBackAccessoryChanged(player.getWorld());
        }
        if (changed && isLedgerWritable()) {
            registryStore.saveSyncWithResult();
        }
    }

    private void tickRpg() {
        if (!settings.enabled()) {
            return;
        }
        // Blocked: skip snapshot/AI/passive updates entirely so no in-memory record
        // mutation (e.g. record.setSitting from enforceBehaviorAi) can occur.
        if (rejectIfLedgerBlocked("tickRpg")) {
            return;
        }
        long now = System.currentTimeMillis();
        for (Player owner : Bukkit.getOnlinePlayers()) {
            UUID ownerId = owner.getUniqueId();
            List<PetRecord> pets = registryStore.petsOf(ownerId);
            for (PetRecord record : pets) {
                if (record.inSoul()) {
                    continue;
                }
                Entity entity = Bukkit.getEntity(record.petId());
                if (!(entity instanceof LivingEntity living) || !living.isValid() || living.isDead()) {
                    continue;
                }
                updateLiveSnapshot(living, record);
                enforceBehaviorAi(owner, living, record);
                runPeriodicSpeciesPassive(owner, living, record, now);
            }
        }
    }

    private void enforceBehaviorAi(Player owner, LivingEntity pet, PetRecord record) {
        if (visualService.isInBackpack(pet) || pet.getVehicle() instanceof Player) {
            if (pet instanceof Mob mob && mob.getTarget() != null) {
                mob.setTarget(null);
            }
            return;
        }
        switch (record.behavior()) {
            case PASSIVE -> {
                if (pet instanceof Mob mob && mob.getTarget() != null) {
                    mob.setTarget(null);
                }
                if (pet instanceof Wolf wolf && wolf.isAngry()) {
                    wolf.setAngry(false);
                }
            }
            case STAY -> {
                if (pet instanceof Sittable sittable && !sittable.isSitting()) {
                    sittable.setSitting(true);
                    record.setSitting(true);
                }
                if (pet instanceof Mob mob && mob.getTarget() != null) {
                    mob.setTarget(null);
                }
            }
            case DEFENSIVE -> {
                if (pet instanceof Mob mob && mob.getTarget() != null && isAlliedEntity(owner.getUniqueId(), mob.getTarget())) {
                    mob.setTarget(null);
                }
            }
            case AGGRESSIVE -> {
                if (!(pet instanceof Mob mob)) {
                    return;
                }
                if (mob instanceof Sittable sittable && sittable.isSitting()) {
                    return;
                }
                if (mob.getTarget() != null && isAlliedEntity(owner.getUniqueId(), mob.getTarget())) {
                    mob.setTarget(null);
                }
                if (mob.getTarget() == null && canActivelyAggro(pet.getType())) {
                    LivingEntity nearest = findNearestHostile(pet, owner.getUniqueId(), 12.0d);
                    if (nearest != null) {
                        mob.setTarget(nearest);
                    }
                }
            }
        }
    }

    private void runPeriodicSpeciesPassive(Player owner, LivingEntity pet, PetRecord record, long now) {
        if (pet instanceof Axolotl axolotl) {
            // Axolotl dehydration protection on land (always active even when archived)
            axolotl.setRemainingAir(axolotl.getMaximumAir());
        } else if (pet instanceof TropicalFish fish) {
            fish.setRemainingAir(fish.getMaximumAir());
        }
        if (record.archived()) {
            // Archived pets stay safely in the world without bypassing active 12-pet aura/passive cap
            return;
        }
        PetBuildCatalog.EffectiveBonuses bonuses = record.effectiveBonuses(now);
        boolean happy = record.isHappy(now);
        // Happy buff & GRD_T3_B self-regen + tiny overhead hearts (every 3s)
        if (happy || bonuses.hasSelfRegenBoost()) {
            long lastRegen = happyRegenLastAt.getOrDefault(pet.getUniqueId(), 0L);
            if (now - lastRegen >= 3_000L) {
                happyRegenLastAt.put(pet.getUniqueId(), now);
                double healAmt = ((happy ? (PetBuildCatalog.HAPPY_BASE_REGEN_HP_PER_TICK_CYCLE + bonuses.happyRegenBonusHp()) : 0.0d)
                        + (bonuses.hasSelfRegenBoost() ? 1.0d : 0.0d)) * bonuses.healScaleMult();
                if (healAmt > 0.0d) {
                    healEntity(pet, healAmt);
                }
                if (happy && !visualService.isInBackpack(pet)) {
                    pet.getWorld().spawnParticle(
                            Particle.HEART,
                            pet.getLocation().add(0, pet.getHeight() + 0.35d, 0),
                            1,
                            0.18,
                            0.12,
                            0.18,
                            0.01);
                }
            }
        }
        // ★5 Star Aura sparkles (every 1.5s)
        if (record.awakeningStars() >= PetBuildCatalog.MAX_AWAKENING_STARS && !visualService.isInBackpack(pet)) {
            long lastAura = starAuraLastAt.getOrDefault(pet.getUniqueId(), 0L);
            if (now - lastAura >= 1_500L) {
                starAuraLastAt.put(pet.getUniqueId(), now);
                pet.getWorld().spawnParticle(
                        Particle.END_ROD,
                        pet.getLocation().add(0, pet.getHeight() * 0.7d, 0),
                        3,
                        0.32,
                        0.28,
                        0.32,
                        0.01);
            }
        }
        // Support Build periodic effects (work for all 7 species even before species rank)
        if (!record.archived() && owner.getWorld().equals(pet.getWorld())) {
            double supportRadius = 12.0d + bonuses.rangeBonusBlocks();
            double supportRadiusSq = supportRadius * supportRadius;
            if (owner.getLocation().distanceSquared(pet.getLocation()) <= supportRadiusSq) {
                if (bonuses.hasSupportTailwind()) {
                    owner.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 40, 0, true, false, true));
                }
                if (bonuses.hasSupportPulseHeal()) {
                    long last = supportPulseLastAt.getOrDefault(pet.getUniqueId(), 0L);
                    if (now - last >= 10_000L) {
                        supportPulseLastAt.put(pet.getUniqueId(), now);
                        applyParrotHeal(owner, pet, 2.5d * bonuses.healScaleMult(), supportRadius);
                    }
                }
                if (bonuses.hasSupportSanctuary() && !owner.isDead()) {
                    long last = supportSanctuaryLastAt.getOrDefault(pet.getUniqueId(), 0L);
                    if (now - last >= 12_000L) {
                        supportSanctuaryLastAt.put(pet.getUniqueId(), now);
                        applyAllayAbsorption(owner, 2.0d * bonuses.healScaleMult());
                    }
                }
            }
        }
        int rank = PetRpgMath.passiveRank(record.bondLevel());
        if (rank <= 0) {
            return;
        }
        double pScale = bonuses.passiveScaleMult();
        double hScale = bonuses.healScaleMult();
        switch (pet.getType()) {
            case PARROT -> {
                long last = parrotLastHealAt.getOrDefault(pet.getUniqueId(), 0L);
                if (now - last >= PetRpgMath.parrotHealIntervalMs()) {
                    parrotLastHealAt.put(pet.getUniqueId(), now);
                    applyParrotHeal(
                            owner,
                            pet,
                            PetRpgMath.parrotHealAmount(rank) * pScale * hScale,
                            PetRpgMath.parrotHealRadius() + bonuses.rangeBonusBlocks());
                }
            }
            case ALLAY -> {
                if (!(pet instanceof Sittable s && s.isSitting()) && pet.getVehicle() == null) {
                    collectDropsForOwner(owner, pet, PetRpgMath.allayMagnetRadius(rank) + bonuses.rangeBonusBlocks());
                }
                long last = allayLastAbsorbAt.getOrDefault(pet.getUniqueId(), 0L);
                if (now - last >= PetRpgMath.allayAbsorptionIntervalMs()) {
                    allayLastAbsorbAt.put(pet.getUniqueId(), now);
                    double cap = PetRpgMath.allayAbsorptionHp(rank) * pScale * hScale;
                    double rad = 16.0d + bonuses.rangeBonusBlocks();
                    if (cap > 0.0d
                            && !owner.isDead()
                            && owner.getWorld().equals(pet.getWorld())
                            && owner.getLocation().distanceSquared(pet.getLocation()) <= rad * rad) {
                        applyAllayAbsorption(owner, cap);
                    }
                }
            }
            case FOX -> {
                if ((!(pet instanceof Fox fox && fox.isSitting()) || visualService.isInBackpack(pet))
                        && owner.getWorld().equals(pet.getWorld())
                        && owner.getLocation().distanceSquared(pet.getLocation()) <= 256.0d) {
                    owner.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 40, 0, true, false, true));
                }
            }
            case AXOLOTL -> {
                if (owner.getWorld().equals(pet.getWorld())
                        && owner.getLocation().distanceSquared(pet.getLocation()) <= 256.0d
                        && isInWaterOrRain(owner)) {
                    owner.addPotionEffect(new PotionEffect(PotionEffectType.WATER_BREATHING, 60, 0, true, false, true));
                }
            }
            case TROPICAL_FISH -> {
                double radius = PetRpgMath.tropicalFishHealRadius() + bonuses.rangeBonusBlocks();
                if (owner.getWorld().equals(pet.getWorld())
                        && owner.getLocation().distanceSquared(pet.getLocation()) <= radius * radius) {
                    if (isInWaterOrRain(owner) || visualService.isInBackpack(pet)) {
                        owner.addPotionEffect(new PotionEffect(
                                PotionEffectType.WATER_BREATHING,
                                PetRpgMath.tropicalFishWaterBreathingTicks(),
                                0,
                                true,
                                false,
                                true));
                    }
                    long last = tropicalFishLastHealAt.getOrDefault(pet.getUniqueId(), 0L);
                    if (now - last >= PetRpgMath.tropicalFishHealIntervalMs()) {
                        tropicalFishLastHealAt.put(pet.getUniqueId(), now);
                        healEntity(owner, PetRpgMath.tropicalFishHealAmount(rank) * pScale * hScale);
                    }
                }
            }
            default -> {}
        }
    }

    private void triggerOwnerHurtPassives(Player owner, EntityDamageEvent event) {
        long now = System.currentTimeMillis();
        int bestOwnerDrPct = 0;
        for (PetRecord record : registryStore.petsOf(owner.getUniqueId())) {
            if (record.inSoul() || record.archived()) {
                continue;
            }
            Entity entity = Bukkit.getEntity(record.petId());
            if (!(entity instanceof LivingEntity pet) || !pet.isValid() || pet.isDead()) {
                continue;
            }
            if (!pet.getWorld().equals(owner.getWorld())) {
                continue;
            }
            double distSq = pet.getLocation().distanceSquared(owner.getLocation());
            if (distSq <= 144.0d) {
                PetBuildCatalog.EffectiveBonuses b = record.effectiveBonuses(now);
                bestOwnerDrPct = Math.max(bestOwnerDrPct, b.ownerDamageReductionPct());
            }
            int rank = PetRpgMath.passiveRank(record.bondLevel());
            if (rank <= 0 || distSq > 256.0d) {
                continue;
            }
            if (pet.getType() == EntityType.CAT) {
                long until = catAlertCooldownUntil.getOrDefault(owner.getUniqueId(), 0L);
                if (now >= until) {
                    catAlertCooldownUntil.put(owner.getUniqueId(), now + PetRpgMath.catAlertCooldownMs());
                    owner.addPotionEffect(
                            new PotionEffect(
                                    PotionEffectType.SPEED,
                                    PetRpgMath.catAlertSpeedTicks(),
                                    0,
                                    true,
                                    true,
                                    true));
                }
            } else if (pet.getType() == EntityType.AXOLOTL) {
                long until = axolotlRegenCooldownUntil.getOrDefault(owner.getUniqueId(), 0L);
                if (now >= until) {
                    axolotlRegenCooldownUntil.put(owner.getUniqueId(), now + PetRpgMath.axolotlCombatRegenCooldownMs());
                    owner.addPotionEffect(
                            new PotionEffect(
                                    PotionEffectType.REGENERATION,
                                    PetRpgMath.axolotlCombatRegenTicks(),
                                    0,
                                    true,
                                    true,
                                    true));
                }
            }
        }
        if (bestOwnerDrPct > 0 && event != null && !PetGearCombat.affixDefenseExcluded(event.getCause())) {
            double capped = Math.min(0.25d, bestOwnerDrPct / 100.0d);
            event.setDamage(Math.max(0.0d, event.getDamage() * (1.0d - capped)));
        }
    }

    private void handleMobDeathRewards(EntityDeathEvent event) {
        LivingEntity victim = event.getEntity();
        if (victim instanceof Player) {
            return;
        }
        UUID victimId = victim.getUniqueId();
        UUID killerPetId = null;
        Long touchedAt = lastPetDamagedAt.remove(victimId);
        if (touchedAt != null && System.currentTimeMillis() - touchedAt <= 10_000L) {
            killerPetId = lastPetDamager.remove(victimId);
        } else {
            lastPetDamager.remove(victimId);
        }
        Player killerPlayer = victim.getKiller();
        if (killerPetId != null) {
            Entity petEntity = Bukkit.getEntity(killerPetId);
            if (petEntity instanceof LivingEntity pet && isPet(pet)) {
                UUID ownerId = resolveOwner(pet);
                PetRecord rec = registryStore.getPet(killerPetId);
                if (rec != null && ownerId != null) {
                    int xp = PetReviveShard.isGuaranteedDropEntity(victim) ? 30 : 20;
                    grantBondXp(ownerId, pet, rec, xp);
                    PetBuildCatalog.EffectiveBonuses killBonuses = rec.effectiveBonuses(System.currentTimeMillis());
                    if (killBonuses.hasKillHeal()) {
                        double killHeal = 3.0d * killBonuses.healScaleMult();
                        healEntity(pet, killHeal);
                        Player ownerP = Bukkit.getPlayer(ownerId);
                        if (ownerP != null && ownerP.isOnline() && ownerP.getWorld().equals(pet.getWorld())
                                && ownerP.getLocation().distanceSquared(pet.getLocation()) <= 256.0d) {
                            healEntity(ownerP, killHeal);
                        }
                    }
                }
                if (killerPlayer == null && ownerId != null) {
                    killerPlayer = Bukkit.getPlayer(ownerId);
                }
            }
        }
        boolean hostileOrBoss = !victim.getScoreboardTags().contains("fugu_combat_minion")
                && (isHostileMob(victim) || PetReviveShard.isGuaranteedDropEntity(victim));
        if (killerPlayer != null && hostileOrBoss) {
            // Owner near-kill Bond XP +8 to nearby active pets & Cat passives
            long now = System.currentTimeMillis();
            double bestXpBonus = 0.0d;
            double bestDropLuck = 0.0d;
            for (PetRecord record : registryStore.petsOf(killerPlayer.getUniqueId())) {
                if (record.inSoul() || record.archived()) {
                    continue;
                }
                Entity entity = Bukkit.getEntity(record.petId());
                if (!(entity instanceof LivingEntity pet) || !pet.isValid() || pet.isDead()) {
                    continue;
                }
                if (pet instanceof Sittable s && s.isSitting() && !visualService.isInBackpack(pet)) {
                    continue;
                }
                if (!pet.getWorld().equals(victim.getWorld())
                        || pet.getLocation().distanceSquared(victim.getLocation()) > 256.0d) {
                    continue;
                }
                if (killerPetId == null || !killerPetId.equals(pet.getUniqueId())) {
                    grantBondXp(killerPlayer.getUniqueId(), pet, record, 8);
                }
                PetBuildCatalog.EffectiveBonuses b = record.effectiveBonuses(now);
                double xpBonus = b.killXpBonusPct() / 100.0d;
                double luckBonus = b.dropLuckBonusPct() / 100.0d;
                if (pet.getType() == EntityType.CAT) {
                    int rank = PetRpgMath.passiveRank(record.bondLevel());
                    if (rank >= 1) {
                        xpBonus += PetRpgMath.catXpBonus(rank) * b.passiveScaleMult();
                        luckBonus += PetRpgMath.catDropLuckChance(rank) * b.passiveScaleMult();
                    }
                }
                bestXpBonus = Math.max(bestXpBonus, xpBonus);
                bestDropLuck = Math.max(bestDropLuck, luckBonus);
            }
            if (bestXpBonus > 0.0d && event.getDroppedExp() > 0) {
                int boosted = (int) Math.round(event.getDroppedExp() * (1.0d + Math.min(1.5d, bestXpBonus)));
                event.setDroppedExp(Math.max(event.getDroppedExp(), boosted));
            }
            if (bestDropLuck > 0.0d && !event.getDrops().isEmpty()
                    && ThreadLocalRandom.current().nextDouble() < Math.min(0.65d, bestDropLuck)) {
                addCatLuckDrop(event.getDrops());
            }
            boolean guaranteed = PetReviveShard.isGuaranteedDropEntity(victim);
            int looting = PetGearItems.enchantLevel(
                    killerPlayer.getInventory().getItemInMainHand(), Enchantment.LOOTING);
            if (PetReviveShard.shouldDrop(
                    guaranteed, looting, settings, ThreadLocalRandom.current().nextDouble())) {
                event.getDrops().add(PetReviveShard.create(keys.reviveShard, 1));
            }
        }
    }

    private void addCatLuckDrop(List<ItemStack> drops) {
        List<ItemStack> candidates = new ArrayList<>();
        for (ItemStack drop : drops) {
            if (drop == null || drop.isEmpty()) {
                continue;
            }
            if (PetReviveShard.isShard(drop, keys.reviveShard)) {
                continue;
            }
            if (GACHA_PRIZE_KEY != null && drop.hasItemMeta() && drop.getItemMeta() != null
                    && drop.getItemMeta().getPersistentDataContainer().has(GACHA_PRIZE_KEY)) {
                continue;
            }
            candidates.add(drop);
        }
        if (candidates.isEmpty()) {
            return;
        }
        ItemStack pick = candidates.get(ThreadLocalRandom.current().nextInt(candidates.size())).clone();
        pick.setAmount(1);
        drops.add(pick);
    }

    boolean tryContractTame(Player player, Entity entity, ItemStack hand) {
        if (hand == null || hand.isEmpty()) {
            return false;
        }
        EntityType type = entity.getType();
        if (!PetSpecies.isContractTameMaterial(type, hand.getType())) {
            return false;
        }
        if (isLedgerBlocked()) {
            rejectIfLedgerBlocked("tryContractTame");
            player.sendMessage(PetGearTexts.plain(LEDGER_BLOCKED_MESSAGE, NamedTextColor.RED));
            return true;
        }
        if (!player.hasPermission("fugu.pet.use")) {
            player.sendMessage(PetGearTexts.plain("権限がありません (fugu.pet.use)", NamedTextColor.RED));
            return true;
        }
        if (registryStore.activeRegisteredCount(player.getUniqueId()) >= settings.maxPetsPerPlayer()) {
            player.sendMessage(PetGearTexts.plain(
                    "ペットの登録上限（" + settings.maxPetsPerPlayer() + "匹）に達しています",
                    NamedTextColor.RED));
            return true;
        }
        // §8.5 L418 staged contract taming: parent CONTRACT_TAME with separate CONSUME /
        // CONTAINER_RETURN / PDC / REGISTER / ATTRIBUTES child ops, each durably PROCESSING
        // (force + read-back) and re-adjudicated at the real handoff before its effect. The
        // parent reaches DENIED only when judgeContractTameParent proves every stage absent
        // (non-consumption alone is never sufficient); partial/unknown stages keep their
        // confirmed facts and hold the parent UNKNOWN (no re-consume, no re-return, no
        // success notification). Intent is journalled BEFORE the tame item is consumed.
        PetOperationJournal.OpHandle handle =
                beginPetOp(
                        "CONTRACT_TAME",
                        entity.getUniqueId(),
                        player.getUniqueId(),
                        petOpHash("CONTRACT_TAME", entity.getUniqueId().toString(), type.name(), hand.getType().name()),
                        "-",
                        "-");
        if (handle == null) {
            player.sendMessage(PetGearTexts.plain(LEDGER_BLOCKED_MESSAGE, NamedTextColor.RED));
            return true;
        }
        if (!processingPetOp(handle)) {
            player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return true;
        }
        TameStageOutcome consumeOutcome = TameStageOutcome.UNKNOWN;
        TameStageOutcome containerOutcome = TameStageOutcome.UNKNOWN;
        if (player.getGameMode() == GameMode.CREATIVE) {
            // Creative mode provably has no consumption/container effect to stage.
            consumeOutcome = TameStageOutcome.NOT_APPLICABLE_PROVEN;
            containerOutcome = TameStageOutcome.NOT_APPLICABLE_PROVEN;
        } else {
            // PDC snapshot before any effect: the DENIED proof below requires the entity PDC
            // to be byte-identical after a proven non-consumption.
            boolean pdcSnapshotOk = false;
            String pdcOwnerBefore = null;
            String pdcIdBefore = null;
            try {
                pdcOwnerBefore =
                        entity.getPersistentDataContainer().get(keys.petOwner, PersistentDataType.STRING);
                pdcIdBefore =
                        entity.getPersistentDataContainer().get(keys.petId, PersistentDataType.STRING);
                pdcSnapshotOk = true;
            } catch (RuntimeException ignored) {
                // No snapshot: the all-stage DENIED proof is unavailable (fail closed below).
            }
            PetOperationJournal.OpHandle consumeChild =
                    beginChildPetOp(
                            handle,
                            "CONSUME",
                            "CONTRACT_TAME",
                            petOpHash(handle.opId(), "CONSUME", hand.getType().name(), String.valueOf(hand.getAmount())),
                            "-",
                            "-");
            if (consumeChild == null) {
                markPetOpUnknown(handle, "CONSUME_BEGIN_FAILED");
                player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
                return true;
            }
            if (!processingPetOp(consumeChild)) {
                markPetOpUnknown(handle, "CONSUME_PROCESSING_FAILED");
                player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
                return true;
            }
            // Empty-container return is its own stage child, PROCESSING before the single
            // hand mutation that both consumes and returns (amount-1 replacement or
            // stacked grant/drop). Failed/unverified returns keep the consume fact and hold.
            PetOperationJournal.OpHandle containerChild = null;
            if (containerReturnMaterial(hand.getType()) != null) {
                containerChild =
                        beginChildPetOp(
                                handle,
                                "CONTAINER_RETURN",
                                "CONTRACT_TAME",
                                petOpHash(handle.opId(), "CONTAINER_RETURN", hand.getType().name()),
                                "-",
                                "-");
                if (containerChild == null) {
                    markPetOpUnknown(consumeChild, "CONTAINER_BEGIN_FAILED");
                    markPetOpUnknown(handle, "CONTAINER_BEGIN_FAILED");
                    player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
                    return true;
                }
                if (!processingPetOp(containerChild)) {
                    markPetOpUnknown(consumeChild, "CONTAINER_PROCESSING_FAILED");
                    markPetOpUnknown(handle, "CONTAINER_PROCESSING_FAILED");
                    player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
                    return true;
                }
            }
            if (!petOpReadyForHandoff(handle, consumeChild)
                    || (containerChild != null && !petOpReadyForHandoff(handle, containerChild))) {
                markPetOpUnknown(consumeChild, "CONSUME_HANDOFF_GATE");
                if (containerChild != null) {
                    markPetOpUnknown(containerChild, "CONSUME_HANDOFF_GATE");
                }
                markPetOpUnknown(handle, "CONSUME_HANDOFF_GATE");
                player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
                return true;
            }
            TameStagedConsume staged = consumeTameItemStaged(player, hand);
            consumeOutcome = stageOutcomeForConsume(staged.consume());
            containerOutcome = staged.containerReturn();
            if (consumeOutcome == TameStageOutcome.NO_EFFECT_PROVEN) {
                denyPetOp(consumeChild, "ITEM_NOT_HELD");
                if (containerChild != null) {
                    denyPetOp(containerChild, "ITEM_NOT_HELD");
                }
                boolean pdcUnchanged = false;
                if (pdcSnapshotOk) {
                    try {
                        String pdcOwnerNow =
                                entity.getPersistentDataContainer()
                                        .get(keys.petOwner, PersistentDataType.STRING);
                        String pdcIdNow =
                                entity.getPersistentDataContainer()
                                        .get(keys.petId, PersistentDataType.STRING);
                        pdcUnchanged =
                                (pdcOwnerBefore == null
                                                ? pdcOwnerNow == null
                                                : pdcOwnerBefore.equals(pdcOwnerNow))
                                        && (pdcIdBefore == null
                                                ? pdcIdNow == null
                                                : pdcIdBefore.equals(pdcIdNow));
                    } catch (RuntimeException ignored) {
                        pdcUnchanged = false;
                    }
                }
                boolean registerAbsent = registryStore.getPet(entity.getUniqueId()) == null;
                TameStageFacts absentFacts =
                        new TameStageFacts(
                                consumeOutcome,
                                containerOutcome,
                                pdcUnchanged
                                        ? TameStageOutcome.NO_EFFECT_PROVEN
                                        : TameStageOutcome.UNKNOWN,
                                // Attributes stage was never begun in this op (no sync ran).
                                TameStageOutcome.NO_EFFECT_PROVEN,
                                registerAbsent
                                        ? TameStageOutcome.NO_EFFECT_PROVEN
                                        : TameStageOutcome.UNKNOWN);
                if (canDenyContractTameParent(absentFacts)) {
                    denyPetOp(handle, "TAME_NO_EFFECT_PROVEN");
                    player.sendMessage(
                            PetGearTexts.plain("契約に使うアイテムを所持していません", NamedTextColor.RED));
                    return true;
                }
                // Non-consumption alone does not prove the whole attempt absent: hold.
                markPetOpUnknown(handle, "TAME_STAGE_UNKNOWN");
                player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
                return true;
            }
            if (consumeOutcome != TameStageOutcome.EFFECT_CONFIRMED
                    || !confirmPetOp(consumeChild)) {
                if (containerChild != null) {
                    markPetOpUnknown(containerChild, "CONTAINER_UNKNOWN");
                }
                markPetOpUnknown(consumeChild, "CONSUME_UNKNOWN");
                markPetOpUnknown(handle, "CONSUME_UNKNOWN");
                player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
                return true;
            }
            if (containerChild != null) {
                if (containerOutcome == TameStageOutcome.EFFECT_CONFIRMED) {
                    if (!confirmPetOp(containerChild)) {
                        markPetOpUnknown(handle, "CONTAINER_CONFIRM_FAILED");
                        player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
                        return true;
                    }
                } else {
                    // Partial effect: item consumed (CONSUME child stays CONFIRMED as the
                    // retained fact) but the empty-container return is unproven — hold for
                    // reconciliation, never re-return or re-consume.
                    markPetOpUnknown(containerChild, "CONTAINER_RETURN_UNKNOWN");
                    markPetOpUnknown(handle, "CONTAINER_RETURN_UNKNOWN");
                    player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
                    return true;
                }
            } else if (containerOutcome == TameStageOutcome.UNKNOWN) {
                markPetOpUnknown(handle, "CONTAINER_RETURN_UNKNOWN");
                player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
                return true;
            }
        }
        // Creative mode has no consumption effect to stage; PDC/register stages still apply.
        PetOperationJournal.OpHandle pdcChild =
                beginChildPetOp(
                        handle,
                        "PDC",
                        "CONTRACT_TAME",
                        petOpHash(handle.opId(), "PDC", player.getUniqueId().toString()),
                        "-",
                        "-");
        if (pdcChild == null) {
            markPetOpUnknown(handle, "PDC_BEGIN_FAILED");
            player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return true;
        }
        if (!processingPetOp(pdcChild)) {
            markPetOpUnknown(handle, "PDC_PROCESSING_FAILED");
            player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return true;
        }
        if (!petOpReadyForHandoff(handle, pdcChild)) {
            markPetOpUnknown(pdcChild, "PDC_HANDOFF_GATE");
            markPetOpUnknown(handle, "PDC_HANDOFF_GATE");
            player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return true;
        }
        boolean pdcVerified;
        try {
            entity.getPersistentDataContainer().set(
                    keys.petOwner, PersistentDataType.STRING, player.getUniqueId().toString());
            entity.getPersistentDataContainer().set(
                    keys.petId, PersistentDataType.STRING, entity.getUniqueId().toString());
            if (entity instanceof Allay allay) {
                allay.setCanDuplicate(false);
            }
            if (entity instanceof Mob mob) {
                mob.setRemoveWhenFarAway(false);
            }
            pdcVerified =
                    player.getUniqueId().toString().equals(
                                    entity.getPersistentDataContainer().get(keys.petOwner, PersistentDataType.STRING))
                            && entity.getUniqueId().toString().equals(
                                    entity.getPersistentDataContainer().get(keys.petId, PersistentDataType.STRING));
        } catch (RuntimeException ex) {
            pdcVerified = false;
        }
        if (!pdcVerified || !confirmPetOp(pdcChild)) {
            markPetOpUnknown(pdcChild, "PDC_UNKNOWN");
            markPetOpUnknown(handle, "PDC_UNKNOWN");
            player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return true;
        }
        PetOperationJournal.OpHandle registerChild =
                beginChildPetOp(
                        handle,
                        "REGISTER",
                        "CONTRACT_TAME",
                        petOpHash(handle.opId(), "REGISTER", player.getUniqueId().toString()),
                        "-",
                        "-");
        if (registerChild == null) {
            markPetOpUnknown(handle, "REGISTER_BEGIN_FAILED");
            player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return true;
        }
        if (!processingPetOp(registerChild)) {
            markPetOpUnknown(handle, "REGISTER_PROCESSING_FAILED");
            player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return true;
        }
        if (!petOpReadyForHandoff(handle, registerChild)) {
            markPetOpUnknown(registerChild, "REGISTER_HANDOFF_GATE");
            markPetOpUnknown(handle, "REGISTER_HANDOFF_GATE");
            player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return true;
        }
        PetRecord record;
        try {
            record = entity instanceof LivingEntity livingForRecord
                    ? registerNewInternal(livingForRecord, player.getUniqueId())
                    : null;
        } catch (RuntimeException ex) {
            record = null;
        }
        if (record == null) {
            // PDC (and possibly the item) already took effect, so this is UNKNOWN — never DENIED.
            markPetOpUnknown(registerChild, "REGISTER_FAILED");
            markPetOpUnknown(handle, "REGISTER_FAILED");
            player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return true;
        }
        // ATTRIBUTES stage (§8.5 L418): entity attribute sync is its own effect stage and runs
        // BEFORE the ledger save + parent CONFIRMED (previously it ran after the parent was
        // already confirmed), so its record mutations are saved with the registration and a
        // failure holds the whole attempt UNKNOWN instead of reporting success.
        PetOperationJournal.OpHandle attributesChild =
                beginChildPetOp(
                        handle,
                        "ATTRIBUTES",
                        "CONTRACT_TAME",
                        petOpHash(handle.opId(), "ATTRIBUTES", player.getUniqueId().toString()),
                        "-",
                        "-");
        if (attributesChild == null) {
            markPetOpUnknown(registerChild, "ATTRIBUTES_BEGIN_FAILED");
            markPetOpUnknown(handle, "ATTRIBUTES_BEGIN_FAILED");
            player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return true;
        }
        if (!processingPetOp(attributesChild)) {
            markPetOpUnknown(registerChild, "ATTRIBUTES_PROCESSING_FAILED");
            markPetOpUnknown(handle, "ATTRIBUTES_PROCESSING_FAILED");
            player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return true;
        }
        if (!petOpReadyForHandoff(handle, attributesChild)) {
            markPetOpUnknown(attributesChild, "ATTRIBUTES_HANDOFF_GATE");
            markPetOpUnknown(registerChild, "ATTRIBUTES_HANDOFF_GATE");
            markPetOpUnknown(handle, "ATTRIBUTES_HANDOFF_GATE");
            player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return true;
        }
        boolean attributesVerified;
        try {
            if (entity instanceof LivingEntity livingForAttributes) {
                syncEntityAttributes(livingForAttributes, record, safeReadGear(livingForAttributes));
                attributesVerified =
                        livingForAttributes.isValid()
                                && !livingForAttributes.isDead()
                                && Math.abs(record.lastMaxHp() - maxHealthOf(livingForAttributes))
                                        < 0.01d
                                && Math.abs(record.lastHp() - livingForAttributes.getHealth()) < 0.01d;
            } else {
                attributesVerified = false;
            }
        } catch (RuntimeException ex) {
            attributesVerified = false;
        }
        if (!attributesVerified) {
            markPetOpUnknown(attributesChild, "ATTRIBUTES_UNKNOWN");
            markPetOpUnknown(registerChild, "ATTRIBUTES_UNKNOWN");
            markPetOpUnknown(handle, "ATTRIBUTES_UNKNOWN");
            player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return true;
        }
        if (handle.generation() != registryStore.currentGeneration()
                || registerChild.generation() != registryStore.currentGeneration()
                || attributesChild.generation() != registryStore.currentGeneration()
                || !registryStore.saveSyncWithResult()) {
            // Item consumed + PDC written but ledger not saved: UNKNOWN orphan, no retry/re-consume.
            markPetOpUnknown(attributesChild, "SAVE_FAILED");
            markPetOpUnknown(registerChild, "SAVE_FAILED");
            markPetOpUnknown(handle, "SAVE_FAILED");
            player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return true;
        }
        if (!confirmPetOp(registerChild)) {
            markPetOpUnknown(handle, "REGISTER_CONFIRM_FAILED");
            player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return true;
        }
        if (!confirmPetOp(attributesChild)) {
            markPetOpUnknown(handle, "ATTRIBUTES_CONFIRM_FAILED");
            player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return true;
        }
        // All-stage reconciliation (§8.5 L418): the parent may CONFIRM only when every stage
        // fact is EFFECT_CONFIRMED (or proven not-applicable for consume/container).
        TameStageFacts confirmedFacts =
                new TameStageFacts(
                        consumeOutcome,
                        containerOutcome,
                        TameStageOutcome.EFFECT_CONFIRMED,
                        TameStageOutcome.EFFECT_CONFIRMED,
                        TameStageOutcome.EFFECT_CONFIRMED);
        if (judgeContractTameParent(confirmedFacts) != TameParentVerdict.CONFIRMED) {
            markPetOpUnknown(handle, "TAME_STAGE_UNKNOWN");
            player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return true;
        }
        if (!confirmPetOp(handle)) {
            player.sendMessage(PetGearTexts.plain(LEDGER_HELD_MESSAGE, NamedTextColor.RED));
            return true;
        }
        entity.getWorld().spawnParticle(Particle.HEART, entity.getLocation().add(0, 0.7, 0), 8, 0.3, 0.3, 0.3, 0.05);
        entity.getWorld().playSound(entity.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.4f);
        player.sendMessage(PetGearTexts.plain(
                PetSpecies.speciesDisplayName(type) + " と契約しました！（Shift+素手右クリックで管理画面）",
                NamedTextColor.AQUA));
        notifyOwnerUpdated(player.getUniqueId());
        return true;
    }

    /** Treat mutation + heal/FX only — no save, no owner notification; the caller owns persistence. */
    private int applyTreatEffectInternal(Player owner, LivingEntity living, PetRecord record) {
        if (rejectIfLedgerBlocked("applyTreatEffect")) {
            return 0;
        }
        record.setLastTreatAtMs(System.currentTimeMillis());
        double maxHp = maxHealthOf(living);
        living.setHealth(Math.min(maxHp, living.getHealth() + maxHp * 0.30d));
        int gainedXp = grantBondXpInternal(owner.getUniqueId(), living, record, 25, false);
        living.getWorld().spawnParticle(Particle.HEART, living.getLocation().add(0, 0.7, 0), 6, 0.25, 0.25, 0.25, 0.05);
        living.getWorld().playSound(living.getLocation(), Sound.ENTITY_GENERIC_EAT, 0.8f, 1.2f);
        return gainedXp;
    }

    private void clearPetRuntimeTimers(UUID petId) {
        if (petId == null) {
            return;
        }
        catAlertCooldownUntil.remove(petId);
        axolotlRegenCooldownUntil.remove(petId);
        parrotLastHealAt.remove(petId);
        allayLastAbsorbAt.remove(petId);
        tropicalFishLastHealAt.remove(petId);
        supportPulseLastAt.remove(petId);
        supportSanctuaryLastAt.remove(petId);
        happyRegenLastAt.remove(petId);
        starAuraLastAt.remove(petId);
        undyingCooldownUntil.remove(petId);
        lastPettingFxAt.remove(petId);
    }

    ActionResult grantAdminBondXp(Player owner, int xp) {
        if (owner == null || xp <= 0) {
            return new ActionResult(false, "有効な経験値量を指定してください");
        }
        if (isLedgerBlocked()) {
            return ledgerBlockedResult("grantAdminBondXp");
        }
        LivingEntity nearest = null;
        PetRecord nearestRecord = null;
        double bestDistSq = Double.MAX_VALUE;
        for (PetRecord rec : registryStore.petsOf(owner.getUniqueId())) {
            if (rec.inSoul()) {
                continue;
            }
            Entity entity = Bukkit.getEntity(rec.petId());
            if (!(entity instanceof LivingEntity living) || !living.isValid() || living.isDead()) {
                continue;
            }
            if (!living.getWorld().equals(owner.getWorld())) {
                continue;
            }
            double d2 = living.getLocation().distanceSquared(owner.getLocation());
            if (d2 < bestDistSq) {
                bestDistSq = d2;
                nearest = living;
                nearestRecord = rec;
            }
        }
        if (nearest == null || nearestRecord == null) {
            return new ActionResult(false, "同じワールドに呼び出し済みのペットが見つかりません");
        }
        PetOperationJournal.OpHandle handle =
                beginPetOp(
                        "GRANT_BOND_XP",
                        nearestRecord.petId(),
                        owner.getUniqueId(),
                        petOpHash("GRANT_BOND_XP", nearestRecord.petId().toString(), String.valueOf(xp)),
                        "-",
                        "-");
        if (handle == null) {
            return ledgerBlockedResult("grantAdminBondXp");
        }
        if (!processingPetOp(handle)) {
            return ledgerHeldResult("grantAdminBondXp", handle);
        }
        grantBondXpInternal(owner.getUniqueId(), nearest, nearestRecord, xp, false);
        if (!saveAndConfirmPetOp(handle)) {
            return new ActionResult(false, LEDGER_HELD_MESSAGE);
        }
        notifyOwnerUpdated(owner.getUniqueId());
        return new ActionResult(
                true,
                nearestRecord.name()
                        + " に絆XP +" + xp + " を付与しました（現在 Lv." + nearestRecord.bondLevel() + "）");
    }

    /**
     * Standalone passive bond-XP accrual (combat/kill rewards): gated by the ledger guard and
     * persisted asynchronously (full-snapshot async write, as before — this fires on every pet
     * hit, so a per-hit synchronous journal/save would regress the combat path). P2-6 recheck:
     * the owner notification is no longer fire-and-forget — it fires only after the save future
     * confirms {@code true}; a failed/unconfirmed save holds the store writes and never
     * notifies. The returned value is the accrued amount (0 when the failure is already known
     * at return time); user-initiated growth (petting/treat/admin) instead runs inside a
     * journalled operation via {@link #grantBondXpInternal} and confirms after a synchronous save.
     */
    int grantBondXp(UUID ownerId, LivingEntity pet, PetRecord record, int xp) {
        int adjustedXp = grantBondXpInternal(ownerId, pet, record, xp, true);
        if (adjustedXp <= 0) {
            return 0;
        }
        CompletableFuture<Boolean> saved;
        try {
            saved = registryStore.saveAsyncWithResult();
        } catch (RuntimeException ex) {
            registryStore.holdWrites("passive bond xp save failed");
            return 0;
        }
        if (saved == null) {
            registryStore.holdWrites("passive bond xp save failed");
            return 0;
        }
        saved.whenComplete(
                (ok, err) -> {
                    if (err == null && Boolean.TRUE.equals(ok)) {
                        Runnable notify = () -> notifyOwnerUpdated(ownerId);
                        if (plugin != null && plugin.isEnabled()) {
                            PluginTasks.runSync(plugin, notify);
                        } else {
                            notify.run();
                        }
                    } else {
                        registryStore.holdWrites("passive bond xp save failed");
                    }
                });
        if (saved.isDone()) {
            try {
                return Boolean.TRUE.equals(saved.getNow(null)) ? adjustedXp : 0;
            } catch (RuntimeException ex) {
                return 0;
            }
        }
        return adjustedXp;
    }

    /** Mutates bond XP/level only — no save, no owner notification; the caller owns persistence. */
    int grantBondXpInternal(UUID ownerId, LivingEntity pet, PetRecord record, int xp, boolean emitLevelUp) {
        if (record == null || xp <= 0 || rejectIfLedgerBlocked("grantBondXp")) {
            return 0;
        }
        PetBuildCatalog.EffectiveBonuses bonuses = record.effectiveBonuses(System.currentTimeMillis());
        int adjustedXp = Math.max(1, (int) Math.round(xp * bonuses.bondXpMult()));
        int effectiveMaxLv = record.effectiveMaxLevel(settings.bondMaxLevel());
        PetRpgMath.BondProgress next =
                PetBuildCatalog.addAwakenedBondXp(record.bondLevel(), record.bondXp(), adjustedXp, effectiveMaxLv);
        record.setBondLevel(next.level());
        record.setBondXp(next.xp());
        if (next.leveledUp()) {
            syncEntityAttributes(pet, record, safeReadGear(pet));
            pet.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, pet.getLocation().add(0, 0.8, 0), 12, 0.35, 0.35, 0.35, 0.05);
            if (emitLevelUp) {
                Player owner = Bukkit.getPlayer(ownerId);
                if (owner != null && owner.isOnline()) {
                    owner.sendMessage(PetGearTexts.plain(
                            record.name() + " の絆レベルが Lv." + next.level() + " に上がった！",
                            NamedTextColor.GOLD));
                }
            }
        }
        return adjustedXp;
    }

    private void scheduleBleed(LivingEntity source, LivingEntity victim, double damagePerSec, int seconds) {
        if (victim == null || damagePerSec <= 0.0d || seconds <= 0) {
            return;
        }
        UUID victimId = victim.getUniqueId();
        for (int i = 1; i <= seconds; i++) {
            PluginTasks.runLater(plugin, () -> {
                if (!victim.isValid() || victim.isDead()) {
                    return;
                }
                activeBleedTick.add(victimId);
                try {
                    if (source != null && source.isValid()) {
                        victim.damage(damagePerSec, source);
                    } else {
                        victim.damage(damagePerSec);
                    }
                    victim.getWorld().spawnParticle(Particle.DAMAGE_INDICATOR, victim.getLocation().add(0, 0.7, 0), 4, 0.2, 0.2, 0.2, 0.05);
                } finally {
                    activeBleedTick.remove(victimId);
                }
            }, i * 20L);
        }
    }

    private void applyParrotHeal(Player owner, LivingEntity parrot, double amount, double radius) {
        if (amount <= 0.0d || radius <= 0.0d) {
            return;
        }
        double radiusSq = radius * radius;
        World world = parrot.getWorld();
        if (owner.getWorld().equals(world) && owner.getLocation().distanceSquared(parrot.getLocation()) <= radiusSq) {
            healEntity(owner, amount);
        }
        for (Entity nearby : world.getNearbyEntities(parrot.getLocation(), radius, radius, radius)) {
            if (nearby instanceof LivingEntity living && isOwnedBy(living, owner.getUniqueId())) {
                healEntity(living, amount);
            }
        }
    }

    private void collectDropsForOwner(Player owner, LivingEntity allay, double radius) {
        if (radius <= 0.0d
                || owner.isDead()
                || owner.getGameMode() == GameMode.SPECTATOR
                || !owner.getWorld().equals(allay.getWorld())) {
            return;
        }
        if (owner.getLocation().distanceSquared(allay.getLocation()) > 1024.0d) {
            return;
        }
        for (Entity entity : allay.getWorld().getNearbyEntities(allay.getLocation(), radius, radius, radius)) {
            if (!(entity instanceof Item item) || !item.isValid() || item.isDead()) {
                continue;
            }
            if (!item.canPlayerPickup() || item.getPickupDelay() > 15) {
                continue;
            }
            UUID itemOwner = item.getOwner();
            if (itemOwner != null && !owner.getUniqueId().equals(itemOwner)) {
                continue;
            }
            ItemStack stack = item.getItemStack();
            if (stack == null || stack.isEmpty() || PetGearFox.isVisual(stack, keys.visual)) {
                continue;
            }
            Map<Integer, ItemStack> left = owner.getInventory().addItem(stack.clone());
            if (left.isEmpty()) {
                item.remove();
            } else {
                ItemStack remaining = left.values().iterator().next();
                if (remaining.getAmount() < stack.getAmount()) {
                    item.setItemStack(remaining);
                }
            }
        }
    }

    private int countNearbyAlliedWolves(LivingEntity wolf, UUID ownerId, double radius) {
        if (ownerId == null) {
            return 0;
        }
        int count = 0;
        for (Entity nearby : wolf.getNearbyEntities(radius, radius, radius)) {
            if (nearby instanceof Wolf && !nearby.getUniqueId().equals(wolf.getUniqueId()) && isOwnedBy(nearby, ownerId)) {
                count++;
            }
        }
        return count;
    }

    private LivingEntity findNearestHostile(LivingEntity pet, UUID ownerId, double radius) {
        LivingEntity best = null;
        double bestDistSq = Double.MAX_VALUE;
        Location origin = pet.getLocation();
        for (Entity nearby : pet.getNearbyEntities(radius, radius, radius)) {
            if (!(nearby instanceof Monster monster) || !monster.isValid() || monster.isDead()) {
                continue;
            }
            if (monster.getScoreboardTags().contains("fugu_combat_minion") || isAlliedEntity(ownerId, monster)) {
                continue;
            }
            double distSq = monster.getLocation().distanceSquared(origin);
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                best = monster;
            }
        }
        return best;
    }

    private boolean isAlliedEntity(UUID ownerId, Entity target) {
        if (ownerId == null || target == null) {
            return false;
        }
        if (ownerId.equals(target.getUniqueId()) || target.getScoreboardTags().contains("fugu_combat_minion")) {
            return true;
        }
        return isOwnedBy(target, ownerId);
    }

    private Entity findOrLoadLivePet(PetRecord record) {
        Entity direct = Bukkit.getEntity(record.petId());
        if (direct != null) {
            return direct;
        }
        World world = Bukkit.getWorld(record.lastWorld());
        if (world == null) {
            return null;
        }
        int chunkX = ((int) Math.floor(record.lastX())) >> 4;
        int chunkZ = ((int) Math.floor(record.lastZ())) >> 4;
        Chunk chunk = world.getChunkAt(chunkX, chunkZ);
        if (!chunk.isLoaded()) {
            chunk.load();
        }
        Entity afterLoad = Bukkit.getEntity(record.petId());
        if (afterLoad != null) {
            return afterLoad;
        }
        // Fallback search within the loaded chunk by petId PDC (strict UUID match; never spawns duplicate)
        for (Entity entity : chunk.getEntities()) {
            String pdcId = entity.getPersistentDataContainer().get(keys.petId, PersistentDataType.STRING);
            if (record.petId().toString().equals(pdcId)) {
                return entity;
            }
        }
        return null;
    }

    private PetRecord ownedRecord(UUID ownerId, UUID petId) {
        PetRecord record = registryStore.getPet(petId);
        if (record == null || !ownerId.equals(record.ownerId())) {
            return null;
        }
        return record;
    }

    private void updateLiveSnapshot(LivingEntity living, PetRecord record) {
        if (rejectIfLedgerBlocked("updateLiveSnapshot")) {
            return;
        }
        Location loc = living.getLocation();
        record.setLastLocation(
                loc.getWorld() != null ? loc.getWorld().getName() : record.lastWorld(),
                loc.getX(),
                loc.getY(),
                loc.getZ());
        record.setLastMaxHp(maxHealthOf(living));
        record.setLastHp(living.getHealth());
        record.setName(displayNameOf(living));
        if (living instanceof Sittable s) {
            record.setSitting(s.isSitting());
        }
        record.setBackpack(visualService.isInBackpack(living));
    }

    private ItemStack[] safeReadGear(Entity entity) {
        try {
            return gearStore.read(entity);
        } catch (RuntimeException ex) {
            return new ItemStack[PetGearSlot.values().length];
        }
    }

    private void clearB169Modifiers(LivingEntity pet) {
        removeModifier(pet, Attribute.MAX_HEALTH, keys.bondHealthMod);
        removeModifier(pet, Attribute.MAX_HEALTH, keys.affixHealthMod);
        removeModifier(pet, Attribute.MAX_HEALTH, keys.buildHealthMod);
        removeModifier(pet, Attribute.MOVEMENT_SPEED, keys.bondSpeedMod);
        removeModifier(pet, Attribute.MOVEMENT_SPEED, keys.buildSpeedMod);
        removeModifier(pet, Attribute.KNOCKBACK_RESISTANCE, keys.affixKbMod);
        removeModifier(pet, Attribute.KNOCKBACK_RESISTANCE, keys.buildKbMod);
        double max = maxHealthOf(pet);
        if (pet.getHealth() > max) {
            pet.setHealth(max);
        }
    }

    private static void setModifier(
            LivingEntity entity,
            Attribute attribute,
            NamespacedKey key,
            double amount,
            AttributeModifier.Operation op) {
        AttributeInstance instance = entity.getAttribute(attribute);
        if (instance == null) {
            return;
        }
        instance.removeModifier(key);
        if (Double.isFinite(amount) && amount > 0.0d) {
            instance.addTransientModifier(new AttributeModifier(key, amount, op, EquipmentSlotGroup.ANY));
        }
    }

    private static void removeModifier(LivingEntity entity, Attribute attribute, NamespacedKey key) {
        AttributeInstance instance = entity.getAttribute(attribute);
        if (instance != null) {
            instance.removeModifier(key);
        }
    }

    private static double maxHealthOf(LivingEntity living) {
        AttributeInstance inst = living.getAttribute(Attribute.MAX_HEALTH);
        return inst == null ? 20.0d : Math.max(1.0d, inst.getValue());
    }

    private static void healEntity(LivingEntity living, double amount) {
        if (living == null || !living.isValid() || living.isDead() || amount <= 0.0d) {
            return;
        }
        double max = maxHealthOf(living);
        living.setHealth(Math.min(max, living.getHealth() + amount));
    }

    private static boolean canActivelyAggro(EntityType type) {
        return type == EntityType.WOLF || type == EntityType.CAT || type == EntityType.FOX || type == EntityType.AXOLOTL;
    }

    private static boolean isInWaterOrRain(LivingEntity entity) {
        if (entity.isInWater()) {
            return true;
        }
        World world = entity.getWorld();
        if (!world.hasStorm()) {
            return false;
        }
        Location loc = entity.getLocation();
        int highest = world.getHighestBlockYAt(loc.getBlockX(), loc.getBlockZ());
        return loc.getBlockY() >= highest;
    }

    private static Location safeLocationNear(Location center) {
        if (center == null || center.getWorld() == null) {
            return center;
        }
        World world = center.getWorld();
        int bx = center.getBlockX();
        int by = center.getBlockY();
        int bz = center.getBlockZ();
        int[][] offsets = {{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {-1, -1}, {1, -1}, {-1, 1}};
        for (int[] off : offsets) {
            for (int dy = 1; dy >= -2; dy--) {
                Block feet = world.getBlockAt(bx + off[0], by + dy, bz + off[1]);
                Block head = world.getBlockAt(bx + off[0], by + dy + 1, bz + off[1]);
                Block ground = world.getBlockAt(bx + off[0], by + dy - 1, bz + off[1]);
                if (feet.isPassable() && head.isPassable() && !feet.isLiquid() && ground.getType().isSolid()) {
                    return new Location(world, bx + off[0] + 0.5d, by + dy, bz + off[1] + 0.5d, center.getYaw(), 0.0f);
                }
            }
        }
        return center.clone();
    }

    private static boolean isNear(Player owner, Entity pet) {
        return owner != null
                && pet != null
                && owner.getWorld().equals(pet.getWorld())
                && owner.getLocation().distanceSquared(pet.getLocation()) <= 24.0d * 24.0d;
    }

    static boolean isHostileMob(LivingEntity victim) {
        return victim instanceof Monster
                || victim instanceof Slime
                || victim instanceof Phantom
                || victim instanceof Ghast
                || victim instanceof Shulker
                || victim instanceof Hoglin;
    }

    static void applyAllayAbsorption(Player owner, double cap) {
        if (owner == null || cap <= 0.0d) {
            return;
        }
        double before = Math.max(0.0d, owner.getAbsorptionAmount());
        int neededAmp = Math.max(0, (int) Math.ceil(cap / 4.0d) - 1);
        PotionEffect existing = owner.getPotionEffect(PotionEffectType.ABSORPTION);
        if (existing != null && existing.getAmplifier() > neededAmp) {
            return;
        }
        if (existing == null || existing.getAmplifier() < neededAmp || existing.getDuration() < 60) {
            owner.addPotionEffect(
                    new PotionEffect(PotionEffectType.ABSORPTION, 260, neededAmp, true, false, true));
        }
        double maxForAmp = (neededAmp + 1) * 4.0d;
        double targetAmount = Math.min(maxForAmp, Math.max(before, Math.min(cap, maxForAmp)));
        owner.setAbsorptionAmount(targetAmount);
    }

    private static boolean consumeMatchingTreat(Player player, EntityType species) {
        for (int i = 0; i < player.getInventory().getSize(); i++) {
            ItemStack item = player.getInventory().getItem(i);
            if (item == null || item.isEmpty()) {
                continue;
            }
            if (!PetSpecies.isTreatMaterial(species, item.getType())) {
                continue;
            }
            if (player.getGameMode() == GameMode.CREATIVE) {
                return true;
            }
            if (item.getType() == Material.TROPICAL_FISH_BUCKET) {
                if (item.getAmount() <= 1) {
                    player.getInventory().setItem(i, new ItemStack(Material.WATER_BUCKET));
                } else {
                    item.setAmount(item.getAmount() - 1);
                    giveOrDropList(player, List.of(new ItemStack(Material.WATER_BUCKET)));
                }
                return true;
            }
            if (item.getAmount() <= 1) {
                player.getInventory().setItem(i, null);
            } else {
                item.setAmount(item.getAmount() - 1);
            }
            return true;
        }
        return false;
    }

    private static void consumeTreatInHand(Player player, ItemStack hand) {
        if (player.getGameMode() == GameMode.CREATIVE || hand == null || hand.isEmpty()) {
            return;
        }
        if (hand.getType() == Material.TROPICAL_FISH_BUCKET) {
            if (hand.getAmount() <= 1) {
                player.getInventory().setItemInMainHand(new ItemStack(Material.WATER_BUCKET));
            } else {
                hand.setAmount(hand.getAmount() - 1);
                giveOrDropList(player, List.of(new ItemStack(Material.WATER_BUCKET)));
            }
            return;
        }
        consumeOneInHand(player, hand);
    }

    private static void consumeOneInHand(Player player, ItemStack hand) {
        if (player.getGameMode() == GameMode.CREATIVE || hand == null || hand.isEmpty()) {
            return;
        }
        if (hand.getAmount() <= 1) {
            player.getInventory().setItemInMainHand(null);
        } else {
            hand.setAmount(hand.getAmount() - 1);
        }
    }

    // ---------- B-271 §8.5 verified-grant & receipt helpers (soul paths) ----------

    /** Outcome of a verified grant: every requested stack received (inventory read-back or verified drop). */
    record GrantReceipt(int requestedStacks, int verifiedStacks, boolean fullyVerified) {}

    private static GrantReceipt giveOrDropGearVerified(Player owner, ItemStack[] gear) {
        List<ItemStack> items = new ArrayList<>();
        if (gear != null) {
            for (ItemStack stack : gear) {
                if (stack != null && !stack.isEmpty()) {
                    items.add(stack);
                }
            }
        }
        return giveOrDropListVerified(owner, items);
    }

    /**
     * Grants stacks one by one and verifies receipt per stack: inventory delta by similarity
     * read-back plus, for leftovers, a dropped {@link Item} read back as valid with its amount.
     * Stops at the first unverifiable stack (partial grant) so the caller can hold UNKNOWN with
     * the holding ledger untouched — never auto-re-granted.
     */
    static GrantReceipt giveOrDropListVerified(Player owner, Collection<ItemStack> items) {
        List<ItemStack> stacks = new ArrayList<>();
        if (items != null) {
            for (ItemStack stack : items) {
                if (stack != null && !stack.isEmpty()) {
                    stacks.add(stack);
                }
            }
        }
        List<Boolean> verdicts = new ArrayList<>();
        for (ItemStack expected : stacks) {
            int expectedAmount = expected.getAmount();
            int before = similarAmount(owner, expected);
            HashMap<Integer, ItemStack> left;
            try {
                left = owner.getInventory().addItem(expected.clone());
            } catch (RuntimeException ex) {
                verdicts.add(false);
                break;
            }
            int droppedVerified = 0;
            if (left != null) {
                for (ItemStack leftover : left.values()) {
                    if (leftover == null || leftover.isEmpty()) {
                        continue;
                    }
                    try {
                        Item dropped = owner.getWorld().dropItemNaturally(owner.getLocation(), leftover.clone());
                        if (dropped != null && dropped.isValid() && !dropped.isDead()) {
                            ItemStack droppedStack = dropped.getItemStack();
                            if (droppedStack != null) {
                                droppedVerified += droppedStack.getAmount();
                            }
                        }
                    } catch (RuntimeException ex) {
                        // Unverified drop: counted as zero below, upstream holds UNKNOWN.
                    }
                }
            }
            int inventoryReceived = Math.max(0, similarAmount(owner, expected) - before);
            boolean stackVerified = verifyGrantOutcome(
                    expectedAmount, inventoryReceived, droppedVerified > 0, droppedVerified);
            verdicts.add(stackVerified);
            if (!stackVerified) {
                break;
            }
        }
        return judgeGrantOutcome(stacks.size(), verdicts);
    }

    /** Pure per-stack grant verdict from lightweight amounts (headless-testable; no ItemStack). */
    static boolean verifyGrantOutcome(
            int requested, int acceptedInInventory, boolean dropSpawned, int dropVerifiedCount) {
        int verified = Math.max(0, acceptedInInventory)
                + (dropSpawned ? Math.max(0, dropVerifiedCount) : 0);
        return requested > 0 && verified >= requested;
    }

    /** Pure aggregate: counts leading verified stacks; fully verified only when every stack verified. */
    static GrantReceipt judgeGrantOutcome(int requestedStacks, List<Boolean> stackVerdicts) {
        int verifiedStacks = 0;
        boolean all = true;
        if (stackVerdicts != null) {
            for (Boolean verdict : stackVerdicts) {
                if (Boolean.TRUE.equals(verdict)) {
                    verifiedStacks++;
                } else {
                    all = false;
                    break;
                }
            }
        }
        int requested = Math.max(0, requestedStacks);
        return new GrantReceipt(requested, verifiedStacks, all && verifiedStacks == requested);
    }

    private static int similarAmount(Player owner, ItemStack template) {
        try {
            ItemStack[] contents = owner.getInventory().getContents();
            if (contents == null) {
                return 0;
            }
            int total = 0;
            for (ItemStack item : contents) {
                if (item != null && !item.isEmpty() && similarOrSameType(item, template)) {
                    total += item.getAmount();
                }
            }
            return total;
        } catch (RuntimeException ex) {
            return 0;
        }
    }

    /**
     * Similarity with a same-type fallback only when the item factory is unavailable (headless
     * tests). Production always takes the {@code isSimilar} path; the before/after delta method
     * keeps the fallback amount-exact.
     */
    private static boolean similarOrSameType(ItemStack item, ItemStack template) {
        try {
            return item.isSimilar(template);
        } catch (RuntimeException ex) {
            return item.getType() == template.getType();
        }
    }

    /** Writes the receipt-ticket PDC only now (post-grant, post-save) and verifies it by read-back. */
    private boolean writeVerifiedReceiptTicket(Player owner, PetOperationJournal.OpHandle handle) {
        if (owner == null || handle == null || PET_OP_RECEIPT_KEY == null) {
            return false;
        }
        try {
            owner.getPersistentDataContainer().set(
                    PET_OP_RECEIPT_KEY, PersistentDataType.STRING, handle.opId());
            return handle.opId().equals(
                    owner.getPersistentDataContainer().get(PET_OP_RECEIPT_KEY, PersistentDataType.STRING));
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /** Non-secret signature used only as hash input for soul-gear journal rows (never logged raw). */
    private static String gearSignature(ItemStack[] gear) {
        StringBuilder sb = new StringBuilder();
        if (gear != null) {
            for (ItemStack piece : gear) {
                if (piece != null && !piece.isEmpty()) {
                    sb.append(piece.getType().name()).append(':').append(piece.getAmount()).append(';');
                }
            }
        }
        return sb.toString();
    }

    /** True when no preserved (non-vanishing) soul piece still appears among the death drops. */
    private static boolean preservedCopiesStripped(List<ItemStack> drops, ItemStack[] preserved) {
        if (drops == null) {
            return false;
        }
        if (preserved == null) {
            return true;
        }
        for (ItemStack piece : preserved) {
            if (piece == null || piece.isEmpty()) {
                continue;
            }
            for (ItemStack drop : drops) {
                if (drop != null && !drop.isEmpty() && drop.isSimilar(piece)) {
                    return false;
                }
            }
        }
        return true;
    }

    // ---------- B-271 §8.5 awaken shard-consume verification (P1-2 recheck) ----------

    enum ShardConsumeVerdict {
        CONSUMED_VERIFIED,
        PROVEN_NOT_CONSUMED,
        UNKNOWN
    }

    /**
     * Pure verdict for the awaken soul-shard consume from before/after inventory counts.
     * {@code consumeMultiple} is all-or-nothing, so a failed call with an unchanged verified
     * count is {@code PROVEN_NOT_CONSUMED} (the only DENIED-eligible outcome, paired with the
     * coin-refund compensation child); a verified decrease by exactly {@code cost} is
     * {@code CONSUMED_VERIFIED}; unverifiable/partial counts are {@code UNKNOWN} and held.
     */
    static ShardConsumeVerdict judgeShardConsumeVerified(
            boolean countsOk, boolean consumeCallOk, int before, int after, int cost) {
        if (!countsOk || cost <= 0 || before < 0 || after < 0) {
            return ShardConsumeVerdict.UNKNOWN;
        }
        if (consumeCallOk && before >= cost && after == before - cost) {
            return ShardConsumeVerdict.CONSUMED_VERIFIED;
        }
        if (!consumeCallOk && after == before) {
            return ShardConsumeVerdict.PROVEN_NOT_CONSUMED;
        }
        return ShardConsumeVerdict.UNKNOWN;
    }

    // ---------- B-271 §8.5 contract-tame consume verification ----------

    enum TameConsumeResult {
        CONSUMED_VERIFIED,
        NOT_CONSUMED_PROVEN,
        UNKNOWN
    }

    /** Lightweight read-back facts for tame-consume judgement (no ItemStack; headless-testable). */
    record TameConsumeObservation(
            boolean snapshotEmpty,
            boolean inventoryAccessFailed,
            boolean mainHandEmpty,
            boolean fishBucket,
            int beforeAmount,
            int afterAmount,
            boolean replacementIsBucket,
            boolean bucketGrantVerified) {}

    /**
     * Per-stage outcome of contract taming (§8.5 L418 revised): every effect stage — item
     * consume, empty-container return/drop, entity PDC, entity attributes, registry
     * registration — is reconciled separately before the parent verdict is judged.
     */
    enum TameStageOutcome {
        EFFECT_CONFIRMED,
        NO_EFFECT_PROVEN,
        NOT_APPLICABLE_PROVEN,
        UNKNOWN
    }

    enum TameParentVerdict {
        DENIED,
        CONFIRMED,
        UNKNOWN
    }

    /** All-stage read-back facts for one contract-tame attempt (headless-testable). */
    record TameStageFacts(
            TameStageOutcome consume,
            TameStageOutcome containerReturn,
            TameStageOutcome pdc,
            TameStageOutcome entityAttributes,
            TameStageOutcome register) {}

    /**
     * Pure parent verdict from all-stage facts (§8.5 L418): {@code DENIED} only when every
     * applicable stage is proven absent (consume/container may additionally be proven
     * not-applicable, e.g. creative mode or a non-container material) — item non-consumption
     * alone is never sufficient. {@code CONFIRMED} only when every applicable stage's effect
     * is confirmed. Any {@code UNKNOWN} or mixed partial outcome is {@code UNKNOWN}: the
     * caller keeps the confirmed facts, holds for reconciliation, and never re-runs a stage.
     */
    static TameParentVerdict judgeContractTameParent(TameStageFacts facts) {
        if (facts == null
                || facts.consume() == null
                || facts.containerReturn() == null
                || facts.pdc() == null
                || facts.entityAttributes() == null
                || facts.register() == null) {
            return TameParentVerdict.UNKNOWN;
        }
        boolean consumeAbsent =
                facts.consume() == TameStageOutcome.NO_EFFECT_PROVEN
                        || facts.consume() == TameStageOutcome.NOT_APPLICABLE_PROVEN;
        boolean containerAbsent =
                facts.containerReturn() == TameStageOutcome.NO_EFFECT_PROVEN
                        || facts.containerReturn() == TameStageOutcome.NOT_APPLICABLE_PROVEN;
        boolean allAbsent =
                consumeAbsent
                        && containerAbsent
                        && facts.pdc() == TameStageOutcome.NO_EFFECT_PROVEN
                        && facts.entityAttributes() == TameStageOutcome.NO_EFFECT_PROVEN
                        && facts.register() == TameStageOutcome.NO_EFFECT_PROVEN;
        if (allAbsent) {
            return TameParentVerdict.DENIED;
        }
        boolean consumeDone =
                facts.consume() == TameStageOutcome.EFFECT_CONFIRMED
                        || facts.consume() == TameStageOutcome.NOT_APPLICABLE_PROVEN;
        boolean containerDone =
                facts.containerReturn() == TameStageOutcome.EFFECT_CONFIRMED
                        || facts.containerReturn() == TameStageOutcome.NOT_APPLICABLE_PROVEN;
        boolean allDone =
                consumeDone
                        && containerDone
                        && facts.pdc() == TameStageOutcome.EFFECT_CONFIRMED
                        && facts.entityAttributes() == TameStageOutcome.EFFECT_CONFIRMED
                        && facts.register() == TameStageOutcome.EFFECT_CONFIRMED;
        return allDone ? TameParentVerdict.CONFIRMED : TameParentVerdict.UNKNOWN;
    }

    /** True only when {@link #judgeContractTameParent} proves the whole attempt had no effect. */
    static boolean canDenyContractTameParent(TameStageFacts facts) {
        return judgeContractTameParent(facts) == TameParentVerdict.DENIED;
    }

    /** Maps a consume verdict onto its stage outcome (partial/unverifiable stays UNKNOWN). */
    static TameStageOutcome stageOutcomeForConsume(TameConsumeResult result) {
        if (result == TameConsumeResult.CONSUMED_VERIFIED) {
            return TameStageOutcome.EFFECT_CONFIRMED;
        }
        if (result == TameConsumeResult.NOT_CONSUMED_PROVEN) {
            return TameStageOutcome.NO_EFFECT_PROVEN;
        }
        return TameStageOutcome.UNKNOWN;
    }

    /**
     * Pure tame-consume verdict from read-back facts. Only a proven no-op (empty snapshot or
     * empty main hand, no access failure) is {@code NOT_CONSUMED_PROVEN}; a verified decrease
     * (or verified bucket replacement/grant for fish buckets) is {@code CONSUMED_VERIFIED};
     * anything else — including inventory access failure — is {@code UNKNOWN}.
     */
    static TameConsumeResult judgeTameConsumeVerified(TameConsumeObservation observation) {
        if (observation == null || observation.snapshotEmpty()) {
            return TameConsumeResult.NOT_CONSUMED_PROVEN;
        }
        if (observation.inventoryAccessFailed()) {
            return TameConsumeResult.UNKNOWN;
        }
        if (observation.mainHandEmpty()) {
            return TameConsumeResult.NOT_CONSUMED_PROVEN;
        }
        if (observation.fishBucket()) {
            if (observation.beforeAmount() <= 1) {
                return observation.replacementIsBucket()
                        ? TameConsumeResult.CONSUMED_VERIFIED
                        : TameConsumeResult.UNKNOWN;
            }
            boolean handOk = observation.afterAmount() == observation.beforeAmount() - 1;
            return handOk && observation.bucketGrantVerified()
                    ? TameConsumeResult.CONSUMED_VERIFIED
                    : TameConsumeResult.UNKNOWN;
        }
        return observation.afterAmount() == observation.beforeAmount() - 1
                ? TameConsumeResult.CONSUMED_VERIFIED
                : TameConsumeResult.UNKNOWN;
    }

    /** Amount for judgement: a missing/empty read-back stack counts as 0. */
    private static int judgedAmount(ItemStack stack) {
        return stack == null || stack.isEmpty() ? 0 : stack.getAmount();
    }

    /**
     * Consumes one tame item from the live main hand and verifies by read-back. Only a proven
     * no-op ({@code NOT_CONSUMED_PROVEN}, empty hand) may lead the caller to DENIED; any partial
     * or unverifiable outcome is {@code UNKNOWN} and held.
     */
    static TameConsumeResult consumeTameItemVerified(Player player, ItemStack hand) {
        try {
            if (hand == null || hand.isEmpty()) {
                return judgeTameConsumeVerified(
                        new TameConsumeObservation(true, false, true, false, 0, 0, false, false));
            }
            ItemStack main = player.getInventory().getItemInMainHand();
            if (main == null || main.isEmpty() || main.getAmount() <= 0) {
                return judgeTameConsumeVerified(
                        new TameConsumeObservation(false, false, true, false, 0, 0, false, false));
            }
            int before = main.getAmount();
            boolean fishBucket = main.getType() == Material.TROPICAL_FISH_BUCKET;
            if (fishBucket && before <= 1) {
                player.getInventory().setItemInMainHand(new ItemStack(Material.WATER_BUCKET));
                ItemStack after = player.getInventory().getItemInMainHand();
                boolean replacementIsBucket =
                        after != null && after.getType() == Material.WATER_BUCKET;
                return judgeTameConsumeVerified(new TameConsumeObservation(
                        false, false, false, true, before, judgedAmount(after),
                        replacementIsBucket, false));
            }
            if (fishBucket) {
                main.setAmount(before - 1);
                GrantReceipt bucketReceipt =
                        giveOrDropListVerified(player, List.of(new ItemStack(Material.WATER_BUCKET)));
                ItemStack after = player.getInventory().getItemInMainHand();
                return judgeTameConsumeVerified(new TameConsumeObservation(
                        false, false, false, true, before, judgedAmount(after), false,
                        bucketReceipt.fullyVerified()));
            }
            if (before <= 1) {
                player.getInventory().setItemInMainHand(null);
                ItemStack after = player.getInventory().getItemInMainHand();
                return judgeTameConsumeVerified(new TameConsumeObservation(
                        false, false, false, false, before, judgedAmount(after), false, false));
            }
            main.setAmount(before - 1);
            ItemStack after = player.getInventory().getItemInMainHand();
            return judgeTameConsumeVerified(new TameConsumeObservation(
                    false, false, false, false, before, judgedAmount(after), false, false));
        } catch (RuntimeException ex) {
            return judgeTameConsumeVerified(
                    new TameConsumeObservation(false, true, false, false, 0, 0, false, false));
        }
    }

    /**
     * Empty-container return material for a filled-container tame item (§8.5 L418: milk bucket
     * → empty bucket and equivalents, including inventory return or verified drop), or
     * {@code null} when the material carries no container to return.
     */
    static Material containerReturnMaterial(Material material) {
        if (material == null) {
            return null;
        }
        return switch (material) {
            case TROPICAL_FISH_BUCKET -> Material.WATER_BUCKET;
            case MILK_BUCKET, WATER_BUCKET, LAVA_BUCKET, COD_BUCKET, SALMON_BUCKET, TADPOLE_BUCKET,
                    AXOLOTL_BUCKET, POWDER_SNOW_BUCKET -> Material.BUCKET;
            default -> material.name().endsWith("_BUCKET") ? Material.BUCKET : null;
        };
    }

    /** Staged consume outcome: the item-consumption verdict and the container-return outcome. */
    record TameStagedConsume(TameConsumeResult consume, TameStageOutcome containerReturn) {}

    /**
     * Consumes one tame item from the live main hand in a single mutation while judging the
     * empty-container return as its own stage (§8.5 L418): a fish/liquid bucket replaced in-hand
     * (amount 1) or granted/dropped verified (stacked) confirms the container stage; a partial
     * or unverified return is {@code UNKNOWN} even when the item itself was consumed — the
     * caller keeps both facts and never re-returns. A proven empty hand proves both stages
     * absent when a container was applicable, and not-applicable otherwise.
     */
    static TameStagedConsume consumeTameItemStaged(Player player, ItemStack hand) {
        Material returnMaterial = hand == null ? null : containerReturnMaterial(hand.getType());
        boolean containerApplicable = returnMaterial != null;
        try {
            if (hand == null || hand.isEmpty()) {
                return new TameStagedConsume(
                        TameConsumeResult.NOT_CONSUMED_PROVEN,
                        containerApplicable
                                ? TameStageOutcome.NO_EFFECT_PROVEN
                                : TameStageOutcome.NOT_APPLICABLE_PROVEN);
            }
            ItemStack main = player.getInventory().getItemInMainHand();
            if (main == null || main.isEmpty() || main.getAmount() <= 0) {
                return new TameStagedConsume(
                        TameConsumeResult.NOT_CONSUMED_PROVEN,
                        containerApplicable
                                ? TameStageOutcome.NO_EFFECT_PROVEN
                                : TameStageOutcome.NOT_APPLICABLE_PROVEN);
            }
            Material liveReturnMaterial = containerReturnMaterial(main.getType());
            containerApplicable = liveReturnMaterial != null;
            int before = main.getAmount();
            if (before <= 1) {
                if (containerApplicable) {
                    player.getInventory().setItemInMainHand(new ItemStack(liveReturnMaterial));
                    ItemStack after = player.getInventory().getItemInMainHand();
                    boolean replaced =
                            after != null
                                    && after.getType() == liveReturnMaterial
                                    && judgedAmount(after) == 1;
                    return new TameStagedConsume(
                            replaced ? TameConsumeResult.CONSUMED_VERIFIED : TameConsumeResult.UNKNOWN,
                            replaced ? TameStageOutcome.EFFECT_CONFIRMED : TameStageOutcome.UNKNOWN);
                }
                player.getInventory().setItemInMainHand(null);
                ItemStack after = player.getInventory().getItemInMainHand();
                boolean cleared = after == null || after.isEmpty();
                return new TameStagedConsume(
                        cleared ? TameConsumeResult.CONSUMED_VERIFIED : TameConsumeResult.UNKNOWN,
                        TameStageOutcome.NOT_APPLICABLE_PROVEN);
            }
            main.setAmount(before - 1);
            TameStageOutcome containerOutcome = TameStageOutcome.NOT_APPLICABLE_PROVEN;
            if (containerApplicable) {
                GrantReceipt receipt =
                        giveOrDropListVerified(player, List.of(new ItemStack(liveReturnMaterial)));
                containerOutcome =
                        receipt.fullyVerified()
                                ? TameStageOutcome.EFFECT_CONFIRMED
                                : TameStageOutcome.UNKNOWN;
            }
            ItemStack after = player.getInventory().getItemInMainHand();
            boolean decreased = judgedAmount(after) == before - 1;
            return new TameStagedConsume(
                    decreased ? TameConsumeResult.CONSUMED_VERIFIED : TameConsumeResult.UNKNOWN,
                    containerOutcome);
        } catch (RuntimeException ex) {
            return new TameStagedConsume(
                    TameConsumeResult.UNKNOWN,
                    containerApplicable
                            ? TameStageOutcome.UNKNOWN
                            : TameStageOutcome.NOT_APPLICABLE_PROVEN);
        }
    }

    private static int giveOrDropList(Player owner, Collection<ItemStack> items) {
        int count = 0;
        for (ItemStack stack : items) {
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            count++;
            HashMap<Integer, ItemStack> left = owner.getInventory().addItem(stack.clone());
            for (ItemStack extra : left.values()) {
                owner.getWorld().dropItemNaturally(owner.getLocation(), extra);
            }
        }
        return count;
    }

    private static boolean hasAnyGear(ItemStack[] gear) {
        if (gear == null) {
            return false;
        }
        for (ItemStack stack : gear) {
            if (stack != null && !stack.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static ItemStack piece(ItemStack[] gear, PetGearSlot slot) {
        if (gear == null || slot.ordinal() >= gear.length) {
            return null;
        }
        ItemStack stack = gear[slot.ordinal()];
        return (stack == null || stack.isEmpty()) ? null : stack;
    }

    private static Player resolvePlayerDamager(Entity damager) {
        if (damager instanceof Player p) {
            return p;
        }
        if (damager instanceof Projectile proj) {
            ProjectileSource shooter = proj.getShooter();
            if (shooter instanceof Player p) {
                return p;
            }
        }
        return null;
    }

    private static String displayNameOf(Entity entity) {
        Component custom = entity.customName();
        if (custom != null) {
            String plain = PlainTextComponentSerializer.plainText().serialize(custom).trim();
            if (!plain.isEmpty()) {
                return plain;
            }
        }
        return PetSpecies.speciesDisplayName(entity.getType());
    }

    private static int remainingSeconds(Long untilMs) {
        if (untilMs == null) {
            return 0;
        }
        long diff = untilMs - System.currentTimeMillis();
        if (diff <= 0L) {
            return 0;
        }
        return (int) Math.ceil(diff / 1000.0d);
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
