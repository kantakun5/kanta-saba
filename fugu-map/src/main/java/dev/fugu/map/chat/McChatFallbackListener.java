package dev.fugu.map.chat;

import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * MC -&gt; Web chat fallback for environments without {@code FuguDiscordHub} (B-242e).
 *
 * <p>This class references only the local {@link MapChatBridgePort} type, never the optional
 * DiscordHub SPI types, so it loads and runs even when the SPI class is absent (E-P1-05). The
 * supplier returns the plugin's <em>attached</em> port (listener registration completed and still
 * the ServicesManager-latest instance; E-P1-06): while it is non-null this listener stays silent
 * and the hub's own MC-chat recording owns the relay — zero duplicate deliveries, and no window
 * where an unattached SPI wrongly silences the fallback. The relay's web-origin fallback
 * broadcasts with {@code Bukkit.broadcast(Component)}, which never fires {@code AsyncChatEvent},
 * so web-origin messages can never re-enter this listener either (no loop).
 */
public final class McChatFallbackListener implements Listener {

    private static final Logger LOG = Logger.getLogger(McChatFallbackListener.class.getName());

    private final Supplier<MapChatBridgePort> spiSupplier;
    private final WebChatRelayService.GatewayChatPusher gatewayPusher;
    private final LongSupplier clockMs;

    public McChatFallbackListener(Supplier<MapChatBridgePort> spiSupplier,
            WebChatRelayService.GatewayChatPusher gatewayPusher, LongSupplier clockMs) {
        this.spiSupplier = spiSupplier;
        this.gatewayPusher = gatewayPusher;
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onAsyncChat(AsyncChatEvent event) {
        if (event == null || event.getPlayer() == null) {
            return;
        }
        String plain = PlainTextComponentSerializer.plainText().serialize(event.message());
        boolean spiPresent;
        try {
            MapChatBridgePort spi = spiSupplier == null ? null : spiSupplier.get();
            spiPresent = spi != null;
        } catch (RuntimeException | LinkageError ex) {
            spiPresent = false;
        }
        relay(event.isCancelled(), spiPresent, event.getPlayer().getName(), plain,
                clockMs.getAsLong(), gatewayPusher);
    }

    /**
     * Pure relay decision (unit-testable without a live server): pushes only when the event was
     * not cancelled, no attached bridge owns the relay, and the sanitized message is non-empty.
     *
     * @return {@code true} when a gateway push was attempted and accepted by the pusher
     */
    public static boolean relay(boolean cancelled, boolean spiPresent, String senderName,
            String plainMessage, long nowMs, WebChatRelayService.GatewayChatPusher pusher) {
        if (cancelled || spiPresent || pusher == null) {
            return false;
        }
        String safeName = WebChatRelayService.sanitizeSenderName(senderName);
        String sanitized = WebChatRelayService.sanitizeMessage(plainMessage);
        if (sanitized.isEmpty()) {
            return false;
        }
        try {
            return pusher.pushChatBroadcast("MC", safeName, sanitized, nowMs);
        } catch (RuntimeException | LinkageError ex) {
            LOG.warning("MC chat fallback gateway push failed: " + ex.getMessage());
            return false;
        }
    }
}
