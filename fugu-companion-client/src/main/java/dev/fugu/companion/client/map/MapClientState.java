package dev.fugu.companion.client.map;

import dev.fugu.map.core.protocol.MapStateCodec;
import dev.fugu.map.core.protocol.MapTileCodec;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;

/**
 * Thread-safe singleton holding the live client-side Fugu Map state decoded from
 * {@code FMP1} ({@code fugu:map_state_s2c}) frames and the {@code FMT1} tile cache.
 *
 * <p>Generation handling is per {@link MapStateCodec.StateOp}: a frame whose
 * {@code stateGen} is strictly below the last committed generation for its op is stale
 * and ignored. {@code PINS_PAGE} / {@code DEATHS_PAGE} / {@code EVENTS_SYNC} are paged:
 * pages are staged per page index and only replace the visible list cleanly once pages
 * {@code 0..totalPages-1} have all arrived; until then each accepted page is upserted by
 * id into the visible map so partial syncs update safely without corrupting the list.
 * {@code ACTOR_DELTA} carries the full projected actor snapshot (see the Paper bridge),
 * so it replaces the actor list wholesale.
 */
public final class MapClientState {
    public static final double ARRIVAL_DISTANCE_BLOCKS = 6.0;
    public static final long DEFAULT_TOAST_TTL_MS = 3_000L;

    public static final String DEATH_STATE_DROPPED_ON_GROUND = "DROPPED_ON_GROUND";
    public static final String DEATH_STATE_ESCROW_HELD = "ESCROW_HELD";
    public static final String DEATH_STATE_RECOVERED = "RECOVERED";
    public static final String DEATH_STATE_LOST = "LOST";
    public static final String DEATH_STATE_EMPTY_DEATH = "EMPTY_DEATH";

    private static final MapClientState INSTANCE = new MapClientState();

    /**
     * Immutable navigation guidance derived from the current {@link MapStateCodec.NavEntry}.
     *
     * <p>{@code bearingDegrees} is the signed relative bearing to the target normalized to
     * {@code (-180, 180]}: {@code 0} means straight ahead, using Minecraft yaw convention
     * (target yaw = {@code atan2(-dx, dz)} in degrees, relative bearing = target yaw minus
     * player yaw). When the target is in another dimension, not active, or coordinates are
     * not finite, {@code horizontalDistance} and {@code bearingDegrees} are {@link Double#NaN}
     * and {@code arrived} is {@code false}.
     */
    public record NavGuidance(
            boolean active,
            String kind,
            String worldName,
            double targetX,
            double targetY,
            double targetZ,
            boolean sameDimension,
            double horizontalDistance,
            double bearingDegrees,
            boolean arrived) {
        public static final double ARRIVAL_DISTANCE_BLOCKS = 6.0;

        public NavGuidance {
            kind = kind == null ? "" : kind;
            worldName = worldName == null ? "" : worldName;
        }

        /** Inactive guidance with no target. */
        public static NavGuidance inactive() {
            return new NavGuidance(
                    false, "", "", 0.0, 0.0, 0.0, false, Double.NaN, Double.NaN, false);
        }

        /**
         * Pure navigation computation. Arrival is horizontal distance {@code <= 6.0} blocks
         * in the same dimension. {@code sameDimension} is
         * {@code playerWorld != null && !playerWorld.isEmpty() && playerWorld.equals(nav.worldName())}.
         */
        public static NavGuidance computeNavigation(
                MapStateCodec.NavEntry nav,
                String playerWorld,
                double playerX,
                double playerZ,
                float playerYawDegrees) {
            if (nav == null) {
                return inactive();
            }
            boolean sameDimension =
                    playerWorld != null && !playerWorld.isEmpty() && playerWorld.equals(nav.worldName());
            if (!nav.active()) {
                return new NavGuidance(
                        false,
                        nav.kind(),
                        nav.worldName(),
                        nav.x(),
                        nav.y(),
                        nav.z(),
                        false,
                        Double.NaN,
                        Double.NaN,
                        false);
            }
            if (!sameDimension) {
                return new NavGuidance(
                        true,
                        nav.kind(),
                        nav.worldName(),
                        nav.x(),
                        nav.y(),
                        nav.z(),
                        false,
                        Double.NaN,
                        Double.NaN,
                        false);
            }
            double dx = nav.x() - playerX;
            double dz = nav.z() - playerZ;
            double distance = Math.hypot(dx, dz);
            double bearing = Double.NaN;
            if (Double.isFinite(distance) && Float.isFinite(playerYawDegrees)) {
                double targetYawDegrees = Math.toDegrees(Math.atan2(-dx, dz));
                bearing = normalizeBearing180(targetYawDegrees - playerYawDegrees);
            }
            boolean arrived = Double.isFinite(distance) && distance <= ARRIVAL_DISTANCE_BLOCKS;
            return new NavGuidance(
                    true,
                    nav.kind(),
                    nav.worldName(),
                    nav.x(),
                    nav.y(),
                    nav.z(),
                    true,
                    distance,
                    bearing,
                    arrived);
        }

        /** Alias for {@link #computeNavigation(MapStateCodec.NavEntry, String, double, double, float)}. */
        public static NavGuidance compute(
                MapStateCodec.NavEntry nav,
                String playerWorld,
                double playerX,
                double playerZ,
                float playerYawDegrees) {
            return computeNavigation(nav, playerWorld, playerX, playerZ, playerYawDegrees);
        }

        /** Alias for {@link #computeNavigation(MapStateCodec.NavEntry, String, double, double, float)}. */
        public static NavGuidance from(
                MapStateCodec.NavEntry nav,
                String playerWorld,
                double playerX,
                double playerZ,
                float playerYawDegrees) {
            return computeNavigation(nav, playerWorld, playerX, playerZ, playerYawDegrees);
        }

        /** Instance helper: recomputes guidance treating this record's target as the nav target. */
        public NavGuidance computeNavigation(
                String playerWorld, double playerX, double playerZ, float playerYawDegrees) {
            MapStateCodec.NavEntry nav =
                    new MapStateCodec.NavEntry(kind, worldName, targetX, targetY, targetZ, active);
            return computeNavigation(nav, playerWorld, playerX, playerZ, playerYawDegrees);
        }

        static double normalizeBearing180(double degrees) {
            if (!Double.isFinite(degrees)) {
                return Double.NaN;
            }
            double result = degrees % 360.0;
            while (result <= -180.0) {
                result += 360.0;
            }
            while (result > 180.0) {
                result -= 360.0;
            }
            return result == 0.0 ? 0.0 : result;
        }
    }

