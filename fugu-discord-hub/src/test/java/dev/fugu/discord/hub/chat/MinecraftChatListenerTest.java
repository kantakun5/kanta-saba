package dev.fugu.discord.hub.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.map.MapChatBridgeSpi;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.chat.SignedMessage;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.junit.jupiter.api.Test;

class MinecraftChatListenerTest {
    @Test
    void deduplicatesSameMessageWithin200msBucket() {
        BidirectionalChatBridge bridge = new BidirectionalChatBridge(16);
        List<String> sinkMessages = new ArrayList<>();
        MinecraftChatListener listener =
                new MinecraftChatListener(
                        bridge,
                        new DiscordUsernameResolver(Logger.getLogger("test")),
                        new ChatSoundService(500),
                        (source, sender, msg, ts) -> sinkMessages.add(msg),
                        new EmojiCatalog(),
                        null,
                        null);
        UUID playerId = UUID.randomUUID();
        listener.recordAndNotify(playerId, "Steve", "hello world");
        listener.recordAndNotify(playerId, "Steve", "hello world");
        assertEquals(1, bridge.recent().size());
        assertEquals(1, sinkMessages.size());

        listener.recordAndNotify(playerId, "Steve", "another message");
        assertEquals(2, bridge.recent().size());
        assertEquals(2, sinkMessages.size());
    }

    @Test
    void asyncChatSplitsHighRendererAndMonitorRecordingAndFiltersRestrictedEmojis()
            throws NoSuchMethodException {
        Method highMethod = MinecraftChatListener.class.getMethod("onAsyncChat", AsyncChatEvent.class);
        EventHandler highAnnotation = highMethod.getAnnotation(EventHandler.class);
        assertNotNull(highAnnotation);
        assertEquals(EventPriority.HIGH, highAnnotation.priority());
        assertTrue(highAnnotation.ignoreCancelled());

        Method monitorMethod =
                MinecraftChatListener.class.getMethod("onAsyncChatMonitor", AsyncChatEvent.class);
        EventHandler monitorAnnotation = monitorMethod.getAnnotation(EventHandler.class);
        assertNotNull(monitorAnnotation);
        assertEquals(EventPriority.MONITOR, monitorAnnotation.priority());
        assertTrue(monitorAnnotation.ignoreCancelled());

        String pubId = "123456789012345678";
        String vipId = "123456789012345679";
        String offId = "123456789012345680";
        EmojiCatalog catalog = new EmojiCatalog();
        catalog.replace(
                List.of(
                        new EmojiCatalog.Entry("pub", pubId, false),
                        new EmojiCatalog.Entry("vip", vipId, false, "vip", true, Set.of("role-vip")),
                        new EmojiCatalog.Entry("off", offId, false, "off", false, Set.of())));

        UUID unlinkedId = UUID.randomUUID();
        UUID vipUserId = UUID.randomUUID();
        BidirectionalChatBridge bridge = new BidirectionalChatBridge(16);
        List<String> sinkMessages = new ArrayList<>();
        MinecraftChatListener listener =
                new MinecraftChatListener(
                        bridge,
                        new DiscordUsernameResolver(Logger.getLogger("test")),
                        new ChatSoundService(500),
                        (source, sender, msg, ts) -> sinkMessages.add(msg),
                        catalog,
                        null,
                        null,
                        uuid -> vipUserId.equals(uuid) ? Set.of("role-vip") : Set.of(),
                        vipUserId::equals);

        Player unlinkedPlayer = mockPlayer(unlinkedId, "Steve");
        AsyncChatEvent event = newAsyncChatEvent(unlinkedPlayer, "raw :vip: :pub: :off:");
        listener.onAsyncChat(event);
        assertTrue(bridge.recent().isEmpty());
        assertTrue(sinkMessages.isEmpty());

        // Simulate downstream HIGHEST listener modifying the message.
        event.message(Component.text("edited :vip: :pub: :off:"));
        Component rendered =
                event.renderer()
                        .render(
                                unlinkedPlayer,
                                Component.text("Steve"),
                                event.message(),
                                Audience.empty());
        assertEquals(
                "Steve: edited :vip: :pub: :off:",
                PlainTextComponentSerializer.plainText().serialize(rendered));
        assertNotNull(findByInsertion(rendered, "fugu_emoji:" + pubId + ":pub"));
        assertNull(findByInsertion(rendered, "fugu_emoji:" + vipId + ":vip"));
        assertNull(findByInsertion(rendered, "fugu_emoji:" + offId + ":off"));

        listener.onAsyncChatMonitor(event);
        assertEquals(1, bridge.recent().size());
        assertEquals("edited :vip: :pub: :off:", bridge.recent().get(0).message());
        assertEquals(List.of("edited :vip: :pub: :off:"), sinkMessages);

        // Authorized linked sender gets :vip: insertion, while available=false (:off:) stays plain.
        Player vipPlayer = mockPlayer(vipUserId, "Alex");
        AsyncChatEvent vipEvent = newAsyncChatEvent(vipPlayer, "hi :vip: :off:");
        listener.onAsyncChat(vipEvent);
        Component vipRendered =
                vipEvent.renderer()
                        .render(
                                vipPlayer,
                                Component.text("Alex"),
                                vipEvent.message(),
                                Audience.empty());
        assertNotNull(findByInsertion(vipRendered, "fugu_emoji:" + vipId + ":vip"));
        assertNull(findByInsertion(vipRendered, "fugu_emoji:" + offId + ":off"));
    }

