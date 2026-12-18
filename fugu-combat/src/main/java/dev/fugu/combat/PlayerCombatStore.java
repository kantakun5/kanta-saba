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
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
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
        if (!file.isFile()) {
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection section = yaml.getConfigurationSection("players");
        if (section == null) {
            return;
        }
        for (String key : section.getKeys(false)) {
            UUID id;
            try {
                id = UUID.fromString(key);
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            ConfigurationSection row = section.getConfigurationSection(key);
            if (row == null) {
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
                        continue;
                    }
                    String skillId = skillRow.getString("skill-id", "");
                    if (skillId.isBlank()) {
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
    }

    public synchronized void flush() {
        if (dirty) {
            saveAll();
        }
    }

    public synchronized void saveAll() {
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
        try {
            if (!dataFolder.exists()) {
                dataFolder.mkdirs();
            }
            Path target = file.toPath();
            Path temp = target.resolveSibling(file.getName() + ".tmp");
            yaml.save(temp.toFile());
            try {
                Files.move(
                        temp,
                        target,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            dirty = false;
        } catch (IOException ex) {
            dirty = true;
            logger.warning("FuguCombat players.yml save failed: " + ex.getMessage());
        }
    }
}
