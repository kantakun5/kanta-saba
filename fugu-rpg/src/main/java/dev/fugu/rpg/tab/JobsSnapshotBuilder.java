package dev.fugu.rpg.tab;

import dev.fugu.rpg.jobskill.JobsMembership.JoinedJob;
import dev.fugu.rpg.tab.JobsTabCache.Snapshot;
import java.util.List;
import java.util.Optional;

/**
 * Pure decision for one player's Jobs snapshot: Jobs API first, {@code jobsr} only as a check or a
 * name-only fallback.
 *
 * <p>Status rules:
 *
 * <ul>
 *   <li>API answered and {@code jobsr} agrees: OK with levels.
 *   <li>API answered and {@code jobsr} disagrees: UNCERTAIN (masked as "not determined").
 *   <li>API failed and {@code jobsr} answered: OK name-only (level -1, no invented level).
 *   <li>API failed and {@code jobsr} unavailable/literal: FAILED ({@code ?}).
 * </ul>
 *
 * <p>A known zero-job answer ({@code None}) is an empty OK list, which the provider turns into
 * {@code NONE} ({@code —}). It is never compared to a display string.
 */
public final class JobsSnapshotBuilder {
    private JobsSnapshotBuilder() {}

    public static Snapshot fromRead(
            Optional<List<JoinedJob>> apiJobs,
            Optional<List<String>> papiNames,
            long nowEpochMs) {
        if (apiJobs != null && apiJobs.isPresent()) {
            List<JoinedJob> jobs = apiJobs.get();
            if (papiNames != null && papiNames.isPresent()
                    && !JobsPapiConsistency.agree(papiNames.get(), jobs)) {
                return Snapshot.uncertain(jobs, nowEpochMs);
            }
            return Snapshot.ok(jobs, nowEpochMs);
        }
        if (papiNames != null && papiNames.isPresent()) {
            List<JoinedJob> fromPapi =
                    papiNames.get().stream()
                            .map(name -> new JoinedJob(name, "", -1))
                            .toList();
            return Snapshot.ok(fromPapi, nowEpochMs);
        }
        return Snapshot.failed(nowEpochMs);
    }
}
