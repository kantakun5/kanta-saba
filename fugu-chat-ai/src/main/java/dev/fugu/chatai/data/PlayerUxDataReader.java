package dev.fugu.chatai.data;

import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

/**
 * Read-only FuguPlayerUx death-location reader. The result is internal-only: exact
 * coordinates have no allow-list category and are never included in a model snapshot
 * (additional-design section 2.1).
 */
public final class PlayerUxDataReader {

    public record DeathLocation(String worldCatalogName, double x, double y, double z) {}

    private final Path lastDeathsYml;

    public PlayerUxDataReader(Path lastDeathsYml) {
        this.lastDeathsYml = lastDeathsYml;
    }

    public Optional<DeathLocation> read(UUID playerId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public Path lastDeathsYml() {
        return lastDeathsYml;
    }
}
