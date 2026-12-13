package dev.fugu.rpg.hunt;

import dev.fugu.api.map.MapEventProvider;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/** Exposes active Hunt encounters to FuguMap without exposing restricted colosseum coordinates. */
public final class HuntMapEventProvider implements MapEventProvider {
    public static final String PROVIDER_ID = "fugu-rpg-hunt";

    private final Supplier<Optional<HuntService.HuntMapSnapshot>> snapshotSupplier;
    private final String colosseumWorldName;

    public HuntMapEventProvider(HuntService huntService) {
        Objects.requireNonNull(huntService, "huntService");
        this.snapshotSupplier = huntService::mapSnapshot;
        this.colosseumWorldName = huntService.colosseum().worldName();
    }

    HuntMapEventProvider(
            Supplier<Optional<HuntService.HuntMapSnapshot>> snapshotSupplier,
            String colosseumWorldName) {
        this.snapshotSupplier = Objects.requireNonNull(snapshotSupplier, "snapshotSupplier");
        this.colosseumWorldName =
                (colosseumWorldName == null || colosseumWorldName.isBlank())
                        ? HuntColosseumService.DEFAULT_WORLD_NAME
                        : colosseumWorldName;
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
        Optional<HuntService.HuntMapSnapshot> snapOpt = snapshotSupplier.get();
        if (snapOpt == null || snapOpt.isEmpty()) {
            return List.of();
        }
        HuntService.HuntMapSnapshot snap = snapOpt.get();
        if (snap.huntId() == null || snap.huntId().isBlank()) {
            return List.of();
        }
        long startsAtMs = Math.max(0L, snap.startedAtMs());
        long expiresAtMs = Math.max(0L, snap.expiresAtMs());
        if (expiresAtMs > 0L && nowMs >= expiresAtMs) {
            return List.of();
        }
        boolean colosseum =
                snap.colosseumMode()
                        || HuntColosseumService.isColosseumWorldName(
                                snap.worldName(), colosseumWorldName);
        boolean coordsValid =
                snap.worldName() != null
                        && !snap.worldName().isBlank()
                        && Double.isFinite(snap.x())
                        && Double.isFinite(snap.y())
                        && Double.isFinite(snap.z());
        boolean locationVisible = !colosseum && coordsValid;
        String worldName = locationVisible ? snap.worldName() : "";
        double x = locationVisible ? snap.x() : 0.0d;
        double y = locationVisible ? snap.y() : 0.0d;
        double z = locationVisible ? snap.z() : 0.0d;
        double radius =
                locationVisible && Double.isFinite(snap.radius())
                        ? Math.max(0.0d, snap.radius())
                        : 0.0d;
        int participants = Math.max(0, snap.participantCount());
        String bossName = snap.bossName() == null ? "" : snap.bossName();
        String description =
                locationVisible
                        ? "アリーナ戦闘中 / 参加: " + participants + "人 (/hunt)"
                        : "コロシアム戦闘中 / 参加: " + participants + "人 (/hunt で参加・観戦)";
        return List.of(
                new MapEventMarker(
                        "hunt:" + snap.huntId(),
                        MapEventCategory.BOSS_RAID,
                        "ハント開催中: " + bossName,
                        description,
                        worldName,
                        x,
                        y,
                        z,
                        radius,
                        startsAtMs,
                        expiresAtMs,
                        locationVisible));
    }
}
