package dev.fugu.qol.command;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.NamespacedKey;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;

/**
 * Minimal {@link Proxy}-based fakes for {@link Player}/{@code ConsoleCommandSender} (no mocking
 * library on the test classpath). Captures {@code sendMessage(String)} calls for assertions.
 */
final class FakeSenders {

    private FakeSenders() {}

    static final class FakePlayer {
        final UUID uuid;
        final boolean op;
        final Set<String> permissions;
        final List<String> messages = Collections.synchronizedList(new ArrayList<>());
        final Map<NamespacedKey, Object> pdcValues = new ConcurrentHashMap<>();
        volatile int firstEmpty = 0;

        FakePlayer(UUID uuid, boolean op, Set<String> permissions) {
            this.uuid = uuid;
            this.op = op;
            this.permissions = permissions == null ? Set.of() : Set.copyOf(permissions);
        }

        Player asPlayer() {
            PlayerInventory inventory =
                    (PlayerInventory)
                            Proxy.newProxyInstance(
                                    FakeSenders.class.getClassLoader(),
                                    new Class<?>[] {PlayerInventory.class},
                                    (proxy, method, methodArgs) ->
                                            switch (method.getName()) {
                                                case "firstEmpty" -> firstEmpty;
                                                case "addItem" -> Map.of();
                                                default -> defaultValue(method.getReturnType());
                                            });
            return (Player)
                    Proxy.newProxyInstance(
                            FakeSenders.class.getClassLoader(),
                            new Class<?>[] {Player.class},
                            (proxy, method, methodArgs) ->
                                    switch (method.getName()) {
                                        case "getUniqueId" -> uuid;
                                        case "getName" -> "FakePlayer";
                                        case "isOp" -> op;
                                        case "hasPermission" ->
                                                methodArgs != null
                                                        && methodArgs.length == 1
                                                        && methodArgs[0] instanceof String perm
                                                        && permissions.contains(perm);
                                        case "sendMessage" -> {
                                            if (methodArgs != null
                                                    && methodArgs.length >= 1
                                                    && methodArgs[0] instanceof String text) {
                                                messages.add(text);
                                            }
                                            yield null;
                                        }
                                        case "getInventory" -> inventory;
                                        case "getPersistentDataContainer" -> persistentDataContainer();
                                        default -> defaultValue(method.getReturnType());
                                    });
        }

        /** Map-backed PDC proxy shared across {@link #asPlayer()} calls on this fake. */
        PersistentDataContainer persistentDataContainer() {
            return (PersistentDataContainer)
                    Proxy.newProxyInstance(
                            FakeSenders.class.getClassLoader(),
                            new Class<?>[] {PersistentDataContainer.class},
                            (proxy, method, methodArgs) ->
                                    switch (method.getName()) {
                                        case "set" -> {
                                            pdcValues.put((NamespacedKey) methodArgs[0], methodArgs[2]);
                                            yield null;
                                        }
                                        case "get" -> pdcValues.get(methodArgs[0]);
                                        case "has" -> pdcValues.containsKey(methodArgs[0]);
                                        case "remove" -> {
                                            pdcValues.remove(methodArgs[0]);
                                            yield null;
                                        }
                                        default -> defaultValue(method.getReturnType());
                                    });
        }

        boolean awaitMessage(String needle, long timeoutMs) throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                synchronized (messages) {
                    for (String message : messages) {
                        if (message.contains(needle)) {
                            return true;
                        }
                    }
                }
                Thread.sleep(20L);
            }
            return false;
        }

        String joined() {
            synchronized (messages) {
                return String.join("\n", messages);
            }
        }
    }

    static final class FakeConsole {
        final List<String> messages = Collections.synchronizedList(new ArrayList<>());

        ConsoleCommandSender asConsole() {
            return (ConsoleCommandSender)
                    Proxy.newProxyInstance(
                            FakeSenders.class.getClassLoader(),
                            new Class<?>[] {ConsoleCommandSender.class},
                            (proxy, method, methodArgs) ->
                                    switch (method.getName()) {
                                        case "isOp" -> true;
                                        case "hasPermission" -> true;
                                        case "getName" -> "CONSOLE";
                                        case "sendMessage" -> {
                                            if (methodArgs != null
                                                    && methodArgs.length >= 1
                                                    && methodArgs[0] instanceof String text) {
                                                messages.add(text);
                                            }
                                            yield null;
                                        }
                                        default -> defaultValue(method.getReturnType());
                                    });
        }

        boolean awaitMessage(String needle, long timeoutMs) throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                synchronized (messages) {
                    for (String message : messages) {
                        if (message.contains(needle)) {
                            return true;
                        }
                    }
                }
                Thread.sleep(20L);
            }
            return false;
        }

        String joined() {
            synchronized (messages) {
                return String.join("\n", messages);
            }
        }
    }

    /** RCON sender fake: a non-player, non-console {@code CommandSender} (OP, as RCON is). */
    static final class FakeRemoteConsole {
        final List<String> messages = Collections.synchronizedList(new ArrayList<>());

        RemoteConsoleCommandSender asRemoteConsole() {
            return (RemoteConsoleCommandSender)
                    Proxy.newProxyInstance(
                            FakeSenders.class.getClassLoader(),
                            new Class<?>[] {RemoteConsoleCommandSender.class},
                            (proxy, method, methodArgs) ->
                                    switch (method.getName()) {
                                        case "isOp" -> true;
                                        case "hasPermission" -> true;
                                        case "getName" -> "RCON";
                                        case "sendMessage" -> {
                                            if (methodArgs != null
                                                    && methodArgs.length >= 1
                                                    && methodArgs[0] instanceof String text) {
                                                messages.add(text);
                                            }
                                            yield null;
                                        }
                                        default -> defaultValue(method.getReturnType());
                                    });
        }

        String joined() {
            synchronized (messages) {
                return String.join("\n", messages);
            }
        }
    }

    static Object defaultValue(Class<?> type) {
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
