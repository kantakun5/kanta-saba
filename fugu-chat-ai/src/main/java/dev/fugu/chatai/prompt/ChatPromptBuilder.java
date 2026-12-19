package dev.fugu.chatai.prompt;

import dev.fugu.chatai.ChatAiClient;
import dev.fugu.chatai.ChatAiConfig;
import dev.fugu.chatai.consent.ConsentPolicy;
import dev.fugu.chatai.data.PlayerDataSnapshot;
import dev.fugu.chatai.knowledge.KnowledgeDoc;
import dev.fugu.chatai.store.StoredMessage;
import java.util.List;

/**
 * Builds the message list (design section 4.5): fixed safety-first system text, then persona
 * (local verified route only), then the typed {@code <player_data>} projection and capped
 * {@code <knowledge>} excerpts, then permitted history and the question. Prompt text is never
 * a permission boundary; scope filtering re-applies the allow-list here as defense in depth.
 */
public final class ChatPromptBuilder {

    public static final int MAX_KNOWLEDGE_EXCERPT_CHARS = 1200;
    public static final int MAX_KNOWLEDGE_TOTAL_CHARS = 3600;
    public static final int MAX_KNOWLEDGE_DOCS = 3;

    /** Everything the builder may use; the service has already applied consent/route gates. */
    public record PromptInput(
            String question,
            String personaText,
            List<StoredMessage> recentHistory,
            List<StoredMessage> relatedHistory,
            PlayerDataSnapshot playerData,
            List<KnowledgeDoc> knowledgeDocs) {}

    private final ChatAiConfig config;

    public ChatPromptBuilder(ChatAiConfig config) {
        this.config = config == null ? ChatAiConfig.defaults() : config;
    }

    /** Builds system+history+question messages for the given scope. L2 implements. */
    public List<ChatAiClient.Message> build(PromptInput input, ConsentPolicy.Scope scope) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Renders the typed player-data block for a scope (external: approved categories only). */
    public String buildPlayerDataText(PlayerDataSnapshot snapshot, ConsentPolicy.Scope scope) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public ChatAiConfig config() {
        return config;
    }
}