    /** Staging area for one paged op (pins / deaths / events) between page 0 and completion. */
    private static final class PagedStaging<T> {
        private final TreeMap<Integer, List<T>> pages = new TreeMap<>();
        private final Map<Integer, Long> pageGens = new LinkedHashMap<>();
        private int totalPages;
        private boolean active;
        private long maxGen = -1L;

        void clearStaging() {
            pages.clear();
            pageGens.clear();
            totalPages = 0;
            active = false;
            maxGen = -1L;
        }
    }

    private static final Comparator<MapStateCodec.DeathEntry> DEATH_ORDER =
            Comparator.comparingInt(
                            (MapStateCodec.DeathEntry d) -> deathTier(d.state()))
                    .thenComparing(
                            Comparator.comparingLong(MapStateCodec.DeathEntry::diedAtMs).reversed())
                    .thenComparing(d -> d.deathId().toString());

    private final MapTileCache tileCache = new MapTileCache();
    private final EnumMap<MapStateCodec.StateOp, Long> committedGen = new EnumMap<>(MapStateCodec.StateOp.class);
    private final LinkedHashMap<UUID, MapStateCodec.PinEntry> pinsById = new LinkedHashMap<>();
    private final LinkedHashMap<UUID, MapStateCodec.DeathEntry> deathsById = new LinkedHashMap<>();
    private final LinkedHashMap<String, MapStateCodec.EventEntry> eventsById = new LinkedHashMap<>();
    private final PagedStaging<MapStateCodec.PinEntry> pinStaging = new PagedStaging<>();
    private final PagedStaging<MapStateCodec.DeathEntry> deathStaging = new PagedStaging<>();
    private final PagedStaging<MapStateCodec.EventEntry> eventStaging = new PagedStaging<>();

    private List<MapStateCodec.ActorEntry> actors = List.of();
    private Optional<MapStateCodec.PartyEntry> party = Optional.empty();
    private Optional<MapStateCodec.NavEntry> navigation = Optional.empty();
    private long revision;
    private String toastMessage = "";
    private long toastExpiresAtMs = Long.MIN_VALUE;

