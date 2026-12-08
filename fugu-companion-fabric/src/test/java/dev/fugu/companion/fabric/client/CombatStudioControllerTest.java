package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatMotionCodec;
import dev.fugu.companion.client.combat.CombatMotionCodec.MotionCommand;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CutinEvent;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.CameraSample;
import dev.fugu.companion.client.combat.motion.MotionTimelineLibrary;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CombatStudioControllerTest {
    @Test
    void codecCommandsDriveStudioPlaybackAndFrameEvaluation() {
        CombatStudioEngine engine = new CombatStudioEngine();
        List<String> messages = new ArrayList<>();
        CombatStudioEngine.Host host =
                new CombatStudioEngine.Host() {
                    @Override
                    public void tell(String message) {
                        messages.add(message);
                    }

                    @Override
                    public void playSound(String soundId, float volume, float pitch) {}

                    @Override
                    public boolean canCaptureScreenshot() {
                        return false;
                    }

                    @Override
                    public void requestScreenshot(
                            Path outFile, Runnable onSaved, Consumer<Throwable> onError) {}
                };

        engine.handleCommand(null, "", roundTrip(MotionCommand.studioOn()), host);
        assertTrue(engine.isStudioMode());
        assertTrue(engine.isActive());

        engine.handleCommand(null, "", roundTrip(MotionCommand.play("hunter_ult", 0.5f)), host);
        assertTrue(engine.isPlaying());
        assertNotNull(engine.activeClip());
        assertEquals("hunter_ult", engine.activeClip().id());
        assertEquals(0.5f, engine.playbackSpeed(), 1.0e-5f);

        engine.handleCommand(null, "", roundTrip(MotionCommand.frame(14)), host);
        assertFalse(engine.isPlaying());
        assertTrue(engine.isPaused());
        assertEquals(14.0, engine.currentFrame(), 1.0e-6);
        assertNotNull(engine.activeCutin());
        assertEquals("百獣の斉射", engine.activeCutin().title());
        assertTrue(engine.activeFovDelta(false) < 0f);
        assertEquals(0f, engine.activeFovDelta(true), 1.0e-6f);

        engine.handleCommand(null, "", roundTrip(MotionCommand.speed(2.0f)), host);
        assertEquals(2.0f, engine.playbackSpeed(), 1.0e-5f);

        engine.handleCommand(null, "", roundTrip(MotionCommand.stop()), host);
        assertEquals(0.0, engine.currentFrame(), 1.0e-6);
        assertTrue(engine.isStudioMode());

        engine.handleCommand(null, "", roundTrip(MotionCommand.studioOff()), host);
        assertFalse(engine.isStudioMode());
        assertFalse(engine.isActive());
        assertNull(engine.activeClip());
        assertNull(engine.activeCutin());
        assertEquals(CameraSample.ZERO, engine.activeCameraSample());
        assertTrue(messages.size() >= 2);
    }

    @Test
    void reloadCommandHotReloadsCustomJsonAndRestoresDefault(@TempDir Path gameDir)
            throws Exception {
        CombatStudioEngine engine = new CombatStudioEngine();
        engine.configureForGameDir(gameDir, "");
        engine.handleCommand(
                gameDir, "", roundTrip(MotionCommand.studioOn()), CombatStudioEngine.NOOP_HOST);
        engine.handleCommand(
                gameDir,
                "",
                roundTrip(MotionCommand.play("hunter_ult", 1.0f)),
                CombatStudioEngine.NOOP_HOST);
        engine.handleCommand(
                gameDir, "", roundTrip(MotionCommand.frame(14)), CombatStudioEngine.NOOP_HOST);
        assertEquals("百獣の斉射", engine.activeCutin().title());

        Path motionsDir = MotionTimelineLibrary.resolvePrimaryDir(gameDir);
        Files.createDirectories(motionsDir);
        Path overrideFile = motionsDir.resolve("hunter_ult.json");
        String baseJson;
        try (InputStream in =
                MotionTimelineLibrary.class.getResourceAsStream(
                        MotionTimelineLibrary.BUNDLED_RESOURCE_PREFIX + "hunter_ult.json")) {
            assertNotNull(in);
            baseJson = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String modified =
                baseJson.replace("\"title\": \"百獣の斉射\"", "\"title\": \"百獣の斉射【改】\"");
        Files.writeString(overrideFile, modified, StandardCharsets.UTF_8);

        long prevReloads = engine.reloadCount();
        engine.handleCommand(
                gameDir, "", roundTrip(MotionCommand.reload()), CombatStudioEngine.NOOP_HOST);
        assertTrue(engine.reloadCount() > prevReloads);
        assertNotNull(engine.activeCutin());
        assertEquals("百獣の斉射【改】", engine.activeCutin().title());

        Files.deleteIfExists(overrideFile);
        engine.handleCommand(
                gameDir, "", roundTrip(MotionCommand.reload()), CombatStudioEngine.NOOP_HOST);
        assertEquals("百獣の斉射", engine.activeCutin().title());
    }

    @Test
    void captureCommandStepsThroughKeyframesAndCompletes(@TempDir Path gameDir) {
        CombatStudioEngine engine = new CombatStudioEngine();
        List<Path> saved = new ArrayList<>();
        CombatStudioEngine.Host host =
                new CombatStudioEngine.Host() {
                    @Override
                    public void tell(String message) {}

                    @Override
                    public void playSound(String soundId, float volume, float pitch) {}

                    @Override
                    public boolean canCaptureScreenshot() {
                        return true;
                    }

                    @Override
                    public void requestScreenshot(
                            Path outFile, Runnable onSaved, Consumer<Throwable> onError) {
                        saved.add(outFile);
                        onSaved.run();
                    }
                };

        int expectedFrames =
                new MotionTimelineLibrary().get("hunter_ult").orElseThrow().keyFrames().size();
        assertTrue(expectedFrames >= 14, "Expected V2 dense keyframes for hunter_ult");
        engine.handleCommand(
                gameDir, "", roundTrip(MotionCommand.capture("hunter_ult", "")), host);
        for (int i = 0; i < expectedFrames * 4 + 4 && engine.lastCaptureCount() < expectedFrames; i++) {
            engine.tick(gameDir, "", host);
        }
        assertEquals(expectedFrames, engine.lastCaptureCount());
        assertEquals(expectedFrames, saved.size());
        assertNotNull(engine.lastCaptureDir());
        assertTrue(engine.lastCaptureDir().toString().contains("fugu-studio"));
    }

    @Test
    void captureSanitizesTraversalTagsAndRefusesPathsOutsideStudioRoot(@TempDir Path gameDir) {
        assertEquals("evil", CombatStudioEngine.sanitizeTag("../../evil"));
        assertEquals("", CombatStudioEngine.sanitizeTag("../.."));
        assertEquals("abcd", CombatStudioEngine.sanitizeTag("a/b\\c.d"));
        assertEquals("v1_test-2", CombatStudioEngine.sanitizeTag("v1_test-2"));
        assertEquals(32, CombatStudioEngine.sanitizeTag("a".repeat(50)).length());

        Path studioRoot = CombatStudioEngine.studioRoot(gameDir);
        assertFalse(CombatStudioEngine.isWithinStudioRoot(studioRoot, studioRoot));
        assertFalse(
                CombatStudioEngine.isWithinStudioRoot(
                        studioRoot, studioRoot.resolve("..").resolve("evil.png")));
        assertTrue(
                CombatStudioEngine.isWithinStudioRoot(
                        studioRoot, studioRoot.resolve("clip").resolve("f00.png")));

        assertThrows(
                SecurityException.class,
                () ->
                        CombatStudioController.verifyCaptureOutputPath(
                                gameDir, studioRoot.resolve("..").resolve("escape.png")));
        assertThrows(
                SecurityException.class,
                () -> CombatStudioController.verifyCaptureOutputPath(gameDir, studioRoot));
        Path validOut =
                CombatStudioController.verifyCaptureOutputPath(
                        gameDir, studioRoot.resolve("20261204-hunter_ult-tag").resolve("f00.png"));
        assertTrue(validOut.startsWith(studioRoot.toAbsolutePath().normalize()));

        CombatStudioEngine engine = new CombatStudioEngine();
        List<Path> saved = new ArrayList<>();
        CombatStudioEngine.Host host =
                new CombatStudioEngine.Host() {
                    @Override
                    public void tell(String message) {}

                    @Override
                    public void playSound(String soundId, float volume, float pitch) {}

                    @Override
                    public boolean canCaptureScreenshot() {
                        return true;
                    }

                    @Override
                    public void requestScreenshot(
                            Path outFile, Runnable onSaved, Consumer<Throwable> onError) {
                        saved.add(outFile);
                        onSaved.run();
                    }
                };

        int expectedFrames =
                new MotionTimelineLibrary().get("hunter_ult").orElseThrow().keyFrames().size();
        engine.handleCommand(
                gameDir, "", roundTrip(MotionCommand.capture("hunter_ult", "../../evil")), host);
        for (int i = 0; i < expectedFrames * 4 + 4 && engine.lastCaptureCount() < expectedFrames; i++) {
            engine.tick(gameDir, "", host);
        }
        assertEquals(expectedFrames, engine.lastCaptureCount());
        Path dir = engine.lastCaptureDir();
        assertNotNull(dir);
        assertTrue(dir.toAbsolutePath().normalize().startsWith(studioRoot));
        assertTrue(dir.getFileName().toString().endsWith("-hunter_ult-evil"));
        for (Path p : saved) {
            assertTrue(p.toAbsolutePath().normalize().startsWith(studioRoot));
        }
    }

    @Test
    void captureIgnoresStaleCallbacksAfterStopStudioOffRestartAndReset(@TempDir Path gameDir) {
        CombatStudioEngine engine = new CombatStudioEngine();
        List<Runnable> pendingSaved = new ArrayList<>();
        List<Consumer<Throwable>> pendingErrors = new ArrayList<>();
        List<Path> requestedFiles = new ArrayList<>();
        CombatStudioEngine.Host host =
                new CombatStudioEngine.Host() {
                    @Override
                    public void tell(String message) {}

                    @Override
                    public void playSound(String soundId, float volume, float pitch) {}

                    @Override
                    public boolean canCaptureScreenshot() {
                        return true;
                    }

                    @Override
                    public void requestScreenshot(
                            Path outFile, Runnable onSaved, Consumer<Throwable> onError) {
                        requestedFiles.add(outFile);
                        pendingSaved.add(onSaved);
                        pendingErrors.add(onError);
                    }
                };

        // 1. Start capture, wait 2 frames + 1 request -> callback 0 pending
        engine.handleCommand(
                gameDir, "", roundTrip(MotionCommand.capture("hunter_ult", "first")), host);
        for (int i = 0; i < 4 && pendingSaved.isEmpty(); i++) {
            engine.tick(gameDir, "", host);
        }
        assertEquals(1, pendingSaved.size());
        Runnable staleAfterStop = pendingSaved.get(0);

        // STOP invalidates callback 0
        engine.handleCommand(gameDir, "", roundTrip(MotionCommand.stop()), host);
        staleAfterStop.run();
        assertEquals(0, engine.lastCaptureCount());

        // 2. Start another capture, interrupt with STUDIO_OFF -> stale callback ignored
        engine.handleCommand(
                gameDir, "", roundTrip(MotionCommand.capture("hunter_ult", "second")), host);
        for (int i = 0; i < 4 && pendingSaved.size() < 2; i++) {
            engine.tick(gameDir, "", host);
        }
        assertEquals(2, pendingSaved.size());
        Runnable staleAfterOff = pendingSaved.get(1);
        engine.handleCommand(gameDir, "", roundTrip(MotionCommand.studioOff()), host);
        staleAfterOff.run();
        assertFalse(engine.isActive());

        // 3. Start capture A, supersede with capture B -> A's callback must not pollute B
        engine.handleCommand(
                gameDir, "", roundTrip(MotionCommand.capture("hunter_ult", "runA")), host);
        for (int i = 0; i < 4 && pendingSaved.size() < 3; i++) {
            engine.tick(gameDir, "", host);
        }
        assertEquals(3, pendingSaved.size());
        Runnable staleFromRunA = pendingSaved.get(2);
        Consumer<Throwable> staleErrFromRunA = pendingErrors.get(2);

        engine.handleCommand(
                gameDir, "", roundTrip(MotionCommand.capture("hunter_ult", "runB")), host);
        // Fire stale callback/error from runA while runB is waiting before slot 0
        staleFromRunA.run();
        staleErrFromRunA.accept(new RuntimeException("late failure"));
        // RunB should still complete all keyframe captures cleanly on its own
        int expectedFrames =
                new MotionTimelineLibrary().get("hunter_ult").orElseThrow().keyFrames().size();
        int nextCallbackIdx = 3;
        for (int i = 0; i < expectedFrames * 4 + 4 && engine.lastCaptureCount() < expectedFrames; i++) {
            engine.tick(gameDir, "", host);
            while (nextCallbackIdx < pendingSaved.size()) {
                pendingSaved.get(nextCallbackIdx++).run();
            }
        }
        assertEquals(expectedFrames, engine.lastCaptureCount());
        for (Path f : engine.lastCapturedFiles()) {
            assertTrue(f.getParent().getFileName().toString().endsWith("-runB"));
        }

        // 4. Start capture, call reset(), fire stale callback -> stays reset
        int beforeResetCalls = pendingSaved.size();
        engine.handleCommand(
                gameDir, "", roundTrip(MotionCommand.capture("hunter_ult", "runC")), host);
        for (int i = 0; i < 4 && pendingSaved.size() == beforeResetCalls; i++) {
            engine.tick(gameDir, "", host);
        }
        assertTrue(pendingSaved.size() > beforeResetCalls);
        Runnable staleAfterReset = pendingSaved.get(pendingSaved.size() - 1);
        engine.reset();
        staleAfterReset.run();
        assertFalse(engine.isActive());
        assertEquals(0, engine.lastCaptureCount());
        assertTrue(engine.lastCapturedFiles().isEmpty());
    }

    @Test
    void overlayHardensHexColorAndRespectsReduceMotionAndEngineHandlesBadMotionDir(
            @TempDir Path gameDir) {
        assertEquals(0xFFFFB830, CombatStudioOverlay.parseHexColor("#FFB830", 0xFF000000));
        assertEquals(0x80FFB830, CombatStudioOverlay.parseHexColor("#80FFB830", 0xFF000000));
        assertEquals(0xFF123456, CombatStudioOverlay.parseHexColor("#-12345", 0xFF123456));
        assertEquals(0xFF123456, CombatStudioOverlay.parseHexColor("#+12345", 0xFF123456));
        assertEquals(0xFF123456, CombatStudioOverlay.parseHexColor("#-1234567", 0xFF123456));
        assertEquals(0xFF123456, CombatStudioOverlay.parseHexColor("#GGGGGG", 0xFF123456));

        assertEquals(0f, CombatStudioOverlay.effectiveBarRatio(0.24f, true), 1.0e-6f);
        assertEquals(0.24f, CombatStudioOverlay.effectiveBarRatio(0.24f, false), 1.0e-6f);

        CombatStudioEngine engine = new CombatStudioEngine();
        String badDir = "invalid\u0000path*?<>|";
        engine.tick(gameDir, badDir, CombatStudioEngine.NOOP_HOST);
        engine.tick(gameDir, badDir, CombatStudioEngine.NOOP_HOST);
        assertFalse(engine.library().lastErrors().isEmpty());
    }

    @Test
    void shouldHideOtherHudRequiresNoOpenScreenAndActiveCutin() {
        CutinEvent cutin = new CutinEvent("ult", 0.0, 40.0, "百獣の斉射", "ULT", 0.14f, "#FFB830", 0.4f, "closeup");
        assertTrue(CombatStudioOverlay.shouldHideOtherHud(false, cutin));
        assertFalse(CombatStudioOverlay.shouldHideOtherHud(true, cutin));
        assertFalse(CombatStudioOverlay.shouldHideOtherHud(false, null));
        assertFalse(CombatStudioOverlay.shouldHideOtherHud(true, null));
    }

    private static MotionCommand roundTrip(MotionCommand cmd) {
        return CombatMotionCodec.decode(CombatMotionCodec.encode(cmd));
    }
}
