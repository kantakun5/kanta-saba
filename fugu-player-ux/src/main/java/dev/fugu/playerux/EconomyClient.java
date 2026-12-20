package dev.fugu.playerux;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.contracts.state.OperationStatus;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Currency bridge for FuguPlayerUx.
 *
 * <p>All UX charges (RTP, magic mirror, death keep) burn 100% into {@code system:sink} via {@link
 * CurrencyService#postSinkChargeAsync}. Post-charge delivery failures issue a full {@link
 * CurrencyService#postSourceRewardAsync} refund.
 */
public final class EconomyClient implements PetRpgService.EconomyPort {
    static final AccountId UNUSED_SINK = new AccountId("unused:sink");

    /**
     * Three-value sink-charge outcome for journaled callers, delivered by the legacy-route
     * {@link #chargeSinkOutcomeAsync} (DeathKeep, legacy {@code activeEconomy()} resolution) and
     * the strict serialized-handoff route {@link #chargeSinkHandoffOutcomeAsync} (Pet, strict
     * same-generation + registration/class/token verification re-resolved inside {@code
     * DISPATCH_BOUNDARY}): {@code CHARGED} only on an {@code OK} posting result whose status is
     * {@code COMMITTED} (an {@code OK} with an empty or non-{@code COMMITTED} status — including a
     * malformed {@code PostingResult.error(OK)} — is {@code UNKNOWN}); {@code
     * EXPLICIT_REJECTED} only on a proven pre-post rejection (invalid args, stopped, dispatch
     * gate, no/unproven economy for the route, or an explicit pre-commit error code — zero
     * posts for the pre-post cases); {@code UNKNOWN} for every post-start failure that cannot
     * prove either way (exception, null response/future, synchronous post-call failure, {@code
     * COMMIT_UNKNOWN}, {@code INTERNAL} or any other code), where reconciliation — never blind
     * retry — must decide. Neither outcome route sends a shutdown refund. Pet billing uses
     * {@link #chargeSinkHandoffResultAsync}, which carries this same outcome plus a {@link
     * ChargeRejectionReason} so only a Core-proven shortage is shown as insufficient funds.
     */
    public enum ChargeOutcome {
        CHARGED,
        EXPLICIT_REJECTED,
        UNKNOWN
    }

    /**
     * Why a charge ended {@link ChargeOutcome#EXPLICIT_REJECTED} (Dot audit f9492460 P2):
     * {@code INSUFFICIENT_FUNDS_CONFIRMED} only when the Core's sink post itself proved a
     * shortage — on the {@code postSinkChargeAsync} path {@code CurrencyCore.postSinkChargeTx}
     * returns {@code VALIDATION_FAILED} solely for balance &lt; amount (its other guards are
     * {@code INVALID_ARGUMENT}/{@code STALE_CONTROL_EPOCH}/{@code QUEUE_FULL} /
     * {@code IDEMPOTENCY_CONFLICT}, checked or raised separately), so only that code may be
     * shown to the player as an insufficient-funds denial. {@code OTHER_EXPLICIT_REJECTION}
     * covers the remaining proven pre-commit codes ({@code QUEUE_FULL},
     * {@code STALE_CONTROL_EPOCH}, {@code IDEMPOTENCY_CONFLICT}, {@code INVALID_ARGUMENT}).
     * {@code PRE_DISPATCH_REJECTION} covers every zero-post boundary refusal (stopped,
     * unproven handoff/registration, no strict economy, dispatch-gate denial, invalid args,
     * plugin disabled at entry, invalid pre-call args). {@code NONE} accompanies
     * {@code CHARGED} only; {@code UNKNOWN} accompanies {@code UNKNOWN} outcomes and any
     * explicit rejection whose detail no adapter proved (legacy outcome fallbacks).
     */
    public enum ChargeRejectionReason {
        NONE,
        INSUFFICIENT_FUNDS_CONFIRMED,
        OTHER_EXPLICIT_REJECTION,
        PRE_DISPATCH_REJECTION,
        UNKNOWN
    }

    /**
     * Detailed sink-charge result for Pet billing ({@link #chargeSinkHandoffResultAsync}):
     * the three-value {@link ChargeOutcome} plus the {@link ChargeRejectionReason} and the
     * Core {@link FuguErrorCode} when one was actually returned (null when no code exists,
     * e.g. a pre-dispatch refusal or a post-start exception). Normalization is fail-safe:
     * a null outcome reads {@code UNKNOWN}, {@code CHARGED} always reads reason {@code NONE}
     * and {@code UNKNOWN} always reads reason {@code UNKNOWN}, so only an
     * {@code EXPLICIT_REJECTED} result carrying {@code INSUFFICIENT_FUNDS_CONFIRMED} can
     * ever be presented as a proven shortage ({@link #isConfirmedInsufficientFunds()}).
     */
    public record ChargeResult(
            ChargeOutcome outcome, ChargeRejectionReason rejectionReason, FuguErrorCode errorCode) {
        public ChargeResult {
            if (outcome == null) {
                outcome = ChargeOutcome.UNKNOWN;
            }
            if (outcome == ChargeOutcome.CHARGED) {
                rejectionReason = ChargeRejectionReason.NONE;
            } else if (outcome == ChargeOutcome.UNKNOWN) {
                rejectionReason = ChargeRejectionReason.UNKNOWN;
            } else if (rejectionReason == null || rejectionReason == ChargeRejectionReason.NONE) {
                rejectionReason = ChargeRejectionReason.UNKNOWN;
            }
        }

        public static ChargeResult charged() {
            return new ChargeResult(ChargeOutcome.CHARGED, ChargeRejectionReason.NONE, FuguErrorCode.OK);
        }

        public static ChargeResult charged(FuguErrorCode errorCode) {
            return new ChargeResult(ChargeOutcome.CHARGED, ChargeRejectionReason.NONE, errorCode);
        }

        public static ChargeResult explicitRejected(ChargeRejectionReason reason, FuguErrorCode errorCode) {
            return new ChargeResult(ChargeOutcome.EXPLICIT_REJECTED, reason, errorCode);
        }

        public static ChargeResult unknown() {
            return new ChargeResult(ChargeOutcome.UNKNOWN, ChargeRejectionReason.UNKNOWN, null);
        }

        public static ChargeResult unknown(FuguErrorCode errorCode) {
            return new ChargeResult(ChargeOutcome.UNKNOWN, ChargeRejectionReason.UNKNOWN, errorCode);
        }

        /**
         * Lossy fallback from the legacy three-value API: an explicit rejection carries no
         * proven detail, so its reason is {@code UNKNOWN} — never a confirmed shortage.
         */
        public static ChargeResult fromOutcome(ChargeOutcome outcome) {
            if (outcome == ChargeOutcome.CHARGED) {
                return charged();
            }
            if (outcome == ChargeOutcome.EXPLICIT_REJECTED) {
                return explicitRejected(ChargeRejectionReason.UNKNOWN, null);
            }
            return unknown();
        }

        /** True only for a Core-proven insufficient-funds rejection; everything else is false. */
        public boolean isConfirmedInsufficientFunds() {
            return outcome == ChargeOutcome.EXPLICIT_REJECTED
                    && rejectionReason == ChargeRejectionReason.INSUFFICIENT_FUNDS_CONFIRMED;
        }
    }

    /** Fixed log line for stopped drops: no player/id/key material is ever attached. */
    static final String STOPPED_CHARGE_DROP_LOG = "UX charge completion dropped after economy stop";

    /** Fixed log line for stopped refund drops: no player/id/key material is ever attached. */
    static final String STOPPED_REFUND_DROP_LOG = "UX refund dispatch dropped after economy stop";

    /** Fixed log line for gate-rejected charge dispatches: no player/id/key material is attached. */
    static final String DISPATCH_GATE_CHARGE_DROP_LOG = "UX charge dispatch dropped by dispatch gate";

    /** Fixed log line for gate-rejected refund dispatches: no player/id/key material is attached. */
    static final String DISPATCH_GATE_REFUND_DROP_LOG = "UX refund dispatch dropped by dispatch gate";

    /**
     * Fixed log line for dispatches refused because the serialized-handoff capability is unproven:
     * no player/id/key material is ever attached.
     */
    static final String UNPROVEN_HANDOFF_CHARGE_DROP_LOG =
            "UX charge dispatch dropped: serialized handoff not proven";

    /** Fixed log line for refunds refused because the serialized-handoff capability is unproven. */
    static final String UNPROVEN_HANDOFF_REFUND_DROP_LOG =
            "UX refund dispatch dropped: serialized handoff not proven";

    /**
     * Fixed log line for the legacy (plugin disabled, never stopped) shutdown refund: fixed
     * reason plus dispatch count only — never player UUID, minor amount or reason material.
     */
    static final String SHUTDOWN_REFUND_LOG =
            "UX sink charge completed while plugin disabled; issuing shutdown refund";

    /**
     * Package-private test seam supplying the active economy (currency + control context) without
     * a Bukkit server, so stop-gate tests can prove dispatch counts on a fake CurrencyService.
     */
    @FunctionalInterface
    interface ActiveEconomySupplier {
        Optional<ActiveEco> get();
    }

    private final JavaPlugin plugin;
    private final CurrencyId currencyId;
    private final ActiveEconomySupplier activeEconomySupplier;
    private final BooleanSupplier pluginEnabledSupplier;
    private final Consumer<Runnable> syncRunner;
    private final Logger loggerOverride;
    private final AtomicInteger shutdownRefundDispatches = new AtomicInteger();

    /**
     * Stop gate (Dot audit 4482520f): once {@link #stop()} runs (first step of
     * {@code FuguPlayerUxPlugin.onDisable}), no new charge or refund is dispatched and
     * in-flight completions are dropped instead of refunding or calling back.
     */
    private volatile boolean stopped;

    /**
     * Production serialized-handoff capability (Dot audits P1 hold record 28c98678, follow-up
     * e0986325): {@code true} because the real Core adapter's irreversible handoff is proven —
     * not merely observed to start — to complete synchronously inside {@link #DISPATCH_BOUNDARY}.
     * {@code CurrencyCore.postSinkChargeAsync/postSourceRewardAsync} delegate to {@code
     * SingleWriterSqliteEngine.submit(...)}, which offers the writer task to the bounded queue
     * under its submit lock before returning (a full queue instead fails QUEUE_FULL before any
     * offer), and cancelling the returned handle-stage future cannot retract an offered task:
     * the single writer thread still executes and COMMITs it. That is proven against the real
     * {@code FuguCore} + real engine by {@code CurrencyCoreAsyncPostingTest}
     * ({@code sinkChargeAsyncEnqueueIsIrreversibleWhileWriterBlockedAndCancelCannotRetract},
     * {@code sourceRewardAsyncEnqueueIsIrreversibleWhileWriterBlockedAndCancelCannotRetract},
     * {@code asyncPostingFailsClosedWithQueueFullWhenWriterQueueIsFull}). Package-private so
     * tests can pin that the production path asserts exactly this constant.
     *
     * <p>P2 (follow-up to e0986325): this constant alone never suffices in production. The
     * production constructor also sets {@link #requireProvenCoreAdapter}, so the actually
     * registered provider must additionally be verified at runtime to be exactly the proven
     * Core adapter (see {@link #isProvenSerializedHandoffAdapter(CurrencyService)}) <b>and</b>
     * its Bukkit registration must be proven to originate from the {@code FuguCore} plugin
     * (see {@link #isProvenCoreRegistration(String, String, String, boolean)}); class-name
     * equality alone never proves identity with the verified implementation/build. Any other
     * or wrapped adapter, or any unproven registration, is treated as unproven despite this
     * constant — discriminating synchronous acceptance by the real Core/commit from proving
     * that no new acceptance happens after stop, and matching the candidate build/source-hash
     * and proof tests through the verification record/manifest, not a bare class-name string.
     *
     * <p>B-271 capability version: the runtime gate additionally requires the loaded Core
     * instance to report exactly {@link #REQUIRED_SERIALIZED_HANDOFF_PROOF_VERSION} via {@link
     * CurrencyService#serializedHandoffProofVersion()}. A candidate source SHA is a reference
     * for the verification record only — never an activation approval; activation requires
     * the actually loaded Core's registration origin, exact class/classloader and capability
     * version token to match at dispatch time.
     *
     * <p>B-271 same-generation (Dot receipt 2e7a8185 hold): production Bukkit resolution must
     * additionally prove Currency and Control were registered in the same generation — the
     * same {@code FuguCore} plugin instance ({@code currencyRsp.getPlugin() ==
     * controlRsp.getPlugin()}), exact plugin name/main class, one shared classloader across
     * currency/plugin/control, a Core-derived control provider (see {@link
     * #PROVEN_CORE_CONTROL_PROVIDER_CLASS_PREFIX}), a non-blank loaded plugin version, and
     * unchanged provider/plugin identities when both registrations are re-fetched after
     * {@code control.status()}. Any mismatch, replacement or exception fails closed.
     *
     * <p>Contract token/source SHA and loaded-JAR identity are separate conditions:
     * neither {@link #REQUIRED_SERIALIZED_HANDOFF_PROOF_VERSION} nor a candidate source SHA
     * is an activation approval, and neither proves the loaded JAR is the verified build.
     * This client never reads the JAR file; loaded-JAR SHA evidence binding is done on the
     * verification-record/bundle side. At runtime only the loaded plugin's identity, exact
     * classes/classloader, non-blank version and capability token are checked.
     */
    static final boolean PRODUCTION_SERIALIZED_HANDOFF_PROVEN = true;

    /**
     * Exact binary class name of the proven Core adapter. {@code CurrencyCore} is final, so
     * exact-name equality admits no subclass; wrappers, proxies and any other adapter differ.
     */
    static final String PROVEN_CORE_ADAPTER_CLASS_NAME = "dev.fugu.core.currency.CurrencyCore";

    /**
     * Approved serialized-handoff capability version token. Must exactly equal the loaded
     * {@code CurrencyCore}'s {@code SERIALIZED_HANDOFF_PROOF_VERSION}; fugu-player-ux cannot
     * reference fugu-core-paper, so the literal is pinned here and in {@code
     * CurrencyCoreAsyncPostingTest}/{@code EconomyClientTest}. Any other/null/exceptional
     * version from the registered adapter is unproven.
     */
    static final String REQUIRED_SERIALIZED_HANDOFF_PROOF_VERSION =
            "fugu-core-single-writer-enqueue-v1";

    /** Exact {@code plugin.yml} name of the plugin that must have registered the proven adapter. */
    static final String PROVEN_CORE_PLUGIN_NAME = "FuguCore";

    /** Exact main-class binary name of the plugin that must have registered the proven adapter. */
    static final String PROVEN_CORE_PLUGIN_MAIN_CLASS_NAME = "dev.fugu.paper.FuguCorePlugin";

    /**
     * Class-name prefix of Core-derived {@link ControlPlaneService} providers. The actual
     * production provider is {@code dev.fugu.core.control.ControlPlane} (final, in
     * fugu-core-paper, registered by {@code FuguCorePlugin} from the same plugin instance as
     * {@code CurrencyCore}). The prefix check never stands alone: it is ANDed with the
     * same-plugin-instance, same-classloader-trio, exact plugin name/main class, non-blank
     * loaded version and unchanged re-fetch identities in {@link
     * #isSameGenerationCoreRegistration}.
     */
    static final String PROVEN_CORE_CONTROL_PROVIDER_CLASS_PREFIX = "dev.fugu.core.";

    /**
     * Serialized-handoff capability (Dot audit P1, receipt 28c98678 hold record): {@code true}
     * only when the economy adapter is proven to complete its irreversible handoff synchronously
     * inside {@link #DISPATCH_BOUNDARY}, ordered against stop and generation loss
     * ({@code PetRegistryStore.load()}). The production constructor asserts {@link
     * #PRODUCTION_SERIALIZED_HANDOFF_PROVEN}; the two-arg and six-arg test seams default to
     * {@code false} (unproven fake), and only the seven-arg seam may assert {@code true} for a
     * test fake whose posts demonstrably complete their (simulated) handoff synchronously at
     * entry inside the boundary. Volatile because tests flip it mid-flight; the authoritative
     * read happens inside {@code DISPATCH_BOUNDARY}.
     */
    private volatile boolean serializedHandoffProven;

    /**
     * Production-only runtime verification (Dot audit P2, follow-up to e0986325): when {@code
     * true}, {@link #PRODUCTION_SERIALIZED_HANDOFF_PROVEN} is not trusted on its own — the
     * actually registered {@link CurrencyService} must be the proven Core adapter (exact class
     * {@link #PROVEN_CORE_ADAPTER_CLASS_NAME} <b>and</b> exact capability version {@link
     * #REQUIRED_SERIALIZED_HANDOFF_PROOF_VERSION}) <b>and</b> its registration must be proven to
     * come from the {@code FuguCore} plugin main class on the same classloader ({@link
     * ActiveEco#provenCoreRegistration()}), both at {@link #supportsSerializedHandoff()} time
     * and at every serialized-handoff dispatch: the entry fast path is a flag-only early
     * rejection, and the authoritative adjudication re-resolves the <b>current</b> {@link
     * #activeEconomyStrict()} inside {@link #DISPATCH_BOUNDARY} and verifies that very instance
     * (registration + class + token) before starting the post — a registration swapped after
     * entry is judged by the boundary-current registration, never by a stolen earlier
     * instance. The production constructor sets this {@code true}; every test seam defaults
     * to {@code false} so existing test fakes keep working unchanged. An unproven
     * adapter/registration/version posts nothing. On the production Bukkit path {@link
     * ActiveEco#provenCoreRegistration()} additionally folds in the Currency/Control
     * same-generation proof (same plugin instance/classloader trio, Core-derived control
     * provider, non-blank loaded version, unchanged re-fetch after {@code status()}), and a
     * same-generation mismatch resolves to empty instead of an {@code ActiveEco}.
     */
    private final boolean requireProvenCoreAdapter;

    /**
     * Shared dispatch boundary (Dot audits 5cbcc32f + 6856449a): <b>one static lock for every
     * EconomyClient instance</b>. {@link #stop()}, the stopped check plus the optional dispatch
     * gate, and the start of every irreversible charge/refund post ({@code postSinkCharge} /
     * {@code postSourceReward}, including the legacy shutdown refund) are serialized on this
     * lock, and the generation/stop state changes that gates read take the same boundary:
     * {@code PetRegistryStore.load()} (load + {@code loadGeneration} increment) and
     * {@code PetRpgService.shutdown()} ({@code stopped = true}). A post therefore either starts
     * entirely before a stop/generation change completes (that change waits for the lock), or
     * never starts — never an interleaving between gate evaluation and post start.
     *
     * <p>Lock order (deadlock prevention): {@code DISPATCH_BOUNDARY} is outermost. While it is
     * held, the authoritative dispatch re-resolves the current registration (strict {@link
     * #activeEconomyStrict()} for gated serialized-handoff dispatches, legacy {@link
     * #activeEconomy()} for legacy dispatches; Bukkit services / ControlPlane state, exactly as
     * the pre-boundary resolution read them before) and gate evaluation may read store/journal
     * state through their own synchronized
     * methods (boundary -&gt; resolution/store/journal locks), and {@code load()} takes the
     * store write lock under it. Code must never acquire this boundary while holding a
     * store/journal lock, and never the reverse nested order. Callbacks are always delivered
     * outside the lock, and {@code isStopped()} stays a plain volatile read so a gate
     * evaluated under the lock can never re-enter it through the stop state.
     */
    static final Object DISPATCH_BOUNDARY = new Object();

    public EconomyClient(JavaPlugin plugin) {
        this.plugin = plugin;
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
        this.activeEconomySupplier = null;
        this.pluginEnabledSupplier = null;
        this.syncRunner = null;
        this.loggerOverride = null;
        // Production adapter: proven serialized handoff (see PRODUCTION_SERIALIZED_HANDOFF_PROVEN:
        // real-engine submit offers the writer task synchronously before returning, so the
        // irreversible handoff completes inside DISPATCH_BOUNDARY before stop/generation changes
        // can adjudicate, and queue-full fails before any offer). Paid pet billing is enabled.
        // Additionally the runtime-registered provider must verify as the exact proven Core
        // adapter (P2): a non-Core or wrapped adapter is treated as unproven and its gated pet
        // billing stays closed despite the constant above.
        this.serializedHandoffProven = PRODUCTION_SERIALIZED_HANDOFF_PROVEN;
        this.requireProvenCoreAdapter = true;
    }

    /**
     * Package-private test seam: a null plugin is tolerated because stopped paths never touch it.
     * Capability defaults to unproven ({@code false}); only the production constructor asserts
     * {@link #PRODUCTION_SERIALIZED_HANDOFF_PROVEN}.
     */
    EconomyClient(JavaPlugin plugin, CurrencyId currencyId) {
        this.plugin = plugin;
        this.currencyId = currencyId == null ? new CurrencyId("fugu_coin") : currencyId;
        this.activeEconomySupplier = null;
        this.pluginEnabledSupplier = null;
        this.syncRunner = null;
        this.loggerOverride = null;
        this.serializedHandoffProven = false;
        this.requireProvenCoreAdapter = false;
    }

    /**
     * Package-private functional test seam: supplies the active economy, plugin-enabled state,
     * main-thread delivery and logger without a Bukkit server or a real plugin, so tests can
     * flip {@code stopped}/{@code pluginEnabled} between dispatch and completion and count the
     * real {@code postSinkChargeAsync}/{@code postSourceRewardAsync} calls on a fake currency.
     * Any null seam component falls back to the production Bukkit/plugin behaviour. The
     * serialized-handoff capability defaults to unproven ({@code false}) on this seam.
     */
    EconomyClient(
            JavaPlugin plugin,
            CurrencyId currencyId,
            ActiveEconomySupplier activeEconomySupplier,
            BooleanSupplier pluginEnabledSupplier,
            Consumer<Runnable> syncRunner,
            Logger loggerOverride) {
        this(plugin, currencyId, activeEconomySupplier, pluginEnabledSupplier, syncRunner, loggerOverride, false);
    }

    /**
     * Functional test seam with explicit serialized-handoff capability. Tests pass {@code true}
     * only when their fake adapter demonstrably completes its (simulated) irreversible handoff
     * synchronously at entry inside {@code DISPATCH_BOUNDARY} — the proven-adapter test doubles
     * for the boundary/stop/generation proofs. Production asserts the capability via {@link
     * #PRODUCTION_SERIALIZED_HANDOFF_PROVEN} in the {@code EconomyClient(JavaPlugin)} constructor
     * instead of this seam. The proven-Core-adapter runtime requirement defaults to {@code
     * false} here so existing test fakes keep working; only the eight-arg seam and production
     * set it {@code true}.
     */
    EconomyClient(
            JavaPlugin plugin,
            CurrencyId currencyId,
            ActiveEconomySupplier activeEconomySupplier,
            BooleanSupplier pluginEnabledSupplier,
            Consumer<Runnable> syncRunner,
            Logger loggerOverride,
            boolean serializedHandoffProven) {
        this(
                plugin,
                currencyId,
                activeEconomySupplier,
                pluginEnabledSupplier,
                syncRunner,
                loggerOverride,
                serializedHandoffProven,
                false);
    }

    /**
     * Functional test seam additionally requiring the runtime-registered currency to verify as
     * the exact proven Core adapter (P2). Tests use it with a non-Core fake to prove the gated
     * entries fail closed; the real {@code CurrencyCore} is not on the player-ux test classpath,
     * so the proven side is covered by {@code CurrencyCoreAsyncPostingTest} (Core module) plus
     * the exact-class-name pin in {@link #isProvenAdapterClassName(String)} and the
     * approved-token pin in {@link #isApprovedSerializedHandoffProofVersion(String)}.
     */
    EconomyClient(
            JavaPlugin plugin,
            CurrencyId currencyId,
            ActiveEconomySupplier activeEconomySupplier,
            BooleanSupplier pluginEnabledSupplier,
            Consumer<Runnable> syncRunner,
            Logger loggerOverride,
            boolean serializedHandoffProven,
            boolean requireProvenCoreAdapter) {
        this.plugin = plugin;
        this.currencyId = currencyId == null ? new CurrencyId("fugu_coin") : currencyId;
        this.activeEconomySupplier = activeEconomySupplier;
        this.pluginEnabledSupplier = pluginEnabledSupplier;
        this.syncRunner = syncRunner;
        this.loggerOverride = loggerOverride;
        this.serializedHandoffProven = serializedHandoffProven;
        this.requireProvenCoreAdapter = requireProvenCoreAdapter;
    }

    /**
     * Exact-name proven-adapter check. fugu-player-ux does not depend on fugu-core-paper, so the
     * Core type cannot be referenced here; {@code CurrencyCore} is final, hence exact binary
     * class-name equality admits no subclass, wrapper or proxy ({@code null}, any other class
     * name and any wrapper name are {@code false}). Proven basis: {@code
     * CurrencyCoreAsyncPostingTest} ({@code
     * sinkChargeAsyncEnqueueIsIrreversibleWhileWriterBlockedAndCancelCannotRetract}, {@code
     * sourceRewardAsyncEnqueueIsIrreversibleWhileWriterBlockedAndCancelCannotRetract}, {@code
     * asyncPostingFailsClosedWithQueueFullWhenWriterQueueIsFull}) against real {@code FuguCore}
     * + {@code SingleWriterSqliteEngine}, whose {@code submit} offers the writer task to the
     * bounded queue synchronously under its submit lock before returning (a full queue fails
     * QUEUE_FULL before any offer, and cancelling the handle cannot retract an offered task).
     */
    static boolean isProvenAdapterClassName(String className) {
        return PROVEN_CORE_ADAPTER_CLASS_NAME.equals(className);
    }

    /**
     * Approved capability-version check: only the exact {@link
     * #REQUIRED_SERIALIZED_HANDOFF_PROOF_VERSION} token passes; {@code null}, any other
     * version, or an empty string is unproven.
     */
    static boolean isApprovedSerializedHandoffProofVersion(String version) {
        return REQUIRED_SERIALIZED_HANDOFF_PROOF_VERSION.equals(version);
    }

    /**
     * Proven-adapter check on a concrete currency instance: exact proven Core class <b>and</b>
     * exact approved capability version token ({@link
     * CurrencyService#serializedHandoffProofVersion()}). {@code null}, a version-token
     * exception, {@code null}/other version, or any other class is never proven.
     */
    static boolean isProvenSerializedHandoffAdapter(CurrencyService currency) {
        if (currency == null) {
            return false;
        }
        try {
            return isProvenAdapterClassName(currency.getClass().getName())
                    && isApprovedSerializedHandoffProofVersion(
                            currency.serializedHandoffProofVersion());
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * Pure proven-registration check (Dot follow-up to 28c98678/e0986325, receipt
     * c21813855399): the registered provider's class must be exactly {@code CurrencyCore}, the
     * registering plugin must be exactly {@code FuguCore} with main class exactly {@code
     * dev.fugu.paper.FuguCorePlugin}, and the currency class and the registering plugin class
     * must share one classloader (same plugin jar). {@code null}, empty, any differing name or
     * a classloader mismatch is {@code false}; this check alone never proves identity with the
     * verified candidate build — a candidate source SHA is a verification-record reference
     * only, never an activation approval. Runtime activation additionally requires the loaded
     * instance's exact class and approved capability version token (see {@link
     * #isProvenSerializedHandoffAdapter(CurrencyService)}), and on the production Bukkit path
     * this result is folded together with the Currency/Control same-generation proof (see
     * {@link #isSameGenerationCoreRegistration}) into {@link
     * ActiveEco#provenCoreRegistration()}. Contract token/source SHA and loaded-JAR identity
     * remain separate conditions: loaded-JAR SHA evidence binding is performed on the
     * verification-record/bundle side, never by this check.
     */
    static boolean isProvenCoreRegistration(
            String currencyClassName,
            String pluginName,
            String pluginMainClassName,
            boolean sameClassLoader) {
        try {
            return sameClassLoader
                    && PROVEN_CORE_ADAPTER_CLASS_NAME.equals(currencyClassName)
                    && PROVEN_CORE_PLUGIN_NAME.equals(pluginName)
                    && PROVEN_CORE_PLUGIN_MAIN_CLASS_NAME.equals(pluginMainClassName);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * Core-derived control-provider check: the provider class name must start with {@link
     * #PROVEN_CORE_CONTROL_PROVIDER_CLASS_PREFIX} (the actual production provider is {@code
     * dev.fugu.core.control.ControlPlane}). This prefix check is only one conjunct of {@link
     * #isSameGenerationCoreRegistration} — it never stands alone. {@code null}/empty, the bare
     * prefix, or any non-Core name is {@code false}.
     */
    static boolean isProvenCoreControlProviderClassName(String className) {
        try {
            return className != null
                    && className.length() > PROVEN_CORE_CONTROL_PROVIDER_CLASS_PREFIX.length()
                    && className.startsWith(PROVEN_CORE_CONTROL_PROVIDER_CLASS_PREFIX);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * Loaded-plugin version check: only a non-blank version of the loaded registering plugin
     * passes. This is deliberately not a JAR-identity proof (see the token/source SHA vs
     * loaded-JAR SHA note on {@link #PRODUCTION_SERIALIZED_HANDOFF_PROVEN});
     * {@code null}/empty/blank is {@code false}.
     */
    static boolean isNonBlankPluginVersion(String pluginVersion) {
        try {
            return pluginVersion != null && !pluginVersion.isBlank();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * Re-fetch identity check for one registration generation: the second (post-{@code
     * status()}) provider instances and registering plugins must be <b>identical</b> ({@code
     * ==}) to the first capture for both services. Plain {@code Object} parameters keep this
     * Bukkit-free and unit-testable with dummy instances; production passes the actual {@code
     * RegisteredServiceProvider} provider/plugin objects. Any {@code null} first capture or
     * any identity difference (replacement during {@code status()}, missing re-registration)
     * is {@code false}.
     */
    static boolean isSameRegistrationGeneration(
            Object firstCurrencyProvider,
            Object firstControlProvider,
            Object firstCurrencyPlugin,
            Object firstControlPlugin,
            Object secondCurrencyProvider,
            Object secondControlProvider,
            Object secondCurrencyPlugin,
            Object secondControlPlugin) {
        try {
            return firstCurrencyProvider != null
                    && firstControlProvider != null
                    && firstCurrencyPlugin != null
                    && firstControlPlugin != null
                    && firstCurrencyProvider == secondCurrencyProvider
                    && firstControlProvider == secondControlProvider
                    && firstCurrencyPlugin == secondCurrencyPlugin
                    && firstControlPlugin == secondControlPlugin;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * Pure Currency/Control same-generation check (Dot receipt 2e7a8185): the currency and
     * control registrations must originate from the <b>same plugin instance</b> ({@code
     * currencyPlugin == controlPlugin}, non-null), that plugin must be exactly {@code
     * FuguCore} with main class exactly {@code dev.fugu.paper.FuguCorePlugin}, currency /
     * plugin / control must share one non-null classloader, the control provider class must
     * be Core-derived ({@link #isProvenCoreControlProviderClassName}), the loaded plugin
     * version must be non-blank ({@link #isNonBlankPluginVersion}), and {@code
     * registrationsUnchangedOnReFetch} (computed by production via {@link
     * #isSameRegistrationGeneration} after {@code control.status()}) must hold. Plugin
     * identity is taken as {@code Object} so tests can pass dummy instances without Bukkit;
     * production passes the actual {@code Plugin} objects. Any {@code null}/differing input
     * or runtime failure is {@code false}.
     */
    static boolean isSameGenerationCoreRegistration(
            Object currencyPlugin,
            Object controlPlugin,
            String pluginName,
            String pluginMainClassName,
            ClassLoader currencyClassLoader,
            ClassLoader pluginClassLoader,
            ClassLoader controlClassLoader,
            String controlProviderClassName,
            String pluginVersion,
            boolean registrationsUnchangedOnReFetch) {
        try {
            return registrationsUnchangedOnReFetch
                    && currencyPlugin != null
                    && currencyPlugin == controlPlugin
                    && PROVEN_CORE_PLUGIN_NAME.equals(pluginName)
                    && PROVEN_CORE_PLUGIN_MAIN_CLASS_NAME.equals(pluginMainClassName)
                    && pluginClassLoader != null
                    && currencyClassLoader == pluginClassLoader
                    && controlClassLoader == pluginClassLoader
                    && isProvenCoreControlProviderClassName(controlProviderClassName)
                    && isNonBlankPluginVersion(pluginVersion);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * Predicate for one already-resolved active economy: the proven flag, plus — only when
     * this client requires it ({@link #requireProvenCoreAdapter}) — both the proven Core
     * registration provenance ({@link ActiveEco#provenCoreRegistration()}; on the production
     * Bukkit path this already folds in exact CurrencyCore registration <b>and</b> the
     * Currency/Control same-generation proof, and a same-generation mismatch resolves to
     * empty before an {@code ActiveEco} exists at all) and the exact proven-Core class +
     * approved capability-version check on that very resolved instance. At dispatch this
     * predicate is applied to the instance re-resolved inside {@link #DISPATCH_BOUNDARY}.
     * Fail-closed: {@code null} or any runtime failure while checking counts as unproven.
     */
    private boolean isSerializedHandoffProvenFor(ActiveEco active) {
        if (!serializedHandoffProven) {
            return false;
        }
        if (!requireProvenCoreAdapter) {
            return true;
        }
        if (active == null) {
            return false;
        }
        try {
            return active.provenCoreRegistration()
                    && isProvenSerializedHandoffAdapter(active.currency());
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * Fail-closed legacy {@link #activeEconomy()} resolution for the authoritative in-boundary
     * re-resolution of legacy dispatches: a throwing/null supplier or provider lookup resolves
     * to empty (unavailable) instead of escaping the dispatch boundary.
     */
    private Optional<ActiveEco> resolveActiveEconomySafely() {
        try {
            Optional<ActiveEco> resolved = activeEconomy();
            return resolved == null ? Optional.empty() : resolved;
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    /**
     * Fail-closed strict {@link #activeEconomyStrict()} resolution for the authoritative
     * in-boundary re-resolution of gated serialized-handoff dispatches: a throwing/null
     * supplier or provider lookup (or any same-generation mismatch on the production Bukkit
     * path) resolves to empty (unproven) instead of escaping the dispatch boundary.
     */
    private Optional<ActiveEco> resolveActiveEconomyStrictSafely() {
        try {
            Optional<ActiveEco> resolved = activeEconomyStrict();
            return resolved == null ? Optional.empty() : resolved;
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    @Override
    public boolean supportsSerializedHandoff() {
        if (!serializedHandoffProven) {
            return false;
        }
        if (!requireProvenCoreAdapter) {
            return true;
        }
        // Production (P2 + registration provenance + B-271 capability version + same-generation):
        // the proven flag alone is not enough — the provider registered right now must have a
        // proven Core registration (FuguCore plugin, exact main class, same classloader, and the
        // Currency/Control same-generation proof folded into provenCoreRegistration; a
        // same-generation mismatch resolves to empty in activeEconomyStrict()) AND verify
        // as the exact proven Core adapter class AND report the exact approved
        // serialized-handoff proof version. No registration, non-ACTIVE economy, a non-Core
        // adapter, a wrapper, an unproven registration or a null/other/exceptional version
        // all fail closed, as does any runtime failure.
        try {
            return activeEconomyStrict().map(this::isSerializedHandoffProvenFor).orElse(false);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * Test-only capability flip (mid-flight loss-of-capability proofs). Production constructors
     * never invoke this; no production caller exists.
     */
    void setSerializedHandoffProvenForTest(boolean proven) {
        this.serializedHandoffProven = proven;
    }

    private boolean pluginEnabled() {
        if (pluginEnabledSupplier != null) {
            return pluginEnabledSupplier.getAsBoolean();
        }
        return plugin != null && plugin.isEnabled();
    }

    private Logger logger() {
        if (loggerOverride != null) {
            return loggerOverride;
        }
        if (plugin != null) {
            return plugin.getLogger();
        }
        return Logger.getLogger(EconomyClient.class.getName());
    }

    private void runSync(Runnable task) {
        if (syncRunner != null) {
            syncRunner.accept(task);
            return;
        }
        if (plugin != null) {
            PluginTasks.runSync(plugin, task);
        }
        // No plugin and no seam: there is no main thread to schedule on (null-plugin paths
        // previously dropped the callback as well).
    }

    /** Stop gate for new charge dispatch: true only while this client has not been stopped. */
    static boolean shouldDispatchCharge(boolean stopped) {
        return !stopped;
    }

    /** Stop gate for new refund dispatch: true only while this client has not been stopped. */
    static boolean shouldDispatchRefund(boolean stopped) {
        return !stopped;
    }

    /**
     * Idempotently closes charge/refund dispatch. Safe to call before any other shutdown step.
     * Acquires the dispatch lock, so it cannot complete while a gated charge/refund post is
     * starting: either that post already began (and stop finishes right after it), or this stop
     * wins and no new post ever starts.
     */
    public void stop() {
        synchronized (DISPATCH_BOUNDARY) {
            stopped = true;
        }
    }

    /** Fail-closed gate evaluation; a null gate allows dispatch, a throwing gate never does. */
    private static boolean dispatchGateAllows(BooleanSupplier dispatchGate) {
        if (dispatchGate == null) {
            return true;
        }
        try {
            return dispatchGate.getAsBoolean();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * Delivers a proven pre-post charge rejection on the main thread (existing runSync
     * pattern): a Pet result consumer receives a pre-dispatch explicit rejection (zero
     * posts, no Core error code — never a confirmed insufficient-funds result), gated
     * outcome dispatches report {@link ChargeOutcome#EXPLICIT_REJECTED}, boolean
     * dispatches report {@code false}. Only while the plugin is enabled and a callback
     * is present; callers invoke this outside {@link #DISPATCH_BOUNDARY}.
     */
    private void deliverChargeRejection(
            Consumer<Boolean> onMainThread,
            Consumer<ChargeOutcome> onOutcome,
            Consumer<ChargeResult> onResult,
            boolean outcomeMode) {
        if (!pluginEnabled()) {
            return;
        }
        if (onResult != null) {
            runSync(
                    () ->
                            onResult.accept(
                                    ChargeResult.explicitRejected(
                                            ChargeRejectionReason.PRE_DISPATCH_REJECTION, null)));
        } else if (outcomeMode) {
            if (onOutcome != null) {
                runSync(() -> onOutcome.accept(ChargeOutcome.EXPLICIT_REJECTED));
            }
        } else if (onMainThread != null) {
            runSync(() -> onMainThread.accept(false));
        }
    }

    @Override
    public boolean isStopped() {
        return stopped;
    }

    private void logStoppedChargeDrop() {
        if (loggerOverride != null || plugin != null) {
            logger().warning(STOPPED_CHARGE_DROP_LOG);
        }
    }

    private void logGateChargeDrop() {
        if (loggerOverride != null || plugin != null) {
            logger().warning(DISPATCH_GATE_CHARGE_DROP_LOG);
        }
    }

    private void logStoppedRefundDrop() {
        if (loggerOverride != null || plugin != null) {
            logger().warning(STOPPED_REFUND_DROP_LOG);
        }
    }

    private void logGateRefundDrop() {
        if (loggerOverride != null || plugin != null) {
            logger().warning(DISPATCH_GATE_REFUND_DROP_LOG);
        }
    }

    private void logUnprovenChargeDrop() {
        if (loggerOverride != null || plugin != null) {
            logger().warning(UNPROVEN_HANDOFF_CHARGE_DROP_LOG);
        }
    }

    private void logUnprovenRefundDrop() {
        if (loggerOverride != null || plugin != null) {
            logger().warning(UNPROVEN_HANDOFF_REFUND_DROP_LOG);
        }
    }

    @Override
    public Optional<Long> balanceMinor(UUID playerId) {
        Optional<ActiveEco> eco = activeEconomy();
        if (eco.isEmpty() || playerId == null) {
            return Optional.empty();
        }
        try {
            CurrencyService.BalanceResult result =
                    eco.get()
                            .currency()
                            .getBalance(
                                    new CurrencyService.BalanceRequest(
                                            new PlayerId(playerId.toString()),
                                            currencyId,
                                            eco.get().ctx()));
            if (result == null
                    || result.errorCode() != FuguErrorCode.OK
                    || result.balance().isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(result.balance().get().amountMinor());
        } catch (RuntimeException ex) {
            logger().log(Level.WARNING, "UX balance lookup failed player=" + playerId, ex);
            return Optional.empty();
        }
    }

    /**
     * Charges {@code minor} from {@code payer} to {@code system:sink} (100% burn) and invokes
     * {@code onMainThread} on the server primary thread. Legacy entry point: an already-stopped
     * client drops the charge with no posting and no callback (retained semantics for the
     * RTP/mirror/death-keep callers).
     */
    @Override
    public void chargeSinkAsync(UUID payer, long minor, String reason, String idemSuffix, Consumer<Boolean> onMainThread) {
        chargeSinkGated(payer, minor, reason, idemSuffix, onMainThread, null, null, null, false, false, false);
    }

    /**
     * Gated charge entry point for pet billing (Dot audits 5cbcc32f + 6856449a): inside
     * {@code DISPATCH_BOUNDARY}, the stopped check and {@code dispatchGate} (null allows) are
     * adjudicated in the same boundary that starts the irreversible sink post, and generation
     * loss ({@code PetRegistryStore.load()}) plus {@code PetRpgService} stop take that same
     * boundary, so none of them can interleave between the gate check and the post. A rejected dispatch
     * posts nothing and reports {@code false} (undelivered) on the main thread, outside the lock,
     * so the caller can hold its op UNKNOWN instead of mistaking the rejection for a proven
     * no-charge denial. Gated completions never send an automatic shutdown refund (the legacy
     * five-arg entry keeps that behaviour); caller journals own any compensation refund key.
     */
    @Override
    public void chargeSinkAsync(
            UUID payer,
            long minor,
            String reason,
            String idemSuffix,
            Consumer<Boolean> onMainThread,
            BooleanSupplier dispatchGate) {
        chargeSinkGated(
                payer, minor, reason, idemSuffix, onMainThread, null, null, dispatchGate, true, true, false);
    }

    /**
     * Legacy three-value charge entry point for non-Pet journaled callers (DeathKeep): resolves
     * the economy through the legacy {@link #activeEconomy()} conditions (registered currency +
     * control, status OK + ACTIVE + adopted context) and does <b>not</b> require serialized
     * handoff proof (strict same-generation / registration-origin / exact-class / token checks
     * are reserved for {@link #chargeSinkHandoffOutcomeAsync}). The {@code dispatchGate} (null
     * allows) is evaluated inside {@link #DISPATCH_BOUNDARY}, in the same boundary that
     * adjudicates stop and starts the irreversible post, so a stop or gate denial landing after
     * the caller's prechecks still yields zero posts. Truth table: proven pre-post rejections
     * (stopped, gate denial, no active economy, invalid args, plugin disabled at entry) post
     * nothing and deliver {@link ChargeOutcome#EXPLICIT_REJECTED} on the main thread while the
     * plugin is enabled; once the post has started, results come from
     * {@link #postSinkChargeOutcome} ({@code OK} with status {@code COMMITTED} is {@link
     * ChargeOutcome#CHARGED}, explicit pre-commit codes are {@link
     * ChargeOutcome#EXPLICIT_REJECTED}, and everything else — exception, null, an {@code OK}
     * without a {@code COMMITTED} status (empty/null/held/released/other), {@code
     * COMMIT_UNKNOWN}, {@code INTERNAL}, unknown codes, synchronous post-call failure — is {@link
     * ChargeOutcome#UNKNOWN}). A completion landing after stop, or
     * while the plugin is disabled, is dropped with no callback and <b>no shutdown refund</b>
     * (unlike the legacy boolean five-arg entry): the caller journal owns any compensation
     * refund key.
     */
    public void chargeSinkOutcomeAsync(
            UUID payer,
            long minor,
            String reason,
            String idemSuffix,
            Consumer<ChargeOutcome> onMainThread,
            BooleanSupplier dispatchGate) {
        chargeSinkGated(
                payer, minor, reason, idemSuffix, null, onMainThread, null, dispatchGate, true, false, true);
    }

    /**
     * Strict serialized-handoff three-value charge entry point for Pet billing: inside {@link
     * #DISPATCH_BOUNDARY} the <b>current</b> registration is re-resolved through {@link
     * #activeEconomyStrict()} (strict same-generation proof on the production Bukkit path) and
     * verified ({@link #isSerializedHandoffProvenFor}: serialized-handoff proven flag, plus —
     * when this client requires the proven Core adapter — proven registration origin, exact
     * {@code CurrencyCore} class and approved capability-version token) before the post starts
     * with that very instance; a registration swapped after entry is judged by the
     * boundary-current instance, never by a stolen earlier provider. The {@code dispatchGate}
     * (null allows; Pet passes its op/stop/generation gate) is evaluated inside the same
     * boundary. Truth table: unproven handoff, swapped/unproven current registration, stopped,
     * gate denial, no strict economy, invalid args and plugin disabled at entry all post
     * nothing and deliver {@link ChargeOutcome#EXPLICIT_REJECTED} on the main thread while the
     * plugin is enabled; after a post has started the classification is exactly as in {@link
     * #chargeSinkOutcomeAsync} ({@code OK}+{@code COMMITTED}/{@code CHARGED}, explicit pre-commit
     * codes/{@code EXPLICIT_REJECTED}, everything else — including an {@code OK} without {@code
     * COMMITTED} —/{@code UNKNOWN}). Completions landing after stop or
     * while disabled are dropped and this path never sends a shutdown refund.
     */
    public void chargeSinkHandoffOutcomeAsync(
            UUID payer,
            long minor,
            String reason,
            String idemSuffix,
            Consumer<ChargeOutcome> onMainThread,
            BooleanSupplier dispatchGate) {
        chargeSinkGated(
                payer, minor, reason, idemSuffix, null, onMainThread, null, dispatchGate, true, true, true);
    }

    /**
     * Strict serialized-handoff charge entry point returning the detailed {@link ChargeResult}
     * for Pet billing (Dot audit f9492460 P2). Dispatch adjudication is identical to {@link
     * #chargeSinkHandoffOutcomeAsync} (boundary-current strict re-resolution and verification,
     * stop/gate inside {@link #DISPATCH_BOUNDARY}, zero posts and no callback on a stopped or
     * plugin-disabled completion, never a shutdown refund); only the delivered payload gains
     * the rejection reason: a Core {@code VALIDATION_FAILED} from the sink post (the Core's
     * insufficient-balance code on this path) reports {@link
     * ChargeRejectionReason#INSUFFICIENT_FUNDS_CONFIRMED}, the other explicit pre-commit codes
     * report {@code OTHER_EXPLICIT_REJECTION}, and every zero-post boundary refusal reports
     * {@code PRE_DISPATCH_REJECTION}. {@code CHARGED} still requires {@code OK} +
     * {@code COMMITTED}; any other {@code OK} stays {@code UNKNOWN}. The legacy three-value
     * entries above are unchanged and remain source-compatible.
     */
    public void chargeSinkHandoffResultAsync(
            UUID payer,
            long minor,
            String reason,
            String idemSuffix,
            Consumer<ChargeResult> onResult,
            BooleanSupplier dispatchGate) {
        chargeSinkGated(
                payer, minor, reason, idemSuffix, null, null, onResult, dispatchGate, true, true, true);
    }

    private void chargeSinkGated(
            UUID payer,
            long minor,
            String reason,
            String idemSuffix,
            Consumer<Boolean> onMainThread,
            Consumer<ChargeOutcome> onOutcome,
            Consumer<ChargeResult> onResult,
            BooleanSupplier dispatchGate,
            boolean reportRejectionAsCallbackFalse,
            boolean requireSerializedHandoff,
            boolean outcomeMode) {
        // Stop gate at entry (fast path only; the authoritative adjudication is under the lock):
        // the legacy entry drops with no callback, the gated entry reports undelivered=false.
        if (!shouldDispatchCharge(stopped)) {
            logStoppedChargeDrop();
            if (reportRejectionAsCallbackFalse) {
                deliverChargeRejection(onMainThread, onOutcome, onResult, outcomeMode);
            }
            return;
        }
        // Serialized-handoff capability entry fast path (early rejection only; the
        // authoritative adjudication is the in-boundary re-resolution below): a lost proven
        // flag posts nothing and reports undelivered=false, never a proven charge or denial.
        // This fast path resolves no provider — full registration + exact-class + token +
        // Currency/Control same-generation verification happens exactly once, inside
        // DISPATCH_BOUNDARY, on the registration current at the actual handoff, so a
        // registration swapped after entry is judged by
        // the boundary-current instance and a stolen earlier provider is never posted to.
        // The legacy five-arg sink entry (requireSerializedHandoff=false) does not claim
        // serialized pet handoff ordering and keeps its stopped-only semantics.
        if (requireSerializedHandoff && !serializedHandoffProven) {
            logUnprovenChargeDrop();
            if (reportRejectionAsCallbackFalse) {
                deliverChargeRejection(onMainThread, onOutcome, onResult, outcomeMode);
            }
            return;
        }
        if (payer == null || minor <= 0L || !pluginEnabled()) {
            // Invalid args are a proven pre-post rejection: zero posts, EXPLICIT_REJECTED for
            // the outcome entry (false for boolean entries) while the plugin is enabled.
            deliverChargeRejection(onMainThread, onOutcome, onResult, outcomeMode);
            return;
        }
        String idem = buildIdemKey(reason, payer, idemSuffix);
        CompletableFuture<ChargeResult> chargeResultFuture = null;
        // The ActiveEco resolved inside the boundary below (the very instance whose
        // currency/ctx starts the post); held for the legacy shutdown-refund pairing.
        ActiveEco[] boundActiveHolder = new ActiveEco[1];
        boolean dispatchRejected = false;
        boolean rejectedWithoutEconomy = false;
        synchronized (DISPATCH_BOUNDARY) {
            if (stopped) {
                dispatchRejected = true;
                logStoppedChargeDrop();
            } else {
                // Authoritative adjudication: re-resolve the CURRENT registration inside the
                // boundary and verify that very instance (proven flag; when required also
                // provenCoreRegistration + exact Core class + approved proof-version token).
                // On the production Bukkit path the strict (gated) re-resolution itself
                // re-verifies the Currency/Control same generation (same plugin
                // instance/classloader trio, Core control provider, unchanged identities on
                // post-status() re-fetch) and resolves to empty on any mismatch; the legacy
                // re-resolution uses only the HEAD registration/status conditions.
                // 境界内で現登録を再解決し検証済みのインスタンスへ直接引き渡す（厳格経路では
                // 同一Plugin/classloader/同一世代まで検証する）:
                // 境界外/以前に取得したproviderは使い回さず、取得後に外部でServiceManagerが
                // 更新されても未証明インスタンスへは送らない。投稿はこの境界内で再解決し
                // 検証を通過したActiveEcoのproviderインスタンスへ直接行う。
                // The post below starts with this same boundary-resolved currency/ctx.
                Optional<ActiveEco> current =
                        requireSerializedHandoff
                                ? resolveActiveEconomyStrictSafely()
                                : resolveActiveEconomySafely();
                if (current.isEmpty()) {
                    dispatchRejected = true;
                    if (requireSerializedHandoff) {
                        logUnprovenChargeDrop();
                    } else {
                        // Legacy no-economy semantics: callback false below, no fixed log line.
                        rejectedWithoutEconomy = true;
                    }
                } else if (requireSerializedHandoff
                        && !isSerializedHandoffProvenFor(current.get())) {
                    dispatchRejected = true;
                    logUnprovenChargeDrop();
                } else if (!dispatchGateAllows(dispatchGate)) {
                    dispatchRejected = true;
                    logGateChargeDrop();
                } else {
                    boundActiveHolder[0] = current.get();
                    // The irreversible post starts here, inside the same boundary as stop()/gate.
                    chargeResultFuture =
                            postSinkChargeResult(
                                    boundActiveHolder[0].currency(),
                                    boundActiveHolder[0].ctx(),
                                    currencyId,
                                    payer,
                                    minor,
                                    reason,
                                    idem,
                                    logger());
                }
            }
        }
        if (dispatchRejected) {
            // Callback outside the lock: never call user code while holding DISPATCH_BOUNDARY.
            // Legacy no-economy charges historically called back false even though in-boundary
            // stop/gate/unproven rejections stay silent on the legacy entries. The outcome
            // entry always reports proven pre-post rejections as EXPLICIT_REJECTED (zero posts).
            if (outcomeMode) {
                deliverChargeRejection(onMainThread, onOutcome, onResult, true);
            } else if ((reportRejectionAsCallbackFalse || rejectedWithoutEconomy)
                    && onMainThread != null
                    && pluginEnabled()) {
                runSync(() -> onMainThread.accept(false));
            }
            return;
        }
        chargeResultFuture.whenComplete(
                (result, err) -> {
                    ChargeResult chargeResult =
                            err == null && result != null ? result : ChargeResult.unknown();
                    ChargeOutcome resultOutcome = chargeResult.outcome();
                    if (outcomeMode) {
                        // Gated outcome path: stopped completions are dropped (caller op stays
                        // PROCESSING -> UNKNOWN on restart) and plugin-disabled completions send
                        // no shutdown refund at all — the caller journal owns any compensation
                        // refund key, so an automatic refund here would be unjournaled.
                        handleChargeOutcomeCompletion(
                                stopped,
                                pluginEnabled(),
                                resultOutcome,
                                () -> {
                                    if (onResult != null) {
                                        runSync(() -> onResult.accept(chargeResult));
                                    } else if (onOutcome != null) {
                                        runSync(() -> onOutcome.accept(resultOutcome));
                                    }
                                },
                                this::logStoppedChargeDrop);
                        return;
                    }
                    boolean charged = resultOutcome == ChargeOutcome.CHARGED;
                    handleChargeCompletion(
                            stopped,
                            pluginEnabled(),
                            charged,
                            () -> {
                                if (onMainThread != null) {
                                    runSync(() -> onMainThread.accept(charged));
                                }
                            },
                            requireSerializedHandoff
                                    ? null
                                    : () -> {
                                        // Legacy disabled-but-never-stopped path, serialized with
                                        // stop(): re-confirm stopped under DISPATCH_BOUNDARY before
                                        // the refund post starts, so a stop landing after the
                                        // completion snapshot above still sends no shutdown refund.
                                        // The refund pairs with the boundary-bound instance that
                                        // started the charge. Fixed reason + count only. Gated
                                        // (requireSerializedHandoff) dispatches pass null above and
                                        // never send this automatic refund.
                                        synchronized (DISPATCH_BOUNDARY) {
                                            if (shouldDispatchCharge(stopped)) {
                                                int count =
                                                        shutdownRefundDispatches.incrementAndGet();
                                                logger().warning(
                                                        SHUTDOWN_REFUND_LOG + " count=" + count);
                                                postSourceReward(
                                                        boundActiveHolder[0].currency(),
                                                        boundActiveHolder[0].ctx(),
                                                        currencyId,
                                                        payer,
                                                        minor,
                                                        reason + "_shutdown_refund",
                                                        "shutdown-refund-" + idem,
                                                        logger());
                                            } else {
                                                logStoppedChargeDrop();
                                            }
                                        }
                                    },
                            this::logStoppedChargeDrop);
                });
    }

    enum CostPolicy {
        NEGATIVE_INVALID,
        FREE,
        PAID
    }

    static CostPolicy classifyCost(long costMinor) {
        if (costMinor < 0L) {
            return CostPolicy.NEGATIVE_INVALID;
        }
        if (costMinor == 0L) {
            return CostPolicy.FREE;
        }
        return CostPolicy.PAID;
    }

    /**
     * Pre-stop legacy semantics, retained for compatibility: enabled plugins deliver on the main
     * thread; a successful charge that completes while disabled auto-refunds. Production
     * {@link #chargeSinkAsync} now uses the stopped-aware overload below, because
     * {@code onDisable} calls {@link #stop()} first — after stop, an in-flight completion must
     * neither refund nor call back (Dot audit 4482520f).
     */
    static void handleChargeCompletion(
            boolean pluginEnabled,
            boolean chargeSuccess,
            Runnable syncDelivery,
            Runnable shutdownRefund) {
        if (pluginEnabled) {
            syncDelivery.run();
            return;
        }
        if (chargeSuccess && shutdownRefund != null) {
            shutdownRefund.run();
        }
    }

    /** Stopped-aware completion gate used by the in-flight {@code whenComplete} in {@link #chargeSinkAsync}. */
    static void handleChargeCompletion(
            boolean stopped,
            boolean pluginEnabled,
            boolean chargeSuccess,
            Runnable syncDelivery,
            Runnable shutdownRefund,
            Runnable stoppedDrop) {
        if (!shouldDispatchCharge(stopped)) {
            if (stoppedDrop != null) {
                stoppedDrop.run();
            }
            return;
        }
        handleChargeCompletion(pluginEnabled, chargeSuccess, syncDelivery, shutdownRefund);
    }

    /**
     * Stopped-aware completion gate for the gated three-value outcome path: stopped drops the
     * delivery (fixed log only), enabled delivers the outcome, and disabled delivers nothing —
     * deliberately with no shutdown-refund parameter at all, so a gated completion can never
     * auto-refund outside the caller journal (see {@link #chargeSinkOutcomeAsync} /
     * {@link #chargeSinkHandoffOutcomeAsync}).
     */
    static void handleChargeOutcomeCompletion(
            boolean stopped,
            boolean pluginEnabled,
            ChargeOutcome outcome,
            Runnable syncDelivery,
            Runnable stoppedDrop) {
        if (!shouldDispatchCharge(stopped)) {
            if (stoppedDrop != null) {
                stoppedDrop.run();
            }
            return;
        }
        if (pluginEnabled && syncDelivery != null) {
            syncDelivery.run();
        }
    }

    /**
     * Legacy entry point kept source-compatible; routes to 100% SINK ({@code unusedTreasury} is
     * ignored) by simple delegation to the legacy five-arg {@link #chargeSinkAsync} (HEAD
     * behaviour). This alias therefore does <b>not</b> require serialized-handoff proof and
     * keeps the legacy stopped/shutdown-refund semantics; it is not a gated pet-billing entry.
     * Pet billing must use the strict {@link #chargeSinkHandoffResultAsync} (detailed
     * three-value + rejection reason) or the six-arg gated {@code chargeSinkAsync}; DeathKeep
     * billing uses the legacy-route {@link #chargeSinkOutcomeAsync} (three-value).
     */
    public void chargeAsync(
            UUID payer,
            UUID unusedTreasury,
            long minor,
            String reason,
            String idemSuffix,
            Consumer<Boolean> onMainThread) {
        chargeSinkAsync(payer, minor, reason, idemSuffix, onMainThread);
    }

    /**
     * Issues a full SOURCE refund after a SINK charge succeeded but service delivery failed
     * (disconnect, combat, death, unsafe destination, expired escrow, etc.).
     */
    @Override
    public CompletableFuture<Boolean> refundSinkAsync(
            UUID playerId, long minor, String reason, String idemSuffix) {
        return refundSinkGated(playerId, minor, reason, idemSuffix, null, false);
    }

    /**
     * Gated refund entry point for pet compensation (Dot audits 5cbcc32f + 6856449a): inside
     * {@code DISPATCH_BOUNDARY}, the stopped check and {@code dispatchGate} (null allows) are
     * adjudicated in the same boundary that starts the irreversible source-reward post, with
     * generation loss / service stop serialized on that same boundary (see charge entry). A
     * rejected dispatch posts nothing and resolves {@code false}.
     */
    @Override
    public CompletableFuture<Boolean> refundSinkAsync(
            UUID playerId, long minor, String reason, String idemSuffix, BooleanSupplier dispatchGate) {
        return refundSinkGated(playerId, minor, reason, idemSuffix, dispatchGate, true);
    }

    private CompletableFuture<Boolean> refundSinkGated(
            UUID playerId,
            long minor,
            String reason,
            String idemSuffix,
            BooleanSupplier dispatchGate,
            boolean requireSerializedHandoff) {
        // Stop gate at entry (fast path only; the authoritative adjudication is under the lock):
        // after stop() a refund is never dispatched to postSourceReward.
        if (!shouldDispatchRefund(stopped)) {
            logStoppedRefundDrop();
            return CompletableFuture.completedFuture(false);
        }
        // Serialized-handoff capability entry fast path (early rejection only; authoritative
        // adjudication is the in-boundary re-resolution below): a lost proven flag posts
        // nothing and resolves false. This fast path resolves no provider — full
        // registration + exact-class + token + Currency/Control same-generation verification
        // happens exactly once, inside DISPATCH_BOUNDARY, on the registration current at the
        // actual handoff, so a registration swapped after entry is judged by the
        // boundary-current instance and a stolen earlier provider is never posted to. The
        // legacy four-arg entry
        // (RTP/mirror/death-keep refunds) keeps its semantics.
        if (requireSerializedHandoff && !serializedHandoffProven) {
            logUnprovenRefundDrop();
            return CompletableFuture.completedFuture(false);
        }
        if (playerId == null || minor <= 0L) {
            return CompletableFuture.completedFuture(false);
        }
        String idem = buildIdemKey(reason, playerId, idemSuffix);
        synchronized (DISPATCH_BOUNDARY) {
            if (!shouldDispatchRefund(stopped)) {
                logStoppedRefundDrop();
                return CompletableFuture.completedFuture(false);
            }
            // Authoritative adjudication: re-resolve the CURRENT registration inside the
            // boundary and verify that very instance (proven flag; when required also
            // provenCoreRegistration + exact Core class + approved proof-version token)
            // before starting the post with its currency/ctx. On the production Bukkit path
            // the strict (gated) re-resolution itself re-verifies the Currency/Control same
            // generation (same plugin instance/classloader trio, Core control provider,
            // unchanged identities on post-status() re-fetch) and resolves to empty on any
            // mismatch; the legacy re-resolution uses only the HEAD conditions.
            // 境界内で現登録を再解決し検証済みのインスタンスへ直接引き渡す（厳格経路では
            // 同一Plugin/classloader/同一世代まで検証する）:
            // 境界外/以前に取得したproviderは使い回さず、取得後に外部でServiceManagerが
            // 更新されても未証明インスタンスへは送らない。投稿はこの境界内で再解決し
            // 検証を通過したActiveEcoのproviderインスタンスへ直接行う。
            Optional<ActiveEco> current =
                    requireSerializedHandoff
                            ? resolveActiveEconomyStrictSafely()
                            : resolveActiveEconomySafely();
            if (current.isEmpty()) {
                if (requireSerializedHandoff) {
                    logUnprovenRefundDrop();
                } else if (loggerOverride != null || plugin != null) {
                    logger()
                            .warning(
                                    "UX refund skipped (economy unavailable/inactive) player="
                                            + playerId
                                            + " minor="
                                            + minor
                                            + " reason="
                                            + reason);
                }
                return CompletableFuture.completedFuture(false);
            }
            if (requireSerializedHandoff && !isSerializedHandoffProvenFor(current.get())) {
                logUnprovenRefundDrop();
                return CompletableFuture.completedFuture(false);
            }
            if (!dispatchGateAllows(dispatchGate)) {
                logGateRefundDrop();
                return CompletableFuture.completedFuture(false);
            }
            // The irreversible post starts here, inside the same boundary as stop()/gate.
            return postSourceReward(
                    current.get().currency(),
                    current.get().ctx(),
                    currencyId,
                    playerId,
                    minor,
                    reason,
                    idem,
                    logger());
        }
    }

    static CompletableFuture<Boolean> postSinkCharge(
            CurrencyService currency,
            ControlContext ctx,
            CurrencyId currencyId,
            UUID payer,
            long minor,
            String reason,
            String idemKey,
            Logger logger) {
        // Boolean compatibility is derived from the three-value outcome: CHARGED -> true,
        // EXPLICIT_REJECTED/UNKNOWN -> false (the pre-existing boolean behaviour).
        return postSinkChargeOutcome(currency, ctx, currencyId, payer, minor, reason, idemKey, logger)
                .thenApply(outcome -> outcome == ChargeOutcome.CHARGED);
    }

    /**
     * Pure posting-result classification truth table: {@code OK} is {@link
     * ChargeOutcome#CHARGED} only when {@code result.status()} is present and exactly {@code
     * COMMITTED}; an {@code OK} with an empty/null status, a null/{@code HELD}/{@code RELEASED}/
     * any other status, a status accessor that throws, or a malformed {@code
     * PostingResult.error(OK)} (empty status) is {@link ChargeOutcome#UNKNOWN}. Only the explicit
     * pre-commit codes {@code VALIDATION_FAILED}, {@code INVALID_ARGUMENT}, {@code
     * IDEMPOTENCY_CONFLICT}, {@code QUEUE_FULL} and {@code STALE_CONTROL_EPOCH} are {@link
     * ChargeOutcome#EXPLICIT_REJECTED}; an exception, a null result, a null/exceptional code,
     * {@code COMMIT_UNKNOWN}, {@code INTERNAL} and every other/unknown code are {@link
     * ChargeOutcome#UNKNOWN}.
     */
    static ChargeOutcome classifyPostingResult(CurrencyService.PostingResult result, Throwable error) {
        return classifyPostingResultDetailed(result, error).outcome();
    }

    /**
     * Detailed variant of {@link #classifyPostingResult}: the same truth table, plus the
     * rejection reason for the explicit pre-commit codes. Only {@code VALIDATION_FAILED} —
     * the code {@code CurrencyCore.postSinkChargeTx} returns solely when the payer balance
     * is below the sink amount — maps to {@code INSUFFICIENT_FUNDS_CONFIRMED}; {@code
     * INVALID_ARGUMENT}, {@code IDEMPOTENCY_CONFLICT}, {@code QUEUE_FULL} and {@code
     * STALE_CONTROL_EPOCH} map to {@code OTHER_EXPLICIT_REJECTION}. An exception dominates
     * even an explicit code ({@code UNKNOWN}, as before).
     */
    static ChargeResult classifyPostingResultDetailed(
            CurrencyService.PostingResult result, Throwable error) {
        if (error != null || result == null) {
            return ChargeResult.unknown();
        }
        FuguErrorCode code;
        try {
            code = result.errorCode();
        } catch (RuntimeException ex) {
            return ChargeResult.unknown();
        }
        if (code == FuguErrorCode.OK) {
            try {
                Optional<OperationStatus> status = result.status();
                return status != null && status.orElse(null) == OperationStatus.COMMITTED
                        ? ChargeResult.charged(code)
                        : ChargeResult.unknown(code);
            } catch (RuntimeException ex) {
                return ChargeResult.unknown(code);
            }
        }
        if (code == FuguErrorCode.VALIDATION_FAILED) {
            return ChargeResult.explicitRejected(
                    ChargeRejectionReason.INSUFFICIENT_FUNDS_CONFIRMED, code);
        }
        if (code == FuguErrorCode.INVALID_ARGUMENT
                || code == FuguErrorCode.IDEMPOTENCY_CONFLICT
                || code == FuguErrorCode.QUEUE_FULL
                || code == FuguErrorCode.STALE_CONTROL_EPOCH) {
            return ChargeResult.explicitRejected(ChargeRejectionReason.OTHER_EXPLICIT_REJECTION, code);
        }
        return ChargeResult.unknown(code);
    }

    /**
     * Three-value sink post used by gated outcome dispatches (and, via {@link #postSinkCharge},
     * by the boolean compatibility path). Pre-call invalid arguments (null/unconnected
     * currency, null ctx/currencyId/payer, non-positive amount) complete {@link
     * ChargeOutcome#EXPLICIT_REJECTED} without calling {@code postSinkChargeAsync}; a
     * synchronous post-call exception or a null returned future completes {@link
     * ChargeOutcome#UNKNOWN}; otherwise the posted result is classified by {@link
     * #classifyPostingResult}.
     */
    static CompletableFuture<ChargeOutcome> postSinkChargeOutcome(
            CurrencyService currency,
            ControlContext ctx,
            CurrencyId currencyId,
            UUID payer,
            long minor,
            String reason,
            String idemKey,
            Logger logger) {
        // Three-value compatibility view of the detailed post below (identical outcomes).
        return postSinkChargeResult(currency, ctx, currencyId, payer, minor, reason, idemKey, logger)
                .thenApply(ChargeResult::outcome);
    }

    /**
     * Detailed variant of {@link #postSinkChargeOutcome}: pre-call invalid arguments complete
     * an explicit {@code PRE_DISPATCH_REJECTION} without calling {@code postSinkChargeAsync};
     * a synchronous post-call exception or a null returned future completes {@code UNKNOWN};
     * otherwise the posted result is classified by {@link #classifyPostingResultDetailed}.
     */
    static CompletableFuture<ChargeResult> postSinkChargeResult(
            CurrencyService currency,
            ControlContext ctx,
            CurrencyId currencyId,
            UUID payer,
            long minor,
            String reason,
            String idemKey,
            Logger logger) {
        if (currency == null || ctx == null || currencyId == null || payer == null || minor <= 0L) {
            return CompletableFuture.completedFuture(
                    ChargeResult.explicitRejected(ChargeRejectionReason.PRE_DISPATCH_REJECTION, null));
        }
        String safeReason = sanitizeSegment(reason, "ux_charge");
        String safeIdem = sanitizeSegment(idemKey, safeReason + "-" + payer + "-" + UUID.randomUUID());
        try {
            CompletableFuture<CurrencyService.PostingResult> posted =
                    currency.postSinkChargeAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(safeIdem),
                                    new PlayerId(payer.toString()),
                                    UNUSED_SINK,
                                    Money.ofMinor(currencyId, minor),
                                    ctx,
                                    safeReason));
            if (posted == null) {
                if (logger != null) {
                    logger.warning(
                            "UX sink charge returned null future player="
                                    + payer
                                    + " minor="
                                    + minor
                                    + " reason="
                                    + safeReason);
                }
                return CompletableFuture.completedFuture(ChargeResult.unknown());
            }
            return posted.handle(
                    (res, err) -> {
                        if (err != null && logger != null) {
                            logger.log(
                                    Level.WARNING,
                                    "UX sink charge failed player="
                                            + payer
                                            + " minor="
                                            + minor
                                            + " reason="
                                            + safeReason,
                                    err);
                        }
                        return classifyPostingResultDetailed(res, err);
                    });
        } catch (RuntimeException ex) {
            if (logger != null) {
                logger.log(
                        Level.WARNING,
                        "UX sink charge threw synchronously player="
                                + payer
                                + " minor="
                                + minor
                                + " reason="
                                + safeReason,
                        ex);
            }
            return CompletableFuture.completedFuture(ChargeResult.unknown());
        }
    }

    static CompletableFuture<Boolean> postSourceReward(
            CurrencyService currency,
            ControlContext ctx,
            CurrencyId currencyId,
            UUID playerId,
            long minor,
            String reason,
            String idemKey,
            Logger logger) {
        if (currency == null || ctx == null || currencyId == null || playerId == null || minor <= 0L) {
            if (logger != null) {
                logger.warning(
                        "UX refund rejected due to invalid state/args player="
                                + playerId
                                + " minor="
                                + minor
                                + " reason="
                                + reason);
            }
            return CompletableFuture.completedFuture(false);
        }
        String safeReason = sanitizeSegment(reason, "ux_refund");
        String safeIdem = sanitizeSegment(idemKey, safeReason + "-" + playerId + "-" + UUID.randomUUID());
        try {
            return currency
                    .postSourceRewardAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(safeIdem),
                                    new PlayerId(playerId.toString()),
                                    UNUSED_SINK,
                                    Money.ofMinor(currencyId, minor),
                                    ctx,
                                    safeReason))
                    .handle(
                            (res, err) -> {
                                if (err != null) {
                                    if (logger != null) {
                                        logger.log(
                                                Level.WARNING,
                                                "UX refund failed player="
                                                        + playerId
                                                        + " minor="
                                                        + minor
                                                        + " reason="
                                                        + safeReason,
                                                err);
                                    }
                                    return false;
                                }
                                if (res == null || res.errorCode() != FuguErrorCode.OK) {
                                    if (logger != null) {
                                        logger.warning(
                                                "UX refund rejected player="
                                                        + playerId
                                                        + " minor="
                                                        + minor
                                                        + " reason="
                                                        + safeReason
                                                        + " code="
                                                        + (res == null ? "null" : res.errorCode()));
                                    }
                                    return false;
                                }
                                return true;
                            });
        } catch (RuntimeException ex) {
            if (logger != null) {
                logger.log(
                        Level.WARNING,
                        "UX refund threw synchronously player="
                                + playerId
                                + " minor="
                                + minor
                                + " reason="
                                + safeReason,
                        ex);
            }
            return CompletableFuture.completedFuture(false);
        }
    }

    /**
     * Safe hold+capture helper that always releases the hold if {@code captureHoldAsync} fails,
     * returns non-OK, or throws, preventing permanent fund locks.
     */
    static CompletableFuture<Boolean> holdAndCaptureSafe(
            CurrencyService currency,
            ControlContext ctx,
            CurrencyId currencyId,
            UUID payer,
            UUID payee,
            long minor,
            String reason,
            String idemKey,
            Logger logger) {
        if (currency == null
                || ctx == null
                || currencyId == null
                || payer == null
                || payee == null
                || minor <= 0L) {
            return CompletableFuture.completedFuture(false);
        }
        String safeReason = sanitizeSegment(reason, "ux_hold");
        String safeIdem = sanitizeSegment(idemKey, safeReason + "-" + payer + "-" + UUID.randomUUID());
        try {
            return currency
                    .holdFundsAsync(
                            new CurrencyService.HoldRequest(
                                    new IdempotencyKey(safeIdem),
                                    new PlayerId(payer.toString()),
                                    new PlayerId(payee.toString()),
                                    Money.ofMinor(currencyId, minor),
                                    ctx,
                                    safeReason,
                                    Optional.empty()))
                    .handle((hold, holdErr) -> holdErr == null ? hold : null)
                    .thenCompose(
                            hold -> {
                                if (hold == null
                                        || hold.errorCode() != FuguErrorCode.OK
                                        || hold.operationId().isEmpty()) {
                                    return CompletableFuture.completedFuture(false);
                                }
                                OperationId opId = hold.operationId().get();
                                return captureWithReleaseFallback(currency, ctx, opId, logger);
                            });
        } catch (RuntimeException ex) {
            if (logger != null) {
                logger.log(Level.WARNING, "holdFundsAsync threw synchronously idem=" + safeIdem, ex);
            }
            return CompletableFuture.completedFuture(false);
        }
    }

    private static CompletableFuture<Boolean> captureWithReleaseFallback(
            CurrencyService currency, ControlContext ctx, OperationId opId, Logger logger) {
        CompletableFuture<CurrencyService.PostingResult> captureFuture;
        try {
            captureFuture =
                    currency.captureHoldAsync(
                            new CurrencyService.CaptureRequest(
                                    new IdempotencyKey("cap-" + opId.value()), opId, ctx));
        } catch (RuntimeException ex) {
            if (logger != null) {
                logger.log(Level.WARNING, "captureHoldAsync threw synchronously op=" + opId.value(), ex);
            }
            return releaseHoldSafe(currency, ctx, opId, logger).thenApply(ignored -> false);
        }
        if (captureFuture == null) {
            return releaseHoldSafe(currency, ctx, opId, logger).thenApply(ignored -> false);
        }
        return captureFuture
                .handle(
                        (cap, capErr) ->
                                capErr == null && cap != null && cap.errorCode() == FuguErrorCode.OK)
                .thenCompose(
                        captured -> {
                            if (Boolean.TRUE.equals(captured)) {
                                return CompletableFuture.completedFuture(true);
                            }
                            return releaseHoldSafe(currency, ctx, opId, logger).thenApply(ignored -> false);
                        });
    }

    private static CompletableFuture<Boolean> releaseHoldSafe(
            CurrencyService currency, ControlContext ctx, OperationId opId, Logger logger) {
        try {
            CompletableFuture<CurrencyService.PostingResult> relFuture =
                    currency.releaseHoldAsync(
                            new CurrencyService.ReleaseRequest(
                                    new IdempotencyKey("rel-" + opId.value()), opId, ctx));
            if (relFuture == null) {
                if (logger != null) {
                    logger.warning("releaseHoldAsync returned null op=" + opId.value());
                }
                return CompletableFuture.completedFuture(false);
            }
            return relFuture.handle(
                    (rel, relErr) -> {
                        boolean ok = relErr == null && rel != null && rel.errorCode() == FuguErrorCode.OK;
                        if (!ok && logger != null) {
                            logger.log(
                                    Level.WARNING,
                                    "releaseHoldAsync failed op="
                                            + opId.value()
                                            + " code="
                                            + (rel == null ? "null" : rel.errorCode()),
                                    relErr);
                        }
                        return ok;
                    });
        } catch (RuntimeException ex) {
            if (logger != null) {
                logger.log(Level.WARNING, "releaseHoldAsync threw synchronously op=" + opId.value(), ex);
            }
            return CompletableFuture.completedFuture(false);
        }
    }

    static String buildIdemKey(String reason, UUID playerId, String suffix) {
        String r = sanitizeSegment(reason, "ux");
        String p = playerId == null ? "unknown" : playerId.toString();
        String s = sanitizeSegment(suffix, String.valueOf(System.nanoTime()));
        return r + "-" + p + "-" + s;
    }

    private static String sanitizeSegment(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }

    /**
     * Active Core control context (legacy gate as {@link #activeEconomy()}: CurrencyService and
     * ControlPlaneService registered, status OK + ACTIVE + adopted context present — deliberately
     * <b>not</b> the strict same-generation gate, which only gated serialized-handoff dispatches
     * use). Exposed for the B-239 onboarding reward, which submits through OperationService with
     * this context.
     */
    public Optional<ControlContext> activeControlContext() {
        return activeEconomy().map(ActiveEco::ctx);
    }

    /**
     * Legacy active-economy resolution (HEAD conditions, retained for compatibility): the
     * {@code activeEconomySupplier} test seam when present, otherwise CurrencyService and
     * ControlPlaneService registered with {@code control.status()} OK + ACTIVE + an adopted
     * context present. This path deliberately does <b>not</b> apply the strict serialized-handoff
     * proof (same FuguCore plugin instance/classloader trio, Core-derived control provider,
     * non-blank loaded version, unchanged re-fetch, exact Core class/token — see {@link
     * #activeEconomyStrict()}); {@link #balanceMinor}, the legacy five-arg {@code
     * chargeSinkAsync}, the legacy four-arg {@code refundSinkAsync}, {@link
     * #activeControlContext} and the legacy {@code chargeAsync} alias all resolve through here.
     * The returned {@link ActiveEco} carries {@code provenCoreRegistration=false} on the Bukkit
     * path because provenance is not evaluated here.
     */
    private Optional<ActiveEco> activeEconomy() {
        if (activeEconomySupplier != null) {
            Optional<ActiveEco> supplied = activeEconomySupplier.get();
            return supplied == null ? Optional.empty() : supplied;
        }
        if (Bukkit.getServer() == null) {
            return Optional.empty();
        }
        try {
            RegisteredServiceProvider<CurrencyService> currencyRsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            RegisteredServiceProvider<ControlPlaneService> controlRsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (currencyRsp == null || controlRsp == null) {
                return Optional.empty();
            }
            CurrencyService currency = currencyRsp.getProvider();
            ControlPlaneService control = controlRsp.getProvider();
            if (currency == null || control == null) {
                return Optional.empty();
            }
            ControlPlaneService.StatusResult status = control.status();
            if (status == null
                    || status.errorCode() != FuguErrorCode.OK
                    || status.localState() != CoreLocalState.ACTIVE
                    || status.adoptedContext() == null
                    || status.adoptedContext().isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new ActiveEco(currency, status.adoptedContext().get()));
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    /**
     * Strict active-economy resolution for gated serialized-handoff dispatches only ({@link
     * #supportsSerializedHandoff()}, {@link #chargeSinkHandoffOutcomeAsync}, the six-arg gated
     * charge,
     * the five-arg gated refund): the {@code activeEconomySupplier} test seam when present
     * (returned as-is; {@link #isSerializedHandoffProvenFor} then applies the proven flag and,
     * when required, registration provenance + exact Core class + approved token to that very
     * instance), otherwise the production Bukkit path below additionally proves the registration
     * originates from the same {@code FuguCore} plugin generation — same plugin instance, exact
     * plugin name/main class, one shared classloader across currency/plugin/control, a
     * Core-derived control provider, a non-blank loaded plugin version, and unchanged
     * provider/plugin identities when both registrations are re-fetched after {@code
     * control.status()}. Any mismatch, replacement or exception fails closed to empty. The
     * registration-origin / same-generation / source-SHA-vs-loaded-JAR notes in the body belong
     * to this strict path only and must not be read onto the legacy {@link #activeEconomy()}.
     */
    Optional<ActiveEco> activeEconomyStrict() {
        if (activeEconomySupplier != null) {
            Optional<ActiveEco> supplied = activeEconomySupplier.get();
            return supplied == null ? Optional.empty() : supplied;
        }
        if (Bukkit.getServer() == null) {
            return Optional.empty();
        }
        try {
            RegisteredServiceProvider<CurrencyService> currencyRsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            RegisteredServiceProvider<ControlPlaneService> controlRsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (currencyRsp == null || controlRsp == null) {
                return Optional.empty();
            }
            CurrencyService currency = currencyRsp.getProvider();
            ControlPlaneService control = controlRsp.getProvider();
            Plugin currencyPlugin = currencyRsp.getPlugin();
            Plugin controlPlugin = controlRsp.getPlugin();
            if (currency == null
                    || control == null
                    || currencyPlugin == null
                    || controlPlugin == null) {
                return Optional.empty();
            }
            ControlPlaneService.StatusResult status = control.status();
            if (status == null
                    || status.errorCode() != FuguErrorCode.OK
                    || status.localState() != CoreLocalState.ACTIVE
                    || status.adoptedContext() == null
                    || status.adoptedContext().isEmpty()) {
                return Optional.empty();
            }
            // Same-generation re-fetch AFTER status(): both registrations must still resolve
            // to exactly the provider instances and registering plugins captured above. Any
            // swap during status() (different provider/plugin identity, missing registration
            // or null) is a different generation and fails closed with Optional.empty().
            RegisteredServiceProvider<CurrencyService> currencyRspAfterStatus =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            RegisteredServiceProvider<ControlPlaneService> controlRspAfterStatus =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (currencyRspAfterStatus == null || controlRspAfterStatus == null) {
                return Optional.empty();
            }
            boolean registrationsUnchanged =
                    isSameRegistrationGeneration(
                            currency,
                            control,
                            currencyPlugin,
                            controlPlugin,
                            currencyRspAfterStatus.getProvider(),
                            controlRspAfterStatus.getProvider(),
                            currencyRspAfterStatus.getPlugin(),
                            controlRspAfterStatus.getPlugin());
            var pluginMeta =
                    currencyPlugin instanceof JavaPlugin javaPlugin ? javaPlugin.getPluginMeta() : null;
            String loadedPluginVersion = pluginMeta == null ? null : pluginMeta.getVersion();
            // CurrencyとControlが同一世代であることを実行時に検証する: 同一Pluginインスタンス
            // (currencyRsp.getPlugin() == controlRsp.getPlugin(); この同一性により下記の
            // pluginName/main/versionはcontrolPlugin側の値とも自明に一致する)、
            // プラグイン名FuguCore・main class dev.fugu.paper.FuguCorePlugin、
            // currency/plugin/controlの同一
            // classloader、Core由来のcontrol provider class、非空のロード済みplugin version、
            // および上記再取得一致。いずれかの不一致/差替え/例外はOptional.empty()でfail-closed。
            // 契約トークン/ソースSHAとロード済みJAR同一版は別条件である: 候補版のソースSHA・
            // 立証テストは検証記録/manifestの参照であり有効化承認ではない。ロード済みJAR SHAの
            // 証跡束縛は検証記録/bundle側で行い、本クラスはJARファイルを読まない。実行時は
            // 同一PluginインスタンスであるためCurrency/Controlで一致するロード済みversionが
            // 非空であることだけを確認し（これだけで候補JARとのSHA一致を証明したとはみなさない）、
            // 実ロード済みCoreの能力版トークン一致も併せて実行時に要求する。
            boolean sameGeneration =
                    isSameGenerationCoreRegistration(
                            currencyPlugin,
                            controlPlugin,
                            currencyPlugin.getName(),
                            currencyPlugin.getClass().getName(),
                            currency.getClass().getClassLoader(),
                            currencyPlugin.getClass().getClassLoader(),
                            control.getClass().getClassLoader(),
                            control.getClass().getName(),
                            loadedPluginVersion,
                            registrationsUnchanged);
            if (!sameGeneration) {
                return Optional.empty();
            }
            boolean sameClassLoader =
                    currency.getClass().getClassLoader()
                            == currencyPlugin.getClass().getClassLoader();
            // 登録元FuguCore/実クラスCurrencyCore/同一classloaderを実行時確認し、同一世代
            // 検証の結果と合わせてprovenCoreRegistrationへ反映する。
            boolean provenCoreRegistration =
                    isProvenCoreRegistration(
                                    currency.getClass().getName(),
                                    currencyPlugin.getName(),
                                    currencyPlugin.getClass().getName(),
                                    sameClassLoader)
                            && sameGeneration;
            // 境界内で現登録・同一Plugin/classloader/同一世代を検証済みのインスタンスへ直接引き渡す:
            // 再取得後も同一であることが証明されたこのcurrencyインスタンス
            // (currencyRspAfterStatus.getProvider()と同一) をそのまま保持し、境界外/以前の
            // providerへは戻らない。
            return Optional.of(
                    new ActiveEco(currency, status.adoptedContext().get(), provenCoreRegistration));
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    /**
     * Package-private so the functional test seam (and its tests) can supply a fake economy.
     * {@code provenCoreRegistration} is computed only on the production Bukkit path above,
     * where it folds together the exact CurrencyCore registration provenance and the
     * Currency/Control same-generation proof (same FuguCore plugin instance, same
     * classloader trio, Core-derived control provider, non-blank loaded plugin version, and
     * provider/plugin identities unchanged when re-fetched after {@code control.status()} —
     * a same-generation mismatch there resolves to {@code Optional.empty()} instead of an
     * {@code ActiveEco}); the two-arg constructor (test seams / compatibility) defaults it
     * to {@code false}, and the three-arg test seam passes its flag through unchanged.
     */
    record ActiveEco(CurrencyService currency, ControlContext ctx, boolean provenCoreRegistration) {
        ActiveEco(CurrencyService currency, ControlContext ctx) {
            this(currency, ctx, false);
        }
    }
}
