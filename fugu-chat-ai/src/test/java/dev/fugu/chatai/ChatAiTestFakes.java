package dev.fugu.chatai;

import dev.fugu.chatai.consent.ConsentPolicy;
import dev.fugu.chatai.consent.ConsentService;
import dev.fugu.chatai.core.ActionBarLease;
import dev.fugu.chatai.data.LivePlayerData;
import dev.fugu.chatai.data.PlayerDataCollector;
import dev.fugu.chatai.data.PlayerDataSnapshot;
import dev.fugu.chatai.knowledge.KnowledgeBase;
import dev.fugu.chatai.knowledge.KnowledgeDoc;
import dev.fugu.chatai.prompt.ChatPromptBuilder;
import dev.fugu.chatai.store.BudgetLedger;
import dev.fugu.chatai.store.ChatAiDatabase;
import dev.fugu.chatai.store.RequestLedger;
import dev.fugu.chatai.store.StoredMessage;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.LongSupplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * Shared hand-written fakes for the B-270 L1b unit tests (no Mockito, no network, no real
 * database, no secrets). Player/console senders are dynamic proxies recording every chat
 * message as plain text; stores/clients/prompts are in-memory fakes behind the same seams the
 * production wiring uses.
 */
public final class ChatAiTestFakes {

    private ChatAiTestFakes() {}

    public static final class MutableTicker implements LongSupplier {
        private final AtomicLong value;

        public MutableTicker() {
            this(0L);
        }

        public MutableTicker(long initial) {
            this.value = new AtomicLong(initial);
        }

        @Override
        public long getAsLong() {
            return value.get();
        }

        public void set(long newValue) {
            value.set(newValue);
        }

        public long addMillis(long millis) {
            return value.addAndGet(millis * 1_000_000L);
        }

        public void addNanos(long nanos) {
            value.addAndGet(nanos);
        }
    }

    /** Recording fake {@link Player} backed by a dynamic proxy. */
    public static final class FakePlayerState {
        public final UUID id;
        public boolean online = true;
        public final Set<String> permissions = ConcurrentHashMap.newKeySet();
        public final List<String> messages = new CopyOnWriteArrayList<>();
        public final List<Component> components = new CopyOnWriteArrayList<>();
        public final AtomicInteger directActionBarSends = new AtomicInteger(0);
        public final Player player;

        public FakePlayerState() {
            this(UUID.randomUUID());
        }

        public FakePlayerState(UUID id) {
            this.id = Objects.requireNonNull(id, "id");
            this.player =
                    (Player)
                            Proxy.newProxyInstance(
                                    Player.class.getClassLoader(),
                                    new Class<?>[] {Player.class},
                                    (proxyRef, method, args) -> {
                                        switch (method.getName()) {
                                            case "getUniqueId" -> {
                                                return id;
                                            }
                                            case "getName" -> {
                                                return "tester";
                                            }
                                            case "isOnline" -> {
                                                return online;
                                            }
                                            case "hasPermission" -> {
                                                String permission =
                                                        args != null && args.length > 0
                                                                ? String.valueOf(args[0])
                                                                : "";
                                                return permissions.contains(permission);
                                            }
                                            case "sendMessage" -> {
                                                recordMessage(args);
                                                return null;
                                            }
                                            case "sendActionBar" -> {
                                                directActionBarSends.incrementAndGet();
                                                return null;
                                            }
                                            case "equals" -> {
                                                return proxyRef == args[0];
                                            }
                                            case "hashCode" -> {
                                                return System.identityHashCode(proxyRef);
                                            }
                                            case "toString" -> {
                                                return "FakePlayer(test)";
                                            }
                                            case "isOp" -> {
                                                return permissions.contains("fugu.chatai.admin");
                                            }
                                            default -> {
                                                Class<?> type = method.getReturnType();
                                                if (type == boolean.class) {
                                                    return false;
                                                }
                                                if (type == int.class) {
                                                    return 0;
                                                }
                                                if (type == long.class) {
                                                    return 0L;
                                                }
                                                if (type == double.class) {
                                                    return 0.0d;
                                                }
                                                if (type == float.class) {
                                                    return 0.0f;
                                                }
                                                return null;
                                            }
                                        }
                                    });
        }

