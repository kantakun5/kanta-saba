package dev.fugu.api.summary;

import java.util.UUID;

/**
 * Hub-owned log of player events for the absence summary.
 *
 * <p>Emitters call {@code Bukkit.getServicesManager().load(PlayerLifeLog.class)} and, when it is
 * non-null, {@link #record}. A failure must return without throwing so the game action continues.
 * {@code detail} is one short Japanese line. Blank detail keeps the kind only.
 */
public interface PlayerLifeLog {
    void record(UUID playerId, LifeKind kind, String detail, long epochMs);
}
