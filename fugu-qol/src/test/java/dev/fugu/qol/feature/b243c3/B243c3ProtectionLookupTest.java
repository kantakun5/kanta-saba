package dev.fugu.qol.feature.b243c3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.plaza.PlazaAvailabilitySpi;
import dev.fugu.api.qol.ActionGuardDecision;
import dev.fugu.api.qol.ActionKind;
import dev.fugu.api.qol.BlockOwnershipQueryResult;
import dev.fugu.api.qol.OwnershipKind;
import dev.fugu.api.qol.PlayerActionGuardSpi;
import dev.fugu.api.qol.ProtectedBlockQuerySpi;
import dev.fugu.api.qol.RespawnContext;
import dev.fugu.api.qol.RespawnRightDecision;
import dev.fugu.api.qol.RetaliationExposure;
import dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup.PlazaOwnershipState;
import dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup.Verdict;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.type.WallSign;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.junit.jupiter.api.Test;

/** Common protected-area lookup: arena priority, guard priority, hard/soft blocking, SPI aggregation. */
class B243c3ProtectionLookupTest {

    // ---------- fakes ----------

    static B243c3ProtectionLookup lookupReturning(Verdict verdict) {
        return new B243c3ProtectionLookup(
                new B243c3ProtectionLookup.SpiBackend() {
                    @Override
                    public boolean actionRestricted(UUID playerId, UUID worldId) {
                        return false;
                    }

                    @Override
                    public Verdict blockVerdict(
                            UUID worldId, int x, int y, int z, org.bukkit.block.Block block, UUID actorId,
                            boolean signShopAdmin) {
                        return verdict;
                    }
                },
                () -> null);
    }

    static B243c3ProtectionLookup lookupWithOwnedPlazaWorlds(Set<UUID> ownedWorlds, Verdict verdict) {
        Set<UUID> owned = ownedWorlds == null ? Set.of() : Set.copyOf(ownedWorlds);
        return new B243c3ProtectionLookup(
                new B243c3ProtectionLookup.SpiBackend() {
                    @Override
                    public boolean actionRestricted(UUID playerId, UUID worldId) {
                        return false;
                    }

                    @Override
                    public Verdict blockVerdict(
                            UUID worldId, int x, int y, int z, org.bukkit.block.Block block, UUID actorId,
                            boolean signShopAdmin) {
                        return verdict;
                    }

                    @Override
                    public boolean isOwnedPlazaWorld(UUID worldId) {
                        return worldId != null && owned.contains(worldId);
                    }
                },
                () -> null);
    }

