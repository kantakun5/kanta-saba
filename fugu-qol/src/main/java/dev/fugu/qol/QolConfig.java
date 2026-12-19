package dev.fugu.qol;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * Strict QoL configuration model (Wave 1a foundation).
 *
 * <p>Parsing is fail-closed: a present key with the wrong Bukkit type, an unknown feature key, or an
 * out-of-range numeric value raises {@link QolConfigException} instead of being silently coerced.
 * Missing keys fall back to the defaults below (mirrored verbatim in {@code config.yml}).
 */
public final class QolConfig {

    public static final int CONFIG_VERSION = 1;
    public static final Set<String> DEFAULT_EXCLUDED_WORLDS = Set.of("fugu_raid", "fugu_lounge", "fugu_hunt_arena");

    public enum Feature {
        Q01_DURABILITY_ALERT("Q-01", "durability-alert", true),
        Q02_TOTEM_REPLACER("Q-02", "totem-replacer", true),
        Q03_ANVIL_REPAIR("Q-03", "anvil-repair", true),
        Q04_AUTO_TOOL("Q-04", "auto-tool", true),
        Q05_ATTACK_THROUGH("Q-05", "attack-through", true),
        Q06_FARM_PROTECT("Q-06", "farm-protect", true),
        Q07_DOUBLE_DOORS("Q-07", "double-doors", true),
        Q08_KNOCK_ON_DOOR("Q-08", "knock-on-door", true),
        Q09_ATTOLLO_ELEVATOR("Q-09", "attollo-elevator", true),
        Q10_CONCRETE_MIXER("Q-10", "concrete-mixer", true),
        Q11_INVISIBLE_FRAMES("Q-11", "invisible-frames", true),
        Q12_CREEPER_RECOVER("Q-12", "creeper-recover", true),
        Q13_CATNIP("Q-13", "catnip", true),
        Q14_NO_MORE_AXOLOTL_DESPAWNS("Q-14", "no-more-axolotl-despawns", true),
        Q15_SNOWBALL_FIGHT("Q-15", "snowball-fight", true),
        Q16_DRAGON_DMG("Q-16", "dragon-dmg", true),
        Q17_MULTIPLE_BED_SPAWN("Q-17", "multiple-bed-spawn", true),
        Q18_PERIODIC_ANNOUNCEMENTS("Q-18", "periodic-announcements", true),
        Q19_LIGHTNING_BOOST("Q-19", "lightning-boost", true),
        Q20_STOP_DROP_N_ROLL("Q-20", "stop-drop-n-roll", true),
        Q21_NO_ENDERMAN_GRIEF("Q-21", "no-enderman-grief", true),
        Q22_FUEL_CHUNK_LOADER("Q-22", "fuel-chunk-loader", true),
        Q23_INSPECT_STICK_BRIDGE("Q-23", "inspect-stick-bridge", true);

        private final String id;
        private final String configKey;
        private final boolean defaultEnabled;

        Feature(String id, String configKey, boolean defaultEnabled) {
            this.id = id;
            this.configKey = configKey;
            this.defaultEnabled = defaultEnabled;
        }

        public String id() {
            return id;
        }

        public String configKey() {
            return configKey;
        }

        public boolean defaultEnabled() {
            return defaultEnabled;
        }

        public static Feature byConfigKey(String key) {
            if (key == null) {
                return null;
            }
            for (Feature feature : values()) {
                if (feature.configKey.equals(key)) {
                    return feature;
                }
            }
            return null;
        }

        public static Feature byId(String id) {
            if (id == null) {
                return null;
            }
            String normalized = id.trim().toUpperCase(Locale.ROOT);
            for (Feature feature : values()) {
                if (feature.id.equals(normalized)) {
                    return feature;
                }
            }
            return null;
        }
    }

    public static final class QolConfigException extends IllegalArgumentException {
        public QolConfigException(String message) {
            super(message);
        }

