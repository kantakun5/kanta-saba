package dev.fugu.companion.fabric.client.forge;

import dev.fugu.companion.client.forge.ForgeClientState;
import dev.fugu.companion.client.forge.ForgeClientState.ActiveActorMotion;
import dev.fugu.companion.client.forge.ForgeTugAnimator;
import dev.fugu.companion.client.forge.ForgeTugAnimator.HammerPose;
import dev.fugu.companion.fabric.client.FovClientSettings;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;

/**
 * Evaluates 60fps 3D anvil-hammering skeletal poses for any nearby player currently forging.
 * Attached to {@link net.minecraft.client.renderer.entity.state.AvatarRenderState} via
 * independent mixins ({@code ForgeAvatarRendererMixin} / {@code ForgePlayerModelMixin}).
 */
public final class ForgeWorldMotionRuntime {
    public static final RenderStateDataKey<HammerPose> RENDER_POSE_KEY =
            RenderStateDataKey.create(() -> "fugu:forge_hammer_pose");

    private ForgeWorldMotionRuntime() {}

    public static HammerPose sampleForActor(UUID actorId) {
        if (actorId == null) {
            return null;
        }
        long now = System.currentTimeMillis();
        Optional<ActiveActorMotion> opt = ForgeClientState.get().motionForActor(actorId, now);
        if (opt.isEmpty()) {
            return null;
        }
        ActiveActorMotion m = opt.get();
        long elapsed = Math.max(0L, now - m.startedAtMs());
        HammerPose pose =
                ForgeTugAnimator.evaluateHammerPose(
                        elapsed,
                        m.durationMs(),
                        m.strikeTimesCopy(),
                        m.outcome(),
                        FovClientSettings.reduceMotion());
        return pose.active() ? pose : null;
    }
}
