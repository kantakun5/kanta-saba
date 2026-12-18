package dev.fugu.api.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class TabWireFormatTest {
    private static final UUID TARGET = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Test
    void detailLineKeepsTheEnvelopeAndTheTargetUuid() {
        TabPlayerSummary summary =
                new TabPlayerSummary(
                        TARGET,
                        "Notch",
                        true,
                        0L,
                        List.of(TabFieldValue.visibleText(TabFieldKind.PRESENCE, "ONLINE", 500L)),
                        500L);

        String line = TabWireFormat.encodeDetail("abc-1_2", summary, List.of(TabFieldKind.PRESENCE));

        assertTrue(line.startsWith("FGT1|detail|abc-1_2|" + TARGET + "|"));
        assertEquals(4, line.chars().filter(c -> c == '|').count());
        assertTrue(line.contains("\"k\":\"PRESENCE\",\"s\":\"VISIBLE\",\"t\":\"ONLINE\""));
    }

    @Test
    void providerTextCannotAddSeparatorsOrAPlaceholderMarker() {
        TabPlayerSummary summary =
                new TabPlayerSummary(
                        TARGET,
                        "Notch|X\nY%Z",
                        true,
                        0L,
                        List.of(
                                TabFieldValue.visibleText(
                                        TabFieldKind.PRESENCE, "ON|LINE\nX%Y\u0007Z", 500L)),
                        500L);

        String line = TabWireFormat.encodeDetail("n1", summary, List.of(TabFieldKind.PRESENCE));

        assertEquals(4, line.chars().filter(c -> c == '|').count());
        assertFalse(line.contains("\n"));
        assertFalse(line.contains("\r"));
        assertFalse(line.contains("\u0007"));
        assertFalse(line.contains("%"));
        assertTrue(line.contains("ON/LINE X％Y Z"));
        assertTrue(line.contains("Notch/X Y％Z"));
    }

    @Test
    void errorAndTradeEnvelopesStayInTheExistingShape() {
        String error = TabWireFormat.encodeError("n1", "NOT_FOUND", "索引に無い|相手%です");
        assertTrue(error.startsWith("FGT1|error|n1|NOT_FOUND|"));
        assertEquals(4, error.chars().filter(c -> c == '|').count());
        assertFalse(error.contains("%"));
        assertFalse(error.contains("\u00a7"));

        String trade = TabWireFormat.encodeTrade("n2", "OFFLINE", "オフラインへは開きません");
        assertTrue(trade.startsWith("FGT1|trade|n2|OFFLINE|"));
        assertEquals(4, trade.chars().filter(c -> c == '|').count());

        String pay = TabWireFormat.encodePay("n3", "CREATED", "送金確認|3秒%待機\n§aOK");
        assertTrue(pay.startsWith("FGT1|pay|n3|CREATED|"));
        assertEquals(4, pay.chars().filter(c -> c == '|').count());
        assertFalse(pay.contains("%"));
        assertFalse(pay.contains("\n"));
        assertFalse(pay.contains("\u00a7"));
        assertTrue(pay.contains("送金確認/3秒％待機"));
    }

    @Test
    void errorAndTradeRejectBadNonceOrResult() {
        assertThrows(
                IllegalArgumentException.class,
                () -> TabWireFormat.encodeError("bad nonce", "NOT_FOUND", "x"));
        assertThrows(
                IllegalArgumentException.class,
                () -> TabWireFormat.encodeError("n1", "bad code", "x"));
        assertThrows(
                IllegalArgumentException.class,
                () -> TabWireFormat.encodeTrade("n1", "bad code", "x"));
        assertThrows(
                IllegalArgumentException.class,
                () -> TabWireFormat.encodePay("bad nonce", "CREATED", "x"));
        assertThrows(
                IllegalArgumentException.class,
                () -> TabWireFormat.encodePay("n1", "bad code", "x"));
        assertTrue(TabWireFormat.isValidNonce("A-Z_09"));
        assertFalse(TabWireFormat.isValidNonce("bad nonce"));
        assertFalse(TabWireFormat.isValidNonce(""));
        assertFalse(TabWireFormat.isValidNonce(null));
    }

    @Test
    void sectionSignIsRemovedFromProviderText() {
        assertEquals("a b", TabWireFormat.sanitizeFieldText("a\u00a7b"));
        assertEquals("a cb", TabWireFormat.sanitizeFieldText("a\u00a7cb"));
    }

    @Test
    void hiddenFieldHasNoValueInThePayload() {
        TabPlayerSummary summary =
                new TabPlayerSummary(
                        TARGET,
                        "Notch",
                        true,
                        0L,
                        List.of(TabFieldValue.hidden(TabFieldKind.CASH_MINOR, 500L)),
                        500L);

        String line = TabWireFormat.encodeDetail("n1", summary, List.of(TabFieldKind.CASH_MINOR));

        assertTrue(line.contains("{\"k\":\"CASH_MINOR\",\"s\":\"HIDDEN\"}"));
        assertFalse(line.contains("\"n\":"));
        assertFalse(line.contains("\"t\":"));
    }

    @Test
    void missingFieldBecomesUnknownNotAnEmptyPayload() {
        TabPlayerSummary summary =
                new TabPlayerSummary(TARGET, "Notch", true, 0L, List.of(), 500L);

        String line = TabWireFormat.encodeDetail("n1", summary, List.of(TabFieldKind.AFK));

        assertTrue(line.contains("{\"k\":\"AFK\",\"s\":\"UNKNOWN\"}"));
        assertFalse(line.contains("\"t\":"));
        assertFalse(line.contains("\"n\":"));
    }

    @Test
    void numbersKeepTheirMinorUnitsAndLongRange() {
        TabPlayerSummary summary =
                new TabPlayerSummary(
                        TARGET,
                        "Notch",
                        true,
                        0L,
                        List.of(
                                TabFieldValue.visibleNumber(
                                        TabFieldKind.CASH_MINOR, 1234567890123L, 500L),
                                TabFieldValue.visibleNumber(
                                        TabFieldKind.LIFETIME_XP, Long.MAX_VALUE, 500L)),
                        500L);

        String line =
                TabWireFormat.encodeDetail(
                        "n1", summary, List.of(TabFieldKind.CASH_MINOR, TabFieldKind.LIFETIME_XP));

        assertTrue(line.contains("\"k\":\"CASH_MINOR\",\"s\":\"VISIBLE\",\"n\":1234567890123"));
        assertTrue(
                line.contains(
                        "\"k\":\"LIFETIME_XP\",\"s\":\"VISIBLE\",\"n\":" + Long.MAX_VALUE));
    }

    @Test
    void nonceIsValidatedInsteadOfEscaped() {
        TabPlayerSummary summary =
                new TabPlayerSummary(TARGET, "Notch", true, 0L, List.of(), 500L);

        assertThrows(
                IllegalArgumentException.class,
                () -> TabWireFormat.encodeDetail("a|b", summary, List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> TabWireFormat.encodeDetail("a b", summary, List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> TabWireFormat.encodeDetail("", summary, List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> TabWireFormat.encodeDetail("x".repeat(33), summary, List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> TabWireFormat.encodeDetail(null, summary, List.of()));
    }

    @Test
    void duplicateRequestedKindsAreRejected() {
        TabPlayerSummary summary =
                new TabPlayerSummary(TARGET, "Notch", true, 0L, List.of(), 500L);

        assertThrows(
                IllegalArgumentException.class,
                () ->
                        TabWireFormat.encodeDetail(
                                "n1",
                                summary,
                                List.of(TabFieldKind.AFK, TabFieldKind.AFK)));
    }

    @Test
    void jsonEscapesQuotesAndBackslashes() {
        TabPlayerSummary summary =
                new TabPlayerSummary(
                        TARGET,
                        "Notch",
                        true,
                        0L,
                        List.of(
                                TabFieldValue.visibleText(
                                        TabFieldKind.COMBAT_CLASS, "a\"b\\c", 500L)),
                        500L);

        String line =
                TabWireFormat.encodeDetail("n1", summary, List.of(TabFieldKind.COMBAT_CLASS));

        assertTrue(line.contains("a\\\"b\\\\c"));
    }

    @Test
    void fieldTextIsCappedAndStripped() {
        String capped = TabWireFormat.sanitizeFieldText("あ".repeat(200));

        assertEquals(TabWireFormat.MAX_FIELD_TEXT, capped.codePointCount(0, capped.length()));
        assertEquals(96, capped.length());
        assertEquals("a b", TabWireFormat.sanitizeFieldText("  a\nb  "));
    }

    @Test
    void summaryRejectsDuplicateFields() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new TabPlayerSummary(
                                TARGET,
                                "Notch",
                                true,
                                0L,
                                List.of(
                                        TabFieldValue.unknown(TabFieldKind.AFK, 500L),
                                        TabFieldValue.visibleText(
                                                TabFieldKind.AFK, "ACTIVE", 500L)),
                                500L));
    }
}
