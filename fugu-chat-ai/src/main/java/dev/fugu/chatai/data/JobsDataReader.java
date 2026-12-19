package dev.fugu.chatai.data;

import java.util.List;
import java.util.Optional;
import org.bukkit.entity.Player;

/**
 * Jobs Reborn reader via reflection. Main-thread only, like the existing integration; when
 * Jobs is absent or shapes mismatch, both readers report unavailable instead of guessing.
 */
public final class JobsDataReader {

    public JobsDataReader() {}

    public List<PlayerDataSnapshot.JobLevel> readAll(Player player) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Jobs hunter progression; empty when Jobs/hunter data is unavailable (never zero). */
    public Optional<PlayerDataSnapshot.JobLevel> readHunter(Player player) {
        throw new UnsupportedOperationException("L0 skeleton");
    }
}
