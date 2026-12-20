package dev.fugu.companion.fabric.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.voice.VoiceMessageScreenModel;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.PublishOutcome;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.QueryResult;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.SendOutcome;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.State;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

/**
 * B-296 L4 pure-logic tests: upload watchdog deadline math, the production
 * query gate (candidate row never confirms SENT in production), publish
 * classification, upload-outcome mapping, fake-port shapes, and source
 * contracts for the adapter/screen wiring. No Minecraft bootstrap runs here;
 * {@code ChatVoiceUi} itself is exercised by the L5 real-client scenario.
 */
class VoiceMessagePortsTest {

    // --- Upload deadline -------------------------------------------------------

    @Test
    void uploadDeadlineScalesByCandidateCount() {
        assertEquals(1_000L, VoiceMessagePorts.uploadDeadlineMs(1_000L, 0));
        assertEquals(1_000L + 46_000L, VoiceMessagePorts.uploadDeadlineMs(1_000L, 1));
        assertEquals(1_000L + 3L * 46_000L, VoiceMessagePorts.uploadDeadlineMs(1_000L, 3));
        assertEquals(1_000L, VoiceMessagePorts.uploadDeadlineMs(1_000L, -2), "negative counts clamp to 0");
    }

    // --- Production gate (r9 §2.1 / Dot supplement 1) ---------------------------

    @Test
    void productionQueryIsAlwaysUnknownEvenWithCandidateRow() {
        // Even if a port reports a complete-match candidate (raw SENT), the
        // production gate collapses it to UNKNOWN: no SENT_RETURN, no clear.
        assertEquals(QueryResult.UNKNOWN, VoiceMessageScreenModel.gateQueryResult(QueryResult.SENT, true));
        assertEquals(QueryResult.UNKNOWN, VoiceMessageScreenModel.gateQueryResult(QueryResult.NOT_SENT, true));
        VoiceMessageScreenModel.AfterQuery after =
                VoiceMessageScreenModel.resolveAfterQuery(QueryResult.SENT, true);
        assertFalse(after.sentReturn(), "production must never reach SENT_RETURN");
        assertFalse(after.clearPreview());
        assertFalse(after.clearHeld());
        assertEquals(State.SEND_UNKNOWN, after.nextState());
    }

    @Test
    void fakeQueryPassesThroughUngated() {
        assertEquals(QueryResult.SENT, VoiceMessageScreenModel.gateQueryResult(QueryResult.SENT, false));
        VoiceMessageScreenModel.AfterQuery sent =
                VoiceMessageScreenModel.resolveAfterQuery(QueryResult.SENT, false);
        assertTrue(sent.sentReturn(), "fake SENT may return to chat");
        VoiceMessageScreenModel.AfterQuery notSent =
                VoiceMessageScreenModel.resolveAfterQuery(QueryResult.NOT_SENT, false);
        assertEquals(State.PREVIEW, notSent.nextState(), "fake re-check NOT_SENT lands on PREVIEW");
        assertTrue(notSent.clearHeld());
        assertTrue(notSent.clearHeldUnknown());
    }

    @Test
    void fakeDirectSendNotSentLandsOnSendFailed() {
        VoiceMessageScreenModel.AfterSendResult after =
                VoiceMessageScreenModel.resolveAfterSendResult(
                        VoiceMessageScreenModel.SendResult.NOT_SENT, false);
        assertEquals(State.SEND_FAILED, after.nextState());
        assertTrue(after.setLastSendError());
        assertFalse(after.sentReturn());
    }

    // --- Publish classification (Dot supplement 2 / r9 §2.2) ---------------------

    @Test
    void anchorCaptureFailureWithoutCallIsCertainNotSent() {
        PublishOutcome outcome = VoiceMessageScreenModel.classifyPublish(true, false, false, false);
        assertEquals(PublishOutcome.NOT_INJECTED_CERTAIN, outcome);
        VoiceMessageScreenModel.AfterPublish after = VoiceMessageScreenModel.resolveAfterPublish(outcome);
        assertEquals(State.SEND_FAILED, after.nextState());
        assertFalse(after.keepSending());
        assertFalse(after.setHeldUnknown());
        assertTrue(after.keepPreview());
    }

    @Test
    void disconnectedBeforeCallIsCertainNotSent() {
        assertEquals(
                PublishOutcome.NOT_INJECTED_CERTAIN,
                VoiceMessageScreenModel.classifyPublish(false, true, false, false));
    }

