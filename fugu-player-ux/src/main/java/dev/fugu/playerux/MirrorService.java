package dev.fugu.playerux;

import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

public final class MirrorService {
    private MirrorService() {}

    public static void run(FuguPlayerUxPlugin plugin, Player player) {
        if (isRaidBlocked(player)) {
            player.sendMessage("レイド中は魔法の鏡を使えません");
            return;
        }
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
                    if (isRaidBlocked(player)) {
                        player.sendMessage("レイド中のため中止（料金なし）");
                        plugin.mirrorCooldownUntil().remove(player.getUniqueId());
                        return;
                    }
                    if (plugin.inCombat(player.getUniqueId())) {
                        player.sendMessage("戦闘中のため中止");
                        plugin.mirrorCooldownUntil().remove(player.getUniqueId());
                        return;
                    }
                    long cost = plugin.getConfig().getLong("mirror-cost-minor", 150_000L);
                    String idem = java.util.UUID.randomUUID().toString();
                    plugin.economy()
                            .chargeAsync(
                                    player.getUniqueId(),
                                    plugin.treasuryUuid(),
                                    cost,
                                    "magic_mirror",
                                    idem,
                                    ok -> {
                                        if (!ok) {
                                            if (player.isOnline()) {
                                                player.sendMessage(
                                                        "残高不足（"
                                                                + CoinText.format(plugin, cost)
                                                                + " ふぐコイン必要）");
                                            }
                                            plugin.mirrorCooldownUntil().remove(player.getUniqueId());
                                            return;
                                        }
                                        if (!player.isOnline()
                                                || player.isDead()
                                                || isRaidBlocked(player)
                                                || plugin.inCombat(player.getUniqueId())) {
                                            plugin.economy()
                                                    .refundAsync(
                                                            player.getUniqueId(),
                                                            plugin.treasuryUuid(),
                                                            cost,
                                                            "magic_mirror",
                                                            idem);
                                            plugin.mirrorCooldownUntil().remove(player.getUniqueId());
                                            if (player.isOnline()) {
                                                player.sendMessage("条件不一致（戦闘中・死亡等）のため中止し返金しました");
                                            }
                                            return;
                                        }
                                        Location dest = resolveHome(player);
                                        if (player.teleport(dest)) {
                                            player.sendMessage("魔法の鏡で戻りました");
                                        } else {
                                            plugin.economy()
                                                    .refundAsync(
                                                            player.getUniqueId(),
                                                            plugin.treasuryUuid(),
                                                            cost,
                                                            "magic_mirror",
                                                            idem);
                                            plugin.mirrorCooldownUntil().remove(player.getUniqueId());
                                            player.sendMessage("テレポートがキャンセルされたため返金しました");
                                        }
                                    });
                },
                Math.max(1L, castMs / 50L));
    }

    static boolean isInRaidWorld(Player player) {
        return isRaidBlocked(player);
    }

    /**
     * Blocks Magic Mirror / RTP if the player is in the raid world or is an active FuguRaid
     * participant (even if currently in another world). Fails closed when FuguRaid is enabled
     * but participant status cannot be verified.
     */
    static boolean isRaidBlocked(Player player) {
        if (player == null) {
            return false;
        }
        String worldName = player.getWorld() == null ? null : player.getWorld().getName();
        String raidWorld = "fugu_raid";
        if (Bukkit.getServer() == null) {
            return raidWorld.equals(worldName);
        }
        Plugin raidPlugin;
        try {
            var pm = Bukkit.getPluginManager();
            raidPlugin = pm == null ? null : pm.getPlugin("FuguRaid");
        } catch (Throwable ex) {
            return raidWorld.equals(worldName);
        }
        if (raidPlugin == null || !raidPlugin.isEnabled()) {
            return raidWorld.equals(worldName);
        }
        try {
            var config = raidPlugin.getConfig();
            if (config != null) {
                String configured = config.getString("raid.world", "fugu_raid");
                if (configured != null && !configured.isBlank()) {
                    raidWorld = configured;
                }
            }
        } catch (Throwable ex) {
            return true;
        }
        if (raidWorld.equals(worldName)) {
            return true;
        }
        UUID playerId = player.getUniqueId();
        if (playerId == null) {
            return true;
        }
        try {
            Object active =
                    raidPlugin
                            .getClass()
                            .getMethod("isActiveRaidParticipant", UUID.class)
                            .invoke(raidPlugin, playerId);
            if (!(active instanceof Boolean result)) {
                return true;
            }
            return result;
        } catch (Throwable ex) {
            return true;
        }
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
