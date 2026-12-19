package dev.fugu.chatai;

import java.net.URI;
import java.util.Optional;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * Immutable B-270 configuration (design section 4.2 plus additional-design sections 1.3, 4.2
 * and 7). Defaults match {@code config.yml}. Secret values are never held here: only the name
 * of an approved environment variable.
 *
 * <p>{@link #from(FileConfiguration)} is strict and fail-closed:
 *
 * <ul>
 *   <li>Missing keys fall back to the {@code config.yml} default for that key.
 *   <li>Present keys with the wrong type (for example a string where a number or boolean is
 *       required) mark the whole configuration invalid: the result is forced to
 *       {@code enabled=false} (docs/persona/help paths in the service layer are unaffected
 *       because they do not depend on {@code enabled}).
 *   <li>An unknown or non-string {@code provider} is rejected the same way; there is never an
 *       implicit route fallback. The stored provider then reads {@code LOCAL} as an inert
 *       placeholder while {@code enabled} stays false, so nothing can be sent.
 *   <li>Numeric values are clamped to the ranges documented in {@code config.yml}.
 *       {@code temperature} is special: non-finite values fall back to {@code 0.6} (per the
 *       design), finite out-of-range values clamp to {@code 0..2}.
 *   <li>The active provider's base URL must be an {@code http}/{@code https} URI without
 *       query, fragment or user-info, its model must be non-blank, and a non-blank
 *       {@code api-key-env} must be a valid environment-variable name. Violations force
 *       {@code enabled=false}; an invalid env name is also cleared. Inactive-provider values
 *       are stored as written and revalidated when that provider becomes active.
 * </ul>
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
        // Null sub-records/strings fall back to the per-section defaults. The default
        // factories below (not defaults()) are used here to avoid constructor recursion.
        this.enabled = enabled;
        this.provider = provider == null ? Provider.LOCAL : provider;
        Local dl = defaultLocal();
        this.local =
                local == null
                        ? dl
                        : new Local(
                                local.baseUrl() == null ? dl.baseUrl() : local.baseUrl(),
                                local.model() == null ? dl.model() : local.model(),
                                local.apiKeyEnv() == null ? "" : local.apiKeyEnv(),
                                local.allowVerifiedLocal());
        Sarashina ds = defaultSarashina();
        this.sarashina =
                sarashina == null
                        ? ds
                        : new Sarashina(
                                sarashina.baseUrl() == null
                                        ? ds.baseUrl()
                                        : sarashina.baseUrl(),
                                sarashina.model() == null ? ds.model() : sarashina.model(),
                                sarashina.apiKeyEnv() == null ? "" : sarashina.apiKeyEnv(),
                                sarashina.externalEnabled(),
                                sarashina.personalData());
        this.request =
                request == null
                        ? defaultRequest()
                        : new Request(
                                request.timeoutSeconds(),
                                request.maxConcurrent(),
                                request.maxCompletionTokens(),
                                request.responseMaxBytes(),
                                request.temperature(),
                                request.reasoningEffort() == null
                                        ? ""
                                        : request.reasoningEffort());
        this.limits = limits == null ? defaultLimits() : limits;
        this.answer = answer == null ? defaultAnswer() : answer;
        this.history = history == null ? defaultHistory() : history;
        Persona dp = defaultPersona();
        this.persona =
                persona == null
                        ? dp
                        : new Persona(
                                persona.maxChars(),
                                persona.defaultName() == null
                                        ? dp.defaultName()
                                        : persona.defaultName(),
                                persona.defaultText() == null
                                        ? dp.defaultText()
                                        : persona.defaultText());
        this.knowledge =
                knowledge == null
                        ? defaultKnowledge()
                        : new Knowledge(
                                knowledge.dir() == null ? "" : knowledge.dir(),
                                knowledge.allowExternalDir());
        Consent dc = defaultConsent();
        this.consent =
                consent == null
                        ? dc
                        : new Consent(
                                consent.validityDays(),
                                consent.nonceTtlSeconds(),
                                consent.policyVersion() == null
                                        ? dc.policyVersion()
                                        : consent.policyVersion());
        this.budget = budget == null ? defaultBudget() : budget;
    }

    private static Local defaultLocal() {
        return new Local("http://127.0.0.1:28895/v1", "gemini-4-hydrogen-high", "", false);
    }

    private static Sarashina defaultSarashina() {
        return new Sarashina("https://api.sarashina.ai/v1", "sarashina3-nano", "", false, false);
    }

    private static Request defaultRequest() {
        return new Request(30, 2, 2048, 65536, 0.6, "");
    }

    private static Limits defaultLimits() {
        return new Limits(10, 50, 200);
    }

    private static Answer defaultAnswer() {
        return new Answer(1200, 25);
    }

    private static History defaultHistory() {
        return new History(200, 20, 5, 365);
    }

    private static Persona defaultPersona() {
        return new Persona(200, DEFAULT_PERSONA_NAME, DEFAULT_PERSONA_TEXT);
    }

    private static Knowledge defaultKnowledge() {
        return new Knowledge("", false);
    }

    private static Consent defaultConsent() {
        return new Consent(90, 300, "v1");
    }

    private static Budget defaultBudget() {
        return new Budget(false, 500L, 5_000_000L, 500_000L, 0L, 0L, 0L);
    }

    /** Confirmed defaults from design section 4.2 and additional-design sections 4.2/7. */
    public static ChatAiConfig defaults() {
        return new ChatAiConfig(
                false,
                Provider.LOCAL,
                defaultLocal(),
                defaultSarashina(),
                defaultRequest(),
                defaultLimits(),
                defaultAnswer(),
                defaultHistory(),
                defaultPersona(),
                defaultKnowledge(),
                defaultConsent(),
                defaultBudget());
    }

    /** Loads and clamps plugin config. Unknown/invalid values fail closed (see class doc). */
    public static ChatAiConfig from(FileConfiguration fileConfiguration) {
        if (fileConfiguration == null) {
            return defaults();
        }
        FileConfiguration cfg = fileConfiguration;
        ChatAiConfig d = defaults();
        Loader loader = new Loader();

        boolean enabledRequested = loader.bool(cfg, "enabled", false);

        Provider provider = Provider.LOCAL;
        boolean providerValid = true;
        Object rawProvider = cfg.get("provider");
        if (rawProvider != null) {
            if (rawProvider instanceof String text) {
                Optional<Provider> parsed = Provider.fromConfigValue(text);
                if (parsed.isPresent()) {
                    provider = parsed.get();
                } else {
                    providerValid = false;
                }
            } else {
                providerValid = false;
            }
        }
        if (!providerValid) {
            loader.invalid = true;
        }

        Local local =
                new Local(
                        loader.string(cfg, "local.base-url", d.local.baseUrl()).strip(),
                        loader.string(cfg, "local.model", d.local.model()).strip(),
                        loader.string(cfg, "local.api-key-env", "").strip(),
                        loader.bool(cfg, "local.allow-verified-local", false));
        Sarashina sarashina =
                new Sarashina(
                        loader
                                .string(cfg, "sarashina.base-url", d.sarashina.baseUrl())
                                .strip(),
                        loader.string(cfg, "sarashina.model", d.sarashina.model()).strip(),
                        loader.string(cfg, "sarashina.api-key-env", "").strip(),
                        loader.bool(cfg, "sarashina.external-enabled", false),
                        loader.bool(cfg, "sarashina.personal-data", false));

        Request request =
                new Request(
                        loader.intRange(cfg, "request.timeout-seconds", 30, 2, 120),
                        loader.intRange(cfg, "request.max-concurrent", 2, 1, 8),
                        loader.intRange(cfg, "request.max-completion-tokens", 2048, 256, 8192),
                        loader.intRange(cfg, "request.response-max-bytes", 65536, 4096, 1_048_576),
                        loader.temperature(cfg, "request.temperature", 0.6),
                        loader.string(cfg, "request.reasoning-effort", "").strip());

        Limits limits =
                new Limits(
                        loader.intRange(cfg, "limits.cooldown-seconds", 10, 0, 600),
                        loader.intRange(cfg, "limits.daily-limit", 50, 1, 1000),
                        loader.intRange(cfg, "limits.max-question-chars", 200, 1, 1000));

        Answer answer =
                new Answer(
                        loader.intRange(cfg, "answer.max-chars", 1200, 200, 8000),
                        loader.intRange(cfg, "answer.max-lines", 25, 5, 100));

        History history =
                new History(
                        loader.intRange(cfg, "history.max-messages-per-player", 200, 20, 2000),
                        loader.intRange(cfg, "history.recent-context-messages", 20, 2, 100),
                        loader.intRange(cfg, "history.related-context-messages", 5, 0, 20),
                        loader.intRange(cfg, "history.retention-days", 365, 1, 3650));

        String personaName =
                loader.string(cfg, "persona.default-name", d.persona.defaultName()).strip();
        if (personaName.isBlank()) {
            personaName = d.persona.defaultName();
        }
        String personaText =
                loader.string(cfg, "persona.default-text", d.persona.defaultText()).strip();
        if (personaText.isBlank()) {
            personaText = d.persona.defaultText();
        }
        Persona persona =
                new Persona(
                        loader.intRange(cfg, "persona.max-chars", 200, 10, 500),
                        personaName,
                        personaText);

        Knowledge knowledge =
                new Knowledge(
                        loader.string(cfg, "knowledge.dir", "").strip(),
                        loader.bool(cfg, "knowledge.allow-external-dir", false));

        String policyVersion =
                loader.string(cfg, "consent.policy-version", d.consent.policyVersion()).strip();
        if (policyVersion.isBlank()) {
            policyVersion = d.consent.policyVersion();
        }
        Consent consent =
                new Consent(
                        loader.intRange(cfg, "consent.validity-days", 90, 1, 365),
                        loader.intRange(cfg, "consent.nonce-ttl-seconds", 300, 10, 600),
                        policyVersion);

        Budget budget =
                new Budget(
                        loader.bool(cfg, "budget.enabled", false),
                        loader.longRange(cfg, "budget.max-requests-per-day", 500L),
                        loader.longRange(cfg, "budget.max-input-tokens-per-day", 5_000_000L),
                        loader.longRange(cfg, "budget.max-output-tokens-per-day", 500_000L),
                        loader.longRange(cfg, "budget.max-cost-micros-per-day", 0L),
                        loader.longRange(cfg, "budget.input-cost-micros-per-mtok", 0L),
                        loader.longRange(cfg, "budget.output-cost-micros-per-mtok", 0L));

        boolean activeRouteValid = true;
        if (provider == Provider.SARASHINA) {
            if (!isValidBaseUrl(sarashina.baseUrl()) || sarashina.model().isBlank()) {
                activeRouteValid = false;
            }
            if (!sarashina.apiKeyEnv().isEmpty() && !isEnvName(sarashina.apiKeyEnv())) {
                activeRouteValid = false;
                sarashina =
                        new Sarashina(
                                sarashina.baseUrl(),
                                sarashina.model(),
                                "",
                                sarashina.externalEnabled(),
                                sarashina.personalData());
            }
        } else {
            if (!isValidBaseUrl(local.baseUrl()) || local.model().isBlank()) {
                activeRouteValid = false;
            }
            if (!local.apiKeyEnv().isEmpty() && !isEnvName(local.apiKeyEnv())) {
                activeRouteValid = false;
                local =
                        new Local(
                                local.baseUrl(),
                                local.model(),
                                "",
                                local.allowVerifiedLocal());
            }
        }

        boolean enabled = enabledRequested && !loader.invalid && activeRouteValid;
        return new ChatAiConfig(
                enabled, provider, local, sarashina, request, limits, answer, history,
                persona, knowledge, consent, budget);
    }

    private static boolean isValidBaseUrl(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(value);
            String scheme = uri.getScheme();
            if (scheme == null
                    || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
                return false;
            }
            String host = uri.getHost();
            if (host == null || host.isEmpty()) {
                return false;
            }
            return uri.getQuery() == null && uri.getFragment() == null && uri.getUserInfo() == null;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static boolean isEnvName(String value) {
        if (value == null || value.isEmpty() || value.length() > 128) {
            return false;
        }
        if (!Character.isLetter(value.charAt(0)) && value.charAt(0) != '_') {
            return false;
        }
        for (int i = 1; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!Character.isLetterOrDigit(c) && c != '_') {
                return false;
            }
        }
        return true;
    }

    /** Strict typed reader over {@link FileConfiguration}; records type errors in {@link #invalid}. */
    private static final class Loader {
        private boolean invalid;

        boolean bool(FileConfiguration cfg, String path, boolean def) {
            Object value = cfg.get(path);
            if (value == null) {
                return def;
            }
            if (value instanceof Boolean b) {
                return b;
            }
            invalid = true;
            return def;
        }

        String string(FileConfiguration cfg, String path, String def) {
            Object value = cfg.get(path);
            if (value == null) {
                return def;
            }
            if (value instanceof String s) {
                return s;
            }
            invalid = true;
            return def;
        }

        int intRange(FileConfiguration cfg, String path, int def, int min, int max) {
            long value = longValue(cfg, path, def);
            if (value < min) {
                return min;
            }
            if (value > max) {
                return max;
            }
            return (int) value;
        }

        long longRange(FileConfiguration cfg, String path, long def) {
            long value = longValue(cfg, path, def);
            return value < 0L ? 0L : value;
        }

        private long longValue(FileConfiguration cfg, String path, long def) {
            Object value = cfg.get(path);
            if (value == null) {
                return def;
            }
            if (value instanceof Integer || value instanceof Long) {
                return ((Number) value).longValue();
            }
            if (value instanceof Double || value instanceof Float) {
                double d = ((Number) value).doubleValue();
                if (!Double.isFinite(d) || d != Math.rint(d)) {
                    invalid = true;
                    return def;
                }
                if (d < Long.MIN_VALUE || d > Long.MAX_VALUE) {
                    invalid = true;
                    return def;
                }
                return (long) d;
            }
            invalid = true;
            return def;
        }

        double temperature(FileConfiguration cfg, String path, double def) {
            Object value = cfg.get(path);
            if (value == null) {
                return def;
            }
            if (value instanceof Number number) {
                double d = number.doubleValue();
                if (!Double.isFinite(d)) {
                    return def;
                }
                if (d < 0.0) {
                    return 0.0;
                }
                if (d > 2.0) {
                    return 2.0;
                }
                return d;
            }
            invalid = true;
            return def;
        }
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
