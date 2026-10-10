package dev.fugu.discord.hub.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class BidirectionalChatBridgeTest {
    @Test
    void publishesBothDirectionsWithoutBlocking() {
        BidirectionalChatBridge bridge = new BidirectionalChatBridge(8);
        AtomicInteger seen = new AtomicInteger();
        bridge.addListener(e -> seen.incrementAndGet());
        bridge.publish(BidirectionalChatBridge.Direction.MINECRAFT_TO_DISCORD, "alice", "hi");
        bridge.publish(BidirectionalChatBridge.Direction.DISCORD_TO_MINECRAFT, "bob", "yo");
        assertEquals(2, seen.get());
        assertEquals(2, bridge.recent().size());
    }
}
