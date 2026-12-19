package dev.fugu.lounge.actionbar;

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
 * B-272 L4: FuguLounge compat boundary. In JUnit there is no Bukkit server, so the default
 * (no seam) path is the Core-absent one-shot path (which is also what the existing lounge
 * world-interaction tests observe through {@code Player.sendActionBar}); the package-private
 * seams force the Core-present paths without a running server.
 */
class LoungeActionBarCompatTest {

    @BeforeEach
    void resetBefore() {
        LoungeActionBarCompat.resetForTests();
    }

    @AfterEach
    void resetAfter() {
        LoungeActionBarCompat.resetForTests();
    }

    @Test
    void coreAbsentByDefaultSendsDirectlyOnce() {
        RecordingPlayer recording = recordingPlayer();
        Component text = Component.text("hello");

        LoungeActionBarCompat.show("FuguLounge", recording.player(), text);

        assertEquals(1, recording.sent().size());
        assertSame(text, recording.sent().get(0));
    }

    @Test
    void coreAbsentForcedSendsDirectlyOnce() {
        LoungeActionBarCompat.setCorePresentForTests(() -> false);
        RecordingPlayer recording = recordingPlayer();

        LoungeActionBarCompat.show("FuguLounge", recording.player(), Component.text("hello"));

        assertEquals(1, recording.sent().size());
    }

    @Test
    void blankComponentsAreNeverSent() {
        RecordingPlayer recording = recordingPlayer();

        LoungeActionBarCompat.show("FuguLounge", recording.player(), null);
        LoungeActionBarCompat.show("FuguLounge", recording.player(), Component.empty());
        LoungeActionBarCompat.show("FuguLounge", recording.player(), Component.text(""));
        LoungeActionBarCompat.show("FuguLounge", recording.player(), Component.text("   "));
        LoungeActionBarCompat.show(
                "FuguLounge", recording.player(), Component.text(" \n\t"));
        LoungeActionBarCompat.show(
                "FuguLounge",
                recording.player(),
                Component.text("").append(Component.text(" ")));
        LoungeActionBarCompat.show("FuguLounge", null, Component.text("hello"));

        assertTrue(recording.sent().isEmpty(), "blank or null-player shows must send nothing");
    }

    @Test
    void blankComponentDoesNotDelegateWhenCorePresent() {
        LoungeActionBarCompat.setCorePresentForTests(() -> true);
        List<String> delegateOwners = new ArrayList<>();
        LoungeActionBarCompat.setArbiterLinkForTests(
                (owner, player, component) -> delegateOwners.add(owner));
        RecordingPlayer recording = recordingPlayer();

        LoungeActionBarCompat.show("FuguLounge", recording.player(), Component.text("  "));

        assertTrue(delegateOwners.isEmpty());
        assertTrue(recording.sent().isEmpty());
    }

    @Test
    void indeterminateComponentIsSent() {
        RecordingPlayer recording = recordingPlayer();

        LoungeActionBarCompat.show(
                "FuguLounge", recording.player(), Component.translatable("some.translation.key"));

        assertEquals(1, recording.sent().size());
    }

    @Test
    void corePresentDelegatesToLinkOnly() {
        LoungeActionBarCompat.setCorePresentForTests(() -> true);
        List<String> owners = new ArrayList<>();
        List<Player> players = new ArrayList<>();
        List<Component> components = new ArrayList<>();
        LoungeActionBarCompat.setArbiterLinkForTests(
                (owner, player, component) -> {
                    owners.add(owner);
                    players.add(player);
                    components.add(component);
                });
        RecordingPlayer recording = recordingPlayer();
        Component text = Component.text("hello");

        LoungeActionBarCompat.show("FuguLounge", recording.player(), text);

        assertEquals(1, owners.size());
        assertEquals("FuguLounge", owners.get(0));
        assertSame(recording.player(), players.get(0));
        assertSame(text, components.get(0));
        assertTrue(recording.sent().isEmpty(), "core-present path must not send directly");
    }

    @Test
    void corePresentLinkRuntimeFailureSendsNothingAndDoesNotThrow() {
        LoungeActionBarCompat.setCorePresentForTests(() -> true);
        List<String> attempts = new ArrayList<>();
        LoungeActionBarCompat.setArbiterLinkForTests(
                (owner, player, component) -> {
                    attempts.add(owner);
                    throw new IllegalStateException("arbiter down");
                });
        RecordingPlayer recording = recordingPlayer();

        assertDoesNotThrow(
                () ->
                        LoungeActionBarCompat.show(
                                "FuguLounge", recording.player(), Component.text("hello")));

        assertEquals(1, attempts.size());
        assertTrue(recording.sent().isEmpty(), "failed delegation must not fall back to direct");
    }

    @Test
    void corePresentLinkLinkageFailureSendsNothingAndDoesNotThrow() {
        LoungeActionBarCompat.setCorePresentForTests(() -> true);
        LoungeActionBarCompat.setArbiterLinkForTests(
                (owner, player, component) -> {
                    throw new NoClassDefFoundError("FuguCore api missing");
                });
        RecordingPlayer recording = recordingPlayer();

        assertDoesNotThrow(
                () ->
                        LoungeActionBarCompat.show(
                                "FuguLounge", recording.player(), Component.text("hello")));

        assertTrue(recording.sent().isEmpty(), "linkage failure must not fall back to direct");
    }

    @Test
    void corePresentRealLinkWithoutVerifiedServiceSendsNothing() {
        // Real LoungeActionBarArbiterLink -> ActionBarOutbox. With no Bukkit server (JUnit)
        // there is no verified canonical service, so Outbox fails closed and nothing is sent.
        LoungeActionBarCompat.setCorePresentForTests(() -> true);
        LoungeActionBarCompat.setArbiterLinkForTests(null);
        RecordingPlayer recording = recordingPlayer();

        assertDoesNotThrow(
                () ->
                        LoungeActionBarCompat.show(
                                "FuguLounge", recording.player(), Component.text("hello")));

        assertTrue(recording.sent().isEmpty());
    }

    private record RecordingPlayer(Player player, List<Component> sent) {}

    private static RecordingPlayer recordingPlayer() {
        List<Component> sent = new ArrayList<>();
        UUID id = UUID.randomUUID();
        Player player =
                (Player)
                        Proxy.newProxyInstance(
                                Player.class.getClassLoader(),
                                new Class<?>[] {Player.class},
                                (proxy, method, args) -> {
                                    String name = method.getName();
                                    return switch (name) {
                                        case "sendActionBar" -> {
                                            if (args != null
                                                    && args.length > 0
                                                    && args[0] instanceof Component c) {
                                                sent.add(c);
                                            }
                                            yield null;
                                        }
                                        case "getUniqueId" -> id;
                                        case "getName" -> "tester";
                                        case "isOnline" -> true;
                                        case "equals" -> args != null && args.length == 1 && proxy == args[0];
                                        case "hashCode" -> id.hashCode();
                                        case "toString" -> "StubPlayer(tester)";
                                        default -> {
                                            Class<?> rt = method.getReturnType();
                                            if (rt == boolean.class) {
                                                yield false;
                                            }
                                            if (rt == int.class) {
                                                yield 0;
                                            }
                                            if (rt == long.class) {
                                                yield 0L;
                                            }
                                            if (rt == double.class) {
                                                yield 0.0;
                                            }
                                            if (rt == float.class) {
                                                yield 0.0f;
                                            }
                                            yield null;
                                        }
                                    };
                                });
        return new RecordingPlayer(player, sent);
    }
}
