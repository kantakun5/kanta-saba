package dev.fugu.rpg.tab;

import dev.fugu.rpg.jobskill.JobsMembership;
import dev.fugu.rpg.jobskill.JobsMembership.JoinedJob;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.bukkit.entity.Player;

/**
 * Optional read-only probe of Jobs Reborn's own {@code jobsr} PlaceholderAPI expansion.
 *
 * <p>Measured on 2026-11-15 (B-134-0):
 *
 * <ul>
 *   <li>{@code %jobsr_user_jobs_clean%} is the only useful list form. Zero jobs returns
 *       {@code None}; one job returns {@code Miner}; several return {@code Builder, Miner} in
 *       <b>join order</b> (not level or name order).
 *   <li>When Jobs is stopped, or the placeholder name is unsupported, the literal placeholder text
 *       is returned. That is "unavailable", never a job named {@code %jobsr_...%}.
 *   <li>Zero jobs must be decided by this known-empty answer or by the Jobs service, never by
 *       comparing a display string such as {@code —} to a job name.
 * </ul>
 *
 * <p>Only one placeholder is evaluated per player per check. It runs on the server thread from
 * {@link JobsSnapshotService}; no {@code %sync:} wrapper and no async placeholder path is used.
 * Parsed text is never forwarded to a client.
 */
public final class JobsPapiConsistency implements JobsSnapshotService.PapiConsistency {

    private static final String PLACEHOLDER = "%jobsr_user_jobs_clean%";
    private static final String NONE = "none";

    private final Method setPlaceholders;
    private final Method isRegistered;

    public JobsPapiConsistency() {
        Method setter = null;
        Method registry = null;
        try {
            Class<?> api = Class.forName("me.clip.placeholderapi.PlaceholderAPI");
            setter = api.getMethod("setPlaceholders", Player.class, String.class);
            try {
                registry = api.getMethod("isRegistered", String.class);
            } catch (NoSuchMethodException ignored) {
                registry = null;
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
            setter = null;
        }
        this.setPlaceholders = setter;
        this.isRegistered = registry;
    }

    public boolean available() {
        return setPlaceholders != null && jobsrRegistered();
    }

    private boolean jobsrRegistered() {
        if (isRegistered == null) {
            // Older PAPI has no isRegistered. Assume the expansion exists; a literal answer is
            // rejected by parseJobNames anyway.
            return true;
        }
        try {
            Object result = isRegistered.invoke(null, "jobsr");
            return Boolean.TRUE.equals(result);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return false;
        }
    }

    /**
     * Returns the Jobs own joined names in join order.
     *
     * <p>{@code Optional.empty()} means "not available" (Jobs stopped, expansion missing, literal
     * placeholder, unreadable answer). {@code Optional.of(List.of())} means a known zero jobs
     * ({@code None}) and is different from "not available".
     */
    public Optional<List<String>> joinedJobNames(Player player) {
        if (player == null || setPlaceholders == null) {
            return Optional.empty();
        }
        try {
            Object raw = setPlaceholders.invoke(null, player, PLACEHOLDER);
            return parseJobNames(raw instanceof String text ? text : null);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return Optional.empty();
        }
    }

    /**
     * Parses the measured {@code jobsr_user_jobs_clean} answer.
     *
     * <p>Rules: blank or any literal {@code %} is unavailable; case-insensitive {@code None} is a
     * known empty list; other answers are comma separated names with surrounding spaces trimmed and
     * order preserved. A {@code None} mixed with real names is inconsistent and treated as
     * unavailable instead of inventing a job called "None".
     */
    public static Optional<List<String>> parseJobNames(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String text = raw.trim();
        if (text.isEmpty() || text.indexOf('%') >= 0) {
            return Optional.empty();
        }
        if (text.equalsIgnoreCase(NONE)) {
            return Optional.of(List.of());
        }
        List<String> names = new ArrayList<>();
        for (String part : text.split(",")) {
            String name = part.trim();
            if (name.isEmpty()) {
                continue;
            }
            if (name.equalsIgnoreCase(NONE)) {
                return Optional.empty();
            }
            names.add(name);
        }
        return names.isEmpty() ? Optional.empty() : Optional.of(List.copyOf(names));
    }

    /**
     * True when the {@code jobsr} names and the Jobs API jobs are the same set. Order is ignored:
     * the API list keeps join order for the default representative, but Jobs versions differ in how
     * they order the API collection. Missing or extra jobs are a disagreement.
     */
    public static boolean agree(List<String> papiNames, List<JoinedJob> apiJobs) {
        if (papiNames == null || apiJobs == null) {
            return false;
        }
        if (papiNames.size() != apiJobs.size()) {
            return false;
        }
        Set<String> papi = new HashSet<>();
        for (String name : papiNames) {
            String key = JobsMembership.normalize(name);
            if (key.isEmpty() || !papi.add(key)) {
                return false;
            }
        }
        Set<String> api = new HashSet<>();
        for (JoinedJob job : apiJobs) {
            String key = JobsMembership.normalize(job.name());
            if (key.isEmpty() || !api.add(key)) {
                return false;
            }
        }
        return papi.equals(api);
    }
}