    public MapClientState() {
        for (MapStateCodec.StateOp op : MapStateCodec.StateOp.values()) {
            committedGen.put(op, -1L);
        }
    }

    public static MapClientState get() {
        return INSTANCE;
    }

    public MapTileCache tileCache() {
        return tileCache;
    }

    /** Monotonic counter bumped on every accepted state/tile frame and on {@link #reset()}. */
    public synchronized long revision() {
        return revision;
    }

    /** Last committed generation for an op, or {@code -1} if none has committed yet. */
    public synchronized long lastStateGen(MapStateCodec.StateOp op) {
        if (op == null) {
            return -1L;
        }
        return committedGen.getOrDefault(op, -1L);
    }

    /**
     * Applies one decoded {@code FMP1} frame.
     *
     * @return {@code true} if accepted/applied, {@code false} if ignored as stale
     *     ({@code stateGen} below the committed generation for that op)
     */
    public synchronized boolean applyStateFrame(MapStateCodec.Frame frame) {
        Objects.requireNonNull(frame, "frame");
        return switch (frame.op()) {
            case ACTOR_DELTA -> applyActorDelta(frame);
            case PINS_PAGE -> this.<MapStateCodec.PinEntry, UUID>applyPagedFrame(
                    frame,
                    pinStaging,
                    MapStateCodec::parsePinsPagePayload,
                    MapStateCodec.PinEntry::pinId,
                    pinsById);
            case DEATHS_PAGE -> this.<MapStateCodec.DeathEntry, UUID>applyPagedFrame(
                    frame,
                    deathStaging,
                    MapStateCodec::parseDeathsPagePayload,
                    MapStateCodec.DeathEntry::deathId,
                    deathsById);
            case EVENTS_SYNC -> this.<MapStateCodec.EventEntry, String>applyPagedFrame(
                    frame,
                    eventStaging,
                    MapStateCodec::parseEventsPayload,
                    MapStateCodec.EventEntry::eventId,
                    eventsById);
            case PARTY_SYNC -> applyPartySync(frame);
            case NAV_STATE -> applyNavState(frame);
        };
    }

    /** Convenience: decodes raw {@code FMP1} bytes and applies them via {@link #applyStateFrame}. */
    public boolean applyStateFrameBytes(byte[] raw) {
        return applyStateFrame(MapStateCodec.decode(raw));
    }

    /** Delegates a decoded {@code FMT1} frame to the {@link MapTileCache}. */
    public boolean applyTileFrame(MapTileCodec.Frame frame) {
        Objects.requireNonNull(frame, "frame");
        boolean applied = tileCache.applyFrame(frame);
        if (applied) {
            synchronized (this) {
                revision++;
            }
        }
        return applied;
    }

    /** Convenience: decodes raw {@code FMT1} bytes and applies them via {@link #applyTileFrame}. */
    public boolean applyTileFrameBytes(byte[] raw) {
        return applyTileFrame(MapTileCodec.decode(raw));
    }

    private boolean applyActorDelta(MapStateCodec.Frame frame) {
        if (isStale(frame)) {
            return false;
        }
        List<MapStateCodec.ActorEntry> parsed = MapStateCodec.parseActorDeltaPayload(frame.payload());
        actors = List.copyOf(parsed);
        commitGen(frame);
        revision++;
        return true;
    }

    private boolean applyPartySync(MapStateCodec.Frame frame) {
        if (isStale(frame)) {
            return false;
        }
        party = MapStateCodec.parsePartySyncPayload(frame.payload());
        commitGen(frame);
        revision++;
        return true;
    }

    private boolean applyNavState(MapStateCodec.Frame frame) {
        if (isStale(frame)) {
            return false;
        }
        // Only an active entry counts as navigation; an inactive/absent entry clears it.
        navigation = MapStateCodec.parseNavStatePayload(frame.payload()).filter(MapStateCodec.NavEntry::active);
        commitGen(frame);
        revision++;
        return true;
    }

    private boolean isStale(MapStateCodec.Frame frame) {
        return frame.stateGen() < committedGen.getOrDefault(frame.op(), -1L);
    }

    private void commitGen(MapStateCodec.Frame frame) {
        committedGen.put(frame.op(), frame.stateGen());
    }

