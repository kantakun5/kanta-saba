package dev.fugu.lounge.chinchiro;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ChinchiroHandTest {

    @Test
    void evaluatesAllRanksAccurately() {
        ChinchiroHand pinzoro = ChinchiroHand.evaluate(1, 1, 1, false);
        assertEquals(ChinchiroRank.PINZORO, pinzoro.rank());
        assertEquals(5, pinzoro.rank().winMultiplier());

        ChinchiroHand arashi6 = ChinchiroHand.evaluate(6, 6, 6, false);
        ChinchiroHand arashi2 = ChinchiroHand.evaluate(2, 2, 2, false);
        assertEquals(ChinchiroRank.ARASHI, arashi6.rank());
        assertTrue(pinzoro.compareTo(arashi6) > 0);
        assertTrue(arashi6.compareTo(arashi2) > 0);

        ChinchiroHand shigoro = ChinchiroHand.evaluate(5, 4, 6, false);
        assertEquals(ChinchiroRank.SHIGORO, shigoro.rank());
        assertTrue(arashi2.compareTo(shigoro) > 0);

        ChinchiroHand eye6 = ChinchiroHand.evaluate(3, 6, 3, false);
        ChinchiroHand eye1 = ChinchiroHand.evaluate(5, 1, 5, false);
        assertEquals(ChinchiroRank.NORMAL, eye6.rank());
        assertEquals(6, eye6.eyeValue());
        assertEquals(1, eye1.eyeValue());
        assertTrue(shigoro.compareTo(eye6) > 0);
        assertTrue(eye6.compareTo(eye1) > 0);

        ChinchiroHand menashi = ChinchiroHand.evaluate(1, 4, 6, false);
        assertEquals(ChinchiroRank.MENASHI, menashi.rank());
        assertTrue(eye1.compareTo(menashi) > 0);

        ChinchiroHand shonben = ChinchiroHand.evaluate(1, 1, 1, true);
        assertEquals(ChinchiroRank.SHONBEN, shonben.rank());
        assertTrue(menashi.compareTo(shonben) > 0);

        ChinchiroHand hifumi = ChinchiroHand.evaluate(3, 1, 2, false);
        assertEquals(ChinchiroRank.HIFUMI, hifumi.rank());
        assertTrue(shonben.compareTo(hifumi) > 0);
    }

    @Test
    void settlementMultipliersFollowMaxOfWinAndHifumiPenalty() {
        ChinchiroHand pinzoro = ChinchiroHand.evaluate(1, 1, 1, false);
        ChinchiroHand arashi = ChinchiroHand.evaluate(4, 4, 4, false);
        ChinchiroHand shigoro = ChinchiroHand.evaluate(4, 5, 6, false);
        ChinchiroHand eye5 = ChinchiroHand.evaluate(2, 5, 2, false);
        ChinchiroHand eye3 = ChinchiroHand.evaluate(6, 3, 6, false);
        ChinchiroHand hifumi = ChinchiroHand.evaluate(1, 2, 3, false);

        assertEquals(5, pinzoro.settlementMultiplierAgainst(hifumi));
        assertEquals(3, arashi.settlementMultiplierAgainst(hifumi));
        assertEquals(2, shigoro.settlementMultiplierAgainst(eye3));
        assertEquals(2, eye3.settlementMultiplierAgainst(hifumi));
        assertEquals(1, eye5.settlementMultiplierAgainst(eye3));
        assertEquals(0, eye5.settlementMultiplierAgainst(ChinchiroHand.evaluate(4, 5, 4, false)));
        assertEquals(0, hifumi.settlementMultiplierAgainst(ChinchiroHand.evaluate(2, 3, 1, false)));
    }
}
