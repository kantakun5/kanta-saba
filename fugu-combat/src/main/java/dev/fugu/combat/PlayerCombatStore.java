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
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Player combat state in plugins/FuguCombat/players.yml. Atomic replace on save. */
public final class PlayerCombatStore {
    private final File dataFolder;
    private final Logger logger;
    private final File file;
    private final Map<UUID, CombatPlayer> players = new LinkedHashMap<>();
    private volatile boolean dirty;

    /**
     * Load health (B-257/B222-D025-P0): a genuinely empty store may be replaced freely, but an
     * unreadable file or any rejected row blocks replacement so the on-disk original is never
     * overwritten with a partial/empty image (not even on shutdown). Counts are reset per load.
     */
    public enum LoadHealth {
        /** No file, blank file, or an empty {@code players} section: nothing existed to lose. */
        EMPTY_OK,
        /** Every row parsed cleanly. */
        OK,
        /** Some rows loaded, some were rejected: replacement is blocked to preserve the original. */
        PARTIAL_REJECTED,
        /** Rows existed but every one was rejected: replacement is blocked. */
        ALL_REJECTED,
        /** The file could not be parsed/interpreted at all: replacement is blocked. */
        UNREADABLE
    }

    private LoadHealth loadHealth = LoadHealth.EMPTY_OK;
    private int rejectedPlayerRows;
    private int rejectedSkillRows;
    /** Bumped by every {@code save(...)}; a save image is committed only for its own generation. */
    private long generation;
    /** Highest generation whose complete image was atomically committed; stale snapshots never overwrite it. */
    private long committedGeneration = -1L;
    private boolean closed;
    private volatile Runnable saveSnapshotHookForTest;

    public PlayerCombatStore(JavaPlugin plugin) {
        this(plugin.getDataFolder(), plugin.getLogger());
    }

    public PlayerCombatStore(File dataFolder, Logger logger) {
        this.dataFolder = dataFolder;
        this.logger = logger == null ? Logger.getLogger(PlayerCombatStore.class.getName()) : logger;
        this.file = new File(dataFolder, "players.yml");
    }

