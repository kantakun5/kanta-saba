package dev.fugu.rpg.tab;

import org.bukkit.configuration.Configuration;
import org.bukkit.configuration.ConfigurationSection;

import java.util.Map;

/**
 * Reads the Jobs PlaceholderAPI consistency interval.
 *
 * <p>The old {@code tab.jobs-papi-check-ticks} key was misnamed: its value counted scheduler
 * cycles (one cycle per second at the default 20-tick period), not Minecraft ticks. The new
 * {@code tab.jobs-papi-check-seconds} key states the unit explicitly. Both keys are still
 * accepted; the new key wins when present.
 *
 * <p>Values from the new key are seconds and must be converted to scheduler cycles by the caller
 * using the actual {@code tab.jobs-refresh-ticks}. Values from the old key are already scheduler
 * cycles and must not be converted.
 *
 * <p>Unset, zero, negative or unparseable values never disable or unlimit the check; they resolve
 * to {@link #DEFAULT_SECONDS} seconds.
 */
public class JobsPapiCheckSettings {

    public static final int DEFAULT_SECONDS = 10;

    public static final String NEW_KEY = "jobs-papi-check-seconds";
    public static final String OLD_KEY = "jobs-papi-check-ticks";
    public static final String NEW_PATH = "tab." + NEW_KEY;
    public static final String OLD_PATH = "tab." + OLD_KEY;

    private final int value;
    private final boolean secondsBased;

    public JobsPapiCheckSettings() {
        this(DEFAULT_SECONDS, true);
    }

    public JobsPapiCheckSettings(int value) {
        this(value, true);
    }

    public JobsPapiCheckSettings(int value, boolean secondsBased) {
        if (value <= 0) {
            this.value = DEFAULT_SECONDS;
            this.secondsBased = secondsBased;
        } else {
            this.value = value;
            this.secondsBased = secondsBased;
        }
    }

    /** Raw configured value (seconds for the new key, scheduler cycles for the old key). */
    public int value() {
        return value;
    }

    public boolean secondsBased() {
        return secondsBased;
    }

    public boolean cyclesBased() {
        return !secondsBased;
    }

    /**
     * Converts this setting into scheduler cycles using the actual refresh period. New-key (seconds)
     * values are converted with {@code seconds * 20 / refreshTicks}; old-key (cycle) values are used
     * unchanged. This is the single value handed to {@link JobsSnapshotService}.
     */
    public int intervalCycles(int refreshTicks) {
        int rt = refreshTicks <= 0 ? 20 : refreshTicks;
        if (secondsBased) {
            return Math.max(1, (int) Math.round(value * 20.0d / rt));
        }
        return Math.max(1, value);
    }

    public static JobsPapiCheckSettings defaults() {
        return new JobsPapiCheckSettings(DEFAULT_SECONDS, true);
    }

    public static JobsPapiCheckSettings from(Configuration config) {
        if (config == null) {
            return defaults();
        }
        boolean newSet = config.isSet(NEW_PATH);
        boolean oldSet = config.isSet(OLD_PATH);
        int newVal = safeInt(config, NEW_PATH);
        int oldVal = safeInt(config, OLD_PATH);
        return resolve(newSet, oldSet, newVal, oldVal);
    }

    public static JobsPapiCheckSettings from(ConfigurationSection section) {
        if (section == null) {
            return defaults();
        }
        boolean newSetDirect = section.isSet(NEW_KEY);
        boolean oldSetDirect = section.isSet(OLD_KEY);
        boolean newSetNested = section.isSet(NEW_PATH);
        boolean oldSetNested = section.isSet(OLD_PATH);
        boolean newSet = newSetDirect || newSetNested;
        boolean oldSet = oldSetDirect || oldSetNested;
        int newVal = newSetDirect ? safeInt(section, NEW_KEY) : safeInt(section, NEW_PATH);
        int oldVal = oldSetDirect ? safeInt(section, OLD_KEY) : safeInt(section, OLD_PATH);
        return resolve(newSet, oldSet, newVal, oldVal);
    }

    public static JobsPapiCheckSettings from(Map<String, ?> values) {
        if (values == null) {
            return defaults();
        }
        boolean newSet = values.containsKey(NEW_KEY);
        boolean oldSet = values.containsKey(OLD_KEY);
        int newVal = asInt(values.get(NEW_KEY));
        int oldVal = asInt(values.get(OLD_KEY));
        return resolve(newSet, oldSet, newVal, oldVal);
    }

    public static int resolveSeconds(Configuration config) {
        return from(config).value();
    }

    public static int resolveSeconds(ConfigurationSection section) {
        return from(section).value();
    }

    public static int resolveSeconds(Map<String, ?> values) {
        return from(values).value();
    }

    private static JobsPapiCheckSettings resolve(
            boolean newSet, boolean oldSet, int newVal, int oldVal) {
        if (newSet) {
            return new JobsPapiCheckSettings(newVal, true);
        }
        if (oldSet) {
            return new JobsPapiCheckSettings(oldVal, false);
        }
        return defaults();
    }

    private static int safeInt(Configuration config, String path) {
        try {
            return config.getInt(path, 0);
        } catch (RuntimeException ex) {
            return 0;
        }
    }

    private static int safeInt(ConfigurationSection section, String path) {
        try {
            return section.getInt(path, 0);
        } catch (RuntimeException ex) {
            return 0;
        }
    }

    private static int asInt(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException ex) {
                return 0;
            }
        }
        return 0;
    }
}
