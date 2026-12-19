package dev.fugu.tv.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * Parsed FuguTv config with fail-closed defaults and physical feature seals.
 * Wave 2B matrix: the general JAR follows config only for PURCHASE and
 * PUBLIC_HISTORY (the other five features stay physically OFF); the verify JAR
 * follows config only for VERIFY_HARNESS (the gate is still required) and keeps
 * the other six features OFF. EXTERNAL_CATALOG, ADMIN_ISSUE, ADMIN_NO_RETURN
 * and AUTO_REFUND stay physically OFF in both JARs.
 */
public final class TvPluginConfig {

    public enum Feature {
        PURCHASE("purchase.enabled"),
        VERIFY_HARNESS("purchase.verify-harness-enabled"),
        EXTERNAL_CATALOG("external-catalog.enabled"),
        PUBLIC_HISTORY("public-history.enabled"),
        ADMIN_ISSUE("admin.issue-commands-enabled"),
        ADMIN_NO_RETURN("admin.no-return-remove-enabled"),
        AUTO_REFUND("purchase.auto-refund-on-delivery-failure");

        private final String key;
        Feature(String key) { this.key = key; }
        public String key() { return key; }
    }

    public record ApprovedPlugin(String name, String version, String jarSha256) {}

    public record WorldProtectionPolicy(List<String> requiredRegionProviders,
            boolean allowEmptyRequiredProviders, String emptyProvidersJustification) {
        public WorldProtectionPolicy {
            requiredRegionProviders = requiredRegionProviders == null ? List.of() : List.copyOf(requiredRegionProviders);
            emptyProvidersJustification = emptyProvidersJustification == null ? "" : emptyProvidersJustification;
        }
        /** Empty required list is never proof of safety by itself. */
        public boolean approved() {
            return !requiredRegionProviders.isEmpty()
                    || (allowEmptyRequiredProviders && !emptyProvidersJustification.isBlank());
        }
    }

    private final String currencyId;
    private final int currencyScale;
    private final Map<Feature, Boolean> rawEnabled;
    private final long quoteTtlMs;
    private final String catalogGeneration;
    private final String townSpawnHint;
    private final int playerMaxTvs;
    private final int adminMaxTvs;
    private final int queueMaxTotal;
    private final int queueMaxPerNonOwner;
    private final int audioDefaultRadius;
    private final int audioMinRadius;
    private final int audioMaxRadius;
    private final int nearbyRadiusBlocks;
    private final double interactionMaxControlRadiusBlocks;
    private final int policySchemaVersion;
    private final List<String> disallowedWorldPrefixes;
    private final List<String> disallowedWorlds;
    private final double maxReachBlocks;
    private final long protectionFreshnessMaxMs;
    private final long protectionAdapterMaxMicros;
    private final long protectionTotalMaxMicros;
    private final List<ApprovedPlugin> approvedNonRegionPlugins;
    private final Map<String, WorldProtectionPolicy> worldProtectionPolicies;
    private final int publicHistoryMaxEntries;
    private final int publicHistoryRetentionDays;

