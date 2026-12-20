package dev.fugu.companion.fabric.client.voice;

import dev.fugu.companion.client.voice.VoiceMessageScreenModel.QueryResult;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.SendOutcome;
import java.util.function.BooleanSupplier;

/**
 * Dependency ports for the B-296 dedicated voice-message screen (L4).
 *
 * <p>The production adapter ({@link ChatVoiceUi}) implements these against the
 * real microphone, the existing MediaGateway upload flow and
 * {@link VoicePlaybackService}. Tests (L5 / unit tests) install fakes through
 * {@code ChatVoiceUi.installTestPortsForTest(...)}; when a fake send port is
 * installed the production upload client is never constructed.</p>
 *
 * <p>Production gate (Dot supplement / r9 §2.1): the production send port may
 * report a complete-match candidate row from chat history, but the adapter
 * always passes its {@link QueryResult} through
 * {@code VoiceMessageScreenModel.gateQueryResult(raw, true)} (always UNKNOWN).
 * {@code SENT} / re-check {@code NOT_SENT} are reachable only through a fake
 * (non-production) port.</p>
 */
public final class VoiceMessagePorts {

    /** Per-candidate upload budget: token (3s connect + 20s read) + upload (3s + 20s). */
    public static final long PER_CANDIDATE_UPLOAD_BUDGET_MS = 46_000L;

    private VoiceMessagePorts() {}

    /** Absolute upload deadline for an acceptance at {@code acceptanceMs}. */
    public static long uploadDeadlineMs(long acceptanceMs, int candidateCount) {
        return acceptanceMs + Math.max(0, candidateCount) * PER_CANDIDATE_UPLOAD_BUDGET_MS;
    }

    /** Clock abstraction so deadlines are deterministic under test. */
    public interface ClockPort {
        long nowMs();
    }

    public static ClockPort systemClock() {
        return System::currentTimeMillis;
    }

    // --- Recorder -----------------------------------------------------------

    /**
     * Microphone + encode port. {@code startAsync} / {@code stopAndEncodeAsync}
     * must invoke their callback exactly once, on the client thread (the
     * production implementation posts via {@code Minecraft.execute}; test
     * fakes may complete synchronously or hold the callback for later).
     */
    public interface VoiceRecorderPort {
        void startAsync(StartCallback callback);

        void stopAndEncodeAsync(EncodeCallback callback);

        /** Discard captures started at or before {@code generation} (worker-serialized in production). */
        void discardUpTo(long generation);

        void discard();
    }

    public interface StartCallback {
        void onStartResult(boolean ok, Throwable error);
    }

    public interface EncodeCallback {
        void onEncodeResult(EncodeResult result);
    }

    /**
     * Encode outcome. {@code failed} covers encode exceptions and empty Ogg;
     * {@code pcmCount == 0} distinguishes an empty recording from a failed
     * conversion (different in-screen notices).
     */
    public record EncodeResult(int pcmCount, byte[] ogg, int durationMs, byte[] waveform, boolean failed) {}

    // --- Playback -----------------------------------------------------------

    /** Local preview playback port backed by {@link VoicePlaybackService} in production. */
    public interface VoicePlaybackPort {
        /** Returns true when decode/playback was accepted; false is an immediate playback failure. */
        boolean playPreview(byte[] ogg, int durationMs);

        void stopPreview();

        /** Real model state: PREVIEW kind currently playing (not merely loading). */
        boolean isPreviewPlaying();
    }

    // --- Send ---------------------------------------------------------------

    /**
     * Upload + publish port. The adapter owns the pipeline ordering
     * (connection check -> strict anchor capture -> held/pending write ->
     * publish invocation) and the generation/token bookkeeping; the port only
     * performs the upload candidates and the publish invocation itself.
     */
    public interface VoiceSendPort {
        /** True for the real MediaGateway adapter; false for test fakes (fake-only SENT paths). */
        boolean production();

        /**
         * Fixes the upload candidate list {@code (gateway, grant)} on the client
         * thread at acceptance time and reports how many candidates were fixed
         * (drives the upload watchdog deadline).
         */
        SendPlan prepare();

        /**
         * Starts the upload on a worker thread and invokes {@code callback}
         * exactly once on the client thread with the upload outcome. A
         * synchronous throw (e.g. thread start failure) propagates to the
         * caller so the adapter can roll the acceptance back.
         */
        void upload(
                SendPlan plan,
                long operationId,
                byte[] payload,
                String subject,
                BooleanSupplier cancelled,
                UploadCallback callback);

        /**
         * Strict chat-head anchor capture for the publish step. Success with a
         * {@code null} anchor is legitimate (empty history); failure means the
         * anchor could not be determined at all. Must not swallow-and-succeed:
         * the adapter treats failure as "publish command certainly never
         * invoked" (NOT_SENT), never as INJECTION_UNKNOWN.
         */
        AnchorCapture captureAnchor();

        /**
         * Invokes the publish command ({@code media voice <assetId>}). Production
         * throws when disconnected or the command call itself fails; the
         * adapter maps a post-call exception to INJECTION_UNKNOWN.
         */
        void invokePublishCommand(String assetId);

        /**
         * Synchronous re-check of a held operation. Production implementations
         * may detect a complete-match candidate row in chat history, but the
         * adapter gates every production result to UNKNOWN (candidate
         * identification only, never SENT confirmation).
         */
        QueryResult query(long operationId, String assetId);

        /** Cancels the in-flight upload, if any (watchdog / termination). */
        void cancelUpload();
    }

    /** Fixed-at-acceptance upload plan summary. */
    public record SendPlan(int candidateCount) {}

    /** Worker upload outcome handed to the adapter callback. */
    public record UploadFinished(SendOutcome outcome, String assetId, String detail) {}

    public interface UploadCallback {
        void onFinished(UploadFinished finished);
    }

    /** Strict anchor capture result (see {@link VoiceSendPort#captureAnchor()}). */
    public record AnchorCapture(boolean success, Object anchor) {
        public static AnchorCapture ok(Object anchor) {
            return new AnchorCapture(true, anchor);
        }

        public static AnchorCapture failed() {
            return new AnchorCapture(false, null);
        }
    }
}
