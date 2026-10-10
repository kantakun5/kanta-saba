package dev.fugu.discord.hub.link;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class DiscordLinkGateTest {
    @Test
    void bypassWhenNotRequired() {
        AllowlistDiscordLinkSource source = new AllowlistDiscordLinkSource();
        DiscordLinkGate gate = new DiscordLinkGate(false, source);
        assertEquals(DiscordLinkGate.Decision.ALLOW, gate.evaluate(UUID.randomUUID()));
    }

    @Test
    void denyUnlinkedWhenRequired() {
        AllowlistDiscordLinkSource source = new AllowlistDiscordLinkSource();
        DiscordLinkGate gate = new DiscordLinkGate(true, source);
        assertEquals(DiscordLinkGate.Decision.DENY_NOT_LINKED, gate.evaluate(UUID.randomUUID()));
    }

    @Test
    void allowLinkedWhenRequired() {
        UUID id = UUID.randomUUID();
        AllowlistDiscordLinkSource source = new AllowlistDiscordLinkSource().put(id, "1234567890");
        DiscordLinkGate gate = new DiscordLinkGate(true, source);
        assertEquals(DiscordLinkGate.Decision.ALLOW, gate.evaluate(id));
    }
}
