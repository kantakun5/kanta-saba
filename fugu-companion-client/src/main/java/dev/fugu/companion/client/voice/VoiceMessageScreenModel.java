package dev.fugu.companion.client.voice;

import java.util.EnumSet;
import java.util.Objects;

/**
 * Pure logic for the dedicated voice-message screen (B-296 L1).
 *
 * <p>This class owns no Minecraft/Fabric types and no mutable state. The
 * screen adapter (L4) feeds it {@link VoiceSignals}, renders the derived
 * {@link State}, and only executes operations that
 * {@link #allowedActions(State, OverlayState, VoiceSignals)} permits.</p>
 *
 * <p>Production gate (user approval 2026-12-20, Dot addendum, r9 §2.1):
 * the production adapter must never confirm {@code SENT} from chat history.
 * {@link #gateQueryResult} / {@link #gateSendResult} collapse every
 * production result to {@code UNKNOWN}; {@code SENT} and re-check
 * {@code NOT_SENT} are reachable only through the fake port. Both the
 * manual re-check and any passive scan in L4 must pass through these gates.</p>
 *
 * <p>Held clip (r9 §2.3): at most one held clip is kept, never overwritten.
 * While a held clip exists, a new session may still record / preview /
 * listen, but its send is blocked until the held clip is released
 * (disconnect, world change, fake {@code NOT_SENT} + explicit discard, or
 * {@code FORCED}).</p>
 */
public final class VoiceMessageScreenModel {

    private VoiceMessageScreenModel() {
    }

    /** Minimum logical size for starting a new recording. */
    public static final int MIN_WIDTH = 320;
    public static final int MIN_HEIGHT = 240;

    /** Shown in-screen while a held clip blocks sending a new session. */
    public static final String HELD_SEND_BLOCKED_NOTICE =
            "未確定の保留が 1 件あります。再接続で解除されます";

    /** Shown in-screen when the logical size is below the minimum. */
    public static final String LAYOUT_TOO_SMALL_NOTICE =
            "画面が小さすぎて録音を開始できません";

    /** Shown in-screen when Back/Esc is pressed while encoding. */
    public static final String ENCODING_IN_PROGRESS_NOTICE = "変換中です";

    /** Basic screen states. Confirmation dialogs are overlays, not states. */
    public enum State {
        IDLE,
        STARTING,
        RECORDING,
        ENCODING,
        PREVIEW,
        PREVIEW_PLAYING,
        SENDING,
        SEND_FAILED,
        SEND_UNKNOWN,
        SEND_RECHECKING,
        TERMINATED
    }

    /** Screen-local confirmation overlays (never part of {@link #resolve} basic state). */
    public enum Overlay {
        NONE,
        DISCARD_CONFIRM,
        HOLD_CONFIRM
    }

    /**
     * An open confirmation overlay plus the basic state to return to on
     * 「やめる」. For {@link Overlay#DISCARD_CONFIRM} opened from
     * {@link State#PREVIEW_PLAYING}, {@code returnTo} is {@link State#PREVIEW}
     * (playback is stopped and never resumed into PLAYING).
     */
    public record OverlayState(Overlay overlay, State returnTo) {
        public OverlayState {
            if (overlay == null) {
                overlay = Overlay.NONE;
            }
        }

        public static OverlayState none(State base) {
            return new OverlayState(Overlay.NONE, base);
        }

        public static OverlayState discard(State returnTo) {
            return new OverlayState(Overlay.DISCARD_CONFIRM, returnTo);
        }

        public static OverlayState hold(State returnTo) {
            return new OverlayState(Overlay.HOLD_CONFIRM, returnTo);
        }

        public boolean isConfirmOpen() {
            return overlay != Overlay.NONE;
        }
    }

    /** Direct-send result. Production adapters are gated to UNKNOWN (see class doc). */
    public enum SendResult {
        SENT,
        NOT_SENT,
        UNKNOWN
    }

    /** Re-check ({@code query}) result. Production adapters are gated to UNKNOWN. */
    public enum QueryResult {
        SENT,
        NOT_SENT,
        UNKNOWN
    }

    /**
     * Worker-side upload outcome before any publish attempt. Every value
     * except {@link #UPLOADED} is a certain pre-publish failure
     * ({@code NOT_SENT} -&gt; {@link State#SEND_FAILED}, preview kept).
     */
    public enum SendOutcome {
        NO_CANDIDATE,
        TOKEN_EMPTY,
        UPLOAD_REJECTED,
        UPLOAD_IO_ERROR,
        UPLOAD_OK_EMPTY_ID,
        UPLOADED
    }

