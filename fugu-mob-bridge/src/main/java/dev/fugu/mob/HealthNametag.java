package dev.fugu.mob;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

/** Enemy-only HP nametag: ❤ current/max, color by remaining ratio. */
public final class HealthNametag {
    static final String RAID_MOB_TAG = "fugu_raid_mob";
    static final String RAID_ELITE_TAG = "fugu_raid_elite";
    static final String HUNT_BOSS_TAG = "fugu_hunt_boss";

    static final TextColor GREEN = TextColor.color(0x55FF55);
    static final TextColor YELLOW = TextColor.color(0xFFFF55);
    static final TextColor ORANGE = TextColor.color(0xFF8800);
    static final TextColor RED = TextColor.color(0xFF5555);

    private HealthNametag() {}

    public static boolean isEnemy(LivingEntity entity) {
        return entity instanceof Enemy && !(entity instanceof Player);
    }

    /** Green ≥75%, yellow ≥50%, orange ≥25%, red below. */
    public static TextColor colorForRatio(double ratio) {
        if (ratio >= 0.75) {
            return GREEN;
        }
        if (ratio >= 0.50) {
            return YELLOW;
        }
        if (ratio >= 0.25) {
            return ORANGE;
        }
        return RED;
    }

    public static Component hpLabel(double health, double maxHealth) {
        double max = Math.max(1.0, maxHealth);
        double cur = Math.max(0.0, Math.min(health, max));
        int curI = (int) Math.round(cur);
        int maxI = (int) Math.round(max);
        TextColor color = colorForRatio(cur / max);
        return Component.text("❤ ", color, TextDecoration.BOLD)
                .append(Component.text(curI + "/" + maxI, color, TextDecoration.BOLD));
    }

    static Component labelFor(LivingEntity mob) {
        double max = maxHealth(mob);
        if (isExternallyManagedBoss(mob)) {
            return bossLabel(mob.customName(), mob.getHealth(), max);
        }
        Component hp = hpLabel(mob.getHealth(), max);
        Component prefix = identityPrefix(mob);
        return prefix == null ? hp : prefix.append(Component.space()).append(hp);
    }

    /**
     * Pure composition for Raid/Hunt bosses: keep their own name and append the HP readout.
     *
     * @param originalName the boss {@code customName} (may be null)
     */
    static Component bossLabel(Component originalName, double health, double maxHealth) {
        Component hp = hpLabel(health, maxHealth);
        return originalName == null ? hp : originalName.append(Component.space()).append(hp);
    }

    /**
     * B-133: entities owned by FuguRaid / FuguRpg keep their own name and visibility.
     *
     * <p>Overwriting {@code customName} here broke raid elite names and hunt boss names.
     */
    static boolean isExternallyManagedBoss(LivingEntity mob) {
        if (mob == null) {
            return false;
        }
        var tags = mob.getScoreboardTags();
        return tags.contains(RAID_MOB_TAG) || tags.contains(RAID_ELITE_TAG) || tags.contains(HUNT_BOSS_TAG);
    }

    static void refreshEntityName(LivingEntity mob) {
        if (!isEnemy(mob) || mob.isDead() || isExternallyManagedBoss(mob)) {
            return;
        }
        refreshEntityName(mob, labelFor(mob));
    }

    static void refreshEntityName(LivingEntity mob, Component label) {
        if (isExternallyManagedBoss(mob)) {
            // Never touch customName / customNameVisible for Raid and Hunt bosses.
            return;
        }
        mob.customName(label);
        mob.setCustomNameVisible(false);
    }

    static double maxHealth(LivingEntity mob) {
        AttributeInstance inst = mob.getAttribute(Attribute.MAX_HEALTH);
        if (inst != null && inst.getValue() > 0) {
            return inst.getValue();
        }
        return Math.max(1.0, mob.getHealth());
    }

    private static Component identityPrefix(LivingEntity mob) {
        if (mob.getScoreboardTags().contains(RainbowMobHandler.TAG)) {
            return Component.text("R", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("G", NamedTextColor.GOLD, TextDecoration.BOLD))
                    .append(Component.text("B", NamedTextColor.GREEN, TextDecoration.BOLD))
                    .append(Component.text(" ", NamedTextColor.DARK_GRAY))
                    .append(
                            Component.translatable(mob.getType().translationKey())
                                    .color(NamedTextColor.WHITE)
                                    .decorate(TextDecoration.BOLD));
        }
        if (mob.getScoreboardTags().contains(CrazyMobSpawnListener.TAG)) {
            return Component.text("イカれ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text(" ", NamedTextColor.DARK_RED))
                    .append(
                            Component.translatable(mob.getType().translationKey())
                                    .color(NamedTextColor.GOLD)
                                    .decorate(TextDecoration.BOLD));
        }
        return null;
    }
}
