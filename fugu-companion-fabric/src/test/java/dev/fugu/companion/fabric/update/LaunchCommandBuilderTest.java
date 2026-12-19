package dev.fugu.companion.fabric.update;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class LaunchCommandBuilderTest {
    @Test
    void filtersClasspathJarAndReplacesQuickPlay() {
        RejoinProtocol.RejoinRequest request = new RejoinProtocol.RejoinRequest(
                "play.example.com:25565",
                "Play",
                "C:\\Java\\bin\\java.exe",
                "C:\\Minecraft",
                "com.example.Main",
                "newcp.jar;other.jar",
                List.of("-Xmx2G", "-cp", "oldcp", "-classpath", "oldcp2", "-jar", "old.jar",
                        "-Dfoo=bar", "-cp=attached", "-classpath=attached2", "-jar=attached3"),
                List.of("--username", "Steve", "--accessToken", "dummy",
                        "--quickPlayMultiplayer", "old.example:1", "--width", "800",
                        "--quickPlayMultiplayer=old2.example:2"));

        List<String> command = LaunchCommandBuilder.build(request);
        assertEquals(List.of(
                "C:\\Java\\bin\\java.exe",
                "-Xmx2G",
                "-Dfoo=bar",
                "-cp",
                "newcp.jar;other.jar",
                "com.example.Main",
                "--username", "Steve", "--accessToken", "dummy",
                "--width", "800",
                "--quickPlayMultiplayer", "play.example.com:25565"), command);
    }

    @Test
    void handlesEmptyArgs() {
        RejoinProtocol.RejoinRequest request = new RejoinProtocol.RejoinRequest(
                "localhost", "localhost", "C:\\java.exe", "C:\\mc", "Main", "cp.jar",
                List.of(), List.of());
        assertEquals(List.of("C:\\java.exe", "-cp", "cp.jar", "Main",
                "--quickPlayMultiplayer", "localhost"), LaunchCommandBuilder.build(request));
    }

    @Test
    void dropsTrailingClasspathFlagWithoutValue() {
        RejoinProtocol.RejoinRequest request = new RejoinProtocol.RejoinRequest(
                "localhost", "localhost", "C:\\java.exe", "C:\\mc", "Main", "cp.jar",
                List.of("-Xms512M", "-cp"), List.of("--quickPlayMultiplayer"));
        assertEquals(List.of("C:\\java.exe", "-Xms512M", "-cp", "cp.jar", "Main",
                "--quickPlayMultiplayer", "localhost"), LaunchCommandBuilder.build(request));
    }
}
