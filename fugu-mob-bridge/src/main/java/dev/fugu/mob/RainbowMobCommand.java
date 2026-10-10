package dev.fugu.mob;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** Test spawn: /rgbmob [type] [amount] */
public final class RainbowMobCommand implements CommandExecutor, TabCompleter {
    private static final Map<String, EntityType> TYPES =
            Map.ofEntries(
                    Map.entry("zombie", EntityType.ZOMBIE),
                    Map.entry("husk", EntityType.HUSK),
                    Map.entry("drowned", EntityType.DROWNED),
                    Map.entry("skeleton", EntityType.SKELETON),
                    Map.entry("stray", EntityType.STRAY),
                    Map.entry("wither_skeleton", EntityType.WITHER_SKELETON),
                    Map.entry("pillager", EntityType.PILLAGER),
                    Map.entry("vindicator", EntityType.VINDICATOR),
                    Map.entry("piglin", EntityType.PIGLIN),
                    Map.entry("zombified_piglin", EntityType.ZOMBIFIED_PIGLIN));

    private final RainbowMobHandler rainbow;

    public RainbowMobCommand(RainbowMobHandler rainbow) {
        this.rainbow = rainbow;
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§cプレイヤー専用コマンドです");
            return true;
        }
        if (!player.hasPermission("fugumob.rgb.spawn")) {
            player.sendMessage("§c権限がありません (fugumob.rgb.spawn)");
            return true;
        }

        EntityType type = EntityType.ZOMBIE;
        int amount = 1;
        if (args.length >= 1) {
            EntityType parsed = TYPES.get(args[0].toLowerCase(Locale.ROOT));
            if (parsed == null) {
                player.sendMessage("§c不明なタイプ: " + args[0]);
                player.sendMessage("§7種類: " + String.join(", ", TYPES.keySet()));
                return true;
            }
            type = parsed;
        }
        if (args.length >= 2) {
            try {
                amount = Integer.parseInt(args[1]);
            } catch (NumberFormatException ex) {
                player.sendMessage("§c数は整数で指定してください");
                return true;
            }
            amount = Math.max(1, Math.min(16, amount));
        }

        Location at = player.getLocation().add(player.getLocation().getDirection().multiply(2.0));
        at.setY(at.getBlockY());
        int spawned = 0;
        for (int i = 0; i < amount; i++) {
            Location spot = at.clone().add((i % 4) * 0.6, 0, (i / 4) * 0.6);
            var entity = player.getWorld().spawnEntity(spot, type);
            if (!(entity instanceof LivingEntity living)) {
                entity.remove();
                continue;
            }
            rainbow.apply(living);
            spawned++;
        }
        player.sendMessage("§aRGBモブを召喚: §f" + type.name().toLowerCase(Locale.ROOT) + " ×" + spawned);
        return true;
    }

    @Override
    public @Nullable List<String> onTabComplete(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String alias,
            @NotNull String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (String key : TYPES.keySet()) {
                if (key.startsWith(prefix)) {
                    out.add(key);
                }
            }
            out.sort(String::compareTo);
            return out;
        }
        if (args.length == 2) {
            return List.of("1", "2", "4");
        }
        return List.of();
    }
}
