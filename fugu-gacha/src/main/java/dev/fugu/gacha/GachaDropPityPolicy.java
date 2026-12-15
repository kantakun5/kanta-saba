package dev.fugu.gacha;

import java.util.Objects;
import org.bukkit.configuration.ConfigurationSection;

/**
 * B-248 drop pity policy (design contracts 1 and 5).
 *
 * <p>Thresholds are snapshot at attempt start by callers. FISHING uses {@code
 * clamp(floor(2.5 / GachaFishingOdds.ticketChance(luck)), 12, 50)} where {@code luck} is the
 * effective Luck-of-the-Sea snapshot (open water only; closed water yields luck 0 and therefore
 * threshold 50 while the base 2% gate remains eligible).
 *
 * <p>Fail-closed defaults: CHEST is disabled until independent natural-chest provenance is proven
 * in the effective server configuration, and the cast-net pity path is disabled unless explicitly
 * enabled (Gate-2 approved wiring belongs to Lane B2/A1). A non-positive configured threshold
 * disables that source instead of granting a pity ticket.
 */
public final class GachaDropPityPolicy {
    public static final int CHEST_THRESHOLD = 10;
    public static final int SILK_THRESHOLD = 10;
    public static final int FISHING_THRESHOLD_MIN = 12;
    public static final int FISHING_THRESHOLD_MAX = 50;
    public static final int CRAZY_MOB_THRESHOLD = 10;
    public static final int SLOT_THRESHOLD = 35;

    private final boolean enabled;
    private final boolean chestEnabled;
    private final boolean silkEnabled;
    private final boolean fishingEnabled;
    private final boolean castNetEnabled;
    private final boolean crazyMobEnabled;
    private final boolean slotEnabled;
    /** Default natural-chest worlds (design 5.3); an empty configured list denies all. */
    public static final java.util.List<String> DEFAULT_CHEST_ALLOWED_WORLDS =
            java.util.List.of("world", "world_nether", "world_the_end");

    private final int chestThreshold;
    private final int silkThreshold;
    private final int crazyMobThreshold;
    private final int slotThreshold;
    private final long configGeneration;
    private final java.util.List<String> chestAllowedWorlds;

    public GachaDropPityPolicy(
            boolean enabled,
            boolean chestEnabled,
            boolean silkEnabled,
            boolean fishingEnabled,
            boolean castNetEnabled,
            boolean crazyMobEnabled,
            boolean slotEnabled,
            int chestThreshold,
            int silkThreshold,
            int crazyMobThreshold,
            int slotThreshold,
            long configGeneration) {
        this(
                enabled, chestEnabled, silkEnabled, fishingEnabled, castNetEnabled, crazyMobEnabled,
                slotEnabled, chestThreshold, silkThreshold, crazyMobThreshold, slotThreshold,
                configGeneration, DEFAULT_CHEST_ALLOWED_WORLDS);
    }

    public GachaDropPityPolicy(
            boolean enabled,
            boolean chestEnabled,
            boolean silkEnabled,
            boolean fishingEnabled,
            boolean castNetEnabled,
            boolean crazyMobEnabled,
            boolean slotEnabled,
            int chestThreshold,
            int silkThreshold,
            int crazyMobThreshold,
            int slotThreshold,
            long configGeneration,
            java.util.List<String> chestAllowedWorlds) {
        this.enabled = enabled;
        this.chestEnabled = chestEnabled && chestThreshold > 0;
        this.silkEnabled = silkEnabled && silkThreshold > 0;
        this.fishingEnabled = fishingEnabled;
        this.castNetEnabled = castNetEnabled && fishingEnabled;
        this.crazyMobEnabled = crazyMobEnabled && crazyMobThreshold > 0;
        this.slotEnabled = slotEnabled && slotThreshold > 0;
        this.chestThreshold = chestThreshold;
        this.silkThreshold = silkThreshold;
        this.crazyMobThreshold = crazyMobThreshold;
        this.slotThreshold = slotThreshold;
        this.configGeneration = configGeneration;
        this.chestAllowedWorlds =
                chestAllowedWorlds == null
                        ? DEFAULT_CHEST_ALLOWED_WORLDS
                        : java.util.List.copyOf(chestAllowedWorlds);
    }

    public java.util.List<String> chestAllowedWorlds() {
        return chestAllowedWorlds;
    }

    /** CHEST pity world gate: allowlist only (empty = deny-all); raid/hunt worlds always denied. */
    public boolean chestWorldAllowed(String worldName) {
        if (worldName == null || chestAllowedWorlds.isEmpty()) {
            return false;
        }
        if (worldName.startsWith("fugu_raid") || worldName.startsWith("fugu_hunt")) {
            return false;
        }
        return chestAllowedWorlds.contains(worldName);
    }

    /** Fail-closed defaults: only paths whose provenance/eligibility is locally decidable are on. */
    public static GachaDropPityPolicy defaults() {
        return new GachaDropPityPolicy(
                true, false, true, true, false, true, true,
                CHEST_THRESHOLD, SILK_THRESHOLD, CRAZY_MOB_THRESHOLD, SLOT_THRESHOLD, 0L);
    }

