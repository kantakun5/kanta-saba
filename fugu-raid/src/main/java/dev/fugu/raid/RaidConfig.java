package dev.fugu.raid;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/** Typed view of FuguRaid config with P3 normalization rules. */
public final class RaidConfig {
    public static final int P3_INTERIOR_HEIGHT = 4;
    public static final double MIN_LOOT_ROLLS_MULTIPLIER = RaidTreasureGenerator.MIN_ROLLS_MULTIPLIER;
    public static final double MAX_LOOT_ROLLS_MULTIPLIER = RaidTreasureGenerator.MAX_ROLLS_MULTIPLIER;
    public static final int DEFAULT_MAX_MOBS_PER_FLOOR = 12;
    public static final int MAX_MOBS_PER_FLOOR_CAP = 32;

    private final JavaPlugin plugin;

    public RaidConfig(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    private FileConfiguration config() {
        return plugin.getConfig();
    }

    public boolean enabled() {
        return config().getBoolean("enabled", true);
    }

    public String worldName() {
        String value = config().getString("raid.world", "fugu_raid");
        return value == null || value.isBlank() ? "fugu_raid" : value;
    }

    public int moduleSize() {
        return clampSize(config().getInt("raid.module.size", 16));
    }

    public int minRoomSize() {
        if (!config().isSet("raid.module.min-size")
                && !config().isSet("raid.module.max-size")) {
            return moduleSize();
        }
        return clampSize(config().getInt("raid.module.min-size", RaidRoomSize.MIN_SIZE));
    }

    public int maxRoomSize() {
        if (!config().isSet("raid.module.min-size")
                && !config().isSet("raid.module.max-size")) {
            return moduleSize();
        }
        int min = minRoomSize();
        int max = clampSize(config().getInt("raid.module.max-size", RaidRoomSize.MAX_SIZE));
        return Math.max(min, max);
    }

    private static int clampSize(int value) {
        return Math.max(RaidRoomSize.MIN_SIZE, Math.min(RaidRoomSize.MAX_SIZE, value));
    }

    public int layoutWidth() {
        return Math.max(2, Math.min(8, config().getInt("raid.layout.width", 3)));
    }

    public int layoutDepth() {
        return Math.max(2, Math.min(8, config().getInt("raid.layout.depth", 4)));
    }

    public int layoutFloors() {
        return Math.max(2, Math.min(4, config().getInt("raid.layout.floors", 3)));
    }

    public int floorSeparationX() {
        int minSep = Math.max(128, layoutWidth() * maxRoomSize() + 32);
        return Math.max(
                minSep, Math.min(1024, config().getInt("raid.layout.floor-separation-x", 256)));
    }

    public int bottomFloorY() {
        return Math.max(-60, Math.min(300, config().getInt("raid.module.bottom-floor-y", 63)));
    }

    public int topFloorY() {
        return Math.max(bottomFloorY() + 8, config().getInt("raid.module.top-floor-y", 79));
    }

    public int interiorHeight() {
        return P3_INTERIOR_HEIGHT;
    }

    public long elevatorCooldownMillis() {
        return Math.max(0L, config().getLong("raid.elevator.cooldown-ms", 1_000L));
    }

    public int workerThreads() {
        int configured = config().getInt("raid.generation.worker-threads", 0);
        if (configured <= 0) {
            int auto = Runtime.getRuntime().availableProcessors() - 1;
            return Math.max(1, Math.min(4, auto));
        }
        return Math.max(1, Math.min(8, configured));
    }

    public double batchBudgetMillis() {
        double configured = config().getDouble("raid.generation.batch-budget-ms", 3.0);
        if (Double.isNaN(configured) || Double.isInfinite(configured)) {
            return 3.0;
        }
        return Math.max(0.5, Math.min(20.0, configured));
    }

    public int maxBlocksPerTick() {
        int configured = config().getInt("raid.generation.max-blocks-per-tick", 4096);
        return Math.max(64, Math.min(65_536, configured));
    }

    public int runDurationSeconds() {
        int configured = config().getInt("raid.run.duration-seconds", 1200);
        return Math.max(30, Math.min(7200, configured));
    }

    public int extractSeconds() {
        int configured = config().getInt("raid.run.extract-seconds", 5);
        return Math.max(1, Math.min(60, configured));
    }

    public double extractRadius() {
        double configured = config().getDouble("raid.run.extract-radius", 3.0);
        if (Double.isNaN(configured) || Double.isInfinite(configured)) {
            return 3.0;
        }
        return Math.max(1.0, Math.min(10.0, configured));
    }

    public double timeoutKeepRatio() {
        double configured = config().getDouble("raid.run.timeout-keep-ratio", 0.5);
        if (Double.isNaN(configured) || Double.isInfinite(configured)) {
            return 0.5;
        }
        return Math.max(0.0, Math.min(1.0, configured));
    }

    public boolean secondaryExtractEnabled() {
        return config().getBoolean("raid.run.secondary-extract", true);
    }

    public boolean blockCommandsForOp() {
        return config().getBoolean("raid.run.block-commands-for-op", true);
    }

    public Set<String> allowedCommands() {
        List<String> configured = config().getStringList("raid.run.allowed-commands");
        if (configured == null || configured.isEmpty()) {
            return RaidCommandGuard.DEFAULT_ALLOWED_ROOTS;
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String entry : configured) {
            if (entry == null) {
                continue;
            }
            String clean = entry.trim().toLowerCase(Locale.ROOT);
            while (clean.startsWith("/")) {
                clean = clean.substring(1).trim();
            }
            int colon = clean.indexOf(':');
            if (colon >= 0) {
                clean = colon + 1 < clean.length() ? clean.substring(colon + 1) : "";
            }
            if (!clean.isEmpty()) {
                normalized.add(clean);
            }
        }
        return normalized.isEmpty() ? RaidCommandGuard.DEFAULT_ALLOWED_ROOTS : Set.copyOf(normalized);
    }

    public boolean customTreasureEnabled() {
        return config().getBoolean("raid.loot.custom-treasure", true);
    }

    public double lootRollsMultiplier() {
        double configured = config().getDouble("raid.loot.rolls-multiplier", 1.0);
        if (Double.isNaN(configured) || Double.isInfinite(configured)) {
            return 1.0;
        }
        return RaidTreasureGenerator.clampRollsMultiplier(configured);
    }

    public boolean mobsEnabled() {
        return config().getBoolean("raid.mobs.enabled", true);
    }

    public boolean mobsSpawnInTest() {
        return config().getBoolean("raid.mobs.spawn-in-test", false);
    }

    public int maxMobsPerFloor() {
        int configured = config().getInt("raid.mobs.max-per-floor", DEFAULT_MAX_MOBS_PER_FLOOR);
        return Math.max(0, Math.min(MAX_MOBS_PER_FLOOR_CAP, configured));
    }
}
