package dev.fugu.life.mapper;

import dev.fugu.api.skill.LifeSkillService.LifeJobKey;
import dev.fugu.life.core.LifeJobId;
import java.util.Objects;

/** One-to-one round-trip mapping between the core enum and the SPI enum (both ordinal 0..6). */
public final class LifeJobKeyMapper {

    private LifeJobKeyMapper() {
    }

    public static LifeJobKey toKey(LifeJobId jobId) {
        Objects.requireNonNull(jobId, "jobId");
        return LifeJobKey.fromStableId(jobId.wireOrdinal());
    }

    public static LifeJobId toId(LifeJobKey key) {
        Objects.requireNonNull(key, "key");
        return LifeJobId.fromOrdinal(key.stableId());
    }

    public static int stableId(LifeJobId jobId) {
        return toKey(jobId).stableId();
    }

    public static int wireOrdinal(LifeJobKey key) {
        return toId(key).wireOrdinal();
    }
}