    private <T, K> boolean applyPagedFrame(
            MapStateCodec.Frame frame,
            PagedStaging<T> staging,
            Function<byte[], List<T>> parser,
            Function<T, K> idOf,
            LinkedHashMap<K, T> live) {
        if (isStale(frame)) {
            return false;
        }
        // Parse before mutating any staging/live/gen state so a corrupt page changes nothing.
        List<T> entries = parser.apply(frame.payload());

        if (frame.totalPages() == 0) {
            // Single-frame sync: the Paper bridge uses totalPages == 0 for an empty list.
            // Replace cleanly with whatever entries the payload carries (empty clears).
            live.clear();
            for (T entry : entries) {
                live.put(idOf.apply(entry), entry);
            }
            staging.clearStaging();
            commitGen(frame);
            revision++;
            return true;
        }

        boolean restart = false;
        if (!staging.active) {
            restart = true;
        } else if (frame.page() == 0 && staging.pageGens.containsKey(0)) {
            restart = frame.stateGen() > staging.pageGens.get(0);
        } else if (frame.page() == 0 && !staging.pageGens.containsKey(0)) {
            restart = frame.stateGen() > staging.maxGen;
        } else if (frame.totalPages() != staging.totalPages) {
            restart = frame.page() == 0 || frame.stateGen() > staging.maxGen;
            if (!restart) {
                return false;
            }
        }
        if (restart) {
            staging.clearStaging();
            staging.active = true;
            staging.totalPages = frame.totalPages();
        }

        Long existingGen = staging.pageGens.get(frame.page());
        if (existingGen != null && frame.stateGen() < existingGen) {
            return false;
        }

        staging.pages.put(frame.page(), List.copyOf(entries));
        staging.pageGens.put(frame.page(), frame.stateGen());
        staging.maxGen = Math.max(staging.maxGen, frame.stateGen());

        // Safe partial update: upsert this page into the visible map by id.
        for (T entry : entries) {
            live.put(idOf.apply(entry), entry);
        }
        revision++;

        if (staging.pages.size() == staging.totalPages && containsAllPages(staging)) {
            live.clear();
            for (int page = 0; page < staging.totalPages; page++) {
                for (T entry : staging.pages.getOrDefault(page, List.of())) {
                    live.putIfAbsent(idOf.apply(entry), entry);
                }
            }
            committedGen.put(frame.op(), staging.maxGen);
            staging.clearStaging();
        }
        return true;
    }

    private static <T> boolean containsAllPages(PagedStaging<T> staging) {
        for (int page = 0; page < staging.totalPages; page++) {
            if (!staging.pages.containsKey(page)) {
                return false;
            }
        }
        return true;
    }

    public synchronized List<MapStateCodec.ActorEntry> actors() {
        return List.copyOf(actors);
    }

    public synchronized List<MapStateCodec.PinEntry> pins() {
        return List.copyOf(new ArrayList<>(pinsById.values()));
    }

    /**
     * Deaths sorted for display: active item-bearing deaths ({@code DROPPED_ON_GROUND} /
     * {@code ESCROW_HELD}) first by newest, then {@code RECOVERED} / {@code LOST} (and any
     * unknown non-empty state), with {@code EMPTY_DEATH} always at the bottom. Within a tier
     * ordering is newest first ({@code diedAtMs} descending).
     */
    public synchronized List<MapStateCodec.DeathEntry> deaths() {
        List<MapStateCodec.DeathEntry> sorted = new ArrayList<>(deathsById.values());
        sorted.sort(DEATH_ORDER);
        return List.copyOf(sorted);
    }

    /** Newest active item-bearing death, if any. */
    public synchronized Optional<MapStateCodec.DeathEntry> firstActiveItemDeath() {
        for (MapStateCodec.DeathEntry death : deaths()) {
            if (isActiveItemDeath(death)) {
                return Optional.of(death);
            }
        }
        return Optional.empty();
    }

    public static boolean isActiveItemState(String state) {
        return DEATH_STATE_DROPPED_ON_GROUND.equals(state) || DEATH_STATE_ESCROW_HELD.equals(state);
    }

    public static boolean isActiveItemDeath(MapStateCodec.DeathEntry death) {
        return death != null && isActiveItemState(death.state());
    }

    /** Display tier: 0 = active item death, 1 = recovered/lost/unknown, 2 = empty death. */
    public static int deathTier(String state) {
        if (isActiveItemState(state)) {
            return 0;
        }
        if (DEATH_STATE_EMPTY_DEATH.equals(state)) {
            return 2;
        }
        return 1;
    }

