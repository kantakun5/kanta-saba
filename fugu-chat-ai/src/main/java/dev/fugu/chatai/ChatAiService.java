package dev.fugu.chatai;

import dev.fugu.chatai.consent.ConsentPolicy;
import dev.fugu.chatai.consent.ConsentService;
import dev.fugu.chatai.data.LivePlayerData;
import dev.fugu.chatai.data.PlayerDataCollector;
import dev.fugu.chatai.data.PlayerDataSnapshot;
import dev.fugu.chatai.knowledge.KnowledgeBase;
import dev.fugu.chatai.knowledge.KnowledgeDoc;
import dev.fugu.chatai.prompt.ChatPromptBuilder;
import dev.fugu.chatai.store.BudgetLedger;
import dev.fugu.chatai.store.ChatAiDatabase;
import dev.fugu.chatai.store.HistoryStore;
import dev.fugu.chatai.store.RequestLedger;
import dev.fugu.chatai.store.StoredMessage;
import java.io.InputStream;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Orchestrates one question end to end (additional-design section 3): permission and consent
 * gates, acceptance-time generation/day fixing, durable reservation, main-thread minimal
 * capture, async collection, pre-send recheck, budget reservation, one completion call, the
 * single-transaction success commit, and gated display. Automatic resend and route fallback
 * do not exist here. Core API types never appear in this class.
 *
 * <p>Invalidation (disconnect, clear, consent revoke, reload, stop, manual cancel) and the
 * irreversible client handoff are serialized on one lock: either the handoff wins first
 * (billing is then settled conservatively and the answer is discarded) or the invalidation
 * wins (nothing is sent, or nothing is committed/displayed). The durable ledger, budget,
 * history, knowledge, data and prompt collaborators are reached through package-private seams
 * ({@link Hooks}) whose production implementations delegate to the L0 store/client classes;
 * unit tests substitute fakes. No question, answer, nonce or secret is ever logged here.
 */
public final class ChatAiService {

    public enum OutcomeStatus {
        COMPLETED,
        REJECTED,
        FAILED,
        UNKNOWN_PENDING,
        CANCELLED,
        DISABLED
    }

    public record AskOutcome(OutcomeStatus status, String answer, String requestId) {
        public AskOutcome {
            status = status == null ? OutcomeStatus.FAILED : status;
            answer = answer == null ? "" : answer;
            requestId = requestId == null ? "" : requestId;
        }
    }

    static final String PERM_USE = "fugu.chatai.use";
    private static final Logger LOG = Logger.getLogger(ChatAiService.class.getName());
    private static final long STORE_TIMEOUT_MS = 10_000L;
    private static final long MAIN_WAIT_MS = 5_000L;
    private static final String GENERIC_FAILURE =
            "[AI] 応答を取得できませんでした。必要なら時間をおいて新しい質問をしてください。";
    private static final String DISABLED_TEXT =
            "[AI] AI アシスタントは現在停止中です。ガイドは /ai docs で読めます。";

    // ---- Package-private seams (additions; production defaults delegate to L0 classes) ----

    interface MainDispatcher {
        void execute(Runnable task);
    }

    interface CompletionClient {
        CompletableFuture<ChatAiClient.ChatResult> completeAsync(List<ChatAiClient.Message> messages);
    }

    interface RequestStoreLike {
        CompletableFuture<RequestLedger.AcceptedRequest> reserve(
                RequestLedger.AcceptedRequest accepted, int dailyLimit);

        CompletableFuture<Boolean> markSent(String requestId, UUID playerId);

        CompletableFuture<Boolean> commitSuccess(RequestLedger.CommitSuccess commit);

        CompletableFuture<Boolean> fail(String requestId, UUID playerId, boolean billingProvenNone);

        CompletableFuture<Boolean> cancelNotSent(String requestId, UUID playerId);

        CompletableFuture<Void> reconcile();
    }

    interface BudgetStoreLike {
        boolean ready(ConsentPolicy.Scope scope, ChatAiConfig config);

        BudgetLedger.Estimate estimate(ChatAiConfig config, String provider, List<String> messageTexts);

        CompletableFuture<Optional<BudgetLedger.Reservation>> reserve(
                RequestLedger.AcceptedRequest accepted, BudgetLedger.Estimate estimate);

        CompletableFuture<Boolean> confirm(
                String requestId, long actualInputTokens, long actualOutputTokens, long actualCostMicros);

        CompletableFuture<Boolean> release(String requestId);

        CompletableFuture<Boolean> markUnknownPending(String requestId);
    }

    interface HistoryProvider {
        long currentGeneration(UUID playerId);

        CompletableFuture<List<StoredMessage>> recent(UUID playerId, int limit, long expectedGeneration);

        CompletableFuture<List<StoredMessage>> related(
                UUID playerId, String question, int limit, long expectedGeneration);

        CompletableFuture<List<StoredMessage>> forDisplay(UUID playerId, int turns, long expectedGeneration);

        CompletableFuture<Boolean> clear(UUID playerId);

        CompletableFuture<Long> reloadGeneration(UUID playerId);
    }

    interface KnowledgeProvider {
        List<KnowledgeDoc> docs();

        Optional<KnowledgeDoc> byNumber(int number);

        List<KnowledgeDoc> search(String query, int limit);

        int size();

        String adoptedVersion();

        void reload(Function<String, InputStream> bundledResourceOpener);
    }

    interface DataProvider {
        LivePlayerData capture(Player player, long loginGeneration, long capturedAtMs);

        PlayerDataSnapshot collect(
                UUID playerId,
                LivePlayerData live,
                String dayKey,
                Set<ConsentPolicy.Category> neededCategories);
    }

    interface PromptProvider {
        List<ChatAiClient.Message> build(
                ChatPromptBuilder.PromptInput input,
                ConsentPolicy.Scope scope,
                Set<ConsentPolicy.Category> approvedExternalCategories,
                Set<ConsentPolicy.Category> neededCategories);
    }

    interface PersonaStore {
        CompletableFuture<Optional<String>> get(UUID playerId);

        CompletableFuture<Void> save(UUID playerId, String personaText, long updatedAtMs);

        CompletableFuture<Void> reset(UUID playerId);
    }

    /** Wiring/test hooks. Null fields are filled with production defaults at construction. */
    static final class Hooks {
        Executor asyncExecutor;
        MainDispatcher mainDispatcher;
        LongSupplier nanoTicker;
        LongSupplier wallClockMs;
        CompletionClient completionClient;
        RequestStoreLike requestStore;
        BudgetStoreLike budgetStore;
        HistoryProvider historyProvider;
        KnowledgeProvider knowledgeProvider;
        DataProvider dataProvider;
        PromptProvider promptProvider;
        PersonaStore personaStore;
        Function<String, InputStream> bundledResourceOpener;
        Function<ChatAiConfig, ChatAiClient> clientFactory;
        Function<ChatAiConfig, KnowledgeBase> knowledgeFactory;
    }

    private enum CancelReason {
        MANUAL,
        CLEAR_OR_REVOKE,
        DISCONNECT,
        RELOAD,
        STOP
    }

    private static final class InFlight {
        private final UUID requestId;
        private final String requestIdText;
        private final UUID playerId;
        private final Player player;
        private final String question;
        private final String dayKey;
        private final long loginGeneration;
        private final long playerEpoch;
        private final long historyGeneration;
        private final String configGeneration;
        private final String provider;
        private final String consentId;
        private final String policyHash;
        private final ConsentPolicy.Scope scope;
        private final long startedNanos;
        private final long deadlineNanos;
        private final CompletableFuture<AskOutcome> outcome;
        private final AtomicBoolean settled = new AtomicBoolean(false);
        private final AtomicBoolean rateSettled = new AtomicBoolean(false);
        private volatile boolean cancelled;
        private volatile CancelReason cancelReason;
        private volatile boolean handedOff;
        private volatile boolean sentPersisted;
        private volatile boolean budgetReserved;
        private volatile boolean rateAcquired;
        private volatile boolean notifierBegun;
        private volatile boolean commitDecided;
        private volatile boolean customPersona;
        private volatile RequestLedger.AcceptedRequest accepted;

        private InFlight(
                UUID requestId,
                Player player,
                String question,
                String dayKey,
                long loginGeneration,
                long playerEpoch,
                long historyGeneration,
                String configGeneration,
                String provider,
                String consentId,
                String policyHash,
                ConsentPolicy.Scope scope,
                long startedNanos,
                long deadlineNanos,
                CompletableFuture<AskOutcome> outcome) {
            this.requestId = requestId;
            this.requestIdText = requestId.toString();
            this.player = player;
            this.playerId = player.getUniqueId();
            this.question = question;
            this.dayKey = dayKey;
            this.loginGeneration = loginGeneration;
            this.playerEpoch = playerEpoch;
            this.historyGeneration = historyGeneration;
            this.configGeneration = configGeneration;
            this.provider = provider;
            this.consentId = consentId;
            this.policyHash = policyHash;
            this.scope = scope;
            this.startedNanos = startedNanos;
            this.deadlineNanos = deadlineNanos;
            this.outcome = outcome;
        }
    }

    private record ConsentDetail(
            String consentId, String policyHash, Set<ConsentPolicy.Category> categories) {}

    private volatile ChatAiConfig config;
    private volatile ChatAiClient client;
    private volatile ChatRateLimiter rateLimiter;
    private final ChatAiDatabase database;
    private volatile KnowledgeBase knowledgeBase;
    private final PlayerDataCollector dataCollector;
    private volatile ChatPromptBuilder promptBuilder;
    private final ConsentService consentService;
    private final ProgressNotifier progressNotifier;
    private volatile AnswerFormatter answerFormatter;
    private volatile HistoryStore historyStore;
    private final Hooks hooks;
    private final ExecutorService ownedExecutor;

    private final Object handoffLock = new Object();
    private final ConcurrentHashMap<UUID, InFlight> inFlight = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> loginGenerations = new ConcurrentHashMap<>();
    /** Per-player closure epoch: advanced synchronously on every main-thread invalidation. */
    private final ConcurrentHashMap<UUID, AtomicLong> playerEpochs = new ConcurrentHashMap<>();
    private final AtomicLong loginSequence = new AtomicLong(0L);
    private final AtomicLong configSequence = new AtomicLong(1L);
    private volatile String configGeneration = "cfg-1";
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean startupReady = new AtomicBoolean(false);
    private volatile CompletableFuture<Void> startupFuture;

    private volatile RequestStoreLike defaultRequestStore;
    private volatile BudgetStoreLike defaultBudgetStore;

    public ChatAiService(
            ChatAiConfig config,
            ChatAiClient client,
            ChatRateLimiter rateLimiter,
            ChatAiDatabase database,
            KnowledgeBase knowledgeBase,
            PlayerDataCollector dataCollector,
            ChatPromptBuilder promptBuilder,
            ConsentService consentService,
            ProgressNotifier progressNotifier,
            AnswerFormatter answerFormatter) {
        this(
                config,
                client,
                rateLimiter,
                database,
                knowledgeBase,
                dataCollector,
                promptBuilder,
                consentService,
                progressNotifier,
                answerFormatter,
                null);
    }

    ChatAiService(
            ChatAiConfig config,
            ChatAiClient client,
            ChatRateLimiter rateLimiter,
            ChatAiDatabase database,
            KnowledgeBase knowledgeBase,
            PlayerDataCollector dataCollector,
            ChatPromptBuilder promptBuilder,
            ConsentService consentService,
            ProgressNotifier progressNotifier,
            AnswerFormatter answerFormatter,
            Hooks hooks) {
        this.config = config == null ? ChatAiConfig.defaults() : config;
        this.client = client;
        this.rateLimiter = rateLimiter;
        this.database = database;
        this.knowledgeBase = knowledgeBase;
        this.dataCollector = dataCollector;
        this.promptBuilder = promptBuilder;
        this.consentService = consentService;
        this.progressNotifier = progressNotifier == null ? new ProgressNotifier() : progressNotifier;
        this.answerFormatter = answerFormatter == null ? new AnswerFormatter() : answerFormatter;
        this.historyStore =
                database == null ? null : new HistoryStore(database, this.config.history());
        this.hooks = hooks == null ? new Hooks() : hooks;
        ExecutorService owned = null;
        if (this.hooks.asyncExecutor == null) {
            owned = newOwnedExecutor(this.config);
            this.hooks.asyncExecutor = owned;
        }
        this.ownedExecutor = owned;
        if (this.hooks.mainDispatcher == null) {
            this.hooks.mainDispatcher = defaultMainDispatcher();
        }
        if (this.hooks.nanoTicker == null) {
            this.hooks.nanoTicker = System::nanoTime;
        }
        if (this.hooks.wallClockMs == null) {
            this.hooks.wallClockMs = System::currentTimeMillis;
        }
        if (this.hooks.bundledResourceOpener == null) {
            this.hooks.bundledResourceOpener = defaultResourceOpener();
        }
    }

