package dev.fugu.life.activity;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import dev.fugu.api.skill.LifeSkillService;

/**
 * Internal registered-source catalog (spec 3.4 S4): one-to-many
 * {@code sourceId -> Set<AllowedParentSpec>}. {@code sourceId} is fixed to
 * {@code ^[a-z][a-z0-9_-]{1,23}$} ({@code :} forbidden, preserving the S3 four-namespace
 * disjointness). A source may emit only its allow-listed {@code (domain, entityKind,
 * componentCount)} parent shapes — this is what makes cross-source duplicate detection on
 * one shared canonical parent sound.
 */
public final class RegisteredSourceRegistry {

    public record AllowedParentSpec(String domain, String entityKind, int expectedComponentCount) {
        public AllowedParentSpec {
            Objects.requireNonNull(domain, "domain");
            Objects.requireNonNull(entityKind, "entityKind");
            if (expectedComponentCount < 1 || expectedComponentCount > 4) {
                throw new IllegalArgumentException(
                        "expectedComponentCount must be 1..4: " + expectedComponentCount);
            }
        }

        public boolean matches(LifeSkillService.CanonicalParentId parent) {
            return parent.domain().equals(domain)
                    && parent.entityKind().equals(entityKind)
                    && parent.components().size() == expectedComponentCount;
        }
    }

    private static final Pattern SOURCE_ID_PATTERN = Pattern.compile("^[a-z][a-z0-9_-]{1,23}$");

    private final Map<String, Set<AllowedParentSpec>> sources = new LinkedHashMap<>();

    public RegisteredSourceRegistry() {
    }

    /** Spec example catalog (fugu-life / fishing / cooking / crops sources). */
    public static RegisteredSourceRegistry createDefault() {
        RegisteredSourceRegistry registry = new RegisteredSourceRegistry();
        registry.register("fugu_life", new AllowedParentSpec("life", "solo", 2));
        registry.register("fugu_life", new AllowedParentSpec("fishing", "cast", 1));
        registry.register("fugu_fishing", new AllowedParentSpec("fishing", "cast", 1));
        registry.register("fugu_cooking", new AllowedParentSpec("cooking", "dish", 1));
        registry.register("fugu_crops", new AllowedParentSpec("crop", "harvest", 1));
        registry.register("fugu_life", new AllowedParentSpec("explorer", "chunk", 2));
        registry.register("fugu_minions", new AllowedParentSpec("minion", "xp", 3));
        return registry;
    }

    public static boolean isValidSourceId(String sourceId) {
        return sourceId != null && SOURCE_ID_PATTERN.matcher(sourceId).matches();
    }

    public synchronized void register(String sourceId, AllowedParentSpec spec) {
        Objects.requireNonNull(spec, "spec");
        if (!isValidSourceId(sourceId)) {
            throw new IllegalArgumentException("sourceId must match ^[a-z][a-z0-9_-]{1,23}$: " + sourceId);
        }
        sources.computeIfAbsent(sourceId, ignored -> new LinkedHashSet<>()).add(spec);
    }

    public synchronized boolean isRegistered(String sourceId, LifeSkillService.CanonicalParentId parent) {
        if (parent == null || !isValidSourceId(sourceId)) {
            return false;
        }
        Set<AllowedParentSpec> specs = sources.get(sourceId);
        if (specs == null) {
            return false;
        }
        for (AllowedParentSpec spec : specs) {
            if (spec.matches(parent)) {
                return true;
            }
        }
        return false;
    }

    public synchronized Set<AllowedParentSpec> allowedSpecs(String sourceId) {
        Set<AllowedParentSpec> specs = sources.get(sourceId);
        return specs == null ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(specs));
    }

    public synchronized Set<String> sourceIds() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(sources.keySet()));
    }
}
