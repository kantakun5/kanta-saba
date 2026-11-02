package dev.fugu.paper.claim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlayerdataPathsTest {
    @TempDir Path temp;

    @Test
    void prefersModernPlayersDataWhenPlayersDirExists() throws Exception {
        UUID id = UUID.fromString("7f6ea1ec-386e-3cbd-a126-cc5c3d13273f");
        Path players = temp.resolve("players");
        Files.createDirectories(players.resolve("data"));
        Path modern = players.resolve("data").resolve(id + ".dat");
        Files.writeString(modern, "nbt");

        Path resolved = PlayerdataPaths.resolve(temp, id);
        assertEquals(modern.toAbsolutePath().normalize(), resolved.toAbsolutePath().normalize());
        assertTrue(PlayerdataPaths.isModernLayout(temp));
    }

    @Test
    void fallsBackToLegacyPlayerdata() throws Exception {
        UUID id = UUID.randomUUID();
        Path legacy = temp.resolve("playerdata").resolve(id + ".dat");
        Files.createDirectories(legacy.getParent());
        Files.writeString(legacy, "nbt");

        Path resolved = PlayerdataPaths.resolve(temp, id);
        assertEquals(legacy.toAbsolutePath().normalize(), resolved.toAbsolutePath().normalize());
        assertFalse(PlayerdataPaths.isModernLayout(temp));
    }

    @Test
    void walksUpFromDimensionFolderToLevelRoot() throws Exception {
        UUID id = UUID.fromString("7f6ea1ec-386e-3cbd-a126-cc5c3d13273f");
        Path level = temp.resolve("world");
        Path dim = level.resolve("dimensions").resolve("minecraft").resolve("overworld");
        Files.createDirectories(dim);
        Files.createDirectories(level.resolve("players").resolve("data"));
        Files.writeString(level.resolve("level.dat"), "x");
        Path modern = level.resolve("players").resolve("data").resolve(id + ".dat");
        Files.writeString(modern, "nbt");

        Path resolved = PlayerdataPaths.resolve(dim, id);
        assertEquals(modern.toAbsolutePath().normalize(), resolved.toAbsolutePath().normalize());
        assertTrue(PlayerdataPaths.isModernLayout(dim));
    }

    @Test
    void liveWorldFolderUsesModernLayoutWhenPresent() {
        Path world = Path.of("C:/Users/12100f/Desktop/26.2/world");
        org.junit.jupiter.api.Assumptions.assumeTrue(
                Files.isDirectory(world.resolve("players")), "live world/players is absent");
        UUID id = UUID.fromString("7f6ea1ec-386e-3cbd-a126-cc5c3d13273f");
        Path dim = world.resolve("dimensions").resolve("minecraft").resolve("overworld");
        Path fromDim = Files.isDirectory(dim) ? PlayerdataPaths.resolve(dim, id) : PlayerdataPaths.resolve(world, id);
        Path expected = world.resolve("players").resolve("data").resolve(id + ".dat");
        org.junit.jupiter.api.Assumptions.assumeTrue(
                Files.isRegularFile(fromDim), "live player dat is absent: " + fromDim);
        assertEquals(expected.toAbsolutePath().normalize(), fromDim.toAbsolutePath().normalize());
    }
}