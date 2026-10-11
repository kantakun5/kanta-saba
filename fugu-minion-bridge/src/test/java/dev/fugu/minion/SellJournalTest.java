package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SellJournalTest {
    @Test
    void roundTrip_skipsCorrupt_andDeletes(@TempDir Path dir) throws Exception {
        SellJournal journal = new SellJournal(dir, Logger.getLogger("minion-test"));
        UUID owner = UUID.fromString("22222222-2222-2222-2222-222222222222");
        String op = "minion-sell-" + UUID.randomUUID();
        SellJournal.Pending pending = new SellJournal.Pending(op, owner, "2026-10-11", 160L, "fugu_coin");
        assertTrue(journal.write(pending));
        Files.writeString(dir.resolve("corrupt.txt"), "nope");
        assertFalse(journal.write(new SellJournal.Pending("not-an-id", owner, "2026-10-11", 1L, "fugu_coin")));

        var loaded = journal.load();
        assertEquals(1, loaded.size());
        assertEquals(pending, loaded.get(0));

        journal.delete(op);
        assertTrue(journal.load().isEmpty());
        assertTrue(Files.exists(dir.resolve("corrupt.txt")));
    }
}
