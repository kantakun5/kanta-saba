package dev.fugu.chatai;

import java.util.Optional;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * Immutable B-270 configuration (design section 4.2 plus additional-design sections 1.3, 4.2
 * and 7). Defaults match {@code config.yml}; clamping and invalid-provider rejection are L1.
 * Secret values are never held here: only the name of an approved environment variable.
 */
public final class ChatAiConfig {

    public enum Provider {
        LOCAL("local"),
        SARASHINA("sarashina");

        private final String configValue;

        Provider(String configValue) {
            this.configValue = configValue;
        }

        public String configValue() {
            return configValue;
        }

        public static Optional<Provider> fromConfigValue(String value) {
            if (value == null) {
                return Optional.empty();
            }
            for (Provider provider : values()) {
                if (provider.configValue.equalsIgnoreCase(value.trim())) {
                    return Optional.of(provider);
                }
            }
            return Optional.empty();
        }
    }

    public record Local(
            String baseUrl,
            String model,
            String apiKeyEnv,
            boolean allowVerifiedLocal) {}

    public record Sarashina(
            String baseUrl,
            String model,
            String apiKeyEnv,
            boolean externalEnabled,
            boolean personalData) {}

    public record Request(
            int timeoutSeconds,
            int maxConcurrent,
            int maxCompletionTokens,
            int responseMaxBytes,
            double temperature,
            String reasoningEffort) {}

    public record Limits(int cooldownSeconds, int dailyLimit, int maxQuestionChars) {}

    public record Answer(int maxChars, int maxLines) {}

    public record History(
            int maxMessagesPerPlayer,
            int recentContextMessages,
            int relatedContextMessages,
            int retentionDays) {}

    public record Persona(int maxChars, String defaultName, String defaultText) {}

    public record Knowledge(String dir, boolean allowExternalDir) {}

    public record Consent(int validityDays, int nonceTtlSeconds, String policyVersion) {}

    public record Budget(
            boolean enabled,
            long maxRequestsPerDay,
            long maxInputTokensPerDay,
            long maxOutputTokensPerDay,
            long maxCostMicrosPerDay,
            long inputCostMicrosPerMtok,
            long outputCostMicrosPerMtok) {}

    public static final String DEFAULT_PERSONA_NAME = "フグAI";
    public static final String DEFAULT_PERSONA_TEXT =
            "丁寧で親しみやすいサーバー案内役。要点を先に、やさしい日本語で答える。";

    private final boolean enabled;
    private final Provider provider;
    private final Local local;
    private final Sarashina sarashina;
    private final Request request;
    private final Limits limits;
    private final Answer answer;
    private final History history;
    private final Persona persona;
    private final Knowledge knowledge;
    private final Consent consent;
    private final Budget budget;

    public ChatAiConfig(
            boolean enabled,
            Provider provider,
            Local local,
            Sarashina sarashina,
            Request request,
            Limits limits,
            Answer answer,
            History history,
            Persona persona,
            Knowledge knowledge,
            Consent consent,
            Budget budget) {
        this.enabled = enabled;
        this.provider = provider;
        this.local = local;
        this.sarashina = sarashina;
        this.request = request;
        this.limits = limits;
        this.answer = answer;
        this.history = history;
        this.persona = persona;
        this.knowledge = knowledge;
        this.consent = consent;
        this.budget = budget;
    }

    /** Confirmed defaults from design section 4.2 and additional-design sections 4.2/7. */
    public static ChatAiConfig defaults() {
        return new ChatAiConfig(
                false,
                Provider.LOCAL,
                new Local("http://127.0.0.1:28895/v1", "gemini-4-hydrogen-high", "", false),
                new Sarashina("https://api.sarashina.ai/v1", "sarashina3-nano", "", false, false),
                new Request(30, 2, 2048, 65536, 0.6, ""),
                new Limits(10, 50, 200),
                new Answer(1200, 25),
                new History(200, 20, 5, 365),
                new Persona(200, DEFAULT_PERSONA_NAME, DEFAULT_PERSONA_TEXT),
                new Knowledge("", false),
                new Consent(90, 300, "v1"),
                new Budget(false, 500L, 5_000_000L, 500_000L, 0L, 0L, 0L));
    }

    /** Loads and clamps plugin config. L1 implements; unknown/invalid values fail closed. */
    public static ChatAiConfig from(FileConfiguration fileConfiguration) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public boolean enabled() {
        return enabled;
    }

    public Provider provider() {
        return provider;
    }

    public Local local() {
        return local;
    }

    public Sarashina sarashina() {
        return sarashina;
    }

    public Request request() {
        return request;
    }

    public Limits limits() {
        return limits;
    }

    public Answer answer() {
        return answer;
    }

    public History history() {
        return history;
    }

    public Persona persona() {
        return persona;
    }

    public Knowledge knowledge() {
        return knowledge;
    }

    public Consent consent() {
        return consent;
    }

    public Budget budget() {
        return budget;
    }

    /** Name of the approved dedicated environment variable for the active provider. */
    public String activeApiKeyEnv() {
        if (provider == Provider.SARASHINA && sarashina != null) {
            return sarashina.apiKeyEnv() == null ? "" : sarashina.apiKeyEnv();
        }
        return local == null || local.apiKeyEnv() == null ? "" : local.apiKeyEnv();
    }
}
