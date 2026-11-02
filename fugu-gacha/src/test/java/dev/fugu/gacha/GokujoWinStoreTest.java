package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GokujoWinStoreTest {
    @TempDir Path tmp;

    @Test
    void recordsAndFulfillsAWin() {
        GokujoWinStore store = new GokujoWinStore(tmp.toFile(), quiet());
        GokujoWinStore.Claim claim =
                store.recordWin(
                                UUID.randomUUID(),
                                "player",
                                new GokujoPrizePool.Prize("prize", "景品", 1))
                        .orElseThrow();
        assertEquals(1, store.listOpen().size());
        assertTrue(store.fulfill(claim.claimId(), "op", "note").isPresent());
        assertEquals(0, store.listOpen().size());
    }

    @Test
    void unwritableStoreDoesNotReturnAClaim() throws Exception {
        Path notADirectory = tmp.resolve("not-a-directory");
        Files.writeString(notADirectory, "x");
        GokujoWinStore store = new GokujoWinStore(notADirectory.toFile(), quiet());
        assertTrue(
                store.recordWin(
                                UUID.randomUUID(),
                                "player",
                                new GokujoPrizePool.Prize("prize", "景品", 1))
                        .isEmpty());
    }

    private static Logger quiet() {
        Logger logger = Logger.getAnonymousLogger();
        logger.setLevel(Level.OFF);
        return logger;
    }
}
