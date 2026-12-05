package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OwnerBookTest {
    @Test
    void roundTrip_idempotentSpend_andDayRoll(@TempDir Path dir) {
        Path file = dir.resolve("owners.txt");
        UUID player = UUID.fromString("11111111-1111-1111-1111-111111111111");
        OwnerBook book = new OwnerBook();
        assertFalse(book.enabled(player));
        book.setEnabled(player, true);
        assertTrue(book.addSpent(player, "2026-10-11", "minion-sell-aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", 80L));
        assertFalse(book.addSpent(player, "2026-10-11", "minion-sell-aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", 80L));
        assertEquals(80L, book.spent(player, "2026-10-11"));
        assertTrue(book.save(file));

        OwnerBook loaded = OwnerBook.load(file);
        assertTrue(loaded.enabled(player));
        assertEquals(80L, loaded.spent(player, "2026-10-11"));
        assertFalse(loaded.addSpent(player, "2026-10-11", "minion-sell-aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", 80L));

        assertTrue(loaded.addSpent(player, "2026-10-12", "minion-sell-bbbbbbbb-bbbb-cccc-dddd-eeeeeeeeeeee", 5L));
        assertEquals(0L, loaded.spent(player, "2026-10-11"));
        assertEquals(5L, loaded.spent(player, "2026-10-12"));

        loaded.setEnabled(player, false);
        assertTrue(loaded.save(file));
        assertFalse(OwnerBook.load(file).enabled(player));
    }

    @Test
    void latePastDayAddSpent_doesNotOverwriteCurrentDay() {
        UUID player = UUID.fromString("11111111-1111-1111-1111-111111111111");
        OwnerBook book = new OwnerBook();
        assertTrue(book.addSpent(player, "2026-10-12", "minion-sell-today-1", 150L));
        assertFalse(book.addSpent(player, "2026-10-11", "minion-sell-yesterday-1", 80L));
        assertEquals(150L, book.spent(player, "2026-10-12"));
        assertEquals(0L, book.spent(player, "2026-10-11"));
        assertTrue(book.addSpent(player, "2026-10-12", "minion-sell-today-2", 50L));
        assertEquals(200L, book.spent(player, "2026-10-12"));
    }

    @Test
    void addSpent_rejectsNullOrMalformedDateWithoutOverwriting() {
        UUID player = UUID.fromString("11111111-1111-1111-1111-111111111111");
        OwnerBook book = new OwnerBook();
        assertFalse(book.addSpent(null, "2026-10-12", "op-1", 10L));
        assertFalse(book.addSpent(player, null, "op-1", 10L));
        assertFalse(book.addSpent(player, "", "op-1", 10L));
        assertFalse(book.addSpent(player, "2026-1-2", "op-1", 10L));
        assertEquals(0L, book.spent(null, "2026-10-12"));
        assertEquals(0L, book.spent(player, null));
        assertFalse(book.counted(null, "2026-10-12", "op-1"));
    }
}
