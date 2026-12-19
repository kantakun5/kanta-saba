package dev.fugu.chatai.data;

import java.util.List;
import java.util.UUID;
import org.bukkit.entity.Player;

/**
 * Immutable main-thread capture of the asking player's online-only inputs (Jobs reflection,
 * advancements and inventory aggregates). The {@link Player} reference is for same-tick
 * readers only and must never be retained into async work or sent anywhere; the player UUID
 * and login generation here are internal identity checks, never model input.
 *
 * <p>A {@code null} section means that same-tick read failed or was unavailable (for example
 * Jobs absent); the collector maps it to an unavailable snapshot section, never to zero.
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
        this.jobsJobs = jobsJobs == null ? null : copyWithoutNulls(jobsJobs);
        this.advancements = advancements == null
                ? null
                : new PlayerDataSnapshot.AdvancementSummary(
                        advancements.doneCount(),
                        advancements.titleCatalogNames() == null
                                ? List.of()
                                : copyWithoutNulls(advancements.titleCatalogNames()));
        this.inventoryMaterials =
                inventoryMaterials == null ? null : copyWithoutNulls(inventoryMaterials);
    }

    private static <T> List<T> copyWithoutNulls(List<T> source) {
        java.util.List<T> copy = new java.util.ArrayList<>();
        for (T element : source) {
            if (element != null) {
                copy.add(element);
            }
        }
        return List.copyOf(copy);
    }

    /**
     * Captures on the main thread for the currently connected player. L3 implements.
     * Each same-tick reader is isolated: a failure (including a not-yet-linked L3b reader)
     * yields a {@code null} section instead of aborting the whole capture. A {@code null}
     * player yields an all-null capture stamped with the given generation/time.
     */
    public static LivePlayerData capture(Player player, long loginGeneration, long capturedAtMs) {
        if (player == null) {
            return new LivePlayerData(null, loginGeneration, capturedAtMs, null, null, null);
        }
        UUID playerId;
        try {
            playerId = player.getUniqueId();
        } catch (RuntimeException | LinkageError ex) {
            return new LivePlayerData(null, loginGeneration, capturedAtMs, null, null, null);
        }
        List<PlayerDataSnapshot.JobLevel> jobs = null;
        try {
            jobs = new JobsDataReader().readAll(player);
        } catch (RuntimeException | LinkageError ignored) {
            jobs = null;
        }
        PlayerDataSnapshot.AdvancementSummary advancements = null;
        try {
            advancements = new AdvancementReader().read(player);
        } catch (RuntimeException | LinkageError ignored) {
            advancements = null;
        }
        List<PlayerDataSnapshot.MaterialCount> materials = null;
        try {
            materials = new InventoryReader().readAggregates(player);
        } catch (RuntimeException | LinkageError ignored) {
            materials = null;
        }
        return new LivePlayerData(
                playerId, loginGeneration, capturedAtMs, jobs, advancements, materials);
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
