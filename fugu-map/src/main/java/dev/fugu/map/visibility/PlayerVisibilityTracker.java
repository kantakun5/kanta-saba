package dev.fugu.map.visibility;

import dev.fugu.api.map.JukeboxMapSnapshotSpi;
import dev.fugu.api.party.PartyService;
import dev.fugu.companion.bridge.CoordinateShareService;
import dev.fugu.map.config.FuguMapConfig;
import dev.fugu.map.core.protocol.MapActorDeltaCodec;
import dev.fugu.map.core.visibility.ApproximateCoordinateObfuscator;
import dev.fugu.map.core.visibility.MapVisibilityEngine;
import dev.fugu.map.party.FuguPartyManager;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffectType;

/**
 * プレイヤー可視性投影とナビゲーション追従（B-242b §2.3）。
 *
 * <p>{@link CoordinateShareService}（日次ソルト共有）＋{@link FuguPartyManager}＋
 * {@link MapVisibilityEngine}＋{@link ApproximateCoordinateObfuscator} を統合し、
 * 権限喪失トリガー（透明化ポーション・ゲームモード変更・ワールド変更・可視性切替・
 * パーティ変更）で全視聴者へ即時 {@link RevocationCallback} を発火し、アクティブナビを自動解除する。</p>
 */
public final class PlayerVisibilityTracker implements Listener {

    public record NavigationTarget(String targetKind, UUID targetId, String label, String worldName,
            double x, double y, double z, boolean sameDimension, double distanceBlocks) {
        public NavigationTarget {
            Objects.requireNonNull(targetKind, "targetKind");
            Objects.requireNonNull(worldName, "worldName");
            Objects.requireNonNull(label, "label");
        }
    }

    public record ProjectedPlayerState(UUID playerUuid, String playerName, String worldName,
            double x, double y, double z, float yaw, float pitch, float headYaw, int stateFlags,
            MapVisibilityEngine.ProjectedActorView view) {
        public ProjectedPlayerState {
            Objects.requireNonNull(playerUuid, "playerUuid");
            Objects.requireNonNull(playerName, "playerName");
            Objects.requireNonNull(worldName, "worldName");
            Objects.requireNonNull(view, "view");
        }
    }

    /**
     * 権威アクター状態（サーバ内部共有用）。制限ワールドでは座標・向き・姿勢を一切保持しない
     * （{@code x=y=z=0.0, yaw=pitch=0f, poseFlags=0}）ため、下流は生座標を受け取らない。
     */
    public record AuthoritativeActorState(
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
            boolean spectator,
            int poseFlags) {
        public AuthoritativeActorState {
            Objects.requireNonNull(playerUuid, "playerUuid");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(rawWorldName, "rawWorldName");
            Objects.requireNonNull(visibility, "visibility");
        }

        /** 後方互換コンストラクタ（姿勢フラグ未指定時は 0）。 */
        public AuthoritativeActorState(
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
            this(playerUuid, name, rawWorldName, mappedWorld, x, y, z, yaw, pitch,
                    visibility, invisible, spectator, 0);
        }
    }

    @FunctionalInterface
    public interface RevocationCallback {
        void onPovOrNavRevoked(UUID viewerUuid, UUID targetUuid, String reason);

        /**
         * ナビ解除を伴う通知。{@code navCancelled=true} は当該視聴者のアクティブナビが
         * 実際に強制解除された場合のみ。3引数版のみ実装する既存リスナーへは委譲される。
         */
        default void onPovOrNavRevoked(UUID viewerUuid, UUID targetUuid, String reason,
                boolean navCancelled) {
            onPovOrNavRevoked(viewerUuid, targetUuid, reason);
        }
    }

    public static final double ARRIVAL_RADIUS_BLOCKS = 6.0;
    public static final int FLAG_INVISIBLE = 1;
    public static final int FLAG_SPECTATOR = 2;
    public static final int FLAG_SAME_PARTY = 4;

    public static final String REASON_INVISIBILITY = "invisibility";
    public static final String REASON_SPECTATOR = "spectator";
    public static final String REASON_WORLD_CHANGE = "world_change";
    public static final String REASON_VISIBILITY_CHANGED = "visibility_changed";
    public static final String REASON_PARTY_CHANGED = "party_changed";
    public static final String REASON_NAVIGATION_REVOKED = "navigation_revoked";
    public static final String REASON_TARGET_OFFLINE = "target_offline";

    private static final Logger LOG = Logger.getLogger(PlayerVisibilityTracker.class.getName());
    private static final Set<String> DEFAULT_MAPPED_WORLDS =
            Set.of("world", "world_nether", "world_the_end");
    private static final byte[] FALLBACK_SALT = new byte[32];

    static {
        new SecureRandom().nextBytes(FALLBACK_SALT);
    }

    private record ViewKey(UUID viewer, UUID target) {
    }

