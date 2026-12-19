package dev.fugu.chatai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.chatai.ChatAiCommandParser.Kind;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChatAiCommandParserTest {

    private final ChatAiCommandParser parser = new ChatAiCommandParser();

    @Test
    void noArgsMeansHelp() {
        assertEquals(Kind.HELP, parser.parse(new String[0]).kind());
        assertEquals(Kind.HELP, parser.parse(null).kind());
        assertEquals(Kind.HELP, parser.parse(new String[] {"help"}).kind());
        assertEquals(Kind.HELP, parser.parse(new String[] {"HELP", "extra"}).kind());
    }

    @Test
    void reservedWordsAreCaseInsensitive() {
        assertEquals(Kind.DOCS, parser.parse(new String[] {"Docs"}).kind());
        assertEquals(Kind.CLEAR, parser.parse(new String[] {"CLEAR"}).kind());
        assertEquals(Kind.STATUS, parser.parse(new String[] {"Status"}).kind());
        assertEquals(Kind.RELOAD, parser.parse(new String[] {"RELOAD"}).kind());
        assertTrue(ChatAiCommandParser.isReservedWord("History"));
        assertTrue(ChatAiCommandParser.isReservedWord(" consent "));
        assertFalse(ChatAiCommandParser.isReservedWord("grant"));
        assertFalse(ChatAiCommandParser.isReservedWord("question"));
        assertFalse(ChatAiCommandParser.isReservedWord(null));
        assertFalse(ChatAiCommandParser.isReservedWord(""));
    }

    @Test
    void freeTextBecomesQuestionJoined() {
        var parsed = parser.parse(new String[] {"次の", "クエストは？"});
        assertEquals(Kind.QUESTION, parsed.kind());
        assertEquals("次の クエストは？", parsed.text());
        // A first token merely resembling a reserved word is still a question.
        assertEquals(Kind.QUESTION, parser.parse(new String[] {"helper", "して"}).kind());
    }

    @Test
    void questionLengthBoundaryIsPreservedForServiceToReject() {
        // The parser is config-free: limits.max-question-chars (default 200) is enforced by
        // the command/service layer. Text must arrive untruncated at both sides of 200.
        String at200 = "あ".repeat(200);
        String at201 = "あ".repeat(201);
        var ok = parser.parse(new String[] {at200});
        assertEquals(Kind.QUESTION, ok.kind());
        assertEquals(200, ok.text().length());
        var over = parser.parse(new String[] {at201});
        assertEquals(Kind.QUESTION, over.kind());
        assertEquals(201, over.text().length());
    }

    @Test
    void docsVariants() {
        var all = parser.parse(new String[] {"docs"});
        assertEquals(Kind.DOCS, all.kind());
        assertEquals("", all.argument());

        var numbered = parser.parse(new String[] {"docs", "3"});
        assertEquals(Kind.DOCS, numbered.kind());
        assertEquals("3", numbered.argument());
        assertEquals("", numbered.text());

        var leadingZero = parser.parse(new String[] {"docs", "007"});
        assertEquals("7", leadingZero.argument());

        var keyword = parser.parse(new String[] {"docs", "デイリー", "依頼"});
        assertEquals(Kind.DOCS, keyword.kind());
        assertEquals("デイリー 依頼", keyword.text());
        assertEquals("デイリー 依頼", keyword.argument());

        var negative = parser.parse(new String[] {"docs", "-1"});
        assertEquals(Kind.DOCS, negative.kind());
        assertEquals("-1", negative.text());
    }

    @Test
    void personaVariantsAndLengthBoundary() {
        assertEquals(Kind.PERSONA_SHOW, parser.parse(new String[] {"persona"}).kind());
        assertEquals(Kind.PERSONA_RESET, parser.parse(new String[] {"persona", "ReSeT"}).kind());

        var set = parser.parse(new String[] {"persona", "関西弁の", "相棒"});
        assertEquals(Kind.PERSONA_SET, set.kind());
        assertEquals("関西弁の 相棒", set.text());

        // "reset" followed by more words is free text, not a reset.
        var resetWords = parser.parse(new String[] {"persona", "reset", "please"});
        assertEquals(Kind.PERSONA_SET, resetWords.kind());
        assertEquals("reset please", resetWords.text());

        // persona.max-chars (default 200) is enforced with live config by the service layer.
        String at201 = "x".repeat(201);
        var over = parser.parse(new String[] {"persona", at201});
        assertEquals(Kind.PERSONA_SET, over.kind());
        assertEquals(201, over.text().length());
        String at200 = "x".repeat(200);
        assertEquals(200, parser.parse(new String[] {"persona", at200}).text().length());
    }

    @Test
    void consentVariants() {
        assertEquals(Kind.CONSENT_SHOW, parser.parse(new String[] {"consent"}).kind());

        var grant = parser.parse(new String[] {"consent", "GRANT", "nonce-123"});
        assertEquals(Kind.CONSENT_GRANT, grant.kind());
        assertEquals("nonce-123", grant.argument());

        var deny = parser.parse(new String[] {"consent", "deny", "nonce-123"});
        assertEquals(Kind.CONSENT_DENY, deny.kind());
        assertEquals("nonce-123", deny.argument());

        var grantNoNonce = parser.parse(new String[] {"consent", "grant"});
        assertEquals(Kind.CONSENT_GRANT, grantNoNonce.kind());
        assertEquals("", grantNoNonce.argument());

        assertEquals(
                Kind.CONSENT_REVOKE,
                parser.parse(new String[] {"consent", "revoke"}).kind());
        assertEquals(
                Kind.UNKNOWN, parser.parse(new String[] {"consent", "frobnicate"}).kind());
    }

    @Test
    void historyCounts() {
        var def = parser.parse(new String[] {"history"});
        assertEquals(Kind.HISTORY, def.kind());
        assertEquals(5, def.historyCount());

        assertEquals(1, parser.parse(new String[] {"history", "1"}).historyCount());
        assertEquals(20, parser.parse(new String[] {"history", "20"}).historyCount());
        assertEquals(Kind.UNKNOWN, parser.parse(new String[] {"history", "0"}).kind());
        assertEquals(Kind.UNKNOWN, parser.parse(new String[] {"history", "21"}).kind());
        assertEquals(Kind.UNKNOWN, parser.parse(new String[] {"history", "abc"}).kind());
        assertEquals(Kind.UNKNOWN, parser.parse(new String[] {"history", "-3"}).kind());
        assertEquals(
                Kind.UNKNOWN, parser.parse(new String[] {"history", "5", "extra"}).kind());
    }

    @Test
    void clearStatusReloadIgnoreExtras() {
        assertEquals(Kind.CLEAR, parser.parse(new String[] {"clear", "now"}).kind());
        assertEquals(Kind.STATUS, parser.parse(new String[] {"status", "x"}).kind());
        assertEquals(Kind.RELOAD, parser.parse(new String[] {"reload", "x"}).kind());
    }

    @Test
    void firstArgCompletionRespectsAdmin() {
        assertEquals(List.of("help", "docs", "persona", "clear", "consent", "history"),
                parser.complete(new String[] {""}, 18, false));
        assertEquals(
                List.of("help", "docs", "persona", "clear", "consent", "history", "status", "reload"),
                parser.complete(new String[] {""}, 18, true));
        assertEquals(List.of(), parser.complete(new String[] {"st"}, 18, false));
        assertEquals(List.of("status"), parser.complete(new String[] {"st"}, 18, true));
        assertEquals(List.of("help"), parser.complete(new String[] {"HE"}, 18, false));
    }

    @Test
    void secondArgCompletion() {
        assertEquals(List.of("reset"), parser.complete(new String[] {"persona", ""}, 18, false));
        assertEquals(List.of(), parser.complete(new String[] {"persona", "x"}, 18, false));
        assertEquals(
                List.of("grant", "deny", "revoke"),
                parser.complete(new String[] {"consent", ""}, 18, false));
        assertEquals(
                List.of("grant"), parser.complete(new String[] {"consent", "g"}, 18, false));
        assertEquals(List.of("1", "5", "10", "20"),
                parser.complete(new String[] {"history", ""}, 18, false));
        assertEquals(List.of(), parser.complete(new String[] {"help", ""}, 18, false));
        assertEquals(List.of(), parser.complete(new String[] {"clear", ""}, 18, true));
    }

    @Test
    void docsNumberCompletion() {
        assertEquals(List.of("1", "2", "3"), parser.complete(new String[] {"docs", ""}, 3, false));
        assertEquals(List.of("1", "10", "11", "12"),
                parser.complete(new String[] {"docs", "1"}, 12, false));
        assertTrue(parser.complete(new String[] {"docs", ""}, 18, false).contains("18"));
        assertEquals(List.of(), parser.complete(new String[] {"docs", ""}, 0, false));
        assertEquals(List.of(), parser.complete(new String[] {"docs", ""}, -1, false));
    }

    @Test
    void thirdArgNeverSuggestsNoncesOrFreeText() {
        assertEquals(List.of(), parser.complete(new String[] {"consent", "grant", ""}, 18, false));
        assertEquals(List.of(), parser.complete(new String[] {"persona", "reset", ""}, 18, false));
        assertEquals(List.of(), parser.complete(new String[] {"docs", "1", ""}, 18, false));
        assertEquals(List.of(), parser.complete(new String[] {"history", "5", ""}, 18, false));
    }
}