    /**
     * Publish-injection tri-state. {@link #NOT_INJECTED_CERTAIN} covers every
     * failure where the send command was certainly never invoked (connection
     * null, anchor capture failure before the call, etc.) and maps to
     * {@link State#SEND_FAILED} without creating held/pending/watch.
     * {@link #INJECTION_UNKNOWN} is reserved for exceptions after the call.
     */
    public enum PublishOutcome {
        INJECTED,
        NOT_INJECTED_CERTAIN,
        INJECTION_UNKNOWN
    }

    /**
     * Why the dedicated screen closes. The first four are return-to-chat
     * intents (a return token is created); the rest are external terminations
     * (token and entry snapshot are discarded).
     */
    public enum CloseReason {
        RETURN_TO_CHAT,
        SENT_RETURN,
        HOLD_CLOSE,
        DISCARD_CLOSE,
        DISCONNECT,
        WORLD_CHANGE,
        OTHER_SCREEN,
        FORCED
    }

    /** Termination side-effects (addendum §17.3/§18.1 elements a–j plus token creation). */
    public enum TerminationEffect {
        MIC_STOP_AND_DISCARD_RECORDING,
        STOP_PREVIEW_PLAYBACK,
        CANCEL_IN_FLIGHT_SEND,
        DISCARD_RETURN_TOKEN,
        DISCARD_ENTRY_SNAPSHOT,
        END_HELD_RETENTION,
        DISCARD_UNPUBLISHED_PREVIEW,
        CLEAR_PUBLISHED_CLIP,
        STOP_AUTO_WATCH,
        CLOSE_SCREEN,
        INVALIDATE_OPERATION_GENERATION,
        CREATE_RETURN_TOKEN
    }

    /** User operations the screen may offer. */
    public enum Action {
        START_RECORDING,
        CANCEL_STARTING,
        STOP_RECORDING,
        PLAY_PREVIEW,
        STOP_PREVIEW,
        SEND,
        RESEND,
        RE_RECORD,
        OPEN_DISCARD_CONFIRM,
        DISCARD_CONFIRMED,
        OPEN_HOLD_CONFIRM,
        HOLD_CLOSE_CONFIRMED,
        RECHECK,
        RETURN,
        CANCEL_OVERLAY
    }

    /** What Back/Esc does in a given basic state / overlay. */
    public enum BackAction {
        RETURN_TO_CHAT,
        CANCEL_STARTING,
        STOP_RECORDING,
        OPEN_DISCARD_CONFIRM,
        STOP_AND_OPEN_DISCARD_CONFIRM,
        OPEN_HOLD_CONFIRM,
        CANCEL_OVERLAY,
        REJECTED
    }

