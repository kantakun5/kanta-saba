package dev.fugu.rpg.jobskill;

import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

/** Per-player two skill slots (1 and 2). */
public final class JobSkillBindStore {
    private final File file;
    private final FileConfiguration yaml;
    private final Logger logger;

    public JobSkillBindStore(File dataFolder, Logger logger) {
        this.file = new File(Objects.requireNonNull(dataFolder), "job-skill-binds.yml");
        this.logger = Objects.requireNonNull(logger);
        this.yaml = YamlConfiguration.loadConfiguration(file);
    }

    public Optional<JobSkillType> get(UUID playerId, int slot) {
        requireSlot(slot);
        String raw = yaml.getString(key(playerId, slot), "");
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        if ("generic".equalsIgnoreCase(raw)) {
            return Optional.of(JobSkillType.GENERIC);
        }
        return JobSkillType.fromJobName(raw);
    }

    public void set(UUID playerId, int slot, JobSkillType skill) {
        requireSlot(slot);
        yaml.set(key(playerId, slot), skill.cooldownKey());
        save();
    }

    public void clear(UUID playerId, int slot) {
        requireSlot(slot);
        yaml.set(key(playerId, slot), null);
        save();
    }

    public void save() {
        try {
            yaml.save(file);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "job-skill-binds.yml save failed", ex);
        }
    }

    private static void requireSlot(int slot) {
        if (slot != 1 && slot != 2) {
            throw new IllegalArgumentException("slot must be 1 or 2");
        }
    }

    private static String key(UUID playerId, int slot) {
        return playerId + ".slot" + slot;
    }
}
