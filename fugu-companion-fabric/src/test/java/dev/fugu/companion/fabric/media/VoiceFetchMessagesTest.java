package dev.fugu.companion.fabric.media;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class VoiceFetchMessagesTest {
    @Test
    void fetchValidationFailsBeforeNetwork() {
        assertEquals("BAD_GATEWAY", VoiceFetchClient.fetch(null, "x", "t", 10, 10).code());
        assertEquals("BAD_GATEWAY", VoiceFetchClient.fetch("ftp://example.invalid", "x", "t", 10, 10).code());
        assertEquals(
                "BAD_ASSET",
                VoiceFetchClient.fetch("http://127.0.0.1:8787", "not-a-uuid", "t", 10, 10).code());
        assertEquals(
                "NO_TOKEN",
                VoiceFetchClient.fetch(
                                "http://127.0.0.1:8787", "123e4567-e89b-12d3-a456-426614174000", " ", 10, 10)
                        .code());
        assertEquals(
                "NO_TOKEN",
                VoiceFetchClient.fetch(
                                "http://127.0.0.1:8787", "123e4567-e89b-12d3-a456-426614174000", "a\r\nb", 10, 10)
                        .code());
    }

    @Test
    void oggMagicCheck() {
        org.junit.jupiter.api.Assertions.assertTrue(VoiceFetchClient.isOgg(new byte[] {'O', 'g', 'g', 'S', 0}));
        org.junit.jupiter.api.Assertions.assertFalse(VoiceFetchClient.isOgg(new byte[] {'O', 'g'}));
        org.junit.jupiter.api.Assertions.assertFalse(VoiceFetchClient.isOgg(null));
        org.junit.jupiter.api.Assertions.assertFalse(VoiceFetchClient.isOgg(new byte[] {'{', '}', ' ', ' '}));
    }

    @Test
    void messagesMapExpiredAndUnknownWithoutLeakingCodes() {
        assertEquals("ボイスメッセージは期限切れです", VoiceMessages.playbackFailure("ASSET_EXPIRED"));
        assertEquals("不明なボイスメッセージです", VoiceMessages.playbackFailure("UNKNOWN_ASSET"));
        assertEquals("ボイスメッセージを再生できません", VoiceMessages.playbackFailure("BAD_OGG"));
        assertEquals("ボイスメッセージを再生できません", VoiceMessages.playbackFailure(null));
        assertEquals(
                "ボイスメッセージを再生できません（TOKEN_REPLAY）",
                VoiceMessages.playbackFailure("TOKEN_REPLAY"));
    }

    @Test
    void sendRejectionClassifierMatchesServerRejectionsOnly() {
        org.junit.jupiter.api.Assertions.assertTrue(
                VoiceMessages.isSendRejection("ボイス送信の間隔が短すぎます。しばらく待ってから再送してください"));
        org.junit.jupiter.api.Assertions.assertTrue(VoiceMessages.isSendRejection("ボイスメッセージは無効です"));
        org.junit.jupiter.api.Assertions.assertTrue(VoiceMessages.isSendRejection("ボイスを確認できません（IO）"));
        org.junit.jupiter.api.Assertions.assertTrue(VoiceMessages.isSendRejection("ボイスメッセージは期限切れです"));
        org.junit.jupiter.api.Assertions.assertTrue(VoiceMessages.isSendRejection("不明なボイスメッセージ"));
        org.junit.jupiter.api.Assertions.assertTrue(
                VoiceMessages.isSendRejection("このボイスメッセージの所有者ではありません"));
        org.junit.jupiter.api.Assertions.assertTrue(
                VoiceMessages.isSendRejection("ボイスメッセージが長すぎます（最大 30 秒）"));
        // Success / broadcast lines must never classify as rejections.
        org.junit.jupiter.api.Assertions.assertFalse(VoiceMessages.isSendRejection("ボイスメッセージを送信しました"));
        org.junit.jupiter.api.Assertions.assertFalse(
                VoiceMessages.isSendRejection("ボイスメッセージを MC に配信しました（Discord 投稿は失敗しました: IO）"));
        org.junit.jupiter.api.Assertions.assertFalse(VoiceMessages.isSendRejection("[ボイス] fugubot1 ▶ 0:02"));
        org.junit.jupiter.api.Assertions.assertFalse(VoiceMessages.isSendRejection(null));
        org.junit.jupiter.api.Assertions.assertFalse(VoiceMessages.isSendRejection(""));
    }

    @Test
    void sendMessagesAreJapanese() {
        assertEquals("ボイスメッセージを送信できませんでした", VoiceMessages.sendFailure(null));
        assertEquals("ボイスメッセージが長すぎます（30秒まで）", VoiceMessages.sendFailure("VOICE_TOO_LONG"));
        assertEquals(
                "ボイスメッセージを送信できませんでした（QUOTA）", VoiceMessages.sendFailure("QUOTA"));
    }
}