        private void recordMessage(Object[] args) {
            if (args == null || args.length == 0 || args[0] == null) {
                messages.add("");
                return;
            }
            Object arg = args[0];
            if (arg instanceof String text) {
                messages.add(text);
            } else if (arg instanceof Component component) {
                components.add(component);
                messages.add(PlainTextComponentSerializer.plainText().serialize(component));
            } else if (arg instanceof Component[] componentsArray) {
                for (Component component : componentsArray) {
                    components.add(component);
                    messages.add(PlainTextComponentSerializer.plainText().serialize(component));
                }
            } else {
                messages.add(String.valueOf(arg));
            }
        }

        public FakePlayerState grant(String permission) {
            permissions.add(permission);
            return this;
        }

        public boolean hasMessageContaining(String fragment) {
            for (String message : messages) {
                if (message != null && message.contains(fragment)) {
                    return true;
                }
            }
            return false;
        }

        public String joinedMessages() {
            return String.join("\n", messages);
        }
    }

    /** Recording fake console {@link CommandSender} (never a Player). */
    public static final class FakeConsoleState {
        public final List<String> messages = new CopyOnWriteArrayList<>();
        public final CommandSender sender;

        public FakeConsoleState() {
            this.sender =
                    (CommandSender)
                            Proxy.newProxyInstance(
                                    CommandSender.class.getClassLoader(),
                                    new Class<?>[] {CommandSender.class},
                                    (proxyRef, method, args) -> {
                                        switch (method.getName()) {
                                            case "sendMessage" -> {
                                                Object arg =
                                                        args != null && args.length > 0 ? args[0] : null;
                                                messages.add(arg == null ? "" : String.valueOf(arg));
                                                return null;
                                            }
                                            case "hasPermission" -> {
                                                return true;
                                            }
                                            case "isOp" -> {
                                                return true;
                                            }
                                            case "getName" -> {
                                                return "CONSOLE";
                                            }
                                            case "equals" -> {
                                                return proxyRef == args[0];
                                            }
                                            case "hashCode" -> {
                                                return System.identityHashCode(proxyRef);
                                            }
                                            case "toString" -> {
                                                return "FakeConsole(test)";
                                            }
                                            default -> {
                                                Class<?> type = method.getReturnType();
                                                if (type == boolean.class) {
                                                    return false;
                                                }
                                                if (type == int.class) {
                                                    return 0;
                                                }
                                                if (type == long.class) {
                                                    return 0L;
                                                }
                                                return null;
                                            }
                                        }
                                    });
        }

        public boolean hasMessageContaining(String fragment) {
            for (String message : messages) {
                if (message != null && message.contains(fragment)) {
                    return true;
                }
            }
            return false;
        }
    }

    /** In-memory consent persistence standing in for the SQLite consent rows. */
    public static final class FakeConsentStore implements ConsentService.ConsentStore {
        public final ConcurrentHashMap<String, ChatAiDatabase.ConsentRow> rows =
                new ConcurrentHashMap<>();
        public volatile boolean failSave;
        public volatile boolean failRevoke;
        public volatile boolean failFind;

        private static String key(UUID playerId, String policyHash) {
            return playerId + "|" + policyHash;
        }

        @Override
        public CompletableFuture<Optional<ChatAiDatabase.ConsentRow>> findAsync(
                UUID playerId, String policyHash) {
            if (failFind) {
                return CompletableFuture.failedFuture(new IllegalStateException("fake find failure"));
            }
            return CompletableFuture.completedFuture(
                    Optional.ofNullable(rows.get(key(playerId, policyHash))));
        }

