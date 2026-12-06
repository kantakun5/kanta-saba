package dev.fugu.villager;

import java.util.Locale;
import java.util.Set;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * Pure economy-safe math, clamping, and input sanitization for AI free-text haggling.
 *
 * <p>All haggle discounts are server-authoritative and strictly bounded below by round-trip
 * arbitrage floors against both Oracle and fixed buy prices.
 */
public final class TraderHaggleRules {
    public static final int MIN_TURN_DISCOUNT_DELTA_BPS = -200;
    public static final int MAX_TURN_DISCOUNT_DELTA_BPS = 400;
    public static final int MIN_TURN_MOOD_DELTA = -35;
    public static final int MAX_TURN_MOOD_DELTA = 30;
    public static final int HARD_MAX_DISCOUNT_BPS = 1_000;
    public static final int HARD_MIN_ORACLE_BUY_BPS = 9_200;
    /** Anti-craft-arbitrage Oracle floor for {@code basic: true} bulk crafting raw materials (1.06x). */
    public static final int HARD_MIN_BASIC_ORACLE_BUY_BPS = 10_600;
    public static final int HARD_MIN_FIXED_BUY_BPS = 8_500;
    public static final int BREAKDOWN_MOOD_THRESHOLD = 10;

    public static final Set<String> VALID_EMOTIONS =
            Set.of("NEUTRAL", "HAPPY", "THINKING", "ANNOYED", "DEAL");

    private TraderHaggleRules() {}

