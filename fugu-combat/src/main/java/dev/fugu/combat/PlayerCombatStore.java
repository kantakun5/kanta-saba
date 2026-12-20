package dev.fugu.combat;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StatKey;
import dev.fugu.combat.core.StoredSkill;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;

/**
 * Player combat state in plugins/FuguCombat/players.yml. Atomic replace on save.
 *
 * <p>B-243a strict YAML contract (section 1.4): absent file or the canonical empty form ({@code
 * players: {}}) loads successfully
 * with an incremented {@code loadGeneration}. A 0-byte / blank file, duplicate YAML keys,
 * unknown top-level or row keys, and any present key with a wrong raw type or out-of-range value
 * fail the whole load: the running map is left untouched (fully staged into a temporary map
 * first), {@code loadedSuccessfully=false} and {@code loadGeneration=0}, and while degraded
 * {@code save()}/{@code flush()}/{@code saveAll()} are suppressed and {@code getOrCreate} never
 * inserts new rows (it returns a transient, never-persisted instance). Successful loads swap
 * the staged map in atomically under the store lock ({@code players} is a synchronized {@code
 * LinkedHashMap} reference swap) and bump {@code loadGeneration}. Recovery: repair or move
 * aside the corrupt YAML and reload/restart until {@code loadedSuccessfully=true} and {@code
 * loadGeneration > 0}.
 *
 * <p>{@code loadedSuccessfully} starts {@code false} (generation {@code 0}); the first
 * mutating entry point ({@code getOrCreate}/{@code save}/{@code flush}/{@code saveAll})
 * lazily attempts one {@code load()} so bootstrap/test usage that never called {@code load()}
 * still works, after which the strict success/failure state above applies.
 */
public final class PlayerCombatStore {
    private static final Set<String> ROW_KEYS =
            Set.of(
                    "job",
                    "mode",
                    "souls",
                    "passive-points",
                    "proofs",
                    "passives",
                    "loadout",
                    "loadout-uids",
                    "job-loadouts",
                    "pity",
                    "first-clear",
                    "combat-xp",
                    "life-xp",
                    "job-xp",
                    "global-runes",
                    "equipped-global-runes",
                    "job-runes",
                    "equipped-job-runes",
                    "rpg-migrated",
                    "migrated-lifetime-xp",
                    "macro",
                    "skills",
                    "starter-claimed-jobs");

    private static final Set<String> SKILL_ROW_KEYS =
            Set.of("skill-id", "level", "rarity", "unique-tier", "evolved", "locked", "stats");

    private final File dataFolder;
    private final Logger logger;
    private final File file;
    /** Guarded by {@code synchronized} methods; swapped atomically on successful load. */
    private Map<UUID, CombatPlayer> players = new LinkedHashMap<>();

    private volatile boolean dirty;
    private volatile boolean loadedSuccessfully = false;
    private volatile long loadGeneration = 0L;
    private volatile boolean loadAttempted = false;

    public PlayerCombatStore(JavaPlugin plugin) {
        this(plugin.getDataFolder(), plugin.getLogger());
    }

    public PlayerCombatStore(File dataFolder, Logger logger) {
        this.dataFolder = dataFolder;
        this.logger = logger == null ? Logger.getLogger(PlayerCombatStore.class.getName()) : logger;
        this.file = new File(dataFolder, "players.yml");
    }

    public synchronized boolean isLoadedSuccessfully() {
        return loadedSuccessfully;
    }

    public synchronized long loadGeneration() {
        return loadGeneration;
    }

    /** Lazily loads once, then reports whether the store is healthy (not degraded). */
    public synchronized boolean ensureHealthy() {
        ensureLoaded();
        return loadedSuccessfully;
    }

    /** One-time lazy load for entry points used before an explicit {@code load()}. */
    private void ensureLoaded() {
        if (!loadAttempted) {
            load();
        }
    }

