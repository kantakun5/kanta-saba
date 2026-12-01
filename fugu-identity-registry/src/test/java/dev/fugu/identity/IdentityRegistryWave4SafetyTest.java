package dev.fugu.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.PersonId;
import dev.fugu.contracts.ids.PrincipalId;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression test for W4-D fugu-identity-registry thread-safety fix (BUG-064). */
final class IdentityRegistryWave4SafetyTest {
    @Test
    void bug064ConcurrentBindsSerializeCleanly(@TempDir Path dir) throws Exception {
        try (IdentityRegistry registry = new IdentityRegistry(dir.resolve("id.db"))) {
            ExecutorService pool = Executors.newFixedThreadPool(4);
            try {
                List<Callable<FuguErrorCode>> tasks = new ArrayList<>();
                for (int i = 0; i < 20; i++) {
                    final int idx = i;
                    tasks.add(
                            () ->
                                    registry.bind(
                                            new PrincipalId("mc:p" + idx),
                                            new PersonId("person-" + idx)));
                }
                for (Future<FuguErrorCode> f : pool.invokeAll(tasks)) {
                    assertEquals(FuguErrorCode.OK, f.get());
                }
                assertEquals(21L, registry.revision());
            } finally {
                pool.shutdownNow();
            }
        }
    }
}
