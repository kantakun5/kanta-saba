package dev.fugu.chatai.data;

import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

/** Read-only FuguCombat YAML reader ({@code players.yml}); saved at most every 20 seconds. */
public final class CombatDataReader {

    private final Path playersYml;

    public CombatDataReader(Path playersYml) {
        this.playersYml = playersYml;
    }

    public Optional<PlayerDataSnapshot.CombatSummary> readCombat(UUID playerId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Combat hunter ({@code job-xp.hunter}); empty when the job/plugin data is unavailable. */
    public Optional<PlayerDataSnapshot.JobLevel> readHunter(UUID playerId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public Path playersYml() {
        return playersYml;
    }
}
