package dev.fugu.paper.reward;

import dev.fugu.paper.ticket.GachaTicketRarity;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

/** Advancement key → coin + optional gacha ticket, with category defaults for all vanilla. */
public final class AchievementRewardConfig {
    private final boolean coverAll;
    private final boolean skipRecipes;
    private final boolean skipRoots;
    private final Map<String, RewardSpec> defaultsByCategory;
    private final Map<String, RewardSpec> rewardsByAdvancement;

    public AchievementRewardConfig(Map<String, RewardSpec> rewardsByAdvancement) {
        this(false, true, true, Map.of(), rewardsByAdvancement);
    }

    public AchievementRewardConfig(
            boolean coverAll,
            boolean skipRecipes,
            boolean skipRoots,
            Map<String, RewardSpec> defaultsByCategory,
            Map<String, RewardSpec> rewardsByAdvancement) {
        this.coverAll = coverAll;
        this.skipRecipes = skipRecipes;
        this.skipRoots = skipRoots;
        this.defaultsByCategory =
                Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(defaultsByCategory)));
        this.rewardsByAdvancement =
                Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(rewardsByAdvancement)));
    }

    public boolean coverAll() {
        return coverAll;
    }

    public Map<String, RewardSpec> rewardsByAdvancement() {
        return rewardsByAdvancement;
    }

    public Optional<RewardSpec> rewardFor(String advancementKey) {
        String key = normalizeKey(advancementKey);
        if (!isEligible(key)) {
            return Optional.empty();
        }
        RewardSpec override = rewardsByAdvancement.get(key);
        if (override != null) {
            return Optional.of(override);
        }
        if (!coverAll) {
            return Optional.empty();
        }
        String category = categoryOf(key);
        RewardSpec byCat = defaultsByCategory.get(category);
        if (byCat != null && byCat.hasAnyReward()) {
            return Optional.of(byCat);
        }
        RewardSpec other = defaultsByCategory.get("other");
        if (other != null && other.hasAnyReward()) {
            return Optional.of(other);
        }
        return Optional.empty();
    }

    public long coinMinorFor(String advancementKey) {
        return rewardFor(advancementKey).map(RewardSpec::coinMinor).orElse(0L);
    }

    public boolean hasReward(String advancementKey) {
        return rewardFor(advancementKey).filter(RewardSpec::hasAnyReward).isPresent();
    }

    public boolean isEligible(String advancementKey) {
        String key = normalizeKey(advancementKey);
        if (key.isEmpty()) {
            return false;
        }
        String category = categoryOf(key);
        if (skipRecipes && "recipes".equals(category)) {
            return false;
        }
        if (skipRoots && isRoot(key)) {
            return false;
        }
        return true;
    }

    public static AchievementRewardConfig fromPluginConfig(FileConfiguration config) {
        boolean coverAll = config.getBoolean("achievement-cover-all", true);
        boolean skipRecipes = config.getBoolean("achievement-skip-recipes", true);
        boolean skipRoots = config.getBoolean("achievement-skip-roots", true);
        Map<String, RewardSpec> defaults =
                parseRewardMap(config.getConfigurationSection("achievement-defaults"));
        Map<String, RewardSpec> overrides =
                parseRewardMap(config.getConfigurationSection("achievement-rewards"));
        return new AchievementRewardConfig(coverAll, skipRecipes, skipRoots, defaults, overrides);
    }

    public static AchievementRewardConfig fromSection(ConfigurationSection section) {
        return new AchievementRewardConfig(false, true, true, Map.of(), parseRewardMap(section));
    }

    static Map<String, RewardSpec> parseRewardMap(ConfigurationSection section) {
        Map<String, RewardSpec> map = new LinkedHashMap<>();
        if (section == null) {
            return map;
        }
        for (String key : section.getKeys(false)) {
            ConfigurationSection entry = section.getConfigurationSection(key);
            long minor;
            String rarityRaw;
            int ticketCount;
            if (entry != null) {
                minor = entry.getLong("amount-minor", 0L);
                rarityRaw = entry.getString("ticket-rarity", "");
                ticketCount = entry.getInt("ticket-count", 0);
            } else {
                minor = section.getLong(key, 0L);
                rarityRaw = "";
                ticketCount = 0;
            }
            if (minor < 0L) {
                continue;
            }
            GachaTicketRarity rarity = parseRarity(rarityRaw);
            if (ticketCount < 0) {
                ticketCount = 0;
            }
            if (rarity == null) {
                ticketCount = 0;
            } else if (ticketCount <= 0) {
                ticketCount = 1;
            }
            RewardSpec spec = new RewardSpec(minor, rarity, ticketCount);
            if (spec.hasAnyReward()) {
                map.put(normalizeKey(key), spec);
            }
        }
        return map;
    }

    public static String normalizeKey(String advancementKey) {
        return advancementKey.trim().toLowerCase(Locale.ROOT);
    }

    public static String categoryOf(String advancementKey) {
        String key = normalizeKey(advancementKey);
        int colon = key.indexOf(':');
        String path = colon >= 0 ? key.substring(colon + 1) : key;
        int slash = path.indexOf('/');
        return slash >= 0 ? path.substring(0, slash) : path;
    }

    public static boolean isRoot(String advancementKey) {
        String key = normalizeKey(advancementKey);
        return key.endsWith("/root") || key.endsWith(":root");
    }

    public static String idempotencyKey(String playerUuid, String advancementKey) {
        return "achievement:" + playerUuid + ":" + normalizeKey(advancementKey);
    }

    public static String ticketIdempotencyKey(String playerUuid, String advancementKey) {
        return idempotencyKey(playerUuid, advancementKey) + "-ticket";
    }

    private static GachaTicketRarity parseRarity(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return GachaTicketRarity.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    public record RewardSpec(long coinMinor, GachaTicketRarity ticketRarity, int ticketCount) {
        public RewardSpec {
            if (coinMinor < 0L) {
                throw new IllegalArgumentException("coinMinor must be >= 0");
            }
            if (ticketCount < 0) {
                throw new IllegalArgumentException("ticketCount must be >= 0");
            }
            if (ticketCount > 0 && ticketRarity == null) {
                throw new IllegalArgumentException("ticketRarity required when ticketCount > 0");
            }
        }

        public boolean hasAnyReward() {
            return coinMinor > 0L || hasTicket();
        }

        public boolean hasTicket() {
            return ticketRarity != null && ticketCount > 0;
        }
    }
}