    @Test
    void exceptionAfterCallIsInjectionUnknown() {
        PublishOutcome outcome = VoiceMessageScreenModel.classifyPublish(true, true, true, true);
        assertEquals(PublishOutcome.INJECTION_UNKNOWN, outcome);
        VoiceMessageScreenModel.AfterPublish after = VoiceMessageScreenModel.resolveAfterPublish(outcome);
        assertEquals(State.SEND_UNKNOWN, after.nextState());
        assertTrue(after.setHeldUnknown());
        assertFalse(after.keepSending());
    }

    @Test
    void cleanPublishStartsConfirmWindow() {
        PublishOutcome outcome = VoiceMessageScreenModel.classifyPublish(true, true, true, false);
        assertEquals(PublishOutcome.INJECTED, outcome);
        VoiceMessageScreenModel.AfterPublish after = VoiceMessageScreenModel.resolveAfterPublish(outcome);
        assertEquals(State.SENDING, after.nextState());
        assertTrue(after.keepSending());
        assertTrue(after.startConfirmWindow());
    }

    // --- Upload outcomes -----------------------------------------------------------

    @Test
    void onlyUploadedProceedsToPublish() {
        assertTrue(
                VoiceMessageScreenModel.resolveAfterUploadOutcome(SendOutcome.UPLOADED).proceedToPublish());
        for (SendOutcome outcome :
                new SendOutcome[] {
                    SendOutcome.NO_CANDIDATE,
                    SendOutcome.TOKEN_EMPTY,
                    SendOutcome.UPLOAD_REJECTED,
                    SendOutcome.UPLOAD_IO_ERROR,
                    SendOutcome.UPLOAD_OK_EMPTY_ID
                }) {
            VoiceMessageScreenModel.AfterUploadOutcome after =
                    VoiceMessageScreenModel.resolveAfterUploadOutcome(outcome);
            assertFalse(after.proceedToPublish(), outcome + " must not publish");
            assertEquals(State.SEND_FAILED, after.nextState(), outcome.name());
            assertTrue(after.keepPreview(), outcome.name());
        }
    }

    // --- Anchor capture shape ---------------------------------------------------------

    @Test
    void emptyHistoryAnchorIsLegitimateSuccess() {
        VoiceMessagePorts.AnchorCapture capture = VoiceMessagePorts.AnchorCapture.ok(null);
        assertTrue(capture.success(), "empty history (anchor=null) is a successful capture");
        assertFalse(VoiceMessagePorts.AnchorCapture.failed().success());
    }

    // --- Fake port shapes ---------------------------------------------------------------

    @Test
    void fakePortsImplementThePortSurface() {
        FakeSendPort fake = new FakeSendPort(false, QueryResult.SENT);
        assertFalse(fake.production());
        assertEquals(1, fake.prepare().candidateCount());
        assertEquals(QueryResult.SENT, fake.query(7L, "asset-1"));
        fake.captureAnchor();
        assertTrue(VoiceMessagePorts.AnchorCapture.ok(null).success());

        FakeRecorderPort recorder = new FakeRecorderPort();
        recorder.startAsync((ok, error) -> assertTrue(ok));
        recorder.stopAndEncodeAsync(result -> assertFalse(result.failed()));
        recorder.discardUpTo(5L);
        assertEquals(5L, recorder.maxDiscardGeneration());

        FakePlaybackPort playback = new FakePlaybackPort();
        assertTrue(playback.playPreview(new byte[] {1}, 100));
        assertTrue(playback.isPreviewPlaying());
        playback.stopPreview();
        assertFalse(playback.isPreviewPlaying());
    }

    @Test
    void productionShapedPortStillGatesToUnknown() {
        FakeSendPort productionLike = new FakeSendPort(true, QueryResult.SENT);
        assertTrue(productionLike.production());
        QueryResult raw = productionLike.query(9L, "asset-9");
        assertEquals(
                QueryResult.UNKNOWN,
                VoiceMessageScreenModel.gateQueryResult(raw, productionLike.production()),
                "adapter gate collapses production query results");
    }

    // --- Source contracts ------------------------------------------------------------------

    @Test
    void adapterKeepsSingleTerminationEntranceAndGate() {
        String source = readClientSource("dev/fugu/companion/fabric/client/voice/ChatVoiceUi.java");
        assertTrue(source.contains("public static void terminateExternal("), "single termination entrance");
        assertTrue(source.contains("gateQueryResult(raw, sendPort.production())"), "production gate at query");
        assertTrue(source.contains("onMouseClicked(ChatScreen screen, MouseButtonEvent event, boolean doubleClick, EditBox chatInput)"), "new 4-arg click signature");
        assertTrue(source.contains("installTestPortsForTest("), "fake port install hook");
        assertTrue(source.contains("clearTestPortsForTest()"), "fake port clear hook");
        assertTrue(source.contains("publishAttemptsForTest()"), "publish attempt counter hook");
        assertTrue(source.contains("lastResolutionForTest()"), "resolution hook");
        assertFalse(source.contains("drawRecordingPanel(g, font, geom, mouseX, mouseY)"), "chat render must not draw the old panel");
        assertFalse(source.contains("drawPreviewPanel(g, font, geom, mouseX, mouseY)"), "chat render must not draw the old panel");
    }

