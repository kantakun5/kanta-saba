package dev.fugu.map.net;

import dev.fugu.api.party.PartyService;
import dev.fugu.map.config.FuguMapConfig;
import dev.fugu.map.core.protocol.MapActionCodec;
import dev.fugu.map.core.protocol.MapDyeColor;
import dev.fugu.map.core.protocol.MapProtocolConstants;
import dev.fugu.map.core.protocol.MapStateCodec;
import dev.fugu.map.core.visibility.MapVisibilityEngine;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Paper &lt;-&gt; Companion map bridge (independent Play channels
 * {@code fugu:map_state_s2c} / {@code fugu:map_tile_s2c} / {@code fugu:map_action_c2s}).
 *
 * <p>Security invariants:
 * <ul>
 *   <li>Only visibility-projected actor state is ever sent. {@code HIDDEN} and
 *       {@code RESTRICTED_BADGE_ONLY} projections contribute <b>zero bytes</b>; non-finite
 *       coordinates (e.g. approximate Y) are skipped rather than serialized.</li>
 *   <li>Every inbound {@code FMW1} action is re-validated here — acting player must equal the
 *       authenticated connection player (anti-spoof), dye must be one of the 12 presets, pin
 *       names ≤ 32 chars, coordinates finite, world mapped — before delegating to the pin /
 *       party / death / visibility / mesh ports.</li>
 *   <li>Tile requests are rate-limited to {@value #TILE_REQUESTS_PER_SECOND} per second per
 *       player; actor deltas are throttled to 5 Hz and only sent on change (1 Hz keepalive).</li>
 * </ul>
 * The concrete band-2/3 services are reached through the port interfaces below; the plugin
 * supplies adapters. Ports may be {@code null} (feature unavailable = rejected/no-op).</p>
 */
public final class MapCompanionBridge implements PluginMessageListener {

    public static final String CHANNEL_STATE_S2C = MapProtocolConstants.CHANNEL_STATE_S2C;
    public static final String CHANNEL_TILE_S2C = MapProtocolConstants.CHANNEL_TILE_S2C;
    public static final String CHANNEL_ACTION_C2S = MapProtocolConstants.CHANNEL_ACTION_C2S;

    public static final int TILE_REQUESTS_PER_SECOND = 10;
    public static final long ACTOR_DELTA_MIN_INTERVAL_MS = 200L; // 5 Hz
    public static final long ACTOR_KEEPALIVE_MS = 1_000L;        // 1 Hz
    public static final int PAGE_SIZE = 16;

    // ------------------------------------------------------------------ DTOs

    public record ProjectedActor(UUID uuid, String name, String world, double x, double y, double z,
            float yaw, float pitch, float headYaw, int flags,
            MapVisibilityEngine.ProjectedActorView view) {
        public ProjectedActor {
            Objects.requireNonNull(uuid, "uuid");
            Objects.requireNonNull(world, "world");
        }
    }

    public record BridgePin(UUID pinId, String world, double x, double y, double z,
            String name, String dyeColorId, long createdAtMs) {
    }

    public record BridgeDeath(UUID deathId, String world, double x, double y, double z,
            String state, long diedAtMs, int remainingStacks, int recoveredStacks, int lostStacks) {
    }

    public record BridgeEvent(String eventId, String category, String title, String world,
            double x, double y, double z, double radius, long startsAtMs, long expiresAtMs,
            boolean locationVisible) {
    }

    public record BridgeNav(String kind, UUID targetId, String label, String world,
            double x, double y, double z, boolean sameDimension, double distanceBlocks) {
    }

    public record PartyView(UUID partyId, UUID leaderUuid, List<UUID> memberUuids, long createdAtMs) {
        public PartyView {
            memberUuids = memberUuids == null ? List.of() : List.copyOf(memberUuids);
        }
    }

    public record OpResult(boolean ok, String message, UUID pinId) {
        public static OpResult ok(String message) {
            return new OpResult(true, message == null ? "" : message, null);
        }

        public static OpResult ok(String message, UUID pinId) {
            return new OpResult(true, message == null ? "" : message, pinId);
        }

        public static OpResult fail(String message) {
            return new OpResult(false, message == null ? "" : message, null);
        }
    }

    /** Result of handling one FMW1 action. */
    public record ActionResult(boolean accepted, String code, String message) {
        static ActionResult accepted(String code) {
            return new ActionResult(true, code, "");
        }

        static ActionResult rejected(String code) {
            return new ActionResult(false, code, code);
        }
    }

    // ------------------------------------------------------------------ ports

    /** Outbound plugin-message sink (Bukkit-backed in production; fake in tests). */
    public interface MessageSink {
        void send(UUID playerUuid, String channel, byte[] payload);

        default boolean canReceive(UUID playerUuid) {
            return true;
        }

        /** {@code fugumap.use} permission gate for inbound FMW1 actions. */
        default boolean hasUsePermission(UUID playerUuid) {
            return true;
        }

        /** {@code fugu.coords.visibility} permission gate for SET_VISIBILITY actions. */
        default boolean hasCoordsVisibilityPermission(UUID playerUuid) {
            return true;
        }

        default Collection<UUID> onlinePlayers() {
            return List.of();
        }
    }

    public interface VisibilityPort {
        List<ProjectedActor> snapshotVisiblePlayersFor(UUID viewerUuid);

        void startNavigation(UUID viewerUuid, BridgeNav target);

        void stopNavigation(UUID viewerUuid);

        default Optional<BridgeNav> currentNavigation(UUID viewerUuid) {
            return Optional.empty();
        }

        /** FMW1 ordinal: 0 PUBLIC, 1 APPROXIMATE, 2 PARTY, 3 HIDDEN. */
        default void setVisibility(UUID playerUuid, int ordinal) {
        }

        default String currentWorldName(UUID playerUuid) {
            return "";
        }

        /**
         * Navigation permission re-check for player targets: the projection must allow
         * navigation ({@code allowNavigation()}). Defaults to allowed for test fakes;
         * production adapters delegate to the visibility tracker.
         */
        default boolean canNavigateTo(UUID viewerUuid, UUID targetUuid) {
            return true;
        }
    }

    public interface PinPort {
        OpResult createPersonalPin(UUID owner, String world, double x, double y, double z,
                String name, String icon, String dyeColorId, long nowMs);

        OpResult updatePersonalPin(UUID owner, UUID pinId, String name, String icon,
                String dyeColorId, long nowMs);

        OpResult deletePersonalPin(UUID owner, UUID pinId);

        List<BridgePin> listPersonalPins(UUID owner);

        OpResult placePartyPin(UUID actor, String world, double x, double y, double z,
                String label, String dyeColorId, long nowMs);

        OpResult removePartyPin(UUID actor, UUID pinId);

        default List<BridgePin> listPartyPins(UUID partyId) {
            return List.of();
        }
    }

    public interface PartyPort {
        Optional<PartyView> findPartyByMember(UUID playerUuid);

        PartyService.PartyActionResult invite(UUID inviter, UUID target, long nowMs);

        PartyService.PartyActionResult accept(UUID target, Optional<UUID> inviterFilter, long nowMs);

        PartyService.PartyActionResult leave(UUID member);

        PartyService.PartyActionResult kick(UUID leader, UUID target);

        PartyService.PartyActionResult transferLeader(UUID leader, UUID newLeader);

        PartyService.PartyActionResult disband(UUID leader);
    }

    public interface DeathPort {
        boolean markManuallyRecovered(UUID playerUuid, UUID deathId);

        default List<BridgeDeath> listDeaths(UUID playerUuid) {
            return List.of();
        }
    }

    public interface MeshPort {
        /** Returns an FMT1-ready tile payload for the chunk, when cached. */
        Optional<byte[]> cachedTilePayload(String world, int chunkX, int chunkZ);
    }

    public interface EventPort {
        List<BridgeEvent> snapshot(long nowMs);
    }

    // ------------------------------------------------------------------ state

    private final Plugin plugin; // nullable in tests
    private final MessageSink sink;
    private final Supplier<FuguMapConfig> configSupplier;
    private final VisibilityPort visibilityPort;
    private final PinPort pinPort;
    private final PartyPort partyPort;
    private final DeathPort deathPort;
    private final MeshPort meshPort;
    private final EventPort eventPort;

    private final AtomicLong stateGen = new AtomicLong(0L);
    private final ConcurrentHashMap<UUID, Long> lastActorSentMs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, String> lastActorHash = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, String> lastPartyHash = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, String> lastNavHash = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, ArrayDeque<Long>> tileRequestTimes = new ConcurrentHashMap<>();

    public MapCompanionBridge(Plugin plugin, MessageSink sink, Supplier<FuguMapConfig> configSupplier,
            VisibilityPort visibilityPort, PinPort pinPort, PartyPort partyPort,
            DeathPort deathPort, MeshPort meshPort, EventPort eventPort) {
        this.plugin = plugin;
        this.sink = Objects.requireNonNull(sink, "sink");
        this.configSupplier = configSupplier == null ? FuguMapConfig::defaults : configSupplier;
        this.visibilityPort = visibilityPort;
        this.pinPort = pinPort;
        this.partyPort = partyPort;
        this.deathPort = deathPort;
        this.meshPort = meshPort;
        this.eventPort = eventPort;
    }

    public void registerChannels() {
        if (plugin == null) {
            return;
        }
        var messenger = plugin.getServer().getMessenger();
        messenger.registerOutgoingPluginChannel(plugin, CHANNEL_STATE_S2C);
        messenger.registerOutgoingPluginChannel(plugin, CHANNEL_TILE_S2C);
        messenger.registerIncomingPluginChannel(plugin, CHANNEL_ACTION_C2S, this);
    }

    public void unregisterChannels() {
        if (plugin == null) {
            return;
        }
        var messenger = plugin.getServer().getMessenger();
        messenger.unregisterOutgoingPluginChannel(plugin, CHANNEL_STATE_S2C);
        messenger.unregisterOutgoingPluginChannel(plugin, CHANNEL_TILE_S2C);
        messenger.unregisterIncomingPluginChannel(plugin, CHANNEL_ACTION_C2S, this);
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!CHANNEL_ACTION_C2S.equals(channel) || player == null || message == null) {
            return;
        }
        if (!player.hasPermission("fugumap.use")) {
            return;
        }
        handleAction(player.getUniqueId(), message, System.currentTimeMillis());
    }

    /** Fail-closed config access: a null supplier result falls back to {@link FuguMapConfig#defaults()}. */
    FuguMapConfig config() {
        FuguMapConfig config = configSupplier.get();
        return config == null ? FuguMapConfig.defaults() : config;
    }

    // ------------------------------------------------------------------ inbound actions

    /**
     * Decodes and re-validates one FMW1 action from an authenticated player, then delegates.
     * Returns a structured result; never throws on hostile input.
     */
    public ActionResult handleAction(UUID authenticatedPlayer, byte[] raw, long nowMs) {
        MapActionCodec.Action action;
        try {
            action = MapActionCodec.decode(raw);
        } catch (RuntimeException ex) {
            return ActionResult.rejected("malformed");
        }
        if (authenticatedPlayer == null || !authenticatedPlayer.equals(action.actorUuid())) {
            return ActionResult.rejected("actor_mismatch");
        }
        if (!sink.canReceive(authenticatedPlayer)) {
            return ActionResult.rejected("not_online");
        }
        if (!sink.hasUsePermission(authenticatedPlayer)) {
            return ActionResult.rejected("missing_permission");
        }
        // Explicit re-validation (codec enforces most, but the bridge must not trust the wire alone).
        String dye = action.dyeColorId();
        if ((action.type().requiresDyeColor() || !dye.isEmpty()) && !MapDyeColor.isValidId(dye)) {
            return ActionResult.rejected("invalid_dye");
        }
        if (action.type().requiresDyeColor()
                && action.name().length() > MapProtocolConstants.MAX_PIN_NAME_CHARS) {
            return ActionResult.rejected("name_too_long");
        }
        if (action.name().length() > 256) {
            return ActionResult.rejected("name_too_long");
        }
        if (!Double.isFinite(action.x()) || !Double.isFinite(action.y()) || !Double.isFinite(action.z())) {
            return ActionResult.rejected("non_finite_coordinates");
        }
        if (action.type().requiresCoordinates()) {
            if (action.worldName() == null || action.worldName().isBlank()) {
                return ActionResult.rejected("missing_world");
            }
            FuguMapConfig config = config();
            if (!config.isMappedWorld(action.worldName())) {
                return ActionResult.rejected("unmapped_world");
            }
        }
        UUID actor = authenticatedPlayer;
        try {
            return switch (action.type()) {
                case CREATE_PERSONAL_PIN -> {
                    if (pinPort == null) yield ActionResult.rejected("pins_unavailable");
                    OpResult r = pinPort.createPersonalPin(actor, action.worldName(), action.x(), action.y(), action.z(),
                            action.name(), "pin", dye, nowMs);
                    yield afterPinOp(r, "pin_created", actor);
                }
                case UPDATE_PERSONAL_PIN -> {
                    if (pinPort == null) yield ActionResult.rejected("pins_unavailable");
                    OpResult r = pinPort.updatePersonalPin(actor, action.pinId().orElse(null),
                            action.name(), "pin", dye, nowMs);
                    yield afterPinOp(r, "pin_updated", actor);
                }
                case DELETE_PERSONAL_PIN -> {
                    if (pinPort == null) yield ActionResult.rejected("pins_unavailable");
                    OpResult r = pinPort.deletePersonalPin(actor, action.pinId().orElse(null));
                    yield afterPinOp(r, "pin_deleted", actor);
                }
                case CREATE_PARTY_PIN -> {
                    if (pinPort == null) yield ActionResult.rejected("pins_unavailable");
                    OpResult r = pinPort.placePartyPin(actor, action.worldName(), action.x(), action.y(), action.z(),
                            action.name(), dye, nowMs);
                    yield afterPartyPinOp(r, "party_pin_created", actor);
                }
                case DELETE_PARTY_PIN -> {
                    if (pinPort == null) yield ActionResult.rejected("pins_unavailable");
                    OpResult r = pinPort.removePartyPin(actor, action.pinId().orElse(null));
                    yield afterPartyPinOp(r, "party_pin_deleted", actor);
                }
                case PARTY_INVITE -> partyAction(actor,
                        () -> partyPort.invite(actor, action.targetUuid().orElse(null), nowMs));
                case PARTY_ACCEPT -> partyAction(actor,
                        () -> partyPort.accept(actor, action.inviterFilter(), nowMs));
                case PARTY_LEAVE -> partyAction(actor, () -> partyPort.leave(actor));
                case PARTY_KICK -> partyAction(actor,
                        () -> partyPort.kick(actor, action.targetUuid().orElse(null)));
                case PARTY_TRANSFER_LEADER -> partyAction(actor,
                        () -> partyPort.transferLeader(actor, action.targetUuid().orElse(null)));
                case PARTY_DISBAND -> partyAction(actor, () -> partyPort.disband(actor));
                case NAV_START -> {
                    if (visibilityPort == null) yield ActionResult.rejected("visibility_unavailable");
                    String currentWorld = visibilityPort.currentWorldName(actor);
                    boolean sameDimension = currentWorld != null && !currentWorld.isEmpty()
                            && currentWorld.equals(action.worldName());
                    // Kind disambiguation: an explicit pin slot is a pin target (never a
                    // player), the target-UUID slot is a player only for NAV_START, and
                    // death IDs travel via CONFIRM_DEATH's slot (handled in codec helpers).
                    String kind;
                    UUID targetId;
                    if (action.pinId().isPresent()) {
                        kind = "pin";
                        targetId = action.pinId().orElse(null);
                    } else if (action.navTargetUuid().isPresent()) {
                        kind = "player";
                        targetId = action.navTargetUuid().orElse(null);
                        if (!visibilityPort.canNavigateTo(actor, targetId)) {
                            yield ActionResult.rejected("navigation_not_allowed");
                        }
                    } else {
                        kind = "coords";
                        targetId = null;
                    }
                    visibilityPort.startNavigation(actor, new BridgeNav(kind,
                            targetId, action.name(), action.worldName(),
                            action.x(), action.y(), action.z(), sameDimension, 0.0d));
                    sendNavState(actor);
                    yield ActionResult.accepted("nav_started");
                }
                case NAV_CANCEL -> {
                    if (visibilityPort == null) yield ActionResult.rejected("visibility_unavailable");
                    visibilityPort.stopNavigation(actor);
                    sendNavState(actor);
                    yield ActionResult.accepted("nav_cancelled");
                }
                case SET_VISIBILITY -> {
                    if (visibilityPort == null) yield ActionResult.rejected("visibility_unavailable");
                    if (!sink.hasCoordsVisibilityPermission(actor)) {
                        yield ActionResult.rejected("missing_visibility_permission");
                    }
                    visibilityPort.setVisibility(actor, action.visibilityOrdinal());
                    yield ActionResult.accepted("visibility_set");
                }
                case CONFIRM_DEATH -> {
                    if (deathPort == null) yield ActionResult.rejected("death_unavailable");
                    boolean ok = action.deathId().map(id -> deathPort.markManuallyRecovered(actor, id)).orElse(false);
                    if (ok) {
                        ActionResult confirmed = ActionResult.accepted("death_confirmed");
                        sendDeathsPage(actor);
                        yield confirmed;
                    }
                    yield ActionResult.rejected("death_not_found");
                }
                case REQUEST_TILES -> handleTileRequest(actor, action, nowMs);
            };
        } catch (RuntimeException ex) {
            return ActionResult.rejected("delegate_error");
        }
    }

    private ActionResult afterOp(OpResult result, String okCode) {
        if (result == null) {
            return ActionResult.rejected("delegate_error");
        }
        return result.ok() ? ActionResult.accepted(okCode) : ActionResult.rejected("op_failed");
    }

    /** Pin mutation succeeded: immediately re-push the viewer's pin pages. */
    private ActionResult afterPinOp(OpResult result, String okCode, UUID actor) {
        ActionResult actionResult = afterOp(result, okCode);
        if (actionResult.accepted()) {
            sendPinsPage(actor);
        }
        return actionResult;
    }

    /** Party-pin mutation succeeded: re-push pins to every online party member. */
    private ActionResult afterPartyPinOp(OpResult result, String okCode, UUID actor) {
        ActionResult actionResult = afterOp(result, okCode);
        if (actionResult.accepted()) {
            Set<UUID> recipients = partyMemberUuids(actor);
            recipients.add(actor);
            for (UUID recipient : recipients) {
                if (sink.canReceive(recipient)) {
                    sendPinsPage(recipient);
                }
            }
        }
        return actionResult;
    }

    /**
     * Party mutation succeeded: immediately re-sync party state to the union of members
     * before and after the operation (plus the actor), so kicked/left members also
     * receive their clearing PARTY_SYNC.
     */
    private ActionResult partyAction(UUID actor, Supplier<PartyService.PartyActionResult> op) {
        if (partyPort == null) {
            return ActionResult.rejected("party_unavailable");
        }
        Set<UUID> before = partyMemberUuids(actor);
        before.add(actor);
        ActionResult actionResult = partyResult(op.get());
        if (actionResult.accepted()) {
            Set<UUID> recipients = new HashSet<>(before);
            recipients.addAll(partyMemberUuids(actor));
            recipients.add(actor);
            for (UUID recipient : recipients) {
                if (sink.canReceive(recipient)) {
                    sendPartySync(recipient);
                }
            }
        }
        return actionResult;
    }

    private Set<UUID> partyMemberUuids(UUID member) {
        if (partyPort == null || member == null) {
            return new HashSet<>();
        }
        return partyPort.findPartyByMember(member)
                .map(view -> new HashSet<>(view.memberUuids()))
                .orElseGet(HashSet::new);
    }

    private static ActionResult partyResult(PartyService.PartyActionResult result) {
        if (result == null) {
            return ActionResult.rejected("party_unavailable");
        }
        return result.status() == PartyService.PartyActionStatus.OK
                ? ActionResult.accepted("party_ok")
                : ActionResult.rejected("party_" + result.status().name().toLowerCase(java.util.Locale.ROOT));
    }

    private ActionResult handleTileRequest(UUID actor, MapActionCodec.Action action, long nowMs) {
        if (!config().isMappedWorld(action.worldName())) {
            return ActionResult.rejected("unmapped_world");
        }
        ArrayDeque<Long> times = tileRequestTimes.computeIfAbsent(actor, k -> new ArrayDeque<>());
        synchronized (times) {
            long cutoff = nowMs - 1_000L;
            while (!times.isEmpty() && times.peekFirst() <= cutoff) {
                times.pollFirst();
            }
            if (times.size() >= TILE_REQUESTS_PER_SECOND) {
                return ActionResult.rejected("tile_rate_limited");
            }
            times.addLast(nowMs);
        }
        if (meshPort != null) {
            meshPort.cachedTilePayload(action.worldName(), action.chunkX(), action.chunkZ())
                    .ifPresent(payload -> sink.send(actor, CHANNEL_TILE_S2C, payload));
        }
        return ActionResult.accepted("tiles_requested");
    }

    /** Visible for tests / plugin wiring: number of tile requests inside the current window. */
    public int tileRequestsInWindow(UUID player, long nowMs) {
        ArrayDeque<Long> times = tileRequestTimes.get(player);
        if (times == null) {
            return 0;
        }
        synchronized (times) {
            long cutoff = nowMs - 1_000L;
            int count = 0;
            for (Long t : times) {
                if (t > cutoff) {
                    count++;
                }
            }
            return count;
        }
    }

    // ------------------------------------------------------------------ outbound state

    /**
     * Sends a projected ACTOR_DELTA to one viewer. Throttled to 5 Hz, change-only with a 1 Hz
     * keepalive. HIDDEN / RESTRICTED projections and non-finite coordinates emit zero bytes.
     *
     * @return true when a frame was actually sent
     */
    public boolean sendActorDelta(UUID viewerUuid, long nowMs) {
        if (visibilityPort == null || viewerUuid == null || !sink.canReceive(viewerUuid)) {
            return false;
        }
        Long lastSent = lastActorSentMs.get(viewerUuid);
        if (lastSent != null && nowMs - lastSent < ACTOR_DELTA_MIN_INTERVAL_MS) {
            return false;
        }
        List<ProjectedActor> projected = visibilityPort.snapshotVisiblePlayersFor(viewerUuid);
        List<MapStateCodec.ActorEntry> entries = new ArrayList<>();
        if (projected != null) {
            for (ProjectedActor actor : projected) {
                if (actor == null || actor.view() == null) {
                    continue;
                }
                MapVisibilityEngine.DisplayLevel level = actor.view().displayLevel();
                if (level == MapVisibilityEngine.DisplayLevel.HIDDEN
                        || level == MapVisibilityEngine.DisplayLevel.RESTRICTED_BADGE_ONLY) {
                    continue; // zero bytes for this actor
                }
                // Defense in depth: only companion-defined flag bits may reach the wire.
                // Tracker-internal bits (FLAG_INVISIBLE/FLAG_SPECTATOR/FLAG_SAME_PARTY=1/2/4)
                // collide numerically with MapStateCodec bits and must never leak through.
                int safeFlags = actor.flags() & (MapStateCodec.ACTOR_FLAG_SELF | MapStateCodec.ACTOR_FLAG_IN_PARTY);
                if (level == MapVisibilityEngine.DisplayLevel.APPROXIMATE_CIRCLE) {
                    // Approximate projection: only snapped x/z are trustworthy (y/yaw/pitch
                    // are withheld); send them zeroed with the APPROXIMATE flag instead of
                    // dropping the actor entirely.
                    if (!Double.isFinite(actor.x()) || !Double.isFinite(actor.z())) {
                        continue;
                    }
                    entries.add(new MapStateCodec.ActorEntry(actor.uuid(), actor.x(), 0.0d, actor.z(),
                            0f, 0f, safeFlags | MapStateCodec.ACTOR_FLAG_APPROXIMATE));
                    continue;
                }
                if (!Double.isFinite(actor.x()) || !Double.isFinite(actor.y()) || !Double.isFinite(actor.z())
                        || !Float.isFinite(actor.yaw()) || !Float.isFinite(actor.pitch())) {
                    continue;
                }
                entries.add(new MapStateCodec.ActorEntry(actor.uuid(), actor.x(), actor.y(), actor.z(),
                        actor.yaw(), actor.pitch(), safeFlags));
            }
        }
        String hash = actorHash(entries);
        boolean changed = !hash.equals(lastActorHash.get(viewerUuid));
        boolean keepaliveDue = lastSent == null || nowMs - lastSent >= ACTOR_KEEPALIVE_MS;
        if (!changed && !keepaliveDue) {
            return false;
        }
        byte[] frame = MapStateCodec.encode(new MapStateCodec.Frame(MapStateCodec.StateOp.ACTOR_DELTA,
                stateGen.incrementAndGet(), 0, 0, MapStateCodec.actorDeltaPayload(entries)));
        sink.send(viewerUuid, CHANNEL_STATE_S2C, frame);
        lastActorSentMs.put(viewerUuid, nowMs);
        lastActorHash.put(viewerUuid, hash);
        return true;
    }

    public void tickActorDeltas(Collection<UUID> onlinePlayers, long nowMs) {
        if (onlinePlayers == null) {
            return;
        }
        for (UUID viewer : onlinePlayers) {
            sendActorDelta(viewer, nowMs);
        }
    }

    public void sendPinsPage(UUID viewerUuid) {
        if (pinPort == null || viewerUuid == null) {
            return;
        }
        List<BridgePin> pins = new ArrayList<>();
        List<BridgePin> personal = pinPort.listPersonalPins(viewerUuid);
        if (personal != null) {
            pins.addAll(personal);
        }
        if (partyPort != null && pinPort != null) {
            partyPort.findPartyByMember(viewerUuid).ifPresent(party -> {
                List<BridgePin> partyPins = pinPort.listPartyPins(party.partyId());
                if (partyPins != null) {
                    pins.addAll(partyPins);
                }
            });
        }
        List<MapStateCodec.PinEntry> entries = new ArrayList<>();
        for (BridgePin pin : pins) {
            if (pin == null || pin.pinId() == null || pin.world() == null || pin.name() == null) {
                continue;
            }
            if (!Double.isFinite(pin.x()) || !Double.isFinite(pin.y()) || !Double.isFinite(pin.z())) {
                continue;
            }
            String dye = MapDyeColor.isValidId(pin.dyeColorId()) ? pin.dyeColorId() : MapDyeColor.FOREST_GREEN.id();
            String name = pin.name().length() > MapProtocolConstants.MAX_PIN_NAME_CHARS
                    ? pin.name().substring(0, MapProtocolConstants.MAX_PIN_NAME_CHARS) : pin.name();
            try {
                entries.add(new MapStateCodec.PinEntry(pin.pinId(), pin.world(), pin.x(), pin.y(), pin.z(),
                        name, dye, pin.createdAtMs()));
            } catch (RuntimeException ignored) {
                // skip unserializable pin rather than failing the whole page
            }
        }
        sendPaged(viewerUuid, MapStateCodec.StateOp.PINS_PAGE, entries,
                MapStateCodec::pinsPagePayload);
    }

    public void sendDeathsPage(UUID viewerUuid) {
        if (deathPort == null || viewerUuid == null) {
            return;
        }
        List<MapStateCodec.DeathEntry> entries = new ArrayList<>();
        List<BridgeDeath> deaths = deathPort.listDeaths(viewerUuid);
        if (deaths != null) {
            for (BridgeDeath d : deaths) {
                if (d == null || d.deathId() == null || d.world() == null || d.state() == null) {
                    continue;
                }
                if (!Double.isFinite(d.x()) || !Double.isFinite(d.y()) || !Double.isFinite(d.z())) {
                    continue;
                }
                entries.add(new MapStateCodec.DeathEntry(d.deathId(), d.world(), d.x(), d.y(), d.z(),
                        d.state(), d.diedAtMs(), d.remainingStacks(), d.recoveredStacks(), d.lostStacks()));
            }
        }
        sendPaged(viewerUuid, MapStateCodec.StateOp.DEATHS_PAGE, entries, MapStateCodec::deathsPagePayload);
    }

    public void sendEventsSync(UUID viewerUuid, long nowMs) {
        if (eventPort == null || viewerUuid == null) {
            return;
        }
        FuguMapConfig config = config();
        List<MapStateCodec.EventEntry> entries = new ArrayList<>();
        List<BridgeEvent> events = eventPort.snapshot(nowMs);
        if (events != null) {
            for (BridgeEvent e : events) {
                // Location-hidden or unmapped-world events contribute zero bytes.
                if (e == null || !e.locationVisible()) {
                    continue;
                }
                if (!config.isMappedWorld(e.world())) {
                    continue;
                }
                if (!Double.isFinite(e.x()) || !Double.isFinite(e.y()) || !Double.isFinite(e.z())
                        || !Double.isFinite(e.radius())) {
                    continue;
                }
                entries.add(new MapStateCodec.EventEntry(e.eventId(), e.category(), e.title(), e.world(),
                        e.x(), e.y(), e.z(), e.radius(), e.startsAtMs(), e.expiresAtMs()));
            }
        }
        sendPaged(viewerUuid, MapStateCodec.StateOp.EVENTS_SYNC, entries, MapStateCodec::eventsPayload);
    }

    /** Periodic party sync: sends only when the viewer's party snapshot changed. */
    public boolean sendPartySync(UUID viewerUuid) {
        if (partyPort == null || viewerUuid == null) {
            return false;
        }
        Optional<PartyView> party = partyPort.findPartyByMember(viewerUuid);
        String hash = party.map(p -> p.partyId() + ":" + p.leaderUuid() + ":" + p.memberUuids() + ":" + p.createdAtMs())
                .orElse("none");
        if (hash.equals(lastPartyHash.get(viewerUuid))) {
            return false;
        }
        MapStateCodec.PartyEntry entry = party
                .map(p -> new MapStateCodec.PartyEntry(p.partyId(), p.leaderUuid(), p.memberUuids(), p.createdAtMs()))
                .orElse(null);
        byte[] frame = MapStateCodec.encode(new MapStateCodec.Frame(MapStateCodec.StateOp.PARTY_SYNC,
                stateGen.incrementAndGet(), 0, 0, MapStateCodec.partySyncPayload(entry)));
        sink.send(viewerUuid, CHANNEL_STATE_S2C, frame);
        lastPartyHash.put(viewerUuid, hash);
        return true;
    }

    /** Periodic navigation sync: sends only when the viewer's navigation state changed. */
    public boolean sendNavState(UUID viewerUuid) {
        if (visibilityPort == null || viewerUuid == null) {
            return false;
        }
        Optional<BridgeNav> nav = visibilityPort.currentNavigation(viewerUuid);
        String hash = nav.map(n -> n.kind() + ":" + n.targetId() + ":" + n.world() + ":" + n.x() + "," + n.y() + "," + n.z())
                .orElse("none");
        if (hash.equals(lastNavHash.get(viewerUuid))) {
            return false;
        }
        MapStateCodec.NavEntry entry = nav
                .filter(n -> Double.isFinite(n.x()) && Double.isFinite(n.y()) && Double.isFinite(n.z()))
                .map(n -> new MapStateCodec.NavEntry(n.kind(), n.world(), n.x(), n.y(), n.z(), true))
                .orElse(null);
        byte[] frame = MapStateCodec.encode(new MapStateCodec.Frame(MapStateCodec.StateOp.NAV_STATE,
                stateGen.incrementAndGet(), 0, 0, MapStateCodec.navStatePayload(entry)));
        sink.send(viewerUuid, CHANNEL_STATE_S2C, frame);
        lastNavHash.put(viewerUuid, hash);
        return true;
    }

    /** Full state push for one viewer (join / resync). */
    public void sendAllStates(UUID viewerUuid, long nowMs, boolean forceActorDelta) {
        if (forceActorDelta) {
            lastActorSentMs.remove(viewerUuid);
            lastActorHash.remove(viewerUuid);
            lastPartyHash.remove(viewerUuid);
            lastNavHash.remove(viewerUuid);
        }
        sendActorDelta(viewerUuid, nowMs);
        sendPinsPage(viewerUuid);
        sendDeathsPage(viewerUuid);
        sendEventsSync(viewerUuid, nowMs);
        sendPartySync(viewerUuid);
        sendNavState(viewerUuid);
    }

    /**
     * Broadcasts an FMT1-ready tile payload only to online players currently in the same
     * mapped world. Unmapped worlds and players in other worlds receive zero bytes.
     */
    public void broadcastTilePayload(String worldName, byte[] payload) {
        if (payload == null || payload.length == 0 || worldName == null || worldName.isEmpty()) {
            return;
        }
        if (!config().isMappedWorld(worldName)) {
            return;
        }
        if (visibilityPort == null) {
            return; // cannot prove same-world audience: fail closed
        }
        for (UUID player : sink.onlinePlayers()) {
            if (sink.canReceive(player) && worldName.equals(visibilityPort.currentWorldName(player))) {
                sink.send(player, CHANNEL_TILE_S2C, payload);
            }
        }
    }

    public void forgetPlayer(UUID playerUuid) {
        if (playerUuid == null) {
            return;
        }
        lastActorSentMs.remove(playerUuid);
        lastActorHash.remove(playerUuid);
        lastPartyHash.remove(playerUuid);
        lastNavHash.remove(playerUuid);
        tileRequestTimes.remove(playerUuid);
    }

    // ------------------------------------------------------------------ helpers

    private <T> void sendPaged(UUID viewerUuid, MapStateCodec.StateOp op, List<T> entries,
            java.util.function.Function<List<T>, byte[]> payloadOf) {
        if (entries.isEmpty()) {
            byte[] frame = MapStateCodec.encode(new MapStateCodec.Frame(op,
                    stateGen.incrementAndGet(), 0, 0, payloadOf.apply(List.of())));
            sink.send(viewerUuid, CHANNEL_STATE_S2C, frame);
            return;
        }
        int totalPages = (entries.size() + PAGE_SIZE - 1) / PAGE_SIZE;
        for (int page = 0; page < totalPages; page++) {
            int from = page * PAGE_SIZE;
            int to = Math.min(entries.size(), from + PAGE_SIZE);
            byte[] frame = MapStateCodec.encode(new MapStateCodec.Frame(op,
                    stateGen.incrementAndGet(), page, totalPages,
                    payloadOf.apply(new ArrayList<>(entries.subList(from, to)))));
            sink.send(viewerUuid, CHANNEL_STATE_S2C, frame);
        }
    }

    private static String actorHash(List<MapStateCodec.ActorEntry> entries) {
        StringBuilder sb = new StringBuilder(entries.size() * 32);
        for (MapStateCodec.ActorEntry e : entries) {
            sb.append(e.uuid()).append(':').append(e.x()).append(',').append(e.y()).append(',').append(e.z())
                    .append(',').append(e.yaw()).append(',').append(e.pitch()).append(',').append(e.flags()).append(';');
        }
        return sb.toString();
    }

    /** Maps an FMW1 visibility ordinal to the engine setting name (0 PUBLIC … 3 HIDDEN). */
    public static String visibilityNameForOrdinal(int ordinal) {
        return switch (ordinal) {
            case 0 -> "PUBLIC";
            case 1 -> "APPROXIMATE";
            case 2 -> "PARTY";
            case 3 -> "HIDDEN";
            default -> "PUBLIC";
        };
    }
}
