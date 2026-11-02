package dev.fugu.api.reward;

import dev.fugu.contracts.ids.PlayerId;

/** Lets feature plugins add progress to the player's daily challenges. */
public interface DailyChallengeProgressService {
    /**
     * Adds progress for one objective key. Offline players and non-survival players are ignored by
     * the Core implementation.
     */
    void onObjective(PlayerId playerId, String objectiveKey, int amount);
}