    public synchronized void load() {
        players.clear();
        rejectedPlayerRows = 0;
        rejectedSkillRows = 0;
        dirty = false;
        if (!file.exists()) {
            // Normal empty: first install / an operator-deleted file. Safe to replace.
            loadHealth = LoadHealth.EMPTY_OK;
            return;
        }
        if (!file.isFile()) {
            // e.g. a directory sits at players.yml: unreadable, fail closed.
            loadHealth = LoadHealth.UNREADABLE;
            logger.warning(
                    "FuguCombat players.yml is not a regular file; load blocked and replacement "
                            + "is disabled so the original is preserved. Fix or remove the path to recover.");
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            // B-257 (B222-D025): use the throwing loader. loadConfiguration(File) swallows parse
            // errors into an empty config, which made a corrupt file indistinguishable from a
            // legitimately empty one and let the next save erase every player.
            yaml.load(file);
        } catch (Exception ex) {
            loadHealth = LoadHealth.UNREADABLE;
            logger.warning(
                    "FuguCombat players.yml could not be parsed ("
                            + ex.getMessage()
                            + "); load blocked and replacement is disabled so the original file is "
                            + "preserved. Fix the YAML (or remove it to reset) to recover.");
            return;
        }
        ConfigurationSection section = yaml.getConfigurationSection("players");
        if (section == null) {
            if (yaml.getKeys(false).isEmpty()) {
                // Blank / comment-only / "{}" document: genuinely empty.
                loadHealth = LoadHealth.EMPTY_OK;
                return;
            }
            // Content exists but has no readable players mapping (null/scalar/other keys):
            // replacing it would silently drop whatever is there, so block replacement.
            loadHealth = LoadHealth.UNREADABLE;
            logger.warning(
                    "FuguCombat players.yml has content but no readable 'players' section; "
                            + "load blocked and replacement is disabled so the original is preserved.");
            return;
        }
        if (section.getKeys(false).isEmpty()) {
            loadHealth = LoadHealth.EMPTY_OK;
            return;
        }
        for (String key : section.getKeys(false)) {
            UUID id;
            try {
                id = UUID.fromString(key);
            } catch (IllegalArgumentException ignored) {
                rejectedPlayerRows++;
                continue;
            }
            ConfigurationSection row = section.getConfigurationSection(key);
            if (row == null) {
                rejectedPlayerRows++;
                continue;
            }
            CombatPlayer player = new CombatPlayer(id);
            CombatJob.fromId(row.getString("job", "")).ifPresent(player::job);
            player.mode(CombatMode.fromId(row.getString("mode", "life")));
            player.souls(row.getInt("souls", 0));
            player.passivePoints(row.getInt("passive-points", 0));
            player.proofs(row.getInt("proofs", 0));
            for (String passive : row.getStringList("passives")) {
                player.unlockPassive(passive);
            }
            List<String> loadout = row.getStringList("loadout");
            List<String> loadoutUids = row.getStringList("loadout-uids");
            player.ensureLoadout();
            for (int i = 0; i < Math.min(6, loadout.size()); i++) {
                String uid = i < loadoutUids.size() ? loadoutUids.get(i) : "";
                player.setLoadoutBinding(i, loadout.get(i), uid);
            }
            ConfigurationSection jobLoadoutsSection = row.getConfigurationSection("job-loadouts");
            if (jobLoadoutsSection != null) {
                for (String jobKey : jobLoadoutsSection.getKeys(false)) {
                    ConfigurationSection jobRow = jobLoadoutsSection.getConfigurationSection(jobKey);
                    if (jobRow == null) {
                        continue;
                    }
                    CombatJob.fromId(jobKey)
                            .ifPresent(
                                    targetJob ->
                                            player.putJobLoadout(
                                                    targetJob,
                                                    jobRow.getStringList("skills"),
                                                    jobRow.getStringList("uids")));
                }
            }
            player.pity(row.getInt("pity", 0));
            player.firstClear(row.getBoolean("first-clear", false));
            player.combatXp(row.getLong("combat-xp", 0L));
            player.lifeXp(row.getLong("life-xp", 0L));
            ConfigurationSection jobXpSection = row.getConfigurationSection("job-xp");
            if (jobXpSection != null) {
                for (String jobKey : jobXpSection.getKeys(false)) {
                    long xp = jobXpSection.getLong(jobKey, 0L);
                    CombatJob.fromId(jobKey).ifPresent(targetJob -> player.jobXp(targetJob, xp));
                }
            }
            if (row.contains("global-runes")) {
                for (String runeId : row.getStringList("global-runes")) {
                    player.unlockGlobalRune(runeId);
                }
            } else {
                CombatTreeService.migrateLegacyAtkRunes(player);
            }
            if (row.contains("equipped-global-runes")) {
                player.clearNonCoreEquippedGlobalRunes();
                for (String runeId : row.getStringList("equipped-global-runes")) {
                    player.setGlobalRuneEquipped(runeId, true);
                }
            }
            ConfigurationSection jobRunesSection = row.getConfigurationSection("job-runes");
            if (jobRunesSection != null) {
                for (String jobKey : jobRunesSection.getKeys(false)) {
                    CombatJob.fromId(jobKey)
                            .ifPresent(
                                    targetJob -> {
                                        for (String runeId : jobRunesSection.getStringList(jobKey)) {
                                            player.unlockJobRune(targetJob, runeId);
                                        }
                                    });
                }
            }
            ConfigurationSection equippedJobRunesSection =
                    row.getConfigurationSection("equipped-job-runes");
            if (equippedJobRunesSection != null) {
                for (String jobKey : equippedJobRunesSection.getKeys(false)) {
                    CombatJob.fromId(jobKey)
                            .ifPresent(
                                    targetJob -> {
                                        player.clearNonCoreEquippedJobRunes(targetJob);
                                        for (String runeId :
                                                equippedJobRunesSection.getStringList(jobKey)) {
                                            player.setJobRuneEquipped(targetJob, runeId, true);
                                        }
                                    });
                }
            }
            player.ensureRuneCores();
            player.rpgMigrated(row.getBoolean("rpg-migrated", false));
            player.migratedLifetimeXp(row.getLong("migrated-lifetime-xp", 0L));
            player.macro(row.getIntegerList("macro"));
            ConfigurationSection skillsSection = row.getConfigurationSection("skills");
            if (skillsSection != null) {
                for (String uid : skillsSection.getKeys(false)) {
                    ConfigurationSection skillRow = skillsSection.getConfigurationSection(uid);
                    if (skillRow == null) {
                        rejectedSkillRows++;
                        continue;
                    }
                    String skillId = skillRow.getString("skill-id", "");
                    if (skillId.isBlank()) {
                        rejectedSkillRows++;
                        continue;
                    }
                    int level = skillRow.getInt("level", 1);
                    Rarity rarity = Rarity.fromId(skillRow.getString("rarity", "common"));
                    int uniqueTier = skillRow.getInt("unique-tier", rarity.uniqueTier());
                    boolean evolved = skillRow.getBoolean("evolved", false);
                    boolean locked = skillRow.getBoolean("locked", false);
                    Map<StatKey, Integer> stats = new LinkedHashMap<>();
                    ConfigurationSection statsSection = skillRow.getConfigurationSection("stats");
                    if (statsSection != null) {
                        for (String statName : statsSection.getKeys(false)) {
                            StatKey statKey = StatKey.fromId(statName);
                            int value = statsSection.getInt(statName, 0);
                            if (statKey != null && value > 0) {
                                stats.put(statKey, value);
                            }
                        }
                    }
                    try {
                        SkillItem item = new SkillItem(skillId, level, rarity, uniqueTier, stats, evolved);
                        player.addStoredSkill(new StoredSkill(uid, item, locked));
                    } catch (IllegalArgumentException ex) {
                        rejectedSkillRows++;
                        logger.warning("Skipping invalid stored skill uid=" + uid + ": " + ex.getMessage());
                    }
                }
            }
            if (row.contains("starter-claimed-jobs")) {
                for (String jobId : row.getStringList("starter-claimed-jobs")) {
                    CombatJob.fromId(jobId).ifPresent(player::markStarterClaimed);
                }
            } else {
                if (player.job() != null) {
                    player.markStarterClaimed(player.job());
                }
                for (StoredSkill stored : player.storage()) {
                    CombatSkills.jobOf(stored.item().skillId())
                            .ifPresent(player::markStarterClaimed);
                }
            }
            players.put(id, player);
        }
        if (rejectedPlayerRows > 0 || rejectedSkillRows > 0) {
            // Mixed or all-rejected load: valid rows remain usable in memory, but the file on
            // disk still holds the rejected rows, so replacement stays blocked (also at
            // shutdown) until an operator repairs the YAML. Rewriting now would permanently
            // drop the rejected data.
            loadHealth = players.isEmpty() ? LoadHealth.ALL_REJECTED : LoadHealth.PARTIAL_REJECTED;
            logger.warning(
                    "FuguCombat players.yml load rejected rows (players="
                            + rejectedPlayerRows
                            + ", skills="
                            + rejectedSkillRows
                            + ", loaded="
                            + players.size()
                            + "); replacement is disabled and the original file is preserved. "
                            + "Fix the YAML to recover saving.");
        } else {
            loadHealth = LoadHealth.OK;
        }
    }

