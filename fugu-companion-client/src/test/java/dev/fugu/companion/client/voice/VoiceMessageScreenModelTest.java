package dev.fugu.companion.client.voice;

import static dev.fugu.companion.client.voice.VoiceMessageScreenModel.*;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;

import static org.junit.jupiter.api.Assertions.*;

class VoiceMessageScreenModelTest {

    private static VoiceSignals.Builder sig() {
        return VoiceSignals.builder();
    }

    // ---------------------------------------------------------------
    // resolve priority
    // ---------------------------------------------------------------

    @Test
    void resolvePrioritySingleSignals() {
        assertEquals(State.IDLE, resolve(VoiceSignals.empty()));
        assertEquals(State.STARTING, resolve(sig().starting(true).build()));
        assertEquals(State.RECORDING, resolve(sig().recording(true).build()));
        assertEquals(State.ENCODING, resolve(sig().encoding(true).build()));
        assertEquals(State.SENDING, resolve(sig().sending(true).build()));
        assertEquals(State.SEND_RECHECKING, resolve(sig().rechecking(true).build()));
        assertEquals(State.SEND_UNKNOWN, resolve(sig().heldUnknown(true).build()));
        assertEquals(State.SEND_FAILED, resolve(sig().lastSendError(true).build()));
        assertEquals(State.PREVIEW_PLAYING, resolve(sig().playing(true).build()));
        assertEquals(State.PREVIEW, resolve(sig().hasPreview(true).build()));
        assertEquals(State.TERMINATED, resolve(sig().connectionWorldMismatch(true).build()));
    }

    @Test
    void resolvePriorityOrderWhenCombined() {
        // ① mismatch beats everything
        assertEquals(State.TERMINATED, resolve(sig().connectionWorldMismatch(true)
                .sending(true).heldUnknown(true).hasPreview(true).build()));
        // ② sending beats recheck / held / encoding / failed
        assertEquals(State.SENDING, resolve(sig().sending(true).rechecking(true)
                .heldUnknown(true).encoding(true).lastSendError(true).build()));
        // ③ rechecking beats held
        assertEquals(State.SEND_RECHECKING, resolve(sig().rechecking(true)
                .heldUnknown(true).encoding(true).build()));
        // ④ held beats encoding / failed
        assertEquals(State.SEND_UNKNOWN, resolve(sig().heldUnknown(true)
                .encoding(true).lastSendError(true).build()));
        // ⑤ encoding beats send-failed / starting / recording
        assertEquals(State.ENCODING, resolve(sig().encoding(true).lastSendError(true)
                .starting(true).recording(true).build()));
        // ⑥ lastSendError beats starting/recording/playing — playing is a sub-state
        assertEquals(State.SEND_FAILED, resolve(sig().lastSendError(true).starting(true)
                .recording(true).playing(true).hasPreview(true).build()));
        // ⑦ starting beats recording
        assertEquals(State.STARTING, resolve(sig().starting(true).recording(true).build()));
        // ⑧ recording beats playing/preview
        assertEquals(State.RECORDING, resolve(sig().recording(true).playing(true)
                .hasPreview(true).build()));
        // ⑨ playing beats preview
        assertEquals(State.PREVIEW_PLAYING, resolve(sig().playing(true).hasPreview(true).build()));
        // ⑩ preview, ⑪ idle
        assertEquals(State.PREVIEW, resolve(sig().hasPreview(true).encodingError(true).build()));
        assertEquals(State.IDLE, resolve(sig().encodingError(true).build()));
    }

    @Test
    void resolveDetailedPlayingSubstateAndEncodingError() {
        Resolution failed = resolveDetailed(sig().lastSendError(true).playing(true)
                .hasPreview(true).build());
        assertEquals(State.SEND_FAILED, failed.state());
        assertTrue(failed.playingSubstate());
        assertTrue(failed.playingVisible());

        Resolution playingState = resolveDetailed(sig().playing(true).hasPreview(true).build());
        assertEquals(State.PREVIEW_PLAYING, playingState.state());
        assertFalse(playingState.playingSubstate());
        assertTrue(playingState.playingVisible());

        Resolution idlePlaying = resolveDetailed(sig().playing(true).build());
        assertEquals(State.PREVIEW_PLAYING, idlePlaying.state());

        Resolution encErr = resolveDetailed(sig().encodingError(true).build());
        assertEquals(State.IDLE, encErr.state());
        assertTrue(encErr.encodingErrorVisible());

        Resolution encErrWithPreview = resolveDetailed(sig().encodingError(true).hasPreview(true).build());
        assertEquals(State.PREVIEW, encErrWithPreview.state());
        assertFalse(encErrWithPreview.encodingErrorVisible());
    }

