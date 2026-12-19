package dev.fugu.chatai.data;

import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

/** Read-only FuguRpg YAML reader (lifetime XP and attack-tree counts). */
public final class RpgDataReader {

    private final Path fuguRpgDir;

    public RpgDataReader(Path fuguRpgDir) {
        this.fuguRpgDir = fuguRpgDir;
    }

    public Optional<PlayerDataSnapshot.RpgSummary> read(UUID playerId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public Path fuguRpgDir() {
        return fuguRpgDir;
    }
}
