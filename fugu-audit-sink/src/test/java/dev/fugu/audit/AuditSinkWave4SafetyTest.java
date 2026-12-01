package dev.fugu.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.error.FuguErrorCode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression test for W4-D fugu-audit-sink thread-safety fix (BUG-064). */
final class AuditSinkWave4SafetyTest {
    @Test
    void bug064ConcurrentAppendsPreserveHashChain(@TempDir Path dir) throws Exception {
        try (AuditSink sink = new AuditSink(dir.resolve("audit.db"))) {
            ExecutorService pool = Executors.newFixedThreadPool(4);
            try {
                List<Callable<FuguErrorCode>> tasks = new ArrayList<>();
                for (int i = 0; i < 20; i++) {
                    final int idx = i;
                    tasks.add(() -> sink.append(Map.of("k", idx)));
                }
                for (Future<FuguErrorCode> f : pool.invokeAll(tasks)) {
                    assertEquals(FuguErrorCode.OK, f.get());
                }
                assertEquals(20L, sink.size());
                assertTrue(sink.verifyChain());
            } finally {
                pool.shutdownNow();
            }
        }
    }
}
