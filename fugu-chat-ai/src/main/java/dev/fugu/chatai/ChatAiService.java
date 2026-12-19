package dev.fugu.chatai;

import dev.fugu.chatai.consent.ConsentService;
import dev.fugu.chatai.data.PlayerDataCollector;
import dev.fugu.chatai.knowledge.KnowledgeBase;
import dev.fugu.chatai.prompt.ChatPromptBuilder;
import dev.fugu.chatai.store.ChatAiDatabase;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.entity.Player;

/**
 * Orchestrates one question end to end (additional-design section 3): permission and consent
 * gates, acceptance-time generation/day fixing, durable reservation, main-thread minimal
 * capture, async collection, pre-send recheck, budget reservation, one completion call, the
 * single-transaction success commit, and gated display. Automatic resend and route fallback
 * do not exist here. Core API types never appear in this class.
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

    private final ChatAiConfig config;
    private final ChatAiClient client;
    private final ChatRateLimiter rateLimiter;
    private final ChatAiDatabase database;
    private final KnowledgeBase knowledgeBase;
    private final PlayerDataCollector dataCollector;
    private final ChatPromptBuilder promptBuilder;
    private final ConsentService consentService;
    private final ProgressNotifier progressNotifier;
    private final AnswerFormatter answerFormatter;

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
        this.config = config == null ? ChatAiConfig.defaults() : config;
        this.client = client;
        this.rateLimiter = rateLimiter;
        this.database = database;
        this.knowledgeBase = knowledgeBase;
        this.dataCollector = dataCollector;
        this.promptBuilder = promptBuilder;
        this.consentService = consentService;
        this.progressNotifier = progressNotifier;
        this.answerFormatter = answerFormatter == null ? new AnswerFormatter() : answerFormatter;
    }

    public boolean isEnabled() {
        return config.enabled();
    }

    /** Monotonic runtime generation; bumped on reload/disable, never reused with old content. */
    public String currentConfigGeneration() {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /**
     * Runs the full question flow for the asking player only. The returned future completes
     * with the settled outcome; it never completes exceptionally for ordinary remote failures.
     * L1 implements.
     */
    public CompletableFuture<AskOutcome> submitQuestion(Player player, String question) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Cancels one in-flight request (timeout, clear, revoke, reload, disable). */
    public void cancelRequest(UUID playerId, UUID requestId) {
        // L0 skeleton: no requests are tracked yet.
    }

    /** Invalidates every in-flight request of a player (disconnect, clear, revoke). */
    public void invalidatePlayer(UUID playerId) {
        // L0 skeleton: no requests are tracked yet.
    }

    /** Display recheck used before every chat/bar send for a settled request. */
    public boolean canDisplay(Player player, String requestId) {
        return false;
    }

    /** Starts workers/DB reconciliation. L1 implements; call off the main thread where needed. */
    public void start() {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Stops accepting work, cancels in-flight requests and releases only their own leases. */
    public void stop() {
        // L0 skeleton: nothing runs yet.
    }

    /** Reloads config and knowledge, bumps the config generation and invalidates old requests. */
    public void reload(ChatAiConfig newConfig) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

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
