package dev.fugu.mob;

import dev.fugu.api.map.MapEventProvider;
import dev.fugu.mob.koma.KomaBattleService;
import dev.fugu.mob.koma.KomaWireCodec;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

/**
 * Exposes active Rainbow Mobs, Crazy Mob packs, and Koma Battles to {@code fugu-map}.
 *
 * <p>Never force-loads unloaded chunks: entity and player lookups run only on the primary server
 * thread and verify {@link World#isChunkLoaded(int, int)} before reading coordinates.
 */
public final class MobKomaMapEventProvider implements MapEventProvider {
    public static final String PROVIDER_ID = "fugu-mob-koma";
    public static final int DEFAULT_MAX_MARKERS = 64;
    private static final double RAINBOW_RADIUS = 16.0;
    private static final double CRAZY_PACK_RADIUS = 24.0;
    private static final double KOMA_BATTLE_RADIUS = 12.0;
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    public record ResolvedPoint(String worldName, double x, double y, double z, String label) {
        public ResolvedPoint {
            Objects.requireNonNull(worldName, "worldName");
            label = label == null ? "" : label;
        }
    }

    private final Supplier<Set<UUID>> rainbowMobIdsSupplier;
    private final LongFunction<List<CrazyPackTracker.ActivePackSnapshot>> crazyPacksSupplier;
    private final Supplier<List<KomaBattleService.ActiveBattleSummary>> komaBattlesSupplier;
    private final Function<UUID, Optional<ResolvedPoint>> entityLocator;
    private final Function<UUID, Optional<ResolvedPoint>> playerLocator;
    private final int maxMarkers;

    public MobKomaMapEventProvider(
            RainbowMobHandler rainbowHandler,
            CrazyPackTracker packTracker,
            KomaBattleService komaService) {
        this(
                rainbowHandler == null ? Set::of : rainbowHandler::activeRainbowMobIds,
                packTracker == null ? nowMs -> List.of() : packTracker::activePacks,
                komaService == null ? List::of : komaService::activeBattleSummaries,
                MobKomaMapEventProvider::locateLoadedEntity,
                MobKomaMapEventProvider::locateOnlinePlayer,
                DEFAULT_MAX_MARKERS);
    }

    public MobKomaMapEventProvider(
            Supplier<Set<UUID>> rainbowMobIdsSupplier,
            LongFunction<List<CrazyPackTracker.ActivePackSnapshot>> crazyPacksSupplier,
            Supplier<List<KomaBattleService.ActiveBattleSummary>> komaBattlesSupplier,
            Function<UUID, Optional<ResolvedPoint>> entityLocator,
            Function<UUID, Optional<ResolvedPoint>> playerLocator) {
        this(
                rainbowMobIdsSupplier,
                crazyPacksSupplier,
                komaBattlesSupplier,
                entityLocator,
                playerLocator,
                DEFAULT_MAX_MARKERS);
    }

