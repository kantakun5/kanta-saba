package dev.fugu.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.error.FuguErrorCode;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AuditSinkTest {
    @TempDir
    Path tempDir;

    @Test
    void appendOnlyChainVerifies() {
        try (AuditSink sink = new AuditSink(tempDir.resolve("audit.db"))) {
            assertEquals(FuguErrorCode.OK, sink.append(Map.of("event", "boot", "n", 1)));
            assertEquals(FuguErrorCode.OK, sink.append(Map.of("event", "reward", "n", 2)));
            assertEquals(2L, sink.size());
            assertTrue(sink.verifyChain());
        }
    }
}
