package dev.fugu.playerux;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

public final class MirrorService {
    private MirrorService() {}

    public static void run(FuguPlayerUxPlugin plugin, Player player) {
        if (plugin.inCombat(player.getUniqueId())) {
            player.sendMessage("戦闘中は鏡を使えません");
            return;
        }
        long cd = plugin.getConfig().getLong("mirror-cooldown-ms", 300_000L);
        if (!plugin.checkCooldown(plugin.mirrorCooldownUntil(), player.getUniqueId(), cd)) {
            player.sendMessage("魔法の鏡クールダウン中です");
            return;
        }
        long castMs = plugin.getConfig().getLong("mirror-cast-ms", 3000L);
        Location start = player.getLocation().clone();
        player.sendMessage("詠唱中…動かないでください");
        PluginTasks.runLater(
                plugin,
                () -> {
                    if (!player.isOnline()) {
                        plugin.mirrorCooldownUntil().remove(player.getUniqueId());
                        return;
                    }
                    if (player.getLocation().distanceSquared(start) > 0.25) {
                        player.sendMessage("詠唱がキャンセルされました（料金なし）");
                        plugin.mirrorCooldownUntil().remove(player.getUniqueId());
                        return;
                    }
                    if (plugin.inCombat(player.getUniqueId())) {
                        player.sendMessage("戦闘中のため中止");
                        plugin.mirrorCooldownUntil().remove(player.getUniqueId());
                        return;
                    }
                    long cost = plugin.getConfig().getLong("mirror-cost-minor", 150_000L);
                    plugin.economy()
                            .chargeAsync(
                                    player.getUniqueId(),
                                    plugin.treasuryUuid(),
                                    cost,
                                    "magic_mirror",
                                    String.valueOf(System.currentTimeMillis()),
                                    ok -> {
                                        if (!ok) {
                                            player.sendMessage(
                                                    "残高不足（"
                                                            + CoinText.format(plugin, cost)
                                                            + " ふぐコイン必要）");
                                            plugin.mirrorCooldownUntil().remove(player.getUniqueId());
                                            return;
                                        }
                                        Location dest = resolveHome(player);
                                        player.teleport(dest);
                                        player.sendMessage("魔法の鏡で戻りました");
                                    });
                },
                Math.max(1L, castMs / 50L));
    }

    static Location resolveHome(Player player) {
        Location bed = player.getRespawnLocation();
        if (bed != null && bed.getWorld() != null) {
            return bed;
        }
        World world = Bukkit.getWorlds().isEmpty() ? player.getWorld() : Bukkit.getWorlds().get(0);
        return world.getSpawnLocation().add(0.5, 0, 0.5);
    }
}
