package dev.fugu.core.reward;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class OnlineBonusCoreTest {
    @Test
    void upgradeCapsFollowD056() {
        assertEquals(0, OnlineBonusCore.upgradeTier(0));
        assertEquals(1, OnlineBonusCore.upgradeTier(OnlineBonusCore.MS_PER_UPGRADE));
        assertEquals(4, OnlineBonusCore.upgradeTier(OnlineBonusCore.MS_PER_UPGRADE * 99));
        assertEquals(8, OnlineBonusCore.cap15(0));
        assertEquals(4, OnlineBonusCore.cap60(0));
        assertEquals(16, OnlineBonusCore.cap15(4));
        assertEquals(8, OnlineBonusCore.cap60(4));
        assertEquals(10, OnlineBonusCore.cap15(1));
        assertEquals(5, OnlineBonusCore.cap60(1));
    }
}
