package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;

/** Regression test for BUG-003 (Magic Mirror / RTP raid world & active participant block). */
final class MirrorRaidGuardTest {
    interface FakeRaidPlugin extends Plugin {
        boolean isActiveRaidParticipant(UUID playerId);
    }

    private static Player fakePlayerInWorld(String worldName) {
        return fakePlayerInWorld(worldName, null, new ArrayList<>());
    }

    private static Player fakePlayerInWorld(
            String worldName, UUID playerId, List<String> messages) {
        World world =
                (World)
                        Proxy.newProxyInstance(
                                MirrorRaidGuardTest.class.getClassLoader(),
                                new Class<?>[] {World.class},
                                (p, m, a) -> "getName".equals(m.getName()) ? worldName : null);
        return (Player)
                Proxy.newProxyInstance(
                        MirrorRaidGuardTest.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (p, m, a) ->
                                switch (m.getName()) {
                                    case "getWorld" -> world;
                                    case "getUniqueId" -> playerId;
                                    case "sendMessage" -> {
                                        if (a != null && a.length > 0 && a[0] instanceof String s) {
                                            messages.add(s);
                                        }
                                        yield null;
                                    }
                                    default -> null;
                                });
    }

    private static Server installServerWithRaidPlugin(Plugin raidPlugin) {
        PluginManager pm =
                (PluginManager)
                        Proxy.newProxyInstance(
                                MirrorRaidGuardTest.class.getClassLoader(),
                                new Class<?>[] {PluginManager.class},
                                (p, m, a) -> {
                                    if ("getPlugin".equals(m.getName())
                                            && a != null
                                            && a.length == 1
                                            && "FuguRaid".equals(a[0])) {
                                        return raidPlugin;
                                    }
                                    return null;
                                });
        Server server =
                (Server)
                        Proxy.newProxyInstance(
                                MirrorRaidGuardTest.class.getClassLoader(),
                                new Class<?>[] {Server.class},
                                (p, m, a) -> {
                                    if ("getPluginManager".equals(m.getName())) {
                                        return pm;
                                    }
                                    return null;
                                });
        try {
            Field field = Bukkit.class.getDeclaredField("server");
            field.setAccessible(true);
            Server prev = (Server) field.get(null);
            field.set(null, server);
            return prev;
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Cannot install test Bukkit server", ex);
        }
    }

    private static void restoreServer(Server prev) {
        try {
            Field field = Bukkit.class.getDeclaredField("server");
            field.setAccessible(true);
            field.set(null, prev);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Cannot restore Bukkit server", ex);
        }
    }

    @Test
    void detectsRaidWorldAndAllowsOverworld() {
        assertTrue(MirrorService.isInRaidWorld(fakePlayerInWorld("fugu_raid")));
        assertFalse(MirrorService.isInRaidWorld(fakePlayerInWorld("world")));
        assertFalse(MirrorService.isInRaidWorld(null));
    }

    @Test
    void blocksActiveRaidParticipantEvenInOverworldViaMirrorAndRtpServices() {
        UUID participant = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
        UUID outsider = UUID.fromString("00000000-0000-0000-0000-0000000000b2");
        Set<UUID> active = Set.of(participant);
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("raid.world", "fugu_raid");

        Plugin raidPlugin =
                (Plugin)
                        Proxy.newProxyInstance(
                                MirrorRaidGuardTest.class.getClassLoader(),
                                new Class<?>[] {FakeRaidPlugin.class},
                                (p, m, a) ->
                                        switch (m.getName()) {
                                            case "isEnabled" -> true;
                                            case "getConfig" -> cfg;
                                            case "isActiveRaidParticipant" ->
                                                    a != null && a.length == 1 && active.contains(a[0]);
                                            default -> null;
                                        });

        Server prev = installServerWithRaidPlugin(raidPlugin);
        try {
            List<String> participantMsgs = new ArrayList<>();
            Player participantInOverworld = fakePlayerInWorld("world", participant, participantMsgs);
            assertTrue(MirrorService.isRaidBlocked(participantInOverworld));
            assertTrue(MirrorService.isInRaidWorld(participantInOverworld));

            MirrorService.run(null, participantInOverworld);
            RtpService.run(null, participantInOverworld);
            assertEquals(
                    List.of("レイド中は魔法の鏡を使えません", "レイド中は RTP できません"),
                    participantMsgs);

            Player outsiderInOverworld = fakePlayerInWorld("world", outsider, new ArrayList<>());
            assertFalse(MirrorService.isRaidBlocked(outsiderInOverworld));

            Player outsiderInRaid = fakePlayerInWorld("fugu_raid", outsider, new ArrayList<>());
            assertTrue(MirrorService.isRaidBlocked(outsiderInRaid));
        } finally {
            restoreServer(prev);
        }
    }

    @Test
    void failsClosedWhenRaidPluginEnabledButParticipantQueryFails() {
        UUID playerId = UUID.fromString("00000000-0000-0000-0000-0000000000b3");
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("raid.world", "fugu_raid");

        // 1. Enabled FuguRaid missing isActiveRaidParticipant method -> fail-closed.
        Plugin missingMethod =
                (Plugin)
                        Proxy.newProxyInstance(
                                MirrorRaidGuardTest.class.getClassLoader(),
                                new Class<?>[] {Plugin.class},
                                (p, m, a) ->
                                        switch (m.getName()) {
                                            case "isEnabled" -> true;
                                            case "getConfig" -> cfg;
                                            default -> null;
                                        });
        Server prev = installServerWithRaidPlugin(missingMethod);
        try {
            Player inOverworld = fakePlayerInWorld("world", playerId, new ArrayList<>());
            assertTrue(MirrorService.isRaidBlocked(inOverworld));
        } finally {
            restoreServer(prev);
        }

        // 2. Enabled FuguRaid whose isActiveRaidParticipant throws -> fail-closed.
        Plugin throwingPlugin =
                (Plugin)
                        Proxy.newProxyInstance(
                                MirrorRaidGuardTest.class.getClassLoader(),
                                new Class<?>[] {FakeRaidPlugin.class},
                                (p, m, a) ->
                                        switch (m.getName()) {
                                            case "isEnabled" -> true;
                                            case "getConfig" -> cfg;
                                            case "isActiveRaidParticipant" -> {
                                                throw new IllegalStateException("query error");
                                            }
                                            default -> null;
                                        });
        prev = installServerWithRaidPlugin(throwingPlugin);
        try {
            Player inOverworld = fakePlayerInWorld("world", playerId, new ArrayList<>());
            assertTrue(MirrorService.isRaidBlocked(inOverworld));
        } finally {
            restoreServer(prev);
        }

        // 3. Disabled FuguRaid falls back to world name only.
        Plugin disabledPlugin =
                (Plugin)
                        Proxy.newProxyInstance(
                                MirrorRaidGuardTest.class.getClassLoader(),
                                new Class<?>[] {Plugin.class},
                                (p, m, a) ->
                                        switch (m.getName()) {
                                            case "isEnabled" -> false;
                                            default -> null;
                                        });
        prev = installServerWithRaidPlugin(disabledPlugin);
        try {
            assertFalse(MirrorService.isRaidBlocked(fakePlayerInWorld("world", playerId, new ArrayList<>())));
            assertTrue(MirrorService.isRaidBlocked(fakePlayerInWorld("fugu_raid", playerId, new ArrayList<>())));
        } finally {
            restoreServer(prev);
        }
    }
}
