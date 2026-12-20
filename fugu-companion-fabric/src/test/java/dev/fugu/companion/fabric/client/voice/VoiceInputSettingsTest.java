package dev.fugu.companion.fabric.client.voice;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VoiceInputSettingsTest {
    @TempDir Path gameDir;

    @BeforeEach
    void resetBefore() {
        VoiceInputSettings.resetForTest();
    }

    @AfterEach
    void resetAfter() {
        VoiceInputSettings.resetForTest();
    }

    @Test
    void defaultIsSystemDefaultWhenFileMissing() {
        VoiceInputSettings.ensureLoaded(gameDir);
        assertEquals("", VoiceInputSettings.selectedDevice());
    }

    @Test
    void selectDeviceSavesAndReloadRestores() throws Exception {
        VoiceInputSettings.ensureLoaded(gameDir);
        VoiceInputSettings.selectDevice("USB Mic | Some Description");
        assertEquals("USB Mic | Some Description", VoiceInputSettings.selectedDevice());

        Path file = gameDir.resolve("config/fugu-companion/voice.properties");
        assertTrue(Files.isRegularFile(file), "voice.properties must be saved");
        Properties saved = new Properties();
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            saved.load(reader);
        }
        assertEquals("USB Mic | Some Description", saved.getProperty("microphone"));

        VoiceInputSettings.resetForTest();
        assertEquals("", VoiceInputSettings.selectedDevice());
        VoiceInputSettings.ensureLoaded(gameDir);
        assertEquals("USB Mic | Some Description", VoiceInputSettings.selectedDevice());
    }

    @Test
    void selectDeviceNormalizesTrimNullAndBlank() {
        VoiceInputSettings.ensureLoaded(gameDir);
        VoiceInputSettings.selectDevice("  abc  ");
        assertEquals("abc", VoiceInputSettings.selectedDevice());
        VoiceInputSettings.selectDevice(null);
        assertEquals("", VoiceInputSettings.selectedDevice());
        VoiceInputSettings.selectDevice("   ");
        assertEquals("", VoiceInputSettings.selectedDevice());
        VoiceInputSettings.selectDevice("");
        assertEquals("", VoiceInputSettings.selectedDevice());
    }

    @Test
    void brokenFileFallsBackToSystemDefault() throws Exception {
        Path dir = gameDir.resolve("config/fugu-companion");
        Files.createDirectories(dir);
        // Malformed unicode escape makes Properties.load throw; must degrade safely.
        Files.writeString(dir.resolve("voice.properties"), "microphone=\\uZZZZbad\n", StandardCharsets.UTF_8);
        VoiceInputSettings.ensureLoaded(gameDir);
        assertEquals("", VoiceInputSettings.selectedDevice());
    }

    @Test
    void specialCharactersRoundTripThroughPropertiesFile() {
        String value = "Mic =Awesome: C:\\path\\mic #1 !x\t | desc 日本語";
        VoiceInputSettings.ensureLoaded(gameDir);
        VoiceInputSettings.selectDevice(value);
        VoiceInputSettings.resetForTest();
        VoiceInputSettings.ensureLoaded(gameDir);
        assertEquals(value, VoiceInputSettings.selectedDevice());
    }

    @Test
    void writeFailureKeepsSelectionInMemoryWithoutThrowing() throws Exception {
        Path dir = gameDir.resolve("config/fugu-companion");
        Files.createDirectories(dir);
        // A directory where the properties file should be forces the save to fail.
        Files.createDirectories(dir.resolve("voice.properties"));
        VoiceInputSettings.ensureLoaded(gameDir);
        assertDoesNotThrow(() -> VoiceInputSettings.selectDevice("Dev"));
        assertEquals("Dev", VoiceInputSettings.selectedDevice());
    }

    @Test
    void selectDeviceWithoutLoadDoesNotThrow() {
        VoiceInputSettings.selectDevice("  head set  ");
        assertEquals("head set", VoiceInputSettings.selectedDevice());
    }
}
