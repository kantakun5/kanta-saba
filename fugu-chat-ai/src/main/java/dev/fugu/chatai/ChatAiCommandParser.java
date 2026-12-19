package dev.fugu.chatai;

import java.util.List;

/**
 * Pure parser for {@code /ai} and {@code /a} arguments (reserved words:
 * {@code help/docs/persona/clear/consent/history/status/reload}).
 *
 * <p>Consent revocation is parsed here but never gated by use permission in the service layer:
 * the player identity alone authorizes {@code consent revoke}.
 */
public final class ChatAiCommandParser {

    public enum Kind {
        HELP,
        QUESTION,
        DOCS,
        PERSONA_SHOW,
        PERSONA_RESET,
        PERSONA_SET,
        CLEAR,
        CONSENT_SHOW,
        CONSENT_GRANT,
        CONSENT_DENY,
        CONSENT_REVOKE,
        HISTORY,
        STATUS,
        RELOAD,
        UNKNOWN
    }

    /**
     * @param kind parsed intent
     * @param text question text, persona text or docs keyword, depending on {@code kind}
     * @param argument docs argument, consent nonce, or empty string
     * @param historyCount requested history turns ({@code 0} when not applicable)
     */
    public record ParsedCommand(Kind kind, String text, String argument, int historyCount) {

        public ParsedCommand {
            kind = kind == null ? Kind.UNKNOWN : kind;
            text = text == null ? "" : text;
            argument = argument == null ? "" : argument;
        }

        public static ParsedCommand of(Kind kind) {
            return new ParsedCommand(kind, "", "", 0);
        }
    }

    public ChatAiCommandParser() {}

    /** Parses raw command args. L1 implements the exact reserved-word and boundary rules. */
    public ParsedCommand parse(String[] args) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public static boolean isReservedWord(String firstArg) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /**
     * Tab completion candidates. First argument: reserved words (admin-only words only when
     * {@code admin}). Second argument: {@code persona reset}, consent verbs, docs numbers
     * {@code 1..docsCount}, or history counts.
     */
    public List<String> complete(String[] args, int docsCount, boolean admin) {
        throw new UnsupportedOperationException("L0 skeleton");
    }
}
