package dev.fugu.minion;

/**
 * Starts the fail-closed economy provider registration and its watchdog before any other overhaul
 * initialization (anchor/manifest/generation validation). AxMinions must never be reachable in the
 * {@code hooks.economy=custom} null-provider state with this provider unregistered, so later init
 * failures or early returns cannot skip registration.
 */
final class EarlyEconomyGuard {
    private EarlyEconomyGuard() {}

    interface Registration {
        boolean registerEconomy();

        void startWatchdog();
    }

    /** Registers the provider, then starts the watchdog; both are attempted even if one fails. */
    static boolean start(Registration registration) {
        boolean ok = false;
        try {
            ok = registration.registerEconomy();
        } catch (Throwable ignored) {
            ok = false;
        }
        try {
            registration.startWatchdog();
        } catch (Throwable ignored) {
            // Watchdog re-verification also runs on reload detection; absence is logged by callers.
        }
        return ok;
    }
}
