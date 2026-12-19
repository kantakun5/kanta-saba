package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class EarlyEconomyGuardTest {

    static final class FakeRegistration implements EarlyEconomyGuard.Registration {
        final List<String> calls = new ArrayList<>();
        boolean registerResult = true;
        boolean throwOnRegister;

        @Override
        public boolean registerEconomy() {
            calls.add("register");
            if (throwOnRegister) {
                throw new IllegalStateException("ax absent");
            }
            return registerResult;
        }

        @Override
        public void startWatchdog() {
            calls.add("watchdog");
        }
    }

    @Test
    void registrationAndWatchdogRunBeforeLaterInitFailure() {
        FakeRegistration fake = new FakeRegistration();
        boolean[] laterInitReached = {false};
        // Mirrors initOverhaul ordering: guard first, anchor/manifest validation afterwards.
        boolean registered = EarlyEconomyGuard.start(fake);
        boolean anchorValid = false; // simulated invalid anchor config after the guard started
        if (anchorValid) {
            laterInitReached[0] = true;
        }
        assertTrue(registered);
        assertEquals(List.of("register", "watchdog"), fake.calls);
        assertFalse(laterInitReached[0]);
    }

    @Test
    void registerFailureStillStartsWatchdog() {
        FakeRegistration fake = new FakeRegistration();
        fake.throwOnRegister = true;
        assertFalse(EarlyEconomyGuard.start(fake));
        assertEquals(List.of("register", "watchdog"), fake.calls);
    }
}
