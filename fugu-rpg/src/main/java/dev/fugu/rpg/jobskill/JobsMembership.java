package dev.fugu.rpg.jobskill;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** Resolves Jobs Reborn joined jobs via soft reflection (D-052). */
public final class JobsMembership {
    private final boolean jobsPresent;

    public JobsMembership() {
        Plugin jobs = Bukkit.getPluginManager().getPlugin("Jobs");
        this.jobsPresent = jobs != null && jobs.isEnabled();
    }

    public boolean jobsPresent() {
        return jobsPresent;
    }

    public List<String> joinedJobNames(Player player) {
        if (!jobsPresent) {
            return List.of();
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
                return List.of();
            }
            @SuppressWarnings("unchecked")
            List<Object> progressions =
                    (List<Object>)
                            jobsPlayer.getClass().getMethod("getJobProgression").invoke(jobsPlayer);
            List<String> names = new ArrayList<>();
            for (Object prog : progressions) {
                Object job = prog.getClass().getMethod("getJob").invoke(prog);
                String name = (String) job.getClass().getMethod("getName").invoke(job);
                if (name != null && !name.isBlank()) {
                    names.add(name);
                }
            }
            return List.copyOf(names);
        } catch (ReflectiveOperationException | ClassCastException ex) {
            return List.of();
        }
    }

    public Optional<JobSkillType> resolveSkill(Player player) {
        List<String> jobs = joinedJobNames(player);
        for (String name : jobs) {
            Optional<JobSkillType> skill = JobSkillType.fromJobName(name);
            if (skill.isPresent()) {
                return skill;
            }
        }
        return Optional.empty();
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
