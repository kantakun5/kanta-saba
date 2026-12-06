package dev.fugu.crafting;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.Player;

final class CraftFeedback {
    enum FeedbackTier {
        NONE,
        RARE,
        EPIC,
        LEGENDARY
    }

    private CraftFeedback() {}

    static FeedbackTier tierFor(Rarity rarity) {
        if (rarity == null) {
            return FeedbackTier.NONE;
        }
        return switch (rarity) {
            case COMMON, UNCOMMON -> FeedbackTier.NONE;
            case RARE -> FeedbackTier.RARE;
            case EPIC -> FeedbackTier.EPIC;
            case LEGENDARY -> FeedbackTier.LEGENDARY;
        };
    }

    static Rarity highest(Rarity a, Rarity b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.ordinal() >= b.ordinal() ? a : b;
    }

    static boolean shouldAnnounceRerollRarity(RerollMode mode) {
        return mode == RerollMode.FULL;
    }

    static void playCraft(Player player, Rarity rarity, boolean enabled) {
        play(player, rarity, enabled, false, true);
    }

    static void playReroll(Player player, Rarity rarity, RerollMode mode, boolean enabled) {
        play(player, rarity, enabled, true, shouldAnnounceRerollRarity(mode));
    }

    private static void play(
            Player player, Rarity rarity, boolean enabled, boolean reroll, boolean announceNotice) {
        if (!enabled || player == null || rarity == null) {
            return;
        }
        FeedbackTier tier = tierFor(rarity);
        if (tier == FeedbackTier.NONE) {
            return;
        }
        try {
            Location loc = player.getLocation();
            switch (tier) {
                case RARE -> player.playSound(loc, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.55f, 1.45f);
                case EPIC -> {
                    player.playSound(loc, Sound.BLOCK_ENCHANTMENT_TABLE_USE, 0.65f, 1.25f);
                    player.getWorld()
                            .spawnParticle(Particle.ENCHANT, loc.clone().add(0.0, 1.1, 0.0), 14, 0.4, 0.4, 0.4, 0.35);
                    if (announceNotice) {
                        String notice = reroll ? CraftTexts.rerollRarityNotice(rarity) : CraftTexts.craftRarityNotice(rarity);
                        if (notice != null) {
                            player.sendMessage(Component.text(notice, NamedTextColor.LIGHT_PURPLE));
                        }
                    }
                }
                case LEGENDARY -> {
                    player.playSound(loc, Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.55f, 1.1f);
                    Location burstLoc = loc.clone().add(0.0, 1.1, 0.0);
                    player.getWorld().spawnParticle(Particle.END_ROD, burstLoc, 12, 0.4, 0.5, 0.4, 0.04);
                    player.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, burstLoc, 16, 0.45, 0.5, 0.45, 0.12);
                    if (announceNotice) {
                        String notice = reroll ? CraftTexts.rerollRarityNotice(rarity) : CraftTexts.craftRarityNotice(rarity);
                        if (notice != null) {
                            player.sendMessage(Component.text(notice, NamedTextColor.GOLD));
                        }
                    }
                }
                case NONE -> {}
            }
        } catch (Throwable ex) {
            // feedback must not stop the craft or reroll
        }
    }
}
