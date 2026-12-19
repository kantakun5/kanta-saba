package dev.fugu.chatai.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class KnowledgeSearchTest {

    private static KnowledgeDoc doc(int number, String title, String body) {
        return new KnowledgeDoc(number, "doc-" + number + ".md", title, body);
    }

    @Test
    void bigramSearchPrefersTitleMatch() {
        KnowledgeDoc bodyOnly = doc(1, "案内", "生活職ガイドの本文です。生活職ガイドについて書かれています。");
        KnowledgeDoc titleHit = doc(2, "生活職ガイド", "概要だけです。");
        var results = KnowledgeSearch.searchDocs(List.of(bodyOnly, titleHit), "生活職ガイド", 5);
        assertEquals(2, results.size());
        assertEquals(2, results.get(0).doc().number());
    }

    @Test
    void zeroHitsReturnEmpty() {
        var results =
                KnowledgeSearch.searchDocs(List.of(doc(1, "案内", "本文です。")), "存在しない語句qqqq", 5);
        assertTrue(results.isEmpty());
    }

    @Test
    void limitAndTieBreakByNumber() {
        KnowledgeDoc a = doc(3, "釣り", "釣りの大会です。");
        KnowledgeDoc b = doc(1, "釣り", "釣りの大会です。");
        KnowledgeDoc c = doc(2, "釣り", "釣りの大会です。");
        var limited = KnowledgeSearch.searchDocs(List.of(a, b, c), "釣り大会", 2);
        assertEquals(2, limited.size());
        assertEquals(1, limited.get(0).doc().number());
        assertEquals(2, limited.get(1).doc().number());
    }

    @Test
    void singleCharacterQueryUsesUnigram() {
        var results = KnowledgeSearch.searchDocs(List.of(doc(1, "案内", "釣り場へ行く")), "釣", 5);
        assertEquals(1, results.size());
    }

    @Test
    void symbolsAndWhitespaceAreIgnored() {
        var results =
                KnowledgeSearch.searchDocs(List.of(doc(1, "案内", "釣り大会に参加")), "釣り！ 大会", 5);
        assertEquals(1, results.size());
        assertTrue(KnowledgeSearch.searchDocs(List.of(doc(1, "案内", "本文")), " ", 5).isEmpty());
        assertTrue(KnowledgeSearch.searchDocs(List.of(), "釣り", 5).isEmpty());
        assertTrue(KnowledgeSearch.searchDocs(List.of(doc(1, "案内", "釣り")), "釣り", 0).isEmpty());
    }

    @Test
    void headingHitsOutrankPlainBodyHits() {
        KnowledgeDoc plain = doc(1, "案内", "ハンターの説明を本文に書く。");
        KnowledgeDoc heading = doc(2, "案内", "# ハンター\nジョブの説明です。");
        var results = KnowledgeSearch.searchDocs(List.of(plain, heading), "ハンター", 5);
        assertEquals(2, results.get(0).doc().number());
    }

    @Test
    void scoreTextMatchesBigramsOnly() {
        assertTrue(KnowledgeSearch.scoreText("今日は釣り日和です", "釣り") > 0);
        assertEquals(0.0, KnowledgeSearch.scoreText("天気の話です", "釣り"));
        assertEquals(0.0, KnowledgeSearch.scoreText("", "釣り"));
        assertEquals(0.0, KnowledgeSearch.scoreText("釣り", ""));
    }

    @Test
    void docExcerptAndSplitRespectSurrogatesAndLimits() {
        KnowledgeDoc d = doc(1, "題", "あ".repeat(10) + "𐀀" + "い".repeat(10));
        assertEquals(10, d.excerpt(10).length());
        // A limit landing between the surrogate halves must back off, not split them.
        assertEquals(10, d.excerpt(11).length());
        KnowledgeDoc longDoc = doc(2, "題", "行\n".repeat(40));
        var chunks = longDoc.splitForChat(1500);
        assertEquals(1, chunks.size());
        var small = doc(3, "題", "あ".repeat(100)).splitForChat(30);
        assertTrue(small.stream().allMatch(c -> c.length() <= 30));
        assertEquals(4, small.size());
        assertEquals(List.of(""), doc(4, "題", "").splitForChat(1500));
    }

    @Test
    void splitForChatRejectsLimitsBelowTwoAndProgressesOnSurrogates() {
        KnowledgeDoc pairs = doc(1, "題", "𐀀𐀀𐀀");
        assertThrows(IllegalArgumentException.class, () -> pairs.splitForChat(1));
        assertThrows(IllegalArgumentException.class, () -> pairs.splitForChat(0));
        assertThrows(IllegalArgumentException.class, () -> pairs.splitForChat(-3));
        // Each 2-unit chunk is exactly one surrogate pair; the split always progresses.
        var byTwo = pairs.splitForChat(2);
        assertEquals(3, byTwo.size());
        assertTrue(byTwo.stream().allMatch(c -> c.length() == 2));
        assertEquals(3, pairs.splitForChat(3).size());
    }
}