        public QolConfigException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    // Fuel defaults (config.yml mirrors these exactly).
    public static final long FUEL_COAL_MS = 1_800_000L; // 30 min
    public static final long FUEL_COAL_BLOCK_MS = 16_200_000L; // 270 min
    public static final long FUEL_BLAZE_ROD_MS = 7_200_000L; // 2 h
    public static final long FUEL_DIAMOND_MS = 43_200_000L; // 12 h
    public static final long MAX_FUEL_MS = 259_200_000L; // 72 h

    private final boolean enabled;
    private final Set<String> excludedWorlds;
    private final EnumMap<Feature, Boolean> features;
    private final long knockOnDoorCooldownMs;
    private final boolean invisibleFramesAutoShow;
    private final int creeperDelayTicks;
    private final int creeperRestoreTicksPerCell;
    private final int creeperMaxCellsPerWorld;
    private final int creeperMaxCellsPerExplosion;
    private final Set<String> creeperAllowedWorlds;
    private final int axolotlMaxPersistentPerChunk;
    private final int bedCooldownSeconds;
    private final int bedMaxBeds;
    private final int announcementIntervalMinutes;
    private final java.util.List<String> announcementMessages;
    private final double lightningBoostMultiplier;
    private final int loaderMaxPerPlayer;
    private final int loaderMaxPerChunk;
    private final int loaderMaxTotal;
    private final long loaderMaxFuelMs;
    private final Map<String, Long> loaderFuels;

    private QolConfig(Builder b) {
        this.enabled = b.enabled;
        this.excludedWorlds = Set.copyOf(b.excludedWorlds);
        this.features = new EnumMap<>(b.features);
        this.knockOnDoorCooldownMs = b.knockOnDoorCooldownMs;
        this.invisibleFramesAutoShow = b.invisibleFramesAutoShow;
        this.creeperDelayTicks = b.creeperDelayTicks;
        this.creeperRestoreTicksPerCell = b.creeperRestoreTicksPerCell;
        this.creeperMaxCellsPerWorld = b.creeperMaxCellsPerWorld;
        this.creeperMaxCellsPerExplosion = b.creeperMaxCellsPerExplosion;
        this.creeperAllowedWorlds = Set.copyOf(b.creeperAllowedWorlds);
        this.axolotlMaxPersistentPerChunk = b.axolotlMaxPersistentPerChunk;
        this.bedCooldownSeconds = b.bedCooldownSeconds;
        this.bedMaxBeds = b.bedMaxBeds;
        this.announcementIntervalMinutes = b.announcementIntervalMinutes;
        this.announcementMessages = java.util.List.copyOf(b.announcementMessages);
        this.lightningBoostMultiplier = b.lightningBoostMultiplier;
        this.loaderMaxPerPlayer = b.loaderMaxPerPlayer;
        this.loaderMaxPerChunk = b.loaderMaxPerChunk;
        this.loaderMaxTotal = b.loaderMaxTotal;
        this.loaderMaxFuelMs = b.loaderMaxFuelMs;
        this.loaderFuels = Map.copyOf(b.loaderFuels);
    }

    public static QolConfig defaults() {
        return new Builder().build();
    }

    /** Fail-closed 休止 config: master switch OFF and every feature explicitly OFF. */
    public static QolConfig allDisabled() {
        Builder b = new Builder();
        b.enabled = false;
        for (Feature feature : Feature.values()) {
            b.features.put(feature, false);
        }
        return b.build();
    }

