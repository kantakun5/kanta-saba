package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatMotionCodec.MotionCommand;
import dev.fugu.companion.client.combat.motion.MotionTimeline;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CutinEvent;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.CameraSample;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import dev.fugu.companion.client.combat.motion.MotionTimelineLibrary;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Runtime Minecraft adapter around {@link CombatStudioEngine}. */
public final class CombatStudioController {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final CombatStudioController INSTANCE = new CombatStudioController();

    private final CombatStudioEngine engine = new CombatStudioEngine();

    public CombatStudioController() {}

    public CombatStudioEngine engine() {
        return engine;
    }

    public static CombatStudioController get() {
        return INSTANCE;
    }

    public MotionTimelineLibrary library() {
        return engine.library();
    }

    public void configureForGameDir(Path gameDir) {
        if (gameDir == null) {
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        settings.ensureLoaded(gameDir);
        engine.configureForGameDir(gameDir, settings.motionDir());
    }

    public void handleCommand(Minecraft client, MotionCommand cmd) {
        Path gameDir = gameDir(client);
        String customDir = customMotionDir(gameDir);
        engine.handleCommand(gameDir, customDir, cmd, hostFor(client));
    }

    public void tick(Minecraft client) {
        if (client == null) {
            return;
        }
        Path gameDir = gameDir(client);
        String customDir = customMotionDir(gameDir);
        engine.tick(gameDir, customDir, hostFor(client));
    }

    public void reset() {
        engine.reset();
    }

    public boolean isStudioMode() {
        return engine.isStudioMode();
    }

    public boolean isPlaying() {
        return engine.isPlaying();
    }

    public boolean isPaused() {
        return engine.isPaused();
    }

    public boolean isActive() {
        return engine.isActive();
    }

    public MotionTimeline activeClip() {
        return engine.activeClip();
    }

    public EvaluatedFrame evaluatedFrame() {
        return engine.evaluatedFrame();
    }

    public double currentFrame() {
        return engine.currentFrame();
    }

    public float playbackSpeed() {
        return engine.playbackSpeed();
    }

    public long reloadCount() {
        return engine.reloadCount();
    }

    public CameraSample activeCameraSample() {
        return engine.activeCameraSample();
    }

    public float activeFovDelta() {
        return engine.activeFovDelta(FovClientSettings.reduceMotion());
    }

    public CutinEvent activeCutin() {
        return engine.activeCutin();
    }

    public Path lastCaptureDir() {
        return engine.lastCaptureDir();
    }

    public int lastCaptureCount() {
        return engine.lastCaptureCount();
    }

    public List<Path> lastCapturedFiles() {
        return engine.lastCapturedFiles();
    }

    private static String customMotionDir(Path gameDir) {
        CombatClientSettings settings = CombatClientSettings.get();
        if (gameDir != null) {
            settings.ensureLoaded(gameDir);
        }
        return settings.motionDir();
    }

    private static Path gameDir(Minecraft client) {
        return client == null || client.gameDirectory == null ? null : client.gameDirectory.toPath();
    }

    private static CombatStudioEngine.Host hostFor(Minecraft client) {
        if (client == null) {
            return CombatStudioEngine.NOOP_HOST;
        }
        return new MinecraftHost(client);
    }

    private record MinecraftHost(Minecraft client) implements CombatStudioEngine.Host {
        @Override
        public void tell(String message) {
            if (client.player != null) {
                client.player.sendSystemMessage(Component.literal("[studio] " + message));
            }
        }

        @Override
        public void playSound(String soundId, float volume, float pitch) {
            if (client.player == null || soundId == null || soundId.isBlank()) {
                return;
            }
            Identifier id = Identifier.tryParse(soundId);
            if (id == null) {
                return;
            }
            SoundEvent mcSound = BuiltInRegistries.SOUND_EVENT.getOptional(id).orElse(null);
            if (mcSound != null) {
                client.player.playSound(mcSound, volume, pitch);
            }
        }

        @Override
        public boolean canCaptureScreenshot() {
            return client.gameRenderer != null && client.gameRenderer.mainRenderTarget() != null;
        }

        @Override
        public void requestScreenshot(
                Path outFile, Runnable onSaved, Consumer<Throwable> onError) {
            if (!canCaptureScreenshot()) {
                onError.accept(new IllegalStateException("Missing mainRenderTarget"));
                return;
            }
            final Path gameDir = gameDir(client);
            final Path precheckedOut;
            try {
                precheckedOut = verifyCaptureOutputPath(gameDir, outFile);
            } catch (Throwable t) {
                LOG.warn("Studio capture path rejected for {}: {}", outFile, t.toString());
                onError.accept(t);
                return;
            }
            Screenshot.takeScreenshot(
                    client.gameRenderer.mainRenderTarget(),
                    img -> {
                        try (NativeImage nativeImage = img) {
                            Path safeOut = verifyCaptureOutputPath(gameDir, precheckedOut);
                            Files.createDirectories(safeOut.getParent());
                            nativeImage.writeToFile(safeOut);
                            onSaved.run();
                        } catch (Throwable t) {
                            LOG.warn("Studio capture write failed for {}: {}", precheckedOut, t.toString());
                            onError.accept(t);
                        }
                    });
        }
    }

    static Path verifyCaptureOutputPath(Path gameDir, Path outFile) {
        if (outFile == null) {
            throw new IllegalArgumentException("outFile must not be null");
        }
        Path normalizedRoot = CombatStudioEngine.studioRoot(gameDir).toAbsolutePath().normalize();
        Path normalizedOut = outFile.toAbsolutePath().normalize();
        if (!normalizedOut.startsWith(normalizedRoot) || normalizedOut.equals(normalizedRoot)) {
            throw new SecurityException(
                    "Refusing studio capture outside fugu-studio root: " + normalizedOut);
        }
        return normalizedOut;
    }
}
