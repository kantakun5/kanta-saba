package dev.fugu.companion.fabric.client.life;

import dev.fugu.companion.client.life.LifeHudClientState;
import java.util.Collection;
import java.util.Optional;

/**
 * Pure exact-match cooldown lookup for the life HUD (no Minecraft types). A
 * skill slot shows a cooldown only when a cooldown exists for the exact
 * {@code (jobId, slot)} pair of the displayed main job; a same-slot cooldown of
 * another job must never be shown on this slot.
 */
public final class LifeHudCooldownMath {
    private LifeHudCooldownMath() {}

    /** The cooldown for exactly {@code (jobId, slot)}, if any. */
    public static Optional<LifeHudClientState.CooldownView> findExact(
            Collection<LifeHudClientState.CooldownView> cooldowns, int jobId, int slot) {
        if (cooldowns == null) {
            return Optional.empty();
        }
        for (LifeHudClientState.CooldownView cd : cooldowns) {
            if (cd != null && cd.jobId() == jobId && cd.slot() == slot) {
                return Optional.of(cd);
            }
        }
        return Optional.empty();
    }

    /** The cooldown for the displayed main job's exact slot; empty without a main job. */
    public static Optional<LifeHudClientState.CooldownView> findExactForMain(
            Collection<LifeHudClientState.CooldownView> cooldowns,
            LifeHudClientState.MainJobView main,
            int slot) {
        if (main == null) {
            return Optional.empty();
        }
        return findExact(cooldowns, main.jobId(), slot);
    }
}