    @Test
    void operationGenerationStaleIsIgnoredByResolveButFlagsCallback() {
        VoiceSignals staleIdle = sig().operationGenerationStale(true).build();
        assertEquals(State.IDLE, resolve(staleIdle));
        assertTrue(shouldIgnoreCallback(staleIdle));

        VoiceSignals stalePreview = sig().operationGenerationStale(true).hasPreview(true).build();
        assertEquals(State.PREVIEW, resolve(stalePreview));
        assertTrue(shouldIgnoreCallback(stalePreview));

        assertFalse(shouldIgnoreCallback(VoiceSignals.empty()));
        // Connection/world mismatch also invalidates late callbacks.
        assertTrue(shouldIgnoreCallback(sig().connectionWorldMismatch(true).build()));
    }

    // ---------------------------------------------------------------
    // Production gate: SENT never confirmed in production
    // ---------------------------------------------------------------

    @Test
    void productionQueryAlwaysUnknownFakePassesThrough() {
        assertEquals(QueryResult.UNKNOWN, gateQueryResult(QueryResult.SENT, true));
        assertEquals(QueryResult.UNKNOWN, gateQueryResult(QueryResult.NOT_SENT, true));
        assertEquals(QueryResult.UNKNOWN, gateQueryResult(QueryResult.UNKNOWN, true));
        assertEquals(QueryResult.UNKNOWN, gateQueryResult(null, true));
        assertEquals(QueryResult.SENT, gateQueryResult(QueryResult.SENT, false));
        assertEquals(QueryResult.NOT_SENT, gateQueryResult(QueryResult.NOT_SENT, false));
        assertEquals(QueryResult.UNKNOWN, gateQueryResult(null, false));

        assertEquals(SendResult.UNKNOWN, gateSendResult(SendResult.SENT, true));
        assertEquals(SendResult.UNKNOWN, gateSendResult(SendResult.NOT_SENT, true));
        assertEquals(SendResult.SENT, gateSendResult(SendResult.SENT, false));
        assertEquals(SendResult.NOT_SENT, gateSendResult(SendResult.NOT_SENT, false));
    }

    @Test
    void productionCandidateRowKeepsSendUnknownWithNoSentReturnOrClearing() {
        // Even if a complete-match candidate row was found upstream, the raw
        // SENT must collapse to UNKNOWN in production.
        AfterQuery after = resolveAfterQuery(QueryResult.SENT, true);
        assertEquals(QueryResult.UNKNOWN, after.gatedResult());
        assertEquals(State.SEND_UNKNOWN, after.nextState());
        assertFalse(after.sentReturn());
        assertFalse(after.clearPreview());
        assertFalse(after.clearHeld());
        assertFalse(after.clearHeldUnknown());
    }

    @Test
    void fakeQueryOutcomes() {
        AfterQuery sent = resolveAfterQuery(QueryResult.SENT, false);
        assertEquals(State.IDLE, sent.nextState());
        assertTrue(sent.sentReturn());
        assertTrue(sent.clearPreview());
        assertTrue(sent.clearHeld());
        assertTrue(sent.clearHeldUnknown());

        AfterQuery notSent = resolveAfterQuery(QueryResult.NOT_SENT, false);
        assertEquals(State.PREVIEW, notSent.nextState());
        assertFalse(notSent.sentReturn());
        assertFalse(notSent.clearPreview());
        assertTrue(notSent.clearHeldUnknown());
        assertTrue(canDiscardHeld(notSent.gatedResult()));

        AfterQuery unknown = resolveAfterQuery(QueryResult.UNKNOWN, false);
        assertEquals(State.SEND_UNKNOWN, unknown.nextState());
        assertFalse(unknown.sentReturn());
        assertFalse(canDiscardHeld(unknown.gatedResult()));
    }

