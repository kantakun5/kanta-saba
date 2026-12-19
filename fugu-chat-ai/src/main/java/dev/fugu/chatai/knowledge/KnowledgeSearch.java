package dev.fugu.chatai.knowledge;

import java.util.List;

/**
 * Japanese-friendly bigram search over knowledge docs (design section 4.7): symbol/space
 * removed 2-grams plus 1-gram support, title and heading hits weighted higher.
 */
public final class KnowledgeSearch {

    public record ScoredDoc(KnowledgeDoc doc, double score) {}

    public KnowledgeSearch() {}

    public List<ScoredDoc> search(List<KnowledgeDoc> docs, String query, int limit) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public static List<ScoredDoc> searchDocs(List<KnowledgeDoc> docs, String query, int limit) {
        throw new UnsupportedOperationException("L0 skeleton");
    }
}
