package dev.fugu.companion.fabric.client.jukebox;

import dev.fugu.companion.client.media.MediaGatewayState;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState;
import dev.fugu.companion.fabric.jukebox.ProgressiveRangeAudioSource;
import dev.fugu.jukebox.core.dsp.OggOpusDecoder;
import dev.fugu.jukebox.core.dsp.ParametricEqProcessor;
import dev.fugu.jukebox.core.dsp.StereoSpatializer;
import dev.fugu.jukebox.core.model.PlayerEqState;
import dev.fugu.jukebox.core.policy.EffectiveEq;
import dev.fugu.jukebox.core.policy.EqPolicy;
import dev.fugu.jukebox.core.policy.VolumeSyncModel;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.ShortBuffer;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import javax.sound.sampled.AudioFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.sounds.JOrbisAudioStream;
import net.minecraft.resources.Identifier;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.AL11;
import org.lwjgl.openal.ALC10;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dedicated off-tick OpenAL streaming audio engine for FuguJukebox (Requirements 6, 13, 14, JB-09, JB-12, JB-14).
 * Pipeline: OggOpusDecoder / JOrbisAudioStream -> 48kHz stereo float -> ParametricEqProcessor ->
 * StereoSpatializer -> VolumeSyncModel gain -> OpenAL AL_FORMAT_STEREO16 buffer queue.
 */
public final class JukeboxAudioEngine {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-jukebox");
    private static final int SAMPLE_RATE = OggOpusDecoder.OUTPUT_SAMPLE_RATE; // 48000
    private static final int NUM_AL_BUFFERS = 6;
    static final int INITIAL_PRIME_BUFFERS = 3; // ~120ms initial prime before first alSourcePlay
    private static final int TARGET_CHUNK_FRAMES = 1920; // 40ms @ 48kHz

    public record ListenerPose(
            String world,
            double x,
            double y,
            double z,
            double yawDeg,
            double mcMasterVol,
            double mcRecordsVol,
            String localPlayerUuid) {
        public static final ListenerPose DEFAULT =
                new ListenerPose("", 0.0, 0.0, 0.0, 0.0, 1.0, 1.0, "");
    }

    public record LivePosition(String world, double x, double y, double z) {}

    private final JukeboxClientState state;
    private final ProgressiveRangeAudioSource rangeSource;
    private final ConcurrentHashMap<String, ActiveStream> activeStreams = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, LivePosition> liveSessionPositions = new ConcurrentHashMap<>();
    private volatile ListenerPose listenerPose = ListenerPose.DEFAULT;
    private final AtomicInteger generation = new AtomicInteger(0);

    public JukeboxAudioEngine(JukeboxClientState state, ProgressiveRangeAudioSource rangeSource) {
        this.state = state;
        this.rangeSource = rangeSource;
    }

    public void updateListenerPose(ListenerPose pose) {
        if (pose != null) {
            this.listenerPose = pose;
        }
    }

    public void updateLivePosition(String sessionId, String world, double x, double y, double z) {
        if (sessionId != null) {
            liveSessionPositions.put(sessionId, new LivePosition(world, x, y, z));
        }
    }

    public LivePosition resolveSessionPosition(JukeboxClientState.ClientJukeboxSession session) {
        LivePosition live = liveSessionPositions.get(session.sessionId());
        if (live != null) {
            return live;
        }
        return new LivePosition(session.world(), session.x(), session.y(), session.z());
    }

    public void onSessionUpsert(JukeboxClientState.ClientJukeboxSession session) {
        if (session == null) {
            return;
        }
        // Vanilla disc interrupt streams are started deterministically by SoundEngineMixin
        if (session.mode() == JukeboxClientState.SessionMode.VANILLA_DISC) {
            ActiveStream existing = activeStreams.get(session.sessionId());
            if (existing != null) {
                existing.updateSession(session);
                existing.refreshEq(state.settings().eq(), isOwn(session));
            }
            return;
        }
        if (session.track() == null || session.audioUrl().isBlank()) {
            stopSession(session.sessionId());
            return;
        }
        ActiveStream existing = activeStreams.get(session.sessionId());
        if (existing != null && existing.matchesTrack(session)) {
            long curClock = existing.currentAudioClockMs();
            long targetPos = session.estimatedPositionMs(System.currentTimeMillis());
            boolean largeSeek = curClock >= 0L && Math.abs(curClock - targetPos) > 2_500L;
            if (!largeSeek) {
                existing.updateSession(session);
                existing.refreshEq(state.settings().eq(), isOwn(session));
                existing.refreshPauseState(session.paused());
                return;
            }
        }
        stopSession(session.sessionId());
        String activeGateway = MediaGatewayState.fetchGateway(state.mediaBaseUrl());
        Optional<URI> uri = state.resolveMediaUri(session.audioUrl(), activeGateway);
        if (uri.isEmpty()) {
            return;
        }
        int gen = generation.get();
        ActiveStream stream = ActiveStream.forOpus(this, gen, session, uri.get());
        activeStreams.put(session.sessionId(), stream);
        stream.start();
    }

