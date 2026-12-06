package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CraftFeedbackTest {
    @Test
    void tierForMapsRarityCorrectly() {
        assertEquals(CraftFeedback.FeedbackTier.NONE, CraftFeedback.tierFor(null));
        assertEquals(CraftFeedback.FeedbackTier.NONE, CraftFeedback.tierFor(Rarity.COMMON));
        assertEquals(CraftFeedback.FeedbackTier.NONE, CraftFeedback.tierFor(Rarity.UNCOMMON));
        assertEquals(CraftFeedback.FeedbackTier.RARE, CraftFeedback.tierFor(Rarity.RARE));
        assertEquals(CraftFeedback.FeedbackTier.EPIC, CraftFeedback.tierFor(Rarity.EPIC));
        assertEquals(CraftFeedback.FeedbackTier.LEGENDARY, CraftFeedback.tierFor(Rarity.LEGENDARY));
    }

    @Test
    void highestPicksHigherRaritySafely() {
        assertNull(CraftFeedback.highest(null, null));
        assertEquals(Rarity.RARE, CraftFeedback.highest(null, Rarity.RARE));
        assertEquals(Rarity.EPIC, CraftFeedback.highest(Rarity.EPIC, null));
        assertEquals(Rarity.LEGENDARY, CraftFeedback.highest(Rarity.RARE, Rarity.LEGENDARY));
        assertEquals(Rarity.EPIC, CraftFeedback.highest(Rarity.EPIC, Rarity.UNCOMMON));
        assertEquals(Rarity.COMMON, CraftFeedback.highest(Rarity.COMMON, Rarity.COMMON));
    }

    @Test
    void rerollRarityChatNoticeIsSentOnlyInFullMode() {
        assertTrue(CraftFeedback.shouldAnnounceRerollRarity(RerollMode.FULL));
        assertFalse(CraftFeedback.shouldAnnounceRerollRarity(RerollMode.KEEP_RARITY));
        assertFalse(CraftFeedback.shouldAnnounceRerollRarity(null));
    }
}
