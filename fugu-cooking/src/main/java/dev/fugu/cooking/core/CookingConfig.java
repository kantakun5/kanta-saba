package dev.fugu.cooking.core;

import dev.fugu.cooking.catalog.UtensilType;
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
        String all3StarTitle,
        long aiOverflowCostCoins,
        int maxStationsPerTypePerPlayer,
        int smokerStage1Seconds,
        int smokerStage2Seconds,
        int smokerStage3Seconds,
        long cuttingBoardCoins,
        long stoneOvenCoins,
        long cafeCounterCoins,
        long smokerHearthCoins,
        boolean visualEnabled,
        String visualBaseUrl,
        String visualModel,
        String visualApiKeyFile,
        String visualApiKeyEnv,
        String visualReasoningEffort,
        int visualMaxCompletionTokens,
        int visualTimeoutSeconds,
        int visualMaxConcurrent,
        int visualDailyLimit,
        int visualCooldownSeconds,
        String visualFallbackBaseUrl,
        String visualFallbackModel,
        String visualFallbackApiKeyFile,
        String visualFallbackApiKeyEnv,
        boolean visualAllowExternalUserImageGrid,
        boolean requireFoodTraderUnlock,
        boolean bossDishesEnabled,
        long seedCoins,
        int dailyRequestRequiredCount,
        long dailyRequestRewardCoins) {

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
        aiOverflowCostCoins = Math.max(0L, aiOverflowCostCoins);
        maxStationsPerTypePerPlayer = Math.max(1, maxStationsPerTypePerPlayer);
        smokerStage1Seconds = Math.max(0, smokerStage1Seconds);
        smokerStage2Seconds = Math.max(0, smokerStage2Seconds);
        smokerStage3Seconds = Math.max(0, smokerStage3Seconds);
        cuttingBoardCoins = Math.max(0L, cuttingBoardCoins);
        stoneOvenCoins = Math.max(0L, stoneOvenCoins);
        cafeCounterCoins = Math.max(0L, cafeCounterCoins);
        smokerHearthCoins = Math.max(0L, smokerHearthCoins);
        // B-240 visual AI defaults (config key blankness rules differ: api-key file/env may stay empty)
        visualBaseUrl = blankOr(visualBaseUrl, "http://127.0.0.1:28895/v1");
        visualModel = blankOr(visualModel, "gemini-4-hydrogen-high");
        visualApiKeyFile = visualApiKeyFile == null ? "" : visualApiKeyFile.strip();
        visualApiKeyEnv = visualApiKeyEnv == null ? "" : visualApiKeyEnv.strip();
        visualReasoningEffort = visualReasoningEffort == null ? "" : visualReasoningEffort.strip();
        visualMaxCompletionTokens = Math.max(64, Math.min(32768, visualMaxCompletionTokens));
        visualTimeoutSeconds = Math.max(2, Math.min(300, visualTimeoutSeconds));
        visualMaxConcurrent = Math.max(1, Math.min(32, visualMaxConcurrent));
        visualDailyLimit = Math.max(0, Math.min(500, visualDailyLimit));
        visualCooldownSeconds = Math.max(0, Math.min(600, visualCooldownSeconds));
        visualFallbackBaseUrl = visualFallbackBaseUrl == null ? "" : visualFallbackBaseUrl.strip();
        visualFallbackModel = visualFallbackModel == null ? "" : visualFallbackModel.strip();
        visualFallbackApiKeyFile = visualFallbackApiKeyFile == null ? "" : visualFallbackApiKeyFile.strip();
        visualFallbackApiKeyEnv = visualFallbackApiKeyEnv == null ? "" : visualFallbackApiKeyEnv.strip();
        // B-262 gathering flow defaults (100C seeds / 3 items / 250C reward).
        seedCoins = Math.max(0L, seedCoins);
        dailyRequestRequiredCount = Math.max(1, Math.min(64, dailyRequestRequiredCount));
        dailyRequestRewardCoins = Math.max(0L, dailyRequestRewardCoins);
    }

    /**
     * Backwards-compatible pre-B-185 constructor (37 arguments).
     * New fields take their B-185 v2 defaults (AI overflow 100C, station limit 4,
     * smoker stages 120/240/360s, utensil prices 500/800/400/600C).
     */
    public CookingConfig(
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
        this(
                currencyId,
                currencyScale,
                resourcePackEnabled,
                resourcePackFile,
                resourcePackPort,
                resourcePackHttpPath,
                resourcePackPublicBaseUrl,
                resourcePackPrompt,
                resourcePackRequired,
                resourcePackSendOnEnable,
                aiEnabled,
                aiBaseUrl,
                aiModel,
                aiKeyFile,
                aiKeyEnv,
                aiReasoningEffort,
                aiMaxCompletionTokens,
                aiTimeoutSeconds,
                aiMaxConcurrent,
                aiDailyLimit,
                aiCooldownSeconds,
                maxFeastsPerPlayer,
                maxSkilletsPerPlayer,
                maxCropsPerPlayer,
                feastBaseServings,
                feastMaxServings,
                feastGatheringBonusSeconds,
                cropStageSeconds,
                secretDashiCoins,
                specialSpiceCoins,
                goldLeafCoins,
                ironSkilletCoins,
                milestone10Coins,
                milestone20Coins,
                milestone30Coins,
                milestoneAll3StarCoins,
                all3StarTitle,
                100L,
                4,
                120,
                240,
                360,
                500L,
                800L,
                400L,
                600L,
                true,
                "http://127.0.0.1:28895/v1",
                "gemini-4-hydrogen-high",
                "",
                "FUGU_VISUAL_AI_API_KEY",
                "high",
                12288,
                90,
                2,
                10,
                30,
                "",
                "",
                "",
                "",
                false,
                true,
                false,
                100L,
                3,
                250L);
    }

    /**
     * Backwards-compatible pre-B-240 constructor (44 arguments, the pre-visual canonical form
     * before the B-185 utensil fields were appended by {@link #CookingConfig} canonical).
     * Visual/shop fields take their B-240 defaults.
     */
    public CookingConfig(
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
            String all3StarTitle,
            long aiOverflowCostCoins,
            int maxStationsPerTypePerPlayer,
            int smokerStage1Seconds,
            int smokerStage2Seconds,
            int smokerStage3Seconds,
            long cuttingBoardCoins,
            long stoneOvenCoins,
            long cafeCounterCoins,
            long smokerHearthCoins) {
        this(
                currencyId, currencyScale, resourcePackEnabled, resourcePackFile, resourcePackPort,
                resourcePackHttpPath, resourcePackPublicBaseUrl, resourcePackPrompt,
                resourcePackRequired, resourcePackSendOnEnable, aiEnabled, aiBaseUrl, aiModel,
                aiKeyFile, aiKeyEnv, aiReasoningEffort, aiMaxCompletionTokens, aiTimeoutSeconds,
                aiMaxConcurrent, aiDailyLimit, aiCooldownSeconds, maxFeastsPerPlayer,
                maxSkilletsPerPlayer, maxCropsPerPlayer, feastBaseServings, feastMaxServings,
                feastGatheringBonusSeconds, cropStageSeconds, secretDashiCoins, specialSpiceCoins,
                goldLeafCoins, ironSkilletCoins, milestone10Coins, milestone20Coins,
                milestone30Coins, milestoneAll3StarCoins, all3StarTitle, aiOverflowCostCoins,
                maxStationsPerTypePerPlayer, smokerStage1Seconds, smokerStage2Seconds,
                smokerStage3Seconds, cuttingBoardCoins, stoneOvenCoins, cafeCounterCoins,
                smokerHearthCoins, true, "http://127.0.0.1:28895/v1", "gemini-4-hydrogen-high",
                "", "FUGU_VISUAL_AI_API_KEY", "high", 12288, 90, 2, 10, 30, "", "", "", "", false, true, false,
                100L, 3, 250L);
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
                0L,
                0L,
                0L,
                0L,
                "伝説の三ツ星シェフ",
                100L,
                4,
                120,
                240,
                360,
                500L,
                800L,
                400L,
                600L,
                true,
                "http://127.0.0.1:28895/v1",
                "gemini-4-hydrogen-high",
                "",
                "FUGU_VISUAL_AI_API_KEY",
                "high",
                12288,
                90,
                2,
                10,
                30,
                "",
                "",
                "",
                "",
                false,
                true,
                false,
                100L,
                3,
                250L);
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
        ConfigurationSection bossDishes = cfg.getConfigurationSection("boss-dishes");
        ConfigurationSection daily = cfg.getConfigurationSection("daily-request");
        ConfigurationSection vis = ai != null ? ai.getConfigurationSection("visual") : null;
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
                rew != null ? rew.getString("all-3star-title", d.all3StarTitle()) : d.all3StarTitle(),
                ai != null ? ai.getLong("overflow-cost-coins", d.aiOverflowCostCoins()) : d.aiOverflowCostCoins(),
                lim != null ? lim.getInt("max-stations-per-type-per-player", d.maxStationsPerTypePerPlayer()) : d.maxStationsPerTypePerPlayer(),
                lim != null ? lim.getInt("smoker-stage1-seconds", d.smokerStage1Seconds()) : d.smokerStage1Seconds(),
                lim != null ? lim.getInt("smoker-stage2-seconds", d.smokerStage2Seconds()) : d.smokerStage2Seconds(),
                lim != null ? lim.getInt("smoker-stage3-seconds", d.smokerStage3Seconds()) : d.smokerStage3Seconds(),
                shop != null ? shop.getLong("cutting-board-coins", d.cuttingBoardCoins()) : d.cuttingBoardCoins(),
                shop != null ? shop.getLong("stone-oven-coins", d.stoneOvenCoins()) : d.stoneOvenCoins(),
                shop != null ? shop.getLong("cafe-counter-coins", d.cafeCounterCoins()) : d.cafeCounterCoins(),
                shop != null ? shop.getLong("smoker-hearth-coins", d.smokerHearthCoins()) : d.smokerHearthCoins(),
                vis != null ? vis.getBoolean("enabled", d.visualEnabled()) : d.visualEnabled(),
                vis != null ? vis.getString("base-url", d.visualBaseUrl()) : d.visualBaseUrl(),
                vis != null ? vis.getString("model", d.visualModel()) : d.visualModel(),
                vis != null ? vis.getString("api-key-file", d.visualApiKeyFile()) : d.visualApiKeyFile(),
                vis != null ? vis.getString("api-key-env", d.visualApiKeyEnv()) : d.visualApiKeyEnv(),
                vis != null ? vis.getString("reasoning-effort", d.visualReasoningEffort()) : d.visualReasoningEffort(),
                vis != null ? vis.getInt("max-completion-tokens", d.visualMaxCompletionTokens()) : d.visualMaxCompletionTokens(),
                vis != null ? vis.getInt("timeout-seconds", d.visualTimeoutSeconds()) : d.visualTimeoutSeconds(),
                vis != null ? vis.getInt("max-concurrent", d.visualMaxConcurrent()) : d.visualMaxConcurrent(),
                vis != null ? vis.getInt("daily-limit", d.visualDailyLimit()) : d.visualDailyLimit(),
                vis != null ? vis.getInt("cooldown-seconds", d.visualCooldownSeconds()) : d.visualCooldownSeconds(),
                vis != null ? vis.getString("fallback-base-url", d.visualFallbackBaseUrl()) : d.visualFallbackBaseUrl(),
                vis != null ? vis.getString("fallback-model", d.visualFallbackModel()) : d.visualFallbackModel(),
                vis != null ? vis.getString("fallback-api-key-file", d.visualFallbackApiKeyFile()) : d.visualFallbackApiKeyFile(),
                vis != null ? vis.getString("fallback-api-key-env", d.visualFallbackApiKeyEnv()) : d.visualFallbackApiKeyEnv(),
                vis != null ? vis.getBoolean("allow-external-user-image-grid", d.visualAllowExternalUserImageGrid()) : d.visualAllowExternalUserImageGrid(),
                shop != null ? shop.getBoolean("require-food-trader-unlock", d.requireFoodTraderUnlock()) : d.requireFoodTraderUnlock(),
                bossDishes != null ? bossDishes.getBoolean("enabled", d.bossDishesEnabled()) : d.bossDishesEnabled(),
                shop != null ? shop.getLong("seed-coins", d.seedCoins()) : d.seedCoins(),
                daily != null ? daily.getInt("required-count", d.dailyRequestRequiredCount()) : d.dailyRequestRequiredCount(),
                daily != null ? daily.getLong("reward-coins", d.dailyRequestRewardCoins()) : d.dailyRequestRewardCoins());
    }

    /** Shop price (coins) for a placeable utensil; 0 for null. */
    public long utensilPriceCoins(UtensilType type) {
        if (type == null) {
            return 0L;
        }
        return switch (type) {
            case IRON_SKILLET -> ironSkilletCoins;
            case CUTTING_BOARD -> cuttingBoardCoins;
            case STONE_OVEN -> stoneOvenCoins;
            case CAFE_COUNTER -> cafeCounterCoins;
            case SMOKER_HEARTH -> smokerHearthCoins;
        };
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

    public long visualCooldownMs() {
        return visualCooldownSeconds * 1000L;
    }

    private static String blankOr(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return Objects.requireNonNull(fallback);
        }
        return value.strip();
    }
}
