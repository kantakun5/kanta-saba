package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChainedLedgerTest {

    @TempDir Path tempDir;

    @Test
    void appendAndVerifyChain() throws Exception {
        Path file = tempDir.resolve("ledger.jsonl");
        ChainedLedger ledger = new ChainedLedger(file, "gen-1");
        assertTrue(ledger.reload().ok());
        ledger.append("{\"type\":\"A\",\"v\":1}");
        ledger.append("{\"type\":\"B\",\"v\":2}");
        ChainedLedger.LoadResult loaded = ledger.verify();
        assertTrue(loaded.ok(), String.valueOf(loaded.errorOrNull()));
        assertEquals(2, loaded.entries().size());
        assertEquals(2L, loaded.headSeq());
        assertEquals("{\"type\":\"A\",\"v\":1}", loaded.entries().get(0).payloadJson());
        // Fresh instance reloads the same head.
        ChainedLedger fresh = new ChainedLedger(file, "gen-1");
        assertTrue(fresh.reload().ok());
        assertEquals(2L, fresh.headSeq());
        assertEquals(loaded.headHash(), fresh.headHash());
    }

    @Test
    void tamperedPayloadBreaksChain() throws Exception {
        Path file = tempDir.resolve("ledger.jsonl");
        ChainedLedger ledger = new ChainedLedger(file, "gen-1");
        ledger.append("{\"type\":\"A\",\"v\":1}");
        String text = Files.readString(file, StandardCharsets.UTF_8);
        Files.writeString(file, text.replace("\"v\":1", "\"v\":9"), StandardCharsets.UTF_8);
        ChainedLedger.LoadResult loaded = ledger.verify();
        assertFalse(loaded.ok());
    }

    @Test
    void sequenceGapBreaksChain() throws Exception {
        Path file = tempDir.resolve("ledger.jsonl");
        ChainedLedger ledger = new ChainedLedger(file, "gen-1");
        ledger.append("{\"n\":1}");
        ledger.append("{\"n\":2}");
        ledger.append("{\"n\":3}");
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        Files.write(file, List.of(lines.get(0), lines.get(2)), StandardCharsets.UTF_8);
        assertFalse(ledger.verify().ok());
    }

    @Test
    void generationMismatchFailsClosed() throws Exception {
        Path file = tempDir.resolve("ledger.jsonl");
        ChainedLedger ledger = new ChainedLedger(file, "gen-1");
        ledger.append("{\"n\":1}");
        ChainedLedger other = new ChainedLedger(file, "gen-2");
        assertFalse(other.reload().ok());
    }
}
