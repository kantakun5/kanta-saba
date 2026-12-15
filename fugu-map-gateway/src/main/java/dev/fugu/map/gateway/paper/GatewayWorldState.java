package dev.fugu.map.gateway.paper;

import dev.fugu.map.core.protocol.MapActorDeltaCodec;
import dev.fugu.map.core.visibility.ApproximateCoordinateObfuscator;
import dev.fugu.map.core.visibility.MapVisibilityEngine;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe authoritative world state synced from Paper (B-242d §3.2) and
 * server-enforced per-viewer projection for Web 3D/2D clients.
 */
public final class GatewayWorldState {
    public static final int AUTH_META_V2 = 0x8000;
    public static final int WEB_FLAG_APPROXIMATE = 0x0100;
    public static final int WEB_FLAG_IN_PARTY = 0x0200;
    public static final int WEB_FLAG_SELF = 0x0400;

    private static final Set<String> DEFAULT_MAPPED_WORLDS =
            Set.of("world", "world_nether", "world_the_end");
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    public record AuthoritativeActor(
            UUID playerUuid,
            String name,
            String rawWorldName,
            boolean mappedWorld,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            MapVisibilityEngine.VisibilitySetting visibility,
            boolean invisible,
            boolean spectator) {
        public AuthoritativeActor {
            Objects.requireNonNull(playerUuid, "playerUuid");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(rawWorldName, "rawWorldName");
            Objects.requireNonNull(visibility, "visibility");
        }
    }

    public record PartyEntry(
            UUID partyId,
            UUID leaderUuid,
            List<UUID> memberUuids,
            long createdAtMs) {
        public PartyEntry {
            Objects.requireNonNull(partyId, "partyId");
            Objects.requireNonNull(leaderUuid, "leaderUuid");
            memberUuids = List.copyOf(Objects.requireNonNull(memberUuids, "memberUuids"));
        }
    }

    public record JukeboxEntry(
            String sessionId,
            String mode,
            UUID ownerUuid,
            String ownerName,
            String worldName,
            double x,
            double y,
            double z,
            double maxRange,
            String trackTitle,
            String artist,
            String audioHash,
            String coverHash,
            long positionMs,
            long durationMs,
            boolean paused) {
        public JukeboxEntry {
            Objects.requireNonNull(sessionId, "sessionId");
            Objects.requireNonNull(mode, "mode");
            Objects.requireNonNull(ownerUuid, "ownerUuid");
            ownerName = ownerName == null ? "" : ownerName;
            Objects.requireNonNull(worldName, "worldName");
            trackTitle = trackTitle == null ? "" : trackTitle;
            artist = artist == null ? "" : artist;
            audioHash = audioHash == null ? "" : audioHash;
            coverHash = coverHash == null ? "" : coverHash;
        }

        public JukeboxEntry(
                String sessionId, String mode, UUID ownerUuid, String worldName, double x, double y, double z) {
            this(sessionId, mode, ownerUuid, "", worldName, x, y, z, 0d, "", "", "", "", 0L, 0L, false);
        }
    }

    public record EventEntry(
            String eventId,
            String category,
            String title,
            String worldName,
            double x,
            double y,
            double z,
            double radius,
            long startsAtMs,
            long expiresAtMs,
            boolean locationVisible) {
        public EventEntry {
            Objects.requireNonNull(eventId, "eventId");
            Objects.requireNonNull(category, "category");
            title = title == null ? "" : title;
            Objects.requireNonNull(worldName, "worldName");
        }

        public EventEntry(
                String eventId, String category, String worldName, boolean locationVisible,
                double x, double y, double z, double radius) {
            this(eventId, category, "", worldName, x, y, z, radius, 0L, 0L, locationVisible);
        }
    }

