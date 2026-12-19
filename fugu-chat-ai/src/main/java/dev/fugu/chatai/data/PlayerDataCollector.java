package dev.fugu.chatai.data;

import dev.fugu.chatai.consent.ConsentPolicy;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;

/**
 * Assembles one {@link PlayerDataSnapshot} for an accepted request: merges the main-thread
 * {@link LivePlayerData} with the {@link PersistentPlayerData} sections this question actually
 * needs, reading only the asking player's rows. Core-dependent items (balance) are obtained
 * only through a verified optional adapter; when Core is absent/old, that section is
 * unavailable and collection continues without it.
 */
public final class PlayerDataCollector {

    private final Path pluginsDir;

    public PlayerDataCollector(Path pluginsDir) {
        this.pluginsDir = pluginsDir;
    }

    /**
     * Collects the snapshot for {@code dayKey} (acceptance day, Tokyo 02:00). Only
     * {@code neededCategories} sections are read. L3 implements.
     */
    public PlayerDataSnapshot collect(
            UUID playerId,
            LivePlayerData live,
            String dayKey,
            Set<ConsentPolicy.Category> neededCategories) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public Path pluginsDir() {
        return pluginsDir;
    }
}
