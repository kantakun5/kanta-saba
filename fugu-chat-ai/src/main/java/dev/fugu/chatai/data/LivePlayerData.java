package dev.fugu.chatai.data;

import java.util.List;
import java.util.UUID;
import org.bukkit.entity.Player;

/**
 * Immutable main-thread capture of the asking player's online-only inputs (Jobs reflection,
 * advancements and inventory aggregates). The {@link Player} reference is for same-tick
 * readers only and must never be retained into async work or sent anywhere; the player UUID
 * and login generation here are internal identity checks, never model input.
 */
public final class LivePlayerData {

    private final UUID playerId;
    private final long loginGeneration;
    private final long capturedAtMs;
    private final List<PlayerDataSnapshot.JobLevel> jobsJobs;
    private final PlayerDataSnapshot.AdvancementSummary advancements;
    private final List<PlayerDataSnapshot.MaterialCount> inventoryMaterials;

    public LivePlayerData(
            UUID playerId,
            long loginGeneration,
            long capturedAtMs,
            List<PlayerDataSnapshot.JobLevel> jobsJobs,
            PlayerDataSnapshot.AdvancementSummary advancements,
            List<PlayerDataSnapshot.MaterialCount> inventoryMaterials) {
        this.playerId = playerId;
        this.loginGeneration = loginGeneration;
        this.capturedAtMs = capturedAtMs;
        this.jobsJobs = jobsJobs;
        this.advancements = advancements;
        this.inventoryMaterials = inventoryMaterials;
    }

    /** Captures on the main thread for the currently connected player. L3 implements. */
    public static LivePlayerData capture(Player player, long loginGeneration, long capturedAtMs) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public UUID playerId() {
        return playerId;
    }

    public long loginGeneration() {
        return loginGeneration;
    }

    public long capturedAtMs() {
        return capturedAtMs;
    }

    public List<PlayerDataSnapshot.JobLevel> jobsJobs() {
        return jobsJobs;
    }

    public PlayerDataSnapshot.AdvancementSummary advancements() {
        return advancements;
    }

    public List<PlayerDataSnapshot.MaterialCount> inventoryMaterials() {
        return inventoryMaterials;
    }
}
