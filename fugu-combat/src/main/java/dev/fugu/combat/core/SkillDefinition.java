package dev.fugu.combat.core;

/** Static skill definition. Numbers are configured in code for P1. */
public record SkillDefinition(
        String id,
        String jobId,
        String name,
        String element,
        int soulCost,
        double cooldownSeconds,
        double baseMultiplier,
        boolean ultimate,
        String description) {

    public SkillDefinition {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("id");
        }
        if (jobId == null || jobId.isBlank()) {
            throw new IllegalArgumentException("jobId");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name");
        }
        if (soulCost < 0) {
            throw new IllegalArgumentException("soulCost");
        }
        if (cooldownSeconds < 0.0) {
            throw new IllegalArgumentException("cooldownSeconds");
        }
        if (baseMultiplier < 0.0) {
            throw new IllegalArgumentException("baseMultiplier");
        }
        description = description == null ? "" : description;
    }

    public long cooldownMillis() {
        return Math.max(0L, Math.round(cooldownSeconds * 1000.0));
    }
}
