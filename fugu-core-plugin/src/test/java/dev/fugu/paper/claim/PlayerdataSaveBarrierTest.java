package dev.fugu.paper.claim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlayerdataSaveBarrierTest {
    @TempDir Path temp;

    @Test
    void requiresTheMtimeToAdvance() {
        assertTrue(PlayerdataSaveBarrier.advanced(1000L, 1001L));
        assertTrue(PlayerdataSaveBarrier.advanced(-1L, 1000L));
        assertFalse(PlayerdataSaveBarrier.advanced(1000L, 1000L));
    }

    @Test
    void unreadableMtimeFailsClosed() {
        assertFalse(PlayerdataSaveBarrier.advanced(1000L, -1L));
        assertFalse(PlayerdataSaveBarrier.advanced(-1L, -1L));
    }

    @Test
    void playerdataPathUsesMainWorldEvenWhenPlayerIsInOtherDimension() throws Exception {
        UUID uuid = UUID.fromString("00000000-0000-0000-0000-0000000000e1");
        Path mainDir = temp.resolve("world");
        Path raidDir = temp.resolve("fugu_raid");
        Files.createDirectories(mainDir.resolve("players").resolve("data"));
        Files.createDirectories(raidDir);

        World mainWorld = stubWorld(mainDir);
        World raidWorld = stubWorld(raidDir);
        Server server = stubServer(List.of(mainWorld, raidWorld));
        Player player = stubPlayer(uuid, raidWorld, server, () -> {});

        Path expected = mainDir.resolve("players").resolve("data").resolve(uuid + ".dat").toAbsolutePath().normalize();
        assertEquals(expected, PlayerdataSaveBarrier.playerdataPath(player).toAbsolutePath().normalize());
    }

    @Test
    void playerdataPathFallsBackToPlayerWorldWhenServerWorldsEmpty() throws Exception {
        UUID uuid = UUID.fromString("00000000-0000-0000-0000-0000000000e2");
        Path playerDir = temp.resolve("custom_world");
        Files.createDirectories(playerDir.resolve("players").resolve("data"));

        World playerWorld = stubWorld(playerDir);
        Server server = stubServer(List.of());
        Player player = stubPlayer(uuid, playerWorld, server, () -> {});

        Path expected = playerDir.resolve("players").resolve("data").resolve(uuid + ".dat").toAbsolutePath().normalize();
        assertEquals(expected, PlayerdataSaveBarrier.playerdataPath(player).toAbsolutePath().normalize());
    }

    @Test
    void observeSaveDetectsSubMillisecondMtimeAdvance() throws Exception {
        UUID uuid = UUID.fromString("00000000-0000-0000-0000-0000000000e3");
        Path worldDir = temp.resolve("world_ns");
        Path dat = worldDir.resolve("players").resolve("data").resolve(uuid + ".dat");
        Files.createDirectories(dat.getParent());
        Files.writeString(dat, "same-bytes", StandardCharsets.UTF_8);
        Instant t0 = Instant.parse("2026-12-05T00:00:00.123100Z");
        Instant t1 = Instant.parse("2026-12-05T00:00:00.123900Z");
        Files.setLastModifiedTime(dat, FileTime.from(t0));

        World mainWorld = stubWorld(worldDir);
        Server server = stubServer(List.of(mainWorld));
        Player player = stubPlayer(uuid, mainWorld, server, () -> {
            try {
                Files.writeString(dat, "same-bytes", StandardCharsets.UTF_8);
                Files.setLastModifiedTime(dat, FileTime.from(t1));
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        });

        PlayerdataSaveBarrier barrier = new PlayerdataSaveBarrier(Logger.getLogger("test"));
        assertTrue(barrier.observeSave(player));
    }

    @Test
    void observeSaveDetectsContentChangeEvenWithoutMtimeAdvance() throws Exception {
        UUID uuid = UUID.fromString("00000000-0000-0000-0000-0000000000e4");
        Path worldDir = temp.resolve("world_hash");
        Path dat = worldDir.resolve("players").resolve("data").resolve(uuid + ".dat");
        Files.createDirectories(dat.getParent());
        Files.writeString(dat, "before-nbt", StandardCharsets.UTF_8);
        FileTime fixedTime = FileTime.from(Instant.parse("2026-12-05T00:00:00.500000Z"));
        Files.setLastModifiedTime(dat, fixedTime);

        World mainWorld = stubWorld(worldDir);
        Server server = stubServer(List.of(mainWorld));
        Player player = stubPlayer(uuid, mainWorld, server, () -> {
            try {
                // Exact same length (10 bytes) and exact same FileTime, different content
                Files.writeString(dat, "after-nbt!", StandardCharsets.UTF_8);
                Files.setLastModifiedTime(dat, fixedTime);
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        });

        PlayerdataSaveBarrier barrier = new PlayerdataSaveBarrier(Logger.getLogger("test"));
        assertTrue(barrier.observeSave(player));
    }

    @Test
    void observeSaveFailsClosedWhenUnchangedMissingOrThrows() throws Exception {
        UUID uuid = UUID.fromString("00000000-0000-0000-0000-0000000000e5");
        Path worldDir = temp.resolve("world_fail");
        Path dat = worldDir.resolve("players").resolve("data").resolve(uuid + ".dat");
        Files.createDirectories(dat.getParent());
        Files.writeString(dat, "static-nbt", StandardCharsets.UTF_8);
        FileTime fixedTime = FileTime.from(Instant.parse("2026-12-05T00:00:00.500000Z"));
        Files.setLastModifiedTime(dat, fixedTime);

        World mainWorld = stubWorld(worldDir);
        Server server = stubServer(List.of(mainWorld));
        PlayerdataSaveBarrier barrier = new PlayerdataSaveBarrier(Logger.getLogger("test"));

        Player noopPlayer = stubPlayer(uuid, mainWorld, server, () -> {});
        assertFalse(barrier.observeSave(noopPlayer));

        Player throwingPlayer = stubPlayer(uuid, mainWorld, server, () -> {
            throw new IllegalStateException("boom");
        });
        assertFalse(barrier.observeSave(throwingPlayer));

        Player deletingPlayer = stubPlayer(uuid, mainWorld, server, () -> {
            try {
                Files.deleteIfExists(dat);
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        });
        assertFalse(barrier.observeSave(deletingPlayer));
    }

    @Test
    void readErrorBeforeOrAfterFailsClosedInsteadOfTreatingAsMissing() throws Exception {
        Instant now = Instant.now();
        var present = new PlayerdataSaveBarrier.FileSnapshot(
                PlayerdataSaveBarrier.SnapshotStatus.PRESENT, now, 10L, new byte[] {1, 2, 3});
        var missing = PlayerdataSaveBarrier.FileSnapshot.MISSING;
        var readError = PlayerdataSaveBarrier.FileSnapshot.READ_ERROR;

        assertFalse(PlayerdataSaveBarrier.observedChange(readError, present));
        assertFalse(PlayerdataSaveBarrier.observedChange(present, readError));
        assertFalse(PlayerdataSaveBarrier.observedChange(readError, readError));
        assertFalse(PlayerdataSaveBarrier.observedChange(missing, readError));

        // Existing directory at .dat path triggers READ_ERROR rather than MISSING
        UUID uuid = UUID.fromString("00000000-0000-0000-0000-0000000000e6");
        Path worldDir = temp.resolve("world_readerr");
        Path datAsDir = worldDir.resolve("players").resolve("data").resolve(uuid + ".dat");
        Files.createDirectories(datAsDir);
        assertEquals(
                PlayerdataSaveBarrier.SnapshotStatus.READ_ERROR,
                PlayerdataSaveBarrier.readSnapshot(datAsDir).status());
    }

    private static World stubWorld(Path folder) {
        return (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[] {World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getWorldFolder" -> folder.toFile();
                    case "toString" -> "StubWorld(" + folder + ")";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static Server stubServer(List<World> worlds) {
        return (Server) Proxy.newProxyInstance(
                Server.class.getClassLoader(),
                new Class<?>[] {Server.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getWorlds" -> worlds;
                    case "toString" -> "StubServer";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static Player stubPlayer(UUID uuid, World world, Server server, Runnable saveAction) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "getWorld" -> world;
                    case "getServer" -> server;
                    case "saveData" -> {
                        saveAction.run();
                        yield null;
                    }
                    case "toString" -> "StubPlayer(" + uuid + ")";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
