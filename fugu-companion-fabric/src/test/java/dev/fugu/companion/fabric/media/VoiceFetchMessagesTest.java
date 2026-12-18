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
    void sendMessagesAreJapanese() {
        assertEquals("ボイスメッセージを送信できませんでした", VoiceMessages.sendFailure(null));
        assertEquals("ボイスメッセージが長すぎます（30秒まで）", VoiceMessages.sendFailure("VOICE_TOO_LONG"));
        assertEquals(
                "ボイスメッセージを送信できませんでした（QUOTA）", VoiceMessages.sendFailure("QUOTA"));
    }
}