    @Test
    void recordAndNotifyRelaysConfirmedMcChatToMapBridgeAfterDedupAndKeepFilter() {
        String pubId = "123456789012345678";
        String vipId = "123456789012345679";
        EmojiCatalog catalog = new EmojiCatalog();
        catalog.replace(
                List.of(
                        new EmojiCatalog.Entry("pub", pubId, false),
                        new EmojiCatalog.Entry(
                                "vip", vipId, false, "vip", true, Set.of("role-vip"))));
        UUID vipUserId = UUID.randomUUID();
        BidirectionalChatBridge bridge = new BidirectionalChatBridge(16);
        List<String> sinkMessages = new ArrayList<>();
        MinecraftChatListener listener =
                new MinecraftChatListener(
                        bridge,
                        new DiscordUsernameResolver(Logger.getLogger("test")),
                        new ChatSoundService(500),
                        (source, sender, msg, ts) -> sinkMessages.add(msg),
                        catalog,
                        null,
                        null,
                        uuid -> vipUserId.equals(uuid) ? Set.of("role-vip") : Set.of(),
                        vipUserId::equals);
        List<MapChatBridgeSpi.ChatRelayEvent> relayed = new ArrayList<>();
        listener.setMapChatNotifier(relayed::add);

        listener.recordAndNotify(vipUserId, "Alex", "hi :pub: :vip:");
        assertEquals(1, relayed.size());
        MapChatBridgeSpi.ChatRelayEvent event = relayed.get(0);
        assertEquals(MapChatBridgeSpi.SOURCE_MC, event.source());
        assertEquals(vipUserId, event.senderUuid());
        assertEquals("Alex", event.senderName());
        assertEquals("hi <:pub:" + pubId + "> <:vip:" + vipId + ">", event.message());

        // Duplicate within the 200ms window is suppressed before the relay.
        listener.recordAndNotify(vipUserId, "Alex", "hi :pub: :vip:");
        assertEquals(1, relayed.size());

        // Commands are filtered by PublicChat.keep and never relayed.
        listener.recordAndNotify(vipUserId, "Alex", "/spawn");
        assertEquals(1, relayed.size());
        assertEquals(1, bridge.recent().size());
    }

    private static Player mockPlayer(UUID uuid, String name) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> uuid;
                                    case "getName" -> name;
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    case "equals" -> args != null && args.length == 1 && proxy == args[0];
                                    case "toString" -> "MockPlayer[" + name + "]";
                                    default -> null;
                                });
    }

    private static AsyncChatEvent newAsyncChatEvent(Player player, String body) {
        SignedMessage signed =
                (SignedMessage)
                        Proxy.newProxyInstance(
                                SignedMessage.class.getClassLoader(),
                                new Class<?>[] {SignedMessage.class},
                                (proxy, method, args) -> null);
        Component msg = Component.text(body);
        return new AsyncChatEvent(
                true, player, Set.of(), ChatRenderer.defaultRenderer(), msg, msg, signed);
    }

    private static TextComponent findByInsertion(Component root, String insertion) {
        if (root instanceof TextComponent text && insertion.equals(text.insertion())) {
            return text;
        }
        for (Component child : root.children()) {
            TextComponent found = findByInsertion(child, insertion);
            if (found != null) {
                return found;
            }
        }
        return null;
    }
}