    private final Supplier<FuguMapConfig> configSupplier;
    private final PartyService partyService;
    private final Supplier<CoordinateShareService> coordServiceSupplier;
    private volatile CoordinateShareService attachedCoord;
    private volatile Supplier<Set<UUID>> extraViewersSupplier;
    private final Map<UUID, NavigationTarget> navigation = new ConcurrentHashMap<>();
    private final Map<ViewKey, MapVisibilityEngine.ProjectedActorView> lastViews = new ConcurrentHashMap<>();
    private volatile Supplier<Collection<Player>> playersSupplier = PlayerVisibilityTracker::onlinePlayersSafe;
    private volatile RevocationCallback revocationCallback;
    private volatile JavaPlugin plugin;
    private volatile boolean started;
    private volatile ApproximateCoordinateObfuscator obfuscator;
    private volatile byte[] obfuscatorSalt;

    private final CoordinateShareService.VisibilityChangeListener coordListener =
            (playerId, before, after) -> {
                UUID uuid = parseUuid(playerId);
                if (uuid != null) {
                    onVisibilityChanged(uuid, before, after);
                }
            };
    private final PartyService.PartyChangeListener partyListener = this::onPartyMembershipChanged;

    public PlayerVisibilityTracker(FuguMapConfig config, FuguPartyManager partyManager,
            Supplier<CoordinateShareService> coordServiceSupplier) {
        this(() -> config, (PartyService) partyManager, coordServiceSupplier);
    }

    /** 設定を Supplier 経由で受け取るコンストラクタ（設定リロード追従用）。 */
    public PlayerVisibilityTracker(Supplier<FuguMapConfig> configSupplier, FuguPartyManager partyManager,
            Supplier<CoordinateShareService> coordServiceSupplier) {
        this(configSupplier, (PartyService) partyManager, coordServiceSupplier);
    }

    /** テスト用: PartyService 抽象で差し替え可能にした多重定義内部コンストラクタ。 */
    PlayerVisibilityTracker(FuguMapConfig config, PartyService partyService,
            Supplier<CoordinateShareService> coordServiceSupplier) {
        this(() -> config, partyService, coordServiceSupplier);
    }

    private PlayerVisibilityTracker(Supplier<FuguMapConfig> configSupplier, PartyService partyService,
            Supplier<CoordinateShareService> coordServiceSupplier) {
        this.configSupplier = configSupplier;
        this.partyService = partyService;
        this.coordServiceSupplier = coordServiceSupplier;
    }

    private FuguMapConfig config() {
        try {
            FuguMapConfig resolved = configSupplier == null ? null : configSupplier.get();
            return resolved != null ? resolved : FuguMapConfig.defaults();
        } catch (RuntimeException | LinkageError ignored) {
            return FuguMapConfig.defaults();
        }
    }

    // ---------------------------------------------------------------- lifecycle

    public void start(JavaPlugin plugin) {
        if (started) {
            return;
        }
        started = true;
        this.plugin = plugin;
        if (plugin != null) {
            try {
                Bukkit.getPluginManager().registerEvents(this, plugin);
            } catch (RuntimeException | LinkageError ignored) {
                // サーバなし環境ではイベント登録のみ縮退。
            }
        }
        attachCoordinateShareService(safeCoordService());
        if (partyService != null) {
            try {
                partyService.addListener(partyListener);
            } catch (RuntimeException | LinkageError ignored) {
                // リスナー登録失敗時はポーリング（tickNavigation 再検証）で補償する。
            }
        }
    }

    public void stop() {
        if (!started) {
            return;
        }
        started = false;
        try {
            HandlerList.unregisterAll(this);
        } catch (RuntimeException | LinkageError ignored) {
            // サーバなし環境では無視。
        }
        detachCoordinateShareService();
        if (partyService != null) {
            try {
                partyService.removeListener(partyListener);
            } catch (RuntimeException | LinkageError ignored) {
                // リスナー登録失敗時。
            }
        }
        navigation.clear();
        lastViews.clear();
        plugin = null;
    }

    public void setRevocationCallback(RevocationCallback callback) {
        this.revocationCallback = callback;
    }

    /** Web 専用視聴者（Paper 未接続）を剥奪候補へ含める供給元を設定する。 */
    public void setExtraViewerUuidsSupplier(Supplier<Set<UUID>> supplier) {
        this.extraViewersSupplier = supplier;
    }

    /**
     * 座標共有サービスを単一管理でアタッチする。同一インスタンスへの重複登録は行わず、
     * 別インスタンスへ切り替える場合は旧登録を必ず解除する。{@code null} は detach と同義。
     */
    public void attachCoordinateShareService(CoordinateShareService service) {
        if (service == null) {
            detachCoordinateShareService();
            return;
        }
        if (service == attachedCoord) {
            return;
        }
        detachCoordinateShareService();
        try {
            service.addVisibilityChangeListener(coordListener);
            attachedCoord = service;
        } catch (RuntimeException | LinkageError ignored) {
            // 登録失敗時は onVisibilityChanged の直接呼び出しへ委ねる。
        }
    }

