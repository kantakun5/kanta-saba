package dev.fugu.jukebox.core.policy;

import dev.fugu.jukebox.core.model.EqProfile;

import java.util.Objects;

/**
 * Resolved cascaded EQ stages for audio playback:
 * listener stage (always applied) followed by optional emitter stage (null when own session or bypassed).
 */
public record EffectiveEq(
        EqProfile listenerStage,
        EqProfile emitterStageOrNull
) {
    public EffectiveEq {
        Objects.requireNonNull(listenerStage, "listenerStage");
    }

    public boolean hasEmitterStage() {
        return emitterStageOrNull != null;
    }
}
