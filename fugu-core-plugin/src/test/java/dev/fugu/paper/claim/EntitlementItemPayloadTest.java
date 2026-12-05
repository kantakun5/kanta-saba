package dev.fugu.paper.claim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class EntitlementItemPayloadTest {
    @Test
    void parsesDiamondPayloadWithoutBukkitBootstrap() {
        var parsed = EntitlementItemPayload.parse("{\"id\":\"minecraft:diamond\",\"count\":2}");
        assertTrue(parsed.isPresent());
        assertEquals("minecraft:diamond", parsed.get().materialKey());
        assertEquals(2, parsed.get().count());
        assertTrue(parsed.get().countSpecified());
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

    @Test
    void rejectsOverflowZeroNegativeAndMalformedCountsWithoutThrowing() {
        assertEquals(-1, EntitlementItemPayload.extractInt("{\"count\":99999999999999}", "count", -1));
        assertEquals(-5, EntitlementItemPayload.extractInt("{\"count\":-5}", "count", -1));

        assertTrue(EntitlementItemPayload.parse("{\"id\":\"minecraft:diamond\",\"count\":99999999999999}").isEmpty());
        assertTrue(EntitlementItemPayload.parse("{\"id\":\"minecraft:diamond\",\"count\":0}").isEmpty());
        assertTrue(EntitlementItemPayload.parse("{\"id\":\"minecraft:diamond\",\"count\":-3}").isEmpty());
        assertTrue(EntitlementItemPayload.parse("{\"id\":\"minecraft:diamond\",\"count\":\"bad\"}").isEmpty());
        assertTrue(EntitlementItemPayload.parse("{\"id\":\"\",\"count\":1}").isEmpty());
    }

    @Test
    void preservesCountSpecifiedFlagForItemB64Payloads() {
        var omitted = EntitlementItemPayload.parse("{\"id\":\"my_count:custom\",\"item_b64\":\"Zm9v\"}");
        assertTrue(omitted.isPresent());
        assertFalse(omitted.get().countSpecified());
        assertEquals(1, omitted.get().count());
        assertEquals("Zm9v", omitted.get().itemB64());

        var explicit =
                EntitlementItemPayload.parse(
                        "{\"id\":\"minecraft:diamond\",\"count\":5,\"item_b64\":\"Zm9v\"}");
        assertTrue(explicit.isPresent());
        assertTrue(explicit.get().countSpecified());
        assertEquals(5, explicit.get().count());
        assertEquals("Zm9v", explicit.get().itemB64());
    }
}
