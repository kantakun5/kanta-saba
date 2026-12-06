package dev.fugu.paper.mailbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.state.EntitlementStatus;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Human-readable mailbox / claim text (B-134): no raw payload JSON and no entitlement UUIDs. */
class MailboxFormatterTest {
    private static final UUID ENTITLEMENT_UUID =
            UUID.fromString("11111111-2222-3333-4444-555555555555");

    private static EntitlementService.MailboxEntry entry(String type, String payload) {
        return new EntitlementService.MailboxEntry(
                new EntitlementId(ENTITLEMENT_UUID.toString()),
                EntitlementStatus.AVAILABLE,
                type,
                payload);
    }

    private final MailboxFormatter formatter = new MailboxFormatter(2);

    @Test
    void coinsUseTheConfiguredScale() {
        assertEquals(
                "コイン 100",
                formatter.describe(
                        entry("item", "{\"amount_minor\":10000,\"currency\":\"fugu_coin\"}")));
        assertEquals(
                "コイン 100.5",
                formatter.describe(entry("item", "{\"amount_minor\":10050}")));
        assertEquals(
                "コイン 7",
                formatter.describe(entry("coins", "{\"amount_minor\":700}")));
        assertEquals(
                "コイン 100",
                new MailboxFormatter(0).describe(entry("coins", "{\"amount_minor\":100}")));
    }

    @Test
    void itemsShowJapaneseNameAndCount() {
        assertEquals(
                "ダイヤモンド ×3",
                formatter.describe(entry("item", "{\"id\":\"minecraft:diamond\",\"count\":3}")));
        assertEquals(
                "ガチャチケット（レア） ×1",
                formatter.describe(
                        entry("item", "{\"id\":\"fugu:gacha_ticket_rare\",\"count\":1}")));
        assertEquals(
                "スキルアイテム ×1",
                formatter.describe(
                        entry(
                                "item",
                                "{\"id\":\"fugu:skill_item\",\"count\":1,\"item_b64\":\"AAAA\"}")));
        assertEquals(
                "レイドの戦利品 ×2",
                formatter.describe(entry("item", "{\"id\":\"fugu:raid_loot\",\"count\":2}")));
        assertEquals(
                "伝説の剣 ×1",
                formatter.describe(
                        entry(
                                "item",
                                "{\"id\":\"minecraft:diamond_sword\",\"count\":1,"
                                        + "\"item_name\":\"伝説の剣\"}")));
        // Unknown vanilla material still shows the material name, never the raw JSON.
        assertEquals(
                "diamond sword ×1",
                formatter.describe(
                        entry("item", "{\"id\":\"minecraft:diamond_sword\",\"count\":1}")));
        assertEquals(
                "ダイヤモンド ×1",
                formatter.describe(entry("item", "{\"material\":\"diamond\",\"amount\":1}")));
    }

    @Test
    void unknownPayloadsCollapseToALabelWithoutRawData() {
        String described = formatter.describe(entry("item", "{\"foo\":\"bar\"}"));
        assertEquals(MailboxFormatter.UNKNOWN_LABEL, described);
        assertFalse(described.contains("{"));
        assertFalse(described.contains("foo"));

        assertEquals(
                MailboxFormatter.UNKNOWN_LABEL,
                formatter.describe(entry("item", "{\"id\":\"fugu:internal_secret\"}")));
        assertEquals(
                MailboxFormatter.UNKNOWN_LABEL, formatter.describe(entry("item", "not-json")));
        assertEquals(MailboxFormatter.UNKNOWN_LABEL, formatter.describe(entry("item", null)));
        assertEquals(MailboxFormatter.UNKNOWN_LABEL, formatter.describe(null));
        // A count that the payload really carries is still useful, even for an unknown id.
        assertEquals(
                MailboxFormatter.UNKNOWN_LABEL + " ×3",
                formatter.describe(entry("item", "{\"id\":\"fugu:internal_secret\",\"count\":3}")));
    }

    @Test
    void mailboxListingIsNumberedAndHidesIds() {
        List<String> lines =
                formatter.mailboxLines(
                        List.of(
                                entry("item", "{\"amount_minor\":10000}"),
                                entry("item", "{\"id\":\"minecraft:diamond\",\"count\":1}")));
        assertEquals("=== 郵便受け（未受取 2 件）===", lines.get(0));
        assertEquals("1. コイン 100", lines.get(1));
        assertEquals("2. ダイヤモンド ×1", lines.get(2));
        assertEquals("受け取り: /fugu claim", lines.get(3));
        for (String line : lines) {
            assertFalse(line.contains(ENTITLEMENT_UUID.toString()), "no entitlement id: " + line);
            assertFalse(line.contains("payload"), "no payload noise: " + line);
        }
        assertEquals(List.of(MailboxFormatter.EMPTY), formatter.mailboxLines(List.of()));
        assertEquals(List.of(MailboxFormatter.EMPTY), formatter.mailboxLines(null));
    }

    @Test
    void claimResultShowsReceivedItemsAndRemaining() {
        List<String> lines =
                formatter.claimLines(2, 1, List.of("コイン 100", "ダイヤモンド ×1"));
        assertEquals("郵便を 2 件受け取りました（残り 1 件）", lines.get(0));
        assertEquals(" - コイン 100", lines.get(1));
        assertEquals(" - ダイヤモンド ×1", lines.get(2));
        assertEquals("次: /fugu claim で残りも受け取れます。", lines.get(3));

        List<String> last = formatter.claimLines(1, 0, List.of("コイン 100"));
        assertEquals("郵便を 1 件受け取りました（残り 0 件）", last.get(0));
        assertEquals(2, last.size());

        assertEquals(List.of(MailboxFormatter.CLAIM_EMPTY), formatter.claimLines(0, 0, List.of()));
    }

    @Test
    void jsonFieldReadersAreForgiving() {
        assertEquals(
                "abc",
                MailboxFormatter.stringField("{\"a\" : \"abc\"}", "a"));
        assertEquals(null, MailboxFormatter.stringField("{\"a\":1}", "a"));
        assertEquals(3, MailboxFormatter.intField("{\"count\":3}", "count", 1));
        assertEquals(1, MailboxFormatter.intField("{\"count\":\"x\"}", "count", 1));
        assertTrue(MailboxFormatter.stringField("{\"id\":\"x\"}", "id").startsWith("x"));
    }
}
