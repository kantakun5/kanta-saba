package dev.fugu.discord.hub.presence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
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

    @Test
    void entryExpiresAfterTtl() {
        AtomicLong clock = new AtomicLong(1_000_000L);
        PresenceBridge bridge = new PresenceBridge(60_000L, clock::get);
        UUID mc = UUID.randomUUID();
        bridge.put(mc, "123", PresenceBridge.DiscordPresence.ONLINE);

        clock.addAndGet(60_001L);

        assertTrue(bridge.get(mc).isEmpty());
    }

    @Test
    void masksDiscordIdForDisplay() {
        assertEquals("6062…4596", PresenceBridge.maskDiscordId("606298990576664596"));
        assertEquals("…", PresenceBridge.maskDiscordId("123"));
        assertEquals("", PresenceBridge.maskDiscordId(null));
    }

    @Test
    void entryToStringDoesNotLeakTheSnowflake() {
        PresenceBridge bridge = new PresenceBridge(60_000L);
        UUID mc = UUID.randomUUID();
        bridge.put(mc, "606298990576664596", PresenceBridge.DiscordPresence.ONLINE);
        String text = bridge.get(mc).orElseThrow().toString();
        assertFalse(text.contains("606298990576664596"));
        assertTrue(text.contains("6062…4596"));
    }
}
