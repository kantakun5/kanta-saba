package dev.fugu.chatai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class AnswerFormatterTest {

    private final AnswerFormatter formatter = new AnswerFormatter();

    /** Supplementary-plane character (grinning face) built without a raw literal. */
    private static final String EMOJI = new String(Character.toChars(0x1F600));

    @Test
    void emptyInputsYieldEmpty() {
        assertEquals("", formatter.format(null));
        assertEquals("", formatter.format(""));
        assertEquals("", formatter.format("   \n\t  "));
        assertEquals("", formatter.format("```java\n```"));
    }

    @Test
    void markdownInlineMarkersRemoved() {
        assertEquals("太字です", formatter.format("**太字**です"));
        assertEquals("斜体です", formatter.format("*斜体*です"));
        assertEquals("下線太字", formatter.format("__下線太字__"));
        assertEquals("コード", formatter.format("`コード`"));
        assertEquals("取消線", formatter.format("~~取消線~~"));
        assertEquals("詳細 はこちら", formatter.format("[詳細](https://example.invalid/x) はこちら"));
        assertEquals("代替テキスト", formatter.format("![代替テキスト](https://example.invalid/img.png)"));
        assertEquals("https://example.invalid/a", formatter.format("<https://example.invalid/a>"));
        // Snake-case identifiers must survive underscore-italic handling.
        assertEquals("max_completion_tokens は指定です", formatter.format("max_completion_tokens は指定です"));
    }

    @Test
    void lineStartConversions() {
        assertEquals("見出し", formatter.format("## 見出し"));
        assertEquals("引用", formatter.format("> 引用"));
        assertEquals("・りんご\n・みかん", formatter.format("- りんご\n* みかん"));
        assertEquals("・卵", formatter.format("+ 卵"));
        assertEquals("1. 材料", formatter.format("1. 材料"));
        assertEquals("before\nafter", formatter.format("before\n---\nafter"));
        assertEquals("before\nafter", formatter.format("before\n***\nafter"));
    }

    @Test
    void codeFencesKeepInnerTextAsPlainLines() {
        String raw = "結果:\n```java\nSystem.out.println(1);\n```\n以上";
        assertEquals("結果:\nSystem.out.println(1);\n以上", formatter.format(raw));
    }

    @Test
    void lineEndingsAndControlCharactersNormalized() {
        assertEquals("a\nb\nc", formatter.format("a\r\nb\rc"));
        assertEquals("a b", formatter.format("a\tb"));
        assertEquals("ab", formatter.format("a" + (char) 1 + "b"));
    }

    @Test
    void blankLineRunsTrimmedAndCollapsed() {
        // Implementation contract: leading/trailing empty lines are dropped and
        // runs of 3+ empty lines collapse to 2 empty lines.
        assertEquals("a\n\n\nb", formatter.format("\n\na\n\n\n\nb\n\n"));
    }

    @Test
    void lineLimitTruncatesTo25ByDefault() {
        StringBuilder raw = new StringBuilder();
        for (int i = 1; i <= 30; i++) {
            if (i > 1) {
                raw.append('\n');
            }
            raw.append("行").append(i);
        }
        String out = formatter.format(raw.toString());
        String[] lines = out.split("\n");
        assertEquals(25, lines.length);
        assertEquals("行1", lines[0]);
        assertEquals("行25", lines[24]);
    }

    @Test
    void charLimitTruncatesTo1200ByDefault() {
        String out = formatter.format("あ".repeat(2000));
        assertEquals(1200, out.length());
        assertEquals("あ".repeat(1200), out);
    }

    @Test
    void truncationNeverSplitsSurrogatePair() {
        AnswerFormatter small = new AnswerFormatter(new ChatAiConfig.Answer(10, 25));
        // 9 BMP chars + one supplementary char (2 UTF-16 units) straddles the limit.
        String raw = "a".repeat(9) + EMOJI + "b";
        String out = small.format(raw);
        assertEquals("a".repeat(9), out);
        assertNoLoneSurrogates(out);

        AnswerFormatter exact = new AnswerFormatter(new ChatAiConfig.Answer(11, 25));
        String out2 = exact.format(raw);
        assertEquals("a".repeat(9) + EMOJI, out2);
        assertEquals(11, out2.length());
        assertNoLoneSurrogates(out2);
    }

    @Test
    void customLimitsApply() {
        AnswerFormatter small = new AnswerFormatter(new ChatAiConfig.Answer(5, 2));
        assertEquals(5, small.limits().maxChars());
        assertEquals(2, small.limits().maxLines());
        assertEquals("ab\ncd", small.format("ab\ncd\nef"));
        assertEquals("abcde", small.format("abcdefgh"));
    }

    @Test
    void dateLikeAndMathTextSurviveCleanup() {
        assertEquals("答えは 2 * 3 = 6 です", formatter.format("答えは 2 * 3 = 6 です"));
        assertEquals("02:00 にリセット", formatter.format("02:00 にリセット"));
    }

    private static void assertNoLoneSurrogates(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) {
                assertTrue(
                        i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1)),
                        "high surrogate must be followed by a low surrogate");
                i++; // consume the low half of a well-formed pair
            } else {
                assertFalse(Character.isLowSurrogate(c), "lone low surrogate");
            }
        }
    }
}
