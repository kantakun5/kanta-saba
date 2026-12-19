package dev.fugu.playerux;

import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

public final class MirrorService {
    enum PostChargeOutcome {
        FAILED_CHARGE,
        REFUND_OFFLINE,
        REFUND_DEAD,
        REFUND_COMBAT,
        REFUND_BOUNDARY,
        REFUND_MOVED,
        REFUND_NO_HOME,
        TELEPORT
    }

    private MirrorService() {}

    public static void run(FuguPlayerUxPlugin plugin, Player player) {
        if (player == null || !player.isOnline() || player.isDead()) {
            return;
        }
        if (BoundaryWorldGuard.isBoundaryBlocked(player)) {
            player.sendMessage(BoundaryWorldGuard.MIRROR_DENIED);
            return;
        }
        UUID playerId = player.getUniqueId();
        if (plugin.inCombat(playerId)) {
            player.sendMessage("戦闘中は鏡を使えません");
            return;
        }
        long cd = plugin.getConfig().getLong("mirror-cooldown-ms", 300_000L);
        if (!plugin.checkCooldown(plugin.mirrorCooldownUntil(), playerId, cd)) {
            player.sendMessage("魔法の鏡クールダウン中です");
            return;
        }
        if (!plugin.isEnabled()) {
            plugin.mirrorCooldownUntil().remove(playerId);
            return;
        }
        long castMs = plugin.getConfig().getLong("mirror-cast-ms", 3000L);
        Location start = player.getLocation().clone();
        player.sendMessage("詠唱中…動かないでください");
        boolean scheduled = false;
        try {
            PluginTasks.runLater(
                    plugin,
                    () -> onCastComplete(plugin, playerId, start),
                    Math.max(1L, castMs / 50L));
            scheduled = true;
        } finally {
            if (!scheduled) {
                plugin.mirrorCooldownUntil().remove(playerId);
            }
        }
    }

    private static void onCastComplete(FuguPlayerUxPlugin plugin, UUID playerId, Location start) {
        Player live = Bukkit.getPlayer(playerId);
        if (live == null || !live.isOnline() || live.isDead()) {
            plugin.mirrorCooldownUntil().remove(playerId);
            return;
        }
        if (BoundaryWorldGuard.isBoundaryBlocked(live)) {
            live.sendMessage(BoundaryWorldGuard.MIRROR_DENIED);
            plugin.mirrorCooldownUntil().remove(playerId);
            return;
        }
        if (movedDuringCast(live.getLocation(), start)) {
            live.sendMessage("詠唱がキャンセルされました（料金なし）");
            plugin.mirrorCooldownUntil().remove(playerId);
            return;
        }
        if (plugin.inCombat(playerId)) {
            live.sendMessage("戦闘中のため中止");
            plugin.mirrorCooldownUntil().remove(playerId);
            return;
        }
        long cost = plugin.getConfig().getLong("mirror-cost-minor", 150_000L);
        EconomyClient.CostPolicy costPolicy = EconomyClient.classifyCost(cost);
        if (costPolicy == EconomyClient.CostPolicy.NEGATIVE_INVALID) {
            plugin.getLogger().warning("Invalid negative mirror-cost-minor: " + cost);
            live.sendMessage("魔法の鏡の設定が不正です（管理者にお問い合わせください）");
            plugin.mirrorCooldownUntil().remove(playerId);
            return;
        }
        String idemSuffix = System.currentTimeMillis() + "-" + UUID.randomUUID();
        if (costPolicy == EconomyClient.CostPolicy.FREE) {
            handlePostCharge(plugin, playerId, 0L, idemSuffix, start, true);
            return;
        }
        boolean handed = false;
        try {
            plugin.economy()
                    .chargeSinkAsync(
                            playerId,
                            cost,
                            "mirror",
                            idemSuffix,
                            ok -> handlePostCharge(plugin, playerId, cost, idemSuffix, start, ok));
            handed = true;
        } finally {
            if (!handed) {
                plugin.mirrorCooldownUntil().remove(playerId);
            }
        }
    }

