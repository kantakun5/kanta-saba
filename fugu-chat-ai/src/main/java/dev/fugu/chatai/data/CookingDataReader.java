package dev.fugu.chatai.data;

import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

/** Read-only FuguCooking SQLite reader ({@code cooking.db}): dish dex and chef profile. */
public final class CookingDataReader {

    private final Path cookingDb;

    public CookingDataReader(Path cookingDb) {
        this.cookingDb = cookingDb;
    }

    public Optional<PlayerDataSnapshot.CookingSummary> read(UUID playerId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public Path cookingDb() {
        return cookingDb;
    }
}