    /**
     * Strictly loads {@code config.yml} from disk — the ONLY supported config entry path.
     *
     * <p>The plugin must never obtain its config through the reloadable in-memory config object:
     * that path silently swallows syntax errors and falls back to bundled defaults (every feature
     * ON), which is exactly the fail-open this loader exists to prevent. Here the raw file is read
     * as strict UTF-8 and parsed in two stages, and every failure mode propagates as an exception
     * so the caller can shrink fail-closed to {@link #allDisabled()}:
     *
     * <ol>
     *   <li>raw SnakeYAML with duplicate keys forbidden — syntax errors, duplicate keys, an empty
     *       document, a non-mapping root, non-string top-level keys and a present-but-{@code null}
     *       {@code config-version} are all rejected here (the null check must happen before the
     *       Bukkit loader gets a chance to drop the key);</li>
     *   <li>{@link YamlConfiguration#loadFromString(String)} — any remaining syntax error is
     *       propagated as {@link InvalidConfigurationException}, then the semantic strict parse
     *       ({@link #parse(FileConfiguration)}) runs on the result.</li>
     * </ol>
     *
     * @throws IOException if the file cannot be read
     * @throws InvalidConfigurationException on malformed UTF-8, YAML syntax errors, duplicate keys
     *     or a non-mapping root
     * @throws QolConfigException on semantic violations (unknown keys, wrong types, out-of-range
     *     values, invalid fuel material names, ...)
     */
    public static QolConfig loadStrict(Path file) throws IOException, InvalidConfigurationException {
        Objects.requireNonNull(file, "file");
        byte[] bytes = Files.readAllBytes(file);
        String raw;
        try {
            raw =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes))
                            .toString();
        } catch (CharacterCodingException ex) {
            throw new InvalidConfigurationException("config.yml は有効な UTF-8 ではありません: " + file, ex);
        }
        return loadStrict(raw);
    }

    /** String form of {@link #loadStrict(Path)}: two-stage strict parse of raw YAML text. */
    public static QolConfig loadStrict(String raw) throws InvalidConfigurationException {
        Objects.requireNonNull(raw, "raw");
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        Object root;
        try {
            root = new Yaml(options).load(raw);
        } catch (YAMLException ex) {
            throw new InvalidConfigurationException(
                    "config.yml の YAML 構文エラー (重複キーを含む): " + ex.getMessage(), ex);
        }
        if (root == null) {
            throw new InvalidConfigurationException("config.yml のルートが空です (マッピング必須)");
        }
        if (!(root instanceof Map<?, ?> rootMap)) {
            throw new InvalidConfigurationException(
                    "config.yml のルートはマッピング必須です: " + root.getClass().getSimpleName());
        }
        for (Object key : rootMap.keySet()) {
            if (!(key instanceof String)) {
                throw new InvalidConfigurationException("config.yml のトップレベルキーは文字列必須です: " + key);
            }
        }
        if (rootMap.containsKey("config-version") && rootMap.get("config-version") == null) {
            throw new InvalidConfigurationException("config.yml の config-version が null です");
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(raw);
        return parse(yaml);
    }

    public static QolConfig parse(FileConfiguration config) {
        Objects.requireNonNull(config, "config");
        requireOnlyKeys(
                config,
                Set.of(
                        "config-version",
                        "enabled",
                        "excluded-worlds",
                        "features",
                        "knock-on-door-cooldown-ms",
                        "invisible-frames-auto-show",
                        "creeper-recover",
                        "axolotl-max-persistent-per-chunk",
                        "multiple-bed-spawn",
                        "periodic-announcements",
                        "lightning-boost-multiplier",
                        "fuel-chunk-loader"),
                "");
        int version = strictInt(config, "config-version", CONFIG_VERSION, 1, Integer.MAX_VALUE);
        if (version != CONFIG_VERSION) {
            throw new QolConfigException("unsupported config-version: " + version);
        }
        Builder b = new Builder();
        b.enabled = strictBoolean(config, "enabled", true);

        if (config.contains("excluded-worlds")) {
            if (!config.isList("excluded-worlds")) {
                throw new QolConfigException("excluded-worlds must be a list");
            }
            b.excludedWorlds = strictStringSet(config.getList("excluded-worlds"), "excluded-worlds");
        }

        ConfigurationSection features = config.getConfigurationSection("features");
        if (config.contains("features") && features == null) {
            throw new QolConfigException("features must be a section");
        }
        if (features != null) {
            for (String key : features.getKeys(false)) {
                Feature feature = Feature.byConfigKey(key);
                if (feature == null) {
                    throw new QolConfigException("unknown feature key: " + key);
                }
                String path = "features." + key;
                if (!features.isBoolean(key)) {
                    throw new QolConfigException(path + " must be boolean");
                }
                b.features.put(feature, features.getBoolean(key));
            }
        }

        b.knockOnDoorCooldownMs = strictLong(config, "knock-on-door-cooldown-ms", 500L, 0L, 60_000L);
        b.invisibleFramesAutoShow = strictBoolean(config, "invisible-frames-auto-show", true);

        ConfigurationSection creeper = config.getConfigurationSection("creeper-recover");
        if (config.contains("creeper-recover") && creeper == null) {
            throw new QolConfigException("creeper-recover must be a section");
        }
        if (creeper != null) {
            requireOnlyKeys(
                    creeper,
                    Set.of("delay-ticks", "restore-ticks-per-cell", "max-cells-per-world", "max-cells-per-explosion", "allowed-worlds"),
                    "creeper-recover");
            b.creeperDelayTicks = strictInt(creeper, "delay-ticks", 200, 0, 20_000);
            b.creeperRestoreTicksPerCell = strictInt(creeper, "restore-ticks-per-cell", 4, 1, 200);
            b.creeperMaxCellsPerWorld = strictInt(creeper, "max-cells-per-world", 1024, 0, 1024);
            b.creeperMaxCellsPerExplosion = strictInt(creeper, "max-cells-per-explosion", 128, 0, 128);
            if (creeper.isList("allowed-worlds")) {
                b.creeperAllowedWorlds = strictStringSet(creeper.getList("allowed-worlds"), "creeper-recover.allowed-worlds");
            } else if (creeper.contains("allowed-worlds")) {
                throw new QolConfigException("creeper-recover.allowed-worlds must be a list");
            }
        }

        b.axolotlMaxPersistentPerChunk = strictInt(config, "axolotl-max-persistent-per-chunk", 16, 0, 10_000);

        ConfigurationSection beds = config.getConfigurationSection("multiple-bed-spawn");
        if (config.contains("multiple-bed-spawn") && beds == null) {
            throw new QolConfigException("multiple-bed-spawn must be a section");
        }
        if (beds != null) {
            requireOnlyKeys(beds, Set.of("cooldown-seconds", "max-beds"), "multiple-bed-spawn");
            b.bedCooldownSeconds = strictInt(beds, "cooldown-seconds", 30, 0, 86_400);
            b.bedMaxBeds = strictInt(beds, "max-beds", 5, 1, 5);
        }

        ConfigurationSection announcements = config.getConfigurationSection("periodic-announcements");
        if (config.contains("periodic-announcements") && announcements == null) {
            throw new QolConfigException("periodic-announcements must be a section");
        }
        if (announcements != null) {
            requireOnlyKeys(announcements, Set.of("interval-minutes", "messages"), "periodic-announcements");
            b.announcementIntervalMinutes = strictInt(announcements, "interval-minutes", 15, 1, 1_440);
            if (announcements.isList("messages")) {
                b.announcementMessages = strictStringList(announcements.getList("messages"), "periodic-announcements.messages");
            } else if (announcements.contains("messages")) {
                throw new QolConfigException("periodic-announcements.messages must be a list");
            }
        }

        b.lightningBoostMultiplier = strictDouble(config, "lightning-boost-multiplier", 2.0, 1.0, 16.0);

        ConfigurationSection loader = config.getConfigurationSection("fuel-chunk-loader");
        if (config.contains("fuel-chunk-loader") && loader == null) {
            throw new QolConfigException("fuel-chunk-loader must be a section");
        }
        if (loader != null) {
            requireOnlyKeys(
                    loader,
                    Set.of("max-per-player", "max-per-chunk", "max-total", "max-fuel-ms", "fuels"),
                    "fuel-chunk-loader");
            b.loaderMaxPerPlayer = strictInt(loader, "max-per-player", 2, 0, 24);
            b.loaderMaxPerChunk = strictInt(loader, "max-per-chunk", 1, 0, 24);
            b.loaderMaxTotal = strictInt(loader, "max-total", 24, 0, 24);
            b.loaderMaxFuelMs = strictLong(loader, "max-fuel-ms", MAX_FUEL_MS, 0L, MAX_FUEL_MS);
            ConfigurationSection fuels = loader.getConfigurationSection("fuels");
            if (loader.contains("fuels") && fuels == null) {
                throw new QolConfigException("fuel-chunk-loader.fuels must be a section");
            }
            if (fuels != null) {
                Map<String, Long> parsed = new LinkedHashMap<>();
                for (String key : fuels.getKeys(false)) {
                    String path = "fuel-chunk-loader.fuels." + key;
                    if (!fuels.isLong(key) && !fuels.isInt(key)) {
                        throw new QolConfigException(path + " must be an integer duration (ms)");
                    }
                    long ms = fuels.getLong(key);
                    if (ms <= 0L) {
                        throw new QolConfigException(path + " must be > 0");
                    }
                    if (key.isBlank()) {
                        throw new QolConfigException(path + " must be a non-blank material name");
                    }
                    String normalizedKey = key.trim().toUpperCase(Locale.ROOT);
                    validateFuelMaterialKey(normalizedKey, path);
                    if (parsed.putIfAbsent(normalizedKey, ms) != null) {
                        throw new QolConfigException("fuel-chunk-loader.fuels duplicate material after normalization: " + normalizedKey);
                    }
                }
                // An explicitly present fuels section replaces the defaults wholesale — including
                // an explicit empty `fuels: {}`, which means "no fuel items" (empty table), not
                // "fall back to the default fuels".
                b.loaderFuels = parsed;
            }
        }
        // Cross-field structural conditions (effective values, defaults included).
        if (b.loaderMaxPerPlayer > b.loaderMaxTotal) {
            throw new QolConfigException(
                    "fuel-chunk-loader.max-per-player (" + b.loaderMaxPerPlayer + ") must be <= max-total (" + b.loaderMaxTotal + ")");
        }
        if (b.loaderMaxPerChunk > b.loaderMaxTotal) {
            throw new QolConfigException(
                    "fuel-chunk-loader.max-per-chunk (" + b.loaderMaxPerChunk + ") must be <= max-total (" + b.loaderMaxTotal + ")");
        }
        if (b.creeperMaxCellsPerExplosion > b.creeperMaxCellsPerWorld) {
            throw new QolConfigException(
                    "creeper-recover.max-cells-per-explosion (" + b.creeperMaxCellsPerExplosion + ") must be <= max-cells-per-world (" + b.creeperMaxCellsPerWorld + ")");
        }
        for (Map.Entry<String, Long> fuel : b.loaderFuels.entrySet()) {
            if (fuel.getValue() <= 0L) {
                throw new QolConfigException("fuel-chunk-loader.fuels." + fuel.getKey() + " must be > 0");
            }
            if (fuel.getValue() > b.loaderMaxFuelMs) {
                throw new QolConfigException(
                        "fuel-chunk-loader.fuels." + fuel.getKey() + " (" + fuel.getValue() + ") must be <= max-fuel-ms (" + b.loaderMaxFuelMs + ")");
            }
        }
        return b.build();
    }

    private static final Pattern FUEL_KEY_PATTERN = Pattern.compile("[A-Z][A-Z0-9_]*");

    /**
     * Validates a normalized fuel key as a Material name. The key must look like an uppercase
     * material name ({@code [A-Z][A-Z0-9_]*}, non-empty — blank was already rejected by the
     * caller). When the Paper Material registry is demonstrably functional in this JVM (a known
     * material resolves via {@link Material#matchMaterial(String)}), the name must also resolve to
     * a real material. When the registry is not bootstrapped (matchMaterial throws/returns null
     * even for {@code COAL}, e.g. a plain unit-test JVM without a server), only the pattern check
     * is enforced so valid default fuels are never spuriously rejected.
     */
    private static void validateFuelMaterialKey(String normalizedKey, String path) {
        if (!FUEL_KEY_PATTERN.matcher(normalizedKey).matches()) {
            throw new QolConfigException(
                    path + " must be an uppercase material name ([A-Z][A-Z0-9_]*): " + normalizedKey);
        }
        Material matched;
        try {
            matched = Material.matchMaterial(normalizedKey);
        } catch (Throwable ex) {
            return;
        }
        if (matched != null) {
            return;
        }
        Material probe;
        try {
            probe = Material.matchMaterial("COAL");
        } catch (Throwable ex) {
            return;
        }
        if (probe == null) {
            return;
        }
        throw new QolConfigException(path + " is not a valid Material name: " + normalizedKey);
    }

    /** Rejects any immediate key outside {@code allowed} (typo silently-ignored prevention). */
    private static void requireOnlyKeys(ConfigurationSection section, Set<String> allowed, String prefix) {
        for (String key : section.getKeys(false)) {
            if (!allowed.contains(key)) {
                String path = prefix == null || prefix.isEmpty() ? key : prefix + "." + key;
                throw new QolConfigException("unknown config key: " + path);
            }
        }
    }

    private static boolean strictBoolean(ConfigurationSection section, String path, boolean fallback) {
        if (!section.contains(path)) {
            return fallback;
        }
        if (!section.isBoolean(path)) {
            throw new QolConfigException(path + " must be boolean");
        }
        return section.getBoolean(path);
    }

    private static int strictInt(ConfigurationSection section, String path, int fallback, int min, int max) {
        if (!section.contains(path)) {
            return fallback;
        }
        if (!section.isInt(path)) {
            throw new QolConfigException(path + " must be int");
        }
        int v = section.getInt(path);
        if (v < min || v > max) {
            throw new QolConfigException(path + " out of range [" + min + "," + max + "]: " + v);
        }
        return v;
    }

    private static long strictLong(ConfigurationSection section, String path, long fallback, long min, long max) {
        if (!section.contains(path)) {
            return fallback;
        }
        if (!section.isLong(path) && !section.isInt(path)) {
            throw new QolConfigException(path + " must be long");
        }
        long v = section.getLong(path);
        if (v < min || v > max) {
            throw new QolConfigException(path + " out of range [" + min + "," + max + "]: " + v);
        }
        return v;
    }

    private static double strictDouble(ConfigurationSection section, String path, double fallback, double min, double max) {
        if (!section.contains(path)) {
            return fallback;
        }
        if (!section.isDouble(path) && !section.isInt(path) && !section.isLong(path)) {
            throw new QolConfigException(path + " must be a number");
        }
        double v = section.getDouble(path);
        if (Double.isNaN(v) || Double.isInfinite(v) || v < min || v > max) {
            throw new QolConfigException(path + " out of range [" + min + "," + max + "]: " + v);
        }
        return v;
    }

    private static Set<String> strictStringSet(java.util.List<?> raw, String path) {
        Set<String> out = new LinkedHashSet<>();
        if (raw != null) {
            for (Object element : raw) {
                if (!(element instanceof String s) || s.isBlank()) {
                    throw new QolConfigException(path + " elements must be non-blank strings");
                }
                out.add(s.trim());
            }
        }
        return out;
    }

    private static java.util.List<String> strictStringList(java.util.List<?> raw, String path) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (raw != null) {
            for (Object element : raw) {
                if (!(element instanceof String s)) {
                    throw new QolConfigException(path + " elements must be strings");
                }
                out.add(s);
            }
        }
        return out;
    }

    public boolean enabled() {
        return enabled;
    }

    public Set<String> excludedWorlds() {
        return excludedWorlds;
    }

    public boolean isWorldExcluded(String worldName) {
        return worldName != null && excludedWorlds.contains(worldName);
    }

    public boolean featureEnabled(Feature feature) {
        if (!enabled || feature == null) {
            return false;
        }
        return features.getOrDefault(feature, feature.defaultEnabled());
    }

    public Map<Feature, Boolean> features() {
        return java.util.Collections.unmodifiableMap(new EnumMap<>(features));
    }

    public long knockOnDoorCooldownMs() {
        return knockOnDoorCooldownMs;
    }

    public boolean invisibleFramesAutoShow() {
        return invisibleFramesAutoShow;
    }

    public int creeperDelayTicks() {
        return creeperDelayTicks;
    }

    public int creeperRestoreTicksPerCell() {
        return creeperRestoreTicksPerCell;
    }

    public int creeperMaxCellsPerWorld() {
        return creeperMaxCellsPerWorld;
    }

    public int creeperMaxCellsPerExplosion() {
        return creeperMaxCellsPerExplosion;
    }

    public Set<String> creeperAllowedWorlds() {
        return creeperAllowedWorlds;
    }

    public int axolotlMaxPersistentPerChunk() {
        return axolotlMaxPersistentPerChunk;
    }

    public int bedCooldownSeconds() {
        return bedCooldownSeconds;
    }

    public int bedMaxBeds() {
        return bedMaxBeds;
    }

    public int announcementIntervalMinutes() {
        return announcementIntervalMinutes;
    }

    public java.util.List<String> announcementMessages() {
        return announcementMessages;
    }

    public double lightningBoostMultiplier() {
        return lightningBoostMultiplier;
    }

    public int loaderMaxPerPlayer() {
        return loaderMaxPerPlayer;
    }

    public int loaderMaxPerChunk() {
        return loaderMaxPerChunk;
    }

    public int loaderMaxTotal() {
        return loaderMaxTotal;
    }

    public long loaderMaxFuelMs() {
        return loaderMaxFuelMs;
    }

    public Map<String, Long> loaderFuels() {
        return loaderFuels;
    }

    public Long fuelMsFor(String materialName) {
        if (materialName == null) {
            return null;
        }
        return loaderFuels.get(materialName.trim().toUpperCase(Locale.ROOT));
    }

    private static final class Builder {
        boolean enabled = true;
        Set<String> excludedWorlds = new LinkedHashSet<>(DEFAULT_EXCLUDED_WORLDS);
        EnumMap<Feature, Boolean> features = new EnumMap<>(Feature.class);
        long knockOnDoorCooldownMs = 500L;
        boolean invisibleFramesAutoShow = true;
        int creeperDelayTicks = 200;
        int creeperRestoreTicksPerCell = 4;
        int creeperMaxCellsPerWorld = 1024;
        int creeperMaxCellsPerExplosion = 128;
        Set<String> creeperAllowedWorlds = new LinkedHashSet<>();
        int axolotlMaxPersistentPerChunk = 16;
        int bedCooldownSeconds = 30;
        int bedMaxBeds = 5;
        int announcementIntervalMinutes = 15;
        java.util.List<String> announcementMessages = java.util.List.of("<gray>FuguQoL: 定期連絡です。</gray>");
        double lightningBoostMultiplier = 2.0;
        int loaderMaxPerPlayer = 2;
        int loaderMaxPerChunk = 1;
        int loaderMaxTotal = 24;
        long loaderMaxFuelMs = MAX_FUEL_MS;
        Map<String, Long> loaderFuels = defaultFuels();

        QolConfig build() {
            return new QolConfig(this);
        }

        static Map<String, Long> defaultFuels() {
            Map<String, Long> fuels = new LinkedHashMap<>();
            fuels.put("COAL", FUEL_COAL_MS);
            fuels.put("CHARCOAL", FUEL_COAL_MS);
            fuels.put("COAL_BLOCK", FUEL_COAL_BLOCK_MS);
            fuels.put("BLAZE_ROD", FUEL_BLAZE_ROD_MS);
            fuels.put("DIAMOND", FUEL_DIAMOND_MS);
            return fuels;
        }
    }
}