    public record ProjectedWebActor(
            UUID playerUuid,
            String name,
            String worldName,
            boolean mappedWorld,
            MapVisibilityEngine.DisplayLevel displayLevel,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            boolean approximate,
            boolean inParty,
            boolean self,
            boolean allow3dModel,
            boolean allowPov,
            int poseFlags,
            int motionShortId,
            int motionProgress,
            int heldItemShortId) {
        public ProjectedWebActor {
            Objects.requireNonNull(playerUuid, "playerUuid");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(worldName, "worldName");
            Objects.requireNonNull(displayLevel, "displayLevel");
        }
    }

    private record ActorPose(
            int poseFlags,
            int headYawQuantized,
            int motionShortId,
            int motionProgress,
            int heldItemShortId) {
        static final ActorPose EMPTY = new ActorPose(0, 0, 0, 0, 0);
    }

    public record EmojiMetaEntry(String id, String name, String alias, boolean animated) {
        public EmojiMetaEntry {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            alias = (alias == null || alias.isBlank()) ? name : alias;
        }
    }

    /**
     * Immutable atomic emoji-catalog snapshot: version, entries and the derived
     * synced-ID set always move together in a single atomic reference (E-P1-11).
     */
    public record EmojiCatalogState(String version, List<EmojiMetaEntry> entries, Set<String> syncedIds) {
        public static final EmojiCatalogState EMPTY = new EmojiCatalogState("", List.of(), Set.of());

        public EmojiCatalogState {
            version = version == null ? "" : version;
            entries = entries == null ? List.of() : List.copyOf(entries);
            syncedIds = syncedIds == null ? Set.of() : Set.copyOf(syncedIds);
        }
    }

    public record ChatHistoryEntry(String source, String senderName, String message, long timestampMs) {
        public ChatHistoryEntry {
            source = (source == null || source.isBlank()) ? "MC" : source;
            senderName = senderName == null ? "" : senderName;
            message = message == null ? "" : message;
        }
    }

    private record KnownProfile(UUID mcUuid, String mcName, String skinUrl) {
    }

    private final Object stateLock = new Object();
    private final Set<String> mappedWorlds;
    private final Map<UUID, AuthoritativeActor> actors = new LinkedHashMap<>();
    private final Map<UUID, ActorPose> actorPoses = new HashMap<>();
    private final List<PartyEntry> parties = new ArrayList<>();
    private final Map<UUID, PartyEntry> partyByPlayer = new HashMap<>();
    private final List<JukeboxEntry> jukeboxSessions = new ArrayList<>();
    private final List<EventEntry> events = new ArrayList<>();
    private final Map<String, Long> chunkRevisions = new LinkedHashMap<>();
    private ApproximateCoordinateObfuscator obfuscator;

    public static final int MAX_CHAT_HISTORY = 50;

    private final ConcurrentHashMap<UUID, KnownProfile> knownProfiles = new ConcurrentHashMap<>();
    private final AtomicReference<Set<String>> staticAllowedEmojiIds = new AtomicReference<>(Set.of());
    private final AtomicReference<EmojiCatalogState> emojiCatalogState =
            new AtomicReference<>(EmojiCatalogState.EMPTY);
    private final Object chatHistoryLock = new Object();
    private final Deque<ChatHistoryEntry> chatHistory = new ArrayDeque<>();

    public GatewayWorldState() {
        this(DEFAULT_MAPPED_WORLDS);
    }

    public GatewayWorldState(Collection<String> mappedWorlds) {
        this.mappedWorlds = mappedWorlds == null || mappedWorlds.isEmpty()
                ? DEFAULT_MAPPED_WORLDS
                : Set.copyOf(mappedWorlds);
        this.obfuscator = new ApproximateCoordinateObfuscator(randomSalt());
    }