    public record HaggleConfig(
            boolean enabled,
            int maxTurnsPerDay,
            int maxDiscountBps,
            int maxMarkupBps,
            int minOracleBuyBps,
            int minBasicOracleBuyBps,
            int minFixedBuyBps,
            long cooldownMs,
            int maxInputChars,
            boolean aiEnabled,
            String aiBaseUrl,
            String aiModel,
            String aiKeyFile,
            String aiKeyEnv,
            String aiReasoningEffort,
            int aiMaxCompletionTokens,
            int aiTimeoutSeconds,
            int aiMaxConcurrent) {

        public HaggleConfig(
                boolean enabled,
                int maxTurnsPerDay,
                int maxDiscountBps,
                int maxMarkupBps,
                int minOracleBuyBps,
                int minFixedBuyBps,
                long cooldownMs,
                int maxInputChars,
                boolean aiEnabled,
                String aiBaseUrl,
                String aiModel,
                String aiKeyFile,
                String aiKeyEnv,
                String aiReasoningEffort,
                int aiMaxCompletionTokens,
                int aiTimeoutSeconds,
                int aiMaxConcurrent) {
            this(
                    enabled,
                    maxTurnsPerDay,
                    maxDiscountBps,
                    maxMarkupBps,
                    minOracleBuyBps,
                    HARD_MIN_BASIC_ORACLE_BUY_BPS,
                    minFixedBuyBps,
                    cooldownMs,
                    maxInputChars,
                    aiEnabled,
                    aiBaseUrl,
                    aiModel,
                    aiKeyFile,
                    aiKeyEnv,
                    aiReasoningEffort,
                    aiMaxCompletionTokens,
                    aiTimeoutSeconds,
                    aiMaxConcurrent);
        }

        public HaggleConfig(
                boolean enabled,
                int maxTurnsPerDay,
                int maxDiscountBps,
                int maxMarkupBps,
                int minOracleBuyBps,
                int minFixedBuyBps,
                long cooldownMs,
                int maxInputChars,
                boolean aiEnabled,
                String aiBaseUrl,
                String aiModel,
                String aiKeyFile,
                int aiTimeoutSeconds,
                int aiMaxConcurrent) {
            this(
                    enabled,
                    maxTurnsPerDay,
                    maxDiscountBps,
                    maxMarkupBps,
                    minOracleBuyBps,
                    HARD_MIN_BASIC_ORACLE_BUY_BPS,
                    minFixedBuyBps,
                    cooldownMs,
                    maxInputChars,
                    aiEnabled,
                    aiBaseUrl,
                    aiModel,
                    aiKeyFile,
                    "SARASHINA_API_KEY",
                    "",
                    512,
                    aiTimeoutSeconds,
                    aiMaxConcurrent);
        }

        public static HaggleConfig defaults() {
            return new HaggleConfig(
                    true,
                    4,
                    1_000,
                    300,
                    9_200,
                    HARD_MIN_BASIC_ORACLE_BUY_BPS,
                    8_500,
                    2_500L,
                    120,
                    true,
                    "https://api.sarashina.ai/v1",
                    "sarashina3-nano",
                    "../../ai-worker/sarashina-api-key.txt",
                    "SARASHINA_API_KEY",
                    "",
                    512,
                    25,
                    6);
        }

        public static HaggleConfig fromConfig(FileConfiguration cfg) {
            if (cfg == null) {
                return defaults();
            }
            ConfigurationSection h = cfg.getConfigurationSection("haggle");
            if (h == null) {
                return defaults();
            }
            HaggleConfig d = defaults();
            ConfigurationSection ai = h.getConfigurationSection("ai");
            boolean aiEnabled = ai != null ? ai.getBoolean("enabled", d.aiEnabled()) : d.aiEnabled();
            String baseUrl = ai != null ? ai.getString("base-url", d.aiBaseUrl()) : d.aiBaseUrl();
            String model = ai != null ? ai.getString("model", d.aiModel()) : d.aiModel();
            String keyFile = ai != null ? ai.getString("api-key-file", d.aiKeyFile()) : d.aiKeyFile();
            String keyEnv = ai != null ? ai.getString("api-key-env", d.aiKeyEnv()) : d.aiKeyEnv();
            String rawEffort = ai != null ? ai.getString("reasoning-effort", d.aiReasoningEffort()) : d.aiReasoningEffort();
            int rawMaxTokens = ai != null ? ai.getInt("max-completion-tokens", d.aiMaxCompletionTokens()) : d.aiMaxCompletionTokens();
            int maxCompletionTokens = rawMaxTokens <= 0 ? 0 : Math.max(1, Math.min(32_768, rawMaxTokens));
            int timeoutSec = ai != null ? Math.max(2, Math.min(60, ai.getInt("timeout-seconds", d.aiTimeoutSeconds()))) : d.aiTimeoutSeconds();
            int maxConcurrent = ai != null ? Math.max(1, Math.min(32, ai.getInt("max-concurrent", d.aiMaxConcurrent()))) : d.aiMaxConcurrent();
            return new HaggleConfig(
                    h.getBoolean("enabled", d.enabled()),
                    Math.max(1, Math.min(20, h.getInt("max-turns-per-day", d.maxTurnsPerDay()))),
                    Math.max(0, Math.min(HARD_MAX_DISCOUNT_BPS, h.getInt("max-discount-bps", d.maxDiscountBps()))),
                    Math.max(0, Math.min(2_000, h.getInt("max-markup-bps", d.maxMarkupBps()))),
                    Math.max(HARD_MIN_ORACLE_BUY_BPS, Math.min(10_000, h.getInt("min-oracle-buy-bps", d.minOracleBuyBps()))),
                    Math.max(HARD_MIN_BASIC_ORACLE_BUY_BPS, Math.min(15_000, h.getInt("min-basic-oracle-buy-bps", d.minBasicOracleBuyBps()))),
                    Math.max(HARD_MIN_FIXED_BUY_BPS, Math.min(10_000, h.getInt("min-fixed-buy-bps", d.minFixedBuyBps()))),
                    Math.max(0L, h.getLong("cooldown-ms", d.cooldownMs())),
                    Math.max(16, Math.min(240, h.getInt("max-input-chars", d.maxInputChars()))),
                    aiEnabled,
                    baseUrl == null || baseUrl.isBlank() ? d.aiBaseUrl() : baseUrl.strip(),
                    model == null || model.isBlank() ? d.aiModel() : model.strip(),
                    keyFile == null || keyFile.isBlank() ? d.aiKeyFile() : keyFile.strip(),
                    keyEnv == null || keyEnv.isBlank() ? d.aiKeyEnv() : keyEnv.strip(),
                    normalizeReasoningEffort(rawEffort),
                    maxCompletionTokens,
                    timeoutSec,
                    maxConcurrent);
        }
    }

    public static String normalizeReasoningEffort(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String norm = raw.strip().toLowerCase(Locale.ROOT);
        return ("low".equals(norm) || "medium".equals(norm) || "high".equals(norm)) ? norm : "";
    }

