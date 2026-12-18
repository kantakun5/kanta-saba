package dev.fugu.rpg.tab;

import dev.fugu.rpg.jobskill.JobsMembership;
import dev.fugu.rpg.jobskill.JobsMembership.JoinedJob;
import dev.fugu.rpg.tab.JobsTabCache.Snapshot;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Builds the Jobs snapshot on the server thread once per cycle.
 *
 * <p>Reflection and PlaceholderAPI are only touched here, never from a TAB read. Each cycle makes
 * one pass over online players and stores an immutable answer per UUID.
 */
public final class JobsSnapshotService {

    public interface Reader {
        boolean jobsPresent();

        Optional<List<JoinedJob>> readJoinedJobs(Player player);
    }

    public interface PapiConsistency {
        boolean available();

        Optional<List<String>> joinedJobNames(Player player);
    }

    public static final int DEFAULT_PAPI_CHECK_SECONDS = JobsPapiCheckSettings.DEFAULT_SECONDS;

    private final Reader jobs;
    private final JobsTabCache cache;
    private final PapiConsistency consistency;
    private final long ttlMillis;
    private final int consistencyEveryCycles;
    private final Logger logger;
    private final Set<UUID> mismatch = new HashSet<>();
    private long cycle;

    public JobsSnapshotService(
            Reader jobs,
            JobsTabCache cache,
            PapiConsistency consistency,
            long ttlMillis,
            int consistencyEveryCycles,
            Logger logger) {
        this.jobs = jobs;
        this.cache = cache;
        this.consistency = consistency;
        this.ttlMillis = Math.max(0L, ttlMillis);
        this.consistencyEveryCycles = Math.max(0, consistencyEveryCycles);
        this.logger = logger;
    }

    public JobsSnapshotService(
            JobsMembership jobs,
            JobsTabCache cache,
            JobsPapiConsistency consistency,
            long ttlMillis,
            int consistencyEveryCycles,
            Logger logger) {
        this((Reader) jobs, cache, (PapiConsistency) consistency, ttlMillis, consistencyEveryCycles, logger);
    }

    /**
     * One snapshot cycle. Must run on the primary server thread; otherwise it does nothing so a
     * stray caller cannot touch Bukkit from an asynchronous TAB placeholder.
     */
    public void refresh() {
        refresh(Bukkit.getOnlinePlayers(), System.currentTimeMillis(), Bukkit.isPrimaryThread());
    }

    /**
     * Testable form of {@link #refresh()}. The production entry point delegates to this with the
     * live online players, the wall clock and the primary-thread flag.
     */
    public void refresh(Iterable<? extends Player> players, long now, boolean primaryThread) {
        if (!primaryThread) {
            return;
        }
        if (!jobs.jobsPresent()) {
            cache.clear();
            mismatch.clear();
            return;
        }
        cycle++;
        boolean checkConsistency =
                consistencyEveryCycles > 0
                        && consistency.available()
                        && cycle % consistencyEveryCycles == 0;
        Map<UUID, Snapshot> next = new HashMap<>();
        for (Player player : players) {
            UUID id = player.getUniqueId();
            Optional<List<JoinedJob>> read;
            try {
                read = jobs.readJoinedJobs(player);
            } catch (RuntimeException ex) {
                // One broken player must not stop the cycle for everyone else.
                read = Optional.empty();
            }
            Optional<List<String>> papiNames;
            if (checkConsistency || read.isEmpty()) {
                // One placeholder call per player: periodic check, or a name-only fallback when
                // the Jobs API read failed. Never a per-row/per-TAB-call evaluation.
                papiNames = consistency.joinedJobNames(player);
            } else {
                papiNames = Optional.empty();
            }
            if (read.isEmpty()) {
                mismatch.remove(id);
                next.put(id, JobsSnapshotBuilder.fromRead(read, papiNames, now));
                continue;
            }
            Snapshot snapshot;
            if (checkConsistency) {
                snapshot = JobsSnapshotBuilder.fromRead(read, papiNames, now);
                if (snapshot.status() == JobsTabCache.ReadStatus.UNCERTAIN) {
                    if (mismatch.add(id)) {
                        warnMismatch(player, read.get().size(), papiNames.orElse(List.of()).size());
                    }
                } else {
                    mismatch.remove(id);
                }
            } else {
                snapshot =
                        mismatch.contains(id)
                                ? Snapshot.uncertain(read.get(), now)
                                : Snapshot.ok(read.get(), now);
            }
            next.put(id, snapshot);
        }
        cache.replaceAll(next);
    }

    private void warnMismatch(Player player, int apiCount, int papiCount) {
        logger.warning(
                "Jobs/TAB: jobsr names disagree for "
                        + player.getName()
                        + " (api="
                        + apiCount
                        + " papi="
                        + papiCount
                        + "). TAB shows undetermined until they agree.");
    }

    public long ttlMillis() {
        return ttlMillis;
    }

    public int consistencyEveryCycles() {
        return consistencyEveryCycles;
    }

    public boolean jobsPresent() {
        return jobs.jobsPresent();
    }

    public JobsTabCache cache() {
        return cache;
    }
}