    @Test
    void directSendNotSentLandsOnSendFailedUnlikeRecheck() {
        AfterSendResult prod = resolveAfterSendResult(SendResult.SENT, true);
        assertEquals(SendResult.UNKNOWN, prod.gatedResult());
        assertEquals(State.SEND_UNKNOWN, prod.nextState());
        assertFalse(prod.sentReturn());
        assertTrue(prod.setHeldUnknown());

        AfterSendResult notSent = resolveAfterSendResult(SendResult.NOT_SENT, false);
        assertEquals(State.SEND_FAILED, notSent.nextState());
        assertTrue(notSent.setLastSendError());
        assertFalse(notSent.clearPreview());

        AfterSendResult sent = resolveAfterSendResult(SendResult.SENT, false);
        assertTrue(sent.sentReturn());
        assertTrue(sent.clearPreview());
        assertTrue(sent.clearHeld());
    }

    // ---------------------------------------------------------------
    // Upload / publish pipeline
    // ---------------------------------------------------------------

    @Test
    void uploadOutcomesBeforePublishAreCertainNotSent() {
        for (SendOutcome outcome : new SendOutcome[]{
                SendOutcome.NO_CANDIDATE, SendOutcome.TOKEN_EMPTY, SendOutcome.UPLOAD_REJECTED,
                SendOutcome.UPLOAD_IO_ERROR, SendOutcome.UPLOAD_OK_EMPTY_ID}) {
            AfterUploadOutcome after = resolveAfterUploadOutcome(outcome);
            assertFalse(after.proceedToPublish(), outcome.name());
            assertEquals(State.SEND_FAILED, after.nextState(), outcome.name());
            assertTrue(after.setLastSendError(), outcome.name());
            assertTrue(after.keepPreview(), outcome.name());
        }
        AfterUploadOutcome uploaded = resolveAfterUploadOutcome(SendOutcome.UPLOADED);
        assertTrue(uploaded.proceedToPublish());
        assertEquals(State.SENDING, uploaded.nextState());
        assertFalse(uploaded.setLastSendError());
    }

    @Test
    void publishClassificationCertainNotCalledVsAfterCallException() {
        // Anchor capture failed and the command was certainly never invoked
        // (Dot supplement): NOT_INJECTED_CERTAIN -> SEND_FAILED, no held.
        assertEquals(PublishOutcome.NOT_INJECTED_CERTAIN,
                classifyPublish(true, false, false, false));
        // Connection null before the call.
        assertEquals(PublishOutcome.NOT_INJECTED_CERTAIN,
                classifyPublish(false, true, false, false));
        // Normal return after the call.
        assertEquals(PublishOutcome.INJECTED, classifyPublish(true, true, true, false));
        // Exception after the call: unknown, takes precedence.
        assertEquals(PublishOutcome.INJECTION_UNKNOWN, classifyPublish(true, true, true, true));
        // Not called for any other reason: certain.
        assertEquals(PublishOutcome.NOT_INJECTED_CERTAIN, classifyPublish(true, true, false, false));
    }

    @Test
    void publishOutcomesMapToStates() {
        AfterPublish injected = resolveAfterPublish(PublishOutcome.INJECTED);
        assertEquals(State.SENDING, injected.nextState());
        assertTrue(injected.keepSending());
        assertTrue(injected.startConfirmWindow());
        assertFalse(injected.setHeldUnknown());

        AfterPublish certain = resolveAfterPublish(PublishOutcome.NOT_INJECTED_CERTAIN);
        assertEquals(State.SEND_FAILED, certain.nextState());
        assertTrue(certain.setLastSendError());
        assertFalse(certain.setHeldUnknown());
        assertTrue(certain.keepPreview());

        AfterPublish unknown = resolveAfterPublish(PublishOutcome.INJECTION_UNKNOWN);
        assertEquals(State.SEND_UNKNOWN, unknown.nextState());
        assertTrue(unknown.setHeldUnknown());
        assertFalse(unknown.keepSending());
        assertFalse(unknown.setLastSendError());
    }

