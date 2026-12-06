package dev.fugu.cooking.core;

import java.util.Objects;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

/** Immutable configuration for FuguCooking. */
public record CookingConfig(
        String currencyId,
        int currencyScale,
        boolean resourcePackEnabled,
        String resourcePackFile,
        int resourcePackPort,
        String resourcePackHttpPath,
        String resourcePackPublicBaseUrl,
        String resourcePackPrompt,
        boolean resourcePackRequired,
        boolean resourcePackSendOnEnable,
        boolean aiEnabled,
        String aiBaseUrl,
        String aiModel,
        String aiKeyFile,
        String aiKeyEnv,
        String aiReasoningEffort,
        int aiMaxCompletionTokens,
        int aiTimeoutSeconds,
        int aiMaxConcurrent,
        int aiDailyLimit,
        int aiCooldownSeconds,
        int maxFeastsPerPlayer,
        int maxSkilletsPerPlayer,
        int maxCropsPerPlayer,
        int feastBaseServings,
        int feastMaxServings,
        int feastGatheringBonusSeconds,
        int cropStageSeconds,
        long secretDashiCoins,
        long specialSpiceCoins,
        long goldLeafCoins,
        long ironSkilletCoins,
        long milestone10Coins,
        long milestone20Coins,
        long milestone30Coins,
        long milestoneAll3StarCoins,
        String all3StarTitle) {

    public CookingConfig {
        currencyId = blankOr(currencyId, "fugu_coin");
        currencyScale = Math.max(0, Math.min(6, currencyScale));
        resourcePackFile = blankOr(resourcePackFile, "resourcepacks/FuguCooking3D.zip");
        resourcePackPort = Math.max(0, Math.min(65535, resourcePackPort));
        resourcePackHttpPath = blankOr(resourcePackHttpPath, "/FuguCooking3D.zip");
        resourcePackPublicBaseUrl = resourcePackPublicBaseUrl == null ? "" : resourcePackPublicBaseUrl.strip();
        resourcePackPrompt = blankOr(resourcePackPrompt, "Fugu グルメ料理 3D");
        aiBaseUrl = blankOr(aiBaseUrl, "https://api.sarashina.ai/v1");
        aiModel = blankOr(aiModel, "sarashina3-nano");
        aiKeyFile = blankOr(aiKeyFile, "../../ai-worker/sarashina-api-key.txt");
        aiKeyEnv = blankOr(aiKeyEnv, "SARASHINA_API_KEY");
        aiReasoningEffort = aiReasoningEffort == null ? "" : aiReasoningEffort.strip();
        aiMaxCompletionTokens = Math.max(64, Math.min(2048, aiMaxCompletionTokens));
        aiTimeoutSeconds = Math.max(2, Math.min(60, aiTimeoutSeconds));
        aiMaxConcurrent = Math.max(1, Math.min(32, aiMaxConcurrent));
        aiDailyLimit = Math.max(1, Math.min(500, aiDailyLimit));
        aiCooldownSeconds = Math.max(1, Math.min(300, aiCooldownSeconds));
        maxFeastsPerPlayer = Math.max(1, maxFeastsPerPlayer);
        maxSkilletsPerPlayer = Math.max(1, maxSkilletsPerPlayer);
        maxCropsPerPlayer = Math.max(1, maxCropsPerPlayer);
        feastBaseServings = Math.max(1, feastBaseServings);
        feastMaxServings = Math.max(feastBaseServings, feastMaxServings);
        feastGatheringBonusSeconds = Math.max(0, feastGatheringBonusSeconds);
        cropStageSeconds = Math.max(5, cropStageSeconds);
        secretDashiCoins = Math.max(0L, secretDashiCoins);
        specialSpiceCoins = Math.max(0L, specialSpiceCoins);
        goldLeafCoins = Math.max(0L, goldLeafCoins);
        ironSkilletCoins = Math.max(0L, ironSkilletCoins);
        milestone10Coins = Math.max(0L, milestone10Coins);
        milestone20Coins = Math.max(0L, milestone20Coins);
        milestone30Coins = Math.max(0L, milestone30Coins);
        milestoneAll3StarCoins = Math.max(0L, milestoneAll3StarCoins);
        all3StarTitle = blankOr(all3StarTitle, "伝説の三ツ星シェフ");
    }

    public static CookingConfig defaults() {
        return new CookingConfig(
                "fugu_coin",
                2,
                true,
                "resourcepacks/FuguCooking3D.zip",
                0,
                "/FuguCooking3D.zip",
                "",
                "Fugu グルメ料理 3D",
                false,
                true,
                true,
                "https://api.sarashina.ai/v1",
                "sarashina3-nano",
                "../../ai-worker/sarashina-api-key.txt",
                "SARASHINA_API_KEY",
                "",
                384,
                15,
                4,
                30,
                10,
                4,
                4,
                64,
                6,
                8,
                120,
                180,
                100L,
                200L,
                500L,
                500L,
                1_000L,
                3_000L,
                10_000L,
                20_000L,
                "伝説の三ツ星シェフ");
    }

    public static CookingConfig fromConfig(FileConfiguration cfg) {
        if (cfg == null) {
            return defaults();
        }
        CookingConfig d = defaults();
        ConfigurationSection rp = cfg.getConfigurationSection("resource-pack");
        ConfigurationSection ai = cfg.getConfigurationSection("ai");
        ConfigurationSection lim = cfg.getConfigurationSection("limits");
        ConfigurationSection shop = cfg.getConfigurationSection("shop");
        ConfigurationSection rew = cfg.getConfigurationSection("rewards");
        return new CookingConfig(
                cfg.getString("currency-id", d.currencyId()),
                cfg.getInt("currency-scale", d.currencyScale()),
                rp != null ? rp.getBoolean("enabled", d.resourcePackEnabled()) : d.resourcePackEnabled(),
                rp != null ? rp.getString("file", d.resourcePackFile()) : d.resourcePackFile(),
                rp != null ? rp.getInt("http-port", d.resourcePackPort()) : d.resourcePackPort(),
                rp != null ? rp.getString("http-path", d.resourcePackHttpPath()) : d.resourcePackHttpPath(),
                rp != null ? rp.getString("public-base-url", d.resourcePackPublicBaseUrl()) : d.resourcePackPublicBaseUrl(),
                rp != null ? rp.getString("prompt", d.resourcePackPrompt()) : d.resourcePackPrompt(),
                rp != null ? rp.getBoolean("required", d.resourcePackRequired()) : d.resourcePackRequired(),
                rp != null ? rp.getBoolean("send-on-enable", d.resourcePackSendOnEnable()) : d.resourcePackSendOnEnable(),
                ai != null ? ai.getBoolean("enabled", d.aiEnabled()) : d.aiEnabled(),
                ai != null ? ai.getString("base-url", d.aiBaseUrl()) : d.aiBaseUrl(),
                ai != null ? ai.getString("model", d.aiModel()) : d.aiModel(),
                ai != null ? ai.getString("api-key-file", d.aiKeyFile()) : d.aiKeyFile(),
                ai != null ? ai.getString("api-key-env", d.aiKeyEnv()) : d.aiKeyEnv(),
                ai != null ? ai.getString("reasoning-effort", d.aiReasoningEffort()) : d.aiReasoningEffort(),
                ai != null ? ai.getInt("max-completion-tokens", d.aiMaxCompletionTokens()) : d.aiMaxCompletionTokens(),
                ai != null ? ai.getInt("timeout-seconds", d.aiTimeoutSeconds()) : d.aiTimeoutSeconds(),
                ai != null ? ai.getInt("max-concurrent", d.aiMaxConcurrent()) : d.aiMaxConcurrent(),
                ai != null ? ai.getInt("daily-limit", d.aiDailyLimit()) : d.aiDailyLimit(),
                ai != null ? ai.getInt("cooldown-seconds", d.aiCooldownSeconds()) : d.aiCooldownSeconds(),
                lim != null ? lim.getInt("max-feasts-per-player", d.maxFeastsPerPlayer()) : d.maxFeastsPerPlayer(),
                lim != null ? lim.getInt("max-skillets-per-player", d.maxSkilletsPerPlayer()) : d.maxSkilletsPerPlayer(),
                lim != null ? lim.getInt("max-crops-per-player", d.maxCropsPerPlayer()) : d.maxCropsPerPlayer(),
                lim != null ? lim.getInt("feast-base-servings", d.feastBaseServings()) : d.feastBaseServings(),
                lim != null ? lim.getInt("feast-max-servings", d.feastMaxServings()) : d.feastMaxServings(),
                lim != null ? lim.getInt("feast-gathering-bonus-seconds", d.feastGatheringBonusSeconds()) : d.feastGatheringBonusSeconds(),
                lim != null ? lim.getInt("crop-stage-seconds", d.cropStageSeconds()) : d.cropStageSeconds(),
                shop != null ? shop.getLong("secret-dashi-coins", d.secretDashiCoins()) : d.secretDashiCoins(),
                shop != null ? shop.getLong("special-spice-coins", d.specialSpiceCoins()) : d.specialSpiceCoins(),
                shop != null ? shop.getLong("gold-leaf-coins", d.goldLeafCoins()) : d.goldLeafCoins(),
                shop != null ? shop.getLong("iron-skillet-coins", d.ironSkilletCoins()) : d.ironSkilletCoins(),
                rew != null ? rew.getLong("milestone-10-coins", d.milestone10Coins()) : d.milestone10Coins(),
                rew != null ? rew.getLong("milestone-20-coins", d.milestone20Coins()) : d.milestone20Coins(),
                rew != null ? rew.getLong("milestone-30-coins", d.milestone30Coins()) : d.milestone30Coins(),
                rew != null ? rew.getLong("milestone-all-3star-coins", d.milestoneAll3StarCoins()) : d.milestoneAll3StarCoins(),
                rew != null ? rew.getString("all-3star-title", d.all3StarTitle()) : d.all3StarTitle());
    }

    public long toMinor(long coins) {
        if (coins <= 0L) {
            return 0L;
        }
        long factor = 1L;
        for (int i = 0; i < currencyScale; i++) {
            factor = Math.multiplyExact(factor, 10L);
        }
        return Math.multiplyExact(coins, factor);
    }

    public long aiCooldownMs() {
        return aiCooldownSeconds * 1000L;
    }

    private static String blankOr(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return Objects.requireNonNull(fallback);
        }
        return value.strip();
    }
}
