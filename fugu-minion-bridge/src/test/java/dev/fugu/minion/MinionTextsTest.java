package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class MinionTextsTest {
    @Test
    void summary_oneKind() {
        assertEquals(
                "この10分でミニオンが オークの原木 を売って +12.00 ふぐコイン",
                MinionTexts.summary(10, "オークの原木", false, "12.00"));
    }

    @Test
    void summary_severalKinds() {
        assertEquals(
                "この10分でミニオンが オークの原木 などを売って +12.00 ふぐコイン",
                MinionTexts.summary(10, "オークの原木", true, "12.00"));
    }

    @Test
    void toggleAndStatus() {
        assertEquals(
                "ミニオンの自動売却をオンにしました。つないだチェストの中の売れる物は、自分で入れた物も売れます",
                MinionTexts.toggled(true));
        assertEquals("ミニオンの自動売却をオフにしました", MinionTexts.toggled(false));
        assertEquals("ミニオンの自動売却はオフです（今日 0.00 / 5000.00）", MinionTexts.status(false, "0.00", "5000.00"));
        assertEquals("ミニオンの自動売却はオンです（今日 1.00、上限なし）", MinionTexts.statusOpen(true, "1.00"));
        assertEquals("売れる荷物はありません", MinionTexts.nothing());
        assertEquals("今日の自動売却の上限です", MinionTexts.capped());
        assertEquals("設定の通貨スケールが不正なので売れません", MinionTexts.invalidScale());
    }
}