    /**
     * Pure input signals for {@link #resolve}. Use {@link #builder()} or
     * {@link #toBuilder()}; every flag defaults to false.
     *
     * <ul>
     *   <li>{@code connectionWorldMismatch} – connection/world generation
     *       mismatch; resolves to {@link State#TERMINATED}.</li>
     *   <li>{@code operationGenerationStale} – the callback being judged is
     *       stale; {@code resolve} ignores it (the caller drops the callback,
     *       see {@link #shouldIgnoreCallback}).</li>
     *   <li>{@code hasHeld} – a *previous* session's held clip exists; blocks
     *       sending a new session but never blocks recording/preview.</li>
     *   <li>{@code heldWritten} – the current send already wrote the held
     *       record (publish attempted); drives termination effects.</li>
     *   <li>{@code encodingError} – auxiliary; only annotates IDLE.</li>
     * </ul>
     */
    public record VoiceSignals(
            boolean connectionWorldMismatch,
            boolean operationGenerationStale,
            boolean sending,
            boolean rechecking,
            boolean heldUnknown,
            boolean encoding,
            boolean lastSendError,
            boolean starting,
            boolean recording,
            boolean playing,
            boolean hasPreview,
            boolean encodingError,
            boolean layoutInsufficient,
            boolean hasHeld,
            boolean heldWritten) {

        public static VoiceSignals empty() {
            return builder().build();
        }

        public static Builder builder() {
            return new Builder();
        }

        public Builder toBuilder() {
            Builder b = new Builder();
            b.connectionWorldMismatch = connectionWorldMismatch;
            b.operationGenerationStale = operationGenerationStale;
            b.sending = sending;
            b.rechecking = rechecking;
            b.heldUnknown = heldUnknown;
            b.encoding = encoding;
            b.lastSendError = lastSendError;
            b.starting = starting;
            b.recording = recording;
            b.playing = playing;
            b.hasPreview = hasPreview;
            b.encodingError = encodingError;
            b.layoutInsufficient = layoutInsufficient;
            b.hasHeld = hasHeld;
            b.heldWritten = heldWritten;
            return b;
        }

        public static final class Builder {
            private boolean connectionWorldMismatch;
            private boolean operationGenerationStale;
            private boolean sending;
            private boolean rechecking;
            private boolean heldUnknown;
            private boolean encoding;
            private boolean lastSendError;
            private boolean starting;
            private boolean recording;
            private boolean playing;
            private boolean hasPreview;
            private boolean encodingError;
            private boolean layoutInsufficient;
            private boolean hasHeld;
            private boolean heldWritten;

            private Builder() {
            }

            public Builder connectionWorldMismatch(boolean v) { this.connectionWorldMismatch = v; return this; }
            public Builder operationGenerationStale(boolean v) { this.operationGenerationStale = v; return this; }
            public Builder sending(boolean v) { this.sending = v; return this; }
            public Builder rechecking(boolean v) { this.rechecking = v; return this; }
            public Builder heldUnknown(boolean v) { this.heldUnknown = v; return this; }
            public Builder encoding(boolean v) { this.encoding = v; return this; }
            public Builder lastSendError(boolean v) { this.lastSendError = v; return this; }
            public Builder starting(boolean v) { this.starting = v; return this; }
            public Builder recording(boolean v) { this.recording = v; return this; }
            public Builder playing(boolean v) { this.playing = v; return this; }
            public Builder hasPreview(boolean v) { this.hasPreview = v; return this; }
            public Builder encodingError(boolean v) { this.encodingError = v; return this; }
            public Builder layoutInsufficient(boolean v) { this.layoutInsufficient = v; return this; }
            public Builder hasHeld(boolean v) { this.hasHeld = v; return this; }
            public Builder heldWritten(boolean v) { this.heldWritten = v; return this; }

            public VoiceSignals build() {
                return new VoiceSignals(connectionWorldMismatch, operationGenerationStale, sending,
                        rechecking, heldUnknown, encoding, lastSendError, starting, recording, playing,
                        hasPreview, encodingError, layoutInsufficient, hasHeld, heldWritten);
            }
        }
    }

    /**
     * Detailed resolution. {@code playing} inside {@link State#SEND_FAILED}
     * is a sub-state: the basic state stays SEND_FAILED while the screen
     * shows the playing indicator / stop operation from {@code playingVisible}.
     */
    public record Resolution(State state, boolean playingSubstate, boolean playingVisible,
                             boolean encodingErrorVisible) {
    }

    /** Outcome of applying a (gated) query result to a SEND_UNKNOWN session. */
    public record AfterQuery(QueryResult gatedResult, State nextState, boolean sentReturn,
                             boolean clearPreview, boolean clearHeld, boolean clearHeldUnknown) {
    }

    /** Outcome of applying a (gated) direct-send result. */
    public record AfterSendResult(SendResult gatedResult, State nextState, boolean sentReturn,
                                  boolean clearPreview, boolean clearHeld, boolean setLastSendError,
                                  boolean setHeldUnknown) {
    }

    /** Outcome of a worker upload outcome (pre-publish). */
    public record AfterUploadOutcome(boolean proceedToPublish, State nextState,
                                     boolean setLastSendError, boolean keepPreview) {
    }

    /** Outcome of a publish attempt. */
    public record AfterPublish(State nextState, boolean keepSending, boolean setHeldUnknown,
                               boolean setLastSendError, boolean keepPreview, boolean startConfirmWindow) {
    }

    // ------------------------------------------------------------------
    // State resolution
    // ------------------------------------------------------------------