    public synchronized List<MapStateCodec.EventEntry> events() {
        return List.copyOf(new ArrayList<>(eventsById.values()));
    }

    public synchronized Optional<MapStateCodec.PartyEntry> party() {
        return party;
    }

    /** Current navigation target; empty when absent or inactive. */
    public synchronized Optional<MapStateCodec.NavEntry> navigation() {
        return navigation;
    }

    /**
     * Computes guidance for the current navigation target against a player position.
     * Returns inactive guidance when there is no active navigation target.
     */
    public NavGuidance computeNavigation(
            String playerWorld, double playerX, double playerZ, float playerYawDegrees) {
        return NavGuidance.computeNavigation(
                navigation().orElse(null), playerWorld, playerX, playerZ, playerYawDegrees);
    }

    /** Static form of {@link #computeNavigation(String, double, double, float)} for a given entry. */
    public static NavGuidance computeNavigation(
            MapStateCodec.NavEntry nav,
            String playerWorld,
            double playerX,
            double playerZ,
            float playerYawDegrees) {
        return NavGuidance.computeNavigation(nav, playerWorld, playerX, playerZ, playerYawDegrees);
    }

    /**
     * Next quick-pin name: {@code "ピン #N"} with the smallest positive {@code N} that does
     * not collide with any existing pin name.
     */
    public synchronized String nextQuickPinName() {
        Set<String> names = new HashSet<>();
        for (MapStateCodec.PinEntry pin : pinsById.values()) {
            names.add(pin.name());
        }
        int n = 1;
        while (names.contains("ピン #" + n)) {
            n++;
        }
        return "ピン #" + n;
    }

    /** Posts a short non-blocking toast with the default TTL ({@link #DEFAULT_TOAST_TTL_MS}). */
    public synchronized void pushToast(String message) {
        pushToast(message, DEFAULT_TOAST_TTL_MS, System.currentTimeMillis());
    }

    /** Posts a short non-blocking toast. A {@code ttlMs <= 0} falls back to the default TTL. */
    public synchronized void pushToast(String message, long ttlMs) {
        pushToast(message, ttlMs, System.currentTimeMillis());
    }

    /** Posts a toast expiring at {@code nowMs + ttlMs}; null/blank messages clear the toast. */
    public synchronized void pushToast(String message, long ttlMs, long nowMs) {
        if (message == null || message.isBlank()) {
            clearToastLocked();
            return;
        }
        long ttl = ttlMs <= 0 ? DEFAULT_TOAST_TTL_MS : ttlMs;
        this.toastMessage = message;
        this.toastExpiresAtMs =
                nowMs > Long.MAX_VALUE - ttl ? Long.MAX_VALUE : nowMs + ttl;
    }

    /** Active toast text, or {@code ""} when none is posted or the TTL has expired. */
    public synchronized String toastMessage() {
        return toastMessage(System.currentTimeMillis());
    }

    /** Active toast text at {@code nowMs}, or {@code ""} when none/expired. */
    public synchronized String toastMessage(long nowMs) {
        if (toastMessage.isEmpty()) {
            return "";
        }
        if (nowMs >= toastExpiresAtMs) {
            clearToastLocked();
            return "";
        }
        return toastMessage;
    }

    /** Optional-returning alias of {@link #toastMessage()}. */
    public synchronized Optional<String> findToast() {
        String active = toastMessage(System.currentTimeMillis());
        return active.isEmpty() ? Optional.empty() : Optional.of(active);
    }

    public synchronized void clearToast() {
        clearToastLocked();
    }

    private void clearToastLocked() {
        toastMessage = "";
        toastExpiresAtMs = Long.MIN_VALUE;
    }

    /** Clears all live state (actors, pins, deaths, events, party, navigation, tiles, toast, generations). */
    public synchronized void reset() {
        for (MapStateCodec.StateOp op : MapStateCodec.StateOp.values()) {
            committedGen.put(op, -1L);
        }
        pinsById.clear();
        deathsById.clear();
        eventsById.clear();
        pinStaging.clearStaging();
        deathStaging.clearStaging();
        eventStaging.clearStaging();
        actors = List.of();
        party = Optional.empty();
        navigation = Optional.empty();
        clearToastLocked();
        tileCache.clear();
        revision++;
    }
}
