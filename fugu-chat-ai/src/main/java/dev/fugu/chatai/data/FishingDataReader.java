package dev.fugu.chatai.data;

import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

/** Read-only FuguFishing SQLite reader ({@code fishing.db}): dex, records and tournaments. */
public final class FishingDataReader {

    private final Path fishingDb;

    public FishingDataReader(Path fishingDb) {
        this.fishingDb = fishingDb;
    }

    public Optional<PlayerDataSnapshot.FishingSummary> read(UUID playerId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public Path fishingDb() {
        return fishingDb;
    }
}
