package dev.fugu.map.visibility;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.party.PartyService;
import dev.fugu.companion.bridge.CoordinateShareService;
import dev.fugu.map.config.FuguMapConfig;
import dev.fugu.map.core.protocol.MapActorDeltaCodec;
import dev.fugu.map.core.visibility.MapVisibilityEngine;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PlayerVisibilityTrackerTest {

    @BeforeAll
    static void bootstrapPaper() {
        dev.fugu.map.mesh.HeadlessPaperTestSupport.ensureInitialized();
    }

    private CoordinateShareService coord;
    private FakePartyService party;
    private PlayerVisibilityTracker tracker;
    private List<String> revocations;

    private static UUID uuid(int n) {
        return UUID.fromString(String.format("00000000-0000-4000-8000-%012d", n));
    }

    /** 可変プレイヤー状態（プロキシ生成用）。 */
    private static final class FakePlayerState {
        final UUID uuid;
        final String name;
        String world = "world";
        double x;
        double y = 64.0;
        double z;
        GameMode mode = GameMode.SURVIVAL;
        boolean invisibleFlag;
        boolean sneaking;
        boolean sprinting;
        boolean swimming;
        boolean gliding;
        boolean insideVehicle;
        Player proxy;

        FakePlayerState(UUID uuid, String name) {
            this.uuid = uuid;
            this.name = name;
        }
    }

    private static final Map<String, World> WORLDS = new HashMap<>();

    private static World fakeWorld(String name) {
        return WORLDS.computeIfAbsent(name, n -> (World) Proxy.newProxyInstance(
                PlayerVisibilityTrackerTest.class.getClassLoader(), new Class<?>[] {World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> n;
                    case "getEnvironment" -> World.Environment.NORMAL;
                    case "toString" -> "FakeWorld(" + n + ")";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                }));
    }

    private static Player fakePlayer(FakePlayerState s) {
        if (s.proxy != null) {
            return s.proxy;
        }
        s.proxy = (Player) Proxy.newProxyInstance(PlayerVisibilityTrackerTest.class.getClassLoader(),
                new Class<?>[] {Player.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> s.uuid;
                    case "getName" -> s.name;
                    case "getLocation" -> new Location(fakeWorld(s.world), s.x, s.y, s.z, 90f, 0f);
                    case "getWorld" -> fakeWorld(s.world);
                    case "getGameMode" -> s.mode;
                    case "isInvisible" -> s.invisibleFlag;
                    case "isSneaking" -> s.sneaking;
                    case "isSprinting" -> s.sprinting;
                    case "isSwimming" -> s.swimming;
                    case "isGliding" -> s.gliding;
                    case "isInsideVehicle" -> s.insideVehicle;
                    case "hasPotionEffect" -> args[0] == PotionEffectType.INVISIBILITY && s.invisibleFlag;
                    case "isOnline" -> true;
                    case "toString" -> "FakePlayer(" + s.name + ")";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
        return s.proxy;
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type.isPrimitive()) {
            if (type == long.class) {
                return 0L;
            }
            if (type == double.class) {
                return 0.0d;
            }
            if (type == float.class) {
                return 0f;
            }
            return 0;
        }
        return null;
    }

    /** 最小 PartyService スタブ（パーティ判定のみ実働）。 */
    private static final class FakePartyService implements PartyService {
        final UUID partyId = uuid(500);
        final Set<UUID> members = new HashSet<>();

        @Override
        public Optional<PartySnapshot> findPartyByMember(UUID playerUuid) {
            if (!members.contains(playerUuid)) {
                return Optional.empty();
            }
            List<PartyMember> ms = members.stream()
                    .map(u -> new PartyMember(u, "P" + u.hashCode(), 1L)).toList();
            return Optional.of(new PartySnapshot(partyId, ms.get(0).playerUuid(), ms, 1L));
        }

        @Override
        public Optional<PartySnapshot> findPartyById(UUID id) {
            return partyId.equals(id) ? findPartyByMember(members.stream().findFirst().orElse(null))
                    : Optional.empty();
        }

        @Override
        public boolean areInSameParty(UUID a, UUID b) {
            return members.contains(a) && members.contains(b);
        }

        @Override
        public Set<UUID> memberUuidsOf(UUID playerUuid) {
            return members.contains(playerUuid) ? Set.copyOf(members) : Set.of();
        }

        @Override
        public PartyActionResult createParty(UUID leaderUuid, String leaderName) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PartyActionResult invite(UUID inviterUuid, UUID targetUuid, long nowMs) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PartyActionResult acceptInvite(UUID targetUuid, String targetName,
                Optional<UUID> inviterFilter, long nowMs) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PartyActionResult leave(UUID memberUuid) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PartyActionResult kick(UUID leaderUuid, UUID targetUuid) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PartyActionResult transferLeader(UUID leaderUuid, UUID newLeaderUuid) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PartyActionResult disband(UUID leaderUuid) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void addListener(PartyChangeListener listener) {
        }

        @Override
        public void removeListener(PartyChangeListener listener) {
        }
    }

    @BeforeEach
    void setUp() {
        coord = new CoordinateShareService(id -> Optional.empty());
        party = new FakePartyService();
        tracker = new PlayerVisibilityTracker(FuguMapConfig.defaults(), party, () -> coord);
        revocations = new ArrayList<>();
        tracker.setRevocationCallback((viewer, target, reason) ->
                revocations.add(viewer + "->" + target + ":" + reason));
    }

    private void setPlayers(FakePlayerState... states) {
        List<Player> players = new ArrayList<>();
        for (FakePlayerState s : states) {
            players.add(fakePlayer(s));
        }
        tracker.setPlayersSupplierForTesting(() -> players);
    }

    private PlayerVisibilityTracker.NavigationTarget playerNav(UUID target, String world) {
        return new PlayerVisibilityTracker.NavigationTarget("player", target, "T", world,
                999.0, 64.0, 999.0, true, 12345.0);
    }

    @Test
    void projectMatrixCoversPartyBypassInvisibleAndRestrictedWorld() {
        UUID viewer = uuid(1);
        UUID mate = uuid(2);
        UUID target = uuid(3);
        party.members.addAll(Set.of(viewer, mate, target));

        coord.setVisibility(target.toString(), CoordinateShareService.Visibility.PUBLIC);
        assertEquals(MapVisibilityEngine.DisplayLevel.FULL_DETAIL,
                tracker.project(uuid(9), target, "world", false, false).displayLevel());
        assertTrue(tracker.project(uuid(9), target, "world", false, false).allowNavigation());

        coord.setVisibility(target.toString(), CoordinateShareService.Visibility.APPROXIMATE);
        var approxOther = tracker.project(uuid(9), target, "world", false, false);
        assertEquals(MapVisibilityEngine.DisplayLevel.APPROXIMATE_CIRCLE, approxOther.displayLevel());
        assertFalse(approxOther.allowNavigation());
        assertFalse(approxOther.allowPov());
        // 同一パーティはバイパス。
        assertEquals(MapVisibilityEngine.DisplayLevel.FULL_DETAIL,
                tracker.project(mate, target, "world", false, false).displayLevel());
        // 本人は精細。
        assertEquals(MapVisibilityEngine.DisplayLevel.FULL_DETAIL,
                tracker.project(target, target, "world", false, false).displayLevel());

        coord.setVisibility(target.toString(), CoordinateShareService.Visibility.HIDDEN);
        assertEquals(MapVisibilityEngine.DisplayLevel.HIDDEN,
                tracker.project(uuid(9), target, "world", false, false).displayLevel());
        assertEquals(MapVisibilityEngine.DisplayLevel.FULL_DETAIL,
                tracker.project(mate, target, "world", false, false).displayLevel());

        // 透明化中はパーティでも不可視（本人のみ）。
        coord.setVisibility(target.toString(), CoordinateShareService.Visibility.PUBLIC);
        assertEquals(MapVisibilityEngine.DisplayLevel.HIDDEN,
                tracker.project(mate, target, "world", true, false).displayLevel());
        assertEquals(MapVisibilityEngine.DisplayLevel.FULL_DETAIL,
                tracker.project(target, target, "world", true, false).displayLevel());
        // 制限ワールドは本人もバッジのみ。
        assertEquals(MapVisibilityEngine.DisplayLevel.RESTRICTED_BADGE_ONLY,
                tracker.project(target, target, "fugu_raid", false, false).displayLevel());
    }

    @Test
    void snapshotApproximateSnapsCoordsAndHidesY() {
        UUID viewer = uuid(11);
        UUID target = uuid(12);
        FakePlayerState v = new FakePlayerState(viewer, "Viewer");
        v.x = 10.0;
        v.z = 20.0;
        FakePlayerState t = new FakePlayerState(target, "Target");
        t.x = 150.0;
        t.z = -60.0;
        setPlayers(v, t);
        coord.setVisibility(target.toString(), CoordinateShareService.Visibility.APPROXIMATE);

        var snapshot = tracker.snapshotVisiblePlayersFor(viewer);
        assertEquals(2, snapshot.size());
        var targetState = snapshot.stream()
                .filter(s -> s.playerUuid().equals(target)).findFirst().orElseThrow();
        assertEquals(MapVisibilityEngine.DisplayLevel.APPROXIMATE_CIRCLE, targetState.view().displayLevel());
        assertTrue(Double.isNaN(targetState.y()));
        assertTrue(Math.abs(targetState.x() - 150.0) <= 100.0, "x=" + targetState.x());
        assertTrue(Math.abs(targetState.z() - (-60.0)) <= 100.0, "z=" + targetState.z());
        var selfState = snapshot.stream()
                .filter(s -> s.playerUuid().equals(viewer)).findFirst().orElseThrow();
        assertEquals(MapVisibilityEngine.DisplayLevel.FULL_DETAIL, selfState.view().displayLevel());
        assertEquals(10.0, selfState.x());
        assertEquals(64.0, selfState.y());
    }

    @Test
    void invisibilityTriggerRevokesImmediately() {
        UUID viewer = uuid(21);
        UUID target = uuid(22);
        FakePlayerState v = new FakePlayerState(viewer, "Viewer");
        FakePlayerState t = new FakePlayerState(target, "Target");
        t.x = 30.0;
        setPlayers(v, t);
        tracker.project(viewer, target, "world", false, false);
        tracker.startNavigation(viewer, playerNav(target, "world"));

        var effect = new PotionEffect(PotionEffectType.INVISIBILITY, 200, 0);
        var event = new EntityPotionEffectEvent(fakePlayer(t), null, effect, null,
                EntityPotionEffectEvent.Cause.PLUGIN, EntityPotionEffectEvent.Action.ADDED, false);
        tracker.onEntityPotionEffect(event);

        assertTrue(tracker.currentNavigation(viewer).isEmpty());
        assertEquals(List.of(viewer + "->" + target + ":invisibility"), revocations);
    }

    @Test
    void spectatorTriggerRevokesImmediately() {
        UUID viewer = uuid(31);
        UUID target = uuid(32);
        FakePlayerState v = new FakePlayerState(viewer, "Viewer");
        FakePlayerState t = new FakePlayerState(target, "Target");
        t.x = 30.0;
        setPlayers(v, t);
        tracker.project(viewer, target, "world", false, false);
        tracker.startNavigation(viewer, playerNav(target, "world"));

        tracker.onGameModeChange(new PlayerGameModeChangeEvent(fakePlayer(t), GameMode.SPECTATOR,
                PlayerGameModeChangeEvent.Cause.PLUGIN, net.kyori.adventure.text.Component.empty()));

        assertTrue(tracker.currentNavigation(viewer).isEmpty());
        assertEquals(List.of(viewer + "->" + target + ":spectator"), revocations);
    }

    @Test
    void worldChangeToRestrictedWorldRevokesImmediately() {
        UUID viewer = uuid(41);
        UUID target = uuid(42);
        FakePlayerState v = new FakePlayerState(viewer, "Viewer");
        FakePlayerState t = new FakePlayerState(target, "Target");
        t.x = 30.0;
        setPlayers(v, t);
        tracker.project(viewer, target, "world", false, false);
        tracker.startNavigation(viewer, playerNav(target, "world"));

        t.world = "fugu_raid";
        tracker.onChangedWorld(new PlayerChangedWorldEvent(fakePlayer(t), fakeWorld("world")));

        assertTrue(tracker.currentNavigation(viewer).isEmpty());
        assertEquals(List.of(viewer + "->" + target + ":world_change"), revocations);
    }

    @Test
    void visibilityChangeRevokesNavigation() {
        UUID viewer = uuid(51);
        UUID target = uuid(52);
        FakePlayerState v = new FakePlayerState(viewer, "Viewer");
        FakePlayerState t = new FakePlayerState(target, "Target");
        t.x = 30.0;
        setPlayers(v, t);
        coord.setVisibility(target.toString(), CoordinateShareService.Visibility.PUBLIC);
        tracker.project(viewer, target, "world", false, false);
        tracker.startNavigation(viewer, playerNav(target, "world"));

        tracker.onVisibilityChanged(target, CoordinateShareService.Visibility.PUBLIC,
                CoordinateShareService.Visibility.APPROXIMATE);

        assertTrue(tracker.currentNavigation(viewer).isEmpty());
        assertEquals(List.of(viewer + "->" + target + ":visibility_changed"), revocations);
    }

    @Test
    void partyMembershipChangeRevokesFormerMate() {
        UUID viewer = uuid(61);
        UUID target = uuid(62);
        party.members.addAll(Set.of(viewer, target));
        FakePlayerState v = new FakePlayerState(viewer, "Viewer");
        FakePlayerState t = new FakePlayerState(target, "Target");
        t.x = 30.0;
        setPlayers(v, t);
        coord.setVisibility(target.toString(), CoordinateShareService.Visibility.PARTY);
        // パーティ内では PARTY 設定でも精細（バイパス）。
        assertEquals(MapVisibilityEngine.DisplayLevel.FULL_DETAIL,
                tracker.project(viewer, target, "world", false, false).displayLevel());
        tracker.startNavigation(viewer, playerNav(target, "world"));

        party.members.remove(viewer);
        tracker.onPartyMembershipChanged(party.partyId, Set.of(viewer, target));

        assertTrue(tracker.currentNavigation(viewer).isEmpty());
        assertTrue(revocations.contains(viewer + "->" + target + ":party_changed"),
                "revocations=" + revocations);
    }

    @Test
    void navigationArrivesWithinSixBlocksAndFollowsPlayer() {
        UUID viewer = uuid(71);
        UUID target = uuid(72);
        FakePlayerState v = new FakePlayerState(viewer, "Viewer");
        FakePlayerState t = new FakePlayerState(target, "Target");
        t.x = 3.0;
        setPlayers(v, t);
        tracker.startNavigation(viewer, playerNav(target, "world"));
        tracker.tickNavigation();
        assertTrue(tracker.currentNavigation(viewer).isEmpty(), "6m以内は到着完了");

        t.x = 20.0;
        tracker.startNavigation(viewer, playerNav(target, "world"));
        tracker.tickNavigation();
        var nav = tracker.currentNavigation(viewer).orElseThrow();
        assertTrue(nav.sameDimension());
        assertEquals(20.0, nav.distanceBlocks(), 0.001);
        assertEquals(20.0, nav.x(), 0.001);
    }

    @Test
    void navigationStopsDistanceAcrossDimensions() {
        UUID viewer = uuid(81);
        UUID target = uuid(82);
        FakePlayerState v = new FakePlayerState(viewer, "Viewer");
        FakePlayerState t = new FakePlayerState(target, "Target");
        t.world = "world_nether";
        t.x = 3.0;
        setPlayers(v, t);
        tracker.startNavigation(viewer, new PlayerVisibilityTracker.NavigationTarget(
                "player", target, "T", "world_nether", 3.0, 64.0, 0.0, true, 42.0));
        tracker.tickNavigation();
        var nav = tracker.currentNavigation(viewer).orElseThrow();
        assertFalse(nav.sameDimension());
        assertEquals(42.0, nav.distanceBlocks(), 0.001);
    }

    @Test
    void navigationPermissionLossDuringTickRevokes() {
        UUID viewer = uuid(91);
        UUID target = uuid(92);
        FakePlayerState v = new FakePlayerState(viewer, "Viewer");
        FakePlayerState t = new FakePlayerState(target, "Target");
        t.x = 30.0;
        setPlayers(v, t);
        coord.setVisibility(target.toString(), CoordinateShareService.Visibility.PUBLIC);
        tracker.startNavigation(viewer, playerNav(target, "world"));
        coord.setVisibility(target.toString(), CoordinateShareService.Visibility.HIDDEN);
        tracker.tickNavigation();
        assertTrue(tracker.currentNavigation(viewer).isEmpty());
        assertEquals(List.of(viewer + "->" + target + ":navigation_revoked"), revocations);
    }

    @Test
    void approximateSnapMatchesCoordServiceWithSameSaltAndRawWorld() {
        UUID viewer = uuid(101);
        UUID target = uuid(102);
        FakePlayerState v = new FakePlayerState(viewer, "Viewer");
        FakePlayerState t = new FakePlayerState(target, "Target");
        t.x = 150.0;
        t.z = -60.0;
        t.world = "world";
        setPlayers(v, t);
        // 表示名 Overworld / 生ワールド名 world の位置源を持つ共有サービスを両者で共有する。
        CoordinateShareService shared = new CoordinateShareService(id -> Optional.of(
                new CoordinateShareService.ServerCoordinates(
                        "Overworld", 150.0, 64.0, -60.0, "world")));
        shared.setVisibility(target.toString(), CoordinateShareService.Visibility.APPROXIMATE);
        PlayerVisibilityTracker sharedTracker =
                new PlayerVisibilityTracker(FuguMapConfig.defaults(), party, () -> shared);
        List<Player> sharedPlayers = List.of(fakePlayer(v), fakePlayer(t));
        sharedTracker.setPlayersSupplierForTesting(() -> sharedPlayers);
        var tab = shared.tabCoordinates(target.toString()).orElseThrow();
        assertEquals("Overworld", tab.worldName());
        assertEquals("world", tab.rawWorldName());

        var targetState = sharedTracker.snapshotVisiblePlayersFor(viewer).stream()
                .filter(s -> s.playerUuid().equals(target)).findFirst().orElseThrow();
        assertEquals(MapVisibilityEngine.DisplayLevel.APPROXIMATE_CIRCLE,
                targetState.view().displayLevel());
        assertEquals(tab.x(), targetState.x(), 0.0);
        assertEquals(tab.z(), targetState.z(), 0.0);
        assertTrue(Double.isNaN(tab.y()));
        assertTrue(Double.isNaN(targetState.y()));
    }

    @Test
    void webOnlyViewerIsRevokedOnVisibilityAndInvisibilityTriggers() {
        UUID viewer = uuid(111);
        UUID webViewer = uuid(112);
        UUID target = uuid(113);
        FakePlayerState v = new FakePlayerState(viewer, "Viewer");
        FakePlayerState t = new FakePlayerState(target, "Target");
        t.x = 30.0;
        setPlayers(v, t);
        tracker.setExtraViewerUuidsSupplier(() -> Set.of(webViewer));
        tracker.startNavigation(viewer, playerNav(target, "world"));

        tracker.onVisibilityChanged(target, CoordinateShareService.Visibility.PUBLIC,
                CoordinateShareService.Visibility.HIDDEN);
        assertTrue(revocations.contains(webViewer + "->" + target + ":visibility_changed"),
                "revocations=" + revocations);

        revocations.clear();
        // 可視性を公開へ戻して投影記録を精細側へリセットする。
        tracker.onVisibilityChanged(target, CoordinateShareService.Visibility.HIDDEN,
                CoordinateShareService.Visibility.PUBLIC);
        revocations.clear();
        tracker.startNavigation(viewer, playerNav(target, "world"));
        var effect = new PotionEffect(PotionEffectType.INVISIBILITY, 200, 0);
        tracker.onEntityPotionEffect(new EntityPotionEffectEvent(fakePlayer(t), null, effect, null,
                EntityPotionEffectEvent.Cause.PLUGIN, EntityPotionEffectEvent.Action.ADDED, false));
        assertTrue(revocations.contains(webViewer + "->" + target + ":invisibility"),
                "revocations=" + revocations);
    }

    @Test
    void revocationFiresBeforeFirstProjection() {
        UUID viewer = uuid(121);
        UUID target = uuid(122);
        FakePlayerState v = new FakePlayerState(viewer, "Viewer");
        FakePlayerState t = new FakePlayerState(target, "Target");
        t.x = 30.0;
        setPlayers(v, t);
        // project() を一度も呼ばずにスペクテイター切替が発生しても剥奪が発火する。
        tracker.onGameModeChange(new PlayerGameModeChangeEvent(fakePlayer(t), GameMode.SPECTATOR,
                PlayerGameModeChangeEvent.Cause.PLUGIN, net.kyori.adventure.text.Component.empty()));
        assertTrue(revocations.contains(viewer + "->" + target + ":spectator"),
                "revocations=" + revocations);
    }

    @Test
    void navigationEndsWhenTargetGoesOffline() {
        UUID viewer = uuid(131);
        UUID target = uuid(132);
        FakePlayerState v = new FakePlayerState(viewer, "Viewer");
        FakePlayerState t = new FakePlayerState(target, "Target");
        t.x = 30.0;
        setPlayers(v, t);
        tracker.startNavigation(viewer, playerNav(target, "world"));
        setPlayers(v);
        tracker.tickNavigation();
        assertTrue(tracker.currentNavigation(viewer).isEmpty());
        assertEquals(List.of(viewer + "->" + target + ":target_offline"), revocations);
    }

    @Test
    @SuppressWarnings("deprecation")
    void playerQuitEndsNavigationsTargetingThem() {
        UUID viewer = uuid(135);
        UUID target = uuid(136);
        FakePlayerState v = new FakePlayerState(viewer, "Viewer");
        FakePlayerState t = new FakePlayerState(target, "Target");
        t.x = 30.0;
        setPlayers(v, t);
        tracker.startNavigation(viewer, playerNav(target, "world"));
        tracker.onPlayerQuit(new org.bukkit.event.player.PlayerQuitEvent(fakePlayer(t), "bye"));
        assertTrue(tracker.currentNavigation(viewer).isEmpty());
        assertEquals(List.of(viewer + "->" + target + ":target_offline"), revocations);
    }

    @Test
    void authoritativeSnapshotZeroesRestrictedWorldCoords() {
        UUID overworld = uuid(141);
        UUID restricted = uuid(142);
        FakePlayerState a = new FakePlayerState(overworld, "A");
        a.x = 10.0;
        a.z = 20.0;
        FakePlayerState b = new FakePlayerState(restricted, "B");
        b.world = "fugu_raid";
        b.x = 5.0;
        b.z = 5.0;
        setPlayers(a, b);

        var states = tracker.snapshotAuthoritativeActors();
        assertEquals(2, states.size());
        var aState = states.stream().filter(s -> s.playerUuid().equals(overworld))
                .findFirst().orElseThrow();
        assertTrue(aState.mappedWorld());
        assertEquals("world", aState.rawWorldName());
        assertEquals(10.0, aState.x(), 0.0);
        var bState = tracker.authoritativeStateOf(restricted).orElseThrow();
        assertFalse(bState.mappedWorld());
        assertEquals("fugu_raid", bState.rawWorldName());
        assertEquals(0.0, bState.x(), 0.0);
        assertEquals(0.0, bState.y(), 0.0);
        assertEquals(0.0, bState.z(), 0.0);
        assertEquals(0f, bState.yaw(), 0.0);
        assertEquals(0f, bState.pitch(), 0.0);
    }

    private static dev.fugu.api.map.JukeboxMapSnapshotSpi.JukeboxSessionSnapshot jukeboxSession(
            dev.fugu.api.map.JukeboxMapSnapshotSpi.JukeboxMode mode, UUID owner, String world) {
        return new dev.fugu.api.map.JukeboxMapSnapshotSpi.JukeboxSessionSnapshot(
                "s1", mode, owner, "Owner", world, 1.0, 64.0, 1.0, 16.0,
                "曲", "歌手", "", "", 0L, 1000L, false, new byte[8]);
    }

    @Test
    void canViewJukeboxSessionRespectsWorldAndBackpackVisibility() {
        UUID viewer = uuid(151);
        UUID owner = uuid(152);
        FakePlayerState v = new FakePlayerState(viewer, "Viewer");
        FakePlayerState o = new FakePlayerState(owner, "Owner");
        setPlayers(v, o);

        var backpack = jukeboxSession(
                dev.fugu.api.map.JukeboxMapSnapshotSpi.JukeboxMode.BACKPACK, owner, "world");
        assertTrue(tracker.canViewJukeboxSession(viewer, backpack));
        coord.setVisibility(owner.toString(), CoordinateShareService.Visibility.HIDDEN);
        assertFalse(tracker.canViewJukeboxSession(viewer, backpack));
        assertFalse(tracker.canViewJukeboxSession(viewer, jukeboxSession(
                dev.fugu.api.map.JukeboxMapSnapshotSpi.JukeboxMode.BACKPACK, owner, "fugu_raid")));

        var placed = jukeboxSession(
                dev.fugu.api.map.JukeboxMapSnapshotSpi.JukeboxMode.PLACED, owner, "world");
        assertTrue(tracker.canViewJukeboxSession(viewer, placed));
        assertFalse(tracker.canViewJukeboxSession(viewer, jukeboxSession(
                dev.fugu.api.map.JukeboxMapSnapshotSpi.JukeboxMode.PLACED, owner, "fugu_raid")));
    }

    @Test
    void attachCoordinateShareServiceSingleRegistrationAndSwitch() {
        UUID viewer = uuid(161);
        UUID target = uuid(162);
        FakePlayerState v = new FakePlayerState(viewer, "Viewer");
        FakePlayerState t = new FakePlayerState(target, "Target");
        t.x = 30.0;
        setPlayers(v, t);
        CoordinateShareService coord1 = new CoordinateShareService(id -> Optional.empty());
        CoordinateShareService coord2 = new CoordinateShareService(id -> Optional.empty());

        tracker.attachCoordinateShareService(coord1);
        tracker.attachCoordinateShareService(coord1);
        tracker.project(viewer, target, "world", false, false);
        coord1.setVisibility(target.toString(), CoordinateShareService.Visibility.APPROXIMATE);
        assertEquals(1, revocations.size());

        // 別サービスへ切り替え後は旧サービスの変更で発火しない。
        revocations.clear();
        tracker.project(viewer, target, "world", false, false);
        tracker.attachCoordinateShareService(coord2);
        coord1.setVisibility(target.toString(), CoordinateShareService.Visibility.HIDDEN);
        assertTrue(revocations.isEmpty(), "revocations=" + revocations);
        coord2.setVisibility(target.toString(), CoordinateShareService.Visibility.APPROXIMATE);
        assertEquals(1, revocations.size());
        tracker.detachCoordinateShareService();
    }

    @Test
    void revocationReportsNavCancelledOnlyForActiveNavigator() {
        UUID navViewer = uuid(171);
        UUID passiveViewer = uuid(172);
        UUID target = uuid(173);
        FakePlayerState nv = new FakePlayerState(navViewer, "Nav");
        FakePlayerState pv = new FakePlayerState(passiveViewer, "Passive");
        FakePlayerState t = new FakePlayerState(target, "Target");
        t.x = 30.0;
        setPlayers(nv, pv, t);
        List<String> navFlags = new ArrayList<>();
        tracker.setRevocationCallback(new PlayerVisibilityTracker.RevocationCallback() {
            @Override
            public void onPovOrNavRevoked(UUID viewerUuid, UUID targetUuid, String reason) {
                navFlags.add(viewerUuid + ":3arg");
            }

            @Override
            public void onPovOrNavRevoked(UUID viewerUuid, UUID targetUuid, String reason,
                    boolean navCancelled) {
                navFlags.add(viewerUuid + ":" + navCancelled);
            }
        });
        tracker.startNavigation(navViewer, playerNav(target, "world"));

        tracker.onVisibilityChanged(target, CoordinateShareService.Visibility.PUBLIC,
                CoordinateShareService.Visibility.HIDDEN);

        assertTrue(tracker.currentNavigation(navViewer).isEmpty());
        assertTrue(navFlags.contains(navViewer + ":true"), "navFlags=" + navFlags);
        assertTrue(navFlags.contains(passiveViewer + ":false"), "navFlags=" + navFlags);
    }

    @Test
    void staticNavigationKeepsTrackingPinDistance() {
        UUID viewer = uuid(95);
        FakePlayerState v = new FakePlayerState(viewer, "Viewer");
        setPlayers(v);
        tracker.startNavigation(viewer, new PlayerVisibilityTracker.NavigationTarget(
                "pin", uuid(96), "拠点", "world", 100.0, 64.0, 0.0, true, 999.0));
        tracker.tickNavigation();
        var nav = tracker.currentNavigation(viewer).orElseThrow();
        assertEquals(100.0, nav.distanceBlocks(), 0.001);
        assertTrue(PlayerVisibilityTracker.isArrived(6.0));
        assertFalse(PlayerVisibilityTracker.isArrived(6.1));
    }

    @Test
    void authoritativeSnapshotExtractsPoseFlagsInMappedWorldAndZeroesInRestrictedWorld() {
        UUID mappedId = uuid(181);
        UUID restrictedId = uuid(182);
        FakePlayerState mapped = new FakePlayerState(mappedId, "Runner");
        mapped.sneaking = true;
        mapped.sprinting = true;
        mapped.swimming = true;
        mapped.gliding = true;
        mapped.insideVehicle = true;
        FakePlayerState restricted = new FakePlayerState(restrictedId, "Raider");
        restricted.world = "fugu_raid";
        restricted.sneaking = true;
        restricted.sprinting = true;
        restricted.swimming = true;
        restricted.gliding = true;
        restricted.insideVehicle = true;
        setPlayers(mapped, restricted);

        int expectedAll = MapActorDeltaCodec.FLAG_SNEAKING
                | MapActorDeltaCodec.FLAG_DASHING
                | MapActorDeltaCodec.FLAG_SWIMMING
                | MapActorDeltaCodec.FLAG_FALL_FLYING
                | MapActorDeltaCodec.FLAG_RIDING;
        assertEquals(0x1F, expectedAll);

        var mappedState = tracker.authoritativeStateOf(mappedId).orElseThrow();
        assertTrue(mappedState.mappedWorld());
        assertEquals(expectedAll, mappedState.poseFlags());

        var restrictedState = tracker.authoritativeStateOf(restrictedId).orElseThrow();
        assertFalse(restrictedState.mappedWorld());
        assertEquals(0, restrictedState.poseFlags());

        var compat = new PlayerVisibilityTracker.AuthoritativeActorState(
                mappedId, "Compat", "world", true, 1.0, 2.0, 3.0, 0f, 0f,
                MapVisibilityEngine.VisibilitySetting.PUBLIC, false, false);
        assertEquals(0, compat.poseFlags());
    }
}
