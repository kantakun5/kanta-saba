package dev.fugu.playerux;

import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

public final class RtpService {
    enum PostChargeOutcome {
        FAILED_CHARGE,
        REFUND_OFFLINE,
        REFUND_DEAD,
        REFUND_COMBAT,
        REFUND_BOUNDARY,
        REFUND_WRONG_WORLD,
        REFUND_NO_SAFE_SPOT,
        TELEPORT
    }

    private RtpService() {}

    public static void run(FuguPlayerUxPlugin plugin, Player player) {
        if (player == null || !player.isOnline() || player.isDead()) {
            return;
        }
        if (BoundaryWorldGuard.isBoundaryBlocked(player)) {
            player.sendMessage(BoundaryWorldGuard.RTP_DENIED);
            return;
        }
        UUID playerId = player.getUniqueId();
        if (plugin.inCombat(playerId)) {
            player.sendMessage("戦闘中は RTP できません");
            return;
        }
        long cd = plugin.getConfig().getLong("rtp-cooldown-ms", 180_000L);
        if (!plugin.checkCooldown(plugin.rtpCooldownUntil(), playerId, cd)) {
            player.sendMessage("RTP クールダウン中です");
            return;
        }
        boolean handed = false;
        try {
            World world = player.getWorld();
            if (world.getEnvironment() != World.Environment.NORMAL) {
                player.sendMessage("オーバーワールドでのみ使えます");
                return;
            }
            long cost = plugin.getConfig().getLong("rtp-cost-minor", 250_000L);
            EconomyClient.CostPolicy costPolicy = EconomyClient.classifyCost(cost);
            if (costPolicy == EconomyClient.CostPolicy.NEGATIVE_INVALID) {
                plugin.getLogger().warning("Invalid negative rtp-cost-minor: " + cost);
                player.sendMessage("RTP設定が不正です（管理者にお問い合わせください）");
                return;
            }
            player.sendMessage("安全な地点を探しています…");
            int minR = plugin.getConfig().getInt("rtp-min-radius", 500);
            int maxR = plugin.getConfig().getInt("rtp-max-radius", 3000);
            int attempts = plugin.getConfig().getInt("rtp-search-attempts", 32);
            Location dest = findSafeWithRetries(world, minR, maxR, attempts, 9);
            if (dest == null) {
                player.sendMessage("地点が見つかりませんでした（料金なし）");
                return;
            }
            String idemSuffix = System.currentTimeMillis() + "-" + UUID.randomUUID();
            Location initialDest = dest;
            if (costPolicy == EconomyClient.CostPolicy.FREE) {
                handed = true;
                handlePostCharge(
                        plugin,
                        playerId,
                        0L,
                        idemSuffix,
                        initialDest,
                        minR,
                        maxR,
                        attempts,
                        true);
                return;
            }
            plugin.economy()
                    .chargeSinkAsync(
                            playerId,
                            cost,
                            "rtp",
                            idemSuffix,
                            ok ->
                                    handlePostCharge(
                                            plugin,
                                            playerId,
                                            cost,
                                            idemSuffix,
                                            initialDest,
                                            minR,
                                            maxR,
                                            attempts,
                                            ok));
            handed = true;
        } finally {
            if (!handed) {
                plugin.rtpCooldownUntil().remove(playerId);
            }
        }
    }

