package dev.fugu.playerux;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

public final class RtpService {
    private RtpService() {}

    public static void run(FuguPlayerUxPlugin plugin, Player player) {
        if (plugin.inCombat(player.getUniqueId())) {
            player.sendMessage("戦闘中は RTP できません");
            return;
        }
        long cd = plugin.getConfig().getLong("rtp-cooldown-ms", 180_000L);
        if (!plugin.checkCooldown(plugin.rtpCooldownUntil(), player.getUniqueId(), cd)) {
            player.sendMessage("RTP クールダウン中です");
            return;
        }
        World world = player.getWorld();
        if (world.getEnvironment() != World.Environment.NORMAL) {
            player.sendMessage("オーバーワールドでのみ使えます");
            plugin.rtpCooldownUntil().remove(player.getUniqueId());
            return;
        }
        player.sendMessage("安全な地点を探しています…");
        long cost = plugin.getConfig().getLong("rtp-cost-minor", 250_000L);
        int minR = plugin.getConfig().getInt("rtp-min-radius", 500);
        int maxR = plugin.getConfig().getInt("rtp-max-radius", 3000);
        int attempts = plugin.getConfig().getInt("rtp-search-attempts", 32);
        Location dest = SafeGroundSearch.find(world, minR, maxR, attempts);
        // Keep searching in batches if needed (D-070: don't fail immediately)
        int rounds = 0;
        while (dest == null && rounds < 8) {
            dest = SafeGroundSearch.find(world, minR, maxR, attempts);
            rounds++;
        }
        if (dest == null) {
            player.sendMessage("地点が見つかりませんでした（料金なし）");
            plugin.rtpCooldownUntil().remove(player.getUniqueId());
            return;
        }
        Location finalDest = dest;
        plugin.economy()
                .chargeAsync(
                        player.getUniqueId(),
                        plugin.treasuryUuid(),
                        cost,
                        "rtp",
                        String.valueOf(System.currentTimeMillis()),
                        ok -> {
                            if (!ok) {
                                player.sendMessage(
                                        "残高不足または決済失敗（"
                                                + CoinText.format(plugin, cost)
                                                + " ふぐコイン必要）");
                                plugin.rtpCooldownUntil().remove(player.getUniqueId());
                                return;
                            }
                            if (!player.isOnline()) {
                                return;
                            }
                            player.teleport(finalDest);
                            player.sendMessage(
                                    "RTP: "
                                            + finalDest.getBlockX()
                                            + ", "
                                            + finalDest.getBlockY()
                                            + ", "
                                            + finalDest.getBlockZ());
                        });
    }
}