    // ---------------------------------------------------------------
    // Held clip: recording allowed, sending blocked (r9 §2.3)
    // ---------------------------------------------------------------

    @Test
    void heldDoesNotChangeBasicStateButBlocksSend() {
        VoiceSignals heldPreview = sig().hasPreview(true).hasHeld(true).build();
        assertEquals(State.PREVIEW, resolve(heldPreview));
        assertTrue(isSendBlockedByHeld(heldPreview));
        assertFalse(canSend(heldPreview));

        VoiceSignals freePreview = sig().hasPreview(true).build();
        assertTrue(canSend(freePreview));

        VoiceSignals heldIdle = sig().hasHeld(true).build();
        assertEquals(State.IDLE, resolve(heldIdle));
        assertEquals("未確定の保留が 1 件あります。再接続で解除されます",
                VoiceMessageScreenModel.HELD_SEND_BLOCKED_NOTICE);
    }

    @Test
    void heldStillAllowsRecordingAndPreviewActions() {
        VoiceSignals heldIdle = sig().hasHeld(true).build();
        assertTrue(canStartRecording(heldIdle, true));

        EnumSet<Action> idle = allowedActions(State.IDLE, OverlayState.none(State.IDLE), heldIdle);
        assertTrue(idle.contains(Action.START_RECORDING));
        assertTrue(idle.contains(Action.RETURN));

        VoiceSignals heldPreview = sig().hasPreview(true).hasHeld(true).build();
        EnumSet<Action> preview = allowedActions(State.PREVIEW, OverlayState.none(State.PREVIEW), heldPreview);
        assertTrue(preview.contains(Action.PLAY_PREVIEW));
        assertTrue(preview.contains(Action.RE_RECORD));
        assertTrue(preview.contains(Action.OPEN_DISCARD_CONFIRM));
        assertFalse(preview.contains(Action.SEND));

        VoiceSignals heldFailed = sig().hasPreview(true).hasHeld(true).lastSendError(true).build();
        EnumSet<Action> failed = allowedActions(State.SEND_FAILED,
                OverlayState.none(State.SEND_FAILED), heldFailed);
        assertFalse(failed.contains(Action.RESEND));
        assertTrue(failed.contains(Action.OPEN_DISCARD_CONFIRM));
    }

    @Test
    void discardRules() {
        assertTrue(canDiscard(State.PREVIEW));
        assertTrue(canDiscard(State.PREVIEW_PLAYING));
        assertTrue(canDiscard(State.SEND_FAILED));
        assertFalse(canDiscard(State.SEND_UNKNOWN));
        assertFalse(canDiscard(State.SENDING));
        assertFalse(canDiscard(State.IDLE));
    }

    // ---------------------------------------------------------------
    // Minimum size / start gate
    // ---------------------------------------------------------------

    @Test
    void minimumSizeBoundaries() {
        assertTrue(isLayoutSufficient(320, 240));
        assertFalse(isLayoutSufficient(319, 240));
        assertFalse(isLayoutSufficient(320, 239));
        assertTrue(isLayoutSufficient(321, 241));
        assertTrue(isLayoutSufficient(640, 360));
        assertTrue(isLayoutInsufficient(319, 240));
        assertTrue(isLayoutInsufficient(320, 239));
        assertFalse(isLayoutInsufficient(320, 240));
        assertTrue(canStartRecordingAtIdle(320, 240, true));
        assertFalse(canStartRecordingAtIdle(319, 240, true));
        assertFalse(canStartRecordingAtIdle(320, 239, true));
        assertFalse(canStartRecordingAtIdle(320, 240, false));
    }

    @Test
    void canStartRecordingRequiresIdleSufficientSizeAndVisibleButton() {
        assertTrue(canStartRecording(VoiceSignals.empty(), true));
        assertFalse(canStartRecording(VoiceSignals.empty(), false));
        assertFalse(canStartRecording(sig().layoutInsufficient(true).build(), true));
        assertFalse(canStartRecording(sig().recording(true).build(), true));
        assertFalse(canStartRecording(sig().hasPreview(true).build(), true));
        // Held does not block starting (r9 §2.3).
        assertTrue(canStartRecording(sig().hasHeld(true).build(), true));
    }

