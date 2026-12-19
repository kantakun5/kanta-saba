package dev.fugu.chatai.knowledge;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Japanese-friendly bigram search over knowledge docs (design section 4.7): symbol/space
 * removed 2-grams plus 1-gram support, title and heading hits weighted higher.
 *
 * <p>Normalization lowercases and keeps only letter/digit code points, so punctuation and
 * whitespace in the query and the documents do not affect matching. Scores are deterministic:
 * distinct query bigrams found in each field, weighted title &times;5, headings &times;3,
 * body &times;1, plus a fixed bonus when the whole normalized query appears in the title.
 * Ties break by ascending document number.
 */
public final class KnowledgeSearch {

    public record ScoredDoc(KnowledgeDoc doc, double score) {}

    private static final double TITLE_WEIGHT = 5.0;
    private static final double HEADING_WEIGHT = 3.0;
    private static final double BODY_WEIGHT = 1.0;
    private static final double TITLE_CONTAINS_BONUS = 10.0;

    public KnowledgeSearch() {}

    public List<ScoredDoc> search(List<KnowledgeDoc> docs, String query, int limit) {
        return searchDocs(docs, query, limit);
    }

    public static List<ScoredDoc> searchDocs(List<KnowledgeDoc> docs, String query, int limit) {
        if (docs == null || docs.isEmpty() || limit <= 0) {
            return List.of();
        }
        String normalizedQuery = normalize(query);
        if (normalizedQuery.isEmpty()) {
            return List.of();
        }
        int[] queryCodePoints = normalizedQuery.codePoints().toArray();
        Set<String> queryBigrams = bigrams(queryCodePoints);

        List<ScoredDoc> scored = new ArrayList<>();
        for (KnowledgeDoc doc : docs) {
            if (doc == null) {
                continue;
            }
            String normalizedTitle = normalize(doc.title());
            String normalizedHeadings = normalize(headingsText(doc.body()));
            String normalizedBody = normalize(doc.body());
            double score =
                    TITLE_WEIGHT * fieldScore(normalizedTitle, queryCodePoints, queryBigrams)
                            + HEADING_WEIGHT
                                    * fieldScore(normalizedHeadings, queryCodePoints, queryBigrams)
                            + BODY_WEIGHT * fieldScore(normalizedBody, queryCodePoints, queryBigrams);
            if (queryCodePoints.length >= 2 && normalizedTitle.contains(normalizedQuery)) {
                score += TITLE_CONTAINS_BONUS;
            }
            if (score > 0) {
                scored.add(new ScoredDoc(doc, score));
            }
        }
        scored.sort(
                (a, b) -> {
                    int byScore = Double.compare(b.score(), a.score());
                    return byScore != 0 ? byScore : Integer.compare(a.doc().number(), b.doc().number());
                });
        return List.copyOf(scored.subList(0, Math.min(limit, scored.size())));
    }

    /**
     * Bigram overlap between arbitrary text and a query (distinct query bigrams present in the
     * text; for one-code-point queries, occurrences of that code point). Used for history
     * related-message selection as well as knowledge scoring.
     */
    public static double scoreText(String text, String query) {
        String normalizedText = normalize(text);
        String normalizedQuery = normalize(query);
        if (normalizedText.isEmpty() || normalizedQuery.isEmpty()) {
            return 0.0;
        }
        int[] queryCodePoints = normalizedQuery.codePoints().toArray();
        return fieldScore(normalizedText, queryCodePoints, bigrams(queryCodePoints));
    }

    private static double fieldScore(
            String normalizedField, int[] queryCodePoints, Set<String> queryBigrams) {
        if (normalizedField.isEmpty()) {
            return 0.0;
        }
        int[] fieldCodePoints = normalizedField.codePoints().toArray();
        if (queryCodePoints.length == 1) {
            int target = queryCodePoints[0];
            double occurrences = 0.0;
            for (int codePoint : fieldCodePoints) {
                if (codePoint == target) {
                    occurrences++;
                }
            }
            return occurrences;
        }
        Set<String> fieldBigrams = bigrams(fieldCodePoints);
        double matched = 0.0;
        for (String bigram : queryBigrams) {
            if (fieldBigrams.contains(bigram)) {
                matched++;
            }
        }
        return matched;
    }

    static String normalize(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder normalized = new StringBuilder(value.length());
        String lowered = value.toLowerCase(Locale.ROOT);
        lowered.codePoints()
                .filter(Character::isLetterOrDigit)
                .forEach(normalized::appendCodePoint);
        return normalized.toString();
    }

    private static Set<String> bigrams(int[] codePoints) {
        Set<String> result = new LinkedHashSet<>();
        for (int i = 0; i + 1 < codePoints.length; i++) {
            result.add(new String(new int[] {codePoints[i], codePoints[i + 1]}, 0, 2));
        }
        return result;
    }

    private static String headingsText(String body) {
        if (body == null || body.isEmpty()) {
            return "";
        }
        StringBuilder headings = new StringBuilder();
        for (String line : body.split("\n", -1)) {
            String trimmed = line.stripLeading();
            if (trimmed.startsWith("#")) {
                headings.append(trimmed).append('\n');
            }
        }
        return headings.toString();
    }
}