    /**
     * Starts client-local vanilla music disc playback through the 10-band EQ + StereoSpatializer + VolumeSync pipeline
     * when intercepted by SoundEngineMixin during an authoritative VANILLA_DISC interrupt (JB-12).
     */
    public boolean startVanillaDiscInterrupt(
            JukeboxClientState.VanillaDiscInterrupt interrupt, Identifier oggResourcePath) {
        if (interrupt == null || oggResourcePath == null) {
            return false;
        }
        JukeboxClientState.ClientJukeboxSession session = state.session(interrupt.sessionId());
        if (session == null || session.interruptEpoch() != interrupt.interruptEpoch()) {
            return false;
        }
        // Prevent duplicate launch for the exact same session & interruptEpoch
        ActiveStream existing = activeStreams.get(interrupt.sessionId());
        if (existing != null
                && existing.isVanillaDisc()
                && existing.interruptEpoch == interrupt.interruptEpoch()
                && !existing.isStopped()) {
            return true;
        }
        stopSession(interrupt.sessionId());
        int gen = generation.get();
        ActiveStream stream = ActiveStream.forVanillaDisc(this, gen, session, interrupt, oggResourcePath);
        activeStreams.put(interrupt.sessionId(), stream);
        stream.start();
        return true;
    }

    public void stopSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        liveSessionPositions.remove(sessionId);
        ActiveStream removed = activeStreams.remove(sessionId);
        if (removed != null) {
            removed.stop();
        }
    }

    public void stopAll() {
        generation.incrementAndGet();
        liveSessionPositions.clear();
        for (Map.Entry<String, ActiveStream> entry : activeStreams.entrySet()) {
            entry.getValue().stop();
        }
        activeStreams.clear();
    }

    public void refreshAllEq() {
        PlayerEqState eqState = state.settings().eq();
        for (ActiveStream stream : activeStreams.values()) {
            stream.refreshEq(eqState, isOwn(stream.session()));
        }
    }

    public void refreshAllVolumes() {
        for (ActiveStream stream : activeStreams.values()) {
            stream.requestVolumeRefresh();
        }
    }

    public long audioClockMs(String sessionId, long nowClientMs) {
        ActiveStream stream = activeStreams.get(sessionId);
        if (stream != null) {
            long clk = stream.currentAudioClockMs();
            if (clk >= 0L) {
                return clk;
            }
        }
        JukeboxClientState.ClientJukeboxSession session = state.session(sessionId);
        return session == null ? 0L : session.estimatedPositionMs(nowClientMs);
    }

    public boolean isOwn(JukeboxClientState.ClientJukeboxSession session) {
        if (session == null) {
            return false;
        }
        String local = listenerPose.localPlayerUuid();
        if (local == null || local.isBlank() || session.ownerUuid() == null || session.ownerUuid().isBlank()) {
            return false;
        }
        return local.equalsIgnoreCase(session.ownerUuid());
    }

    private float computeGain(JukeboxClientState.ClientJukeboxSession session, boolean vanillaDisc, double fade) {
        ListenerPose pose = this.listenerPose;
        LivePosition pos = resolveSessionPosition(session);
        if (!JukeboxClientState.worldsMatch(pos.world(), pose.world())) {
            return 0.0f;
        }
        boolean own = isOwn(session);
        double g;
        if (vanillaDisc) {
            g =
                    state.volumeController()
                            .computeFinalGain(pose.mcMasterVol(), pose.mcRecordsVol(), own, 1.0, fade);
        } else {
            g = state.volumeController().computeFinalGain(pose.mcMasterVol(), own, 1.0, fade);
        }
        return (float) VolumeSyncModel.clamp01(g);
    }

    private static boolean hasOpenAlContext() {
        try {
            return ALC10.alcGetCurrentContext() != 0L;
        } catch (Throwable t) {
            return false;
        }
    }

    private static final class ActiveStream {
        private final JukeboxAudioEngine engine;
        private final int engineGen;
        private volatile JukeboxClientState.ClientJukeboxSession session;
        private final boolean vanillaDisc;
        private final long interruptEpoch;
        private final URI opusUri;
        private final Identifier discOggPath;
        private final ParametricEqProcessor eqProcessor = new ParametricEqProcessor(SAMPLE_RATE);
        private final AtomicBoolean stopped = new AtomicBoolean(false);
        private final AtomicBoolean volumeDirty = new AtomicBoolean(true);
        private final AtomicLong playedFramesBase = new AtomicLong(0L);
        private final AtomicLong currentClockMs = new AtomicLong(-1L);
        private volatile boolean desiredPaused;
        private boolean primed;
        private boolean finished;
        private volatile ProgressiveRangeAudioSource.StreamHandle rangeHandle;
        private volatile Thread workerThread;

        private ActiveStream(
                JukeboxAudioEngine engine,
                int engineGen,
                JukeboxClientState.ClientJukeboxSession session,
                boolean vanillaDisc,
                long interruptEpoch,
                URI opusUri,
                Identifier discOggPath) {
            this.engine = engine;
            this.engineGen = engineGen;
            this.session = session;
            this.vanillaDisc = vanillaDisc;
            this.interruptEpoch = interruptEpoch;
            this.opusUri = opusUri;
            this.discOggPath = discOggPath;
            this.desiredPaused = session.paused();
            refreshEq(engine.state.settings().eq(), engine.isOwn(session));
        }

        static ActiveStream forOpus(
                JukeboxAudioEngine engine,
                int gen,
                JukeboxClientState.ClientJukeboxSession session,
                URI opusUri) {
            return new ActiveStream(engine, gen, session, false, 0L, opusUri, null);
        }

        static ActiveStream forVanillaDisc(
                JukeboxAudioEngine engine,
                int gen,
                JukeboxClientState.ClientJukeboxSession session,
                JukeboxClientState.VanillaDiscInterrupt interrupt,
                Identifier oggPath) {
            return new ActiveStream(engine, gen, session, true, interrupt.interruptEpoch(), null, oggPath);
        }

        JukeboxClientState.ClientJukeboxSession session() {
            return session;
        }

        boolean isVanillaDisc() {
            return vanillaDisc;
        }

        boolean isStopped() {
            return stopped.get();
        }

        boolean matchesTrack(JukeboxClientState.ClientJukeboxSession incoming) {
            if (vanillaDisc || session.track() == null || incoming.track() == null) {
                return false;
            }
            return session.track().audioHash().equals(incoming.track().audioHash())
                    && session.track().trackId().equals(incoming.track().trackId());
        }

        void updateSession(JukeboxClientState.ClientJukeboxSession incoming) {
            this.session = incoming;
            this.desiredPaused = incoming.paused();
            this.volumeDirty.set(true);
        }

        void refreshPauseState(boolean paused) {
            this.desiredPaused = paused;
        }

        void refreshEq(PlayerEqState listenerEq, boolean isOwn) {
            EffectiveEq eff = EqPolicy.resolveEffectiveStages(isOwn, listenerEq, session.emitterEq());
            eqProcessor.setEffectiveEq(eff);
        }

        void requestVolumeRefresh() {
            volumeDirty.set(true);
        }

        long currentAudioClockMs() {
            return currentClockMs.get();
        }

        void start() {
            String shortId =
                    session.sessionId().length() > 8 ? session.sessionId().substring(0, 8) : session.sessionId();
            Thread t = new Thread(this::runLoop, "fugu-jb-audio-" + shortId);
            t.setDaemon(true);
            this.workerThread = t;
            t.start();
        }

        void stop() {
            if (!stopped.compareAndSet(false, true)) {
                return;
            }
            ProgressiveRangeAudioSource.StreamHandle handle = this.rangeHandle;
            if (handle != null) {
                try {
                    handle.close();
                } catch (IOException ignored) {
                }
            }
            Thread t = this.workerThread;
            if (t != null) {
                t.interrupt();
            }
        }

        private void runLoop() {
            int alSource = 0;
            int[] alBuffers = new int[NUM_AL_BUFFERS];
            int[] bufferFrames = new int[NUM_AL_BUFFERS];
            ShortBuffer pcmNative = null;
            try {
                if (stopped.get() || engineGen != engine.generation.get()) {
                    return;
                }
                boolean alAvailable = hasOpenAlContext();
                if (alAvailable) {
                    alSource = AL10.alGenSources();
                    if (alSource == 0) {
                        alAvailable = false;
                    } else {
                        for (int i = 0; i < NUM_AL_BUFFERS; i++) {
                            alBuffers[i] = AL10.alGenBuffers();
                        }
                        AL10.alSourcei(alSource, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE);
                        AL10.alSource3f(alSource, AL10.AL_POSITION, 0f, 0f, 0f);
                        AL10.alSourcef(alSource, AL10.AL_PITCH, 1.0f);
                        AL10.alSourcef(alSource, AL10.AL_ROLLOFF_FACTOR, 0.0f);
                        AL10.alSourcef(alSource, AL10.AL_GAIN, engine.computeGain(session, vanillaDisc, 1.0));
                    }
                }
                pcmNative = MemoryUtil.memAllocShort(TARGET_CHUNK_FRAMES * 2 * 4);
                if (vanillaDisc) {
                    streamVanillaDisc(alAvailable, alSource, alBuffers, bufferFrames, pcmNative);
                } else {
                    streamOpus(alAvailable, alSource, alBuffers, bufferFrames, pcmNative);
                }
            } catch (Throwable t) {
                if (!stopped.get()) {
                    LOG.debug(
                            "jukebox audio stream ended session={} err={}",
                            session.sessionId(),
                            t.getClass().getSimpleName());
                }
            } finally {
                ProgressiveRangeAudioSource.StreamHandle handle = this.rangeHandle;
                this.rangeHandle = null;
                if (handle != null) {
                    try {
                        handle.close();
                    } catch (IOException ignored) {
                    }
                }
                if (pcmNative != null) {
                    MemoryUtil.memFree(pcmNative);
                }
                cleanupOpenAl(alSource, alBuffers);
                engine.activeStreams.remove(session.sessionId(), this);
            }
        }

        private void streamOpus(
                boolean alAvailable,
                int alSource,
                int[] alBuffers,
                int[] bufferFrames,
                ShortBuffer pcmNative)
                throws IOException {
            String hash = session.track() == null ? "" : session.track().audioHash();
            String sid = session.sessionId();
            ProgressiveRangeAudioSource.StreamHandle handle =
                    engine.rangeSource.openAudio(hash, opusUri, () -> engine.state.audioToken(sid));
            this.rangeHandle = handle;
            long startOffsetMs = Math.max(0L, session.estimatedPositionMs(System.currentTimeMillis()));
            long framesToSkip = (startOffsetMs * SAMPLE_RATE) / 1000L;
            primed = false;
            finished = false;
            eqProcessor.reset();
            try (OggOpusDecoder decoder = new OggOpusDecoder(handle.stream())) {
                long skippedFrames = 0L;
                while (!stopped.get() && skippedFrames < framesToSkip) {
                    float[] skipped = decoder.decodeNextFrame();
                    if (skipped == null) {
                        return;
                    }
                    skippedFrames += skipped.length / 2;
                }
                long baseMs = (skippedFrames * 1000L) / SAMPLE_RATE;
                playedFramesBase.set(0L);
                currentClockMs.set(baseMs);

                float[] accum = new float[TARGET_CHUNK_FRAMES * 2];
                int accumFloats = 0;
                short[] pcmScratch = new short[TARGET_CHUNK_FRAMES * 2];

                while (!stopped.get() && engineGen == engine.generation.get()) {
                    float[] frame = decoder.decodeNextFrame();
                    if (frame == null) {
                        if (accumFloats > 0) {
                            pushAudioBlock(
                                    alAvailable,
                                    alSource,
                                    alBuffers,
                                    bufferFrames,
                                    accum,
                                    accumFloats / 2,
                                    pcmScratch,
                                    pcmNative,
                                    baseMs);
                            accumFloats = 0;
                        }
                        break;
                    }
                    int offset = 0;
                    while (offset < frame.length && !stopped.get()) {
                        int space = accum.length - accumFloats;
                        int copy = Math.min(space, frame.length - offset);
                        System.arraycopy(frame, offset, accum, accumFloats, copy);
                        accumFloats += copy;
                        offset += copy;
                        if (accumFloats >= accum.length) {
                            pushAudioBlock(
                                    alAvailable,
                                    alSource,
                                    alBuffers,
                                    bufferFrames,
                                    accum,
                                    accumFloats / 2,
                                    pcmScratch,
                                    pcmNative,
                                    baseMs);
                            accumFloats = 0;
                        }
                    }
                }
                drainPlayingSource(alAvailable, alSource, alBuffers, bufferFrames, baseMs);
            }
        }

        private void streamVanillaDisc(
                boolean alAvailable,
                int alSource,
                int[] alBuffers,
                int[] bufferFrames,
                ShortBuffer pcmNative)
                throws IOException {
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.getResourceManager() == null) {
                return;
            }
            primed = false;
            finished = false;
            eqProcessor.reset();
            playedFramesBase.set(0L);
            currentClockMs.set(0L);
            try (InputStream raw = client.getResourceManager().open(discOggPath);
                    JOrbisAudioStream vorbis = new JOrbisAudioStream(raw)) {
                AudioFormat fmt = vorbis.getFormat();
                int srcChannels = Math.max(1, fmt.getChannels());
                double srcRate = fmt.getSampleRate() > 0f ? fmt.getSampleRate() : SAMPLE_RATE;
                FloatArrayList rawSamples = new FloatArrayList(8192);
                float[] accum = new float[TARGET_CHUNK_FRAMES * 2];
                short[] pcmScratch = new short[TARGET_CHUNK_FRAMES * 2];
                int accumFloats = 0;
                double resampleStep = srcRate / (double) SAMPLE_RATE;
                double srcCursor = 0.0;
                float prevL = 0f;
                float prevR = 0f;

                while (!stopped.get() && engineGen == engine.generation.get()) {
                    rawSamples.clear();
                    boolean more = vorbis.readChunk(rawSamples::add);
                    int sampleCount = rawSamples.size();
                    int srcFrames = sampleCount / srcChannels;
                    if (srcFrames > 0) {
                        while (srcCursor < srcFrames && !stopped.get()) {
                            int i0 = (int) Math.floor(srcCursor);
                            double frac = srcCursor - i0;
                            float l0 = i0 < 0 ? prevL : rawSamples.getFloat(i0 * srcChannels);
                            float r0 =
                                    i0 < 0
                                            ? prevR
                                            : (srcChannels >= 2
                                                    ? rawSamples.getFloat(i0 * srcChannels + 1)
                                                    : l0);
                            int i1 = Math.min(srcFrames - 1, i0 + 1);
                            float l1 = rawSamples.getFloat(i1 * srcChannels);
                            float r1 =
                                    srcChannels >= 2 ? rawSamples.getFloat(i1 * srcChannels + 1) : l1;
                            accum[accumFloats++] = (float) (l0 + frac * (l1 - l0));
                            accum[accumFloats++] = (float) (r0 + frac * (r1 - r0));
                            srcCursor += resampleStep;
                            if (accumFloats >= accum.length) {
                                pushAudioBlock(
                                        alAvailable,
                                        alSource,
                                        alBuffers,
                                        bufferFrames,
                                        accum,
                                        accumFloats / 2,
                                        pcmScratch,
                                        pcmNative,
                                        0L);
                                accumFloats = 0;
                            }
                        }
                        prevL = rawSamples.getFloat((srcFrames - 1) * srcChannels);
                        prevR =
                                srcChannels >= 2
                                        ? rawSamples.getFloat((srcFrames - 1) * srcChannels + 1)
                                        : prevL;
                        srcCursor -= srcFrames;
                    }
                    if (!more) {
                        break;
                    }
                }
                if (accumFloats > 0 && !stopped.get()) {
                    pushAudioBlock(
                            alAvailable,
                            alSource,
                            alBuffers,
                            bufferFrames,
                            accum,
                            accumFloats / 2,
                            pcmScratch,
                            pcmNative,
                            0L);
                }
                drainPlayingSource(alAvailable, alSource, alBuffers, bufferFrames, 0L);
            }
        }

        private void pushAudioBlock(
                boolean alAvailable,
                int alSource,
                int[] alBuffers,
                int[] bufferFrames,
                float[] stereoFloat,
                int stereoFrames,
                short[] pcmScratch,
                ShortBuffer pcmNative,
                long baseMs) {
            if (stereoFrames <= 0) {
                return;
            }
            // 1. 10-band parametric EQ + soft limiter
            eqProcessor.processInterleaved(stereoFloat, 0, stereoFrames);

            // 2. 48m smooth attenuation + head-yaw stereo panning/crossfeed
            JukeboxClientState.ClientJukeboxSession snap = this.session;
            ListenerPose pose = engine.listenerPose;
            LivePosition pos = engine.resolveSessionPosition(snap);
            StereoSpatializer.StereoGains gains =
                    JukeboxClientState.worldsMatch(pos.world(), pose.world())
                            ? StereoSpatializer.computeGains(
                                    pos.x(),
                                    pos.y(),
                                    pos.z(),
                                    pose.x(),
                                    pose.y(),
                                    pose.z(),
                                    pose.yawDeg(),
                                    snap.maxRange() > 0.0
                                            ? snap.maxRange()
                                            : StereoSpatializer.DEFAULT_MAX_DISTANCE_METERS)
                            : StereoSpatializer.StereoGains.SILENT;
            StereoSpatializer.apply(gains, stereoFloat, 0, stereoFrames);

            if (!alAvailable || alSource == 0) {
                // Headless pacing without OpenAL
                sleepQuiet((stereoFrames * 1000L) / SAMPLE_RATE);
                long totalFrames = playedFramesBase.addAndGet(stereoFrames);
                currentClockMs.set(baseMs + (totalFrames * 1000L) / SAMPLE_RATE);
                return;
            }

            // 3. Convert to PCM16 stereo
            int sampleCount = stereoFrames * 2;
            ParametricEqProcessor.floatToPcm16(stereoFloat, 0, pcmScratch, 0, sampleCount);

            // 4. Reclaim any finished buffers (prevents replaying processed buffers after underrun) & acquire a free slot
            if (!hasOpenAlContext()) {
                return;
            }
            unqueueProcessedBuffers(alSource, alBuffers, bufferFrames, baseMs);
            int slotIdx = findFreeBufferSlot(bufferFrames);
            if (slotIdx < 0) {
                slotIdx = waitAndUnqueueBuffer(alSource, alBuffers, bufferFrames, baseMs);
                if (slotIdx < 0 || stopped.get()) {
                    return;
                }
            }

            // 5. Upload buffer & queue onto OpenAL source
            if (!hasOpenAlContext()) {
                return;
            }
            int bufId = alBuffers[slotIdx];
            bufferFrames[slotIdx] = stereoFrames;
            pcmNative.clear();
            pcmNative.put(pcmScratch, 0, sampleCount);
            pcmNative.flip();
            AL10.alBufferData(bufId, AL10.AL_FORMAT_STEREO16, pcmNative, SAMPLE_RATE);
            AL10.alSourceQueueBuffers(alSource, bufId);
            if (!primed && AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_QUEUED) >= INITIAL_PRIME_BUFFERS) {
                primed = true;
            }
            applyLiveSourceState(alSource, baseMs);
        }

        private int waitAndUnqueueBuffer(int alSource, int[] alBuffers, int[] bufferFrames, long baseMs) {
            while (!stopped.get() && engineGen == engine.generation.get() && hasOpenAlContext()) {
                unqueueProcessedBuffers(alSource, alBuffers, bufferFrames, baseMs);
                int freeSlot = findFreeBufferSlot(bufferFrames);
                if (freeSlot >= 0) {
                    return freeSlot;
                }
                applyLiveSourceState(alSource, baseMs);
                sleepQuiet(12L);
            }
            return -1;
        }

        private void drainPlayingSource(boolean alAvailable, int alSource, int[] alBuffers, int[] bufferFrames, long baseMs) {
            if (!alAvailable || alSource == 0 || !hasOpenAlContext()) {
                finished = true;
                return;
            }
            int initialQueued = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_QUEUED);
            if (initialQueued <= 0) {
                finished = true;
                return;
            }
            // Very short track reached EOF before INITIAL_PRIME_BUFFERS: prime now so it plays cleanly
            if (!primed) {
                primed = true;
            }
            while (!stopped.get() && engineGen == engine.generation.get() && hasOpenAlContext()) {
                unqueueProcessedBuffers(alSource, alBuffers, bufferFrames, baseMs);
                int queued = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_QUEUED);
                int processed = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_PROCESSED);
                int stateAl = AL10.alGetSourcei(alSource, AL10.AL_SOURCE_STATE);
                if (queued <= 0 || (!desiredPaused && stateAl == AL10.AL_STOPPED && processed >= queued)) {
                    if (processed > 0) {
                        unqueueProcessedBuffers(alSource, alBuffers, bufferFrames, baseMs);
                    }
                    finished = true;
                    break;
                }
                applyLiveSourceState(alSource, baseMs);
                sleepQuiet(20L);
            }
        }

        private int unqueueProcessedBuffers(int alSource, int[] alBuffers, int[] bufferFrames, long baseMs) {
            int processed = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_PROCESSED);
            int unqueuedCount = 0;
            while (processed-- > 0) {
                int unqueued = AL10.alSourceUnqueueBuffers(alSource);
                unqueuedCount++;
                for (int i = 0; i < alBuffers.length; i++) {
                    if (alBuffers[i] == unqueued) {
                        playedFramesBase.addAndGet(bufferFrames[i]);
                        bufferFrames[i] = 0;
                        break;
                    }
                }
            }
            if (unqueuedCount > 0) {
                updateAudioClock(alSource, baseMs);
            }
            return unqueuedCount;
        }

        private static int findFreeBufferSlot(int[] bufferFrames) {
            for (int i = 0; i < bufferFrames.length; i++) {
                if (bufferFrames[i] == 0) {
                    return i;
                }
            }
            return -1;
        }

        private void applyLiveSourceState(int alSource, long baseMs) {
            if (!hasOpenAlContext()) {
                return;
            }
            float gain = engine.computeGain(session, vanillaDisc, 1.0);
            AL10.alSourcef(alSource, AL10.AL_GAIN, gain);
            volumeDirty.set(false);
            if (!primed) {
                updateAudioClock(alSource, baseMs);
                return;
            }
            int st = AL10.alGetSourcei(alSource, AL10.AL_SOURCE_STATE);
            if (desiredPaused) {
                if (st == AL10.AL_PLAYING) {
                    AL10.alSourcePause(alSource);
                }
            } else if (!finished) {
                if (st == AL10.AL_INITIAL || st == AL10.AL_PAUSED) {
                    AL10.alSourcePlay(alSource);
                } else if (st == AL10.AL_STOPPED) {
                    // Restart only on unexpected underrun when fresh unplayed buffers are queued
                    int queued = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_QUEUED);
                    int processed = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_PROCESSED);
                    if (queued > 0 && processed == 0) {
                        AL10.alSourcePlay(alSource);
                    }
                }
            }
            updateAudioClock(alSource, baseMs);
        }

        private void updateAudioClock(int alSource, long baseMs) {
            if (!hasOpenAlContext()) {
                return;
            }
            int sampleOffset = Math.max(0, AL10.alGetSourcei(alSource, AL11.AL_SAMPLE_OFFSET));
            long totalFrames = playedFramesBase.get() + sampleOffset;
            currentClockMs.set(baseMs + (totalFrames * 1000L) / SAMPLE_RATE);
        }

        private static void cleanupOpenAl(int alSource, int[] alBuffers) {
            if (!hasOpenAlContext()) {
                return;
            }
            try {
                if (alSource != 0) {
                    AL10.alSourceStop(alSource);
                    int queued = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_QUEUED);
                    while (queued-- > 0) {
                        AL10.alSourceUnqueueBuffers(alSource);
                    }
                    AL10.alDeleteSources(alSource);
                }
                for (int buf : alBuffers) {
                    if (buf != 0) {
                        AL10.alDeleteBuffers(buf);
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        private static void sleepQuiet(long ms) {
            if (ms <= 0L) {
                return;
            }
            try {
                Thread.sleep(ms);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