    public synchronized void load() {
        loadAttempted = true;
        Map<UUID, CombatPlayer> staging = new LinkedHashMap<>();
        Path path = file.toPath();
        try {
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(path)) {
                players = staging;
                loadedSuccessfully = true;
                loadGeneration++;
                return;
            }
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalArgumentException("players.yml is not a regular file");
            }
            String raw = Files.readString(path, StandardCharsets.UTF_8);
            if (raw.isEmpty() || raw.isBlank()) {
                throw new IllegalArgumentException("players.yml is empty or blank");
            }
            Object parsed = strictYamlLoad(raw);
            if (parsed == null) {
                throw new IllegalArgumentException("players.yml root is empty");
            }
            Map<String, Object> root = asStringKeyedMap(parsed, "root");
            for (String key : root.keySet()) {
                if (!"players".equals(key)) {
                    throw new IllegalArgumentException("unknown top-level key: " + key);
                }
            }
            if (root.isEmpty()) {
                throw new IllegalArgumentException("players.yml root {} is not the canonical empty form");
            }
            {
                Object playersObj = root.get("players");
                if (playersObj == null) {
                    throw new IllegalArgumentException("players value is null");
                }
                Map<String, Object> playersMap = asStringKeyedMap(playersObj, "players");
                for (Map.Entry<String, Object> entry : playersMap.entrySet()) {
                    UUID id;
                    try {
                        id = UUID.fromString(entry.getKey());
                    } catch (IllegalArgumentException ex) {
                        throw new IllegalArgumentException("invalid player uuid key: " + entry.getKey(), ex);
                    }
                    Map<String, Object> row = asStringKeyedMap(entry.getValue(), "players." + entry.getKey());
                    if (staging.containsKey(id)) {
                        throw new IllegalArgumentException(
                                "duplicate player uuid key (case-insensitive): " + entry.getKey());
                    }
                    staging.put(id, parseRow(id, row));
                }
            }
        } catch (Exception ex) {
            loadedSuccessfully = false;
            loadGeneration = 0L;
            if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                preserveCorruptOriginal(path);
            }
            logger.warning("FuguCombat players.yml strict load failed (store degraded, writes suppressed): "
                    + ex.getMessage());
            return;
        }
        players = staging;
        loadedSuccessfully = true;
        loadGeneration++;
    }

    /**
     * Copies a corrupt regular file aside without touching the original. The copy is created
     * non-overwriting ({@code players.yml.corrupt-<epochMillis>}, then {@code -1}, {@code -2}...),
     * fsynced, and verified byte-for-byte against the original. Any failure here only logs a
     * warning; the caller stays degraded regardless.
     */
    private void preserveCorruptOriginal(Path path) {
        try {
            byte[] original = Files.readAllBytes(path);
            Path parent = path.toAbsolutePath().getParent();
            if (parent == null) {
                parent = dataFolder.toPath().toAbsolutePath();
            }
            String baseName = file.getName() + ".corrupt-" + System.currentTimeMillis();
            for (int attempt = 0; ; attempt++) {
                Path candidate = parent.resolve(attempt == 0 ? baseName : baseName + "-" + attempt);
                try (FileChannel channel =
                        FileChannel.open(candidate, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                    ByteBuffer buffer = ByteBuffer.wrap(original);
                    while (buffer.hasRemaining()) {
                        channel.write(buffer);
                    }
                    channel.force(true);
                } catch (FileAlreadyExistsException collision) {
                    continue;
                }
                if (!Arrays.equals(Files.readAllBytes(candidate), original)) {
                    logger.warning(
                            "FuguCombat players.yml corrupt-copy verification mismatch: " + candidate.getFileName());
                } else {
                    logger.warning(
                            "FuguCombat players.yml corrupt original preserved as " + candidate.getFileName());
                }
                return;
            }
        } catch (Exception preserveFailure) {
            logger.warning(
                    "FuguCombat players.yml corrupt-copy preservation failed: " + preserveFailure.getMessage());
        }
    }

    private CombatPlayer parseRow(UUID id, Map<String, Object> row) {
        for (String key : row.keySet()) {
            if (!ROW_KEYS.contains(key)) {
                throw new IllegalArgumentException("unknown player row key: " + key);
            }
        }
        CombatPlayer player = new CombatPlayer(id);
        if (row.containsKey("job")) {
            String jobRaw = stringValue(row.get("job"), "job");
            if (!jobRaw.isEmpty()) {
                CombatJob.fromId(jobRaw)
                        .ifPresentOrElse(
                                player::job,
                                () -> {
                                    throw new IllegalArgumentException("invalid job: " + jobRaw);
                                });
            }
        }
        if (row.containsKey("mode")) {
            player.mode(validMode(stringValue(row.get("mode"), "mode")));
        }
        if (row.containsKey("souls")) {
            player.souls(intAtLeast(row.get("souls"), 0, "souls"));
        }
        if (row.containsKey("passive-points")) {
            player.passivePoints(intAtLeast(row.get("passive-points"), 0, "passive-points"));
        }
        if (row.containsKey("proofs")) {
            player.proofs(intAtLeast(row.get("proofs"), 0, "proofs"));
        }
        if (row.containsKey("passives")) {
            for (String passive : stringList(row.get("passives"), "passives")) {
                player.unlockPassive(passive);
            }
        }
        List<String> loadout =
                row.containsKey("loadout") ? stringList(row.get("loadout"), "loadout") : List.of();
        if (loadout.size() > 6) {
            throw new IllegalArgumentException("loadout length > 6: " + loadout.size());
        }
        List<String> loadoutUids =
                row.containsKey("loadout-uids")
                        ? stringList(row.get("loadout-uids"), "loadout-uids")
                        : List.of();
        if (loadoutUids.size() > 6) {
            throw new IllegalArgumentException("loadout-uids length > 6: " + loadoutUids.size());
        }
        player.ensureLoadout();
        for (int i = 0; i < Math.min(6, loadout.size()); i++) {
            String uid = i < loadoutUids.size() ? loadoutUids.get(i) : "";
            player.setLoadoutBinding(i, loadout.get(i), uid);
        }
        if (row.containsKey("job-loadouts")) {
            Map<String, Object> jobLoadouts = asStringKeyedMap(row.get("job-loadouts"), "job-loadouts");
            for (Map.Entry<String, Object> jobEntry : jobLoadouts.entrySet()) {
                CombatJob targetJob = validJob(jobEntry.getKey(), "job-loadouts");
                Map<String, Object> jobRow = asStringKeyedMap(jobEntry.getValue(), "job-loadouts." + jobEntry.getKey());
                for (String key : jobRow.keySet()) {
                    if (!"skills".equals(key) && !"uids".equals(key)) {
                        throw new IllegalArgumentException("unknown job-loadouts key: " + key);
                    }
                }
                List<String> skills =
                        jobRow.containsKey("skills")
                                ? stringList(jobRow.get("skills"), "job-loadouts.skills")
                                : List.of();
                List<String> uids =
                        jobRow.containsKey("uids")
                                ? stringList(jobRow.get("uids"), "job-loadouts.uids")
                                : List.of();
                if (skills.size() > 6 || uids.size() > 6) {
                    throw new IllegalArgumentException("job-loadout length > 6 for job " + jobEntry.getKey());
                }
                player.putJobLoadout(targetJob, skills, uids);
            }
        }
        if (row.containsKey("pity")) {
            player.pity(intAtLeast(row.get("pity"), 0, "pity"));
        }
        if (row.containsKey("first-clear")) {
            player.firstClear(booleanValue(row.get("first-clear"), "first-clear"));
        }
        if (row.containsKey("combat-xp")) {
            player.combatXp(longAtLeast(row.get("combat-xp"), 0L, "combat-xp"));
        }
        if (row.containsKey("life-xp")) {
            player.lifeXp(longAtLeast(row.get("life-xp"), 0L, "life-xp"));
        }
        if (row.containsKey("job-xp")) {
            Map<String, Object> jobXp = asStringKeyedMap(row.get("job-xp"), "job-xp");
            for (Map.Entry<String, Object> jobEntry : jobXp.entrySet()) {
                CombatJob targetJob = validJob(jobEntry.getKey(), "job-xp");
                player.jobXp(targetJob, longAtLeast(jobEntry.getValue(), 0L, "job-xp." + jobEntry.getKey()));
            }
        }
        if (row.containsKey("global-runes")) {
            for (String runeId : stringList(row.get("global-runes"), "global-runes")) {
                player.unlockGlobalRune(runeId);
            }
        } else {
            CombatTreeService.migrateLegacyAtkRunes(player);
        }
        if (row.containsKey("equipped-global-runes")) {
            player.clearNonCoreEquippedGlobalRunes();
            for (String runeId : stringList(row.get("equipped-global-runes"), "equipped-global-runes")) {
                player.setGlobalRuneEquipped(runeId, true);
            }
        }
        if (row.containsKey("job-runes")) {
            Map<String, Object> jobRunes = asStringKeyedMap(row.get("job-runes"), "job-runes");
            for (Map.Entry<String, Object> jobEntry : jobRunes.entrySet()) {
                CombatJob targetJob = validJob(jobEntry.getKey(), "job-runes");
                for (String runeId : stringList(jobEntry.getValue(), "job-runes." + jobEntry.getKey())) {
                    player.unlockJobRune(targetJob, runeId);
                }
            }
        }
        if (row.containsKey("equipped-job-runes")) {
            Map<String, Object> equipped =
                    asStringKeyedMap(row.get("equipped-job-runes"), "equipped-job-runes");
            for (Map.Entry<String, Object> jobEntry : equipped.entrySet()) {
                CombatJob targetJob = validJob(jobEntry.getKey(), "equipped-job-runes");
                player.clearNonCoreEquippedJobRunes(targetJob);
                for (String runeId : stringList(jobEntry.getValue(), "equipped-job-runes." + jobEntry.getKey())) {
                    player.setJobRuneEquipped(targetJob, runeId, true);
                }
            }
        }
        player.ensureRuneCores();
        if (row.containsKey("rpg-migrated")) {
            player.rpgMigrated(booleanValue(row.get("rpg-migrated"), "rpg-migrated"));
        }
        if (row.containsKey("migrated-lifetime-xp")) {
            player.migratedLifetimeXp(longAtLeast(row.get("migrated-lifetime-xp"), 0L, "migrated-lifetime-xp"));
        }
        if (row.containsKey("macro")) {
            List<Object> macroRaw = asList(row.get("macro"), "macro");
            List<Integer> macro = new ArrayList<>(macroRaw.size());
            for (Object value : macroRaw) {
                macro.add(strictInt(value, "macro"));
            }
            player.macro(macro);
        }
        if (row.containsKey("skills")) {
            Map<String, Object> skillsSection = asStringKeyedMap(row.get("skills"), "skills");
            for (Map.Entry<String, Object> skillEntry : skillsSection.entrySet()) {
                String uid = skillEntry.getKey();
                Map<String, Object> skillRow = asStringKeyedMap(skillEntry.getValue(), "skills." + uid);
                for (String key : skillRow.keySet()) {
                    if (!SKILL_ROW_KEYS.contains(key)) {
                        throw new IllegalArgumentException("unknown skills row key: " + key);
                    }
                }
                if (!skillRow.containsKey("skill-id")) {
                    throw new IllegalArgumentException("skills." + uid + ".skill-id missing");
                }
                String skillId = stringValue(skillRow.get("skill-id"), "skills.skill-id");
                if (skillId.isBlank()) {
                    throw new IllegalArgumentException("skills." + uid + ".skill-id blank");
                }
                int level =
                        skillRow.containsKey("level")
                                ? intAtLeast(skillRow.get("level"), 1, "skills.level")
                                : 1;
                Rarity rarity =
                        skillRow.containsKey("rarity")
                                ? validRarity(stringValue(skillRow.get("rarity"), "skills.rarity"))
                                : Rarity.COMMON;
                int uniqueTier =
                        skillRow.containsKey("unique-tier")
                                ? intAtLeast(skillRow.get("unique-tier"), 0, "skills.unique-tier")
                                : rarity.uniqueTier();
                boolean evolved =
                        skillRow.containsKey("evolved")
                                ? booleanValue(skillRow.get("evolved"), "skills.evolved")
                                : false;
                boolean locked =
                        skillRow.containsKey("locked")
                                ? booleanValue(skillRow.get("locked"), "skills.locked")
                                : false;
                Map<StatKey, Integer> stats = new LinkedHashMap<>();
                if (skillRow.containsKey("stats")) {
                    Map<String, Object> statsSection = asStringKeyedMap(skillRow.get("stats"), "skills.stats");
                    for (Map.Entry<String, Object> statEntry : statsSection.entrySet()) {
                        StatKey statKey = StatKey.fromId(statEntry.getKey());
                        if (statKey == null) {
                            throw new IllegalArgumentException("invalid stats key: " + statEntry.getKey());
                        }
                        int value = intAtLeast(statEntry.getValue(), 0, "skills.stats." + statEntry.getKey());
                        if (value > 0) {
                            stats.put(statKey, value);
                        }
                    }
                }
                try {
                    SkillItem item = new SkillItem(skillId, level, rarity, uniqueTier, stats, evolved);
                    player.addStoredSkill(new StoredSkill(uid, item, locked));
                } catch (IllegalArgumentException ex) {
                    throw new IllegalArgumentException("invalid stored skill uid=" + uid + ": " + ex.getMessage(), ex);
                }
            }
        }
        if (row.containsKey("starter-claimed-jobs")) {
            for (String jobId : stringList(row.get("starter-claimed-jobs"), "starter-claimed-jobs")) {
                player.markStarterClaimed(validJob(jobId, "starter-claimed-jobs"));
            }
        } else {
            if (player.job() != null) {
                player.markStarterClaimed(player.job());
            }
            for (StoredSkill stored : player.storage()) {
                CombatSkills.jobOf(stored.item().skillId()).ifPresent(player::markStarterClaimed);
            }
        }
        return player;
    }

    // ---- Strict raw-YAML validation helpers (no Bukkit silent type coercion) ----

    private static Object strictYamlLoad(String raw) {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        try {
            return new Yaml(options).load(raw);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("YAML parse failed (duplicate keys rejected): " + ex.getMessage(), ex);
        }
    }

    private static Map<String, Object> asStringKeyedMap(Object value, String field) {
        if (!(value instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException(field + " must be a mapping");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new IllegalArgumentException(field + " key must be a string: " + entry.getKey());
            }
            out.put(key, entry.getValue());
        }
        return out;
    }

    private static List<Object> asList(Object value, String field) {
        if (!(value instanceof List<?> rawList)) {
            throw new IllegalArgumentException(field + " must be a list");
        }
        return new ArrayList<>(rawList);
    }

    private static List<String> stringList(Object value, String field) {
        List<Object> rawList = asList(value, field);
        List<String> out = new ArrayList<>(rawList.size());
        for (Object element : rawList) {
            if (!(element instanceof String text)) {
                throw new IllegalArgumentException(field + " elements must be strings");
            }
            out.add(text);
        }
        return out;
    }

    private static String stringValue(Object value, String field) {
        if (!(value instanceof String text)) {
            throw new IllegalArgumentException(field + " must be a string");
        }
        return text;
    }

    private static boolean booleanValue(Object value, String field) {
        if (!(value instanceof Boolean bool)) {
            throw new IllegalArgumentException(field + " must be a boolean");
        }
        return bool;
    }

    /** Integer-frame fields accept only integral {@link Number}s within the int range. */
    private static int strictInt(Object value, String field) {
        if (!(value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)) {
            throw new IllegalArgumentException(field + " must be an integer number");
        }
        long v = ((Number) value).longValue();
        if (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(field + " out of int range: " + v);
        }
        return (int) v;
    }

    private static int intAtLeast(Object value, int min, String field) {
        int v = strictInt(value, field);
        if (v < min) {
            throw new IllegalArgumentException(field + " must be >= " + min + ": " + v);
        }
        return v;
    }

    /** Long-frame fields accept only integral {@link Number}s. */
    private static long strictLong(Object value, String field) {
        if (!(value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)) {
            throw new IllegalArgumentException(field + " must be an integer number");
        }
        return ((Number) value).longValue();
    }

    private static long longAtLeast(Object value, long min, String field) {
        long v = strictLong(value, field);
        if (v < min) {
            throw new IllegalArgumentException(field + " must be >= " + min + ": " + v);
        }
        return v;
    }

    private static CombatJob validJob(String raw, String field) {
        return CombatJob.fromId(raw)
                .orElseThrow(() -> new IllegalArgumentException(field + " invalid job: " + raw));
    }

    private static CombatMode validMode(String raw) {
        return java.util.Arrays.stream(CombatMode.values())
                .filter(m -> m.id().equalsIgnoreCase(raw.trim()) || m.name().equalsIgnoreCase(raw.trim()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("invalid mode: " + raw));
    }

    private static Rarity validRarity(String raw) {
        return java.util.Arrays.stream(Rarity.values())
                .filter(r -> r.id().equalsIgnoreCase(raw.trim()) || r.name().equalsIgnoreCase(raw.trim()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("invalid rarity: " + raw));
    }

    public synchronized CombatPlayer getOrCreate(Player player) {
        return getOrCreate(player.getUniqueId());
    }

    public synchronized CombatPlayer getOrCreate(UUID id) {
        ensureLoaded();
        CombatPlayer existing = players.get(id);
        if (existing != null) {
            return existing;
        }
        if (!loadedSuccessfully) {
            // Degraded (corrupt store): never insert a new persistent row; hand back a
            // transient instance whose changes cannot be saved.
            return new CombatPlayer(id);
        }
        return players.computeIfAbsent(id, CombatPlayer::new);
    }

    /** Pure read: returns the loaded row or {@code null}; never creates one. */
    public synchronized CombatPlayer get(UUID id) {
        return players.get(id);
    }

    /**
     * Saved job of one player, or {@code null} when there is no saved row.
     *
     * <p>Reads the in-memory cache only (no YAML reload, no {@code Player} lookup) so TAB can ask
     * once per snapshot. Does not create a row.
     */
    public synchronized CombatJob jobOf(UUID id) {
        if (id == null) {
            return null;
        }
        CombatPlayer data = players.get(id);
        return data == null ? null : data.job();
    }

    public synchronized void save(Player player) {
        ensureLoaded();
        if (player == null || !loadedSuccessfully) {
            return;
        }
        save(players.computeIfAbsent(player.getUniqueId(), CombatPlayer::new));
    }

    /** Marks the in-memory row dirty. The scheduler flushes every 20s and on quit. */
    public synchronized void save(CombatPlayer player) {
        ensureLoaded();
        if (player == null || !loadedSuccessfully) {
            return;
        }
        players.put(player.playerId(), player);
        dirty = true;
    }

    public synchronized void flush() {
        ensureLoaded();
        if (!loadedSuccessfully) {
            return;
        }
        if (dirty) {
            trySaveAll();
        }
    }

    public synchronized void saveAll() {
        trySaveAll();
    }

    /**
     * Atomically persists all rows: serializes to UTF-8 bytes, fsyncs a unique temp file in the
     * same directory, re-checks the load generation fence, atomically replaces the target (no
     * non-atomic fallback), then verifies the target reads back byte-for-byte identical.
     *
     * @return {@code true} only when the bytes on disk exactly match what was serialized
     */
    public synchronized boolean trySaveAll() {
        ensureLoaded();
        if (!loadedSuccessfully || loadGeneration <= 0L) {
            logger.warning("FuguCombat players.yml save suppressed: store degraded (strict load failed)");
            return false;
        }
        long expectedGen = loadGeneration;
        YamlConfiguration yaml = new YamlConfiguration();
        if (players.isEmpty()) {
            yaml.set("players", new LinkedHashMap<>());
        }
        for (CombatPlayer player : players.values()) {
            String base = "players." + player.playerId() + ".";
            yaml.set(base + "job", player.job() == null ? "" : player.job().id());
            yaml.set(base + "mode", player.mode().id());
            yaml.set(base + "souls", player.souls());
            yaml.set(base + "passive-points", player.passivePoints());
            yaml.set(base + "proofs", player.proofs());
            yaml.set(base + "passives", List.copyOf(player.passives()));
            player.ensureLoadout();
            yaml.set(base + "loadout", List.copyOf(player.loadout()));
            yaml.set(base + "loadout-uids", List.copyOf(player.loadoutUids()));
            for (Map.Entry<CombatJob, List<String>> entry : player.jobLoadouts().entrySet()) {
                CombatJob targetJob = entry.getKey();
                String jobBase = base + "job-loadouts." + targetJob.id() + ".";
                yaml.set(jobBase + "skills", List.copyOf(entry.getValue()));
                List<String> uids = player.jobLoadoutUids().getOrDefault(targetJob, List.of());
                yaml.set(jobBase + "uids", List.copyOf(uids));
            }
            List<String> claimedJobs = new ArrayList<>();
            for (CombatJob claimed : player.starterClaimedJobs()) {
                claimedJobs.add(claimed.id());
            }
            yaml.set(base + "starter-claimed-jobs", claimedJobs);
            yaml.set(base + "pity", player.pity());
            yaml.set(base + "first-clear", player.firstClear());
            yaml.set(base + "combat-xp", player.combatXp());
            yaml.set(base + "life-xp", player.lifeXp());
            for (Map.Entry<CombatJob, Long> entry : player.allJobXp().entrySet()) {
                if (entry.getValue() != null && entry.getValue() > 0L) {
                    yaml.set(base + "job-xp." + entry.getKey().id(), entry.getValue());
                }
            }
            yaml.set(base + "global-runes", List.copyOf(player.globalRunes()));
            yaml.set(
                    base + "equipped-global-runes",
                    List.copyOf(player.equippedGlobalRunes()));
            for (CombatJob targetJob : CombatJob.values()) {
                yaml.set(
                        base + "job-runes." + targetJob.id(),
                        List.copyOf(player.jobRunes(targetJob)));
                yaml.set(
                        base + "equipped-job-runes." + targetJob.id(),
                        List.copyOf(player.equippedJobRunes(targetJob)));
            }
            yaml.set(base + "rpg-migrated", player.rpgMigrated());
            yaml.set(base + "migrated-lifetime-xp", player.migratedLifetimeXp());
            yaml.set(base + "macro", List.copyOf(player.macro()));
            for (StoredSkill stored : player.storage()) {
                String skillBase = base + "skills." + stored.uid() + ".";
                SkillItem item = stored.item();
                yaml.set(skillBase + "skill-id", item.skillId());
                yaml.set(skillBase + "level", item.level());
                yaml.set(skillBase + "rarity", item.rarity().id());
                yaml.set(skillBase + "unique-tier", item.uniqueTier());
                yaml.set(skillBase + "evolved", item.evolved());
                yaml.set(skillBase + "locked", stored.locked());
                for (Map.Entry<StatKey, Integer> entry : item.stats().entrySet()) {
                    yaml.set(skillBase + "stats." + entry.getKey().id(), entry.getValue());
                }
            }
        }
        String yamlText = yaml.saveToString();
        if (players.isEmpty() || yamlText == null || yamlText.isBlank()) {
            yamlText = "players: {}\n";
        }
        byte[] bytes = yamlText.getBytes(StandardCharsets.UTF_8);
        Path target = file.toPath();
        Path temp = null;
        boolean tmpCreated = false;
        try {
            Path parent = target.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            temp =
                    target.resolveSibling(
                            file.getName()
                                    + "."
                                    + UUID.randomUUID().toString().substring(0, 8)
                                    + ".tmp");
            try (FileChannel channel =
                    FileChannel.open(temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                tmpCreated = true;
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            if (!loadedSuccessfully || loadGeneration != expectedGen) {
                dirty = true;
                logger.warning("FuguCombat players.yml save aborted: load generation changed during save");
                return false;
            }
            Files.move(
                    temp,
                    target,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
            if (!Arrays.equals(Files.readAllBytes(target), bytes)) {
                logger.severe(
                        "FuguCombat players.yml save verification failed: read-back mismatch (store degraded)");
                loadedSuccessfully = false;
                loadGeneration = 0L;
                dirty = true;
                return false;
            }
            dirty = false;
            return true;
        } catch (IOException ex) {
            dirty = true;
            logger.warning("FuguCombat players.yml save failed: " + ex.getMessage());
            return false;
        } finally {
            if (temp != null && tmpCreated) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // Best-effort temp cleanup; the save outcome is already decided.
                }
            }
        }
    }
}
