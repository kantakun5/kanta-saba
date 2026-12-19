package dev.fugu.chatai.data;

import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

/** Read-only cooperative-hunt residue reader (FuguRpg hunt/residue files). */
public final class HuntDataReader {

    private final Path fuguRpgDir;

    public HuntDataReader(Path fuguRpgDir) {
        this.fuguRpgDir = fuguRpgDir;
    }

    public Optional<PlayerDataSnapshot.HuntSummary> read(UUID playerId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public Path fuguRpgDir() {
        return fuguRpgDir;
    }
}