        @Override
        public CompletableFuture<Void> saveAsync(ChatAiDatabase.ConsentRow row) {
            if (failSave) {
                return CompletableFuture.failedFuture(new IllegalStateException("fake save failure"));
            }
            rows.put(key(row.playerId(), row.policyHash()), row);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<Void> revokeAsync(UUID playerId, long revokedAtMs) {
            if (failRevoke) {
                return CompletableFuture.failedFuture(new IllegalStateException("fake revoke failure"));
            }
            for (var entry : List.copyOf(rows.entrySet())) {
                ChatAiDatabase.ConsentRow row = entry.getValue();
                if (playerId.equals(row.playerId()) && row.revokedAtMs() == null) {
                    rows.put(
                            entry.getKey(),
                            new ChatAiDatabase.ConsentRow(
                                    row.playerId(),
                                    row.consentId(),
                                    row.policyHash(),
                                    row.provider(),
                                    row.scope(),
                                    row.approvedCategories(),
                                    row.destination(),
                                    row.model(),
                                    row.policyVersion(),
                                    row.consentText(),
                                    row.grantedAtMs(),
                                    row.expiresAtMs(),
                                    revokedAtMs));
                }
            }
            return CompletableFuture.completedFuture(null);
        }

        public Optional<ChatAiDatabase.ConsentRow> rowFor(UUID playerId, String policyHash) {
            return Optional.ofNullable(rows.get(key(playerId, policyHash)));
        }
    }

    public static final class FakeRequestStore implements ChatAiService.RequestStoreLike {

        /** Simple-name mirror of L2's durable daily-limit refusal (service detects by name/cause). */
        public static final class DailyLimitExceededException extends RuntimeException {
            private static final long serialVersionUID = 1L;

            public DailyLimitExceededException() {
                super("fake durable daily limit exceeded");
            }
        }

        /** Shared across harness instances to simulate a durable ledger across a restart. */
        public static volatile boolean enforceDurableDaily;
        public static final ConcurrentHashMap<String, Integer> DURABLE_DAILY_COUNTS =
                new ConcurrentHashMap<>();

        public final List<RequestLedger.AcceptedRequest> reserved = new CopyOnWriteArrayList<>();
        public final List<RequestLedger.CommitSuccess> commits = new CopyOnWriteArrayList<>();
        public final List<Boolean> failBillingFlags = new CopyOnWriteArrayList<>();
        public final AtomicInteger cancelNotSentCalls = new AtomicInteger(0);
        public final AtomicInteger markSentCalls = new AtomicInteger(0);
        public volatile boolean reserveFails;
        public volatile boolean throwDailyLimitExceeded;
        public volatile int lastDailyLimit = -1;
        public volatile boolean markSentResult = true;
        public volatile Boolean commitResult = Boolean.TRUE;
        public volatile RuntimeException commitException;
        public volatile Runnable onCommit;
        public volatile RequestLedger.AcceptedRequest lastAccepted;

        @Override
        public CompletableFuture<RequestLedger.AcceptedRequest> reserve(
                RequestLedger.AcceptedRequest accepted, int dailyLimit) {
            lastDailyLimit = dailyLimit;
            if (throwDailyLimitExceeded) {
                return CompletableFuture.failedFuture(new DailyLimitExceededException());
            }
            if (enforceDurableDaily) {
                String key =
                        accepted.playerId() + "|" + (accepted.dayKey() == null ? "" : accepted.dayKey());
                int current = DURABLE_DAILY_COUNTS.getOrDefault(key, 0);
                if (current >= Math.max(1, dailyLimit)) {
                    return CompletableFuture.failedFuture(new DailyLimitExceededException());
                }
                DURABLE_DAILY_COUNTS.put(key, current + 1);
            }
            lastAccepted = accepted;
            if (reserveFails) {
                return CompletableFuture.failedFuture(new IllegalStateException("fake reserve failure"));
            }
            reserved.add(accepted);
            return CompletableFuture.completedFuture(accepted);
        }

        @Override
        public CompletableFuture<Boolean> markSent(String requestId, UUID playerId) {
            markSentCalls.incrementAndGet();
            return CompletableFuture.completedFuture(markSentResult);
        }

        @Override
        public CompletableFuture<Boolean> commitSuccess(RequestLedger.CommitSuccess commit) {
            commits.add(commit);
            Runnable hook = onCommit;
            if (hook != null) {
                hook.run();
            }
            if (commitException != null) {
                return CompletableFuture.failedFuture(commitException);
            }
            return CompletableFuture.completedFuture(commitResult);
        }

