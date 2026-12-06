package dev.fugu.mob.koma;

import java.util.List;
import java.util.Objects;
import org.bukkit.inventory.ItemStack;

/** Single treasure slot on a Koma Battle board. */
public record KomaEntry(
        String id,
        KomaTier tier,
        String displayName,
        ItemStack displayIcon,
        ItemStack itemReward,
        int coins,
        int proofs,
        String gachaTicketRarity,
        int gachaTicketCount,
        int combatSkillRollTier,
        boolean combatSkillFromBoss,
        List<String> loreLines) {
    public KomaEntry {
        Objects.requireNonNull(id, "id");
        tier = tier == null ? KomaTier.SMALL : tier;
        displayName = (displayName == null || displayName.isBlank()) ? id : displayName;
        coins = Math.max(0, coins);
        proofs = Math.max(0, proofs);
        gachaTicketCount = Math.max(0, gachaTicketCount);
        combatSkillRollTier = Math.max(0, combatSkillRollTier);
        loreLines = loreLines == null ? List.of() : List.copyOf(loreLines);
    }
}