    static Player fakePlayer(UUID id, boolean op, Location location) {
        return (Player) Proxy.newProxyInstance(
                B243c3ProtectionLookupTest.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "isOp" -> op;
                    case "getLocation" -> location;
                    case "getWorld" -> location == null ? null : location.getWorld();
                    case "hasPermission" -> false;
                    case "isSneaking" -> false;
                    default -> defaultValue(method.getReturnType());
                });
    }

    static World fakeWorld(String name, UUID id) {
        return (World) Proxy.newProxyInstance(
                B243c3ProtectionLookupTest.class.getClassLoader(),
                new Class<?>[] {World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "getUID" -> id;
                    case "getBlockAt" -> null;
                    default -> defaultValue(method.getReturnType());
                });
    }

    static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }

    static final class FakeBlockSpi implements ProtectedBlockQuerySpi {
        private final boolean ready;
        private final boolean disabled;
        private final BlockOwnershipQueryResult result;
        private final boolean throwOnQuery;

        FakeBlockSpi(boolean ready, boolean disabled, BlockOwnershipQueryResult result) {
            this(ready, disabled, result, false);
        }

        FakeBlockSpi(boolean ready, boolean disabled, BlockOwnershipQueryResult result, boolean throwOnQuery) {
            this.ready = ready;
            this.disabled = disabled;
            this.result = result;
            this.throwOnQuery = throwOnQuery;
        }

        static FakeBlockSpi unowned() {
            return new FakeBlockSpi(true, false, BlockOwnershipQueryResult.provenUnowned());
        }

        static FakeBlockSpi owned(String owner) {
            return new FakeBlockSpi(true, false, BlockOwnershipQueryResult.owned(owner));
        }

        @Override
        public String providerId() {
            return "fake-block";
        }

        @Override
        public String pluginName() {
            return "FakeBlock";
        }

        @Override
        public long registrationGeneration() {
            return 1L;
        }

        @Override
        public long loadGeneration() {
            return 1L;
        }

        @Override
        public boolean isReady() {
            return ready;
        }

        @Override
        public boolean isExplicitlyDisabled() {
            return disabled;
        }

        @Override
        public BlockOwnershipQueryResult queryBlock(UUID worldId, int x, int y, int z) {
            if (throwOnQuery) {
                throw new IllegalStateException("boom");
            }
            return result;
        }

        @Override
        public BlockOwnershipQueryResult queryEntity(UUID worldId, UUID entityId) {
            return result;
        }
    }

    static final class FakeGuardSpi implements PlayerActionGuardSpi {
        private final boolean ready;
        private final boolean disabled;
        private final ActionGuardDecision decision;
        private final boolean nullDecision;

        FakeGuardSpi(boolean ready, boolean disabled, ActionGuardDecision decision) {
            this(ready, disabled, decision, false);
        }

        FakeGuardSpi(boolean ready, boolean disabled, ActionGuardDecision decision, boolean nullDecision) {
            this.ready = ready;
            this.disabled = disabled;
            this.decision = decision;
            this.nullDecision = nullDecision;
        }

        @Override
        public String providerId() {
            return "fake-guard";
        }

        @Override
        public String pluginName() {
            return "FakeGuard";
        }

        @Override
        public long registrationGeneration() {
            return 1L;
        }

        @Override
        public long loadGeneration() {
            return 1L;
        }

        @Override
        public boolean isReady() {
            return ready;
        }

        @Override
        public boolean isExplicitlyDisabled() {
            return disabled;
        }

        @Override
        public ActionGuardDecision evaluateAction(UUID playerId, ActionKind actionKind, UUID worldId) {
            return nullDecision ? null : decision;
        }

        @Override
        public RespawnRightDecision evaluateRespawnRight(UUID playerId, RespawnContext context) {
            return RespawnRightDecision.NOT_OVERRIDDEN;
        }

        @Override
        public RetaliationExposure inspectDamageRetaliation(UUID entityOrPlayerId) {
            return RetaliationExposure.NONE;
        }
    }

    /** Mutable plaza backend seam: owned result / throwing can be flipped mid-test (SPI stop). */
    static final class MutablePlazaBackend implements B243c3ProtectionLookup.SpiBackend {
        UUID ownedUid;
        boolean ownedResult = true;
        boolean throwing;

        @Override
        public boolean actionRestricted(UUID playerId, UUID worldId) {
            return false;
        }

        @Override
        public Verdict blockVerdict(
                UUID worldId, int x, int y, int z, org.bukkit.block.Block block, UUID actorId,
                boolean signShopAdmin) {
            return Verdict.UNOWNED;
        }

        @Override
        public boolean isOwnedPlazaWorld(UUID worldId) {
            if (throwing) {
                throw new IllegalStateException("plaza spi stopped");
            }
            return ownedResult && ownedUid != null && ownedUid.equals(worldId);
        }
    }

    /** Fake {@link PlazaAvailabilitySpi} for {@code evaluatePlazaProviders} unit tests. */
    static final class FakePlazaSpi implements PlazaAvailabilitySpi {
        private final boolean owned;
        private final boolean throwing;

        FakePlazaSpi(boolean owned, boolean throwing) {
            this.owned = owned;
            this.throwing = throwing;
        }

        @Override
        public boolean isPlazaAvailable() {
            return owned && !throwing;
        }

        @Override
        public boolean isPlazaAvailableFor(UUID playerId) {
            return false;
        }

        @Override
        public boolean isOwnedPlazaWorld(UUID worldUid) {
            if (throwing) {
                throw new IllegalStateException("plaza spi boom");
            }
            return owned;
        }
    }

    // ---------- fake WorldGuard 7 classes (real 3-arg varargs testBuild signature) ----------

    static final class FakeWeLocation {
        final Location bukkit;

        FakeWeLocation(Location bukkit) {
            this.bukkit = bukkit;
        }
    }

    static final class FakeLocalPlayer {
        final UUID id;

        FakeLocalPlayer(UUID id) {
            this.id = id;
        }
    }

    static final class FakeStateFlag {}

    static final class FakeBukkitAdapter {
        public static FakeWeLocation adapt(Location location) {
            return new FakeWeLocation(location);
        }
    }

    /** Real WG7 shape: testBuild(weLocation, localPlayer, StateFlag...). */
    static final class FakeRegionQueryAllow {
        int calls;
        FakeWeLocation seenLocation;
        FakeLocalPlayer seenPlayer;
        int seenFlags = -1;

        public boolean testBuild(FakeWeLocation loc, FakeLocalPlayer player, FakeStateFlag... flags) {
            calls++;
            seenLocation = loc;
            seenPlayer = player;
            seenFlags = flags == null ? -1 : flags.length;
            return true;
        }
    }

    static final class FakeRegionQueryDeny {
        public boolean testBuild(FakeWeLocation loc, FakeLocalPlayer player, FakeStateFlag... flags) {
            return false;
        }
    }

    /** Legacy fake shape kept for the 2-arg fallback: testBuild(bukkitLocation, wrapped). */
    static final class FakeLegacyRegionQuery {
        public boolean testBuild(Location loc, FakeLocalPlayer player) {
            return loc != null && player != null;
        }
    }

    private static Plugin fakePlugin(String name, boolean enabled) {
        return (Plugin) Proxy.newProxyInstance(
                B243c3ProtectionLookupTest.class.getClassLoader(),
                new Class<?>[] {Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "isEnabled" -> enabled;
                    default -> defaultValue(method.getReturnType());
                });
    }

    // ---------- arena / blocking matrix ----------

    @Test
    void arenaWorldNamesAreCaseInsensitive() {
        assertTrue(B243c3ProtectionLookup.isArenaWorldName("fugu_raid"));
        assertTrue(B243c3ProtectionLookup.isArenaWorldName("FUGU_RAID"));
        assertTrue(B243c3ProtectionLookup.isArenaWorldName("Fugu_Hunt_Arena"));
        assertFalse(B243c3ProtectionLookup.isArenaWorldName("fugu_raid_2"));
        assertFalse(B243c3ProtectionLookup.isArenaWorldName("world"));
        assertFalse(B243c3ProtectionLookup.isArenaWorldName(null));
    }

    @Test
    void hardVerdictsBlockEveryoneSoftVerdictsRespectOpBypass() {
        // Hard: arena / action restriction block OP and non-OP regardless of the soft flag.
        assertTrue(B243c3ProtectionLookup.blocks(Verdict.PROTECTED_ARENA_WORLD, true, false));
        assertTrue(B243c3ProtectionLookup.blocks(Verdict.PROTECTED_ARENA_WORLD, false, true));
        assertTrue(B243c3ProtectionLookup.blocks(Verdict.ACTION_RESTRICTED, true, false));
        // Soft: blocked for non-OP; OP bypasses only when softBlocksOp is false (Silk-style).
        assertTrue(B243c3ProtectionLookup.blocks(Verdict.UNKNOWN, false, false));
        assertFalse(B243c3ProtectionLookup.blocks(Verdict.UNKNOWN, true, false));
        assertTrue(B243c3ProtectionLookup.blocks(Verdict.UNKNOWN, true, true));
        assertTrue(B243c3ProtectionLookup.blocks(Verdict.OWNED_BY_OTHER, false, false));
        assertFalse(B243c3ProtectionLookup.blocks(Verdict.OWNED_BY_OTHER, true, false));
        assertTrue(B243c3ProtectionLookup.blocks(Verdict.OWNED_BY_SYSTEM, false, false));
        // Self / unowned never block; null fails closed.
        assertFalse(B243c3ProtectionLookup.blocks(Verdict.OWNED_BY_SELF, false, true));
        assertFalse(B243c3ProtectionLookup.blocks(Verdict.UNOWNED, false, true));
        assertTrue(B243c3ProtectionLookup.blocks(null, true, false));
    }

    // ---------- classify priority ----------

    @Test
    void arenaWorldWinsOverBackendAndGuard() {
        B243c3ProtectionLookup lookup = lookupReturning(Verdict.UNOWNED);
        UUID worldId = UUID.randomUUID();
        Player player = fakePlayer(UUID.randomUUID(), false, null);
        assertEquals(
                Verdict.PROTECTED_ARENA_WORLD,
                lookup.classifyBlock("fugu_hunt_arena", worldId, 0, 64, 0, null, player));
        assertEquals(
                Verdict.PROTECTED_ARENA_WORLD,
                lookup.classifyBlock("FUGU_RAID", worldId, 0, 64, 0, null, null));
    }

    @Test
    void unownedFuguHubNameAloneIsNotProtected() {
        UUID unownedId = UUID.randomUUID();
        B243c3ProtectionLookup lookup = lookupWithOwnedPlazaWorlds(Set.of(), Verdict.UNOWNED);
        assertFalse(B243c3ProtectionLookup.isArenaWorldName("fugu_hub"));
        assertFalse(lookup.isProtectedDedicatedWorld("fugu_hub", unownedId));
        assertFalse(lookup.isProtectedDedicatedWorld(fakeWorld("fugu_hub", unownedId)));
        assertFalse(lookup.isProtectedDedicatedWorld("fugu_hub", null));
        assertFalse(lookup.isProtectedDedicatedWorld((World) null));
        assertEquals(
                Verdict.UNOWNED,
                lookup.classifyBlock("fugu_hub", unownedId, 0, 64, 0, null, null));
        // Even the default backend (no owned-plaza override) must not protect by name alone.
        assertEquals(
                Verdict.UNOWNED,
                lookupReturning(Verdict.UNOWNED).classifyBlock("fugu_hub", unownedId, 0, 64, 0, null, null));
    }

    @Test
    void ownedPlazaWorldUidIsProtectedDedicatedWorld() {
        UUID ownedId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();
        B243c3ProtectionLookup lookup =
                lookupWithOwnedPlazaWorlds(Set.of(ownedId), Verdict.UNOWNED);
        assertTrue(lookup.isProtectedDedicatedWorld("fugu_hub", ownedId));
        assertTrue(lookup.isProtectedDedicatedWorld(fakeWorld("fugu_hub", ownedId)));
        assertEquals(
                Verdict.PROTECTED_ARENA_WORLD,
                lookup.classifyBlock("fugu_hub", ownedId, 0, 64, 0, null, null));
        assertEquals(
                Verdict.PROTECTED_ARENA_WORLD,
                lookup.classifyLocation(new Location(fakeWorld("fugu_hub", ownedId), 1, 64, 2), null));
        // Same name with a different (unowned) UID stays unprotected: ownership is UID-based.
        assertFalse(lookup.isProtectedDedicatedWorld("fugu_hub", otherId));
        assertEquals(
                Verdict.UNOWNED,
                lookup.classifyBlock("fugu_hub", otherId, 0, 64, 0, null, null));
        // Named arenas stay protected regardless of plaza ownership.
        B243c3ProtectionLookup unownedOnly = lookupWithOwnedPlazaWorlds(Set.of(), Verdict.UNOWNED);
        assertTrue(unownedOnly.isProtectedDedicatedWorld("fugu_raid", otherId));
        assertTrue(unownedOnly.isProtectedDedicatedWorld(fakeWorld("fugu_hunt_arena", otherId)));
    }

    @Test
    void ownedPlazaLookupFailureFallsBackSafelyWithoutLeaking() {
        UUID worldId = UUID.randomUUID();
        B243c3ProtectionLookup linkageThrowing = new B243c3ProtectionLookup(
                new B243c3ProtectionLookup.SpiBackend() {
                    @Override
                    public boolean actionRestricted(UUID playerId, UUID wId) {
                        return false;
                    }

                    @Override
                    public Verdict blockVerdict(
                            UUID wId, int x, int y, int z, org.bukkit.block.Block block, UUID actorId,
                            boolean admin) {
                        return Verdict.UNOWNED;
                    }

                    @Override
                    public boolean isOwnedPlazaWorld(UUID wId) {
                        throw new LinkageError("plaza spi missing");
                    }
                },
                () -> null);
        assertFalse(linkageThrowing.isProtectedDedicatedWorld("fugu_hub", worldId));
        assertFalse(linkageThrowing.isProtectedDedicatedWorld(fakeWorld("fugu_hub", worldId)));
        // SPI failure is UNKNOWN (fail-closed), never collapsed to UNOWNED.
        assertEquals(
                Verdict.UNKNOWN,
                linkageThrowing.classifyBlock("fugu_hub", worldId, 0, 64, 0, null, null));
        assertTrue(linkageThrowing.isProtectedDedicatedWorld("fugu_raid", worldId));
        assertEquals(
                Verdict.PROTECTED_ARENA_WORLD,
                linkageThrowing.classifyBlock("fugu_raid", worldId, 0, 64, 0, null, null));
        assertEquals(
                Verdict.PROTECTED_ARENA_WORLD,
                linkageThrowing.classifyBlock("fugu_hunt_arena", worldId, 0, 64, 0, null, null));

        B243c3ProtectionLookup runtimeThrowing = new B243c3ProtectionLookup(
                new B243c3ProtectionLookup.SpiBackend() {
                    @Override
                    public boolean actionRestricted(UUID playerId, UUID wId) {
                        return false;
                    }

                    @Override
                    public Verdict blockVerdict(
                            UUID wId, int x, int y, int z, org.bukkit.block.Block block, UUID actorId,
                            boolean admin) {
                        return Verdict.UNOWNED;
                    }

                    @Override
                    public boolean isOwnedPlazaWorld(UUID wId) {
                        throw new IllegalStateException("plaza backend boom");
                    }
                },
                () -> null);
        assertFalse(runtimeThrowing.isProtectedDedicatedWorld("fugu_hub", worldId));
        assertFalse(runtimeThrowing.isProtectedDedicatedWorld(fakeWorld("fugu_hub", worldId)));
        assertEquals(
                Verdict.UNKNOWN,
                runtimeThrowing.classifyBlock("fugu_hub", worldId, 0, 64, 0, null, null));
        assertTrue(runtimeThrowing.isProtectedDedicatedWorld("fugu_hunt_arena", worldId));
        assertEquals(
                Verdict.PROTECTED_ARENA_WORLD,
                runtimeThrowing.classifyBlock("fugu_raid", worldId, 0, 64, 0, null, null));
        assertEquals(
                Verdict.PROTECTED_ARENA_WORLD,
                runtimeThrowing.classifyBlock("fugu_hunt_arena", worldId, 0, 64, 0, null, null));
    }

    @Test
    void ownedPlazaUidStaysProtectedWhenSpiStopsOrThrows() {
        UUID ownedUid = UUID.randomUUID();
        UUID otherUid = UUID.randomUUID();
        MutablePlazaBackend backend = new MutablePlazaBackend();
        backend.ownedUid = ownedUid;
        B243c3ProtectionLookup lookup = new B243c3ProtectionLookup(backend, () -> null);

        // Proven OWNED once: protected, latched for this lookup generation.
        assertTrue(lookup.isProtectedDedicatedWorld("fugu_hub", ownedUid));
        assertEquals(
                Verdict.PROTECTED_ARENA_WORLD,
                lookup.classifyBlock("fugu_hub", ownedUid, 0, 64, 0, null, null));
        assertFalse(lookup.isProtectedDedicatedWorld("fugu_hub", otherUid));
        assertEquals(
                Verdict.UNOWNED,
                lookup.classifyBlock("fugu_hub", otherUid, 0, 64, 0, null, null));

        // SPI stops answering owned (shutdown equivalent): the latch keeps protection.
        backend.ownedResult = false;
        assertTrue(lookup.isProtectedDedicatedWorld("fugu_hub", ownedUid));
        assertEquals(
                Verdict.PROTECTED_ARENA_WORLD,
                lookup.classifyBlock("fugu_hub", ownedUid, 0, 64, 0, null, null));
        assertFalse(lookup.isProtectedDedicatedWorld("fugu_hub", otherUid));
        assertEquals(
                Verdict.UNOWNED,
                lookup.classifyBlock("fugu_hub", otherUid, 0, 64, 0, null, null));

        // SPI throws (UNKNOWN): latched UID stays protected, never-owned UID is UNKNOWN.
        backend.throwing = true;
        assertTrue(lookup.isProtectedDedicatedWorld("fugu_hub", ownedUid));
        assertEquals(
                Verdict.PROTECTED_ARENA_WORLD,
                lookup.classifyBlock("fugu_hub", ownedUid, 0, 64, 0, null, null));
        assertFalse(lookup.isProtectedDedicatedWorld("fugu_hub", otherUid));
        assertEquals(
                Verdict.UNKNOWN,
                lookup.classifyBlock("fugu_hub", otherUid, 0, 64, 0, null, null));
    }

    @Test
    void evaluatePlazaProvidersPureRules() {
        UUID worldId = UUID.randomUUID();
        // 0 providers / null list / null world: normal UNOWNED (SPI absent or plaza disabled).
        assertEquals(
                PlazaOwnershipState.UNOWNED,
                B243c3SpiBridgeHelper.evaluatePlazaProviders(List.of(), worldId));
        assertEquals(
                PlazaOwnershipState.UNOWNED,
                B243c3SpiBridgeHelper.evaluatePlazaProviders(null, worldId));
        assertEquals(
                PlazaOwnershipState.UNOWNED,
                B243c3SpiBridgeHelper.evaluatePlazaProviders(
                        List.of(new FakePlazaSpi(true, false)), null));
        // Single provider: true = OWNED, false = UNOWNED, throwing = UNKNOWN.
        assertEquals(
                PlazaOwnershipState.OWNED,
                B243c3SpiBridgeHelper.evaluatePlazaProviders(
                        List.of(new FakePlazaSpi(true, false)), worldId));
        assertEquals(
                PlazaOwnershipState.UNOWNED,
                B243c3SpiBridgeHelper.evaluatePlazaProviders(
                        List.of(new FakePlazaSpi(false, false)), worldId));
        assertEquals(
                PlazaOwnershipState.UNKNOWN,
                B243c3SpiBridgeHelper.evaluatePlazaProviders(
                        List.of(new FakePlazaSpi(true, true)), worldId));
        // Competing registrations: never trust any single answer.
        assertEquals(
                PlazaOwnershipState.UNKNOWN,
                B243c3SpiBridgeHelper.evaluatePlazaProviders(
                        List.of(new FakePlazaSpi(true, false), new FakePlazaSpi(false, false)), worldId));
        assertEquals(
                PlazaOwnershipState.UNKNOWN,
                B243c3SpiBridgeHelper.evaluatePlazaProviders(
                        List.of(new FakePlazaSpi(true, false), new FakePlazaSpi(true, false)), worldId));
    }

    @Test
    void actionRestrictionWinsOverBlockVerdict() {
        B243c3ProtectionLookup lookup = new B243c3ProtectionLookup(
                new B243c3ProtectionLookup.SpiBackend() {
                    @Override
                    public boolean actionRestricted(UUID playerId, UUID worldId) {
                        return true;
                    }

                    @Override
                    public Verdict blockVerdict(
                            UUID worldId, int x, int y, int z, org.bukkit.block.Block block, UUID actorId,
                            boolean signShopAdmin) {
                        return Verdict.UNOWNED;
                    }
                },
                () -> null);
        Player player = fakePlayer(UUID.randomUUID(), true, null);
        assertEquals(
                Verdict.ACTION_RESTRICTED,
                lookup.classifyBlock("world", UUID.randomUUID(), 1, 2, 3, null, player));
    }

    @Test
    void backendPassThroughAndFailureIsUnknown() {
        UUID worldId = UUID.randomUUID();
        assertEquals(
                Verdict.OWNED_BY_SYSTEM,
                lookupReturning(Verdict.OWNED_BY_SYSTEM).classifyBlock("world", worldId, 0, 0, 0, null, null));
        assertEquals(Verdict.UNKNOWN, lookupReturning(null).classifyBlock("world", worldId, 0, 0, 0, null, null));

        B243c3ProtectionLookup throwing = new B243c3ProtectionLookup(
                new B243c3ProtectionLookup.SpiBackend() {
                    @Override
                    public boolean actionRestricted(UUID playerId, UUID worldId) {
                        return false;
                    }

                    @Override
                    public Verdict blockVerdict(
                            UUID worldId, int x, int y, int z, org.bukkit.block.Block block, UUID actorId,
                            boolean admin) {
                        throw new LinkageError("spi missing");
                    }
                },
                () -> null);
        assertEquals(Verdict.UNKNOWN, throwing.classifyBlock("world", worldId, 0, 0, 0, null, null));
        // Missing world id without an actor is UNKNOWN (fail closed), never UNOWNED.
        assertEquals(Verdict.UNKNOWN, lookupReturning(Verdict.UNOWNED).classifyBlock("world", null, 0, 0, 0, null, null));
    }

    @Test
    void classifyLocationUsesWorldNameAndCoordinates() {
        UUID worldId = UUID.randomUUID();
        World arena = fakeWorld("fugu_raid", worldId);
        Location loc = new Location(arena, 10, 64, -3);
        assertEquals(Verdict.PROTECTED_ARENA_WORLD, lookupReturning(Verdict.UNOWNED).classifyLocation(loc, null));
        World normal = fakeWorld("world", worldId);
        assertEquals(
                Verdict.UNOWNED,
                lookupReturning(Verdict.UNOWNED).classifyLocation(new Location(normal, 0, 64, 0), null));
        assertEquals(Verdict.UNKNOWN, lookupReturning(Verdict.UNOWNED).classifyLocation(null, null));
    }

    @Test
    void areaBlockedCombinesVerdictAndOpBypassWithoutWorldGuard() {
        UUID worldId = UUID.randomUUID();
        Location normal = new Location(fakeWorld("world", worldId), 0, 64, 0);
        Player nonOp = fakePlayer(UUID.randomUUID(), false, normal);
        Player op = fakePlayer(UUID.randomUUID(), true, normal);

        B243c3ProtectionLookup unknownLookup = lookupReturning(Verdict.UNKNOWN);
        assertTrue(unknownLookup.isAreaBlocked(normal, nonOp, true), "UNKNOWN blocks non-OP");
        assertFalse(unknownLookup.isAreaBlocked(normal, op, true), "OP bypasses soft verdict");
        assertTrue(unknownLookup.isAreaBlocked(normal, op, false), "Villager-style soft block includes OP");

        Location arenaLoc = new Location(fakeWorld("fugu_hunt_arena", worldId), 0, 64, 0);
        assertTrue(unknownLookup.isAreaBlocked(arenaLoc, op, true), "arena blocks OP too");
        assertTrue(unknownLookup.isAreaBlocked(null, null, true), "no location and no actor fails closed");
    }

    @Test
    void worldGuardSkippedWhenPluginAbsentOrActorOp() {
        PluginManager noWg = (PluginManager) Proxy.newProxyInstance(
                B243c3ProtectionLookupTest.class.getClassLoader(),
                new Class<?>[] {PluginManager.class},
                (proxy, method, args) -> defaultValue(method.getReturnType()));
        B243c3ProtectionLookup lookup = new B243c3ProtectionLookup(
                new B243c3ProtectionLookup.SpiBackend() {
                    @Override
                    public boolean actionRestricted(UUID playerId, UUID worldId) {
                        return false;
                    }

                    @Override
                    public Verdict blockVerdict(
                            UUID worldId, int x, int y, int z, org.bukkit.block.Block block, UUID actorId,
                            boolean admin) {
                        return Verdict.UNOWNED;
                    }
                },
                () -> noWg);
        Location loc = new Location(fakeWorld("world", UUID.randomUUID()), 0, 64, 0);
        assertFalse(lookup.isWorldGuardBuildDenied(fakePlayer(UUID.randomUUID(), false, loc), loc));
        assertFalse(lookup.isWorldGuardBuildDenied(fakePlayer(UUID.randomUUID(), true, loc), loc));
        assertFalse(lookup.isWorldGuardBuildDenied(null, loc));
        assertFalse(lookup.isWorldGuardBuildDenied(fakePlayer(UUID.randomUUID(), false, loc), null));
    }

    @Test
    void worldGuardThreeArgVarargsTestBuildAllowAndDeny() {
        Location loc = new Location(fakeWorld("world", UUID.randomUUID()), 1, 64, 2);
        UUID playerId = UUID.randomUUID();
        Player player = fakePlayer(playerId, false, loc);
        FakeLocalPlayer wrapped = new FakeLocalPlayer(playerId);

        // BukkitAdapter.adapt seam (real path resolves this class via Class.forName).
        Object weLocation = B243c3ProtectionLookup.adaptViaBukkitAdapterClass(FakeBukkitAdapter.class, loc);
        assertTrue(weLocation instanceof FakeWeLocation, "adapt(Location) must produce a WorldEdit location");
        assertEquals(loc, ((FakeWeLocation) weLocation).bukkit);

        FakeRegionQueryAllow allowQuery = new FakeRegionQueryAllow();
        Boolean allowed = B243c3ProtectionLookup.invokeTestBuild(allowQuery, loc, weLocation, wrapped, player);
        assertEquals(Boolean.TRUE, allowed, "3-arg varargs ALLOW must be honoured");
        assertEquals(1, allowQuery.calls);
        assertEquals(weLocation, allowQuery.seenLocation);
        assertEquals(wrapped, allowQuery.seenPlayer);
        assertEquals(0, allowQuery.seenFlags, "an empty StateFlag array must be passed");

        Boolean denied = B243c3ProtectionLookup.invokeTestBuild(
                new FakeRegionQueryDeny(), loc, weLocation, wrapped, player);
        assertEquals(Boolean.FALSE, denied, "3-arg varargs DENY must be honoured");
    }

    @Test
    void worldGuardLegacyTwoArgFallbackAndUnresolvableQuery() {
        Location loc = new Location(fakeWorld("world", UUID.randomUUID()), 0, 64, 0);
        UUID playerId = UUID.randomUUID();
        Player player = fakePlayer(playerId, false, loc);
        FakeLocalPlayer wrapped = new FakeLocalPlayer(playerId);
        // No adapted location / no 3-arg method: the 2-arg fake overload still resolves.
        assertEquals(
                Boolean.TRUE,
                B243c3ProtectionLookup.invokeTestBuild(new FakeLegacyRegionQuery(), loc, null, wrapped, player));
        // Even with a weLocation present, a query without a 3-arg method falls back to 2-arg.
        Object weLocation = B243c3ProtectionLookup.adaptViaBukkitAdapterClass(FakeBukkitAdapter.class, loc);
        assertEquals(
                Boolean.TRUE,
                B243c3ProtectionLookup.invokeTestBuild(new FakeLegacyRegionQuery(), loc, weLocation, wrapped, player));
        // Nothing resolvable -> null (fail-closed upstream).
        assertEquals(
                null,
                B243c3ProtectionLookup.invokeTestBuild(new Object(), loc, weLocation, wrapped, player));
        assertEquals(null, B243c3ProtectionLookup.invokeTestBuild(null, loc, weLocation, wrapped, player));
    }

    // ---------- SPI aggregation ----------

    @Test
    void aggregateAllUnownedIsUnowned() {
        Verdict verdict = B243c3SpiBridgeHelper.aggregateBlockVerdict(
                List.of(FakeBlockSpi.unowned(), FakeBlockSpi.unowned()),
                UUID.randomUUID(), 0, 64, 0, null, null, UUID.randomUUID(), false);
        assertEquals(Verdict.UNOWNED, verdict);
        assertEquals(
                Verdict.UNOWNED,
                B243c3SpiBridgeHelper.aggregateBlockVerdict(
                        List.of(), UUID.randomUUID(), 0, 64, 0, null, null, null, false));
    }

    @Test
    void aggregateFailsClosedOnNotReadyNullUnknownAndThrowing() {
        UUID world = UUID.randomUUID();
        assertEquals(
                Verdict.UNKNOWN,
                B243c3SpiBridgeHelper.aggregateBlockVerdict(
                        List.of(new FakeBlockSpi(false, false, BlockOwnershipQueryResult.provenUnowned())),
                        world, 0, 0, 0, null, null, null, false));
        assertEquals(
                Verdict.UNKNOWN,
                B243c3SpiBridgeHelper.aggregateBlockVerdict(
                        List.of(new FakeBlockSpi(true, false, null)), world, 0, 0, 0, null, null, null, false));
        assertEquals(
                Verdict.UNKNOWN,
                B243c3SpiBridgeHelper.aggregateBlockVerdict(
                        List.of(new FakeBlockSpi(true, false, BlockOwnershipQueryResult.unknown("x"))),
                        world, 0, 0, 0, null, null, null, false));
        assertEquals(
                Verdict.UNKNOWN,
                B243c3SpiBridgeHelper.aggregateBlockVerdict(
                        List.of(new FakeBlockSpi(true, false, null, true)), world, 0, 0, 0, null, null, null, false));
        assertEquals(
                Verdict.UNKNOWN,
                B243c3SpiBridgeHelper.aggregateBlockVerdict(
                        List.of(FakeBlockSpi.unowned()), null, 0, 0, 0, null, null, null, false));
    }

    @Test
    void aggregateExplicitlyDisabledProvidersAreSkipped() {
        Verdict verdict = B243c3SpiBridgeHelper.aggregateBlockVerdict(
                List.of(
                        new FakeBlockSpi(true, true, BlockOwnershipQueryResult.owned("FuguRpg")),
                        FakeBlockSpi.unowned()),
                UUID.randomUUID(), 0, 0, 0, null, null, null, false);
        assertEquals(Verdict.UNOWNED, verdict);
    }

    @Test
    void aggregateSystemOwnershipAndPriority() {
        UUID world = UUID.randomUUID();
        assertEquals(
                Verdict.OWNED_BY_SYSTEM,
                B243c3SpiBridgeHelper.aggregateBlockVerdict(
                        List.of(FakeBlockSpi.unowned(), FakeBlockSpi.owned("FuguRpg")),
                        world, 0, 0, 0, null, null, null, false));
        // UNKNOWN outranks system ownership.
        assertEquals(
                Verdict.UNKNOWN,
                B243c3SpiBridgeHelper.aggregateBlockVerdict(
                        List.of(FakeBlockSpi.owned("FuguRpg"), new FakeBlockSpi(false, false, null)),
                        world, 0, 0, 0, null, null, null, false));
        // System ownership outranks a SignShop-self resolution.
        assertEquals(
                Verdict.OWNED_BY_SYSTEM,
                B243c3SpiBridgeHelper.aggregateBlockVerdict(
                        List.of(FakeBlockSpi.owned("FuguSignShop"), FakeBlockSpi.owned("FuguMarket")),
                        world, 0, 0, 0, null,
                        (block, actor, admin) -> Verdict.OWNED_BY_SELF,
                        null, false));
    }

    @Test
    void aggregateSignShopSelfOtherAndResolverFailure() {
        UUID world = UUID.randomUUID();
        assertEquals(
                Verdict.OWNED_BY_SELF,
                B243c3SpiBridgeHelper.aggregateBlockVerdict(
                        List.of(FakeBlockSpi.owned("FuguSignShop")),
                        world, 0, 0, 0, null,
                        (block, actor, admin) -> Verdict.OWNED_BY_SELF,
                        UUID.randomUUID(), false));
        assertEquals(
                Verdict.OWNED_BY_OTHER,
                B243c3SpiBridgeHelper.aggregateBlockVerdict(
                        List.of(FakeBlockSpi.owned("fugusignshop")),
                        world, 0, 0, 0, null,
                        (block, actor, admin) -> Verdict.OWNED_BY_OTHER,
                        UUID.randomUUID(), false));
        // No resolver (reflection unavailable) fails closed to OWNED_BY_OTHER.
        assertEquals(
                Verdict.OWNED_BY_OTHER,
                B243c3SpiBridgeHelper.aggregateBlockVerdict(
                        List.of(FakeBlockSpi.owned("FuguSignShop")),
                        world, 0, 0, 0, null, null, UUID.randomUUID(), false));
        // A resolver returning UNOWNED/UNOWNED-ish values still collapses to OTHER, never SELF.
        assertEquals(
                Verdict.OWNED_BY_OTHER,
                B243c3SpiBridgeHelper.aggregateBlockVerdict(
                        List.of(FakeBlockSpi.owned("FuguSignShop")),
                        world, 0, 0, 0, null,
                        (block, actor, admin) -> Verdict.UNOWNED,
                        UUID.randomUUID(), true));
    }

    // ---------- FuguSignShop wall-sign support-block owner resolution ----------

    static final class FakeShopRecord {
        private final UUID owner;

        FakeShopRecord(UUID owner) {
            this.owner = owner;
        }

        public UUID ownerId() {
            return owner;
        }
    }

    /** Fake ShopStore shape: {@code Optional<record> byBlock(Block)}. */
    static final class FakeShopStore {
        private final Map<Block, FakeShopRecord> records = new IdentityHashMap<>();

        FakeShopStore put(Block block, UUID ownerId) {
            records.put(block, new FakeShopRecord(ownerId));
            return this;
        }

        public Optional<FakeShopRecord> byBlock(Block block) {
            return Optional.ofNullable(records.get(block));
        }
    }

    static WallSign fakeWallSign(BlockFace facing) {
        return (WallSign) Proxy.newProxyInstance(
                B243c3ProtectionLookupTest.class.getClassLoader(),
                new Class<?>[] {WallSign.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getFacing" -> facing;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    static Block fakeShopBlock(Map<BlockFace, Block> relatives, Object blockData) {
        return (Block) Proxy.newProxyInstance(
                B243c3ProtectionLookupTest.class.getClassLoader(),
                new Class<?>[] {Block.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getRelative" -> relatives == null ? null : relatives.get(args[0]);
                    case "getBlockData" -> blockData;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "FakeShopBlock@" + Integer.toHexString(System.identityHashCode(proxy));
                    default -> defaultValue(method.getReturnType());
                });
    }

    /** Support block with one wall-sign neighbour per given face (signs face away from the support). */
    static Block supportWithWallSigns(Map<BlockFace, Block> signsByFace) {
        return fakeShopBlock(signsByFace, null);
    }

    static Block wallSignBlock(BlockFace facingAwayFromSupport) {
        return fakeShopBlock(null, fakeWallSign(facingAwayFromSupport));
    }

    @Test
    void signShopDirectBlockOwnerDecidesImmediately() {
        UUID self = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        Block chest = fakeShopBlock(null, null);
        FakeShopStore store = new FakeShopStore().put(chest, self);
        assertEquals(
                Verdict.OWNED_BY_SELF,
                B243c3SpiBridgeHelper.resolveSignShopOwnerFromStore(store, chest, self, false));
        assertEquals(
                Verdict.OWNED_BY_OTHER,
                B243c3SpiBridgeHelper.resolveSignShopOwnerFromStore(store, chest, other, false));
        assertEquals(
                Verdict.OWNED_BY_SELF,
                B243c3SpiBridgeHelper.resolveSignShopOwnerFromStore(store, chest, other, true));
    }

    @Test
    void signShopSupportBlockOwnSignOnlyIsSelfForeignSignMasksToOther() {
        UUID self = UUID.randomUUID();
        UUID other = UUID.randomUUID();

        // Own wall sign on the north face only -> SELF.
        Block ownNorthSign = wallSignBlock(BlockFace.NORTH);
        Block supportOwnOnly = supportWithWallSigns(Map.of(BlockFace.NORTH, ownNorthSign));
        FakeShopStore ownOnlyStore = new FakeShopStore().put(ownNorthSign, self);
        assertEquals(
                Verdict.OWNED_BY_SELF,
                B243c3SpiBridgeHelper.resolveSignShopOwnerFromStore(ownOnlyStore, supportOwnOnly, self, false));

        // Own sign north + foreign sign south on the SAME support block -> OTHER (no masking).
        Block foreignSouthSign = wallSignBlock(BlockFace.SOUTH);
        Map<BlockFace, Block> bothFaces = new HashMap<>();
        bothFaces.put(BlockFace.NORTH, ownNorthSign);
        bothFaces.put(BlockFace.SOUTH, foreignSouthSign);
        Block supportBoth = supportWithWallSigns(bothFaces);
        FakeShopStore bothStore = new FakeShopStore().put(ownNorthSign, self).put(foreignSouthSign, other);
        assertEquals(
                Verdict.OWNED_BY_OTHER,
                B243c3SpiBridgeHelper.resolveSignShopOwnerFromStore(bothStore, supportBoth, self, false));
        // ...unless the actor is a SignShop admin, who owns every sign.
        assertEquals(
                Verdict.OWNED_BY_SELF,
                B243c3SpiBridgeHelper.resolveSignShopOwnerFromStore(bothStore, supportBoth, self, true));

        // No sign shop on any neighbour -> OTHER (fail-closed).
        Block supportNone = supportWithWallSigns(Map.of());
        assertEquals(
                Verdict.OWNED_BY_OTHER,
                B243c3SpiBridgeHelper.resolveSignShopOwnerFromStore(new FakeShopStore(), supportNone, self, false));

        // Owner-less record on an attached sign -> OTHER.
        Block ownerlessSign = wallSignBlock(BlockFace.EAST);
        Block supportOwnerless = supportWithWallSigns(Map.of(BlockFace.EAST, ownerlessSign));
        assertEquals(
                Verdict.OWNED_BY_OTHER,
                B243c3SpiBridgeHelper.resolveSignShopOwnerFromStore(
                        new FakeShopStore().put(ownerlessSign, null), supportOwnerless, self, false));
    }

    @Test
    void signShopWallSignFacingAnotherBlockIsExcluded() {
        UUID self = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        // North neighbour is a wall sign facing SOUTH: it is attached to the block north of
        // itself, not to this support block, so its foreign shop must not mask the own sign.
        Block ownNorthSign = wallSignBlock(BlockFace.NORTH);
        Block strayNorthSign = wallSignBlock(BlockFace.SOUTH);
        Block supportStrayNorth = supportWithWallSigns(Map.of(BlockFace.NORTH, strayNorthSign));
        FakeShopStore strayStore = new FakeShopStore().put(strayNorthSign, other);
        assertEquals(
                Verdict.OWNED_BY_OTHER,
                B243c3SpiBridgeHelper.resolveSignShopOwnerFromStore(strayStore, supportStrayNorth, self, false),
                "no attached sign shop found -> fail-closed OTHER");

        // Own attached sign + stray (different-block) foreign sign on another face -> SELF.
        Block strayEastSign = wallSignBlock(BlockFace.WEST);
        Map<BlockFace, Block> mixed = new HashMap<>();
        mixed.put(BlockFace.NORTH, ownNorthSign);
        mixed.put(BlockFace.EAST, strayEastSign);
        Block supportMixed = supportWithWallSigns(mixed);
        FakeShopStore mixedStore = new FakeShopStore().put(ownNorthSign, self).put(strayEastSign, other);
        assertEquals(
                Verdict.OWNED_BY_SELF,
                B243c3SpiBridgeHelper.resolveSignShopOwnerFromStore(mixedStore, supportMixed, self, false),
                "a wall sign attached to a different block must be excluded");
    }

    @Test
    void liveSignShopResolverFailsClosedWithoutPluginOrStore() {
        // No SignShop plugin at all.
        assertEquals(
                Verdict.OWNED_BY_OTHER,
                B243c3SpiBridgeHelper.resolveSignShopOwner(
                        (PluginManager) Proxy.newProxyInstance(
                                B243c3ProtectionLookupTest.class.getClassLoader(),
                                new Class<?>[] {PluginManager.class},
                                (proxy, method, args) -> defaultValue(method.getReturnType())),
                        null, UUID.randomUUID(), true));
        // Plugin proxy has no store() method -> reflection failure -> OTHER even for admins.
        Plugin signShopProxy = fakePlugin("FuguSignShop", true);
        PluginManager pm = (PluginManager) Proxy.newProxyInstance(
                B243c3ProtectionLookupTest.class.getClassLoader(),
                new Class<?>[] {PluginManager.class},
                (proxy, method, args) -> "FuguSignShop".equals(args == null || args.length == 0 ? "" : args[0])
                        ? signShopProxy
                        : defaultValue(method.getReturnType()));
        org.bukkit.block.Block block = (org.bukkit.block.Block) Proxy.newProxyInstance(
                B243c3ProtectionLookupTest.class.getClassLoader(),
                new Class<?>[] {org.bukkit.block.Block.class},
                (proxy, method, args) -> defaultValue(method.getReturnType()));
        assertEquals(
                Verdict.OWNED_BY_OTHER,
                B243c3SpiBridgeHelper.resolveSignShopOwner(pm, block, UUID.randomUUID(), true));
    }

    @Test
    void actionGuardAggregationRules() {
        UUID player = UUID.randomUUID();
        UUID world = UUID.randomUUID();
        assertFalse(B243c3SpiBridgeHelper.anyActionRestricted(List.of(), player, world));
        assertFalse(B243c3SpiBridgeHelper.anyActionRestricted(
                List.of(new FakeGuardSpi(true, false, ActionGuardDecision.ALLOWED)), player, world));
        assertTrue(B243c3SpiBridgeHelper.anyActionRestricted(
                List.of(new FakeGuardSpi(true, false, ActionGuardDecision.DENIED)), player, world));
        assertTrue(B243c3SpiBridgeHelper.anyActionRestricted(
                List.of(new FakeGuardSpi(true, false, ActionGuardDecision.UNKNOWN)), player, world));
        assertTrue(B243c3SpiBridgeHelper.anyActionRestricted(
                List.of(new FakeGuardSpi(true, false, null, true)), player, world));
        assertTrue(B243c3SpiBridgeHelper.anyActionRestricted(
                List.of(new FakeGuardSpi(false, false, ActionGuardDecision.ALLOWED)), player, world));
        // Explicitly disabled guards are skipped even when they would deny.
        assertFalse(B243c3SpiBridgeHelper.anyActionRestricted(
                List.of(new FakeGuardSpi(true, true, ActionGuardDecision.DENIED)), player, world));
        assertFalse(B243c3SpiBridgeHelper.anyActionRestricted(null, player, world));
        assertFalse(B243c3SpiBridgeHelper.anyActionRestricted(
                List.of(new FakeGuardSpi(true, false, ActionGuardDecision.DENIED)), null, world));
    }

    @Test
    void missingEnabledProviderIsFailClosedUninstalledIsSkipped() {
        UUID world = UUID.randomUUID();
        // FuguRpg loaded+enabled but no registration -> UNKNOWN (missing).
        Plugin rpg = fakePlugin("FuguRpg", true);
        PluginManager pmEnabled = (PluginManager) Proxy.newProxyInstance(
                B243c3ProtectionLookupTest.class.getClassLoader(),
                new Class<?>[] {PluginManager.class},
                (proxy, method, args) -> args != null && args.length > 0 && "fugurpg".equalsIgnoreCase(String.valueOf(args[0]))
                        ? rpg
                        : defaultValue(method.getReturnType()));
        assertTrue(B243c3SpiBridgeHelper.hasMissingEnabledProvider(pmEnabled, List.of()));
        RegisteredServiceProvider<ProtectedBlockQuerySpi> reg =
                new RegisteredServiceProvider<>(ProtectedBlockQuerySpi.class, FakeBlockSpi.unowned(),
                        ServicePriority.Normal, rpg);
        assertFalse(B243c3SpiBridgeHelper.hasMissingEnabledProvider(pmEnabled, List.of(reg)));

        // Loaded but disabled -> missing regardless of registrations.
        Plugin rpgDisabled = fakePlugin("FuguRpg", false);
        PluginManager pmDisabled = (PluginManager) Proxy.newProxyInstance(
                B243c3ProtectionLookupTest.class.getClassLoader(),
                new Class<?>[] {PluginManager.class},
                (proxy, method, args) -> args != null && args.length > 0 && "fugurpg".equalsIgnoreCase(String.valueOf(args[0]))
                        ? rpgDisabled
                        : defaultValue(method.getReturnType()));
        assertTrue(B243c3SpiBridgeHelper.hasMissingEnabledProvider(pmDisabled, List.of(reg)));

        // Nothing installed -> skipped entirely.
        PluginManager pmEmpty = (PluginManager) Proxy.newProxyInstance(
                B243c3ProtectionLookupTest.class.getClassLoader(),
                new Class<?>[] {PluginManager.class},
                (proxy, method, args) -> defaultValue(method.getReturnType()));
        assertFalse(B243c3SpiBridgeHelper.hasMissingEnabledProvider(pmEmpty, List.of()));
        assertEquals(Verdict.UNOWNED, B243c3SpiBridgeHelper.aggregateBlockVerdict(
                List.of(FakeBlockSpi.unowned()), world, 0, 0, 0, null, null, null, false));
    }
}
