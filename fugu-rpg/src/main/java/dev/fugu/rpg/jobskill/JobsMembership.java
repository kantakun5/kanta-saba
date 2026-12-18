package dev.fugu.rpg.jobskill;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** Resolves Jobs Reborn joined jobs via soft reflection (D-052). */
public final class JobsMembership implements dev.fugu.rpg.tab.JobsSnapshotService.Reader {
    private final boolean jobsPresent;

    public JobsMembership() {
        Plugin jobs =
                Bukkit.getServer() == null
                        ? null
                        : Bukkit.getPluginManager().getPlugin("Jobs");
        this.jobsPresent = jobs != null && jobs.isEnabled();
    }

    public boolean jobsPresent() {
        return jobsPresent;
    }

    /**
     * One joined Jobs job. {@code shortName} may be blank when Jobs does not expose it, and
     * {@code level} is -1 when the level could not be read. Callers must not turn either into a
     * zero or an invented label.
     */
    public record JoinedJob(String name, String shortName, int level) {
        public JoinedJob {
            name = name == null ? "" : name.trim();
            shortName = shortName == null ? "" : shortName.trim();
        }

        public boolean hasLevel() {
            return level >= 0;
        }

        public boolean matches(String raw) {
            String want = normalize(raw);
            if (want.isEmpty()) {
                return false;
            }
            return normalize(name).equals(want) || normalize(shortName).equals(want);
        }
    }

    /**
     * Reads joined jobs and levels on the caller's thread (main thread only).
     *
     * <p>An empty optional means the lookup failed or Jobs is unavailable. An optional holding an
     * empty list means Jobs answered and the player has not joined anything. The two must not be
     * conflated: the first is {@code ?} on TAB, the second is {@code —}.
     */
    public Optional<List<JoinedJob>> readJoinedJobs(Player player) {
        if (!jobsPresent || player == null) {
            return Optional.empty();
        }
        try {
            Class<?> jobsClass = Class.forName("com.gamingmesh.jobs.Jobs");
            Object playerManager = jobsClass.getMethod("getPlayerManager").invoke(null);
            Object jobsPlayer =
                    playerManager
                            .getClass()
                            .getMethod("getJobsPlayer", Player.class)
                            .invoke(playerManager, player);
            if (jobsPlayer == null) {
                return Optional.empty();
            }
            @SuppressWarnings("unchecked")
            List<Object> progressions =
                    (List<Object>)
                            jobsPlayer.getClass().getMethod("getJobProgression").invoke(jobsPlayer);
            if (progressions == null) {
                return Optional.empty();
            }
            List<JoinedJob> jobs = new ArrayList<>();
            for (Object prog : progressions) {
                if (prog == null) {
                    continue;
                }
                Object job = prog.getClass().getMethod("getJob").invoke(prog);
                if (job == null) {
                    continue;
                }
                String name = (String) job.getClass().getMethod("getName").invoke(job);
                if (name == null || name.isBlank()) {
                    continue;
                }
                int level = readLevel(prog);
                jobs.add(new JoinedJob(name, readShortName(job), level));
            }
            return Optional.of(List.copyOf(jobs));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            return Optional.empty();
        }
    }

    public List<String> joinedJobNames(Player player) {
        return readJoinedJobs(player).stream()
                .flatMap(List::stream)
                .map(JoinedJob::name)
                .toList();
    }

    private static int readLevel(Object progression) {
        try {
            Object level = progression.getClass().getMethod("getLevel").invoke(progression);
            return level instanceof Number number ? number.intValue() : -1;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return -1;
        }
    }

    private static String readShortName(Object job) {
        try {
            Object shortName = job.getClass().getMethod("getShortName").invoke(job);
            return shortName instanceof String text ? text : "";
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return "";
        }
    }

    public List<JobSkillType> resolveAllSkills(Player player) {
        List<JobSkillType> out = new ArrayList<>();
        for (String name : joinedJobNames(player)) {
            JobSkillType.fromJobName(name).ifPresent(out::add);
        }
        return List.copyOf(out);
    }

    public static String normalize(String jobName) {
        return jobName == null ? "" : jobName.trim().toLowerCase(Locale.ROOT).replace(" ", "");
    }
}
