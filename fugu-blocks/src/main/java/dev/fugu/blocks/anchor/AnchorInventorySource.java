package dev.fugu.blocks.anchor;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/**
 * Production per-item inventory capture for anchor checkpoints (B-233b
 * SEEDED-STORED-DRAFT-SNAPSHOT, plan B-233b-B1-B3 §2.2): captures the current
 * confirmed inventory records over the <em>same</em> SQLite connection that
 * builds the checkpoint, so a checkpoint and its inventory snapshot always
 * describe one transaction. Implementations must be read-only over the
 * supplied connection and fail closed (throw) on any unreadable or
 * mismatched evidence instead of returning partial records.
 */
@FunctionalInterface
public interface AnchorInventorySource {

    /** Captures the current inventory records (deterministically sorted by canonical line). */
    List<ExternalWalStore.InventoryRecord> capture(Connection connection)
            throws SQLException, IOException;

    /** Source that always captures an empty inventory (no records in any area). */
    static AnchorInventorySource empty() {
        return connection -> List.of();
    }
}