    // ---------------------------------------------------------------
    // Allowed actions per state / size
    // ---------------------------------------------------------------

    @Test
    void allowedActionsPerState() {
        VoiceSignals none = VoiceSignals.empty();
        assertEquals(EnumSet.of(Action.START_RECORDING, Action.RETURN),
                allowedActions(State.IDLE, null, none));
        assertEquals(EnumSet.of(Action.CANCEL_STARTING),
                allowedActions(State.STARTING, null, none));
        assertEquals(EnumSet.of(Action.STOP_RECORDING),
                allowedActions(State.RECORDING, null, none));
        assertTrue(allowedActions(State.ENCODING, null, none).isEmpty());
        assertTrue(allowedActions(State.SENDING, null, none).isEmpty());
        assertTrue(allowedActions(State.SEND_RECHECKING, null, none).isEmpty());
        assertTrue(allowedActions(State.TERMINATED, null, none).isEmpty());
        assertEquals(EnumSet.of(Action.RECHECK, Action.OPEN_HOLD_CONFIRM),
                allowedActions(State.SEND_UNKNOWN, null, none));

        VoiceSignals preview = sig().hasPreview(true).build();
        EnumSet<Action> p = allowedActions(State.PREVIEW, OverlayState.none(State.PREVIEW), preview);
        assertEquals(EnumSet.of(Action.PLAY_PREVIEW, Action.SEND, Action.RE_RECORD,
                Action.OPEN_DISCARD_CONFIRM), p);

        VoiceSignals playing = sig().hasPreview(true).playing(true).build();
        EnumSet<Action> pp = allowedActions(State.PREVIEW_PLAYING,
                OverlayState.none(State.PREVIEW_PLAYING), playing);
        assertEquals(EnumSet.of(Action.STOP_PREVIEW, Action.SEND, Action.OPEN_DISCARD_CONFIRM), pp);

        VoiceSignals failed = sig().hasPreview(true).lastSendError(true).build();
        EnumSet<Action> f = allowedActions(State.SEND_FAILED, OverlayState.none(State.SEND_FAILED), failed);
        assertTrue(f.contains(Action.PLAY_PREVIEW));
        assertTrue(f.contains(Action.RESEND));
        assertTrue(f.contains(Action.RE_RECORD));
        assertTrue(f.contains(Action.OPEN_DISCARD_CONFIRM));

        VoiceSignals failedPlaying = sig().hasPreview(true).lastSendError(true).playing(true).build();
        EnumSet<Action> fp = allowedActions(State.SEND_FAILED,
                OverlayState.none(State.SEND_FAILED), failedPlaying);
        assertTrue(fp.contains(Action.STOP_PREVIEW));
        assertFalse(fp.contains(Action.PLAY_PREVIEW));
        assertTrue(fp.contains(Action.RESEND));
    }

    @Test
    void layoutInsufficientKeepsSafeExitsOnly() {
        VoiceSignals small = sig().layoutInsufficient(true).build();
        assertEquals(EnumSet.of(Action.RETURN), allowedActions(State.IDLE, null, small));
        assertEquals(EnumSet.of(Action.STOP_RECORDING),
                allowedActions(State.RECORDING, null, small));
        assertEquals(EnumSet.of(Action.CANCEL_STARTING),
                allowedActions(State.STARTING, null, small));
        assertEquals(EnumSet.of(Action.RECHECK, Action.OPEN_HOLD_CONFIRM),
                allowedActions(State.SEND_UNKNOWN, null, small));

        VoiceSignals smallPreview = sig().layoutInsufficient(true).hasPreview(true).build();
        EnumSet<Action> p = allowedActions(State.PREVIEW, OverlayState.none(State.PREVIEW), smallPreview);
        assertEquals(EnumSet.of(Action.OPEN_DISCARD_CONFIRM), p);

        VoiceSignals smallFailed = sig().layoutInsufficient(true).hasPreview(true)
                .lastSendError(true).build();
        EnumSet<Action> f = allowedActions(State.SEND_FAILED, OverlayState.none(State.SEND_FAILED), smallFailed);
        assertEquals(EnumSet.of(Action.OPEN_DISCARD_CONFIRM), f);
    }