    /**
     * Reads a boolean honouring JAR-bundled {@code defaults}: when the key is absent from the
     * server config but present in defaults ({@code config.contains(path)} is true), the
     * one-arg {@code getBoolean(path)} (which consults defaults) is used; otherwise {@code
     * fallback} applies. The two-arg {@code getBoolean(path, def)} must not be used here: it
     * returns {@code def} immediately when the key is missing from the file, ignoring defaults.
     */
    private static boolean readBoolean(ConfigurationSection config, String path, boolean fallback) {
        return config.contains(path) ? config.getBoolean(path) : fallback;
    }

    public static GachaDropPityPolicy fromConfig(ConfigurationSection config) {
        Objects.requireNonNull(config, "config");
        boolean enabled = readBoolean(config, "drop-pity.enabled", true);
        return new GachaDropPityPolicy(
                enabled,
                readBoolean(config, "drop-pity.chest.enabled", false),
                readBoolean(config, "drop-pity.silk.enabled", true),
                readBoolean(config, "drop-pity.fishing.enabled", true),
                readBoolean(config, "drop-pity.fishing.cast-net-enabled", false),
                readBoolean(config, "drop-pity.crazy-mob.enabled", true),
                readBoolean(config, "drop-pity.slot.enabled", true),
                config.getInt("drop-pity.chest.threshold", CHEST_THRESHOLD),
                config.getInt("drop-pity.silk.threshold", SILK_THRESHOLD),
                config.getInt("drop-pity.crazy-mob.threshold", CRAZY_MOB_THRESHOLD),
                config.getInt("drop-pity.slot.threshold", SLOT_THRESHOLD),
                config.getLong("drop-pity.config-generation", 0L),
                config.isList("drop-pity.chest.allowed-worlds")
                        ? config.getStringList("drop-pity.chest.allowed-worlds")
                        : DEFAULT_CHEST_ALLOWED_WORLDS);
    }

    /** FISHING threshold for an effective-luck snapshot (closed water: luck 0 -> 50). */
    public static int fishingThreshold(int luck) {
        double chance = GachaFishingOdds.ticketChance(Math.max(0, luck));
        if (!(chance > 0.0)) {
            return FISHING_THRESHOLD_MAX;
        }
        return clampFishingThreshold(Math.floor(2.5 / chance));
    }

    static int clampFishingThreshold(double raw) {
        if (Double.isNaN(raw)) {
            return FISHING_THRESHOLD_MAX;
        }
        long floored = (long) Math.floor(raw);
        if (floored < FISHING_THRESHOLD_MIN) {
            return FISHING_THRESHOLD_MIN;
        }
        if (floored > FISHING_THRESHOLD_MAX) {
            return FISHING_THRESHOLD_MAX;
        }
        return (int) floored;
    }

    public boolean isEnabled(GachaDropPitySource source) {
        if (!enabled || source == null) {
            return false;
        }
        return switch (source) {
            case CHEST -> chestEnabled;
            case SILK -> silkEnabled;
            case FISHING -> fishingEnabled;
            case CRAZY_MOB -> crazyMobEnabled;
            case SLOT -> slotEnabled;
        };
    }

    /** Threshold for {@code source}; FISHING without a luck snapshot returns the maximum 50. */
    public int threshold(GachaDropPitySource source) {
        Objects.requireNonNull(source, "source");
        return switch (source) {
            case CHEST -> chestEnabled ? chestThreshold : 0;
            case SILK -> silkEnabled ? silkThreshold : 0;
            case FISHING -> fishingEnabled ? FISHING_THRESHOLD_MAX : 0;
            case CRAZY_MOB -> crazyMobEnabled ? crazyMobThreshold : 0;
            case SLOT -> slotEnabled ? slotThreshold : 0;
        };
    }

    /** Threshold with a FISHING luck snapshot; non-FISHING sources ignore {@code fishingLuck}. */
    public int threshold(GachaDropPitySource source, int fishingLuck) {
        Objects.requireNonNull(source, "source");
        if (source == GachaDropPitySource.FISHING) {
            return fishingEnabled ? fishingThreshold(fishingLuck) : 0;
        }
        return threshold(source);
    }

    public boolean enabled() {
        return enabled;
    }

    public boolean chestEnabled() {
        return enabled && chestEnabled;
    }

    public boolean silkEnabled() {
        return enabled && silkEnabled;
    }

    public boolean fishingEnabled() {
        return enabled && fishingEnabled;
    }

    /** Cast-net pity is a sub-path of FISHING and stays off unless explicitly enabled. */
    public boolean castNetEnabled() {
        return enabled && castNetEnabled;
    }

    public boolean crazyMobEnabled() {
        return enabled && crazyMobEnabled;
    }

    public boolean slotEnabled() {
        return enabled && slotEnabled;
    }

    public int chestThreshold() {
        return chestThreshold;
    }

    public int silkThreshold() {
        return silkThreshold;
    }

    public int crazyMobThreshold() {
        return crazyMobThreshold;
    }

    public int slotThreshold() {
        return slotThreshold;
    }

    public long configGeneration() {
        return configGeneration;
    }
}