    private TvPluginConfig(Builder b) {
        this.currencyId = b.currencyId;
        this.currencyScale = b.currencyScale;
        this.rawEnabled = Map.copyOf(b.rawEnabled);
        this.quoteTtlMs = b.quoteTtlMs;
        this.catalogGeneration = b.catalogGeneration;
        this.townSpawnHint = b.townSpawnHint;
        this.playerMaxTvs = b.playerMaxTvs;
        this.adminMaxTvs = b.adminMaxTvs;
        this.queueMaxTotal = b.queueMaxTotal;
        this.queueMaxPerNonOwner = b.queueMaxPerNonOwner;
        this.audioDefaultRadius = b.audioDefaultRadius;
        this.audioMinRadius = b.audioMinRadius;
        this.audioMaxRadius = b.audioMaxRadius;
        this.nearbyRadiusBlocks = b.nearbyRadiusBlocks;
        this.interactionMaxControlRadiusBlocks = b.interactionMaxControlRadiusBlocks;
        this.policySchemaVersion = b.policySchemaVersion;
        this.disallowedWorldPrefixes = List.copyOf(b.disallowedWorldPrefixes);
        this.disallowedWorlds = List.copyOf(b.disallowedWorlds);
        this.maxReachBlocks = b.maxReachBlocks;
        this.protectionFreshnessMaxMs = b.protectionFreshnessMaxMs;
        this.protectionAdapterMaxMicros = b.protectionAdapterMaxMicros;
        this.protectionTotalMaxMicros = b.protectionTotalMaxMicros;
        this.approvedNonRegionPlugins = List.copyOf(b.approvedNonRegionPlugins);
        this.worldProtectionPolicies = Map.copyOf(b.worldProtectionPolicies);
        this.publicHistoryMaxEntries = b.publicHistoryMaxEntries;
        this.publicHistoryRetentionDays = b.publicHistoryRetentionDays;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private String currencyId = "fugu_coin";
        private int currencyScale = 2;
        private final Map<Feature, Boolean> rawEnabled = new LinkedHashMap<>();
        private long quoteTtlMs = 60_000L;
        private String catalogGeneration = "b234b-v1";
        private String townSpawnHint = "";
        private int playerMaxTvs = 3;
        private int adminMaxTvs = 20;
        private int queueMaxTotal = 50;
        private int queueMaxPerNonOwner = 10;
        private int audioDefaultRadius = 24;
        private int audioMinRadius = 12;
        private int audioMaxRadius = 36;
        private int nearbyRadiusBlocks = 36;
        private double interactionMaxControlRadiusBlocks = 12.0d;
        private int policySchemaVersion = 1;
        private List<String> disallowedWorldPrefixes = new ArrayList<>(List.of("fugu_raid", "fugu_hunt_arena"));
        private List<String> disallowedWorlds = new ArrayList<>();
        private double maxReachBlocks = 5.5d;
        private long protectionFreshnessMaxMs = 5_000L;
        private long protectionAdapterMaxMicros = 5_000L;
        private long protectionTotalMaxMicros = 15_000L;
        private List<ApprovedPlugin> approvedNonRegionPlugins = new ArrayList<>();
        private Map<String, WorldProtectionPolicy> worldProtectionPolicies = new LinkedHashMap<>();
        private int publicHistoryMaxEntries = 50;
        private int publicHistoryRetentionDays = 30;

        public Builder currencyId(String v) { this.currencyId = v; return this; }
        public Builder currencyScale(int v) { this.currencyScale = v; return this; }
        public Builder feature(Feature f, boolean v) { rawEnabled.put(f, v); return this; }
        public Builder quoteTtlMs(long v) { this.quoteTtlMs = v; return this; }
        public Builder catalogGeneration(String v) { this.catalogGeneration = v; return this; }
        public Builder townSpawnHint(String v) { this.townSpawnHint = v == null ? "" : v; return this; }
        public Builder playerMaxTvs(int v) { this.playerMaxTvs = v; return this; }
        public Builder adminMaxTvs(int v) { this.adminMaxTvs = v; return this; }
        public Builder queueMaxTotal(int v) { this.queueMaxTotal = v; return this; }
        public Builder queueMaxPerNonOwner(int v) { this.queueMaxPerNonOwner = v; return this; }
        public Builder audioDefaultRadius(int v) { this.audioDefaultRadius = v; return this; }
        public Builder audioMinRadius(int v) { this.audioMinRadius = v; return this; }
        public Builder audioMaxRadius(int v) { this.audioMaxRadius = v; return this; }
        public Builder nearbyRadiusBlocks(int v) { this.nearbyRadiusBlocks = v; return this; }
        public Builder interactionMaxControlRadiusBlocks(double v) { this.interactionMaxControlRadiusBlocks = v; return this; }
        public Builder policySchemaVersion(int v) { this.policySchemaVersion = v; return this; }
        public Builder disallowedWorldPrefixes(List<String> v) { this.disallowedWorldPrefixes = new ArrayList<>(v); return this; }
        public Builder disallowedWorlds(List<String> v) { this.disallowedWorlds = new ArrayList<>(v); return this; }
        public Builder maxReachBlocks(double v) { this.maxReachBlocks = v; return this; }
        public Builder protectionFreshnessMaxMs(long v) { this.protectionFreshnessMaxMs = v; return this; }
        public Builder protectionAdapterMaxMicros(long v) { this.protectionAdapterMaxMicros = v; return this; }
        public Builder protectionTotalMaxMicros(long v) { this.protectionTotalMaxMicros = v; return this; }
        public Builder approvedNonRegionPlugins(List<ApprovedPlugin> v) { this.approvedNonRegionPlugins = new ArrayList<>(v); return this; }
        public Builder worldProtectionPolicies(Map<String, WorldProtectionPolicy> v) { this.worldProtectionPolicies = new LinkedHashMap<>(v); return this; }
        public Builder publicHistoryMaxEntries(int v) { this.publicHistoryMaxEntries = v; return this; }
        public Builder publicHistoryRetentionDays(int v) { this.publicHistoryRetentionDays = v; return this; }
        public TvPluginConfig build() { return new TvPluginConfig(this); }
    }