    public void applyFullSync(FullSyncDecoder.FullSyncSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        ApproximateCoordinateObfuscator nextObfuscator;
        byte[] salt = snapshot.dailySalt();
        if (salt.length >= ApproximateCoordinateObfuscator.MIN_SALT_BYTES) {
            nextObfuscator = new ApproximateCoordinateObfuscator(salt);
        } else {
            nextObfuscator = new ApproximateCoordinateObfuscator(randomSalt());
        }
        synchronized (stateLock) {
            this.obfuscator = nextObfuscator;
            this.actors.clear();
            this.actorPoses.clear();
            for (AuthoritativeActor actor : snapshot.actors()) {
                this.actors.put(actor.playerUuid(), actor);
            }
            this.parties.clear();
            this.partyByPlayer.clear();
            for (PartyEntry party : snapshot.parties()) {
                this.parties.add(party);
                for (UUID member : party.memberUuids()) {
                    this.partyByPlayer.put(member, party);
                }
            }
            Map<String, JukeboxEntry> previousJukeboxes = new HashMap<>(this.jukeboxSessions.size());
            for (JukeboxEntry existing : this.jukeboxSessions) {
                previousJukeboxes.put(existing.sessionId(), existing);
            }
            this.jukeboxSessions.clear();
            for (JukeboxEntry incoming : snapshot.jukeboxSessions()) {
                JukeboxEntry prev = previousJukeboxes.get(incoming.sessionId());
                if (prev != null && isJukeboxMetadataEmpty(incoming)) {
                    String ownerName = incoming.ownerName().isEmpty() ? prev.ownerName() : incoming.ownerName();
                    this.jukeboxSessions.add(new JukeboxEntry(
                            incoming.sessionId(),
                            incoming.mode(),
                            incoming.ownerUuid(),
                            ownerName,
                            incoming.worldName(),
                            incoming.x(),
                            incoming.y(),
                            incoming.z(),
                            prev.maxRange(),
                            prev.trackTitle(),
                            prev.artist(),
                            prev.audioHash(),
                            prev.coverHash(),
                            prev.positionMs(),
                            prev.durationMs(),
                            prev.paused()));
                } else {
                    this.jukeboxSessions.add(incoming);
                }
            }
            this.events.clear();
            this.events.addAll(snapshot.events());
            this.chunkRevisions.clear();
            this.chunkRevisions.putAll(snapshot.chunkRevisions());
        }
        for (AuthoritativeActor actor : snapshot.actors()) {
            registerKnownProfile(actor.playerUuid(), actor.name(), null);
        }
    }

    public void applyFma2Delta(MapActorDeltaCodec.Frame frame) {
        Objects.requireNonNull(frame, "frame");
        synchronized (stateLock) {
            for (MapActorDeltaCodec.ActorDelta delta : frame.actors()) {
                UUID uuid = delta.uuid();
                int rawFlags = delta.flags();
                boolean v2Meta = (rawFlags & AUTH_META_V2) != 0;
                int visBits = v2Meta ? ((rawFlags >>> 8) & 0x03) : (rawFlags & 0x03);
                MapVisibilityEngine.VisibilitySetting vis = switch (visBits) {
                    case 0 -> MapVisibilityEngine.VisibilitySetting.PUBLIC;
                    case 1 -> MapVisibilityEngine.VisibilitySetting.APPROXIMATE;
                    case 2 -> MapVisibilityEngine.VisibilitySetting.PARTY;
                    default -> MapVisibilityEngine.VisibilitySetting.HIDDEN;
                };
                boolean invisible = v2Meta ? (rawFlags & 0x0400) != 0 : (rawFlags & (1 << 2)) != 0;
                boolean spectator = v2Meta ? (rawFlags & 0x0800) != 0 : (rawFlags & (1 << 3)) != 0;
                boolean mappedWorld = v2Meta ? (rawFlags & 0x1000) != 0 : (rawFlags & (1 << 4)) != 0;

                AuthoritativeActor prev = actors.get(uuid);
                KnownProfile profile = knownProfiles.get(uuid);
                String name = prev != null ? prev.name()
                        : (profile != null && !profile.mcName().isEmpty()
                                ? profile.mcName()
                                : uuid.toString().substring(0, 8));
                String world;
                if (!mappedWorld) {
                    world = "";
                } else if (prev != null && prev.mappedWorld() && isMappedWorldLocked(prev.rawWorldName())) {
                    world = prev.rawWorldName();
                } else {
                    world = "world";
                }
                double x = mappedWorld ? delta.x() : 0d;
                double y = mappedWorld ? delta.y() : 0d;
                double z = mappedWorld ? delta.z() : 0d;
                float yaw = mappedWorld ? (float) MapActorDeltaCodec.dequantizeAngle(delta.yawQuantized()) : 0f;
                float pitch = mappedWorld ? (float) MapActorDeltaCodec.dequantizeAngle(delta.pitchQuantized()) : 0f;

                actors.put(uuid, new AuthoritativeActor(
                        uuid, name, world, mappedWorld, x, y, z, yaw, pitch, vis, invisible, spectator));
                if (!mappedWorld) {
                    actorPoses.put(uuid, ActorPose.EMPTY);
                } else {
                    int poseFlags = v2Meta ? (rawFlags & 0x00FF) : (rawFlags & 0x00E0);
                    actorPoses.put(uuid, new ActorPose(
                            poseFlags, delta.headYawQuantized(), delta.motionShortId(),
                            delta.motionProgress(), delta.heldItemShortId()));
                }
            }
        }
    }

