package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/**
 * B-257 (G6-M35-05 / B222-D260): {@code /craftlevel} permission is declared in plugin.yml
 * with a default matching prior behaviour (everyone), and the chest GUI is force-rejected
 * inside {@code fugu_raid*} worlds.
 */
class B257CraftBoundaryTest {

    // Paper Location only weakly references its world; keep fake worlds strongly reachable.
    private static final List<World> KEEP_ALIVE_WORLDS = new ArrayList<>();

    @Test
    void pluginYmlDeclaresCraftlevelPermissionWithPermissiveDefault() throws Exception {
        Path pluginYml = Path.of("src/main/resources/plugin.yml");
        assertTrue(Files.exists(pluginYml), "plugin.yml must exist at " + pluginYml.toAbsolutePath());
        String text = Files.readString(pluginYml);
        assertTrue(text.contains("craftlevel:"), "craftlevel command must be declared");
        assertTrue(
                text.contains("permission: fugucrafting.use"),
                "/craftlevel must declare permission fugucrafting.use");
        assertTrue(
                text.contains("fugucrafting.use:"), "the permission must be defined in permissions:");
        assertTrue(
                text.contains("default: true"),
                "default must stay permissive to match the previous no-permission behaviour");
        assertEquals("fugucrafting.use", CraftLevelCommand.PERMISSION);
    }

    @Test
    void craftPermissionCheckIsFailClosed() {
        assertFalse(CraftLevelCommand.hasCraftPermission(null));
        assertFalse(
                CraftLevelCommand.hasCraftPermission(
                        fakePlayerInWorld("world", false, new AtomicBoolean(), new ArrayList<>())));
        assertTrue(
                CraftLevelCommand.hasCraftPermission(
                        fakePlayerInWorld("world", true, new AtomicBoolean(), new ArrayList<>())));
    }

    @Test
    void raidWorldNamesAreBlockedAndUnknownIsFailClosed() {
        assertTrue(CraftGuiListener.isRaidWorldName("fugu_raid"));
        assertTrue(CraftGuiListener.isRaidWorldName("FUGU_RAID_session_1"));
        assertFalse(CraftGuiListener.isRaidWorldName("world"));
        assertFalse(CraftGuiListener.isRaidWorldName("fugu_hunt_arena"));
        assertTrue(CraftGuiListener.isRaidWorldName(null));
        assertTrue(CraftGuiListener.isRaidWorldName(""));
        assertTrue(CraftGuiListener.isRaidWorldName("   "));
    }

    @Test
    void blockedLocationCoversNullLocationAndNullWorld() {
        assertTrue(CraftGuiListener.isBlockedLocation(null));
        assertTrue(CraftGuiListener.isBlockedLocation(new Location(null, 0, 64, 0)));
        assertTrue(CraftGuiListener.isBlockedLocation(locationIn("fugu_raid")));
        assertFalse(CraftGuiListener.isBlockedLocation(locationIn("world")));
    }

    @Test
    void clickInRaidWorldIsRejectedWithMessageAndClose() {
        List<String> messages = new ArrayList<>();
        AtomicBoolean closed = new AtomicBoolean(false);
        Player player = fakePlayerInWorld("fugu_raid", true, closed, messages);

        boolean rejected = CraftGuiListener.rejectIfRaidWorld(player);

        assertTrue(rejected);
        assertEquals(1, messages.size());
        assertTrue(messages.get(0).contains("レイド内では作業台熟練度GUIを操作できません"));
        assertTrue(closed.get(), "the GUI must be force-closed inside the raid world");
    }

    @Test
    void clickInNormalWorldIsNotRejected() {
        List<String> messages = new ArrayList<>();
        AtomicBoolean closed = new AtomicBoolean(false);
        Player player = fakePlayerInWorld("world", true, closed, messages);

        boolean rejected = CraftGuiListener.rejectIfRaidWorld(player);

        assertFalse(rejected);
        assertTrue(messages.isEmpty());
        assertFalse(closed.get());
    }

    @Test
    void nullPlayerIsRejectedFailClosed() {
        assertTrue(CraftGuiListener.rejectIfRaidWorld(null));
    }

    // ---------------------------------------------------------------------------------------------
    // Fakes (JDK proxies; only the surface used by the boundary guard)
    // ---------------------------------------------------------------------------------------------

    private static Player fakePlayerInWorld(
            String worldName, boolean grantPermission, AtomicBoolean closed, List<String> messages) {
        Location location = locationIn(worldName);
        return (Player)
                Proxy.newProxyInstance(
                        B257CraftBoundaryTest.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getLocation" -> {
                                    return location;
                                }
                                case "getWorld" -> {
                                    return location.getWorld();
                                }
                                case "hasPermission" -> {
                                    return grantPermission;
                                }
                                case "sendMessage" -> {
                                    if (args != null && args.length == 1) {
                                        if (args[0] instanceof Component component) {
                                            messages.add(
                                                    PlainTextComponentSerializer.plainText().serialize(component));
                                        } else if (args[0] instanceof String text) {
                                            messages.add(text);
                                        }
                                    }
                                    return null;
                                }
                                case "closeInventory" -> {
                                    closed.set(true);
                                    return null;
                                }
                                case "toString" -> {
                                    return "FakePlayer";
                                }
                                case "hashCode" -> {
                                    return System.identityHashCode(proxy);
                                }
                                case "equals" -> {
                                    return proxy == args[0];
                                }
                                default -> {
                                    return defaultValue(method.getReturnType());
                                }
                            }
                        });
    }

    private static Location locationIn(String worldName) {
        World world =
                (World)
                        Proxy.newProxyInstance(
                                B257CraftBoundaryTest.class.getClassLoader(),
                                new Class<?>[] {World.class},
                                (proxy, method, args) -> {
                                    switch (method.getName()) {
                                        case "getName" -> {
                                            return worldName;
                                        }
                                        case "toString" -> {
                                            return "FakeWorld(" + worldName + ")";
                                        }
                                        case "hashCode" -> {
                                            return worldName.hashCode();
                                        }
                                        case "equals" -> {
                                            return proxy == args[0];
                                        }
                                        default -> {
                                            return defaultValue(method.getReturnType());
                                        }
                                    }
                                });
        KEEP_ALIVE_WORLDS.add(world);
        return new Location(world, 0, 64, 0);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        return null;
    }
}