    /**
     * Priority (addendum §14.1/§15.1): ① connection/world mismatch →
     * TERMINATED, ② sending → SENDING, ③ rechecking → SEND_RECHECKING,
     * ④ heldUnknown → SEND_UNKNOWN, ⑤ encoding → ENCODING,
     * ⑥ lastSendError → SEND_FAILED (playing is a sub-state),
     * ⑦ starting → STARTING, ⑧ recording → RECORDING,
     * ⑨ playing (outside SEND_FAILED) → PREVIEW_PLAYING,
     * ⑩ preview present → PREVIEW, ⑪ otherwise IDLE.
     * {@code operationGenerationStale} never changes the result.
     */
    public static State resolve(VoiceSignals signals) {
        Objects.requireNonNull(signals, "signals");
        if (signals.connectionWorldMismatch()) {
            return State.TERMINATED;
        }
        if (signals.sending()) {
            return State.SENDING;
        }
        if (signals.rechecking()) {
            return State.SEND_RECHECKING;
        }
        if (signals.heldUnknown()) {
            return State.SEND_UNKNOWN;
        }
        if (signals.encoding()) {
            return State.ENCODING;
        }
        if (signals.lastSendError()) {
            return State.SEND_FAILED;
        }
        if (signals.starting()) {
            return State.STARTING;
        }
        if (signals.recording()) {
            return State.RECORDING;
        }
        if (signals.playing()) {
            return State.PREVIEW_PLAYING;
        }
        if (signals.hasPreview()) {
            return State.PREVIEW;
        }
        return State.IDLE;
    }

    public static Resolution resolveDetailed(VoiceSignals signals) {
        State state = resolve(signals);
        boolean previewFamily = state == State.PREVIEW
                || state == State.PREVIEW_PLAYING
                || state == State.SEND_FAILED;
        boolean playingVisible = signals.playing() && previewFamily;
        boolean playingSubstate = signals.playing() && state == State.SEND_FAILED;
        boolean encodingErrorVisible = signals.encodingError() && state == State.IDLE;
        return new Resolution(state, playingSubstate, playingVisible, encodingErrorVisible);
    }

    /** True when a late callback must be dropped without touching screen state. */
    public static boolean shouldIgnoreCallback(VoiceSignals signals) {
        Objects.requireNonNull(signals, "signals");
        return signals.operationGenerationStale() || signals.connectionWorldMismatch();
    }

    // ------------------------------------------------------------------
    // Size / recording gate
    // ------------------------------------------------------------------

    public static boolean isLayoutSufficient(int width, int height) {
        return width >= MIN_WIDTH && height >= MIN_HEIGHT;
    }

    public static boolean isLayoutInsufficient(int width, int height) {
        return !isLayoutSufficient(width, height);
    }

    /**
     * Recording may start only from IDLE, at sufficient size, with the
     * IDLE initial-layout start button visible/hittable at scroll 0
     * (checked via {@link VoiceMessageScreenLayout}). A held clip does
     * NOT block recording (r9 §2.3). Back / discard / hold-close /
     * re-check / stop stay available at any size.
     */
    public static boolean canStartRecording(VoiceSignals signals, boolean startButtonVisibleAtScroll0) {
        Objects.requireNonNull(signals, "signals");
        return resolve(signals) == State.IDLE
                && !signals.layoutInsufficient()
                && startButtonVisibleAtScroll0;
    }

    public static boolean canStartRecordingAtIdle(int width, int height, boolean startButtonVisibleAtScroll0) {
        return isLayoutSufficient(width, height) && startButtonVisibleAtScroll0;
    }

    /** True when a held clip (previous session) blocks sending this session. */
    public static boolean isSendBlockedByHeld(VoiceSignals signals) {
        Objects.requireNonNull(signals, "signals");
        return signals.hasHeld();
    }

    /**
     * Sending (including re-send) is allowed only from a preview-family
     * state with a preview present, at sufficient size, and with no held
     * clip. Note this is about a *new* session's send; SEND_UNKNOWN's own
     * held clip makes its state SEND_UNKNOWN, which is never sendable here.
     */
    public static boolean canSend(VoiceSignals signals) {
        Objects.requireNonNull(signals, "signals");
        State state = resolve(signals);
        boolean previewFamily = state == State.PREVIEW
                || state == State.PREVIEW_PLAYING
                || state == State.SEND_FAILED;
        return previewFamily
                && signals.hasPreview()
                && !signals.layoutInsufficient()
                && !signals.hasHeld();
    }

    /** Discarding a certain-not-sent preview. SEND_UNKNOWN is never discardable. */
    public static boolean canDiscard(State state) {
        return state == State.PREVIEW || state == State.PREVIEW_PLAYING || state == State.SEND_FAILED;
    }

