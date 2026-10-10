package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class GachaRerollLogicTest {
    @TempDir java.io.File tempDir;

    @Test
    void itemRerollKeepsLevelAndMarksUsed() {
        // Unit-level: Session.withResult flags without Bukkit prize build.
        UUID id = UUID.randomUUID();
        GachaSessionStore.Session base =
                new GachaSessionStore.Session(
                        id,
                        "COMMON",
                        7,
                        false,
                        false,
                        "COAL",
                        "unbreaking",
                        "unbreaking",
                        null,
                        1L,
                        true,
                        false,
                        false);
        GachaSessionStore.Session next =
                base.withResult(7, false, "DIAMOND", "unbreaking", "unbreaking", null, true);
        assertTrue(next.rerollUsed());
        assertFalse(next.revealed());
        assertEquals(7, next.level());
        assertEquals("DIAMOND", next.materialName());
        assertEquals("unbreaking", next.enchantKey());
    }

    @Test
    void freeSpinFlagPersistsOnSession() {
        Logger logger = Logger.getLogger("reroll-test");
        GachaSessionStore store = new GachaSessionStore(tempDir, logger, s -> null);
        UUID id = UUID.fromString("33333333-3333-3333-3333-333333333333");
        store.put(
                new GachaSessionStore.Session(
                        id,
                        "DIRT",
                        3,
                        false,
                        false,
                        "DIRT",
                        "efficiency",
                        "efficiency",
                        null,
                        2L,
                        false,
                        false,
                        true));
        assertTrue(store.get(id).freeSpin());
        assertFalse(store.get(id).rerollUsed());
    }
}
