package dev.fugu.chatai;

/**
 * Turns a raw model answer into executable-nothing plain text for the asking player only:
 * Markdown decoration removed, bullets normalized, capped at the configured character/line
 * limits without splitting surrogate pairs. No click/hover/link events are ever attached
 * here; chat rendering belongs to the service/notifier layer.
 */
public final class AnswerFormatter {

    private final ChatAiConfig.Answer answer;

    public AnswerFormatter() {
        this(ChatAiConfig.defaults().answer());
    }

    public AnswerFormatter(ChatAiConfig.Answer answer) {
        this.answer = answer == null ? ChatAiConfig.defaults().answer() : answer;
    }

    /** Formats one answer. Empty/blank input yields an empty string. L1 implements. */
    public String format(String raw) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public ChatAiConfig.Answer limits() {
        return answer;
    }
}
