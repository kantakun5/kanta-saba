package dev.fugu.paper.claim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class EntitlementItemPayloadTest {
    @Test
    void parsesDiamondPayloadWithoutBukkitBootstrap() {
        var parsed = EntitlementItemPayload.parse("{\"id\":\"minecraft:diamond\",\"count\":2}");
        assertTrue(parsed.isPresent());
        assertEquals("minecraft:diamond", parsed.get().materialKey());
        assertEquals(2, parsed.get().count());
    }

    @Test
    void parsesGachaTicketPayload() {
        var parsed =
                EntitlementItemPayload.parse(
                        "{\"id\":\"fugu:gacha_ticket_common\",\"count\":1}");
        assertTrue(parsed.isPresent());
        assertEquals("fugu:gacha_ticket_common", parsed.get().materialKey());
        assertTrue(parsed.get().gachaTicket().isPresent());
        assertEquals(
                dev.fugu.paper.ticket.GachaTicketRarity.COMMON,
                parsed.get().gachaTicket().orElseThrow());
    }
}
