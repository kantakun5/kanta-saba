package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatClientSettings.Perspective;
import dev.fugu.companion.client.combat.CombatClientSettings.ShoulderSide;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.ShoulderCameraMath;
import java.nio.file.Path;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

/**
 * Manages automatic LIFE/COMBAT perspective switching, remembers manual combat perspective changes
 * (via {@code K} or {@code F5}), and handles shoulder-side toggling ({@code L}) and shoulder camera diagnostics.
 */
public final class CombatCameraController {
    private static CameraType savedLifePerspective;
    private static CameraType lastObservedPerspective;
    private static boolean initializedMode;
    private static boolean currentCombatMode;

    private static double smoothedSideSign = 1.0;
    private static double smoothedConvergenceDist = ShoulderCameraMath.MAX_CONVERGENCE_DISTANCE;
    private static long lastFrameNanos;
    private static Vec3 lastAppliedShoulderOffset = Vec3.ZERO;
    private static double lastWallClipFraction = 1.0;
    private static double lastConvergenceDist = ShoulderCameraMath.MAX_CONVERGENCE_DISTANCE;

    private CombatCameraController() {}

    public static void onModeChanged(Minecraft client, String previousMode, String currentMode) {
        if (client == null) {
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        settings.ensureLoaded(gameDir(client));
        boolean nowCombat = "COMBAT".equalsIgnoreCase(currentMode);
        boolean wasCombat = initializedMode && currentCombatMode;
        initializedMode = true;
        currentCombatMode = nowCombat;
        FovEffect.onCombatModeChanged(nowCombat);
        if (client.options == null) {
            return;
        }
        if (nowCombat && !wasCombat) {
            CameraType current = client.options.getCameraType();
            savedLifePerspective = current;
            if (settings.autoSwitchPerspective() && settings.rememberCombatPerspective()) {
                CameraType target =
                        settings.lastCombatPerspective() == Perspective.FIRST_PERSON
                                ? CameraType.FIRST_PERSON
                                : CameraType.THIRD_PERSON_BACK;
                applyCameraType(client, target);
            }
            lastObservedPerspective = client.options.getCameraType();
        } else if (!nowCombat && wasCombat) {
            if (settings.autoSwitchPerspective() && savedLifePerspective != null) {
                applyCameraType(client, savedLifePerspective);
            }
            savedLifePerspective = null;
            lastObservedPerspective = client.options.getCameraType();
        }
    }

    public static void tick(Minecraft client) {
        if (client == null || client.options == null) {
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        settings.ensureLoaded(gameDir(client));
        CameraType current = client.options.getCameraType();
        if (!CombatHudState.get().isCombatMode()) {
            lastObservedPerspective = current;
            return;
        }
        if (lastObservedPerspective != null && current != lastObservedPerspective) {
            if (settings.rememberCombatPerspective()) {
                Perspective mapped = toRememberedPerspective(current);
                if (mapped != null) {
                    settings.setLastCombatPerspective(mapped);
                }
            }
        }
        lastObservedPerspective = current;
    }

    public static void toggleCombatPerspective(Minecraft client) {
        if (client == null || client.options == null) {
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        settings.ensureLoaded(gameDir(client));
        CameraType current = client.options.getCameraType();
        CameraType next =
                current.isFirstPerson() ? CameraType.THIRD_PERSON_BACK : CameraType.FIRST_PERSON;
        applyCameraType(client, next);
        lastObservedPerspective = next;
        if (CombatHudState.get().isCombatMode() && settings.rememberCombatPerspective()) {
            settings.setLastCombatPerspective(
                    next == CameraType.FIRST_PERSON
                            ? Perspective.FIRST_PERSON
                            : Perspective.THIRD_PERSON_BACK);
        }
        tell(client, next == CameraType.FIRST_PERSON ? "視点: 一人称" : "視点: 三人称（背面）");
    }

    public static void toggleShoulderSide(Minecraft client) {
        if (client == null) {
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        settings.ensureLoaded(gameDir(client));
        ShoulderSide next = settings.toggleShoulderSide();
        tell(client, next == ShoulderSide.RIGHT ? "カメラ肩位置: 右肩" : "カメラ肩位置: 左肩");
    }

    public static synchronized double stepFrameDtSeconds() {
        long now = System.nanoTime();
        if (lastFrameNanos == 0L) {
            lastFrameNanos = now;
            return 1.0 / 60.0;
        }
        double dt = (now - lastFrameNanos) / 1_000_000_000.0;
        lastFrameNanos = now;
        return Math.max(0.0, Math.min(0.1, dt));
    }

    public static synchronized double smoothShoulderSideSign(boolean rightShoulder, double dtSeconds) {
        smoothedSideSign = ShoulderCameraMath.smoothSideSign(smoothedSideSign, rightShoulder, dtSeconds);
        return smoothedSideSign;
    }

    public static synchronized double smoothConvergence(double targetDist, double dtSeconds) {
        smoothedConvergenceDist =
                ShoulderCameraMath.smoothConvergenceDistance(smoothedConvergenceDist, targetDist, dtSeconds);
        return smoothedConvergenceDist;
    }

    public static synchronized void recordShoulderState(
            Vec3 appliedOffset, double wallClipFraction, double convergenceDist) {
        lastAppliedShoulderOffset = appliedOffset == null ? Vec3.ZERO : appliedOffset;
        lastWallClipFraction = wallClipFraction;
        lastConvergenceDist = convergenceDist;
    }

    public static synchronized Vec3 lastAppliedShoulderOffset() {
        return lastAppliedShoulderOffset;
    }

    public static synchronized double lastWallClipFraction() {
        return lastWallClipFraction;
    }

    public static synchronized double lastConvergenceDist() {
        return lastConvergenceDist;
    }

    public static synchronized void reset() {
        savedLifePerspective = null;
        lastObservedPerspective = null;
        initializedMode = false;
        currentCombatMode = false;
        smoothedSideSign = 1.0;
        smoothedConvergenceDist = ShoulderCameraMath.MAX_CONVERGENCE_DISTANCE;
        lastFrameNanos = 0L;
        lastAppliedShoulderOffset = Vec3.ZERO;
        lastWallClipFraction = 1.0;
        lastConvergenceDist = ShoulderCameraMath.MAX_CONVERGENCE_DISTANCE;
        FovEffect.resetCombatSmoothing();
    }

    private static void applyCameraType(Minecraft client, CameraType next) {
        CameraType prev = client.options.getCameraType();
        if (prev == next) {
            return;
        }
        client.options.setCameraType(next);
        if (prev.isFirstPerson() != next.isFirstPerson() && client.gameRenderer != null) {
            client.gameRenderer.checkEntityPostEffect(
                    next.isFirstPerson() ? client.getCameraEntity() : null);
        }
    }

    private static Perspective toRememberedPerspective(CameraType cameraType) {
        if (cameraType == CameraType.FIRST_PERSON) {
            return Perspective.FIRST_PERSON;
        }
        if (cameraType == CameraType.THIRD_PERSON_BACK) {
            return Perspective.THIRD_PERSON_BACK;
        }
        return null;
    }

    private static Path gameDir(Minecraft client) {
        return client.gameDirectory == null ? null : client.gameDirectory.toPath();
    }

    private static void tell(Minecraft client, String message) {
        if (client.player != null) {
            client.player.sendSystemMessage(Component.literal("[fugu] " + message));
        }
    }
}