    /** A held clip may be explicitly discarded only after certain NOT_SENT (fake-only reachable). */
    public static boolean canDiscardHeld(QueryResult gatedResult) {
        return gatedResult == QueryResult.NOT_SENT;
    }

    // ------------------------------------------------------------------
    // Production gate + result mapping
    // ------------------------------------------------------------------

    /**
     * Production gate for query results: always UNKNOWN in production
     * (including passive scans that found a complete-match candidate row).
     * Only the fake port may return SENT / NOT_SENT. Null is UNKNOWN.
     */
    public static QueryResult gateQueryResult(QueryResult raw, boolean production) {
        if (production || raw == null) {
            return QueryResult.UNKNOWN;
        }
        return raw;
    }

    /** Production gate for direct-send results: always UNKNOWN in production. */
    public static SendResult gateSendResult(SendResult raw, boolean production) {
        if (production || raw == null) {
            return SendResult.UNKNOWN;
        }
        return raw;
    }

    /**
     * Applies a raw query result to a SEND_UNKNOWN session.
     * SENT (fake only): return to chat, clear preview and held.
     * NOT_SENT (fake only): back to PREVIEW with no error, held cleared so
     * an explicit discard may follow. UNKNOWN: stay SEND_UNKNOWN, keep all.
     * In production every raw result gates to UNKNOWN, so SENT_RETURN and
     * preview/held clearing are unreachable.
     */
    public static AfterQuery resolveAfterQuery(QueryResult raw, boolean production) {
        QueryResult gated = gateQueryResult(raw, production);
        return switch (gated) {
            case SENT -> new AfterQuery(gated, State.IDLE, true, true, true, true);
            case NOT_SENT -> new AfterQuery(gated, State.PREVIEW, false, false, true, true);
            case UNKNOWN -> new AfterQuery(gated, State.SEND_UNKNOWN, false, false, false, false);
        };
    }

    /**
     * Applies a raw direct-send result. Unlike re-check, a direct NOT_SENT
     * lands on SEND_FAILED (error shown, re-send allowed); UNKNOWN lands on
     * SEND_UNKNOWN with heldUnknown set and no re-send/discard.
     */
    public static AfterSendResult resolveAfterSendResult(SendResult raw, boolean production) {
        SendResult gated = gateSendResult(raw, production);
        return switch (gated) {
            case SENT -> new AfterSendResult(gated, State.IDLE, true, true, true, false, false);
            case NOT_SENT -> new AfterSendResult(gated, State.SEND_FAILED, false, false, false, true, false);
            case UNKNOWN -> new AfterSendResult(gated, State.SEND_UNKNOWN, false, false, false, false, true);
        };
    }

    /**
     * Maps a worker upload outcome. Only UPLOADED proceeds to publish;
     * every other outcome is a certain pre-publish failure → SEND_FAILED
     * with the preview kept and no held/pending/watch created.
     */
    public static AfterUploadOutcome resolveAfterUploadOutcome(SendOutcome outcome) {
        if (outcome == SendOutcome.UPLOADED) {
            return new AfterUploadOutcome(true, State.SENDING, false, true);
        }
        return new AfterUploadOutcome(false, State.SEND_FAILED, outcome != null, true);
    }

    /**
     * Classifies a publish attempt (addendum §15.1 + Dot supplement §2 +
     * r9 §2.2). Precedence: an exception after the call is
     * INJECTION_UNKNOWN; connection-null before the call and anchor-capture
     * failure with the call certainly never made are NOT_INJECTED_CERTAIN;
     * a normal return after the call is INJECTED.
     */
    public static PublishOutcome classifyPublish(boolean connectedBeforeCall,
                                                 boolean anchorCaptureSucceeded,
                                                 boolean sendCommandCalled,
                                                 boolean sendCommandThrew) {
        if (sendCommandThrew) {
            return PublishOutcome.INJECTION_UNKNOWN;
        }
        if (!connectedBeforeCall) {
            return PublishOutcome.NOT_INJECTED_CERTAIN;
        }
        if (!anchorCaptureSucceeded) {
            return PublishOutcome.NOT_INJECTED_CERTAIN;
        }
        if (sendCommandCalled) {
            return PublishOutcome.INJECTED;
        }
        return PublishOutcome.NOT_INJECTED_CERTAIN;
    }