    // ---- Lifecycle ----

    public boolean isEnabled() {
        ChatAiConfig current = config;
        return running.get() && current != null && current.enabled();
    }

    /** Monotonic runtime generation; bumped on reload/disable, never reused with old content. */
    public String currentConfigGeneration() {
        return configGeneration;
    }

    public boolean isRunning() {
        return running.get();
    }

    public boolean isStartupReady() {
        return startupReady.get();
    }

    public int inFlightCount() {
        return inFlight.size();
    }

    /** Starts workers/DB reconciliation. Call before accepting questions. */
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        startupReady.set(false);
        CompletableFuture<Void> startup = new CompletableFuture<>();
        startupFuture = startup;
        try {
            asyncExecutor()
                    .execute(
                            () -> {
                                try {
                                    CompletableFuture<Void> reconcile = requestStore().reconcile();
                                    if (reconcile != null) {
                                        reconcile.get(STORE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                                    }
                                    startupReady.set(true);
                                    startup.complete(null);
                                } catch (Throwable ex) {
                                    if (ex instanceof InterruptedException) {
                                        Thread.currentThread().interrupt();
                                    }
                                    startupReady.set(false);
                                    startup.completeExceptionally(ex);
                                }
                            });
        } catch (Throwable ex) {
            startupReady.set(false);
            startup.completeExceptionally(ex);
        }
    }

    /** Stops accepting work, cancels in-flight requests and releases only their own leases. */
    public void stop() {
        running.set(false);
        startupReady.set(false);
        List<InFlight> flights;
        synchronized (handoffLock) {
            bumpConfigGenerationLocked();
            advanceAllPlayerEpochs();
            flights = new ArrayList<>(inFlight.values());
            for (InFlight flight : flights) {
                if (!flight.settled.get()) {
                    flight.cancelled = true;
                    flight.cancelReason = CancelReason.STOP;
                }
            }
        }
        for (InFlight flight : flights) {
            safeProgressCancel(flight.requestId);
        }
        if (consentService != null) {
            try {
                consentService.invalidateAllChallenges();
            } catch (RuntimeException ignored) {
                // Shutdown must never throw into plugin disable.
            }
        }
        if (ownedExecutor != null) {
            ownedExecutor.shutdownNow();
        }
    }

    /** Reloads config and knowledge, bumps the config generation and invalidates old requests. */
    public void reload(ChatAiConfig newConfig) {
        if (newConfig == null) {
            return;
        }
        List<InFlight> flights;
        synchronized (handoffLock) {
            this.config = newConfig;
            bumpConfigGenerationLocked();
            advanceAllPlayerEpochs();
            flights = new ArrayList<>(inFlight.values());
            for (InFlight flight : flights) {
                if (!flight.settled.get()) {
                    flight.cancelled = true;
                    flight.cancelReason = CancelReason.RELOAD;
                }
            }
        }
        for (InFlight flight : flights) {
            safeProgressCancel(flight.requestId);
        }
        replaceDependentComponents(newConfig);
        if (consentService != null) {
            try {
                consentService.reconfigure(newConfig, new ConsentPolicy(newConfig));
            } catch (RuntimeException ignored) {
                // Consent reconfiguration failure leaves challenges invalidated by reload lock
                // semantics in ConsentService.reconfigure best-effort; questions stay gated
                // because policy hashes are recomputed from the new factory next check. To be
                // fail-closed, drop outstanding guidance explicitly as well.
                try {
                    consentService.invalidateAllChallenges();
                } catch (RuntimeException ignoredAgain) {
                    // Never let reload throw into the command path.
                }
            }
        }
        try {
            knowledgeProvider().reload(hooks.bundledResourceOpener);
        } catch (RuntimeException ignored) {
            // Knowledge reload failure falls back inside KnowledgeBase (bundled/empty).
        }
    }

