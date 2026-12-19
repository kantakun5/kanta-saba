package dev.fugu.chatai.knowledge;

import dev.fugu.chatai.ChatAiConfig;
import java.io.InputStream;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * Knowledge database facade (design section 4.7, additional-design section 6): bundled
 * {@code knowledge/*.md} by default; an external directory is used only with explicit
 * permission plus a separately version-pinned manifest fingerprint, size/link checks, and
 * fallback to the bundled snapshot (or empty) on any mismatch.
 */
public final class KnowledgeBase {

    public static final long MAX_TOTAL_BYTES = 1_048_576L;
    public static final long MAX_SINGLE_FILE_BYTES = 262_144L;

    private final ChatAiConfig.Knowledge knowledgeConfig;

    public KnowledgeBase(ChatAiConfig.Knowledge knowledgeConfig) {
        this.knowledgeConfig =
                knowledgeConfig == null ? ChatAiConfig.defaults().knowledge() : knowledgeConfig;
    }

    /**
     * (Re)loads the adopted snapshot. {@code bundledResourceOpener} resolves jar resources by
     * path (for example {@code knowledge/01-basics.md}); L2 implements manifest verification.
     */
    public void reload(Function<String, InputStream> bundledResourceOpener) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** All adopted docs in file-name order; numbering starts at 1. */
    public List<KnowledgeDoc> docs() {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public Optional<KnowledgeDoc> byNumber(int number) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Top hits for {@code /ai docs <keyword>} and prompt injection (at most {@code limit}). */
    public List<KnowledgeDoc> search(String query, int limit) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public int size() {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Adopted version/count summary safe for {@code /ai status}; never contains doc content. */
    public String adoptedVersion() {
        return "";
    }

    public ChatAiConfig.Knowledge knowledgeConfig() {
        return knowledgeConfig;
    }
}