    @Test
    void overlayRestrictsActionsToConfirmAndCancel() {
        VoiceSignals preview = sig().hasPreview(true).build();
        EnumSet<Action> discard = allowedActions(State.PREVIEW,
                OverlayState.discard(State.PREVIEW), preview);
        assertEquals(EnumSet.of(Action.DISCARD_CONFIRMED, Action.CANCEL_OVERLAY), discard);

        EnumSet<Action> hold = allowedActions(State.SEND_UNKNOWN,
                OverlayState.hold(State.SEND_UNKNOWN), VoiceSignals.empty());
        assertEquals(EnumSet.of(Action.HOLD_CLOSE_CONFIRMED, Action.CANCEL_OVERLAY), hold);
    }

    // ---------------------------------------------------------------
    // Back / Esc + overlays
    // ---------------------------------------------------------------

    @Test
    void backBehaviorPerState() {
        VoiceSignals none = VoiceSignals.empty();
        assertEquals(BackAction.RETURN_TO_CHAT, resolveBack(State.IDLE, null, none));
        assertEquals(BackAction.CANCEL_STARTING, resolveBack(State.STARTING, null, none));
        assertEquals(BackAction.STOP_RECORDING, resolveBack(State.RECORDING, null, none));
        assertEquals(BackAction.REJECTED, resolveBack(State.ENCODING, null, none));
        assertEquals(BackAction.REJECTED, resolveBack(State.SENDING, null, none));
        assertEquals(BackAction.REJECTED, resolveBack(State.SEND_RECHECKING, null, none));
        assertEquals(BackAction.REJECTED, resolveBack(State.TERMINATED, null, none));
        assertEquals(BackAction.OPEN_HOLD_CONFIRM, resolveBack(State.SEND_UNKNOWN, null, none));
        assertEquals(BackAction.OPEN_DISCARD_CONFIRM, resolveBack(State.PREVIEW, null, none));
        assertEquals(BackAction.STOP_AND_OPEN_DISCARD_CONFIRM,
                resolveBack(State.PREVIEW_PLAYING, null, none));

        VoiceSignals failed = sig().hasPreview(true).lastSendError(true).build();
        assertEquals(BackAction.OPEN_DISCARD_CONFIRM, resolveBack(State.SEND_FAILED, null, failed));
        VoiceSignals failedPlaying = sig().hasPreview(true).lastSendError(true).playing(true).build();
        assertEquals(BackAction.STOP_AND_OPEN_DISCARD_CONFIRM,
                resolveBack(State.SEND_FAILED, null, failedPlaying));
    }

    @Test
    void backAtInsufficientSizeAndOverlayCancel() {
        VoiceSignals small = sig().layoutInsufficient(true).build();
        assertEquals(BackAction.RETURN_TO_CHAT, resolveBack(State.IDLE, null, small));
        assertEquals(BackAction.STOP_RECORDING, resolveBack(State.RECORDING, null, small));
        assertEquals(BackAction.OPEN_HOLD_CONFIRM, resolveBack(State.SEND_UNKNOWN, null, small));
        assertEquals(BackAction.CANCEL_OVERLAY,
                resolveBack(State.PREVIEW, OverlayState.discard(State.PREVIEW), small));
        assertEquals(BackAction.CANCEL_OVERLAY,
                resolveBack(State.SEND_UNKNOWN, OverlayState.hold(State.SEND_UNKNOWN), small));
    }

    @Test
    void overlayOpenAndReturnStates() {
        VoiceSignals playing = sig().hasPreview(true).playing(true).build();
        assertEquals(State.PREVIEW, openDiscardConfirm(State.PREVIEW_PLAYING, playing).returnTo());
        assertEquals(State.PREVIEW, openDiscardConfirm(State.PREVIEW, playing).returnTo());
        assertEquals(State.SEND_FAILED, openDiscardConfirm(State.SEND_FAILED, playing).returnTo());
        assertThrows(IllegalArgumentException.class,
                () -> openDiscardConfirm(State.SEND_UNKNOWN, playing));
        assertThrows(IllegalArgumentException.class,
                () -> openDiscardConfirm(State.IDLE, playing));

        OverlayState hold = openHoldConfirm(State.SEND_UNKNOWN);
        assertEquals(Overlay.HOLD_CONFIRM, hold.overlay());
        assertEquals(State.SEND_UNKNOWN, overlayReturnState(hold));
        assertThrows(IllegalArgumentException.class, () -> openHoldConfirm(State.PREVIEW));
    }