    private static void handlePostCharge(
            FuguPlayerUxPlugin plugin,
            UUID playerId,
            long cost,
            String idemSuffix,
            Location start,
            boolean chargeOk) {
        Player live = Bukkit.getPlayer(playerId);
        boolean online = live != null && live.isOnline();
        boolean dead = online && live.isDead();
        boolean combat = plugin.inCombat(playerId);
        boolean boundaryBlocked = online && BoundaryWorldGuard.isBoundaryBlocked(live);
        boolean moved = online && movedDuringCast(live.getLocation(), start);
        Location dest =
                (chargeOk && online && !dead && !combat && !boundaryBlocked && !moved)
                        ? resolveHome(live)
                        : null;
        boolean hasHome = dest != null && dest.getWorld() != null;
        PostChargeOutcome outcome =
                decidePostCharge(chargeOk, online, dead, combat, boundaryBlocked, moved, hasHome);
        switch (outcome) {
            case FAILED_CHARGE -> {
                plugin.mirrorCooldownUntil().remove(playerId);
                if (online) {
                    live.sendMessage(
                            "残高不足（"
                                    + CoinText.format(plugin, cost)
                                    + " ふぐコイン必要）");
                }
            }
            case REFUND_OFFLINE -> {
                plugin.mirrorCooldownUntil().remove(playerId);
                plugin.economy()
                        .refundSinkAsync(playerId, cost, "mirror_refund", "refund-" + idemSuffix);
            }
            case REFUND_DEAD, REFUND_COMBAT, REFUND_BOUNDARY, REFUND_MOVED, REFUND_NO_HOME -> {
                plugin.mirrorCooldownUntil().remove(playerId);
                if (cost > 0L) {
                    plugin.economy()
                            .refundSinkAsync(playerId, cost, "mirror_refund", "refund-" + idemSuffix);
                    if (online) {
                        live.sendMessage(refundNotice(outcome));
                    }
                } else if (online) {
                    live.sendMessage("魔法の鏡を中止しました");
                }
            }
            case TELEPORT -> {
                Location from = live.getLocation().clone();
                PetRpgService petService = plugin.petRpgService();
                java.util.List<org.bukkit.entity.LivingEntity> detached =
                        petService != null ? petService.detachCarriedPetsForTeleport(live) : java.util.List.of();
                if (!live.teleport(dest)) {
                    if (petService != null && !detached.isEmpty()) {
                        petService.remountCarriedPets(live, detached);
                    }
                    plugin.mirrorCooldownUntil().remove(playerId);
                    if (cost > 0L) {
                        plugin.economy()
                                .refundSinkAsync(
                                        playerId, cost, "mirror_refund", "refund-" + idemSuffix);
                        live.sendMessage("テレポートがキャンセルされたため全額返金しました");
                    } else {
                        live.sendMessage("テレポートがキャンセルされました");
                    }
                    return;
                }
                if (petService != null) {
                    petService.bringPetsOnTeleport(live, from, dest, detached);
                }
                live.sendMessage("魔法の鏡で戻りました");
            }
        }
    }

    static PostChargeOutcome decidePostCharge(
            boolean chargeOk,
            boolean online,
            boolean dead,
            boolean inCombat,
            boolean moved,
            boolean hasHome) {
        return decidePostCharge(chargeOk, online, dead, inCombat, false, moved, hasHome);
    }

    static PostChargeOutcome decidePostCharge(
            boolean chargeOk,
            boolean online,
            boolean dead,
            boolean inCombat,
            boolean boundaryBlocked,
            boolean moved,
            boolean hasHome) {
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
        if (moved) {
            return PostChargeOutcome.REFUND_MOVED;
        }
        if (!hasHome) {
            return PostChargeOutcome.REFUND_NO_HOME;
        }
        return PostChargeOutcome.TELEPORT;
    }

    private static String refundNotice(PostChargeOutcome outcome) {
        return switch (outcome) {
            case REFUND_DEAD -> "死亡中のため魔法の鏡を中止し全額返金しました";
            case REFUND_COMBAT -> "戦闘突入のため魔法の鏡を中止し全額返金しました";
            case REFUND_BOUNDARY -> "レイド／コロシアムへ移動したため魔法の鏡を中止し全額返金しました";
            case REFUND_MOVED -> "移動したため魔法の鏡を中止し全額返金しました";
            case REFUND_NO_HOME -> "帰還先が見つからないため全額返金しました";
            default -> "魔法の鏡を中止し全額返金しました";
        };
    }

    private static boolean movedDuringCast(Location current, Location start) {
        if (current == null || start == null || current.getWorld() == null || start.getWorld() == null) {
            return true;
        }
        if (!current.getWorld().equals(start.getWorld())) {
            return true;
        }
        return current.distanceSquared(start) > 0.25;
    }

    static Location resolveHome(Player player) {
        Location bed = player.getRespawnLocation();
        if (bed != null && bed.getWorld() != null) {
            return bed;
        }
        World world = Bukkit.getWorlds().isEmpty() ? player.getWorld() : Bukkit.getWorlds().get(0);
        return world == null ? null : world.getSpawnLocation().add(0.5, 0, 0.5);
    }
}
