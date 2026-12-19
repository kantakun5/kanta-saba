package dev.fugu.companion.fabric.client.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.fabric.client.gacha.GachaNetworking.SendResult;
import org.junit.jupiter.api.Test;

/**
 * B-279 B-6 / C-03: {@link SendResult} is pure logic (success check + Japanese failure
 * wording for the notice strip), so it is pinned here without any Minecraft runtime state.
 * The screen sounds only on {@code isOk()} and shows {@code noticeJa()} otherwise.
 */
class GachaSendResultTest {

    @Test
    void okIsTheOnlySuccessAndHasNoNotice() {
        assertTrue(SendResult.OK.isOk());
        assertEquals("", SendResult.OK.noticeJa());
    }

    @Test
    void everyFailureIsNotOkWithItsJapaneseNotice() {
        assertFalse(SendResult.NOT_ACTIONABLE.isOk());
        assertEquals("応答待ちです", SendResult.NOT_ACTIONABLE.noticeJa());

        assertFalse(SendResult.LOCKED.isOk());
        assertEquals("応答待ちです（処理中）", SendResult.LOCKED.noticeJa());

        assertFalse(SendResult.INVALID.isOk());
        assertEquals("操作できません", SendResult.INVALID.noticeJa());

        assertFalse(SendResult.ERROR.isOk());
        assertEquals("送信に失敗しました", SendResult.ERROR.noticeJa());
    }

    @Test
    void sendResultEnumHasExactlyFiveValues() {
        assertEquals(5, SendResult.values().length);
    }
}
