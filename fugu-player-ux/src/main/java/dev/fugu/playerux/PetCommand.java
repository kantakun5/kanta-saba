package dev.fugu.playerux;

import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.jetbrains.annotations.NotNull;

/** /pet [upgrade|help] — open pet list GUI or direct pet upgrade GUI. */
public final class PetCommand implements TabExecutor {
    static final double SEARCH_RADIUS = 12.0d;

    private final PetGearTexts texts;
    private final PetUpgradeGui upgradeGui;
    private final PetListGui listGui;

    public PetCommand(PetGearTexts texts) {
        this(texts, null, null);
    }

    public PetCommand(PetGearTexts texts, PetUpgradeGui upgradeGui) {
        this(texts, upgradeGui, null);
    }

    public PetCommand(PetGearTexts texts, PetUpgradeGui upgradeGui, PetListGui listGui) {
        this.texts = texts;
        this.upgradeGui = upgradeGui;
        this.listGui = listGui;
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(texts.playersOnly());
            return true;
        }
        if (args.length >= 1 && "upgrade".equalsIgnoreCase(args[0])) {
            if (!player.hasPermission("fugu.pet.use")) {
                player.sendMessage(texts.noPermission());
                return true;
            }
            if (upgradeGui == null) {
                player.sendMessage(Component.text("ペット強化は現在利用できません", NamedTextColor.RED));
                return true;
            }
            LivingEntity nearest = findNearestOwnedPet(player);
            if (nearest == null) {
                player.sendMessage(Component.text("周囲 12m 以内に自分のペットが見つかりません", NamedTextColor.RED));
                return true;
            }
            upgradeGui.open(player, nearest, false);
            return true;
        }
        if (args.length == 0 && listGui != null) {
            if (!player.hasPermission("fugu.pet.use")) {
                player.sendMessage(texts.noPermission());
                return true;
            }
            listGui.open(player);
            return true;
        }
        player.sendMessage(texts.helpLine1());
        player.sendMessage(texts.helpLine2());
        player.sendMessage(texts.helpLine3());
        return true;
    }

    @Override
    public List<String> onTabComplete(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String alias,
            @NotNull String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            return java.util.stream.Stream.of("upgrade", "help")
                    .filter(s -> s.startsWith(prefix))
                    .toList();
        }
        return List.of();
    }

    private static LivingEntity findNearestOwnedPet(Player player) {
        Location origin = player.getLocation();
        LivingEntity best = null;
        double bestDistSq = SEARCH_RADIUS * SEARCH_RADIUS + 0.0001d;
        for (Entity entity : player.getNearbyEntities(SEARCH_RADIUS, SEARCH_RADIUS, SEARCH_RADIUS)) {
            if (!(entity instanceof LivingEntity living)
                    || living.isDead()
                    || !living.isValid()
                    || living instanceof AbstractHorse
                    || PetSpecies.isHorseFamily(living.getType())
                    || !PetSpecies.canHaveGear(living.getType(), living instanceof Tameable)
                    || !PetInteractListener.isOwner(living, player.getUniqueId())) {
                continue;
            }
            double distSq = living.getLocation().distanceSquared(origin);
            if (distSq <= bestDistSq) {
                bestDistSq = distSq;
                best = living;
            }
        }
        return best;
    }
}