    private static void handlePostCharge(
            FuguPlayerUxPlugin plugin,
            UUID playerId,
            long cost,
            String idemSuffix,
            Location initialDest,
            int minR,
            int maxR,
            int attempts,
            boolean chargeOk) {
        Player live = Bukkit.getPlayer(playerId);
        boolean online = live != null && live.isOnline();
        boolean dead = online && live.isDead();
        boolean combat = plugin.inCombat(playerId);
        boolean normalWorld =
                online && live.getWorld().getEnvironment() == World.Environment.NORMAL;
        boolean boundaryBlocked = online && BoundaryWorldGuard.isBoundaryBlocked(live);
        Location target = null;
        if (chargeOk && online && !dead && !combat && !boundaryBlocked && normalWorld) {
            target = verifyOrResearchSafeDest(live.getWorld(), initialDest, minR, maxR, attempts);
        }
        PostChargeOutcome outcome =
                decidePostCharge(
                        chargeOk, online, dead, combat, boundaryBlocked, normalWorld, target != null);
        switch (outcome) {
            case FAILED_CHARGE -> {
                plugin.rtpCooldownUntil().remove(playerId);
                if (online) {
                    live.sendMessage(
                            "残高不足または決済失敗（"
                                    + CoinText.format(plugin, cost)
                                    + " ふぐコイン必要）");
                }
            }
            case REFUND_OFFLINE -> {
                plugin.rtpCooldownUntil().remove(playerId);
                plugin.economy()
                        .refundSinkAsync(playerId, cost, "rtp_refund", "refund-" + idemSuffix);
            }
            case REFUND_DEAD, REFUND_COMBAT, REFUND_BOUNDARY, REFUND_WRONG_WORLD,
                    REFUND_NO_SAFE_SPOT -> {
                plugin.rtpCooldownUntil().remove(playerId);
                if (cost > 0L) {
                    plugin.economy()
                            .refundSinkAsync(playerId, cost, "rtp_refund", "refund-" + idemSuffix);
                    if (online) {
                        live.sendMessage(refundNotice(outcome));
                    }
                } else if (online) {
                    live.sendMessage("RTPを中止しました");
                }
            }
            case TELEPORT -> {
                Location from = live.getLocation().clone();
                PetRpgService petService = plugin.petRpgService();
                java.util.List<org.bukkit.entity.LivingEntity> detached =
                        petService != null ? petService.detachCarriedPetsForTeleport(live) : java.util.List.of();
                if (!live.teleport(target)) {
                    if (petService != null && !detached.isEmpty()) {
                        petService.remountCarriedPets(live, detached);
                    }
                    plugin.rtpCooldownUntil().remove(playerId);
                    if (cost > 0L) {
                        plugin.economy()
                                .refundSinkAsync(playerId, cost, "rtp_refund", "refund-" + idemSuffix);
                        live.sendMessage("テレポートがキャンセルされたため全額返金しました");
                    } else {
                        live.sendMessage("テレポートがキャンセルされました");
                    }
                    return;
                }
                if (petService != null) {
                    petService.bringPetsOnTeleport(live, from, target, detached);
                }
                live.sendMessage(
                        "RTP: "
                                + target.getBlockX()
                                + ", "
                                + target.getBlockY()
                                + ", "
                                + target.getBlockZ());
            }
        }
    }

    static PostChargeOutcome decidePostCharge(
            boolean chargeOk,
            boolean online,
            boolean dead,
            boolean inCombat,
            boolean normalWorld,
            boolean hasSafeDestination) {
        return decidePostCharge(
                chargeOk, online, dead, inCombat, false, normalWorld, hasSafeDestination);
    }

    static PostChargeOutcome decidePostCharge(
            boolean chargeOk,
            boolean online,
            boolean dead,
            boolean inCombat,
            boolean boundaryBlocked,
            boolean normalWorld,
            boolean hasSafeDestination) {
        if (!chargeOk) {
            return PostChargeOutcome.FAILED_CHARGE;
        }
        if (!online) {
            return PostChargeOutcome.REFUND_OFFLINE;
        }
        if (dead) {
            return PostChargeOutcome.REFUND_DEAD;
        }
        if (inCombat) {
            return PostChargeOutcome.REFUND_COMBAT;
        }
        if (boundaryBlocked) {
            return PostChargeOutcome.REFUND_BOUNDARY;
        }
        if (!normalWorld) {
            return PostChargeOutcome.REFUND_WRONG_WORLD;
        }
        if (!hasSafeDestination) {
            return PostChargeOutcome.REFUND_NO_SAFE_SPOT;
        }
        return PostChargeOutcome.TELEPORT;
    }

    private static String refundNotice(PostChargeOutcome outcome) {
        return switch (outcome) {
            case REFUND_DEAD -> "死亡中のため RTP を中止し全額返金しました";
            case REFUND_COMBAT -> "戦闘突入のため RTP を中止し全額返金しました";
            case REFUND_BOUNDARY -> "レイド／コロシアムへ移動したため RTP を中止し全額返金しました";
            case REFUND_WRONG_WORLD -> "オーバーワールド外へ移動したため RTP を中止し全額返金しました";
            case REFUND_NO_SAFE_SPOT -> "安全な地点の確保に失敗したため全額返金しました";
            default -> "RTP を中止し全額返金しました";
        };
    }

    private static Location verifyOrResearchSafeDest(
            World world, Location initialDest, int minR, int maxR, int attempts) {
        if (initialDest != null
                && initialDest.getWorld() != null
                && initialDest.getWorld().equals(world)
                && SafeGroundSearch.isSafe(initialDest.clone().subtract(0, 1, 0).getBlock())) {
            return initialDest;
        }
        return findSafeWithRetries(world, minR, maxR, attempts, 4);
    }

    private static Location findSafeWithRetries(
            World world, int minR, int maxR, int attempts, int maxRounds) {
        for (int round = 0; round < maxRounds; round++) {
            Location found = SafeGroundSearch.find(world, minR, maxR, attempts);
            if (found != null) {
                return found;
            }
        }
        return null;
    }
}