        @Override
        public CompletableFuture<Boolean> fail(
                String requestId, UUID playerId, boolean billingProvenNone) {
            failBillingFlags.add(billingProvenNone);
            return CompletableFuture.completedFuture(true);
        }

        @Override
        public CompletableFuture<Boolean> cancelNotSent(String requestId, UUID playerId) {
            cancelNotSentCalls.incrementAndGet();
            return CompletableFuture.completedFuture(true);
        }

        @Override
        public CompletableFuture<Void> reconcile() {
            return CompletableFuture.completedFuture(null);
        }
    }

    public static final class FakeBudget implements ChatAiService.BudgetStoreLike {
        public volatile boolean readyValue = true;
        public volatile boolean reserveEmpty;
        public volatile BudgetLedger.Estimate estimateValue =
                new BudgetLedger.Estimate(100L, 50L, 0L);
        public final List<BudgetLedger.Estimate> estimates = new CopyOnWriteArrayList<>();
        public final List<List<String>> estimatedTexts = new CopyOnWriteArrayList<>();
        public final List<String> released = new CopyOnWriteArrayList<>();
        public final List<String> unknownPending = new CopyOnWriteArrayList<>();
        public final List<long[]> confirms = new CopyOnWriteArrayList<>();

        @Override
        public boolean ready(ConsentPolicy.Scope scope, ChatAiConfig config) {
            return readyValue;
        }

        @Override
        public BudgetLedger.Estimate estimate(
                ChatAiConfig config, String provider, List<String> messageTexts) {
            estimates.add(estimateValue);
            estimatedTexts.add(messageTexts == null ? List.of() : List.copyOf(messageTexts));
            return estimateValue;
        }

        @Override
        public CompletableFuture<Optional<BudgetLedger.Reservation>> reserve(
                RequestLedger.AcceptedRequest accepted, BudgetLedger.Estimate estimate) {
            if (reserveEmpty) {
                return CompletableFuture.completedFuture(Optional.empty());
            }
            return CompletableFuture.completedFuture(
                    Optional.of(
                            new BudgetLedger.Reservation(
                                    accepted.requestId(),
                                    accepted.dayKey(),
                                    accepted.provider(),
                                    "local_all",
                                    "rev-test",
                                    "JPY",
                                    "micros",
                                    1L,
                                    estimate.inputTokensUpperBound(),
                                    estimate.outputTokensUpperBound(),
                                    estimate.costMicrosUpperBound(),
                                    null,
                                    null,
                                    null,
                                    BudgetLedger.Status.RESERVED,
                                    accepted.createdAtMs(),
                                    accepted.updatedAtMs())));
        }

        @Override
        public CompletableFuture<Boolean> confirm(
                String requestId, long actualInputTokens, long actualOutputTokens, long actualCostMicros) {
            confirms.add(new long[] {actualInputTokens, actualOutputTokens, actualCostMicros});
            return CompletableFuture.completedFuture(true);
        }

        @Override
        public CompletableFuture<Boolean> release(String requestId) {
            released.add(requestId);
            return CompletableFuture.completedFuture(true);
        }

        @Override
        public CompletableFuture<Boolean> markUnknownPending(String requestId) {
            unknownPending.add(requestId);
            return CompletableFuture.completedFuture(true);
        }
    }

    public static final class FakeHistory implements ChatAiService.HistoryProvider {
        public final AtomicLong generation = new AtomicLong(1L);
        public volatile List<StoredMessage> recentRows = List.of();
        public volatile List<StoredMessage> relatedRows = List.of();
        public volatile List<StoredMessage> displayRows = List.of();
        public volatile boolean clearResult = true;

        @Override
        public long currentGeneration(UUID playerId) {
            return generation.get();
        }

        @Override
        public CompletableFuture<List<StoredMessage>> recent(
                UUID playerId, int limit, long expectedGeneration) {
            if (expectedGeneration != generation.get()) {
                return CompletableFuture.completedFuture(List.of());
            }
            return CompletableFuture.completedFuture(recentRows);
        }

