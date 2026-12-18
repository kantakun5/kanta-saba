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
    void confirmScanCountUsesNewestFirstAnchor() {
        // History is newest-first: entries before the anchor arrived after sending.
        org.junit.jupiter.api.Assertions.assertEquals(0, VoiceMessages.confirmScanCount(0, -1));
        org.junit.jupiter.api.Assertions.assertEquals(0, VoiceMessages.confirmScanCount(0, 3));
        org.junit.jupiter.api.Assertions.assertEquals(2, VoiceMessages.confirmScanCount(5, 2));
        org.junit.jupiter.api.Assertions.assertEquals(5, VoiceMessages.confirmScanCount(5, 9));
        // Anchor absent (empty at send / trimmed / cleared): scan everything.
        org.junit.jupiter.api.Assertions.assertEquals(5, VoiceMessages.confirmScanCount(5, -1));
        org.junit.jupiter.api.Assertions.assertEquals(5, VoiceMessages.confirmScanCount(5, -99));
    }

    @Test
    void confirmScanFindsNewOwnLineAndIgnoresOldLines() {
        String asset = "123e4567-e89b-12d3-a456-426614174000";
        String other = "123e4567-e89b-12d3-a456-426614174001";
        var ownNew = new VoiceMessages.ConfirmEntry("[ボイス] fugubot1 ▶ 0:02", "media voice show " + asset);
        var ownOld = new VoiceMessages.ConfirmEntry("[ボイス] fugubot1 ▶ 0:02", "media voice show " + asset);
        var otherNew = new VoiceMessages.ConfirmEntry("[ボイス] someone ▶ 0:05", "media voice show " + other);
        var plain = new VoiceMessages.ConfirmEntry("hello", null);
        // Newest-first: [new own line, plain, ANCHOR(old own line behind it), ...]
        java.util.List<VoiceMessages.ConfirmEntry> history = java.util.List.of(ownNew, plain, ownOld);
        org.junit.jupiter.api.Assertions.assertTrue(
                VoiceMessages.scanConfirm(history, VoiceMessages.confirmScanCount(history.size(), 2), asset)
                        .confirmed());
        // Only the OLD own line exists (behind the anchor): must not confirm this send.
        java.util.List<VoiceMessages.ConfirmEntry> oldOnly = java.util.List.of(plain, ownOld);
        org.junit.jupiter.api.Assertions.assertFalse(
                VoiceMessages.scanConfirm(oldOnly, VoiceMessages.confirmScanCount(oldOnly.size(), 1), asset)
                        .confirmed());
        // Anchor trimmed away (-1): fallback scans all, assetId-exact own line confirms.
        org.junit.jupiter.api.Assertions.assertTrue(
                VoiceMessages.scanConfirm(oldOnly, VoiceMessages.confirmScanCount(oldOnly.size(), -1), asset)
                        .confirmed());
        // Newest-first with a different asset must not confirm ours.
        java.util.List<VoiceMessages.ConfirmEntry> mismatch = java.util.List.of(otherNew, plain);
        org.junit.jupiter.api.Assertions.assertFalse(
                VoiceMessages.scanConfirm(mismatch, VoiceMessages.confirmScanCount(mismatch.size(), -1), asset)
                        .confirmed());
        org.junit.jupiter.api.Assertions.assertTrue(
                VoiceMessages.isOwnConfirmLine(ownNew.text(), ownNew.runCommand(), asset));
        org.junit.jupiter.api.Assertions.assertFalse(
                VoiceMessages.isOwnConfirmLine(ownNew.text(), ownNew.runCommand(), other));
        org.junit.jupiter.api.Assertions.assertFalse(
                VoiceMessages.isOwnConfirmLine("[ボイス] x ▶ 0:01", null, asset));
    }

    @Test
    void confirmScanDetectsNewRejectionAndIgnoresOldRejection() {
        String asset = "123e4567-e89b-12d3-a456-426614174000";
        var rejection =
                new VoiceMessages.ConfirmEntry("ボイス送信の間隔が短すぎます。しばらく待ってから再送してください", null);
        var plain = new VoiceMessages.ConfirmEntry("hello", null);
        java.util.List<VoiceMessages.ConfirmEntry> history = java.util.List.of(rejection, plain);
        var found = VoiceMessages.scanConfirm(history, VoiceMessages.confirmScanCount(history.size(), 1), asset);
        org.junit.jupiter.api.Assertions.assertFalse(found.confirmed());
        org.junit.jupiter.api.Assertions.assertEquals(rejection.text(), found.rejectionText());
        // Same rejection behind the anchor (pre-send): ignored.
        java.util.List<VoiceMessages.ConfirmEntry> oldOnly = java.util.List.of(plain, rejection);
        org.junit.jupiter.api.Assertions.assertEquals(
                VoiceMessages.ConfirmResult.NONE,
                VoiceMessages.scanConfirm(oldOnly, VoiceMessages.confirmScanCount(oldOnly.size(), 1), asset));
        // Null/empty inputs never confirm.
        org.junit.jupiter.api.Assertions.assertEquals(
                VoiceMessages.ConfirmResult.NONE, VoiceMessages.scanConfirm(null, 3, asset));
        org.junit.jupiter.api.Assertions.assertEquals(
                VoiceMessages.ConfirmResult.NONE, VoiceMessages.scanConfirm(history, 0, asset));
    }

    @Test
    void sendMessagesAreJapanese() {
        assertEquals("ボイスメッセージを送信できませんでした", VoiceMessages.sendFailure(null));
        assertEquals("ボイスメッセージが長すぎます（30秒まで）", VoiceMessages.sendFailure("VOICE_TOO_LONG"));
        assertEquals(
                "ボイスメッセージを送信できませんでした（QUOTA）", VoiceMessages.sendFailure("QUOTA"));
    }
}
