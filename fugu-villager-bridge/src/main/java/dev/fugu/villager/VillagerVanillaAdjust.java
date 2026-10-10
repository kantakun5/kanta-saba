package dev.fugu.villager;

import com.destroystokyo.paper.entity.villager.Reputation;
import com.destroystokyo.paper.entity.villager.ReputationType;
import org.bukkit.Material;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.potion.PotionEffectType;

/**
 * Vanilla-aligned trade adjustments: demand, reputation/HoV special price, uses lockout.
 * Hitting a villager is reflected via existing MINOR_NEGATIVE gossip (Paper).
 */
public final class VillagerVanillaAdjust {
    private VillagerVanillaAdjust() {}

    public record Snapshot(
            int baseEmeralds,
            int adjustedEmeralds,
            double factor,
            int uses,
            int maxUses,
            boolean soldOut,
            int demand,
            int specialPrice,
            int reputationScore,
            int villagerXpReward) {}

    public static Snapshot snapshot(AbstractVillager villager, Player player, MerchantRecipe recipe) {
        int base = Math.max(1, VillagerPricing.emeraldCount(recipe));
        int uses = recipe.getUses();
        int maxUses = Math.max(0, recipe.getMaxUses());
        boolean soldOut = maxUses > 0 && uses >= maxUses;

        int rep = 0;
        int special = recipe.getSpecialPrice();
        if (player != null
                && villager instanceof Villager v
                && !recipe.shouldIgnoreDiscounts()) {
            rep = reputationScore(v, player);
            rep += heroOfTheVillageBonus(player);
            special = -(int) Math.floor(rep * (double) recipe.getPriceMultiplier());
        }

        int oldSpecial = recipe.getSpecialPrice();
        ItemStack adjusted;
        try {
            if (player != null && villager instanceof Villager) {
                recipe.setSpecialPrice(special);
            }
            adjusted = recipe.getAdjustedIngredient1();
        } finally {
            recipe.setSpecialPrice(oldSpecial);
        }

        int adjEmeralds = base;
        if (adjusted != null && adjusted.getType() == Material.EMERALD) {
            adjEmeralds = Math.max(1, adjusted.getAmount());
        }
        double factor = adjEmeralds / (double) base;
        return new Snapshot(
                base,
                adjEmeralds,
                factor,
                uses,
                maxUses,
                soldOut,
                recipe.getDemand(),
                special,
                rep,
                recipe.getVillagerExperience());
    }

    public static int reputationScore(Villager villager, Player player) {
        Reputation rep = villager.getReputation(player.getUniqueId());
        if (rep == null) {
            return 0;
        }
        int score = 0;
        score += rep.getReputation(ReputationType.MAJOR_NEGATIVE) * -5;
        score += rep.getReputation(ReputationType.MINOR_NEGATIVE) * -1;
        score += rep.getReputation(ReputationType.MINOR_POSITIVE) * 1;
        score += rep.getReputation(ReputationType.MAJOR_POSITIVE) * 5;
        score += rep.getReputation(ReputationType.TRADING) * 1;
        return score;
    }

    public static int heroOfTheVillageBonus(Player player) {
        var effect = player.getPotionEffect(PotionEffectType.HERO_OF_THE_VILLAGE);
        if (effect == null) {
            return 0;
        }
        int amplifier = effect.getAmplifier();
        return (int) Math.floor((0.3 + 0.0625 * amplifier) * 20.0);
    }

    public static void afterSuccessfulTrade(
            AbstractVillager villager, Player player, int recipeIndex, MerchantRecipe recipe) {
        recipe.setUses(recipe.getUses() + 1);
        villager.setRecipe(recipeIndex, recipe);

        if (villager instanceof Villager v) {
            int xp = Math.max(0, recipe.getVillagerExperience());
            if (xp > 0) {
                v.setVillagerExperience(v.getVillagerExperience() + xp);
                v.increaseLevel(1);
            }
            Reputation rep = v.getReputation(player.getUniqueId());
            if (rep == null) {
                rep = new Reputation();
            }
            int trading = rep.getReputation(ReputationType.TRADING);
            if (trading < 25) {
                rep.setReputation(ReputationType.TRADING, Math.min(25, trading + 1));
                v.setReputation(player.getUniqueId(), rep);
            }
        }

        if (recipe.hasExperienceReward()) {
            player.giveExp(3 + (int) (Math.random() * 6));
        }
    }
}
