package dev.fugu.rpg.jobskill;

import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

/** Per-player per-skill cooldown (server authority). */
public final class JobSkillCooldownStore {
    private final File file;
    private final FileConfiguration yaml;
    private final Logger logger;

    public JobSkillCooldownStore(File dataFolder, Logger logger) {
        this.file = new File(Objects.requireNonNull(dataFolder), "job-skill-cd.yml");
        this.logger = Objects.requireNonNull(logger);
        this.yaml = YamlConfiguration.loadConfiguration(file);
    }

    public long remainingMs(UUID playerId, JobSkillType skill, boolean hunt) {
        long readyAt = yaml.getLong(key(playerId, skill, hunt), 0L);
        return Math.max(0L, readyAt - System.currentTimeMillis());
    }

    public boolean ready(UUID playerId, JobSkillType skill, boolean hunt) {
        return remainingMs(playerId, skill, hunt) <= 0L;
    }

    public void markUsed(UUID playerId, JobSkillType skill, boolean hunt) {
        long readyAt = System.currentTimeMillis() + skill.cooldownSec(hunt) * 1000L;
        yaml.set(key(playerId, skill, hunt), readyAt);
        save();
    }

    public void save() {
        try {
            yaml.save(file);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "job-skill-cd.yml save failed", ex);
        }
    }

    private static String key(UUID playerId, JobSkillType skill, boolean hunt) {
        String base = playerId + "." + skill.cooldownKey().toLowerCase(Locale.ROOT);
        return hunt ? base + ".hunt" : base;
    }
}
