package dev.fugu.chatai.data;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Read-only FuguLife SQLite reader ({@code life.db}): life jobs and the daily quest set. */
public final class LifeDataReader {

    private final Path lifeDb;

    public LifeDataReader(Path lifeDb) {
        this.lifeDb = lifeDb;
    }

    public List<PlayerDataSnapshot.JobLevel> readJobs(UUID playerId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** The acceptance-day set only; a crossed 02:00 boundary is never re-dated to today. */
    public Optional<PlayerDataSnapshot.LifeQuestSet> readDailyQuests(UUID playerId, String dayKey) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Recent (up to 7 days) quest history slots for locally permitted questions. */
    public List<PlayerDataSnapshot.LifeQuestSlot> readRecentHistory(UUID playerId, String todayDayKey) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public Path lifeDb() {
        return lifeDb;
    }
}
