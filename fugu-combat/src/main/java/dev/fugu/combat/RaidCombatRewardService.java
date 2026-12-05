package dev.fugu.combat;

import java.util.UUID;
import org.bukkit.entity.Player;

/** Public Bukkit service exposed by FuguCombat for Raid skill tome opening and extraction bonuses. */
public interface RaidCombatRewardService {
    record SkillRollResult(
            boolean ok,
            String skillId,
            String skillName,
            String rarityDisplay,
            int level,
            boolean ultimate,
            String placement,
            String message) {}

    /**
     * Opens an extracted Raid Sealed Skill Tome for the player's current CombatJob (fallback HUNTER).
     * Places the rolled SkillItem into virtual storage or mailbox/inventory fallback, and persists store.
     */
    SkillRollResult openSealedSkillTome(Player player, int raidTier, boolean fromBoss, String idempotencyKey);

    /**
     * Grants Combat/Job XP and optional Hunter Proofs upon successful raid extraction.
     */
    boolean grantRaidExtractionBonus(UUID playerId, long combatXp, int bonusProofs);
}