    public static TvPluginConfig fromFileConfiguration(FileConfiguration cfg) {
        Builder b = builder();
        if (cfg == null) {
            b.policySchemaVersion = -1;
            return b.build();
        }
        b.currencyId = cfg.getString("currency-id", "fugu_coin");
        b.currencyScale = cfg.getInt("currency-scale", 2);
        for (Feature f : Feature.values()) {
            if (cfg.contains(f.key())) {
                b.feature(f, cfg.getBoolean(f.key(), false));
            }
        }
        b.quoteTtlMs = cfg.getLong("purchase.quote-ttl-ms", 60_000L);
        b.catalogGeneration = cfg.getString("purchase.catalog-generation", "b234b-v1");
        b.townSpawnHint = cfg.getString("purchase.town-spawn-hint", "");
        b.playerMaxTvs = cfg.getInt("limits.player-max-tvs", 3);
        b.adminMaxTvs = cfg.getInt("limits.admin-max-tvs", 20);
        b.queueMaxTotal = cfg.getInt("limits.queue-max-total", 50);
        b.queueMaxPerNonOwner = cfg.getInt("limits.queue-max-per-non-owner", 10);
        b.audioDefaultRadius = cfg.getInt("audio.default-radius-blocks", 24);
        b.audioMinRadius = cfg.getInt("audio.min-radius-blocks", 12);
        b.audioMaxRadius = cfg.getInt("audio.max-radius-blocks", 36);
        b.nearbyRadiusBlocks = cfg.getInt("subscription.nearby-radius-blocks", 36);
        b.interactionMaxControlRadiusBlocks = cfg.getDouble("interaction.max-control-radius-blocks", 12.0d);
        b.policySchemaVersion = cfg.contains("placement.policy-schema-version")
                ? cfg.getInt("placement.policy-schema-version", -1) : -1;
        b.disallowedWorldPrefixes = cfg.getStringList("placement.disallowed-world-prefixes");
        b.disallowedWorlds = cfg.getStringList("placement.disallowed-worlds");
        b.maxReachBlocks = cfg.getDouble("placement.max-reach-blocks", 5.5d);
        b.protectionFreshnessMaxMs = cfg.getLong("placement.protection-freshness-max-ms", 5_000L);
        b.protectionAdapterMaxMicros = cfg.getLong("placement.protection-adapter-max-micros", 5_000L);
        b.protectionTotalMaxMicros = cfg.getLong("placement.protection-total-max-micros", 15_000L);
        List<ApprovedPlugin> approved = new ArrayList<>();
        for (Map<?, ?> m : cfg.getMapList("placement.approved-non-region-plugins")) {
            approved.add(new ApprovedPlugin(str(m.get("name")), str(m.get("version")), str(m.get("jarSha256"))));
        }
        b.approvedNonRegionPlugins = approved;
        Map<String, WorldProtectionPolicy> policies = new LinkedHashMap<>();
        ConfigurationSection section = cfg.getConfigurationSection("placement.world-protection-policies");
        if (section != null) {
            for (String world : section.getKeys(false)) {
                ConfigurationSection ws = section.getConfigurationSection(world);
                if (ws == null) {
                    continue;
                }
                policies.put(world, new WorldProtectionPolicy(
                        ws.getStringList("requiredRegionProviders"),
                        ws.getBoolean("allowEmptyRequiredProviders", false),
                        ws.getString("emptyProvidersJustification", "")));
            }
        }
        b.worldProtectionPolicies = policies;
        b.publicHistoryMaxEntries = cfg.getInt("public-history.max-entries", 50);
        b.publicHistoryRetentionDays = cfg.getInt("public-history.retention-days", 30);
        return b.build();
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    /**
     * Effective feature state after the Wave 2B physical seals. General JAR:
     * PURCHASE and PUBLIC_HISTORY follow config, the other five features are
     * always OFF. Verify JAR: only VERIFY_HARNESS follows config (the gate is
     * still required at use sites), the other six features are always OFF.
     */
    public boolean effectiveEnabled(Feature feature, boolean verifyCompiled) {
        if (feature == null) {
            return false;
        }
        boolean raw = rawEnabled.getOrDefault(feature, false);
        if (!verifyCompiled) {
            return raw && (feature == Feature.PURCHASE || feature == Feature.PUBLIC_HISTORY);
        }
        return raw && feature == Feature.VERIFY_HARNESS;
    }

    public boolean isPhysicallySealedOff(Feature feature, boolean verifyCompiled) {
        return !effectiveEnabled(feature, verifyCompiled);
    }

    public boolean rawEnabled(Feature feature) {
        return rawEnabled.getOrDefault(feature, false);
    }

    public boolean verifyHarnessConfigEnabled() {
        return rawEnabled.getOrDefault(Feature.VERIFY_HARNESS, false);
    }

    public boolean worldDisallowed(String worldName) {
        if (worldName == null) {
            return true;
        }
        if (disallowedWorlds.contains(worldName)) {
            return true;
        }
        for (String prefix : disallowedWorldPrefixes) {
            if (prefix != null && !prefix.isBlank() && worldName.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    public WorldProtectionPolicy worldPolicy(String worldName) {
        return worldName == null ? null : worldProtectionPolicies.get(worldName);
    }

    public boolean worldApproved(String worldName) {
        if (policySchemaVersion != 1 || worldDisallowed(worldName)) {
            return false;
        }
        WorldProtectionPolicy p = worldPolicy(worldName);
        return p != null && p.approved();
    }

    public String currencyId() { return currencyId; }
    public int currencyScale() { return currencyScale; }
    public long quoteTtlMs() { return quoteTtlMs; }
    public String catalogGeneration() { return catalogGeneration; }
    public String townSpawnHint() { return townSpawnHint; }
    public int playerMaxTvs() { return playerMaxTvs; }
    public int adminMaxTvs() { return adminMaxTvs; }
    public int queueMaxTotal() { return queueMaxTotal; }
    public int queueMaxPerNonOwner() { return queueMaxPerNonOwner; }
    public int audioDefaultRadius() { return audioDefaultRadius; }
    public int audioMinRadius() { return audioMinRadius; }
    public int audioMaxRadius() { return audioMaxRadius; }
    public int nearbyRadiusBlocks() { return nearbyRadiusBlocks; }
    public double interactionMaxControlRadiusBlocks() { return interactionMaxControlRadiusBlocks; }
    public int policySchemaVersion() { return policySchemaVersion; }
    public List<String> disallowedWorldPrefixes() { return disallowedWorldPrefixes; }
    public List<String> disallowedWorlds() { return disallowedWorlds; }
    public double maxReachBlocks() { return maxReachBlocks; }
    public long protectionFreshnessMaxMs() { return protectionFreshnessMaxMs; }
    public long protectionAdapterMaxMicros() { return protectionAdapterMaxMicros; }
    public long protectionTotalMaxMicros() { return protectionTotalMaxMicros; }
    public List<ApprovedPlugin> approvedNonRegionPlugins() { return approvedNonRegionPlugins; }
    public Map<String, WorldProtectionPolicy> worldProtectionPolicies() { return worldProtectionPolicies; }
    /** {@code public-history.max-entries}; non-positive values fall back to the default 50. */
    public int publicHistoryMaxEntries() { return publicHistoryMaxEntries > 0 ? publicHistoryMaxEntries : 50; }
    /** {@code public-history.retention-days}; non-positive values fall back to the default 30. */
    public int publicHistoryRetentionDays() { return publicHistoryRetentionDays > 0 ? publicHistoryRetentionDays : 30; }
}