    /** 座標共有サービスへのリスナー登録を解除する。 */
    public void detachCoordinateShareService() {
        CoordinateShareService coord = attachedCoord;
        attachedCoord = null;
        if (coord != null) {
            try {
                coord.removeVisibilityChangeListener(coordListener);
            } catch (RuntimeException | LinkageError ignored) {
                // 旧 API のみ等。
            }
        }
    }

    private CoordinateShareService coordService() {
        CoordinateShareService attached = attachedCoord;
        return attached != null ? attached : safeCoordService();
    }

    /** テスト用: プレイヤー一覧供給を差し替える。 */
    void setPlayersSupplierForTesting(Supplier<Collection<Player>> supplier) {
        this.playersSupplier = supplier != null ? supplier : PlayerVisibilityTracker::onlinePlayersSafe;
    }

    private static Collection<Player> onlinePlayersSafe() {
        try {
            if (Bukkit.getServer() != null) {
                return new ArrayList<>(Bukkit.getOnlinePlayers());
            }
        } catch (RuntimeException | LinkageError ignored) {
            // サーバなし環境。
        }
        return List.of();
    }

    // ---------------------------------------------------------------- projection

    public MapVisibilityEngine.ProjectedActorView project(UUID viewerUuid, UUID targetUuid,
            String targetWorld, boolean invisible, boolean spectator) {
        Objects.requireNonNull(viewerUuid, "viewerUuid");
        Objects.requireNonNull(targetUuid, "targetUuid");
        MapVisibilityEngine.ProjectedActorView view = computeView(viewerUuid, targetUuid,
                settingOf(targetUuid), targetWorld, invisible, spectator);
        if (!viewerUuid.equals(targetUuid)) {
            lastViews.put(new ViewKey(viewerUuid, targetUuid), view);
        }
        return view;
    }

    private MapVisibilityEngine.ProjectedActorView computeView(UUID viewerUuid, UUID targetUuid,
            MapVisibilityEngine.VisibilitySetting setting, String targetWorld,
            boolean invisible, boolean spectator) {
        return MapVisibilityEngine.project(setting, relationOf(viewerUuid, targetUuid),
                invisible, spectator, targetWorld, mappedWorldsSafe());
    }

    private MapVisibilityEngine.VisibilitySetting settingOf(UUID targetUuid) {
        CoordinateShareService coord = coordService();
        if (coord != null) {
            try {
                CoordinateShareService.Visibility visibility =
                        coord.visibilityOf(targetUuid.toString());
                if (visibility != null) {
                    return toSetting(visibility);
                }
            } catch (RuntimeException | LinkageError ignored) {
                // 取得失敗時は PUBLIC 既定へ縮退。
            }
        }
        return MapVisibilityEngine.VisibilitySetting.PUBLIC;
    }

    static MapVisibilityEngine.VisibilitySetting toSetting(CoordinateShareService.Visibility visibility) {
        if (visibility == null) {
            return MapVisibilityEngine.VisibilitySetting.PUBLIC;
        }
        return switch (visibility) {
            case PUBLIC -> MapVisibilityEngine.VisibilitySetting.PUBLIC;
            case APPROXIMATE -> MapVisibilityEngine.VisibilitySetting.APPROXIMATE;
            case PARTY -> MapVisibilityEngine.VisibilitySetting.PARTY;
            case HIDDEN -> MapVisibilityEngine.VisibilitySetting.HIDDEN;
        };
    }

    private MapVisibilityEngine.ViewerRelation relationOf(UUID viewerUuid, UUID targetUuid) {
        if (viewerUuid.equals(targetUuid)) {
            return MapVisibilityEngine.ViewerRelation.SELF;
        }
        if (partyService != null) {
            try {
                if (partyService.areInSameParty(viewerUuid, targetUuid)) {
                    return MapVisibilityEngine.ViewerRelation.SAME_PARTY;
                }
            } catch (RuntimeException | LinkageError ignored) {
                // パーティ判定失敗時は OTHER へ縮退（バイパスしない）。
            }
        }
        return MapVisibilityEngine.ViewerRelation.OTHER;
    }

