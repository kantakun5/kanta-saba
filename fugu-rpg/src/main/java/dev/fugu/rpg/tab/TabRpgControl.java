package dev.fugu.rpg.tab;

import dev.fugu.rpg.jobskill.JobsMembership;
import dev.fugu.rpg.jobskill.JobsMembership.JoinedJob;
import java.util.List;
import java.util.Optional;
import org.bukkit.entity.Player;

/**
 * Write path for the representative Jobs choice. Commands call this on the server thread, so it is
 * allowed to ask Jobs directly; the TAB read path never does.
 */
public final class TabRpgControl {
    public enum SelectResult {
        SELECTED,
        /** Jobs is present but the player has not joined that job. */
        UNKNOWN_JOB,
        /** No joined jobs at all. */
        NO_JOBS,
        /** Jobs is missing, disabled, or the lookup failed. */
        UNAVAILABLE
    }

    private final JobsMembership jobs;
    private final TabRpgPreferences preferences;
    private final AfkTracker afk;
    private final JobsPapiConsistency consistency;

    public TabRpgControl(
            JobsMembership jobs,
            TabRpgPreferences preferences,
            AfkTracker afk,
            JobsPapiConsistency consistency) {
        this.jobs = jobs;
        this.preferences = preferences;
        this.afk = afk;
        this.consistency = consistency;
    }

    public boolean jobsPresent() {
        return jobs.jobsPresent();
    }

    /** Live Jobs read for the command detail list. Empty means unavailable, not "not joined". */
    public Optional<List<JoinedJob>> joinedJobs(Player player) {
        return jobs.readJoinedJobs(player);
    }

    public SelectResult selectRepresentative(Player player, String rawJobName) {
        Optional<List<JoinedJob>> read = jobs.readJoinedJobs(player);
        if (read.isEmpty()) {
            return SelectResult.UNAVAILABLE;
        }
        List<JoinedJob> joined = read.get();
        if (joined.isEmpty()) {
            return SelectResult.NO_JOBS;
        }
        for (JoinedJob job : joined) {
            if (job.matches(rawJobName)) {
                preferences.setRepresentativeJob(player.getUniqueId(), job.name());
                return SelectResult.SELECTED;
            }
        }
        return SelectResult.UNKNOWN_JOB;
    }

    public void clearRepresentative(Player player) {
        preferences.clearRepresentativeJob(player.getUniqueId());
    }

    public TabRpgPreferences preferences() {
        return preferences;
    }

    public AfkTracker afk() {
        return afk;
    }

    /**
     * Cross-checks the live job set with Jobs' own {@code jobsr} clean list. Empty when the
     * expansion is unavailable or its answer is a literal placeholder (not a real zero-job
     * answer). Server thread only.
     */
    public Optional<Boolean> papiAgrees(Player player, List<JoinedJob> liveJobs) {
        if (!consistency.available()) {
            return Optional.empty();
        }
        Optional<List<String>> names = consistency.joinedJobNames(player);
        if (names.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(JobsPapiConsistency.agree(names.get(), liveJobs));
    }
}
