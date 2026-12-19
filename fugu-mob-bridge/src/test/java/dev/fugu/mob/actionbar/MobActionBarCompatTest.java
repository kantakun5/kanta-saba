package dev.fugu.mob.actionbar;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * B-272 §4.3 compatibility-boundary contract for {@link MobActionBarCompat}: Core absent sends
 * the original one-shot once, Core present delegates to the arbiter link, and Core present but
 * unavailable/throwing sends nothing (never a direct-send fallback).
 */
class MobActionBarCompatTest {
    private FakePlayer player;

    @BeforeEach
    void setUp() {
        MobActionBarCompat.corePresentOverride = null;
        MobActionBarCompat.arbiterLinkOverride = null;
        player = new FakePlayer();
    }

    @AfterEach
    void tearDown() {
        MobActionBarCompat.corePresentOverride = null;
        MobActionBarCompat.arbiterLinkOverride = null;
    }

    @Test
    void coreAbsent_sendsDirectlyOnce() {
        MobActionBarCompat.corePresentOverride = () -> false;
        Component component = Component.text("hello");

        MobActionBarCompat.show("FuguMobBridge", player.proxy(), component);

        assertEquals(1, player.sentActionBars.size());
        assertSame(component, player.sentActionBars.get(0));
    }

    @Test
    void defaultLookup_withoutServer_sendsDirectlyOnce() {
        // No Bukkit server in unit tests: Bukkit.getServer() == null counts as Core absent.
        Component component = Component.text("hello");

        MobActionBarCompat.show("FuguMobBridge", player.proxy(), component);

        assertEquals(1, player.sentActionBars.size());
        assertSame(component, player.sentActionBars.get(0));
    }

    @Test
    void coreAbsent_blankComponentsAreNotSent() {
        MobActionBarCompat.corePresentOverride = () -> false;

        MobActionBarCompat.show("FuguMobBridge", player.proxy(), null);
        MobActionBarCompat.show("FuguMobBridge", player.proxy(), Component.empty());
        MobActionBarCompat.show("FuguMobBridge", player.proxy(), Component.text("   "));
        MobActionBarCompat.show(
                "FuguMobBridge",
                player.proxy(),
                Component.text(" ").append(Component.text("\t")));

        assertTrue(player.sentActionBars.isEmpty());
    }

    @Test
    void coreAbsent_indeterminateComponentsAreSent() {
        MobActionBarCompat.corePresentOverride = () -> false;
        Component translatable = Component.translatable("some.translation.key");
        Component mixed = Component.text("  ").append(Component.translatable("some.key"));

        MobActionBarCompat.show("FuguMobBridge", player.proxy(), translatable);
        MobActionBarCompat.show("FuguMobBridge", player.proxy(), mixed);

        assertEquals(2, player.sentActionBars.size());
        assertSame(translatable, player.sentActionBars.get(0));
        assertSame(mixed, player.sentActionBars.get(1));
    }

    @Test
    void nullPlayer_isIgnored() {
        MobActionBarCompat.corePresentOverride = () -> false;

        assertDoesNotThrow(
                () -> MobActionBarCompat.show("FuguMobBridge", null, Component.text("x")));
    }

    @Test
    void corePresent_delegatesToArbiterLink() {
        MobActionBarCompat.corePresentOverride = () -> true;
        List<String> owners = new ArrayList<>();
        List<Component> components = new ArrayList<>();
        MobActionBarCompat.arbiterLinkOverride =
                (owner, p, component) -> {
                    owners.add(owner);
                    components.add(component);
                    assertSame(player.proxy(), p);
                };
        Component component = Component.text("hello");

        MobActionBarCompat.show("FuguMobBridge", player.proxy(), component);

        assertEquals(List.of("FuguMobBridge"), owners);
        assertEquals(1, components.size());
        assertSame(component, components.get(0));
        assertTrue(player.sentActionBars.isEmpty());
    }

    @Test
    void corePresent_blankIsNotDelegated() {
        MobActionBarCompat.corePresentOverride = () -> true;
        List<Component> delegated = new ArrayList<>();
        MobActionBarCompat.arbiterLinkOverride =
                (owner, p, component) -> delegated.add(component);

        MobActionBarCompat.show("FuguMobBridge", player.proxy(), Component.empty());
        MobActionBarCompat.show("FuguMobBridge", player.proxy(), Component.text(" "));

        assertTrue(delegated.isEmpty());
        assertTrue(player.sentActionBars.isEmpty());
    }

    @Test
    void corePresent_linkThrowsRuntime_noFallbackNoPropagation() {
        MobActionBarCompat.corePresentOverride = () -> true;
        MobActionBarCompat.arbiterLinkOverride =
                (owner, p, component) -> {
                    throw new IllegalStateException("arbiter unavailable");
                };

        assertDoesNotThrow(
                () ->
                        MobActionBarCompat.show(
                                "FuguMobBridge", player.proxy(), Component.text("hello")));
        assertTrue(player.sentActionBars.isEmpty());
    }

    @Test
    void corePresent_linkThrowsLinkageError_noFallbackNoPropagation() {
        MobActionBarCompat.corePresentOverride = () -> true;
        MobActionBarCompat.arbiterLinkOverride =
                (owner, p, component) -> {
                    throw new LinkageError("simulated missing arbiter classes");
                };

        assertDoesNotThrow(
                () ->
                        MobActionBarCompat.show(
                                "FuguMobBridge", player.proxy(), Component.text("hello")));
        assertTrue(player.sentActionBars.isEmpty());
    }

    @Test
    void corePresent_realLinkWithoutRegisteredService_sendsNothing() {
        // Real MobActionBarArbiterLink -> ActionBarOutbox. With no Bukkit server / canonical
        // service registered, the outbox fails closed and nothing is sent directly.
        MobActionBarCompat.corePresentOverride = () -> true;
        MobActionBarCompat.arbiterLinkOverride = null;

        assertDoesNotThrow(
                () ->
                        MobActionBarCompat.show(
                                "FuguMobBridge", player.proxy(), Component.text("hello")));
        assertTrue(player.sentActionBars.isEmpty());
    }

    /** Minimal {@link Player} fake backed by a dynamic proxy; records {@code sendActionBar}. */
    private static final class FakePlayer {
        private final List<Component> sentActionBars = new ArrayList<>();
        private final UUID uniqueId = UUID.randomUUID();
        private Player proxy;

        Player proxy() {
            if (proxy == null) {
                proxy =
                        (Player)
                                Proxy.newProxyInstance(
                                        FakePlayer.class.getClassLoader(),
                                        new Class<?>[] {Player.class},
                                        (proxyObj, method, args) -> {
                                            switch (method.getName()) {
                                                case "sendActionBar":
                                                    sentActionBars.add((Component) args[0]);
                                                    return null;
                                                case "getUniqueId":
                                                    return uniqueId;
                                                case "getName":
                                                    return "FakePlayer";
                                                case "toString":
                                                    return "FakePlayer";
                                                case "hashCode":
                                                    return System.identityHashCode(proxyObj);
                                                case "equals":
                                                    return proxyObj == args[0];
                                                default:
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                            }
                                        });
            }
            return proxy;
        }
    }
}
