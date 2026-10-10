package dev.fugu.harness;

import dev.fugu.controller.ControllerStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Restore rehearsal helpers: prove controller epoch is not overwritten by game restore evidence. */
public final class RestoreRehearsal {
    public record BackupEpochEvidence(long observedControllerEpoch, String backupLabel) {}

    public record RehearsalReport(
            long liveEpochBefore, long liveEpochAfter, boolean refusedGameRestore, List<String> steps) {}

    public RehearsalReport rehearse(ControllerStore liveStore, BackupEpochEvidence evidence) {
        Objects.requireNonNull(liveStore, "liveStore");
        Objects.requireNonNull(evidence, "evidence");
        List<String> steps = new ArrayList<>();
        long before = liveStore.epochHighWatermark();
        steps.add("recorded live high-watermark=" + before);

        boolean refused = false;
        try {
            liveStore.refuseApplyGameRestoreEvidence();
        } catch (UnsupportedOperationException ex) {
            refused = true;
            steps.add("refused apply of backup evidence label=" + evidence.backupLabel());
        }

        // Audited recovery may bump above any observed epoch, but never apply backup value directly.
        long target = Math.max(before, evidence.observedControllerEpoch()) + 1L;
        while (liveStore.epochHighWatermark() < target) {
            liveStore.nextEpoch();
        }
        steps.add("re-established epoch high-watermark=" + liveStore.epochHighWatermark());
        return new RehearsalReport(before, liveStore.epochHighWatermark(), refused, List.copyOf(steps));
    }
}