        @Override
        public CompletableFuture<List<StoredMessage>> related(
                UUID playerId, String question, int limit, long expectedGeneration) {
            if (expectedGeneration != generation.get()) {
                return CompletableFuture.completedFuture(List.of());
            }
            return CompletableFuture.completedFuture(relatedRows);
        }

        @Override
        public CompletableFuture<List<StoredMessage>> forDisplay(
                UUID playerId, int turns, long expectedGeneration) {
            if (expectedGeneration != generation.get()) {
                return CompletableFuture.completedFuture(List.of());
            }
            return CompletableFuture.completedFuture(displayRows);
        }

        @Override
        public CompletableFuture<Boolean> clear(UUID playerId) {
            if (clearResult) {
                generation.incrementAndGet();
            }
            return CompletableFuture.completedFuture(clearResult);
        }

        @Override
        public CompletableFuture<Long> reloadGeneration(UUID playerId) {
            return CompletableFuture.completedFuture(generation.get());
        }
    }

    public static final class FakeKnowledge implements ChatAiService.KnowledgeProvider {
        public volatile List<KnowledgeDoc> docsList = List.of();
        public volatile List<KnowledgeDoc> searchHits = List.of();
        public final AtomicInteger reloadCalls = new AtomicInteger(0);
        public volatile String version = "bundled-test";

        @Override
        public List<KnowledgeDoc> docs() {
            return docsList;
        }

        @Override
        public Optional<KnowledgeDoc> byNumber(int number) {
            for (KnowledgeDoc doc : docsList) {
                if (doc != null && doc.number() == number) {
                    return Optional.of(doc);
                }
            }
            return Optional.empty();
        }

        @Override
        public List<KnowledgeDoc> search(String query, int limit) {
            return searchHits;
        }

        @Override
        public int size() {
            return docsList.size();
        }

        @Override
        public String adoptedVersion() {
            return version;
        }

        @Override
        public void reload(Function<String, InputStream> bundledResourceOpener) {
            reloadCalls.incrementAndGet();
        }
    }

    public static final class FakeData implements ChatAiService.DataProvider {
        public final AtomicInteger captureCalls = new AtomicInteger(0);
        public final AtomicInteger collectCalls = new AtomicInteger(0);
        public volatile Set<ConsentPolicy.Category> lastNeeded = Set.of();
        public volatile PlayerDataSnapshot lastSnapshot;
        /** Optional latch gate inside collect(): entered is counted down, then gate is awaited. */
        public volatile java.util.concurrent.CountDownLatch collectGate;
        public volatile java.util.concurrent.CountDownLatch collectEntered;

        @Override
        public LivePlayerData capture(Player player, long loginGeneration, long capturedAtMs) {
            captureCalls.incrementAndGet();
            UUID playerId = player.getUniqueId();
            return new LivePlayerData(playerId, loginGeneration, capturedAtMs, List.of(), null, List.of());
        }

        @Override
        public PlayerDataSnapshot collect(
                UUID playerId,
                LivePlayerData live,
                String dayKey,
                Set<ConsentPolicy.Category> neededCategories) {
            collectCalls.incrementAndGet();
            java.util.concurrent.CountDownLatch entered = collectEntered;
            if (entered != null) {
                entered.countDown();
            }
            java.util.concurrent.CountDownLatch gate = collectGate;
            if (gate != null) {
                try {
                    gate.await(15, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("collect gate interrupted", interrupted);
                }
            }
            lastNeeded = neededCategories == null ? Set.of() : Set.copyOf(neededCategories);
            lastSnapshot = PlayerDataSnapshot.empty(dayKey, live == null ? 0L : live.capturedAtMs());
            return lastSnapshot;
        }
    }

    public static final class FakePrompt implements ChatAiService.PromptProvider {
        public volatile ChatPromptBuilder.PromptInput lastInput;
        public volatile ConsentPolicy.Scope lastScope;
        public volatile Set<ConsentPolicy.Category> lastApproved = Set.of();
        public volatile Set<ConsentPolicy.Category> lastNeeded = Set.of();
        public volatile List<ChatAiClient.Message> result;
        /** Optional hook invoked at the start of build() (handoff ordering tests). */
        public volatile Runnable beforeBuild;

