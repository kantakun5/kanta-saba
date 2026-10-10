package dev.fugu.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class FaultInjectionAndRestoreTest {
    @Test
    void crashBeforeCommitAndDuplicateSubmit() {
        FaultInjection faults = new FaultInjection();
        AtomicInteger submits = new AtomicInteger();

        faults.armCrashBeforeCommit();
        assertThrows(
                FaultInjection.SimulatedCrashBeforeCommitException.class,
                () -> faults.runSubmit(submits::incrementAndGet));
        assertEquals(0, submits.get());

        faults.armDuplicateSubmit(3);
        Integer last = faults.runSubmit(submits::incrementAndGet);
        assertEquals(3, last);
        assertEquals(3, submits.get());
    }
}
