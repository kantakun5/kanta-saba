package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.protocol.FovDegrees;
import dev.fugu.companion.protocol.FovPlayback;
import dev.fugu.companion.protocol.FovS2C;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;

/**
 * Applies LIFE/COMBAT base FOV smoothing (~150ms easing) and received potion FOV signals.
 * Opt-out still receives the packet and does not change the view. The vanilla FOV Effects slider
 * is read and then ignored, so 0% cannot zero a potion multiplier.
 */
public final class FovEffect {
    private static final FovPlayback PLAYBACK = new FovPlayback();
    private static final long MODE_FOV_EASE_MS = 150L;

    private static boolean fovInitialized;
    private static float startBaseFov;
    private static float targetBaseFov;
    private static float lastRenderedBaseFov;
    private static long transitionStartMs;

    private FovEffect() {}

    public static void onBytes(byte[] data) {
        Minecraft client = Minecraft.getInstance();
        FovClientSettings.ensureLoaded(gameDir(client));
        FovS2C message = FovS2C.decode(data);
        PLAYBACK.accept(message, tick(client), FovClientSettings.fovEffect(), FovClientSettings.reduceMotion());
    }

    public static void clear() {
        PLAYBACK.clear();
        resetCombatSmoothing();
    }

    public static void resetCombatSmoothing() {
        fovInitialized = false;
        startBaseFov = 0f;
        targetBaseFov = 0f;
        lastRenderedBaseFov = 0f;
        transitionStartMs = 0L;
    }

    public static void onCombatModeChanged(boolean combatMode) {
        // Trigger immediate re-evaluation on next frame from current smoothed FOV.
        Minecraft client = Minecraft.getInstance();
        if (client == null) {
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        settings.ensureLoaded(gameDir(client));
        float vanilla = vanillaOptionFov(client, 70f);
        int configured = combatMode ? settings.combatFov() : settings.lifeFov();
        float nextTarget = configured > 0 ? configured : vanilla;
        updateTargetFov(nextTarget, System.currentTimeMillis());
    }

    public static float scaleDegrees(float baseDegrees, float partialTick) {
        Minecraft client = Minecraft.getInstance();
        Path dir = gameDir(client);
        FovClientSettings.ensureLoaded(dir);
        CombatClientSettings settings = CombatClientSettings.get();
        settings.ensureLoaded(dir);

        float effectiveBase = applyModeBaseFov(client, settings, baseDegrees);
        double multiplier =
                PLAYBACK.multiplierAt(
                        tick(client) + partialTick,
                        FovClientSettings.fovEffect(),
                        FovClientSettings.reduceMotion());
        float scaled = FovDegrees.scale(effectiveBase, multiplier, vanillaFovEffectScale(client));
        float motionDelta = CombatMotionRuntime.get().localFovDelta(client);
        float hitFovDelta =
                HitFeedbackRuntime.get()
                        .sampleCameraImpact(
                                System.currentTimeMillis(),
                                FovClientSettings.reduceMotion(),
                                settings.vfxDensity())
                        .fovDeltaDeg();
        float combinedDelta = motionDelta + hitFovDelta;
        if (combinedDelta != 0f) {
            scaled =
                    Math.max(
                            FovDegrees.MIN_DEGREES,
                            Math.min(FovDegrees.MAX_DEGREES, scaled + combinedDelta));
        }
        return scaled;
    }

    private static float applyModeBaseFov(
            Minecraft client, CombatClientSettings settings, float vanillaCalculatedDegrees) {
        if (!Float.isFinite(vanillaCalculatedDegrees) || vanillaCalculatedDegrees <= 0f) {
            return vanillaCalculatedDegrees;
        }
        float vanillaOption = vanillaOptionFov(client, vanillaCalculatedDegrees);
        int configured =
                CombatHudState.get().isCombatMode() ? settings.combatFov() : settings.lifeFov();
        float desired = configured > 0 ? configured : vanillaOption;
        long now = System.currentTimeMillis();
        if (!fovInitialized) {
            fovInitialized = true;
            startBaseFov = desired;
            targetBaseFov = desired;
            lastRenderedBaseFov = desired;
            transitionStartMs = now;
        } else if (Math.abs(desired - targetBaseFov) > 0.01f) {
            updateTargetFov(desired, now);
        }

        long easeDuration = FovClientSettings.reduceMotion() ? 0L : MODE_FOV_EASE_MS;
        float eased;
        boolean settled;
        if (easeDuration <= 0L || now - transitionStartMs >= easeDuration) {
            eased = targetBaseFov;
            settled = true;
        } else {
            float rawT = Math.max(0f, Math.min(1f, (now - transitionStartMs) / (float) easeDuration));
            float smoothT = rawT * rawT * (3f - 2f * rawT);
            eased = startBaseFov + (targetBaseFov - startBaseFov) * smoothT;
            settled = false;
        }
        lastRenderedBaseFov = eased;

        if (configured <= 0 && settled) {
            return vanillaCalculatedDegrees;
        }
        if (vanillaOption <= 1f) {
            return eased;
        }
        float adjusted = vanillaCalculatedDegrees * (eased / vanillaOption);
        return Math.max(FovDegrees.MIN_DEGREES, Math.min(FovDegrees.MAX_DEGREES, adjusted));
    }

    private static void updateTargetFov(float nextTarget, long now) {
        if (!fovInitialized) {
            fovInitialized = true;
            startBaseFov = nextTarget;
            targetBaseFov = nextTarget;
            lastRenderedBaseFov = nextTarget;
            transitionStartMs = now;
            return;
        }
        startBaseFov = lastRenderedBaseFov > 0f ? lastRenderedBaseFov : targetBaseFov;
        targetBaseFov = nextTarget;
        transitionStartMs = now;
    }

    private static float vanillaOptionFov(Minecraft client, float fallback) {
        if (client == null || client.options == null) {
            return fallback;
        }
        Object raw = client.options.fov().get();
        if (raw instanceof Integer fov && fov > 0) {
            return fov.floatValue();
        }
        return fallback;
    }

    /** Live slider value. {@link FovDegrees#scale} does not multiply by it. */
    private static double vanillaFovEffectScale(Minecraft client) {
        if (client == null || client.options == null) {
            return 0.0d;
        }
        Object raw = client.options.fovEffectScale().get();
        if (raw instanceof Double scale && Double.isFinite(scale)) {
            return scale;
        }
        return 0.0d;
    }

    private static double tick(Minecraft client) {
        if (client == null || client.player == null) {
            return 0;
        }
        return client.player.tickCount;
    }

    private static Path gameDir(Minecraft client) {
        if (client == null || client.gameDirectory == null) {
            return null;
        }
        return client.gameDirectory.toPath();
    }
}
