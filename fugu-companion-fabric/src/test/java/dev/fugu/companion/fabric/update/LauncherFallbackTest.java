package dev.fugu.companion.fabric.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LauncherFallbackTest {
    @TempDir
    Path temp;

    @Test
    void findsLauncherInProgramFilesX86First() {
        Map<String, String> env = Map.of(
                "ProgramFiles(x86)", "C:\\PFx86",
                "ProgramFiles", "C:\\PF",
                "LOCALAPPDATA", "C:\\LA");
        var found = LauncherFallback.findLauncherExe(env, path -> path.toString().contains("PFx86"));
        assertTrue(found.isPresent());
        assertEquals(Path.of("C:\\PFx86", "Minecraft Launcher", "MinecraftLauncher.exe"), found.get());
    }

    @Test
    void fallsThroughInOrder() {
        Map<String, String> env = Map.of(
                "ProgramFiles", "C:\\PF",
                "LOCALAPPDATA", "C:\\LA");
        var found = LauncherFallback.findLauncherExe(env, path -> true);
        assertTrue(found.isPresent());
        assertTrue(found.get().toString().startsWith("C:\\PF"));
    }

    @Test
    void usesExplorerShellAppsFolderWhenNoLauncherExists() {
        Map<String, String> env = Map.of("LOCALAPPDATA", "C:\\LA");
        assertEquals(List.of("explorer.exe",
                        "shell:AppsFolder\\Microsoft.4297127D64EC6_8wekyb3d8bbwe!Minecraft"),
                LauncherFallback.fallbackCommand(env, path -> false));
    }

    @Test
    void usesLauncherExeWhenFound() {
        Map<String, String> env = Map.of("ProgramFiles", "C:\\PF");
        assertEquals(List.of("C:\\PF\\Minecraft Launcher\\MinecraftLauncher.exe"),
                LauncherFallback.fallbackCommand(env, path -> true));
    }

    @Test
    void writesAutoJoinWithTenMinuteExpiry() throws Exception {
        Path gameDir = temp.resolve("minecraft");
        long now = 1700000000000L;
        Path written = LauncherFallback.writeAutoJoin(gameDir, "play.example.com:25565", "My Server", now);
        assertEquals(gameDir.resolve(Path.of("config", "fugu-companion", "autojoin.properties")), written);
        Properties properties = PropertiesFiles.load(written);
        assertEquals("play.example.com:25565", properties.getProperty("server"));
        assertEquals("My Server", properties.getProperty("name"));
        assertEquals(Long.toString(now + 600_000L), properties.getProperty("expiresAtEpochMs"));
    }

    @Test
    void japaneseServerNameRoundTripsViaInputStream() throws Exception {
        Path gameDir = temp.resolve("minecraft-jp");
        Path written = LauncherFallback.writeAutoJoin(gameDir, "play.example.com:25565", "日本語サーバー", 5000L);
        Properties viaInputStream = new Properties();
        try (var input = Files.newInputStream(written)) {
            viaInputStream.load(input);
        }
        assertEquals("日本語サーバー", viaInputStream.getProperty("name"));
        assertEquals("play.example.com:25565", viaInputStream.getProperty("server"));
        assertEquals("日本語サーバー", PropertiesFiles.load(written).getProperty("name"));
    }

    @Test
    void autoJoinNameFallsBackToServerAndContainsNoToken() throws Exception {
        Path gameDir = temp.resolve("minecraft2");
        Path written = LauncherFallback.writeAutoJoin(gameDir, "play.example.com", "", 1000L);
        String text = Files.readString(written);
        assertTrue(text.contains("play.example.com"));
        assertTrue(PropertiesFiles.load(written).getProperty("name").equals("play.example.com"));
    }
}
