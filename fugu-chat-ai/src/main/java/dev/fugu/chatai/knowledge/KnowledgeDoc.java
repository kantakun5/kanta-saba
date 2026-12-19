package dev.fugu.chatai.knowledge;

import java.util.List;
import java.util.Objects;

/** One bundled player guide ({@code docs/player/*.md} shipped as {@code knowledge/*.md}). */
public record KnowledgeDoc(int number, String fileName, String title, String body) {

    public KnowledgeDoc {
        Objects.requireNonNull(fileName, "fileName");
        title = title == null ? "" : title;
        body = body == null ? "" : body;
    }

    /** First {@code maxChars} of the body without splitting a surrogate pair. */
    public String excerpt(int maxChars) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Splits the body for chat display (each chunk prefixed by the caller with the guide tag). */
    public List<String> splitForChat(int maxCharsPerMessage) {
        throw new UnsupportedOperationException("L0 skeleton");
    }
}
