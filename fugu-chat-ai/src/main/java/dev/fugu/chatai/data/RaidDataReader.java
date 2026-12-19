package dev.fugu.chatai.data;

import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

/** Read-only FuguRaid YAML reader ({@code raid-stats.yml}). */
public final class RaidDataReader {

    private final Path raidStatsYml;

    public RaidDataReader(Path raidStatsYml) {
        this.raidStatsYml = raidStatsYml;
    }

    public Optional<PlayerDataSnapshot.RaidSummary> read(UUID playerId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public Path raidStatsYml() {
        return raidStatsYml;
    }
}