    /** Maps a publish outcome to the next screen state / signal updates. */
    public static AfterPublish resolveAfterPublish(PublishOutcome outcome) {
        if (outcome == null) {
            outcome = PublishOutcome.INJECTION_UNKNOWN;
        }
        return switch (outcome) {
            case INJECTED -> new AfterPublish(State.SENDING, true, false, false, true, true);
            case NOT_INJECTED_CERTAIN -> new AfterPublish(State.SEND_FAILED, false, false, true, true, false);
            case INJECTION_UNKNOWN -> new AfterPublish(State.SEND_UNKNOWN, false, true, false, true, false);
        };
    }

    // ------------------------------------------------------------------
    // Allowed actions / Back behavior / overlays
    // ------------------------------------------------------------------

    /**
     * Operations available in {@code state} (with {@code overlay} open, only
     * the overlay's confirm/cancel). Size gating comes from
     * {@code signals.layoutInsufficient()}: start/re-record/send/resend/play
     * are removed, while stop/cancel-starting/re-check/hold-close/discard/
     * return stay available. The geometric start-button visibility check is
     * separate ({@link #canStartRecording(VoiceSignals, boolean)}); L4 ANDs both.
     */
    public static EnumSet<Action> allowedActions(State state, OverlayState overlay, VoiceSignals signals) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(signals, "signals");
        OverlayState ov = overlay != null ? overlay : OverlayState.none(state);
        EnumSet<Action> actions = EnumSet.noneOf(Action.class);
        if (state == State.TERMINATED) {
            return actions;
        }
        if (ov.isConfirmOpen()) {
            actions.add(ov.overlay() == Overlay.HOLD_CONFIRM
                    ? Action.HOLD_CLOSE_CONFIRMED
                    : Action.DISCARD_CONFIRMED);
            actions.add(Action.CANCEL_OVERLAY);
            return actions;
        }
        boolean insufficient = signals.layoutInsufficient();
        switch (state) {
            case IDLE -> {
                if (!insufficient) {
                    actions.add(Action.START_RECORDING);
                }
                actions.add(Action.RETURN);
            }
            case STARTING -> actions.add(Action.CANCEL_STARTING);
            case RECORDING -> actions.add(Action.STOP_RECORDING);
            case ENCODING -> {
                // Conversion pending; Back is rejected with a reason.
            }
            case PREVIEW -> {
                if (!insufficient) {
                    actions.add(Action.PLAY_PREVIEW);
                    actions.add(Action.RE_RECORD);
                }
                if (canSendFromPreview(signals)) {
                    actions.add(Action.SEND);
                }
                actions.add(Action.OPEN_DISCARD_CONFIRM);
            }
            case PREVIEW_PLAYING -> {
                actions.add(Action.STOP_PREVIEW);
                if (canSendFromPreview(signals)) {
                    actions.add(Action.SEND);
                }
                actions.add(Action.OPEN_DISCARD_CONFIRM);
            }
            case SEND_FAILED -> {
                if (signals.playing()) {
                    actions.add(Action.STOP_PREVIEW);
                } else if (!insufficient) {
                    actions.add(Action.PLAY_PREVIEW);
                }
                if (!insufficient) {
                    actions.add(Action.RE_RECORD);
                }
                if (canSendFromPreview(signals)) {
                    actions.add(Action.RESEND);
                }
                actions.add(Action.OPEN_DISCARD_CONFIRM);
            }
            case SENDING, SEND_RECHECKING -> {
                // Busy: no operations, Back rejected.
            }
            case SEND_UNKNOWN -> {
                actions.add(Action.RECHECK);
                actions.add(Action.OPEN_HOLD_CONFIRM);
            }
            case TERMINATED -> {
                // Handled above.
            }
        }
        return actions;
    }

    private static boolean canSendFromPreview(VoiceSignals signals) {
        return !signals.layoutInsufficient() && !signals.hasHeld() && signals.hasPreview();
    }

    /** Back/Esc behavior. Opening a confirm is also the RETURN action in preview-family states. */
    public static BackAction resolveBack(State state, OverlayState overlay, VoiceSignals signals) {
        Objects.requireNonNull(state, "state");
        OverlayState ov = overlay != null ? overlay : OverlayState.none(state);
        if (ov.isConfirmOpen()) {
            return BackAction.CANCEL_OVERLAY;
        }
        return switch (state) {
            case IDLE -> BackAction.RETURN_TO_CHAT;
            case STARTING -> BackAction.CANCEL_STARTING;
            case RECORDING -> BackAction.STOP_RECORDING;
            case ENCODING -> BackAction.REJECTED;
            case PREVIEW -> BackAction.OPEN_DISCARD_CONFIRM;
            case PREVIEW_PLAYING -> BackAction.STOP_AND_OPEN_DISCARD_CONFIRM;
            case SEND_FAILED -> signals != null && signals.playing()
                    ? BackAction.STOP_AND_OPEN_DISCARD_CONFIRM
                    : BackAction.OPEN_DISCARD_CONFIRM;
            case SENDING, SEND_RECHECKING -> BackAction.REJECTED;
            case SEND_UNKNOWN -> BackAction.OPEN_HOLD_CONFIRM;
            case TERMINATED -> BackAction.REJECTED;
        };
    }

    /**
     * Opens DISCARD_CONFIRM. PREVIEW_PLAYING returns to PREVIEW on cancel
     * (playback already stopped); SEND_FAILED returns to SEND_FAILED.
     */
    public static OverlayState openDiscardConfirm(State base, VoiceSignals signals) {
        Objects.requireNonNull(base, "base");
        return switch (base) {
            case PREVIEW -> OverlayState.discard(State.PREVIEW);
            case PREVIEW_PLAYING -> OverlayState.discard(State.PREVIEW);
            case SEND_FAILED -> OverlayState.discard(State.SEND_FAILED);
            default -> throw new IllegalArgumentException(
                    "DISCARD_CONFIRM cannot be opened from " + base);
        };
    }

    /** Opens HOLD_CONFIRM (only from SEND_UNKNOWN). Cancel returns to SEND_UNKNOWN. */
    public static OverlayState openHoldConfirm(State base) {
        Objects.requireNonNull(base, "base");
        if (base != State.SEND_UNKNOWN) {
            throw new IllegalArgumentException("HOLD_CONFIRM cannot be opened from " + base);
        }
        return OverlayState.hold(State.SEND_UNKNOWN);
    }

    public static State overlayReturnState(OverlayState overlay) {
        Objects.requireNonNull(overlay, "overlay");
        if (overlay.overlay() == Overlay.HOLD_CONFIRM) {
            return State.SEND_UNKNOWN;
        }
        return overlay.returnTo();
    }

    // ------------------------------------------------------------------
    // CloseReason effects
    // ------------------------------------------------------------------

    public static boolean isReturnIntent(CloseReason reason) {
        return reason == CloseReason.RETURN_TO_CHAT
                || reason == CloseReason.SENT_RETURN
                || reason == CloseReason.HOLD_CLOSE
                || reason == CloseReason.DISCARD_CLOSE;
    }

    public static boolean isExternalReason(CloseReason reason) {
        return !isReturnIntent(reason);
    }

    /**
     * Strength order for repeated terminateExternal calls
     * (DISCONNECT/WORLD_CHANGE &gt; OTHER_SCREEN &gt; FORCED &gt; return intents).
     * L4 applies the union difference via {@link #missingEffects} rather than
     * comparing strengths alone.
     */
    public static int externalPriority(CloseReason reason) {
        if (reason == null) {
            return 0;
        }
        return switch (reason) {
            case DISCONNECT, WORLD_CHANGE -> 3;
            case OTHER_SCREEN -> 2;
            case FORCED -> 1;
            default -> 0;
        };
    }

    /** Effects already required minus those already applied (union-diff application). */
    public static EnumSet<TerminationEffect> missingEffects(EnumSet<TerminationEffect> alreadyApplied,
                                                            EnumSet<TerminationEffect> required) {
        Objects.requireNonNull(required, "required");
        EnumSet<TerminationEffect> missing = EnumSet.copyOf(required);
        if (alreadyApplied != null) {
            missing.removeAll(alreadyApplied);
        }
        return missing;
    }

    /**
     * §19.1 settle rule: an external termination while a publish-attempted
     * send is in flight (heldWritten) must also set heldUnknown, so a later
     * reopen resolves to SEND_UNKNOWN instead of a re-sendable PREVIEW.
     */
    public static boolean shouldSetHeldUnknownOnTerminate(CloseReason reason, State state, boolean heldWritten) {
        if (!heldWritten || reason == null || !isExternalReason(reason)) {
            return false;
        }
        return state == State.SENDING
                || state == State.SEND_RECHECKING
                || state == State.SEND_UNKNOWN;
    }

    public static EnumSet<TerminationEffect> effects(CloseReason reason, State state, boolean heldWritten) {
        return effects(reason, state, heldWritten, false);
    }

    /**
     * Termination effects for {@code reason} in {@code state}. This is the
     * §17.3 base set (a–j) with the §18.1 state×heldWritten phase differences;
     * {@code hasRetainedHeld} covers a previous session's held clip, which
     * DISCONNECT/WORLD_CHANGE/FORCED end but OTHER_SCREEN keeps.
     * Overlay states are passed as their base state (overlay is discarded first).
     */
    public static EnumSet<TerminationEffect> effects(CloseReason reason, State state,
                                                     boolean heldWritten, boolean hasRetainedHeld) {
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(state, "state");
        EnumSet<TerminationEffect> fx = EnumSet.noneOf(TerminationEffect.class);
        if (isReturnIntent(reason)) {
            fx.add(TerminationEffect.CREATE_RETURN_TOKEN);
            fx.add(TerminationEffect.STOP_PREVIEW_PLAYBACK);
            if (state == State.RECORDING || state == State.STARTING) {
                fx.add(TerminationEffect.MIC_STOP_AND_DISCARD_RECORDING);
            }
            switch (reason) {
                case SENT_RETURN -> {
                    fx.add(TerminationEffect.CLEAR_PUBLISHED_CLIP);
                    fx.add(TerminationEffect.END_HELD_RETENTION);
                }
                case DISCARD_CLOSE -> {
                    fx.add(TerminationEffect.DISCARD_UNPUBLISHED_PREVIEW);
                    if (heldWritten) {
                        fx.add(TerminationEffect.END_HELD_RETENTION);
                    }
                }
                case RETURN_TO_CHAT, HOLD_CLOSE -> {
                    // No clip effect: RETURN_TO_CHAT has no clip; HOLD_CLOSE keeps the held clip.
                }
                default -> {
                    // Unreachable: filtered by isReturnIntent above.
                }
            }
            return fx;
        }

        // External termination base (§19.2: (d)/(e) always apply).
        fx.add(TerminationEffect.DISCARD_RETURN_TOKEN);
        fx.add(TerminationEffect.DISCARD_ENTRY_SNAPSHOT);
        fx.add(TerminationEffect.INVALIDATE_OPERATION_GENERATION);
        fx.add(TerminationEffect.CLOSE_SCREEN);

        boolean unknownPhase = state == State.SEND_UNKNOWN || state == State.SEND_RECHECKING;
        switch (state) {
            case IDLE, STARTING -> {
                fx.add(TerminationEffect.MIC_STOP_AND_DISCARD_RECORDING);
                fx.add(TerminationEffect.CANCEL_IN_FLIGHT_SEND);
            }
            case RECORDING, ENCODING -> {
                fx.add(TerminationEffect.MIC_STOP_AND_DISCARD_RECORDING);
                fx.add(TerminationEffect.STOP_PREVIEW_PLAYBACK);
                fx.add(TerminationEffect.DISCARD_UNPUBLISHED_PREVIEW);
            }
            case PREVIEW, PREVIEW_PLAYING, SEND_FAILED -> {
                fx.add(TerminationEffect.STOP_PREVIEW_PLAYBACK);
                fx.add(TerminationEffect.DISCARD_UNPUBLISHED_PREVIEW);
            }
            case SENDING -> {
                fx.add(TerminationEffect.STOP_PREVIEW_PLAYBACK);
                if (heldWritten) {
                    // Published, awaiting confirmation: keep held, stop auto-watch only.
                    fx.add(TerminationEffect.STOP_AUTO_WATCH);
                } else {
                    fx.add(TerminationEffect.CANCEL_IN_FLIGHT_SEND);
                    fx.add(TerminationEffect.DISCARD_UNPUBLISHED_PREVIEW);
                }
            }
            case SEND_UNKNOWN, SEND_RECHECKING -> {
                fx.add(TerminationEffect.STOP_PREVIEW_PLAYBACK);
                fx.add(TerminationEffect.STOP_AUTO_WATCH);
            }
            case TERMINATED -> {
                // Already terminated; base effects remain idempotent ensures.
            }
        }

        if (reason != CloseReason.OTHER_SCREEN && (heldWritten || unknownPhase || hasRetainedHeld)) {
            fx.add(TerminationEffect.END_HELD_RETENTION);
            fx.add(TerminationEffect.STOP_AUTO_WATCH);
        }
        return fx;
    }
}