    // ---------------------------------------------------------------
    // CloseReason effects
    // ---------------------------------------------------------------

    @Test
    void returnIntentEffects() {
        EnumSet<TerminationEffect> ret = effects(CloseReason.RETURN_TO_CHAT, State.IDLE, false);
        assertTrue(ret.contains(TerminationEffect.CREATE_RETURN_TOKEN));
        assertFalse(ret.contains(TerminationEffect.END_HELD_RETENTION));
        assertFalse(ret.contains(TerminationEffect.DISCARD_UNPUBLISHED_PREVIEW));
        assertFalse(ret.contains(TerminationEffect.DISCARD_RETURN_TOKEN));

        EnumSet<TerminationEffect> sent = effects(CloseReason.SENT_RETURN, State.PREVIEW, true);
        assertTrue(sent.contains(TerminationEffect.CREATE_RETURN_TOKEN));
        assertTrue(sent.contains(TerminationEffect.CLEAR_PUBLISHED_CLIP));
        assertTrue(sent.contains(TerminationEffect.END_HELD_RETENTION));

        EnumSet<TerminationEffect> hold = effects(CloseReason.HOLD_CLOSE, State.SEND_UNKNOWN, true);
        assertTrue(hold.contains(TerminationEffect.CREATE_RETURN_TOKEN));
        assertFalse(hold.contains(TerminationEffect.END_HELD_RETENTION));
        assertFalse(hold.contains(TerminationEffect.DISCARD_UNPUBLISHED_PREVIEW));
        assertFalse(hold.contains(TerminationEffect.CLEAR_PUBLISHED_CLIP));

        EnumSet<TerminationEffect> discard = effects(CloseReason.DISCARD_CLOSE, State.PREVIEW, false);
        assertTrue(discard.contains(TerminationEffect.DISCARD_UNPUBLISHED_PREVIEW));
        assertTrue(discard.contains(TerminationEffect.CREATE_RETURN_TOKEN));
    }