    public void removeActor(UUID playerUuid) {
        if (playerUuid == null) {
            return;
        }
        synchronized (stateLock) {
            actors.remove(playerUuid);
            actorPoses.remove(playerUuid);
        }
    }

    public void registerKnownProfile(UUID mcUuid, String mcName, String skinUrl) {
        Objects.requireNonNull(mcUuid, "mcUuid");
        String incomingName = mcName == null ? "" : mcName;
        String incomingUrl = skinUrl == null ? "" : skinUrl.trim();
        knownProfiles.compute(mcUuid, (id, prev) -> {
            String safeName = !incomingName.isEmpty() ? incomingName : (prev != null ? prev.mcName() : "");
            String safeUrl = !incomingUrl.isEmpty() ? incomingUrl : (prev != null ? prev.skinUrl() : "");
            return new KnownProfile(id, safeName, safeUrl);
        });
    }

    public boolean isKnownProfileUuid(UUID mcUuid) {
        return mcUuid != null && knownProfiles.containsKey(mcUuid);
    }

    public Optional<String> skinUrlFor(UUID mcUuid) {
        if (mcUuid == null) {
            return Optional.empty();
        }
        KnownProfile profile = knownProfiles.get(mcUuid);
        if (profile == null || profile.skinUrl().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(profile.skinUrl());
    }

    public void setStaticAllowedEmojiIds(Collection<String> emojiIds) {
        if (emojiIds == null || emojiIds.isEmpty()) {
            staticAllowedEmojiIds.set(Set.of());
            return;
        }
        Set<String> clean = ConcurrentHashMap.newKeySet();
        for (String id : emojiIds) {
            if (id != null && !id.isBlank()) {
                clean.add(id.trim());
            }
        }
        staticAllowedEmojiIds.set(Set.copyOf(clean));
    }

    /** Backward-compatible alias: the legacy setter configured the static allowlist. */
    public void setAllowedEmojiIds(Collection<String> emojiIds) {
        setStaticAllowedEmojiIds(emojiIds);
    }

    public void setEmojiCatalog(String version, List<EmojiMetaEntry> entries) {
        emojiCatalogState.set(buildEmojiCatalogState(version, entries));
    }

    /**
     * CAS-style first-fill used by HTTP backfill: applies only while the catalog is
     * still uninitialized ({@code version.isEmpty() && entries.isEmpty()}), so a late
     * HTTP response can never roll back a delta/RPC-applied catalog (E-P1-11).
     *
     * @return true when this call installed the catalog
     */
    public boolean setEmojiCatalogIfEmpty(String version, List<EmojiMetaEntry> entries) {
        EmojiCatalogState next = buildEmojiCatalogState(version, entries);
        while (true) {
            EmojiCatalogState current = emojiCatalogState.get();
            if (!(current.version().isEmpty() && current.entries().isEmpty())) {
                return false;
            }
            if (emojiCatalogState.compareAndSet(current, next)) {
                return true;
            }
        }
    }

    private static EmojiCatalogState buildEmojiCatalogState(String version, List<EmojiMetaEntry> entries) {
        List<EmojiMetaEntry> clean = new ArrayList<>();
        Set<String> ids = ConcurrentHashMap.newKeySet();
        if (entries != null) {
            for (EmojiMetaEntry entry : entries) {
                if (entry == null || entry.id() == null || entry.id().isBlank()) {
                    continue;
                }
                String id = entry.id().trim();
                if (!ids.add(id)) {
                    continue;
                }
                String name = entry.name() == null ? "" : entry.name();
                String alias = (entry.alias() == null || entry.alias().isBlank()) ? name : entry.alias();
                clean.add(new EmojiMetaEntry(id, name, alias, entry.animated()));
            }
        }
        return new EmojiCatalogState(version == null ? "" : version, List.copyOf(clean), Set.copyOf(ids));
    }

    public EmojiCatalogState snapshotEmojiCatalogState() {
        return emojiCatalogState.get();
    }

    public List<EmojiMetaEntry> snapshotEmojiCatalog() {
        return emojiCatalogState.get().entries();
    }

    public String emojiCatalogVersion() {
        return emojiCatalogState.get().version();
    }

    public Set<String> snapshotStaticAllowedEmojiIds() {
        return staticAllowedEmojiIds.get();
    }

    /** Union of the static allowlist and the Paper-synced catalog IDs. */
    public Set<String> snapshotAllowedEmojiIds() {
        Set<String> union = ConcurrentHashMap.newKeySet();
        union.addAll(staticAllowedEmojiIds.get());
        union.addAll(emojiCatalogState.get().syncedIds());
        return Set.copyOf(union);
    }

    public boolean isAllowedEmojiId(String emojiId) {
        if (emojiId == null || emojiId.isBlank()) {
            return false;
        }
        String id = emojiId.trim();
        return staticAllowedEmojiIds.get().contains(id)
                || emojiCatalogState.get().syncedIds().contains(id);
    }

    public void appendChatHistory(String source, String senderName, String message, long timestampMs) {
        ChatHistoryEntry entry = new ChatHistoryEntry(source, senderName, message, timestampMs);
        synchronized (chatHistoryLock) {
            while (chatHistory.size() >= MAX_CHAT_HISTORY) {
                chatHistory.removeFirst();
            }
            chatHistory.addLast(entry);
        }
    }

    public List<ChatHistoryEntry> snapshotChatHistory() {
        synchronized (chatHistoryLock) {
            return List.copyOf(chatHistory);
        }
    }

    /** Online (FULL_SYNC / delta-reflected) actors, in insertion order. */
    public List<AuthoritativeActor> snapshotOnlineActors() {
        synchronized (stateLock) {
            return List.copyOf(actors.values());
        }
    }

    /** Distinct non-blank names of online actors plus known profiles, sorted. */
    public List<String> snapshotKnownActorNames() {
        Map<String, String> byLower = new LinkedHashMap<>();
        synchronized (stateLock) {
            for (AuthoritativeActor actor : actors.values()) {
                if (actor.name() != null && !actor.name().isBlank()) {
                    byLower.putIfAbsent(actor.name().toLowerCase(Locale.ROOT), actor.name());
                }
            }
        }
        for (KnownProfile profile : knownProfiles.values()) {
            if (profile.mcName() != null && !profile.mcName().isBlank()) {
                byLower.putIfAbsent(profile.mcName().toLowerCase(Locale.ROOT), profile.mcName());
            }
        }
        List<String> out = new ArrayList<>(byLower.values());
        out.sort(Comparator.naturalOrder());
        return List.copyOf(out);
    }

    public void updateJukeboxSessions(List<JukeboxEntry> sessions) {
        swapJukeboxSessions(sessions);
    }

    List<JukeboxEntry> swapJukeboxSessions(List<JukeboxEntry> sessions) {
        Objects.requireNonNull(sessions, "sessions");
        synchronized (stateLock) {
            List<JukeboxEntry> previous = List.copyOf(this.jukeboxSessions);
            this.jukeboxSessions.clear();
            this.jukeboxSessions.addAll(sessions);
            return previous;
        }
    }

    public void upsertJukeboxSession(JukeboxEntry entry) {
        Objects.requireNonNull(entry, "entry");
        synchronized (stateLock) {
            for (int i = 0; i < jukeboxSessions.size(); i++) {
                if (entry.sessionId().equals(jukeboxSessions.get(i).sessionId())) {
                    jukeboxSessions.set(i, entry);
                    return;
                }
            }
            jukeboxSessions.add(entry);
        }
    }

    public boolean removeJukeboxSession(String sessionId) {
        if (sessionId == null || sessionId.isEmpty()) {
            return false;
        }
        synchronized (stateLock) {
            return jukeboxSessions.removeIf(s -> sessionId.equals(s.sessionId()));
        }
    }

    public List<JukeboxEntry> listBackpackJukeboxesByOwner(UUID ownerUuid) {
        if (ownerUuid == null) {
            return List.of();
        }
        synchronized (stateLock) {
            List<JukeboxEntry> out = new ArrayList<>();
            for (JukeboxEntry s : jukeboxSessions) {
                if (ownerUuid.equals(s.ownerUuid()) && "BACKPACK".equalsIgnoreCase(s.mode())) {
                    out.add(s);
                }
            }
            return List.copyOf(out);
        }
    }

    public List<ProjectedWebActor> projectActorsForViewer(UUID viewerMcUuid, long nowMs) {
        if (viewerMcUuid == null) {
            return List.of();
        }
        long epochDay = Math.max(0L, Math.floorDiv(nowMs, 86_400_000L));
        synchronized (stateLock) {
            List<ProjectedWebActor> out = new ArrayList<>(actors.size());
            for (AuthoritativeActor actor : actors.values()) {
                ProjectedWebActor projected = projectActorLocked(viewerMcUuid, actor, epochDay);
                if (projected != null) {
                    out.add(projected);
                }
            }
            return List.copyOf(out);
        }
    }

    public byte[] encodeProjectedFma2ForViewer(UUID viewerMcUuid, String worldFilter, long nowMs) {
        long safeTime = Math.max(0L, nowMs);
        if (viewerMcUuid == null || worldFilter == null || worldFilter.isBlank()) {
            return MapActorDeltaCodec.encode(new MapActorDeltaCodec.Frame(safeTime, 0L, List.of()));
        }
        List<ProjectedWebActor> projected = projectActorsForViewer(viewerMcUuid, nowMs);
        List<MapActorDeltaCodec.ActorDelta> deltas = new ArrayList<>(projected.size());
        long worldHash = worldFilter.hashCode();
        synchronized (stateLock) {
            for (ProjectedWebActor actor : projected) {
                if (!actor.mappedWorld()
                        || actor.displayLevel() == MapVisibilityEngine.DisplayLevel.RESTRICTED_BADGE_ONLY) {
                    continue;
                }
                if (!worldFilter.equals(actor.worldName())) {
                    continue;
                }
                int flags = actor.approximate() ? 0 : (actor.poseFlags() & 0x00FF);
                if (actor.approximate()) {
                    flags |= WEB_FLAG_APPROXIMATE;
                }
                if (actor.inParty()) {
                    flags |= WEB_FLAG_IN_PARTY;
                }
                if (actor.self()) {
                    flags |= WEB_FLAG_SELF;
                }
                ActorPose pose = actorPoses.get(actor.playerUuid());
                int headYawQuantized = actor.allow3dModel()
                        ? (pose != null ? pose.headYawQuantized() : MapActorDeltaCodec.quantizeAngle(actor.yaw()))
                        : MapActorDeltaCodec.quantizeAngle(0f);
                deltas.add(new MapActorDeltaCodec.ActorDelta(
                        actor.playerUuid(),
                        (float) actor.x(),
                        (float) actor.y(),
                        (float) actor.z(),
                        MapActorDeltaCodec.quantizeAngle(actor.yaw()),
                        MapActorDeltaCodec.quantizeAngle(actor.pitch()),
                        headYawQuantized,
                        flags,
                        actor.motionShortId(),
                        actor.motionProgress(),
                        actor.heldItemShortId()));
            }
        }
        return MapActorDeltaCodec.encode(new MapActorDeltaCodec.Frame(safeTime, worldHash, deltas));
    }

    public boolean canViewerUsePov(UUID viewerMcUuid, UUID targetMcUuid) {
        if (viewerMcUuid == null || targetMcUuid == null) {
            return false;
        }
        synchronized (stateLock) {
            AuthoritativeActor target = actors.get(targetMcUuid);
            if (target == null) {
                return false;
            }
            return computeViewLocked(viewerMcUuid, target).allowPov();
        }
    }

    public boolean canViewerSeeMotion(UUID viewerMcUuid, UUID actorMcUuid) {
        if (viewerMcUuid == null || actorMcUuid == null) {
            return false;
        }
        synchronized (stateLock) {
            AuthoritativeActor actor = actors.get(actorMcUuid);
            if (actor == null) {
                return false;
            }
            return computeViewLocked(viewerMcUuid, actor).allow3dModel();
        }
    }

    public List<JukeboxEntry> projectJukeboxForViewer(UUID viewerMcUuid) {
        if (viewerMcUuid == null) {
            return List.of();
        }
        synchronized (stateLock) {
            List<JukeboxEntry> out = new ArrayList<>();
            for (JukeboxEntry session : jukeboxSessions) {
                if (!isMappedWorldLocked(session.worldName())) {
                    continue;
                }
                if ("BACKPACK".equalsIgnoreCase(session.mode())) {
                    AuthoritativeActor owner = actors.get(session.ownerUuid());
                    if (owner == null || !computeViewLocked(viewerMcUuid, owner).allowBackpackJukebox()) {
                        continue;
                    }
                } else if (!"PLACED".equalsIgnoreCase(session.mode())
                        && !"VANILLA_DISC".equalsIgnoreCase(session.mode())) {
                    continue;
                }
                out.add(session);
            }
            return List.copyOf(out);
        }
    }

    public List<EventEntry> snapshotEvents() {
        synchronized (stateLock) {
            return List.copyOf(events);
        }
    }

    public List<PartyEntry> snapshotParties() {
        synchronized (stateLock) {
            return List.copyOf(parties);
        }
    }

    public Map<String, Long> snapshotChunkRevisions() {
        synchronized (stateLock) {
            return Collections.unmodifiableMap(new LinkedHashMap<>(chunkRevisions));
        }
    }

    public Optional<PartyEntry> partyOf(UUID playerUuid) {
        if (playerUuid == null) {
            return Optional.empty();
        }
        synchronized (stateLock) {
            return Optional.ofNullable(partyByPlayer.get(playerUuid));
        }
    }

    private ProjectedWebActor projectActorLocked(UUID viewerUuid, AuthoritativeActor actor, long epochDay) {
        MapVisibilityEngine.ViewerRelation relation = relationLocked(viewerUuid, actor.playerUuid());
        MapVisibilityEngine.ProjectedActorView view = computeViewLocked(relation, actor);
        if (view.displayLevel() == MapVisibilityEngine.DisplayLevel.HIDDEN) {
            return null;
        }
        boolean self = relation == MapVisibilityEngine.ViewerRelation.SELF;
        boolean inParty = relation == MapVisibilityEngine.ViewerRelation.SAME_PARTY;
        return switch (view.displayLevel()) {
            case FULL_DETAIL -> {
                ActorPose pose = actorPoses.getOrDefault(actor.playerUuid(), ActorPose.EMPTY);
                yield new ProjectedWebActor(
                        actor.playerUuid(), actor.name(), actor.rawWorldName(), true,
                        MapVisibilityEngine.DisplayLevel.FULL_DETAIL,
                        actor.x(), actor.y(), actor.z(), actor.yaw(), actor.pitch(),
                        false, inParty, self, true, true,
                        pose.poseFlags(), pose.motionShortId(), pose.motionProgress(), pose.heldItemShortId());
            }
            case APPROXIMATE_CIRCLE -> {
                var snapped = obfuscator.snap(actor.playerUuid(), actor.rawWorldName(),
                        epochDay, actor.x(), actor.z());
                yield new ProjectedWebActor(
                        actor.playerUuid(), actor.name(), actor.rawWorldName(), true,
                        MapVisibilityEngine.DisplayLevel.APPROXIMATE_CIRCLE,
                        snapped.snappedX(), 0d, snapped.snappedZ(), 0f, 0f,
                        true, false, false, false, false,
                        0, 0, 0, 0);
            }
            case RESTRICTED_BADGE_ONLY -> new ProjectedWebActor(
                    actor.playerUuid(), actor.name(), actor.rawWorldName(), false,
                    MapVisibilityEngine.DisplayLevel.RESTRICTED_BADGE_ONLY,
                    0d, 0d, 0d, 0f, 0f,
                    false, inParty, self, false, false,
                    0, 0, 0, 0);
            case HIDDEN -> null;
        };
    }

    private MapVisibilityEngine.ProjectedActorView computeViewLocked(UUID viewerUuid, AuthoritativeActor actor) {
        return computeViewLocked(relationLocked(viewerUuid, actor.playerUuid()), actor);
    }

    private MapVisibilityEngine.ProjectedActorView computeViewLocked(
            MapVisibilityEngine.ViewerRelation relation, AuthoritativeActor actor) {
        Set<String> whitelist = actor.mappedWorld() && isMappedWorldLocked(actor.rawWorldName())
                ? mappedWorlds
                : Set.of();
        return MapVisibilityEngine.project(
                actor.visibility(), relation, actor.invisible(), actor.spectator(),
                actor.rawWorldName(), whitelist);
    }

    private MapVisibilityEngine.ViewerRelation relationLocked(UUID viewerUuid, UUID targetUuid) {
        if (viewerUuid.equals(targetUuid)) {
            return MapVisibilityEngine.ViewerRelation.SELF;
        }
        PartyEntry viewerParty = partyByPlayer.get(viewerUuid);
        if (viewerParty != null && viewerParty.memberUuids().contains(targetUuid)) {
            return MapVisibilityEngine.ViewerRelation.SAME_PARTY;
        }
        return MapVisibilityEngine.ViewerRelation.OTHER;
    }

    private boolean isMappedWorldLocked(String worldName) {
        return worldName != null && !worldName.isEmpty() && mappedWorlds.contains(worldName);
    }

    private static boolean isJukeboxMetadataEmpty(JukeboxEntry entry) {
        return entry.trackTitle().isEmpty()
                && entry.audioHash().isEmpty()
                && entry.durationMs() == 0L
                && entry.maxRange() == 0.0d;
    }

    private static byte[] randomSalt() {
        byte[] salt = new byte[32];
        SECURE_RANDOM.nextBytes(salt);
        return salt;
    }
}
