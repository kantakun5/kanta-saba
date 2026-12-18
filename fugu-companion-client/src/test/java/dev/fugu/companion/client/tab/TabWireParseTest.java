package dev.fugu.companion.client.tab;

import static dev.fugu.companion.client.tab.TabTestData.A;
import static dev.fugu.companion.client.tab.TabTestData.NOW;
import static dev.fugu.companion.client.tab.TabTestData.detail;
import static dev.fugu.companion.client.tab.TabTestData.error;
import static dev.fugu.companion.client.tab.TabTestData.number;
import static dev.fugu.companion.client.tab.TabTestData.state;
import static dev.fugu.companion.client.tab.TabTestData.text;
import static dev.fugu.companion.client.tab.TabTestData.trade;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TabWireParseTest {
    private static final String NONCE = "Abc123_-";

    @Test
    void parsesVisibleAndMaskedFields() {
        String line =
                detail(
                        NONCE,
                        A,
                        "fugubot1",
                        true,
                        0L,
                        NOW,
                        text("PRESENCE", "VISIBLE", "ONLINE")
                                + ","
                                + state("CASH_MINOR", "HIDDEN")
                                + ","
                                + number("LIFETIME_XP", "VISIBLE", 1234L));
        TabWireParse.Parsed parsed = TabWireParse.parse(line);
        assertTrue(parsed.ok(), () -> String.valueOf(parsed.reject()));
        assertEquals(TabWireParse.Kind.DETAIL, parsed.kind());
        assertEquals(A, parsed.detail().playerId());
        assertEquals("fugubot1", parsed.detail().name());
        assertTrue(parsed.detail().online());
        assertEquals(3, parsed.detail().fields().size());
        TabDetail.Field cash = parsed.detail().field("CASH_MINOR").orElseThrow();
        assertTrue(cash.hidden());
        assertNull(cash.text());
        assertNull(cash.number());
        assertEquals(1234L, parsed.detail().field("LIFETIME_XP").orElseThrow().number());
    }

    @Test
    void parsesOfflineDetail() {
        TabWireParse.Parsed parsed =
                TabWireParse.parse(
                        detail(NONCE, A, "fugubot2", false, NOW - 60_000L, NOW, ""));
        assertTrue(parsed.ok());
        assertFalse(parsed.detail().online());
        assertEquals(NOW - 60_000L, parsed.detail().lastSeenEpochMs());
    }

    @Test
    void parsesTradeAndError() {
        TabWireParse.Parsed tradeParsed = TabWireParse.parse(trade(NONCE, "OK", "started"));
        assertTrue(tradeParsed.ok());
        assertEquals(TabWireParse.Kind.TRADE, tradeParsed.kind());
        assertEquals("OK", tradeParsed.result());
        assertEquals("started", tradeParsed.message());

        TabWireParse.Parsed errorParsed = TabWireParse.parse(error(NONCE, "NOT_FOUND", "no entry"));
        assertTrue(errorParsed.ok());
        assertEquals(TabWireParse.Kind.ERROR, errorParsed.kind());
        assertEquals("NOT_FOUND", errorParsed.result());

        TabWireParse.Parsed payParsed =
                TabWireParse.parse("FGT1|pay|" + NONCE + "|AWAITING_CONFIRM|3秒後に確認画面が開きます");
        assertTrue(payParsed.ok());
        assertEquals(TabWireParse.Kind.PAY, payParsed.kind());
        assertEquals("AWAITING_CONFIRM", payParsed.result());
        assertEquals("3秒後に確認画面が開きます", payParsed.message());
    }

    @Test
    void encodesAndValidatesC2sRequests() {
        String detailReq = TabWireParse.encodeDetailRequest(NONCE, "fugubot1");
        assertEquals("FGT1|detail|" + NONCE + "|fugubot1", detailReq);
        assertTrue(TabWireParse.isValidC2sLine(detailReq));

        String tradeReq = TabWireParse.encodeTradeRequest(NONCE, A);
        assertEquals("FGT1|trade|" + NONCE + "|" + A, tradeReq);
        assertTrue(TabWireParse.isValidC2sLine(tradeReq));

        String payReq = TabWireParse.encodePayRequest(NONCE, A, "1250.5");
        assertEquals("FGT1|pay|" + NONCE + "|" + A + "|1250.5", payReq);
        assertTrue(TabWireParse.isValidC2sLine(payReq));

        assertFalse(TabWireParse.isValidC2sLine("FGT1|pay|" + NONCE + "|" + A + "|100 abc"));
        assertFalse(TabWireParse.isValidC2sLine("FGT1|trade|" + NONCE + "|not-a-uuid"));
        assertFalse(TabWireParse.isValidC2sLine("FGT1|detail|" + NONCE + "|a\nb"));
        assertFalse(TabWireParse.isValidC2sLine("FGT1|detail|" + NONCE + "|" + "a".repeat(600)));
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> TabWireParse.encodePayRequest(NONCE, A, "100|extra"));
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> TabWireParse.encodeDetailRequest("bad nonce", "fugubot1"));
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> TabWireParse.encodeDetailRequest(NONCE, "a".repeat(600)));
    }

    @Test
    void nonceOfWorksForEveryEnvelope() {
        assertEquals(NONCE, TabWireParse.nonceOf(trade(NONCE, "OK", "")));
        assertEquals(NONCE, TabWireParse.nonceOf(error(NONCE, "X", "")));
        assertEquals(NONCE, TabWireParse.nonceOf(detail(NONCE, A, "n", true, "")));
        assertNull(TabWireParse.nonceOf("FGT1|detail|bad nonce|" + A + "|{}"));
        assertNull(TabWireParse.nonceOf("hello"));
    }

    @Test
    void rejectsBrokenDetailLines() {
        assertReject("hello", TabWireParse.Reject.NOT_FGT1);
        assertReject("FGT1X|detail|" + NONCE + "|" + A + "|{}", TabWireParse.Reject.BAD_ENVELOPE);
        assertReject("FGT1|page|" + NONCE + "|x|{}", TabWireParse.Reject.BAD_KIND);
        assertReject("FGT1|detail|bad nonce|" + A + "|{}", TabWireParse.Reject.BAD_NONCE);
        assertReject("FGT1|detail|" + NONCE + "|not-a-uuid|{}", TabWireParse.Reject.BAD_UUID);
        assertReject(
                "FGT1|detail|" + NONCE + "|" + A + "|{\"name\":\"x\"}",
                TabWireParse.Reject.BAD_JSON);
        assertReject(
                detail(NONCE, A, "x", true, text("PRESENCE", "HIDDEN", "ONLINE")),
                TabWireParse.Reject.BAD_JSON);
        assertReject(
                detail(NONCE, A, "x", true, state("CASH_MINOR", "VISIBLE")),
                TabWireParse.Reject.BAD_JSON);
        assertReject(
                detail(
                        NONCE,
                        A,
                        "x",
                        true,
                        text("PRESENCE", "VISIBLE", "ONLINE")
                                + ","
                                + text("PRESENCE", "VISIBLE", "IDLE")),
                TabWireParse.Reject.BAD_JSON);
        assertReject(
                detail(NONCE, A, "x", true, text("PRESENCE", "VISIBLE", "a%b")),
                TabWireParse.Reject.BAD_VALUE);
        assertReject(
                detail(NONCE, A, "x", true, text("PRESENCE", "VISIBLE", "a\u00a7b")),
                TabWireParse.Reject.BAD_VALUE);
        assertReject(
                detail(NONCE, A, "x", true, text("PRESENCE", "VISIBLE", "a|b")),
                TabWireParse.Reject.BAD_ENVELOPE);
        assertReject(
                detail(NONCE, A, "x", true, text("PRESENCE", "VISIBLE", "a\nb")),
                TabWireParse.Reject.BAD_LINE);
        assertReject(
                detail(NONCE, A, "x", true, 0L, 0L, text("PRESENCE", "VISIBLE", "ONLINE")),
                TabWireParse.Reject.BAD_JSON);
        assertReject(
                detail(NONCE, A, "x", true, NOW + 60_000L, NOW, ""),
                TabWireParse.Reject.BAD_JSON);
        assertReject(
                detail(NONCE, A, "x", true, "{\"k\":\"PRESENCE\",\"s\":\"VISIBLE\",\"t\":\"x\",\"extra\":1}"),
                TabWireParse.Reject.BAD_JSON);
    }

    @Test
    void rejectsBrokenTradeAndErrorLines() {
        assertReject("FGT1|trade|" + NONCE + "|OK", TabWireParse.Reject.BAD_ENVELOPE);
        assertReject("FGT1|trade|" + NONCE + "|bad result|msg", TabWireParse.Reject.BAD_RESULT);
        assertReject(
                "FGT1|trade|" + NONCE + "|OK|a|b", TabWireParse.Reject.BAD_ENVELOPE);
        assertReject("FGT1|error|" + NONCE + "|CODE|a\u0007b", TabWireParse.Reject.BAD_LINE);
    }

    @Test
    void rejectsOversizeAndTooLongText() {
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 97; i++) {
            longText.append('a');
        }
        assertReject(
                detail(NONCE, A, "x", true, text("PRESENCE", "VISIBLE", longText.toString())),
                TabWireParse.Reject.BAD_VALUE);

        String big = detail(NONCE, A, "x", true, "");
        StringBuilder padded = new StringBuilder(big);
        while (padded.length() <= TabWireParse.MAX_LINE) {
            padded.append(' ');
        }
        assertReject(padded.toString(), TabWireParse.Reject.BAD_LINE);
    }

    @Test
    void parsesSanitizedValues() {
        TabWireParse.Parsed parsed =
                TabWireParse.parse(
                        detail(
                                NONCE,
                                A,
                                "a/b c",
                                true,
                                text("COORDINATES", "VISIBLE", "100 64 -20")));
        assertTrue(parsed.ok());
        assertNotNull(parsed.detail().field("COORDINATES").orElseThrow().text());
    }

    private static void assertReject(String line, TabWireParse.Reject expected) {
        TabWireParse.Parsed parsed = TabWireParse.parse(line);
        assertFalse(parsed.ok(), "expected reject " + expected + " for " + line);
        assertEquals(expected, parsed.reject(), () -> "line=" + line);
    }
}
