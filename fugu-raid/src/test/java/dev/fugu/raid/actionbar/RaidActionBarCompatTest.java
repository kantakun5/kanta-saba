package dev.fugu.raid.actionbar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * B-272 compat boundary contract: FuguCore absent means one direct one-shot send, FuguCore
 * present means delegation to the arbiter link (injected here as a fake backend), and any
 * failure on the arbiter path means zero sends without propagating to the caller.
 */
class RaidActionBarCompatTest {

    private final List<Component> directSends = new ArrayList<>();
    private final UUID playerId = UUID.randomUUID();
    private Player player;
    private final AtomicReference<Object> previousServer = new AtomicReference<>();

    @BeforeEach
    void setUp() {
        player =
                (Player)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {Player.class},
                                (proxy, method, args) -> {
                                    switch (method.getName()) {
                                        case "sendActionBar" -> {
                                            directSends.add((Component) args[0]);
                                            return null;
                                        }
                                        case "getUniqueId" -> {
                                            return playerId;
                                        }
                                        case "isOnline" -> {
                                            return true;
                                        }
                                        default -> {
                                            return defaultValue(method.getReturnType());
                                        }
                                    }
                                });
    }

    @AfterEach
    void tearDown() {
        RaidActionBarCompat.clearBackendForTest();
        restoreServer();
    }

    @Test
    void coreAbsentWithServer_sendsDirectlyOnce() {
        installCoreAbsentServer();
        Component text = Component.text("hello raid");
        RaidActionBarCompat.show("FuguRaid", player, text);
        assertEquals(1, directSends.size());
        assertSame(text, directSends.get(0));
    }

    @Test
    void coreAbsentWithoutServer_sendsDirectlyOnce() {
        // No Bukkit server installed: the unit-test path must behave like core-absent.
        restoreServer();
        clearServerField();
        RaidActionBarCompat.show("FuguRaid", player, Component.text("no server"));
        assertEquals(1, directSends.size());
    }

    @Test
    void blankComponents_areNeverSent() {
        installCoreAbsentServer();
        RaidActionBarCompat.show("FuguRaid", player, Component.empty());
        RaidActionBarCompat.show("FuguRaid", player, Component.text("   "));
        RaidActionBarCompat.show(
                "FuguRaid", player, Component.text("").append(Component.text(" \t")));
        RaidActionBarCompat.show("FuguRaid", player, null);
        assertTrue(directSends.isEmpty());
    }

    @Test
    void indeterminateComponents_areSent() {
        installCoreAbsentServer();
        RaidActionBarCompat.show("FuguRaid", player, Component.translatable("fugu.test.key"));
        RaidActionBarCompat.show(
                "FuguRaid", player, Component.text("").append(Component.translatable("k")));
        assertEquals(2, directSends.size());
    }

    @Test
    void nullPlayer_isIgnored() {
        installCoreAbsentServer();
        RaidActionBarCompat.show("FuguRaid", null, Component.text("nobody"));
        assertTrue(directSends.isEmpty());
    }

    @Test
    void corePresent_delegatesToInjectedArbiterLink() {
        List<Object[]> delegated = new ArrayList<>();
        RaidActionBarCompat.setBackendForTest(
                (owner, p, c) -> delegated.add(new Object[] {owner, p, c}));
        Component text = Component.text("arbitrated");
        RaidActionBarCompat.show("FuguRaid", player, text);
        assertEquals(1, delegated.size());
        assertEquals("FuguRaid", delegated.get(0)[0]);
        assertSame(player, delegated.get(0)[1]);
        assertSame(text, delegated.get(0)[2]);
        assertTrue(directSends.isEmpty());
    }

    @Test
    void corePresentArbiterFailure_sendsNothingAndDoesNotPropagate() {
        RaidActionBarCompat.setBackendForTest(
                (owner, p, c) -> {
                    throw new IllegalStateException("arbiter unavailable");
                });
        RaidActionBarCompat.show("FuguRaid", player, Component.text("must not send"));
        assertTrue(directSends.isEmpty());
    }

    @Test
    void corePresentLinkageFailure_sendsNothingAndDoesNotPropagate() {
        RaidActionBarCompat.setBackendForTest(
                (owner, p, c) -> {
                    throw new NoClassDefFoundError("dev/fugu/api/actionbar/ActionBarOutbox");
                });
        RaidActionBarCompat.show("FuguRaid", player, Component.text("must not send"));
        assertTrue(directSends.isEmpty());
    }

    @Test
    void blankComponent_neverReachesArbiterLink() {
        List<Component> delegated = new ArrayList<>();
        RaidActionBarCompat.setBackendForTest((owner, p, c) -> delegated.add(c));
        RaidActionBarCompat.show("FuguRaid", player, Component.empty());
        assertTrue(delegated.isEmpty());
        assertTrue(directSends.isEmpty());
    }

    // --- Bukkit.server field stub (mirrors BukkitServerTestSupport; restored in tearDown) ---

    private void installCoreAbsentServer() {
        PluginManager pluginManager =
                (PluginManager)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {PluginManager.class},
                                (proxy, method, args) -> defaultValue(method.getReturnType()));
        Server server =
                (Server)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {Server.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("getPluginManager")) {
                                        return pluginManager;
                                    }
                                    return defaultValue(method.getReturnType());
                                });
        setServerField(server);
    }

    private void clearServerField() {
        setServerField(null);
    }

    private void setServerField(Server server) {
        try {
            Field field = Bukkit.class.getDeclaredField("server");
            field.setAccessible(true);
            if (previousServer.get() == null && server != null) {
                previousServer.set((Server) field.get(null));
            }
            field.set(null, server);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Cannot install test Bukkit server", ex);
        }
    }

    private void restoreServer() {
        try {
            Field field = Bukkit.class.getDeclaredField("server");
            field.setAccessible(true);
            field.set(null, previousServer.get());
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Cannot restore Bukkit server", ex);
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) {
            return null;
        }
        if (type == boolean.class) {
            return false;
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
        if (type == char.class) {
            return '\0';
        }
        return null;
    }
}