    public MobKomaMapEventProvider(
            Supplier<Set<UUID>> rainbowMobIdsSupplier,
            LongFunction<List<CrazyPackTracker.ActivePackSnapshot>> crazyPacksSupplier,
            Supplier<List<KomaBattleService.ActiveBattleSummary>> komaBattlesSupplier,
            Function<UUID, Optional<ResolvedPoint>> entityLocator,
            Function<UUID, Optional<ResolvedPoint>> playerLocator,
            int maxMarkers) {
        this.rainbowMobIdsSupplier =
                Objects.requireNonNull(rainbowMobIdsSupplier, "rainbowMobIdsSupplier");
        this.crazyPacksSupplier =
                Objects.requireNonNull(crazyPacksSupplier, "crazyPacksSupplier");
        this.komaBattlesSupplier =
                Objects.requireNonNull(komaBattlesSupplier, "komaBattlesSupplier");
        this.entityLocator = Objects.requireNonNull(entityLocator, "entityLocator");
        this.playerLocator = Objects.requireNonNull(playerLocator, "playerLocator");
        if (maxMarkers < 1) {
            throw new IllegalArgumentException("maxMarkers must be >= 1: " + maxMarkers);
        }
        this.maxMarkers = maxMarkers;
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public MapEventCategory category() {
        return MapEventCategory.MOB_KOMA;
    }

    @Override
    public List<MapEventMarker> snapshotEvents(long nowMs) {
        long safeNowMs = Math.max(0L, nowMs);
        List<MapEventMarker> markers = new ArrayList<>();

        collectRainbowMobs(markers);
        collectCrazyPacks(safeNowMs, markers);
        collectKomaBattles(safeNowMs, markers);

        return List.copyOf(markers);
    }

    private void collectRainbowMobs(List<MapEventMarker> out) {
        if (out.size() >= maxMarkers) {
            return;
        }
        Set<UUID> rawIds = rainbowMobIdsSupplier.get();
        if (rawIds == null || rawIds.isEmpty()) {
            return;
        }
        List<UUID> sortedIds = rawIds.stream().filter(Objects::nonNull).sorted().toList();
        for (UUID mobId : sortedIds) {
            if (out.size() >= maxMarkers) {
                return;
            }
            Optional<ResolvedPoint> resolved = safeLocate(entityLocator, mobId);
            if (resolved.isEmpty()) {
                continue;
            }
            ResolvedPoint p = resolved.get();
            if (!isValidPoint(p)) {
                continue;
            }
            String cleanLabel = KomaWireCodec.stripSectionColors(p.label()).trim();
            String description = cleanLabel.isEmpty() ? "虹色に輝く希少モブが出現中" : "虹モブ: " + cleanLabel;
            out.add(
                    new MapEventMarker(
                            "mob:rainbow:" + mobId,
                            MapEventCategory.MOB_KOMA,
                            "虹モブ出現",
                            description,
                            p.worldName(),
                            p.x(),
                            p.y(),
                            p.z(),
                            RAINBOW_RADIUS,
                            0L,
                            0L,
                            true));
        }
    }

    private void collectCrazyPacks(long nowMs, List<MapEventMarker> out) {
        if (out.size() >= maxMarkers) {
            return;
        }
        List<CrazyPackTracker.ActivePackSnapshot> packs = crazyPacksSupplier.apply(nowMs);
        if (packs == null || packs.isEmpty()) {
            return;
        }
        for (CrazyPackTracker.ActivePackSnapshot pack : packs) {
            if (out.size() >= maxMarkers) {
                return;
            }
            if (pack == null
                    || pack.packId().isBlank()
                    || pack.aliveMobIds().isEmpty()
                    || (pack.expiresAtMs() > 0L && nowMs > pack.expiresAtMs())) {
                continue;
            }
            Optional<ResolvedPoint> centroid = resolveCentroid(pack.aliveMobIds());
            if (centroid.isEmpty()) {
                continue;
            }
            ResolvedPoint p = centroid.get();
            int aliveCount = pack.aliveMobIds().size();
            out.add(
                    new MapEventMarker(
                            "mob:crazypack:" + pack.packId(),
                            MapEventCategory.MOB_KOMA,
                            "強敵パック (残" + aliveCount + "体)",
                            "クレイジーモブ集団が徘徊中（残り" + aliveCount + "体）",
                            p.worldName(),
                            p.x(),
                            p.y(),
                            p.z(),
                            CRAZY_PACK_RADIUS,
                            Math.max(0L, pack.createdAtMs()),
                            Math.max(0L, pack.expiresAtMs()),
                            true));
        }
    }

    private void collectKomaBattles(long nowMs, List<MapEventMarker> out) {
        if (out.size() >= maxMarkers) {
            return;
        }
        List<KomaBattleService.ActiveBattleSummary> battles = komaBattlesSupplier.get();
        if (battles == null || battles.isEmpty()) {
            return;
        }
        List<KomaBattleService.ActiveBattleSummary> sorted =
                battles.stream()
                        .filter(Objects::nonNull)
                        .sorted(
                                Comparator.comparingLong(KomaBattleService.ActiveBattleSummary::startedAtMs)
                                        .thenComparing(KomaBattleService.ActiveBattleSummary::encounterId))
                        .toList();
        for (KomaBattleService.ActiveBattleSummary battle : sorted) {
            if (out.size() >= maxMarkers) {
                return;
            }
            if (battle.encounterId().isBlank()
                    || battle.participantIds().isEmpty()
                    || (battle.expiresAtMs() > 0L && nowMs > battle.expiresAtMs())) {
                continue;
            }
            Optional<ResolvedPoint> resolved = firstValidPoint(battle.participantIds(), playerLocator);
            if (resolved.isEmpty()) {
                continue;
            }
            ResolvedPoint p = resolved.get();
            String cleanTitle = KomaWireCodec.stripSectionColors(battle.sourceTitle()).trim();
            String description =
                    (cleanTitle.isEmpty() ? "戦利品抽選" : cleanTitle)
                            + " ("
                            + battle.participantIds().size()
                            + "人参加)";
            out.add(
                    new MapEventMarker(
                            "mob:koma:" + battle.encounterId(),
                            MapEventCategory.MOB_KOMA,
                            "戦利品コマバトル",
                            description,
                            p.worldName(),
                            p.x(),
                            p.y(),
                            p.z(),
                            KOMA_BATTLE_RADIUS,
                            Math.max(0L, battle.startedAtMs()),
                            Math.max(0L, battle.expiresAtMs()),
                            true));
        }
    }

    private Optional<ResolvedPoint> resolveCentroid(List<UUID> mobIds) {
        if (mobIds == null || mobIds.isEmpty()) {
            return Optional.empty();
        }
        Map<String, WorldAccumulator> byWorld = new HashMap<>();
        for (UUID mobId : mobIds) {
            Optional<ResolvedPoint> resolved = safeLocate(entityLocator, mobId);
            if (resolved.isEmpty()) {
                continue;
            }
            ResolvedPoint p = resolved.get();
            if (!isValidPoint(p)) {
                continue;
            }
            byWorld.computeIfAbsent(p.worldName(), ignored -> new WorldAccumulator())
                    .add(p.x(), p.y(), p.z());
        }
        if (byWorld.isEmpty()) {
            return Optional.empty();
        }
        String bestWorld = null;
        WorldAccumulator bestAcc = null;
        for (Map.Entry<String, WorldAccumulator> entry : byWorld.entrySet()) {
            String worldName = entry.getKey();
            WorldAccumulator acc = entry.getValue();
            if (bestAcc == null
                    || acc.count > bestAcc.count
                    || (acc.count == bestAcc.count && worldName.compareTo(bestWorld) < 0)) {
                bestWorld = worldName;
                bestAcc = acc;
            }
        }
        double avgX = bestAcc.sumX / bestAcc.count;
        double avgY = bestAcc.sumY / bestAcc.count;
        double avgZ = bestAcc.sumZ / bestAcc.count;
        if (!Double.isFinite(avgX) || !Double.isFinite(avgY) || !Double.isFinite(avgZ)) {
            return Optional.empty();
        }
        return Optional.of(new ResolvedPoint(bestWorld, avgX, avgY, avgZ, ""));
    }

    private static final class WorldAccumulator {
        double sumX;
        double sumY;
        double sumZ;
        int count;

        void add(double x, double y, double z) {
            sumX += x;
            sumY += y;
            sumZ += z;
            count++;
        }
    }

    private static Optional<ResolvedPoint> firstValidPoint(
            List<UUID> ids, Function<UUID, Optional<ResolvedPoint>> locator) {
        for (UUID id : ids) {
            Optional<ResolvedPoint> resolved = safeLocate(locator, id);
            if (resolved.isPresent() && isValidPoint(resolved.get())) {
                return resolved;
            }
        }
        return Optional.empty();
    }

    private static Optional<ResolvedPoint> safeLocate(
            Function<UUID, Optional<ResolvedPoint>> locator, UUID id) {
        if (id == null) {
            return Optional.empty();
        }
        try {
            Optional<ResolvedPoint> res = locator.apply(id);
            return res == null ? Optional.empty() : res;
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    private static boolean isValidPoint(ResolvedPoint p) {
        return p != null
                && p.worldName() != null
                && !p.worldName().isBlank()
                && Double.isFinite(p.x())
                && Double.isFinite(p.y())
                && Double.isFinite(p.z());
    }

    private static Optional<ResolvedPoint> locateLoadedEntity(UUID uuid) {
        if (uuid == null || Bukkit.getServer() == null || !Bukkit.isPrimaryThread()) {
            return Optional.empty();
        }
        Entity entity = Bukkit.getEntity(uuid);
        if (entity == null || !entity.isValid() || entity.isDead()) {
            return Optional.empty();
        }
        Location loc = entity.getLocation();
        World world = loc.getWorld();
        if (world == null || !world.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4)) {
            return Optional.empty();
        }
        if (!Double.isFinite(loc.getX()) || !Double.isFinite(loc.getY()) || !Double.isFinite(loc.getZ())) {
            return Optional.empty();
        }
        String label = resolveEntityLabel(entity);
        return Optional.of(new ResolvedPoint(world.getName(), loc.getX(), loc.getY(), loc.getZ(), label));
    }

    private static Optional<ResolvedPoint> locateOnlinePlayer(UUID uuid) {
        if (uuid == null || Bukkit.getServer() == null || !Bukkit.isPrimaryThread()) {
            return Optional.empty();
        }
        Player player = Bukkit.getPlayer(uuid);
        if (player == null || !player.isOnline()) {
            return Optional.empty();
        }
        Location loc = player.getLocation();
        World world = loc.getWorld();
        if (world == null || !world.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4)) {
            return Optional.empty();
        }
        if (!Double.isFinite(loc.getX()) || !Double.isFinite(loc.getY()) || !Double.isFinite(loc.getZ())) {
            return Optional.empty();
        }
        return Optional.of(
                new ResolvedPoint(world.getName(), loc.getX(), loc.getY(), loc.getZ(), player.getName()));
    }

    private static String resolveEntityLabel(Entity entity) {
        Component custom = entity.customName();
        if (custom != null) {
            String plain = KomaWireCodec.stripSectionColors(PLAIN.serialize(custom)).trim();
            if (!plain.isEmpty()) {
                return plain;
            }
        }
        return entity.getType().name();
    }
}