    @Test
    void screenExposesLayoutTestHooks() {
        String source = readClientSource("dev/fugu/companion/fabric/client/voice/VoiceMessageScreen.java");
        assertTrue(source.contains("lastLayoutForTest()"), "layout hook");
        assertTrue(source.contains("lastRenderRectForTest("), "render rect hook");
        assertTrue(source.contains("lastHitRectForTest("), "hit rect hook");
        assertTrue(source.contains("lastFocusRectForTest("), "focus rect hook");
        assertTrue(source.contains("computeLayout("), "single shared layout function");
        assertTrue(source.contains("OTHER_SCREEN"), "removed() fallback termination");
    }

    @Test
    void productionSendPortUsesExistingGatewayFlowOnly() {
        String source = readClientSource("dev/fugu/companion/fabric/client/voice/ChatVoiceUi.java");
        assertTrue(source.contains("\"media voice \" + assetId"), "existing publish command only");
        assertTrue(source.contains("new MediaUploadClient(candidate.gateway(), 3000, 20_000)"), "existing 3s/20s timeouts");
        assertTrue(source.contains("chatHeadMessageStrict("), "strict anchor capture for publish");
    }

    // --- Fakes --------------------------------------------------------------------------------

    static final class FakeSendPort implements VoiceMessagePorts.VoiceSendPort {
        private final boolean production;
        private final QueryResult queryResult;

        FakeSendPort(boolean production, QueryResult queryResult) {
            this.production = production;
            this.queryResult = queryResult;
        }

        @Override
        public boolean production() {
            return production;
        }

        @Override
        public VoiceMessagePorts.SendPlan prepare() {
            return new VoiceMessagePorts.SendPlan(1);
        }

        @Override
        public void upload(
                VoiceMessagePorts.SendPlan plan,
                long operationId,
                byte[] payload,
                String subject,
                BooleanSupplier cancelled,
                VoiceMessagePorts.UploadCallback callback) {
            callback.onFinished(new VoiceMessagePorts.UploadFinished(SendOutcome.UPLOADED, "fake-asset", null));
        }

        @Override
        public VoiceMessagePorts.AnchorCapture captureAnchor() {
            return VoiceMessagePorts.AnchorCapture.ok(null);
        }

        @Override
        public void invokePublishCommand(String assetId) {
            // simulated
        }

        @Override
        public QueryResult query(long operationId, String assetId) {
            return queryResult;
        }

        @Override
        public void cancelUpload() {
            // simulated
        }
    }

    static final class FakeRecorderPort implements VoiceMessagePorts.VoiceRecorderPort {
        private long maxDiscardGeneration = -1L;

        @Override
        public void startAsync(VoiceMessagePorts.StartCallback callback) {
            callback.onStartResult(true, null);
        }

        @Override
        public void stopAndEncodeAsync(VoiceMessagePorts.EncodeCallback callback) {
            callback.onEncodeResult(
                    new VoiceMessagePorts.EncodeResult(4800, new byte[] {1, 2, 3}, 100, new byte[] {1}, false));
        }

        @Override
        public void discardUpTo(long generation) {
            maxDiscardGeneration = Math.max(maxDiscardGeneration, generation);
        }

        @Override
        public void discard() {
            // simulated
        }

        long maxDiscardGeneration() {
            return maxDiscardGeneration;
        }
    }

    static final class FakePlaybackPort implements VoiceMessagePorts.VoicePlaybackPort {
        private boolean playing;

        @Override
        public boolean playPreview(byte[] ogg, int durationMs) {
            playing = ogg != null && ogg.length > 0;
            return playing;
        }

        @Override
        public void stopPreview() {
            playing = false;
        }

        @Override
        public boolean isPreviewPlaying() {
            return playing;
        }
    }

    // --- Source reading (same pattern as VoiceInputSettingsContractTest) ------------------------

    private static String readClientSource(String relative) {
        Path path = Path.of("src/client/java/" + relative);
        if (!Files.exists(path)) {
            path = Path.of("fugu-companion-fabric/src/client/java/" + relative);
        }
        assertTrue(Files.exists(path), "source missing: " + path);
        try {
            return Files.readString(path, StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new AssertionError("Failed to read " + path, e);
        }
    }
}
