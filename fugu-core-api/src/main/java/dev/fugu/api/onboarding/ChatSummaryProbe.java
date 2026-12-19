package dev.fugu.api.onboarding;

import java.util.UUID;

/**
 * Pure-Java probe for pending chat summaries (B-239).
 *
 * <p>Implementations report whether new chat worth guiding the player to via {@code /matome}
 * exists, using exactly the same conditions as the automatic summary. The probe must never
 * generate a summary with the model, record a sent summary, or otherwise mutate delivery
 * state: generation happens only when the player actually runs the manual command.
 */
public interface ChatSummaryProbe {

    /** Whether an automatic summary would be pending for this player, without generating it. */
    boolean hasPendingSummary(UUID playerId);
}
