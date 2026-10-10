package dev.fugu.discord.hub.presence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class PresenceBridgeTest {
    @Test
    void invisibleBecomesOffline() {
        assertEquals(PresenceBridge.DiscordPresence.OFFLINE, PresenceBridge.parse("invisible"));
        assertEquals(
                PresenceBridge.DiscordPresence.UNKNOWN,
                PresenceBridge.normalize(PresenceBridge.DiscordPresence.UNKNOWN));
        assertEquals(
                PresenceBridge.DiscordPresence.ONLINE,
                PresenceBridge.normalize(PresenceBridge.DiscordPresence.ONLINE));
    }

    @Test
    void putObservedDoesNotClobberKnownWithUnknown() {
        PresenceBridge bridge = new PresenceBridge(60_000L);
        UUID mc = UUID.randomUUID();
        bridge.put(mc, "123", PresenceBridge.DiscordPresence.ONLINE);
        bridge.putObserved(mc, "123", PresenceBridge.DiscordPresence.UNKNOWN);
        assertEquals(
                PresenceBridge.DiscordPresence.ONLINE,
                bridge.get(mc).orElseThrow().presence());
    }

    @Test
    void storesAndReadsEntry() {
        PresenceBridge bridge = new PresenceBridge(60_000L);
        UUID mc = UUID.randomUUID();
        bridge.put(mc, "123", PresenceBridge.DiscordPresence.IDLE);
        assertEquals(
                PresenceBridge.DiscordPresence.IDLE,
                bridge.get(mc).orElseThrow().presence());
        assertTrue(bridge.snapshot().stream().anyMatch(e -> e.minecraftUuid().equals(mc)));
    }
}
