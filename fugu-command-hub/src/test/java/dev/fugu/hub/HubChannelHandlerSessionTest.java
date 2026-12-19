package dev.fugu.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.companion.CompanionSessionService;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.Test;

/**
 * B-302 L0: {@code HubChannelHandler} HELLO records current Companion sessions in
 * {@link CompanionSessionService} without disturbing the existing hub protocol behaviour.
 */
class HubChannelHandlerSessionTest {
    private static final UUID PLAYER_ID = UUID.fromString("00000000-0000-0000-0000-0000000000e1");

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
        return 0d;
    }

    private static World fakeWorld() {
        return (World) Proxy.newProxyInstance(
                HubChannelHandlerSessionTest.class.getClassLoader(),
                new Class<?>[] {World.class},
                (proxy, method, args) -> {
                    if ("getName".equals(method.getName())) {
                        return "world";
                    }
                    return defaultValue(method.getReturnType());
                });
    }

    private static Player fakePlayer(World world) {
        return (Player) Proxy.newProxyInstance(
                HubChannelHandlerSessionTest.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isOnline" -> true;
                    case "hasPermission" -> true;
                    case "getUniqueId" -> PLAYER_ID;
                    case "getWorld" -> world;
                    case "getName" -> "hub-session-tester";
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static byte[] hello(String clientVersion) {
        String json = clientVersion == null
                ? "{\"v\":1,\"type\":\"HELLO\"}"
                : "{\"v\":1,\"type\":\"HELLO\",\"clientVersion\":\"" + clientVersion + "\"}";
        return json.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void helloRecordsSessionAndReHelloAdvancesGeneration() {
        var sessions = new CompanionSessionService.InMemory();
        var handler = new HubChannelHandler(null, null);
        handler.setCompanionSessionService(sessions);
        Player player = fakePlayer(fakeWorld());

        handler.onPluginMessageReceived(HubChannelHandler.CHANNEL_C2S, player, hello("1.2.3"));
        assertTrue(handler.isHubClient(PLAYER_ID));
        var first = sessions.current(PLAYER_ID).orElseThrow();
        assertEquals(CompanionSessionService.CLIENT_KIND_HUB, first.clientKind());
        assertEquals("1.2.3", first.clientVersionOrNull());
        assertTrue(first.compatible());
        assertTrue(first.connectedAtMillis() > 0L);
        assertTrue(sessions.verifyCurrent(PLAYER_ID, first.generation()));
        assertTrue(sessions.verifyCurrent(PLAYER_ID, "minion_reward"));

        handler.onPluginMessageReceived(HubChannelHandler.CHANNEL_C2S, player, hello("1.2.3"));
        var second = sessions.current(PLAYER_ID).orElseThrow();
        assertTrue(second.generation() > first.generation());
        assertFalse(sessions.verifyCurrent(PLAYER_ID, first.generation()));
        assertTrue(sessions.verifyCurrent(PLAYER_ID, second.generation()));
    }

    @Test
    void helloWithoutClientVersionStillRecordsSession() {
        var sessions = new CompanionSessionService.InMemory();
        var handler = new HubChannelHandler(null, null);
        handler.setCompanionSessionService(sessions);

        handler.onPluginMessageReceived(
                HubChannelHandler.CHANNEL_C2S, fakePlayer(fakeWorld()), hello(null));
        var snapshot = sessions.current(PLAYER_ID).orElseThrow();
        assertNull(snapshot.clientVersionOrNull());
        assertTrue(snapshot.compatible());
    }

    @Test
    void quitRevokesRecordedSession() {
        var sessions = new CompanionSessionService.InMemory();
        var handler = new HubChannelHandler(null, null);
        handler.setCompanionSessionService(sessions);
        Player player = fakePlayer(fakeWorld());
        handler.onPluginMessageReceived(HubChannelHandler.CHANNEL_C2S, player, hello("1.0.0"));
        long generation = sessions.current(PLAYER_ID).orElseThrow().generation();

        handler.onQuit(new PlayerQuitEvent(player, "quit"));
        assertFalse(handler.isHubClient(PLAYER_ID));
        assertTrue(sessions.current(PLAYER_ID).isEmpty());
        assertFalse(sessions.verifyCurrent(PLAYER_ID, generation));
    }

    @Test
    void extractClientVersionValidation() {
        assertEquals(
                "1.2.3",
                HubChannelHandler.extractClientVersion(
                        "{\"v\":1,\"type\":\"HELLO\",\"clientVersion\":\"1.2.3\"}".getBytes(StandardCharsets.UTF_8)));
        assertEquals(
                "a/b",
                HubChannelHandler.extractClientVersion(
                        "{\"clientVersion\":\"a\\/b\"}".getBytes(StandardCharsets.UTF_8)));
        assertNull(HubChannelHandler.extractClientVersion("{\"v\":1}".getBytes(StandardCharsets.UTF_8)));
        assertNull(HubChannelHandler.extractClientVersion(null));
        assertNull(HubChannelHandler.extractClientVersion(new byte[0]));
        assertNull(HubChannelHandler.extractClientVersion(
                ("{\"clientVersion\":\"" + "x".repeat(65) + "\"}").getBytes(StandardCharsets.UTF_8)));
        assertNull(HubChannelHandler.extractClientVersion(
                "{\"clientVersion\":\"a\\xb\"}".getBytes(StandardCharsets.UTF_8)));
    }
}
