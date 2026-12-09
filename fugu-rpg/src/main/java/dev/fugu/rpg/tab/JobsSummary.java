package dev.fugu.rpg.tab;

import dev.fugu.rpg.jobskill.JobsMembership;
import dev.fugu.rpg.jobskill.JobsMembership.JoinedJob;
import java.util.List;
import java.util.Optional;

/**
 * Pure rules for the one representative Jobs entry.
 *
 * <p>The player's saved choice wins while that job is still joined. If the player left the job (or
 * never chose), the first joined job is used without overwriting the saved choice, so rejoining the
 * old job restores the player's own selection. A short name is used only when no other joined job
 * shares it; otherwise the canonical job name is used. No combat class level is ever produced here.
 */
public final class JobsSummary {
    private JobsSummary() {}

    public static Optional<JoinedJob> representative(List<JoinedJob> jobs, String preferredName) {
        if (jobs == null || jobs.isEmpty()) {
            return Optional.empty();
        }
        String want = JobsMembership.normalize(preferredName);
        if (!want.isEmpty()) {
            for (JoinedJob job : jobs) {
                if (job.matches(want)) {
                    return Optional.of(job);
                }
            }
        }
        return Optional.of(jobs.get(0));
    }

    /**
     * Row label such as {@code Miner Lv12}. The level is added only when Jobs reported one; an
     * unreadable level must not become {@code Lv0}.
     */
    public static String label(List<JoinedJob> jobs, JoinedJob representative) {
        if (representative == null) {
            return "";
        }
        String name = representative.name();
        String shortName = representative.shortName();
        if (!shortName.isBlank() && uniqueShortName(jobs, shortName)) {
            name = shortName;
        }
        if (representative.hasLevel()) {
            return name + " Lv" + representative.level();
        }
        return name;
    }

    public static int otherCount(List<JoinedJob> jobs) {
        if (jobs == null || jobs.isEmpty()) {
            return 0;
        }
        return jobs.size() - 1;
    }

    /**
     * Human summary for commands: the representative label, plus how many other jobs exist.
     *
     * <p>A single job prints only the representative (no {@code +0} / "他0件"). Two or more jobs keep
     * the existing count suffix. This does not reorder jobs or change short-name rules.
     */
    public static String summary(List<JoinedJob> jobs, JoinedJob representative) {
        if (representative == null) {
            return "";
        }
        String label = label(jobs, representative);
        int others = otherCount(jobs);
        return others > 0 ? label + " 他" + others + "件" : label;
    }

    /**
     * Command text for the current representative. A single job prints the representative alone:
     * no count suffix and no source marker. Two or more jobs keep the count and the source marker.
     */
    public static String summaryWithSource(
            List<JoinedJob> jobs, JoinedJob representative, String source) {
        String summary = summary(jobs, representative);
        if (jobs == null || jobs.size() <= 1) {
            return summary;
        }
        return summary + " (" + source + ")";
    }

    /** True when at most one joined job carries this short name. Blank is never unique. */
    public static boolean uniqueShortName(List<JoinedJob> jobs, String shortName) {
        String want = JobsMembership.normalize(shortName);
        if (want.isEmpty() || jobs == null) {
            return false;
        }
        int matches = 0;
        for (JoinedJob job : jobs) {
            if (JobsMembership.normalize(job.shortName()).equals(want)) {
                matches++;
                if (matches > 1) {
                    return false;
                }
            }
        }
        return matches == 1;
    }
}
