package dev.fugu.chatai.data;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Jobs Reborn reader via reflection. Main-thread only, like the existing integration; when
 * Jobs is absent or shapes mismatch, both readers report unavailable instead of guessing.
 *
 * <p>Mirrors {@code JobsMembership} (fugu-rpg): plugin presence via the plugin manager, then
 * {@code Jobs.getPlayerManager().getJobsPlayer(Player).getJobProgression()}. Unlike that
 * reader, XP fields are mapped too: {@code getLevel()}, {@code getExperience()} (current XP)
 * and {@code getMaxExperience()}. Remaining XP is emitted only when {@code 0 <= experience <
 * maxExperience}; a maxed, unbounded or unreadable progression yields a {@code null}
 * remaining (never an asserted zero).
 *
 * <p>{@link #readAll} returns {@code null} when Jobs is unavailable/failed (the same meaning
 * as JobsMembership's empty Optional) and an empty list when Jobs answered that the player
 * joined nothing. {@link #readHunter} matches the Jobs hunter by display or short name
 * ({@code hunter} / {@code ハンター} / {@code 狩人}, as in fugu-rpg {@code JobSkillType}).
 *
 * <p>Unreadable level/experience ({@code -1} sentinels, as in {@code JobsMembership}) fail
 * the whole read closed: they are never clamped to {@code 0}, because a asserted level 0 /
 * XP 0 would fabricate progress (patrol C-4).
 */
public final class JobsDataReader {

    private static final Set<String> HUNTER_ALIASES = Set.of("hunter", "ハンター", "狩人");

    /** Package-private so unit tests can pin the sentinel mapping without a live Jobs. */
    record ExtendedJob(
            String name, String shortName, long level, long experience, Long remaining) {}

    public JobsDataReader() {}

    /** All joined Jobs progressions; {@code null} when Jobs is unavailable or unreadable. */
    public List<PlayerDataSnapshot.JobLevel> readAll(Player player) {
        Optional<List<ExtendedJob>> all = readExtended(player);
        if (all.isEmpty()) {
            return null;
        }
        List<PlayerDataSnapshot.JobLevel> jobs = new ArrayList<>();
        for (ExtendedJob job : all.get()) {
            jobs.add(new PlayerDataSnapshot.JobLevel(
                    job.name(), job.level(), job.experience(), job.remaining()));
        }
        return List.copyOf(jobs);
    }

    /** Jobs hunter progression; empty when Jobs/hunter data is unavailable (never zero). */
    public Optional<PlayerDataSnapshot.JobLevel> readHunter(Player player) {
        return readExtended(player)
                .flatMap(
                        jobs ->
                                jobs.stream()
                                        .filter(
                                                job ->
                                                        isHunter(job.name())
                                                                || isHunter(job.shortName()))
                                        .findFirst()
                                        .map(
                                                job ->
                                                        new PlayerDataSnapshot.JobLevel(
                                                                job.name(),
                                                                job.level(),
                                                                job.experience(),
                                                                job.remaining())));
    }

    static boolean isHunter(String jobName) {
        return jobName != null && HUNTER_ALIASES.contains(normalizeJobName(jobName));
    }

    private Optional<List<ExtendedJob>> readExtended(Player player) {
        if (player == null || !jobsPresent()) {
            return Optional.empty();
        }
        try {
            Class<?> jobsClass = Class.forName("com.gamingmesh.jobs.Jobs");
            Object playerManager = jobsClass.getMethod("getPlayerManager").invoke(null);
            if (playerManager == null) {
                return Optional.empty();
            }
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
            return mapProgressions(progressions);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            return Optional.empty();
        }
    }

    /**
     * Maps Jobs progressions reflectively. A negative level/experience sentinel in <em>any</em>
     * progression fails the whole mapping closed ({@link Optional#empty()} = unavailable);
     * an unreadable max only leaves that progression's remaining XP unconfirmed.
     */
    static Optional<List<ExtendedJob>> mapProgressions(List<Object> progressions)
            throws ReflectiveOperationException {
        List<ExtendedJob> jobs = new ArrayList<>();
        for (Object prog : progressions) {
            if (prog == null) {
                continue;
            }
            Object job = prog.getClass().getMethod("getJob").invoke(prog);
            if (job == null) {
                continue;
            }
            String name = readString(job, "getName");
            if (name == null || name.isBlank()) {
                continue;
            }
            long level = readLong(prog, "getLevel", -1L);
            long experience = readLong(prog, "getExperience", -1L);
            if (level < 0L || experience < 0L) {
                return Optional.empty();
            }
            long maxExperience = readLong(prog, "getMaxExperience", -1L);
            Long remaining = null;
            if (maxExperience > experience) {
                remaining = maxExperience - experience;
            }
            jobs.add(
                    new ExtendedJob(
                            name.trim(),
                            readString(job, "getShortName"),
                            level,
                            experience,
                            remaining));
        }
        return Optional.of(List.copyOf(jobs));
    }

    private static boolean jobsPresent() {
        try {
            if (Bukkit.getServer() == null) {
                return false;
            }
            Plugin jobs = Bukkit.getPluginManager().getPlugin("Jobs");
            return jobs != null && jobs.isEnabled();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static String readString(Object target, String method) {
        try {
            Object value = target.getClass().getMethod(method).invoke(target);
            return value instanceof String text ? text : null;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return null;
        }
    }

    private static long readLong(Object target, String method, long fallback) {
        try {
            Object value = target.getClass().getMethod(method).invoke(target);
            return value instanceof Number number ? number.longValue() : fallback;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return fallback;
        }
    }

    static String normalizeJobName(String jobName) {
        return jobName == null
                ? ""
                : jobName.trim().toLowerCase(Locale.ROOT).replace(" ", "");
    }
}