    public static int clampTurnDiscountDelta(int raw) {
        return Math.max(MIN_TURN_DISCOUNT_DELTA_BPS, Math.min(MAX_TURN_DISCOUNT_DELTA_BPS, raw));
    }

    public static int clampTurnMoodDelta(int raw) {
        return Math.max(MIN_TURN_MOOD_DELTA, Math.min(MAX_TURN_MOOD_DELTA, raw));
    }

    public static int clampTotalDiscountBps(int raw, int maxDiscountBps, int maxMarkupBps) {
        int minBps = -Math.max(0, maxMarkupBps);
        int maxBps = Math.max(0, Math.min(HARD_MAX_DISCOUNT_BPS, maxDiscountBps));
        return Math.max(minBps, Math.min(maxBps, raw));
    }

    public static int clampMood(int rawMood) {
        return Math.max(0, Math.min(100, rawMood));
    }

    public static int initialMood(int tier) {
        return clampMood(50 + Math.max(0, tier) * 5);
    }

    /**
     * Applies {@code tierDiscountBps + haggleDiscountBps} to {@code baseBuyMinor} and strictly
     * enforces round-trip arbitrage floors against Oracle and fixed base prices.
     */
    public static long applyFinalBuyPrice(
            long baseBuyMinor,
            long oracleBaseTotalMinor,
            long fixedBaseMinor,
            int tierDiscountBps,
            int haggleDiscountBps,
            int minOracleBuyBps,
            int minFixedBuyBps) {
        long safeBase = Math.max(1L, baseBuyMinor);
        int combinedBps = Math.min(10_000, tierDiscountBps + haggleDiscountBps);
        long price = Math.max(1L, (long) Math.ceil(safeBase * (10_000 - combinedBps) / 10_000.0));
        if (oracleBaseTotalMinor > 0L) {
            int safeOracleFloorBps = Math.max(HARD_MIN_ORACLE_BUY_BPS, Math.min(10_000, minOracleBuyBps));
            long oracleFloor = (long) Math.ceil(oracleBaseTotalMinor * (safeOracleFloorBps / 10_000.0));
            price = Math.max(price, oracleFloor);
        }
        if (fixedBaseMinor > 0L) {
            int safeFixedFloorBps = Math.max(HARD_MIN_FIXED_BUY_BPS, Math.min(10_000, minFixedBuyBps));
            long fixedFloor = (long) Math.ceil(fixedBaseMinor * (safeFixedFloorBps / 10_000.0));
            price = Math.max(price, fixedFloor);
        }
        return Math.max(1L, price);
    }

    /** Strips control characters, section signs, and prompt delimiter tags from player input. */
    public static String sanitizeInput(String raw, int maxChars) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        int cap = Math.max(1, maxChars);
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), cap));
        boolean prevSpace = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '§' && i + 1 < raw.length()) {
                i++;
                continue;
            }
            if (c == '§' || c == '<' || c == '>' || c == 0x7F) {
                continue;
            }
            if (c < 0x20 || Character.isWhitespace(c)) {
                if (!prevSpace && sb.length() > 0) {
                    sb.append(' ');
                    prevSpace = true;
                }
                continue;
            }
            sb.append(c);
            prevSpace = false;
            if (sb.length() >= cap) {
                break;
            }
        }
        return sb.toString().strip();
    }

    /** Sanitizes AI-generated merchant speech before storing or sending to clients. */
    public static String sanitizeReply(String raw, int maxChars) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        int cap = Math.max(16, maxChars);
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), cap));
        boolean prevSpace = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '§' && i + 1 < raw.length()) {
                i++;
                continue;
            }
            if (c == '§' || c == 0x7F) {
                continue;
            }
            if (c < 0x20 || Character.isWhitespace(c)) {
                if (!prevSpace && sb.length() > 0) {
                    sb.append(' ');
                    prevSpace = true;
                }
                continue;
            }
            sb.append(c);
            prevSpace = false;
            if (sb.length() >= cap) {
                break;
            }
        }
        return sb.toString().strip();
    }

    public static String normalizeEmotion(String raw) {
        if (raw == null || raw.isBlank()) {
            return "NEUTRAL";
        }
        String up = raw.trim().toUpperCase(Locale.ROOT);
        return VALID_EMOTIONS.contains(up) ? up : "NEUTRAL";
    }
}
