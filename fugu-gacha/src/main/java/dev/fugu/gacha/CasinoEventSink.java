package dev.fugu.gacha;

import java.util.UUID;

/** Callback sink notifying Companion bridge & vanilla GUIs of casino state changes & juice events. */
public interface CasinoEventSink {
    CasinoEventSink NOOP =
            new CasinoEventSink() {
                @Override
                public void onStateChanged(UUID playerId, String notice) {}

                @Override
                public void onJuiceEvent(
                        UUID playerId,
                        CasinoJuice.Tier tier,
                        String title,
                        String subtitle,
                        long payoutMinor,
                        long profitMinor,
                        long jackpotBonusMinor,
                        int multiplierBps) {}
            };

    void onStateChanged(UUID playerId, String notice);

    /** Lightweight 10Hz Crash flight tick (skips SQLite & balance queries). */
    default void onFlightTick(UUID playerId) {
        onStateChanged(playerId, "");
    }

    void onJuiceEvent(
            UUID playerId,
            CasinoJuice.Tier tier,
            String title,
            String subtitle,
            long payoutMinor,
            long profitMinor,
            long jackpotBonusMinor,
            int multiplierBps);
}
