package dev.fugu.paper.actionbar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.actionbar.ActionBarStatus;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class FuguActionBarCommandTest {
    /** Fake sender (console or player) recording every message. */
    private static final class FakeSender {
        private final List<String> messages = new ArrayList<>();
        private final CommandSender asSender;
        private final Player asPlayer;

        FakeSender(boolean permitted, UUID playerUuid) {
            java.lang.reflect.InvocationHandler invocation =
                    (proxyRef, method, args) -> {
                        switch (method.getName()) {
                            case "hasPermission" -> {
                                return permitted;
                            }
                            case "sendMessage" -> {
                                if (args != null && args.length == 1 && args[0] instanceof String s) {
                                    messages.add(s);
                                }
                                return null;
                            }
                            case "getUniqueId" -> {
                                return playerUuid;
                            }
                            case "getName" -> {
                                return "tester";
                            }
                            case "isOnline" -> {
                                return true;
                            }
                            case "isOp" -> {
                                return false;
                            }
                            case "equals" -> {
                                return proxyRef == args[0];
                            }
                            case "hashCode" -> {
                                return System.identityHashCode(proxyRef);
                            }
                            default -> {
                                Class<?> type = method.getReturnType();
                                if (type == boolean.class) {
                                    return false;
                                }
                                if (type == int.class) {
                                    return 0;
                                }
                                if (type == long.class) {
                                    return 0L;
                                }
                                return null;
                            }
                        }
                    };
            if (playerUuid == null) {
                asSender =
                        (CommandSender)
                                Proxy.newProxyInstance(
                                        CommandSender.class.getClassLoader(),
                                        new Class<?>[] {CommandSender.class},
                                        invocation);
                asPlayer = null;
            } else {
                asPlayer =
                        (Player)
                                Proxy.newProxyInstance(
                                        Player.class.getClassLoader(),
                                        new Class<?>[] {Player.class},
                                        invocation);
                asSender = asPlayer;
            }
        }
    }

    private static Player fakePlayer(UUID uuid) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxyRef, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> uuid;
                                    case "getName" -> "target";
                                    case "isOnline" -> true;
                                    case "equals" -> proxyRef == args[0];
                                    case "hashCode" -> System.identityHashCode(proxyRef);
                                    default -> null;
                                });
    }

    @Test
    void permissionDeniedDoesNotConsultStatus() {
        FakeSender sender = new FakeSender(false, UUID.randomUUID());
        AtomicInteger lookups = new AtomicInteger();

        boolean handled =
                ActionBarStatusCommand.handle(
                        sender.asSender,
                        new String[] {"actionbar", "status"},
                        p -> {
                            lookups.incrementAndGet();
                            return ActionBarStatus.none();
                        },
                        name -> null);

        assertTrue(handled);
        assertEquals(1, sender.messages.size());
        assertTrue(sender.messages.get(0).contains("権限がありません"));
        assertTrue(sender.messages.get(0).contains("fugu.actionbar.status"));
        assertEquals(0, lookups.get());
    }

    @Test
    void activeNoneAndUnavailableMessages() {
        UUID id = UUID.randomUUID();

        FakeSender activeSender = new FakeSender(true, id);
        ActionBarStatusCommand.handle(
                activeSender.asSender,
                new String[] {"actionbar", "status"},
                p -> ActionBarStatus.active("FuguCombat", "L-3", 1_500L),
                name -> null);
        assertEquals(
                List.of("[ActionBar] 仲裁所有者: FuguCombat / リース: L-3 / 残り 1500ms（有効）"),
                activeSender.messages);

        FakeSender noneSender = new FakeSender(true, id);
        ActionBarStatusCommand.handle(
                noneSender.asSender,
                new String[] {"actionbar", "status"},
                p -> ActionBarStatus.none(),
                name -> null);
        assertEquals(List.of("[ActionBar] 仲裁上の所有なし"), noneSender.messages);

        FakeSender unavailableSender = new FakeSender(true, id);
        ActionBarStatusCommand.handle(
                unavailableSender.asSender,
                new String[] {"actionbar", "status"},
                p -> ActionBarStatus.unavailable(),
                name -> null);
        assertEquals(List.of("[ActionBar] 仲裁状態を確認できません"), unavailableSender.messages);
    }

    @Test
    void throwingOrNullStatusLookupReportsUnavailable() {
        UUID id = UUID.randomUUID();

        FakeSender throwing = new FakeSender(true, id);
        ActionBarStatusCommand.handle(
                throwing.asSender,
                new String[] {"actionbar", "status"},
                p -> {
                    throw new IllegalStateException("boom");
                },
                name -> null);
        assertEquals(List.of("[ActionBar] 仲裁状態を確認できません"), throwing.messages);

        FakeSender nullStatus = new FakeSender(true, id);
        ActionBarStatusCommand.handle(
                nullStatus.asSender,
                new String[] {"actionbar", "status"},
                p -> null,
                name -> null);
        assertEquals(List.of("[ActionBar] 仲裁状態を確認できません"), nullStatus.messages);
    }

    @Test
    void selfLookupNamedLookupConsoleAndOfflineHandling() {
        UUID selfId = UUID.randomUUID();
        FakeSender self = new FakeSender(true, selfId);
        AtomicReference<Player> seen = new AtomicReference<>();
        ActionBarStatusCommand.handle(
                self.asSender,
                new String[] {"actionbar", "status"},
                p -> {
                    seen.set(p);
                    return ActionBarStatus.none();
                },
                name -> null);
        assertSame(self.asPlayer, seen.get());

        // Named target resolves through the online lookup.
        Player target = fakePlayer(UUID.randomUUID());
        AtomicReference<Player> seenTarget = new AtomicReference<>();
        ActionBarStatusCommand.handle(
                self.asSender,
                new String[] {"actionbar", "status", "target"},
                p -> {
                    seenTarget.set(p);
                    return ActionBarStatus.active("FuguCooking", "L-1", 42L);
                },
                name -> "target".equals(name) ? target : null);
        assertSame(target, seenTarget.get());
        assertEquals(
                "[ActionBar] 仲裁所有者: FuguCooking / リース: L-1 / 残り 42ms（有効）",
                self.messages.get(self.messages.size() - 1));

        // Offline / unknown name: concise Japanese error, no status lookup.
        FakeSender named = new FakeSender(true, selfId);
        AtomicInteger lookups = new AtomicInteger();
        ActionBarStatusCommand.handle(
                named.asSender,
                new String[] {"actionbar", "status", "ghost"},
                p -> {
                    lookups.incrementAndGet();
                    return ActionBarStatus.none();
                },
                name -> null);
        assertEquals(1, named.messages.size());
        assertTrue(named.messages.get(0).contains("オンラインでない"));
        assertTrue(named.messages.get(0).contains("ghost"));
        assertEquals(0, lookups.get());

        // Console without a target argument must use the usage form.
        FakeSender console = new FakeSender(true, null);
        ActionBarStatusCommand.handle(
                console.asSender,
                new String[] {"actionbar", "status"},
                p -> ActionBarStatus.none(),
                name -> null);
        assertEquals(List.of("使い方: /fugu actionbar status [player]"), console.messages);

        // Console with a named target works.
        FakeSender consoleNamed = new FakeSender(true, null);
        ActionBarStatusCommand.handle(
                consoleNamed.asSender,
                new String[] {"actionbar", "status", "target"},
                p -> ActionBarStatus.none(),
                name -> target);
        assertEquals(List.of("[ActionBar] 仲裁上の所有なし"), consoleNamed.messages);
    }

    @Test
    void malformedArgumentsShowUsage() {
        UUID id = UUID.randomUUID();
        String[][] malformed = {
            {"actionbar"},
            {"actionbar", "bogus"},
            {"actionbar", "status", "a", "extra"}
        };
        for (String[] args : malformed) {
            FakeSender sender = new FakeSender(true, id);
            AtomicInteger lookups = new AtomicInteger();
            ActionBarStatusCommand.handle(
                    sender.asSender,
                    args,
                    p -> {
                        lookups.incrementAndGet();
                        return ActionBarStatus.none();
                    },
                    name -> null);
            assertEquals(List.of("使い方: /fugu actionbar status [player]"), sender.messages);
            assertEquals(0, lookups.get());
        }
    }
}