        @Override
        public List<ChatAiClient.Message> build(
                ChatPromptBuilder.PromptInput input,
                ConsentPolicy.Scope scope,
                Set<ConsentPolicy.Category> approvedExternalCategories,
                Set<ConsentPolicy.Category> neededCategories) {
            Runnable hook = beforeBuild;
            if (hook != null) {
                hook.run();
            }
            lastInput = input;
            lastScope = scope;
            lastApproved = approvedExternalCategories == null ? Set.of() : approvedExternalCategories;
            lastNeeded = neededCategories == null ? Set.of() : neededCategories;
            if (result != null) {
                return result;
            }
            String question = input == null || input.question() == null ? "" : input.question();
            return List.of(
                    ChatAiClient.Message.system("system"),
                    ChatAiClient.Message.user(question));
        }
    }

    public static final class FakePersona implements ChatAiService.PersonaStore {
        public volatile Optional<String> value = Optional.empty();
        public final List<String> saved = new CopyOnWriteArrayList<>();
        public volatile boolean failSave;

        @Override
        public CompletableFuture<Optional<String>> get(UUID playerId) {
            return CompletableFuture.completedFuture(value);
        }

        @Override
        public CompletableFuture<Void> save(UUID playerId, String personaText, long updatedAtMs) {
            if (failSave) {
                return CompletableFuture.failedFuture(new IllegalStateException("fake persona failure"));
            }
            value = Optional.of(personaText);
            saved.add(personaText);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<Void> reset(UUID playerId) {
            value = Optional.empty();
            return CompletableFuture.completedFuture(null);
        }
    }

    public static final class FakeClient implements ChatAiService.CompletionClient {
        public final List<List<ChatAiClient.Message>> calls = new CopyOnWriteArrayList<>();
        public final ConcurrentLinkedQueue<CompletableFuture<ChatAiClient.ChatResult>> pending =
                new ConcurrentLinkedQueue<>();
        public volatile boolean pendingMode;
        public volatile ChatAiClient.ChatResult immediate =
                ChatAiClient.ChatResult.success(
                        "テスト回答", new ChatAiClient.Usage(10, 5, 15));
        public volatile CompletableFuture<ChatAiClient.ChatResult> nextFuture;

        @Override
        public CompletableFuture<ChatAiClient.ChatResult> completeAsync(
                List<ChatAiClient.Message> messages) {
            calls.add(messages == null ? List.of() : List.copyOf(messages));
            CompletableFuture<ChatAiClient.ChatResult> override = nextFuture;
            if (override != null) {
                nextFuture = null;
                return override;
            }
            if (pendingMode) {
                CompletableFuture<ChatAiClient.ChatResult> future = new CompletableFuture<>();
                pending.add(future);
                return future;
            }
            return CompletableFuture.completedFuture(immediate);
        }

        public void completeAllPending(ChatAiClient.ChatResult result) {
            for (CompletableFuture<ChatAiClient.ChatResult> future : List.copyOf(pending)) {
                future.complete(result);
            }
            pending.clear();
        }
    }

    public static final class FakeGateway implements ActionBarLease.Gateway {
        public volatile boolean free = true;
        public final AtomicInteger isFreeCalls = new AtomicInteger(0);
        public final AtomicInteger acquireCalls = new AtomicInteger(0);
        public final AtomicInteger renewCalls = new AtomicInteger(0);
        public final AtomicInteger releaseCalls = new AtomicInteger(0);

        @Override
        public boolean isFree(Player player) {
            isFreeCalls.incrementAndGet();
            return free;
        }

        @Override
        public Optional<dev.fugu.api.actionbar.LeaseToken> acquire(
                Player player, Component firstText, long ttlMs) {
            acquireCalls.incrementAndGet();
            // LeaseToken cannot be minted outside its package; empty = chat-only outcome.
            return Optional.empty();
        }

