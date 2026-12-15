package dev.fugu.map.whisper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Regression for the slot-2 live bug: {@code /w @a …} used to die in Brigadier's
 * {@code word()} parser ("Expected whitespace to end one argument") before the service could
 * return its Japanese selector-rejection message. The command now takes one greedyString and
 * splits it with {@link WhisperCommandRegistrar#parseWhisperArgs(String)}.
 */
class WhisperCommandRegistrarTest {

    @Test
    void parseSplitsTargetAndMessageOnFirstToken() {
        WhisperCommandRegistrar.WhisperArgs args =
                WhisperCommandRegistrar.parseWhisperArgs("Bob hello world");
        assertEquals("Bob", args.target());
        assertEquals("hello world", args.message());
    }

    @Test
    void parseHandlesSelectorTargetAsPlainFirstToken() {
        WhisperCommandRegistrar.WhisperArgs args =
                WhisperCommandRegistrar.parseWhisperArgs("@a セレクタテスト");
        assertEquals("@a", args.target());
        assertEquals("セレクタテスト", args.message());
    }

    @Test
    void parsedSelectorReachesServiceSelectorRejection() {
        // End-to-end (parse -> service) without Brigadier: the exact live-test input must
        // produce SELECTOR_REJECTED, which report() renders in Japanese.
        WhisperCommandRegistrar.WhisperArgs args =
                WhisperCommandRegistrar.parseWhisperArgs("@a セレクタテスト");
        UnifiedWhisperService service = new UnifiedWhisperService(null, null, null, null);
        UnifiedWhisperService.WhisperResult result = service.whisper(
                UUID.randomUUID(), "Tester", args.target(), args.message(), 1_000L);
        assertEquals(UnifiedWhisperService.Status.SELECTOR_REJECTED, result.status());
    }

    @Test
    void parseTargetOnlyYieldsEmptyMessage() {
        assertEquals(new WhisperCommandRegistrar.WhisperArgs("Bob", ""),
                WhisperCommandRegistrar.parseWhisperArgs("Bob"));
        assertEquals(new WhisperCommandRegistrar.WhisperArgs("Bob", ""),
                WhisperCommandRegistrar.parseWhisperArgs("Bob   "));
        assertEquals(new WhisperCommandRegistrar.WhisperArgs("@a", ""),
                WhisperCommandRegistrar.parseWhisperArgs("@a"));
    }

    @Test
    void parseBlankOrNullYieldsEmptyTargetAndMessage() {
        WhisperCommandRegistrar.WhisperArgs empty = new WhisperCommandRegistrar.WhisperArgs("", "");
        assertEquals(empty, WhisperCommandRegistrar.parseWhisperArgs(null));
        assertEquals(empty, WhisperCommandRegistrar.parseWhisperArgs(""));
        assertEquals(empty, WhisperCommandRegistrar.parseWhisperArgs("   "));
        assertEquals(empty, WhisperCommandRegistrar.parseWhisperArgs("\t \n"));
    }

    @Test
    void parseTrimsLeadingAndTrailingWhitespaceButPreservesInternal() {
        assertEquals(new WhisperCommandRegistrar.WhisperArgs("Bob", "hello  world"),
                WhisperCommandRegistrar.parseWhisperArgs("  Bob   hello  world  "));
        assertEquals(new WhisperCommandRegistrar.WhisperArgs("Bob", "hello world"),
                WhisperCommandRegistrar.parseWhisperArgs("\tBob\thello world\t"));
        assertEquals(new WhisperCommandRegistrar.WhisperArgs("@p", "x"),
                WhisperCommandRegistrar.parseWhisperArgs(" @p x "));
    }

    @Test
    void parseRecordNormalizesNulls() {
        assertEquals(new WhisperCommandRegistrar.WhisperArgs("", ""),
                new WhisperCommandRegistrar.WhisperArgs(null, null));
    }

    @Test
    void targetSuggestionsOnlyWhileTypingFirstToken() {
        assertTrue(WhisperCommandRegistrar.shouldSuggestTarget(""));
        assertTrue(WhisperCommandRegistrar.shouldSuggestTarget("Bo"));
        assertTrue(WhisperCommandRegistrar.shouldSuggestTarget("@"));
        assertFalse(WhisperCommandRegistrar.shouldSuggestTarget("Bob "));
        assertFalse(WhisperCommandRegistrar.shouldSuggestTarget("Bob hi"));
        assertFalse(WhisperCommandRegistrar.shouldSuggestTarget(" Bob"));
        assertFalse(WhisperCommandRegistrar.shouldSuggestTarget(null));
    }
}
