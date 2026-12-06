package dev.fugu.paper.notice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Join hints and MAINTENANCE wording (B-134). */
class JoinNoticesTest {
    @Test
    void mailboxNoticeOnlyWhenPending() {
        assertNull(JoinNotices.mailboxNotice(0));
        assertNull(JoinNotices.mailboxNotice(-1));
        assertEquals("未受取の郵便が 3 件あります。/fugu claim で受け取れます。", JoinNotices.mailboxNotice(3));
    }

    @Test
    void companionIsDetectedFromChannels() {
        assertFalse(JoinNotices.hasCompanionChannels(List.of()));
        assertFalse(JoinNotices.hasCompanionChannels(List.of("minecraft:brand")));
        assertTrue(JoinNotices.hasCompanionChannels(List.of("fugu:notice_s2c")));
        assertTrue(JoinNotices.hasCompanionChannels(List.of("FUGU:HELLO_C2S")));
        assertFalse(JoinNotices.hasCompanionChannels(null));
    }

    @Test
    void vanillaHintExplainsBothModesAndTheInstallLink() {
        assertTrue(JoinNotices.VANILLA_HINT.contains("バニラでも"));
        assertTrue(JoinNotices.VANILLA_HINT.contains("ショップ"));
        assertTrue(JoinNotices.VANILLA_HINT.contains("ガチャ"));
        assertTrue(JoinNotices.VANILLA_HINT.contains("レイド"));
        assertTrue(JoinNotices.VANILLA_HINT.contains("Companion"));
        assertTrue(JoinNotices.VANILLA_HINT.contains("https://www.knt5.com/fugu#install"));
    }

    @Test
    void maintenanceMessageIsJapaneseOnly() {
        assertEquals(
                "現在サーバーはメンテナンス中です。しばらく待ってから再度お試しください。",
                JoinNotices.MAINTENANCE);
        assertFalse(JoinNotices.MAINTENANCE.contains("MAINTENANCE"));
    }
}