        @Override
        public boolean renew(Player player, dev.fugu.api.actionbar.LeaseToken token, Component text) {
            renewCalls.incrementAndGet();
            return false;
        }

        @Override
        public void release(Player player, dev.fugu.api.actionbar.LeaseToken token) {
            releaseCalls.incrementAndGet();
        }

        public int totalCalls() {
            return isFreeCalls.get() + acquireCalls.get() + renewCalls.get() + releaseCalls.get();
        }
    }

    // ---- Config factories ----

    public static ChatAiConfig enabledLocalConfig() {
        return localConfig(true, true, null, null, null);
    }

    public static ChatAiConfig localConfig(
            boolean enabled,
            boolean allowVerified,
            ChatAiConfig.Limits limits,
            ChatAiConfig.Budget budget,
            ChatAiConfig.Request request) {
        ChatAiConfig base = ChatAiConfig.defaults();
        return new ChatAiConfig(
                enabled,
                ChatAiConfig.Provider.LOCAL,
                new ChatAiConfig.Local(
                        base.local().baseUrl(), base.local().model(), "", allowVerified),
                base.sarashina(),
                request == null ? base.request() : request,
                limits == null ? base.limits() : limits,
                base.answer(),
                base.history(),
                base.persona(),
                base.knowledge(),
                base.consent(),
                budget == null
                        ? new ChatAiConfig.Budget(true, 500L, 5_000_000L, 500_000L, 0L, 0L, 0L)
                        : budget);
    }

    public static ChatAiConfig enabledExternalConfig(boolean personalData) {
        ChatAiConfig base = ChatAiConfig.defaults();
        return new ChatAiConfig(
                true,
                ChatAiConfig.Provider.SARASHINA,
                base.local(),
                new ChatAiConfig.Sarashina(
                        base.sarashina().baseUrl(),
                        base.sarashina().model(),
                        "",
                        true,
                        personalData),
                base.request(),
                base.limits(),
                base.answer(),
                base.history(),
                base.persona(),
                base.knowledge(),
                base.consent(),
                new ChatAiConfig.Budget(true, 500L, 5_000_000L, 500_000L, 10_000L, 100L, 100L));
    }

    // ---- Service harness ----

    public static final class Harness {
        public final ChatAiConfig config;
        public final FakePlayerState playerState;
        public final MutableTicker nanoTicker = new MutableTicker(0L);
        public final MutableTicker tick = new MutableTicker(0L);
        public final AtomicLong wallMs =
                new AtomicLong(Instant.parse("2026-12-19T03:00:00Z").toEpochMilli());
        public final FakeConsentStore consentStore = new FakeConsentStore();
        public final ConsentService consentService;
        public final ChatRateLimiter limiter;
        public final FakeGateway gateway = new FakeGateway();
        public final ProgressNotifier notifier;
        public final FakeRequestStore requestStore = new FakeRequestStore();
        public final FakeBudget budget = new FakeBudget();
        public final FakeHistory history = new FakeHistory();
        public final FakeKnowledge knowledge = new FakeKnowledge();
        public final FakeData data = new FakeData();
        public final FakePrompt prompt = new FakePrompt();
        public final FakePersona persona = new FakePersona();
        public final FakeClient client = new FakeClient();
        public final ChatAiService service;
        public final ExecutorService executorService;