    private void replaceDependentComponents(ChatAiConfig newConfig) {
        // Keep the existing limiter instance and reconfigure it in place (patrol A-2): the
        // replacement instance previously used here discarded cooldown, daily counts and
        // in-flight reservations on every limits-changing reload. ChatRateLimiter's
        // reconfigure contract updates limits/max-concurrent while preserving that state
        // (and the monotonic ticker, which matters for tests wired with a fake ticker).
        try {
            ChatRateLimiter limiter = this.rateLimiter;
            if (limiter != null) {
                limiter.reconfigure(newConfig);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Keep the previous limiter configuration rather than dropping the gate entirely.
        }
        try {
            ChatAiClient replacement =
                    hooks.clientFactory != null
                            ? hooks.clientFactory.apply(newConfig)
                            : new ChatAiClient(newConfig);
            if (replacement != null && replacement != this.client) {
                ChatAiClient old = this.client;
                this.client = replacement;
                if (old != null) {
                    try {
                        old.close();
                    } catch (RuntimeException ignoredClose) {
                        // Closing a replaced client is best-effort.
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Keep the previous client; the route gate still uses the new config/policy.
        }
        try {
            this.promptBuilder = new ChatPromptBuilder(newConfig);
        } catch (RuntimeException ignored) {
            // Keep previous prompt builder.
        }
        try {
            this.answerFormatter = new AnswerFormatter(newConfig.answer());
        } catch (RuntimeException ignored) {
            // Keep previous formatter.
        }
        if (database != null) {
            try {
                this.historyStore = new HistoryStore(database, newConfig.history());
            } catch (RuntimeException ignored) {
                // Keep previous history store view.
            }
        }
        try {
            KnowledgeBase replacement =
                    hooks.knowledgeFactory != null
                            ? hooks.knowledgeFactory.apply(newConfig)
                            : new KnowledgeBase(newConfig.knowledge());
            if (replacement != null) {
                this.knowledgeBase = replacement;
            }
        } catch (RuntimeException ignored) {
            // Keep previous knowledge base.
        }
    }

    // ---- Login generations ----

    /** Registers a fresh login generation for a joined player (addition used by the plugin). */
    public void onPlayerJoin(Player player) {
        if (player == null) {
            return;
        }
        UUID playerId = safePlayerId(player);
        if (playerId == null) {
            return;
        }
        long generation = loginSequence.incrementAndGet();
        Long previous = loginGenerations.put(playerId, generation);
        if (previous != null && previous.longValue() != generation) {
            invalidatePlayer(playerId);
        }
    }

    /** Closes a player's requests and forgets its login generation (addition). */
    public void onPlayerQuit(UUID playerId) {
        if (playerId == null) {
            return;
        }
        invalidatePlayer(playerId);
        loginGenerations.remove(playerId);
        if (consentService != null) {
            try {
                consentService.invalidateChallenges(playerId);
            } catch (RuntimeException ignored) {
                // Quit handling must never throw.
            }
        }
    }

    /** Current login generation for a player, or {@code -1} when not registered (addition). */
    public long loginGenerationOf(UUID playerId) {
        if (playerId == null) {
            return -1L;
        }
        Long generation = loginGenerations.get(playerId);
        return generation == null ? -1L : generation.longValue();
    }

    /** Current closure epoch for a player (0 before first capture/invalidation; addition). */
    public long currentPlayerEpoch(UUID playerId) {
        return epochOf(playerId);
    }

    private long epochOf(UUID playerId) {
        if (playerId == null) {
            return 0L;
        }
        AtomicLong epoch = playerEpochs.get(playerId);
        return epoch == null ? 0L : epoch.get();
    }

    private long advancePlayerEpoch(UUID playerId) {
        if (playerId == null) {
            return 0L;
        }
        return playerEpochs
                .computeIfAbsent(playerId, ignored -> new AtomicLong(0L))
                .incrementAndGet();
    }

    private void advanceAllPlayerEpochs() {
        for (AtomicLong epoch : playerEpochs.values()) {
            epoch.incrementAndGet();
        }
    }

    private long registerLoginIfAbsent(UUID playerId) {
        Long existing = loginGenerations.get(playerId);
        if (existing != null) {
            return existing.longValue();
        }
        long generation = loginSequence.incrementAndGet();
        Long winner = loginGenerations.putIfAbsent(playerId, generation);
        return winner == null ? generation : winner.longValue();
    }

    // ---- Question flow ----

    /**
     * Runs the full question flow for the asking player only. The returned future completes
     * with the settled outcome; it never completes exceptionally for ordinary remote failures.
     */
    public CompletableFuture<AskOutcome> submitQuestion(Player player, String question) {
        if (player == null) {
            return CompletableFuture.completedFuture(
                    new AskOutcome(OutcomeStatus.REJECTED, "", ""));
        }
        String trimmed = question == null ? "" : question.trim();
        if (!hasUsePermission(player)) {
            sendDirectMessage(player, "[AI] このコマンドを使用する権限がありません。");
            return CompletableFuture.completedFuture(
                    new AskOutcome(OutcomeStatus.REJECTED, "", ""));
        }
        if (trimmed.isEmpty()) {
            sendDirectMessage(player, "[AI] 質問を入力してください。使い方: /ai help");
            return CompletableFuture.completedFuture(
                    new AskOutcome(OutcomeStatus.REJECTED, "", ""));
        }
        int maxChars = limits().maxQuestionChars();
        int chars = trimmed.codePointCount(0, trimmed.length());
        if (chars > Math.max(1, maxChars)) {
            sendDirectMessage(
                    player,
                    "[AI] 質問は " + maxChars + " 文字以内で入力してください（現在 " + chars + " 文字）。");
            return CompletableFuture.completedFuture(
                    new AskOutcome(OutcomeStatus.REJECTED, "", ""));
        }
        ChatAiConfig current = config;
        if (!running.get() || current == null || !current.enabled()) {
            sendDirectMessage(player, DISABLED_TEXT);
            return CompletableFuture.completedFuture(
                    new AskOutcome(OutcomeStatus.DISABLED, "", ""));
        }
        if (!routeReady(scopeFor(current), current)) {
            sendDirectMessage(player, DISABLED_TEXT);
            return CompletableFuture.completedFuture(
                    new AskOutcome(OutcomeStatus.DISABLED, "", ""));
        }
        UUID playerId = safePlayerId(player);
        if (playerId == null) {
            return CompletableFuture.completedFuture(
                    new AskOutcome(OutcomeStatus.REJECTED, "", ""));
        }
        long loginGeneration = registerLoginIfAbsent(playerId);
        String configGenerationAtStart = configGeneration;
        long startedNanos = nanoNow();
        // Acceptance fixing happens here, in the synchronous (main-thread) section: the
        // closure epoch and the Tokyo 02:00 day key must not drift if the async worker
        // starts late or crosses 02:00 (patrol A-4/A-5).
        long playerEpochAtStart = epochOf(playerId);
        long acceptedWallMsAtStart = wallNowMs();
        String dayKeyAtStart = safeDayKey(acceptedWallMsAtStart);
        CompletableFuture<AskOutcome> outcome = new CompletableFuture<>();
        try {
            asyncExecutor()
                    .execute(
                            () ->
                                    runFlow(
                                            player,
                                            trimmed,
                                            loginGeneration,
                                            configGenerationAtStart,
                                            startedNanos,
                                            playerEpochAtStart,
                                            acceptedWallMsAtStart,
                                            dayKeyAtStart,
                                            outcome));
        } catch (RuntimeException rejected) {
            sendDirectMessage(player, DISABLED_TEXT);
            outcome.complete(new AskOutcome(OutcomeStatus.DISABLED, "", ""));
        }
        return outcome;
    }

    private void runFlow(
            Player player,
            String question,
            long loginGenerationAtStart,
            String configGenerationAtStart,
            long startedNanos,
            long playerEpochAtStart,
            long acceptedWallMsAtStart,
            String dayKeyAtStart,
            CompletableFuture<AskOutcome> outcome) {
        UUID playerId = safePlayerId(player);
        InFlight flight = null;
        try {
            CompletableFuture<Void> startup = startupFuture;
            if (startup != null) {
                try {
                    startup.get(STORE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                } catch (Throwable ex) {
                    if (ex instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    sendDisabledIfSameSession(player, playerId, loginGenerationAtStart, configGenerationAtStart, playerEpochAtStart);
                    outcome.complete(new AskOutcome(OutcomeStatus.DISABLED, "", ""));
                    return;
                }
            }
            if (!startupReady.get()) {
                sendDisabledIfSameSession(player, playerId, loginGenerationAtStart, configGenerationAtStart, playerEpochAtStart);
                outcome.complete(new AskOutcome(OutcomeStatus.DISABLED, "", ""));
                return;
            }
            if (!isSamePreFlightSession(playerId, loginGenerationAtStart, configGenerationAtStart, playerEpochAtStart)) {
                outcome.complete(new AskOutcome(OutcomeStatus.CANCELLED, "", ""));
                return;
            }
            ChatAiConfig cfg = config;
            if (!running.get() || cfg == null || !cfg.enabled()) {
                sendDisabledIfSameSession(player, playerId, loginGenerationAtStart, configGenerationAtStart, playerEpochAtStart);
                outcome.complete(new AskOutcome(OutcomeStatus.DISABLED, "", ""));
                return;
            }
            ConsentPolicy.Scope scope = scopeFor(cfg);
            if (!routeReady(scope, cfg)) {
                sendDisabledIfSameSession(player, playerId, loginGenerationAtStart, configGenerationAtStart, playerEpochAtStart);
                outcome.complete(new AskOutcome(OutcomeStatus.DISABLED, "", ""));
                return;
            }

            // Consent guard before any rate reservation, data collection or ledger write.
            ConsentDetail detail = loadValidConsent(playerId, scope, cfg);
            if (detail == null) {
                if (!isSamePreFlightSession(playerId, loginGenerationAtStart, configGenerationAtStart, playerEpochAtStart)) {
                    outcome.complete(new AskOutcome(OutcomeStatus.CANCELLED, "", ""));
                    return;
                }
                issueAndShowGuidance(player, playerId, loginGenerationAtStart, configGenerationAtStart, playerEpochAtStart, scope, cfg);
                outcome.complete(new AskOutcome(OutcomeStatus.REJECTED, "", ""));
                return;
            }
            if (!isSamePreFlightSession(playerId, loginGenerationAtStart, configGenerationAtStart, playerEpochAtStart)) {
                outcome.complete(new AskOutcome(OutcomeStatus.CANCELLED, "", ""));
                return;
            }

            // Refresh the durable history generation before fixing it in the request: the
            // in-memory generation is 0 until first load, and the commit TX re-reads the
            // durable row, so a stale captured value would fail closed after a restart.
            try {
                CompletableFuture<Long> reloaded = historyProvider().reloadGeneration(playerId);
                if (reloaded != null) {
                    reloaded.get(STORE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                }
            } catch (Throwable reloadError) {
                if (reloadError instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                // Continue with the in-memory generation; a genuinely unavailable store still
                // fails closed at the durable reservation below.
            }
            if (!isSamePreFlightSession(playerId, loginGenerationAtStart, configGenerationAtStart, playerEpochAtStart)) {
                outcome.complete(new AskOutcome(OutcomeStatus.CANCELLED, "", ""));
                return;
            }

            // Acceptance wall-clock/day-key were fixed synchronously in submitQuestion
            // (patrol A-5): a worker that starts after the Tokyo 02:00 boundary still
            // attributes this request to the acceptance day.
            long acceptedWallMs = acceptedWallMsAtStart;
            String dayKey = dayKeyAtStart;
            ChatRateLimiter limiter = rateLimiter;
            ChatRateLimiter.AcquireResult acquire;
            try {
                acquire =
                        limiter == null
                                ? ChatRateLimiter.AcquireResult.GLOBAL_LIMIT
                                : limiter.tryAcquire(playerId, dayKey);
            } catch (RuntimeException ex) {
                acquire = ChatRateLimiter.AcquireResult.GLOBAL_LIMIT;
            }
            if (acquire != ChatRateLimiter.AcquireResult.ACCEPTED) {
                sendRateRejection(player, acquire, limiter, playerId, dayKey);
                outcome.complete(new AskOutcome(OutcomeStatus.REJECTED, "", ""));
                return;
            }

            long historyGeneration = safeCurrentHistoryGeneration(playerId);
            long timeoutMs = Math.max(1L, (long) request().timeoutSeconds() * 1000L);
            flight =
                    new InFlight(
                            UUID.randomUUID(),
                            player,
                            question,
                            dayKey,
                            loginGenerationAtStart,
                            playerEpochAtStart,
                            historyGeneration,
                            configGenerationAtStart,
                            providerFor(scope, cfg),
                            detail.consentId(),
                            detail.policyHash(),
                            scope,
                            startedNanos,
                            startedNanos + timeoutMs * 1_000_000L,
                            outcome);
            flight.rateAcquired = true;
            RequestLedger.AcceptedRequest accepted =
                    new RequestLedger.AcceptedRequest(
                            flight.requestIdText,
                            playerId,
                            dayKey,
                            loginGenerationAtStart,
                            historyGeneration,
                            configGenerationAtStart,
                            flight.provider,
                            flight.consentId,
                            flight.policyHash,
                            RequestLedger.Status.ACCEPTED,
                            acceptedWallMs,
                            acceptedWallMs);
            flight.accepted = accepted;
            inFlight.put(flight.requestId, flight);
            if (flight.cancelled || !isSamePreFlightSession(playerId, loginGenerationAtStart, configGenerationAtStart, playerEpochAtStart)) {
                abortBeforeSend(flight, OutcomeStatus.CANCELLED);
                return;
            }

            int dailyLimit = dailyLimitFor(cfg);
            boolean reserved;
            try {
                RequestLedger.AcceptedRequest reservedRow =
                        awaitFuture(
                                requestStore().reserve(accepted, dailyLimit), STORE_TIMEOUT_MS);
                reserved = reservedRow != null;
            } catch (Throwable ex) {
                if (isDailyLimitExceeded(ex)) {
                    // Durable daily rejection (patrol B-3/A-2): the reserve TX refused the
                    // request, so nothing was sent, saved or displayed. Roll the in-memory
                    // acceptance slot back via settle (cooldown intentionally remains, per
                    // the limiter contract) and report the daily-limit outcome.
                    final Player rejectPlayer = player;
                    final InFlight rejectFlight = flight;
                    final String dailyText =
                            "[AI] 本日の利用上限（"
                                    + dailyLimit
                                    + " 回）に達しました。東京 02:00 にリセットされます。";
                    runOnMainAndWait(
                            () -> {
                                if (gateFor(rejectFlight, true)
                                        .canDisplay(rejectPlayer, rejectFlight.requestId)) {
                                    sendChatString(rejectPlayer, dailyText);
                                }
                            },
                            MAIN_WAIT_MS);
                    settleFlight(
                            flight,
                            new AskOutcome(OutcomeStatus.REJECTED, "", flight.requestIdText),
                            false);
                    return;
                }
                reserved = false;
            }
            if (!reserved) {
                abortBeforeSend(flight, OutcomeStatus.FAILED);
                return;
            }

            flight.notifierBegun = true;
            // Effectively-final copies: `flight` is assigned after its null init in this
            // method, so the lambda below must capture these instead of the local itself.
            final Player beginPlayer = player;
            final InFlight beginFlight = flight;
            final UUID beginRequestId = flight.requestId;
            boolean begun =
                    runOnMainAndWait(
                            () -> {
                                try {
                                    progressNotifier.begin(
                                            beginPlayer, beginRequestId, gateFor(beginFlight, false));
                                } catch (RuntimeException ignored) {
                                    // begin is best-effort display; the gate rechecks in terminal
                                    // display paths still protect the answer.
                                }
                            },
                            MAIN_WAIT_MS);
            if (!begun || flight.cancelled) {
                abortBeforeSend(flight, OutcomeStatus.CANCELLED);
                return;
            }
            dispatchStage(player, flight, ProgressNotifier.Stage.THINKING);

            AtomicReference<LivePlayerData> liveHolder = new AtomicReference<>();
            AtomicBoolean captureFailed = new AtomicBoolean(false);
            InFlight capturedFlight = flight;
            boolean captureRan =
                    runOnMainAndWait(
                            () -> {
                                Player currentPlayer = capturedFlight.player;
                                if (!gateFor(capturedFlight, false)
                                        .canDisplay(currentPlayer, capturedFlight.requestId)) {
                                    captureFailed.set(true);
                                    return;
                                }
                                try {
                                    liveHolder.set(
                                            dataProvider()
                                                    .capture(
                                                            currentPlayer,
                                                            capturedFlight.loginGeneration,
                                                            wallNowMs()));
                                } catch (Throwable ex) {
                                    captureFailed.set(true);
                                }
                            },
                            MAIN_WAIT_MS);
            if (!captureRan || captureFailed.get() || liveHolder.get() == null) {
                abortBeforeSend(
                        flight, flight.cancelled ? OutcomeStatus.CANCELLED : OutcomeStatus.FAILED);
                return;
            }
            dispatchStage(player, flight, ProgressNotifier.Stage.INVESTIGATING);

            PlayerDataSnapshot snapshot;
            List<StoredMessage> recent = List.of();
            List<StoredMessage> related = List.of();
            String personaText = "";
            List<KnowledgeDoc> knowledgeDocs = List.of();
            try {
                Set<ConsentPolicy.Category> needed = neededCategoriesFor(question);
                if (scope == ConsentPolicy.Scope.LOCAL_VERIFIED) {
                    snapshot =
                            dataProvider().collect(playerId, liveHolder.get(), dayKey, needed);
                    int recentLimit = history().recentContextMessages();
                    int relatedLimit = history().relatedContextMessages();
                    List<StoredMessage> recentRows =
                            awaitFuture(
                                    historyProvider()
                                            .recent(playerId, recentLimit, flight.historyGeneration),
                                    STORE_TIMEOUT_MS);
                    if (recentRows != null) {
                        recent = recentRows;
                    }
                    if (relatedLimit > 0) {
                        List<StoredMessage> relatedRows =
                                awaitFuture(
                                        historyProvider()
                                                .related(
                                                        playerId,
                                                        question,
                                                        relatedLimit,
                                                        flight.historyGeneration),
                                        STORE_TIMEOUT_MS);
                        if (relatedRows != null) {
                            related = relatedRows;
                        }
                    }
                    Optional<String> persona = awaitFuture(personaStore().get(playerId), STORE_TIMEOUT_MS);
                    if (persona != null && persona.isPresent() && !persona.get().isBlank()) {
                        personaText = persona.get();
                        flight.customPersona = true;
                    } else {
                        personaText = defaultPersonaText(cfg);
                    }
                } else {
                    Set<ConsentPolicy.Category> effective =
                            intersectCategories(needed, detail.categories());
                    snapshot =
                            effective.isEmpty()
                                    ? PlayerDataSnapshot.empty(dayKey, wallNowMs())
                                    : dataProvider()
                                            .collect(playerId, liveHolder.get(), dayKey, effective);
                }
                if (snapshot == null) {
                    snapshot = PlayerDataSnapshot.empty(dayKey, wallNowMs());
                }
                try {
                    List<KnowledgeDoc> found =
                            knowledgeProvider().search(question, ChatPromptBuilder.MAX_KNOWLEDGE_DOCS);
                    knowledgeDocs = found == null ? List.of() : found;
                } catch (RuntimeException ignored) {
                    knowledgeDocs = List.of();
                }
            } catch (Throwable collectError) {
                abortBeforeSend(
                        flight, flight.cancelled ? OutcomeStatus.CANCELLED : OutcomeStatus.FAILED);
                return;
            }
            if (flight.cancelled
                    || safeCurrentHistoryGeneration(playerId) != flight.historyGeneration) {
                abortBeforeSend(flight, OutcomeStatus.CANCELLED);
                return;
            }

            List<ChatAiClient.Message> messages;
            Set<ConsentPolicy.Category> promptApproved =
                    scope == ConsentPolicy.Scope.EXTERNAL ? detail.categories() : Set.of();
            Set<ConsentPolicy.Category> promptNeeded = neededCategoriesFor(question);
            try {
                messages =
                        promptProvider()
                                .build(
                                        new ChatPromptBuilder.PromptInput(
                                                question, personaText, recent, related, snapshot, knowledgeDocs),
                                        scope,
                                        promptApproved,
                                        promptNeeded);
            } catch (Throwable promptError) {
                abortBeforeSend(
                        flight, flight.cancelled ? OutcomeStatus.CANCELLED : OutcomeStatus.FAILED);
                return;
            }
            if (messages == null || messages.isEmpty()) {
                abortBeforeSend(flight, OutcomeStatus.FAILED);
                return;
            }
            dispatchStage(player, flight, ProgressNotifier.Stage.COMPOSING);

            BudgetLedger.Estimate estimate;
            try {
                estimate = budgetStore().estimate(cfg, flight.provider, textsOf(messages));
            } catch (Throwable estimateError) {
                estimate = null;
            }
            if (estimate == null
                    || estimate.inputTokensUpperBound() <= 0
                    || estimate.outputTokensUpperBound() <= 0) {
                abortBeforeSend(flight, OutcomeStatus.FAILED);
                return;
            }
            Optional<BudgetLedger.Reservation> reservation;
            try {
                reservation =
                        awaitFuture(
                                budgetStore().reserve(accepted, estimate), STORE_TIMEOUT_MS);
            } catch (Throwable reserveError) {
                reservation = Optional.empty();
            }
            if (reservation == null || reservation.isEmpty()) {
                abortBeforeSend(flight, OutcomeStatus.FAILED);
                return;
            }
            flight.budgetReserved = true;

            boolean marked;
            try {
                marked =
                        Boolean.TRUE.equals(
                                awaitFuture(
                                        requestStore().markSent(flight.requestIdText, playerId),
                                        STORE_TIMEOUT_MS));
            } catch (Throwable markError) {
                marked = false;
            }
            if (!marked) {
                abortBeforeSend(flight, OutcomeStatus.FAILED);
                return;
            }
            flight.sentPersisted = true;

            // Serialized handoff boundary (patrol B-2): the final recheck, the remaining-time
            // check and the non-blocking send start (obtaining the client future) all happen
            // inside the same synchronized section that cancellation paths serialize on, so a
            // revoke/clear/reload either wins before the send starts or is a post-send cancel.
            // Waiting for the HTTP result stays outside the lock.
            boolean handedOff;
            CompletableFuture<ChatAiClient.ChatResult> clientFuture = null;
            long handoffRemainingMs = 0L;
            Throwable handoffFailure = null;
            synchronized (handoffLock) {
                if (canHandOffLocked(flight) && remainingMillis(flight) > 0L) {
                    handedOff = true;
                    flight.handedOff = true;
                    handoffRemainingMs = remainingMillis(flight);
                    try {
                        clientFuture = completionClient().completeAsync(messages);
                        if (clientFuture == null) {
                            handoffFailure =
                                    new IllegalStateException("completion client returned no future");
                        }
                    } catch (Throwable syncFailure) {
                        // Synchronous failure during send start: whether anything was sent is
                        // unknown, so this is settled as billing-unknown below (never released).
                        handoffFailure = syncFailure;
                    }
                } else {
                    handedOff = false;
                }
            }
            if (!handedOff) {
                abortBeforeSend(
                        flight, flight.cancelled ? OutcomeStatus.CANCELLED : OutcomeStatus.FAILED);
                return;
            }
            if (handoffFailure != null) {
                finishBillingUnknown(flight);
                return;
            }

            ChatAiClient.ChatResult result;
            try {
                result = clientFuture.get(handoffRemainingMs, TimeUnit.MILLISECONDS);
            } catch (Throwable awaitFailure) {
                if (awaitFailure instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                finishBillingUnknown(flight);
                return;
            }
            if (result == null) {
                finishBillingUnknown(flight);
                return;
            }
            if (result.status() == ChatAiClient.Status.SUCCESS) {
                handleSuccess(flight, accepted, result);
            } else if (result.status() == ChatAiClient.Status.FAILURE_NOT_BILLED) {
                finishFailureAfterSend(
                        flight,
                        true,
                        flight.cancelled ? OutcomeStatus.CANCELLED : OutcomeStatus.FAILED);
            } else {
                finishFailureAfterSend(
                        flight,
                        false,
                        flight.cancelled ? OutcomeStatus.CANCELLED : OutcomeStatus.UNKNOWN_PENDING);
            }
        } catch (Throwable unexpected) {
            try {
                if (flight != null && flight.handedOff && !flight.settled.get()) {
                    finishBillingUnknown(flight);
                } else if (flight != null) {
                    abortBeforeSend(flight, OutcomeStatus.FAILED);
                } else {
                    outcome.complete(new AskOutcome(OutcomeStatus.FAILED, "", ""));
                }
            } catch (Throwable ignored) {
                outcome.complete(new AskOutcome(OutcomeStatus.FAILED, "", ""));
            }
        }
    }

    private ConsentDetail loadValidConsent(
            UUID playerId, ConsentPolicy.Scope scope, ChatAiConfig cfg) {
        ConsentService service = consentService;
        if (service == null) {
            return null;
        }
        ConsentPolicy factory = new ConsentPolicy(cfg);
        List<ConsentPolicy.Policy> candidates = new ArrayList<>();
        candidates.add(factory.policyFor(scope, Set.of()));
        for (ConsentPolicy.Policy candidate : candidates) {
            try {
                CompletableFuture<Optional<ConsentService.Status>> refreshed =
                        service.refreshAsync(playerId, candidate);
                if (refreshed != null) {
                    refreshed.get(STORE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                }
            } catch (Throwable ignored) {
                // Refresh failure leaves the cache closed for this player (fail-closed).
            }
        }
        if (!service.hasValidConsentFor(playerId, scope, nowInstant())) {
            return null;
        }
        Optional<ConsentService.Status> status =
                service.currentStatus(playerId, factory.policyFor(scope, Set.of()));
        if (status.isEmpty() || status.get().revoked() || status.get().policy() == null) {
            return null;
        }
        ConsentService.Status stored = status.get();
        if (stored.policy().scope() != scope) {
            return null;
        }
        if (stored.expiresAt() == null || !stored.expiresAt().isAfter(nowInstant())) {
            return null;
        }
        ConsentPolicy.Policy fresh =
                factory.policyFor(scope, stored.policy().approvedCategories());
        if (!Objects.equals(fresh.policyHash(), stored.policy().policyHash())) {
            return null;
        }
        String consentId = stored.consentId() == null ? "" : stored.consentId();
        return new ConsentDetail(consentId, stored.policy().policyHash(), stored.policy().approvedCategories());
    }

    private void issueAndShowGuidance(
            Player player,
            UUID playerId,
            long loginGeneration,
            String configGenerationAtStart,
            long playerEpochAtStart,
            ConsentPolicy.Scope scope,
            ChatAiConfig cfg) {
        ConsentService service = consentService;
        if (service == null) {
            return;
        }
        ConsentPolicy.Policy guidancePolicy = new ConsentPolicy(cfg).policyFor(scope, Set.of());
        ConsentService.Challenge challenge;
        try {
            challenge =
                    service.issueChallenge(
                            playerId, loginGeneration, guidancePolicy, Set.of(), nowInstant());
        } catch (RuntimeException ignored) {
            return;
        }
        runOnMainAndWait(
                () -> {
                    if (isSamePreFlightSession(playerId, loginGeneration, configGenerationAtStart, playerEpochAtStart)
                            && isOnline(player)
                            && hasUsePermission(player)) {
                        displayConsentGuidance(player, challenge);
                    }
                },
                MAIN_WAIT_MS);
    }

    /**
     * Renders consent lines plus the private click buttons for exactly one player (main
     * thread). Package-private: used by the question flow and the category final-confirmation.
     */
    void displayConsentGuidance(Player player, ConsentService.Challenge challenge) {
        if (player == null || challenge == null || challenge.policy() == null) {
            return;
        }
        ConsentPolicy.Policy policy = challenge.policy();
        try {
            for (String line : new ConsentPolicy(config).consentTextLines(policy)) {
                sendChatComponent(player, Component.text("[AI] " + line, NamedTextColor.GRAY));
            }
            ChatAiConfig current = config;
            if (policy.scope() == ConsentPolicy.Scope.EXTERNAL
                    && current != null
                    && current.sarashina() != null
                    && current.sarashina().personalData()) {
                sendChatComponent(
                        player,
                        Component.text(
                                "[AI] 個人データカテゴリを選ぶ場合は /ai consent categories BALANCE,RPG のように入力して最終確認を開けます（既定は全てOFF）。",
                                NamedTextColor.GRAY));
            }
            Component buttons =
                    Component.text("[同意する]", NamedTextColor.GOLD)
                            .clickEvent(
                                    ClickEvent.runCommand(
                                            "/ai consent grant " + challenge.nonce()))
                            .append(Component.text("  "))
                            .append(
                                    Component.text("[拒否]", NamedTextColor.GRAY)
                                            .clickEvent(
                                                    ClickEvent.runCommand(
                                                            "/ai consent deny " + challenge.nonce())))
                            .append(Component.text("  "))
                            .append(
                                    Component.text("[撤回]", NamedTextColor.RED)
                                            .clickEvent(ClickEvent.runCommand("/ai consent revoke")))
                            .append(Component.text("  "))
                            .append(
                                    Component.text("[同意を確認]", NamedTextColor.GRAY)
                                            .clickEvent(ClickEvent.runCommand("/ai consent")));
            sendChatComponent(player, buttons);
        } catch (RuntimeException ignored) {
            // Guidance rendering failure must never break the worker or expose the nonce.
        }
    }

    private void handleSuccess(
            InFlight flight, RequestLedger.AcceptedRequest accepted, ChatAiClient.ChatResult result) {
        String formatted;
        try {
            formatted = answerFormatter == null ? result.content() : answerFormatter.format(result.content());
        } catch (Throwable formatError) {
            formatted = "";
        }
        if (formatted == null || formatted.isBlank()) {
            finishFailureAfterSend(flight, false, OutcomeStatus.UNKNOWN_PENDING);
            return;
        }
        boolean abortedByCancel;
        synchronized (handoffLock) {
            if (flight.cancelled
                    || flight.settled.get()
                    || epochOf(flight.playerId) != flight.playerEpoch) {
                abortedByCancel = true;
            } else {
                flight.commitDecided = true;
                abortedByCancel = false;
            }
        }
        if (abortedByCancel) {
            // Sent and answered, but cancelled before the commit decision: discard the answer
            // entirely (no history, no success count, no display) and settle billing honestly.
            settleBudgetAfterAnswer(flight, result);
            awaitQuiet(requestStore().fail(flight.requestIdText, flight.playerId, false));
            safeProgressCancel(flight.requestId);
            settleFlight(
                    flight,
                    new AskOutcome(OutcomeStatus.CANCELLED, "", flight.requestIdText),
                    false);
            return;
        }
        Boolean committed;
        try {
            committed =
                    awaitFuture(
                            requestStore()
                                    .commitSuccess(
                                            new RequestLedger.CommitSuccess(
                                                    accepted, flight.question, formatted, true)),
                            STORE_TIMEOUT_MS);
        } catch (Throwable commitError) {
            if (commitError instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            committed = null;
        }
        if (committed == null) {
            // Commit outcome unknown: never resend, never reinsert, never show as success.
            awaitQuiet(budgetStore().markUnknownPending(flight.requestIdText));
            displayUnknown(flight);
            settleFlight(
                    flight,
                    new AskOutcome(OutcomeStatus.UNKNOWN_PENDING, "", flight.requestIdText),
                    false);
            return;
        }
        if (!committed) {
            settleBudgetAfterAnswer(flight, result);
            awaitQuiet(requestStore().fail(flight.requestIdText, flight.playerId, false));
            OutcomeStatus status =
                    flight.cancelled ? OutcomeStatus.CANCELLED : OutcomeStatus.FAILED;
            if (status == OutcomeStatus.FAILED) {
                displayFailure(flight);
            } else {
                safeProgressCancel(flight.requestId);
            }
            settleFlight(flight, new AskOutcome(status, "", flight.requestIdText), false);
            return;
        }
        // Durable TX committed (history pair if saved, usage count, request COMMITTED).
        settleBudgetAfterAnswer(flight, result);
        // Effectively-final copies: `formatted` is assigned in both try and catch above, so
        // the display lambda must capture these instead of the local itself (same values).
        final Player displayPlayer = flight.player;
        final InFlight displayFlight = flight;
        final UUID displayRequestId = flight.requestId;
        final String displayAnswer = formatted;
        final boolean displayCustomPersona = flight.customPersona;
        runOnMainAndWait(
                () -> {
                    try {
                        progressNotifier.complete(
                                displayPlayer,
                                displayRequestId,
                                displayAnswer,
                                gateFor(displayFlight, false),
                                displayCustomPersona);
                    } catch (RuntimeException ignored) {
                        // Display failure after a durable commit: the answer stays in history
                        // for the player's own /ai history and is never auto-forwarded.
                    }
                },
                MAIN_WAIT_MS);
        settleFlight(
                flight,
                new AskOutcome(OutcomeStatus.COMPLETED, formatted, flight.requestIdText),
                true);
    }

    private void finishBillingUnknown(InFlight flight) {
        finishFailureAfterSend(flight, false, OutcomeStatus.UNKNOWN_PENDING);
    }

    private void finishFailureAfterSend(InFlight flight, boolean billingProvenNone, OutcomeStatus status) {
        awaitQuiet(requestStore().fail(flight.requestIdText, flight.playerId, billingProvenNone));
        if (flight.budgetReserved) {
            if (billingProvenNone) {
                awaitQuiet(budgetStore().release(flight.requestIdText));
            } else {
                awaitQuiet(budgetStore().markUnknownPending(flight.requestIdText));
            }
        }
        if (status == OutcomeStatus.UNKNOWN_PENDING) {
            displayUnknown(flight);
        } else if (status == OutcomeStatus.FAILED) {
            displayFailure(flight);
        } else {
            safeProgressCancel(flight.requestId);
        }
        settleFlight(flight, new AskOutcome(status, "", flight.requestIdText), false);
    }

    /**
     * Settles a request proven not handed off: no client call happened, so a verifiable zero
     * billing outcome is the only honest settlement. Safe to call exactly-once via settle.
     */
    private void abortBeforeSend(InFlight flight, OutcomeStatus status) {
        if (flight.settled.get()) {
            return;
        }
        try {
            if (flight.sentPersisted) {
                awaitQuiet(requestStore().fail(flight.requestIdText, flight.playerId, true));
            } else {
                awaitQuiet(requestStore().cancelNotSent(flight.requestIdText, flight.playerId));
            }
        } catch (RuntimeException ignored) {
            // Durable best-effort: the in-memory settlement below stays fail-closed.
        }
        if (flight.budgetReserved) {
            awaitQuiet(budgetStore().release(flight.requestIdText));
        }
        if (flight.notifierBegun) {
            runOnMainAndWait(
                    () -> {
                        try {
                            progressNotifier.fail(flight.player, flight.requestId, gateFor(flight, true));
                        } catch (RuntimeException ignoredPlayer) {
                            // Gate inside fail() suppresses stale output.
                        }
                    },
                    MAIN_WAIT_MS);
        } else if (status == OutcomeStatus.FAILED) {
            Player player = flight.player;
            runOnMainAndWait(
                    () -> {
                        if (gateFor(flight, true).canDisplay(player, flight.requestId)) {
                            sendChatString(player, GENERIC_FAILURE);
                        }
                    },
                    MAIN_WAIT_MS);
        }
        settleFlight(flight, new AskOutcome(status, "", flight.requestIdText), false);
    }

    private void settleBudgetAfterAnswer(InFlight flight, ChatAiClient.ChatResult result) {
        if (!flight.budgetReserved) {
            return;
        }
        ChatAiClient.Usage usage = result == null ? null : result.usage();
        if (usage == null || usage.promptTokens() == null || usage.completionTokens() == null) {
            awaitQuiet(budgetStore().markUnknownPending(flight.requestIdText));
            return;
        }
        long input = usage.promptTokens().longValue();
        long output = usage.completionTokens().longValue();
        Optional<Long> cost = computedCostMicros(flight.scope, input, output);
        if (input < 0 || output < 0 || cost.isEmpty()) {
            awaitQuiet(budgetStore().markUnknownPending(flight.requestIdText));
            return;
        }
        Boolean confirmed;
        try {
            confirmed =
                    awaitFuture(
                            budgetStore().confirm(flight.requestIdText, input, output, cost.get()),
                            STORE_TIMEOUT_MS);
        } catch (Throwable confirmError) {
            confirmed = null;
        }
        if (!Boolean.TRUE.equals(confirmed)) {
            awaitQuiet(budgetStore().markUnknownPending(flight.requestIdText));
        }
    }

    private Optional<Long> computedCostMicros(ConsentPolicy.Scope scope, long input, long output) {
        if (scope == ConsentPolicy.Scope.LOCAL_VERIFIED) {
            return Optional.of(0L);
        }
        ChatAiConfig.Budget budget = config == null ? null : config.budget();
        if (budget == null) {
            return Optional.empty();
        }
        try {
            long inputCost = ceilMicros(input, budget.inputCostMicrosPerMtok());
            long outputCost = ceilMicros(output, budget.outputCostMicrosPerMtok());
            return Optional.of(Math.addExact(inputCost, outputCost));
        } catch (ArithmeticException overflow) {
            return Optional.empty();
        }
    }

    private static long ceilMicros(long tokens, long ratePerMtok) {
        if (tokens == 0L || ratePerMtok == 0L) {
            return 0L;
        }
        long multiplied = Math.multiplyExact(tokens, ratePerMtok);
        return Math.addExact(multiplied, 999_999L) / 1_000_000L;
    }

    private void displayFailure(InFlight flight) {
        runOnMainAndWait(
                () -> {
                    try {
                        progressNotifier.fail(flight.player, flight.requestId, gateFor(flight, true));
                    } catch (RuntimeException ignored) {
                        // Terminal display is gated inside ProgressNotifier.
                    }
                },
                MAIN_WAIT_MS);
    }

    private void displayUnknown(InFlight flight) {
        runOnMainAndWait(
                () -> {
                    try {
                        progressNotifier.failUnknown(
                                flight.player, flight.requestId, gateFor(flight, true));
                    } catch (RuntimeException ignored) {
                        // Terminal display is gated inside ProgressNotifier.
                    }
                },
                MAIN_WAIT_MS);
    }

    private boolean settleFlight(InFlight flight, AskOutcome outcome, boolean successCount) {
        if (!flight.settled.compareAndSet(false, true)) {
            return false;
        }
        safeProgressCancel(flight.requestId);
        inFlight.remove(flight.requestId, flight);
        if (flight.rateAcquired && flight.rateSettled.compareAndSet(false, true)) {
            try {
                ChatRateLimiter limiter = rateLimiter;
                if (limiter != null) {
                    limiter.complete(flight.playerId, flight.dayKey, successCount);
                }
            } catch (RuntimeException ignored) {
                // Limiter settlement failure must not resurrect the request.
            }
        }
        flight.outcome.complete(outcome);
        return true;
    }

    private boolean canHandOffLocked(InFlight flight) {
        if (flight.cancelled || flight.settled.get() || !running.get()) {
            return false;
        }
        if (!Objects.equals(configGeneration, flight.configGeneration)) {
            return false;
        }
        if (loginGenerationOf(flight.playerId) != flight.loginGeneration) {
            return false;
        }
        if (epochOf(flight.playerId) != flight.playerEpoch) {
            return false;
        }
        long historyGeneration;
        try {
            historyGeneration = historyProvider().currentGeneration(flight.playerId);
        } catch (RuntimeException ex) {
            return false;
        }
        if (historyGeneration != flight.historyGeneration) {
            return false;
        }
        if (nanoNow() > flight.deadlineNanos) {
            return false;
        }
        if (consentService == null
                || !consentService.hasValidConsentFor(flight.playerId, flight.scope, nowInstant())) {
            return false;
        }
        Player player = flight.player;
        if (!isOnline(player) || !hasUsePermission(player)) {
            return false;
        }
        return true;
    }

    // ---- Cancellation / display gate ----

    /** Cancels one in-flight request (timeout, clear, revoke, reload, disable). */
    public void cancelRequest(UUID playerId, UUID requestId) {
        if (requestId == null) {
            return;
        }
        InFlight flight = inFlight.get(requestId);
        if (flight == null) {
            return;
        }
        if (playerId != null && !playerId.equals(flight.playerId)) {
            return;
        }
        synchronized (handoffLock) {
            if (!flight.settled.get()) {
                flight.cancelled = true;
                if (flight.cancelReason == null) {
                    flight.cancelReason = CancelReason.MANUAL;
                }
            }
        }
        safeProgressCancel(requestId);
    }

    /**
     * Invalidates every in-flight request of a player (disconnect, clear, revoke). The
     * closure epoch advances first and synchronously (patrol A-4), so flows that have not
     * registered a flight yet — still queued, awaiting consent/history reloads — are closed
     * by the epoch gates as well, not only registered flights.
     */
    public void invalidatePlayer(UUID playerId) {
        if (playerId == null) {
            return;
        }
        advancePlayerEpoch(playerId);
        synchronized (handoffLock) {
            for (InFlight flight : inFlight.values()) {
                if (playerId.equals(flight.playerId) && !flight.settled.get()) {
                    flight.cancelled = true;
                    if (flight.cancelReason == null) {
                        flight.cancelReason = CancelReason.CLEAR_OR_REVOKE;
                    }
                }
            }
        }
        safeProgressCancelPlayer(playerId);
    }

    /** Display recheck used before every chat/bar send for a settled request. */
    public boolean canDisplay(Player player, String requestId) {
        if (player == null || requestId == null) {
            return false;
        }
        UUID parsed;
        try {
            parsed = UUID.fromString(requestId);
        } catch (IllegalArgumentException ex) {
            return false;
        }
        InFlight flight = inFlight.get(parsed);
        if (flight == null) {
            return false;
        }
        return gateFor(flight, false).canDisplay(player, parsed);
    }

    private ProgressNotifier.DisplayGate gateFor(InFlight flight, boolean terminalNotice) {
        return (player, requestId) -> {
            if (player == null || requestId == null || !requestId.equals(flight.requestId)) {
                return false;
            }
            if (flight.cancelled || flight.settled.get() || !running.get()) {
                return false;
            }
            if (!Objects.equals(configGeneration, flight.configGeneration)) {
                return false;
            }
            if (!flight.playerId.equals(safePlayerId(player))) {
                return false;
            }
            if (loginGenerationOf(flight.playerId) != flight.loginGeneration) {
                return false;
            }
            if (epochOf(flight.playerId) != flight.playerEpoch) {
                return false;
            }
            long historyGeneration;
            try {
                historyGeneration = historyProvider().currentGeneration(flight.playerId);
            } catch (RuntimeException ex) {
                return false;
            }
            if (historyGeneration != flight.historyGeneration) {
                return false;
            }
            if (!isOnline(player) || !hasUsePermission(player)) {
                return false;
            }
            if (consentService == null
                    || !consentService.hasValidConsentFor(flight.playerId, flight.scope, nowInstant())) {
                return false;
            }
            if (!terminalNotice && nanoNow() > flight.deadlineNanos) {
                return false;
            }
            return true;
        };
    }

    // ---- Command-facing operations (additions) ----

    /** Package-private async runner for command-side durable work (off-main). */
    CompletableFuture<Void> runAsync(Runnable task) {
        CompletableFuture<Void> future = new CompletableFuture<>();
        if (task == null) {
            future.complete(null);
            return future;
        }
        try {
            asyncExecutor()
                    .execute(
                            () -> {
                                try {
                                    task.run();
                                    future.complete(null);
                                } catch (Throwable ex) {
                                    future.completeExceptionally(ex);
                                }
                            });
        } catch (Throwable rejected) {
            future.completeExceptionally(rejected);
        }
        return future;
    }

    /** Package-private main-thread dispatch for command replies. */
    void dispatchMain(Runnable task) {
        if (task == null) {
            return;
        }
        runOnMain(task);
    }

    /** Wall-clock instant from the configured clock (package-private, for command replies). */
    Instant currentInstant() {
        return nowInstant();
    }

    /** Current scope for the configured route (package-private, for command guidance). */
    ConsentPolicy.Scope currentScope() {
        return scopeFor(config);
    }

    /**
     * Issues a consent challenge for an explicit category selection (external final
     * confirmation). Returns empty when no route/player is available.
     */
    public Optional<ConsentService.Challenge> prepareConsentChallenge(
            Player player, Set<ConsentPolicy.Category> selectedCategories) {
        if (player == null || consentService == null) {
            return Optional.empty();
        }
        UUID playerId = safePlayerId(player);
        if (playerId == null) {
            return Optional.empty();
        }
        long loginGeneration = loginGenerations.getOrDefault(playerId, -1L);
        if (loginGeneration < 0) {
            return Optional.empty();
        }
        ChatAiConfig current = config;
        if (current == null) {
            return Optional.empty();
        }
        ConsentPolicy.Scope scope = scopeFor(current);
        ConsentPolicy.Policy policy =
                new ConsentPolicy(current)
                        .policyFor(
                                scope,
                                selectedCategories == null ? Set.of() : selectedCategories);
        try {
            return Optional.of(
                    consentService.issueChallenge(
                            playerId, loginGeneration, policy, policy.approvedCategories(), nowInstant()));
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    /** Grants consent by issued nonce.Off-main only (durable write); see ConsentService. */
    public boolean grantConsentByNonce(Player player, String nonce) {
        if (player == null || consentService == null || nonce == null || nonce.isBlank()) {
            return false;
        }
        UUID playerId = safePlayerId(player);
        if (playerId == null) {
            return false;
        }
        long loginGeneration = loginGenerationOf(playerId);
        if (loginGeneration < 0) {
            return false;
        }
        return consentService.grantIssued(playerId, loginGeneration, nonce, nowInstant());
    }

    /** Denies the guidance bound to a nonce. Off-main safe (in-memory only). */
    public boolean denyConsentByNonce(Player player, String nonce) {
        if (player == null || consentService == null || nonce == null || nonce.isBlank()) {
            return false;
        }
        UUID playerId = safePlayerId(player);
        if (playerId == null) {
            return false;
        }
        long loginGeneration = loginGenerationOf(playerId);
        if (loginGeneration < 0) {
            return false;
        }
        return consentService.deny(playerId, loginGeneration, nonce, nowInstant());
    }

    /**
     * Identity-only consent revocation. The caller closes in-flight requests on the main
     * thread first; this method performs the durable revocation and must run off-main.
     */
    public boolean revokeConsent(Player player) {
        if (player == null || consentService == null) {
            return false;
        }
        UUID playerId = safePlayerId(player);
        if (playerId == null) {
            return false;
        }
        return consentService.revokeAll(playerId, nowInstant());
    }

    /** Refreshes and returns the cached consent status for display (async). */
    public CompletableFuture<Optional<ConsentService.Status>> consentStatusFor(UUID playerId) {
        if (playerId == null || consentService == null) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        ChatAiConfig current = config == null ? ChatAiConfig.defaults() : config;
        ConsentPolicy factory = new ConsentPolicy(current);
        ConsentPolicy.Policy candidate = factory.policyFor(scopeFor(current), Set.of());
        try {
            CompletableFuture<Optional<ConsentService.Status>> refreshed =
                    consentService.refreshAsync(playerId, candidate);
            if (refreshed == null) {
                return CompletableFuture.completedFuture(
                        consentService.currentStatus(playerId, candidate));
            }
            return refreshed.thenApply(
                    ignored -> consentService.currentStatus(playerId, candidate));
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(consentService.currentStatus(playerId, candidate));
        }
    }

    public long currentHistoryGeneration(UUID playerId) {
        return safeCurrentHistoryGeneration(playerId);
    }

    /** Refreshes the durable history generation into memory (addition). */
    public CompletableFuture<Long> reloadHistoryGeneration(UUID playerId) {
        if (playerId == null) {
            return CompletableFuture.completedFuture(-1L);
        }
        try {
            CompletableFuture<Long> future = historyProvider().reloadGeneration(playerId);
            if (future == null) {
                return CompletableFuture.completedFuture(safeCurrentHistoryGeneration(playerId));
            }
            return future;
        } catch (RuntimeException ex) {
            return CompletableFuture.failedFuture(ex);
        }
    }

    public CompletableFuture<List<StoredMessage>> historyForDisplay(UUID playerId, int turns) {
        if (playerId == null) {
            return CompletableFuture.completedFuture(List.of());
        }
        // Reload first: the in-memory generation is 0 until first load after a restart, and
        // the store re-reads the durable row, so a stale expected generation would hide all
        // committed history on the first view.
        return reloadHistoryGeneration(playerId)
                .thenCompose(
                        generation ->
                                historyForDisplay(
                                        playerId, turns, generation == null ? 0L : generation.longValue()));
    }

    /** Display fetch against an explicitly captured generation (package-private). */
    CompletableFuture<List<StoredMessage>> historyForDisplay(
            UUID playerId, int turns, long expectedGeneration) {
        if (playerId == null) {
            return CompletableFuture.completedFuture(List.of());
        }
        try {
            CompletableFuture<List<StoredMessage>> future =
                    historyProvider().forDisplay(playerId, turns, expectedGeneration);
            return future == null ? CompletableFuture.completedFuture(List.of()) : future;
        } catch (RuntimeException ex) {
            return CompletableFuture.failedFuture(ex);
        }
    }

    /**
     * Deletes the player's local history durably. In-flight requests are closed synchronously
     * by this call first; {@code true} is reported only after the durable commit and the
     * generation reload.
     */
    public CompletableFuture<Boolean> clearHistory(UUID playerId) {
        if (playerId == null) {
            return CompletableFuture.completedFuture(false);
        }
        invalidatePlayer(playerId);
        CompletableFuture<Boolean> cleared;
        try {
            cleared = historyProvider().clear(playerId);
        } catch (RuntimeException ex) {
            return CompletableFuture.failedFuture(ex);
        }
        if (cleared == null) {
            return CompletableFuture.completedFuture(false);
        }
        return cleared.thenCompose(
                ok -> {
                    if (!Boolean.TRUE.equals(ok)) {
                        return CompletableFuture.completedFuture(false);
                    }
                    try {
                        CompletableFuture<Long> reloaded = historyProvider().reloadGeneration(playerId);
                        if (reloaded == null) {
                            return CompletableFuture.completedFuture(true);
                        }
                        return reloaded.handle((generation, error) -> true);
                    } catch (RuntimeException reloadError) {
                        return CompletableFuture.completedFuture(true);
                    }
                });
    }

    /** Adopted knowledge docs through the configured provider seam (addition). */
    public List<KnowledgeDoc> knowledgeDocs() {
        try {
            List<KnowledgeDoc> docs = knowledgeProvider().docs();
            return docs == null ? List.of() : docs;
        } catch (RuntimeException ex) {
            return List.of();
        }
    }

    public Optional<KnowledgeDoc> knowledgeByNumber(int number) {
        try {
            Optional<KnowledgeDoc> doc = knowledgeProvider().byNumber(number);
            return doc == null ? Optional.empty() : doc;
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    public List<KnowledgeDoc> searchKnowledge(String query, int limit) {
        try {
            List<KnowledgeDoc> docs = knowledgeProvider().search(query, limit);
            return docs == null ? List.of() : docs;
        } catch (RuntimeException ex) {
            return List.of();
        }
    }

    public int knowledgeSize() {
        try {
            return knowledgeProvider().size();
        } catch (RuntimeException ex) {
            return 0;
        }
    }

    public String knowledgeVersion() {
        try {
            String version = knowledgeProvider().adoptedVersion();
            return version == null ? "" : version;
        } catch (RuntimeException ex) {
            return "";
        }
    }

    public CompletableFuture<Optional<String>> personaOf(UUID playerId) {
        if (playerId == null) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        try {
            CompletableFuture<Optional<String>> future = personaStore().get(playerId);
            return future == null ? CompletableFuture.completedFuture(Optional.empty()) : future;
        } catch (RuntimeException ex) {
            return CompletableFuture.failedFuture(ex);
        }
    }

    public CompletableFuture<Void> savePersona(UUID playerId, String personaText) {
        if (playerId == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("playerId"));
        }
        try {
            CompletableFuture<Void> future =
                    personaStore().save(playerId, personaText == null ? "" : personaText, wallNowMs());
            return future == null ? CompletableFuture.completedFuture(null) : future;
        } catch (RuntimeException ex) {
            return CompletableFuture.failedFuture(ex);
        }
    }

    public CompletableFuture<Void> resetPersona(UUID playerId) {
        if (playerId == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("playerId"));
        }
        try {
            CompletableFuture<Void> future = personaStore().reset(playerId);
            return future == null ? CompletableFuture.completedFuture(null) : future;
        } catch (RuntimeException ex) {
            return CompletableFuture.failedFuture(ex);
        }
    }

    // ---- Routing / topic helpers ----

    private boolean routeReady(ConsentPolicy.Scope scope, ChatAiConfig cfg) {
        if (cfg == null || !cfg.enabled()) {
            return false;
        }
        try {
            if (scope == ConsentPolicy.Scope.LOCAL_VERIFIED) {
                return cfg.local() != null
                        && cfg.local().allowVerifiedLocal()
                        && budgetStore().ready(scope, cfg);
            }
            return cfg.sarashina() != null
                    && cfg.sarashina().externalEnabled()
                    && budgetStore().ready(scope, cfg);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    static ConsentPolicy.Scope scopeFor(ChatAiConfig cfg) {
        return cfg != null && cfg.provider() == ChatAiConfig.Provider.SARASHINA
                ? ConsentPolicy.Scope.EXTERNAL
                : ConsentPolicy.Scope.LOCAL_VERIFIED;
    }

    private static String providerFor(ConsentPolicy.Scope scope, ChatAiConfig cfg) {
        if (scope == ConsentPolicy.Scope.EXTERNAL) {
            return ChatAiConfig.Provider.SARASHINA.configValue();
        }
        return ChatAiConfig.Provider.LOCAL.configValue();
    }

    /** Minimal topic mapping: only categories the question plausibly needs (package-private). */
    static Set<ConsentPolicy.Category> neededCategoriesFor(String question) {
        EnumSet<ConsentPolicy.Category> needed = EnumSet.noneOf(ConsentPolicy.Category.class);
        if (question == null || question.isBlank()) {
            return Set.of();
        }
        String text = question.toLowerCase(Locale.ROOT);
        if (containsAny(text, "お金", "所持金", "残高", "コイン", "おかね", "balance")) {
            needed.add(ConsentPolicy.Category.BALANCE);
        }
        if (containsAny(text, "生活職")) {
            needed.add(ConsentPolicy.Category.LIFE_JOBS);
        }
        if (containsAny(text, "クエスト", "デイリー", "依頼")) {
            needed.add(ConsentPolicy.Category.LIFE_QUESTS);
        }
        if (containsAny(text, "戦闘職", "戦闘", "ハンター", "ジョブxp")) {
            needed.add(ConsentPolicy.Category.COMBAT);
        }
        if (containsAny(text, "jobs", "ジョブズ", "職業", "ハンター")) {
            needed.add(ConsentPolicy.Category.JOBS);
        }
        if (containsAny(text, "レベル")) {
            needed.add(ConsentPolicy.Category.LIFE_JOBS);
            needed.add(ConsentPolicy.Category.JOBS);
        }
        if (containsAny(text, "生活職")) {
            needed.add(ConsentPolicy.Category.LIFE_JOBS);
        }
        if (containsAny(text, "rpg", "生涯経験", "攻撃ツリー", "スキルポイント")) {
            needed.add(ConsentPolicy.Category.RPG);
        }
        if (containsAny(text, "進捗", "アチーブメント", "実績")) {
            needed.add(ConsentPolicy.Category.ADVANCEMENTS);
        }
        if (containsAny(text, "釣り", "魚図鑑")) {
            needed.add(ConsentPolicy.Category.FISHING);
        }
        if (containsAny(text, "料理", "シェフ")) {
            needed.add(ConsentPolicy.Category.COOKING);
        }
        if (containsAny(text, "レイド")) {
            needed.add(ConsentPolicy.Category.RAID);
        }
        if (containsAny(text, "ハント", "残滓")) {
            needed.add(ConsentPolicy.Category.HUNT);
        }
        if (containsAny(text, "装備", "持ち物", "インベントリ", "アイテム", "持っている物")) {
            needed.add(ConsentPolicy.Category.INVENTORY);
        }
        return needed.isEmpty() ? Set.of() : Set.copyOf(needed);
    }

    private static boolean containsAny(String text, String... keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private static Set<ConsentPolicy.Category> intersectCategories(
            Set<ConsentPolicy.Category> needed, Set<ConsentPolicy.Category> approved) {
        if (needed == null || needed.isEmpty() || approved == null || approved.isEmpty()) {
            return Set.of();
        }
        EnumSet<ConsentPolicy.Category> result = EnumSet.noneOf(ConsentPolicy.Category.class);
        for (ConsentPolicy.Category category : needed) {
            if (approved.contains(category)) {
                result.add(category);
            }
        }
        return result.isEmpty() ? Set.of() : Set.copyOf(result);
    }

    private static List<String> textsOf(List<ChatAiClient.Message> messages) {
        List<String> texts = new ArrayList<>(messages.size());
        for (ChatAiClient.Message message : messages) {
            texts.add(message == null || message.content() == null ? "" : message.content());
        }
        return texts;
    }

    // ---- Threading / time helpers ----

    private Executor asyncExecutor() {
        return hooks.asyncExecutor;
    }

    private long nanoNow() {
        try {
            return hooks.nanoTicker.getAsLong();
        } catch (RuntimeException ex) {
            return System.nanoTime();
        }
    }

    private long wallNowMs() {
        try {
            return hooks.wallClockMs.getAsLong();
        } catch (RuntimeException ex) {
            return System.currentTimeMillis();
        }
    }

    private Instant nowInstant() {
        return Instant.ofEpochMilli(wallNowMs());
    }

    private long remainingMillis(InFlight flight) {
        long remainingNanos = flight.deadlineNanos - nanoNow();
        if (remainingNanos <= 0L) {
            return 0L;
        }
        return Math.max(1L, remainingNanos / 1_000_000L);
    }

    private void runOnMain(Runnable task) {
        try {
            hooks.mainDispatcher.execute(
                    () -> {
                        try {
                            task.run();
                        } catch (Throwable ignored) {
                            // Main-thread display helpers must never throw into schedulers.
                        }
                    });
        } catch (Throwable dispatchError) {
            try {
                task.run();
            } catch (Throwable ignored) {
                // Last-resort inline attempt already failed; stay silent and closed.
            }
        }
    }

    private boolean runOnMainAndWait(Runnable task, long timeoutMs) {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        Runnable wrapped =
                () -> {
                    try {
                        task.run();
                    } catch (Throwable ex) {
                        error.set(ex);
                    } finally {
                        done.countDown();
                    }
                };
        runOnMain(wrapped);
        try {
            boolean finished = done.await(timeoutMs, TimeUnit.MILLISECONDS);
            return finished && error.get() == null;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static <T> T awaitFuture(CompletableFuture<T> future, long timeoutMs)
            throws Exception {
        if (future == null) {
            throw new IllegalStateException("store returned no future");
        }
        return future.get(Math.max(1L, timeoutMs), TimeUnit.MILLISECONDS);
    }

    private static void awaitQuiet(CompletableFuture<?> future) {
        if (future == null) {
            return;
        }
        try {
            future.get(STORE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Throwable ignored) {
            // Best-effort durable settlement: callers already classified the outcome.
        }
    }

    private void dispatchStage(Player player, InFlight flight, ProgressNotifier.Stage stage) {
        runOnMain(
                () -> {
                    try {
                        progressNotifier.stage(player, flight.requestId, stage, gateFor(flight, false));
                    } catch (RuntimeException ignored) {
                        // Stage display never blocks or fails the flow.
                    }
                });
    }

    private void safeProgressCancel(UUID requestId) {
        try {
            if (progressNotifier != null) {
                progressNotifier.cancel(requestId);
            }
        } catch (RuntimeException ignored) {
            // Cancellation cleanup is best-effort.
        }
    }

    private void safeProgressCancelPlayer(UUID playerId) {
        try {
            if (progressNotifier != null) {
                progressNotifier.cancelPlayer(playerId);
            }
        } catch (RuntimeException ignored) {
            // Cancellation cleanup is best-effort.
        }
    }

    // ---- Player / message helpers ----

    private static UUID safePlayerId(Player player) {
        if (player == null) {
            return null;
        }
        try {
            return player.getUniqueId();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static boolean isOnline(Player player) {
        if (player == null) {
            return false;
        }
        try {
            return player.isOnline();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static boolean hasUsePermission(Player player) {
        if (player == null) {
            return false;
        }
        try {
            return player.hasPermission(PERM_USE);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private void sendDirectMessage(Player player, String text) {
        runOnMain(
                () -> {
                    if (isOnline(player)) {
                        sendChatString(player, text);
                    }
                });
    }

    private void sendDisabledIfSameSession(
            Player player,
            UUID playerId,
            long loginGeneration,
            String expectedConfigGeneration,
            long playerEpoch) {
        if (!isSamePreFlightSession(playerId, loginGeneration, expectedConfigGeneration, playerEpoch)) {
            return;
        }
        sendDirectMessage(player, DISABLED_TEXT);
    }

    private void sendRateRejection(
            Player player,
            ChatRateLimiter.AcquireResult result,
            ChatRateLimiter limiter,
            UUID playerId,
            String dayKey) {
        String message =
                switch (result) {
                    case COOLDOWN -> {
                        long remainingMs = 0L;
                        try {
                            if (limiter != null) {
                                remainingMs = limiter.cooldownRemainingMillis(playerId);
                            }
                        } catch (RuntimeException ignored) {
                            remainingMs = 0L;
                        }
                        long seconds = Math.max(1L, (remainingMs + 999L) / 1000L);
                        yield "[AI] 少し待ってください。あと " + seconds + " 秒で質問できます。";
                    }
                    case DAILY_LIMIT ->
                            "[AI] 本日の利用上限（"
                                    + limits().dailyLimit()
                                    + " 回）に達しました。東京 02:00 にリセットされます。";
                    case PERSONAL_IN_FLIGHT ->
                            "[AI] 前の質問に回答を作成中です。回答が届いてから次の質問をしてください。";
                    case GLOBAL_LIMIT ->
                            "[AI] ただいま AI が混み合っています。少し待ってからもう一度お試しください。";
                    case ACCEPTED -> GENERIC_FAILURE;
                };
        runOnMain(
                () -> {
                    if (isOnline(player)) {
                        sendChatString(player, message);
                    }
                });
        if (dayKey == null) {
            LOG.log(Level.FINE, "rate rejection without day key");
        }
    }

    private static void sendChatString(Player player, String text) {
        try {
            player.sendMessage(text);
        } catch (RuntimeException ignored) {
            // Vanished connection: display gate already handled staleness.
        }
    }

    private static void sendChatComponent(Player player, Component component) {
        try {
            player.sendMessage(component);
        } catch (RuntimeException ignored) {
            // Vanished connection: display gate already handled staleness.
        }
    }

    private boolean isSamePreFlightSession(
            UUID playerId,
            long loginGeneration,
            String expectedConfigGeneration,
            long playerEpochAtStart) {
        if (playerId == null || !running.get()) {
            return false;
        }
        if (!Objects.equals(configGeneration, expectedConfigGeneration)) {
            return false;
        }
        if (loginGenerationOf(playerId) != loginGeneration) {
            return false;
        }
        // Closure epoch (patrol A-4): any revoke/clear/quit/reload/stop since acceptance
        // closes this pre-flight flow even before a flight record exists.
        return epochOf(playerId) == playerEpochAtStart;
    }

    private long safeCurrentHistoryGeneration(UUID playerId) {
        try {
            return historyProvider().currentGeneration(playerId);
        } catch (RuntimeException ex) {
            return 0L;
        }
    }

    private String safeDayKey(long epochMs) {
        try {
            String key = ChatRateLimiter.dayKeyTokyo(epochMs);
            if (key != null && !key.isBlank()) {
                return key;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Fall through to the identical Tokyo 02:00 computation below.
        }
        return Instant.ofEpochMilli(epochMs)
                .atZone(ZoneId.of("Asia/Tokyo"))
                .minusHours(2)
                .toLocalDate()
                .toString();
    }

    private void bumpConfigGenerationLocked() {
        long next = configSequence.incrementAndGet();
        configGeneration = "cfg-" + next;
    }

    /** Durable daily limit passed to the ledger reserve TX (patrol B-3/A-2). */
    private static int dailyLimitFor(ChatAiConfig cfg) {
        ChatAiConfig.Limits limits = cfg == null ? null : cfg.limits();
        return limits == null ? 50 : Math.max(1, limits.dailyLimit());
    }

    /**
     * Detects the ledger's durable daily-limit refusal anywhere in the cause chain
     * (direct exception, or wrapped by future/execution/completion plumbing).
     */
    private static boolean isDailyLimitExceeded(Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < 12; depth++) {
            if (current instanceof RequestLedger.DailyLimitExceededException) {
                return true;
            }
            if ("DailyLimitExceededException".equals(current.getClass().getSimpleName())) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private ChatAiConfig.Limits limits() {
        ChatAiConfig current = config;
        if (current == null || current.limits() == null) {
            return ChatAiConfig.defaults().limits();
        }
        return current.limits();
    }

    private ChatAiConfig.Request request() {
        ChatAiConfig current = config;
        if (current == null || current.request() == null) {
            return ChatAiConfig.defaults().request();
        }
        return current.request();
    }

    private ChatAiConfig.History history() {
        ChatAiConfig current = config;
        if (current == null || current.history() == null) {
            return ChatAiConfig.defaults().history();
        }
        return current.history();
    }

    private static String defaultPersonaText(ChatAiConfig cfg) {
        if (cfg != null && cfg.persona() != null && cfg.persona().defaultText() != null) {
            return cfg.persona().defaultText();
        }
        return ChatAiConfig.DEFAULT_PERSONA_TEXT;
    }

    // ---- Seam resolution / production adapters ----

    private CompletionClient completionClient() {
        if (hooks.completionClient != null) {
            return hooks.completionClient;
        }
        return messages -> {
            ChatAiClient current = client;
            if (current == null) {
                return CompletableFuture.completedFuture(
                        ChatAiClient.ChatResult.notBilledFailure("client_unavailable"));
            }
            return current.completeAsync(messages);
        };
    }

    private RequestStoreLike requestStore() {
        if (hooks.requestStore != null) {
            return hooks.requestStore;
        }
        RequestStoreLike existing = defaultRequestStore;
        if (existing != null) {
            return existing;
        }
        RequestStoreLike created = new RequestLedgerAdapter(database);
        defaultRequestStore = created;
        return created;
    }

    private BudgetStoreLike budgetStore() {
        if (hooks.budgetStore != null) {
            return hooks.budgetStore;
        }
        BudgetStoreLike existing = defaultBudgetStore;
        if (existing != null) {
            return existing;
        }
        BudgetStoreLike created = new BudgetLedgerAdapter(database, () -> config);
        defaultBudgetStore = created;
        return created;
    }

    private HistoryProvider historyProvider() {
        if (hooks.historyProvider != null) {
            return hooks.historyProvider;
        }
        return new HistoryProvider() {
            @Override
            public long currentGeneration(UUID playerId) {
                HistoryStore store = historyStore;
                return store == null ? 0L : store.currentGeneration(playerId);
            }

            @Override
            public CompletableFuture<List<StoredMessage>> recent(
                    UUID playerId, int limit, long expectedGeneration) {
                HistoryStore store = historyStore;
                if (store == null) {
                    return CompletableFuture.completedFuture(List.of());
                }
                return store.recentAsync(playerId, limit, expectedGeneration);
            }

            @Override
            public CompletableFuture<List<StoredMessage>> related(
                    UUID playerId, String question, int limit, long expectedGeneration) {
                HistoryStore store = historyStore;
                if (store == null) {
                    return CompletableFuture.completedFuture(List.of());
                }
                return store.relatedAsync(playerId, question, limit, expectedGeneration);
            }

            @Override
            public CompletableFuture<List<StoredMessage>> forDisplay(
                    UUID playerId, int turns, long expectedGeneration) {
                HistoryStore store = historyStore;
                if (store == null) {
                    return CompletableFuture.completedFuture(List.of());
                }
                return store.historyForDisplayAsync(playerId, turns, expectedGeneration);
            }

            @Override
            public CompletableFuture<Boolean> clear(UUID playerId) {
                HistoryStore store = historyStore;
                if (store == null) {
                    return CompletableFuture.completedFuture(false);
                }
                return store.clearAsync(playerId);
            }

            @Override
            public CompletableFuture<Long> reloadGeneration(UUID playerId) {
                HistoryStore store = historyStore;
                if (store == null) {
                    return CompletableFuture.completedFuture(0L);
                }
                return store.reloadGenerationAsync(playerId);
            }
        };
    }

    private KnowledgeProvider knowledgeProvider() {
        if (hooks.knowledgeProvider != null) {
            return hooks.knowledgeProvider;
        }
        return new KnowledgeProvider() {
            @Override
            public List<KnowledgeDoc> docs() {
                KnowledgeBase base = knowledgeBase;
                if (base == null) {
                    return List.of();
                }
                List<KnowledgeDoc> docs = base.docs();
                return docs == null ? List.of() : docs;
            }

            @Override
            public Optional<KnowledgeDoc> byNumber(int number) {
                KnowledgeBase base = knowledgeBase;
                return base == null ? Optional.empty() : base.byNumber(number);
            }

            @Override
            public List<KnowledgeDoc> search(String query, int limit) {
                KnowledgeBase base = knowledgeBase;
                if (base == null) {
                    return List.of();
                }
                List<KnowledgeDoc> docs = base.search(query, limit);
                return docs == null ? List.of() : docs;
            }

            @Override
            public int size() {
                KnowledgeBase base = knowledgeBase;
                return base == null ? 0 : base.size();
            }

            @Override
            public String adoptedVersion() {
                KnowledgeBase base = knowledgeBase;
                if (base == null) {
                    return "";
                }
                String version = base.adoptedVersion();
                return version == null ? "" : version;
            }

            @Override
            public void reload(Function<String, InputStream> opener) {
                KnowledgeBase base = knowledgeBase;
                if (base != null) {
                    base.reload(opener);
                }
            }
        };
    }

    private DataProvider dataProvider() {
        if (hooks.dataProvider != null) {
            return hooks.dataProvider;
        }
        return new DataProvider() {
            @Override
            public LivePlayerData capture(Player player, long loginGeneration, long capturedAtMs) {
                return LivePlayerData.capture(player, loginGeneration, capturedAtMs);
            }

            @Override
            public PlayerDataSnapshot collect(
                    UUID playerId,
                    LivePlayerData live,
                    String dayKey,
                    Set<ConsentPolicy.Category> neededCategories) {
                PlayerDataCollector collector = dataCollector;
                if (collector == null) {
                    return PlayerDataSnapshot.empty(dayKey, live == null ? 0L : live.capturedAtMs());
                }
                return collector.collect(playerId, live, dayKey, neededCategories);
            }
        };
    }

    private PromptProvider promptProvider() {
        if (hooks.promptProvider != null) {
            return hooks.promptProvider;
        }
        return (input, scope, approvedExternalCategories, neededCategories) -> {
            ChatPromptBuilder builder = promptBuilder;
            if (builder == null) {
                String question = input == null || input.question() == null ? "" : input.question();
                return List.of(ChatAiClient.Message.user(question));
            }
            // L2's four-argument overload is the only path that renders external personal
            // data, and only for approved ∩ needed categories; local ignores both sets.
            return builder.build(input, scope, approvedExternalCategories, neededCategories);
        };
    }

    private PersonaStore personaStore() {
        if (hooks.personaStore != null) {
            return hooks.personaStore;
        }
        return new PersonaStore() {
            @Override
            public CompletableFuture<Optional<String>> get(UUID playerId) {
                if (database == null) {
                    return CompletableFuture.completedFuture(Optional.empty());
                }
                return database.personaAsync(playerId);
            }

            @Override
            public CompletableFuture<Void> save(UUID playerId, String personaText, long updatedAtMs) {
                if (database == null) {
                    return CompletableFuture.failedFuture(new IllegalStateException("database unavailable"));
                }
                return database.savePersonaAsync(playerId, personaText, updatedAtMs);
            }

            @Override
            public CompletableFuture<Void> reset(UUID playerId) {
                if (database == null) {
                    return CompletableFuture.failedFuture(new IllegalStateException("database unavailable"));
                }
                return database.resetPersonaAsync(playerId);
            }
        };
    }

    private static ExecutorService newOwnedExecutor(ChatAiConfig cfg) {
        int poolSize = 2;
        try {
            if (cfg != null && cfg.request() != null) {
                poolSize = Math.max(1, Math.min(8, cfg.request().maxConcurrent()));
            }
        } catch (RuntimeException ignored) {
            poolSize = 2;
        }
        AtomicInteger sequence = new AtomicInteger(0);
        ThreadFactory factory =
                runnable -> {
                    Thread thread =
                            new Thread(runnable, "fugu-chatai-" + sequence.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                };
        return Executors.newFixedThreadPool(poolSize, factory);
    }

    private static MainDispatcher defaultMainDispatcher() {
        return task -> {
            try {
                if (Bukkit.isPrimaryThread()) {
                    task.run();
                    return;
                }
                Plugin plugin = null;
                try {
                    if (Bukkit.getPluginManager() != null) {
                        plugin = Bukkit.getPluginManager().getPlugin("FuguChatAi");
                    }
                } catch (RuntimeException ignoredPluginLookup) {
                    plugin = null;
                }
                if (plugin != null && plugin.isEnabled() && Bukkit.getScheduler() != null) {
                    Bukkit.getScheduler().runTask(plugin, task);
                    return;
                }
            } catch (Throwable ignored) {
                // Fall through to inline execution below.
            }
            task.run();
        };
    }

    private static Function<String, InputStream> defaultResourceOpener() {
        return path -> {
            if (path == null || path.isBlank()) {
                return null;
            }
            try {
                InputStream in =
                        ChatAiService.class.getResourceAsStream(
                                path.startsWith("/") ? path : "/" + path);
                if (in != null) {
                    return in;
                }
            } catch (RuntimeException ignored) {
                // Try classloaders next.
            }
            try {
                ClassLoader context = Thread.currentThread().getContextClassLoader();
                if (context != null) {
                    InputStream in = context.getResourceAsStream(path);
                    if (in != null) {
                        return in;
                    }
                }
            } catch (RuntimeException ignored) {
                // Try the service classloader last.
            }
            try {
                ClassLoader loader = ChatAiService.class.getClassLoader();
                return loader == null ? null : loader.getResourceAsStream(path);
            } catch (RuntimeException ignored) {
                return null;
            }
        };
    }

    private static final class RequestLedgerAdapter implements RequestStoreLike {
        private final RequestLedger ledger;

        private RequestLedgerAdapter(ChatAiDatabase database) {
            this.ledger = database == null ? null : new RequestLedger(database);
        }

        @Override
        public CompletableFuture<RequestLedger.AcceptedRequest> reserve(
                RequestLedger.AcceptedRequest accepted, int dailyLimit) {
            if (ledger == null) {
                return CompletableFuture.failedFuture(new IllegalStateException("database unavailable"));
            }
            return ledger.reserveAsync(accepted, dailyLimit);
        }

        @Override
        public CompletableFuture<Boolean> markSent(String requestId, UUID playerId) {
            if (ledger == null) {
                return CompletableFuture.completedFuture(false);
            }
            return ledger.markSentAsync(requestId, playerId);
        }

        @Override
        public CompletableFuture<Boolean> commitSuccess(RequestLedger.CommitSuccess commit) {
            if (ledger == null) {
                return CompletableFuture.completedFuture(false);
            }
            return ledger.commitSuccessAsync(commit);
        }

        @Override
        public CompletableFuture<Boolean> fail(
                String requestId, UUID playerId, boolean billingProvenNone) {
            if (ledger == null) {
                return CompletableFuture.completedFuture(false);
            }
            return ledger.failAsync(requestId, playerId, billingProvenNone);
        }

        @Override
        public CompletableFuture<Boolean> cancelNotSent(String requestId, UUID playerId) {
            if (ledger == null) {
                return CompletableFuture.completedFuture(false);
            }
            return ledger.cancelNotSentAsync(requestId, playerId);
        }

        @Override
        public CompletableFuture<Void> reconcile() {
            if (ledger == null) {
                return CompletableFuture.completedFuture(null);
            }
            return ledger.reconcileOnStartupAsync();
        }
    }

    private static final class BudgetLedgerAdapter implements BudgetStoreLike {
        private final BudgetLedger ledger;
        private final boolean databasePresent;
        private final java.util.function.Supplier<ChatAiConfig> configSupplier;

        private BudgetLedgerAdapter(
                ChatAiDatabase database, java.util.function.Supplier<ChatAiConfig> configSupplier) {
            this.databasePresent = database != null;
            this.configSupplier =
                    configSupplier == null ? ChatAiConfig::defaults : configSupplier;
            // L2's BudgetLedger binds cap/rate decisions to a config instance; the L0
            // single-argument constructor would read the disabled defaults forever, so the
            // adapter binds the live service config and rebinds it on every reserve.
            this.ledger =
                    database == null ? null : new BudgetLedger(database, this.configSupplier.get());
        }

        @Override
        public boolean ready(ConsentPolicy.Scope scope, ChatAiConfig config) {
            if (!databasePresent || config == null) {
                return false;
            }
            return scope == ConsentPolicy.Scope.LOCAL_VERIFIED
                    ? BudgetLedger.localBudgetReady(config)
                    : BudgetLedger.externalBudgetReady(config);
        }

        @Override
        public BudgetLedger.Estimate estimate(
                ChatAiConfig config, String provider, List<String> messageTexts) {
            if (ledger == null) {
                throw new IllegalStateException("database unavailable");
            }
            return ledger.estimate(config, provider, messageTexts);
        }

        @Override
        public CompletableFuture<Optional<BudgetLedger.Reservation>> reserve(
                RequestLedger.AcceptedRequest accepted, BudgetLedger.Estimate estimate) {
            if (ledger == null) {
                return CompletableFuture.completedFuture(Optional.empty());
            }
            ledger.updateConfig(configSupplier.get());
            return ledger.reserveAsync(accepted, estimate);
        }

        @Override
        public CompletableFuture<Boolean> confirm(
                String requestId, long actualInputTokens, long actualOutputTokens, long actualCostMicros) {
            if (ledger == null) {
                return CompletableFuture.completedFuture(false);
            }
            return ledger.confirmAsync(requestId, actualInputTokens, actualOutputTokens, actualCostMicros);
        }

        @Override
        public CompletableFuture<Boolean> release(String requestId) {
            if (ledger == null) {
                return CompletableFuture.completedFuture(false);
            }
            return ledger.releaseAsync(requestId);
        }

        @Override
        public CompletableFuture<Boolean> markUnknownPending(String requestId) {
            if (ledger == null) {
                return CompletableFuture.completedFuture(false);
            }
            return ledger.markUnknownPendingAsync(requestId);
        }
    }

    // ---- Existing L0 getters ----

    public ChatAiConfig config() {
        return config;
    }

    public ChatAiClient client() {
        return client;
    }

    public ChatRateLimiter rateLimiter() {
        return rateLimiter;
    }

    public ChatAiDatabase database() {
        return database;
    }

    public KnowledgeBase knowledgeBase() {
        return knowledgeBase;
    }

    public PlayerDataCollector dataCollector() {
        return dataCollector;
    }

    public ChatPromptBuilder promptBuilder() {
        return promptBuilder;
    }

    public ConsentService consentService() {
        return consentService;
    }

    public ProgressNotifier progressNotifier() {
        return progressNotifier;
    }

    public AnswerFormatter answerFormatter() {
        return answerFormatter;
    }
}
