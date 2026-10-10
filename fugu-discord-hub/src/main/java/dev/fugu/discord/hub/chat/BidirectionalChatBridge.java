package dev.fugu.discord.hub.chat;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * In-process bidirectional chat bus. DiscordSRV / Minecraft listeners publish here so Paper never
 * blocks on HTTP.
 */
public final class BidirectionalChatBridge {
    public record ChatEvent(Direction direction, String sender, String message) {}

    public enum Direction {
        MINECRAFT_TO_DISCORD,
        DISCORD_TO_MINECRAFT
    }

    private final List<Consumer<ChatEvent>> listeners = new CopyOnWriteArrayList<>();
    private final List<ChatEvent> recent = new CopyOnWriteArrayList<>();
    private final int recentLimit;

    public BidirectionalChatBridge(int recentLimit) {
        this.recentLimit = Math.max(1, recentLimit);
    }

    public void addListener(Consumer<ChatEvent> listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void publish(Direction direction, String sender, String message) {
        publish(direction, sender, message, true);
    }

    /** Record for evidence/status; set deliverListeners=false when DiscordSRV already shows the message. */
    public void record(Direction direction, String sender, String message) {
        publish(direction, sender, message, false);
    }

    public void publish(Direction direction, String sender, String message, boolean deliverListeners) {
        ChatEvent event =
                new ChatEvent(direction, Objects.requireNonNull(sender), Objects.requireNonNull(message));
        recent.add(event);
        while (recent.size() > recentLimit) {
            recent.remove(0);
        }
        if (!deliverListeners) {
            return;
        }
        for (Consumer<ChatEvent> listener : listeners) {
            listener.accept(event);
        }
    }

    public List<ChatEvent> recent() {
        return List.copyOf(recent);
    }

    public List<ChatEvent> drainRecent() {
        List<ChatEvent> copy = new ArrayList<>(recent);
        recent.clear();
        return copy;
    }
}
