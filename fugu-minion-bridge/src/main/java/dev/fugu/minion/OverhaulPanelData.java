package dev.fugu.minion;

import java.util.List;

/** Read-only snapshot handed to the hub panel (no DB access on the main thread — DB probes run async). */
record OverhaulPanelData(
        boolean economyOk,
        boolean moneyOk,
        boolean restoreOk,
        String blockReasonOrNull,
        List<MinionSnap> minions,
        boolean achievementKnown,
        int achievement,
        int deliveredCount,
        int awaitingCount,
        int quarantinedCount,
        int nextStageOrMinusOne) {

    record MinionSnap(
            String locKey,
            int locationId,
            long individualId,
            long generation,
            String typeId,
            int level,
            int nextLevel,
            long actions,
            long requiredActions,
            boolean priceKnown,
            long priceMinor,
            String currencyId) {}

    static final OverhaulPanelData EMPTY =
            new OverhaulPanelData(false, false, false, "未接続", List.of(), false, 0, 0, 0, 0, -1);
}