    @Test
    void externalEffectsHonorPhaseAndHeldWritten() {
        // PREVIEW + disconnect: unpublished preview discarded, no held existed.
        EnumSet<TerminationEffect> prevDisc = effects(CloseReason.DISCONNECT, State.PREVIEW, false);
        assertTrue(prevDisc.contains(TerminationEffect.DISCARD_UNPUBLISHED_PREVIEW));
        assertTrue(prevDisc.contains(TerminationEffect.STOP_PREVIEW_PLAYBACK));
        assertTrue(prevDisc.contains(TerminationEffect.INVALIDATE_OPERATION_GENERATION));
        assertTrue(prevDisc.contains(TerminationEffect.DISCARD_ENTRY_SNAPSHOT));
        assertFalse(prevDisc.contains(TerminationEffect.END_HELD_RETENTION));

        // SEND_UNKNOWN + OTHER_SCREEN: held kept, auto-watch stopped.
        EnumSet<TerminationEffect> unknownOther = effects(CloseReason.OTHER_SCREEN,
                State.SEND_UNKNOWN, true);
        assertFalse(unknownOther.contains(TerminationEffect.END_HELD_RETENTION));
        assertTrue(unknownOther.contains(TerminationEffect.STOP_AUTO_WATCH));
        assertFalse(unknownOther.contains(TerminationEffect.DISCARD_UNPUBLISHED_PREVIEW));

        // SEND_UNKNOWN + DISCONNECT: held ended.
        EnumSet<TerminationEffect> unknownDisc = effects(CloseReason.DISCONNECT,
                State.SEND_UNKNOWN, true);
        assertTrue(unknownDisc.contains(TerminationEffect.END_HELD_RETENTION));

        // SENDING before publish: cancel + discard unpublished, no held end.
        EnumSet<TerminationEffect> sendingPre = effects(CloseReason.DISCONNECT, State.SENDING, false);
        assertTrue(sendingPre.contains(TerminationEffect.CANCEL_IN_FLIGHT_SEND));
        assertTrue(sendingPre.contains(TerminationEffect.DISCARD_UNPUBLISHED_PREVIEW));
        assertFalse(sendingPre.contains(TerminationEffect.END_HELD_RETENTION));

        // SENDING after publish held written: held kept on OTHER_SCREEN (no g).
        EnumSet<TerminationEffect> sendingPostOther = effects(CloseReason.OTHER_SCREEN,
                State.SENDING, true);
        assertFalse(sendingPostOther.contains(TerminationEffect.DISCARD_UNPUBLISHED_PREVIEW));
        assertFalse(sendingPostOther.contains(TerminationEffect.END_HELD_RETENTION));
        assertTrue(sendingPostOther.contains(TerminationEffect.STOP_AUTO_WATCH));

        EnumSet<TerminationEffect> sendingPostDisc = effects(CloseReason.WORLD_CHANGE,
                State.SENDING, true);
        assertTrue(sendingPostDisc.contains(TerminationEffect.END_HELD_RETENTION));

        // Retained previous held: FORCED ends it, OTHER_SCREEN keeps it.
        assertTrue(effects(CloseReason.FORCED, State.PREVIEW, false, true)
                .contains(TerminationEffect.END_HELD_RETENTION));
        assertFalse(effects(CloseReason.OTHER_SCREEN, State.PREVIEW, false, true)
                .contains(TerminationEffect.END_HELD_RETENTION));

        // RECORDING interruption discards the interrupted buffer.
        EnumSet<TerminationEffect> rec = effects(CloseReason.DISCONNECT, State.RECORDING, false);
        assertTrue(rec.contains(TerminationEffect.MIC_STOP_AND_DISCARD_RECORDING));
        assertTrue(rec.contains(TerminationEffect.DISCARD_UNPUBLISHED_PREVIEW));

        // ENCODING rejected for return intents is a screen-level rule; external still discards.
        EnumSet<TerminationEffect> enc = effects(CloseReason.OTHER_SCREEN, State.ENCODING, false);
        assertTrue(enc.contains(TerminationEffect.MIC_STOP_AND_DISCARD_RECORDING));
        assertTrue(enc.contains(TerminationEffect.DISCARD_UNPUBLISHED_PREVIEW));
    }

    @Test
    void terminateSettleAndPriorityAndUnionDiff() {
        assertTrue(shouldSetHeldUnknownOnTerminate(CloseReason.OTHER_SCREEN, State.SENDING, true));
        assertTrue(shouldSetHeldUnknownOnTerminate(CloseReason.DISCONNECT, State.SENDING, true));
        assertFalse(shouldSetHeldUnknownOnTerminate(CloseReason.DISCONNECT, State.SENDING, false));
        assertFalse(shouldSetHeldUnknownOnTerminate(CloseReason.DISCONNECT, State.PREVIEW, true));
        assertFalse(shouldSetHeldUnknownOnTerminate(CloseReason.HOLD_CLOSE, State.SENDING, true));

        assertTrue(externalPriority(CloseReason.DISCONNECT) > externalPriority(CloseReason.OTHER_SCREEN));
        assertTrue(externalPriority(CloseReason.OTHER_SCREEN) > externalPriority(CloseReason.FORCED));
        assertEquals(0, externalPriority(CloseReason.RETURN_TO_CHAT));
        assertTrue(isExternalReason(CloseReason.FORCED));
        assertFalse(isExternalReason(CloseReason.HOLD_CLOSE));
        assertTrue(isReturnIntent(CloseReason.SENT_RETURN));

        EnumSet<TerminationEffect> applied = effects(CloseReason.OTHER_SCREEN, State.SEND_UNKNOWN, true);
        EnumSet<TerminationEffect> required = effects(CloseReason.DISCONNECT, State.SEND_UNKNOWN, true);
        EnumSet<TerminationEffect> missing = missingEffects(applied, required);
        assertTrue(missing.contains(TerminationEffect.END_HELD_RETENTION));
        assertFalse(missing.contains(TerminationEffect.STOP_AUTO_WATCH));
        assertEquals(EnumSet.of(TerminationEffect.END_HELD_RETENTION), missing);
    }
}
