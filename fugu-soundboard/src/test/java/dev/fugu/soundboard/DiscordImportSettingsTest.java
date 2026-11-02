package dev.fugu.soundboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class DiscordImportSettingsTest {
    @Test
    void clampsMaxSoundsAndKeepsDefaults() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("discord.guild-id", "123456789012345678");
        yaml.set("discord.max-sounds", 999);
        DiscordImportSettings settings =
                DiscordImportSettings.load(yaml, Logger.getLogger("test"));
        assertEquals("123456789012345678", settings.guildId());
        assertEquals("discord-bot-token.txt", settings.tokenFile());
        assertEquals("ffmpeg", settings.ffmpegPath());
        assertFalse(settings.includeDefaultSounds());
        assertEquals(24, settings.maxSounds());
    }

    @Test
    void acceptsExplicitValues() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("discord.token-file", "token.txt");
        yaml.set("discord.ffmpeg-path", "C:/tools/ffmpeg.exe");
        yaml.set("discord.include-default-sounds", true);
        yaml.set("discord.max-sounds", 8);
        DiscordImportSettings settings =
                DiscordImportSettings.load(yaml, Logger.getLogger("test"));
        assertEquals("token.txt", settings.tokenFile());
        assertEquals("C:/tools/ffmpeg.exe", settings.ffmpegPath());
        assertEquals(true, settings.includeDefaultSounds());
        assertEquals(8, settings.maxSounds());
    }
}
