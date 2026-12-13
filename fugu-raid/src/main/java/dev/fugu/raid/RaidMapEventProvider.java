package dev.fugu.raid;

import dev.fugu.api.map.MapEventProvider;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/** Exposes active raid runs to FuguMap as a restricted-world banner (coordinates hidden). */
public final class RaidMapEventProvider implements MapEventProvider {
    public static final String PROVIDER_ID = "fugu-raid";

    private final Supplier<Optional<RaidRunService.RaidMapSnapshot>> snapshotSupplier;

    public RaidMapEventProvider(RaidRunService runService) {
        Objects.requireNonNull(runService, "runService");
        this.snapshotSupplier = runService::mapSnapshot;
    }

    RaidMapEventProvider(Supplier<Optional<RaidRunService.RaidMapSnapshot>> snapshotSupplier) {
        this.snapshotSupplier = Objects.requireNonNull(snapshotSupplier, "snapshotSupplier");
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public MapEventCategory category() {
        return MapEventCategory.BOSS_RAID;
    }

    @Override
    public List<MapEventMarker> snapshotEvents(long nowMs) {
        Optional<RaidRunService.RaidMapSnapshot> snapOpt = snapshotSupplier.get();
        if (snapOpt == null || snapOpt.isEmpty()) {
            return List.of();
        }
        RaidRunService.RaidMapSnapshot snap = snapOpt.get();
        if (snap.runId() == null || snap.runId().isBlank()) {
            return List.of();
        }
        long startsAtMs = Math.max(0L, snap.startedAtMs());
        long expiresAtMs = Math.max(0L, snap.expiresAtMs());
        if (expiresAtMs > 0L && nowMs >= expiresAtMs) {
            return List.of();
        }
        String tierName = snap.tierName() == null ? "" : snap.tierName();
        String stateName = snap.stateName() == null ? "" : snap.stateName();
        int participants = Math.max(0, snap.participantCount());
        return List.of(
                new MapEventMarker(
                        "raid:" + snap.runId(),
                        MapEventCategory.BOSS_RAID,
                        "レイド進行中 (" + tierName + ")",
                        "状態: " + stateName + " / 参加: " + participants + "人 (/raid)",
                        "",
                        0.0d,
                        0.0d,
                        0.0d,
                        0.0d,
                        startsAtMs,
                        expiresAtMs,
                        false));
    }
}
