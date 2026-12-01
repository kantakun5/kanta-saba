package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for BUG-003 (Raid external escape teleport guard). */
final class RaidEscapeGuardRegressionTest {
    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    private static final class TestFileConfiguration extends FileConfiguration {
        @Override
        public String saveToString() {
            return "";
        }

        @Override
        public void loadFromString(String contents) {
            throw new UnsupportedOperationException("read-only test configuration");
        }
    }

    @Test
    void raidEscapeTeleportHandlerRunsAtHighestIgnoringCancelled() throws Exception {
        Method m =
                RaidSessionGuardListener.class.getMethod(
                        "onRaidEscapeTeleport", PlayerTeleportEvent.class);
        EventHandler ann = m.getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGHEST, ann.priority());
        assertTrue(ann.ignoreCancelled());
    }

    @Test
    void guardedActiveParticipantExternalTeleportIsCancelledEvenFromOutsideRaidWorld(
            @TempDir Path tempDir) {
        Server previous =
                BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new TestFileConfiguration(),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidElevatorService elevator = new RaidElevatorService("fugu_raid", 1000L);
        RaidWorldService worldService = new RaidWorldService(plugin, config, elevator);
        RaidMailboxFallback mailbox =
                new RaidMailboxFallback(
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                        (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE);
        RaidRecoveryStore recoveryStore =
                new RaidRecoveryStore(
                        tempDir.resolve("pending-recoveries.yml"),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidRunService runService =
                new RaidRunService(plugin, config, worldService, mailbox, recoveryStore);
        RaidSessionGuardListener listener =
                new RaidSessionGuardListener(config, worldService, runService);

        try {
            World raidWorld = world("fugu_raid");
            World overworld = world("world");
            UUID participantId = UUID.fromString("00000000-0000-0000-0000-0000000000e1");
            UUID outsiderId = UUID.fromString("00000000-0000-0000-0000-0000000000e2");

            RaidRunSession session = sessionOf(runService);
            assertTrue(session.beginStarting("R-escape-test", 1L, 1L));
            assertTrue(session.activate(1200));
            assertTrue(session.addParticipant(participantId));

            List<String> participantMsgs = new ArrayList<>();
            Player participant =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (method, args) ->
                                    switch (method.getName()) {
                                        case "getUniqueId" -> participantId;
                                        case "getWorld" -> raidWorld;
                                        case "getName" -> "fugubot1";
                                        case "sendMessage" -> {
                                            if (args.length > 0 && args[0] instanceof String msg) {
                                                participantMsgs.add(msg);
                                            }
                                            yield null;
                                        }
                                        case "teleport" -> {
                                            Location target = (Location) args[0];
                                            Player self =
                                                    BukkitServerTestSupport.proxy(
                                                            Player.class,
                                                            (m2, a2) ->
                                                                    switch (m2.getName()) {
                                                                        case "getUniqueId" -> participantId;
                                                                        case "getWorld" -> raidWorld;
                                                                        default -> null;
                                                                    });
                                            PlayerTeleportEvent internalEvent =
                                                    new PlayerTeleportEvent(
                                                            self,
                                                            new Location(raidWorld, 0, 64, 0),
                                                            target,
                                                            PlayerTeleportEvent.TeleportCause.PLUGIN);
                                            listener.onRaidEscapeTeleport(internalEvent);
                                            yield !internalEvent.isCancelled();
                                        }
                                        default -> null;
                                    });

            // 1. External teleport from fugu_raid to overworld is cancelled.
            PlayerTeleportEvent externalFromRaid =
                    new PlayerTeleportEvent(
                            participant,
                            new Location(raidWorld, 8, 64, 8),
                            new Location(overworld, 0, 64, 0),
                            PlayerTeleportEvent.TeleportCause.PLUGIN);
            listener.onRaidEscapeTeleport(externalFromRaid);
            assertTrue(
                    externalFromRaid.isCancelled(),
                    "guarded participant external teleport from fugu_raid must be cancelled");
            assertFalse(participantMsgs.isEmpty());

            // 2. Active participant already in overworld is still cancelled (defense in depth).
            participantMsgs.clear();
            Player participantInOverworld =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (method, args) ->
                                    switch (method.getName()) {
                                        case "getUniqueId" -> participantId;
                                        case "getWorld" -> overworld;
                                        case "sendMessage" -> {
                                            if (args.length > 0 && args[0] instanceof String msg) {
                                                participantMsgs.add(msg);
                                            }
                                            yield null;
                                        }
                                        default -> null;
                                    });
            PlayerTeleportEvent externalFromOverworld =
                    new PlayerTeleportEvent(
                            participantInOverworld,
                            new Location(overworld, 10, 64, 10),
                            new Location(overworld, 200, 64, 200),
                            PlayerTeleportEvent.TeleportCause.PLUGIN);
            listener.onRaidEscapeTeleport(externalFromOverworld);
            assertTrue(
                    externalFromOverworld.isCancelled(),
                    "active participant external teleport must be cancelled even from overworld");

            // 3. Teleport staying inside fugu_raid is allowed.
            PlayerTeleportEvent intraRaid =
                    new PlayerTeleportEvent(
                            participant,
                            new Location(raidWorld, 8, 64, 8),
                            new Location(raidWorld, 24, 64, 24),
                            PlayerTeleportEvent.TeleportCause.PLUGIN);
            listener.onRaidEscapeTeleport(intraRaid);
            assertFalse(intraRaid.isCancelled());

            // 4. Legitimate exit via RaidWorldService#teleportPlayer is allowed.
            assertTrue(
                    worldService.teleportPlayer(participant, new Location(overworld, 0, 64, 0)),
                    "internal exit teleport must bypass escape guard");

            // 5. Non-participant in overworld is not affected.
            Player outsider =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (method, args) ->
                                    switch (method.getName()) {
                                        case "getUniqueId" -> outsiderId;
                                        case "getWorld" -> overworld;
                                        default -> null;
                                    });
            PlayerTeleportEvent outsiderTp =
                    new PlayerTeleportEvent(
                            outsider,
                            new Location(overworld, 0, 64, 0),
                            new Location(overworld, 100, 64, 100),
                            PlayerTeleportEvent.TeleportCause.PLUGIN);
            listener.onRaidEscapeTeleport(outsiderTp);
            assertFalse(outsiderTp.isCancelled());
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(previous);
        }
    }

    private static World world(String name) {
        return BukkitServerTestSupport.proxy(
                World.class, (method, args) -> "getName".equals(method.getName()) ? name : null);
    }

    private static RaidRunSession sessionOf(RaidRunService runService) {
        try {
            Field field = RaidRunService.class.getDeclaredField("session");
            field.setAccessible(true);
            return (RaidRunSession) field.get(runService);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Unable to access RaidRunService.session", ex);
        }
    }
}