    public synchronized CombatPlayer getOrCreate(Player player) {
        return players.computeIfAbsent(player.getUniqueId(), CombatPlayer::new);
    }

    public synchronized CombatPlayer getOrCreate(UUID id) {
        return players.computeIfAbsent(id, CombatPlayer::new);
    }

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
        if (player == null) {
            return;
        }
        save(players.computeIfAbsent(player.getUniqueId(), CombatPlayer::new));
    }

    /** Marks the in-memory row dirty. The scheduler flushes every 20s and on quit. */
    public synchronized void save(CombatPlayer player) {
        if (player == null) {
            return;
        }
        players.put(player.playerId(), player);
        dirty = true;
        generation++;
    }

    public synchronized LoadHealth loadHealth() {
        return loadHealth;
    }

    /** True when replacement of players.yml is blocked (unreadable / partially rejected load). */
    public synchronized boolean isReplacementBlocked() {
        return loadHealth == LoadHealth.PARTIAL_REJECTED
                || loadHealth == LoadHealth.ALL_REJECTED
                || loadHealth == LoadHealth.UNREADABLE;
    }

    public synchronized int rejectedPlayerRows() {
        return rejectedPlayerRows;
    }

    public synchronized int rejectedSkillRows() {
        return rejectedSkillRows;
    }

    public synchronized boolean isDirty() {
        return dirty;
    }

    public synchronized boolean isClosed() {
        return closed;
    }

    synchronized long generation() {
        return generation;
    }

    synchronized long committedGeneration() {
        return committedGeneration;
    }

    /** Test seam: runs after a save image snapshot is composed, before it is committed. */
    synchronized void setSaveSnapshotHookForTest(Runnable hook) {
        this.saveSnapshotHookForTest = hook;
    }

    /**
     * Final flush, then seal the store (B-257/B222-D025): after close, delayed flush/saveAll
     * calls (e.g. a periodic task racing shutdown) can no longer replace players.yml, and a
     * blocked load still preserves the original at shutdown. Idempotent.
     */
    public synchronized void close() {
        if (closed) {
            return;
        }
        saveAllLocked();
        closed = true;
    }

    public synchronized void flush() {
        if (dirty) {
            saveAllLocked();
        }
    }

    public synchronized void saveAll() {
        saveAllLocked();
    }

    /**
     * Single-writer save (all entry points are synchronized on this store): compose one complete
     * image for the current generation, preserve-and-verify the current file, then atomically
     * replace it. A stale snapshot (an older generation than the last committed one) never
     * overwrites a newer committed image, and {@code dirty} is cleared only when no newer
     * {@code save(...)} landed after the snapshot was composed. Returns whether the image was
     * committed. Blocked loads and a sealed (closed) store never replace the file.
     */
    private boolean saveAllLocked() {
        if (closed) {
            logger.warning("FuguCombat players.yml save ignored: store is closed (shutdown seal)");
            return false;
        }
        if (isReplacementBlocked()) {
            logger.warning(
                    "FuguCombat players.yml replacement blocked ("
                            + loadHealth
                            + ", rejectedPlayers="
                            + rejectedPlayerRows
                            + ", rejectedSkills="
                            + rejectedSkillRows
                            + "); original file preserved");
            return false;
        }
        long snapshotGeneration = generation;
        Path target = file.toPath();
        Path temp = target.resolveSibling(file.getName() + ".tmp");
        boolean moved = false;
        try {
            YamlConfiguration yaml = buildSaveImageLocked();
            Runnable hook = saveSnapshotHookForTest;
            if (hook != null) {
                hook.run();
            }
            if (snapshotGeneration < committedGeneration) {
                logger.warning(
                        "FuguCombat players.yml stale save aborted (snapshot generation "
                                + snapshotGeneration
                                + " < committed "
                                + committedGeneration
                                + "); newer committed image kept");
                return false;
            }
            if (!dataFolder.exists()) {
                dataFolder.mkdirs();
            }
            yaml.save(temp.toFile());
            if (!preserveOriginalLocked(target)) {
                dirty = true;
                deleteQuietly(temp);
                return false;
            }
            if (snapshotGeneration < committedGeneration) {
                logger.warning(
                        "FuguCombat players.yml stale save aborted before replace (snapshot generation "
                                + snapshotGeneration
                                + " < committed "
                                + committedGeneration
                                + "); newer committed image kept");
                deleteQuietly(temp);
                return false;
            }
            try {
                Files.move(
                        temp,
                        target,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
            committedGeneration = Math.max(committedGeneration, snapshotGeneration);
            if (generation == snapshotGeneration) {
                dirty = false;
            } else {
                // A save() landed after this snapshot was composed: this image is complete for
                // its generation, but the newer unsaved state must stay dirty for the next flush.
                dirty = true;
            }
            return true;
        } catch (IOException | RuntimeException ex) {
            dirty = true;
            logger.warning("FuguCombat players.yml save failed: " + ex.getMessage());
            if (!moved) {
                deleteQuietly(temp);
            }
            return false;
        }
    }

    /** Builds the complete save image from the in-memory rows. Caller must hold the store lock. */
    private YamlConfiguration buildSaveImageLocked() {
        YamlConfiguration yaml = new YamlConfiguration();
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
        return yaml;
    }

    /**
     * Copies the current {@code players.yml} to {@code players.yml.bak} and verifies it (regular
     * file, size, SHA-256) before any replacement. Returns {@code false} when preservation cannot
     * be proven, in which case the caller must not replace the original. A missing target has
     * nothing to preserve (first save after a normal-empty load).
     */
    private boolean preserveOriginalLocked(Path target) {
        try {
            if (!Files.exists(target)) {
                return true;
            }
            if (!Files.isRegularFile(target)) {
                logger.warning(
                        "FuguCombat players.yml preservation failed: target is not a regular file; replacement aborted");
                return false;
            }
            Path backup = target.resolveSibling(file.getName() + ".bak");
            Files.copy(target, backup, StandardCopyOption.REPLACE_EXISTING);
            if (!Files.isRegularFile(backup) || Files.size(backup) != Files.size(target)) {
                logger.warning(
                        "FuguCombat players.yml preservation failed: backup size mismatch; replacement aborted");
                return false;
            }
            if (!sha256Hex(backup).equals(sha256Hex(target))) {
                logger.warning(
                        "FuguCombat players.yml preservation failed: backup hash mismatch; replacement aborted");
                return false;
            }
            return true;
        } catch (IOException | RuntimeException ex) {
            logger.warning(
                    "FuguCombat players.yml preservation failed (" + ex.getMessage() + "); replacement aborted");
            return false;
        }
    }

    private static String sha256Hex(Path path) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IOException("SHA-256 unavailable", ex);
        }
        try (InputStream in = Files.newInputStream(path)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException | RuntimeException ignored) {
            // Best-effort temp cleanup only.
        }
    }
}
