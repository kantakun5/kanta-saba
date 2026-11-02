package dev.fugu.soundboard;

import java.util.logging.Logger;
import org.bukkit.configuration.file.FileConfiguration;

/** Discord soundboard import settings. The token itself is never stored in config. */
record DiscordImportSettings(
        String guildId,
        String tokenFile,
        String ffmpegPath,
        boolean includeDefaultSounds,
        int maxSounds) {

    static DiscordImportSettings load(FileConfiguration config, Logger logger) {
        String guild = config.getString("discord.guild-id", "");
        if (guild == null) {
            guild = "";
        }
        guild = guild.trim();
        String tokenFile = config.getString("discord.token-file", "discord-bot-token.txt");
        if (tokenFile == null || tokenFile.isBlank()) {
            tokenFile = "discord-bot-token.txt";
        }
        String ffmpeg = config.getString("discord.ffmpeg-path", "ffmpeg");
        if (ffmpeg == null || ffmpeg.isBlank()) {
            ffmpeg = "ffmpeg";
        }
        boolean defaults = config.getBoolean("discord.include-default-sounds", false);
        int max = config.getInt("discord.max-sounds", 24);
        if (max < 1 || max > 48) {
            logger.warning("discord.max-sounds must be 1..48, using 24");
            max = 24;
        }
        return new DiscordImportSettings(
                guild, tokenFile.trim(), ffmpeg.trim(), defaults, max);
    }
}