    private Set<String> mappedWorldsSafe() {
        try {
            Set<String> mapped = config().mappedWorlds();
            if (mapped != null && !mapped.isEmpty()) {
                return mapped;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // 設定取得失敗時は既定ホワイトリスト。
        }
        return DEFAULT_MAPPED_WORLDS;
    }

    boolean isMappedWorldSafe(String worldName) {
        if (worldName == null) {
            return false;
        }
        try {
            return config().isMappedWorld(worldName);
        } catch (RuntimeException | LinkageError ignored) {
            return mappedWorldsSafe().contains(worldName);
        }
    }

    public List<ProjectedPlayerState> snapshotVisiblePlayersFor(UUID viewerUuid) {
        Objects.requireNonNull(viewerUuid, "viewerUuid");
        List<ProjectedPlayerState> out = new ArrayList<>();
        for (Player player : safePlayers()) {
            if (player == null) {
                continue;
            }
            UUID targetUuid = safeUuid(player);
            if (targetUuid == null) {
                continue;
            }
            Location loc = safeLocation(player);
            String worldName = worldNameOf(player, loc);
            boolean invisible = isInvisiblePlayer(player);
            boolean spectator = isSpectatorPlayer(player);
            MapVisibilityEngine.ProjectedActorView view = project(viewerUuid, targetUuid,
                    worldName, invisible, spectator);
            if (view.displayLevel() == MapVisibilityEngine.DisplayLevel.HIDDEN) {
                continue;
            }
            double x = Double.NaN;
            double y = Double.NaN;
            double z = Double.NaN;
            if (loc != null) {
                switch (view.displayLevel()) {
                    case FULL_DETAIL -> {
                        x = loc.getX();
                        y = loc.getY();
                        z = loc.getZ();
                    }
                    case APPROXIMATE_CIRCLE -> {
                        var snapped = obfuscator().snap(targetUuid, worldName,
                                currentEpochDay(), loc.getX(), loc.getZ());
                        x = snapped.snappedX();
                        z = snapped.snappedZ();
                        y = Double.NaN;
                    }
                    case RESTRICTED_BADGE_ONLY, HIDDEN -> {
                        // 座標は公開しない。
                    }
                }
            }
            int flags = 0;
            if (invisible) {
                flags |= FLAG_INVISIBLE;
            }
            if (spectator) {
                flags |= FLAG_SPECTATOR;
            }
            if (!viewerUuid.equals(targetUuid)
                    && relationOf(viewerUuid, targetUuid) == MapVisibilityEngine.ViewerRelation.SAME_PARTY) {
                flags |= FLAG_SAME_PARTY;
            }
            float yaw = loc != null ? loc.getYaw() : 0f;
            float pitch = loc != null ? loc.getPitch() : 0f;
            out.add(new ProjectedPlayerState(targetUuid, safeName(player, targetUuid), worldName,
                    x, y, z, yaw, pitch, yaw, flags, view));
        }
        return List.copyOf(out);
    }

    private static long currentEpochDay() {
        return Math.floorDiv(System.currentTimeMillis(), 86_400_000L);
    }

    // ---------------------------------------------------------------- authoritative actors

    /**
     * 全オンラインアクターの権威スナップショット。制限ワールドでは座標・向きを
     * 一切保持せず {@code 0.0 / 0f} に潰す（生座標の漏洩防止）。
     */
    public List<AuthoritativeActorState> snapshotAuthoritativeActors() {
        List<AuthoritativeActorState> out = new ArrayList<>();
        for (Player player : safePlayers()) {
            AuthoritativeActorState state = toAuthoritative(player);
            if (state != null) {
                out.add(state);
            }
        }
        return List.copyOf(out);
    }

    public Optional<AuthoritativeActorState> authoritativeStateOf(UUID playerUuid) {
        if (playerUuid == null) {
            return Optional.empty();
        }
        Player player = findPlayer(playerUuid);
        return player == null ? Optional.empty() : Optional.ofNullable(toAuthoritative(player));
    }

    private AuthoritativeActorState toAuthoritative(Player player) {
        UUID uuid = safeUuid(player);
        if (uuid == null) {
            return null;
        }
        Location loc = safeLocation(player);
        String rawWorld = worldNameOf(player, loc);
        boolean mapped = isMappedWorldSafe(rawWorld);
        double x = 0.0;
        double y = 0.0;
        double z = 0.0;
        float yaw = 0f;
        float pitch = 0f;
        int poseFlags = 0;
        if (mapped) {
            if (loc != null) {
                x = loc.getX();
                y = loc.getY();
                z = loc.getZ();
                yaw = loc.getYaw();
                pitch = loc.getPitch();
            }
            poseFlags = extractPoseFlags(player, uuid);
        }
        return new AuthoritativeActorState(uuid, safeName(player, uuid), rawWorld, mapped,
                x, y, z, yaw, pitch, settingOf(uuid),
                isInvisiblePlayer(player), isSpectatorPlayer(player), poseFlags);
    }

    private static int extractPoseFlags(Player player, UUID uuid) {
        if (player == null) {
            return 0;
        }
        int flags = 0;
        if (readPoseFlag(player::isSneaking, uuid, "isSneaking")) {
            flags |= MapActorDeltaCodec.FLAG_SNEAKING;
        }
        if (readPoseFlag(player::isSprinting, uuid, "isSprinting")) {
            flags |= MapActorDeltaCodec.FLAG_DASHING;
        }
        if (readPoseFlag(player::isSwimming, uuid, "isSwimming")) {
            flags |= MapActorDeltaCodec.FLAG_SWIMMING;
        }
        if (readPoseFlag(player::isGliding, uuid, "isGliding")) {
            flags |= MapActorDeltaCodec.FLAG_FALL_FLYING;
        }
        if (readPoseFlag(player::isInsideVehicle, uuid, "isInsideVehicle")) {
            flags |= MapActorDeltaCodec.FLAG_RIDING;
        }
        return flags;
    }

    private static boolean readPoseFlag(BooleanSupplier probe, UUID uuid, String flagName) {
        try {
            return probe.getAsBoolean();
        } catch (RuntimeException | LinkageError ex) {
            LOG.log(Level.WARNING, "Failed to read pose flag " + flagName + " for " + uuid, ex);
            return false;
        }
    }

    /** 共有中の日次 HMAC ソルトのコピー（同一ソルトでぼかしを共有する用）。 */
    public byte[] currentDailySalt() {
        return currentSalt().clone();
    }

    /**
     * Jukebox セッションの閲覧可否。制限ワールドは常時不可、携帯型（BACKPACK）は
     * 所有者への投影で {@code allowBackpackJukebox} が要る。設置型は許可ワールドなら可。
     */
    public boolean canViewJukeboxSession(UUID viewerUuid,
            JukeboxMapSnapshotSpi.JukeboxSessionSnapshot session) {
        if (viewerUuid == null || session == null) {
            return false;
        }
        if (!isMappedWorldSafe(session.worldName())) {
            return false;
        }
        if (session.mode() == JukeboxMapSnapshotSpi.JukeboxMode.BACKPACK) {
            UUID ownerUuid = session.ownerUuid();
            if (ownerUuid == null) {
                return false;
            }
            Player owner = findPlayer(ownerUuid);
            boolean invisible = owner != null && isInvisiblePlayer(owner);
            boolean spectator = owner != null && isSpectatorPlayer(owner);
            return project(viewerUuid, ownerUuid, session.worldName(), invisible, spectator)
                    .allowBackpackJukebox();
        }
        return true;
    }

    // ---------------------------------------------------------------- navigation

    public void startNavigation(UUID viewerUuid, NavigationTarget target) {
        Objects.requireNonNull(viewerUuid, "viewerUuid");
        Objects.requireNonNull(target, "target");
        navigation.put(viewerUuid, target);
    }

    public void stopNavigation(UUID viewerUuid) {
        if (viewerUuid != null) {
            navigation.remove(viewerUuid);
        }
    }

    public Optional<NavigationTarget> currentNavigation(UUID viewerUuid) {
        return viewerUuid == null ? Optional.empty() : Optional.ofNullable(navigation.get(viewerUuid));
    }

    public void tickNavigation() {
        for (Map.Entry<UUID, NavigationTarget> entry : List.copyOf(navigation.entrySet())) {
            UUID viewerUuid = entry.getKey();
            NavigationTarget target = entry.getValue();
            if (target == null || !navigation.remove(viewerUuid, target)) {
                continue;
            }
            Player viewer = findPlayer(viewerUuid);
            if (viewer == null) {
                continue;
            }
            Location viewerLoc = safeLocation(viewer);
            if (viewerLoc == null) {
                navigation.put(viewerUuid, target);
                continue;
            }
            boolean playerTarget = "player".equalsIgnoreCase(target.targetKind()) && target.targetId() != null;
            Player targetPlayer = playerTarget ? findPlayer(target.targetId()) : null;
            if (playerTarget && targetPlayer == null) {
                fireRevocation(viewerUuid, target.targetId(), REASON_TARGET_OFFLINE, true);
                continue;
            }
            String targetWorld = target.worldName();
            double tx = target.x();
            double ty = target.y();
            double tz = target.z();
            if (targetPlayer != null) {
                Location tloc = safeLocation(targetPlayer);
                if (tloc != null) {
                    targetWorld = worldNameOf(targetPlayer, tloc);
                    tx = tloc.getX();
                    ty = tloc.getY();
                    tz = tloc.getZ();
                }
                MapVisibilityEngine.ProjectedActorView now = computeView(viewerUuid, target.targetId(),
                        settingOf(target.targetId()), targetWorld,
                        isInvisiblePlayer(targetPlayer), isSpectatorPlayer(targetPlayer));
                lastViews.put(new ViewKey(viewerUuid, target.targetId()), now);
                if (!now.allowNavigation()) {
                    fireRevocation(viewerUuid, target.targetId(), REASON_NAVIGATION_REVOKED, true);
                    continue;
                }
            }
            String viewerWorld = worldNameOf(viewer, viewerLoc);
            boolean sameDimension = viewerWorld != null && !viewerWorld.isEmpty()
                    && viewerWorld.equals(targetWorld);
            if (!sameDimension) {
                // 異ディメンション: sameDimension=false とし距離は停止する。
                navigation.put(viewerUuid, new NavigationTarget(target.targetKind(), target.targetId(),
                        target.label(), targetWorld, tx, ty, tz, false, target.distanceBlocks()));
                continue;
            }
            double distance = computeDistance(viewerLoc.getX(), viewerLoc.getY(), viewerLoc.getZ(), tx, ty, tz);
            if (distance <= ARRIVAL_RADIUS_BLOCKS) {
                // 6m 以内は到着完了（ナビ自動解除。失効コールバックは発火しない）。
                continue;
            }
            navigation.put(viewerUuid, new NavigationTarget(target.targetKind(), target.targetId(),
                    target.label(), targetWorld, tx, ty, tz, true, distance));
        }
    }

    public static double computeDistance(double x1, double y1, double z1,
            double x2, double y2, double z2) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        double dz = z2 - z1;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    public static boolean isArrived(double distanceBlocks) {
        return distanceBlocks <= ARRIVAL_RADIUS_BLOCKS;
    }

    // ---------------------------------------------------------------- revocation triggers

    public void onVisibilityChanged(UUID targetUuid, CoordinateShareService.Visibility before,
            CoordinateShareService.Visibility after) {
        Objects.requireNonNull(targetUuid, "targetUuid");
        MapVisibilityEngine.VisibilitySetting beforeSetting = toSetting(before);
        MapVisibilityEngine.VisibilitySetting afterSetting = toSetting(after);
        Player target = findPlayer(targetUuid);
        String world = target == null ? "" : worldNameOf(target, safeLocation(target));
        boolean invisible = target != null && isInvisiblePlayer(target);
        boolean spectator = target != null && isSpectatorPlayer(target);
        revokeViewersOf(targetUuid, REASON_VISIBILITY_CHANGED, viewer -> {
            var beforeView = computeView(viewer, targetUuid, beforeSetting, world, invisible, spectator);
            var afterView = computeView(viewer, targetUuid, afterSetting, world, invisible, spectator);
            return new ViewTransition(beforeView, afterView, true);
        });
    }

    public void onPartyMembershipChanged(UUID partyId, Set<UUID> affectedPlayers) {
        if (affectedPlayers == null || affectedPlayers.isEmpty()) {
            return;
        }
        for (UUID targetUuid : affectedPlayers) {
            if (targetUuid == null) {
                continue;
            }
            Player target = findPlayer(targetUuid);
            String world = target == null ? "" : worldNameOf(target, safeLocation(target));
            boolean invisible = target != null && isInvisiblePlayer(target);
            boolean spectator = target != null && isSpectatorPlayer(target);
            MapVisibilityEngine.VisibilitySetting setting = settingOf(targetUuid);
            revokeViewersOf(targetUuid, REASON_PARTY_CHANGED, viewer -> {
                var afterView = computeView(viewer, targetUuid, setting, world, invisible, spectator);
                ViewKey key = new ViewKey(viewer, targetUuid);
                var beforeView = lastViews.get(key);
                if (beforeView == null) {
                    // 初回投影前: 影響範囲に含まれる視聴者は旧パーティ関係（精細）だったものとして明示算出。
                    beforeView = affectedPlayers.contains(viewer)
                            ? MapVisibilityEngine.ProjectedActorView.fullDetail()
                            : afterView;
                }
                return new ViewTransition(beforeView, afterView, false);
            });
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityPotionEffect(EntityPotionEffectEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (!isInvisibilityType(event.getModifiedType()) || event.getNewEffect() == null) {
            return;
        }
        UUID targetUuid = safeUuid(player);
        if (targetUuid != null) {
            revokeForStateChange(targetUuid, REASON_INVISIBILITY,
                    true, null, null,
                    false, isSpectatorPlayer(player), worldNameOf(player, safeLocation(player)));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        if (event.getNewGameMode() != GameMode.SPECTATOR) {
            return;
        }
        UUID targetUuid = safeUuid(event.getPlayer());
        if (targetUuid != null) {
            Player player = event.getPlayer();
            revokeForStateChange(targetUuid, REASON_SPECTATOR,
                    null, true, null,
                    isInvisiblePlayer(player), false, worldNameOf(player, safeLocation(player)));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        Location loc = safeLocation(player);
        String newWorld = worldNameOf(player, loc);
        if (newWorld == null || isMappedWorldSafe(newWorld)) {
            return;
        }
        UUID targetUuid = safeUuid(player);
        if (targetUuid != null) {
            String fromWorld = "";
            try {
                if (event.getFrom() != null) {
                    fromWorld = event.getFrom().getName();
                }
            } catch (RuntimeException | LinkageError ignored) {
                fromWorld = "";
            }
            revokeForStateChange(targetUuid, REASON_WORLD_CHANGE,
                    null, null, newWorld,
                    isInvisiblePlayer(player), isSpectatorPlayer(player), fromWorld);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID uuid = safeUuid(event.getPlayer());
        if (uuid == null) {
            return;
        }
        // ナビ対象の切断: 全視聴者の対象ナビを即時終了し通知する。
        List<UUID> navViewers = new ArrayList<>();
        for (Map.Entry<UUID, NavigationTarget> e : navigation.entrySet()) {
            if (e.getValue() != null && uuid.equals(e.getValue().targetId())
                    && !e.getKey().equals(uuid)) {
                navViewers.add(e.getKey());
            }
        }
        for (UUID viewer : navViewers) {
            navigation.remove(viewer);
            fireRevocation(viewer, uuid, REASON_TARGET_OFFLINE, true);
        }
        navigation.remove(uuid);
        lastViews.keySet().removeIf(k -> k.viewer().equals(uuid) || k.target().equals(uuid));
    }

    private void revokeForStateChange(UUID targetUuid, String reason, Boolean invisibleOverride,
            Boolean spectatorOverride, String worldOverride,
            boolean beforeInvisible, boolean beforeSpectator, String beforeWorld) {
        Player target = findPlayer(targetUuid);
        Location tloc = target == null ? null : safeLocation(target);
        String world = worldOverride != null ? worldOverride
                : (target == null ? "" : worldNameOf(target, tloc));
        boolean invisible = invisibleOverride != null ? invisibleOverride
                : (target != null && isInvisiblePlayer(target));
        boolean spectator = spectatorOverride != null ? spectatorOverride
                : (target != null && isSpectatorPlayer(target));
        MapVisibilityEngine.VisibilitySetting setting = settingOf(targetUuid);
        revokeViewersOf(targetUuid, reason, viewer -> {
            ViewKey key = new ViewKey(viewer, targetUuid);
            var beforeView = lastViews.get(key);
            var afterView = computeView(viewer, targetUuid, setting, world, invisible, spectator);
            if (beforeView == null) {
                // 初回投影前でも変化前状態から明示算出して剥奪判定する。
                beforeView = computeView(viewer, targetUuid, setting, beforeWorld,
                        beforeInvisible, beforeSpectator);
            }
            return new ViewTransition(beforeView, afterView, false);
        });
    }

    private record ViewTransition(MapVisibilityEngine.ProjectedActorView before,
            MapVisibilityEngine.ProjectedActorView after, boolean explicitBefore) {
    }

    /**
     * 権限を失った視聴者（オンライン全員・直近投影記録あり・ナビ中）のうち
     * POV/ナビ許可が消えた者へ即時発火し、対象ナビを自動解除する。
     */
    private void revokeViewersOf(UUID targetUuid, String reason,
            java.util.function.Function<UUID, ViewTransition> transitionFor) {
        Set<UUID> viewers = new HashSet<>();
        for (Player player : safePlayers()) {
            UUID uuid = safeUuid(player);
            if (uuid != null && !uuid.equals(targetUuid)) {
                viewers.add(uuid);
            }
        }
        for (ViewKey key : lastViews.keySet()) {
            if (key.target().equals(targetUuid) && !key.viewer().equals(targetUuid)) {
                viewers.add(key.viewer());
            }
        }
        for (Map.Entry<UUID, NavigationTarget> e : navigation.entrySet()) {
            NavigationTarget nav = e.getValue();
            if (nav != null && targetUuid.equals(nav.targetId()) && !e.getKey().equals(targetUuid)) {
                viewers.add(e.getKey());
            }
        }
        // Web 専用視聴者（Paper 未接続）も剥奪候補へ必ず含める。
        try {
            Supplier<Set<UUID>> extra = extraViewersSupplier;
            if (extra != null) {
                Set<UUID> extraViewers = extra.get();
                if (extraViewers != null) {
                    for (UUID uuid : extraViewers) {
                        if (uuid != null && !uuid.equals(targetUuid)) {
                            viewers.add(uuid);
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // 供給元失敗時は既存候補のみで継続。
        }
        for (UUID viewer : viewers) {
            ViewTransition transition = transitionFor.apply(viewer);
            if (transition == null || transition.after() == null) {
                continue;
            }
            boolean lost = transition.before() != null
                    && MapVisibilityEngine.shouldRevokeActivePovOrNav(transition.before(), transition.after());
            NavigationTarget nav = navigation.get(viewer);
            boolean navToTarget = nav != null && targetUuid.equals(nav.targetId())
                    && "player".equalsIgnoreCase(nav.targetKind());
            boolean navLost = navToTarget && !transition.after().allowNavigation();
            if (lost || navLost) {
                boolean navCancelled = navToTarget;
                if (navToTarget) {
                    navigation.remove(viewer);
                }
                lastViews.put(new ViewKey(viewer, targetUuid), transition.after());
                fireRevocation(viewer, targetUuid, reason, navCancelled);
            } else if (transition.before() != null) {
                lastViews.put(new ViewKey(viewer, targetUuid), transition.after());
            }
        }
    }

    private void fireRevocation(UUID viewerUuid, UUID targetUuid, String reason, boolean navCancelled) {
        RevocationCallback callback = revocationCallback;
        if (callback == null) {
            return;
        }
        try {
            callback.onPovOrNavRevoked(viewerUuid, targetUuid, reason, navCancelled);
        } catch (RuntimeException | LinkageError ignored) {
            // コールバック例外は追跡処理へ波及させない。
        }
    }

    // ---------------------------------------------------------------- obfuscator

    private ApproximateCoordinateObfuscator obfuscator() {
        byte[] salt = currentSalt();
        ApproximateCoordinateObfuscator cached = obfuscator;
        byte[] cachedSalt = obfuscatorSalt;
        if (cached != null && cachedSalt != null && Arrays.equals(cachedSalt, salt)) {
            return cached;
        }
        ApproximateCoordinateObfuscator created = new ApproximateCoordinateObfuscator(salt);
        obfuscatorSalt = salt.clone();
        obfuscator = created;
        return created;
    }

    private byte[] currentSalt() {
        CoordinateShareService coord = coordService();
        if (coord != null) {
            try {
                byte[] salt = coord.dailySalt();
                if (salt != null && salt.length >= ApproximateCoordinateObfuscator.MIN_SALT_BYTES) {
                    return salt;
                }
            } catch (RuntimeException | LinkageError ignored) {
                // 日次ソルト取得不可時はインスタンス固定フォールバックへ縮退。
            }
        }
        return FALLBACK_SALT.clone();
    }

    // ---------------------------------------------------------------- safe Bukkit helpers

    private CoordinateShareService safeCoordService() {
        if (coordServiceSupplier == null) {
            return null;
        }
        try {
            return coordServiceSupplier.get();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private List<Player> safePlayers() {
        try {
            Collection<Player> players = playersSupplier.get();
            return players == null ? List.of() : new ArrayList<>(players);
        } catch (RuntimeException | LinkageError ignored) {
            return List.of();
        }
    }

    private Player findPlayer(UUID uuid) {
        if (uuid == null) {
            return null;
        }
        for (Player player : safePlayers()) {
            if (uuid.equals(safeUuid(player))) {
                return player;
            }
        }
        try {
            if (Bukkit.getServer() != null) {
                return Bukkit.getPlayer(uuid);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // サーバなし環境では一覧探索のみ。
        }
        return null;
    }

    private static UUID safeUuid(Player player) {
        if (player == null) {
            return null;
        }
        try {
            return player.getUniqueId();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static Location safeLocation(Player player) {
        if (player == null) {
            return null;
        }
        try {
            return player.getLocation();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static String safeName(Player player, UUID fallback) {
        try {
            String name = player.getName();
            if (name != null && !name.isEmpty()) {
                return name;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // 名前取得失敗時は UUID 文字列へ縮退。
        }
        return fallback == null ? "?" : fallback.toString();
    }

    private static String worldNameOf(Player player, Location loc) {
        if (loc != null && loc.getWorld() != null) {
            try {
                String name = loc.getWorld().getName();
                if (name != null) {
                    return name;
                }
            } catch (RuntimeException | LinkageError ignored) {
                // フォールバックへ。
            }
        }
        if (player != null) {
            try {
                if (player.getWorld() != null && player.getWorld().getName() != null) {
                    return player.getWorld().getName();
                }
            } catch (RuntimeException | LinkageError ignored) {
                // 既定ワールド名へ。
            }
        }
        return "";
    }

    public static boolean isInvisiblePlayer(Player player) {
        if (player == null) {
            return false;
        }
        try {
            if (player.isInvisible()) {
                return true;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // ポーション判定へ縮退。
        }
        try {
            return player.hasPotionEffect(PotionEffectType.INVISIBILITY);
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    public static boolean isSpectatorPlayer(Player player) {
        if (player == null) {
            return false;
        }
        try {
            return player.getGameMode() == GameMode.SPECTATOR;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    static boolean isInvisibilityType(PotionEffectType type) {
        if (type == null) {
            return false;
        }
        if (type == PotionEffectType.INVISIBILITY) {
            return true;
        }
        try {
            return "minecraft:invisibility".equals(type.getKey().toString());
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private static UUID parseUuid(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    /** 診断用: 現在のナビ件数。 */
    int navigationCount() {
        return navigation.size();
    }

    /** 診断用: 直近投影記録件数。 */
    int lastViewCount() {
        return lastViews.size();
    }
}
