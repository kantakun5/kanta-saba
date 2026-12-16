package dev.fugu.crafting;

import org.bukkit.configuration.file.FileConfiguration;

/** 王殺しの道具（B-251）の解禁ゲート。既定 OFF。 */
record BossToolConfig(boolean enabled) {
    static final BossToolConfig DISABLED = new BossToolConfig(false);
    static final BossToolConfig ENABLED = new BossToolConfig(true);
    static final String CONFIG_PATH = "boss-tools.enabled";

    static BossToolConfig load(FileConfiguration config) {
        if (config == null) {
            return DISABLED;
        }
        return new BossToolConfig(config.getBoolean(CONFIG_PATH, false));
    }
}
