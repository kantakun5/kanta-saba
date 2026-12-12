package dev.fugu.lounge.cointoss;

import java.util.Collection;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

/**
 * Pure geometric finder for the player standing in front of the challenger.
 */
public final class CoinTossTargetFinder {
    public static final double DEFAULT_MAX_DISTANCE = 8.0;
    public static final double DEFAULT_MIN_DOT = 0.50; // ~60 degree cone half-angle

    public record Candidate(UUID id, double x, double y, double z, boolean valid) {}

    private CoinTossTargetFinder() {}

    /**
     * Pure math helper (testable without Bukkit server) to pick the best front-facing candidate.
     */
    public static Optional<UUID> findBestCandidate(
            double originX,
            double originY,
            double originZ,
            double dirX,
            double dirY,
            double dirZ,
            Collection<Candidate> candidates,
            double maxDistance,
            double minDot) {
        if (candidates == null || candidates.isEmpty()) {
            return Optional.empty();
        }
        double dirLen = Math.sqrt(dirX * dirX + dirY * dirY + dirZ * dirZ);
        if (dirLen < 1e-6) {
            return Optional.empty();
        }
        double ndx = dirX / dirLen;
        double ndy = dirY / dirLen;
        double ndz = dirZ / dirLen;
        double maxDistSq = maxDistance * maxDistance;

        UUID bestId = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (Candidate c : candidates) {
            if (c == null || !c.valid() || c.id() == null) {
                continue;
            }
            double vx = c.x() - originX;
            double vy = c.y() - originY;
            double vz = c.z() - originZ;
            double distSq = vx * vx + vy * vy + vz * vz;
            if (distSq < 1e-6 || distSq > maxDistSq) {
                continue;
            }
            double dist = Math.sqrt(distSq);
            double dot = (vx * ndx + vy * ndy + vz * ndz) / dist;
            if (dot < minDot) {
                continue;
            }
            // Prefer closer & more centered targets
            double score = dist * (1.25 - 0.5 * dot);
            if (score < bestScore) {
                bestScore = score;
                bestId = c.id();
            }
        }
        return Optional.ofNullable(bestId);
    }

    /**
     * Finds the closest visible player in front of {@code challenger} within {@value #DEFAULT_MAX_DISTANCE}m.
     */
    public static Optional<Player> findPlayerInFront(Player challenger, double maxDistance) {
        Objects.requireNonNull(challenger, "challenger");
        Location eye = challenger.getEyeLocation();
        if (eye.getWorld() == null) {
            return Optional.empty();
        }
        Vector dir = eye.getDirection();
        var players = eye.getWorld().getPlayers();
        var candidates = players.stream()
                .filter(p -> !p.getUniqueId().equals(challenger.getUniqueId()))
                .filter(p -> p.isOnline() && p.getGameMode() != GameMode.SPECTATOR && challenger.canSee(p))
                .map(p -> {
                    Location pe = p.getEyeLocation();
                    return new Candidate(p.getUniqueId(), pe.getX(), pe.getY(), pe.getZ(), true);
                })
                .toList();
        Optional<UUID> best = findBestCandidate(
                eye.getX(), eye.getY(), eye.getZ(),
                dir.getX(), dir.getY(), dir.getZ(),
                candidates,
                maxDistance,
                DEFAULT_MIN_DOT);
        if (best.isEmpty()) {
            return Optional.empty();
        }
        UUID id = best.get();
        return players.stream().filter(p -> p.getUniqueId().equals(id)).findFirst();
    }
}
