package dev.fugu.chatai;

import java.util.List;
import java.util.Optional;

/**
 * Minimal hand-written JSON helpers for the chat-completions payload (the module deliberately
 * has no JSON library dependency). Parsers must fail closed on malformed input and must never
 * echo secrets or bodies into logs.
 */
public final class ChatJson {

    public ChatJson() {}

    /** Builds the non-streaming request body including every message in the token accounting. */
    public String chatCompletionsBody(
            String model,
            List<ChatAiClient.Message> messages,
            int maxCompletionTokens,
            double temperature,
            String reasoningEffort) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Extracts {@code choices[0].message.content}; empty when absent or malformed. */
    public Optional<String> extractContent(String responseBody) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Extracts {@code usage}; empty when absent or malformed (billing then stays UNKNOWN). */
    public Optional<ChatAiClient.Usage> extractUsage(String responseBody) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public static String escape(String value) {
        throw new UnsupportedOperationException("L0 skeleton");
    }
}