        public Harness(ChatAiConfig config, Executor executor, boolean startService) {
            this.config = config == null ? enabledLocalConfig() : config;
            this.playerState = new FakePlayerState();
            this.playerState.grant("fugu.chatai.use");
            this.consentService =
                    new ConsentService(
                            this.config, new ConsentPolicy(this.config), consentStore);
            this.limiter = new ChatRateLimiter(this.config, nanoTicker);
            this.notifier = new ProgressNotifier(gateway, false, nanoTicker, tick);
            this.executorService = executor instanceof ExecutorService es ? es : null;

            ChatAiService.Hooks hooks = new ChatAiService.Hooks();
            hooks.asyncExecutor = executor;
            hooks.mainDispatcher = task -> task.run();
            hooks.nanoTicker = nanoTicker;
            hooks.wallClockMs = wallMs::get;
            hooks.completionClient = client;
            hooks.requestStore = requestStore;
            hooks.budgetStore = budget;
            hooks.historyProvider = history;
            hooks.knowledgeProvider = knowledge;
            hooks.dataProvider = data;
            hooks.promptProvider = prompt;
            hooks.personaStore = persona;

            this.service =
                    new ChatAiService(
                            this.config,
                            new ChatAiClient(this.config),
                            limiter,
                            new ChatAiDatabase(Path.of("unused-chat-ai-test.db")),
                            new KnowledgeBase(this.config.knowledge()),
                            new PlayerDataCollector(Path.of(".")),
                            new ChatPromptBuilder(this.config),
                            consentService,
                            notifier,
                            new AnswerFormatter(this.config.answer()),
                            hooks);
            this.service.onPlayerJoin(playerState.player);
            if (startService) {
                this.service.start();
            }
        }

        public static Harness create() {
            return new Harness(enabledLocalConfig(), Runnable::run, true);
        }

        public static Harness create(ChatAiConfig config) {
            return new Harness(config, Runnable::run, true);
        }

        public Instant nowInstant() {
            return Instant.ofEpochMilli(wallMs.get());
        }

        public void grantConsentFor(FakePlayerState state) {
            long loginGeneration = service.loginGenerationOf(state.id);
            if (loginGeneration < 0) {
                throw new AssertionError("player not joined: no login generation");
            }
            ConsentPolicy.Policy policy = new ConsentPolicy(config).currentPolicy();
            ConsentService.Challenge challenge =
                    consentService.issueChallenge(
                            state.id,
                            loginGeneration,
                            policy,
                            policy.approvedCategories(),
                            nowInstant());
            boolean granted =
                    consentService.grantIssued(
                            state.id, loginGeneration, challenge.nonce(), nowInstant());
            if (!granted) {
                throw new AssertionError("consent grant failed in harness setup");
            }
        }

        public void grantConsentFor(FakePlayerState state, ConsentPolicy.Policy policy, Set<ConsentPolicy.Category> selected) {
            long loginGeneration = service.loginGenerationOf(state.id);
            ConsentService.Challenge challenge =
                    consentService.issueChallenge(state.id, loginGeneration, policy, selected, nowInstant());
            boolean granted =
                    consentService.grantIssued(
                            state.id, loginGeneration, challenge.nonce(), nowInstant());
            if (!granted) {
                throw new AssertionError("consent grant failed in harness setup");
            }
        }

        public void grantConsentForHarnessPlayer() {
            grantConsentFor(playerState);
        }

        public void shutdown() {
            try {
                service.stop();
            } catch (RuntimeException ignored) {
                // Test cleanup best-effort.
            }
            if (executorService != null) {
                executorService.shutdownNow();
            }
        }
    }

    /** Delegating factory so tests may call either {@code ChatAiTestFakes.create(...)}. */
    public static Harness create() {
        return Harness.create();
    }

    /** Delegating factory so tests may call either {@code ChatAiTestFakes.create(config)}. */
    public static Harness create(ChatAiConfig config) {
        return Harness.create(config);
    }

    // ---- Small shared helpers ----

    public static void awaitCondition(
            java.util.function.BooleanSupplier condition, String description) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(10L);
        }
        throw new AssertionError("timed out waiting for: " + description);
    }

    public static StoredMessage storedMessage(
            String requestId, StoredMessage.Role role, String content) {
        return new StoredMessage(
                0L,
                UUID.fromString("00000000-0000-0000-0000-000000000001"),
                requestId,
                role,
                content,
                "2026-12-19",
                0L);
    }

    public static List<String> copyOfMessages(List<String> messages) {
        return new ArrayList<>(messages);
    }

    public static boolean matchesPrefix(String value, Set<String> prefixes) {
        if (value == null) {
            return false;
        }
        for (String prefix : prefixes) {
            if (value.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    public static final AtomicBoolean unusedGuard = new AtomicBoolean(false);
}
