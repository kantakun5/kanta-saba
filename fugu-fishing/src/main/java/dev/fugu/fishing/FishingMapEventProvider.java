package dev.fugu.fishing;

import dev.fugu.api.map.MapEventProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;

/** Exposes active fishing tournaments and Nabura hotspots to FuguMap. */
public final class FishingMapEventProvider implements MapEventProvider {
    public static final String PROVIDER_ID = "fugu-fishing";
    private static final String NABURA_DESCRIPTION = "レア魚率+10% / 待ち時間-25%";

    private final Supplier<Optional<FishingTournamentService.ActiveTourneySnapshot>> tourneySupplier;
    private final Supplier<List<NaburaService.NaburaSpot>> spotsSupplier;
    private final DoubleSupplier naburaRadiusSupplier;

    public FishingMapEventProvider(
            FishingTournamentService tourneyService, NaburaService naburaService) {
        Objects.requireNonNull(tourneyService, "tourneyService");
        Objects.requireNonNull(naburaService, "naburaService");
        this.tourneySupplier = tourneyService::activeTourneySnapshot;
        this.spotsSupplier = naburaService::activeSpots;
        this.naburaRadiusSupplier = naburaService::naburaRadiusBlocks;
    }

    FishingMapEventProvider(
            Supplier<Optional<FishingTournamentService.ActiveTourneySnapshot>> tourneySupplier,
            Supplier<List<NaburaService.NaburaSpot>> spotsSupplier,
            DoubleSupplier naburaRadiusSupplier) {
        this.tourneySupplier = Objects.requireNonNull(tourneySupplier, "tourneySupplier");
        this.spotsSupplier = Objects.requireNonNull(spotsSupplier, "spotsSupplier");
        this.naburaRadiusSupplier = Objects.requireNonNull(naburaRadiusSupplier, "naburaRadiusSupplier");
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public MapEventCategory category() {
        return MapEventCategory.FISHING;
    }

    @Override
    public List<MapEventMarker> snapshotEvents(long nowMs) {
        List<MapEventMarker> markers = new ArrayList<>();
        Optional<FishingTournamentService.ActiveTourneySnapshot> tourneyOpt = tourneySupplier.get();
        if (tourneyOpt != null && tourneyOpt.isPresent()) {
            FishingTournamentService.ActiveTourneySnapshot snap = tourneyOpt.get();
            long startsAtMs = Math.max(0L, snap.startedAtMs());
            long expiresAtMs = Math.max(0L, snap.endsAtMs());
            if (expiresAtMs <= 0L || nowMs < expiresAtMs) {
                markers.add(
                        new MapEventMarker(
                                "fishing:tourney:" + startsAtMs,
                                MapEventCategory.FISHING,
                                "釣り大会: " + safeText(snap.modeLabel()),
                                buildTourneyDescription(snap),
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

        List<NaburaService.NaburaSpot> spots = spotsSupplier.get();
        if (spots != null && !spots.isEmpty()) {
            double rawRadius = naburaRadiusSupplier.getAsDouble();
            double radius = Double.isFinite(rawRadius) ? Math.max(0.0d, rawRadius) : 0.0d;
            for (NaburaService.NaburaSpot spot : spots) {
                if (spot == null
                        || spot.id() == null
                        || spot.worldName() == null
                        || spot.worldName().isBlank()
                        || spot.expiresAtMs() <= nowMs
                        || !Double.isFinite(spot.x())
                        || !Double.isFinite(spot.y())
                        || !Double.isFinite(spot.z())) {
                    continue;
                }
                markers.add(
                        new MapEventMarker(
                                "fishing:nabura:" + spot.id(),
                                MapEventCategory.FISHING,
                                spot.lava() ? "溶岩ナブラ発生" : "水面ナブラ発生",
                                NABURA_DESCRIPTION,
                                spot.worldName(),
                                spot.x(),
                                spot.y(),
                                spot.z(),
                                radius,
                                0L,
                                Math.max(0L, spot.expiresAtMs()),
                                true));
            }
        }
        return List.copyOf(markers);
    }

    private static String buildTourneyDescription(
            FishingTournamentService.ActiveTourneySnapshot snap) {
        StringBuilder sb = new StringBuilder();
        if (snap.targetFishName() != null && !snap.targetFishName().isBlank()) {
            sb.append("対象: ").append(snap.targetFishName()).append(" / ");
        }
        sb.append("参加: ").append(Math.max(0, snap.participantCount())).append("人");
        if (snap.topName() != null && !snap.topName().isBlank()) {
            sb.append(" / 首位: ").append(snap.topName());
            if (snap.topScoreText() != null && !snap.topScoreText().isBlank()) {
                sb.append(" (").append(snap.topScoreText()).append(")");
            }
        } else {
            sb.append(" / 首位: なし");
        }
        return sb.toString();
    }

    private static String safeText(String value) {
        return value == null ? "" : value;
    }
}
